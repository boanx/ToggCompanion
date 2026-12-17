import type {
  CompletedTripSummary,
  D1Database,
  PollRequestOptions,
  TelemetryProvider,
  TelemetrySample,
} from '../types.ts';

export interface ScriptedPollStep {
  delayMs?: number;
  throwError?: string;
  sample?: TelemetrySample;
}

/**
 * In-memory scripted TelemetryProvider for deterministic unit/integration tests
 * covering parked/driving transitions, traffic-light stops, delayed/duplicate samples,
 * timeouts, short between-poll trips, and Auto -> fan level 2 transitions.
 */
export class ScriptedSyntheticTelemetryProvider implements TelemetryProvider {
  readonly sourceKey: string;
  readonly providerKind = 'synthetic' as const;
  private readonly steps: ScriptedPollStep[];
  private cursor = 0;
  public callCount = 0;
  public callTimestampsMs: number[] = [];

  constructor(steps: ScriptedPollStep[], sourceKey = 'synthetic-test-vehicle') {
    this.steps = steps;
    this.sourceKey = sourceKey;
  }

  async pollSample(options: PollRequestOptions): Promise<TelemetrySample> {
    this.callCount += 1;
    this.callTimestampsMs.push(options.nowMs);
    if (this.steps.length === 0) {
      throw new Error('No synthetic steps configured');
    }
    const idx = Math.min(this.cursor, this.steps.length - 1);
    if (this.cursor < this.steps.length - 1) {
      this.cursor += 1;
    }
    const step = this.steps[idx];

    if (step.delayMs && step.delayMs > 0) {
      await new Promise<void>((resolve, reject) => {
        const timer = setTimeout(resolve, step.delayMs);
        if (options.signal) {
          if (options.signal.aborted) {
            clearTimeout(timer);
            reject(new Error('Poll request timed out'));
            return;
          }
          options.signal.addEventListener(
            'abort',
            () => {
              clearTimeout(timer);
              reject(new Error('Poll request timed out'));
            },
            { once: true }
          );
        }
      });
    }

    if (step.throwError) {
      throw new Error(step.throwError);
    }
    if (!step.sample) {
      throw new Error('Synthetic step missing sample');
    }
    return structuredClone(step.sample);
  }
}

export interface DemoDriveBlueprint {
  tripId: string;
  startMs: number;
  durationMinutes: number;
  distanceKm: number;
  actualConsumptionKwhPer100Km: number;
  outsideTempC: number;
  cabinStartTempC: number | null;
  cabinEndTempC: number | null;
  setpointTempC: number | null;
  startLat: number;
  startLon: number;
  endLat: number;
  endLon: number;
  hvacProfile:
    | { kind: 'AUTO_ALL' }
    | { kind: 'MANUAL_FAN'; fanSpeed: number }
    | { kind: 'AUTO_TO_FAN2'; splitMinute: number }
    | { kind: 'OFF' }
    | { kind: 'MISSING_HVAC' }
    | { kind: 'BETWEEN_POLLS_UNOBSERVED' };
}

/**
 * Builds realistic 1-minute driving samples + parked completion sample for a synthetic drive.
 */
export function buildSyntheticDriveSteps(blueprint: DemoDriveBlueprint): TelemetrySample[] {
  const samples: TelemetrySample[] = [];
  const endMs = blueprint.startMs + Math.round(blueprint.durationMinutes * 60_000);
  const completed: CompletedTripSummary = {
    tripId: blueprint.tripId,
    startedAtMs: blueprint.startMs,
    endedAtMs: endMs,
    durationMinutes: blueprint.durationMinutes,
    distanceKm: blueprint.distanceKm,
    averageConsumptionKwhPer100Km: blueprint.actualConsumptionKwhPer100Km,
    startLatitude: blueprint.startLat,
    startLongitude: blueprint.startLon,
    endLatitude: blueprint.endLat,
    endLongitude: blueprint.endLon,
  };

  if (blueprint.hvacProfile.kind !== 'BETWEEN_POLLS_UNOBSERVED') {
    const totalMins = Math.max(1, Math.floor(blueprint.durationMinutes));
    const avgSpeed = blueprint.distanceKm / (blueprint.durationMinutes / 60);
    for (let m = 0; m < totalMins; m++) {
      const sampleTimeMs = blueprint.startMs + m * 60_000;
      const frac = totalMins > 1 ? m / (totalMins - 1) : 1;
      const lat = blueprint.startLat + (blueprint.endLat - blueprint.startLat) * frac;
      const lon = blueprint.startLon + (blueprint.endLon - blueprint.startLon) * frac;
      const cabin =
        blueprint.cabinStartTempC !== null && blueprint.cabinEndTempC !== null
          ? Number(
              (
                blueprint.cabinStartTempC +
                (blueprint.cabinEndTempC - blueprint.cabinStartTempC) * Math.min(1, frac * 1.35)
              ).toFixed(1)
            )
          : null;

      let hvacActive: boolean | null = true;
      let hvacAuto: boolean | null = true;
      let fanSpeed: number | null = null;
      let setpoint: number | null = blueprint.setpointTempC;

      switch (blueprint.hvacProfile.kind) {
        case 'OFF':
          hvacActive = false;
          hvacAuto = false;
          fanSpeed = 0;
          break;
        case 'AUTO_ALL':
          hvacActive = true;
          hvacAuto = true;
          fanSpeed = 3;
          break;
        case 'MANUAL_FAN':
          hvacActive = true;
          hvacAuto = false;
          fanSpeed = blueprint.hvacProfile.fanSpeed;
          break;
        case 'AUTO_TO_FAN2':
          hvacActive = true;
          if (m < blueprint.hvacProfile.splitMinute) {
            hvacAuto = true;
            fanSpeed = 4;
          } else {
            hvacAuto = false;
            fanSpeed = 2;
          }
          break;
        case 'MISSING_HVAC':
          hvacActive = null;
          hvacAuto = null;
          fanSpeed = null;
          setpoint = null;
          break;
      }

      // Include realistic traffic-light 0 km/h stop on minute 3 without losing READY state
      const speedKmh = m === 3 && totalMins > 6 ? 0 : Number(avgSpeed.toFixed(1));

      samples.push({
        vehicleMeasuredAtMs: sampleTimeMs,
        powerState: 'DRIVING',
        isReadyToDrive: true,
        speedKmh,
        latitude: Number(lat.toFixed(5)),
        longitude: Number(lon.toFixed(5)),
        outsideTempC: blueprint.outsideTempC,
        cabinTempC: cabin,
        setpointTempC: setpoint,
        hvacActive,
        hvacAuto,
        fanSpeed,
        lastCompletedTrip: null,
      });
    }
  }

  // Final parked observation carrying the completed trip summary
  samples.push({
    vehicleMeasuredAtMs: endMs + 15_000,
    powerState: 'PARKED',
    isReadyToDrive: false,
    speedKmh: 0,
    latitude: blueprint.endLat,
    longitude: blueprint.endLon,
    outsideTempC: blueprint.outsideTempC,
    cabinTempC: blueprint.cabinEndTempC,
    setpointTempC: blueprint.setpointTempC,
    hvacActive: false,
    hvacAuto: false,
    fanSpeed: 0,
    lastCompletedTrip: completed,
  });

  return samples;
}

/**
 * Generates a realistic multi-season owner calibration + evaluation synthetic dataset
 * (16 diverse trips: winter heating, summer cooling, mild HVAC-off, Auto->Fan 2 switch,
 * missing HVAC trip, and short between-polls trip).
 */
export function buildDemoFleetBlueprints(): DemoDriveBlueprint[] {
  const baseMs = Date.UTC(2026, 10, 15, 6, 30, 0); // 2026-11-15T06:30:00Z
  const day = 24 * 3600_000;

  // Coordinates: Kadikoy <-> Levent / Ataşehir <-> Maslak / Ankara commute bearings
  const home = { lat: 40.9905, lon: 29.0292 };
  const work = { lat: 41.0814, lon: 29.0117 };
  const highway = { lat: 40.9281, lon: 29.3112 };

  const specs: Omit<DemoDriveBlueprint, 'tripId' | 'startMs'>[] = [
    // 1..12: Diverse historical calibration trips following coherent EV physics + symmetric Gaussian noise
    {
      durationMinutes: 24, distanceKm: 14.5, actualConsumptionKwhPer100Km: 20.1,
      outsideTempC: 4.5, cabinStartTempC: 6.0, cabinEndTempC: 21.5, setpointTempC: 22.0,
      startLat: home.lat, startLon: home.lon, endLat: work.lat, endLon: work.lon,
      hvacProfile: { kind: 'AUTO_ALL' },
    },
    {
      durationMinutes: 22, distanceKm: 14.5, actualConsumptionKwhPer100Km: 17.6,
      outsideTempC: 11.0, cabinStartTempC: 13.0, cabinEndTempC: 21.0, setpointTempC: 21.5,
      startLat: work.lat, startLon: work.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'MANUAL_FAN', fanSpeed: 2 },
    },
    {
      durationMinutes: 35, distanceKm: 42.0, actualConsumptionKwhPer100Km: 18.2,
      outsideTempC: 16.5, cabinStartTempC: 17.5, cabinEndTempC: 20.5, setpointTempC: 21.0,
      startLat: home.lat, startLon: home.lon, endLat: highway.lat, endLon: highway.lon,
      hvacProfile: { kind: 'OFF' },
    },
    {
      durationMinutes: 33, distanceKm: 42.0, actualConsumptionKwhPer100Km: 20.9,
      outsideTempC: 6.0, cabinStartTempC: 7.5, cabinEndTempC: 22.0, setpointTempC: 22.5,
      startLat: highway.lat, startLon: highway.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'AUTO_ALL' },
    },
    {
      durationMinutes: 18, distanceKm: 10.5, actualConsumptionKwhPer100Km: 21.3,
      outsideTempC: 2.0, cabinStartTempC: 3.0, cabinEndTempC: 21.0, setpointTempC: 22.5,
      startLat: home.lat, startLon: home.lon, endLat: work.lat, endLon: work.lon,
      hvacProfile: { kind: 'AUTO_ALL' },
    },
    {
      durationMinutes: 26, distanceKm: 15.8, actualConsumptionKwhPer100Km: 15.9,
      outsideTempC: 19.0, cabinStartTempC: 19.5, cabinEndTempC: 20.0, setpointTempC: 21.0,
      startLat: work.lat, startLon: work.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'OFF' },
    },
    {
      durationMinutes: 28, distanceKm: 16.4, actualConsumptionKwhPer100Km: 18.7,
      outsideTempC: 32.5, cabinStartTempC: 38.0, cabinEndTempC: 21.5, setpointTempC: 20.5,
      startLat: work.lat, startLon: work.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'AUTO_ALL' },
    },
    {
      durationMinutes: 20, distanceKm: 13.0, actualConsumptionKwhPer100Km: 18.1,
      outsideTempC: 29.5, cabinStartTempC: 33.0, cabinEndTempC: 22.0, setpointTempC: 21.0,
      startLat: home.lat, startLon: home.lon, endLat: work.lat, endLon: work.lon,
      hvacProfile: { kind: 'MANUAL_FAN', fanSpeed: 3 },
    },
    {
      durationMinutes: 18, distanceKm: 12.2, actualConsumptionKwhPer100Km: 16.5,
      outsideTempC: 17.5, cabinStartTempC: 18.0, cabinEndTempC: 20.5, setpointTempC: 21.0,
      startLat: work.lat, startLon: work.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'MANUAL_FAN', fanSpeed: 1 },
    },
    {
      durationMinutes: 25, distanceKm: 15.0, actualConsumptionKwhPer100Km: 19.8,
      outsideTempC: 5.5, cabinStartTempC: 7.0, cabinEndTempC: 21.5, setpointTempC: 22.0,
      startLat: home.lat, startLon: home.lon, endLat: work.lat, endLon: work.lon,
      hvacProfile: { kind: 'MANUAL_FAN', fanSpeed: 4 },
    },
    {
      durationMinutes: 38, distanceKm: 48.0, actualConsumptionKwhPer100Km: 20.5,
      outsideTempC: 8.5, cabinStartTempC: 10.0, cabinEndTempC: 21.5, setpointTempC: 22.0,
      startLat: home.lat, startLon: home.lon, endLat: highway.lat, endLon: highway.lon,
      hvacProfile: { kind: 'AUTO_ALL' },
    },
    {
      durationMinutes: 21, distanceKm: 14.2, actualConsumptionKwhPer100Km: 16.2,
      outsideTempC: 20.5, cabinStartTempC: 21.0, cabinEndTempC: 21.0, setpointTempC: 21.0,
      startLat: work.lat, startLon: work.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'OFF' },
    },
    // 13: Eco-driven winter commute switching from Auto (first 6 min) to Fan Level 2 (efficient -> score > 60)
    {
      durationMinutes: 20, distanceKm: 14.0, actualConsumptionKwhPer100Km: 18.8,
      outsideTempC: 7.0, cabinStartTempC: 8.5, cabinEndTempC: 21.0, setpointTempC: 21.5,
      startLat: home.lat, startLon: home.lon, endLat: work.lat, endLon: work.lon,
      hvacProfile: { kind: 'AUTO_TO_FAN2', splitMinute: 6 },
    },
    // 14: Heavy-traffic / aggressive drive (higher consumption than expected -> score < 35)
    {
      durationMinutes: 24, distanceKm: 14.5, actualConsumptionKwhPer100Km: 19.3,
      outsideTempC: 14.0, cabinStartTempC: 15.0, cabinEndTempC: 21.5, setpointTempC: 22.0,
      startLat: home.lat, startLon: home.lon, endLat: work.lat, endLon: work.lon,
      hvacProfile: { kind: 'AUTO_ALL' },
    },
    // 15: Drive with missing HVAC telemetry -> score withheld ("Klima verisi yetersiz")
    {
      durationMinutes: 15, distanceKm: 10.8, actualConsumptionKwhPer100Km: 17.9,
      outsideTempC: 12.5, cabinStartTempC: null, cabinEndTempC: null, setpointTempC: null,
      startLat: work.lat, startLon: work.lon, endLat: home.lat, endLon: home.lon,
      hvacProfile: { kind: 'MISSING_HVAC' },
    },
    // 16: Short 3-minute errand completed entirely between 5-minute parked polls -> score withheld
    {
      durationMinutes: 3, distanceKm: 1.8, actualConsumptionKwhPer100Km: 20.4,
      outsideTempC: 12.0, cabinStartTempC: 14.0, cabinEndTempC: 16.0, setpointTempC: 21.5,
      startLat: home.lat, startLon: home.lon, endLat: 40.9985, endLon: 29.0355,
      hvacProfile: { kind: 'BETWEEN_POLLS_UNOBSERVED' },
    },
  ];

  return specs.map((spec, idx) => ({
    ...spec,
    tripId: `syn-trip-${String(idx + 1).padStart(3, '0')}`,
    startMs: baseMs + idx * Math.round(0.65 * day),
  }));
}

/**
 * D1-backed synthetic TelemetryProvider used when TELEMETRY_PROVIDER="synthetic" in wrangler.toml.
 * Persists its replay cursor in D1 `synthetic_cursor` across stateless Cloudflare Worker cron ticks.
 */
export class D1SyntheticTelemetryProvider implements TelemetryProvider {
  readonly sourceKey = 'synthetic-demo-t10f';
  readonly providerKind = 'synthetic' as const;
  private readonly db: D1Database;
  private readonly scenarioName: string;
  private readonly timeline: TelemetrySample[];

  constructor(db: D1Database, scenarioName = 'default-commute') {
    this.db = db;
    this.scenarioName = scenarioName;
    const blueprints = buildDemoFleetBlueprints();
    // Replay the latest Auto -> Fan 2 drive during live cron ticks if DB isn't seeded yet
    this.timeline = buildSyntheticDriveSteps(blueprints[12]);
  }

  async pollSample(options: PollRequestOptions): Promise<TelemetrySample> {
    const row = await this.db
      .prepare('SELECT step_index FROM synthetic_cursor WHERE source_key = ?')
      .bind(this.sourceKey)
      .first<{ step_index: number }>();

    const stepIndex = row ? Number(row.step_index) : 0;
    const clampedIndex = Math.min(stepIndex, this.timeline.length - 1);
    const nextIndex = Math.min(stepIndex + 1, this.timeline.length - 1);

    await this.db
      .prepare(
        `INSERT INTO synthetic_cursor (source_key, scenario_name, step_index, updated_at_ms)
         VALUES (?, ?, ?, ?)
         ON CONFLICT(source_key) DO UPDATE SET
           scenario_name = excluded.scenario_name,
           step_index = excluded.step_index,
           updated_at_ms = excluded.updated_at_ms`
      )
      .bind(this.sourceKey, this.scenarioName, nextIndex, options.nowMs)
      .run();

    const template = this.timeline[clampedIndex];
    return {
      ...structuredClone(template),
      vehicleMeasuredAtMs:
        stepIndex >= this.timeline.length
          ? template.vehicleMeasuredAtMs
          : template.vehicleMeasuredAtMs,
    };
  }
}
