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

    public enum ScoreTier { RED, AMBER, BLUE, GREEN, GRAY }

    public static ScoreTier resolveScoreTier(Integer score) {
        if (score == null) return ScoreTier.GRAY;
        int clamped = Math.max(0, Math.min(100, score));
        if (clamped <= 30) return ScoreTier.RED;
        if (clamped <= 60) return ScoreTier.AMBER;
        if (clamped <= 80) return ScoreTier.BLUE;
        return ScoreTier.GREEN;
    }

    public static String formatScorePercent(Integer score) {
        if (score == null) return "—";
        int clamped = Math.max(0, Math.min(100, score));
        return "%" + clamped;
    }

    public static double[] parseOdoSegmentBoundsKm(String idOrSourceId) {
        if (idOrSourceId == null || !idOrSourceId.startsWith("odo-seg-")) return null;
        String[] parts = idOrSourceId.split("-");
        if (parts.length != 4) return null;
        try {
            double start100 = Double.parseDouble(parts[2]);
            double end100 = Double.parseDouble(parts[3]);
            if (!Double.isFinite(start100) || !Double.isFinite(end100) || start100 < 0 || end100 < start100) {
                return null;
            }
            return new double[]{start100 / 100.0, end100 / 100.0};
        } catch (NumberFormatException ignored) {
            return null;
        }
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

    public static final class LatestVehicleSnapshot {
        public final long vehicleMeasuredAtMs;
        public final String drivingState;
        public final Integer batterySoc;
        public final Integer estimatedRangeKm;
        public final Boolean isCharging;
        public final double chargePowerKw;
        public final Integer lowVoltageSoc;
        public final Boolean isLocked;
        public final double odometerKm;
        public final double outsideTempC;
        public final double cabinTempC;
        public final double latitude;
        public final double longitude;

        public LatestVehicleSnapshot(
                long vehicleMeasuredAtMs,
                String drivingState,
                Integer batterySoc,
                Integer estimatedRangeKm,
                Boolean isCharging,
                double chargePowerKw,
                Integer lowVoltageSoc,
                Boolean isLocked,
                double odometerKm,
                double outsideTempC,
                double cabinTempC,
                double latitude,
                double longitude) {
            this.vehicleMeasuredAtMs = vehicleMeasuredAtMs;
            this.drivingState = drivingState != null && !drivingState.isEmpty() ? drivingState : "UNKNOWN";
            this.batterySoc = batterySoc;
            this.estimatedRangeKm = estimatedRangeKm;
            this.isCharging = isCharging;
            this.chargePowerKw = chargePowerKw;
            this.lowVoltageSoc = lowVoltageSoc;
            this.isLocked = isLocked;
            this.odometerKm = odometerKm;
            this.outsideTempC = outsideTempC;
            this.cabinTempC = cabinTempC;
            this.latitude = latitude;
            this.longitude = longitude;
        }

        public boolean hasUsableCoordinates() {
            return Double.isFinite(latitude) && Double.isFinite(longitude)
                    && latitude >= -90.0 && latitude <= 90.0
                    && longitude >= -180.0 && longitude <= 180.0
                    && !(latitude == 0.0 && longitude == 0.0);
        }

        public String formatMeasuredDateTr() {
            if (vehicleMeasuredAtMs <= 0) return "—";
            return new SimpleDateFormat("dd.MM.yyyy HH:mm", new Locale("tr", "TR"))
                    .format(new Date(vehicleMeasuredAtMs));
        }

        public String formatDrivingStateTr() {
            if ("DRIVING".equals(drivingState)) return "Sürüşte";
            if ("PARKED".equals(drivingState)) return "Park Halinde";
            return "Bilinmiyor";
        }
    }

    public static final class CalibrationDistribution {
        public final String supportedMethod;
        public final boolean normalJustified;
        public final int sampleCount;
        public final double meanResidual;
        public final double stdDevResidual;
        public final double skewness;
        public final double excessKurtosis;
        public final double jarqueBera;

        public CalibrationDistribution(
                String supportedMethod,
                boolean normalJustified,
                int sampleCount,
                double meanResidual,
                double stdDevResidual,
                double skewness,
                double excessKurtosis,
                double jarqueBera) {
            this.supportedMethod = supportedMethod != null ? supportedMethod : "";
            this.normalJustified = normalJustified;
            this.sampleCount = Math.max(0, sampleCount);
            this.meanResidual = meanResidual;
            this.stdDevResidual = stdDevResidual;
            this.skewness = skewness;
            this.excessKurtosis = excessKurtosis;
            this.jarqueBera = jarqueBera;
        }

        public String formatSummaryTr() {
            Locale tr = new Locale("tr", "TR");
            if (sampleCount <= 0) {
                return "Kalibrasyon verisi henüz yeterli değil";
            }
            String methodTr = "NORMAL_CDF".equals(supportedMethod)
                    ? "Normal Dağılım (CDF)"
                    : "EMPIRICAL_PERCENTILE".equals(supportedMethod)
                        ? "Ampirik Yüzdelik"
                        : "Yetersiz";
            String normalityTr = normalJustified ? "Normal dağılım doğrulandı" : "Normal dağılım doğrulanmadı";
            StringBuilder sb = new StringBuilder();
            sb.append(String.format(tr, "%d yolculuk · %s (%s)", sampleCount, methodTr, normalityTr));
            if (Double.isFinite(meanResidual) && Double.isFinite(stdDevResidual)) {
                sb.append(String.format(tr, "\nOrt. fark: %+.2f · Std sapma: %.2f kWh/100 km",
                        meanResidual, stdDevResidual));
            }
            if (Double.isFinite(jarqueBera)) {
                sb.append(String.format(tr, "\nJarque-Bera: %.2f", jarqueBera));
            }
            return sb.toString();
        }
    }

    public static final class TripDetailPayload {
        public final TripEfficiencyRecord trip;
        public final CalibrationDistribution distribution;

        public TripDetailPayload(TripEfficiencyRecord trip, CalibrationDistribution distribution) {
            this.trip = trip;
            this.distribution = distribution;
        }
    }

    public static final class DriveWatchInfo {
        public final boolean active;
        public final long untilMs;
        public final String source;
        public final long effectivePollIntervalMs;

        public DriveWatchInfo(boolean active, long untilMs, String source, long effectivePollIntervalMs) {
            this.active = active;
            this.untilMs = Math.max(0L, untilMs);
            this.source = source != null ? source : "";
            this.effectivePollIntervalMs = Math.max(0L, effectivePollIntervalMs);
        }
    }

    public static final class AbrpCloudInfo {
        public final boolean enabled;
        public final boolean hasToken;
        public final String maskedToken;
        public final double capacityKwh;
        public final long lastSentAtMs;
        public final String lastStatus;
        public final String lastError;

        public AbrpCloudInfo(boolean enabled, boolean hasToken, String maskedToken, double capacityKwh,
                             long lastSentAtMs, String lastStatus, String lastError) {
            this.enabled = enabled;
            this.hasToken = hasToken;
            this.maskedToken = maskedToken != null ? maskedToken : "";
            this.capacityKwh = Double.isFinite(capacityKwh) && capacityKwh > 0 ? capacityKwh : 88.5;
            this.lastSentAtMs = Math.max(0L, lastSentAtMs);
            this.lastStatus = lastStatus != null ? lastStatus : "";
            this.lastError = lastError != null ? lastError : "";
        }
    }

    public static final class WeeklyCurveInfo {
        public final String weekKey;
        public final long computedAtMs;
        public final long nextRefreshAtMs;
        public final int sampleCount;
        public final boolean isBootstrap;

        public WeeklyCurveInfo(String weekKey, long computedAtMs, long nextRefreshAtMs,
                               int sampleCount, boolean isBootstrap) {
            this.weekKey = weekKey != null ? weekKey : "";
            this.computedAtMs = Math.max(0L, computedAtMs);
            this.nextRefreshAtMs = Math.max(0L, nextRefreshAtMs);
            this.sampleCount = Math.max(0, sampleCount);
            this.isBootstrap = isBootstrap;
        }
    }

    public static final class BackendPollerStatus {
        public final String providerKind;
        public final String configSource;
        public final String maskedVin;
        public final String drivingState;
        public final long lastVehicleMeasuredAtMs;
        public final String modelVersion;
        public final boolean liveSecretsConfigured;
        public final List<String> missingSecrets;
        public final String lastErrorCode;
        public final LatestVehicleSnapshot latestVehicle;
        public final DriveWatchInfo driveWatch;
        public final AbrpCloudInfo abrp;
        public final WeeklyCurveInfo weeklyCurve;

        public BackendPollerStatus(String providerKind, String drivingState,
                                   long lastVehicleMeasuredAtMs, String modelVersion) {
            this(providerKind, drivingState, lastVehicleMeasuredAtMs, modelVersion,
                    true, Collections.emptyList(), "", null);
        }

        public BackendPollerStatus(String providerKind, String drivingState,
                                   long lastVehicleMeasuredAtMs, String modelVersion,
                                   boolean liveSecretsConfigured, List<String> missingSecrets,
                                   String lastErrorCode) {
            this(providerKind, drivingState, lastVehicleMeasuredAtMs, modelVersion,
                    liveSecretsConfigured, missingSecrets, lastErrorCode, null);
        }

        public BackendPollerStatus(String providerKind, String drivingState,
                                   long lastVehicleMeasuredAtMs, String modelVersion,
                                   boolean liveSecretsConfigured, List<String> missingSecrets,
                                   String lastErrorCode, LatestVehicleSnapshot latestVehicle) {
            this(providerKind, "", "", drivingState, lastVehicleMeasuredAtMs, modelVersion,
                    liveSecretsConfigured, missingSecrets, lastErrorCode, latestVehicle, null, null, null);
        }

        public BackendPollerStatus(String providerKind, String configSource, String maskedVin,
                                   String drivingState, long lastVehicleMeasuredAtMs, String modelVersion,
                                   boolean liveSecretsConfigured, List<String> missingSecrets,
                                   String lastErrorCode, LatestVehicleSnapshot latestVehicle) {
            this(providerKind, configSource, maskedVin, drivingState, lastVehicleMeasuredAtMs, modelVersion,
                    liveSecretsConfigured, missingSecrets, lastErrorCode, latestVehicle, null, null, null);
        }

        public BackendPollerStatus(String providerKind, String configSource, String maskedVin,
                                   String drivingState, long lastVehicleMeasuredAtMs, String modelVersion,
                                   boolean liveSecretsConfigured, List<String> missingSecrets,
                                   String lastErrorCode, LatestVehicleSnapshot latestVehicle,
                                   DriveWatchInfo driveWatch, AbrpCloudInfo abrp) {
            this(providerKind, configSource, maskedVin, drivingState, lastVehicleMeasuredAtMs, modelVersion,
                    liveSecretsConfigured, missingSecrets, lastErrorCode, latestVehicle, driveWatch, abrp, null);
        }

        public BackendPollerStatus(String providerKind, String configSource, String maskedVin,
                                   String drivingState, long lastVehicleMeasuredAtMs, String modelVersion,
                                   boolean liveSecretsConfigured, List<String> missingSecrets,
                                   String lastErrorCode, LatestVehicleSnapshot latestVehicle,
                                   DriveWatchInfo driveWatch, AbrpCloudInfo abrp,
                                   WeeklyCurveInfo weeklyCurve) {
            this.providerKind = providerKind != null ? providerKind : "synthetic";
            this.configSource = configSource != null ? configSource : "";
            this.maskedVin = maskedVin != null ? maskedVin : "";
            this.drivingState = drivingState != null ? drivingState : "UNKNOWN";
            this.lastVehicleMeasuredAtMs = lastVehicleMeasuredAtMs;
            this.modelVersion = modelVersion != null ? modelVersion : "";
            this.liveSecretsConfigured = liveSecretsConfigured;
            this.missingSecrets = missingSecrets != null
                    ? Collections.unmodifiableList(new ArrayList<>(missingSecrets))
                    : Collections.emptyList();
            this.lastErrorCode = lastErrorCode != null ? lastErrorCode : "";
            this.latestVehicle = latestVehicle;
            this.driveWatch = driveWatch;
            this.abrp = abrp;
            this.weeklyCurve = weeklyCurve;
        }

        public String formatSummaryTr() {
            if ("live".equalsIgnoreCase(providerKind) && !liveSecretsConfigured) {
                return "Araç bağlantısı bekleniyor";
            }
            if ("TOGG_AUTH_EXPIRED".equals(lastErrorCode)) {
                return "Oturum yenileme gerekli";
            }
            if ("TOGG_VIN_PERMISSION_DENIED".equals(lastErrorCode)) {
                return "Araç erişim yetkisi reddedildi";
            }
            if ("TOGG_VEHICLE_NOT_FOUND".equals(lastErrorCode)) {
                return "Şasi numarası hesapta bulunamadı";
            }
            String stateTr;
            if ("DRIVING".equals(drivingState)) {
                stateTr = "Sürüşte";
            } else if ("PARKED".equals(drivingState)) {
                if (driveWatch != null && driveWatch.active) {
                    stateTr = "bluetooth".equals(driveWatch.source)
                            ? "Sürüş Aktif (BT · 1 dk)"
                            : "Sürüş Aktif (1 dk)";
                } else if (latestVehicle != null && Boolean.TRUE.equals(latestVehicle.isCharging)) {
                    stateTr = "Şarjda (1 dk)";
                } else {
                    stateTr = "Park Halinde";
                }
            } else {
                stateTr = "Beklemede";
            }
            String srcTr = "live".equalsIgnoreCase(providerKind) ? "Canlı" : "Test";
            String vinSuffix = maskedVin.isEmpty() ? "" : " · " + maskedVin;
            return srcTr + " · " + stateTr + vinSuffix;
        }

        public String formatEmptyListMessageTr() {
            if ("live".equalsIgnoreCase(providerKind) && !liveSecretsConfigured) {
                return "Bulut yolculuk kaydını başlatmak için aşağıdan Togg ID hesabınızı bağlayın.";
            }
            if ("live".equalsIgnoreCase(providerKind)) {
                return "Araç bağlantısı etkin. İlk sürüş tamamlandığında kayıtlar burada otomatik görünür.";
            }
            return "Henüz kaydedilmiş yolculuk bulunmuyor.";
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

    public static DriveWatchInfo parseDriveWatchObject(JSONObject obj) {
        if (obj == null) return null;
        return new DriveWatchInfo(
                obj.optBoolean("active", false),
                optLongOrZero(obj, "untilMs"),
                optNonNullString(obj, "source"),
                optLongOrZero(obj, "effectivePollIntervalMs")
        );
    }

    public static AbrpCloudInfo parseAbrpObject(JSONObject obj) {
        if (obj == null) return null;
        return new AbrpCloudInfo(
                obj.optBoolean("enabled", false),
                obj.optBoolean("hasToken", false),
                optNonNullString(obj, "maskedToken"),
                optFiniteDouble(obj, "capacityKwh"),
                optLongOrZero(obj, "lastSentAtMs"),
                optNonNullString(obj, "lastStatus"),
                optNonNullString(obj, "lastError")
        );
    }

    public static WeeklyCurveInfo parseWeeklyCurveObject(JSONObject obj) {
        if (obj == null) return null;
        return new WeeklyCurveInfo(
                optNonNullString(obj, "weekKey"),
                optLongOrZero(obj, "computedAtMs"),
                optLongOrZero(obj, "nextRefreshAtMs"),
                obj.optInt("sampleCount", 0),
                obj.optBoolean("isBootstrap", false)
        );
    }

    public static BackendPollerStatus parseStatusObject(JSONObject st) {
        if (st == null) {
            return new BackendPollerStatus("synthetic", "UNKNOWN", 0L, "");
        }
        List<String> missing = new ArrayList<>();
        JSONArray missingArr = st.optJSONArray("missingSecrets");
        if (missingArr != null) {
            for (int i = 0; i < missingArr.length(); i++) {
                String name = missingArr.optString(i, "").trim();
                if (!name.isEmpty()) missing.add(name);
            }
        }
        LatestVehicleSnapshot latest = parseLatestVehicleSnapshot(st.optJSONObject("latestVehicle"));
        DriveWatchInfo driveWatch = parseDriveWatchObject(st.optJSONObject("driveWatch"));
        AbrpCloudInfo abrp = parseAbrpObject(st.optJSONObject("abrp"));
        WeeklyCurveInfo weeklyCurve = parseWeeklyCurveObject(st.optJSONObject("weeklyCurve"));
        return new BackendPollerStatus(
                st.optString("providerKind", "synthetic"),
                optNonNullString(st, "configSource"),
                optNonNullString(st, "maskedVin"),
                st.optString("drivingState", "UNKNOWN"),
                optLongOrZero(st, "lastVehicleMeasuredAtMs"),
                st.optString("modelVersion", ""),
                st.optBoolean("liveSecretsConfigured", true),
                missing,
                optNonNullString(st, "lastErrorCode"),
                latest,
                driveWatch,
                abrp,
                weeklyCurve);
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
        BackendPollerStatus status = parseStatusObject(root.optJSONObject("status"));
        return new TripListPayload(list, status);
    }

    public static TripEfficiencyRecord parseTripDetailPayload(String jsonBody) throws JSONException {
        return parseTripDetailFullPayload(jsonBody).trip;
    }

    public static TripDetailPayload parseTripDetailFullPayload(String jsonBody) throws JSONException {
        JSONObject root = new JSONObject(jsonBody);
        JSONObject tripObj = root.optJSONObject("trip");
        if (tripObj == null) {
            throw new JSONException("Missing trip object in detail response");
        }
        TripEfficiencyRecord trip = parseTripObject(tripObj);
        CalibrationDistribution distribution = parseCalibrationDistribution(root.optJSONObject("distribution"));
        return new TripDetailPayload(trip, distribution);
    }

    private static LatestVehicleSnapshot parseLatestVehicleSnapshot(JSONObject obj) {
        if (obj == null) return null;
        return new LatestVehicleSnapshot(
                optLongOrZero(obj, "vehicleMeasuredAtMs"),
                optNonNullString(obj, "drivingState"),
                optNullableInt(obj, "batterySoc"),
                optNullableInt(obj, "estimatedRangeKm"),
                optNullableBoolean(obj, "isCharging"),
                optFiniteDouble(obj, "chargePowerKw"),
                optNullableInt(obj, "lowVoltageSoc"),
                optNullableBoolean(obj, "isLocked"),
                optFiniteDouble(obj, "odometerKm"),
                optFiniteDouble(obj, "outsideTempC"),
                optFiniteDouble(obj, "cabinTempC"),
                optFiniteDouble(obj, "latitude"),
                optFiniteDouble(obj, "longitude")
        );
    }

    private static CalibrationDistribution parseCalibrationDistribution(JSONObject obj) {
        if (obj == null) return null;
        return new CalibrationDistribution(
                optNonNullString(obj, "supportedMethod"),
                obj.optBoolean("normalJustified", false),
                obj.optInt("sampleCount", 0),
                optFiniteDouble(obj, "meanResidual"),
                optFiniteDouble(obj, "stdDevResidual"),
                optFiniteDouble(obj, "skewness"),
                optFiniteDouble(obj, "excessKurtosis"),
                optFiniteDouble(obj, "jarqueBera")
        );
    }

    private static Integer optNullableInt(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key) || !obj.has(key)) return null;
        double v = obj.optDouble(key, Double.NaN);
        return Double.isFinite(v) ? (int) Math.round(v) : null;
    }

    private static Boolean optNullableBoolean(JSONObject obj, String key) {
        if (obj == null || obj.isNull(key) || !obj.has(key)) return null;
        return obj.optBoolean(key);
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
