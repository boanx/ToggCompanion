package com.togg.companion.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Pure Java parser and value objects for GET /api/v1/costs and POST /api/v1/invoices. */
public final class CostOverviewRecord {
    public final CostSettings settings;
    public final Double currentOdometerKm;
    public final String odometerSource;
    public final LifetimeSummary lifetime;
    public final PeriodSummary period;
    public final List<DailyEntry> daily;
    public final List<ProviderSummary> providers;
    public final List<InvoiceEntry> invoices;
    public final List<ChargingSessionEntry> chargingSessions;

    public CostOverviewRecord(
            CostSettings settings,
            Double currentOdometerKm,
            String odometerSource,
            LifetimeSummary lifetime,
            PeriodSummary period,
            List<DailyEntry> daily,
            List<ProviderSummary> providers,
            List<InvoiceEntry> invoices,
            List<ChargingSessionEntry> chargingSessions) {
        this.settings = settings;
        this.currentOdometerKm = currentOdometerKm;
        this.odometerSource = odometerSource != null ? odometerSource : "none";
        this.lifetime = lifetime;
        this.period = period;
        this.daily = Collections.unmodifiableList(new ArrayList<>(daily));
        this.providers = Collections.unmodifiableList(new ArrayList<>(providers));
        this.invoices = Collections.unmodifiableList(new ArrayList<>(invoices));
        this.chargingSessions = Collections.unmodifiableList(new ArrayList<>(chargingSessions));
    }

    public static final class CostSettings {
        public final boolean homeChargingEnabled;
        public final double homeTariffTryPerKwh;
        public final double homeAcLossPct;
        public final double fallbackTryPerKwh;
        public final boolean includeGiftCards;
        public final boolean includeIdleFees;

        public CostSettings(boolean homeChargingEnabled, double homeTariffTryPerKwh, double homeAcLossPct,
                            double fallbackTryPerKwh, boolean includeGiftCards, boolean includeIdleFees) {
            this.homeChargingEnabled = homeChargingEnabled;
            this.homeTariffTryPerKwh = homeTariffTryPerKwh;
            this.homeAcLossPct = homeAcLossPct;
            this.fallbackTryPerKwh = fallbackTryPerKwh;
            this.includeGiftCards = includeGiftCards;
            this.includeIdleFees = includeIdleFees;
        }
    }

    public static final class LifetimeSummary {
        public final int invoiceCount;
        public final int giftCardCount;
        public final double totalKwh;
        public final double totalTry;
        public final double totalTryExclIdle;
        public final double idleFeesTry;
        public final Double blendedTryPerKwh;
        public final Double avgKwhPer100Km;
        public final Double costPerKmTry;

        public LifetimeSummary(int invoiceCount, int giftCardCount, double totalKwh, double totalTry,
                               double totalTryExclIdle, double idleFeesTry, Double blendedTryPerKwh,
                               Double avgKwhPer100Km, Double costPerKmTry) {
            this.invoiceCount = invoiceCount;
            this.giftCardCount = giftCardCount;
            this.totalKwh = totalKwh;
            this.totalTry = totalTry;
            this.totalTryExclIdle = totalTryExclIdle;
            this.idleFeesTry = idleFeesTry;
            this.blendedTryPerKwh = blendedTryPerKwh;
            this.avgKwhPer100Km = avgKwhPer100Km;
            this.costPerKmTry = costPerKmTry;
        }
    }

    public static final class PeriodSummary {
        public final int days;
        public final double distanceKm;
        public final double consumedKwh;
        public final double estimatedCostTry;
        public final Double estimatedCostPerKmTry;
        public final double invoicedTry;
        public final double invoicedKwh;
        public final int invoiceCount;
        public final double effectiveTryPerKwh;
        public final double totalTry;
        public final double idleFeesTry;
        public final int energyInvoiceCount;
        public final Double blendedTryPerKwh;
        public final Double costPerKmTry;
        public final Double avgKwhPer100Km;
        public final double untrackedDistanceKm;
        public final double unmatchedChargingKwh;
        public final List<ProviderSummary> providers;

        public PeriodSummary(int days, double distanceKm, double consumedKwh, double estimatedCostTry,
                             Double estimatedCostPerKmTry, double invoicedTry, double invoicedKwh,
                             int invoiceCount, double effectiveTryPerKwh) {
            this(days, distanceKm, consumedKwh, estimatedCostTry, estimatedCostPerKmTry,
                    invoicedTry, invoicedKwh, invoiceCount, effectiveTryPerKwh,
                    invoicedTry, 0.0, invoiceCount, null, null, null,
                    0.0, 0.0, Collections.emptyList());
        }

        public PeriodSummary(int days, double distanceKm, double consumedKwh, double estimatedCostTry,
                             Double estimatedCostPerKmTry, double invoicedTry, double invoicedKwh,
                             int invoiceCount, double effectiveTryPerKwh,
                             double totalTry, double idleFeesTry, int energyInvoiceCount,
                             Double blendedTryPerKwh, Double costPerKmTry, Double avgKwhPer100Km,
                             double untrackedDistanceKm, double unmatchedChargingKwh,
                             List<ProviderSummary> providers) {
            this.days = days;
            this.distanceKm = distanceKm;
            this.consumedKwh = consumedKwh;
            this.estimatedCostTry = estimatedCostTry;
            this.estimatedCostPerKmTry = estimatedCostPerKmTry;
            this.invoicedTry = invoicedTry;
            this.invoicedKwh = invoicedKwh;
            this.invoiceCount = invoiceCount;
            this.effectiveTryPerKwh = effectiveTryPerKwh;
            this.totalTry = totalTry;
            this.idleFeesTry = idleFeesTry;
            this.energyInvoiceCount = energyInvoiceCount;
            this.blendedTryPerKwh = blendedTryPerKwh;
            this.costPerKmTry = costPerKmTry;
            this.avgKwhPer100Km = avgKwhPer100Km;
            this.untrackedDistanceKm = untrackedDistanceKm;
            this.unmatchedChargingKwh = unmatchedChargingKwh;
            this.providers = providers != null
                    ? Collections.unmodifiableList(new ArrayList<>(providers))
                    : Collections.emptyList();
        }
    }

    public static final class DailyEntry {
        public final String date;
        public final double distanceKm;
        public final double consumedKwh;
        public final String kwhSource;
        public final double estimatedCostTry;
        public final Double estimatedCostPerKmTry;
        public final double invoicedTry;
        public final double invoicedKwh;
        public final int invoiceCount;

        public DailyEntry(String date, double distanceKm, double consumedKwh, String kwhSource,
                          double estimatedCostTry, Double estimatedCostPerKmTry, double invoicedTry,
                          double invoicedKwh, int invoiceCount) {
            this.date = date;
            this.distanceKm = distanceKm;
            this.consumedKwh = consumedKwh;
            this.kwhSource = kwhSource != null ? kwhSource : "none";
            this.estimatedCostTry = estimatedCostTry;
            this.estimatedCostPerKmTry = estimatedCostPerKmTry;
            this.invoicedTry = invoicedTry;
            this.invoicedKwh = invoicedKwh;
            this.invoiceCount = invoiceCount;
        }
    }

    public static final class ProviderSummary {
        public final String provider;
        public final int count;
        public final double totalKwh;
        public final double totalTry;
        public final Double avgTryPerKwh;

        public ProviderSummary(String provider, int count, double totalKwh, double totalTry, Double avgTryPerKwh) {
            this.provider = provider;
            this.count = count;
            this.totalKwh = totalKwh;
            this.totalTry = totalTry;
            this.avgTryPerKwh = avgTryPerKwh;
        }
    }

    public static final class InvoiceEntry {
        public final String id;
        public final String invoiceNo;
        public final String chargedDate;
        public final String provider;
        public final String entryType;
        public final double kwh;
        public final double totalTry;
        public final Double unitPriceTry;
        public final String sourceNote;

        public InvoiceEntry(String id, String invoiceNo, String chargedDate, String provider, String entryType,
                            double kwh, double totalTry, Double unitPriceTry, String sourceNote) {
            this.id = id;
            this.invoiceNo = invoiceNo != null ? invoiceNo : "";
            this.chargedDate = chargedDate != null ? chargedDate : "";
            this.provider = provider;
            this.entryType = entryType != null ? entryType : "sarj";
            this.kwh = kwh;
            this.totalTry = totalTry;
            this.unitPriceTry = unitPriceTry;
            this.sourceNote = sourceNote != null ? sourceNote : "";
        }

        public String typeLabelTr() {
            if ("isgaliye".equals(entryType)) return "İşgaliye";
            if ("hediye_karti".equals(entryType)) return "Hediye Kartı";
            if ("ev_sarji".equals(entryType)) return "Ev AC";
            return "Şarj";
        }
    }

    public static final class ChargingSessionEntry {
        public final String id;
        public final String chargedDate;
        public final Double socStart;
        public final Double socEnd;
        public final double estimatedKwh;
        public final Double maxPowerKw;
        public final boolean isHome;
        public final String matchedInvoiceId;
        public final Double estimatedCostTry;

        public ChargingSessionEntry(String id, String chargedDate, Double socStart, Double socEnd,
                                    double estimatedKwh, Double maxPowerKw, boolean isHome,
                                    String matchedInvoiceId, Double estimatedCostTry) {
            this.id = id;
            this.chargedDate = chargedDate;
            this.socStart = socStart;
            this.socEnd = socEnd;
            this.estimatedKwh = estimatedKwh;
            this.maxPowerKw = maxPowerKw;
            this.isHome = isHome;
            this.matchedInvoiceId = matchedInvoiceId;
            this.estimatedCostTry = estimatedCostTry;
        }
    }

    public static final class InvoiceImportResult {
        public final int inserted;
        public final int updated;
        public final int skipped;
        public final int totalProcessed;
        public final int anchorsUpserted;
        public final int matchedSessions;

        public InvoiceImportResult(int inserted, int updated, int skipped, int totalProcessed,
                                   int anchorsUpserted, int matchedSessions) {
            this.inserted = inserted;
            this.updated = updated;
            this.skipped = skipped;
            this.totalProcessed = totalProcessed;
            this.anchorsUpserted = anchorsUpserted;
            this.matchedSessions = matchedSessions;
        }
    }

    public static CostOverviewRecord parseOverview(String jsonBody) throws JSONException {
        JSONObject root = new JSONObject(jsonBody);
        JSONObject stObj = root.optJSONObject("settings");
        CostSettings settings = stObj == null
                ? new CostSettings(false, 2.59, 10.0, 9.5, true, true)
                : new CostSettings(
                        stObj.optBoolean("homeChargingEnabled", false),
                        stObj.optDouble("homeTariffTryPerKwh", 2.59),
                        stObj.optDouble("homeAcLossPct", 10.0),
                        stObj.optDouble("fallbackTryPerKwh", 9.5),
                        stObj.optBoolean("includeGiftCards", true),
                        stObj.optBoolean("includeIdleFees", true)
                );

        JSONObject lifeObj = root.optJSONObject("lifetime");
        LifetimeSummary lifetime = lifeObj == null
                ? new LifetimeSummary(0, 0, 0, 0, 0, 0, null, null, null)
                : new LifetimeSummary(
                        lifeObj.optInt("invoiceCount", 0),
                        lifeObj.optInt("giftCardCount", 0),
                        lifeObj.optDouble("totalKwh", 0),
                        lifeObj.optDouble("totalTry", 0),
                        lifeObj.optDouble("totalTryExclIdle", 0),
                        lifeObj.optDouble("idleFeesTry", 0),
                        optNullableDouble(lifeObj, "blendedTryPerKwh"),
                        optNullableDouble(lifeObj, "avgKwhPer100Km"),
                        optNullableDouble(lifeObj, "costPerKmTry")
                );

        JSONObject perObj = root.optJSONObject("period");
        PeriodSummary period;
        if (perObj == null) {
            period = new PeriodSummary(30, 0, 0, 0, null, 0, 0, 0, 9.5);
        } else {
            double invoicedTry = perObj.optDouble("invoicedTry", 0);
            int invoiceCount = perObj.optInt("invoiceCount", 0);
            List<ProviderSummary> periodProviders = parseProviderList(perObj.optJSONArray("providers"));
            period = new PeriodSummary(
                    perObj.optInt("days", 30),
                    perObj.optDouble("distanceKm", 0),
                    perObj.optDouble("consumedKwh", 0),
                    perObj.optDouble("estimatedCostTry", 0),
                    optNullableDouble(perObj, "estimatedCostPerKmTry"),
                    invoicedTry,
                    perObj.optDouble("invoicedKwh", 0),
                    invoiceCount,
                    perObj.optDouble("effectiveTryPerKwh", 9.5),
                    perObj.has("totalTry") ? perObj.optDouble("totalTry", invoicedTry) : invoicedTry,
                    perObj.optDouble("idleFeesTry", 0.0),
                    perObj.has("energyInvoiceCount") ? perObj.optInt("energyInvoiceCount", invoiceCount) : invoiceCount,
                    optNullableDouble(perObj, "blendedTryPerKwh"),
                    optNullableDouble(perObj, "costPerKmTry"),
                    optNullableDouble(perObj, "avgKwhPer100Km"),
                    perObj.optDouble("untrackedDistanceKm", 0.0),
                    perObj.optDouble("unmatchedChargingKwh", 0.0),
                    periodProviders
            );
        }

        List<DailyEntry> daily = new ArrayList<>();
        JSONArray dailyArr = root.optJSONArray("daily");
        if (dailyArr != null) {
            for (int i = 0; i < dailyArr.length(); i++) {
                JSONObject d = dailyArr.optJSONObject(i);
                if (d == null) continue;
                daily.add(new DailyEntry(
                        d.optString("date", ""),
                        d.optDouble("distanceKm", 0),
                        d.optDouble("consumedKwh", 0),
                        d.optString("kwhSource", "none"),
                        d.optDouble("estimatedCostTry", 0),
                        optNullableDouble(d, "estimatedCostPerKmTry"),
                        d.optDouble("invoicedTry", 0),
                        d.optDouble("invoicedKwh", 0),
                        d.optInt("invoiceCount", 0)
                ));
            }
        }

        List<ProviderSummary> providers = parseProviderList(root.optJSONArray("providers"));

        List<InvoiceEntry> invoices = new ArrayList<>();
        JSONArray invArr = root.optJSONArray("invoices");
        if (invArr != null) {
            for (int i = 0; i < invArr.length(); i++) {
                JSONObject inv = invArr.optJSONObject(i);
                if (inv == null) continue;
                invoices.add(new InvoiceEntry(
                        inv.optString("id", ""),
                        inv.optString("invoiceNo", ""),
                        inv.isNull("chargedDate") ? "" : inv.optString("chargedDate", ""),
                        inv.optString("provider", ""),
                        inv.optString("entryType", "sarj"),
                        inv.optDouble("kwh", 0),
                        inv.optDouble("totalTry", 0),
                        optNullableDouble(inv, "unitPriceTry"),
                        inv.optString("sourceNote", "")
                ));
            }
        }

        List<ChargingSessionEntry> sessions = new ArrayList<>();
        JSONArray sessArr = root.optJSONArray("chargingSessions");
        if (sessArr != null) {
            for (int i = 0; i < sessArr.length(); i++) {
                JSONObject s = sessArr.optJSONObject(i);
                if (s == null) continue;
                sessions.add(new ChargingSessionEntry(
                        s.optString("id", ""),
                        s.optString("chargedDate", ""),
                        optNullableDouble(s, "socStart"),
                        optNullableDouble(s, "socEnd"),
                        s.optDouble("estimatedKwh", 0),
                        optNullableDouble(s, "maxPowerKw"),
                        s.optBoolean("isHome", false),
                        s.isNull("matchedInvoiceId") ? null : s.optString("matchedInvoiceId", null),
                        optNullableDouble(s, "estimatedCostTry")
                ));
            }
        }

        return new CostOverviewRecord(
                settings,
                optNullableDouble(root, "currentOdometerKm"),
                root.optString("odometerSource", "none"),
                lifetime,
                period,
                daily,
                providers,
                invoices,
                sessions
        );
    }

    public static InvoiceImportResult parseImportResult(String jsonBody) throws JSONException {
        JSONObject root = new JSONObject(jsonBody);
        JSONObject r = root.optJSONObject("result");
        if (r == null) r = root;
        return new InvoiceImportResult(
                r.optInt("inserted", 0),
                r.optInt("updated", 0),
                r.optInt("skipped", 0),
                r.optInt("totalProcessed", 0),
                r.optInt("anchorsUpserted", 0),
                r.optInt("matchedSessions", 0)
        );
    }

    private static List<ProviderSummary> parseProviderList(JSONArray provArr) {
        List<ProviderSummary> providers = new ArrayList<>();
        if (provArr != null) {
            for (int i = 0; i < provArr.length(); i++) {
                JSONObject p = provArr.optJSONObject(i);
                if (p == null) continue;
                providers.add(new ProviderSummary(
                        p.optString("provider", ""),
                        p.optInt("count", 0),
                        p.optDouble("totalKwh", 0),
                        p.optDouble("totalTry", 0),
                        optNullableDouble(p, "avgTryPerKwh")
                ));
            }
        }
        return providers;
    }

    private static Double optNullableDouble(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null;
        double val = obj.optDouble(key, Double.NaN);
        return Double.isFinite(val) ? val : null;
    }
}
