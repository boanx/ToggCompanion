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
  runScheduledPollTick,
} from '../src/polling/polling-engine.ts';
import { handleFetch } from '../src/index.ts';
import type { Env } from '../src/types.ts';

const __dirname = dirname(fileURLToPath(import.meta.url));
const migrationPaths = [
  join(__dirname, '..', 'migrations', '0001_init.sql'),
  join(__dirname, '..', 'migrations', '0002_live_oauth_session.sql'),
  join(__dirname, '..', 'migrations', '0003_live_vehicle_snapshot.sql'),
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
});
