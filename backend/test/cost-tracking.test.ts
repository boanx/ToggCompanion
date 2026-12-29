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

  const day28 = overview.daily.find((d) => d.date === '2026-12-28');
  assert.ok(day28);
  assert.equal(day28.distanceKm, 700);
  assert.equal(day28.consumedKwh, 10);
  assert.equal(day28.kwhSource, 'trips');
  assert.ok(day28.estimatedCostTry > 0);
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
