import type {
  ActiveChargeState,
  ChargingInvoiceRecord,
  ChargingSessionRecord,
  CostEntryType,
  CostOverviewPayload,
  CostSettings,
  D1Database,
  DailyCostEntry,
  InvoiceIngestResult,
  ProviderCostSummary,
  TelemetrySample,
} from '../types.ts';
import { ToggCloudHttpError } from '../providers/live-telemetry-provider.ts';

const ISTANBUL_OFFSET_MS = 3 * 3600_000; // Turkey uses permanent UTC+3
const DAY_MS = 24 * 3600_000;
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
const DEFAULT_CONSUMPTION_KWH_PER_100KM = 18.5;
const DEFAULT_CAPACITY_KWH = 88.5;

export const DEFAULT_COST_SETTINGS: CostSettings = {
  homeChargingEnabled: false,
  homeTariffTryPerKwh: 2.59,
  homeAcLossPct: 10.0,
  homeLat: null,
  homeLon: null,
  homeRadiusM: 150.0,
  fallbackTryPerKwh: 9.5,
  includeGiftCards: true,
  includeIdleFees: true,
  updatedAtMs: 0,
};

export function toIstanbulDate(epochMs: number): string {
  const shifted = new Date(epochMs + ISTANBUL_OFFSET_MS);
  const y = shifted.getUTCFullYear();
  const m = String(shifted.getUTCMonth() + 1).padStart(2, '0');
  const d = String(shifted.getUTCDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

export function istanbulMiddayMs(dateStr: string): number {
  return Date.parse(`${dateStr}T09:00:00Z`); // 12:00 Europe/Istanbul
}

function parseDateUtcMs(dateStr: string): number {
  return Date.parse(`${dateStr}T00:00:00Z`);
}

function addDaysStr(dateStr: string, deltaDays: number): string {
  const ms = parseDateUtcMs(dateStr) + deltaDays * DAY_MS;
  return new Date(ms).toISOString().slice(0, 10);
}

function daysBetweenDates(startDate: string, endDate: string): number {
  return Math.round((parseDateUtcMs(endDate) - parseDateUtcMs(startDate)) / DAY_MS);
}

function isValidDateString(value: unknown): value is string {
  if (typeof value !== 'string') return false;
  const trimmed = value.trim();
  if (!DATE_RE.test(trimmed)) return false;
  const parsed = Date.parse(`${trimmed}T00:00:00Z`);
  if (!Number.isFinite(parsed)) return false;
  const check = new Date(parsed).toISOString().slice(0, 10);
  return check === trimmed;
}

function round(val: number, digits: number): number {
  const factor = 10 ** digits;
  return Math.round(val * factor) / factor;
}

function finiteOrNull(val: unknown): number | null {
  if (val === null || val === undefined || val === '') return null;
  const n = Number(val);
  return Number.isFinite(n) ? n : null;
}

function nonNegativeNumber(val: unknown, fallback = 0): number {
  const n = finiteOrNull(val);
  if (n === null || n < 0) return fallback;
  return n;
}

function normalizeEntryType(raw: unknown): CostEntryType {
  if (typeof raw !== 'string') return 'sarj';
  const v = raw.trim().toLowerCase();
  if (v === 'isgaliye' || v === 'idle' || v === 'idle_fee' || v === 'işgaliye') return 'isgaliye';
  if (v === 'hediye_karti' || v === 'hediye' || v === 'gift' || v === 'gift_card') return 'hediye_karti';
  if (v === 'ev_sarji' || v === 'ev' || v === 'home' || v === 'home_ac') return 'ev_sarji';
  return 'sarj';
}

function sanitizeText(raw: unknown, maxLen: number): string {
  if (typeof raw !== 'string') return '';
  return raw.replace(/[\u0000-\u001f\u007f]+/g, ' ').trim().slice(0, maxLen);
}

function haversineMeters(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const R = 6_371_000;
  const toRad = (deg: number) => (deg * Math.PI) / 180;
  const dLat = toRad(lat2 - lat1);
  const dLon = toRad(lon2 - lon1);
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

function makeInvoiceId(): string {
  const bytes = new Uint8Array(8);
  crypto.getRandomValues(bytes);
  return 'inv_' + Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

function makeSessionId(startedMs: number): string {
  const bytes = new Uint8Array(4);
  crypto.getRandomValues(bytes);
  return `chg_${Math.floor(startedMs / 1000)}_${Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')}`;
}

function buildDedupKey(
  provider: string,
  invoiceNo: string,
  chargedDate: string | null,
  kwh: number,
  totalTry: number,
  entryType: CostEntryType,
  explicitDedupKey?: string
): string {
  if (explicitDedupKey && explicitDedupKey.length >= 4) {
    return explicitDedupKey.slice(0, 160);
  }
  const provKey = provider.toLowerCase().trim();
  const invKey = invoiceNo.toUpperCase().trim();
  if (invKey.length > 0) {
    return `inv:${provKey}:${invKey}`.slice(0, 160);
  }
  return `auto:${chargedDate ?? 'none'}:${provKey}:${kwh.toFixed(3)}:${totalTry.toFixed(2)}:${entryType}`.slice(0, 160);
}

export async function getCostSettings(db: D1Database): Promise<CostSettings> {
  const row = await db
    .prepare('SELECT * FROM cost_settings WHERE id = 1 LIMIT 1')
    .first<Record<string, unknown>>();
  if (!row) return { ...DEFAULT_COST_SETTINGS };
  return {
    homeChargingEnabled: Number(row.home_charging_enabled ?? 0) === 1,
    homeTariffTryPerKwh: finiteOrNull(row.home_tariff_try_per_kwh) ?? DEFAULT_COST_SETTINGS.homeTariffTryPerKwh,
    homeAcLossPct: finiteOrNull(row.home_ac_loss_pct) ?? DEFAULT_COST_SETTINGS.homeAcLossPct,
    homeLat: finiteOrNull(row.home_lat),
    homeLon: finiteOrNull(row.home_lon),
    homeRadiusM: finiteOrNull(row.home_radius_m) ?? DEFAULT_COST_SETTINGS.homeRadiusM,
    fallbackTryPerKwh: finiteOrNull(row.fallback_try_per_kwh) ?? DEFAULT_COST_SETTINGS.fallbackTryPerKwh,
    includeGiftCards: Number(row.include_gift_cards ?? 1) === 1,
    includeIdleFees: Number(row.include_idle_fees ?? 1) === 1,
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

export async function saveCostSettings(
  db: D1Database,
  patch: Partial<CostSettings>,
  nowMs: number
): Promise<CostSettings> {
  const current = await getCostSettings(db);
  const clamp = (v: number, min: number, max: number) => Math.max(min, Math.min(max, v));

  const next: CostSettings = {
    homeChargingEnabled:
      typeof patch.homeChargingEnabled === 'boolean'
        ? patch.homeChargingEnabled
        : current.homeChargingEnabled,
    homeTariffTryPerKwh:
      typeof patch.homeTariffTryPerKwh === 'number' && Number.isFinite(patch.homeTariffTryPerKwh)
        ? round(clamp(patch.homeTariffTryPerKwh, 0, 100), 4)
        : current.homeTariffTryPerKwh,
    homeAcLossPct:
      typeof patch.homeAcLossPct === 'number' && Number.isFinite(patch.homeAcLossPct)
        ? round(clamp(patch.homeAcLossPct, 0, 40), 2)
        : current.homeAcLossPct,
    homeLat:
      patch.homeLat === null
        ? null
        : typeof patch.homeLat === 'number' && Number.isFinite(patch.homeLat) && patch.homeLat >= -90 && patch.homeLat <= 90
          ? patch.homeLat
          : current.homeLat,
    homeLon:
      patch.homeLon === null
        ? null
        : typeof patch.homeLon === 'number' && Number.isFinite(patch.homeLon) && patch.homeLon >= -180 && patch.homeLon <= 180
          ? patch.homeLon
          : current.homeLon,
    homeRadiusM:
      typeof patch.homeRadiusM === 'number' && Number.isFinite(patch.homeRadiusM)
        ? round(clamp(patch.homeRadiusM, 25, 2000), 1)
        : current.homeRadiusM,
    fallbackTryPerKwh:
      typeof patch.fallbackTryPerKwh === 'number' && Number.isFinite(patch.fallbackTryPerKwh)
        ? round(clamp(patch.fallbackTryPerKwh, 0.1, 100), 4)
        : current.fallbackTryPerKwh,
    includeGiftCards:
      typeof patch.includeGiftCards === 'boolean' ? patch.includeGiftCards : current.includeGiftCards,
    includeIdleFees:
      typeof patch.includeIdleFees === 'boolean' ? patch.includeIdleFees : current.includeIdleFees,
    updatedAtMs: nowMs,
  };

  await db
    .prepare(
      `INSERT INTO cost_settings (
         id, home_charging_enabled, home_tariff_try_per_kwh, home_ac_loss_pct,
         home_lat, home_lon, home_radius_m, fallback_try_per_kwh,
         include_gift_cards, include_idle_fees, updated_at_ms
       ) VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET
         home_charging_enabled = excluded.home_charging_enabled,
         home_tariff_try_per_kwh = excluded.home_tariff_try_per_kwh,
         home_ac_loss_pct = excluded.home_ac_loss_pct,
         home_lat = excluded.home_lat,
         home_lon = excluded.home_lon,
         home_radius_m = excluded.home_radius_m,
         fallback_try_per_kwh = excluded.fallback_try_per_kwh,
         include_gift_cards = excluded.include_gift_cards,
         include_idle_fees = excluded.include_idle_fees,
         updated_at_ms = excluded.updated_at_ms`
    )
    .bind(
      next.homeChargingEnabled ? 1 : 0,
      next.homeTariffTryPerKwh,
      next.homeAcLossPct,
      next.homeLat,
      next.homeLon,
      next.homeRadiusM,
      next.fallbackTryPerKwh,
      next.includeGiftCards ? 1 : 0,
      next.includeIdleFees ? 1 : 0,
      nowMs
    )
    .run();

  return next;
}

interface NormalizedInvoiceInput {
  dedupKey: string;
  invoiceNo: string;
  chargedDate: string | null;
  chargedAtMs: number | null;
  provider: string;
  entryType: CostEntryType;
  kwh: number;
  totalTry: number;
  unitPriceTry: number | null;
  pdfAvailable: boolean;
  sourceNote: string;
  odometerKm: number | null;
}

function normalizeInvoiceObject(
  raw: Record<string, unknown>,
  defaultType?: CostEntryType
): NormalizedInvoiceInput | null {
  const provider = sanitizeText(raw.saglayici ?? raw.provider, 120);
  if (!provider) return null;

  const entryType =
    raw.tur !== undefined || raw.entryType !== undefined
      ? normalizeEntryType(raw.tur ?? raw.entryType)
      : defaultType ?? 'sarj';

  let chargedDate: string | null = null;
  let chargedAtMs: number | null = null;
  const rawDate = raw.tarih ?? raw.chargedDate ?? raw.chargedAt;
  if (typeof rawDate === 'string' && rawDate.trim().length > 0) {
    const trimmed = rawDate.trim();
    if (isValidDateString(trimmed)) {
      chargedDate = trimmed;
      chargedAtMs = istanbulMiddayMs(trimmed);
    } else {
      const parsedMs = Date.parse(trimmed);
      if (Number.isFinite(parsedMs)) {
        chargedAtMs = parsedMs;
        chargedDate = toIstanbulDate(parsedMs);
      }
    }
  } else if (typeof rawDate === 'number' && Number.isFinite(rawDate)) {
    chargedAtMs = rawDate;
    chargedDate = toIstanbulDate(rawDate);
  }

  // Non-gift entries require a valid date.
  if (!chargedDate && entryType !== 'hediye_karti') {
    return null;
  }

  const kwh = round(nonNegativeNumber(raw.kwh, 0), 3);
  const totalTry = round(nonNegativeNumber(raw.tutar_tl ?? raw.totalTry, 0), 2);
  if (kwh <= 0 && totalTry <= 0) {
    return null;
  }

  const explicitUnit = finiteOrNull(raw.unitPriceTry ?? raw.birim_fiyat_tl);
  const unitPriceTry =
    explicitUnit !== null && explicitUnit > 0
      ? round(explicitUnit, 4)
      : kwh > 0 && totalTry > 0
        ? round(totalTry / kwh, 4)
        : null;

  const invoiceNo = sanitizeText(raw.fatura_no ?? raw.invoiceNo, 120);
  const explicitDedup = sanitizeText(raw.dedupKey, 160);
  const dedupKey = buildDedupKey(provider, invoiceNo, chargedDate, kwh, totalTry, entryType, explicitDedup);

  const pdfRaw = raw.pdf_mevcut ?? raw.pdfAvailable;
  const pdfAvailable = pdfRaw === true || pdfRaw === 1;
  const sourceNote = sanitizeText(raw.kaynak ?? raw.sourceNote ?? raw.source, 300);
  const odometerKm = finiteOrNull(raw.odometer_km ?? raw.odometerKm);

  return {
    dedupKey,
    invoiceNo,
    chargedDate,
    chargedAtMs,
    provider,
    entryType,
    kwh,
    totalTry,
    unitPriceTry,
    pdfAvailable,
    sourceNote,
    odometerKm: odometerKm !== null && odometerKm >= 0 ? round(odometerKm, 2) : null,
  };
}

async function resolveOdometerNearDate(
  db: D1Database,
  chargedDate: string | null,
  chargedAtMs: number | null
): Promise<number | null> {
  if (!chargedDate) return null;
  if (chargedAtMs !== null) {
    const windowMs = DAY_MS;
    const obs = await db
      .prepare(
        `SELECT odometer_km FROM telemetry_observations
         WHERE odometer_km IS NOT NULL
           AND vehicle_measured_at_ms BETWEEN ? AND ?
         ORDER BY ABS(vehicle_measured_at_ms - ?) ASC
         LIMIT 1`
      )
      .bind(chargedAtMs - windowMs, chargedAtMs + windowMs, chargedAtMs)
      .first<{ odometer_km: number }>();
    if (obs && Number.isFinite(Number(obs.odometer_km))) {
      return round(Number(obs.odometer_km), 2);
    }
  }
  const anchor = await db
    .prepare(
      `SELECT odometer_km FROM odometer_anchors
       WHERE anchor_date = ?
       LIMIT 1`
    )
    .bind(chargedDate)
    .first<{ odometer_km: number }>();
  if (anchor && Number.isFinite(Number(anchor.odometer_km))) {
    return round(Number(anchor.odometer_km), 2);
  }
  return null;
}

function isTempPaytrInvoiceNo(no: string): boolean {
  return /^P\d{15,}$/i.test(no.trim());
}

function extractReferencedPaytrNo(sourceNote: string): string | null {
  const m = sourceNote.match(/\b(P\d{15,})\b/i);
  return m ? m[1].toUpperCase() : null;
}

export async function ingestInvoicesPayload(
  db: D1Database,
  rawBody: Record<string, unknown>,
  nowMs: number
): Promise<InvoiceIngestResult> {
  if (Array.isArray(rawBody.files)) {
    const merged: InvoiceIngestResult = {
      inserted: 0,
      updated: 0,
      skipped: 0,
      totalProcessed: 0,
      anchorsUpserted: 0,
      matchedSessions: 0,
    };
    let sawEmptyValid = false;
    for (const fileEntry of rawBody.files) {
      if (!fileEntry || typeof fileEntry !== 'object' || Array.isArray(fileEntry)) {
        merged.skipped++;
        continue;
      }
      const sub = await ingestInvoicesPayload(db, fileEntry as Record<string, unknown>, nowMs);
      merged.inserted += sub.inserted;
      merged.updated += sub.updated;
      merged.skipped += sub.skipped;
      merged.totalProcessed += sub.totalProcessed;
      merged.anchorsUpserted += sub.anchorsUpserted;
      merged.matchedSessions += sub.matchedSessions;
      if (sub.emptyValidReport) sawEmptyValid = true;
    }
    if (merged.totalProcessed === 0 && merged.anchorsUpserted === 0 && sawEmptyValid) {
      merged.emptyValidReport = true;
    }
    return merged;
  }

  const candidates: NormalizedInvoiceInput[] = [];
  let skipped = 0;
  let anchorsUpserted = 0;

  const pushArray = (arr: unknown, defaultType?: CostEntryType) => {
    if (!Array.isArray(arr)) return;
    for (const item of arr) {
      if (!item || typeof item !== 'object' || Array.isArray(item)) {
        skipped++;
        continue;
      }
      const normalized = normalizeInvoiceObject(item as Record<string, unknown>, defaultType);
      if (!normalized) {
        skipped++;
      } else {
        candidates.push(normalized);
      }
    }
  };

  // Support weekly/daily Drive summary, generic batch { invoices: [...] }, or single-invoice object.
  const isSummaryFormat =
    Array.isArray(rawBody.sarj_kayitlari) ||
    Array.isArray(rawBody.hediye_kartlari) ||
    Array.isArray(rawBody.kilometre_gecmisi) ||
    (rawBody.gunluk_ozet !== undefined && typeof rawBody.gunluk_ozet === 'object') ||
    typeof rawBody.rapor_tarihi === 'string';
  const isBatch = Array.isArray(rawBody.invoices);

  if (isSummaryFormat) {
    pushArray(rawBody.sarj_kayitlari, 'sarj');
    pushArray(rawBody.hediye_kartlari, 'hediye_karti');
    if (Array.isArray(rawBody.kilometre_gecmisi)) {
      for (const item of rawBody.kilometre_gecmisi) {
        if (!item || typeof item !== 'object' || Array.isArray(item)) continue;
        const rec = item as Record<string, unknown>;
        const dateStr = typeof rec.tarih === 'string' ? rec.tarih.trim() : typeof rec.date === 'string' ? rec.date.trim() : '';
        const odo = finiteOrNull(rec.odometer_km ?? rec.odometerKm);
        if (!isValidDateString(dateStr) || odo === null || odo <= 0) continue;
        const source = sanitizeText(rec.kaynak ?? rec.source ?? 'import', 80) || 'import';
        await db
          .prepare(
            `INSERT INTO odometer_anchors (anchor_date, odometer_km, source, updated_at_ms)
             VALUES (?, ?, ?, ?)
             ON CONFLICT(anchor_date) DO UPDATE SET
               odometer_km = excluded.odometer_km,
               source = excluded.source,
               updated_at_ms = excluded.updated_at_ms`
          )
          .bind(dateStr, round(odo, 2), source, nowMs)
          .run();
        anchorsUpserted++;
      }
    }
  } else if (isBatch) {
    pushArray(rawBody.invoices);
  } else {
    const single = normalizeInvoiceObject(rawBody);
    if (single) candidates.push(single);
    else skipped++;
  }

  let inserted = 0;
  let updated = 0;
  let matchedSessions = 0;

  for (const inv of candidates) {
    let existing = await db
      .prepare('SELECT id, odometer_km FROM charging_invoices WHERE dedup_key = ? LIMIT 1')
      .bind(inv.dedupKey)
      .first<{ id: string; odometer_km: number | null }>();

    const invIsPaytr = isTempPaytrInvoiceNo(inv.invoiceNo);

    if (!existing && !invIsPaytr) {
      // Upgrade temporary PayTR row in-place when official e-Arsiv invoice arrives later.
      const refPaytr = extractReferencedPaytrNo(inv.sourceNote);
      if (refPaytr) {
        existing = await db
          .prepare(
            'SELECT id, odometer_km FROM charging_invoices WHERE UPPER(invoice_no) = ? LIMIT 1'
          )
          .bind(refPaytr)
          .first<{ id: string; odometer_km: number | null }>();
      }
      if (!existing && inv.chargedDate && inv.totalTry > 0) {
        existing = await db
          .prepare(
            `SELECT id, odometer_km FROM charging_invoices
             WHERE charged_date = ?
               AND LOWER(provider) = LOWER(?)
               AND invoice_no GLOB 'P[0-9]*'
               AND LENGTH(invoice_no) >= 16
               AND ABS(total_try - ?) <= 0.25
             LIMIT 1`
          )
          .bind(inv.chargedDate, inv.provider, inv.totalTry)
          .first<{ id: string; odometer_km: number | null }>();
      }
    } else if (!existing && invIsPaytr) {
      // Skip superseded temporary PayTR invoice if official e-Arsiv invoice is already stored.
      let superseded = await db
        .prepare(
          'SELECT id FROM charging_invoices WHERE INSTR(UPPER(source_note), UPPER(?)) > 0 LIMIT 1'
        )
        .bind(inv.invoiceNo)
        .first<{ id: string }>();
      if (!superseded && inv.chargedDate && inv.totalTry > 0) {
        superseded = await db
          .prepare(
            `SELECT id FROM charging_invoices
             WHERE charged_date = ?
               AND LOWER(provider) = LOWER(?)
               AND LENGTH(TRIM(invoice_no)) > 0
               AND NOT (invoice_no GLOB 'P[0-9]*' AND LENGTH(invoice_no) >= 16)
               AND ABS(total_try - ?) <= 0.25
             LIMIT 1`
          )
          .bind(inv.chargedDate, inv.provider, inv.totalTry)
          .first<{ id: string }>();
      }
      if (superseded) {
        skipped++;
        continue;
      }
    }

    const linkedOdo =
      inv.odometerKm ??
      existing?.odometer_km ??
      (await resolveOdometerNearDate(db, inv.chargedDate, inv.chargedAtMs));

    const invoiceId = existing?.id ?? makeInvoiceId();

    if (existing) {
      await db
        .prepare(
          `UPDATE charging_invoices
           SET dedup_key = ?,
               invoice_no = ?,
               charged_date = ?,
               charged_at_ms = ?,
               provider = ?,
               entry_type = ?,
               kwh = ?,
               total_try = ?,
               unit_price_try = ?,
               pdf_available = ?,
               source_note = ?,
               odometer_km = ?,
               updated_at_ms = ?
           WHERE id = ?`
        )
        .bind(
          inv.dedupKey,
          inv.invoiceNo,
          inv.chargedDate,
          inv.chargedAtMs,
          inv.provider,
          inv.entryType,
          inv.kwh,
          inv.totalTry,
          inv.unitPriceTry,
          inv.pdfAvailable ? 1 : 0,
          inv.sourceNote,
          linkedOdo,
          nowMs,
          invoiceId
        )
        .run();
      updated++;
    } else {
      await db
        .prepare(
          `INSERT INTO charging_invoices (
             id, dedup_key, invoice_no, charged_date, charged_at_ms, provider, entry_type,
             kwh, total_try, unit_price_try, pdf_available, source_note, odometer_km,
             created_at_ms, updated_at_ms
           ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
        )
        .bind(
          invoiceId,
          inv.dedupKey,
          inv.invoiceNo,
          inv.chargedDate,
          inv.chargedAtMs,
          inv.provider,
          inv.entryType,
          inv.kwh,
          inv.totalTry,
          inv.unitPriceTry,
          inv.pdfAvailable ? 1 : 0,
          inv.sourceNote,
          linkedOdo,
          nowMs,
          nowMs
        )
        .run();
      inserted++;
    }

    // Match an unmatched charging session on the same date if this is a charging invoice.
    if (inv.chargedDate && (inv.entryType === 'sarj' || inv.entryType === 'ev_sarji') && inv.kwh > 0) {
      const candidateSession = await db
        .prepare(
          `SELECT id FROM charging_sessions
           WHERE charged_date = ?
             AND matched_invoice_id IS NULL
           ORDER BY ABS(estimated_kwh - ?) ASC
           LIMIT 1`
        )
        .bind(inv.chargedDate, inv.kwh)
        .first<{ id: string }>();
      if (candidateSession) {
        await db
          .prepare('UPDATE charging_sessions SET matched_invoice_id = ? WHERE id = ?')
          .bind(invoiceId, candidateSession.id)
          .run();
        matchedSessions++;
      }
    }
  }

  const totalProcessed = inserted + updated;
  const emptyValidReport = isSummaryFormat && totalProcessed === 0 && anchorsUpserted === 0;

  return {
    inserted,
    updated,
    skipped,
    totalProcessed,
    anchorsUpserted,
    matchedSessions,
    ...(emptyValidReport ? { emptyValidReport: true } : {}),
  };
}

export async function updateInvoiceById(
  db: D1Database,
  invoiceId: string,
  rawBody: Record<string, unknown>,
  nowMs: number
): Promise<ChargingInvoiceRecord | null> {
  const existingRow = await db
    .prepare('SELECT * FROM charging_invoices WHERE id = ? LIMIT 1')
    .bind(invoiceId)
    .first<Record<string, unknown>>();
  if (!existingRow) return null;

  const existing = mapInvoiceRow(existingRow);
  const merged: Record<string, unknown> = {
    tarih: rawBody.tarih ?? rawBody.chargedDate ?? rawBody.chargedAt ?? existing.chargedDate,
    saglayici: rawBody.saglayici ?? rawBody.provider ?? existing.provider,
    tur: rawBody.tur ?? rawBody.entryType ?? existing.entryType,
    fatura_no: rawBody.fatura_no ?? rawBody.invoiceNo ?? existing.invoiceNo,
    kwh: rawBody.kwh !== undefined ? rawBody.kwh : existing.kwh,
    tutar_tl: rawBody.tutar_tl ?? rawBody.totalTry ?? existing.totalTry,
    kaynak: rawBody.kaynak ?? rawBody.sourceNote ?? rawBody.source ?? existing.sourceNote,
    pdf_mevcut: rawBody.pdf_mevcut ?? rawBody.pdfAvailable ?? existing.pdfAvailable,
    odometer_km: rawBody.odometer_km ?? rawBody.odometerKm ?? existing.odometerKm,
  };

  const normalized = normalizeInvoiceObject(merged, existing.entryType);
  if (!normalized) {
    throw new ToggCloudHttpError('INVALID_INVOICE', 400, 'Geçerli fatura bilgileri girin.');
  }

  let dedupKey = normalized.dedupKey;
  const collision = await db
    .prepare('SELECT id FROM charging_invoices WHERE dedup_key = ? AND id != ? LIMIT 1')
    .bind(dedupKey, invoiceId)
    .first<{ id: string }>();
  if (collision) {
    dedupKey = `${normalized.dedupKey}:${invoiceId}`.slice(0, 160);
  }

  const linkedOdo =
    normalized.odometerKm ??
    existing.odometerKm ??
    (await resolveOdometerNearDate(db, normalized.chargedDate, normalized.chargedAtMs));

  await db
    .prepare(
      `UPDATE charging_invoices
       SET dedup_key = ?,
           invoice_no = ?,
           charged_date = ?,
           charged_at_ms = ?,
           provider = ?,
           entry_type = ?,
           kwh = ?,
           total_try = ?,
           unit_price_try = ?,
           pdf_available = ?,
           source_note = ?,
           odometer_km = ?,
           updated_at_ms = ?
       WHERE id = ?`
    )
    .bind(
      dedupKey,
      normalized.invoiceNo,
      normalized.chargedDate,
      normalized.chargedAtMs,
      normalized.provider,
      normalized.entryType,
      normalized.kwh,
      normalized.totalTry,
      normalized.unitPriceTry,
      normalized.pdfAvailable ? 1 : 0,
      normalized.sourceNote,
      linkedOdo,
      nowMs,
      invoiceId
    )
    .run();

  const updatedRow = await db
    .prepare('SELECT * FROM charging_invoices WHERE id = ? LIMIT 1')
    .bind(invoiceId)
    .first<Record<string, unknown>>();
  return updatedRow ? mapInvoiceRow(updatedRow) : null;
}

export async function deleteInvoiceById(db: D1Database, invoiceId: string): Promise<boolean> {
  const existing = await db
    .prepare('SELECT id FROM charging_invoices WHERE id = ? LIMIT 1')
    .bind(invoiceId)
    .first<{ id: string }>();
  if (!existing) return false;

  await db
    .prepare('UPDATE charging_sessions SET matched_invoice_id = NULL WHERE matched_invoice_id = ?')
    .bind(invoiceId)
    .run();
  await db.prepare('DELETE FROM charging_invoices WHERE id = ?').bind(invoiceId).run();
  return true;
}

function parseActiveChargeState(raw: string | null | undefined): ActiveChargeState | null {
  if (!raw || raw.trim().length === 0) return null;
  try {
    const parsed = JSON.parse(raw) as ActiveChargeState;
    if (!parsed || !Number.isFinite(parsed.startedMeasuredAtMs)) return null;
    return parsed;
  } catch {
    return null;
  }
}

export async function trackChargingSessionSample(
  db: D1Database,
  sourceKey: string,
  activeChargeJson: string | null | undefined,
  sample: TelemetrySample,
  odometerKm: number | null,
  nowMs: number,
  prevContext?: { prevSoc?: number | null; prevOdoKm?: number | null }
): Promise<string | null> {
  const active = parseActiveChargeState(activeChargeJson);
  const soc = finiteOrNull(sample.batterySocRaw ?? sample.batterySoc);
  const energy = finiteOrNull(sample.batteryEnergyKwh);
  const capacity = finiteOrNull(sample.batteryCapacityKwh) ?? active?.capacityKwh ?? DEFAULT_CAPACITY_KWH;
  const powerKw = finiteOrNull(sample.chargePowerKw);

  if (sample.isCharging === true) {
    if (!active) {
      const started: ActiveChargeState = {
        startedMeasuredAtMs: sample.vehicleMeasuredAtMs,
        lastMeasuredAtMs: sample.vehicleMeasuredAtMs,
        socStart: soc,
        socLast: soc,
        energyStartKwh: energy,
        energyLastKwh: energy,
        capacityKwh: capacity,
        maxPowerKw: powerKw,
        odometerKm: odometerKm ?? finiteOrNull(sample.odometerKm),
        latitude: finiteOrNull(sample.latitude),
        longitude: finiteOrNull(sample.longitude),
      };
      return JSON.stringify(started);
    }

    const updated: ActiveChargeState = {
      ...active,
      lastMeasuredAtMs: Math.max(active.lastMeasuredAtMs, sample.vehicleMeasuredAtMs),
      socStart: active.socStart ?? soc,
      socLast: soc ?? active.socLast,
      energyStartKwh: active.energyStartKwh ?? energy,
      energyLastKwh: energy ?? active.energyLastKwh,
      capacityKwh: capacity,
      maxPowerKw:
        powerKw !== null
          ? active.maxPowerKw !== null
            ? Math.max(active.maxPowerKw, powerKw)
            : powerKw
          : active.maxPowerKw,
      odometerKm: odometerKm ?? finiteOrNull(sample.odometerKm) ?? active.odometerKm,
      latitude: active.latitude ?? finiteOrNull(sample.latitude),
      longitude: active.longitude ?? finiteOrNull(sample.longitude),
    };
    return JSON.stringify(updated);
  }

  let startedMs: number;
  let endMs: number;
  let socStart: number | null;
  let socEnd: number | null;
  let estimatedKwh: number;
  let deltaSoc: number;
  let maxPowerKw: number | null;
  let sessionOdoKm: number | null;
  let latitude: number | null;
  let longitude: number | null;

  if (active) {
    startedMs = active.startedMeasuredAtMs;
    endMs = Math.max(active.lastMeasuredAtMs, sample.vehicleMeasuredAtMs);
    socStart = active.socStart;
    socEnd = soc ?? active.socLast;
    deltaSoc = socStart !== null && socEnd !== null ? Math.max(0, socEnd - socStart) : 0;
    const energyDelta =
      active.energyStartKwh !== null && (energy ?? active.energyLastKwh) !== null
        ? Math.max(0, (energy ?? active.energyLastKwh ?? 0) - active.energyStartKwh)
        : 0;
    const cap = active.capacityKwh ?? DEFAULT_CAPACITY_KWH;
    estimatedKwh = round(energyDelta > 0.5 ? energyDelta : (deltaSoc / 100) * cap, 2);
    maxPowerKw = active.maxPowerKw;
    sessionOdoKm = odometerKm ?? active.odometerKm;
    latitude = active.latitude;
    longitude = active.longitude;
  } else {
    // Offline charging fallback: when telemetry uploads dropped while plugged in (e.g. garage),
    // detect a >= 6% SoC jump with <= 40 km odometer gain between consecutive fresh samples.
    const prevSoc = finiteOrNull(prevContext?.prevSoc);
    const prevOdoKm = finiteOrNull(prevContext?.prevOdoKm);
    const curOdoVal = odometerKm ?? finiteOrNull(sample.odometerKm);
    if (prevSoc === null || soc === null || soc - prevSoc < 6.0) {
      return null;
    }
    const odoGainKm =
      prevOdoKm !== null && curOdoVal !== null ? Math.max(0, curOdoVal - prevOdoKm) : 0;
    if (odoGainKm > 40) {
      return null;
    }
    startedMs = Math.max(0, sample.vehicleMeasuredAtMs - 60_000);
    endMs = sample.vehicleMeasuredAtMs;
    socStart = prevSoc;
    socEnd = soc;
    deltaSoc = soc - prevSoc;
    estimatedKwh = round((deltaSoc / 100) * capacity + odoGainKm * 0.2, 2);
    maxPowerKw = null;
    sessionOdoKm = curOdoVal;
    latitude = finiteOrNull(sample.latitude);
    longitude = finiteOrNull(sample.longitude);
  }

  if (deltaSoc >= 1.5 || estimatedKwh >= 1.0) {
    const chargedDate = toIstanbulDate(endMs);
    const settings = await getCostSettings(db);
    let isHome = false;
    if (settings.homeChargingEnabled) {
      if (
        settings.homeLat !== null &&
        settings.homeLon !== null &&
        latitude !== null &&
        longitude !== null
      ) {
        const distM = haversineMeters(
          latitude,
          longitude,
          settings.homeLat,
          settings.homeLon
        );
        isHome = distM <= settings.homeRadiusM;
      } else if (
        settings.homeLat === null &&
        maxPowerKw !== null &&
        maxPowerKw <= 22.5
      ) {
        isHome = true;
      }
    }

    let matchedInvoiceId: string | null = null;
    let estimatedCostTry: number | null = null;
    const sessionId = makeSessionId(startedMs);

    if (isHome && estimatedKwh > 0) {
      const billedKwh = round(estimatedKwh * (1 + settings.homeAcLossPct / 100), 3);
      estimatedCostTry = round(billedKwh * settings.homeTariffTryPerKwh, 2);
      const dedupKey = `home:${sourceKey}:${startedMs}`;
      await db
        .prepare(
          `INSERT OR IGNORE INTO charging_invoices (
             id, dedup_key, invoice_no, charged_date, charged_at_ms, provider, entry_type,
             kwh, total_try, unit_price_try, pdf_available, source_note, odometer_km,
             created_at_ms, updated_at_ms
           ) VALUES (?, ?, ?, ?, ?, 'Ev Şarjı (AC)', 'ev_sarji', ?, ?, ?, 0, ?, ?, ?, ?)`
        )
        .bind(
          makeInvoiceId(),
          dedupKey,
          '',
          chargedDate,
          endMs,
          billedKwh,
          estimatedCostTry,
          settings.homeTariffTryPerKwh,
          `Otomatik Ev AC (${socStart ?? '?'}% -> ${socEnd ?? '?'}%, %${settings.homeAcLossPct} kayıp)`,
          sessionOdoKm,
          nowMs,
          nowMs
        )
        .run();
      const createdInv = await db
        .prepare('SELECT id FROM charging_invoices WHERE dedup_key = ? LIMIT 1')
        .bind(dedupKey)
        .first<{ id: string }>();
      matchedInvoiceId = createdInv?.id ?? null;
    } else {
      const matched = await db
        .prepare(
          `SELECT id FROM charging_invoices
           WHERE charged_date = ?
             AND entry_type = 'sarj'
           ORDER BY ABS(kwh - ?) ASC
           LIMIT 1`
        )
        .bind(chargedDate, estimatedKwh)
        .first<{ id: string }>();
      matchedInvoiceId = matched?.id ?? null;
    }

    await db
      .prepare(
        `INSERT OR IGNORE INTO charging_sessions (
           id, source_key, started_measured_at_ms, ended_measured_at_ms, charged_date,
           odometer_km, soc_start, soc_end, estimated_kwh, max_power_kw,
           latitude, longitude, is_home, matched_invoice_id, estimated_cost_try, created_at_ms
         ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      )
      .bind(
        sessionId,
        sourceKey,
        startedMs,
        endMs,
        chargedDate,
        sessionOdoKm,
        socStart,
        socEnd,
        estimatedKwh,
        maxPowerKw,
        latitude,
        longitude,
        isHome ? 1 : 0,
        matchedInvoiceId,
        estimatedCostTry,
        nowMs
      )
      .run();
  }

  return null;
}

function mapInvoiceRow(row: Record<string, unknown>): ChargingInvoiceRecord {
  return {
    id: String(row.id),
    dedupKey: String(row.dedup_key),
    invoiceNo: String(row.invoice_no ?? ''),
    chargedDate: typeof row.charged_date === 'string' ? row.charged_date : null,
    chargedAtMs: finiteOrNull(row.charged_at_ms),
    provider: String(row.provider),
    entryType: normalizeEntryType(row.entry_type),
    kwh: Number(row.kwh ?? 0),
    totalTry: Number(row.total_try ?? 0),
    unitPriceTry: finiteOrNull(row.unit_price_try),
    pdfAvailable: Number(row.pdf_available ?? 0) === 1,
    sourceNote: String(row.source_note ?? ''),
    odometerKm: finiteOrNull(row.odometer_km),
    createdAtMs: Number(row.created_at_ms ?? 0),
    updatedAtMs: Number(row.updated_at_ms ?? 0),
  };
}

function mapSessionRow(row: Record<string, unknown>): ChargingSessionRecord {
  return {
    id: String(row.id),
    sourceKey: String(row.source_key),
    startedMeasuredAtMs: Number(row.started_measured_at_ms),
    endedMeasuredAtMs: Number(row.ended_measured_at_ms),
    chargedDate: String(row.charged_date),
    odometerKm: finiteOrNull(row.odometer_km),
    socStart: finiteOrNull(row.soc_start),
    socEnd: finiteOrNull(row.soc_end),
    estimatedKwh: Number(row.estimated_kwh ?? 0),
    maxPowerKw: finiteOrNull(row.max_power_kw),
    latitude: finiteOrNull(row.latitude),
    longitude: finiteOrNull(row.longitude),
    isHome: Number(row.is_home ?? 0) === 1,
    matchedInvoiceId: typeof row.matched_invoice_id === 'string' ? row.matched_invoice_id : null,
    estimatedCostTry: finiteOrNull(row.estimated_cost_try),
    createdAtMs: Number(row.created_at_ms ?? 0),
  };
}

export async function getCostOverview(
  db: D1Database,
  daysParam: number,
  nowMs: number
): Promise<CostOverviewPayload> {
  const days =
    Number.isFinite(daysParam) && daysParam > 0
      ? Math.min(3650, Math.round(daysParam))
      : 30;
  const settings = await getCostSettings(db);

  const [invRes, anchorRes, sessionRes, pollerRow, maxObsOdoRow, obsRes, tripRes] = await Promise.all([
    db
      .prepare(
        `SELECT * FROM charging_invoices
         ORDER BY COALESCE(charged_date, '0000-00-00') DESC, created_at_ms DESC`
      )
      .all<Record<string, unknown>>(),
    db
      .prepare('SELECT anchor_date, odometer_km, source FROM odometer_anchors ORDER BY anchor_date ASC')
      .all<{ anchor_date: string; odometer_km: number; source: string }>(),
    db
      .prepare(
        `SELECT * FROM charging_sessions
         ORDER BY ended_measured_at_ms DESC
         LIMIT 50`
      )
      .all<Record<string, unknown>>(),
    db
      .prepare(
        `SELECT last_odometer_km, last_vehicle_measured_at_ms FROM poller_state
         WHERE last_odometer_km IS NOT NULL
         ORDER BY updated_at_ms DESC
         LIMIT 1`
      )
      .first<{ last_odometer_km: number; last_vehicle_measured_at_ms: number | null }>(),
    db
      .prepare(
        `SELECT MAX(odometer_km) AS max_odo FROM telemetry_observations WHERE odometer_km IS NOT NULL`
      )
      .first<{ max_odo: number | null }>(),
    db
      .prepare(
        `SELECT vehicle_measured_at_ms, odometer_km FROM telemetry_observations
         WHERE odometer_km IS NOT NULL
         ORDER BY vehicle_measured_at_ms ASC`
      )
      .all<{ vehicle_measured_at_ms: number; odometer_km: number }>(),
    db
      .prepare(
        `SELECT ended_measured_at_ms, distance_km, actual_consumption_kwh_per_100km, score_withheld_reason
         FROM trips
         ORDER BY ended_measured_at_ms ASC`
      )
      .all<{
        ended_measured_at_ms: number;
        distance_km: number;
        actual_consumption_kwh_per_100km: number;
        score_withheld_reason: string | null;
      }>(),
  ]);

  const allInvoices = invRes.results.map(mapInvoiceRow);
  const sessions = sessionRes.results.map(mapSessionRow);
  const anchors = anchorRes.results;

  const liveOdo = Math.max(
    finiteOrNull(pollerRow?.last_odometer_km) ?? 0,
    finiteOrNull(maxObsOdoRow?.max_odo) ?? 0
  );
  let anchorOdo = 0;
  for (const a of anchors) {
    const val = finiteOrNull(a.odometer_km);
    if (val !== null && val > anchorOdo) anchorOdo = val;
  }

  const currentOdometerKm =
    liveOdo > 0 || anchorOdo > 0 ? round(Math.max(liveOdo, anchorOdo), 2) : null;
  const odometerSource: 'live_cloud' | 'anchor' | 'none' =
    liveOdo > 0 && liveOdo >= anchorOdo ? 'live_cloud' : anchorOdo > 0 ? 'anchor' : 'none';

  // Lifetime aggregates
  let invoiceCount = 0;
  let giftCardCount = 0;
  let energyKwh = 0;
  let energyTry = 0;
  let idleFeesTry = 0;
  let giftCardsTry = 0;
  let giftCardsKwh = 0;
  let includedTotalTry = 0;
  let includedEnergyKwh = 0;

  const providerMap = new Map<string, { count: number; totalKwh: number; totalTry: number }>();

  for (const inv of allInvoices) {
    if (inv.entryType === 'isgaliye') {
      idleFeesTry += inv.totalTry;
      if (settings.includeIdleFees) {
        includedTotalTry += inv.totalTry;
      }
      continue;
    }
    if (inv.entryType === 'hediye_karti') {
      giftCardCount++;
      giftCardsTry += inv.totalTry;
      giftCardsKwh += inv.kwh;
      if (settings.includeGiftCards) {
        includedTotalTry += inv.totalTry;
        includedEnergyKwh += inv.kwh;
        const p = providerMap.get(inv.provider) ?? { count: 0, totalKwh: 0, totalTry: 0 };
        p.count++;
        p.totalKwh += inv.kwh;
        p.totalTry += inv.totalTry;
        providerMap.set(inv.provider, p);
      }
      continue;
    }
    invoiceCount++;
    energyKwh += inv.kwh;
    energyTry += inv.totalTry;
    includedTotalTry += inv.totalTry;
    includedEnergyKwh += inv.kwh;
    const p = providerMap.get(inv.provider) ?? { count: 0, totalKwh: 0, totalTry: 0 };
    p.count++;
    p.totalKwh += inv.kwh;
    p.totalTry += inv.totalTry;
    providerMap.set(inv.provider, p);
  }

  const totalTryExclIdle = settings.includeGiftCards ? energyTry + giftCardsTry : energyTry;
  const blendedTryPerKwh =
    includedEnergyKwh > 0 ? round(totalTryExclIdle / includedEnergyKwh, 2) : null;
  const avgKwhPer100Km =
    currentOdometerKm !== null && currentOdometerKm > 0 && includedEnergyKwh > 0
      ? round((includedEnergyKwh / currentOdometerKm) * 100, 2)
      : null;
  const costPerKmTry =
    currentOdometerKm !== null && currentOdometerKm > 0 && includedTotalTry > 0
      ? round(includedTotalTry / currentOdometerKm, 2)
      : null;
  const costPerKmExclIdleTry =
    currentOdometerKm !== null && currentOdometerKm > 0 && totalTryExclIdle > 0
      ? round(totalTryExclIdle / currentOdometerKm, 2)
      : null;

  const effectiveTryPerKwh = blendedTryPerKwh ?? settings.fallbackTryPerKwh;

  // Calibrate fallback kWh/100km from measured trips (>= 25 km), then all trips (>= 25 km),
  // then clamped lifetime billed efficiency, then default.
  let measuredDistSum = 0;
  let measuredKwhSum = 0;
  let allTripDistSum = 0;
  let allTripKwhSum = 0;
  for (const t of tripRes.results) {
    if (t.distance_km > 0 && t.actual_consumption_kwh_per_100km > 0) {
      const kwh = (t.distance_km * t.actual_consumption_kwh_per_100km) / 100;
      allTripDistSum += t.distance_km;
      allTripKwhSum += kwh;
      if (t.score_withheld_reason === null || t.score_withheld_reason !== 'COARSE_ENERGY_RESOLUTION') {
        measuredDistSum += t.distance_km;
        measuredKwhSum += kwh;
      }
    }
  }
  const estRateKwhPer100Km =
    measuredDistSum >= 10
      ? Math.max(13.5, Math.min(38.0, (measuredKwhSum / measuredDistSum) * 100))
      : allTripDistSum >= 10
        ? Math.max(13.5, Math.min(38.0, (allTripKwhSum / allTripDistSum) * 100))
        : avgKwhPer100Km !== null && avgKwhPer100Km >= 14 && avgKwhPer100Km <= 35
          ? avgKwhPer100Km
          : DEFAULT_CONSUMPTION_KWH_PER_100KM;

  // Build daily rollups in Europe/Istanbul timezone
  const cutoffDate = toIstanbulDate(nowMs - (days - 1) * DAY_MS);

  const dayOdoMap = new Map<string, { min: number; max: number }>();
  for (const a of anchors) {
    const odo = finiteOrNull(a.odometer_km);
    if (odo === null || odo <= 0) continue;
    const prev = dayOdoMap.get(a.anchor_date);
    dayOdoMap.set(
      a.anchor_date,
      prev ? { min: Math.min(prev.min, odo), max: Math.max(prev.max, odo) } : { min: odo, max: odo }
    );
  }
  for (const row of obsRes.results) {
    const odo = finiteOrNull(row.odometer_km);
    if (odo === null || odo <= 0) continue;
    const d = toIstanbulDate(Number(row.vehicle_measured_at_ms));
    const prev = dayOdoMap.get(d);
    dayOdoMap.set(d, prev ? { min: Math.min(prev.min, odo), max: Math.max(prev.max, odo) } : { min: odo, max: odo });
  }
  const pollerOdoVal = finiteOrNull(pollerRow?.last_odometer_km);
  if (pollerOdoVal !== null && pollerOdoVal > 0) {
    const pollerDate = toIstanbulDate(finiteOrNull(pollerRow?.last_vehicle_measured_at_ms) ?? nowMs);
    const prev = dayOdoMap.get(pollerDate);
    dayOdoMap.set(
      pollerDate,
      prev ? { min: Math.min(prev.min, pollerOdoVal), max: Math.max(prev.max, pollerOdoVal) } : { min: pollerOdoVal, max: pollerOdoVal }
    );
  }

  const dayTripMap = new Map<string, { count: number; distKm: number; kwh: number }>();
  for (const t of tripRes.results) {
    const d = toIstanbulDate(Number(t.ended_measured_at_ms));
    const cur = dayTripMap.get(d) ?? { count: 0, distKm: 0, kwh: 0 };
    cur.count++;
    const dist = Math.max(0, Number(t.distance_km ?? 0));
    const cons = Math.max(0, Number(t.actual_consumption_kwh_per_100km ?? 0));
    cur.distKm += dist;
    cur.kwh += (dist * cons) / 100;
    dayTripMap.set(d, cur);
  }

  const dayInvMap = new Map<string, { count: number; kwh: number; totalTry: number }>();
  let earliestDatedInvoice: string | null = null;
  for (const inv of allInvoices) {
    if (!inv.chargedDate) continue;
    if (isValidDateString(inv.chargedDate)) {
      if (earliestDatedInvoice === null || inv.chargedDate < earliestDatedInvoice) {
        earliestDatedInvoice = inv.chargedDate;
      }
    }
    if (inv.entryType === 'hediye_karti' && !settings.includeGiftCards) continue;
    if (inv.entryType === 'isgaliye' && !settings.includeIdleFees) continue;
    const cur = dayInvMap.get(inv.chargedDate) ?? { count: 0, kwh: 0, totalTry: 0 };
    cur.count++;
    cur.kwh += inv.kwh;
    cur.totalTry += inv.totalTry;
    dayInvMap.set(inv.chargedDate, cur);
  }

  // Normalize observed days monotonically so every day has non-decreasing min/max odometer.
  const obsDatesAsc = Array.from(dayOdoMap.keys()).sort();
  let runningMaxOdo = 0;
  for (const d of obsDatesAsc) {
    const raw = dayOdoMap.get(d)!;
    const clampedMin = Math.max(runningMaxOdo, raw.min);
    const clampedMax = Math.max(clampedMin, raw.max);
    runningMaxOdo = clampedMax;
    dayOdoMap.set(d, { min: round(clampedMin, 2), max: round(clampedMax, 2) });
  }

  // Reconstruct pre-first-anchor odometer progression so multi-month windows (e.g. 90 days)
  // do not discard distance driven before the first anchor.
  if (obsDatesAsc.length > 0 && earliestDatedInvoice !== null && earliestDatedInvoice < obsDatesAsc[0]) {
    const firstAnchorDate = obsDatesAsc[0];
    const lastObsDate = obsDatesAsc[obsDatesAsc.length - 1];
    const firstOdoVal = dayOdoMap.get(firstAnchorDate)!.min;
    const lastOdoVal = dayOdoMap.get(lastObsDate)!.max;
    const originDate = addDaysStr(earliestDatedInvoice, -1);
    const preSpanDays = Math.max(1, daysBetweenDates(originDate, firstAnchorDate));
    let originOdo = 0;
    if (firstOdoVal / preSpanDays > 300) {
      const postSpanDays = Math.max(1, daysBetweenDates(firstAnchorDate, lastObsDate));
      const postGain = Math.max(0, lastOdoVal - firstOdoVal);
      const dailyRate = postSpanDays >= 3 && postGain > 0 ? postGain / postSpanDays : 50;
      originOdo = Math.max(0, round(firstOdoVal - dailyRate * preSpanDays, 2));
    }
    dayOdoMap.set(originDate, { min: originOdo, max: originOdo });
    obsDatesAsc.unshift(originDate);
  }

  // Build monotonic gap segments across every multi-day telemetry upload gap so missing days
  // receive proportional distance instead of dumping multi-day gain onto the next upload day.
  const gapSegments: Array<{ startDate: string; startOdo: number; endDate: string; endOdo: number }> = [];
  for (let i = 0; i < obsDatesAsc.length - 1; i++) {
    const dA = obsDatesAsc[i];
    const dB = obsDatesAsc[i + 1];
    if (daysBetweenDates(dA, dB) <= 1) continue;
    const spanA = dayOdoMap.get(dA)!;
    const spanB = dayOdoMap.get(dB)!;
    if (spanB.max - spanB.min > 0.05) {
      const gapEndDate = addDaysStr(dB, -1);
      if (gapEndDate > dA) {
        if (!dayOdoMap.has(gapEndDate)) {
          dayOdoMap.set(gapEndDate, { min: spanB.min, max: spanB.min });
        }
        gapSegments.push({
          startDate: dA,
          startOdo: spanA.max,
          endDate: gapEndDate,
          endOdo: spanB.min,
        });
      }
    } else {
      gapSegments.push({
        startDate: dA,
        startOdo: spanA.max,
        endDate: dB,
        endOdo: spanB.max,
      });
    }
  }

  const interpolateGapOdo = (targetDate: string): number | null => {
    for (const seg of gapSegments) {
      if (targetDate > seg.startDate && targetDate < seg.endDate) {
        const spanDays = Math.max(1, daysBetweenDates(seg.startDate, seg.endDate));
        const offsetDays = daysBetweenDates(seg.startDate, targetDate);
        return round(seg.startOdo + ((seg.endOdo - seg.startOdo) * offsetDays) / spanDays, 2);
      }
    }
    return null;
  };

  for (const d of [...dayInvMap.keys(), ...dayTripMap.keys()]) {
    if (!dayOdoMap.has(d)) {
      const interp = interpolateGapOdo(d);
      if (interp !== null) {
        dayOdoMap.set(d, { min: interp, max: interp });
      }
    }
  }

  if (days < 3650 && gapSegments.length > 0) {
    const boundaryPrevDate = addDaysStr(cutoffDate, -1);
    if (!dayOdoMap.has(boundaryPrevDate)) {
      const bOdo = interpolateGapOdo(boundaryPrevDate);
      if (bOdo !== null) {
        dayOdoMap.set(boundaryPrevDate, { min: bOdo, max: bOdo });
      }
    }
  }

  // Compute period-scoped invoice KPIs and provider breakdown
  let periodTotalTry = 0;
  let periodTotalTryExclIdle = 0;
  let periodIdleFeesTry = 0;
  let periodEnergyKwh = 0;
  let periodGiftCardCount = 0;
  let periodEnergyInvoiceCount = 0;
  let periodIncludedInvoiceCount = 0;
  let periodBlendedTryPerKwh: number | null = null;
  let periodProviders: ProviderCostSummary[];

  const providers: ProviderCostSummary[] = Array.from(providerMap.entries())
    .map(([provider, stats]) => ({
      provider,
      count: stats.count,
      totalKwh: round(stats.totalKwh, 2),
      totalTry: round(stats.totalTry, 2),
      avgTryPerKwh: stats.totalKwh > 0 ? round(stats.totalTry / stats.totalKwh, 2) : null,
    }))
    .sort((a, b) => b.totalTry - a.totalTry);

  if (days >= 3650) {
    periodTotalTry = round(includedTotalTry, 2);
    periodTotalTryExclIdle = round(totalTryExclIdle, 2);
    periodIdleFeesTry = round(idleFeesTry, 2);
    periodEnergyKwh = round(includedEnergyKwh, 2);
    periodGiftCardCount = settings.includeGiftCards ? giftCardCount : 0;
    periodEnergyInvoiceCount = invoiceCount + periodGiftCardCount;
    periodIncludedInvoiceCount =
      invoiceCount +
      (settings.includeGiftCards ? giftCardCount : 0) +
      (settings.includeIdleFees ? allInvoices.filter((i) => i.entryType === 'isgaliye').length : 0);
    periodBlendedTryPerKwh = blendedTryPerKwh;
    periodProviders = providers;
  } else {
    const pProviderMap = new Map<string, { count: number; totalKwh: number; totalTry: number }>();
    let pEnergyTry = 0;
    let pEnergyKwh = 0;
    let pIdleTry = 0;
    let pIncludedTry = 0;
    for (const inv of allInvoices) {
      if (!inv.chargedDate || inv.chargedDate < cutoffDate) continue;
      if (inv.entryType === 'isgaliye') {
        pIdleTry += inv.totalTry;
        if (settings.includeIdleFees) {
          pIncludedTry += inv.totalTry;
          periodIncludedInvoiceCount++;
        }
        continue;
      }
      if (inv.entryType === 'hediye_karti') {
        if (settings.includeGiftCards) {
          periodGiftCardCount++;
          periodEnergyInvoiceCount++;
          periodIncludedInvoiceCount++;
          pEnergyTry += inv.totalTry;
          pEnergyKwh += inv.kwh;
          pIncludedTry += inv.totalTry;
          const p = pProviderMap.get(inv.provider) ?? { count: 0, totalKwh: 0, totalTry: 0 };
          p.count++;
          p.totalKwh += inv.kwh;
          p.totalTry += inv.totalTry;
          pProviderMap.set(inv.provider, p);
        }
        continue;
      }
      periodEnergyInvoiceCount++;
      periodIncludedInvoiceCount++;
      pEnergyTry += inv.totalTry;
      pEnergyKwh += inv.kwh;
      pIncludedTry += inv.totalTry;
      const p = pProviderMap.get(inv.provider) ?? { count: 0, totalKwh: 0, totalTry: 0 };
      p.count++;
      p.totalKwh += inv.kwh;
      p.totalTry += inv.totalTry;
      pProviderMap.set(inv.provider, p);
    }
    periodTotalTry = round(pIncludedTry, 2);
    periodTotalTryExclIdle = round(pEnergyTry, 2);
    periodIdleFeesTry = round(pIdleTry, 2);
    periodEnergyKwh = round(pEnergyKwh, 2);
    periodBlendedTryPerKwh = pEnergyKwh > 0 ? round(pEnergyTry / pEnergyKwh, 2) : null;
    periodProviders = Array.from(pProviderMap.entries())
      .map(([provider, stats]) => ({
        provider,
        count: stats.count,
        totalKwh: round(stats.totalKwh, 2),
        totalTry: round(stats.totalTry, 2),
        avgTryPerKwh: stats.totalKwh > 0 ? round(stats.totalTry / stats.totalKwh, 2) : null,
      }))
      .sort((a, b) => b.totalTry - a.totalTry);
  }

  const periodEffectiveTryPerKwh = round(periodBlendedTryPerKwh ?? effectiveTryPerKwh, 2);

  const allDatesSet = new Set<string>([
    ...dayOdoMap.keys(),
    ...dayTripMap.keys(),
    ...dayInvMap.keys(),
  ]);
  const sortedDatesAsc = Array.from(allDatesSet).sort();

  const dailyAsc: DailyCostEntry[] = [];
  let prevClosingOdo: number | null = null;
  for (const date of sortedDatesAsc) {
    const odoSpan = dayOdoMap.get(date) ?? null;
    const tripInfo = dayTripMap.get(date) ?? null;
    const invInfo = dayInvMap.get(date) ?? null;

    const startOdo = prevClosingOdo ?? odoSpan?.min ?? null;
    const endOdo = odoSpan?.max ?? prevClosingOdo;
    let distKm = 0;
    if (odoSpan && startOdo !== null && odoSpan.max >= startOdo) {
      distKm = round(odoSpan.max - startOdo, 2);
    }
    if (distKm <= 0 && tripInfo && tripInfo.distKm > 0) {
      distKm = round(tripInfo.distKm, 2);
    }
    if (odoSpan) {
      prevClosingOdo = odoSpan.max;
    }

    let consumedKwh = 0;
    let kwhSource: 'trips' | 'blended' | 'estimated' | 'none' = 'none';
    if (tripInfo && tripInfo.kwh > 0) {
      if (distKm > tripInfo.distKm + 0.5) {
        const missingKm = distKm - tripInfo.distKm;
        consumedKwh = round(tripInfo.kwh + (missingKm * estRateKwhPer100Km) / 100, 2);
        kwhSource = 'blended';
      } else {
        consumedKwh = round(tripInfo.kwh, 2);
        kwhSource = 'trips';
      }
    } else if (distKm > 0) {
      consumedKwh = round((distKm * estRateKwhPer100Km) / 100, 2);
      kwhSource = 'estimated';
    }

    const estimatedCostTry = round(consumedKwh * periodEffectiveTryPerKwh, 2);
    const estimatedCostPerKmTry =
      distKm > 0 && estimatedCostTry > 0 ? round(estimatedCostTry / distKm, 2) : null;

    dailyAsc.push({
      date,
      startOdometerKm: startOdo !== null ? round(startOdo, 2) : null,
      endOdometerKm: endOdo !== null ? round(endOdo, 2) : null,
      distanceKm: distKm,
      tripCount: tripInfo?.count ?? 0,
      consumedKwh,
      kwhSource,
      estimatedCostTry,
      estimatedCostPerKmTry,
      invoicedTry: round(invInfo?.totalTry ?? 0, 2),
      invoicedKwh: round(invInfo?.kwh ?? 0, 2),
      invoiceCount: invInfo?.count ?? 0,
    });
  }

  const daily = dailyAsc
    .filter((d) => days >= 3650 || d.date >= cutoffDate)
    .reverse();

  let periodDistKm = 0;
  let periodKwh = 0;
  let periodEstTry = 0;
  let trackedTripDistanceKm = 0;
  for (const d of daily) {
    periodDistKm += d.distanceKm;
    periodKwh += d.consumedKwh;
    periodEstTry += d.estimatedCostTry;
    trackedTripDistanceKm += Math.min(d.distanceKm, dayTripMap.get(d.date)?.distKm ?? 0);
  }
  const untrackedDistanceKm = round(Math.max(0, periodDistKm - trackedTripDistanceKm), 2);

  let unmatchedChargingKwh = 0;
  for (const s of sessions) {
    if (s.isHome || s.matchedInvoiceId !== null) continue;
    if (days >= 3650 || s.chargedDate >= cutoffDate) {
      unmatchedChargingKwh += Math.max(0, s.estimatedKwh);
    }
  }
  unmatchedChargingKwh = round(unmatchedChargingKwh, 2);
  const unmatchedChargingEstTry = round(unmatchedChargingKwh * periodEffectiveTryPerKwh, 2);

  const periodCostPerKmTry =
    periodDistKm > 0 && periodTotalTry > 0 ? round(periodTotalTry / periodDistKm, 2) : null;
  const periodAvgKwhPer100Km =
    days >= 3650
      ? avgKwhPer100Km
      : periodDistKm > 0
        ? periodEnergyKwh > 0
          ? round((periodEnergyKwh / periodDistKm) * 100, 2)
          : periodKwh > 0
            ? round((periodKwh / periodDistKm) * 100, 2)
            : null
        : null;

  return {
    settings,
    currentOdometerKm,
    odometerSource,
    lifetime: {
      invoiceCount,
      giftCardCount,
      totalKwh: round(includedEnergyKwh, 2),
      totalTry: round(includedTotalTry, 2),
      totalTryExclIdle: round(totalTryExclIdle, 2),
      idleFeesTry: round(idleFeesTry, 2),
      giftCardsTry: round(giftCardsTry, 2),
      giftCardsKwh: round(giftCardsKwh, 2),
      blendedTryPerKwh,
      avgKwhPer100Km,
      costPerKmTry,
      costPerKmExclIdleTry,
      currentOdometerKm,
    },
    period: {
      days,
      distanceKm: round(periodDistKm, 2),
      consumedKwh: round(periodKwh, 2),
      estimatedCostTry: round(periodEstTry, 2),
      estimatedCostPerKmTry:
        periodDistKm > 0 && periodEstTry > 0 ? round(periodEstTry / periodDistKm, 2) : null,
      invoicedTry: periodTotalTry,
      invoicedKwh: periodEnergyKwh,
      invoiceCount: periodIncludedInvoiceCount,
      effectiveTryPerKwh: periodEffectiveTryPerKwh,
      totalTry: periodTotalTry,
      totalTryExclIdle: periodTotalTryExclIdle,
      idleFeesTry: periodIdleFeesTry,
      giftCardCount: periodGiftCardCount,
      energyInvoiceCount: periodEnergyInvoiceCount,
      blendedTryPerKwh: periodBlendedTryPerKwh,
      costPerKmTry: periodCostPerKmTry,
      avgKwhPer100Km: periodAvgKwhPer100Km,
      trackedTripDistanceKm: round(trackedTripDistanceKm, 2),
      untrackedDistanceKm,
      unmatchedChargingKwh,
      unmatchedChargingEstTry,
      providers: periodProviders,
    },
    daily,
    providers,
    invoices: allInvoices.slice(0, 300),
    chargingSessions: sessions,
  };
}
