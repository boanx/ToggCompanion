import type { HvacAggregationResult, HvacTimelineSegment } from '../types.ts';

export interface StoredObservationRow {
  vehicle_measured_at_ms: number;
  outside_temp_c: number | null;
  cabin_temp_c: number | null;
  setpoint_temp_c: number | null;
  hvac_active: number | null;
  hvac_auto: number | null;
  fan_speed: number | null;
}

/**
 * Maximum time span a single observation can represent (1.25 min) so one isolated sample
 * is NEVER extrapolated across an entire 20-minute trip, while consecutive 1-minute driving
 * polls up to 2.25 minutes apart integrate seamlessly.
 */
export const MAX_SINGLE_SAMPLE_SPAN_MS = 75_000;
export const MAX_BRIDGED_GAP_MS = 135_000;
export const MIN_HVAC_COVERAGE_RATIO = 0.60;

/**
 * Time-weighted integration of in-trip observations.
 *
 * Domain invariants:
 * - Never treats missing `hvac_active` as HVAC off.
 * - Never extrapolates a single sample across an entire trip.
 * - Integrates heating (setpoint > outside) and cooling (outside > setpoint) separately.
 * - Treats `Auto` mode separately from manual fan speed, and records time-weighted fan speed when provided.
 * - Uses cabin start temperature vs setpoint to capture initial warm-up / cooldown pull-down demand.
 */
export function aggregateTripHvacObservations(
  tripStartMs: number,
  tripEndMs: number,
  tripDurationMinutes: number,
  rawObservations: StoredObservationRow[]
): HvacAggregationResult {
  const durationMs = Math.max(60_000, Math.round(tripDurationMinutes * 60_000));
  const windowStart = tripStartMs;
  const windowEnd = Math.max(windowStart + 60_000, tripEndMs);

  const sorted = [...rawObservations]
    .filter(
      (o) =>
        o.vehicle_measured_at_ms >= windowStart - 30_000 &&
        o.vehicle_measured_at_ms <= windowEnd + 30_000
    )
    .sort((a, b) => a.vehicle_measured_at_ms - b.vehicle_measured_at_ms);

  // Deduplicate identical measurement timestamps
  const obs: StoredObservationRow[] = [];
  for (const item of sorted) {
    if (obs.length === 0 || obs[obs.length - 1].vehicle_measured_at_ms !== item.vehicle_measured_at_ms) {
      obs.push(item);
    }
  }

  if (obs.length === 0) {
    return {
      observationCount: 0,
      observedMinutes: 0,
      hvacObservedMinutes: 0,
      observationCoverageRatio: 0,
      hvacCoverageRatio: 0,
      hasSufficientHvacCoverage: false,
      outsideTempMeanC: null,
      cabinTempStartC: null,
      cabinTempEndC: null,
      setpointMeanC: null,
      heatingDegreeMinutes: null,
      coolingDegreeMinutes: null,
      heatingDemandMeanC: null,
      coolingDemandMeanC: null,
      warmupCooldownDeltaC: null,
      hvacActiveRatio: null,
      hvacAutoRatio: null,
      fanSpeedTimeWeighted: null,
      hasFanSpeedCoverage: false,
      hvacSummaryTr: 'Klima verisi yok (sürüş içi örnek alınamadı)',
      segments: [],
    };
  }

  // Assign each observation a bounded [segStart, segEnd] slice inside [windowStart, windowEnd]
  interface WeightedSlice {
    startMs: number;
    endMs: number;
    minutes: number;
    row: StoredObservationRow;
  }

  const slices: WeightedSlice[] = [];
  for (let i = 0; i < obs.length; i++) {
    const t = Math.max(windowStart, Math.min(windowEnd, obs[i].vehicle_measured_at_ms));
    const prevT = i > 0 ? Math.max(windowStart, Math.min(windowEnd, obs[i - 1].vehicle_measured_at_ms)) : null;
    const nextT =
      i < obs.length - 1 ? Math.max(windowStart, Math.min(windowEnd, obs[i + 1].vehicle_measured_at_ms)) : null;

    let leftMs: number;
    if (prevT === null) {
      leftMs = Math.max(windowStart, t - Math.min(MAX_SINGLE_SAMPLE_SPAN_MS / 2, t - windowStart));
      if (t - windowStart <= MAX_SINGLE_SAMPLE_SPAN_MS) {
        leftMs = windowStart;
      }
    } else {
      const gapPrev = t - prevT;
      leftMs = gapPrev <= MAX_BRIDGED_GAP_MS ? prevT + gapPrev / 2 : t - MAX_SINGLE_SAMPLE_SPAN_MS / 2;
    }

    let rightMs: number;
    if (nextT === null) {
      rightMs =
        windowEnd - t <= MAX_SINGLE_SAMPLE_SPAN_MS
          ? windowEnd
          : Math.min(windowEnd, t + MAX_SINGLE_SAMPLE_SPAN_MS);
    } else {
      const gapNext = nextT - t;
      rightMs = gapNext <= MAX_BRIDGED_GAP_MS ? t + gapNext / 2 : t + MAX_SINGLE_SAMPLE_SPAN_MS / 2;
    }

    leftMs = Math.max(windowStart, leftMs);
    rightMs = Math.min(windowEnd, Math.max(leftMs, rightMs));
    if (rightMs > leftMs) {
      slices.push({
        startMs: leftMs,
        endMs: rightMs,
        minutes: (rightMs - leftMs) / 60_000,
        row: obs[i],
      });
    }
  }

  const tripMins = durationMs / 60_000;
  let observedMinutes = 0;
  let outsideWeightedSum = 0;
  let outsideMinutes = 0;

  let hvacValidMinutes = 0;
  let hvacActiveMinutes = 0;
  let hvacAutoMinutes = 0;
  let setpointWeightedSum = 0;
  let setpointMinutes = 0;
  let heatingDegMin = 0;
  let coolingDegMin = 0;
  let fanWeightedSum = 0;
  let fanObservedMinutes = 0;

  const rawSegments: HvacTimelineSegment[] = [];

  for (const s of slices) {
    observedMinutes += s.minutes;
    const r = s.row;

    if (r.outside_temp_c !== null && Number.isFinite(r.outside_temp_c)) {
      outsideWeightedSum += r.outside_temp_c * s.minutes;
      outsideMinutes += s.minutes;
    }

    const hasExplicitOff = r.hvac_active === 0;
    const hasValidOn =
      r.hvac_active === 1 &&
      r.outside_temp_c !== null &&
      Number.isFinite(r.outside_temp_c) &&
      r.setpoint_temp_c !== null &&
      Number.isFinite(r.setpoint_temp_c);

    if (hasExplicitOff && r.outside_temp_c !== null && Number.isFinite(r.outside_temp_c)) {
      hvacValidMinutes += s.minutes;
      if (r.fan_speed !== null && Number.isFinite(r.fan_speed)) {
        fanObservedMinutes += s.minutes;
      }
      appendOrMergeSegment(rawSegments, windowStart, s.startMs, s.endMs, 'OFF', 0, null, r.outside_temp_c);
    } else if (hasValidOn) {
      hvacValidMinutes += s.minutes;
      hvacActiveMinutes += s.minutes;
      const outC = r.outside_temp_c as number;
      const setC = r.setpoint_temp_c as number;
      setpointWeightedSum += setC * s.minutes;
      setpointMinutes += s.minutes;

      const heatDelta = Math.max(0, setC - outC);
      const coolDelta = Math.max(0, outC - setC);
      heatingDegMin += heatDelta * s.minutes;
      coolingDegMin += coolDelta * s.minutes;

      const isAuto = r.hvac_auto === 1;
      if (isAuto) {
        hvacAutoMinutes += s.minutes;
      }
      if (r.fan_speed !== null && Number.isFinite(r.fan_speed) && r.fan_speed >= 0) {
        fanWeightedSum += r.fan_speed * s.minutes;
        fanObservedMinutes += s.minutes;
      }
      appendOrMergeSegment(
        rawSegments,
        windowStart,
        s.startMs,
        s.endMs,
        isAuto ? 'AUTO' : 'MANUAL',
        r.fan_speed,
        setC,
        outC
      );
    }
  }

  const observationCoverageRatio = Math.min(1, Number((observedMinutes / tripMins).toFixed(4)));
  const hvacCoverageRatio = Math.min(1, Number((hvacValidMinutes / tripMins).toFixed(4)));
  const hasSufficientHvacCoverage = hvacCoverageRatio >= MIN_HVAC_COVERAGE_RATIO;
  const hasFanSpeedCoverage = fanObservedMinutes / tripMins >= MIN_HVAC_COVERAGE_RATIO;

  // Cabin temperatures (first observed near trip start, last observed near trip end)
  const firstCabinRow = obs.find(
    (o) =>
      o.cabin_temp_c !== null &&
      Number.isFinite(o.cabin_temp_c) &&
      o.vehicle_measured_at_ms <= windowStart + Math.max(180_000, durationMs * 0.35)
  );
  const lastCabinRow = [...obs]
    .reverse()
    .find((o) => o.cabin_temp_c !== null && Number.isFinite(o.cabin_temp_c));

  const cabinTempStartC = firstCabinRow ? Number((firstCabinRow.cabin_temp_c as number).toFixed(1)) : null;
  const cabinTempEndC = lastCabinRow ? Number((lastCabinRow.cabin_temp_c as number).toFixed(1)) : null;
  const setpointMeanC =
    setpointMinutes > 0 ? Number((setpointWeightedSum / setpointMinutes).toFixed(2)) : null;

  // Initial cabin warm-up or cooldown thermal gap when HVAC was active
  let warmupCooldownDeltaC: number | null = null;
  if (cabinTempStartC !== null && setpointMeanC !== null && hvacActiveMinutes > 0) {
    warmupCooldownDeltaC = Number(Math.abs(cabinTempStartC - setpointMeanC).toFixed(2));
  } else if (cabinTempStartC !== null && hvacValidMinutes > 0 && hvacActiveMinutes === 0) {
    warmupCooldownDeltaC = 0;
  }

  const hvacSummaryTr = buildTurkishHvacSummary(rawSegments, hasSufficientHvacCoverage, hvacCoverageRatio);

  return {
    observationCount: obs.length,
    observedMinutes: Number(observedMinutes.toFixed(2)),
    hvacObservedMinutes: Number(hvacValidMinutes.toFixed(2)),
    observationCoverageRatio,
    hvacCoverageRatio,
    hasSufficientHvacCoverage,
    outsideTempMeanC:
      outsideMinutes > 0 ? Number((outsideWeightedSum / outsideMinutes).toFixed(1)) : null,
    cabinTempStartC,
    cabinTempEndC,
    setpointMeanC: setpointMeanC !== null ? Number(setpointMeanC.toFixed(1)) : null,
    heatingDegreeMinutes: hvacValidMinutes > 0 ? Number(heatingDegMin.toFixed(2)) : null,
    coolingDegreeMinutes: hvacValidMinutes > 0 ? Number(coolingDegMin.toFixed(2)) : null,
    heatingDemandMeanC:
      hvacValidMinutes > 0 ? Number((heatingDegMin / hvacValidMinutes).toFixed(2)) : null,
    coolingDemandMeanC:
      hvacValidMinutes > 0 ? Number((coolingDegMin / hvacValidMinutes).toFixed(2)) : null,
    warmupCooldownDeltaC,
    hvacActiveRatio:
      hvacValidMinutes > 0 ? Number((hvacActiveMinutes / hvacValidMinutes).toFixed(3)) : null,
    hvacAutoRatio:
      hvacValidMinutes > 0 ? Number((hvacAutoMinutes / hvacValidMinutes).toFixed(3)) : null,
    fanSpeedTimeWeighted:
      fanObservedMinutes > 0 ? Number((fanWeightedSum / fanObservedMinutes).toFixed(2)) : null,
    hasFanSpeedCoverage,
    hvacSummaryTr,
    segments: rawSegments,
  };
}

function appendOrMergeSegment(
  segments: HvacTimelineSegment[],
  windowStartMs: number,
  startMs: number,
  endMs: number,
  mode: 'AUTO' | 'MANUAL' | 'OFF',
  fanSpeed: number | null,
  setpointTempC: number | null,
  outsideTempC: number | null
): void {
  const startOffsetMin = Number(((startMs - windowStartMs) / 60_000).toFixed(1));
  const endOffsetMin = Number(((endMs - windowStartMs) / 60_000).toFixed(1));
  const durationMinutes = Number(((endMs - startMs) / 60_000).toFixed(2));
  const prev = segments.length > 0 ? segments[segments.length - 1] : null;

  const sameConfig =
    prev !== null &&
    prev.mode === mode &&
    (mode === 'AUTO' || prev.fanSpeed === fanSpeed) &&
    prev.setpointTempC === setpointTempC &&
    Math.abs(startOffsetMin - prev.endOffsetMin) <= 0.6;

  if (sameConfig && prev) {
    prev.endOffsetMin = endOffsetMin;
    prev.durationMinutes = Number((prev.durationMinutes + durationMinutes).toFixed(2));
    prev.labelTr = formatSegmentLabelTr(prev.mode, prev.fanSpeed, prev.setpointTempC, prev.durationMinutes);
    return;
  }

  segments.push({
    startOffsetMin,
    endOffsetMin,
    durationMinutes,
    mode,
    fanSpeed: mode === 'AUTO' ? fanSpeed : fanSpeed,
    setpointTempC,
    outsideTempC,
    labelTr: formatSegmentLabelTr(mode, fanSpeed, setpointTempC, durationMinutes),
  });
}

function formatSegmentLabelTr(
  mode: 'AUTO' | 'MANUAL' | 'OFF',
  fanSpeed: number | null,
  setpointTempC: number | null,
  durationMinutes: number
): string {
  const mins = Math.max(1, Math.round(durationMinutes));
  if (mode === 'OFF') {
    return `Kapalı (${mins} dk)`;
  }
  const tempPart = setpointTempC !== null ? `${setpointTempC.toFixed(1).replace('.', ',')}°C, ` : '';
  if (mode === 'AUTO') {
    return `Otomatik (${tempPart}${mins} dk)`;
  }
  const fanPart = fanSpeed !== null && fanSpeed > 0 ? `Fan ${fanSpeed}` : 'Manuel';
  return `${fanPart} (${tempPart}${mins} dk)`;
}

function buildTurkishHvacSummary(
  segments: HvacTimelineSegment[],
  sufficient: boolean,
  coverageRatio: number
): string {
  if (segments.length === 0) {
    return 'Klima verisi yetersiz';
  }
  const joined = segments.map((s) => s.labelTr).join(' → ');
  if (!sufficient) {
    return `${joined} [Kapsam %${Math.round(coverageRatio * 100)} - yetersiz]`;
  }
  return joined;
}
