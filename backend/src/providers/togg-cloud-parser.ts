import type {
  CompletedTripSummary,
  RawVehiclePowerState,
  TelemetrySample,
} from '../types.ts';

type JsonRecord = Record<string, unknown>;

const ISTANBUL_OFFSET_MS = 3 * 60 * 60_000;

const TURKISH_MONTHS: Record<string, number> = {
  ocak: 0,
  subat: 1,
  mart: 2,
  nisan: 3,
  mayis: 4,
  haziran: 5,
  temmuz: 6,
  agustos: 7,
  eylul: 8,
  ekim: 9,
  kasim: 10,
  aralik: 11,
};

export class TelemetryParseError extends Error {
  readonly code: string;

  constructor(code: string, message: string) {
    super(message);
    this.name = code;
    this.code = code;
  }
}

function asRecord(value: unknown): JsonRecord | null {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as JsonRecord)
    : null;
}

function isPlausibleTemp(value: number | null, minC: number, maxC: number): value is number {
  return value !== null && Number.isFinite(value) && value >= minC && value <= maxC;
}

function searchNumberRecursive(
  obj: JsonRecord | null,
  keys: readonly string[],
  depth = 0
): number | null {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
      const val = obj[key];
      if (typeof val === 'number' && Number.isFinite(val)) return val;
      if (typeof val === 'string' && val.trim().length > 0) {
        const parsed = Number(val.trim());
        if (Number.isFinite(parsed)) return parsed;
      }
    }
  }
  for (const childVal of Object.values(obj)) {
    const child = asRecord(childVal);
    if (child) {
      const found = searchNumberRecursive(child, keys, depth + 1);
      if (found !== null) return found;
    }
  }
  return null;
}

function searchStringRecursive(
  obj: JsonRecord | null,
  keys: readonly string[],
  depth = 0
): string | null {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
      const val = obj[key];
      if (typeof val === 'string' && val.trim().length > 0) return val.trim();
      if (typeof val === 'number' && Number.isFinite(val)) return String(val);
    }
  }
  for (const childVal of Object.values(obj)) {
    const child = asRecord(childVal);
    if (child) {
      const found = searchStringRecursive(child, keys, depth + 1);
      if (found !== null) return found;
    }
  }
  return null;
}

const TRIP_AND_STATION_EXCLUDED_KEYS = new Set([
  'lastTripInfo',
  'currentTrip',
  'myTrip',
  'lastChargeTrip',
  'chargingStation',
]);

function searchNumberWithExcludedKeys(
  obj: JsonRecord | null,
  keys: readonly string[],
  excluded: ReadonlySet<string>,
  depth = 0
): number | null {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
      const val = obj[key];
      const num = unwrapNumericValue(val);
      if (num !== null) return num;
    }
  }
  for (const [childKey, childVal] of Object.entries(obj)) {
    if (excluded.has(childKey)) continue;
    const child = asRecord(childVal);
    if (child) {
      const found = searchNumberWithExcludedKeys(child, keys, excluded, depth + 1);
      if (found !== null) return found;
    }
  }
  return null;
}

function unwrapNumericValue(val: unknown): number | null {
  if (typeof val === 'number' && Number.isFinite(val)) return val;
  if (typeof val === 'string' && val.trim().length > 0) {
    const parsed = Number(val.trim());
    if (Number.isFinite(parsed)) return parsed;
  }
  return null;
}

function searchKeyedNumberUnwrappingValue(
  obj: JsonRecord | null,
  keys: readonly string[],
  depth = 0
): number | null {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
      const val = obj[key];
      const direct = unwrapNumericValue(val);
      if (direct !== null) return direct;
      const nested = asRecord(val);
      if (nested) {
        const inner = unwrapNumericValue(nested.value ?? nested[key] ?? nested[`${key}Value`]);
        if (inner !== null) return inner;
      }
    }
  }
  for (const childVal of Object.values(obj)) {
    const child = asRecord(childVal);
    if (child) {
      const found = searchKeyedNumberUnwrappingValue(child, keys, depth + 1);
      if (found !== null) return found;
    }
  }
  return null;
}

function searchBooleanWithExcludedKeys(
  obj: JsonRecord | null,
  keys: readonly string[],
  excluded: ReadonlySet<string>,
  depth = 0
): boolean | null {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
      const val = obj[key];
      if (typeof val === 'boolean') return val;
      if (typeof val === 'number' && Number.isFinite(val)) return val !== 0;
      if (typeof val === 'string') {
        const norm = val.trim().toLowerCase();
        if (norm === 'true' || norm === '1' || norm === 'on' || norm === 'active') return true;
        if (norm === 'false' || norm === '0' || norm === 'off' || norm === 'inactive') return false;
      }
    }
  }
  for (const [childKey, childVal] of Object.entries(obj)) {
    if (excluded.has(childKey)) continue;
    const child = asRecord(childVal);
    if (child) {
      const found = searchBooleanWithExcludedKeys(child, keys, excluded, depth + 1);
      if (found !== null) return found;
    }
  }
  return null;
}

function searchBooleanRecursive(
  obj: JsonRecord | null,
  keys: readonly string[],
  depth = 0
): boolean | null {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (Object.prototype.hasOwnProperty.call(obj, key)) {
      const val = obj[key];
      if (typeof val === 'boolean') return val;
      if (typeof val === 'number' && Number.isFinite(val)) return val !== 0;
      if (typeof val === 'string') {
        const norm = val.trim().toLowerCase();
        if (norm === 'true' || norm === '1' || norm === 'on' || norm === 'active') return true;
        if (norm === 'false' || norm === '0' || norm === 'off' || norm === 'inactive') return false;
      }
    }
  }
  for (const childVal of Object.values(obj)) {
    const child = asRecord(childVal);
    if (child) {
      const found = searchBooleanRecursive(child, keys, depth + 1);
      if (found !== null) return found;
    }
  }
  return null;
}

function searchTimestampValueRecursive(
  obj: JsonRecord | null,
  keys: readonly string[],
  depth = 0
): unknown {
  if (!obj || depth > 5) return null;
  for (const key of keys) {
    if (
      Object.prototype.hasOwnProperty.call(obj, key) &&
      obj[key] !== null &&
      obj[key] !== undefined
    ) {
      return obj[key];
    }
  }
  for (const childVal of Object.values(obj)) {
    const child = asRecord(childVal);
    if (child) {
      const found = searchTimestampValueRecursive(child, keys, depth + 1);
      if (found !== null && found !== undefined) return found;
    }
  }
  return null;
}

function normalizeEpochMs(value: number): number {
  if (!Number.isFinite(value) || value <= 0) return -1;
  return value < 100_000_000_000 ? Math.round(value * 1000) : Math.round(value);
}

function normalizeTurkishAscii(raw: string): string {
  return raw
    .replace(/İ/g, 'i')
    .replace(/I/g, 'i')
    .toLowerCase()
    .replace(/ı/g, 'i')
    .replace(/ş/g, 's')
    .replace(/ğ/g, 'g')
    .replace(/ü/g, 'u')
    .replace(/ö/g, 'o')
    .replace(/ç/g, 'c');
}

function istanbulWallClockToUtcMs(
  year: number,
  monthZeroBased: number,
  day: number,
  hour = 0,
  minute = 0,
  second = 0,
  ms = 0
): number {
  const utcWall = Date.UTC(year, monthZeroBased, day, hour, minute, second, ms);
  if (!Number.isFinite(utcWall)) return -1;
  return utcWall - ISTANBUL_OFFSET_MS;
}

/**
 * Parses epoch seconds/ms, ISO-8601, Istanbul local timestamps, dd.MM.yyyy HH:mm,
 * and Turkish month strings (e.g. "30 Eylül 2026 - 15:50").
 */
export function parseToggTimestampMs(val: unknown): number | null {
  if (val === null || val === undefined) return null;
  if (typeof val === 'number') {
    const norm = normalizeEpochMs(val);
    return norm > 0 ? norm : null;
  }
  if (typeof val !== 'string') return null;

  const s = val.trim();
  if (s.length === 0) return null;

  // Numeric string epoch
  if (/^\d{9,16}$/.test(s)) {
    const norm = normalizeEpochMs(Number(s));
    return norm > 0 ? norm : null;
  }

  // ISO-8601 with explicit Z or timezone offset (+HH:MM / -HH:MM)
  if (/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:?\d{2})$/i.test(s)) {
    const normalizedIso = s.replace(' ', 'T').replace(/(\.\d{3})\d+/, '$1');
    const parsed = Date.parse(normalizedIso);
    if (Number.isFinite(parsed) && parsed > 0) return parsed;
  }

  // Local ISO without timezone -> Europe/Istanbul (UTC+03:00)
  const localIso = s.match(
    /^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?$/
  );
  if (localIso) {
    const year = Number(localIso[1]);
    const month = Number(localIso[2]) - 1;
    const day = Number(localIso[3]);
    const hour = Number(localIso[4]);
    const min = Number(localIso[5]);
    const sec = localIso[6] ? Number(localIso[6]) : 0;
    const ms = localIso[7] ? Number(localIso[7].slice(0, 3).padEnd(3, '0')) : 0;
    const utc = istanbulWallClockToUtcMs(year, month, day, hour, min, sec, ms);
    return utc > 0 ? utc : null;
  }

  // dd.MM.yyyy [- ] HH:mm[:ss]
  const dotDate = s.match(
    /^(\d{1,2})\.(\d{1,2})\.(\d{4})(?:\s*(?:-\s*)?(\d{1,2}):(\d{2})(?::(\d{2}))?)?$/
  );
  if (dotDate) {
    const day = Number(dotDate[1]);
    const month = Number(dotDate[2]) - 1;
    const year = Number(dotDate[3]);
    const hour = dotDate[4] ? Number(dotDate[4]) : 0;
    const min = dotDate[5] ? Number(dotDate[5]) : 0;
    const sec = dotDate[6] ? Number(dotDate[6]) : 0;
    const utc = istanbulWallClockToUtcMs(year, month, day, hour, min, sec, 0);
    return utc > 0 ? utc : null;
  }

  // Turkish month string: "30 Eylül 2026 - 15:50" or "30 Eylül 2026 15:50" or "30 Eylül 2026"
  const trNorm = normalizeTurkishAscii(s);
  const trDate = trNorm.match(
    /^(\d{1,2})\s+([a-z]+)\s+(\d{4})(?:\s*(?:-\s*)?(\d{1,2}):(\d{2})(?::(\d{2}))?)?$/
  );
  if (trDate) {
    const monthIdx = TURKISH_MONTHS[trDate[2]];
    if (monthIdx !== undefined) {
      const day = Number(trDate[1]);
      const year = Number(trDate[3]);
      const hour = trDate[4] ? Number(trDate[4]) : 0;
      const min = trDate[5] ? Number(trDate[5]) : 0;
      const sec = trDate[6] ? Number(trDate[6]) : 0;
      const utc = istanbulWallClockToUtcMs(year, monthIdx, day, hour, min, sec, 0);
      return utc > 0 ? utc : null;
    }
  }

  return null;
}

function findPublishTimestampMs(
  root: JsonRecord,
  data: JsonRecord,
  telem: JsonRecord,
  sources: Array<JsonRecord | null>
): number | null {
  // Exact priority order from TelemetryParser.findPublishTimestamp; updatedOn is deliberately excluded.
  const rootCandidates = [
    data.timestamp,
    root.timestamp,
    data.dateFormat,
    data.producedOn,
  ];
  for (const candidate of rootCandidates) {
    const parsed = parseToggTimestampMs(candidate);
    if (parsed !== null && parsed > 0) return parsed;
  }

  const vehicleKeys = [
    'producedOn',
    'lastEventTimeMs',
    'eventTime',
    'recordTime',
    'deviceSyncTime',
    'smartDeviceSync',
    'lastConnection',
    'lastSyncTime',
    'lastSynchronized',
  ] as const;

  let maxComponentTs: number | null = null;
  for (const src of sources) {
    const raw = searchTimestampValueRecursive(src, vehicleKeys);
    const parsed = parseToggTimestampMs(raw);
    if (parsed !== null && parsed > 0 && (maxComponentTs === null || parsed > maxComponentTs)) {
      maxComponentTs = parsed;
    }
  }
  if (maxComponentTs !== null) return maxComponentTs;

  const fallbackRaw = searchTimestampValueRecursive(telem, vehicleKeys);
  const fallbackParsed = parseToggTimestampMs(fallbackRaw);
  return fallbackParsed !== null && fallbackParsed > 0 ? fallbackParsed : null;
}

function hasNegativeState(raw: string | null): boolean {
  if (!raw) return false;
  const upper = raw.trim().toUpperCase();
  return (
    upper.includes('NOT_READY') ||
    upper.includes('NOTREADY') ||
    upper.includes('INACTIVE') ||
    upper.includes('IGNITION_OFF') ||
    upper.includes('DEEP_SLEEP') ||
    upper.includes('SLEEP') ||
    upper.includes('PARKED') ||
    upper === 'OFF'
  );
}

function matchesAnyStateToken(raw: string | null, targets: readonly string[]): boolean {
  if (!raw) return false;
  const upper = raw.trim().toUpperCase();
  if (hasNegativeState(upper)) return false;
  const tokens = upper.split(/[^A-Z0-9]+/).filter(Boolean);
  return targets.some((t) => upper === t || tokens.includes(t));
}

function matchesAnyExactOrToken(raw: string | null, targets: readonly string[]): boolean {
  if (!raw) return false;
  const upper = raw.trim().toUpperCase();
  const tokens = upper.split(/[^A-Z0-9]+/).filter(Boolean);
  return targets.some((t) => upper === t || tokens.includes(t) || upper.includes(t));
}

function parseDrivingReadiness(
  telem: JsonRecord,
  vehStatusObj: JsonRecord | null
): {
  powerState: RawVehiclePowerState;
  isReadyToDrive: boolean | null;
  speedKmh: number | null;
} {
  const rawSpeed = searchNumberRecursive(telem, ['speed', 'vehicleSpeed', 'currentSpeed', 'carSpeed']);
  const speedKmh = rawSpeed !== null && rawSpeed >= 0 && rawSpeed <= 350 ? rawSpeed : null;

  const readyFlag = searchBooleanRecursive(telem, [
    'isReadyToDrive',
    'readyToDrive',
    'ready',
    'driveReady',
  ]);
  const readyStatus = searchStringRecursive(vehStatusObj, [
    'vStat',
    'vehicleStatusValueEnum',
    'vehicleStat',
  ]);
  const powerStatus = searchStringRecursive(telem, [
    'powerMode',
    'ignitionState',
    'powerStatus',
    'powerState',
    'vehiclePowerStatus',
  ]);
  const combinedStatus = [powerStatus, readyStatus].filter(Boolean).join(' ');

  if (readyFlag === false) {
    if (matchesAnyExactOrToken(combinedStatus, ['ACCESSORY'])) {
      return { powerState: 'ACCESSORY', isReadyToDrive: false, speedKmh };
    }
    if (matchesAnyExactOrToken(combinedStatus, ['IGNITION_OFF'])) {
      return { powerState: 'IGNITION_OFF', isReadyToDrive: false, speedKmh };
    }
    if (matchesAnyExactOrToken(combinedStatus, ['DEEP_SLEEP'])) {
      return { powerState: 'DEEP_SLEEP', isReadyToDrive: false, speedKmh };
    }
    if (matchesAnyExactOrToken(combinedStatus, ['SLEEP'])) {
      return { powerState: 'SLEEP', isReadyToDrive: false, speedKmh };
    }
    return { powerState: 'PARKED', isReadyToDrive: false, speedKmh };
  }

  if (readyFlag === true) {
    return { powerState: 'READY', isReadyToDrive: true, speedKmh };
  }

  if (
    matchesAnyStateToken(readyStatus, ['READY', 'DRIVE', 'DRIVING', 'RUNNING', 'MOVING']) ||
    matchesAnyStateToken(powerStatus, ['READY', 'DRIVE', 'DRIVING'])
  ) {
    return { powerState: 'DRIVING', isReadyToDrive: true, speedKmh };
  }

  if (speedKmh !== null && speedKmh > 0) {
    return { powerState: 'MOVING', isReadyToDrive: true, speedKmh };
  }

  if (
    matchesAnyExactOrToken(combinedStatus, [
      'NOT_READY',
      'NOTREADY',
      'INACTIVE',
      'IGNITION_OFF',
      'DEEP_SLEEP',
      'SLEEP',
      'PARKED',
      'OFF',
      'LOCKED',
    ])
  ) {
    if (matchesAnyExactOrToken(combinedStatus, ['IGNITION_OFF'])) {
      return { powerState: 'IGNITION_OFF', isReadyToDrive: false, speedKmh };
    }
    if (matchesAnyExactOrToken(combinedStatus, ['DEEP_SLEEP'])) {
      return { powerState: 'DEEP_SLEEP', isReadyToDrive: false, speedKmh };
    }
    if (matchesAnyExactOrToken(combinedStatus, ['SLEEP'])) {
      return { powerState: 'SLEEP', isReadyToDrive: false, speedKmh };
    }
    return { powerState: 'PARKED', isReadyToDrive: false, speedKmh };
  }

  if (matchesAnyExactOrToken(combinedStatus, ['ACCESSORY', 'ON'])) {
    return { powerState: 'ACCESSORY', isReadyToDrive: false, speedKmh };
  }

  // Ambiguous state (e.g. missing status string with 0 km/h speed): let polling engine preserve DRIVING
  return { powerState: 'UNKNOWN', isReadyToDrive: null, speedKmh };
}

function parseCurrentTripSummary(
  curTripObj: JsonRecord | null,
  odometerKm: number | null,
  latitude: number | null,
  longitude: number | null
): CompletedTripSummary | null {
  if (!curTripObj) return null;

  // Distance: explicit km field first; otherwise key-safe Togg meters (> 50 => / 1000)
  const explicitDistKm = searchKeyedNumberUnwrappingValue(curTripObj, ['distanceKm']);
  let distanceKm: number | null = null;
  if (explicitDistKm !== null && explicitDistKm > 0) {
    distanceKm = explicitDistKm;
  } else {
    const rawDist = searchKeyedNumberUnwrappingValue(curTripObj, [
      'distance',
      'distanceValue',
      'lastTripDistanceKm',
      'tripDistance',
    ]);
    if (rawDist !== null && rawDist > 0) {
      distanceKm = rawDist > 50 ? rawDist / 1000 : rawDist;
    }
  }

  // Duration: preserve hours*60 + minutes (+ optional seconds/60) and never divide by 10
  const durObj = asRecord(curTripObj.duration);
  const durationSource = durObj ?? curTripObj;
  const explicitTotal =
    durObj === null
      ? searchKeyedNumberUnwrappingValue(curTripObj, ['durationMinutes', 'duration'])
      : null;
  const hours = searchKeyedNumberUnwrappingValue(durationSource, ['hours']);
  const minutes = searchKeyedNumberUnwrappingValue(durationSource, ['minutes']);
  const seconds = searchKeyedNumberUnwrappingValue(durationSource, ['seconds']);

  let durationMinutes: number | null = null;
  if (explicitTotal !== null && explicitTotal > 0) {
    durationMinutes = explicitTotal;
  } else if (hours !== null || minutes !== null || seconds !== null) {
    const total =
      (hours !== null && hours >= 0 ? hours * 60 : 0) +
      (minutes !== null && minutes >= 0 ? minutes : 0) +
      (seconds !== null && seconds >= 0 ? seconds / 60 : 0);
    if (total > 0) durationMinutes = total;
  }

  // Avg consumption: tenths of kWh/100km when integer > 50 or any value > 85 (e.g. 168 -> 16.8)
  const rawCons = searchKeyedNumberUnwrappingValue(curTripObj, [
    'avgConsumptions',
    'avgConsumption',
    'consumption',
  ]);
  let averageConsumptionKwhPer100Km: number | null = null;
  if (rawCons !== null && rawCons > 0) {
    averageConsumptionKwhPer100Km =
      rawCons > 50 && (Number.isInteger(rawCons) || rawCons > 85) ? rawCons / 10 : rawCons;
  }

  if (
    distanceKm === null ||
    distanceKm <= 0 ||
    durationMinutes === null ||
    durationMinutes <= 0 ||
    averageConsumptionKwhPer100Km === null ||
    averageConsumptionKwhPer100Km <= 0
  ) {
    return null;
  }

  const explicitTripId = searchStringRecursive(curTripObj, ['tripId', 'id', 'journeyId']);
  const explicitEndedRaw = searchTimestampValueRecursive(curTripObj, [
    'endedAt',
    'endTime',
    'completedAt',
    'producedOn',
    'timestamp',
  ]);
  const endedAtMs = parseToggTimestampMs(explicitEndedRaw);

  let tripId = explicitTripId;
  if (!tripId && endedAtMs === null) {
    const distFixed = distanceKm.toFixed(2);
    const durRounded = Math.round(durationMinutes);
    const consFixed = averageConsumptionKwhPer100Km.toFixed(1);
    if (odometerKm !== null && odometerKm > 0) {
      // 0.2 km odometer bucket prevents parked timestamp refreshes from creating duplicates
      // while still distinguishing distinct consecutive drives >= 0.2 km.
      const odoBucket = Math.round(odometerKm * 5);
      tripId = `odo-${odoBucket}-${distFixed}-${durRounded}-${consFixed}`;
    } else {
      tripId = `sig-${distFixed}-${durRounded}-${consFixed}`;
    }
  }

  return {
    tripId: tripId ?? null,
    endedAtMs,
    durationMinutes: Number(durationMinutes.toFixed(2)),
    distanceKm: Number(distanceKm.toFixed(2)),
    averageConsumptionKwhPer100Km: Number(averageConsumptionKwhPer100Km.toFixed(2)),
    endLatitude: latitude,
    endLongitude: longitude,
  };
}

/**
 * Guards single-trip ingestion against cumulative / never-reset trip computer counters
 * (e.g. a real Togg T10F reporting currentTrip = 6,697.97 km / 197 h at 6,699.466 km odometer).
 */
export function isPlausibleSingleTripSummary(
  summary: CompletedTripSummary | null,
  odometerKm: number | null
): boolean {
  if (!summary) return false;
  if (
    !Number.isFinite(summary.distanceKm) ||
    summary.distanceKm < 0.2 ||
    summary.distanceKm > 800
  ) {
    return false;
  }
  if (
    !Number.isFinite(summary.durationMinutes) ||
    summary.durationMinutes < 0.5 ||
    summary.durationMinutes > 960
  ) {
    return false;
  }
  const impliedAvgSpeedKmh = summary.distanceKm / (summary.durationMinutes / 60);
  if (!Number.isFinite(impliedAvgSpeedKmh) || impliedAvgSpeedKmh < 2.0 || impliedAvgSpeedKmh > 220.0) {
    return false;
  }
  if (odometerKm !== null && Number.isFinite(odometerKm) && odometerKm > 250 && summary.distanceKm > odometerKm * 0.65) {
    return false;
  }
  return true;
}

/**
 * Parses a Togg TVA `/info/api/v2/VehicleInfo` (or `FriendVehicleInfo`) JSON payload
 * into a strictly non-fabricated `TelemetrySample`.
 */
export function parseToggVehicleInfoSample(jsonText: string): TelemetrySample {
  let parsedRoot: unknown;
  try {
    parsedRoot = JSON.parse(jsonText);
  } catch {
    throw new TelemetryParseError('INVALID_JSON', 'Togg telemetri yanıtı geçerli JSON değil.');
  }

  const root = asRecord(parsedRoot);
  if (!root) {
    throw new TelemetryParseError('INVALID_JSON', 'Togg telemetri yanıtı beklenmeyen kök tipinde.');
  }

  const data = asRecord(root.data) ?? root;
  const telem = asRecord(data.telemetry) ?? data;

  const batteryObj = asRecord(telem.battery);
  const battPowerObj = asRecord(telem.batteryPowerStatus);
  const rangeObj = asRecord(telem.vehicleRange);
  const tpmsSensorsObj = asRecord(telem.tirePressureSensors);
  const vehStatusObj = asRecord(telem.vehicleStatus);
  const odoObj = asRecord(telem.odometerStatus);
  const obcObj = asRecord(telem.obcState);
  const driveModeObj = asRecord(telem.driveMode);
  const locObj = asRecord(telem.location);
  const hvacObj = asRecord(telem.hvac);
  const tripObj = asRecord(data.lastTripInfo) ?? asRecord(telem.lastTripInfo);

  const vehicleMeasuredAtMs = findPublishTimestampMs(root, data, telem, [
    tpmsSensorsObj,
    tripObj,
    obcObj,
    driveModeObj,
    batteryObj,
    vehStatusObj,
    locObj,
    odoObj,
    battPowerObj,
    rangeObj,
  ]);
  if (vehicleMeasuredAtMs === null || vehicleMeasuredAtMs <= 0) {
    throw new TelemetryParseError(
      'MISSING_VEHICLE_TIMESTAMP',
      'Togg telemetri yanıtında geçerli araç ölçüm zamanı bulunamadı.'
    );
  }

  let { powerState, isReadyToDrive, speedKmh } = parseDrivingReadiness(telem, vehStatusObj);

  // Odometer (keep 0.001 km resolution from meter odometerValue for reliable trip deduplication)
  let odometerKm: number | null = null;
  const odoMeters = searchNumberRecursive(odoObj, ['odometerValue', 'odometer', 'totalDistance']);
  if (odoMeters !== null && odoMeters >= 0) {
    odometerKm = Number((odoMeters / 1000).toFixed(3));
  } else {
    const explicitKm = searchNumberRecursive(telem, ['odometerKm']);
    if (explicitKm !== null && explicitKm >= 0) {
      odometerKm = Number(explicitKm.toFixed(3));
    } else {
      const flatOdo = searchNumberRecursive(telem, ['odometer', 'odometerValue']);
      if (flatOdo !== null && flatOdo > 0) {
        odometerKm = Number((flatOdo >= 50_000 ? flatOdo / 1000 : flatOdo).toFixed(3));
      }
    }
  }

  // Coordinates (both must be valid and non-(0,0))
  const locContent = asRecord(locObj?.content) ?? locObj;
  let lat = searchNumberRecursive(asRecord(locContent?.latitude), ['latitudeValue', 'latitude', 'lat']);
  if (lat === null) lat = searchNumberRecursive(locObj, ['latitudeValue', 'latitude', 'lat']);
  let lon = searchNumberRecursive(asRecord(locContent?.longitude), ['longitudeValue', 'longitude', 'lon', 'lng']);
  if (lon === null) lon = searchNumberRecursive(locObj, ['longitudeValue', 'longitude', 'lon', 'lng']);

  const coordsValid =
    lat !== null &&
    lon !== null &&
    Math.abs(lat) <= 90 &&
    Math.abs(lon) <= 180 &&
    (lat !== 0 || lon !== 0);
  const latitude = coordsValid ? lat : null;
  const longitude = coordsValid ? lon : null;

  // Temperatures & HVAC (NEVER fabricate missing values or coerce missing HVAC to off!)
  const hvacTarget = hvacObj ?? telem;
  let rawOutside = searchNumberRecursive(odoObj, [
    'outsideTempValue',
    'outdoorTemperature',
    'ambientTemperature',
    'outsideTemperature',
  ]);
  if (!isPlausibleTemp(rawOutside, -55, 95)) {
    rawOutside = searchNumberRecursive(hvacTarget, [
      'outdoorTemperature',
      'ambientTemperature',
      'outsideTempValue',
      'outsideTemperature',
      'outsideTemp',
    ]);
  }
  const outsideTempC = isPlausibleTemp(rawOutside, -55, 95) ? rawOutside : null;

  let rawCabin = searchNumberRecursive(odoObj, [
    'insideTempValue',
    'cabinTemperature',
    'insideTemperature',
    'cabinTemp',
  ]);
  if (!isPlausibleTemp(rawCabin, -55, 95) && hvacObj) {
    rawCabin = searchNumberRecursive(hvacObj, [
      'cabinTemperature',
      'insideTemperature',
      'cabinTemp',
      'insideTempValue',
      'temperature',
    ]);
  }
  if (!isPlausibleTemp(rawCabin, -55, 95)) {
    rawCabin = searchNumberRecursive(telem, [
      'cabinTemperature',
      'insideTemperature',
      'cabinTemp',
      'insideTempValue',
    ]);
  }
  const cabinTempC = isPlausibleTemp(rawCabin, -55, 95) ? rawCabin : null;

  const rawSetpoint = searchNumberRecursive(hvacTarget, [
    'targetHvacTemperature',
    'targetTemperature',
    'setTemp',
    'setpointTemp',
  ]);
  const setpointTempC = isPlausibleTemp(rawSetpoint, 15, 32) ? rawSetpoint : null;

  const hvacActive = searchBooleanRecursive(hvacTarget, [
    'isClimateActive',
    'hvacActive',
    'climateStatus',
  ]);
  const hvacAuto = searchBooleanRecursive(hvacTarget, [
    'isAutoMode',
    'hvacAuto',
    'autoMode',
    'climateAuto',
  ]);
  const rawFan = searchNumberRecursive(hvacTarget, [
    'fanSpeed',
    'fanLevel',
    'blowerSpeed',
    'blowerLevel',
  ]);
  const fanSpeed =
    rawFan !== null && rawFan >= 0 && rawFan <= 10 ? Math.round(rawFan) : null;

  // Completed trip summary: strictly from lastTripInfo.currentTrip (NEVER myTrip / lastChargeTrip).
  // `lastCompletedTrip` stays gated on confirmed parked for strict parser callers;
  // `reportedCurrentTrip` lets the stateful polling engine track progress and ingest when parked.
  // Both reject cumulative / never-reset counters via `isPlausibleSingleTripSummary`.
  const tripContentObj = asRecord(tripObj?.content);
  const curTripObj = asRecord(tripObj?.currentTrip) ?? asRecord(tripContentObj?.currentTrip);
  const chargeTripObj = asRecord(tripObj?.lastChargeTrip) ?? asRecord(tripContentObj?.lastChargeTrip);
  const myTripObj = asRecord(tripObj?.myTrip) ?? asRecord(tripContentObj?.myTrip);

  const rawCurrentTrip = parseCurrentTripSummary(curTripObj, odometerKm, latitude, longitude);
  const rawLastChargeTrip = parseCurrentTripSummary(chargeTripObj, odometerKm, latitude, longitude);
  const rawMyTrip = parseCurrentTripSummary(myTripObj, odometerKm, latitude, longitude);
  const parsedCurrentTrip = isPlausibleSingleTripSummary(rawCurrentTrip, odometerKm)
    ? rawCurrentTrip
    : null;

  // Read-only vehicle health & charging summary fields (strictly non-fabricated; null when absent)
  const rawSoc =
    searchNumberRecursive(batteryObj, [
      'batteryStateOfChargeValue',
      'batteryStateOfCharge',
      'soc',
      'batterySoc',
      'value',
    ]) ?? searchNumberRecursive(telem, ['batteryStateOfChargeValue', 'batterySoc', 'soc']);
  const batterySoc = rawSoc !== null && rawSoc >= 0 && rawSoc <= 100 ? Math.round(rawSoc) : null;
  const batterySocRaw =
    rawSoc !== null && rawSoc >= 0 && rawSoc <= 100 ? Number(rawSoc.toFixed(2)) : null;

  const rawCapKwh = searchNumberRecursive(batteryObj, [
    'batteryTotalEnergyValue',
    'batteryTotalEnergy',
    'totalCapacity',
    'capacity',
    'nominalCapacity',
  ]);
  const batteryCapacityKwh =
    rawCapKwh !== null && rawCapKwh >= 30 && rawCapKwh <= 150
      ? Number(rawCapKwh.toFixed(2))
      : null;

  const rawEnergyKwh = searchNumberRecursive(batteryObj, [
    'batteryRemainingEnergyValue',
    'batteryRemainingEnergy',
    'remainingEnergyValue',
    'remainingEnergy',
    'availableEnergy',
    'batteryEnergyValue',
  ]);
  const batteryEnergyKwh =
    rawEnergyKwh !== null && rawEnergyKwh >= 0 && rawEnergyKwh <= 150
      ? Number(rawEnergyKwh.toFixed(2))
      : null;

  const rawRange =
    searchNumberRecursive(rangeObj, ['range', 'estimatedRange', 'estRange', 'vehicleRange', 'value']) ??
    searchNumberRecursive(telem, ['estimatedRange', 'range']);
  const estimatedRangeKm = rawRange !== null && rawRange >= 0 && rawRange <= 1200 ? Math.round(rawRange) : null;

  const rawLvSoc =
    searchNumberRecursive(battPowerObj, ['lowVoltageStateOfChargeValue', 'lowVoltageSoc', 'auxBatterySoc']) ??
    searchNumberRecursive(vehStatusObj, ['lowVoltageStateOfChargeValue', 'lowVoltageSoc']) ??
    searchNumberRecursive(telem, ['lowVoltageSoc', 'lowVoltageStateOfChargeValue']);
  const lowVoltageSoc = rawLvSoc !== null && rawLvSoc >= 0 && rawLvSoc <= 100 ? Math.round(rawLvSoc) : null;

  const rawChargeMode =
    searchStringRecursive(obcObj, ['chargeModeEnumValue', 'chargeMode', 'chargingMode']) ??
    searchStringRecursive(telem, ['chargeMode', 'chargingMode']);
  const directCharging = searchBooleanWithExcludedKeys(
    telem,
    ['isCharging', 'charging', 'chargingActive'],
    TRIP_AND_STATION_EXCLUDED_KEYS
  );
  let isCharging: boolean | null = directCharging;
  if (isCharging === null && rawChargeMode) {
    const cmUpper = rawChargeMode.trim().toUpperCase();
    if (
      cmUpper.includes('NOT') ||
      cmUpper.includes('NO_CHARG') ||
      cmUpper.includes('DISCONNECT') ||
      cmUpper.includes('IDLE') ||
      cmUpper.includes('NONE') ||
      cmUpper.includes('STANDBY') ||
      cmUpper.includes('STOPPED') ||
      cmUpper.includes('COMPLETE') ||
      cmUpper.includes('INACTIVE')
    ) {
      isCharging = false;
    } else if (cmUpper.includes('CHARG')) {
      isCharging = true;
    }
  }
  const rawPowerKw = isCharging
    ? searchNumberWithExcludedKeys(
        telem,
        ['chargePowerKw', 'chargingPower', 'chargePower', 'chargerPower', 'powerKw'],
        TRIP_AND_STATION_EXCLUDED_KEYS
      )
    : null;
  const chargePowerKw = rawPowerKw !== null && rawPowerKw > 0 && rawPowerKw <= 350 ? Number(rawPowerKw.toFixed(1)) : null;

  // Charging implies stationary / parked when REST VehicleInfo omits explicit readiness & speed.
  if (
    isCharging === true &&
    powerState === 'UNKNOWN' &&
    isReadyToDrive === null &&
    (speedKmh === null || speedKmh === 0)
  ) {
    powerState = 'PARKED';
    isReadyToDrive = false;
  }

  const lastCompletedTrip =
    isReadyToDrive === false && (speedKmh === null || speedKmh === 0) ? parsedCurrentTrip : null;

  const secObj = asRecord(telem.security);
  const vStatRaw =
    searchStringRecursive(vehStatusObj, [
      'vehicleStatusValueEnum',
      'vehicleStat',
      'status',
      'centralLockStatus',
      'doorLockStatus',
      'lockStatus',
    ]) ?? searchStringRecursive(secObj, ['centralLockStatus', 'doorLockStatus', 'lockStatus']);
  let isLocked: boolean | null =
    searchBooleanRecursive(vehStatusObj, ['isLocked', 'locked']) ??
    searchBooleanRecursive(secObj, ['isLocked', 'locked']);
  if (isLocked === null && vStatRaw !== null) {
    const vUpper = vStatRaw.trim().toUpperCase();
    if (!vUpper.includes('SNA') && !vUpper.includes('INIT')) {
      if (vUpper.includes('UNLOCK') || vUpper.includes('OPEN')) {
        isLocked = false;
      } else if (vUpper.includes('LOCK') || vUpper.includes('CLOSED')) {
        isLocked = true;
      }
    }
  }

  return {
    vehicleMeasuredAtMs,
    powerState,
    isReadyToDrive,
    speedKmh,
    odometerKm,
    latitude,
    longitude,
    batterySoc,
    batterySocRaw,
    batteryCapacityKwh,
    batteryEnergyKwh,
    estimatedRangeKm,
    isCharging,
    chargePowerKw,
    lowVoltageSoc,
    isLocked,
    outsideTempC,
    cabinTempC,
    setpointTempC,
    hvacActive,
    hvacAuto,
    fanSpeed,
    lastCompletedTrip,
    reportedCurrentTrip: parsedCurrentTrip,
    tripCounters:
      rawCurrentTrip || rawLastChargeTrip || rawMyTrip
        ? {
            currentTrip: rawCurrentTrip,
            lastChargeTrip: rawLastChargeTrip,
            myTrip: rawMyTrip,
          }
        : null,
  };
}
