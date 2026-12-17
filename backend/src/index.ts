import type { Env, TelemetryProvider, VehicleQuickSnapshot } from './types.ts';
import { D1SyntheticTelemetryProvider } from './providers/synthetic-fixtures.ts';
import {
  LiveToggCloudTelemetryProvider,
  inspectLiveSecrets,
} from './providers/live-telemetry-provider.ts';
import {
  getCalibrationDistributionForTrip,
  getStoredTripById,
  listStoredTrips,
  runScheduledPollTick,
} from './polling/polling-engine.ts';
import { CONSUMPTION_MODEL_VERSION } from './model/consumption-model.ts';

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

export async function handleFetch(request: Request, env: Env): Promise<Response> {
  const url = new URL(request.url);

  if (url.pathname.startsWith('/api/')) {
    if (request.method !== 'GET') {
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

    if (url.pathname === '/api/v1/trips') {
      const rawLimit = Number(url.searchParams.get('limit') ?? '50');
      const limit = Number.isFinite(rawLimit) ? rawLimit : 50;
      const trips = await listStoredTrips(env.DB, limit);
      const poller = await env.DB.prepare(
        `SELECT id, driving_state, next_poll_at_ms, last_vehicle_measured_at_ms,
                last_success_receipt_at_ms, consecutive_failures, last_error_code,
                latest_snapshot_json
         FROM poller_state
         ORDER BY updated_at_ms DESC LIMIT 1`
      ).first<Record<string, unknown>>();

      const providerKind =
        (env.TELEMETRY_PROVIDER ?? 'synthetic').toLowerCase() === 'live' ? 'live' : 'synthetic';
      const liveSecrets = inspectLiveSecrets(env);
      const latestVehicle = poller ? parseLatestSnapshot(poller.latest_snapshot_json) : null;

      return jsonResponse({
        trips,
        status: {
          providerKind,
          liveSecretsConfigured: providerKind === 'live' ? liveSecrets.configured : true,
          missingSecrets: providerKind === 'live' ? liveSecrets.missingSecrets : [],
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
        },
      });
    }

    if (url.pathname.startsWith('/api/v1/trips/')) {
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
      const countRow = await env.DB.prepare('SELECT COUNT(*) AS cnt FROM trips').first<{
        cnt: number;
      }>();
      const providerKind =
        (env.TELEMETRY_PROVIDER ?? 'synthetic').toLowerCase() === 'live' ? 'live' : 'synthetic';
      const liveSecrets = inspectLiveSecrets(env);
      return jsonResponse({
        providerKind,
        liveSecretsConfigured: providerKind === 'live' ? liveSecrets.configured : true,
        missingSecrets: providerKind === 'live' ? liveSecrets.missingSecrets : [],
        totalTrips: countRow ? Number(countRow.cnt) : 0,
        modelVersion: CONSUMPTION_MODEL_VERSION,
      });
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
  providerOverride?: TelemetryProvider
): Promise<void> {
  const provider = providerOverride ?? resolveTelemetryProvider(env);
  const timeoutMs = Number(env.POLL_TIMEOUT_MS ?? '8000');
  await runScheduledPollTick(env.DB, provider, {
    nowMs: controller.scheduledTime || Date.now(),
    timeoutMs: Number.isFinite(timeoutMs) ? timeoutMs : 8_000,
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
