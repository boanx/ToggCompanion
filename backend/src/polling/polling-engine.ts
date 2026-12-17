import type {
  CanonicalDrivingState,
  CompletedTripSummary,
  D1Database,
  HvacTimelineSegment,
  ResidualDistributionSummary,
  ScoreWithheldReason,
  ScoringMethod,
  StoredTripRecord,
  TelemetryProvider,
  TelemetrySample,
  VehicleQuickSnapshot,
} from '../types.ts';
import {
  aggregateTripHvacObservations,
  type StoredObservationRow,
} from '../model/hvac-aggregator.ts';
import {
  CONSUMPTION_MODEL_VERSION,
  computeOutOfSampleResiduals,
  predictExpectedConsumption,
  type ModelTripFeatures,
} from '../model/consumption-model.ts';
import {
  analyzeResidualDistribution,
  scoreTripEfficiency,
} from '../model/efficiency-scorer.ts';

export const PARKED_POLL_INTERVAL_MS = 5 * 60_000;
export const DRIVING_POLL_INTERVAL_MS = 1 * 60_000;
export const LEASE_TTL_MS = 45_000;

export interface PollTickOutcome {
  outcome:
    | 'NOT_DUE'
    | 'LEASE_BUSY'
    | 'POLLED_PARKED'
    | 'POLLED_DRIVING'
    | 'POLLED_STALE_OR_DELAYED'
    | 'ERROR_BACKOFF';
  providerCalled: boolean;
  drivingState: CanonicalDrivingState;
  nextPollAtMs: number;
  recordedTripId: string | null;
  errorMessage?: string;
}

interface PollerStateRow {
  id: string;
  driving_state: CanonicalDrivingState;
  next_poll_at_ms: number;
  lease_owner: string | null;
  lease_expires_at_ms: number;
  consecutive_failures: number;
  last_attempt_at_ms: number | null;
  last_success_receipt_at_ms: number | null;
  last_vehicle_measured_at_ms: number | null;
  last_seen_completed_key: string | null;
  active_drive_started_measured_at_ms: number | null;
  active_drive_start_lat: number | null;
  active_drive_start_lon: number | null;
  last_error_code: string | null;
  updated_at_ms: number;
}

/**
 * Executes one 1-minute Cron Trigger tick against D1 and `TelemetryProvider`.
 *
 * Enforces:
 * - Zero calls to `TelemetryProvider` when `nowMs < next_poll_at_ms` or when another lease is active.
 * - 5-minute parked cadence vs immediate 1-minute driving cadence.
 * - Zero speed alone (e.g. traffic-light stop) never transitions `DRIVING` -> `PARKED`.
 * - Timeouts, network errors, and stale/delayed samples never transition `DRIVING` -> `PARKED`.
 * - Deduplicated completed-trip ingestion on both `DRIVING -> PARKED` and parked polls.
 */
export async function runScheduledPollTick(
  db: D1Database,
  provider: TelemetryProvider,
  options: { nowMs: number; timeoutMs?: number; workerId?: string }
): Promise<PollTickOutcome> {
  const nowMs = options.nowMs;
  const timeoutMs = Math.max(25, options.timeoutMs ?? 8_000);
  const workerId = options.workerId ?? `worker-${nowMs}-${Math.random().toString(36).slice(2, 8)}`;
  const stateId = provider.sourceKey;

  await db
    .prepare(
      `INSERT OR IGNORE INTO poller_state
         (id, driving_state, next_poll_at_ms, lease_expires_at_ms, consecutive_failures, updated_at_ms)
       VALUES (?, 'UNKNOWN', 0, 0, 0, ?)`
    )
    .bind(stateId, nowMs)
    .run();

  const current = await db
    .prepare('SELECT * FROM poller_state WHERE id = ?')
    .bind(stateId)
    .first<PollerStateRow>();

  if (!current) {
    throw new Error('Failed to initialize poller_state row');
  }

  if (nowMs < Number(current.next_poll_at_ms)) {
    return {
      outcome: 'NOT_DUE',
      providerCalled: false,
      drivingState: current.driving_state,
      nextPollAtMs: Number(current.next_poll_at_ms),
      recordedTripId: null,
    };
  }

  if (nowMs < Number(current.lease_expires_at_ms)) {
    return {
      outcome: 'LEASE_BUSY',
      providerCalled: false,
      drivingState: current.driving_state,
      nextPollAtMs: Number(current.next_poll_at_ms),
      recordedTripId: null,
    };
  }

  const leaseExpiresAt = nowMs + LEASE_TTL_MS;
  const claim = await db
    .prepare(
      `UPDATE poller_state
       SET lease_owner = ?, lease_expires_at_ms = ?, last_attempt_at_ms = ?, updated_at_ms = ?
       WHERE id = ? AND next_poll_at_ms <= ? AND lease_expires_at_ms <= ?`
    )
    .bind(workerId, leaseExpiresAt, nowMs, nowMs, stateId, nowMs, nowMs)
    .run();

  if (claim.meta.changes === 0) {
    return {
      outcome: 'LEASE_BUSY',
      providerCalled: false,
      drivingState: current.driving_state,
      nextPollAtMs: Number(current.next_poll_at_ms),
      recordedTripId: null,
    };
  }

  // Bounded timeout around provider call
  let sample: TelemetrySample;
  try {
    sample = await callWithBoundedTimeout(
      (signal) => provider.pollSample({ nowMs, timeoutMs, signal }),
      timeoutMs
    );
  } catch (err) {
    const errorCode = err instanceof Error ? err.name || 'POLL_FAILED' : 'POLL_FAILED';
    const isMissingSecrets = errorCode === 'LIVE_SECRETS_MISSING';
    const failures = isMissingSecrets ? 0 : Number(current.consecutive_failures) + 1;
    const backoffMs = isMissingSecrets
      ? DRIVING_POLL_INTERVAL_MS
      : computeFailureBackoffMs(current.driving_state, failures);
    const nextPollAtMs = nowMs + backoffMs;

    // Never transition DRIVING -> PARKED on timeout or error!
    await db
      .prepare(
        `UPDATE poller_state
         SET consecutive_failures = ?,
             next_poll_at_ms = ?,
             lease_owner = NULL,
             lease_expires_at_ms = 0,
             last_error_code = ?,
             updated_at_ms = ?
         WHERE id = ? AND lease_owner = ?`
      )
      .bind(failures, nextPollAtMs, errorCode, nowMs, stateId, workerId)
      .run();

    return {
      outcome: 'ERROR_BACKOFF',
      providerCalled: true,
      drivingState: current.driving_state,
      nextPollAtMs,
      recordedTripId: null,
      errorMessage: err instanceof Error ? err.message : String(err),
    };
  }

  const lastMeasured =
    current.last_vehicle_measured_at_ms !== null
      ? Number(current.last_vehicle_measured_at_ms)
      : null;
  const isFresh = lastMeasured === null || sample.vehicleMeasuredAtMs > lastMeasured;
  const isDelayedOutOfOrder = lastMeasured !== null && sample.vehicleMeasuredAtMs < lastMeasured;

  const sampleState = classifyDrivingState(sample, current.driving_state);

  // Store observation with vehicle_measured_at_ms strictly separated from received_at_ms (nowMs).
  // Exact duplicate vehicle_measured_at_ms is ignored via UNIQUE(source_key, vehicle_measured_at_ms).
  await db
    .prepare(
      `INSERT OR IGNORE INTO telemetry_observations (
         source_key, vehicle_measured_at_ms, received_at_ms, driving_state,
         speed_kmh, odometer_km, latitude, longitude,
         outside_temp_c, cabin_temp_c, setpoint_temp_c,
         hvac_active, hvac_auto, fan_speed
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    )
    .bind(
      stateId,
      sample.vehicleMeasuredAtMs,
      nowMs,
      sampleState,
      sample.speedKmh ?? null,
      sample.odometerKm ?? null,
      sample.latitude ?? null,
      sample.longitude ?? null,
      sample.outsideTempC ?? null,
      sample.cabinTempC ?? null,
      sample.setpointTempC ?? null,
      boolToNullableInt(sample.hvacActive),
      boolToNullableInt(sample.hvacAuto),
      sample.fanSpeed ?? null
    )
    .run();

  if (!isFresh) {
    // Stale or delayed sample: NEVER treat as confirming parking and never move last_vehicle_measured_at_ms backwards.
    let recordedTripId: string | null = null;
    let seenKey = current.last_seen_completed_key;
    if (sample.lastCompletedTrip && !isDelayedOutOfOrder) {
      const res = await ingestCompletedTripIfNew(
        db,
        stateId,
        sample.lastCompletedTrip,
        sample.vehicleMeasuredAtMs,
        nowMs,
        current,
        false
      );
      recordedTripId = res.tripId;
      if (res.dedupKey) seenKey = res.dedupKey;
    }

    const effectiveState: CanonicalDrivingState =
      current.driving_state === 'UNKNOWN' ? 'PARKED' : current.driving_state;
    const nextPollAtMs =
      nowMs +
      (effectiveState === 'DRIVING' ? DRIVING_POLL_INTERVAL_MS : PARKED_POLL_INTERVAL_MS);

    await db
      .prepare(
        `UPDATE poller_state
         SET consecutive_failures = 0,
             last_success_receipt_at_ms = ?,
             last_seen_completed_key = ?,
             next_poll_at_ms = ?,
             lease_owner = NULL,
             lease_expires_at_ms = 0,
             last_error_code = NULL,
             updated_at_ms = ?
         WHERE id = ? AND lease_owner = ?`
      )
      .bind(nowMs, seenKey, nextPollAtMs, nowMs, stateId, workerId)
      .run();

    return {
      outcome: 'POLLED_STALE_OR_DELAYED',
      providerCalled: true,
      drivingState: current.driving_state,
      nextPollAtMs,
      recordedTripId,
    };
  }

  // Fresh sample! Determine driving state transition and next poll cadence.
  const nextDrivingState: CanonicalDrivingState =
    sampleState === 'UNKNOWN'
      ? current.driving_state === 'DRIVING'
        ? 'DRIVING'
        : 'PARKED'
      : sampleState;

  let activeDriveStartMs = current.active_drive_started_measured_at_ms;
  let activeStartLat = current.active_drive_start_lat;
  let activeStartLon = current.active_drive_start_lon;
  let lastSeenKey = current.last_seen_completed_key;
  let recordedTripId: string | null = null;

  if (nextDrivingState === 'DRIVING') {
    if (current.driving_state !== 'DRIVING' || activeDriveStartMs === null) {
      activeDriveStartMs = sample.vehicleMeasuredAtMs;
      activeStartLat = sample.latitude ?? null;
      activeStartLon = sample.longitude ?? null;
    }
  } else if (nextDrivingState === 'PARKED') {
    const transitionedFromDriving = current.driving_state === 'DRIVING';
    let summaryToProcess = sample.lastCompletedTrip;
    if (!summaryToProcess && transitionedFromDriving && provider.fetchFinalTripSummary) {
      try {
        summaryToProcess = await callWithBoundedTimeout(
          (signal) => provider.fetchFinalTripSummary!({ nowMs, timeoutMs, signal }),
          timeoutMs
        );
      } catch {
        // Keep moving cleanly; summary will also be checked on subsequent parked polls.
      }
    }

    if (summaryToProcess) {
      const ingested = await ingestCompletedTripIfNew(
        db,
        stateId,
        summaryToProcess,
        sample.vehicleMeasuredAtMs,
        nowMs,
        current,
        !transitionedFromDriving
      );
      recordedTripId = ingested.tripId;
      if (ingested.dedupKey) {
        lastSeenKey = ingested.dedupKey;
      }
    }

    activeDriveStartMs = null;
    activeStartLat = null;
    activeStartLon = null;
  }

  const nextPollAtMs =
    nowMs +
    (nextDrivingState === 'DRIVING' ? DRIVING_POLL_INTERVAL_MS : PARKED_POLL_INTERVAL_MS);

  const quickSnapshot: VehicleQuickSnapshot = {
    vehicleMeasuredAtMs: sample.vehicleMeasuredAtMs,
    drivingState: nextDrivingState,
    batterySoc: sample.batterySoc ?? null,
    estimatedRangeKm: sample.estimatedRangeKm ?? null,
    isCharging: sample.isCharging ?? null,
    chargePowerKw: sample.chargePowerKw ?? null,
    lowVoltageSoc: sample.lowVoltageSoc ?? null,
    isLocked: sample.isLocked ?? null,
    odometerKm: sample.odometerKm ?? null,
    outsideTempC: sample.outsideTempC ?? null,
    cabinTempC: sample.cabinTempC ?? null,
    latitude: sample.latitude ?? null,
    longitude: sample.longitude ?? null,
  };

  await db
    .prepare(
      `UPDATE poller_state
       SET driving_state = ?,
           next_poll_at_ms = ?,
           lease_owner = NULL,
           lease_expires_at_ms = 0,
           consecutive_failures = 0,
           last_success_receipt_at_ms = ?,
           last_vehicle_measured_at_ms = ?,
           last_seen_completed_key = ?,
           active_drive_started_measured_at_ms = ?,
           active_drive_start_lat = ?,
           active_drive_start_lon = ?,
           latest_snapshot_json = ?,
           last_error_code = NULL,
           updated_at_ms = ?
       WHERE id = ? AND lease_owner = ?`
    )
    .bind(
      nextDrivingState,
      nextPollAtMs,
      nowMs,
      sample.vehicleMeasuredAtMs,
      lastSeenKey,
      activeDriveStartMs,
      activeStartLat,
      activeStartLon,
      JSON.stringify(quickSnapshot),
      nowMs,
      stateId,
      workerId
    )
    .run();

  return {
    outcome: nextDrivingState === 'DRIVING' ? 'POLLED_DRIVING' : 'POLLED_PARKED',
    providerCalled: true,
    drivingState: nextDrivingState,
    nextPollAtMs,
    recordedTripId,
  };
}

/**
 * Classifies driving vs parked state from a sample.
 * Zero speed alone NEVER indicates parking (e.g., stopped at a red traffic light in READY/DRIVING).
 */
export function classifyDrivingState(
  sample: TelemetrySample,
  previousState: CanonicalDrivingState
): CanonicalDrivingState {
  const power = (sample.powerState || 'UNKNOWN').toUpperCase();
  const hasPositiveSpeed = sample.speedKmh !== null && sample.speedKmh > 0;

  if (sample.isReadyToDrive === true || hasPositiveSpeed) {
    return 'DRIVING';
  }
  if (power === 'DRIVING' || power === 'READY' || power === 'DRIVE' || power === 'MOVING') {
    if (sample.isReadyToDrive === false) {
      return 'PARKED';
    }
    return 'DRIVING';
  }

  const explicitParkedPower =
    power === 'PARKED' ||
    power === 'SLEEP' ||
    power === 'DEEP_SLEEP' ||
    power === 'IGNITION_OFF';

  const accessoryNotReady =
    (power === 'ACCESSORY' || power === 'ON') && sample.isReadyToDrive === false;

  if ((explicitParkedPower || accessoryNotReady) && !hasPositiveSpeed) {
    return 'PARKED';
  }

  // Ambiguous state (e.g. powerState === 'UNKNOWN' with speed === 0): preserve DRIVING during traffic stop!
  if (previousState === 'DRIVING') {
    return 'DRIVING';
  }
  return 'UNKNOWN';
}

export function computeFailureBackoffMs(
  currentState: CanonicalDrivingState,
  consecutiveFailures: number
): number {
  const f = Math.max(1, consecutiveFailures);
  if (currentState === 'DRIVING') {
    // 2 min, 4 min, 8 min, capped at 15 min
    return Math.min(15 * 60_000, DRIVING_POLL_INTERVAL_MS * Math.pow(2, Math.min(f, 4)));
  }
  // Parked / Unknown: 5 min, 10 min, 20 min, capped at 30 min
  return Math.min(30 * 60_000, PARKED_POLL_INTERVAL_MS * Math.pow(2, Math.min(f - 1, 3)));
}

export function buildTripDedupKey(
  sourceKey: string,
  summary: CompletedTripSummary,
  fallbackMeasuredAtMs: number
): string {
  if (summary.tripId && summary.tripId.trim().length > 0) {
    return `${sourceKey}:id:${summary.tripId.trim()}`;
  }
  const endSec = Math.round((summary.endedAtMs ?? fallbackMeasuredAtMs) / 1000);
  const distFixed = summary.distanceKm.toFixed(2);
  const durFixed = summary.durationMinutes.toFixed(1);
  const consFixed = summary.averageConsumptionKwhPer100Km.toFixed(2);
  return `${sourceKey}:end:${endSec}:${distFixed}:${durFixed}:${consFixed}`;
}

async function ingestCompletedTripIfNew(
  db: D1Database,
  sourceKey: string,
  summary: CompletedTripSummary,
  sampleMeasuredAtMs: number,
  nowMs: number,
  state: PollerStateRow,
  capturedWhileParked: boolean
): Promise<{ tripId: string | null; dedupKey: string | null }> {
  if (
    !Number.isFinite(summary.distanceKm) ||
    summary.distanceKm <= 0 ||
    !Number.isFinite(summary.durationMinutes) ||
    summary.durationMinutes <= 0 ||
    !Number.isFinite(summary.averageConsumptionKwhPer100Km) ||
    summary.averageConsumptionKwhPer100Km <= 0
  ) {
    return { tripId: null, dedupKey: null };
  }

  const dedupKey = buildTripDedupKey(sourceKey, summary, sampleMeasuredAtMs);
  if (state.last_seen_completed_key === dedupKey) {
    return { tripId: null, dedupKey };
  }

  const existing = await db
    .prepare('SELECT id FROM trips WHERE dedup_key = ?')
    .bind(dedupKey)
    .first<{ id: string }>();
  if (existing) {
    return { tripId: null, dedupKey };
  }

  const endedAtMs = summary.endedAtMs ?? sampleMeasuredAtMs;
  const startedAtMs =
    summary.startedAtMs ??
    state.active_drive_started_measured_at_ms ??
    endedAtMs - Math.round(summary.durationMinutes * 60_000);

  // Query driving observations recorded within this trip's measurement window
  const obsResult = await db
    .prepare(
      `SELECT vehicle_measured_at_ms, outside_temp_c, cabin_temp_c, setpoint_temp_c,
              hvac_active, hvac_auto, fan_speed, latitude, longitude
       FROM telemetry_observations
       WHERE source_key = ?
         AND driving_state = 'DRIVING'
         AND vehicle_measured_at_ms >= ?
         AND vehicle_measured_at_ms <= ?
       ORDER BY vehicle_measured_at_ms ASC`
    )
    .bind(sourceKey, startedAtMs - 30_000, endedAtMs + 30_000)
    .all<StoredObservationRow & { latitude: number | null; longitude: number | null }>();

  const observations = obsResult.results;
  const hvacAgg = aggregateTripHvacObservations(
    startedAtMs,
    endedAtMs,
    summary.durationMinutes,
    observations
  );

  const firstCoordObs = observations.find((o) => o.latitude !== null && o.longitude !== null);
  const lastCoordObs = [...observations]
    .reverse()
    .find((o) => o.latitude !== null && o.longitude !== null);

  const startLat = summary.startLatitude ?? state.active_drive_start_lat ?? firstCoordObs?.latitude ?? null;
  const startLon = summary.startLongitude ?? state.active_drive_start_lon ?? firstCoordObs?.longitude ?? null;
  const endLat = summary.endLatitude ?? lastCoordObs?.latitude ?? null;
  const endLon = summary.endLongitude ?? lastCoordObs?.longitude ?? null;

  const bearing = computeBearingDegrees(startLat, startLon, endLat, endLon);
  const sector = bearing !== null ? bearingToTurkishSector(bearing) : null;
  const avgSpeedKmh = Number((summary.distanceKm / (summary.durationMinutes / 60)).toFixed(1));
  const capturedBetweenPolls = capturedWhileParked && observations.length === 0;

  const tripId =
    summary.tripId && summary.tripId.trim().length > 0
      ? summary.tripId.trim()
      : `trip-${endedAtMs}-${Math.abs(simpleHash(dedupKey)).toString(36)}`;

  // Score against strictly prior historical trips (evaluation trip is NOT in DB yet -> zero leakage!)
  let expectedKwhPer100Km: number | null = null;
  let residualKwhPer100Km: number | null = null;
  let efficiencyScore: number | null = null;
  let scoringMethod: ScoringMethod | null = null;
  let withheldReason: ScoreWithheldReason | null = null;
  let dataStatusLabel = 'Puanlandı';
  let calibrationTripCount = 0;

  if (!hvacAgg.hasSufficientHvacCoverage) {
    withheldReason = 'INSUFFICIENT_HVAC_DATA';
    dataStatusLabel = 'Klima verisi yetersiz';
    calibrationTripCount = await countValidCalibrationTrips(db, sourceKey);
  } else {
    const historicalFeatures = await loadHistoricalCalibrationFeatures(db, sourceKey, tripId);
    calibrationTripCount = historicalFeatures.length;

    const targetFeatures: ModelTripFeatures = {
      id: tripId,
      distanceKm: summary.distanceKm,
      durationMinutes: summary.durationMinutes,
      actualConsumptionKwhPer100Km: summary.averageConsumptionKwhPer100Km,
      routeBearingDeg: bearing,
      heatingDemandMeanC: hvacAgg.heatingDemandMeanC ?? 0,
      coolingDemandMeanC: hvacAgg.coolingDemandMeanC ?? 0,
      hvacAutoRatio: hvacAgg.hvacAutoRatio ?? 0,
      fanSpeedTimeWeighted: hvacAgg.fanSpeedTimeWeighted,
      hasFanSpeedCoverage: hvacAgg.hasFanSpeedCoverage,
      warmupCooldownDeltaC: hvacAgg.warmupCooldownDeltaC,
    };

    const prediction = predictExpectedConsumption(targetFeatures, historicalFeatures);
    if (!prediction) {
      withheldReason = 'INSUFFICIENT_CALIBRATION';
      dataStatusLabel = 'Kalibrasyon sürüyor';
    } else {
      expectedKwhPer100Km = prediction.expectedConsumptionKwhPer100Km;
      residualKwhPer100Km = prediction.residualKwhPer100Km;
      calibrationTripCount = prediction.calibrationTripCount;

      const loocvResiduals = computeOutOfSampleResiduals(historicalFeatures);
      const scored = scoreTripEfficiency(
        summary.averageConsumptionKwhPer100Km,
        expectedKwhPer100Km,
        loocvResiduals
      );

      if (scored.score === null) {
        withheldReason = scored.withheldReason ?? 'INSUFFICIENT_CALIBRATION';
        dataStatusLabel = 'Kalibrasyon sürüyor';
      } else {
        efficiencyScore = scored.score;
        scoringMethod = scored.scoringMethod;
        dataStatusLabel = 'Puanlandı';
      }
    }
  }

  const inserted = await db
    .prepare(
      `INSERT OR IGNORE INTO trips (
         id, source_key, dedup_key, source_trip_id,
         started_measured_at_ms, ended_measured_at_ms, recorded_at_ms,
         duration_minutes, distance_km, actual_consumption_kwh_per_100km, avg_speed_kmh,
         start_lat, start_lon, end_lat, end_lon, route_bearing_deg, route_sector,
         outside_temp_mean_c, cabin_temp_start_c, cabin_temp_end_c, setpoint_mean_c,
         heating_degree_minutes, cooling_degree_minutes, warmup_cooldown_delta_c,
         hvac_active_ratio, hvac_auto_ratio, fan_speed_time_weighted,
         hvac_summary, hvac_segments_json,
         observation_count, observation_coverage_ratio, hvac_coverage_ratio,
         expected_consumption_kwh_per_100km, residual_kwh_per_100km,
         efficiency_score, scoring_method, score_withheld_reason,
         data_status_label, model_version, calibration_trip_count, captured_between_polls
       ) VALUES (
         ?, ?, ?, ?,
         ?, ?, ?,
         ?, ?, ?, ?,
         ?, ?, ?, ?, ?, ?,
         ?, ?, ?, ?,
         ?, ?, ?,
         ?, ?, ?,
         ?, ?,
         ?, ?, ?,
         ?, ?,
         ?, ?, ?,
         ?, ?, ?, ?
       )`
    )
    .bind(
      tripId,
      sourceKey,
      dedupKey,
      summary.tripId ?? null,
      startedAtMs,
      endedAtMs,
      nowMs,
      Number(summary.durationMinutes.toFixed(2)),
      Number(summary.distanceKm.toFixed(2)),
      Number(summary.averageConsumptionKwhPer100Km.toFixed(2)),
      avgSpeedKmh,
      startLat,
      startLon,
      endLat,
      endLon,
      bearing,
      sector,
      hvacAgg.outsideTempMeanC,
      hvacAgg.cabinTempStartC,
      hvacAgg.cabinTempEndC,
      hvacAgg.setpointMeanC,
      hvacAgg.heatingDegreeMinutes,
      hvacAgg.coolingDegreeMinutes,
      hvacAgg.warmupCooldownDeltaC,
      hvacAgg.hvacActiveRatio,
      hvacAgg.hvacAutoRatio,
      hvacAgg.fanSpeedTimeWeighted,
      hvacAgg.hvacSummaryTr,
      JSON.stringify(hvacAgg.segments),
      hvacAgg.observationCount,
      hvacAgg.observationCoverageRatio,
      hvacAgg.hvacCoverageRatio,
      expectedKwhPer100Km,
      residualKwhPer100Km,
      efficiencyScore,
      scoringMethod,
      withheldReason,
      dataStatusLabel,
      CONSUMPTION_MODEL_VERSION,
      calibrationTripCount,
      capturedBetweenPolls ? 1 : 0
    )
    .run();

  return {
    tripId: inserted.meta.changes > 0 ? tripId : null,
    dedupKey,
  };
}

interface CalibrationRow {
  id: string;
  distance_km: number;
  duration_minutes: number;
  actual_consumption_kwh_per_100km: number;
  route_bearing_deg: number | null;
  heating_degree_minutes: number | null;
  cooling_degree_minutes: number | null;
  hvac_auto_ratio: number | null;
  fan_speed_time_weighted: number | null;
  warmup_cooldown_delta_c: number | null;
  hvac_coverage_ratio: number;
}

async function countValidCalibrationTrips(db: D1Database, sourceKey: string): Promise<number> {
  const row = await db
    .prepare(
      `SELECT COUNT(*) AS cnt FROM trips
       WHERE source_key = ? AND hvac_coverage_ratio >= 0.60 AND distance_km >= 1.0`
    )
    .bind(sourceKey)
    .first<{ cnt: number }>();
  return row ? Number(row.cnt) : 0;
}

export async function loadHistoricalCalibrationFeatures(
  db: D1Database,
  sourceKey: string,
  excludeTripId?: string
): Promise<ModelTripFeatures[]> {
  const rows = await db
    .prepare(
      `SELECT id, distance_km, duration_minutes, actual_consumption_kwh_per_100km,
              route_bearing_deg, heating_degree_minutes, cooling_degree_minutes,
              hvac_auto_ratio, fan_speed_time_weighted, warmup_cooldown_delta_c,
              hvac_coverage_ratio
       FROM trips
       WHERE source_key = ?
         AND hvac_coverage_ratio >= 0.60
         AND distance_km >= 1.0
       ORDER BY ended_measured_at_ms ASC`
    )
    .bind(sourceKey)
    .all<CalibrationRow>();

  return rows.results
    .filter((r) => r.id !== excludeTripId)
    .map((r) => {
      const obsMins = Math.max(1, Number(r.duration_minutes) * Number(r.hvac_coverage_ratio));
      return {
        id: String(r.id),
        distanceKm: Number(r.distance_km),
        durationMinutes: Number(r.duration_minutes),
        actualConsumptionKwhPer100Km: Number(r.actual_consumption_kwh_per_100km),
        routeBearingDeg: r.route_bearing_deg !== null ? Number(r.route_bearing_deg) : null,
        heatingDemandMeanC:
          r.heating_degree_minutes !== null ? Number(r.heating_degree_minutes) / obsMins : 0,
        coolingDemandMeanC:
          r.cooling_degree_minutes !== null ? Number(r.cooling_degree_minutes) / obsMins : 0,
        hvacAutoRatio: r.hvac_auto_ratio !== null ? Number(r.hvac_auto_ratio) : 0,
        fanSpeedTimeWeighted:
          r.fan_speed_time_weighted !== null ? Number(r.fan_speed_time_weighted) : null,
        hasFanSpeedCoverage: r.fan_speed_time_weighted !== null,
        warmupCooldownDeltaC:
          r.warmup_cooldown_delta_c !== null ? Number(r.warmup_cooldown_delta_c) : null,
      };
    });
}

export async function getCalibrationDistributionForTrip(
  db: D1Database,
  sourceKey: string,
  excludeTripId?: string
): Promise<ResidualDistributionSummary> {
  const features = await loadHistoricalCalibrationFeatures(db, sourceKey, excludeTripId);
  const residuals = computeOutOfSampleResiduals(features);
  return analyzeResidualDistribution(residuals);
}

export async function listStoredTrips(
  db: D1Database,
  limit = 50
): Promise<StoredTripRecord[]> {
  const safeLimit = Math.max(1, Math.min(200, limit));
  const res = await db
    .prepare('SELECT * FROM trips ORDER BY ended_measured_at_ms DESC LIMIT ?')
    .bind(safeLimit)
    .all<Record<string, unknown>>();
  return res.results.map(mapDbRowToTripRecord);
}

export async function getStoredTripById(
  db: D1Database,
  tripId: string
): Promise<StoredTripRecord | null> {
  const row = await db
    .prepare('SELECT * FROM trips WHERE id = ?')
    .bind(tripId)
    .first<Record<string, unknown>>();
  return row ? mapDbRowToTripRecord(row) : null;
}

function mapDbRowToTripRecord(r: Record<string, unknown>): StoredTripRecord {
  let segments: HvacTimelineSegment[] = [];
  try {
    if (typeof r.hvac_segments_json === 'string') {
      segments = JSON.parse(r.hvac_segments_json) as HvacTimelineSegment[];
    }
  } catch {
    segments = [];
  }

  return {
    id: String(r.id),
    sourceKey: String(r.source_key),
    dedupKey: String(r.dedup_key),
    sourceTripId: r.source_trip_id !== null ? String(r.source_trip_id) : null,
    startedMeasuredAtMs: numOrNull(r.started_measured_at_ms),
    endedMeasuredAtMs: Number(r.ended_measured_at_ms),
    recordedAtMs: Number(r.recorded_at_ms),
    durationMinutes: Number(r.duration_minutes),
    distanceKm: Number(r.distance_km),
    actualConsumptionKwhPer100Km: Number(r.actual_consumption_kwh_per_100km),
    avgSpeedKmh: numOrNull(r.avg_speed_kmh),
    startLat: numOrNull(r.start_lat),
    startLon: numOrNull(r.start_lon),
    endLat: numOrNull(r.end_lat),
    endLon: numOrNull(r.end_lon),
    routeBearingDeg: numOrNull(r.route_bearing_deg),
    routeSector: r.route_sector !== null ? String(r.route_sector) : null,
    outsideTempMeanC: numOrNull(r.outside_temp_mean_c),
    cabinTempStartC: numOrNull(r.cabin_temp_start_c),
    cabinTempEndC: numOrNull(r.cabin_temp_end_c),
    setpointMeanC: numOrNull(r.setpoint_mean_c),
    heatingDegreeMinutes: numOrNull(r.heating_degree_minutes),
    coolingDegreeMinutes: numOrNull(r.cooling_degree_minutes),
    warmupCooldownDeltaC: numOrNull(r.warmup_cooldown_delta_c),
    hvacActiveRatio: numOrNull(r.hvac_active_ratio),
    hvacAutoRatio: numOrNull(r.hvac_auto_ratio),
    fanSpeedTimeWeighted: numOrNull(r.fan_speed_time_weighted),
    hvacSummary: String(r.hvac_summary ?? ''),
    hvacSegments: segments,
    observationCount: Number(r.observation_count ?? 0),
    observationCoverageRatio: Number(r.observation_coverage_ratio ?? 0),
    hvacCoverageRatio: Number(r.hvac_coverage_ratio ?? 0),
    expectedConsumptionKwhPer100Km: numOrNull(r.expected_consumption_kwh_per_100km),
    residualKwhPer100Km: numOrNull(r.residual_kwh_per_100km),
    efficiencyScore: numOrNull(r.efficiency_score),
    scoringMethod: (r.scoring_method as ScoringMethod | null) ?? null,
    scoreWithheldReason: (r.score_withheld_reason as ScoreWithheldReason | null) ?? null,
    dataStatusLabel: String(r.data_status_label ?? ''),
    modelVersion: String(r.model_version ?? CONSUMPTION_MODEL_VERSION),
    calibrationTripCount: Number(r.calibration_trip_count ?? 0),
    capturedBetweenPolls: Number(r.captured_between_polls ?? 0) === 1,
  };
}

function numOrNull(v: unknown): number | null {
  return v === null || v === undefined ? null : Number(v);
}

function boolToNullableInt(v: boolean | null | undefined): number | null {
  if (v === null || v === undefined) return null;
  return v ? 1 : 0;
}

async function callWithBoundedTimeout<T>(
  fn: (signal: AbortSignal) => Promise<T>,
  timeoutMs: number
): Promise<T> {
  const controller = new AbortController();
  let timeoutHandle: ReturnType<typeof setTimeout> | undefined;
  const timeoutPromise = new Promise<never>((_, reject) => {
    timeoutHandle = setTimeout(() => {
      controller.abort();
      const err = new Error(`Vehicle telemetry poll timed out after ${timeoutMs}ms`);
      err.name = 'POLL_TIMEOUT';
      reject(err);
    }, timeoutMs);
  });

  try {
    return await Promise.race([fn(controller.signal), timeoutPromise]);
  } finally {
    if (timeoutHandle !== undefined) {
      clearTimeout(timeoutHandle);
    }
  }
}

export function computeBearingDegrees(
  lat1: number | null,
  lon1: number | null,
  lat2: number | null,
  lon2: number | null
): number | null {
  if (lat1 === null || lon1 === null || lat2 === null || lon2 === null) return null;
  if (Math.abs(lat1 - lat2) < 0.0005 && Math.abs(lon1 - lon2) < 0.0005) return null;

  const toRad = Math.PI / 180;
  const phi1 = lat1 * toRad;
  const phi2 = lat2 * toRad;
  const dLambda = (lon2 - lon1) * toRad;
  const y = Math.sin(dLambda) * Math.cos(phi2);
  const x =
    Math.cos(phi1) * Math.sin(phi2) -
    Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLambda);
  const deg = ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360;
  return Number(deg.toFixed(1));
}

export function bearingToTurkishSector(deg: number): string {
  const sectors = ['K', 'KD', 'D', 'GD', 'G', 'GB', 'B', 'KB'];
  const idx = Math.round(((deg % 360) / 45)) % 8;
  return sectors[idx];
}

function simpleHash(input: string): number {
  let h = 2166136261;
  for (let i = 0; i < input.length; i++) {
    h ^= input.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h | 0;
}
