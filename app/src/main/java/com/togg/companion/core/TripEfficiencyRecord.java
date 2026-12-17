package com.togg.companion.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Immutable read-only representation of a trip and efficiency score returned by the
 * independent Trip History &amp; Efficiency backend ({@code /api/v1/trips}).
 */
public final class TripEfficiencyRecord {
    public final String id;
    public final long startedMeasuredAtMs;
    public final long endedMeasuredAtMs;
    public final long recordedAtMs;
    public final double durationMinutes;
    public final double distanceKm;
    public final double actualConsumptionKwhPer100Km;
    public final double expectedConsumptionKwhPer100Km;
    public final double residualKwhPer100Km;
    public final double avgSpeedKmh;
    public final String routeSector;
    public final double routeBearingDeg;
    public final double outsideTempMeanC;
    public final double cabinTempStartC;
    public final double cabinTempEndC;
    public final double setpointMeanC;
    public final double heatingDegreeMinutes;
    public final double coolingDegreeMinutes;
    public final double hvacAutoRatio;
    public final double fanSpeedTimeWeighted;
    public final String hvacSummary;
    public final List<String> hvacSegmentLabels;
    public final int observationCount;
    public final double observationCoverageRatio;
    public final double hvacCoverageRatio;
    public final Integer efficiencyScore;
    public final String scoringMethod;
    public final String scoreWithheldReason;
    public final String dataStatusLabel;
    public final String modelVersion;
    public final int calibrationTripCount;
    public final boolean capturedBetweenPolls;

    public TripEfficiencyRecord(
            String id,
            long startedMeasuredAtMs,
            long endedMeasuredAtMs,
            long recordedAtMs,
            double durationMinutes,
            double distanceKm,
            double actualConsumptionKwhPer100Km,
            double expectedConsumptionKwhPer100Km,
            double residualKwhPer100Km,
            double avgSpeedKmh,
            String routeSector,
            double routeBearingDeg,
            double outsideTempMeanC,
            double cabinTempStartC,
            double cabinTempEndC,
            double setpointMeanC,
            double heatingDegreeMinutes,
            double coolingDegreeMinutes,
            double hvacAutoRatio,
            double fanSpeedTimeWeighted,
            String hvacSummary,
            List<String> hvacSegmentLabels,
            int observationCount,
            double observationCoverageRatio,
            double hvacCoverageRatio,
            Integer efficiencyScore,
            String scoringMethod,
            String scoreWithheldReason,
            String dataStatusLabel,
            String modelVersion,
            int calibrationTripCount,
            boolean capturedBetweenPolls) {
        this.id = id != null ? id : "";
        this.startedMeasuredAtMs = startedMeasuredAtMs;
        this.endedMeasuredAtMs = endedMeasuredAtMs;
        this.recordedAtMs = recordedAtMs;
        this.durationMinutes = durationMinutes;
        this.distanceKm = distanceKm;
        this.actualConsumptionKwhPer100Km = actualConsumptionKwhPer100Km;
        this.expectedConsumptionKwhPer100Km = expectedConsumptionKwhPer100Km;
        this.residualKwhPer100Km = residualKwhPer100Km;
        this.avgSpeedKmh = avgSpeedKmh;
        this.routeSector = routeSector != null ? routeSector : "";
        this.routeBearingDeg = routeBearingDeg;
        this.outsideTempMeanC = outsideTempMeanC;
        this.cabinTempStartC = cabinTempStartC;
        this.cabinTempEndC = cabinTempEndC;
        this.setpointMeanC = setpointMeanC;
        this.heatingDegreeMinutes = heatingDegreeMinutes;
        this.coolingDegreeMinutes = coolingDegreeMinutes;
        this.hvacAutoRatio = hvacAutoRatio;
        this.fanSpeedTimeWeighted = fanSpeedTimeWeighted;
        this.hvacSummary = hvacSummary != null && !hvacSummary.isEmpty() ? hvacSummary : "Klima verisi yetersiz";
        this.hvacSegmentLabels = hvacSegmentLabels != null
                ? Collections.unmodifiableList(new ArrayList<>(hvacSegmentLabels))
                : Collections.emptyList();
        this.observationCount = Math.max(0, observationCount);
        this.observationCoverageRatio = observationCoverageRatio;
        this.hvacCoverageRatio = hvacCoverageRatio;
        this.efficiencyScore = efficiencyScore;
        this.scoringMethod = scoringMethod != null ? scoringMethod : "";
        this.scoreWithheldReason = scoreWithheldReason != null ? scoreWithheldReason : "";
        this.dataStatusLabel = dataStatusLabel != null && !dataStatusLabel.isEmpty()
                ? dataStatusLabel
                : (efficiencyScore != null ? "Puanlandı" : "Kalibrasyon sürüyor");
        this.modelVersion = modelVersion != null ? modelVersion : "";
        this.calibrationTripCount = Math.max(0, calibrationTripCount);
        this.capturedBetweenPolls = capturedBetweenPolls;
    }

    public boolean hasScore() {
        return efficiencyScore != null;
    }

    public String getScoringMethodLabelTr() {
        if ("NORMAL_CDF".equals(scoringMethod)) return "Normal Dağılım (Çan Eğrisi · CDF)";
        if ("EMPIRICAL_PERCENTILE".equals(scoringMethod)) return "Gözlenen Ampirik Yüzdelik";
        return "Puan hesaplanmadı";
    }

    public String formatEndedDateTr() {
        if (endedMeasuredAtMs <= 0) return "—";
        return new SimpleDateFormat("dd MMMM yyyy · HH:mm", new Locale("tr", "TR"))
                .format(new Date(endedMeasuredAtMs));
    }

    public String formatDurationTr() {
        int rounded = Math.max(1, (int) Math.round(durationMinutes));
        int h = rounded / 60;
        int m = rounded % 60;
        return h > 0 ? String.format(new Locale("tr", "TR"), "%d sa %d dk", h, m)
                : String.format(new Locale("tr", "TR"), "%d dk", m);
    }

    public String formatTemperatureSummaryTr() {
        String out = Double.isFinite(outsideTempMeanC)
                ? String.format(new Locale("tr", "TR"), "Dış %.1f°C", outsideTempMeanC)
                : "Dış —";
        String set = Double.isFinite(setpointMeanC)
                ? String.format(new Locale("tr", "TR"), " · Hedef %.1f°C", setpointMeanC)
                : "";
        return out + set;
    }

    public String formatCabinSummaryTr() {
        if (!Double.isFinite(cabinTempStartC) && !Double.isFinite(cabinTempEndC)) {
            return "Kabin sıcaklığı verisi yok";
        }
        String start = Double.isFinite(cabinTempStartC)
                ? String.format(new Locale("tr", "TR"), "%.1f°C", cabinTempStartC) : "—";
        String end = Double.isFinite(cabinTempEndC)
                ? String.format(new Locale("tr", "TR"), "%.1f°C", cabinTempEndC) : "—";
        return "Kabin: " + start + " → " + end;
    }

    public static final class BackendPollerStatus {
        public final String providerKind;
        public final String drivingState;
        public final long lastVehicleMeasuredAtMs;
        public final String modelVersion;
        public final boolean liveSecretsConfigured;
        public final List<String> missingSecrets;
        public final String lastErrorCode;

        public BackendPollerStatus(String providerKind, String drivingState,
                                   long lastVehicleMeasuredAtMs, String modelVersion) {
            this(providerKind, drivingState, lastVehicleMeasuredAtMs, modelVersion,
                    true, Collections.emptyList(), "");
        }

        public BackendPollerStatus(String providerKind, String drivingState,
                                   long lastVehicleMeasuredAtMs, String modelVersion,
                                   boolean liveSecretsConfigured, List<String> missingSecrets,
                                   String lastErrorCode) {
            this.providerKind = providerKind != null ? providerKind : "synthetic";
            this.drivingState = drivingState != null ? drivingState : "UNKNOWN";
            this.lastVehicleMeasuredAtMs = lastVehicleMeasuredAtMs;
            this.modelVersion = modelVersion != null ? modelVersion : "";
            this.liveSecretsConfigured = liveSecretsConfigured;
            this.missingSecrets = missingSecrets != null
                    ? Collections.unmodifiableList(new ArrayList<>(missingSecrets))
                    : Collections.emptyList();
            this.lastErrorCode = lastErrorCode != null ? lastErrorCode : "";
        }

        private String formatMissingSecretsLabel() {
            if (missingSecrets.isEmpty()) {
                return "TOGG_VIN, TOGG_REFRESH_TOKEN";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < missingSecrets.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(missingSecrets.get(i));
            }
            return sb.toString();
        }

        public String formatSummaryTr() {
            if ("live".equalsIgnoreCase(providerKind) && !liveSecretsConfigured) {
                return "Kaynak: Canlı · Cloudflare Worker Secrets bekleniyor ("
                        + formatMissingSecretsLabel() + ")";
            }
            if ("TOGG_AUTH_EXPIRED".equals(lastErrorCode)) {
                return "Kaynak: Canlı · Oturum yenileme gerekli (TOGG_REFRESH_TOKEN)";
            }
            if ("TOGG_VIN_PERMISSION_DENIED".equals(lastErrorCode)) {
                return "Kaynak: Canlı · Şasi (VIN) yetkisi reddedildi";
            }
            if ("TOGG_VEHICLE_NOT_FOUND".equals(lastErrorCode)) {
                return "Kaynak: Canlı · Şasi (VIN) hesapta bulunamadı";
            }
            String stateTr = "DRIVING".equals(drivingState) ? "Sürüşte (1 dk örnekleme)"
                    : "PARKED".equals(drivingState) ? "Park Halinde (5 dk örnekleme)" : "Beklemede";
            String srcTr = "live".equalsIgnoreCase(providerKind) ? "Canlı" : "Sentetik Doğrulama";
            return "Kaynak: " + srcTr + " · " + stateTr;
        }

        public String formatEmptyListMessageTr() {
            if ("live".equalsIgnoreCase(providerKind) && !liveSecretsConfigured) {
                return "Canlı yoklamayı başlatmak için Cloudflare Worker Secrets üzerinden "
                        + formatMissingSecretsLabel()
                        + " anahtarlarını tanımlayın (veya yerel terminalde npm run setup:togg çalıştırın). "
                        + "Tanımlandıktan sonra 1 dakika içinde ilk araç okuması otomatik başlar.";
            }
            if ("live".equalsIgnoreCase(providerKind)) {
                return "Canlı Togg Cloud bağlantısı etkin. Araç ilk sürüş veya park özetini yayınladığında kayıtlar burada otomatik görünecektir.";
            }
            return "Sunucuda henüz kaydedilmiş yolculuk bulunmuyor.";
        }
    }

    public static final class TripListPayload {
        public final List<TripEfficiencyRecord> trips;
        public final BackendPollerStatus status;

        public TripListPayload(List<TripEfficiencyRecord> trips, BackendPollerStatus status) {
            this.trips = Collections.unmodifiableList(new ArrayList<>(trips));
            this.status = status;
        }
    }

    public static TripListPayload parseTripsPayload(String jsonBody) throws JSONException {
        JSONObject root = new JSONObject(jsonBody);
        JSONArray arr = root.optJSONArray("trips");
        List<TripEfficiencyRecord> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) {
                    list.add(parseTripObject(item));
                }
            }
        }
        JSONObject st = root.optJSONObject("status");
        BackendPollerStatus status;
        if (st != null) {
            List<String> missing = new ArrayList<>();
            JSONArray missingArr = st.optJSONArray("missingSecrets");
            if (missingArr != null) {
                for (int i = 0; i < missingArr.length(); i++) {
                    String name = missingArr.optString(i, "").trim();
                    if (!name.isEmpty()) missing.add(name);
                }
            }
            status = new BackendPollerStatus(
                    st.optString("providerKind", "synthetic"),
                    st.optString("drivingState", "UNKNOWN"),
                    optLongOrZero(st, "lastVehicleMeasuredAtMs"),
                    st.optString("modelVersion", ""),
                    st.optBoolean("liveSecretsConfigured", true),
                    missing,
                    optNonNullString(st, "lastErrorCode"));
        } else {
            status = new BackendPollerStatus("synthetic", "UNKNOWN", 0L, "");
        }
        return new TripListPayload(list, status);
    }

    public static TripEfficiencyRecord parseTripDetailPayload(String jsonBody) throws JSONException {
        JSONObject root = new JSONObject(jsonBody);
        JSONObject tripObj = root.optJSONObject("trip");
        if (tripObj == null) {
            throw new JSONException("Missing trip object in detail response");
        }
        return parseTripObject(tripObj);
    }

    public static TripEfficiencyRecord parseTripObject(JSONObject obj) throws JSONException {
        String id = obj.getString("id");
        long started = optLongOrZero(obj, "startedMeasuredAtMs");
        long ended = obj.getLong("endedMeasuredAtMs");
        long recorded = optLongOrZero(obj, "recordedAtMs");
        double duration = obj.getDouble("durationMinutes");
        double distance = obj.getDouble("distanceKm");
        double actual = obj.getDouble("actualConsumptionKwhPer100Km");

        Integer score = obj.isNull("efficiencyScore") ? null : obj.getInt("efficiencyScore");

        List<String> segmentLabels = new ArrayList<>();
        JSONArray segArr = obj.optJSONArray("hvacSegments");
        if (segArr != null) {
            for (int i = 0; i < segArr.length(); i++) {
                JSONObject seg = segArr.optJSONObject(i);
                if (seg != null) {
                    String lbl = seg.optString("labelTr", "").trim();
                    if (!lbl.isEmpty()) segmentLabels.add(lbl);
                }
            }
        }

        return new TripEfficiencyRecord(
                id,
                started,
                ended,
                recorded,
                duration,
                distance,
                actual,
                optFiniteDouble(obj, "expectedConsumptionKwhPer100Km"),
                optFiniteDouble(obj, "residualKwhPer100Km"),
                optFiniteDouble(obj, "avgSpeedKmh"),
                optNonNullString(obj, "routeSector"),
                optFiniteDouble(obj, "routeBearingDeg"),
                optFiniteDouble(obj, "outsideTempMeanC"),
                optFiniteDouble(obj, "cabinTempStartC"),
                optFiniteDouble(obj, "cabinTempEndC"),
                optFiniteDouble(obj, "setpointMeanC"),
                optFiniteDouble(obj, "heatingDegreeMinutes"),
                optFiniteDouble(obj, "coolingDegreeMinutes"),
                optFiniteDouble(obj, "hvacAutoRatio"),
                optFiniteDouble(obj, "fanSpeedTimeWeighted"),
                optNonNullString(obj, "hvacSummary"),
                segmentLabels,
                obj.optInt("observationCount", 0),
                obj.optDouble("observationCoverageRatio", 0.0),
                obj.optDouble("hvacCoverageRatio", 0.0),
                score,
                optNonNullString(obj, "scoringMethod"),
                optNonNullString(obj, "scoreWithheldReason"),
                optNonNullString(obj, "dataStatusLabel"),
                optNonNullString(obj, "modelVersion"),
                obj.optInt("calibrationTripCount", 0),
                obj.optBoolean("capturedBetweenPolls", false)
        );
    }

    private static double optFiniteDouble(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key) || !obj.has(key)) return Double.NaN;
        double v = obj.optDouble(key, Double.NaN);
        return Double.isFinite(v) ? v : Double.NaN;
    }

    private static long optLongOrZero(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key) || !obj.has(key)) return 0L;
        return obj.optLong(key, 0L);
    }

    private static String optNonNullString(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key) || !obj.has(key)) return "";
        return obj.optString(key, "");
    }
}
