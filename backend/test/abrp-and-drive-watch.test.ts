import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

import { LocalSqliteD1Database } from '../src/db/sqlite-d1-adapter.ts';
import {
  buildAbrpTlmPayload,
  inspectAbrpStatus,
  maybePushSampleToAbrp,
} from '../src/integrations/abrp-sender.ts';
import {
  DRIVING_POLL_INTERVAL_MS,
  MANUAL_DRIVE_WATCH_TTL_MS,
  PARKED_POLL_INTERVAL_MS,
  runScheduledPollTick,
} from '../src/polling/polling-engine.ts';
import { handleFetch } from '../src/index.ts';
import type { Env, TelemetryProvider, TelemetrySample } from '../src/types.ts';

const __dirname = dirname(fileURLToPath(import.meta.url));
const MIGRATION_PATHS = [
  join(__dirname, '..', 'migrations', '0001_init.sql'),
  join(__dirname, '..', 'migrations', '0002_live_oauth_session.sql'),
  join(__dirname, '..', 'migrations', '0003_live_vehicle_snapshot.sql'),
  join(__dirname, '..', 'migrations', '0004_live_vehicle_config.sql'),
  join(__dirname, '..', 'migrations', '0005_live_trip_tracking.sql'),
  join(__dirname, '..', 'migrations', '0006_cloud_abrp_and_drive_watch.sql'),
  join(__dirname, '..', 'migrations', '0007_charging_costs.sql'),
  join(__dirname, '..', 'migrations', '0008_weekly_efficiency_curve.sql'),
];

const API_TOKEN = 'test-api-token-123456';

function createDb(): LocalSqliteD1Database {
  const db = new LocalSqliteD1Database(':memory:');
  for (const p of MIGRATION_PATHS) {
    db.applyMigrationFile(p);
  }
  return db;
}

function makeSample(overrides: Partial<TelemetrySample> = {}): TelemetrySample {
  return {
    vehicleMeasuredAtMs: Date.UTC(2026, 11, 24, 12, 0, 0),
    powerState: 'UNKNOWN',
    isReadyToDrive: null,
    speedKmh: null,
    odometerKm: 6700.0,
    latitude: 41.02,
    longitude: 29.03,
    batterySoc: 78,
    batterySocRaw: 78,
    batteryCapacityKwh: 88.5,
    batteryEnergyKwh: 69.03,
    estimatedRangeKm: 340,
    isCharging: false,
    chargePowerKw: null,
    lowVoltageSoc: 98,
    isLocked: true,
    outsideTempC: 10.5,
    cabinTempC: 21.0,
    setpointTempC: null,
    hvacActive: null,
    hvacAuto: null,
    fanSpeed: null,
    lastCompletedTrip: null,
    tripCounters: null,
    ...overrides,
  };
}

function makeAuthHeaders(): Record<string, string> {
  return {
    authorization: `Bearer ${API_TOKEN}`,
    'content-type': 'application/json',
  };
}

describe('Cloud ABRP Payload Builder (ported AbrpClientTest invariants)', () => {
  it('omits odometer when missing or zero', () => {
    const tlm = buildAbrpTlmPayload(makeSample({ odometerKm: 0 }), 88.5);
    assert.ok(tlm);
    assert.equal('odometer' in tlm, false);
    const tlmNull = buildAbrpTlmPayload(makeSample({ odometerKm: null }), 88.5);
    assert.ok(tlmNull);
    assert.equal('odometer' in tlmNull, false);
  });

  it('sends battery, soe, and strictly myTrip consumption', () => {
    const tlm = buildAbrpTlmPayload(
      makeSample({
        batterySoc: 80,
        batterySocRaw: 80,
        isCharging: true,
        chargePowerKw: 11.2,
        tripCounters: {
          myTrip: {
            tripId: null,
            endedAtMs: null,
            durationMinutes: 60,
            distanceKm: 50,
            averageConsumptionKwhPer100Km: 17.2,
          },
          currentTrip: {
            tripId: null,
            endedAtMs: null,
            durationMinutes: 20,
            distanceKm: 10,
            averageConsumptionKwhPer100Km: 12.0,
          },
        },
      }),
      88.5
    );
    assert.ok(tlm);
    assert.equal(tlm.soc, 80);
    assert.equal(tlm.consumption, 17.2);
    assert.equal(tlm.soe, 70.8);
    assert.equal(tlm.is_charging, 1);
    assert.equal(tlm.power, -11.2);
  });

  it('does not fall back to currentTrip when myTrip is missing', () => {
    const tlm = buildAbrpTlmPayload(
      makeSample({
        tripCounters: {
          currentTrip: {
            tripId: null,
            endedAtMs: null,
            durationMinutes: 20,
            distanceKm: 10,
            averageConsumptionKwhPer100Km: 12.0,
          },
        },
      }),
      88.5
    );
    assert.ok(tlm);
    assert.equal('consumption' in tlm, false);
  });

  it('does not emit consumption when myTrip distance is zero', () => {
    const tlm = buildAbrpTlmPayload(
      makeSample({
        tripCounters: {
          myTrip: {
            tripId: null,
            endedAtMs: null,
            durationMinutes: 0,
            distanceKm: 0,
            averageConsumptionKwhPer100Km: 17.2,
          },
        },
      }),
      88.5
    );
    assert.ok(tlm);
    assert.equal('consumption' in tlm, false);
  });

  it('omits ext_temp when missing without dropping coordinates', () => {
    const tlm = buildAbrpTlmPayload(
      makeSample({ outsideTempC: null, latitude: 41.02, longitude: 29.03 }),
      88.5
    );
    assert.ok(tlm);
    assert.equal('ext_temp' in tlm, false);
    assert.equal(tlm.lat, 41.02);
    assert.equal(tlm.lon, 29.03);
  });
});

describe('Drive Watch (1-min timer) & Cloud ABRP End-to-End', () => {
  it('reduces poll timer to 1 min on manual/bluetooth watch without recording DRIVING or trips when stationary', async () => {
    const db = createDb();
    const baseNow = Date.now();
    const livePayload = (measuredMs: number, odometerM: number) =>
      JSON.stringify({
        data: {
          timestamp: measuredMs,
          telemetry: {
            odometerStatus: {
              producedOn: measuredMs,
              odometerStatusContent: {
                odometerValue: odometerM,
                outsideTemp: { outsideTempValue: 10 },
                insideTemp: { insideTempValue: 21 },
              },
            },
            battery: {
              producedOn: measuredMs,
              content: { stateOfCharge: 78, remainingRange: 340, chargeMode: 'CHRGMODE_STANDBY' },
            },
          },
        },
      });
    const fakeJwt = `${Buffer.from('{"alg":"RS256"}').toString('base64url')}.${Buffer.from(
      JSON.stringify({ sub: 'owner-1', exp: Math.floor(baseNow / 1000) + 3600 })
    ).toString('base64url')}.sig`;
    const mockFetch = (async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.includes('openid-connect/token')) {
        return new Response(
          JSON.stringify({ access_token: fakeJwt, refresh_token: 'rt-new-12345678901234567890' }),
          { status: 200, headers: { 'content-type': 'application/json' } }
        );
      }
      return new Response(livePayload(baseNow, 6_700_000), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      });
    }) as typeof fetch;

    const env: Env = {
      DB: db,
      TRIP_API_TOKEN: API_TOKEN,
      TELEMETRY_PROVIDER: 'live',
      TOGG_VIN: 'NL1T10F0000123456',
      TOGG_REFRESH_TOKEN: 'rt-seed-12345678901234567890',
    };

    // Activate manual Sürüş Aktif via API (stationary vehicle)
    const watchRes = await handleFetch(
      new Request('https://example.workers.dev/api/v1/drive-watch', {
        method: 'POST',
        headers: makeAuthHeaders(),
        body: JSON.stringify({ active: true, source: 'manual' }),
      }),
      env,
      mockFetch
    );
    assert.equal(watchRes.status, 200);
    const watchJson = (await watchRes.json()) as {
      drivingState: string;
      nextPollAtMs: number;
      driveWatch: { active: boolean; source: string; effectivePollIntervalMs: number };
    };
    assert.equal(watchJson.drivingState, 'PARKED');
    assert.equal(watchJson.driveWatch.active, true);
    assert.equal(watchJson.driveWatch.source, 'manual');
    assert.equal(watchJson.driveWatch.effectivePollIntervalMs, DRIVING_POLL_INTERVAL_MS);

    // Poll 1 minute later with unchanged odometer -> stays PARKED, 1-min cadence, 0 trips!
    const t1Now = watchJson.nextPollAtMs + 1_000;
    const stateRow = await db
      .prepare('SELECT id FROM poller_state LIMIT 1')
      .first<{ id: string }>();
    assert.ok(stateRow);
    const stationaryProvider: TelemetryProvider = {
      sourceKey: stateRow.id,
      providerKind: 'live',
      pollSample: async () => makeSample({ vehicleMeasuredAtMs: t1Now, odometerKm: 6700.0 }),
    };
    const t1 = await runScheduledPollTick(db, stationaryProvider, { nowMs: t1Now, env });
    assert.equal(t1.drivingState, 'PARKED');
    assert.equal(t1.nextPollAtMs, t1Now + DRIVING_POLL_INTERVAL_MS);
    assert.equal(t1.recordedTripId, null);

    // Bluetooth disconnect MUST NOT cancel an active manual override
    const btOff = await handleFetch(
      new Request('https://example.workers.dev/api/v1/drive-watch', {
        method: 'POST',
        headers: makeAuthHeaders(),
        body: JSON.stringify({ active: false, source: 'bluetooth' }),
      }),
      env,
      mockFetch
    );
    const btOffJson = (await btOff.json()) as { driveWatch: { active: boolean; source: string } };
    assert.equal(btOffJson.driveWatch.active, true);
    assert.equal(btOffJson.driveWatch.source, 'manual');

    // After 30 minutes without movement, watch expires cleanly back to 5-min parked interval
    const tExpiredNow = baseNow + MANUAL_DRIVE_WATCH_TTL_MS + 120_000;
    const tExp = await runScheduledPollTick(
      db,
      {
        sourceKey: stateRow.id,
        providerKind: 'live',
        pollSample: async () => makeSample({ vehicleMeasuredAtMs: tExpiredNow, odometerKm: 6700.0 }),
      },
      { nowMs: tExpiredNow, env }
    );
    assert.equal(tExp.drivingState, 'PARKED');
    assert.equal(tExp.nextPollAtMs, tExpiredNow + PARKED_POLL_INTERVAL_MS);

    const cnt = await db.prepare('SELECT COUNT(*) AS cnt FROM trips').first<{ cnt: number }>();
    assert.equal(cnt?.cnt, 0);
  });

  it('pushes fresh packets to ABRP, skips stale duplicates, supports send-now, and auto-clears watch when drive parks', async () => {
    const db = createDb();
    const abrpRequests: string[] = [];
    const mockFetch = (async (input: RequestInfo | URL) => {
      abrpRequests.push(String(input));
      return new Response(JSON.stringify({ status: 'ok' }), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      });
    }) as typeof fetch;

    const env: Env = {
      DB: db,
      TRIP_API_TOKEN: API_TOKEN,
      TELEMETRY_PROVIDER: 'synthetic',
    };

    // Save cloud ABRP config
    const cfgRes = await handleFetch(
      new Request('https://example.workers.dev/api/v1/abrp', {
        method: 'POST',
        headers: makeAuthHeaders(),
        body: JSON.stringify({ enabled: true, token: 'abrp-secret-token-9999', capacityKwh: 88.5 }),
      }),
      env,
      mockFetch
    );
    assert.equal(cfgRes.status, 200);
    const cfgJson = (await cfgRes.json()) as { abrp: { enabled: boolean; maskedToken: string } };
    assert.equal(cfgJson.abrp.enabled, true);
    assert.equal(cfgJson.abrp.maskedToken, '••••9999');
    assert.equal(JSON.stringify(cfgJson).includes('abrp-secret-token-9999'), false);

    // Enable manual drive watch + seed parked baseline
    const t0 = Date.UTC(2026, 11, 24, 13, 0, 0);
    let currentSample = makeSample({ vehicleMeasuredAtMs: t0, odometerKm: 6700.0, batterySocRaw: 80 });
    const provider: TelemetryProvider = {
      sourceKey: 'synthetic-abrp',
      providerKind: 'synthetic',
      pollSample: async () => currentSample,
    };

    const baseline = await runScheduledPollTick(db, provider, { nowMs: t0, env, fetchFn: mockFetch });
    assert.equal(baseline.drivingState, 'PARKED');
    assert.equal(abrpRequests.length, 1);

    // Duplicate sleeping packet -> must NOT re-push to ABRP
    const stale = await runScheduledPollTick(db, provider, {
      nowMs: t0 + 6 * 60_000,
      env,
      fetchFn: mockFetch,
    });
    assert.equal(stale.outcome, 'POLLED_STALE_OR_DELAYED');
    assert.equal(abrpRequests.length, 1);

    // Force push via maybePushSampleToAbrp(force: true)
    const forced = await maybePushSampleToAbrp(db, env, currentSample, {
      nowMs: t0 + 6 * 60_000,
      force: true,
      fetchFn: mockFetch,
    });
    assert.equal(forced.pushed, true);
    assert.equal(abrpRequests.length, 2);

    // Arm watch manually (resetting next_poll_at_ms to 0 just like setDriveWatchMode does)
    await db
      .prepare(
        'UPDATE poller_state SET fast_poll_until_ms = ?, fast_poll_source = ?, next_poll_at_ms = 0 WHERE id = ?'
      )
      .bind(t0 + 40 * 60_000, 'manual', provider.sourceKey)
      .run();

    const tMove = t0 + 7 * 60_000;
    currentSample = makeSample({ vehicleMeasuredAtMs: tMove, odometerKm: 6702.5, batterySocRaw: 79 });
    const driving = await runScheduledPollTick(db, provider, {
      nowMs: tMove,
      env,
      fetchFn: mockFetch,
    });
    assert.equal(driving.drivingState, 'DRIVING');
    assert.equal(driving.nextPollAtMs, tMove + DRIVING_POLL_INTERVAL_MS);
    assert.equal(abrpRequests.length, 3);

    // Stationary 5 minutes later -> PARKED and fast_poll_until_ms auto-cleared -> 5 min interval
    const tPark = tMove + 5 * 60_000;
    currentSample = makeSample({ vehicleMeasuredAtMs: tPark, odometerKm: 6702.5, batterySocRaw: 79 });
    const parked = await runScheduledPollTick(db, provider, {
      nowMs: tPark,
      env,
      fetchFn: mockFetch,
    });
    assert.equal(parked.drivingState, 'PARKED');
    assert.equal(parked.nextPollAtMs, tPark + PARKED_POLL_INTERVAL_MS);

    const stateAfter = await db
      .prepare('SELECT fast_poll_until_ms, fast_poll_source FROM poller_state WHERE id = ?')
      .bind(provider.sourceKey)
      .first<{ fast_poll_until_ms: number; fast_poll_source: string | null }>();
    assert.equal(stateAfter?.fast_poll_until_ms, 0);
    assert.equal(stateAfter?.fast_poll_source, null);

    const status = await inspectAbrpStatus(db, env);
    assert.equal(status.lastStatus, 'OK');
    assert.equal(status.lastError, null);
  });

  it('uses 1-minute cadence while charging even when PARKED and watch is inactive', async () => {
    const db = createDb();
    const env: Env = { DB: db, TRIP_API_TOKEN: API_TOKEN, TELEMETRY_PROVIDER: 'synthetic' };
    const t0 = Date.UTC(2026, 11, 24, 14, 0, 0);
    const provider: TelemetryProvider = {
      sourceKey: 'synthetic-charge',
      providerKind: 'synthetic',
      pollSample: async () =>
        makeSample({
          vehicleMeasuredAtMs: t0,
          odometerKm: 6702.5,
          isCharging: true,
          chargePowerKw: 120.5,
        }),
    };
    const res = await runScheduledPollTick(db, provider, { nowMs: t0, env });
    assert.equal(res.drivingState, 'PARKED');
    assert.equal(res.nextPollAtMs, t0 + DRIVING_POLL_INTERVAL_MS);
  });

  it('does not fail Togg polling when ABRP returns HTTP 500', async () => {
    const db = createDb();
    const failingFetch = (async () => new Response('boom', { status: 500 })) as typeof fetch;
    const env: Env = {
      DB: db,
      TRIP_API_TOKEN: API_TOKEN,
      TELEMETRY_PROVIDER: 'synthetic',
      ABRP_TOKEN: 'env-abrp-tok-1234',
    };
    const t0 = Date.UTC(2026, 11, 24, 15, 0, 0);
    const provider: TelemetryProvider = {
      sourceKey: 'synthetic-abrp-err',
      providerKind: 'synthetic',
      pollSample: async () => makeSample({ vehicleMeasuredAtMs: t0, odometerKm: 6705.0 }),
    };
    const res = await runScheduledPollTick(db, provider, {
      nowMs: t0,
      env,
      fetchFn: failingFetch,
    });
    assert.equal(res.outcome, 'POLLED_PARKED');
    const st = await inspectAbrpStatus(db, env);
    assert.equal(st.lastStatus, 'ERROR');
    assert.equal(st.lastError, 'HTTP_500');
  });
});
