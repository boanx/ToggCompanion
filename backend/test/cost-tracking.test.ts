import test from 'node:test';
import assert from 'node:assert/strict';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { LocalSqliteD1Database } from '../src/db/sqlite-d1-adapter.ts';
import { handleFetch } from '../src/index.ts';
import {
  getCostOverview,
  ingestInvoicesPayload,
  saveCostSettings,
  trackChargingSessionSample,
} from '../src/costs/cost-tracker.ts';
import type { Env, TelemetrySample } from '../src/types.ts';

const __dirname = dirname(fileURLToPath(import.meta.url));
const MIGRATIONS = [
  join(__dirname, '..', 'migrations', '0001_init.sql'),
  join(__dirname, '..', 'migrations', '0002_live_oauth_session.sql'),
  join(__dirname, '..', 'migrations', '0003_live_vehicle_snapshot.sql'),
  join(__dirname, '..', 'migrations', '0004_live_vehicle_config.sql'),
  join(__dirname, '..', 'migrations', '0005_live_trip_tracking.sql'),
  join(__dirname, '..', 'migrations', '0006_cloud_abrp_and_drive_watch.sql'),
  join(__dirname, '..', 'migrations', '0007_charging_costs.sql'),
  join(__dirname, '..', 'migrations', '0008_weekly_efficiency_curve.sql'),
];

const API_TOKEN = 'cost-test-api-token-123456';

function createDb(): LocalSqliteD1Database {
  const db = new LocalSqliteD1Database(':memory:');
  for (const m of MIGRATIONS) db.applyMigrationFile(m);
  return db;
}

function makeEnv(db: LocalSqliteD1Database): Env {
  return {
    DB: db,
    TRIP_API_TOKEN: API_TOKEN,
    TELEMETRY_PROVIDER: 'synthetic',
  };
}

test('weekly Drive JSON import is idempotent and computes lifetime/provider/daily metrics', async () => {
  const db = createDb();
  const nowMs = Date.parse('2026-12-29T06:00:00Z');
  const weeklyPayload = {
    guncelleme_tarihi: '2026-12-29',
    plaka: 'TEST-IGNORED',
    kilometre_gecmisi: [
      { tarih: '2026-12-19', odometer_km: 6200, kaynak: 'togg-kilometre.json' },
      { tarih: '2026-12-28', odometer_km: 6900, kaynak: 'kullanici_bildirimi' },
    ],
    sarj_kayitlari: [
      {
        tarih: '2026-12-20',
        saglayici: 'Trugo',
        fatura_no: 'TAA20260001',
        kwh: 50.0,
        tutar_tl: 600.0,
        tur: 'sarj',
        pdf_mevcut: true,
        kaynak: 'Gmail PDF',
      },
      {
        tarih: '2026-12-21',
        saglayici: 'Zeplin Enerji',
        fatura_no: 'EZE20260001',
        kwh: 0.0,
        tutar_tl: 180.0,
        tur: 'isgaliye',
        pdf_mevcut: true,
        kaynak: 'Gmail PDF',
      },
    ],
    hediye_kartlari: [
      {
        tarih: null,
        saglayici: 'Trugo',
        fatura_no: 'HEDIYE-KARTI',
        kwh: 400.0,
        tutar_tl: 5400.0,
        tur: 'hediye_karti',
        pdf_mevcut: false,
        kaynak: 'Test',
      },
    ],
  };

  const first = await ingestInvoicesPayload(db, weeklyPayload, nowMs);
  assert.equal(first.inserted, 3);
  assert.equal(first.updated, 0);
  assert.equal(first.anchorsUpserted, 2);

  // Re-importing the exact same cumulative JSON must update, never duplicate.
  const second = await ingestInvoicesPayload(db, weeklyPayload, nowMs + 1000);
  assert.equal(second.inserted, 0);
  assert.equal(second.updated, 3);
  assert.equal(second.anchorsUpserted, 2);

  // Seed a completed trip on 2026-12-28 (Istanbul date)
  await db
    .prepare(
      `INSERT INTO trips (
         id, source_key, dedup_key, ended_measured_at_ms, recorded_at_ms,
         duration_minutes, distance_km, actual_consumption_kwh_per_100km,
         hvac_summary, hvac_segments_json, data_status_label, model_version
       ) VALUES ('t1', 'src', 'dedup1', ?, ?, 45, 50, 20, 'Kapalı', '[]', 'OK', 'v1')`
    )
    .bind(Date.parse('2026-12-28T15:00:00Z'), nowMs)
    .run();

  const overview = await getCostOverview(db, 30, nowMs);
  assert.equal(overview.invoices.length, 3);
  assert.equal(overview.currentOdometerKm, 6900);
  assert.equal(overview.odometerSource, 'anchor');
  assert.equal(overview.lifetime.invoiceCount, 1);
  assert.equal(overview.lifetime.giftCardCount, 1);
  assert.equal(overview.lifetime.idleFeesTry, 180);
  assert.equal(overview.lifetime.totalKwh, 450);
  assert.equal(overview.lifetime.totalTry, 6180);
  assert.equal(overview.lifetime.totalTryExclIdle, 6000);
  assert.ok(overview.providers.length === 1);
  assert.equal(overview.providers[0].provider, 'Trugo');
  assert.equal(overview.providers[0].totalKwh, 450);

  const day20 = overview.daily.find((d) => d.date === '2026-12-20');
  assert.ok(day20);
  assert.ok(day20.distanceKm > 70 && day20.distanceKm < 85, `Expected interpolated gap distance on 2026-12-20, got ${day20.distanceKm}`);

  const day28 = overview.daily.find((d) => d.date === '2026-12-28');
  assert.ok(day28);
  assert.ok(day28.distanceKm > 530 && day28.distanceKm < 560, `Expected residual distance on 2026-12-28, got ${day28.distanceKm}`);
  assert.ok(day28.consumedKwh > 10, `Expected blended kWh > 10 on 2026-12-28, got ${day28.consumedKwh}`);
  assert.equal(day28.kwhSource, 'blended');
  assert.ok(day28.estimatedCostTry > 0);
  assert.ok(overview.period.untrackedDistanceKm > 600);
  db.close();
});

test('auto-detects charging session and auto-prices Home AC when enabled', async () => {
  const db = createDb();
  const baseMs = Date.parse('2026-12-28T18:00:00Z');
  await saveCostSettings(
    db,
    {
      homeChargingEnabled: true,
      homeTariffTryPerKwh: 3.0,
      homeAcLossPct: 10.0,
      homeLat: 40.0,
      homeLon: 29.0,
      homeRadiusM: 200,
    },
    baseMs
  );

  const sampleStart: TelemetrySample = {
    vehicleMeasuredAtMs: baseMs,
    powerState: 'PARKED',
    isReadyToDrive: false,
    speedKmh: 0,
    odometerKm: 7000,
    latitude: 40.0002,
    longitude: 29.0002,
    batterySoc: 40,
    batteryCapacityKwh: 88.5,
    batteryEnergyKwh: 35.4,
    estimatedRangeKm: 200,
    isCharging: true,
    chargePowerKw: 11,
    lowVoltageSoc: 90,
    isLocked: true,
    outsideTempC: 10,
    cabinTempC: 15,
    setpointTempC: null,
    hvacActive: false,
    hvacAuto: null,
    fanSpeed: null,
    lastCompletedTrip: null,
  };
  const stateJson = await trackChargingSessionSample(db, 'live', null, sampleStart, 7000, baseMs);
  assert.ok(stateJson);

  const sampleEnd: TelemetrySample = {
    ...sampleStart,
    vehicleMeasuredAtMs: baseMs + 4 * 3600_000,
    batterySoc: 60,
    batteryEnergyKwh: 53.1,
    isCharging: false,
    chargePowerKw: 0,
  };
  const cleared = await trackChargingSessionSample(
    db,
    'live',
    stateJson,
    sampleEnd,
    7000,
    baseMs + 4 * 3600_000
  );
  assert.equal(cleared, null);

  const overview = await getCostOverview(db, 30, baseMs + 5 * 3600_000);
  assert.equal(overview.chargingSessions.length, 1);
  assert.equal(overview.chargingSessions[0].isHome, true);
  assert.ok(overview.chargingSessions[0].matchedInvoiceId);
  assert.equal(overview.invoices.length, 1);
  assert.equal(overview.invoices[0].entryType, 'ev_sarji');
  assert.ok(Math.abs(overview.invoices[0].kwh - 19.47) < 0.05);
  assert.ok(Math.abs(overview.invoices[0].totalTry - 58.41) < 0.2);
  db.close();
});

test('cost API routes enforce auth and support single import, settings update, and delete', async () => {
  const db = createDb();
  const env = makeEnv(db);

  // Unauthorized rejected
  const unauth = await handleFetch(new Request('https://example.workers.dev/api/v1/costs'), env);
  assert.equal(unauth.status, 401);

  // Single invoice JSON matching Drive format
  const postRes = await handleFetch(
    new Request('https://example.workers.dev/api/v1/invoices', {
      method: 'POST',
      headers: {
        authorization: `Bearer ${API_TOKEN}`,
        'content-type': 'application/json',
      },
      body: JSON.stringify({
        tarih: '2026-12-27',
        saglayici: 'B-Force',
        fatura_no: 'BEA2026000014193',
        kwh: 59.491,
        tutar_tl: 522.94,
        tur: 'sarj',
        pdf_mevcut: false,
        kaynak: 'e-Arşiv',
      }),
    }),
    env
  );
  assert.equal(postRes.status, 200);
  const postBody = (await postRes.json()) as { ok: boolean; result: { inserted: number } };
  assert.equal(postBody.result.inserted, 1);

  // Read overview
  const getRes = await handleFetch(
    new Request('https://example.workers.dev/api/v1/costs?days=all', {
      headers: { authorization: `Bearer ${API_TOKEN}` },
    }),
    env
  );
  assert.equal(getRes.status, 200);
  const overview = (await getRes.json()) as { invoices: Array<{ id: string }> };
  assert.equal(overview.invoices.length, 1);

  // Settings update
  const setRes = await handleFetch(
    new Request('https://example.workers.dev/api/v1/costs/settings', {
      method: 'POST',
      headers: {
        authorization: `Bearer ${API_TOKEN}`,
        'content-type': 'application/json',
      },
      body: JSON.stringify({ includeIdleFees: false, homeTariffTryPerKwh: 3.25 }),
    }),
    env
  );
  assert.equal(setRes.status, 200);

  // Delete invoice
  const delRes = await handleFetch(
    new Request(`https://example.workers.dev/api/v1/invoices/${overview.invoices[0].id}`, {
      method: 'DELETE',
      headers: { authorization: `Bearer ${API_TOKEN}` },
    }),
    env
  );
  assert.equal(delRes.status, 200);

  const after = (await (
    await handleFetch(
      new Request('https://example.workers.dev/api/v1/costs?days=all', {
        headers: { authorization: `Bearer ${API_TOKEN}` },
      }),
      env
    )
  ).json()) as { invoices: unknown[]; settings: { includeIdleFees: boolean; homeTariffTryPerKwh: number } };
  assert.equal(after.invoices.length, 0);
  assert.equal(after.settings.includeIdleFees, false);
  assert.equal(after.settings.homeTariffTryPerKwh, 3.25);
  db.close();
});

test('reconstructs pre-first-anchor odometer so 90-day distance is ~3x 30-day distance', async () => {
  const db = createDb();
  const nowMs = Date.parse('2026-12-29T18:00:00Z');

  // Seed earliest invoice 2026-09-23 + anchors starting 2026-11-15 @ 4499 km -> 2026-12-28 @ 6977 km
  await ingestInvoicesPayload(
    db,
    {
      sarj_kayitlari: [
        { tarih: '2026-09-23', saglayici: 'Trugo', fatura_no: 'INV-SEP', kwh: 40, tutar_tl: 400, tur: 'sarj' },
        { tarih: '2026-10-15', saglayici: 'Trugo', fatura_no: 'INV-OCT', kwh: 50, tutar_tl: 500, tur: 'sarj' },
        { tarih: '2026-12-20', saglayici: 'Trugo', fatura_no: 'INV-DEC', kwh: 45, tutar_tl: 450, tur: 'sarj' },
      ],
      kilometre_gecmisi: [
        { tarih: '2026-11-15', odometer_km: 4499, kaynak: 'togg-kilometre.json' },
        { tarih: '2026-11-29', odometer_km: 5112, kaynak: 'kullanici_bildirimi' },
        { tarih: '2026-12-19', odometer_km: 6202, kaynak: 'togg-kilometre.json' },
        { tarih: '2026-12-28', odometer_km: 6977, kaynak: 'kullanici_bildirimi' },
      ],
    },
    nowMs
  );

  // Seed live poller odometer on 2026-12-29
  await db
    .prepare(
      `INSERT INTO poller_state (
         id, driving_state, next_poll_at_ms, lease_expires_at_ms, consecutive_failures,
         last_odometer_km, last_vehicle_measured_at_ms, updated_at_ms
       ) VALUES ('live', 'PARKED', 0, 0, 0, 7155.83, ?, ?)`
    )
    .bind(Date.parse('2026-12-29T15:00:00Z'), nowMs)
    .run();

  const d30 = await getCostOverview(db, 30, nowMs);
  const d90 = await getCostOverview(db, 90, nowMs);
  const dAll = await getCostOverview(db, 3650, nowMs);

  assert.ok(d30.period.distanceKm > 1900 && d30.period.distanceKm < 2200, `30d distance unexpected: ${d30.period.distanceKm}`);
  assert.ok(d90.period.distanceKm > 6200 && d90.period.distanceKm < 6700, `90d distance unexpected: ${d90.period.distanceKm}`);
  assert.ok(Math.abs(dAll.period.distanceKm - 7155.83) < 0.5, `all distance unexpected: ${dAll.period.distanceKm}`);
  assert.ok(d90.period.distanceKm / d30.period.distanceKm > 2.7, '90-day distance should be roughly 3x 30-day distance');
  db.close();
});

test('supports PUT /api/v1/invoices/:id in-place edit and POST copy with unique dedupKey', async () => {
  const db = createDb();
  const env = makeEnv(db);

  await handleFetch(
    new Request('https://example.workers.dev/api/v1/invoices', {
      method: 'POST',
      headers: { authorization: `Bearer ${API_TOKEN}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        tarih: '2026-12-27',
        saglayici: 'Trugo',
        fatura_no: 'EDIT-001',
        kwh: 30,
        tutar_tl: 300,
        tur: 'sarj',
      }),
    }),
    env
  );

  const listBefore = (await (
    await handleFetch(
      new Request('https://example.workers.dev/api/v1/costs?days=all', {
        headers: { authorization: `Bearer ${API_TOKEN}` },
      }),
      env
    )
  ).json()) as { invoices: Array<{ id: string; provider: string; totalTry: number; kwh: number }> };
  assert.equal(listBefore.invoices.length, 1);
  const invId = listBefore.invoices[0].id;

  // Edit in place (changing provider, kwh, totalTry, invoiceNo)
  const putRes = await handleFetch(
    new Request(`https://example.workers.dev/api/v1/invoices/${encodeURIComponent(invId)}`, {
      method: 'PUT',
      headers: { authorization: `Bearer ${API_TOKEN}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        saglayici: 'ZES',
        fatura_no: 'EDIT-001-REV',
        kwh: 40,
        tutar_tl: 480,
      }),
    }),
    env
  );
  assert.equal(putRes.status, 200);
  const putBody = (await putRes.json()) as {
    ok: boolean;
    invoice: { id: string; provider: string; totalTry: number; unitPriceTry: number };
  };
  assert.equal(putBody.invoice.id, invId);
  assert.equal(putBody.invoice.provider, 'ZES');
  assert.equal(putBody.invoice.totalTry, 480);
  assert.equal(putBody.invoice.unitPriceTry, 12);

  // Copy creates a distinct second row
  const copyRes = await handleFetch(
    new Request('https://example.workers.dev/api/v1/invoices', {
      method: 'POST',
      headers: { authorization: `Bearer ${API_TOKEN}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        dedupKey: 'copy:test-uuid-1234',
        tarih: '2026-12-27',
        saglayici: 'ZES',
        fatura_no: '',
        kwh: 40,
        tutar_tl: 480,
        tur: 'sarj',
      }),
    }),
    env
  );
  assert.equal(copyRes.status, 200);

  const listAfter = (await (
    await handleFetch(
      new Request('https://example.workers.dev/api/v1/costs?days=all', {
        headers: { authorization: `Bearer ${API_TOKEN}` },
      }),
      env
    )
  ).json()) as { invoices: Array<{ id: string }> };
  assert.equal(listAfter.invoices.length, 2);

  // PUT unknown id returns 404
  const notFound = await handleFetch(
    new Request('https://example.workers.dev/api/v1/invoices/missing_id', {
      method: 'PUT',
      headers: { authorization: `Bearer ${API_TOKEN}`, 'content-type': 'application/json' },
      body: JSON.stringify({ saglayici: 'ZES', tutar_tl: 100 }),
    }),
    env
  );
  assert.equal(notFound.status, 404);
  db.close();
});

test('computes distinct period-scoped KPIs, providers, idle fees, and blended partial-day energy', async () => {
  const db = createDb();
  const nowMs = Date.parse('2026-12-29T18:00:00Z');

  await ingestInvoicesPayload(
    db,
    {
      sarj_kayitlari: [
        { tarih: '2026-12-27', saglayici: 'B-Force', fatura_no: 'BF-7D', kwh: 50, tutar_tl: 450, tur: 'sarj' },
        { tarih: '2026-12-10', saglayici: 'Trugo', fatura_no: 'TR-30D', kwh: 60, tutar_tl: 720, tur: 'sarj' },
        { tarih: '2026-10-24', saglayici: 'Zeplin', fatura_no: 'ZP-IDLE', kwh: 0, tutar_tl: 180, tur: 'isgaliye' },
        { tarih: '2026-10-15', saglayici: 'Zeplin', fatura_no: 'ZP-90D', kwh: 40, tutar_tl: 200, tur: 'sarj' },
      ],
      hediye_kartlari: [
        { tarih: null, saglayici: 'Trugo', fatura_no: 'GIFT-1', kwh: 400, tutar_tl: 5400, tur: 'hediye_karti' },
      ],
      kilometre_gecmisi: [
        { tarih: '2026-11-15', odometer_km: 4500, kaynak: 'json' },
        { tarih: '2026-12-28', odometer_km: 7000, kaynak: 'json' },
      ],
    },
    nowMs
  );

  // Add live observations and a partial trip on 2026-12-29 (odo moves 100 km, trip covers only 20 km)
  await db
    .prepare(
      `INSERT INTO telemetry_observations (source_key, vehicle_measured_at_ms, received_at_ms, driving_state, odometer_km)
       VALUES ('live', ?, ?, 'DRIVING', 7000), ('live', ?, ?, 'PARKED', 7100)`
    )
    .bind(
      Date.parse('2026-12-29T08:00:00Z'), nowMs,
      Date.parse('2026-12-29T10:00:00Z'), nowMs
    )
    .run();
  await db
    .prepare(
      `INSERT INTO trips (
         id, source_key, dedup_key, ended_measured_at_ms, recorded_at_ms,
         duration_minutes, distance_km, actual_consumption_kwh_per_100km,
         hvac_summary, hvac_segments_json, data_status_label, model_version
       ) VALUES ('p-trip-1', 'live', 'pd-1', ?, ?, 25, 20, 20, 'OK', '[]', 'Puanlandı', 'v1')`
    )
    .bind(Date.parse('2026-12-29T09:00:00Z'), nowMs)
    .run();

  const p7 = await getCostOverview(db, 7, nowMs);
  const p30 = await getCostOverview(db, 30, nowMs);
  const p90 = await getCostOverview(db, 90, nowMs);
  const pAll = await getCostOverview(db, 3650, nowMs);

  // Total cost, unit price, idle fees, and providers must differ by period
  assert.equal(p7.period.totalTry, 450);
  assert.equal(p7.period.blendedTryPerKwh, 9.0);
  assert.equal(p7.period.idleFeesTry, 0);
  assert.equal(p7.period.providers.length, 1);
  assert.equal(p7.period.providers[0].provider, 'B-Force');

  assert.equal(p30.period.totalTry, 1170);
  assert.equal(p30.period.blendedTryPerKwh, 10.64);
  assert.equal(p30.period.idleFeesTry, 0);
  assert.equal(p30.period.providers.length, 2);

  assert.equal(p90.period.totalTry, 1550);
  assert.equal(p90.period.idleFeesTry, 180);
  assert.equal(p90.period.providers.length, 3);

  assert.equal(pAll.period.totalTry, 6950);
  assert.equal(pAll.period.giftCardCount, 1);
  assert.equal(pAll.period.idleFeesTry, 180);

  assert.ok(p7.period.costPerKmTry !== null && p30.period.costPerKmTry !== null && p90.period.costPerKmTry !== null);
  assert.notEqual(p7.period.costPerKmTry, pAll.period.costPerKmTry);
  assert.notEqual(p30.period.totalTry, p90.period.totalTry);

  // Partial day 2026-12-29 blends 20 km trip (4 kWh) + 80 km untracked * rate
  const day29 = p7.daily.find((d) => d.date === '2026-12-29');
  assert.ok(day29);
  assert.equal(day29.distanceKm, 100);
  assert.equal(day29.kwhSource, 'blended');
  assert.ok(day29.consumedKwh > 15, `Expected blended energy > 15 kWh, got ${day29.consumedKwh}`);
  assert.ok(p7.period.untrackedDistanceKm >= 80);
  db.close();
});

test('detects offline charging session from SoC jump when live isCharging was missed', async () => {
  const db = createDb();
  const ts = Date.parse('2026-12-29T12:00:00Z');
  const sample: TelemetrySample = {
    vehicleMeasuredAtMs: ts,
    powerState: 'PARKED',
    isReadyToDrive: false,
    speedKmh: 0,
    odometerKm: 7010,
    batterySoc: 78,
    batterySocRaw: 78,
    batteryCapacityKwh: 88.5,
    isCharging: false,
    chargePowerKw: 0,
    outsideTempC: 10,
    cabinTempC: 18,
    setpointTempC: null,
    hvacActive: null,
    hvacAuto: null,
    fanSpeed: null,
    lastCompletedTrip: null,
  };
  await trackChargingSessionSample(db, 'live', null, sample, 7010, ts, {
    prevSoc: 52,
    prevOdoKm: 7000,
  });
  const overview = await getCostOverview(db, 7, ts);
  assert.equal(overview.chargingSessions.length, 1);
  assert.equal(overview.chargingSessions[0].socStart, 52);
  assert.equal(overview.chargingSessions[0].socEnd, 78);
  assert.ok(overview.chargingSessions[0].estimatedKwh > 24);
  assert.ok(overview.period.unmatchedChargingKwh > 24);
  db.close();
});

test('ingests sarj_gunluk JSON (including empty valid reports), upgrades PayTR rows to official e-Arşiv without duplicates, and computes 180/365 rolling windows', async () => {
  const db = createDb();
  const env: Env = { DB: db, TRIP_API_TOKEN: API_TOKEN, TELEMETRY_PROVIDER: 'synthetic' };
  const nowMs = Date.parse('2026-12-31T08:00:00Z');

  // 1. Empty valid daily report returns HTTP 200
  const emptyResp = await handleFetch(
    new Request('https://example.workers.dev/api/v1/invoices', {
      method: 'POST',
      headers: { authorization: `Bearer ${API_TOKEN}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        tarih: '2026-12-31',
        baslangic_tarihi: '2026-12-31',
        bitis_tarihi: '2026-12-31',
        rapor_tarihi: '2026-12-31',
        gunluk_ozet: { fatura_sayisi: 0, toplam_kwh: 0, toplam_tl: 0, isgaliye_haric_tl: 0 },
        sarj_kayitlari: [],
      }),
    }),
    env
  );
  assert.equal(emptyResp.status, 200);

  // 2. Daily PayTR temporary record arrives first
  await ingestInvoicesPayload(
    db,
    {
      tarih: '2026-12-30',
      rapor_tarihi: '2026-12-31',
      gunluk_ozet: { fatura_sayisi: 1, toplam_kwh: 21.234, toplam_tl: 186.65 },
      sarj_kayitlari: [
        {
          tarih: '2026-12-30',
          saglayici: 'B-Force (Başer Otomotiv)',
          fatura_no: 'P1798624444079135041312109386',
          kwh: 21.234,
          tutar_tl: 186.65,
          tur: 'sarj',
          pdf_mevcut: false,
          kaynak: 'PayTR',
        },
      ],
    },
    nowMs
  );

  // 3. Official e-Arşiv arrives later referencing the PayTR number -> upgrades in place!
  const upgradeRes = await ingestInvoicesPayload(
    db,
    {
      sarj_kayitlari: [
        {
          tarih: '2026-12-30',
          saglayici: 'B-Force (Başer Otomotiv)',
          fatura_no: 'BEA2026000014999',
          kwh: 21.234,
          tutar_tl: 186.65,
          tur: 'sarj',
          pdf_mevcut: false,
          kaynak: 'e-Arşiv bağlantı (PayTR P1798624444079135041312109386 tekilleştirildi)',
        },
      ],
    },
    nowMs + 1000
  );
  assert.equal(upgradeRes.inserted, 0);
  assert.equal(upgradeRes.updated, 1);

  // 4. Re-ingesting the daily PayTR record after official upgrade must skip without duplicating!
  const dupRes = await ingestInvoicesPayload(
    db,
    {
      tarih: '2026-12-30',
      rapor_tarihi: '2026-12-31',
      sarj_kayitlari: [
        {
          tarih: '2026-12-30',
          saglayici: 'B-Force (Başer Otomotiv)',
          fatura_no: 'P1798624444079135041312109386',
          kwh: 21.234,
          tutar_tl: 186.65,
          tur: 'sarj',
          pdf_mevcut: false,
          kaynak: 'PayTR',
        },
      ],
    },
    nowMs + 2000
  );
  assert.equal(dupRes.inserted, 0);
  assert.equal(dupRes.updated, 0);
  assert.equal(dupRes.skipped, 1);
  assert.equal(dupRes.emptyValidReport, true);

  // 5. Add older invoices for 180d vs 365d rolling windows
  await ingestInvoicesPayload(
    db,
    {
      sarj_kayitlari: [
        { tarih: '2026-08-15', saglayici: 'Trugo', fatura_no: 'TR-180D', kwh: 40, tutar_tl: 480, tur: 'sarj' },
        { tarih: '2026-03-10', saglayici: 'ZES', fatura_no: 'ZES-365D', kwh: 30, tutar_tl: 420, tur: 'sarj' },
        { tarih: '2025-11-01', saglayici: 'Zeplin', fatura_no: 'ZP-OLD', kwh: 20, tutar_tl: 100, tur: 'sarj' },
      ],
    },
    nowMs + 3000
  );

  const p7 = await getCostOverview(db, 7, nowMs);
  const p180 = await getCostOverview(db, 180, nowMs);
  const p365 = await getCostOverview(db, 365, nowMs);
  const pAll = await getCostOverview(db, 3650, nowMs);

  assert.equal(p7.invoices.filter((i) => i.chargedDate === '2026-12-30').length, 1);
  assert.equal(p7.invoices.find((i) => i.chargedDate === '2026-12-30')?.invoiceNo, 'BEA2026000014999');
  assert.equal(p7.period.totalTry, 186.65);
  assert.equal(p180.period.totalTry, 666.65);
  assert.equal(p365.period.totalTry, 1086.65);
  assert.equal(pAll.period.totalTry, 1186.65);

  db.close();
});


