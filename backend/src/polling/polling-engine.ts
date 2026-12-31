import type {
  CanonicalDrivingState,
  CompletedTripSummary,
  D1Database,
  DriveWatchSource,
  DriveWatchStatus,
  Env,
  HvacTimelineSegment,
  ResidualDistributionSummary,
  ScoreWithheldReason,
  ScoringMethod,
  StoredTripRecord,
  TelemetryProvider,
  TelemetrySample,
  TripCountersSnapshot,
  VehicleQuickSnapshot,
  WeeklyCurveStatus,
} from '../types.ts';
import { maybePushSampleToAbrp } from '../integrations/abrp-sender.ts';
import { trackChargingSessionSample } from '../costs/cost-tracker.ts';
import {
  aggregateTripHvacObservations,
  type StoredObservationRow,
} from '../model/hvac-aggregator.ts';
import {
  CONSUMPTION_MODEL_VERSION,
  computeOutOfSampleResiduals,
  fitWeeklyConsumptionModels,
  predictExpectedConsumption,
  predictWithWeeklyModels,
  type ModelTripFeatures,
  type WeeklyFittedModelsSnapshot,
} from '../model/consumption-model.ts';
import {
  MIN_NORMAL_RESIDUALS,
  analyzeResidualDistribution,
  scoreTripEfficiency,
} from '../model/efficiency-scorer.ts';

export const PARKED_POLL_INTERVAL_MS = 5 * 60_000;
export const DRIVING_POLL_INTERVAL_MS = 1 * 60_000;
export const MANUAL_DRIVE_WATCH_TTL_MS = 30 * 60_000;
export const BLUETOOTH_DRIVE_WATCH_TTL_MS = 45 * 60_000;
export const LEASE_TTL_MS = 45_000;
export const MOVEMENT_ODOMETER_THRESHOLD_KM = 0.03;
export const STATIONARY_PARK_CONFIRM_MS = 4 * 60_000;
export const MAX_FRESH_DRIVING_SAMPLE_AGE_MS = 4 * 60_000;
export const MIN_SCORABLE_TRIP_DISTANCE_KM = 1.5;

interface ActiveDriveSessionState {
  startMeasuredAtMs: number;
  firstMovingMeasuredAtMs: number | null;
  lastMovingMeasuredAtMs: number | null;
  startOdometerKm: number | null;
  lastOdometerKm: number | null;
  startBatterySoc: number | null;
  lastBatterySoc: number | null;
  startBatteryEnergyKwh: number | null;
  lastBatteryEnergyKwh: number | null;
  batteryCapacityKwh: number | null;
  startEstimatedRangeKm: number | null;
  lastEstimatedRangeKm: number | null;
  startLat: number | null;
  startLon: number | null;
  lastLat: number | null;
  lastLon: number | null;
  baselineCounters: TripCountersSnapshot | null;
  latestReportedCurrentTrip: CompletedTripSummary | null;
}

interface ResolvedTripCandidate {
  summary: CompletedTripSummary;
  isMeasuredConsumption: boolean;
}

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
  last_odometer_km: number | null;
  last_moving_measured_at_ms: number | null;
  pending_trip_json: string | null;
  latest_snapshot_json: string | null;
  fast_poll_until_ms?: number | null;
  fast_poll_source?: string | null;
  active_charge_json?: string | null;
  last_error_code: string | null;
  updated_at_ms: number;
}

/**
 * Computes the public 1-minute pre-drive watch / effective polling cadence status.
 */
export function computeDriveWatchStatus(
  poller: Record<string, unknown> | null,
  latestVehicle: VehicleQuickSnapshot | null,
  nowMs: number
): DriveWatchStatus {
  const drivingState = poller ? String(poller.driving_state ?? 'UNKNOWN') : 'UNKNOWN';
  const rawUntil =
    poller && poller.fast_poll_until_ms !== null && poller.fast_poll_until_ms !== undefined
      ? Number(poller.fast_poll_until_ms)
      : 0;
  const watchArmed = Number.isFinite(rawUntil) && rawUntil > nowMs;
  const rawSrc =
    poller && typeof poller.fast_poll_source === 'string' ? poller.fast_poll_source : null;
  const source: DriveWatchSource | null =
    watchArmed && (rawSrc === 'manual' || rawSrc === 'bluetooth') ? rawSrc : null;
  const charging = latestVehicle?.isCharging === true;
  const effectivePollIntervalMs =
    drivingState === 'DRIVING' || watchArmed || charging
      ? DRIVING_POLL_INTERVAL_MS
      : PARKED_POLL_INTERVAL_MS;
  return {
    active: watchArmed,
    untilMs: watchArmed ? rawUntil : null,
    source,
    effectivePollIntervalMs,
  };
}

/**
 * Arms or clears the 1-minute pre-drive watch window WITHOUT altering `driving_state`.
 * A parked car remains PARKED until its odometer actually changes.
 */
export async function setDriveWatchMode(
  db: D1Database,
  sourceKey: string,
  active: boolean,
  source: DriveWatchSource,
  nowMs: number
): Promise<DriveWatchStatus> {
  await db
    .prepare(
      `INSERT OR IGNORE INTO poller_state
         (id, driving_state, next_poll_at_ms, lease_expires_at_ms, consecutive_failures, updated_at_ms)
       VALUES (?, 'UNKNOWN', 0, 0, 0, ?)`
    )
    .bind(sourceKey, nowMs)
    .run();

  const current = await db
    .prepare('SELECT * FROM poller_state WHERE id = ?')
    .bind(sourceKey)
    .first<PollerStateRow>();

  if (active) {
    const ttlMs = source === 'bluetooth' ? BLUETOOTH_DRIVE_WATCH_TTL_MS : MANUAL_DRIVE_WATCH_TTL_MS;
    const prevUntil = Number(current?.fast_poll_until_ms ?? 0);
    const prevActiveManual = prevUntil > nowMs && current?.fast_poll_source === 'manual';
    const nextUntil = Math.max(prevUntil > nowMs ? prevUntil : 0, nowMs + ttlMs);
    const nextSource: DriveWatchSource = source === 'manual' || !prevActiveManual ? source : 'manual';
    const nextPoll = Math.min(Number(current?.next_poll_at_ms ?? 0), nowMs);

    await db
      .prepare(
        `UPDATE poller_state
         SET fast_poll_until_ms = ?,
             fast_poll_source = ?,
             next_poll_at_ms = ?,
             updated_at_ms = ?
         WHERE id = ?`
      )
      .bind(nextUntil, nextSource, nextPoll, nowMs, sourceKey)
      .run();
  } else {
    const prevUntil = Number(current?.fast_poll_until_ms ?? 0);
    const prevActiveManual = prevUntil > nowMs && current?.fast_poll_source === 'manual';
    // Do not let a Bluetooth disconnect override an active manual "Sürüş Aktif" toggle.
    if (!(source === 'bluetooth' && prevActiveManual)) {
      const snap = parseQuickSnapshot(current?.latest_snapshot_json ?? null);
      const baseInterval =
        snap?.isCharging === true ? DRIVING_POLL_INTERVAL_MS : PARKED_POLL_INTERVAL_MS;
      const lastAttempt =
        current?.last_attempt_at_ms !== null && current?.last_attempt_at_ms !== undefined
          ? Number(current.last_attempt_at_ms)
          : nowMs;
      const nextPoll =
        current?.driving_state === 'DRIVING'
          ? Number(current.next_poll_at_ms)
          : Math.max(nowMs, lastAttempt + baseInterval);

      await db
        .prepare(
          `UPDATE poller_state
           SET fast_poll_until_ms = 0,
               fast_poll_source = NULL,
               next_poll_at_ms = ?,
               updated_at_ms = ?
           WHERE id = ?`
        )
        .bind(nextPoll, nowMs, sourceKey)
        .run();
    }
  }

  const updated = await db
    .prepare('SELECT * FROM poller_state WHERE id = ?')
    .bind(sourceKey)
    .first<Record<string, unknown>>();
  const latestVehicle = updated
    ? parseQuickSnapshot(typeof updated.latest_snapshot_json === 'string' ? updated.latest_snapshot_json : null)
    : null;
  return computeDriveWatchStatus(updated, latestVehicle, nowMs);
}

/**
 * Executes one 1-minute Cron Trigger tick against D1 and `TelemetryProvider`.
 *
 * Enforces:
 * - Zero calls to `TelemetryProvider` when `nowMs < next_poll_at_ms` or when another lease is active.
 * - 5-minute parked cadence vs immediate 1-minute driving/watch/charging cadence.
 * - Pre-drive 1-minute watch NEVER marks `driving_state` as `DRIVING` unless odometer moves.
 * - Zero speed alone (e.g. traffic-light stop) never transitions `DRIVING` -> `PARKED`.
 * - Timeouts, network errors, and stale/delayed samples never transition `DRIVING` -> `PARKED`.
 * - Deduplicated completed-trip ingestion on both `DRIVING -> PARKED` and parked polls.
 */
const IST_OFFSET_MS = 3 * 3600_000; // Europe/Istanbul is permanent UTC+3
const WEEK_MS = 7 * 24 * 3600_000;

export interface MondayCurveWindow {
  cutoffMs: number;
  nextRefreshMs: number;
  weekKey: string;
}

export interface StoredWeeklyCurveSnapshot {
  sourceKey: string;
  weekKey: string;
  scheduledCutoffMs: number;
  computedAtMs: number;
  isBootstrap: boolean;
  sampleCount: number;
  models: WeeklyFittedModelsSnapshot | null;
  distribution: ResidualDistributionSummary | null;
}

/**
 * Returns the most recent Monday 06:00 Europe/Istanbul (03:00 UTC) timestamp <= nowMs.
 */
export function getMostRecentMonday0600IstanbulMs(nowMs: number): MondayCurveWindow {
  const istNowMs = nowMs + IST_OFFSET_MS;
  const istDate = new Date(istNowMs);
  const daysSinceMon = (istDate.getUTCDay() + 6) % 7;
  let candidateIstMs = Date.UTC(
    istDate.getUTCFullYear(),
    istDate.getUTCMonth(),
    istDate.getUTCDate() - daysSinceMon,
    6,
    0,
    0,
    0
  );
  if (istNowMs < candidateIstMs) {
    candidateIstMs -= WEEK_MS;
  }
  const cutoffMs = candidateIstMs - IST_OFFSET_MS;
  const nextRefreshMs = cutoffMs + WEEK_MS;
  const labelDate = new Date(candidateIstMs);
  const y = labelDate.getUTCFullYear();
  const m = String(labelDate.getUTCMonth() + 1).padStart(2, '0');
  const d = String(labelDate.getUTCDate()).padStart(2, '0');
  return {
    cutoffMs,
    nextRefreshMs,
    weekKey: `${y}-${m}-${d}T06:00+03:00`,
  };
}

function parseCurveSnapshotRow(row: Record<string, unknown> | null): StoredWeeklyCurveSnapshot | null {
  if (!row) return null;
  let models: WeeklyFittedModelsSnapshot | null = null;
  let distribution: ResidualDistributionSummary | null = null;
  try {
    if (typeof row.models_json === 'string' && row.models_json.length > 2) {
      const parsed = JSON.parse(row.models_json) as WeeklyFittedModelsSnapshot;
      if (parsed && parsed.variants && parsed.variants['000']) {
        models = parsed;
      }
    }
  } catch {
    models = null;
  }
  try {
    if (typeof row.distribution_json === 'string' && row.distribution_json.length > 2) {
      const parsed = JSON.parse(row.distribution_json) as ResidualDistributionSummary;
      if (parsed && Array.isArray(parsed.residuals)) {
        distribution = parsed;
      }
    }
  } catch {
    distribution = null;
  }
  return {
    sourceKey: String(row.source_key),
    weekKey: String(row.week_key),
    scheduledCutoffMs: Number(row.scheduled_cutoff_ms ?? 0),
    computedAtMs: Number(row.computed_at_ms ?? 0),
    isBootstrap: Number(row.is_bootstrap ?? 0) === 1,
    sampleCount: Number(row.sample_count ?? 0),
    models,
    distribution,
  };
}

export async function ensureWeeklyEfficiencyCurve(
  db: D1Database,
  sourceKey: string,
  nowMs: number,
  force = false
): Promise<StoredWeeklyCurveSnapshot | null> {
  const window = getMostRecentMonday0600IstanbulMs(nowMs);
  const existingRow = await db
    .prepare('SELECT * FROM efficiency_curve_snapshots WHERE source_key = ? LIMIT 1')
    .bind(sourceKey)
    .first<Record<string, unknown>>();
  const existing = parseCurveSnapshotRow(existingRow);

  if (
    !force &&
    existing &&
    existing.weekKey === window.weekKey &&
    existing.sampleCount >= MIN_NORMAL_RESIDUALS &&
    existing.models?.modelVersion === CONSUMPTION_MODEL_VERSION
  ) {
    await backfillPendingCalibrationTrips(db, sourceKey, existing).catch(() => 0);
    return existing;
  }

  let trainingFeatures: ModelTripFeatures[] = [];
  let isBootstrap = false;
  const existingCurrentModel = existing?.models?.modelVersion === CONSUMPTION_MODEL_VERSION;

  if (!force && (!existing || existing.weekKey !== window.weekKey || !existingCurrentModel)) {
    const mondayFeatures = await loadHistoricalCalibrationFeatures(
      db,
      sourceKey,
      undefined,
      window.cutoffMs
    );
    if (mondayFeatures.length >= MIN_NORMAL_RESIDUALS) {
      trainingFeatures = mondayFeatures;
      isBootstrap = false;
    } else {
      const fallbackFeatures = await loadHistoricalCalibrationFeatures(db, sourceKey);
      if (
        fallbackFeatures.length >= MIN_NORMAL_RESIDUALS &&
        (!existing || existing.sampleCount < MIN_NORMAL_RESIDUALS || !existingCurrentModel)
      ) {
        trainingFeatures = fallbackFeatures;
        isBootstrap = true;
      } else if (existing && existing.sampleCount >= MIN_NORMAL_RESIDUALS && existingCurrentModel) {
        await backfillPendingCalibrationTrips(db, sourceKey, existing).catch(() => 0);
        return existing;
      }
    }
  } else {
    trainingFeatures = await loadHistoricalCalibrationFeatures(
      db,
      sourceKey,
      undefined,
      force ? nowMs : window.cutoffMs
    );
    if (trainingFeatures.length < MIN_NORMAL_RESIDUALS) {
      const allFeatures = await loadHistoricalCalibrationFeatures(db, sourceKey);
      if (allFeatures.length >= MIN_NORMAL_RESIDUALS) {
        trainingFeatures = allFeatures;
        isBootstrap = true;
      }
    }
  }

  if (trainingFeatures.length < MIN_NORMAL_RESIDUALS) {
    return existing;
  }

  const models = fitWeeklyConsumptionModels(trainingFeatures);
  const residuals = computeOutOfSampleResiduals(trainingFeatures);
  const distribution = analyzeResidualDistribution(residuals);
  if (!models || distribution.supportedMethod === null) {
    return existing;
  }

  await db
    .prepare(
      `INSERT INTO efficiency_curve_snapshots (
         source_key, week_key, scheduled_cutoff_ms, computed_at_ms,
         is_bootstrap, sample_count, models_json, distribution_json
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(source_key) DO UPDATE SET
         week_key = excluded.week_key,
         scheduled_cutoff_ms = excluded.scheduled_cutoff_ms,
         computed_at_ms = excluded.computed_at_ms,
         is_bootstrap = excluded.is_bootstrap,
         sample_count = excluded.sample_count,
         models_json = excluded.models_json,
         distribution_json = excluded.distribution_json`
    )
    .bind(
      sourceKey,
      window.weekKey,
      window.cutoffMs,
      nowMs,
      isBootstrap ? 1 : 0,
      trainingFeatures.length,
      JSON.stringify(models),
      JSON.stringify(distribution)
    )
    .run();

  const snapshot: StoredWeeklyCurveSnapshot = {
    sourceKey,
    weekKey: window.weekKey,
    scheduledCutoffMs: window.cutoffMs,
    computedAtMs: nowMs,
    isBootstrap,
    sampleCount: trainingFeatures.length,
    models,
    distribution,
  };
  await backfillPendingCalibrationTrips(db, sourceKey, snapshot).catch(() => 0);
  return snapshot;
}

export async function getWeeklyCurveStatus(
  db: D1Database,
  sourceKey: string | null | undefined,
  nowMs: number
): Promise<WeeklyCurveStatus> {
  const window = getMostRecentMonday0600IstanbulMs(nowMs);
  if (!sourceKey) {
    return {
      weekKey: window.weekKey,
      computedAtMs: 0,
      nextRefreshAtMs: window.nextRefreshMs,
      sampleCount: 0,
      isBootstrap: false,
    };
  }
  const row = await db
    .prepare('SELECT week_key, computed_at_ms, is_bootstrap, sample_count FROM efficiency_curve_snapshots WHERE source_key = ? LIMIT 1')
    .bind(sourceKey)
    .first<{ week_key: string; computed_at_ms: number; is_bootstrap: number; sample_count: number }>();
  if (!row) {
    return {
      weekKey: window.weekKey,
      computedAtMs: 0,
      nextRefreshAtMs: window.nextRefreshMs,
      sampleCount: 0,
      isBootstrap: false,
    };
  }
  return {
    weekKey: String(row.week_key),
    computedAtMs: Number(row.computed_at_ms ?? 0),
    nextRefreshAtMs: window.nextRefreshMs,
    sampleCount: Number(row.sample_count ?? 0),
    isBootstrap: Number(row.is_bootstrap ?? 0) === 1,
  };
}

export async function runScheduledPollTick(
  db: D1Database,
  provider: TelemetryProvider,
  options: { nowMs: number; timeoutMs?: number; workerId?: string; env?: Env; fetchFn?: typeof fetch }
): Promise<PollTickOutcome> {
  const nowMs = options.nowMs;
  const timeoutMs = Math.max(25, options.timeoutMs ?? 8_000);
  const workerId = options.workerId ?? `worker-${nowMs}-${Math.random().toString(36).slice(2, 8)}`;
  const stateId = provider.sourceKey;

  // Refresh the weekly Monday 06:00 Istanbul efficiency curve on schedule even when parked polling is not due.
  try {
    await ensureWeeklyEfficiencyCurve(db, stateId, nowMs);
  } catch {
    // Non-fatal: polling must still continue even if curve refresh encounters an unexpected state.
  }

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

  const prevSnapshot = parseQuickSnapshot(current.latest_snapshot_json);
  const prevOdo =
    current.last_odometer_km !== null && current.last_odometer_km !== undefined
      ? Number(current.last_odometer_km)
      : prevSnapshot?.odometerKm ?? null;
  const curOdo =
    sample.odometerKm !== null && sample.odometerKm !== undefined && Number.isFinite(sample.odometerKm)
      ? Number(sample.odometerKm)
      : null;
  const odoDeltaKm =
    prevOdo !== null && curOdo !== null ? curOdo - prevOdo : null;
  const sampleAgeMs = Math.max(0, nowMs - sample.vehicleMeasuredAtMs);
  const movedSincePrev =
    isFresh &&
    sample.isCharging !== true &&
    sample.isReadyToDrive !== false &&
    odoDeltaKm !== null &&
    odoDeltaKm >= MOVEMENT_ODOMETER_THRESHOLD_KM;

  const sampleState = classifyDrivingState(sample, current.driving_state);

  if (!isFresh) {
    // Store observation without overwriting driving_state backwards for delayed packets.
    await insertObservation(db, stateId, sample, nowMs, sampleState);

    // Case A: Vehicle went to sleep after driving (frozen timestamp >= 4 min while DRIVING).
    const frozenAfterDriving =
      !isDelayedOutOfOrder &&
      current.driving_state === 'DRIVING' &&
      lastMeasured !== null &&
      nowMs - lastMeasured >= STATIONARY_PARK_CONFIRM_MS &&
      sample.isReadyToDrive !== true;

    if (frozenAfterDriving) {
      let recordedTripId: string | null = null;
      let seenKey = current.last_seen_completed_key;
      const activeSession = parseActiveDriveSession(current.pending_trip_json, current);
      const resolved = await resolveCompletedTripForPark(
        db,
        stateId,
        activeSession,
        sample,
        curOdo,
        prevOdo
      );

      if (resolved) {
        const res = await ingestCompletedTripIfNew(
          db,
          stateId,
          resolved.summary,
          sample.vehicleMeasuredAtMs,
          nowMs,
          current,
          false,
          curOdo ?? prevOdo,
          sample,
          provider.providerKind,
          resolved.isMeasuredConsumption
        );
        recordedTripId = res.tripId;
        if (res.dedupKey) seenKey = res.dedupKey;
      }

      const nextPollAtMs =
        nowMs +
        (sample.isCharging === true ? DRIVING_POLL_INTERVAL_MS : PARKED_POLL_INTERVAL_MS);
      const parkedSnapshot = buildQuickSnapshot(sample, 'PARKED', curOdo ?? prevOdo);

      await db
        .prepare(
          `UPDATE poller_state
           SET driving_state = 'PARKED',
               consecutive_failures = 0,
               last_success_receipt_at_ms = ?,
               last_seen_completed_key = ?,
               active_drive_started_measured_at_ms = NULL,
               active_drive_start_lat = NULL,
               active_drive_start_lon = NULL,
               last_odometer_km = ?,
               last_moving_measured_at_ms = NULL,
               pending_trip_json = NULL,
               fast_poll_until_ms = 0,
               fast_poll_source = NULL,
               latest_snapshot_json = ?,
               next_poll_at_ms = ?,
               lease_owner = NULL,
               lease_expires_at_ms = 0,
               last_error_code = NULL,
               updated_at_ms = ?
           WHERE id = ? AND lease_owner = ?`
        )
        .bind(
          nowMs,
          seenKey,
          curOdo ?? prevOdo,
          JSON.stringify(parkedSnapshot),
          nextPollAtMs,
          nowMs,
          stateId,
          workerId
        )
        .run();

      await maybePushSampleToAbrp(db, options.env, sample, {
        nowMs,
        fetchFn: options.fetchFn,
      });

      return {
        outcome: 'POLLED_PARKED',
        providerCalled: true,
        drivingState: 'PARKED',
        nextPollAtMs,
        recordedTripId,
      };
    }

    // Case B: Stale or delayed sample while already parked/unknown (or brief traffic stop < 4 min).
    let recordedTripId: string | null = null;
    let seenKey = current.last_seen_completed_key;
    if (!isDelayedOutOfOrder) {
      if (prevOdo !== null && curOdo !== null) {
        if (current.driving_state !== 'DRIVING' && curOdo - prevOdo >= 0.30) {
          const betweenSession = buildBetweenPollSession(prevSnapshot, sample, prevOdo, curOdo);
          const resolved = await resolveCompletedTripForPark(
            db,
            stateId,
            betweenSession,
            sample,
            curOdo,
            prevOdo
          );
          if (resolved) {
            const res = await ingestCompletedTripIfNew(
              db,
              stateId,
              resolved.summary,
              sample.vehicleMeasuredAtMs,
              nowMs,
              current,
              true,
              curOdo,
              sample,
              provider.providerKind,
              resolved.isMeasuredConsumption
            );
            recordedTripId = res.tripId;
            if (res.dedupKey) seenKey = res.dedupKey;
          }
        }
      } else {
        const staleSummary =
          sample.lastCompletedTrip ??
          (sample.isReadyToDrive === null ? sample.reportedCurrentTrip ?? null : null);
        if (staleSummary) {
          const res = await ingestCompletedTripIfNew(
            db,
            stateId,
            staleSummary,
            sample.vehicleMeasuredAtMs,
            nowMs,
            current,
            current.driving_state !== 'DRIVING',
            curOdo ?? prevOdo,
            sample,
            provider.providerKind,
            true
          );
          recordedTripId = res.tripId;
          if (res.dedupKey) seenKey = res.dedupKey;
        }
      }
    }

    const effectiveState: CanonicalDrivingState =
      current.driving_state === 'UNKNOWN' ? 'PARKED' : current.driving_state;
    const watchActive = Number(current.fast_poll_until_ms ?? 0) > nowMs;
    const nextFastUntil = watchActive ? Number(current.fast_poll_until_ms) : 0;
    const nextFastSource = watchActive ? (current.fast_poll_source ?? null) : null;
    const nonDrivingInterval =
      watchActive || sample.isCharging === true
        ? DRIVING_POLL_INTERVAL_MS
        : PARKED_POLL_INTERVAL_MS;
    const nextPollAtMs =
      nowMs + (effectiveState === 'DRIVING' ? DRIVING_POLL_INTERVAL_MS : nonDrivingInterval);

    await db
      .prepare(
        `UPDATE poller_state
         SET consecutive_failures = 0,
             last_success_receipt_at_ms = ?,
             last_seen_completed_key = ?,
             fast_poll_until_ms = ?,
             fast_poll_source = ?,
             next_poll_at_ms = ?,
             lease_owner = NULL,
             lease_expires_at_ms = 0,
             last_error_code = NULL,
             updated_at_ms = ?
         WHERE id = ? AND lease_owner = ?`
      )
      .bind(nowMs, seenKey, nextFastUntil, nextFastSource, nextPollAtMs, nowMs, stateId, workerId)
      .run();

    if (!isDelayedOutOfOrder) {
      await maybePushSampleToAbrp(db, options.env, sample, {
        nowMs,
        fetchFn: options.fetchFn,
      });
    }

    return {
      outcome: 'POLLED_STALE_OR_DELAYED',
      providerCalled: true,
      drivingState: current.driving_state,
      nextPollAtMs,
      recordedTripId,
    };
  }

  // Fresh sample! Resolve driving vs parked state using explicit flags first, then odometer delta.
  const explicitParkedPower =
    sample.powerState === 'PARKED' ||
    sample.powerState === 'SLEEP' ||
    sample.powerState === 'DEEP_SLEEP' ||
    sample.powerState === 'IGNITION_OFF';

  let nextDrivingState: CanonicalDrivingState;
  if (sample.isReadyToDrive === true || (sample.speedKmh !== null && sample.speedKmh > 0)) {
    nextDrivingState = 'DRIVING';
  } else if (
    sample.isReadyToDrive === false ||
    sample.isCharging === true ||
    explicitParkedPower ||
    ((sample.powerState === 'ACCESSORY' || sample.powerState === 'ON') &&
      sample.isReadyToDrive === false)
  ) {
    nextDrivingState = 'PARKED';
  } else if (sampleState === 'DRIVING' && current.driving_state !== 'DRIVING') {
    nextDrivingState = 'DRIVING';
  } else if (movedSincePrev) {
    nextDrivingState =
      sampleAgeMs >= MAX_FRESH_DRIVING_SAMPLE_AGE_MS ? 'PARKED' : 'DRIVING';
  } else if (current.driving_state === 'DRIVING') {
    if (curOdo !== null && prevOdo !== null) {
      const lastMoveRef =
        current.last_moving_measured_at_ms !== null &&
        current.last_moving_measured_at_ms !== undefined
          ? Number(current.last_moving_measured_at_ms)
          : current.active_drive_started_measured_at_ms !== null
            ? Number(current.active_drive_started_measured_at_ms)
            : sample.vehicleMeasuredAtMs;
      const stationaryMs = sample.vehicleMeasuredAtMs - lastMoveRef;
      nextDrivingState =
        stationaryMs >= STATIONARY_PARK_CONFIRM_MS ? 'PARKED' : 'DRIVING';
    } else {
      nextDrivingState = 'DRIVING';
    }
  } else {
    nextDrivingState = 'PARKED';
  }

  // Store observation with resolved nextDrivingState so in-trip samples are marked DRIVING.
  await insertObservation(db, stateId, sample, nowMs, nextDrivingState);

  let activeDriveStartMs = current.active_drive_started_measured_at_ms;
  let activeStartLat = current.active_drive_start_lat;
  let activeStartLon = current.active_drive_start_lon;
  let lastMovingMs =
    current.last_moving_measured_at_ms !== null && current.last_moving_measured_at_ms !== undefined
      ? Number(current.last_moving_measured_at_ms)
      : null;
  let pendingTripJson = current.pending_trip_json;
  let lastSeenKey = current.last_seen_completed_key;
  let recordedTripId: string | null = null;

  if (nextDrivingState === 'DRIVING') {
    const existingSession =
      current.driving_state === 'DRIVING'
        ? parseActiveDriveSession(current.pending_trip_json, current)
        : null;

    let session: ActiveDriveSessionState;
    if (!existingSession) {
      let computedStartMs: number;
      if (
        sample.reportedCurrentTrip &&
        sample.reportedCurrentTrip.durationMinutes > 0 &&
        prevSnapshot
      ) {
        computedStartMs = Math.max(
          prevSnapshot.vehicleMeasuredAtMs,
          sample.vehicleMeasuredAtMs -
            Math.round(sample.reportedCurrentTrip.durationMinutes * 60_000)
        );
      } else if (movedSincePrev && odoDeltaKm !== null && odoDeltaKm > 0) {
        const wallGapMs =
          prevSnapshot && prevSnapshot.vehicleMeasuredAtMs < sample.vehicleMeasuredAtMs
            ? sample.vehicleMeasuredAtMs - prevSnapshot.vehicleMeasuredAtMs
            : 0;
        const counterDurMin = resolveCounterDurationDeltaMinutes(
          prevSnapshot?.tripCounters ?? null,
          sample.tripCounters ?? null,
          odoDeltaKm,
          wallGapMs > 0 ? wallGapMs / 60_000 : Number.POSITIVE_INFINITY
        );
        const estimatedLeadMs =
          counterDurMin !== null
            ? Math.max(60_000, Math.round(counterDurMin * 60_000))
            : Math.max(60_000, Math.round((odoDeltaKm / 38) * 3_600_000));
        const leadInMs = wallGapMs > 0 ? Math.min(wallGapMs, estimatedLeadMs) : estimatedLeadMs;
        computedStartMs = sample.vehicleMeasuredAtMs - leadInMs;
      } else {
        computedStartMs = sample.vehicleMeasuredAtMs;
      }

      const startLat = prevSnapshot?.latitude ?? sample.latitude ?? null;
      const startLon = prevSnapshot?.longitude ?? sample.longitude ?? null;
      const startSoc =
        prevSnapshot?.batterySocRaw ??
        prevSnapshot?.batterySoc ??
        sample.batterySocRaw ??
        sample.batterySoc ??
        null;
      const startEnergy = prevSnapshot?.batteryEnergyKwh ?? sample.batteryEnergyKwh ?? null;
      const startRange = prevSnapshot?.estimatedRangeKm ?? sample.estimatedRangeKm ?? null;
      const cap = sample.batteryCapacityKwh ?? prevSnapshot?.batteryCapacityKwh ?? null;
      const sampleSoc = sample.batterySocRaw ?? sample.batterySoc ?? null;

      session = {
        startMeasuredAtMs: computedStartMs,
        firstMovingMeasuredAtMs: sample.vehicleMeasuredAtMs,
        lastMovingMeasuredAtMs: sample.vehicleMeasuredAtMs,
        startOdometerKm: prevOdo ?? curOdo,
        lastOdometerKm: curOdo ?? prevOdo,
        startBatterySoc: startSoc,
        lastBatterySoc: sampleSoc ?? startSoc,
        startBatteryEnergyKwh: startEnergy,
        lastBatteryEnergyKwh: sample.batteryEnergyKwh ?? startEnergy,
        batteryCapacityKwh: cap,
        startEstimatedRangeKm: startRange,
        lastEstimatedRangeKm: sample.estimatedRangeKm ?? startRange,
        startLat,
        startLon,
        lastLat: sample.latitude ?? startLat,
        lastLon: sample.longitude ?? startLon,
        baselineCounters: prevSnapshot?.tripCounters ?? sample.tripCounters ?? null,
        latestReportedCurrentTrip: sample.reportedCurrentTrip ?? null,
      };
    } else {
      const sampleSoc = sample.batterySocRaw ?? sample.batterySoc ?? null;
      session = {
        ...existingSession,
        lastMovingMeasuredAtMs:
          movedSincePrev || existingSession.lastMovingMeasuredAtMs === null
            ? sample.vehicleMeasuredAtMs
            : existingSession.lastMovingMeasuredAtMs,
        lastOdometerKm: curOdo ?? existingSession.lastOdometerKm,
        lastBatterySoc: sampleSoc ?? existingSession.lastBatterySoc,
        lastBatteryEnergyKwh: sample.batteryEnergyKwh ?? existingSession.lastBatteryEnergyKwh,
        batteryCapacityKwh: sample.batteryCapacityKwh ?? existingSession.batteryCapacityKwh,
        lastEstimatedRangeKm: sample.estimatedRangeKm ?? existingSession.lastEstimatedRangeKm,
        lastLat: sample.latitude ?? existingSession.lastLat,
        lastLon: sample.longitude ?? existingSession.lastLon,
        latestReportedCurrentTrip:
          sample.reportedCurrentTrip ?? existingSession.latestReportedCurrentTrip,
      };
    }

    activeDriveStartMs = session.startMeasuredAtMs;
    activeStartLat = session.startLat;
    activeStartLon = session.startLon;
    lastMovingMs = session.lastMovingMeasuredAtMs;
    pendingTripJson = JSON.stringify(session);
  } else if (nextDrivingState === 'PARKED') {
    const transitionedFromDriving = current.driving_state === 'DRIVING';
    let resolved: ResolvedTripCandidate | null = null;

    if (transitionedFromDriving) {
      const activeSession = parseActiveDriveSession(current.pending_trip_json, current);
      resolved = await resolveCompletedTripForPark(
        db,
        stateId,
        activeSession,
        sample,
        curOdo,
        prevOdo
      );
      if (!resolved && provider.fetchFinalTripSummary) {
        try {
          const fetched = await callWithBoundedTimeout(
            (signal) => provider.fetchFinalTripSummary!({ nowMs, timeoutMs, signal }),
            timeoutMs
          );
          if (fetched) {
            resolved = { summary: fetched, isMeasuredConsumption: true };
          }
        } catch {
          // Keep moving cleanly; summary will also be checked on subsequent parked polls.
        }
      }
    } else if (prevOdo !== null && curOdo !== null) {
      if (curOdo - prevOdo >= 0.30) {
        const betweenSession = buildBetweenPollSession(prevSnapshot, sample, prevOdo, curOdo);
        resolved = await resolveCompletedTripForPark(
          db,
          stateId,
          betweenSession,
          sample,
          curOdo,
          prevOdo
        );
      }
    } else {
      const parkedDirect =
        sample.lastCompletedTrip ??
        (sample.isReadyToDrive === null ? sample.reportedCurrentTrip ?? null : null);
      if (parkedDirect) {
        resolved = { summary: parkedDirect, isMeasuredConsumption: true };
      }
    }

    if (resolved) {
      const ingested = await ingestCompletedTripIfNew(
        db,
        stateId,
        resolved.summary,
        sample.vehicleMeasuredAtMs,
        nowMs,
        current,
        !transitionedFromDriving,
        curOdo ?? prevOdo,
        sample,
        provider.providerKind,
        resolved.isMeasuredConsumption
      );
      recordedTripId = ingested.tripId;
      if (ingested.dedupKey) {
        lastSeenKey = ingested.dedupKey;
      }
    }

    activeDriveStartMs = null;
    activeStartLat = null;
    activeStartLon = null;
    lastMovingMs = null;
    pendingTripJson = null;
  }

  const transitionedFromDrivingToParked =
    current.driving_state === 'DRIVING' && nextDrivingState === 'PARKED';
  const watchActive =
    !transitionedFromDrivingToParked && Number(current.fast_poll_until_ms ?? 0) > nowMs;
  const nextFastUntil = watchActive ? Number(current.fast_poll_until_ms) : 0;
  const nextFastSource = watchActive ? (current.fast_poll_source ?? null) : null;
  const nonDrivingInterval =
    watchActive || sample.isCharging === true
      ? DRIVING_POLL_INTERVAL_MS
      : PARKED_POLL_INTERVAL_MS;
  const nextPollAtMs =
    nowMs + (nextDrivingState === 'DRIVING' ? DRIVING_POLL_INTERVAL_MS : nonDrivingInterval);

  const nextActiveChargeJson = await trackChargingSessionSample(
    db,
    stateId,
    current.active_charge_json ?? null,
    sample,
    curOdo ?? prevOdo,
    nowMs,
    {
      prevSoc: prevSnapshot?.batterySocRaw ?? prevSnapshot?.batterySoc ?? null,
      prevOdoKm: prevOdo,
    }
  );

  const quickSnapshot = buildQuickSnapshot(sample, nextDrivingState, curOdo ?? prevOdo);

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
           last_odometer_km = ?,
           last_moving_measured_at_ms = ?,
           pending_trip_json = ?,
           fast_poll_until_ms = ?,
           fast_poll_source = ?,
           active_charge_json = ?,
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
      curOdo ?? prevOdo,
      lastMovingMs,
      pendingTripJson,
      nextFastUntil,
      nextFastSource,
      nextActiveChargeJson,
      JSON.stringify(quickSnapshot),
      nowMs,
      stateId,
      workerId
    )
    .run();

  await maybePushSampleToAbrp(db, options.env, sample, {
    nowMs,
    fetchFn: options.fetchFn,
  });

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
    // 2 min, 4 min, capped at 5 min
    return Math.min(5 * 60_000, DRIVING_POLL_INTERVAL_MS * Math.pow(2, Math.min(f, 3)));
  }
  // Parked / Unknown: 5 min, capped at 10 min
  return Math.min(10 * 60_000, PARKED_POLL_INTERVAL_MS * Math.pow(2, Math.min(f - 1, 1)));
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

async function insertObservation(
  db: D1Database,
  sourceKey: string,
  sample: TelemetrySample,
  nowMs: number,
  drivingState: CanonicalDrivingState
): Promise<void> {
  // Store observation with vehicle_measured_at_ms strictly separated from received_at_ms (nowMs).
  // Exact duplicate vehicle_measured_at_ms is ignored via UNIQUE(source_key, vehicle_measured_at_ms).
  await db
    .prepare(
      `INSERT OR IGNORE INTO telemetry_observations (
         source_key, vehicle_measured_at_ms, received_at_ms, driving_state,
         speed_kmh, odometer_km, latitude, longitude,
         outside_temp_c, cabin_temp_c, setpoint_temp_c,
         hvac_active, hvac_auto, fan_speed, battery_soc
       ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
    )
    .bind(
      sourceKey,
      sample.vehicleMeasuredAtMs,
      nowMs,
      drivingState,
      sample.speedKmh ?? null,
      sample.odometerKm ?? null,
      sample.latitude ?? null,
      sample.longitude ?? null,
      sample.outsideTempC ?? null,
      sample.cabinTempC ?? null,
      sample.setpointTempC ?? null,
      boolToNullableInt(sample.hvacActive),
      boolToNullableInt(sample.hvacAuto),
      sample.fanSpeed ?? null,
      sample.batterySocRaw ?? sample.batterySoc ?? null
    )
    .run();
}

function buildQuickSnapshot(
  sample: TelemetrySample,
  drivingState: CanonicalDrivingState,
  odometerKm: number | null
): VehicleQuickSnapshot {
  return {
    vehicleMeasuredAtMs: sample.vehicleMeasuredAtMs,
    drivingState,
    batterySoc: sample.batterySoc ?? null,
    batterySocRaw: sample.batterySocRaw ?? sample.batterySoc ?? null,
    batteryCapacityKwh: sample.batteryCapacityKwh ?? null,
    batteryEnergyKwh: sample.batteryEnergyKwh ?? null,
    estimatedRangeKm: sample.estimatedRangeKm ?? null,
    isCharging: sample.isCharging ?? null,
    chargePowerKw: sample.chargePowerKw ?? null,
    lowVoltageSoc: sample.lowVoltageSoc ?? null,
    isLocked: sample.isLocked ?? null,
    odometerKm,
    outsideTempC: sample.outsideTempC ?? null,
    cabinTempC: sample.cabinTempC ?? null,
    latitude: sample.latitude ?? null,
    longitude: sample.longitude ?? null,
    tripCounters: sample.tripCounters ?? null,
  };
}

function parseQuickSnapshot(raw: string | null | undefined): VehicleQuickSnapshot | null {
  if (!raw || raw.trim().length === 0) return null;
  try {
    return JSON.parse(raw) as VehicleQuickSnapshot;
  } catch {
    return null;
  }
}

function parseActiveDriveSession(
  raw: string | null | undefined,
  state: PollerStateRow
): ActiveDriveSessionState | null {
  if (raw && raw.trim().length > 0) {
    try {
      const obj = JSON.parse(raw) as Record<string, unknown>;
      if (obj && typeof obj === 'object') {
        if (typeof obj.startMeasuredAtMs === 'number' && Number.isFinite(obj.startMeasuredAtMs)) {
          return obj as unknown as ActiveDriveSessionState;
        }
        // Backward compatibility with legacy CompletedTripSummary stored in pending_trip_json
        if (
          typeof obj.distanceKm === 'number' &&
          Number.isFinite(obj.distanceKm) &&
          typeof obj.durationMinutes === 'number' &&
          Number.isFinite(obj.durationMinutes) &&
          typeof obj.averageConsumptionKwhPer100Km === 'number' &&
          Number.isFinite(obj.averageConsumptionKwhPer100Km)
        ) {
          const prevSnap = parseQuickSnapshot(state.latest_snapshot_json);
          return {
            startMeasuredAtMs:
              state.active_drive_started_measured_at_ms ??
              state.last_vehicle_measured_at_ms ??
              Date.now(),
            firstMovingMeasuredAtMs: state.active_drive_started_measured_at_ms ?? null,
            lastMovingMeasuredAtMs: state.last_moving_measured_at_ms ?? null,
            startOdometerKm: state.last_odometer_km ?? prevSnap?.odometerKm ?? null,
            lastOdometerKm: state.last_odometer_km ?? prevSnap?.odometerKm ?? null,
            startBatterySoc: prevSnap?.batterySocRaw ?? prevSnap?.batterySoc ?? null,
            lastBatterySoc: prevSnap?.batterySocRaw ?? prevSnap?.batterySoc ?? null,
            startBatteryEnergyKwh: prevSnap?.batteryEnergyKwh ?? null,
            lastBatteryEnergyKwh: prevSnap?.batteryEnergyKwh ?? null,
            batteryCapacityKwh: prevSnap?.batteryCapacityKwh ?? null,
            startEstimatedRangeKm: prevSnap?.estimatedRangeKm ?? null,
            lastEstimatedRangeKm: prevSnap?.estimatedRangeKm ?? null,
            startLat: state.active_drive_start_lat ?? prevSnap?.latitude ?? null,
            startLon: state.active_drive_start_lon ?? prevSnap?.longitude ?? null,
            lastLat: prevSnap?.latitude ?? null,
            lastLon: prevSnap?.longitude ?? null,
            baselineCounters: prevSnap?.tripCounters ?? null,
            latestReportedCurrentTrip: obj as unknown as CompletedTripSummary,
          };
        }
      }
    } catch {
      // Fall through to poller_state columns below
    }
  }
  if (state.active_drive_started_measured_at_ms !== null) {
    const prevSnap = parseQuickSnapshot(state.latest_snapshot_json);
    return {
      startMeasuredAtMs: Number(state.active_drive_started_measured_at_ms),
      firstMovingMeasuredAtMs: Number(state.active_drive_started_measured_at_ms),
      lastMovingMeasuredAtMs:
        state.last_moving_measured_at_ms !== null ? Number(state.last_moving_measured_at_ms) : null,
      startOdometerKm: state.last_odometer_km ?? prevSnap?.odometerKm ?? null,
      lastOdometerKm: state.last_odometer_km ?? prevSnap?.odometerKm ?? null,
      startBatterySoc: prevSnap?.batterySocRaw ?? prevSnap?.batterySoc ?? null,
      lastBatterySoc: prevSnap?.batterySocRaw ?? prevSnap?.batterySoc ?? null,
      startBatteryEnergyKwh: prevSnap?.batteryEnergyKwh ?? null,
      lastBatteryEnergyKwh: prevSnap?.batteryEnergyKwh ?? null,
      batteryCapacityKwh: prevSnap?.batteryCapacityKwh ?? null,
      startEstimatedRangeKm: prevSnap?.estimatedRangeKm ?? null,
      lastEstimatedRangeKm: prevSnap?.estimatedRangeKm ?? null,
      startLat: state.active_drive_start_lat ?? prevSnap?.latitude ?? null,
      startLon: state.active_drive_start_lon ?? prevSnap?.longitude ?? null,
      lastLat: prevSnap?.latitude ?? null,
      lastLon: prevSnap?.longitude ?? null,
      baselineCounters: prevSnap?.tripCounters ?? null,
      latestReportedCurrentTrip: null,
    };
  }
  return null;
}

function parseOdoSegmentBounds(tripId: string | null | undefined): [number, number] | null {
  if (!tripId || !tripId.startsWith('odo-seg-')) return null;
  const parts = tripId.split('-');
  if (parts.length !== 4) return null;
  const start100 = Number(parts[2]);
  const end100 = Number(parts[3]);
  if (!Number.isFinite(start100) || !Number.isFinite(end100) || start100 < 0 || end100 < start100) {
    return null;
  }
  return [start100 / 100, end100 / 100];
}

function resolveCounterDurationDeltaMinutes(
  baseCounters: TripCountersSnapshot | null | undefined,
  endCounters: TripCountersSnapshot | null | undefined,
  odoDeltaKm: number,
  maxWallMinutes: number
): number | null {
  if (!Number.isFinite(odoDeltaKm) || odoDeltaKm <= 0) return null;
  const tol = Math.max(1.2, odoDeltaKm * 0.25);
  const counterKeys: Array<keyof TripCountersSnapshot> = ['lastChargeTrip', 'myTrip', 'currentTrip'];
  let bestDist = Infinity;
  let bestDur: number | null = null;

  for (const key of counterKeys) {
    const b0 = baseCounters?.[key] ?? null;
    const b1 = endCounters?.[key] ?? null;
    if (!b0 || !b1) continue;
    const dDist = b1.distanceKm - b0.distanceKm;
    const dDur = b1.durationMinutes - b0.durationMinutes;
    if (dDist <= 0 || Math.abs(dDist - odoDeltaKm) > tol) continue;
    if (!Number.isFinite(dDur) || dDur < 0.5 || dDur > maxWallMinutes + 2) continue;
    const speed = odoDeltaKm / (dDur / 60);
    if (Number.isFinite(speed) && speed >= 3 && speed <= 180 && b1.distanceKm < bestDist) {
      bestDist = b1.distanceKm;
      bestDur = dDur;
    }
  }
  if (bestDur !== null) {
    return Number(bestDur.toFixed(2));
  }

  for (const key of ['lastChargeTrip', 'myTrip'] as Array<keyof TripCountersSnapshot>) {
    const b0 = baseCounters?.[key] ?? null;
    const b1 = endCounters?.[key] ?? null;
    if (!b1 || b1.distanceKm >= (b0?.distanceKm ?? Infinity)) continue;
    if (Math.abs(b1.distanceKm - odoDeltaKm) > Math.max(1.0, odoDeltaKm * 0.2)) continue;
    const dur = b1.durationMinutes;
    if (!Number.isFinite(dur) || dur < 0.5 || dur > maxWallMinutes + 2) continue;
    const speed = odoDeltaKm / (dur / 60);
    if (Number.isFinite(speed) && speed >= 3 && speed <= 180) {
      return Number(dur.toFixed(2));
    }
  }
  return null;
}

async function estimateHistoricalMeanSpeedKmh(
  db: D1Database,
  sourceKey: string
): Promise<number> {
  const res = await db
    .prepare(
      `SELECT distance_km, duration_minutes
       FROM trips
       WHERE source_key = ?
         AND avg_speed_kmh BETWEEN 10 AND 130
         AND observation_coverage_ratio >= 0.50
         AND distance_km >= 3.0`
    )
    .bind(sourceKey)
    .all<{ distance_km: number; duration_minutes: number }>();
  let distSum = 0;
  let hoursSum = 0;
  for (const r of res.results) {
    const d = Number(r.distance_km);
    const m = Number(r.duration_minutes);
    if (Number.isFinite(d) && d > 0 && Number.isFinite(m) && m > 0) {
      distSum += d;
      hoursSum += m / 60;
    }
  }
  if (hoursSum <= 0 || distSum <= 0) return 40;
  return Math.max(25, Math.min(85, distSum / hoursSum));
}

function buildBetweenPollSession(
  prevSnapshot: VehicleQuickSnapshot | null,
  sample: TelemetrySample,
  prevOdo: number,
  curOdo: number
): ActiveDriveSessionState {
  const odoDeltaKm = Math.max(0, curOdo - prevOdo);
  const wallGapMs =
    prevSnapshot && prevSnapshot.vehicleMeasuredAtMs < sample.vehicleMeasuredAtMs
      ? sample.vehicleMeasuredAtMs - prevSnapshot.vehicleMeasuredAtMs
      : 60_000;
  const counterDurMin = resolveCounterDurationDeltaMinutes(
    prevSnapshot?.tripCounters ?? null,
    sample.tripCounters ?? null,
    odoDeltaKm,
    wallGapMs / 60_000
  );

  let startMeasuredAtMs: number;
  if (counterDurMin !== null) {
    startMeasuredAtMs = sample.vehicleMeasuredAtMs - Math.round(counterDurMin * 60_000);
  } else {
    const wallSpeedKmh = wallGapMs > 0 ? odoDeltaKm / (wallGapMs / 3_600_000) : 0;
    if (odoDeltaKm > 0 && (wallSpeedKmh < 8 || wallSpeedKmh > 145)) {
      const estLeadMs = Math.max(60_000, Math.round((odoDeltaKm / 38) * 3_600_000));
      const leadInMs = wallSpeedKmh < 8 ? Math.min(wallGapMs, estLeadMs) : estLeadMs;
      startMeasuredAtMs = sample.vehicleMeasuredAtMs - leadInMs;
    } else if (prevSnapshot && prevSnapshot.vehicleMeasuredAtMs < sample.vehicleMeasuredAtMs) {
      startMeasuredAtMs = prevSnapshot.vehicleMeasuredAtMs;
    } else {
      startMeasuredAtMs = sample.vehicleMeasuredAtMs - 60_000;
    }
  }

  return {
    startMeasuredAtMs,
    firstMovingMeasuredAtMs: sample.vehicleMeasuredAtMs,
    lastMovingMeasuredAtMs: sample.vehicleMeasuredAtMs,
    startOdometerKm: prevOdo,
    lastOdometerKm: curOdo,
    startBatterySoc:
      prevSnapshot?.batterySocRaw ??
      prevSnapshot?.batterySoc ??
      sample.batterySocRaw ??
      sample.batterySoc ??
      null,
    lastBatterySoc: sample.batterySocRaw ?? sample.batterySoc ?? null,
    startBatteryEnergyKwh: prevSnapshot?.batteryEnergyKwh ?? null,
    lastBatteryEnergyKwh: sample.batteryEnergyKwh ?? null,
    batteryCapacityKwh: sample.batteryCapacityKwh ?? prevSnapshot?.batteryCapacityKwh ?? null,
    startEstimatedRangeKm: prevSnapshot?.estimatedRangeKm ?? null,
    lastEstimatedRangeKm: sample.estimatedRangeKm ?? null,
    startLat: prevSnapshot?.latitude ?? null,
    startLon: prevSnapshot?.longitude ?? null,
    lastLat: sample.latitude ?? null,
    lastLon: sample.longitude ?? null,
    baselineCounters: prevSnapshot?.tripCounters ?? null,
    latestReportedCurrentTrip: sample.reportedCurrentTrip ?? null,
  };
}

function sameTripCounterValues(
  a: CompletedTripSummary | null | undefined,
  b: CompletedTripSummary | null | undefined
): boolean {
  if (!a || !b) return false;
  return (
    Math.abs(a.distanceKm - b.distanceKm) < 0.05 &&
    Math.abs(a.durationMinutes - b.durationMinutes) < 0.25 &&
    Math.abs(a.averageConsumptionKwhPer100Km - b.averageConsumptionKwhPer100Km) < 0.05
  );
}

function resolveUsableCapacityKwh(
  explicitCapKwh: number | null,
  startRangeKm: number | null,
  startSoc: number | null,
  endRangeKm: number | null,
  endSoc: number | null
): number {
  if (explicitCapKwh !== null && Number.isFinite(explicitCapKwh) && explicitCapKwh >= 35 && explicitCapKwh <= 130) {
    if (explicitCapKwh >= 87 && explicitCapKwh <= 90) return 85.0;
    if (explicitCapKwh >= 51 && explicitCapKwh <= 54) return 50.0;
    return Number((explicitCapKwh * 0.96).toFixed(2));
  }
  const pairs: Array<[number | null, number | null]> = [
    [startRangeKm, startSoc],
    [endRangeKm, endSoc],
  ];
  for (const [range, soc] of pairs) {
    if (
      range !== null &&
      Number.isFinite(range) &&
      range >= 40 &&
      soc !== null &&
      Number.isFinite(soc) &&
      soc >= 20
    ) {
      return range / (soc / 100) >= 360 ? 85.0 : 50.0;
    }
  }
  return 85.0;
}

async function resolveCompletedTripForPark(
  db: D1Database,
  sourceKey: string,
  session: ActiveDriveSessionState | null,
  sample: TelemetrySample,
  curOdo: number | null,
  prevOdo: number | null
): Promise<ResolvedTripCandidate | null> {
  const endOdoKm = curOdo ?? session?.lastOdometerKm ?? prevOdo;
  const startOdoKm = session?.startOdometerKm ?? null;
  const odoDeltaKm =
    startOdoKm !== null && endOdoKm !== null ? Number((endOdoKm - startOdoKm).toFixed(3)) : null;

  // Priority 1: Direct plausible per-trip summary from vehicle
  const direct =
    sample.lastCompletedTrip ??
    sample.reportedCurrentTrip ??
    session?.latestReportedCurrentTrip ??
    null;

  if (direct) {
    const directMeasured = direct.distanceKm >= MIN_SCORABLE_TRIP_DISTANCE_KM;
    if (odoDeltaKm === null) {
      return { summary: direct, isMeasuredConsumption: directMeasured };
    }
    const baselineCurrent = session?.baselineCounters?.currentTrip ?? null;
    const changedFromBaseline = !baselineCurrent || !sameTripCounterValues(direct, baselineCurrent);
    if (changedFromBaseline) {
      const tol = Math.max(1.5, odoDeltaKm * 0.30);
      if (Math.abs(direct.distanceKm - odoDeltaKm) <= tol) {
        return { summary: direct, isMeasuredConsumption: directMeasured };
      }
      if (direct.distanceKm > odoDeltaKm && endOdoKm !== null) {
        const prevTrip = await db
          .prepare(
            `SELECT id, source_trip_id, distance_km, duration_minutes, ended_measured_at_ms
             FROM trips
             WHERE source_key = ?
             ORDER BY ended_measured_at_ms DESC LIMIT 1`
          )
          .bind(sourceKey)
          .first<{
            id: string;
            source_trip_id: string | null;
            distance_km: number;
            duration_minutes: number;
            ended_measured_at_ms: number;
          }>();
        if (
          prevTrip &&
          typeof prevTrip.source_trip_id === 'string' &&
          prevTrip.source_trip_id.startsWith('odo-') &&
          !prevTrip.source_trip_id.startsWith('odo-seg-')
        ) {
          const parts = prevTrip.source_trip_id.split('-');
          const prevBucket = parts.length >= 2 ? Number(parts[1]) : NaN;
          if (Number.isFinite(prevBucket) && prevBucket > 0) {
            const prevEndOdo = prevBucket / 5;
            const prevOriginOdo = prevEndOdo - Number(prevTrip.distance_km);
            const newOriginOdo = endOdoKm - direct.distanceKm;
            const endedAtRef = direct.endedAtMs ?? sample.vehicleMeasuredAtMs;
            if (
              Math.abs(newOriginOdo - prevOriginOdo) <= 0.6 &&
              endedAtRef - Number(prevTrip.ended_measured_at_ms) <= 6 * 3600_000 &&
              Math.abs(direct.distanceKm - Number(prevTrip.distance_km) - odoDeltaKm) <= tol
            ) {
              return { summary: direct, isMeasuredConsumption: directMeasured };
            }
          }
        }
      }
    }
  }

  // Priority 2 & 3: Synthesize trip from odometer segment delta + counter/BMS/fallback consumption
  if (startOdoKm === null || endOdoKm === null || odoDeltaKm === null || odoDeltaKm < 0.30) {
    return null;
  }

  let startedAtMs = session ? session.startMeasuredAtMs : sample.vehicleMeasuredAtMs - 60_000;
  const endedAtMs =
    session &&
    session.lastMovingMeasuredAtMs !== null &&
    session.lastMovingMeasuredAtMs >= startedAtMs + 30_000
      ? session.lastMovingMeasuredAtMs
      : sample.vehicleMeasuredAtMs;
  let durationMinutes = Math.max(1, Number(((endedAtMs - startedAtMs) / 60_000).toFixed(2)));

  const baseCounters = session?.baselineCounters ?? null;
  const endCounters = sample.tripCounters ?? null;

  const counterDurMin = resolveCounterDurationDeltaMinutes(
    baseCounters,
    endCounters,
    odoDeltaKm,
    Number.POSITIVE_INFINITY
  );
  const impliedSpeedKmh = odoDeltaKm / (durationMinutes / 60);
  const isSparseSession =
    session !== null &&
    session.firstMovingMeasuredAtMs !== null &&
    session.lastMovingMeasuredAtMs !== null &&
    Math.abs(session.lastMovingMeasuredAtMs - session.firstMovingMeasuredAtMs) <= 60_000 &&
    odoDeltaKm >= 3.0;
  if (impliedSpeedKmh > 145 || (counterDurMin !== null && isSparseSession)) {
    const recoveredMin =
      counterDurMin !== null
        ? counterDurMin
        : odoDeltaKm / ((await estimateHistoricalMeanSpeedKmh(db, sourceKey)) / 60);
    durationMinutes = Math.max(1, Number(recoveredMin.toFixed(2)));
    startedAtMs = endedAtMs - Math.round(durationMinutes * 60_000);
    const prevEndRow = await db
      .prepare(
        `SELECT ended_measured_at_ms FROM trips
         WHERE source_key = ? AND ended_measured_at_ms < ?
         ORDER BY ended_measured_at_ms DESC LIMIT 1`
      )
      .bind(sourceKey, endedAtMs)
      .first<{ ended_measured_at_ms: number }>();
    const prevEndMs = prevEndRow ? Number(prevEndRow.ended_measured_at_ms) : null;
    if (prevEndMs !== null && startedAtMs < prevEndMs && endedAtMs - prevEndMs >= 60_000) {
      startedAtMs = prevEndMs;
      durationMinutes = Math.max(1, Number(((endedAtMs - startedAtMs) / 60_000).toFixed(2)));
    }
  }

  let consumptionKwhPer100Km: number | null = null;
  let isMeasuredConsumption = false;
  const meetsMinDist = odoDeltaKm >= MIN_SCORABLE_TRIP_DISTANCE_KM;

  // 2a: Low-noise monotonic counter delta across lastChargeTrip, myTrip, currentTrip
  let bestCounterDist = Infinity;
  const counterKeys: Array<keyof TripCountersSnapshot> = ['lastChargeTrip', 'myTrip', 'currentTrip'];
  for (const key of counterKeys) {
    const b0 = baseCounters?.[key] ?? null;
    const b1 = endCounters?.[key] ?? null;
    if (!b0 || !b1) continue;
    const dDist = b1.distanceKm - b0.distanceKm;
    if (dDist <= 0) continue;
    if (Math.abs(dDist - odoDeltaKm) > Math.max(1.2, odoDeltaKm * 0.25)) continue;
    if (b1.distanceKm / dDist > 25) continue;
    const e0 = (b0.distanceKm * b0.averageConsumptionKwhPer100Km) / 100;
    const e1 = (b1.distanceKm * b1.averageConsumptionKwhPer100Km) / 100;
    const cons = (100 * (e1 - e0)) / dDist;
    if (Number.isFinite(cons) && cons >= 6.0 && cons <= 55.0 && b1.distanceKm < bestCounterDist) {
      bestCounterDist = b1.distanceKm;
      consumptionKwhPer100Km = cons;
      isMeasuredConsumption = meetsMinDist;
    }
  }

  // 2b: Reset lastChargeTrip matching this drive
  if (consumptionKwhPer100Km === null) {
    const b0 = baseCounters?.lastChargeTrip ?? null;
    const b1 = endCounters?.lastChargeTrip ?? null;
    if (
      b1 &&
      b1.distanceKm < (b0?.distanceKm ?? Infinity) &&
      Math.abs(b1.distanceKm - odoDeltaKm) <= Math.max(1.0, odoDeltaKm * 0.20) &&
      b1.averageConsumptionKwhPer100Km >= 6.0 &&
      b1.averageConsumptionKwhPer100Km <= 55.0
    ) {
      consumptionKwhPer100Km = b1.averageConsumptionKwhPer100Km;
      isMeasuredConsumption = meetsMinDist;
    }
  }

  // 3a: Direct BMS remaining energy (kWh) delta
  const startEnergy = session?.startBatteryEnergyKwh ?? null;
  const endEnergy = sample.batteryEnergyKwh ?? session?.lastBatteryEnergyKwh ?? null;
  if (
    consumptionKwhPer100Km === null &&
    startEnergy !== null &&
    endEnergy !== null &&
    startEnergy - endEnergy > 0.05
  ) {
    const cons = (100 * (startEnergy - endEnergy)) / odoDeltaKm;
    if (Number.isFinite(cons) && cons >= 6.0 && cons <= 58.0) {
      consumptionKwhPer100Km = cons;
      isMeasuredConsumption = meetsMinDist;
    }
  }

  // 3b: BMS SoC delta with pack capacity inference
  const startSoc = session?.startBatterySoc ?? null;
  const endSoc = sample.batterySocRaw ?? sample.batterySoc ?? session?.lastBatterySoc ?? null;
  const usableCapacityKwh = resolveUsableCapacityKwh(
    sample.batteryCapacityKwh ?? session?.batteryCapacityKwh ?? null,
    session?.startEstimatedRangeKm ?? null,
    startSoc,
    sample.estimatedRangeKm ?? session?.lastEstimatedRangeKm ?? null,
    endSoc
  );
  if (
    consumptionKwhPer100Km === null &&
    meetsMinDist &&
    startSoc !== null &&
    endSoc !== null &&
    startSoc - endSoc > 0
  ) {
    const deltaSoc = startSoc - endSoc;
    const rawCons = (((deltaSoc / 100) * usableCapacityKwh) / odoDeltaKm) * 100;
    const hasFractionalSoc = !Number.isInteger(startSoc) || !Number.isInteger(endSoc);
    const hasSufficientResolution = hasFractionalSoc
      ? odoDeltaKm >= MIN_SCORABLE_TRIP_DISTANCE_KM && deltaSoc >= 0.2
      : odoDeltaKm >= MIN_SCORABLE_TRIP_DISTANCE_KM && deltaSoc >= 1;
    if (
      Number.isFinite(rawCons) &&
      rawCons >= 7.0 &&
      rawCons <= 55.0 &&
      hasSufficientResolution
    ) {
      if (!hasFractionalSoc && odoDeltaKm < 5.0) {
        const refCounter =
          endCounters?.lastChargeTrip ??
          endCounters?.myTrip ??
          endCounters?.currentTrip ??
          baseCounters?.currentTrip ??
          null;
        if (
          refCounter &&
          Number.isFinite(refCounter.averageConsumptionKwhPer100Km) &&
          refCounter.averageConsumptionKwhPer100Km >= 8.0 &&
          refCounter.averageConsumptionKwhPer100Km <= 48.0
        ) {
          const wRaw = (odoDeltaKm * odoDeltaKm) / (odoDeltaKm * odoDeltaKm + 6.25);
          consumptionKwhPer100Km =
            wRaw * rawCons + (1 - wRaw) * refCounter.averageConsumptionKwhPer100Km;
        } else {
          consumptionKwhPer100Km = rawCons;
        }
      } else {
        consumptionKwhPer100Km = rawCons;
      }
      isMeasuredConsumption = true;
    }
  }

  // Fallback (non-measured; withheld from scoring and Ridge calibration)
  if (consumptionKwhPer100Km === null) {
    const fallbackCounter =
      endCounters?.lastChargeTrip ??
      endCounters?.myTrip ??
      endCounters?.currentTrip ??
      baseCounters?.currentTrip ??
      null;
    if (
      fallbackCounter &&
      Number.isFinite(fallbackCounter.averageConsumptionKwhPer100Km) &&
      fallbackCounter.averageConsumptionKwhPer100Km >= 6.0 &&
      fallbackCounter.averageConsumptionKwhPer100Km <= 55.0
    ) {
      consumptionKwhPer100Km = fallbackCounter.averageConsumptionKwhPer100Km;
    }
  }

  if (consumptionKwhPer100Km === null) {
    const meanRow = await db
      .prepare(
        `SELECT AVG(actual_consumption_kwh_per_100km) AS avg_cons
         FROM trips
         WHERE source_key = ?
           AND (score_withheld_reason IS NULL OR score_withheld_reason != 'COARSE_ENERGY_RESOLUTION')`
      )
      .bind(sourceKey)
      .first<{ avg_cons: number | null }>();
    if (meanRow && meanRow.avg_cons !== null && Number.isFinite(Number(meanRow.avg_cons))) {
      consumptionKwhPer100Km = Number(meanRow.avg_cons);
    }
  }

  if (consumptionKwhPer100Km === null) {
    const refRange = session?.startEstimatedRangeKm ?? sample.estimatedRangeKm ?? session?.lastEstimatedRangeKm ?? null;
    const refSoc = session?.startBatterySoc ?? endSoc;
    if (refRange !== null && refSoc !== null && refSoc > 0) {
      const impliedFullRangeKm = refRange / (refSoc / 100);
      if (impliedFullRangeKm > 100) {
        consumptionKwhPer100Km = (usableCapacityKwh / impliedFullRangeKm) * 100;
      }
    }
  }

  if (consumptionKwhPer100Km === null || !Number.isFinite(consumptionKwhPer100Km) || consumptionKwhPer100Km <= 0) {
    consumptionKwhPer100Km = 18.5;
    isMeasuredConsumption = false;
  }
  if (!meetsMinDist) {
    isMeasuredConsumption = false;
  }

  const tripId = `odo-seg-${Math.round(startOdoKm * 100)}-${Math.round(endOdoKm * 100)}`;
  return {
    summary: {
      tripId,
      startedAtMs,
      endedAtMs,
      durationMinutes,
      distanceKm: Number(odoDeltaKm.toFixed(2)),
      averageConsumptionKwhPer100Km: Number(consumptionKwhPer100Km.toFixed(2)),
      startLatitude: session?.startLat ?? null,
      startLongitude: session?.startLon ?? null,
      endLatitude: sample.latitude ?? session?.lastLat ?? null,
      endLongitude: sample.longitude ?? session?.lastLon ?? null,
    },
    isMeasuredConsumption,
  };
}

async function ingestCompletedTripIfNew(
  db: D1Database,
  sourceKey: string,
  summary: CompletedTripSummary,
  sampleMeasuredAtMs: number,
  nowMs: number,
  state: PollerStateRow,
  capturedWhileParked: boolean,
  currentOdoKm: number | null = null,
  sample?: TelemetrySample,
  providerKind: 'synthetic' | 'live' = 'synthetic',
  isMeasuredConsumption = true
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

  let effSummary = summary;
  let effDedupKey = dedupKey;
  let effIsMeasured = isMeasuredConsumption;
  const endedAtMs = summary.endedAtMs ?? sampleMeasuredAtMs;
  let startedAtMs =
    summary.startedAtMs ??
    state.active_drive_started_measured_at_ms ??
    endedAtMs - Math.round(summary.durationMinutes * 60_000);

  // Same-trip continuation upgrade (regular currentTrip) OR mid-drive cellular-blackout stitch (odo-seg-).
  if (currentOdoKm !== null && Number.isFinite(currentOdoKm)) {
    const prevTrip = await db
      .prepare(
        `SELECT id, source_trip_id, distance_km, duration_minutes,
                actual_consumption_kwh_per_100km, started_measured_at_ms,
                ended_measured_at_ms, score_withheld_reason
         FROM trips
         WHERE source_key = ?
         ORDER BY ended_measured_at_ms DESC LIMIT 1`
      )
      .bind(sourceKey)
      .first<{
        id: string;
        source_trip_id: string | null;
        distance_km: number;
        duration_minutes: number;
        actual_consumption_kwh_per_100km: number;
        started_measured_at_ms: number | null;
        ended_measured_at_ms: number;
        score_withheld_reason: string | null;
      }>();

    if (
      prevTrip &&
      typeof prevTrip.source_trip_id === 'string' &&
      prevTrip.source_trip_id.startsWith('odo-') &&
      !prevTrip.source_trip_id.startsWith('odo-seg-')
    ) {
      const parts = prevTrip.source_trip_id.split('-');
      const prevBucket = parts.length >= 2 ? Number(parts[1]) : NaN;
      if (Number.isFinite(prevBucket) && prevBucket > 0) {
        const prevEndOdo = prevBucket / 5;
        const prevOriginOdo = prevEndOdo - Number(prevTrip.distance_km);
        const newOriginOdo = currentOdoKm - summary.distanceKm;
        if (
          Math.abs(newOriginOdo - prevOriginOdo) <= 0.6 &&
          summary.distanceKm > Number(prevTrip.distance_km) + 0.1 &&
          summary.durationMinutes >= Number(prevTrip.duration_minutes) &&
          endedAtMs - Number(prevTrip.ended_measured_at_ms) <= 6 * 3600_000
        ) {
          await db.prepare('DELETE FROM trips WHERE id = ?').bind(prevTrip.id).run();
        }
      }
    } else if (prevTrip) {
      const prevBounds = parseOdoSegmentBounds(prevTrip.source_trip_id);
      const curBounds = parseOdoSegmentBounds(summary.tripId);
      if (
        prevBounds &&
        curBounds &&
        Math.abs(curBounds[0] - prevBounds[1]) <= 0.15 &&
        endedAtMs > Number(prevTrip.ended_measured_at_ms)
      ) {
        const gapObsRes = await db
          .prepare(
            `SELECT vehicle_measured_at_ms, odometer_km
             FROM telemetry_observations
             WHERE source_key = ?
               AND odometer_km IS NOT NULL
               AND vehicle_measured_at_ms > ?
               AND vehicle_measured_at_ms <= ?
             ORDER BY vehicle_measured_at_ms ASC`
          )
          .bind(sourceKey, Number(prevTrip.ended_measured_at_ms), endedAtMs)
          .all<{ vehicle_measured_at_ms: number; odometer_km: number }>();
        const gapObs = gapObsRes.results;
        const hasStationaryObs = gapObs.some(
          (o) => Math.abs(Number(o.odometer_km) - prevBounds[1]) < 0.03
        );
        const firstObs = gapObs.length > 0 ? gapObs[0] : null;
        if (!hasStationaryObs && firstObs) {
          const gapMs = Number(firstObs.vehicle_measured_at_ms) - Number(prevTrip.ended_measured_at_ms);
          const odoJumpKm = Number(firstObs.odometer_km) - prevBounds[1];
          const blackoutSpeedKmh = gapMs > 0 ? odoJumpKm / (gapMs / 3_600_000) : 0;
          if (
            gapMs > 0 &&
            gapMs <= 25 * 60_000 &&
            odoJumpKm >= 0.25 &&
            blackoutSpeedKmh >= 15 &&
            blackoutSpeedKmh <= 160
          ) {
            await db.prepare('DELETE FROM trips WHERE id = ?').bind(prevTrip.id).run();
            const mergedStartMs =
              prevTrip.started_measured_at_ms !== null && Number.isFinite(Number(prevTrip.started_measured_at_ms))
                ? Number(prevTrip.started_measured_at_ms)
                : Number(prevTrip.ended_measured_at_ms) - Math.round(Number(prevTrip.duration_minutes) * 60_000);
            const mergedDistKm = Number((Number(prevTrip.distance_km) + summary.distanceKm).toFixed(2));
            const mergedDurMin = Math.max(1, Number(((endedAtMs - mergedStartMs) / 60_000).toFixed(2)));
            const mergedCons = Number(
              (
                (Number(prevTrip.distance_km) * Number(prevTrip.actual_consumption_kwh_per_100km) +
                  summary.distanceKm * summary.averageConsumptionKwhPer100Km) /
                mergedDistKm
              ).toFixed(2)
            );
            const mergedTripId = `odo-seg-${Math.round(prevBounds[0] * 100)}-${Math.round(curBounds[1] * 100)}`;
            startedAtMs = mergedStartMs;
            effSummary = {
              ...summary,
              tripId: mergedTripId,
              startedAtMs: mergedStartMs,
              endedAtMs,
              distanceKm: mergedDistKm,
              durationMinutes: mergedDurMin,
              averageConsumptionKwhPer100Km: mergedCons,
            };
            effDedupKey = buildTripDedupKey(sourceKey, effSummary, sampleMeasuredAtMs);
            if (!effIsMeasured && prevTrip.score_withheld_reason !== 'COARSE_ENERGY_RESOLUTION' && Number(prevTrip.distance_km) >= summary.distanceKm * 2) {
              effIsMeasured = true;
            }
          }
        }
      }
    }
  }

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
    effSummary.durationMinutes,
    observations
  );

  const firstCoordObs = observations.find((o) => o.latitude !== null && o.longitude !== null);
  const lastCoordObs = [...observations]
    .reverse()
    .find((o) => o.latitude !== null && o.longitude !== null);

  const startLat = effSummary.startLatitude ?? state.active_drive_start_lat ?? firstCoordObs?.latitude ?? null;
  const startLon = effSummary.startLongitude ?? state.active_drive_start_lon ?? firstCoordObs?.longitude ?? null;
  const endLat = effSummary.endLatitude ?? lastCoordObs?.latitude ?? null;
  const endLon = effSummary.endLongitude ?? lastCoordObs?.longitude ?? null;

  const bearing = computeBearingDegrees(startLat, startLon, endLat, endLon);
  const sector = bearing !== null ? bearingToTurkishSector(bearing) : null;
  const avgSpeedKmh = Number((effSummary.distanceKm / (effSummary.durationMinutes / 60)).toFixed(1));
  const capturedBetweenPolls = capturedWhileParked && observations.length === 0;

  const tripId =
    effSummary.tripId && effSummary.tripId.trim().length > 0
      ? effSummary.tripId.trim()
      : `trip-${endedAtMs}-${Math.abs(simpleHash(effDedupKey)).toString(36)}`;

  let outsideTempMeanC = hvacAgg.outsideTempMeanC;
  let cabinTempStartC = hvacAgg.cabinTempStartC;
  let cabinTempEndC = hvacAgg.cabinTempEndC;
  let heatingDegreeMinutes = hvacAgg.heatingDegreeMinutes;
  let coolingDegreeMinutes = hvacAgg.coolingDegreeMinutes;
  let warmupCooldownDeltaC = hvacAgg.warmupCooldownDeltaC;
  let hvacSummaryTr = hvacAgg.hvacSummaryTr;

  // Score against strictly prior historical trips (evaluation trip is NOT in DB yet -> zero leakage!)
  let expectedKwhPer100Km: number | null = null;
  let residualKwhPer100Km: number | null = null;
  let efficiencyScore: number | null = null;
  let scoringMethod: ScoringMethod | null = null;
  let withheldReason: ScoreWithheldReason | null = null;
  let dataStatusLabel = 'Puanlandı';
  let calibrationTripCount = 0;

  let canScoreWithThermalFallback = false;
  let thermalHeatingDemandMeanC = 0;
  let thermalCoolingDemandMeanC = 0;

  if (!hvacAgg.hasSufficientHvacCoverage && providerKind === 'live') {
    if (observations.length === 0 && sample) {
      if (sample.outsideTempC !== null && Number.isFinite(sample.outsideTempC)) {
        outsideTempMeanC = Number(sample.outsideTempC.toFixed(1));
      }
      if (sample.cabinTempC !== null && Number.isFinite(sample.cabinTempC)) {
        cabinTempEndC = Number(sample.cabinTempC.toFixed(1));
      }
    } else if (
      hvacAgg.observationCoverageRatio >= 0.50 &&
      hvacAgg.outsideTempMeanC !== null &&
      hvacAgg.cabinTempEndC !== null
    ) {
      const validCabins = observations
        .map((o) => o.cabin_temp_c)
        .filter((v): v is number => v !== null && Number.isFinite(v));
      if (validCabins.length > 0) {
        const cabinMeanC = validCabins.reduce((acc, v) => acc + v, 0) / validCabins.length;
        const obsMins = Math.max(1, hvacAgg.observedMinutes);
        thermalHeatingDemandMeanC = Number(Math.max(0, cabinMeanC - hvacAgg.outsideTempMeanC).toFixed(2));
        thermalCoolingDemandMeanC = Number(Math.max(0, hvacAgg.outsideTempMeanC - cabinMeanC).toFixed(2));
        heatingDegreeMinutes = Number((thermalHeatingDemandMeanC * obsMins).toFixed(2));
        coolingDegreeMinutes = Number((thermalCoolingDemandMeanC * obsMins).toFixed(2));
        warmupCooldownDeltaC =
          hvacAgg.cabinTempStartC !== null
            ? Number(Math.abs(hvacAgg.cabinTempEndC - hvacAgg.cabinTempStartC).toFixed(2))
            : null;
        const fmtTr = (v: number) => v.toFixed(1).replace('.', ',');
        const startStr = hvacAgg.cabinTempStartC !== null ? `${fmtTr(hvacAgg.cabinTempStartC)}°C` : '—';
        hvacSummaryTr = `Kabin ${startStr} → ${fmtTr(hvacAgg.cabinTempEndC)}°C · Dış ort. ${fmtTr(hvacAgg.outsideTempMeanC)}°C`;
        canScoreWithThermalFallback = true;
      }
    }
  }

  const isSparseOdoSegment =
    providerKind === 'live' && tripId.startsWith('odo-seg-') && hvacAgg.observationCoverageRatio < 0.50;

  if (!effIsMeasured) {
    withheldReason = 'COARSE_ENERGY_RESOLUTION';
    dataStatusLabel =
      isSparseOdoSegment && effSummary.distanceKm >= 5.0
        ? 'Eksik telemetri'
        : 'Kısa sürüş (enerji çözünürlüğü düşük)';
    if (isSparseOdoSegment) {
      hvacSummaryTr =
        hvacAgg.observationCount <= 1
          ? 'Sürüş sırasında araç telemetrisi yüklenemedi'
          : `Sürüş telemetrisi kesintili (%${Math.round(hvacAgg.observationCoverageRatio * 100)} kapsam)`;
    }
    calibrationTripCount = await countValidCalibrationTrips(db, sourceKey);
  } else if (!hvacAgg.hasSufficientHvacCoverage && !canScoreWithThermalFallback) {
    withheldReason = 'INSUFFICIENT_HVAC_DATA';
    if (isSparseOdoSegment) {
      dataStatusLabel = 'Eksik telemetri';
      hvacSummaryTr =
        hvacAgg.observationCount <= 1
          ? 'Sürüş sırasında araç telemetrisi yüklenemedi'
          : `Sürüş telemetrisi kesintili (%${Math.round(hvacAgg.observationCoverageRatio * 100)} kapsam)`;
    } else {
      dataStatusLabel = 'Klima verisi yetersiz';
    }
    calibrationTripCount = await countValidCalibrationTrips(db, sourceKey);
  } else {
    const historicalFeatures = await loadHistoricalCalibrationFeatures(db, sourceKey, tripId);
    calibrationTripCount = historicalFeatures.length;

    const targetFeatures: ModelTripFeatures = {
      id: tripId,
      distanceKm: effSummary.distanceKm,
      durationMinutes: effSummary.durationMinutes,
      actualConsumptionKwhPer100Km: effSummary.averageConsumptionKwhPer100Km,
      routeBearingDeg: bearing,
      heatingDemandMeanC: canScoreWithThermalFallback
        ? thermalHeatingDemandMeanC
        : hvacAgg.heatingDemandMeanC ?? 0,
      coolingDemandMeanC: canScoreWithThermalFallback
        ? thermalCoolingDemandMeanC
        : hvacAgg.coolingDemandMeanC ?? 0,
      hvacAutoRatio: hvacAgg.hvacAutoRatio ?? 0,
      fanSpeedTimeWeighted: hvacAgg.fanSpeedTimeWeighted,
      hasFanSpeedCoverage: hvacAgg.hasFanSpeedCoverage,
      warmupCooldownDeltaC,
    };

    const activeCurve = await ensureWeeklyEfficiencyCurve(db, sourceKey, endedAtMs).catch(
      () => null
    );

    if (
      activeCurve &&
      activeCurve.models &&
      activeCurve.distribution &&
      activeCurve.distribution.supportedMethod !== null &&
      activeCurve.sampleCount >= MIN_NORMAL_RESIDUALS
    ) {
      const prediction = predictWithWeeklyModels(targetFeatures, activeCurve.models);
      if (!prediction) {
        withheldReason = 'INSUFFICIENT_CALIBRATION';
        dataStatusLabel = 'Kalibrasyon sürüyor';
      } else {
        expectedKwhPer100Km = prediction.expectedConsumptionKwhPer100Km;
        residualKwhPer100Km = prediction.residualKwhPer100Km;
        calibrationTripCount = prediction.calibrationTripCount;

        const scored = scoreTripEfficiency(
          effSummary.averageConsumptionKwhPer100Km,
          expectedKwhPer100Km,
          activeCurve.distribution.residuals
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
    } else {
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
          effSummary.averageConsumptionKwhPer100Km,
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
      effDedupKey,
      effSummary.tripId ?? null,
      startedAtMs,
      endedAtMs,
      nowMs,
      Number(effSummary.durationMinutes.toFixed(2)),
      Number(effSummary.distanceKm.toFixed(2)),
      Number(effSummary.averageConsumptionKwhPer100Km.toFixed(2)),
      avgSpeedKmh,
      startLat,
      startLon,
      endLat,
      endLon,
      bearing,
      sector,
      outsideTempMeanC,
      cabinTempStartC,
      cabinTempEndC,
      hvacAgg.setpointMeanC,
      heatingDegreeMinutes,
      coolingDegreeMinutes,
      warmupCooldownDeltaC,
      hvacAgg.hvacActiveRatio,
      hvacAgg.hvacAutoRatio,
      hvacAgg.fanSpeedTimeWeighted,
      hvacSummaryTr,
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
    dedupKey: effDedupKey,
  };
}

/**
 * Self-healing repair for existing odo-seg- trips distorted by missing telemetry uploads
 * (e.g. 5-minute start cap causing avg_speed_kmh > 145 or sparse legacy labels).
 * Fast no-op when no rows match.
 */
export async function repairHistoricalMissingTelemetryTrips(db: D1Database): Promise<number> {
  const candidates = await db
    .prepare(
      `SELECT id, source_key, started_measured_at_ms, ended_measured_at_ms,
              duration_minutes, distance_km, avg_speed_kmh,
              observation_count, observation_coverage_ratio, data_status_label
       FROM trips
       WHERE source_trip_id LIKE 'odo-seg-%'
         AND (
           avg_speed_kmh > 145
           OR (observation_coverage_ratio < 0.50 AND data_status_label = 'Klima verisi yetersiz')
         )`
    )
    .all<{
      id: string;
      source_key: string;
      started_measured_at_ms: number | null;
      ended_measured_at_ms: number;
      duration_minutes: number;
      distance_km: number;
      avg_speed_kmh: number | null;
      observation_count: number;
      observation_coverage_ratio: number;
      data_status_label: string;
    }>();

  if (candidates.results.length === 0) return 0;

  const speedBySource = new Map<string, number>();
  let repaired = 0;

  for (const row of candidates.results) {
    let meanSpeed = speedBySource.get(row.source_key);
    if (meanSpeed === undefined) {
      meanSpeed = await estimateHistoricalMeanSpeedKmh(db, row.source_key);
      speedBySource.set(row.source_key, meanSpeed);
    }

    const endedMs = Number(row.ended_measured_at_ms);
    const distKm = Number(row.distance_km);
    let newDurMin = Number(row.duration_minutes);
    let newStartMs =
      row.started_measured_at_ms !== null
        ? Number(row.started_measured_at_ms)
        : endedMs - Math.round(newDurMin * 60_000);
    let newSpeedKmh = row.avg_speed_kmh !== null ? Number(row.avg_speed_kmh) : distKm / (Math.max(1, newDurMin) / 60);

    if (newSpeedKmh > 145 && distKm > 0) {
      newDurMin = Math.max(1, Number((distKm / (meanSpeed / 60)).toFixed(2)));
      newStartMs = endedMs - Math.round(newDurMin * 60_000);
      const prevEndRow = await db
        .prepare(
          `SELECT ended_measured_at_ms FROM trips
           WHERE source_key = ? AND ended_measured_at_ms < ?
           ORDER BY ended_measured_at_ms DESC LIMIT 1`
        )
        .bind(row.source_key, endedMs)
        .first<{ ended_measured_at_ms: number }>();
      const prevEndMs = prevEndRow ? Number(prevEndRow.ended_measured_at_ms) : null;
      if (prevEndMs !== null && newStartMs < prevEndMs && endedMs - prevEndMs >= 60_000) {
        newStartMs = prevEndMs;
        newDurMin = Math.max(1, Number(((endedMs - newStartMs) / 60_000).toFixed(2)));
      }
      newSpeedKmh = Number((distKm / (newDurMin / 60)).toFixed(1));
    }

    const obsCount = Number(row.observation_count ?? 0);
    const obsCovPct = Math.round(Number(row.observation_coverage_ratio ?? 0) * 100);
    const newSummary =
      obsCount <= 1
        ? 'Sürüş sırasında araç telemetrisi yüklenemedi'
        : `Sürüş telemetrisi kesintili (%${obsCovPct} kapsam)`;

    await db
      .prepare(
        `UPDATE trips
         SET started_measured_at_ms = ?,
             duration_minutes = ?,
             avg_speed_kmh = ?,
             data_status_label = 'Eksik telemetri',
             hvac_summary = ?
         WHERE id = ?`
      )
      .bind(newStartMs, newDurMin, newSpeedKmh, newSummary, row.id)
      .run();
    repaired++;
  }
  return repaired;
}

export interface HistoricalRecalculationSummary {
  sourceKeys: string[];
  upgradedResolutionCount: number;
  rescoredCount: number;
  curveSampleCount: number;
}

async function backfillPendingCalibrationTrips(
  db: D1Database,
  sourceKey: string,
  curve: StoredWeeklyCurveSnapshot
): Promise<number> {
  if (
    !curve.distribution ||
    curve.distribution.supportedMethod === null ||
    curve.sampleCount < MIN_NORMAL_RESIDUALS
  ) {
    return 0;
  }
  const pendingRes = await db
    .prepare(
      `SELECT id FROM trips
       WHERE source_key = ?
         AND score_withheld_reason = 'INSUFFICIENT_CALIBRATION'
         AND distance_km >= 1.5`
    )
    .bind(sourceKey)
    .all<{ id: string }>();
  if (pendingRes.results.length === 0) return 0;

  const allFeatures = await loadHistoricalCalibrationFeatures(db, sourceKey);
  if (allFeatures.length < MIN_NORMAL_RESIDUALS) return 0;

  const featureMap = new Map<string, ModelTripFeatures>();
  for (const f of allFeatures) featureMap.set(f.id, f);

  let updated = 0;
  for (const row of pendingRes.results) {
    const target = featureMap.get(String(row.id));
    if (!target) continue;
    const trainSet = allFeatures.filter((f) => f.id !== target.id);
    const prediction = predictExpectedConsumption(target, trainSet);
    if (!prediction) continue;
    const scored = scoreTripEfficiency(
      target.actualConsumptionKwhPer100Km,
      prediction.expectedConsumptionKwhPer100Km,
      curve.distribution.residuals
    );
    if (scored.score === null) continue;
    await db
      .prepare(
        `UPDATE trips
         SET expected_consumption_kwh_per_100km = ?,
             residual_kwh_per_100km = ?,
             efficiency_score = ?,
             scoring_method = ?,
             score_withheld_reason = NULL,
             data_status_label = 'Puanlandı',
             model_version = ?,
             calibration_trip_count = ?
         WHERE id = ?`
      )
      .bind(
        prediction.expectedConsumptionKwhPer100Km,
        prediction.residualKwhPer100Km,
        scored.score,
        scored.scoringMethod,
        prediction.modelVersion,
        prediction.calibrationTripCount,
        target.id
      )
      .run();
    updated++;
  }
  return updated;
}

/**
 * One-time or on-demand full historical recalculation:
 * 1) Enforces the 1.5 km minimum resolution floor.
 * 2) Unlocks historical >= 1.5 km COARSE_ENERGY_RESOLUTION odo-seg- trips that have a measured SoC drop.
 * 3) Repairs distorted missing-telemetry trips.
 * 4) Refits the efficiency curve snapshot with the current model version.
 * 5) Re-scores all eligible trips strictly out-of-sample (LOOCV).
 */
export async function recalculateHistoricalTrips(
  db: D1Database,
  options: { sourceKey?: string; nowMs: number }
): Promise<HistoricalRecalculationSummary> {
  const sourceKeys: string[] = [];
  if (options.sourceKey) {
    sourceKeys.push(options.sourceKey);
  } else {
    const srcRes = await db
      .prepare('SELECT DISTINCT source_key FROM trips')
      .all<{ source_key: string }>();
    for (const r of srcRes.results) {
      if (r.source_key) sourceKeys.push(String(r.source_key));
    }
  }

  let upgradedResolutionCount = 0;
  let rescoredCount = 0;
  let curveSampleCount = 0;

  for (const sourceKey of sourceKeys) {
    // 1. Enforce < 1.5 km floor
    await db
      .prepare(
        `UPDATE trips
         SET expected_consumption_kwh_per_100km = NULL,
             residual_kwh_per_100km = NULL,
             efficiency_score = NULL,
             scoring_method = NULL,
             score_withheld_reason = 'COARSE_ENERGY_RESOLUTION',
             data_status_label = 'Kısa sürüş (enerji çözünürlüğü düşük)'
         WHERE source_key = ? AND distance_km < 1.5`
      )
      .bind(sourceKey)
      .run();

    // 2. Unlock historical odo-seg- trips >= 1.5 km with measured battery_soc drop
    const coarseRes = await db
      .prepare(
        `SELECT id, source_trip_id, started_measured_at_ms, ended_measured_at_ms,
                duration_minutes, distance_km, actual_consumption_kwh_per_100km,
                observation_coverage_ratio, hvac_coverage_ratio,
                outside_temp_mean_c, cabin_temp_end_c
         FROM trips
         WHERE source_key = ?
           AND distance_km >= 1.5
           AND score_withheld_reason = 'COARSE_ENERGY_RESOLUTION'`
      )
      .bind(sourceKey)
      .all<{
        id: string;
        source_trip_id: string | null;
        started_measured_at_ms: number | null;
        ended_measured_at_ms: number;
        duration_minutes: number;
        distance_km: number;
        actual_consumption_kwh_per_100km: number;
        observation_coverage_ratio: number;
        hvac_coverage_ratio: number;
        outside_temp_mean_c: number | null;
        cabin_temp_end_c: number | null;
      }>();

    for (const row of coarseRes.results) {
      const bounds = parseOdoSegmentBounds(row.source_trip_id ?? row.id);
      if (!bounds) continue;
      const [startOdoKm, endOdoKm] = bounds;
      const distKm = Number(row.distance_km);
      const endedMs = Number(row.ended_measured_at_ms);
      const startedMs =
        row.started_measured_at_ms !== null
          ? Number(row.started_measured_at_ms)
          : endedMs - Math.round(Number(row.duration_minutes) * 60_000);

      const obsRes = await db
        .prepare(
          `SELECT vehicle_measured_at_ms, odometer_km, battery_soc
           FROM telemetry_observations
           WHERE source_key = ?
             AND battery_soc IS NOT NULL
             AND vehicle_measured_at_ms BETWEEN ? AND ?
           ORDER BY vehicle_measured_at_ms ASC`
        )
        .bind(sourceKey, startedMs - 10 * 60_000, endedMs + 2 * 60_000)
        .all<{
          vehicle_measured_at_ms: number;
          odometer_km: number | null;
          battery_soc: number;
        }>();
      const obs = obsRes.results;
      if (obs.length === 0) continue;

      let startSoc: number | null = null;
      const startCandidates = obs.filter(
        (o) =>
          Number(o.vehicle_measured_at_ms) <= startedMs + 60_000 &&
          (o.odometer_km === null || Number(o.odometer_km) <= startOdoKm + 0.6)
      );
      if (startCandidates.length > 0) {
        startSoc = Number(startCandidates[startCandidates.length - 1].battery_soc);
      } else {
        const first = obs[0];
        if (first.odometer_km === null || Number(first.odometer_km) < endOdoKm) {
          startSoc = Number(first.battery_soc);
        }
      }

      let endSoc: number | null = null;
      const endCandidates = obs.filter(
        (o) =>
          Number(o.vehicle_measured_at_ms) <= endedMs + 90_000 &&
          (o.odometer_km === null || Number(o.odometer_km) >= endOdoKm - 0.6)
      );
      if (endCandidates.length > 0) {
        endSoc = Number(endCandidates[endCandidates.length - 1].battery_soc);
      } else {
        const within = obs.filter(
          (o) =>
            Number(o.vehicle_measured_at_ms) >= startedMs &&
            Number(o.vehicle_measured_at_ms) <= endedMs + 60_000
        );
        if (within.length > 0) {
          endSoc = Number(within[within.length - 1].battery_soc);
        }
      }

      if (startSoc === null || endSoc === null || startSoc - endSoc <= 0) continue;
      const deltaSoc = startSoc - endSoc;
      const hasFractional = !Number.isInteger(startSoc) || !Number.isInteger(endSoc);
      if (hasFractional ? deltaSoc < 0.2 : deltaSoc < 1) continue;

      const rawCons = (((deltaSoc / 100) * 85.0) / distKm) * 100;
      if (!Number.isFinite(rawCons) || rawCons < 7.0 || rawCons > 55.0) continue;

      const storedCons = Number(row.actual_consumption_kwh_per_100km);
      let newCons = rawCons;
      if (!hasFractional && distKm < 5.0 && storedCons >= 8.0 && storedCons <= 48.0) {
        const wRaw = (distKm * distKm) / (distKm * distKm + 6.25);
        newCons = wRaw * rawCons + (1 - wRaw) * storedCons;
      }

      const hasCoverage =
        Number(row.hvac_coverage_ratio) >= 0.60 ||
        (Number(row.observation_coverage_ratio) >= 0.50 &&
          row.outside_temp_mean_c !== null &&
          row.cabin_temp_end_c !== null);

      await db
        .prepare(
          `UPDATE trips
           SET actual_consumption_kwh_per_100km = ?,
               score_withheld_reason = ?,
               data_status_label = ?
           WHERE id = ?`
        )
        .bind(
          Number(newCons.toFixed(2)),
          hasCoverage ? 'INSUFFICIENT_CALIBRATION' : 'INSUFFICIENT_HVAC_DATA',
          hasCoverage ? 'Kalibrasyon sürüyor' : 'Klima verisi yetersiz',
          row.id
        )
        .run();
      upgradedResolutionCount++;
    }

    // 3. Repair distorted missing-telemetry rows
    await repairHistoricalMissingTelemetryTrips(db);

    // 4. Force-rebuild weekly efficiency curve snapshot with current model version
    const curve = await ensureWeeklyEfficiencyCurve(db, sourceKey, options.nowMs, true);
    if (curve && curve.sampleCount > curveSampleCount) {
      curveSampleCount = curve.sampleCount;
    }

    // 5. Re-score ALL eligible trips strictly out-of-sample (LOOCV)
    const allFeatures = await loadHistoricalCalibrationFeatures(db, sourceKey);
    const loocvResiduals = computeOutOfSampleResiduals(allFeatures);
    const distribution = analyzeResidualDistribution(loocvResiduals);

    for (const target of allFeatures) {
      const trainSet = allFeatures.filter((f) => f.id !== target.id);
      const pred = predictExpectedConsumption(target, trainSet);
      if (!pred || distribution.supportedMethod === null || allFeatures.length < MIN_NORMAL_RESIDUALS) {
        await db
          .prepare(
            `UPDATE trips
             SET expected_consumption_kwh_per_100km = ?,
                 residual_kwh_per_100km = ?,
                 efficiency_score = NULL,
                 scoring_method = NULL,
                 score_withheld_reason = 'INSUFFICIENT_CALIBRATION',
                 data_status_label = 'Kalibrasyon sürüyor',
                 model_version = ?,
                 calibration_trip_count = ?
             WHERE id = ?`
          )
          .bind(
            pred?.expectedConsumptionKwhPer100Km ?? null,
            pred?.residualKwhPer100Km ?? null,
            CONSUMPTION_MODEL_VERSION,
            trainSet.length,
            target.id
          )
          .run();
        continue;
      }

      const scored = scoreTripEfficiency(
        target.actualConsumptionKwhPer100Km,
        pred.expectedConsumptionKwhPer100Km,
        loocvResiduals
      );
      if (scored.score === null) {
        await db
          .prepare(
            `UPDATE trips
             SET expected_consumption_kwh_per_100km = ?,
                 residual_kwh_per_100km = ?,
                 efficiency_score = NULL,
                 scoring_method = NULL,
                 score_withheld_reason = 'INSUFFICIENT_CALIBRATION',
                 data_status_label = 'Kalibrasyon sürüyor',
                 model_version = ?,
                 calibration_trip_count = ?
             WHERE id = ?`
          )
          .bind(
            pred.expectedConsumptionKwhPer100Km,
            pred.residualKwhPer100Km,
            pred.modelVersion,
            pred.calibrationTripCount,
            target.id
          )
          .run();
        continue;
      }

      await db
        .prepare(
          `UPDATE trips
           SET expected_consumption_kwh_per_100km = ?,
               residual_kwh_per_100km = ?,
               efficiency_score = ?,
               scoring_method = ?,
               score_withheld_reason = NULL,
               data_status_label = 'Puanlandı',
               model_version = ?,
               calibration_trip_count = ?
           WHERE id = ?`
        )
        .bind(
          pred.expectedConsumptionKwhPer100Km,
          pred.residualKwhPer100Km,
          scored.score,
          scored.scoringMethod,
          pred.modelVersion,
          pred.calibrationTripCount,
          target.id
        )
        .run();
      rescoredCount++;
    }
  }

  return {
    sourceKeys,
    upgradedResolutionCount,
    rescoredCount,
    curveSampleCount,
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
  observation_coverage_ratio: number;
  hvac_coverage_ratio: number;
}

async function countValidCalibrationTrips(db: D1Database, sourceKey: string): Promise<number> {
  const row = await db
    .prepare(
      `SELECT COUNT(*) AS cnt FROM trips
       WHERE source_key = ?
         AND (
           hvac_coverage_ratio >= 0.60
           OR (
             observation_coverage_ratio >= 0.50
             AND outside_temp_mean_c IS NOT NULL
             AND cabin_temp_end_c IS NOT NULL
           )
         )
         AND (score_withheld_reason IS NULL OR score_withheld_reason = 'INSUFFICIENT_CALIBRATION')
         AND distance_km >= 1.5`
    )
    .bind(sourceKey)
    .first<{ cnt: number }>();
  return row ? Number(row.cnt) : 0;
}

export async function loadHistoricalCalibrationFeatures(
  db: D1Database,
  sourceKey: string,
  excludeTripId?: string,
  maxEndedAtMs?: number
): Promise<ModelTripFeatures[]> {
  const hasCutoff = maxEndedAtMs !== undefined && Number.isFinite(maxEndedAtMs);
  const query = hasCutoff
    ? `SELECT id, distance_km, duration_minutes, actual_consumption_kwh_per_100km,
              route_bearing_deg, heating_degree_minutes, cooling_degree_minutes,
              hvac_auto_ratio, fan_speed_time_weighted, warmup_cooldown_delta_c,
              observation_coverage_ratio, hvac_coverage_ratio
       FROM trips
       WHERE source_key = ?
         AND ended_measured_at_ms <= ?
         AND (
           hvac_coverage_ratio >= 0.60
           OR (
             observation_coverage_ratio >= 0.50
             AND outside_temp_mean_c IS NOT NULL
             AND cabin_temp_end_c IS NOT NULL
           )
         )
         AND (score_withheld_reason IS NULL OR score_withheld_reason = 'INSUFFICIENT_CALIBRATION')
         AND distance_km >= 1.5
       ORDER BY ended_measured_at_ms ASC`
    : `SELECT id, distance_km, duration_minutes, actual_consumption_kwh_per_100km,
              route_bearing_deg, heating_degree_minutes, cooling_degree_minutes,
              hvac_auto_ratio, fan_speed_time_weighted, warmup_cooldown_delta_c,
              observation_coverage_ratio, hvac_coverage_ratio
       FROM trips
       WHERE source_key = ?
         AND (
           hvac_coverage_ratio >= 0.60
           OR (
             observation_coverage_ratio >= 0.50
             AND outside_temp_mean_c IS NOT NULL
             AND cabin_temp_end_c IS NOT NULL
           )
         )
         AND (score_withheld_reason IS NULL OR score_withheld_reason = 'INSUFFICIENT_CALIBRATION')
         AND distance_km >= 1.5
       ORDER BY ended_measured_at_ms ASC`;

  const stmt = hasCutoff
    ? db.prepare(query).bind(sourceKey, maxEndedAtMs)
    : db.prepare(query).bind(sourceKey);
  const rows = await stmt.all<CalibrationRow>();

  return rows.results
    .filter((r) => r.id !== excludeTripId)
    .map((r) => {
      const coverage =
        Number(r.hvac_coverage_ratio) >= 0.60
          ? Number(r.hvac_coverage_ratio)
          : Number(r.observation_coverage_ratio);
      const obsMins = Math.max(1, Number(r.duration_minutes) * coverage);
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
  try {
    const snapRow = await db
      .prepare('SELECT * FROM efficiency_curve_snapshots WHERE source_key = ? LIMIT 1')
      .bind(sourceKey)
      .first<Record<string, unknown>>();
    const parsed = parseCurveSnapshotRow(snapRow);
    if (
      parsed &&
      parsed.distribution &&
      parsed.distribution.supportedMethod !== null &&
      parsed.sampleCount >= MIN_NORMAL_RESIDUALS
    ) {
      return parsed.distribution;
    }
  } catch {
    // Fall back to direct calculation if snapshot row unavailable.
  }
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
