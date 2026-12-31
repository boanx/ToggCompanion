import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { LocalSqliteD1Database } from '../src/db/sqlite-d1-adapter.ts';
import {
  parseToggTimestampMs,
  parseToggVehicleInfoSample,
  TelemetryParseError,
} from '../src/providers/togg-cloud-parser.ts';
import {
  LiveSecretsMissingError,
  LiveToggCloudTelemetryProvider,
  ToggCloudHttpError,
  inspectLiveSecrets,
} from '../src/providers/live-telemetry-provider.ts';
import {
  DRIVING_POLL_INTERVAL_MS,
  PARKED_POLL_INTERVAL_MS,
  listStoredTrips,
  loadHistoricalCalibrationFeatures,
  repairHistoricalMissingTelemetryTrips,
  runScheduledPollTick,
} from '../src/polling/polling-engine.ts';
import { handleFetch, handleScheduled } from '../src/index.ts';
import type { Env } from '../src/types.ts';

const __dirname = dirname(fileURLToPath(import.meta.url));
const migrationPaths = [
  join(__dirname, '..', 'migrations', '0001_init.sql'),
  join(__dirname, '..', 'migrations', '0002_live_oauth_session.sql'),
  join(__dirname, '..', 'migrations', '0003_live_vehicle_snapshot.sql'),
  join(__dirname, '..', 'migrations', '0004_live_vehicle_config.sql'),
  join(__dirname, '..', 'migrations', '0005_live_trip_tracking.sql'),
  join(__dirname, '..', 'migrations', '0006_cloud_abrp_and_drive_watch.sql'),
  join(__dirname, '..', 'migrations', '0007_charging_costs.sql'),
  join(__dirname, '..', 'migrations', '0008_weekly_efficiency_curve.sql'),
];

function createMigratedDb(): LocalSqliteD1Database {
  const db = new LocalSqliteD1Database(':memory:');
  for (const file of migrationPaths) {
    db.applyMigrationFile(file);
  }
  return db;
}

function makeFakeJwt(expSec: number): string {
  const header = Buffer.from(JSON.stringify({ alg: 'RS256', typ: 'JWT' })).toString('base64url');
  const payload = Buffer.from(JSON.stringify({ sub: 'owner-1', exp: expSec })).toString('base64url');
  return `${header}.${payload}.sig`;
}

describe('Togg Cloud VehicleInfo Read-Only Parser', () => {
  it('parses nested real Togg DeviceInformationResponse fields without fabricating missing HVAC', () => {
    const payload = JSON.stringify({
      data: {
        timestamp: '2026-10-01T10:15:30Z',
        telemetry: {
          updatedOn: '2026-10-01T12:00:00Z',
          vehicleStatus: { content: { vehicleStat: { vehicleStatusValueEnum: 'LOCKED' } } },
          battery: { content: { batteryStateOfCharge: { batteryStateOfChargeValue: 74 } } },
          vehicleRange: { content: { range: { estimatedRange: 342 } } },
          batteryPowerStatus: {
            batteryPowerStatusContent: { lowVoltageStateOfCharge: { lowVoltageStateOfChargeValue: 96 } },
          },
          obcState: { content: { chargeMode: { chargeModeEnumValue: 'NO_CHARGE' } } },
          odometerStatus: {
            odometerStatusContent: {
              odometer: { odometerValue: 16387900 },
              outsideTemp: { outsideTempValue: 12.5 },
              insideTemp: { insideTempValue: 20.0 },
            },
          },
          location: {
            content: {
              latitude: { latitudeValue: 41.0082 },
              longitude: { longitudeValue: 28.9784 },
            },
          },
        },
        lastTripInfo: {
          currentTrip: {
            distance: 14200,
            duration: { hours: 0, minutes: 21 },
            avgConsumptions: 168,
            avgSpeed: 41,
          },
          myTrip: {
            distance: 285000,
            duration: { hours: 5, minutes: 30 },
            avgConsumptions: 185,
          },
        },
      },
    });

    const sample = parseToggVehicleInfoSample(payload);
    assert.equal(sample.vehicleMeasuredAtMs, Date.parse('2026-10-01T10:15:30Z'));
    assert.equal(sample.powerState, 'PARKED');
    assert.equal(sample.isReadyToDrive, false);
    assert.equal(sample.odometerKm, 16387.9);
    assert.equal(sample.outsideTempC, 12.5);
    assert.equal(sample.cabinTempC, 20.0);
    // Missing HVAC fields MUST remain null — never coerced to false/off!
    assert.equal(sample.setpointTempC, null);
    assert.equal(sample.hvacActive, null);
    assert.equal(sample.hvacAuto, null);
    assert.equal(sample.fanSpeed, null);
    // Read-only health/lock snapshot fields parsed accurately
    assert.equal(sample.batterySoc, 74);
    assert.equal(sample.estimatedRangeKm, 342);
    assert.equal(sample.lowVoltageSoc, 96);
    assert.equal(sample.isCharging, false);
    assert.equal(sample.chargePowerKw, null);
    assert.equal(sample.isLocked, true);

    // Completed trip comes strictly from currentTrip (NOT myTrip!), with odometer-anchored dedup ID
    assert.ok(sample.lastCompletedTrip !== null);
    assert.equal(sample.lastCompletedTrip?.distanceKm, 14.2);
    assert.equal(sample.lastCompletedTrip?.durationMinutes, 21);
    assert.equal(sample.lastCompletedTrip?.averageConsumptionKwhPer100Km, 16.8);
    assert.match(sample.lastCompletedTrip?.tripId ?? '', /^odo-81940-14\.20-21-16\.8$/);
  });

  it('parses Turkish sync dates, ignores updatedOn, preserves READY at 0 km/h, and suppresses mid-drive currentTrip', () => {
    assert.equal(
      parseToggTimestampMs('30 Eylül 2026 - 15:50'),
      Date.UTC(2026, 8, 30, 12, 50, 0)
    );
    assert.equal(
      parseToggTimestampMs('30.09.2026 15:50'),
      Date.UTC(2026, 8, 30, 12, 50, 0)
    );

    // Payload with ONLY updatedOn (no vehicle measurement timestamp) must reject rather than fabricate nowMs
    assert.throws(
      () =>
        parseToggVehicleInfoSample(
          JSON.stringify({ data: { telemetry: { updatedOn: '2026-10-01T10:15:30Z' } } })
        ),
      (err: unknown) => err instanceof TelemetryParseError && err.code === 'MISSING_VEHICLE_TIMESTAMP'
    );

    // Traffic light stop: READY with speed 0 must stay DRIVING and NOT emit incomplete currentTrip
    const drivingSample = parseToggVehicleInfoSample(
      JSON.stringify({
        data: {
          dateFormat: '30 Eylül 2026 - 15:50',
          telemetry: {
            vehicleStatus: { vehicleStatusValueEnum: 'READY' },
            vehicleSpeed: 0,
            odometerStatus: { odometerStatusContent: { odometer: { odometerValue: 16390000 } } },
          },
          lastTripInfo: {
            currentTrip: {
              distance: 4500,
              duration: { hours: 0, minutes: 8 },
              avgConsumptions: 175,
            },
          },
        },
      })
    );
    assert.equal(drivingSample.isReadyToDrive, true);
    assert.equal(drivingSample.powerState, 'DRIVING');
    assert.equal(drivingSample.speedKmh, 0);
    assert.equal(drivingSample.lastCompletedTrip, null);

    // Cumulative / never-reset counter (real T10F payload: 6,637.92 km / 193h 48m at 6,667.488 km odometer)
    // must be rejected from single-trip slots while kept in tripCounters for delta computation.
    const cumulativeSample = parseToggVehicleInfoSample(
      JSON.stringify({
        data: {
          timestamp: '2026-12-24T06:03:14Z',
          telemetry: {
            obcState: { content: { chargeMode: { chargeModeEnumValue: 'CHRGMODE_STANDBY' } } },
            battery: { content: { batteryStateOfCharge: { batteryStateOfChargeValue: 81 } } },
            vehicleRange: { content: { range: { estimatedRange: 367 } } },
            odometerStatus: {
              odometerStatusContent: {
                odometer: { odometerValue: 6_667_488 },
                outsideTemp: { outsideTempValue: 3.98 },
                insideTemp: { insideTempValue: 25 },
              },
            },
          },
          lastTripInfo: {
            currentTrip: {
              distance: 6_637_920,
              duration: { hours: 193, minutes: 48 },
              avgConsumptions: 240,
            },
          },
        },
      })
    );
    assert.equal(cumulativeSample.lastCompletedTrip, null);
    assert.equal(cumulativeSample.reportedCurrentTrip, null);
    assert.equal(cumulativeSample.tripCounters?.currentTrip?.distanceKm, 6637.92);
    assert.equal(cumulativeSample.tripCounters?.currentTrip?.durationMinutes, 11628);
    assert.equal(cumulativeSample.tripCounters?.currentTrip?.averageConsumptionKwhPer100Km, 24);
  });
});

describe('LiveToggCloudTelemetryProvider — Secrets, OAuth Rotation & Read-Only Polling', () => {
  it('inspects missing secrets safely and reschedules LIVE_SECRETS_MISSING in 1 minute without failure backoff', async () => {
    const db = createMigratedDb();
    const env: Env = { DB: db, TRIP_API_TOKEN: 'secret-readonly-token-1234', TELEMETRY_PROVIDER: 'live' };

    const check = inspectLiveSecrets(env);
    assert.equal(check.configured, false);
    assert.deepEqual(check.missingSecrets, ['TOGG_VIN', 'TOGG_REFRESH_TOKEN']);

    const provider = new LiveToggCloudTelemetryProvider(db, env);
    await assert.rejects(() => provider.pollSample({ nowMs: 1_700_000_000_000, timeoutMs: 2_000 }), LiveSecretsMissingError);

    const t0 = 1_700_000_000_000;
    const tick = await runScheduledPollTick(db, provider, { nowMs: t0, timeoutMs: 2_000 });
    assert.equal(tick.outcome, 'ERROR_BACKOFF');
    assert.equal(tick.nextPollAtMs, t0 + DRIVING_POLL_INTERVAL_MS);

    const statusRes = await handleFetch(
      new Request('https://worker.example/api/v1/status', {
        headers: { authorization: 'Bearer secret-readonly-token-1234' },
      }),
      env
    );
    assert.equal(statusRes.status, 200);
    const statusJson = (await statusRes.json()) as {
      providerKind: string;
      liveSecretsConfigured: boolean;
      missingSecrets: string[];
    };
    assert.equal(statusJson.providerKind, 'live');
    assert.equal(statusJson.liveSecretsConfigured, false);
    assert.deepEqual(statusJson.missingSecrets, ['TOGG_VIN', 'TOGG_REFRESH_TOKEN']);

    db.close();
  });

  it('rotates OAuth refresh tokens in D1, handles 401 refresh retry vs VIN permission denial, deduplicates parked refreshes, and records live trips', async () => {
    const db = createMigratedDb();
    const realVin = 'NL1T10F0000123456';
    const baseTimeMs = Date.UTC(2026, 9, 10, 9, 0, 0);

    let oauthCalls = 0;
    let vehicleCalls = 0;
    const seenUrls: string[] = [];
    const seenRefreshTokens: string[] = [];

    const mockFetch: typeof fetch = async (input, init) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      seenUrls.push(url);

      if (url.includes('/openid-connect/token')) {
        oauthCalls += 1;
        const bodyParams = new URLSearchParams(String(init?.body ?? ''));
        seenRefreshTokens.push(bodyParams.get('refresh_token') ?? '');
        const expSec = Math.floor((baseTimeMs + 30 * 60_000) / 1000);
        return new Response(
          JSON.stringify({
            access_token: makeFakeJwt(expSec),
            refresh_token: `rotated-refresh-${oauthCalls}`,
            expires_in: 1800,
          }),
          { status: 200, headers: { 'content-type': 'application/json' } }
        );
      }

      if (url.includes('/VehicleInfo')) {
        vehicleCalls += 1;
        assert.equal(init?.method, 'GET');

        // Call 1: DRIVING
        if (vehicleCalls === 1) {
          return new Response(
            JSON.stringify({
              data: {
                timestamp: baseTimeMs,
                telemetry: {
                  vehicleStatus: { vehicleStatusValueEnum: 'READY' },
                  vehicleSpeed: 54,
                  odometerStatus: {
                    odometerStatusContent: {
                      odometer: { odometerValue: 20100000 },
                      outsideTemp: { outsideTempValue: 14.0 },
                      insideTemp: { insideTempValue: 16.0 },
                    },
                  },
                },
                lastTripInfo: {
                  currentTrip: { distance: 1200, duration: { hours: 0, minutes: 2 }, avgConsumptions: 180 },
                },
              },
            }),
            { status: 200 }
          );
        }

        // Call 2: simulate expired token 401 -> must refresh once and retry!
        if (vehicleCalls === 2) {
          return new Response(JSON.stringify({ message: 'Token expired' }), { status: 401 });
        }

        // Call 3 (retry after refresh): PARKED with completed currentTrip
        if (vehicleCalls === 3) {
          return new Response(
            JSON.stringify({
              data: {
                timestamp: baseTimeMs + 10 * 60_000,
                telemetry: {
                  vehicleStatus: {
                    vehicleStatusValueEnum: 'LOCKED',
                    vStat: 'NOT_READY',
                  },
                  battery: { batteryStateOfChargeValue: 68 },
                  vehicleRange: { estimatedRange: 315 },
                  batteryPowerStatus: { lowVoltageStateOfChargeValue: 95 },
                  obcState: { chargeModeEnumValue: 'NO_CHARGE' },
                  odometerStatus: {
                    odometerStatusContent: {
                      odometer: { odometerValue: 20108500 },
                      outsideTemp: { outsideTempValue: 14.5 },
                      insideTemp: { insideTempValue: 21.0 },
                    },
                  },
                },
                lastTripInfo: {
                  currentTrip: { distance: 8500, duration: { hours: 0, minutes: 10 }, avgConsumptions: 172 },
                },
              },
            }),
            { status: 200 }
          );
        }

        // Call 4: still PARKED 15 minutes later with newer root timestamp (e.g., door unlocked) & SAME currentTrip
        return new Response(
          JSON.stringify({
            data: {
              timestamp: baseTimeMs + 25 * 60_000,
              telemetry: {
                vehicleStatus: { vehicleStatusValueEnum: 'NOT_READY' },
                odometerStatus: {
                  odometerStatusContent: {
                    odometer: { odometerValue: 20108500 },
                    outsideTemp: { outsideTempValue: 15.0 },
                    insideTemp: { insideTempValue: 20.5 },
                  },
                },
              },
              lastTripInfo: {
                currentTrip: { distance: 8500, duration: { hours: 0, minutes: 10 }, avgConsumptions: 172 },
              },
            },
          }),
          { status: 200 }
        );
      }

      return new Response('Not Found', { status: 404 });
    };

    const env: Env = {
      DB: db,
      TELEMETRY_PROVIDER: 'live',
      TOGG_VIN: realVin,
      TOGG_REFRESH_TOKEN: 'initial-seed-refresh',
    };
    const provider = new LiveToggCloudTelemetryProvider(db, env, mockFetch);

    // Raw VIN must NOT appear in sourceKey
    assert.ok(!provider.sourceKey.includes(realVin));
    assert.match(provider.sourceKey, /^togg-live-[0-9a-f]{16}$/);

    // Tick 1: DRIVING -> schedules next poll in 1 min
    const tick1 = await runScheduledPollTick(db, provider, { nowMs: baseTimeMs + 1_000 });
    assert.equal(tick1.outcome, 'POLLED_DRIVING');
    assert.equal(tick1.nextPollAtMs, baseTimeMs + 1_000 + DRIVING_POLL_INTERVAL_MS);
    assert.equal(oauthCalls, 1);
    assert.deepEqual(seenRefreshTokens, ['initial-seed-refresh']);

    // Tick 2: gets 401 -> rotates using D1 cached 'rotated-refresh-1' -> retries -> PARKED + records trip!
    const tick2 = await runScheduledPollTick(db, provider, { nowMs: baseTimeMs + 10 * 60_000 + 1_000 });
    assert.equal(tick2.outcome, 'POLLED_PARKED');
    assert.equal(tick2.nextPollAtMs, baseTimeMs + 10 * 60_000 + 1_000 + PARKED_POLL_INTERVAL_MS);
    assert.notEqual(tick2.recordedTripId, null);
    assert.equal(oauthCalls, 2);
    assert.deepEqual(seenRefreshTokens, ['initial-seed-refresh', 'rotated-refresh-1']);

    // Tick 3: parked door-open refresh with newer timestamp -> MUST NOT create duplicate trip!
    const tick3 = await runScheduledPollTick(db, provider, { nowMs: baseTimeMs + 25 * 60_000 + 1_000 });
    assert.equal(tick3.outcome, 'POLLED_PARKED');
    assert.equal(tick3.recordedTripId, null);

    const trips = await listStoredTrips(db, 10);
    assert.equal(trips.length, 1);
    assert.equal(trips[0].distanceKm, 8.5);
    assert.equal(trips[0].durationMinutes, 10);
    assert.equal(trips[0].actualConsumptionKwhPer100Km, 17.2);
    // Live payload lacked HVAC setpoint/mode -> score honestly withheld
    assert.equal(trips[0].efficiencyScore, null);
    assert.equal(trips[0].dataStatusLabel, 'Klima verisi yetersiz');

    // Verify GET /api/v1/trips includes read-only latestVehicle snapshot in status
    const apiEnv: Env = {
      ...env,
      TRIP_API_TOKEN: 'secret-readonly-token-1234',
    };
    const tripsRes = await handleFetch(
      new Request('https://worker.example/api/v1/trips?limit=10', {
        headers: { authorization: 'Bearer secret-readonly-token-1234' },
      }),
      apiEnv
    );
    assert.equal(tripsRes.status, 200);
    const tripsJson = (await tripsRes.json()) as {
      status: {
        latestVehicle: {
          batterySoc: number | null;
          estimatedRangeKm: number | null;
          lowVoltageSoc: number | null;
          isLocked: boolean | null;
          isCharging: boolean | null;
          odometerKm: number | null;
        } | null;
      };
    };
    assert.ok(tripsJson.status.latestVehicle !== null);
    assert.equal(tripsJson.status.latestVehicle?.odometerKm, 20108.5);
    assert.equal(tripsJson.status.latestVehicle?.batterySoc, null); // Call 4 (latest tick) had no battery object -> never stale-filled!

    // Verify VIN permission denial on 401 does NOT loop token refresh & FriendVehicleInfo routing works
    let permOauthCalls = 0;
    const permMockFetch: typeof fetch = async (input) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      if (url.includes('/openid-connect/token')) {
        permOauthCalls += 1;
        return new Response(
          JSON.stringify({ access_token: makeFakeJwt(Math.floor(Date.now() / 1000) + 600), expires_in: 600 }),
          { status: 200 }
        );
      }
      assert.ok(url.includes('/FriendVehicleInfo') && url.includes('ownerId=owner-42'));
      return new Response(JSON.stringify({ error: "You don't have permission for this VIN" }), { status: 401 });
    };

    const friendProvider = new LiveToggCloudTelemetryProvider(
      db,
      {
        DB: db,
        TOGG_VIN: 'NL1T10F0000654321',
        TOGG_OWNER_ID: 'owner-42',
        TOGG_REFRESH_TOKEN: 'friend-refresh',
      },
      permMockFetch
    );
    await assert.rejects(
      () => friendProvider.pollSample({ nowMs: baseTimeMs, timeoutMs: 2_000 }),
      (err: unknown) => err instanceof ToggCloudHttpError && err.code === 'TOGG_VIN_PERMISSION_DENIED'
    );
    assert.equal(permOauthCalls, 1, 'VIN permission 401 must not trigger retry refresh loop');

    db.close();
  });

  it('provisions live vehicle config via POST /api/v1/config, polls from D1 without env secrets, and clears via DELETE /api/v1/config', async () => {
    const db = createMigratedDb();
    const realVin = 'NL1T10F0000778899';
    const token = 'secret-readonly-token-1234';
    const env: Env = {
      DB: db,
      TRIP_API_TOKEN: token,
      TELEMETRY_PROVIDER: 'live',
      POLL_TIMEOUT_MS: '5000',
    };

    // Unauthenticated POST rejected (401)
    const unauth = await handleFetch(
      new Request('https://worker.example/api/v1/config', {
        method: 'POST',
        headers: { 'content-type': 'application/json' },
        body: JSON.stringify({ vin: realVin, refreshToken: 'r'.repeat(32) }),
      }),
      env
    );
    assert.equal(unauth.status, 401);

    // Non-GET on /api/v1/trips still rejected (405)
    const wrongMethod = await handleFetch(
      new Request('https://worker.example/api/v1/trips', {
        method: 'POST',
        headers: { authorization: `Bearer ${token}` },
      }),
      env
    );
    assert.equal(wrongMethod.status, 405);

    // Demo VIN rejected (400)
    const demoVinRes = await handleFetch(
      new Request('https://worker.example/api/v1/config', {
        method: 'POST',
        headers: {
          authorization: `Bearer ${token}`,
          'content-type': 'application/json',
        },
        body: JSON.stringify({ vin: 'NL1CFB0P800100522', refreshToken: 'r'.repeat(32) }),
      }),
      env
    );
    assert.equal(demoVinRes.status, 400);

    // Valid config verified against mock Togg OAuth + VehicleInfo before persisting
    let oauthCalls = 0;
    const nowSec = Math.floor(Date.now() / 1000);
    const mockFetch: typeof fetch = async (input) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      if (url.includes('/openid-connect/token')) {
        oauthCalls += 1;
        return new Response(
          JSON.stringify({
            access_token: makeFakeJwt(nowSec + 1800),
            refresh_token: `app-rotated-refresh-${oauthCalls}`,
            expires_in: 1800,
          }),
          { status: 200, headers: { 'content-type': 'application/json' } }
        );
      }
      assert.ok(url.includes(`/VehicleInfo?vin=${realVin}`));
      return new Response(
        JSON.stringify({
          data: {
            timestamp: Date.now() - 5_000,
            telemetry: {
              vehicleStatus: { vehicleStatusValueEnum: 'LOCKED', vStat: 'NOT_READY' },
              battery: { batteryStateOfChargeValue: 81 },
              vehicleRange: { estimatedRange: 412 },
              batteryPowerStatus: { lowVoltageStateOfChargeValue: 94 },
              odometerStatus: {
                odometerStatusContent: {
                  odometer: { odometerValue: 12345000 },
                  outsideTemp: { outsideTempValue: 16.0 },
                  insideTemp: { insideTempValue: 21.0 },
                },
              },
            },
          },
        }),
        { status: 200, headers: { 'content-type': 'application/json' } }
      );
    };

    // Seed stale unconfigured row to ensure POST clears it
    await db
      .prepare(
        `INSERT OR REPLACE INTO poller_state
           (id, driving_state, next_poll_at_ms, lease_expires_at_ms, consecutive_failures, last_error_code, updated_at_ms)
         VALUES ('togg-live-unconfigured', 'UNKNOWN', 0, 0, 0, 'LIVE_SECRETS_MISSING', 1000)`
      )
      .run();

    const saveRes = await handleFetch(
      new Request('https://worker.example/api/v1/config', {
        method: 'POST',
        headers: {
          authorization: `Bearer ${token}`,
          'content-type': 'application/json',
        },
        body: JSON.stringify({
          vin: realVin.toLowerCase(),
          refreshToken: 'initial-app-refresh-token-123456',
        }),
      }),
      env,
      mockFetch
    );
    assert.equal(saveRes.status, 200);
    const saveJson = (await saveRes.json()) as {
      ok: boolean;
      configSource: string;
      maskedVin: string;
      latestVehicle: { batterySoc: number; estimatedRangeKm: number } | null;
    };
    assert.equal(saveJson.ok, true);
    assert.equal(saveJson.configSource, 'app');
    assert.equal(saveJson.maskedVin, 'NL1••••••••••8899');
    assert.equal(saveJson.latestVehicle?.batterySoc, 81);
    assert.equal(saveJson.latestVehicle?.estimatedRangeKm, 412);
    assert.equal(oauthCalls, 1, 'Warm cache from verification must be reused for immediate poll tick');

    // Rotated refresh token saved to live_vehicle_config
    const storedRow = await db
      .prepare('SELECT vin, refresh_token FROM live_vehicle_config WHERE id = 1')
      .first<{ vin: string; refresh_token: string }>();
    assert.equal(storedRow?.vin, realVin);
    assert.equal(storedRow?.refresh_token, 'app-rotated-refresh-1');

    // Stale unconfigured poller_state row removed
    const staleRow = await db
      .prepare(`SELECT id FROM poller_state WHERE id = 'togg-live-unconfigured'`)
      .first();
    assert.equal(staleRow, null);

    // GET /api/v1/status reflects app-configured state without exposing full VIN
    const statusRes = await handleFetch(
      new Request('https://worker.example/api/v1/status', {
        headers: { authorization: `Bearer ${token}` },
      }),
      env
    );
    assert.equal(statusRes.status, 200);
    const statusBody = await statusRes.text();
    assert.ok(!statusBody.includes(realVin), 'Full VIN must never leak in status response');
    const statusJson = JSON.parse(statusBody) as {
      liveSecretsConfigured: boolean;
      configSource: string;
      maskedVin: string;
    };
    assert.equal(statusJson.liveSecretsConfigured, true);
    assert.equal(statusJson.configSource, 'app');
    assert.equal(statusJson.maskedVin, 'NL1••••••••••8899');

    // Scheduled poll uses D1 config cleanly when no env secrets are set
    await handleScheduled({ scheduledTime: Date.now() + 60_000, cron: '* * * * *' }, env);

    // DELETE /api/v1/config clears stored credentials
    const delRes = await handleFetch(
      new Request('https://worker.example/api/v1/config', {
        method: 'DELETE',
        headers: { authorization: `Bearer ${token}` },
      }),
      env
    );
    assert.equal(delRes.status, 200);

    const afterStatus = (await (
      await handleFetch(
        new Request('https://worker.example/api/v1/status', {
          headers: { authorization: `Bearer ${token}` },
        }),
        env
      )
    ).json()) as { liveSecretsConfigured: boolean; configSource: string };
    assert.equal(afterStatus.liveSecretsConfigured, false);
    assert.equal(afterStatus.configSource, 'none');

    db.close();
  });

  it('detects DRIVING/PARKED via odometer delta without explicit readiness/speed, captures frozen-sleep trips, upgrades stopover continuations, and scores via thermal calibration after 12 live trips', async () => {
    const db = createMigratedDb();
    const baseMs = Date.UTC(2026, 11, 24, 6, 0, 0);

    let nextPayload: Record<string, unknown> = {};
    const mockFetch: typeof fetch = async (input) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      if (url.includes('/openid-connect/token')) {
        const expSec = Math.floor((baseMs + 3600_000) / 1000);
        return new Response(
          JSON.stringify({
            access_token: makeFakeJwt(expSec),
            refresh_token: 'live-sim-rotated',
            expires_in: 3600,
          }),
          { status: 200, headers: { 'content-type': 'application/json' } }
        );
      }
      return new Response(JSON.stringify(nextPayload), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      });
    };

    const makeVehicleInfo = (opts: {
      timestampMs: number;
      odometerMeters: number;
      outsideTempC: number;
      cabinTempC: number;
      tripDistanceMeters: number;
      tripMinutes: number;
      tripAvgConsRaw: number;
      chargeMode?: string;
      statusEnum?: string;
    }): Record<string, unknown> => ({
      data: {
        timestamp: opts.timestampMs,
        telemetry: {
          vehicleStatus: {
            content: {
              vehicleStat: { vehicleStatusValueEnum: opts.statusEnum ?? 'CLOSED' },
            },
          },
          obcState: {
            content: {
              chargeMode: { chargeModeEnumValue: opts.chargeMode ?? 'CHRGMODE_STANDBY' },
            },
          },
          battery: { content: { batteryStateOfCharge: { batteryStateOfChargeValue: 78 } } },
          vehicleRange: { content: { range: { estimatedRange: 350 } } },
          odometerStatus: {
            odometerStatusContent: {
              odometer: { odometerValue: opts.odometerMeters },
              outsideTemp: { outsideTempValue: opts.outsideTempC },
              insideTemp: { insideTempValue: opts.cabinTempC },
            },
          },
        },
        lastTripInfo: {
          currentTrip: {
            distance: opts.tripDistanceMeters,
            duration: { hours: 0, minutes: opts.tripMinutes, seconds: 0 },
            avgConsumptions: opts.tripAvgConsRaw,
          },
        },
      },
    });

    const env: Env = {
      DB: db,
      TRIP_API_TOKEN: 'secret-readonly-token-1234',
      TELEMETRY_PROVIDER: 'live',
      TOGG_VIN: 'NL1T10F0000998877',
      TOGG_REFRESH_TOKEN: 'live-sim-initial',
    };
    const provider = new LiveToggCloudTelemetryProvider(db, env, mockFetch);

    // Tick 1: Parked baseline with CHRGMODE_STANDBY + CLOSED + prior currentTrip (no readiness/speed)
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs,
      odometerMeters: 6_600_000,
      outsideTempC: 5.0,
      cabinTempC: 18.0,
      tripDistanceMeters: 12_000,
      tripMinutes: 20,
      tripAvgConsRaw: 175,
    });
    const t1 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 5_000 });
    assert.equal(t1.outcome, 'POLLED_PARKED');
    assert.equal(t1.drivingState, 'PARKED');
    assert.notEqual(t1.recordedTripId, null);

    const tripsRes1 = (await (
      await handleFetch(
        new Request('https://worker.example/api/v1/trips?limit=10', {
          headers: { authorization: 'Bearer secret-readonly-token-1234' },
        }),
        env
      )
    ).json()) as {
      status: {
        latestVehicle: { isCharging: boolean | null; isLocked: boolean | null; drivingState: string } | null;
      };
    };
    assert.equal(tripsRes1.status.latestVehicle?.isCharging, false);
    assert.equal(tripsRes1.status.latestVehicle?.isLocked, true);
    assert.equal(tripsRes1.status.latestVehicle?.drivingState, 'PARKED');

    // Tick 2: Repeat parked poll 5 min later with same currentTrip -> deduplicated
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs + 5 * 60_000,
      odometerMeters: 6_600_000,
      outsideTempC: 5.0,
      cabinTempC: 18.0,
      tripDistanceMeters: 12_000,
      tripMinutes: 20,
      tripAvgConsRaw: 175,
    });
    const t2 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 5 * 60_000 + 5_000 });
    assert.equal(t2.outcome, 'POLLED_PARKED');
    assert.equal(t2.recordedTripId, null);
    assert.equal((await listStoredTrips(db, 10)).length, 1);

    // Tick 3: Movement begins at 11 min (after Tick 2's 5-min parked interval) -> DRIVING (1-min cadence)
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs + 11 * 60_000,
      odometerMeters: 6_601_200,
      outsideTempC: 4.0,
      cabinTempC: 19.0,
      tripDistanceMeters: 1_200,
      tripMinutes: 1,
      tripAvgConsRaw: 182,
    });
    const t3 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 11 * 60_000 + 5_000 });
    assert.equal(t3.outcome, 'POLLED_DRIVING');
    assert.equal(t3.nextPollAtMs, baseMs + 11 * 60_000 + 5_000 + DRIVING_POLL_INTERVAL_MS);

    const obsAfterStart = await db
      .prepare('SELECT driving_state FROM telemetry_observations ORDER BY vehicle_measured_at_ms DESC LIMIT 1')
      .first<{ driving_state: string }>();
    assert.equal(obsAfterStart?.driving_state, 'DRIVING');

    // Tick 4: Moving (+2.0 km) -> stays DRIVING
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs + 12 * 60_000,
      odometerMeters: 6_603_200,
      outsideTempC: 4.0,
      cabinTempC: 20.0,
      tripDistanceMeters: 3_200,
      tripMinutes: 2,
      tripAvgConsRaw: 178,
    });
    const t4 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 12 * 60_000 + 5_000 });
    assert.equal(t4.outcome, 'POLLED_DRIVING');

    // Tick 5: 2-min red-light stop (Δodo = 0, < 4 min stationary) -> MUST stay DRIVING
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs + 14 * 60_000,
      odometerMeters: 6_603_200,
      outsideTempC: 4.0,
      cabinTempC: 21.0,
      tripDistanceMeters: 3_200,
      tripMinutes: 4,
      tripAvgConsRaw: 176,
    });
    const t5 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 14 * 60_000 + 5_000 });
    assert.equal(t5.outcome, 'POLLED_DRIVING');

    // Tick 6: Moving again to 8.0 km -> stays DRIVING
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs + 16 * 60_000,
      odometerMeters: 6_608_000,
      outsideTempC: 4.5,
      cabinTempC: 22.0,
      tripDistanceMeters: 8_000,
      tripMinutes: 6,
      tripAvgConsRaw: 174,
    });
    const t6 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 16 * 60_000 + 5_000 });
    assert.equal(t6.outcome, 'POLLED_DRIVING');

    // Tick 7: Frozen timestamp >= 4 min after last driving sample -> transitions DRIVING -> PARKED & ingests trip!
    const t7 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 20 * 60_000 + 10_000 });
    assert.equal(t7.outcome, 'POLLED_PARKED');
    assert.equal(t7.drivingState, 'PARKED');
    assert.notEqual(t7.recordedTripId, null);

    let trips = await listStoredTrips(db, 10);
    assert.equal(trips.length, 2);
    assert.equal(trips[0].distanceKm, 8.0);
    assert.equal(trips[0].durationMinutes, 6);
    assert.equal(trips[0].actualConsumptionKwhPer100Km, 17.4);
    assert.equal(trips[0].efficiencyScore, null);
    assert.equal(trips[0].dataStatusLabel, 'Kalibrasyon sürüyor');
    assert.match(trips[0].hvacSummary, /^Kabin 19,0°C → 22,0°C · Dış ort\. /);

    // Tick 8–9: Stopover continuation from same origin odometer (6600 km -> 6612 km) upgrades prior row instead of duplicating
    nextPayload = makeVehicleInfo({
      timestampMs: baseMs + 30 * 60_000,
      odometerMeters: 6_612_000,
      outsideTempC: 5.0,
      cabinTempC: 22.5,
      tripDistanceMeters: 12_000,
      tripMinutes: 14,
      tripAvgConsRaw: 169,
    });
    const t8 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 30 * 60_000 + 5_000 });
    assert.equal(t8.outcome, 'POLLED_DRIVING');

    const t9 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 34 * 60_000 + 10_000 });
    assert.equal(t9.outcome, 'POLLED_PARKED');
    assert.notEqual(t9.recordedTripId, null);

    trips = await listStoredTrips(db, 10);
    assert.equal(trips.length, 2, 'Continuation from same origin odometer must upgrade existing row');
    assert.equal(trips[0].distanceKm, 12.0);
    assert.equal(trips[0].durationMinutes, 14);
    assert.equal(trips[0].actualConsumptionKwhPer100Km, 16.9);

    // Seed 12 prior valid live thermal-fallback trips (satisfies MIN_EMPIRICAL_RESIDUALS=12 / MIN_NORMAL_RESIDUALS=10) -> next live trip must transition to 'Puanlandı'!
    const historicalSamples = [
      { d: 6.0, m: 12, c: 18.4, h: 12, outside: 6.0 },
      { d: 10.5, m: 18, c: 17.6, h: 11, outside: 7.0 },
      { d: 15.0, m: 22, c: 16.9, h: 10, outside: 8.5 },
      { d: 22.0, m: 30, c: 16.2, h: 8, outside: 10.0 },
      { d: 8.0, m: 15, c: 19.1, h: 14, outside: 4.0 },
      { d: 18.0, m: 24, c: 17.0, h: 9, outside: 9.0 },
      { d: 12.0, m: 20, c: 17.8, h: 13, outside: 5.5 },
      { d: 25.0, m: 32, c: 16.5, h: 7, outside: 11.0 },
      { d: 9.5, m: 16, c: 18.0, h: 11.5, outside: 6.5 },
      { d: 14.0, m: 21, c: 17.3, h: 9.5, outside: 8.0 },
      { d: 20.0, m: 27, c: 16.6, h: 8.5, outside: 9.5 },
      { d: 7.0, m: 13, c: 18.7, h: 13.5, outside: 4.5 },
    ];
    for (let i = 0; i < historicalSamples.length; i += 1) {
      const h = historicalSamples[i];
      const startTs = baseMs - (i + 2) * 3600_000;
      const endTs = startTs + h.m * 60_000;
      await db
        .prepare(
          `INSERT INTO trips (
             id, source_key, dedup_key, source_trip_id,
             started_measured_at_ms, ended_measured_at_ms, recorded_at_ms,
             duration_minutes, distance_km, actual_consumption_kwh_per_100km, avg_speed_kmh,
             outside_temp_mean_c, cabin_temp_start_c, cabin_temp_end_c,
             heating_degree_minutes, cooling_degree_minutes, warmup_cooldown_delta_c,
             hvac_summary, hvac_segments_json,
             observation_count, observation_coverage_ratio, hvac_coverage_ratio,
             data_status_label, model_version, calibration_trip_count, captured_between_polls
           ) VALUES (
             ?, ?, ?, ?,
             ?, ?, ?,
             ?, ?, ?, ?,
             ?, ?, ?,
             ?, ?, ?,
             ?, '[]',
             10, 0.9, 0.0,
             'Kalibrasyon sürüyor', 'v1.0-ridge-loocv', 0, 0
           )`
        )
        .bind(
          `seed-live-${i}`,
          provider.sourceKey,
          `seed-dedup-${i}`,
          `seed-src-${i}`,
          startTs,
          endTs,
          endTs,
          h.m,
          h.d,
          h.c,
          Number(((h.d / h.m) * 60).toFixed(1)),
          h.outside,
          18.0,
          21.0,
          h.h * h.m,
          0,
          3.0,
          `Kabin 18,0°C → 21,0°C · Dış ort. ${h.outside.toFixed(1).replace('.', ',')}°C`
        )
        .run();
    }

    // New 6-min drive with 1-min observations -> >= 50% coverage -> scored!
    const scoreBase = baseMs + 60 * 60_000;
    for (let minute = 1; minute <= 5; minute += 1) {
      nextPayload = makeVehicleInfo({
        timestampMs: scoreBase + minute * 60_000,
        odometerMeters: 6_612_000 + minute * 1_600,
        outsideTempC: 8.0,
        cabinTempC: 19.0 + minute * 0.5,
        tripDistanceMeters: minute * 1_600,
        tripMinutes: minute,
        tripAvgConsRaw: 171,
      });
      const step = await runScheduledPollTick(db, provider, { nowMs: scoreBase + minute * 60_000 + 5_000 });
      assert.equal(step.outcome, 'POLLED_DRIVING');
    }

    const scoredTick = await runScheduledPollTick(db, provider, {
      nowMs: scoreBase + 9 * 60_000 + 10_000,
    });
    assert.equal(scoredTick.outcome, 'POLLED_PARKED');
    assert.notEqual(scoredTick.recordedTripId, null);

    const latestTrips = await listStoredTrips(db, 1);
    assert.equal(latestTrips[0].dataStatusLabel, 'Puanlandı');
    assert.ok(latestTrips[0].efficiencyScore !== null);

    db.close();
  });

  it('replays real T10F cumulative currentTrip payloads: ignores unreset counter, calculates odometer+SoC trip, and withholds coarse short drives from calibration', async () => {
    const db = createMigratedDb();
    const baseMs = Date.UTC(2026, 11, 24, 6, 3, 0);
    let nextPayload: Record<string, unknown> = {};

    const mockFetch: typeof fetch = async (input) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      if (url.includes('/openid-connect/token')) {
        const expSec = Math.floor((baseMs + 7200_000) / 1000);
        return new Response(
          JSON.stringify({
            access_token: makeFakeJwt(expSec),
            refresh_token: 't10f-replay-rotated',
            expires_in: 7200,
          }),
          { status: 200, headers: { 'content-type': 'application/json' } }
        );
      }
      return new Response(JSON.stringify(nextPayload), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      });
    };

    const makeRealShape = (opts: {
      ts: number;
      odoMeters: number;
      soc: number;
      rangeKm: number;
      outC: number;
      cabC: number;
      curTripMeters: number;
      curTripHours: number;
      curTripMins: number;
      curTripConsRaw: number;
    }): Record<string, unknown> => ({
      data: {
        timestamp: opts.ts,
        telemetry: {
          obcState: { content: { chargeMode: { chargeModeEnumValue: 'CHRGMODE_STANDBY' } } },
          battery: { content: { batteryStateOfCharge: { batteryStateOfChargeValue: opts.soc } } },
          vehicleRange: { content: { range: { estimatedRange: opts.rangeKm } } },
          odometerStatus: {
            odometerStatusContent: {
              odometer: { odometerValue: opts.odoMeters },
              outsideTemp: { outsideTempValue: opts.outC },
              insideTemp: { insideTempValue: opts.cabC },
            },
          },
          location: {
            content: {
              latitude: { latitudeValue: 39.9 },
              longitude: { longitudeValue: 32.7 },
            },
          },
        },
        lastTripInfo: {
          currentTrip: {
            distance: opts.curTripMeters,
            duration: { hours: opts.curTripHours, minutes: opts.curTripMins },
            avgConsumptions: opts.curTripConsRaw,
          },
        },
      },
    });

    const env: Env = {
      DB: db,
      TELEMETRY_PROVIDER: 'live',
      TOGG_VIN: 'NL1T10F0000887766',
      TOGG_REFRESH_TOKEN: 't10f-replay-initial',
    };
    const provider = new LiveToggCloudTelemetryProvider(db, env, mockFetch);

    // 1. Parked baseline at 6667.488 km with cumulative unflushed currentTrip (6637.92 km / 193h 48m / 24.0)
    nextPayload = makeRealShape({
      ts: baseMs,
      odoMeters: 6_667_488,
      soc: 81,
      rangeKm: 367,
      outC: 3.98,
      cabC: 25,
      curTripMeters: 6_637_920,
      curTripHours: 193,
      curTripMins: 48,
      curTripConsRaw: 240,
    });
    const p0 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 5_000 });
    assert.equal(p0.outcome, 'POLLED_PARKED');
    assert.equal(p0.recordedTripId, null, 'Cumulative currentTrip must never be recorded as a parked trip');
    assert.equal((await listStoredTrips(db, 10)).length, 0);

    // 2. Drive 6667.488 -> 6677.697 km over ~29 min (1-min polls, SoC 81 -> 78, currentTrip unflushed)
    const driveSteps = 29;
    const startOdoM = 6_667_488;
    const endOdoM = 6_677_697;
    for (let i = 1; i <= driveSteps; i += 1) {
      const frac = i / driveSteps;
      const odoMeters =
        i === 1
          ? 6_668_288
          : Math.round(startOdoM + (endOdoM - startOdoM) * frac);
      const soc = i < 10 ? 81 : i < 19 ? 80 : i < 27 ? 79 : 78;
      const ts = baseMs + (4 + i) * 60_000;
      nextPayload = makeRealShape({
        ts,
        odoMeters,
        soc,
        rangeKm: Math.round(367 - 15 * frac),
        outC: Number((4.0 + 1.5 * frac).toFixed(2)),
        cabC: Number((26.0 + 3.0 * frac).toFixed(1)),
        curTripMeters: 6_637_920,
        curTripHours: 193,
        curTripMins: 48,
        curTripConsRaw: 240,
      });
      const step = await runScheduledPollTick(db, provider, { nowMs: ts + 5_000 });
      assert.equal(step.outcome, 'POLLED_DRIVING');
    }

    const socRow = await db
      .prepare('SELECT battery_soc FROM telemetry_observations ORDER BY vehicle_measured_at_ms DESC LIMIT 1')
      .first<{ battery_soc: number | null }>();
    assert.equal(socRow?.battery_soc, 78);

    // Frozen poll >= 4 min after last driving tick transitions to PARKED & synthesizes trip from odo + SoC
    const lastDriveTs = baseMs + (4 + driveSteps) * 60_000;
    const parkTick = await runScheduledPollTick(db, provider, { nowMs: lastDriveTs + 4 * 60_000 + 10_000 });
    assert.equal(parkTick.outcome, 'POLLED_PARKED');
    assert.equal(parkTick.recordedTripId, 'odo-seg-666749-667770');

    const tripsAfterDrive1 = await listStoredTrips(db, 10);
    assert.equal(tripsAfterDrive1.length, 1);
    assert.equal(tripsAfterDrive1[0].distanceKm, 10.21);
    assert.ok(tripsAfterDrive1[0].durationMinutes >= 28 && tripsAfterDrive1[0].durationMinutes <= 32);
    assert.ok(
      Math.abs(tripsAfterDrive1[0].actualConsumptionKwhPer100Km - 24.98) < 0.05,
      `Expected ~24.98 kWh/100km, got ${tripsAfterDrive1[0].actualConsumptionKwhPer100Km}`
    );
    assert.equal(tripsAfterDrive1[0].dataStatusLabel, 'Kalibrasyon sürüyor');
    assert.match(tripsAfterDrive1[0].hvacSummary, /^Kabin /);

    // 3. Short 1.64 km drive (6697.826 -> 6699.466 km, ΔSoC = 0 while cumulative currentTrip jumps +8.44 km)
    const drive2Base = lastDriveTs + 20 * 60_000;
    await db
      .prepare(
        `UPDATE poller_state
         SET driving_state = 'PARKED', last_odometer_km = 6697.826, latest_snapshot_json = ?, next_poll_at_ms = 0
         WHERE id = ?`
      )
      .bind(
        JSON.stringify({
          vehicleMeasuredAtMs: drive2Base,
          drivingState: 'PARKED',
          batterySoc: 71,
          batterySocRaw: 71,
          estimatedRangeKm: 295,
          isCharging: false,
          chargePowerKw: null,
          lowVoltageSoc: 98,
          isLocked: null,
          odometerKm: 6697.826,
          outsideTempC: 8.5,
          cabinTempC: 25.5,
          latitude: 39.9,
          longitude: 32.7,
          tripCounters: {
            currentTrip: {
              tripId: 'odo-33489-6689.53-11804-24.0',
              endedAtMs: null,
              durationMinutes: 11804,
              distanceKm: 6689.53,
              averageConsumptionKwhPer100Km: 24,
            },
          },
        }),
        provider.sourceKey
      )
      .run();

    nextPayload = makeRealShape({
      ts: drive2Base + 60_000,
      odoMeters: 6_699_227,
      soc: 71,
      rangeKm: 295,
      outC: 8.52,
      cabC: 27,
      curTripMeters: 6_689_530,
      curTripHours: 196,
      curTripMins: 44,
      curTripConsRaw: 240,
    });
    const d2a = await runScheduledPollTick(db, provider, { nowMs: drive2Base + 65_000 });
    assert.equal(d2a.outcome, 'POLLED_DRIVING');

    nextPayload = makeRealShape({
      ts: drive2Base + 120_000,
      odoMeters: 6_699_466,
      soc: 71,
      rangeKm: 295,
      outC: 8.52,
      cabC: 24,
      curTripMeters: 6_697_970,
      curTripHours: 197,
      curTripMins: 4,
      curTripConsRaw: 240,
    });
    const d2b = await runScheduledPollTick(db, provider, { nowMs: drive2Base + 125_000 });
    assert.equal(d2b.outcome, 'POLLED_DRIVING');

    const d2Park = await runScheduledPollTick(db, provider, {
      nowMs: drive2Base + 120_000 + 4 * 60_000 + 10_000,
    });
    assert.equal(d2Park.outcome, 'POLLED_PARKED');
    assert.equal(d2Park.recordedTripId, 'odo-seg-669783-669947');

    const shortTrip = (await listStoredTrips(db, 1))[0];
    assert.equal(shortTrip.distanceKm, 1.64);
    assert.equal(shortTrip.scoreWithheldReason, 'COARSE_ENERGY_RESOLUTION');
    assert.equal(shortTrip.dataStatusLabel, 'Kısa sürüş (enerji çözünürlüğü düşük)');

    const calFeatures = await loadHistoricalCalibrationFeatures(db, provider.sourceKey);
    assert.ok(
      calFeatures.every((f) => f.id !== 'odo-seg-669783-669947'),
      'COARSE_ENERGY_RESOLUTION trip must be excluded from calibration features'
    );
    assert.ok(
      calFeatures.some((f) => f.id === 'odo-seg-666749-667770'),
      'Measured odometer+SoC trip must be included in calibration features'
    );

    db.close();
  });

  it('recovers missing mid-drive telemetry duration, repairs distorted odo-seg rows, and stitches cellular blackout splits', async () => {
    const db = createMigratedDb();
    const baseMs = Date.parse('2026-12-29T06:30:00Z');
    let nextPayload: Record<string, unknown> = {};

    const mockFetch: typeof fetch = async (input) => {
      const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      if (url.includes('/openid-connect/token')) {
        const expSec = Math.floor((baseMs + 7200_000) / 1000);
        return new Response(
          JSON.stringify({
            access_token: makeFakeJwt(expSec),
            refresh_token: 'outage-rotated',
            expires_in: 7200,
          }),
          { status: 200, headers: { 'content-type': 'application/json' } }
        );
      }
      return new Response(JSON.stringify(nextPayload), {
        status: 200,
        headers: { 'content-type': 'application/json' },
      });
    };

    const makeShape = (opts: {
      ts: number;
      odoMeters: number;
      soc: number;
      rangeKm: number;
      outC: number;
      cabC: number;
      curTripMeters: number;
      curTripHours: number;
      curTripMins: number;
      curTripConsRaw: number;
    }): Record<string, unknown> => ({
      data: {
        timestamp: opts.ts,
        telemetry: {
          obcState: { content: { chargeMode: { chargeModeEnumValue: 'CHRGMODE_STANDBY' } } },
          battery: { content: { batteryStateOfCharge: { batteryStateOfChargeValue: opts.soc } } },
          vehicleRange: { content: { range: { estimatedRange: opts.rangeKm } } },
          odometerStatus: {
            odometerStatusContent: {
              odometer: { odometerValue: opts.odoMeters },
              outsideTemp: { outsideTempValue: opts.outC },
              insideTemp: { insideTempValue: opts.cabC },
            },
          },
          location: {
            content: {
              latitude: { latitudeValue: 39.9 },
              longitude: { longitudeValue: 32.7 },
            },
          },
        },
        lastTripInfo: {
          currentTrip: {
            distance: opts.curTripMeters,
            duration: { hours: opts.curTripHours, minutes: opts.curTripMins },
            avgConsumptions: opts.curTripConsRaw,
          },
        },
      },
    });

    const env: Env = {
      DB: db,
      TELEMETRY_PROVIDER: 'live',
      TOGG_VIN: 'NL1T10F0000991122',
      TOGG_REFRESH_TOKEN: 'outage-initial',
    };
    const provider = new LiveToggCloudTelemetryProvider(db, env, mockFetch);

    // Seed a realistic historical trip so mean-speed recovery has calibration data
    await db
      .prepare(
        `INSERT INTO trips (
           id, source_key, source_trip_id, dedup_key, started_measured_at_ms, ended_measured_at_ms,
           recorded_at_ms, duration_minutes, distance_km, actual_consumption_kwh_per_100km,
           avg_speed_kmh, observation_count, observation_coverage_ratio, hvac_summary,
           hvac_segments_json, data_status_label, model_version
         ) VALUES ('hist-1', ?, 'odo-seg-700000-703000', 'd-hist-1', ?, ?, ?, 40, 30, 19.5, 45.0, 20, 1.0, 'OK', '[]', 'Puanlandı', 'v1')`
      )
      .bind(provider.sourceKey, baseMs - 6 * 3600_000, baseMs - 5 * 3600_000 - 20 * 60_000, baseMs)
      .run();

    // (a) Parked at 7103.155 km, then zero intermediate uploads until arriving at 7138.821 km (35.67 km drive, SoC 41% -> 30%)
    nextPayload = makeShape({
      ts: baseMs,
      odoMeters: 7_103_155,
      soc: 41,
      rangeKm: 165,
      outC: 6.0,
      cabC: 21.0,
      curTripMeters: 7_090_000,
      curTripHours: 208,
      curTripMins: 0,
      curTripConsRaw: 210,
    });
    const t0 = await runScheduledPollTick(db, provider, { nowMs: baseMs + 5_000 });
    assert.equal(t0.outcome, 'POLLED_PARKED');

    // Arrival 50 minutes later with NO intermediate cellular samples
    const arriveMs = baseMs + 50 * 60_000;
    nextPayload = makeShape({
      ts: arriveMs,
      odoMeters: 7_138_821,
      soc: 30,
      rangeKm: 120,
      outC: 5.5,
      cabC: 22.0,
      curTripMeters: 7_125_666,
      curTripHours: 208,
      curTripMins: 48,
      curTripConsRaw: 212,
    });
    const t1 = await runScheduledPollTick(db, provider, { nowMs: arriveMs + 5_000 });
    assert.equal(t1.outcome, 'POLLED_DRIVING');

    const t1Park = await runScheduledPollTick(db, provider, {
      nowMs: arriveMs + 4 * 60_000 + 15_000,
    });
    assert.equal(t1Park.outcome, 'POLLED_PARKED');
    assert.equal(t1Park.recordedTripId, 'odo-seg-710316-713882');

    const missingTrip = (await listStoredTrips(db, 10)).find((t) => t.id === 'odo-seg-710316-713882');
    assert.ok(missingTrip, 'Expected odo-seg-710316-713882 to be recorded');
    assert.ok(missingTrip.durationMinutes >= 20, `Expected realistic duration >= 20m, got ${missingTrip.durationMinutes}`);
    assert.ok(
      missingTrip.avgSpeedKmh !== null && missingTrip.avgSpeedKmh > 20 && missingTrip.avgSpeedKmh < 130,
      `Expected realistic avgSpeedKmh, got ${missingTrip.avgSpeedKmh}`
    );
    assert.equal(missingTrip.dataStatusLabel, 'Eksik telemetri');

    // (b) Repair legacy distorted row (duration=5, speed=428, obs=1, label='Klima verisi yetersiz')
    await db
      .prepare(
        `INSERT INTO trips (
           id, source_key, source_trip_id, dedup_key, started_measured_at_ms, ended_measured_at_ms,
           recorded_at_ms, duration_minutes, distance_km, actual_consumption_kwh_per_100km,
           avg_speed_kmh, observation_count, observation_coverage_ratio, hvac_summary,
           hvac_segments_json, data_status_label, model_version
         ) VALUES ('odo-seg-715000-718567', ?, 'odo-seg-715000-718567', 'd-legacy-1', ?, ?, ?, 5, 35.67, 27.3, 428.0, 1, 0.2, 'Klima verisi yetersiz', '[]', 'Klima verisi yetersiz', 'v1')`
      )
      .bind(provider.sourceKey, arriveMs + 60 * 60_000, arriveMs + 65 * 60_000, arriveMs + 65 * 60_000)
      .run();

    const repaired = await repairHistoricalMissingTelemetryTrips(db);
    assert.ok(repaired >= 1, `Expected at least 1 repaired row, got ${repaired}`);
    const healedRow = (await listStoredTrips(db, 10)).find((t) => t.id === 'odo-seg-715000-718567');
    assert.ok(healedRow);
    assert.ok(healedRow.durationMinutes > 15, `Expected repaired duration > 15m, got ${healedRow.durationMinutes}`);
    assert.ok(
      healedRow.avgSpeedKmh !== null && healedRow.avgSpeedKmh < 120,
      `Expected repaired avgSpeedKmh < 120, got ${healedRow.avgSpeedKmh}`
    );
    assert.equal(healedRow.dataStatusLabel, 'Eksik telemetri');

    // (c) Mid-drive cellular blackout splits stitch into one unified odo-seg- trip
    const b0Ms = arriveMs + 3 * 3600_000;
    await db
      .prepare(
        `UPDATE poller_state
         SET driving_state = 'PARKED', last_odometer_km = 7200.0, latest_snapshot_json = ?, next_poll_at_ms = 0
         WHERE id = ?`
      )
      .bind(
        JSON.stringify({
          vehicleMeasuredAtMs: b0Ms,
          drivingState: 'PARKED',
          batterySoc: 60,
          batterySocRaw: 60,
          estimatedRangeKm: 250,
          isCharging: false,
          chargePowerKw: null,
          lowVoltageSoc: 98,
          isLocked: null,
          odometerKm: 7200.0,
          outsideTempC: 8.0,
          cabinTempC: 21.0,
          latitude: 39.9,
          longitude: 32.7,
        }),
        provider.sourceKey
      )
      .run();

    // Leg 1 moves 7200 -> 7210 km in 10 minutes
    nextPayload = makeShape({
      ts: b0Ms + 10 * 60_000,
      odoMeters: 7_210_000,
      soc: 57,
      rangeKm: 238,
      outC: 8.0,
      cabC: 21.0,
      curTripMeters: 7_190_000,
      curTripHours: 210,
      curTripMins: 10,
      curTripConsRaw: 200,
    });
    const b1 = await runScheduledPollTick(db, provider, { nowMs: b0Ms + 10 * 60_000 + 5_000 });
    assert.equal(b1.outcome, 'POLLED_DRIVING');

    // Cellular blackout (> 4 min stale timestamp) forces premature park -> records odo-seg-720000-721000
    const b1Park = await runScheduledPollTick(db, provider, { nowMs: b0Ms + 14 * 60_000 + 30_000 });
    assert.equal(b1Park.outcome, 'POLLED_PARKED');
    assert.equal(b1Park.recordedTripId, 'odo-seg-720000-721000');

    // Signal returns 10 minutes later at 7220 km (60 km/h blackout travel speed, zero stationary obs at 7210 km, after 5m parked poll interval)
    const b2Ms = b0Ms + 20 * 60_000;
    nextPayload = makeShape({
      ts: b2Ms,
      odoMeters: 7_220_000,
      soc: 54,
      rangeKm: 225,
      outC: 8.0,
      cabC: 21.0,
      curTripMeters: 7_200_000,
      curTripHours: 210,
      curTripMins: 20,
      curTripConsRaw: 200,
    });
    const b2 = await runScheduledPollTick(db, provider, { nowMs: b2Ms + 5_000 });
    assert.equal(b2.outcome, 'POLLED_DRIVING');

    const b2Park = await runScheduledPollTick(db, provider, { nowMs: b2Ms + 4 * 60_000 + 30_000 });
    assert.equal(b2Park.outcome, 'POLLED_PARKED');

    const stitchedTrips = (await listStoredTrips(db, 10)).filter((t) =>
      t.id.startsWith('odo-seg-720000-') || t.id.startsWith('odo-seg-721000-')
    );
    assert.equal(stitchedTrips.length, 1, `Expected blackout split to stitch into 1 trip, got ${stitchedTrips.map((t) => t.id).join(', ')}`);
    assert.equal(stitchedTrips[0].id, 'odo-seg-720000-722000');
    assert.equal(stitchedTrips[0].distanceKm, 20);

    db.close();
  });

  it('recalculates historical trips via POST /api/v1/trips/recalculate with 1.5 km resolution floor', async () => {
    const db = createMigratedDb();
    const baseMs = Date.parse('2026-12-26T08:00:00Z');
    const sourceKey = 'live-recalc-src';

    // Seed 12 calibrating trips (>= 5 km) so empirical percentile fallback is eligible if needed
    for (let i = 0; i < 12; i++) {
      const endMs = baseMs + i * 3600_000;
      await db
        .prepare(
          `INSERT INTO trips (
             id, source_key, dedup_key, source_trip_id, started_measured_at_ms, ended_measured_at_ms, recorded_at_ms,
             duration_minutes, distance_km, actual_consumption_kwh_per_100km, avg_speed_kmh,
             outside_temp_mean_c, cabin_temp_start_c, cabin_temp_end_c,
             heating_degree_minutes, cooling_degree_minutes, warmup_cooldown_delta_c,
             hvac_summary, hvac_segments_json, observation_count, observation_coverage_ratio, hvac_coverage_ratio,
             score_withheld_reason, data_status_label, model_version
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 6, 20, 24, 200, 0, 4, 'Kabin', '[]', 20, 0.95, 0, 'INSUFFICIENT_CALIBRATION', 'Kalibrasyon sürüyor', 'ridge-hvac-v1.0')`
        )
        .bind(
          `odo-seg-${10000 + i * 2000}-${12000 + i * 2000}`,
          sourceKey,
          `dk-cal-${i}`,
          `odo-seg-${10000 + i * 2000}-${12000 + i * 2000}`,
          endMs - 25 * 60_000,
          endMs,
          endMs,
          25,
          20,
          21 + (i % 4) * 1.8,
          48
        )
        .run();
    }

    // Seed 1.87 km COARSE trip with 1% SoC drop in telemetry_observations -> must unlock and score!
    const shortOkEnd = baseMs + 14 * 3600_000;
    const shortOkStart = shortOkEnd - 4 * 60_000;
    await db
      .prepare(
        `INSERT INTO trips (
           id, source_key, dedup_key, source_trip_id, started_measured_at_ms, ended_measured_at_ms, recorded_at_ms,
           duration_minutes, distance_km, actual_consumption_kwh_per_100km, avg_speed_kmh,
           outside_temp_mean_c, cabin_temp_start_c, cabin_temp_end_c,
           heating_degree_minutes, cooling_degree_minutes, warmup_cooldown_delta_c,
           hvac_summary, hvac_segments_json, observation_count, observation_coverage_ratio, hvac_coverage_ratio,
           score_withheld_reason, data_status_label, model_version
         ) VALUES ('odo-seg-705952-706138', ?, 'dk-short-ok', 'odo-seg-705952-706138', ?, ?, ?, 4.16, 1.87, 29, 27, 3.9, 25.5, 23.5, 55, 0, 2, 'Kabin', '[]', 4, 0.75, 0, 'COARSE_ENERGY_RESOLUTION', 'Kısa sürüş (enerji çözünürlüğü düşük)', 'ridge-hvac-v1.0')`
      )
      .bind(sourceKey, shortOkStart, shortOkEnd, shortOkEnd)
      .run();
    await db
      .prepare(
        `INSERT INTO telemetry_observations (source_key, vehicle_measured_at_ms, received_at_ms, driving_state, odometer_km, battery_soc)
         VALUES (?, ?, ?, 'DRIVING', 7060.77, 51), (?, ?, ?, 'DRIVING', 7061.38, 50)`
      )
      .bind(sourceKey, shortOkStart + 120_000, shortOkEnd, sourceKey, shortOkEnd, shortOkEnd)
      .run();

    // Seed 1.30 km COARSE trip with 1% SoC drop -> must stay COARSE_ENERGY_RESOLUTION (< 1.5 km)!
    const tooShortEnd = baseMs + 15 * 3600_000;
    const tooShortStart = tooShortEnd - 3 * 60_000;
    await db
      .prepare(
        `INSERT INTO trips (
           id, source_key, dedup_key, source_trip_id, started_measured_at_ms, ended_measured_at_ms, recorded_at_ms,
           duration_minutes, distance_km, actual_consumption_kwh_per_100km, avg_speed_kmh,
           outside_temp_mean_c, cabin_temp_start_c, cabin_temp_end_c,
           heating_degree_minutes, cooling_degree_minutes, warmup_cooldown_delta_c,
           hvac_summary, hvac_segments_json, observation_count, observation_coverage_ratio, hvac_coverage_ratio,
           score_withheld_reason, data_status_label, model_version
         ) VALUES ('odo-seg-693954-694084', ?, 'dk-too-short', 'odo-seg-693954-694084', ?, ?, ?, 3.0, 1.3, 23, 26, 5.9, 22.5, 23.5, 50, 0, 1, 'Kabin', '[]', 3, 1.0, 0, 'COARSE_ENERGY_RESOLUTION', 'Kısa sürüş (enerji çözünürlüğü düşük)', 'ridge-hvac-v1.0')`
      )
      .bind(sourceKey, tooShortStart, tooShortEnd, tooShortEnd)
      .run();
    await db
      .prepare(
        `INSERT INTO telemetry_observations (source_key, vehicle_measured_at_ms, received_at_ms, driving_state, odometer_km, battery_soc)
         VALUES (?, ?, ?, 'DRIVING', 6939.84, 36), (?, ?, ?, 'DRIVING', 6940.84, 35)`
      )
      .bind(sourceKey, tooShortStart + 60_000, tooShortEnd, sourceKey, tooShortEnd, tooShortEnd)
      .run();

    const env: Env = { DB: db, TRIP_API_TOKEN: 'recalc-test-token-123456', TELEMETRY_PROVIDER: 'synthetic' };
    const resp = await handleFetch(
      new Request('https://trips.example/api/v1/trips/recalculate', {
        method: 'POST',
        headers: { authorization: 'Bearer recalc-test-token-123456' },
      }),
      env
    );
    assert.equal(resp.status, 200);
    const json = (await resp.json()) as {
      ok: boolean;
      summary: { upgradedResolutionCount: number; rescoredCount: number; curveSampleCount: number };
    };
    assert.equal(json.ok, true);
    assert.equal(json.summary.upgradedResolutionCount, 1);
    assert.equal(json.summary.rescoredCount, 13);

    const trips = await listStoredTrips(db, 20);
    const shortOk = trips.find((t) => t.id === 'odo-seg-705952-706138')!;
    const tooShort = trips.find((t) => t.id === 'odo-seg-693954-694084')!;
    assert.equal(shortOk.scoreWithheldReason, null);
    assert.notEqual(shortOk.efficiencyScore, null);
    assert.equal(tooShort.scoreWithheldReason, 'COARSE_ENERGY_RESOLUTION');
    assert.equal(tooShort.efficiencyScore, null);

    db.close();
  });
});
