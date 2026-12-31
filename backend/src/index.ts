import type { DriveWatchSource, Env, TelemetryProvider, TelemetrySample, VehicleQuickSnapshot } from './types.ts';
import { D1SyntheticTelemetryProvider } from './providers/synthetic-fixtures.ts';
import {
  LiveToggCloudTelemetryProvider,
  ToggCloudHttpError,
  clearStoredLiveConfig,
  inspectLiveConfig,
  saveAndVerifyLiveConfig,
} from './providers/live-telemetry-provider.ts';
import {
  clearAbrpConfig,
  inspectAbrpStatus,
  maybePushSampleToAbrp,
  saveAbrpConfig,
} from './integrations/abrp-sender.ts';
import {
  computeDriveWatchStatus,
  getCalibrationDistributionForTrip,
  getStoredTripById,
  getWeeklyCurveStatus,
  listStoredTrips,
  recalculateHistoricalTrips,
  repairHistoricalMissingTelemetryTrips,
  runScheduledPollTick,
  setDriveWatchMode,
} from './polling/polling-engine.ts';
import { CONSUMPTION_MODEL_VERSION } from './model/consumption-model.ts';
import {
  deleteInvoiceById,
  getCostOverview,
  ingestInvoicesPayload,
  saveCostSettings,
  updateInvoiceById,
} from './costs/cost-tracker.ts';

const MAX_CONFIG_BODY_BYTES = 16_384;
const MAX_INVOICE_BODY_BYTES = 262_144;
const MANUAL_POLL_COOLDOWN_MS = 15_000;

export interface ScheduledController {
  scheduledTime: number;
  cron: string;
}

export interface ExecutionContextLike {
  waitUntil(promise: Promise<unknown>): void;
}

export function resolveTelemetryProvider(env: Env): TelemetryProvider {
  const mode = (env.TELEMETRY_PROVIDER ?? 'synthetic').trim().toLowerCase();
  if (mode === 'live') {
    return new LiveToggCloudTelemetryProvider(env.DB, env);
  }
  return new D1SyntheticTelemetryProvider(env.DB, env.SYNTHETIC_SCENARIO ?? 'default-commute');
}

export async function resolveTelemetryProviderAsync(
  env: Env,
  fetchFn?: typeof fetch
): Promise<TelemetryProvider> {
  const mode = (env.TELEMETRY_PROVIDER ?? 'synthetic').trim().toLowerCase();
  if (mode === 'live') {
    return LiveToggCloudTelemetryProvider.create(env.DB, env, fetchFn);
  }
  return new D1SyntheticTelemetryProvider(env.DB, env.SYNTHETIC_SCENARIO ?? 'default-commute');
}

async function verifyBearerToken(authHeader: string | null, expectedSecret: string): Promise<boolean> {
  if (!authHeader || !authHeader.startsWith('Bearer ')) {
    return false;
  }
  const supplied = authHeader.slice('Bearer '.length).trim();
  if (supplied.length === 0) {
    return false;
  }
  const encoder = new TextEncoder();
  const [aHash, bHash] = await Promise.all([
    crypto.subtle.digest('SHA-256', encoder.encode(supplied)),
    crypto.subtle.digest('SHA-256', encoder.encode(expectedSecret)),
  ]);
  const a = new Uint8Array(aHash);
  const b = new Uint8Array(bHash);
  let diff = a.length ^ b.length;
  for (let i = 0; i < a.length && i < b.length; i++) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

async function readBoundedRequestJson(
  request: Request,
  maxBytes = MAX_CONFIG_BODY_BYTES
): Promise<Record<string, unknown>> {
  if (!request.body) {
    const text = await request.text();
    if (new TextEncoder().encode(text).byteLength > maxBytes) {
      throw new ToggCloudHttpError('PAYLOAD_TOO_LARGE', 413, 'İstek gövdesi izin verilen sınırı aşıyor.');
    }
    try {
      const parsed = JSON.parse(text);
      return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
        ? (parsed as Record<string, unknown>)
        : {};
    } catch {
      throw new ToggCloudHttpError('INVALID_JSON', 400, 'Geçersiz JSON istek gövdesi.');
    }
  }

  const reader = request.body.getReader();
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
          throw new ToggCloudHttpError('PAYLOAD_TOO_LARGE', 413, 'İstek gövdesi izin verilen sınırı aşıyor.');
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
  try {
    const parsed = JSON.parse(new TextDecoder('utf-8').decode(combined));
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new Error('Expected JSON object');
    }
    return parsed as Record<string, unknown>;
  } catch {
    throw new ToggCloudHttpError('INVALID_JSON', 400, 'Geçersiz JSON istek gövdesi.');
  }
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'content-type': 'application/json; charset=utf-8',
      'cache-control': 'no-store',
      'x-content-type-options': 'nosniff',
    },
  });
}

function parseLatestSnapshot(raw: unknown): VehicleQuickSnapshot | null {
  if (typeof raw !== 'string' || raw.trim().length === 0) return null;
  try {
    return JSON.parse(raw) as VehicleQuickSnapshot;
  } catch {
    return null;
  }
}

function mapConfigErrorStatus(err: ToggCloudHttpError): number {
  if (err.httpStatus === 400 || err.httpStatus === 401 || err.httpStatus === 404 || err.httpStatus === 413) {
    return err.httpStatus;
  }
  return 502;
}

function snapshotToSample(snap: VehicleQuickSnapshot): TelemetrySample {
  return {
    vehicleMeasuredAtMs: snap.vehicleMeasuredAtMs,
    powerState: snap.drivingState === 'DRIVING' ? 'DRIVING' : 'PARKED',
    isReadyToDrive: null,
    speedKmh: null,
    odometerKm: snap.odometerKm,
    latitude: snap.latitude,
    longitude: snap.longitude,
    batterySoc: snap.batterySoc,
    batterySocRaw: snap.batterySocRaw ?? snap.batterySoc,
    batteryCapacityKwh: snap.batteryCapacityKwh ?? null,
    batteryEnergyKwh: snap.batteryEnergyKwh ?? null,
    estimatedRangeKm: snap.estimatedRangeKm,
    isCharging: snap.isCharging,
    chargePowerKw: snap.chargePowerKw,
    lowVoltageSoc: snap.lowVoltageSoc,
    isLocked: snap.isLocked,
    outsideTempC: snap.outsideTempC,
    cabinTempC: snap.cabinTempC,
    setpointTempC: null,
    hvacActive: null,
    hvacAuto: null,
    fanSpeed: null,
    lastCompletedTrip: null,
    tripCounters: snap.tripCounters ?? null,
  };
}

export async function handleFetch(
  request: Request,
  env: Env,
  fetchFn?: typeof fetch
): Promise<Response> {
  const url = new URL(request.url);

  if (url.pathname.startsWith('/api/')) {
    const isConfigPath = url.pathname === '/api/v1/config';
    const isAbrpPath = url.pathname === '/api/v1/abrp';
    const isDriveWatchPath = url.pathname === '/api/v1/drive-watch';
    const isAbrpSendNowPath = url.pathname === '/api/v1/abrp/send-now';
    const isInvoicesPath = url.pathname === '/api/v1/invoices';
    const isInvoiceItemPath = url.pathname.startsWith('/api/v1/invoices/');
    const isCostSettingsPath = url.pathname === '/api/v1/costs/settings';
    const isRecalculatePath = url.pathname === '/api/v1/trips/recalculate';

    if (isConfigPath || isAbrpPath) {
      if (request.method !== 'POST' && request.method !== 'DELETE') {
        return jsonResponse(
          { error: 'Bu uç nokta yalnızca POST ve DELETE isteklerini kabul eder.' },
          405
        );
      }
    } else if (
      isDriveWatchPath ||
      isAbrpSendNowPath ||
      isInvoicesPath ||
      isCostSettingsPath ||
      isRecalculatePath
    ) {
      if (request.method !== 'POST') {
        return jsonResponse(
          { error: 'Bu uç nokta yalnızca POST isteklerini kabul eder.' },
          405
        );
      }
    } else if (isInvoiceItemPath) {
      if (request.method !== 'DELETE' && request.method !== 'PUT') {
        return jsonResponse(
          { error: 'Bu uç nokta yalnızca PUT ve DELETE isteklerini kabul eder.' },
          405
        );
      }
    } else if (request.method !== 'GET') {
      return jsonResponse(
        { error: 'Bu uç nokta salt okunurdur; yalnızca GET istekleri kabul edilir.' },
        405
      );
    }

    const expectedToken = (env.TRIP_API_TOKEN ?? '').trim();
    if (expectedToken.length < 12) {
      return jsonResponse(
        { error: 'Sunucu kimlik doğrulama anahtarı (TRIP_API_TOKEN) yapılandırılmamış.' },
        503
      );
    }

    const authorized = await verifyBearerToken(
      request.headers.get('authorization'),
      expectedToken
    );
    if (!authorized) {
      return jsonResponse(
        { error: 'Yetkisiz erişim. Geçerli API anahtarı gerekli.' },
        401
      );
    }

    const timeoutMs = Number(env.POLL_TIMEOUT_MS ?? '8000');
    const boundedTimeoutMs = Number.isFinite(timeoutMs) ? timeoutMs : 8_000;

    if (isConfigPath && request.method === 'POST') {
      try {
        const body = await readBoundedRequestJson(request);
        const vin = typeof body.vin === 'string' ? body.vin : '';
        const ownerId = typeof body.ownerId === 'string' ? body.ownerId : '';
        const refreshToken = typeof body.refreshToken === 'string' ? body.refreshToken : '';
        const nowMs = Date.now();
        const saved = await saveAndVerifyLiveConfig(
          env.DB,
          env,
          { vin, ownerId, refreshToken },
          nowMs,
          fetchFn
        );

        await runScheduledPollTick(env.DB, saved.provider, {
          nowMs,
          timeoutMs: boundedTimeoutMs,
          env,
          fetchFn,
        });

        const poller = await env.DB.prepare(
          `SELECT driving_state, latest_snapshot_json FROM poller_state WHERE id = ? LIMIT 1`
        )
          .bind(saved.sourceKey)
          .first<{ driving_state: unknown; latest_snapshot_json: unknown }>();

        return jsonResponse({
          ok: true,
          configSource: 'app',
          maskedVin: saved.maskedVin,
          drivingState: poller ? String(poller.driving_state) : 'UNKNOWN',
          latestVehicle: poller ? parseLatestSnapshot(poller.latest_snapshot_json) : null,
        });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse(
          { error: 'Araç bağlantısı doğrulanamadı. Bilgileri kontrol edip tekrar deneyin.' },
          502
        );
      }
    }

    if (isConfigPath && request.method === 'DELETE') {
      await clearStoredLiveConfig(env.DB);
      return jsonResponse({ ok: true });
    }

    if (isDriveWatchPath && request.method === 'POST') {
      try {
        const body = await readBoundedRequestJson(request);
        if (typeof body.active !== 'boolean') {
          return jsonResponse({ error: 'active alanı boolean olmalıdır.' }, 400);
        }
        const source: DriveWatchSource = body.source === 'bluetooth' ? 'bluetooth' : 'manual';
        const nowMs = Date.now();
        const provider = await resolveTelemetryProviderAsync(env, fetchFn);

        const prevRow = await env.DB.prepare(
          `SELECT last_attempt_at_ms FROM poller_state WHERE id = ? LIMIT 1`
        )
          .bind(provider.sourceKey)
          .first<{ last_attempt_at_ms: number | null }>();
        const prevAttemptMs =
          prevRow && prevRow.last_attempt_at_ms !== null && prevRow.last_attempt_at_ms !== undefined
            ? Number(prevRow.last_attempt_at_ms)
            : null;

        await setDriveWatchMode(env.DB, provider.sourceKey, body.active, source, nowMs);

        if (body.active && (prevAttemptMs === null || nowMs - prevAttemptMs >= MANUAL_POLL_COOLDOWN_MS)) {
          await runScheduledPollTick(env.DB, provider, {
            nowMs,
            timeoutMs: boundedTimeoutMs,
            env,
            fetchFn,
          });
        }

        const poller = await env.DB.prepare(
          `SELECT * FROM poller_state WHERE id = ? LIMIT 1`
        )
          .bind(provider.sourceKey)
          .first<Record<string, unknown>>();
        const latestVehicle = poller ? parseLatestSnapshot(poller.latest_snapshot_json) : null;
        const driveWatch = computeDriveWatchStatus(poller, latestVehicle, nowMs);
        const abrp = await inspectAbrpStatus(env.DB, env);

        return jsonResponse({
          ok: true,
          drivingState: poller ? String(poller.driving_state) : 'UNKNOWN',
          nextPollAtMs: poller ? Number(poller.next_poll_at_ms) : null,
          driveWatch,
          abrp,
          latestVehicle,
        });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse({ error: 'Sürüş Aktif durumu güncellenemedi.' }, 502);
      }
    }

    if (isAbrpPath && request.method === 'POST') {
      try {
        const body = await readBoundedRequestJson(request);
        const enabled = typeof body.enabled === 'boolean' ? body.enabled : undefined;
        const token = typeof body.token === 'string' ? body.token : undefined;
        const capacityKwh =
          typeof body.capacityKwh === 'number' && Number.isFinite(body.capacityKwh)
            ? body.capacityKwh
            : undefined;
        const abrp = await saveAbrpConfig(
          env.DB,
          env,
          { enabled, token, capacityKwh },
          Date.now()
        );
        return jsonResponse({ ok: true, abrp });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse({ error: 'Bulut ABRP ayarları kaydedilemedi.' }, 502);
      }
    }

    if (isAbrpPath && request.method === 'DELETE') {
      await clearAbrpConfig(env.DB);
      return jsonResponse({ ok: true, abrp: await inspectAbrpStatus(env.DB, env) });
    }

    if (isAbrpSendNowPath && request.method === 'POST') {
      try {
        const nowMs = Date.now();
        const currentAbrp = await inspectAbrpStatus(env.DB, env);
        if (!currentAbrp.hasToken) {
          return jsonResponse(
            { error: 'Önce ABRP bağlantı anahtarını kaydedin.', code: 'ABRP_TOKEN_MISSING' },
            400
          );
        }

        const provider = await resolveTelemetryProviderAsync(env, fetchFn);
        const existing = await env.DB.prepare(
          `SELECT last_success_receipt_at_ms, latest_snapshot_json FROM poller_state WHERE id = ? LIMIT 1`
        )
          .bind(provider.sourceKey)
          .first<{ last_success_receipt_at_ms: number | null; latest_snapshot_json: unknown }>();
        const lastReceiptMs =
          existing && existing.last_success_receipt_at_ms !== null && existing.last_success_receipt_at_ms !== undefined
            ? Number(existing.last_success_receipt_at_ms)
            : null;
        const existingSnap = existing ? parseLatestSnapshot(existing.latest_snapshot_json) : null;

        if (!existingSnap || lastReceiptMs === null || nowMs - lastReceiptMs >= MANUAL_POLL_COOLDOWN_MS) {
          await env.DB.prepare(
            `UPDATE poller_state SET next_poll_at_ms = 0 WHERE id = ?`
          )
            .bind(provider.sourceKey)
            .run();
          await runScheduledPollTick(env.DB, provider, {
            nowMs,
            timeoutMs: boundedTimeoutMs,
            env,
            fetchFn,
          });
        }

        const poller = await env.DB.prepare(
          `SELECT latest_snapshot_json FROM poller_state WHERE id = ? LIMIT 1`
        )
          .bind(provider.sourceKey)
          .first<{ latest_snapshot_json: unknown }>();
        const latestVehicle = poller ? parseLatestSnapshot(poller.latest_snapshot_json) : null;
        if (!latestVehicle) {
          return jsonResponse(
            { error: 'Henüz gönderilecek araç verisi yok.', abrp: await inspectAbrpStatus(env.DB, env) },
            502
          );
        }

        const pushRes = await maybePushSampleToAbrp(
          env.DB,
          env,
          snapshotToSample(latestVehicle),
          { nowMs, force: true, fetchFn }
        );
        if (!pushRes.pushed) {
          return jsonResponse(
            {
              error: 'ABRP gönderimi başarısız oldu.',
              abrp: pushRes.status,
              latestVehicle,
            },
            502
          );
        }
        return jsonResponse({ ok: true, abrp: pushRes.status, latestVehicle });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse({ error: 'ABRP gönderimi sırasında hata oluştu.' }, 502);
      }
    }

    if (url.pathname === '/api/v1/trips') {
      const rawLimit = Number(url.searchParams.get('limit') ?? '50');
      const limit = Number.isFinite(rawLimit) ? rawLimit : 50;
      const nowMs = Date.now();
      const forceRefresh = url.searchParams.get('refresh') === '1';

      if (forceRefresh) {
        try {
          const provider = await resolveTelemetryProviderAsync(env, fetchFn);
          const pState = await env.DB.prepare(
            `SELECT last_attempt_at_ms, consecutive_failures, next_poll_at_ms
             FROM poller_state WHERE id = ? LIMIT 1`
          )
            .bind(provider.sourceKey)
            .first<{
              last_attempt_at_ms: number | null;
              consecutive_failures: number | null;
              next_poll_at_ms: number | null;
            }>();
          const lastAttemptMs =
            pState && pState.last_attempt_at_ms !== null && pState.last_attempt_at_ms !== undefined
              ? Number(pState.last_attempt_at_ms)
              : null;
          const failures = pState ? Number(pState.consecutive_failures ?? 0) : 0;
          const shouldPoll =
            lastAttemptMs === null ||
            nowMs - lastAttemptMs >= 60_000 ||
            (failures > 0 && nowMs - lastAttemptMs >= MANUAL_POLL_COOLDOWN_MS);
          if (shouldPoll) {
            if (pState) {
              await env.DB.prepare(
                `UPDATE poller_state SET next_poll_at_ms = MIN(next_poll_at_ms, ?) WHERE id = ?`
              )
                .bind(nowMs, provider.sourceKey)
                .run();
            }
            await runScheduledPollTick(env.DB, provider, {
              nowMs,
              timeoutMs: boundedTimeoutMs,
              env,
              fetchFn,
            });
          }
        } catch {
          // Non-fatal: still return stored trips and status even if refresh poll fails.
        }
      }

      await repairHistoricalMissingTelemetryTrips(env.DB).catch(() => 0);

      const trips = await listStoredTrips(env.DB, limit);
      const poller = await env.DB.prepare(
        `SELECT * FROM poller_state ORDER BY updated_at_ms DESC LIMIT 1`
      ).first<Record<string, unknown>>();

      const providerKind =
        (env.TELEMETRY_PROVIDER ?? 'synthetic').toLowerCase() === 'live' ? 'live' : 'synthetic';
      const liveConfig = await inspectLiveConfig(env.DB, env);
      const latestVehicle = poller ? parseLatestSnapshot(poller.latest_snapshot_json) : null;
      const driveWatch = computeDriveWatchStatus(poller, latestVehicle, nowMs);
      const abrp = await inspectAbrpStatus(env.DB, env);
      const pollerSourceKey =
        poller && typeof poller.id === 'string'
          ? poller.id
          : trips.length > 0
            ? trips[0].sourceKey
            : null;
      const weeklyCurve = await getWeeklyCurveStatus(env.DB, pollerSourceKey, nowMs).catch(
        () => null
      );

      return jsonResponse({
        trips,
        status: {
          providerKind,
          configSource: providerKind === 'live' ? liveConfig.configSource : 'synthetic',
          maskedVin: providerKind === 'live' ? liveConfig.maskedVin : null,
          liveSecretsConfigured: providerKind === 'live' ? liveConfig.configured : true,
          missingSecrets: providerKind === 'live' ? liveConfig.missingSecrets : [],
          drivingState: poller ? String(poller.driving_state) : 'UNKNOWN',
          nextPollAtMs: poller ? Number(poller.next_poll_at_ms) : null,
          lastVehicleMeasuredAtMs:
            poller && poller.last_vehicle_measured_at_ms !== null
              ? Number(poller.last_vehicle_measured_at_ms)
              : null,
          lastReceiptAtMs:
            poller && poller.last_success_receipt_at_ms !== null
              ? Number(poller.last_success_receipt_at_ms)
              : null,
          consecutiveFailures: poller ? Number(poller.consecutive_failures) : 0,
          lastErrorCode: poller && poller.last_error_code !== null ? String(poller.last_error_code) : null,
          modelVersion: CONSUMPTION_MODEL_VERSION,
          latestVehicle,
          driveWatch,
          abrp,
          weeklyCurve,
        },
      });
    }

    if (url.pathname.startsWith('/api/v1/trips/') && !isRecalculatePath) {
      const tripId = decodeURIComponent(url.pathname.slice('/api/v1/trips/'.length)).trim();
      if (!tripId) {
        return jsonResponse({ error: 'Yolculuk kimliği eksik.' }, 400);
      }
      const trip = await getStoredTripById(env.DB, tripId);
      if (!trip) {
        return jsonResponse({ error: 'Yolculuk kaydı bulunamadı.' }, 404);
      }
      // Strictly exclude the selected evaluation trip when computing calibration distribution!
      const distribution = await getCalibrationDistributionForTrip(
        env.DB,
        trip.sourceKey,
        trip.id
      );
      return jsonResponse({
        trip,
        distribution:
          trip.efficiencyScore !== null && trip.scoringMethod !== null
            ? distribution
            : {
                ...distribution,
                supportedMethod: null,
                normalJustified: false,
              },
      });
    }

    if (url.pathname === '/api/v1/status') {
      const nowMs = Date.now();
      const countRow = await env.DB.prepare('SELECT COUNT(*) AS cnt FROM trips').first<{
        cnt: number;
      }>();
      const poller = await env.DB.prepare(
        `SELECT * FROM poller_state ORDER BY updated_at_ms DESC LIMIT 1`
      ).first<Record<string, unknown>>();
      const latestVehicle = poller ? parseLatestSnapshot(poller.latest_snapshot_json) : null;
      const providerKind =
        (env.TELEMETRY_PROVIDER ?? 'synthetic').toLowerCase() === 'live' ? 'live' : 'synthetic';
      const liveConfig = await inspectLiveConfig(env.DB, env);
      const driveWatch = computeDriveWatchStatus(poller, latestVehicle, nowMs);
      const abrp = await inspectAbrpStatus(env.DB, env);
      const weeklyCurve = await getWeeklyCurveStatus(
        env.DB,
        poller && typeof poller.id === 'string' ? poller.id : null,
        nowMs
      ).catch(() => null);
      return jsonResponse({
        providerKind,
        configSource: providerKind === 'live' ? liveConfig.configSource : 'synthetic',
        maskedVin: providerKind === 'live' ? liveConfig.maskedVin : null,
        liveSecretsConfigured: providerKind === 'live' ? liveConfig.configured : true,
        missingSecrets: providerKind === 'live' ? liveConfig.missingSecrets : [],
        drivingState: poller ? String(poller.driving_state) : 'UNKNOWN',
        nextPollAtMs: poller ? Number(poller.next_poll_at_ms) : null,
        totalTrips: countRow ? Number(countRow.cnt) : 0,
        modelVersion: CONSUMPTION_MODEL_VERSION,
        driveWatch,
        abrp,
        weeklyCurve,
      });
    }

    if (url.pathname === '/api/v1/costs' && request.method === 'GET') {
      const rawDays = (url.searchParams.get('days') ?? '30').trim().toLowerCase();
      const days =
        rawDays === 'all' ? 3650 : Number.isFinite(Number(rawDays)) ? Number(rawDays) : 30;
      const overview = await getCostOverview(env.DB, days, Date.now());
      return jsonResponse(overview);
    }

    if (isRecalculatePath && request.method === 'POST') {
      try {
        const body = await readBoundedRequestJson(request).catch(() => ({} as Record<string, unknown>));
        const sourceKey =
          typeof body.sourceKey === 'string' && body.sourceKey.trim().length > 0
            ? body.sourceKey.trim()
            : undefined;
        const summary = await recalculateHistoricalTrips(env.DB, {
          sourceKey,
          nowMs: Date.now(),
        });
        return jsonResponse({ ok: true, summary });
      } catch (err) {
        return jsonResponse(
          { error: err instanceof Error ? err.message : 'Geçmiş sürüşler yeniden hesaplanamadı.' },
          500
        );
      }
    }

    if (isInvoicesPath && request.method === 'POST') {
      try {
        const body = await readBoundedRequestJson(request, MAX_INVOICE_BODY_BYTES);
        const result = await ingestInvoicesPayload(env.DB, body, Date.now());
        if (
          result.totalProcessed === 0 &&
          result.anchorsUpserted === 0 &&
          !result.emptyValidReport
        ) {
          return jsonResponse(
            {
              error: 'Geçerli fatura veya kilometre kaydı bulunamadı. JSON biçimini kontrol edin.',
              result,
            },
            400
          );
        }
        return jsonResponse({ ok: true, result });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse({ error: 'Faturalar kaydedilirken hata oluştu.' }, 500);
      }
    }

    if (isInvoiceItemPath && request.method === 'PUT') {
      const invoiceId = decodeURIComponent(url.pathname.slice('/api/v1/invoices/'.length)).trim();
      if (!invoiceId) {
        return jsonResponse({ error: 'Fatura kimliği eksik.' }, 400);
      }
      try {
        const body = await readBoundedRequestJson(request, MAX_INVOICE_BODY_BYTES);
        const updated = await updateInvoiceById(env.DB, invoiceId, body, Date.now());
        if (!updated) {
          return jsonResponse({ error: 'Fatura kaydı bulunamadı.' }, 404);
        }
        return jsonResponse({ ok: true, invoice: updated });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse({ error: 'Fatura güncellenirken hata oluştu.' }, 500);
      }
    }

    if (isInvoiceItemPath && request.method === 'DELETE') {
      const invoiceId = decodeURIComponent(url.pathname.slice('/api/v1/invoices/'.length)).trim();
      if (!invoiceId) {
        return jsonResponse({ error: 'Fatura kimliği eksik.' }, 400);
      }
      const deleted = await deleteInvoiceById(env.DB, invoiceId);
      if (!deleted) {
        return jsonResponse({ error: 'Fatura kaydı bulunamadı.' }, 404);
      }
      return jsonResponse({ ok: true, deletedId: invoiceId });
    }

    if (isCostSettingsPath && request.method === 'POST') {
      try {
        const body = await readBoundedRequestJson(request);
        const patch = {
          homeChargingEnabled:
            typeof body.homeChargingEnabled === 'boolean' ? body.homeChargingEnabled : undefined,
          homeTariffTryPerKwh:
            typeof body.homeTariffTryPerKwh === 'number' && Number.isFinite(body.homeTariffTryPerKwh)
              ? body.homeTariffTryPerKwh
              : undefined,
          homeAcLossPct:
            typeof body.homeAcLossPct === 'number' && Number.isFinite(body.homeAcLossPct)
              ? body.homeAcLossPct
              : undefined,
          homeLat:
            body.homeLat === null
              ? null
              : typeof body.homeLat === 'number' && Number.isFinite(body.homeLat)
                ? body.homeLat
                : undefined,
          homeLon:
            body.homeLon === null
              ? null
              : typeof body.homeLon === 'number' && Number.isFinite(body.homeLon)
                ? body.homeLon
                : undefined,
          homeRadiusM:
            typeof body.homeRadiusM === 'number' && Number.isFinite(body.homeRadiusM)
              ? body.homeRadiusM
              : undefined,
          fallbackTryPerKwh:
            typeof body.fallbackTryPerKwh === 'number' && Number.isFinite(body.fallbackTryPerKwh)
              ? body.fallbackTryPerKwh
              : undefined,
          includeGiftCards:
            typeof body.includeGiftCards === 'boolean' ? body.includeGiftCards : undefined,
          includeIdleFees:
            typeof body.includeIdleFees === 'boolean' ? body.includeIdleFees : undefined,
        };
        const settings = await saveCostSettings(env.DB, patch, Date.now());
        return jsonResponse({ ok: true, settings });
      } catch (err) {
        if (err instanceof ToggCloudHttpError) {
          return jsonResponse(
            { error: err.message, code: err.code },
            mapConfigErrorStatus(err)
          );
        }
        return jsonResponse({ error: 'Maliyet ayarları kaydedilemedi.' }, 500);
      }
    }

    return jsonResponse({ error: 'Bilinmeyen API yolu.' }, 404);
  }

  if (env.ASSETS) {
    return env.ASSETS.fetch(request);
  }

  return new Response('Statik kontrol paneli varlıkları bulunamadı.', { status: 404 });
}

export async function handleScheduled(
  controller: ScheduledController,
  env: Env,
  providerOverride?: TelemetryProvider,
  fetchFn?: typeof fetch
): Promise<void> {
  const provider = providerOverride ?? (await resolveTelemetryProviderAsync(env, fetchFn));
  const timeoutMs = Number(env.POLL_TIMEOUT_MS ?? '8000');
  await runScheduledPollTick(env.DB, provider, {
    nowMs: controller.scheduledTime || Date.now(),
    timeoutMs: Number.isFinite(timeoutMs) ? timeoutMs : 8_000,
    env,
    fetchFn,
  });
}

export default {
  fetch(request: Request, env: Env, _ctx?: ExecutionContextLike): Promise<Response> {
    return handleFetch(request, env);
  },
  scheduled(controller: ScheduledController, env: Env, ctx?: ExecutionContextLike): void {
    const work = handleScheduled(controller, env);
    if (ctx) {
      ctx.waitUntil(work);
    }
  },
};
