import type {
  AbrpPublicStatus,
  D1Database,
  Env,
  TelemetrySample,
} from '../types.ts';
import { ToggCloudHttpError } from '../providers/live-telemetry-provider.ts';

export const ABRP_TLM_ENDPOINT = 'https://api.iternio.com/1/tlm/send';
export const DEFAULT_ABRP_API_KEY = '32b2162f-9599-4647-8139-66e9f9528370';
export const ABRP_TIMEOUT_MS = 5_000;
const MAX_ABRP_RESPONSE_BYTES = 65_536;
const DEFAULT_CAPACITY_KWH = 88.5;

interface AbrpConfigRow {
  enabled: number;
  token: string;
  capacity_kwh: number;
  last_sent_vehicle_measured_at_ms: number | null;
  last_sent_at_ms: number | null;
  last_status: string | null;
  last_error: string | null;
  updated_at_ms: number;
}

interface ResolvedAbrpConfig {
  source: 'db' | 'env' | 'none';
  enabled: boolean;
  token: string;
  capacityKwh: number;
  lastSentVehicleMeasuredAtMs: number | null;
  lastSentAtMs: number | null;
  lastStatus: string | null;
  lastError: string | null;
}

export function maskAbrpToken(raw: string | undefined | null): string | null {
  const token = (raw ?? '').trim();
  if (token.length === 0) return null;
  if (token.length <= 6) return '••••••';
  return `••••${token.slice(-4)}`;
}

function normalizeCapacityKwh(raw: unknown, fallback = DEFAULT_CAPACITY_KWH): number {
  const num = Number(raw);
  if (Number.isFinite(num) && num >= 20 && num <= 200) {
    return Number(num.toFixed(1));
  }
  return fallback;
}

function toPublicStatus(cfg: ResolvedAbrpConfig): AbrpPublicStatus {
  const hasToken = cfg.token.length > 0;
  return {
    enabled: cfg.enabled && hasToken,
    hasToken,
    maskedToken: maskAbrpToken(cfg.token),
    capacityKwh: cfg.capacityKwh,
    lastSentAtMs: cfg.lastSentAtMs,
    lastSentVehicleMeasuredAtMs: cfg.lastSentVehicleMeasuredAtMs,
    lastStatus: cfg.lastStatus,
    lastError: cfg.lastError,
  };
}

/**
 * Builds the Iternio ABRP telemetry payload (`tlm` query param) from a canonical sample.
 * Preserves all invariants from the retired Android `AbrpClient`:
 * - `odometer` omitted when missing or zero.
 * - `consumption` strictly from `tripCounters.myTrip` when distance > 0 and avgConsumption > 0.
 * - `ext_temp` omitted when missing/non-finite without dropping GPS coordinates.
 */
export function buildAbrpTlmPayload(
  sample: TelemetrySample,
  capacityKwh: number
): Record<string, number> | null {
  const soc = sample.batterySocRaw ?? sample.batterySoc ?? null;
  if (soc === null || !Number.isFinite(soc) || soc < 0 || soc > 100) {
    return null;
  }

  const cap = normalizeCapacityKwh(capacityKwh, DEFAULT_CAPACITY_KWH);
  const measuredMs =
    Number.isFinite(sample.vehicleMeasuredAtMs) && sample.vehicleMeasuredAtMs > 0
      ? sample.vehicleMeasuredAtMs
      : Date.now();

  const payload: Record<string, number> = {
    utc: Math.floor(measuredMs / 1000),
    soc: Number(soc.toFixed(2)),
    capacity: cap,
    soe: Number(((soc / 100) * cap).toFixed(3)),
    is_charging: sample.isCharging === true ? 1 : 0,
  };

  if (
    sample.estimatedRangeKm !== null &&
    sample.estimatedRangeKm !== undefined &&
    Number.isFinite(sample.estimatedRangeKm) &&
    sample.estimatedRangeKm >= 0
  ) {
    payload.est_battery_range = Math.round(sample.estimatedRangeKm);
  }

  if (
    sample.odometerKm !== null &&
    sample.odometerKm !== undefined &&
    Number.isFinite(sample.odometerKm) &&
    sample.odometerKm > 0
  ) {
    payload.odometer = Number(sample.odometerKm.toFixed(3));
  }

  // User-selected My Trip only; never substitute currentTrip or lastChargeTrip.
  const myTrip = sample.tripCounters?.myTrip ?? null;
  if (
    myTrip !== null &&
    Number.isFinite(myTrip.distanceKm) &&
    myTrip.distanceKm > 0 &&
    Number.isFinite(myTrip.averageConsumptionKwhPer100Km) &&
    myTrip.averageConsumptionKwhPer100Km > 0
  ) {
    payload.consumption = Number(myTrip.averageConsumptionKwhPer100Km.toFixed(2));
  }

  if (
    sample.isCharging === true &&
    sample.chargePowerKw !== null &&
    sample.chargePowerKw !== undefined &&
    Number.isFinite(sample.chargePowerKw) &&
    sample.chargePowerKw > 0
  ) {
    payload.power = -Number(sample.chargePowerKw.toFixed(2));
  }

  if (sample.outsideTempC !== null && Number.isFinite(sample.outsideTempC)) {
    payload.ext_temp = Number(sample.outsideTempC.toFixed(2));
  }

  if (
    sample.latitude !== null &&
    sample.latitude !== undefined &&
    sample.longitude !== null &&
    sample.longitude !== undefined &&
    Number.isFinite(sample.latitude) &&
    Number.isFinite(sample.longitude) &&
    !(sample.latitude === 0 && sample.longitude === 0)
  ) {
    payload.lat = sample.latitude;
    payload.lon = sample.longitude;
  }

  return payload;
}

async function loadResolvedConfig(
  db: D1Database,
  env?: Env
): Promise<ResolvedAbrpConfig> {
  const envToken = (env?.ABRP_TOKEN ?? '').trim();
  const envCap = normalizeCapacityKwh(env?.ABRP_CAPACITY_KWH, DEFAULT_CAPACITY_KWH);

  try {
    const row = await db
      .prepare(
        `SELECT enabled, token, capacity_kwh, last_sent_vehicle_measured_at_ms,
                last_sent_at_ms, last_status, last_error, updated_at_ms
         FROM abrp_config
         WHERE id = 1`
      )
      .first<AbrpConfigRow>();

    if (row) {
      const dbToken = typeof row.token === 'string' ? row.token.trim() : '';
      const effectiveToken = dbToken.length > 0 ? dbToken : envToken;
      return {
        source: dbToken.length > 0 ? 'db' : envToken.length > 0 ? 'env' : 'db',
        enabled: Number(row.enabled) === 1,
        token: effectiveToken,
        capacityKwh: normalizeCapacityKwh(row.capacity_kwh, envCap),
        lastSentVehicleMeasuredAtMs:
          row.last_sent_vehicle_measured_at_ms !== null &&
          row.last_sent_vehicle_measured_at_ms !== undefined
            ? Number(row.last_sent_vehicle_measured_at_ms)
            : null,
        lastSentAtMs:
          row.last_sent_at_ms !== null && row.last_sent_at_ms !== undefined
            ? Number(row.last_sent_at_ms)
            : null,
        lastStatus: row.last_status ?? null,
        lastError: row.last_error ?? null,
      };
    }
  } catch {
    // Gracefully handle databases where migration 0006 has not been applied yet.
    return {
      source: envToken.length > 0 ? 'env' : 'none',
      enabled: envToken.length > 0,
      token: envToken,
      capacityKwh: envCap,
      lastSentVehicleMeasuredAtMs: null,
      lastSentAtMs: null,
      lastStatus: null,
      lastError: null,
    };
  }

  if (envToken.length > 0) {
    return {
      source: 'env',
      enabled: true,
      token: envToken,
      capacityKwh: envCap,
      lastSentVehicleMeasuredAtMs: null,
      lastSentAtMs: null,
      lastStatus: null,
      lastError: null,
    };
  }

  return {
    source: 'none',
    enabled: false,
    token: '',
    capacityKwh: envCap,
    lastSentVehicleMeasuredAtMs: null,
    lastSentAtMs: null,
    lastStatus: null,
    lastError: null,
  };
}

export async function inspectAbrpStatus(
  db: D1Database,
  env?: Env
): Promise<AbrpPublicStatus> {
  return toPublicStatus(await loadResolvedConfig(db, env));
}

export async function saveAbrpConfig(
  db: D1Database,
  env: Env | undefined,
  input: { enabled?: boolean; token?: string; capacityKwh?: number },
  nowMs: number
): Promise<AbrpPublicStatus> {
  const existing = await loadResolvedConfig(db, env);
  const suppliedToken = typeof input.token === 'string' ? input.token.trim() : '';
  const nextToken = suppliedToken.length > 0 ? suppliedToken : existing.token;
  const nextCap =
    typeof input.capacityKwh === 'number' && Number.isFinite(input.capacityKwh)
      ? normalizeCapacityKwh(input.capacityKwh, existing.capacityKwh)
      : existing.capacityKwh;
  const nextEnabled =
    typeof input.enabled === 'boolean' ? input.enabled : existing.enabled;

  if (nextEnabled && nextToken.length === 0) {
    throw new ToggCloudHttpError(
      'ABRP_TOKEN_MISSING',
      400,
      'ABRP bağlantı anahtarı gerekli.'
    );
  }

  const tokenChanged = suppliedToken.length > 0 && suppliedToken !== existing.token;
  const lastSentVehicleMs = tokenChanged ? null : existing.lastSentVehicleMeasuredAtMs;
  const lastSentAtMs = tokenChanged ? null : existing.lastSentAtMs;
  const lastStatus = tokenChanged ? null : existing.lastStatus;
  const lastError = tokenChanged ? null : existing.lastError;

  await db
    .prepare(
      `INSERT OR REPLACE INTO abrp_config
         (id, enabled, token, capacity_kwh, last_sent_vehicle_measured_at_ms,
          last_sent_at_ms, last_status, last_error, updated_at_ms)
       VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?)`
    )
    .bind(
      nextEnabled ? 1 : 0,
      nextToken,
      nextCap,
      lastSentVehicleMs,
      lastSentAtMs,
      lastStatus,
      lastError,
      nowMs
    )
    .run();

  return inspectAbrpStatus(db, env);
}

export async function clearAbrpConfig(db: D1Database): Promise<void> {
  await db.prepare('DELETE FROM abrp_config WHERE id = 1').run();
}

async function readBoundedText(response: Response, maxBytes: number): Promise<string | null> {
  if (!response.body) {
    const text = await response.text();
    return new TextEncoder().encode(text).byteLength <= maxBytes ? text : null;
  }
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        total += value.byteLength;
        if (total > maxBytes) {
          await reader.cancel();
          return null;
        }
        chunks.push(value);
      }
    }
  } finally {
    reader.releaseLock();
  }
  const combined = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder('utf-8').decode(combined);
}

async function persistAbrpOutcome(
  db: D1Database,
  cfg: ResolvedAbrpConfig,
  patch: {
    lastSentVehicleMeasuredAtMs: number | null;
    lastSentAtMs: number | null;
    lastStatus: string;
    lastError: string | null;
    nowMs: number;
  }
): Promise<void> {
  try {
    await db
      .prepare(
        `INSERT OR REPLACE INTO abrp_config
           (id, enabled, token, capacity_kwh, last_sent_vehicle_measured_at_ms,
            last_sent_at_ms, last_status, last_error, updated_at_ms)
         VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?)`
      )
      .bind(
        cfg.enabled ? 1 : 0,
        cfg.source === 'env' ? '' : cfg.token,
        cfg.capacityKwh,
        patch.lastSentVehicleMeasuredAtMs,
        patch.lastSentAtMs,
        patch.lastStatus,
        patch.lastError,
        patch.nowMs
      )
      .run();
  } catch {
    // Do not break Togg telemetry polling if ABRP metadata write fails.
  }
}

export async function maybePushSampleToAbrp(
  db: D1Database,
  env: Env | undefined,
  sample: TelemetrySample,
  options: { nowMs: number; force?: boolean; fetchFn?: typeof fetch }
): Promise<{ pushed: boolean; status: AbrpPublicStatus }> {
  const cfg = await loadResolvedConfig(db, env);
  if (options.force && cfg.token.length === 0) {
    throw new ToggCloudHttpError(
      'ABRP_TOKEN_MISSING',
      400,
      'Önce ABRP bağlantı anahtarını kaydedin.'
    );
  }
  if (!options.force && (!cfg.enabled || cfg.token.length === 0)) {
    return { pushed: false, status: toPublicStatus(cfg) };
  }
  if (
    !options.force &&
    cfg.lastSentVehicleMeasuredAtMs !== null &&
    sample.vehicleMeasuredAtMs <= cfg.lastSentVehicleMeasuredAtMs
  ) {
    return { pushed: false, status: toPublicStatus(cfg) };
  }

  const tlm = buildAbrpTlmPayload(sample, cfg.capacityKwh);
  if (!tlm) {
    return { pushed: false, status: toPublicStatus(cfg) };
  }

  const apiKey = (env?.ABRP_API_KEY ?? '').trim() || DEFAULT_ABRP_API_KEY;
  const query = new URLSearchParams({
    api_key: apiKey,
    token: cfg.token,
    tlm: JSON.stringify(tlm),
  });
  const url = `${ABRP_TLM_ENDPOINT}?${query.toString()}`;

  const fetchImpl = options.fetchFn ?? fetch;
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), ABRP_TIMEOUT_MS);

  let ok = false;
  let errorCode: string | null = null;
  try {
    const response = await fetchImpl(url, {
      method: 'GET',
      redirect: 'manual',
      headers: { accept: 'application/json' },
      signal: controller.signal,
    });
    const text = await readBoundedText(response, MAX_ABRP_RESPONSE_BYTES);
    if (response.status >= 200 && response.status < 300 && text !== null) {
      try {
        const parsed = JSON.parse(text) as { status?: unknown };
        if (String(parsed?.status ?? '').toLowerCase() === 'ok') {
          ok = true;
        } else {
          errorCode = 'BAD_RESPONSE';
        }
      } catch {
        errorCode = 'INVALID_JSON';
      }
    } else if (text === null) {
      errorCode = 'RESPONSE_TOO_LARGE';
    } else {
      errorCode = `HTTP_${response.status}`;
    }
  } catch (err) {
    errorCode =
      err instanceof Error && err.name === 'AbortError' ? 'TIMEOUT' : 'NETWORK_ERROR';
  } finally {
    clearTimeout(timer);
  }

  if (ok) {
    const nextSentMeasuredMs = Math.max(
      cfg.lastSentVehicleMeasuredAtMs ?? 0,
      sample.vehicleMeasuredAtMs
    );
    await persistAbrpOutcome(db, cfg, {
      lastSentVehicleMeasuredAtMs: nextSentMeasuredMs,
      lastSentAtMs: options.nowMs,
      lastStatus: 'OK',
      lastError: null,
      nowMs: options.nowMs,
    });
  } else {
    await persistAbrpOutcome(db, cfg, {
      lastSentVehicleMeasuredAtMs: cfg.lastSentVehicleMeasuredAtMs,
      lastSentAtMs: cfg.lastSentAtMs,
      lastStatus: 'ERROR',
      lastError: errorCode ?? 'NETWORK_ERROR',
      nowMs: options.nowMs,
    });
  }

  return {
    pushed: ok,
    status: await inspectAbrpStatus(db, env),
  };
}
