import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { LocalSqliteD1Database } from '../src/db/sqlite-d1-adapter.ts';
import {
  DRIVING_POLL_INTERVAL_MS,
  PARKED_POLL_INTERVAL_MS,
  ensureWeeklyEfficiencyCurve,
  getMostRecentMonday0600IstanbulMs,
  listStoredTrips,
  runScheduledPollTick,
} from '../src/polling/polling-engine.ts';
import {
  buildSyntheticDriveSteps,
  ScriptedSyntheticTelemetryProvider,
  type DemoDriveBlueprint,
} from '../src/providers/synthetic-fixtures.ts';
import {
  LiveProviderUnverifiedError,
  UnconfiguredLiveTelemetryProvider,
} from '../src/providers/live-telemetry-provider.ts';
import { aggregateTripHvacObservations } from '../src/model/hvac-aggregator.ts';
import {
  predictExpectedConsumption,
  type ModelTripFeatures,
} from '../src/model/consumption-model.ts';
import { scoreTripEfficiency } from '../src/model/efficiency-scorer.ts';
import { handleFetch } from '../src/index.ts';
import { seedSyntheticFleetIntoD1 } from '../scripts/local-demo-server.ts';
import type { CompletedTripSummary, Env, TelemetrySample } from '../src/types.ts';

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

function makeSample(overrides: Partial<TelemetrySample> & { vehicleMeasuredAtMs: number }): TelemetrySample {
  return {
    powerState: 'PARKED',
    isReadyToDrive: false,
    speedKmh: 0,
    outsideTempC: 15,
    cabinTempC: 20,
    setpointTempC: 21.5,
    hvacActive: false,
    hvacAuto: false,
    fanSpeed: 0,
    lastCompletedTrip: null,
    ...overrides,
  };
}

describe('Trip History & Efficiency — Polling Cadence, Resilience & Deduplication', () => {
  it('1. enforces 5-minute parked polling and skips provider calls when cron fires before nextPollAt', async () => {
    const db = createMigratedDb();
    const t0 = Date.UTC(2026, 11, 1, 8, 0, 0);
    const provider = new ScriptedSyntheticTelemetryProvider([
      { sample: makeSample({ vehicleMeasuredAtMs: t0 - 5_000, powerState: 'PARKED' }) },
      { sample: makeSample({ vehicleMeasuredAtMs: t0 + 300_000 - 5_000, powerState: 'PARKED' }) },
    ]);

    const first = await runScheduledPollTick(db, provider, { nowMs: t0 });
    assert.equal(first.outcome, 'POLLED_PARKED');
    assert.equal(first.providerCalled, true);
    assert.equal(first.nextPollAtMs, t0 + PARKED_POLL_INTERVAL_MS);
    assert.equal(provider.callCount, 1);

    // 1-minute cron ticks at +1m, +2m, +3m, +4m must NOT touch the vehicle data source
    for (let min = 1; min <= 4; min++) {
      const skipped = await runScheduledPollTick(db, provider, { nowMs: t0 + min * 60_000 });
      assert.equal(skipped.outcome, 'NOT_DUE');
      assert.equal(skipped.providerCalled, false);
      assert.equal(provider.callCount, 1);
    }

    // At +5m, poll is due again
    const fifth = await runScheduledPollTick(db, provider, { nowMs: t0 + 5 * 60_000 });
    assert.equal(fifth.outcome, 'POLLED_PARKED');
    assert.equal(provider.callCount, 2);
    db.close();
  });

  it('2 & 3. switches immediately to 1-minute driving polling, keeps 1-min cadence during a traffic-light 0 km/h stop, and returns to 5-min on confirmed parking', async () => {
    const db = createMigratedDb();
    const t0 = Date.UTC(2026, 11, 1, 9, 0, 0);
    const summary: CompletedTripSummary = {
      tripId: 'drive-traffic-001',
      startedAtMs: t0,
      endedAtMs: t0 + 3 * 60_000,
      durationMinutes: 3,
      distanceKm: 2.1,
      averageConsumptionKwhPer100Km: 17.8,
    };

    const provider = new ScriptedSyntheticTelemetryProvider([
      // Minute 0: Fresh driving sample -> must immediately schedule next poll +1 min
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0,
          powerState: 'DRIVING',
          isReadyToDrive: true,
          speedKmh: 42,
          hvacActive: true,
          hvacAuto: true,
          fanSpeed: 3,
        }),
      },
      // Minute 1: Stopped at a red traffic light (speed = 0, still READY/DRIVING) -> NOT parked!
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 60_000,
          powerState: 'READY',
          isReadyToDrive: true,
          speedKmh: 0,
          hvacActive: true,
          hvacAuto: true,
          fanSpeed: 3,
        }),
      },
      // Minute 2: Ambiguous UNKNOWN power state with speed = 0 while driving -> still NOT parked!
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 120_000,
          powerState: 'UNKNOWN',
          isReadyToDrive: null,
          speedKmh: 0,
          hvacActive: true,
          hvacAuto: true,
          fanSpeed: 3,
        }),
      },
      // Minute 3: Fresh sample confirms parking + carries completed trip summary -> back to 5-min
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 180_000,
          powerState: 'PARKED',
          isReadyToDrive: false,
          speedKmh: 0,
          lastCompletedTrip: summary,
        }),
      },
    ]);

    const tick0 = await runScheduledPollTick(db, provider, { nowMs: t0 + 1_000 });
    assert.equal(tick0.outcome, 'POLLED_DRIVING');
    assert.equal(tick0.nextPollAtMs, t0 + 1_000 + DRIVING_POLL_INTERVAL_MS);

    const tick1 = await runScheduledPollTick(db, provider, { nowMs: t0 + 61_000 });
    assert.equal(tick1.outcome, 'POLLED_DRIVING', 'Traffic-light 0 km/h in READY must stay DRIVING');
    assert.equal(tick1.drivingState, 'DRIVING');
    assert.equal(tick1.nextPollAtMs, t0 + 61_000 + DRIVING_POLL_INTERVAL_MS);

    const tick2 = await runScheduledPollTick(db, provider, { nowMs: t0 + 121_000 });
    assert.equal(tick2.outcome, 'POLLED_DRIVING', 'Zero speed alone must never indicate parking');
    assert.equal(tick2.drivingState, 'DRIVING');

    const tick3 = await runScheduledPollTick(db, provider, { nowMs: t0 + 181_000 });
    assert.equal(tick3.outcome, 'POLLED_PARKED');
    assert.equal(tick3.recordedTripId, 'drive-traffic-001');
    assert.equal(tick3.nextPollAtMs, t0 + 181_000 + PARKED_POLL_INTERVAL_MS);
    db.close();
  });

  it('4. handles delayed and duplicate samples without flipping driving state and stores vehicle_measured_at_ms separately from received_at_ms', async () => {
    const db = createMigratedDb();
    const t0 = Date.UTC(2026, 11, 1, 10, 0, 0);
    const provider = new ScriptedSyntheticTelemetryProvider([
      // Fresh driving sample measured at t0 + 60s, received at t0 + 65s
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 60_000,
          powerState: 'DRIVING',
          isReadyToDrive: true,
          speedKmh: 55,
        }),
      },
      // Duplicate / stale cloud cache returning exact same measurement timestamp (even if powerState looked parked)
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 60_000,
          powerState: 'PARKED',
          isReadyToDrive: false,
          speedKmh: 0,
        }),
      },
      // Out-of-order delayed packet measured earlier at t0 + 10s
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 10_000,
          powerState: 'PARKED',
          isReadyToDrive: false,
          speedKmh: 0,
        }),
      },
    ]);

    const r1 = await runScheduledPollTick(db, provider, { nowMs: t0 + 65_000 });
    assert.equal(r1.drivingState, 'DRIVING');

    const r2 = await runScheduledPollTick(db, provider, { nowMs: t0 + 125_000 });
    assert.equal(r2.outcome, 'POLLED_STALE_OR_DELAYED');
    assert.equal(r2.drivingState, 'DRIVING', 'Stale duplicate must not transition DRIVING -> PARKED');

    const r3 = await runScheduledPollTick(db, provider, { nowMs: t0 + 185_000 });
    assert.equal(r3.outcome, 'POLLED_STALE_OR_DELAYED');
    assert.equal(r3.drivingState, 'DRIVING', 'Out-of-order delayed sample must not flip DRIVING -> PARKED');

    const obsRows = await db
      .prepare(
        'SELECT vehicle_measured_at_ms, received_at_ms FROM telemetry_observations ORDER BY vehicle_measured_at_ms ASC'
      )
      .all<{ vehicle_measured_at_ms: number; received_at_ms: number }>();

    assert.equal(obsRows.results.length, 2, 'Duplicate measurement timestamp must be stored once');
    assert.equal(obsRows.results[1].vehicle_measured_at_ms, t0 + 60_000);
    assert.equal(obsRows.results[1].received_at_ms, t0 + 65_000);
    assert.notEqual(obsRows.results[1].vehicle_measured_at_ms, obsRows.results[1].received_at_ms);
    db.close();
  });

  it('5. applies bounded timeout, exponential backoff, and D1 lease lock without treating timeouts as parking', async () => {
    const db = createMigratedDb();
    const t0 = Date.UTC(2026, 11, 1, 11, 0, 0);
    const provider = new ScriptedSyntheticTelemetryProvider([
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0,
          powerState: 'DRIVING',
          isReadyToDrive: true,
          speedKmh: 60,
        }),
      },
      { delayMs: 250, sample: makeSample({ vehicleMeasuredAtMs: t0 + 60_000 }) }, // times out at 40ms
      { throwError: 'Upstream 503 network error' },
    ]);

    const ok = await runScheduledPollTick(db, provider, { nowMs: t0, timeoutMs: 40 });
    assert.equal(ok.drivingState, 'DRIVING');

    const timeout1 = await runScheduledPollTick(db, provider, { nowMs: t0 + 60_000, timeoutMs: 40 });
    assert.equal(timeout1.outcome, 'ERROR_BACKOFF');
    assert.equal(timeout1.drivingState, 'DRIVING', 'Timeout must NEVER indicate parking');
    const wait1 = timeout1.nextPollAtMs - (t0 + 60_000);
    assert.equal(wait1, 2 * 60_000);

    const err2 = await runScheduledPollTick(db, provider, {
      nowMs: timeout1.nextPollAtMs,
      timeoutMs: 40,
    });
    assert.equal(err2.outcome, 'ERROR_BACKOFF');
    assert.equal(err2.drivingState, 'DRIVING');
    const wait2 = err2.nextPollAtMs - timeout1.nextPollAtMs;
    assert.ok(wait2 > wait1, `Backoff must grow on repeated failures (${wait2} > ${wait1})`);

    // Active unexpired lease blocks concurrent worker poll
    await db
      .prepare(
        'UPDATE poller_state SET next_poll_at_ms = ?, lease_owner = ?, lease_expires_at_ms = ? WHERE id = ?'
      )
      .bind(err2.nextPollAtMs, 'other-worker', err2.nextPollAtMs + 30_000, provider.sourceKey)
      .run();
    const callsBefore = provider.callCount;
    const busy = await runScheduledPollTick(db, provider, { nowMs: err2.nextPollAtMs + 5_000 });
    assert.equal(busy.outcome, 'LEASE_BUSY');
    assert.equal(busy.providerCalled, false);
    assert.equal(provider.callCount, callsBefore);
    db.close();
  });

  it('6 & 7. deduplicates repeated completion summaries, captures a short trip completed between parked polls, and never fabricates overwritten single-slot trips', async () => {
    const db = createMigratedDb();
    const t0 = Date.UTC(2026, 11, 1, 12, 0, 0);

    const shortTripA: CompletedTripSummary = {
      tripId: null, // Even without tripId, end timestamp + metrics deduplicate reliably!
      startedAtMs: t0 + 60_000,
      endedAtMs: t0 + 210_000, // 2.5-min drive finished before +5m parked poll
      durationMinutes: 2.5,
      distanceKm: 1.4,
      averageConsumptionKwhPer100Km: 19.4,
    };

    const shortTripC: CompletedTripSummary = {
      tripId: null,
      startedAtMs: t0 + 18 * 60_000,
      endedAtMs: t0 + 19.5 * 60_000, // Second of two micro-trips in [15m, 20m] window
      durationMinutes: 1.5,
      distanceKm: 0.9,
      averageConsumptionKwhPer100Km: 20.1,
    };

    const provider = new ScriptedSyntheticTelemetryProvider([
      // t = 0m: initial parked poll, no completed trip yet
      { sample: makeSample({ vehicleMeasuredAtMs: t0, powerState: 'PARKED' }) },
      // t = 5m: parked poll sees shortTripA completed entirely between 0m and 5m
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 5 * 60_000,
          powerState: 'PARKED',
          lastCompletedTrip: shortTripA,
        }),
      },
      // t = 10m: parked poll repeats exact same shortTripA summary -> must NOT duplicate!
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 10 * 60_000,
          powerState: 'PARKED',
          lastCompletedTrip: shortTripA,
        }),
      },
      // t = 15m: parked poll repeats shortTripA a third time -> still 1 row!
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 15 * 60_000,
          powerState: 'PARKED',
          lastCompletedTrip: shortTripA,
        }),
      },
      // t = 20m: two micro-trips (B then C) occurred between 15m and 20m; single-slot source retained only C
      {
        sample: makeSample({
          vehicleMeasuredAtMs: t0 + 20 * 60_000,
          powerState: 'PARKED',
          lastCompletedTrip: shortTripC,
        }),
      },
    ]);

    for (let step = 0; step < 5; step++) {
      await runScheduledPollTick(db, provider, { nowMs: t0 + step * 5 * 60_000 });
    }

    const saved = await listStoredTrips(db, 10);
    assert.equal(saved.length, 2, 'Repeated summaries deduplicated; missed single-slot trip B not fabricated');

    const capturedA = saved.find((t) => Math.abs(t.distanceKm - 1.4) < 0.01)!;
    assert.ok(capturedA);
    assert.equal(capturedA.capturedBetweenPolls, true);
    assert.equal(capturedA.observationCount, 0);
    assert.equal(capturedA.efficiencyScore, null, 'Unobserved HVAC during between-polls trip must withhold score');
    assert.equal(capturedA.dataStatusLabel, 'Klima verisi yetersiz');
    db.close();
  });
});

describe('Trip History & Efficiency — HVAC Time-Weighting, Consumption Model & Scoring', () => {
  it('8. integrates mid-trip Auto -> Fan Level 2 transition with exact time weights and Turkish segment summary', () => {
    const startMs = Date.UTC(2026, 11, 2, 7, 0, 0);
    const bp: DemoDriveBlueprint = {
      tripId: 'auto-to-fan2',
      startMs,
      durationMinutes: 12,
      distanceKm: 9.0,
      actualConsumptionKwhPer100Km: 17.5,
      outsideTempC: 6.0,
      cabinStartTempC: 7.5,
      cabinEndTempC: 21.5,
      setpointTempC: 22.0,
      startLat: 40.99,
      startLon: 29.03,
      endLat: 41.08,
      endLon: 29.01,
      hvacProfile: { kind: 'AUTO_TO_FAN2', splitMinute: 5 }, // 5 min Auto (fan 4), 7 min Manual Fan 2
    };

    const samples = buildSyntheticDriveSteps(bp).filter((s) => s.powerState === 'DRIVING');
    const agg = aggregateTripHvacObservations(
      startMs,
      startMs + 12 * 60_000,
      12,
      samples.map((s) => ({
        vehicle_measured_at_ms: s.vehicleMeasuredAtMs,
        outside_temp_c: s.outsideTempC,
        cabin_temp_c: s.cabinTempC,
        setpoint_temp_c: s.setpointTempC,
        hvac_active: s.hvacActive === null ? null : s.hvacActive ? 1 : 0,
        hvac_auto: s.hvacAuto === null ? null : s.hvacAuto ? 1 : 0,
        fan_speed: s.fanSpeed,
      }))
    );

    assert.equal(agg.hasSufficientHvacCoverage, true);
    assert.ok(agg.hvacCoverageRatio >= 0.9);
    // Heating demand = (22.0 - 6.0) = 16 C over ~11.5-12 observed minutes, cooling = 0
    assert.ok((agg.heatingDemandMeanC ?? 0) > 15.5);
    assert.equal(agg.coolingDemandMeanC, 0);
    // Auto ratio reflects ~4.5/12 (~0.375..0.45), NOT 0 or 1
    assert.ok((agg.hvacAutoRatio ?? 0) > 0.30 && (agg.hvacAutoRatio ?? 0) < 0.55);
    // Time-weighted fan speed sits strictly between 2 and 4
    assert.ok((agg.fanSpeedTimeWeighted ?? 0) > 2.4 && (agg.fanSpeedTimeWeighted ?? 0) < 3.2);
    assert.equal(agg.segments.length, 2);
    assert.match(agg.hvacSummaryTr, /Otomatik .* → Fan 2/);
  });

  it('9. refuses to extrapolate a single observation across a 25-minute trip and never treats missing HVAC as off', () => {
    const startMs = Date.UTC(2026, 11, 2, 9, 0, 0);
    // Single isolated observation at minute 10 of a 25-minute trip
    const singleObsAgg = aggregateTripHvacObservations(startMs, startMs + 25 * 60_000, 25, [
      {
        vehicle_measured_at_ms: startMs + 10 * 60_000,
        outside_temp_c: 8.0,
        cabin_temp_c: 19.0,
        setpoint_temp_c: 22.0,
        hvac_active: 1,
        hvac_auto: 1,
        fan_speed: 3,
      },
    ]);
    assert.equal(singleObsAgg.hasSufficientHvacCoverage, false);
    assert.ok(singleObsAgg.hvacCoverageRatio < 0.15, 'Single sample must never extrapolate to whole trip');

    // Full 10-minute trip where HVAC fields are null/missing
    const nullObs = Array.from({ length: 10 }, (_, m) => ({
      vehicle_measured_at_ms: startMs + m * 60_000,
      outside_temp_c: 10.0,
      cabin_temp_c: 18.0,
      setpoint_temp_c: null,
      hvac_active: null,
      hvac_auto: null,
      fan_speed: null,
    }));
    const missingHvacAgg = aggregateTripHvacObservations(startMs, startMs + 10 * 60_000, 10, nullObs);
    assert.equal(missingHvacAgg.hasSufficientHvacCoverage, false);
    assert.equal(missingHvacAgg.hvacCoverageRatio, 0);
    assert.equal(missingHvacAgg.hvacActiveRatio, null, 'Missing HVAC must remain null, never 0 (off)');
  });

  it('10. withholds score during insufficient calibration, prevents train/eval data leakage, maps expected=actual to 50, and selects Normal CDF vs Empirical Percentiles', async () => {
    // A. Insufficient calibration (< 8 valid trips)
    const fiveTrips: ModelTripFeatures[] = Array.from({ length: 5 }, (_, i) => ({
      id: `t-${i}`,
      distanceKm: 15,
      durationMinutes: 22,
      actualConsumptionKwhPer100Km: 17 + i * 0.3,
      routeBearingDeg: 45,
      heatingDemandMeanC: 5,
      coolingDemandMeanC: 0,
      hvacAutoRatio: 1,
      fanSpeedTimeWeighted: 3,
      hasFanSpeedCoverage: true,
      warmupCooldownDeltaC: 4,
    }));
    const evalTrip: ModelTripFeatures = { ...fiveTrips[0], id: 'eval-trip' };
    assert.equal(predictExpectedConsumption(evalTrip, fiveTrips), null);

    // B. Strict leakage check: throws if evaluation trip is inside trainingTrips
    assert.throws(
      () => predictExpectedConsumption(fiveTrips[0], [...fiveTrips, ...fiveTrips]),
      /Data leakage detected/
    );

    // C. Normal CDF when historical residuals are Gaussian, with 50 = "as expected"
    const gaussianResiduals = [-0.95, -0.62, -0.41, -0.22, -0.08, 0.07, 0.21, 0.39, 0.64, 0.97, -0.15, 0.14];
    const asExpectedNormal = scoreTripEfficiency(18.0, 18.0, gaussianResiduals);
    assert.equal(asExpectedNormal.scoringMethod, 'NORMAL_CDF');
    assert.equal(asExpectedNormal.score, 50);

    const efficientNormal = scoreTripEfficiency(17.1, 18.0, gaussianResiduals);
    assert.ok((efficientNormal.score ?? 0) > 80);

    // D. Empirical Percentiles when historical residuals have extreme skew / outlier kurtosis (rejecting normality!)
    const skewedHeavyTailedResiduals = [
      -0.3, -0.25, -0.2, -0.18, -0.15, -0.12, -0.1, -0.05, 0.08, 0.15, 0.22, 4.8, 5.4,
    ];
    const empiricalEval = scoreTripEfficiency(17.8, 18.0, skewedHeavyTailedResiduals);
    assert.equal(empiricalEval.distribution.normalJustified, false);
    assert.equal(empiricalEval.scoringMethod, 'EMPIRICAL_PERCENTILE');
    assert.ok((empiricalEval.score ?? 0) > 50);
    assert.equal(scoreTripEfficiency(18.0, 18.0, skewedHeavyTailedResiduals).score, 50);

    // E. Full end-to-end Worker API + D1 fleet verification
    const db = createMigratedDb();
    await seedSyntheticFleetIntoD1(db);
    const token = 'secret-readonly-test-token-12345';
    const env: Env = { DB: db, TRIP_API_TOKEN: token, TELEMETRY_PROVIDER: 'synthetic' };

    const denied = await handleFetch(new Request('https://trips.example/api/v1/trips'), env);
    assert.equal(denied.status, 401);

    const postDenied = await handleFetch(
      new Request('https://trips.example/api/v1/trips', {
        method: 'POST',
        headers: { authorization: `Bearer ${token}` },
      }),
      env
    );
    assert.equal(postDenied.status, 405);

    const okList = await handleFetch(
      new Request('https://trips.example/api/v1/trips', {
        headers: { authorization: `Bearer ${token}` },
      }),
      env
    );
    assert.equal(okList.status, 200);
    const body = (await okList.json()) as {
      trips: Array<{
        id: string;
        efficiencyScore: number | null;
        scoringMethod: string | null;
        dataStatusLabel: string;
        hvacSummary: string;
      }>;
    };
    assert.equal(body.trips.length, 16);

    // Initial trips start as 'Kalibrasyon sürüyor' (< 10 trips), then are automatically backfilled once calibration completes
    const trip1 = body.trips.find((t) => t.id === 'syn-trip-001')!;
    assert.notEqual(trip1.efficiencyScore, null);
    assert.equal(trip1.dataStatusLabel, 'Puanlandı');

    // Trip 13 (Auto -> Fan 2) is scored and carries Turkish transition summary
    const trip13 = body.trips.find((t) => t.id === 'syn-trip-013')!;
    assert.notEqual(trip13.efficiencyScore, null);
    assert.ok((trip13.efficiencyScore ?? 0) > 55);
    assert.equal(trip13.dataStatusLabel, 'Puanlandı');
    assert.match(trip13.hvacSummary, /Otomatik .* → Fan 2/);

    // Trip 15 (missing HVAC) and Trip 16 (short trip between polls) withhold score as "Klima verisi yetersiz"
    const trip15 = body.trips.find((t) => t.id === 'syn-trip-015')!;
    assert.equal(trip15.efficiencyScore, null);
    assert.equal(trip15.dataStatusLabel, 'Klima verisi yetersiz');

    const trip16 = body.trips.find((t) => t.id === 'syn-trip-016')!;
    assert.equal(trip16.efficiencyScore, null);
    assert.equal(trip16.dataStatusLabel, 'Klima verisi yetersiz');

    // Separate live provider fails closed with explicit missing requirements
    const liveProvider = new UnconfiguredLiveTelemetryProvider();
    await assert.rejects(
      () => liveProvider.pollSample({ nowMs: Date.now(), timeoutMs: 1000 }),
      (err: unknown) =>
        err instanceof LiveProviderUnverifiedError && err.missingRequirements.length >= 3
    );

    db.close();
  });

  it('11. calculates and freezes the efficiency curve every Monday at 06:00 Europe/Istanbul (03:00 UTC)', async () => {
    // 2026-12-28 is a Monday. 06:00+03:00 == 03:00:00Z.
    const sunNight = Date.parse('2026-12-27T22:00:00Z'); // Mon 01:00 Istanbul (before 06:00)
    const mon0559 = Date.parse('2026-12-28T02:59:59Z');  // Mon 05:59:59 Istanbul
    const mon0600 = Date.parse('2026-12-28T03:00:00Z');  // Mon 06:00:00 Istanbul
    const tueNoon = Date.parse('2026-12-29T09:00:00Z');  // Tue 12:00 Istanbul
    const nextMon0600 = Date.parse('2027-01-04T03:00:00Z');

    assert.equal(getMostRecentMonday0600IstanbulMs(sunNight).weekKey, '2026-12-21T06:00+03:00');
    assert.equal(getMostRecentMonday0600IstanbulMs(mon0559).weekKey, '2026-12-21T06:00+03:00');
    assert.equal(getMostRecentMonday0600IstanbulMs(mon0600).weekKey, '2026-12-28T06:00+03:00');
    assert.equal(getMostRecentMonday0600IstanbulMs(tueNoon).weekKey, '2026-12-28T06:00+03:00');
    assert.equal(getMostRecentMonday0600IstanbulMs(mon0600).nextRefreshMs, nextMon0600);

    const db = createMigratedDb();
    // Seed 12 valid trips before Monday 2026-12-28 06:00 Istanbul
    for (let i = 0; i < 12; i++) {
      await db
        .prepare(
          `INSERT INTO trips (
             id, source_key, dedup_key, ended_measured_at_ms, recorded_at_ms,
             duration_minutes, distance_km, actual_consumption_kwh_per_100km,
             outside_temp_mean_c, cabin_temp_end_c, heating_degree_minutes, cooling_degree_minutes,
             hvac_active_ratio, hvac_auto_ratio, hvac_summary, hvac_segments_json,
             observation_count, observation_coverage_ratio, hvac_coverage_ratio,
             data_status_label, model_version
           ) VALUES (?, 'src', ?, ?, ?, ?, ?, ?, 10, 21, 150, 0, 1, 1, 'Auto', '[]', 20, 1, 1, 'OK', 'v1')`
        )
        .bind(
          `wk-t-${i}`,
          `wk-dk-${i}`,
          mon0559 - (12 - i) * 3600_000,
          mon0559,
          20 + i,
          15 + i * 2,
          19 + (i % 4) * 1.4
        )
        .run();
    }

    const snap1 = await ensureWeeklyEfficiencyCurve(db, 'src', mon0600);
    assert.ok(snap1);
    assert.equal(snap1.weekKey, '2026-12-28T06:00+03:00');
    assert.equal(snap1.isBootstrap, false);
    assert.equal(snap1.sampleCount, 12);

    // Insert a new trip mid-week; curve must stay frozen at 12 samples until next Monday 06:00!
    await db
      .prepare(
        `INSERT INTO trips (
           id, source_key, dedup_key, ended_measured_at_ms, recorded_at_ms,
           duration_minutes, distance_km, actual_consumption_kwh_per_100km,
           outside_temp_mean_c, cabin_temp_end_c, heating_degree_minutes, cooling_degree_minutes,
           hvac_active_ratio, hvac_auto_ratio, hvac_summary, hvac_segments_json,
           observation_count, observation_coverage_ratio, hvac_coverage_ratio,
           data_status_label, model_version
         ) VALUES ('wk-t-mid', 'src', 'wk-dk-mid', ?, ?, 30, 25, 22, 10, 21, 150, 0, 1, 1, 'Auto', '[]', 20, 1, 1, 'OK', 'v1')`
      )
      .bind(tueNoon, tueNoon)
      .run();

    const snapMid = await ensureWeeklyEfficiencyCurve(db, 'src', tueNoon + 60_000);
    assert.ok(snapMid);
    assert.equal(snapMid.weekKey, '2026-12-28T06:00+03:00');
    assert.equal(snapMid.sampleCount, 12, 'Mid-week call must keep Monday snapshot frozen');

    // On next Monday 06:00 Istanbul, snapshot refreshes to include the mid-week trip (13 samples)!
    const snapNext = await ensureWeeklyEfficiencyCurve(db, 'src', nextMon0600);
    assert.ok(snapNext);
    assert.equal(snapNext.weekKey, '2027-01-04T06:00+03:00');
    assert.equal(snapNext.sampleCount, 13);

    db.close();
  });

  it('12. prevents urban-trained negative speed slopes from collapsing long-distance highway predictions', () => {
    const urbanTraining: ModelTripFeatures[] = [
      { id: 'u1', distanceKm: 4.5, durationMinutes: 17, actualConsumptionKwhPer100Km: 42.0, routeBearingDeg: 115, heatingDemandMeanC: 16, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 6 },
      { id: 'u2', distanceKm: 7.0, durationMinutes: 13.5, actualConsumptionKwhPer100Km: 35.0, routeBearingDeg: 228, heatingDemandMeanC: 16, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 1 },
      { id: 'u3', distanceKm: 13.0, durationMinutes: 22.5, actualConsumptionKwhPer100Km: 31.3, routeBearingDeg: 297, heatingDemandMeanC: 20, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 6.5 },
      { id: 'u4', distanceKm: 24.0, durationMinutes: 44.0, actualConsumptionKwhPer100Km: 27.2, routeBearingDeg: 119, heatingDemandMeanC: 25, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 0 },
      { id: 'u5', distanceKm: 25.0, durationMinutes: 25.2, actualConsumptionKwhPer100Km: 29.5, routeBearingDeg: 33, heatingDemandMeanC: 19, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 4 },
      { id: 'u6', distanceKm: 28.0, durationMinutes: 24.5, actualConsumptionKwhPer100Km: 17.6, routeBearingDeg: 291, heatingDemandMeanC: 19, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 4.5 },
      { id: 'u7', distanceKm: 62.7, durationMinutes: 64.0, actualConsumptionKwhPer100Km: 20.3, routeBearingDeg: 47, heatingDemandMeanC: 19, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 4 },
      { id: 'u8', distanceKm: 39.0, durationMinutes: 31.0, actualConsumptionKwhPer100Km: 21.0, routeBearingDeg: 125, heatingDemandMeanC: 16, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 3 },
      { id: 'u9', distanceKm: 27.7, durationMinutes: 31.6, actualConsumptionKwhPer100Km: 17.6, routeBearingDeg: 291, heatingDemandMeanC: 23, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 0.5 },
      { id: 'u10', distanceKm: 28.0, durationMinutes: 28.0, actualConsumptionKwhPer100Km: 27.9, routeBearingDeg: 111, heatingDemandMeanC: 20, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 4 },
      { id: 'u11', distanceKm: 20.0, durationMinutes: 21.5, actualConsumptionKwhPer100Km: 21.7, routeBearingDeg: 267, heatingDemandMeanC: 17, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 0.5 },
      { id: 'u12', distanceKm: 19.2, durationMinutes: 19.2, actualConsumptionKwhPer100Km: 21.2, routeBearingDeg: 343, heatingDemandMeanC: 21, coolingDemandMeanC: 0, hvacAutoRatio: 0, fanSpeedTimeWeighted: null, hasFanSpeedCoverage: false, warmupCooldownDeltaC: 2.5 },
    ];
    const highwayTrip: ModelTripFeatures = {
      id: 'hwy-107',
      distanceKm: 107.42,
      durationMinutes: 65.19,
      actualConsumptionKwhPer100Km: 25.0,
      routeBearingDeg: 291,
      heatingDemandMeanC: 23,
      coolingDemandMeanC: 0,
      hvacAutoRatio: 0,
      fanSpeedTimeWeighted: null,
      hasFanSpeedCoverage: false,
      warmupCooldownDeltaC: 0.5,
    };
    const pred = predictExpectedConsumption(highwayTrip, urbanTraining);
    assert.ok(pred);
    assert.ok(
      pred.expectedConsumptionKwhPer100Km >= 22.0 && pred.expectedConsumptionKwhPer100Km <= 34.0,
      `Expected highway prediction in [22, 34], got ${pred.expectedConsumptionKwhPer100Km}`
    );
    const scored = scoreTripEfficiency(25.0, pred.expectedConsumptionKwhPer100Km, [-6, -4, -2, -1, 0, 1, 2, 4, 6, -3, 3, 0]);
    assert.ok(scored.score !== null && scored.score >= 30 && scored.score <= 80, `Expected reasonable highway score, got ${scored.score}`);
  });
});

