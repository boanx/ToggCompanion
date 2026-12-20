import type {
  D1Database,
  Env,
  PollRequestOptions,
  TelemetryProvider,
  TelemetrySample,
} from '../types.ts';
import { parseToggVehicleInfoSample } from './togg-cloud-parser.ts';

export const TOGG_TOKEN_ENDPOINT =
  'https://toggid.togg.cloud/auth/realms/toggid/protocol/openid-connect/token';
export const TOGG_AUTH_CLIENT_ID = 'super-app';
export const TOGG_AUTH_SCOPES = 'openid profile email phone roles offline_access';
export const DEFAULT_TOGG_VEHICLE_INFO_ENDPOINT =
  'https://tva-api.togg.cloud/info/api/v2/VehicleInfo';
const DEMO_VIN = 'NL1CFB0P800100522';
const MAX_RESPONSE_BYTES = 262_144;
const TOKEN_REFRESH_MARGIN_MS = 60_000;

export class LiveProviderUnverifiedError extends Error {
  readonly code = 'LIVE_PROVIDER_UNVERIFIED';
  readonly missingRequirements: readonly string[];

  constructor() {
    const missing = [
      'Resmi ve belgelenmiş sunucu-tarafı salt okunur Togg OAuth istemcisi / servis kimliği (telefonun super-app PKCE oturumu sunucuya aktarılamaz).',
      'Tek bir tamamlanmış yolculuğu tekil kimlik (tripId) veya kesin bitiş zamanı (endedAt) ile döndüren doğrulanmış sunucu uç noktası (myTrip birikimli kullanıcı sayacıdır).',
      'Sürüş içi anlık manuel klima açık/kapalı durumu, Otomatik (Auto) mod bayrağı ve gerçek fan kademesi (fanSpeed) telemetri alanları (HvacInfo gRPC şemasında yalnız activate ve main_temperature doğrulanmıştır).',
    ];
    super(
      'Canlı araç veri kaynağı etkinleştirilemedi: doğrulanmamış uç nokta, kimlik bilgisi veya telemetri alanı uydurulmaz. Eksikler: ' +
        missing.join(' ')
    );
    this.name = 'LiveProviderUnverifiedError';
    this.missingRequirements = missing;
  }
}

export class UnconfiguredLiveTelemetryProvider implements TelemetryProvider {
  readonly sourceKey = 'live-unverified';
  readonly providerKind = 'live' as const;

  async pollSample(_options: PollRequestOptions): Promise<TelemetrySample> {
    throw new LiveProviderUnverifiedError();
  }
}

export class LiveSecretsMissingError extends Error {
  readonly code = 'LIVE_SECRETS_MISSING';
  readonly missingSecrets: readonly string[];

  constructor(missingSecrets: readonly string[]) {
    super(
      `Canlı Togg Cloud yoklaması için eksik Cloudflare Worker Secrets: ${missingSecrets.join(', ')}.`
    );
    this.name = 'LIVE_SECRETS_MISSING';
    this.missingSecrets = missingSecrets;
  }
}

export class ToggCloudHttpError extends Error {
  readonly code: string;
  readonly httpStatus: number;

  constructor(code: string, httpStatus: number, message: string) {
    super(message);
    this.name = code;
    this.code = code;
    this.httpStatus = httpStatus;
  }
}

export interface StoredLiveVehicleConfig {
  vin: string;
  ownerId: string;
  refreshToken: string;
  updatedAtMs: number;
}

export interface LiveSecretsInspection {
  configured: boolean;
  missingSecrets: string[];
  hasOwnerId: boolean;
}

export interface LiveConfigInspection extends LiveSecretsInspection {
  configSource: 'app' | 'env' | 'none';
  maskedVin: string | null;
}

export function isValidLiveVin(rawVin: string | undefined): boolean {
  const vin = (rawVin ?? '').trim().toUpperCase();
  return vin.length === 17 && vin !== DEMO_VIN && /^[A-HJ-NPR-Z0-9]{17}$/.test(vin);
}

export function maskVin(rawVin: string | undefined): string | null {
  const vin = (rawVin ?? '').trim().toUpperCase();
  if (!isValidLiveVin(vin)) {
    return null;
  }
  return `${vin.slice(0, 3)}••••••••••${vin.slice(13)}`;
}

export async function loadStoredLiveConfig(
  db: D1Database
): Promise<StoredLiveVehicleConfig | null> {
  try {
    const row = await db
      .prepare(
        'SELECT vin, owner_id, refresh_token, updated_at_ms FROM live_vehicle_config WHERE id = 1'
      )
      .first<{
        vin: unknown;
        owner_id: unknown;
        refresh_token: unknown;
        updated_at_ms: unknown;
      }>();
    if (!row) return null;
    const vin = typeof row.vin === 'string' ? row.vin.trim().toUpperCase() : '';
    const ownerId = typeof row.owner_id === 'string' ? row.owner_id.trim() : '';
    const refreshToken = typeof row.refresh_token === 'string' ? row.refresh_token.trim() : '';
    const updatedAtMs = Number(row.updated_at_ms ?? 0);
    if (!isValidLiveVin(vin) || refreshToken.length === 0) {
      return null;
    }
    return {
      vin,
      ownerId,
      refreshToken,
      updatedAtMs: Number.isFinite(updatedAtMs) ? updatedAtMs : 0,
    };
  } catch {
    // Gracefully handle older test DBs before migration 0004 is applied.
    return null;
  }
}

export function inspectLiveSecrets(env: Partial<Env>): LiveSecretsInspection {
  const missing: string[] = [];
  if (!isValidLiveVin(env.TOGG_VIN)) {
    missing.push('TOGG_VIN');
  }

  const hasRefresh = (env.TOGG_REFRESH_TOKEN ?? '').trim().length > 0;
  const hasAccess = (env.TOGG_ACCESS_TOKEN ?? '').trim().length > 0;
  const hasPassword =
    (env.TOGG_USERNAME ?? '').trim().length > 0 && (env.TOGG_PASSWORD ?? '').trim().length > 0;

  if (!hasRefresh && !hasAccess && !hasPassword) {
    missing.push('TOGG_REFRESH_TOKEN');
  }

  return {
    configured: missing.length === 0,
    missingSecrets: missing,
    hasOwnerId: (env.TOGG_OWNER_ID ?? '').trim().length > 0,
  };
}

export async function inspectLiveConfig(
  db: D1Database,
  env: Partial<Env>
): Promise<LiveConfigInspection> {
  const stored = await loadStoredLiveConfig(db);
  if (stored) {
    return {
      configured: true,
      missingSecrets: [],
      hasOwnerId: stored.ownerId.length > 0,
      configSource: 'app',
      maskedVin: maskVin(stored.vin),
    };
  }
  const envCheck = inspectLiveSecrets(env);
  return {
    ...envCheck,
    configSource: envCheck.configured ? 'env' : 'none',
    maskedVin: envCheck.configured ? maskVin(env.TOGG_VIN) : null,
  };
}

function deriveNonReversibleVehicleSourceKey(rawVin: string | undefined): string {
  const normalized = (rawVin ?? '').trim().toUpperCase();
  if (!normalized || normalized === DEMO_VIN) {
    return 'togg-live-unconfigured';
  }
  // Dual independent 32-bit FNV-1a digests keep sourceKey deterministic and synchronous
  // without exposing the raw 17-character VIN in /api/v1/trips responses or logs.
  let h1 = 0x811c9dc5;
  let h2 = 0x9e3779b9;
  for (let i = 0; i < normalized.length; i++) {
    const ch = normalized.charCodeAt(i);
    h1 ^= ch;
    h1 = Math.imul(h1, 0x01000193) >>> 0;
    h2 ^= ch + (i * 31);
    h2 = Math.imul(h2, 0x85ebca6b) >>> 0;
  }
  return `togg-live-${h1.toString(16).padStart(8, '0')}${h2.toString(16).padStart(8, '0')}`;
}

async function sha256Hex(input: string): Promise<string> {
  const bytes = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

function decodeJwtExpMs(token: string): number | null {
  try {
    const parts = token.split('.');
    if (parts.length !== 3) return null;
    const b64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
    const pad = b64.length % 4 === 0 ? '' : '='.repeat(4 - (b64.length % 4));
    const jsonStr = atob(b64 + pad);
    const claims = JSON.parse(jsonStr) as { exp?: unknown };
    if (typeof claims.exp === 'number' && Number.isFinite(claims.exp) && claims.exp > 0) {
      return Math.round(claims.exp * 1000);
    }
    return null;
  } catch {
    return null;
  }
}

async function readBoundedText(response: Response, maxBytes = MAX_RESPONSE_BYTES): Promise<string> {
  if (!response.body) {
    const text = await response.text();
    if (new TextEncoder().encode(text).byteLength > maxBytes) {
      throw new ToggCloudHttpError(
        'TOGG_RESPONSE_TOO_LARGE',
        response.status,
        'Togg sunucu yanıtı izin verilen boyut sınırını aştı.'
      );
    }
    return text;
  }

  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let totalBytes = 0;

  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value) {
        totalBytes += value.byteLength;
        if (totalBytes > maxBytes) {
          await reader.cancel();
          throw new ToggCloudHttpError(
            'TOGG_RESPONSE_TOO_LARGE',
            response.status,
            'Togg sunucu yanıtı izin verilen boyut sınırını aştı.'
          );
        }
        chunks.push(value);
      }
    }
  } finally {
    reader.releaseLock();
  }

  const combined = new Uint8Array(totalBytes);
  let offset = 0;
  for (const chunk of chunks) {
    combined.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return new TextDecoder('utf-8').decode(combined);
}

function isVinPermissionDenial(body: string): boolean {
  const lower = body.toLowerCase();
  return (
    lower.includes('permission') ||
    lower.includes('access') ||
    lower.includes('yetki') ||
    lower.includes('unauthorized resource') ||
    lower.includes("don't have permission")
  );
}

interface OAuthCacheRow {
  source_key: string;
  seed_fingerprint: string;
  access_token: string;
  refresh_token: string | null;
  access_expires_at_ms: number;
  updated_at_ms: number;
}

interface TokenGrantResult {
  accessToken: string;
  refreshToken: string | null;
  accessExpiresAtMs: number;
}

/**
 * Strictly read-only Togg Cloud TelemetryProvider backed by in-app provisioned D1 config
 * (preferred) or Cloudflare Worker Secrets, plus D1 OAuth refresh-token rotation caching.
 * Never sends vehicle commands or logs secrets.
 */
export class LiveToggCloudTelemetryProvider implements TelemetryProvider {
  readonly sourceKey: string;
  readonly providerKind = 'live' as const;

  private readonly db: D1Database;
  private readonly env: Partial<Env>;
  private readonly fetchFn: typeof fetch;
  private readonly storedConfig: StoredLiveVehicleConfig | null;

  constructor(
    db: D1Database,
    env: Partial<Env>,
    fetchFn?: typeof fetch,
    storedConfig?: StoredLiveVehicleConfig | null
  ) {
    this.db = db;
    this.env = env;
    this.fetchFn = fetchFn ?? globalThis.fetch.bind(globalThis);
    this.storedConfig = storedConfig ?? null;
    const vin = this.getEffectiveVin();
    this.sourceKey = deriveNonReversibleVehicleSourceKey(vin);
  }

  static async create(
    db: D1Database,
    env: Partial<Env>,
    fetchFn?: typeof fetch
  ): Promise<LiveToggCloudTelemetryProvider> {
    const storedConfig = await loadStoredLiveConfig(db);
    return new LiveToggCloudTelemetryProvider(db, env, fetchFn, storedConfig);
  }

  private getEffectiveVin(): string {
    if (this.storedConfig && isValidLiveVin(this.storedConfig.vin)) {
      return this.storedConfig.vin.trim().toUpperCase();
    }
    return (this.env.TOGG_VIN ?? '').trim().toUpperCase();
  }

  private getEffectiveOwnerId(): string {
    if (this.storedConfig) {
      return this.storedConfig.ownerId.trim();
    }
    return (this.env.TOGG_OWNER_ID ?? '').trim();
  }

  private getEffectiveRefreshToken(): string {
    if (this.storedConfig && this.storedConfig.refreshToken.trim().length > 0) {
      return this.storedConfig.refreshToken.trim();
    }
    return (this.env.TOGG_REFRESH_TOKEN ?? '').trim();
  }

  async pollSample(options: PollRequestOptions): Promise<TelemetrySample> {
    const vin = this.getEffectiveVin();
    const ownerId = this.getEffectiveOwnerId();
    const usingStored = this.storedConfig !== null;
    if (!usingStored) {
      const check = inspectLiveSecrets(this.env);
      if (!check.configured) {
        throw new LiveSecretsMissingError(check.missingSecrets);
      }
    } else if (!isValidLiveVin(vin) || this.getEffectiveRefreshToken().length === 0) {
      throw new LiveSecretsMissingError(['TOGG_VIN', 'TOGG_REFRESH_TOKEN']);
    }

    const baseEndpoint = this.resolveBaseEndpoint();

    const session = await this.getOrRefreshToken(options.nowMs, options.signal, false);
    const primaryUrl = this.buildVehicleInfoUrl(baseEndpoint, vin, ownerId, ownerId.length > 0);

    let res = await this.executeReadOnlyGet(primaryUrl, session.accessToken, options.signal);
    let body = await readBoundedText(res);

    // On HTTP 401 token expiry (NOT a VIN permission denial), refresh once and retry
    if (res.status === 401 && !isVinPermissionDenial(body)) {
      const refreshed = await this.getOrRefreshToken(options.nowMs, options.signal, true);
      res = await this.executeReadOnlyGet(primaryUrl, refreshed.accessToken, options.signal);
      body = await readBoundedText(res);
    }

    // Fallback to FriendVehicleInfo if ownerId was provided and primary endpoint was tried
    if ((res.status === 404 || (res.status === 401 && isVinPermissionDenial(body))) && ownerId.length > 0 && !primaryUrl.includes('/FriendVehicleInfo')) {
      const friendUrl = this.buildVehicleInfoUrl(baseEndpoint, vin, ownerId, true);
      res = await this.executeReadOnlyGet(friendUrl, session.accessToken, options.signal);
      body = await readBoundedText(res);
    }

    if (res.status >= 200 && res.status < 300) {
      return parseToggVehicleInfoSample(body);
    }

    if (res.status === 401 && isVinPermissionDenial(body)) {
      throw new ToggCloudHttpError(
        'TOGG_VIN_PERMISSION_DENIED',
        401,
        'Togg hesabı tanımlanan şasi numarasına (VIN) erişim yetkisine sahip değil.'
      );
    }
    if (res.status === 401) {
      throw new ToggCloudHttpError(
        'TOGG_AUTH_EXPIRED',
        401,
        'Togg ID oturumu doğrulanamadı; TOGG_REFRESH_TOKEN yenilenmelidir.'
      );
    }
    if (res.status === 404) {
      throw new ToggCloudHttpError(
        'TOGG_VEHICLE_NOT_FOUND',
        404,
        'Tanımlanan şasi numarası (VIN) hesapta bulunamadı.'
      );
    }
    throw new ToggCloudHttpError(
      `TOGG_HTTP_${res.status}`,
      res.status,
      `Togg telemetri servisi HTTP ${res.status} yanıtı döndürdü.`
    );
  }

  private resolveBaseEndpoint(): string {
    const raw = (this.env.TOGG_API_ENDPOINT ?? DEFAULT_TOGG_VEHICLE_INFO_ENDPOINT).trim();
    const parsed = new URL(raw);
    if (parsed.protocol !== 'https:') {
      throw new ToggCloudHttpError(
        'TOGG_INVALID_ENDPOINT',
        0,
        'TOGG_API_ENDPOINT yalnızca HTTPS protokolü kullanabilir.'
      );
    }
    return parsed.toString();
  }

  private buildVehicleInfoUrl(
    baseEndpoint: string,
    vin: string,
    ownerId: string,
    useFriendEndpoint: boolean
  ): string {
    const endpoint = useFriendEndpoint
      ? baseEndpoint.replace('/VehicleInfo', '/FriendVehicleInfo')
      : baseEndpoint;
    const url = new URL(endpoint);
    if (useFriendEndpoint && ownerId) {
      url.searchParams.set('ownerId', ownerId);
    }
    url.searchParams.set('vin', vin);
    return url.toString();
  }

  private async executeReadOnlyGet(
    url: string,
    accessToken: string,
    signal?: AbortSignal
  ): Promise<Response> {
    return this.fetchFn(url, {
      method: 'GET',
      redirect: 'manual',
      signal,
      headers: {
        accept: 'application/json',
        'user-agent': 'Trumore Home Widget',
        'x-app-version': '661',
        authorization: `Bearer ${accessToken}`,
      },
    });
  }

  private async computeSeedFingerprint(): Promise<string> {
    if (this.storedConfig) {
      return sha256Hex(
        [
          'app',
          this.storedConfig.vin.trim().toUpperCase(),
          this.storedConfig.ownerId.trim(),
          String(this.storedConfig.updatedAtMs),
        ].join('|')
      );
    }
    const seedMaterial = [
      (this.env.TOGG_REFRESH_TOKEN ?? '').trim(),
      (this.env.TOGG_USERNAME ?? '').trim(),
      (this.env.TOGG_ACCESS_TOKEN ?? '').trim(),
    ].join('|');
    return sha256Hex(seedMaterial);
  }

  private async getOrRefreshToken(
    nowMs: number,
    signal: AbortSignal | undefined,
    forceRefresh: boolean
  ): Promise<TokenGrantResult> {
    const fingerprint = await this.computeSeedFingerprint();
    const cached = await this.db
      .prepare('SELECT * FROM oauth_session_cache WHERE source_key = ?')
      .bind(this.sourceKey)
      .first<OAuthCacheRow>();

    const cacheMatchesSeed = cached !== null && cached.seed_fingerprint === fingerprint;

    if (
      !forceRefresh &&
      cacheMatchesSeed &&
      cached.access_token.length > 0 &&
      Number(cached.access_expires_at_ms) > nowMs + TOKEN_REFRESH_MARGIN_MS
    ) {
      return {
        accessToken: cached.access_token,
        refreshToken: cached.refresh_token,
        accessExpiresAtMs: Number(cached.access_expires_at_ms),
      };
    }

    const activeRefreshToken =
      cacheMatchesSeed && cached.refresh_token && cached.refresh_token.trim().length > 0
        ? cached.refresh_token.trim()
        : this.getEffectiveRefreshToken();

    let grantResult: TokenGrantResult | null = null;
    let refreshError: unknown = null;

    if (activeRefreshToken.length > 0) {
      try {
        grantResult = await this.requestOAuthToken(
          new URLSearchParams({
            grant_type: 'refresh_token',
            client_id: TOGG_AUTH_CLIENT_ID,
            refresh_token: activeRefreshToken,
          }),
          nowMs,
          signal,
          activeRefreshToken
        );
      } catch (err) {
        refreshError = err;
      }
    }

    const username = this.storedConfig ? '' : (this.env.TOGG_USERNAME ?? '').trim();
    const password = this.storedConfig ? '' : (this.env.TOGG_PASSWORD ?? '').trim();
    if (!grantResult && username.length > 0 && password.length > 0) {
      grantResult = await this.requestOAuthToken(
        new URLSearchParams({
          grant_type: 'password',
          client_id: TOGG_AUTH_CLIENT_ID,
          scope: TOGG_AUTH_SCOPES,
          username,
          password,
        }),
        nowMs,
        signal,
        null
      );
    }

    const staticAccess = this.storedConfig ? '' : (this.env.TOGG_ACCESS_TOKEN ?? '').trim();
    if (!grantResult && !forceRefresh && staticAccess.length > 0) {
      const expMs = decodeJwtExpMs(staticAccess) ?? nowMs + 5 * 60_000;
      if (expMs <= nowMs) {
        throw new ToggCloudHttpError(
          'TOGG_AUTH_EXPIRED',
          401,
          'Statik TOGG_ACCESS_TOKEN süresi doldu.'
        );
      }
      grantResult = {
        accessToken: staticAccess,
        refreshToken: activeRefreshToken || null,
        accessExpiresAtMs: expMs,
      };
    }

    if (!grantResult) {
      if (refreshError instanceof Error) {
        throw refreshError;
      }
      throw new ToggCloudHttpError(
        'TOGG_AUTH_EXPIRED',
        401,
        'Togg ID erişim anahtarı yenilenemedi.'
      );
    }

    await this.db
      .prepare(
        `INSERT OR REPLACE INTO oauth_session_cache
           (source_key, seed_fingerprint, access_token, refresh_token, access_expires_at_ms, updated_at_ms)
         VALUES (?, ?, ?, ?, ?, ?)`
      )
      .bind(
        this.sourceKey,
        fingerprint,
        grantResult.accessToken,
        grantResult.refreshToken,
        grantResult.accessExpiresAtMs,
        nowMs
      )
      .run();

    // Keep live_vehicle_config synced with the rotated refresh token without changing updated_at_ms
    // so computeSeedFingerprint() remains stable across background token rotations.
    if (
      this.storedConfig &&
      grantResult.refreshToken &&
      grantResult.refreshToken !== this.storedConfig.refreshToken
    ) {
      try {
        await this.db
          .prepare('UPDATE live_vehicle_config SET refresh_token = ? WHERE id = 1 AND updated_at_ms = ?')
          .bind(grantResult.refreshToken, this.storedConfig.updatedAtMs)
          .run();
      } catch {
        // Non-fatal during pre-commit verification before row id=1 exists.
      }
    }

    return grantResult;
  }

  private async requestOAuthToken(
    params: URLSearchParams,
    nowMs: number,
    signal: AbortSignal | undefined,
    fallbackRefreshToken: string | null
  ): Promise<TokenGrantResult> {
    const res = await this.fetchFn(TOGG_TOKEN_ENDPOINT, {
      method: 'POST',
      redirect: 'manual',
      signal,
      headers: {
        'content-type': 'application/x-www-form-urlencoded',
        accept: 'application/json',
        'user-agent': 'Trumore/2.1.25 (Linux; Android 15; SM-S938B)',
      },
      body: params.toString(),
    });

    const text = await readBoundedText(res, 65_536);
    if (res.status < 200 || res.status >= 300) {
      throw new ToggCloudHttpError(
        res.status === 400 || res.status === 401 ? 'TOGG_AUTH_EXPIRED' : `TOGG_OAUTH_HTTP_${res.status}`,
        res.status,
        `Togg ID token yenileme başarısız (HTTP ${res.status}).`
      );
    }

    let parsed: Record<string, unknown>;
    try {
      parsed = JSON.parse(text) as Record<string, unknown>;
    } catch {
      throw new ToggCloudHttpError(
        'TOGG_OAUTH_INVALID_JSON',
        res.status,
        'Togg ID token yanıtı çözümlenemedi.'
      );
    }

    const accessToken = typeof parsed.access_token === 'string' ? parsed.access_token.trim() : '';
    if (!accessToken) {
      throw new ToggCloudHttpError(
        'TOGG_OAUTH_MISSING_TOKEN',
        res.status,
        'Togg ID yanıtında erişim anahtarı bulunamadı.'
      );
    }

    const nextRefresh =
      typeof parsed.refresh_token === 'string' && parsed.refresh_token.trim().length > 0
        ? parsed.refresh_token.trim()
        : fallbackRefreshToken;

    const expiresInSec =
      typeof parsed.expires_in === 'number' && Number.isFinite(parsed.expires_in) && parsed.expires_in > 0
        ? parsed.expires_in
        : null;
    const jwtExpMs = decodeJwtExpMs(accessToken);
    const accessExpiresAtMs =
      jwtExpMs ?? (expiresInSec !== null ? nowMs + expiresInSec * 1000 : nowMs + 5 * 60_000);

    return {
      accessToken,
      refreshToken: nextRefresh,
      accessExpiresAtMs,
    };
  }
}

export interface SaveLiveConfigResult {
  sourceKey: string;
  maskedVin: string;
  provider: LiveToggCloudTelemetryProvider;
  sample: TelemetrySample;
}

export async function saveAndVerifyLiveConfig(
  db: D1Database,
  env: Partial<Env>,
  input: { vin: string; ownerId?: string; refreshToken: string },
  nowMs: number,
  fetchFn?: typeof fetch
): Promise<SaveLiveConfigResult> {
  const vin = (input.vin ?? '').trim().toUpperCase();
  const ownerId = (input.ownerId ?? '').trim();
  const refreshToken = (input.refreshToken ?? '').trim();

  if (!isValidLiveVin(vin)) {
    throw new ToggCloudHttpError(
      'INVALID_VIN',
      400,
      '17 haneli geçerli bir araç şasi numarası (VIN) girin.'
    );
  }
  if (refreshToken.length < 20) {
    throw new ToggCloudHttpError(
      'INVALID_REFRESH_TOKEN',
      400,
      'Geçerli bir Togg ID oturum yenileme anahtarı gerekli.'
    );
  }

  const candidateConfig: StoredLiveVehicleConfig = {
    vin,
    ownerId,
    refreshToken,
    updatedAtMs: nowMs,
  };
  const candidateProvider = new LiveToggCloudTelemetryProvider(db, env, fetchFn, candidateConfig);

  // Verify credentials against Togg OAuth + VehicleInfo BEFORE overwriting any existing config row.
  const previousCache = await db
    .prepare('SELECT * FROM oauth_session_cache WHERE source_key = ?')
    .bind(candidateProvider.sourceKey)
    .first<OAuthCacheRow>();

  let sample: TelemetrySample;
  try {
    sample = await candidateProvider.pollSample({ nowMs, timeoutMs: 8_000 });
  } catch (err) {
    // Restore previous cache row if verification failed for the same VIN.
    if (previousCache) {
      await db
        .prepare(
          `INSERT OR REPLACE INTO oauth_session_cache
             (source_key, seed_fingerprint, access_token, refresh_token, access_expires_at_ms, updated_at_ms)
           VALUES (?, ?, ?, ?, ?, ?)`
        )
        .bind(
          previousCache.source_key,
          previousCache.seed_fingerprint,
          previousCache.access_token,
          previousCache.refresh_token,
          previousCache.access_expires_at_ms,
          previousCache.updated_at_ms
        )
        .run();
    } else {
      await db
        .prepare('DELETE FROM oauth_session_cache WHERE source_key = ?')
        .bind(candidateProvider.sourceKey)
        .run();
    }
    throw err;
  }

  const updatedCache = await db
    .prepare('SELECT refresh_token FROM oauth_session_cache WHERE source_key = ?')
    .bind(candidateProvider.sourceKey)
    .first<{ refresh_token: unknown }>();
  const persistedRefresh =
    updatedCache && typeof updatedCache.refresh_token === 'string' && updatedCache.refresh_token.trim().length > 0
      ? updatedCache.refresh_token.trim()
      : refreshToken;

  await db
    .prepare(
      `INSERT OR REPLACE INTO live_vehicle_config
         (id, vin, owner_id, refresh_token, updated_at_ms)
       VALUES (1, ?, ?, ?, ?)`
    )
    .bind(vin, ownerId, persistedRefresh, nowMs)
    .run();

  await db.prepare(`DELETE FROM poller_state WHERE id = 'togg-live-unconfigured'`).run();

  const verifiedConfig: StoredLiveVehicleConfig = {
    vin,
    ownerId,
    refreshToken: persistedRefresh,
    updatedAtMs: nowMs,
  };
  const verifiedProvider = new LiveToggCloudTelemetryProvider(db, env, fetchFn, verifiedConfig);

  return {
    sourceKey: verifiedProvider.sourceKey,
    maskedVin: maskVin(vin) ?? vin,
    provider: verifiedProvider,
    sample,
  };
}

export async function clearStoredLiveConfig(db: D1Database): Promise<void> {
  const existing = await loadStoredLiveConfig(db);
  if (existing) {
    const sourceKey = deriveNonReversibleVehicleSourceKey(existing.vin);
    await db.prepare('DELETE FROM oauth_session_cache WHERE source_key = ?').bind(sourceKey).run();
    await db.prepare('DELETE FROM live_vehicle_config WHERE id = 1').run();
  }
  await db.prepare(`DELETE FROM poller_state WHERE id = 'togg-live-unconfigured'`).run();
}
