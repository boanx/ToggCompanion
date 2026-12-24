export interface D1RunMeta {
  changes: number;
  last_row_id?: number;
}

export interface D1Result<T = Record<string, unknown>> {
  results: T[];
  success: boolean;
  meta: D1RunMeta;
}

export interface D1PreparedStatement {
  bind(...values: unknown[]): D1PreparedStatement;
  first<T = Record<string, unknown>>(colName?: string): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<D1Result<T>>;
  run(): Promise<D1Result>;
}

export interface D1Database {
  prepare(query: string): D1PreparedStatement;
  batch<T = unknown>(statements: D1PreparedStatement[]): Promise<D1Result<T>[]>;
  exec(query: string): Promise<{ count: number; duration: number }>;
}

export interface AssetsFetcher {
  fetch(request: Request): Promise<Response>;
}

export interface Env {
  DB: D1Database;
  ASSETS?: AssetsFetcher;
  TRIP_API_TOKEN?: string;
  TELEMETRY_PROVIDER?: string;
  POLL_TIMEOUT_MS?: string;
  SYNTHETIC_SCENARIO?: string;
  TOGG_VIN?: string;
  TOGG_OWNER_ID?: string;
  TOGG_REFRESH_TOKEN?: string;
  TOGG_ACCESS_TOKEN?: string;
  TOGG_USERNAME?: string;
  TOGG_PASSWORD?: string;
  TOGG_API_ENDPOINT?: string;
  ABRP_API_KEY?: string;
  ABRP_TOKEN?: string;
  ABRP_CAPACITY_KWH?: string;
}

export type DriveWatchSource = 'manual' | 'bluetooth';

export interface DriveWatchStatus {
  active: boolean;
  untilMs: number | null;
  source: DriveWatchSource | null;
  effectivePollIntervalMs: number;
}

export interface AbrpPublicStatus {
  enabled: boolean;
  hasToken: boolean;
  maskedToken: string | null;
  capacityKwh: number;
  lastSentAtMs: number | null;
  lastSentVehicleMeasuredAtMs: number | null;
  lastStatus: string | null;
  lastError: string | null;
}

export type RawVehiclePowerState =
  | 'DRIVING'
  | 'READY'
  | 'DRIVE'
  | 'MOVING'
  | 'PARKED'
  | 'SLEEP'
  | 'DEEP_SLEEP'
  | 'IGNITION_OFF'
  | 'ACCESSORY'
  | 'ON'
  | 'UNKNOWN';

export type CanonicalDrivingState = 'DRIVING' | 'PARKED' | 'UNKNOWN';

export interface CompletedTripSummary {
  /** Stable vehicle-assigned trip ID if the data source provides one; null otherwise. */
  tripId: string | null;
  /** Vehicle-reported trip completion timestamp (Unix ms) if provided; null if only poll measurement time is known. */
  endedAtMs: number | null;
  /** Optional vehicle-reported start timestamp (Unix ms). */
  startedAtMs?: number | null;
  /** Actual trip duration in minutes. */
  durationMinutes: number;
  /** Actual trip distance in kilometers. */
  distanceKm: number;
  /** Actual average consumption in kWh / 100 km. */
  averageConsumptionKwhPer100Km: number;
  /** Optional start/end coordinates when available for route direction calculation. */
  startLatitude?: number | null;
  startLongitude?: number | null;
  endLatitude?: number | null;
  endLongitude?: number | null;
}

export interface TripCountersSnapshot {
  currentTrip?: CompletedTripSummary | null;
  lastChargeTrip?: CompletedTripSummary | null;
  myTrip?: CompletedTripSummary | null;
}

export interface VehicleQuickSnapshot {
  vehicleMeasuredAtMs: number;
  drivingState: CanonicalDrivingState;
  batterySoc: number | null;
  batterySocRaw?: number | null;
  batteryCapacityKwh?: number | null;
  batteryEnergyKwh?: number | null;
  estimatedRangeKm: number | null;
  isCharging: boolean | null;
  chargePowerKw: number | null;
  lowVoltageSoc: number | null;
  isLocked: boolean | null;
  odometerKm: number | null;
  outsideTempC: number | null;
  cabinTempC: number | null;
  latitude: number | null;
  longitude: number | null;
  tripCounters?: TripCountersSnapshot | null;
}

export interface TelemetrySample {
  /** Timestamp when the vehicle produced/measured this snapshot (Unix ms). */
  vehicleMeasuredAtMs: number;
  /** Raw power / readiness enum or state string from the vehicle data source. */
  powerState: RawVehiclePowerState;
  /** Explicit readiness boolean when reported by the vehicle; null if omitted. */
  isReadyToDrive: boolean | null;
  /** Instantaneous vehicle speed in km/h; 0 at a traffic light is NOT parking. */
  speedKmh: number | null;
  odometerKm?: number | null;
  latitude?: number | null;
  longitude?: number | null;
  batterySoc?: number | null;
  batterySocRaw?: number | null;
  batteryCapacityKwh?: number | null;
  batteryEnergyKwh?: number | null;
  estimatedRangeKm?: number | null;
  isCharging?: boolean | null;
  chargePowerKw?: number | null;
  lowVoltageSoc?: number | null;
  isLocked?: boolean | null;
  outsideTempC: number | null;
  cabinTempC: number | null;
  setpointTempC: number | null;
  /** True = HVAC active, False = HVAC explicitly off, Null = missing/unknown (never treated as off). */
  hvacActive: boolean | null;
  /** True = Auto climate mode, False = manual fan/mode, Null = missing/unverified. */
  hvacAuto: boolean | null;
  /** Actual blower fan speed level (e.g., 1..7, or 0 when off); Null when source does not report fan speed. */
  fanSpeed: number | null;
  /** Latest completed trip summary retained by the source, if any. */
  lastCompletedTrip: CompletedTripSummary | null;
  /** Latest vehicle-reported plausible single currentTrip summary regardless of parked confirmation, when available. */
  reportedCurrentTrip?: CompletedTripSummary | null;
  /** Raw monotonic trip computer counters from lastTripInfo for delta-based trip calculation. */
  tripCounters?: TripCountersSnapshot | null;
}

export interface PollRequestOptions {
  nowMs: number;
  timeoutMs: number;
  signal?: AbortSignal;
}

export interface TelemetryProvider {
  readonly sourceKey: string;
  readonly providerKind: 'synthetic' | 'live';
  pollSample(options: PollRequestOptions): Promise<TelemetrySample>;
  fetchFinalTripSummary?(options: PollRequestOptions): Promise<CompletedTripSummary | null>;
}

export interface HvacTimelineSegment {
  startOffsetMin: number;
  endOffsetMin: number;
  durationMinutes: number;
  mode: 'AUTO' | 'MANUAL' | 'OFF';
  fanSpeed: number | null;
  setpointTempC: number | null;
  outsideTempC: number | null;
  labelTr: string;
}

export interface HvacAggregationResult {
  observationCount: number;
  observedMinutes: number;
  hvacObservedMinutes: number;
  observationCoverageRatio: number;
  hvacCoverageRatio: number;
  hasSufficientHvacCoverage: boolean;
  outsideTempMeanC: number | null;
  cabinTempStartC: number | null;
  cabinTempEndC: number | null;
  setpointMeanC: number | null;
  heatingDegreeMinutes: number | null;
  coolingDegreeMinutes: number | null;
  heatingDemandMeanC: number | null;
  coolingDemandMeanC: number | null;
  warmupCooldownDeltaC: number | null;
  hvacActiveRatio: number | null;
  hvacAutoRatio: number | null;
  fanSpeedTimeWeighted: number | null;
  hasFanSpeedCoverage: boolean;
  hvacSummaryTr: string;
  segments: HvacTimelineSegment[];
}

export type ScoringMethod = 'NORMAL_CDF' | 'EMPIRICAL_PERCENTILE';

export type ScoreWithheldReason =
  | 'INSUFFICIENT_HVAC_DATA'
  | 'INSUFFICIENT_CALIBRATION'
  | 'COARSE_ENERGY_RESOLUTION';

export interface StoredTripRecord {
  id: string;
  sourceKey: string;
  dedupKey: string;
  sourceTripId: string | null;
  startedMeasuredAtMs: number | null;
  endedMeasuredAtMs: number;
  recordedAtMs: number;
  durationMinutes: number;
  distanceKm: number;
  actualConsumptionKwhPer100Km: number;
  avgSpeedKmh: number | null;
  startLat: number | null;
  startLon: number | null;
  endLat: number | null;
  endLon: number | null;
  routeBearingDeg: number | null;
  routeSector: string | null;
  outsideTempMeanC: number | null;
  cabinTempStartC: number | null;
  cabinTempEndC: number | null;
  setpointMeanC: number | null;
  heatingDegreeMinutes: number | null;
  coolingDegreeMinutes: number | null;
  warmupCooldownDeltaC: number | null;
  hvacActiveRatio: number | null;
  hvacAutoRatio: number | null;
  fanSpeedTimeWeighted: number | null;
  hvacSummary: string;
  hvacSegments: HvacTimelineSegment[];
  observationCount: number;
  observationCoverageRatio: number;
  hvacCoverageRatio: number;
  expectedConsumptionKwhPer100Km: number | null;
  residualKwhPer100Km: number | null;
  efficiencyScore: number | null;
  scoringMethod: ScoringMethod | null;
  scoreWithheldReason: ScoreWithheldReason | null;
  dataStatusLabel: string;
  modelVersion: string;
  calibrationTripCount: number;
  capturedBetweenPolls: boolean;
}

export interface ResidualDistributionSummary {
  supportedMethod: ScoringMethod | null;
  normalJustified: boolean;
  sampleCount: number;
  meanResidual: number | null;
  stdDevResidual: number | null;
  skewness: number | null;
  excessKurtosis: number | null;
  jarqueBera: number | null;
  residuals: number[];
}
