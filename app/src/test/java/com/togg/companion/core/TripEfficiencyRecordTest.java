package com.togg.companion.core;

import com.togg.companion.data.remote.TripBackendApiClient;

import org.junit.Test;

import static org.junit.Assert.*;

public class TripEfficiencyRecordTest {

    @Test
    public void parsesScoredAndWithheldTripsFromReadOnlyBackendJson() throws Exception {
        String json = "{"
                + "\"status\":{\"providerKind\":\"synthetic\",\"drivingState\":\"PARKED\","
                + "\"lastVehicleMeasuredAtMs\":1763500000000,\"modelVersion\":\"ridge-hvac-v1.0\"},"
                + "\"trips\":["
                + "{"
                + "\"id\":\"syn-trip-013\","
                + "\"startedMeasuredAtMs\":1763498800000,"
                + "\"endedMeasuredAtMs\":1763500000000,"
                + "\"recordedAtMs\":1763500015000,"
                + "\"durationMinutes\":20,"
                + "\"distanceKm\":14.0,"
                + "\"actualConsumptionKwhPer100Km\":17.7,"
                + "\"expectedConsumptionKwhPer100Km\":19.1,"
                + "\"residualKwhPer100Km\":-1.4,"
                + "\"avgSpeedKmh\":42.0,"
                + "\"routeSector\":\"K\","
                + "\"routeBearingDeg\":352.0,"
                + "\"outsideTempMeanC\":7.0,"
                + "\"cabinTempStartC\":8.5,"
                + "\"cabinTempEndC\":21.0,"
                + "\"setpointMeanC\":21.5,"
                + "\"heatingDegreeMinutes\":280.0,"
                + "\"coolingDegreeMinutes\":0.0,"
                + "\"hvacAutoRatio\":0.32,"
                + "\"fanSpeedTimeWeighted\":2.64,"
                + "\"hvacSummary\":\"Otomatik (21,5°C, 6 dk) → Fan 2 (21,5°C, 14 dk)\","
                + "\"hvacSegments\":[{\"labelTr\":\"Otomatik (21,5°C, 6 dk)\"},{\"labelTr\":\"Fan 2 (21,5°C, 14 dk)\"}],"
                + "\"observationCount\":20,"
                + "\"observationCoverageRatio\":0.98,"
                + "\"hvacCoverageRatio\":0.98,"
                + "\"efficiencyScore\":84,"
                + "\"scoringMethod\":\"NORMAL_CDF\","
                + "\"scoreWithheldReason\":null,"
                + "\"dataStatusLabel\":\"Puanlandı\","
                + "\"modelVersion\":\"ridge-hvac-v1.0\","
                + "\"calibrationTripCount\":12,"
                + "\"capturedBetweenPolls\":false"
                + "},"
                + "{"
                + "\"id\":\"syn-trip-016\","
                + "\"startedMeasuredAtMs\":1763600000000,"
                + "\"endedMeasuredAtMs\":1763600180000,"
                + "\"recordedAtMs\":1763600300000,"
                + "\"durationMinutes\":3,"
                + "\"distanceKm\":1.8,"
                + "\"actualConsumptionKwhPer100Km\":20.4,"
                + "\"expectedConsumptionKwhPer100Km\":null,"
                + "\"residualKwhPer100Km\":null,"
                + "\"outsideTempMeanC\":null,"
                + "\"cabinTempStartC\":null,"
                + "\"cabinTempEndC\":null,"
                + "\"setpointMeanC\":null,"
                + "\"hvacSummary\":\"Klima verisi yok (sürüş içi örnek alınamadı)\","
                + "\"observationCount\":0,"
                + "\"observationCoverageRatio\":0.0,"
                + "\"hvacCoverageRatio\":0.0,"
                + "\"efficiencyScore\":null,"
                + "\"scoringMethod\":null,"
                + "\"scoreWithheldReason\":\"INSUFFICIENT_HVAC_DATA\","
                + "\"dataStatusLabel\":\"Klima verisi yetersiz\","
                + "\"modelVersion\":\"ridge-hvac-v1.0\","
                + "\"calibrationTripCount\":14,"
                + "\"capturedBetweenPolls\":true"
                + "}"
                + "]}";

        TripEfficiencyRecord.TripListPayload parsed = TripEfficiencyRecord.parseTripsPayload(json);
        assertEquals(2, parsed.trips.size());
        assertTrue(parsed.status.formatSummaryTr().contains("Park Halinde"));

        TripEfficiencyRecord scored = parsed.trips.get(0);
        assertTrue(scored.hasScore());
        assertEquals(Integer.valueOf(84), scored.efficiencyScore);
        assertEquals("Normal Dağılım (Çan Eğrisi · CDF)", scored.getScoringMethodLabelTr());
        assertEquals(2, scored.hvacSegmentLabels.size());
        assertEquals(19.1, scored.expectedConsumptionKwhPer100Km, 0.01);

        TripEfficiencyRecord withheld = parsed.trips.get(1);
        assertFalse(withheld.hasScore());
        assertNull(withheld.efficiencyScore);
        assertTrue(Double.isNaN(withheld.expectedConsumptionKwhPer100Km));
        assertEquals("Klima verisi yetersiz", withheld.dataStatusLabel);
        assertTrue(withheld.capturedBetweenPolls);
    }

    @Test
    public void backendBaseUrlEnforcesHttpsAndRejectsEmbeddedCredentials() {
        assertEquals("https://trips.example.workers.dev",
                TripBackendApiClient.normalizeAndValidateBaseUrl("https://trips.example.workers.dev/api/v1/trips/"));
        assertEquals("https://trips.example.workers.dev",
                TripBackendApiClient.normalizeAndValidateBaseUrl("https://trips.example.workers.dev/api/v1/config"));
        assertEquals("https://trips.example.workers.dev",
                TripBackendApiClient.normalizeAndValidateBaseUrl("https://trips.example.workers.dev/api/v1/status/"));
        assertEquals("http://127.0.0.1:8787",
                TripBackendApiClient.normalizeAndValidateBaseUrl("http://127.0.0.1:8787/"));
        assertEquals("http://10.0.2.2:8787",
                TripBackendApiClient.normalizeAndValidateBaseUrl("http://10.0.2.2:8787"));

        try {
            TripBackendApiClient.normalizeAndValidateBaseUrl("http://trips.example.workers.dev");
            fail("Remote cleartext HTTP must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }

        try {
            TripBackendApiClient.normalizeAndValidateBaseUrl("https://user:secret@trips.example.workers.dev");
            fail("Embedded URL credentials must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("parola"));
        }
    }

    @Test
    public void parsesLiveMissingSecretsStatusAndFormatsTurkishGuidance() throws Exception {
        String json = "{"
                + "\"trips\":[],"
                + "\"status\":{"
                + "\"providerKind\":\"live\","
                + "\"configSource\":\"none\","
                + "\"liveSecretsConfigured\":false,"
                + "\"missingSecrets\":[\"TOGG_VIN\",\"TOGG_REFRESH_TOKEN\"],"
                + "\"drivingState\":\"UNKNOWN\","
                + "\"lastVehicleMeasuredAtMs\":null,"
                + "\"lastErrorCode\":\"LIVE_SECRETS_MISSING\","
                + "\"modelVersion\":\"ridge-hvac-v1.0\""
                + "}}";

        TripEfficiencyRecord.TripListPayload parsed = TripEfficiencyRecord.parseTripsPayload(json);
        assertTrue(parsed.trips.isEmpty());
        assertEquals("live", parsed.status.providerKind);
        assertEquals("none", parsed.status.configSource);
        assertFalse(parsed.status.liveSecretsConfigured);
        assertEquals(2, parsed.status.missingSecrets.size());
        assertEquals("LIVE_SECRETS_MISSING", parsed.status.lastErrorCode);
        assertEquals("Araç bağlantısı bekleniyor", parsed.status.formatSummaryTr());
        assertTrue(parsed.status.formatEmptyListMessageTr().contains("Togg ID"));
    }

    @Test
    public void parsesLatestVehicleSnapshotAndCalibrationDistribution() throws Exception {
        String listJson = "{"
                + "\"trips\":[],"
                + "\"status\":{"
                + "\"providerKind\":\"live\","
                + "\"configSource\":\"app\","
                + "\"maskedVin\":\"NL1••••••••••8899\","
                + "\"liveSecretsConfigured\":true,"
                + "\"drivingState\":\"PARKED\","
                + "\"lastVehicleMeasuredAtMs\":1763500000000,"
                + "\"modelVersion\":\"ridge-hvac-v1.0\","
                + "\"latestVehicle\":{"
                + "\"vehicleMeasuredAtMs\":1763500000000,"
                + "\"drivingState\":\"PARKED\","
                + "\"batterySoc\":78,"
                + "\"estimatedRangeKm\":392,"
                + "\"isCharging\":true,"
                + "\"chargePowerKw\":11.2,"
                + "\"lowVoltageSoc\":91,"
                + "\"isLocked\":true,"
                + "\"odometerKm\":14280.5,"
                + "\"outsideTempC\":14.0,"
                + "\"cabinTempC\":20.5,"
                + "\"latitude\":41.0082,"
                + "\"longitude\":28.9784"
                + "}}}";
        TripEfficiencyRecord.TripListPayload listPayload = TripEfficiencyRecord.parseTripsPayload(listJson);
        assertEquals("app", listPayload.status.configSource);
        assertEquals("NL1••••••••••8899", listPayload.status.maskedVin);
        assertTrue(listPayload.status.formatSummaryTr().contains("NL1••••••••••8899"));
        assertNotNull(listPayload.status.latestVehicle);
        assertEquals(Integer.valueOf(78), listPayload.status.latestVehicle.batterySoc);
        assertEquals(Integer.valueOf(392), listPayload.status.latestVehicle.estimatedRangeKm);
        assertEquals(Boolean.TRUE, listPayload.status.latestVehicle.isCharging);
        assertEquals(11.2, listPayload.status.latestVehicle.chargePowerKw, 0.01);
        assertTrue(listPayload.status.latestVehicle.hasUsableCoordinates());
        assertEquals("Park Halinde", listPayload.status.latestVehicle.formatDrivingStateTr());

        String detailJson = "{"
                + "\"trip\":{"
                + "\"id\":\"trip-1\",\"endedMeasuredAtMs\":1763500000000,"
                + "\"durationMinutes\":25,\"distanceKm\":18.0,"
                + "\"actualConsumptionKwhPer100Km\":17.4,"
                + "\"efficiencyScore\":62,"
                + "\"scoringMethod\":\"NORMAL_CDF\""
                + "},"
                + "\"distribution\":{"
                + "\"supportedMethod\":\"NORMAL_CDF\","
                + "\"normalJustified\":true,"
                + "\"sampleCount\":18,"
                + "\"meanResidual\":-0.15,"
                + "\"stdDevResidual\":1.42,"
                + "\"skewness\":0.11,"
                + "\"excessKurtosis\":-0.25,"
                + "\"jarqueBera\":0.48"
                + "}}";
        TripEfficiencyRecord.TripDetailPayload detail = TripEfficiencyRecord.parseTripDetailFullPayload(detailJson);
        assertEquals("trip-1", detail.trip.id);
        assertNotNull(detail.distribution);
        assertEquals(18, detail.distribution.sampleCount);
        assertTrue(detail.distribution.normalJustified);
        String distText = detail.distribution.formatSummaryTr();
        assertTrue(distText.contains("18 yolculuk"));
        assertTrue(distText.contains("Normal Dağılım (CDF)"));
        assertTrue(distText.contains("Jarque-Bera"));
    }

    @Test
    public void parsesDriveWatchAndCloudAbrpStatusAndNormalizesNewEndpoints() throws Exception {
        assertEquals("https://trips.example.workers.dev",
                TripBackendApiClient.normalizeAndValidateBaseUrl("https://trips.example.workers.dev/api/v1/drive-watch"));
        assertEquals("https://trips.example.workers.dev",
                TripBackendApiClient.normalizeAndValidateBaseUrl("https://trips.example.workers.dev/api/v1/abrp/send-now"));
        assertEquals("https://trips.example.workers.dev",
                TripBackendApiClient.normalizeAndValidateBaseUrl("https://trips.example.workers.dev/api/v1/abrp/"));

        String manualWatchJson = "{"
                + "\"trips\":[],"
                + "\"status\":{"
                + "\"providerKind\":\"live\","
                + "\"liveSecretsConfigured\":true,"
                + "\"drivingState\":\"PARKED\","
                + "\"modelVersion\":\"ridge-hvac-v1.0\","
                + "\"driveWatch\":{\"active\":true,\"untilMs\":1798150000000,\"source\":\"manual\",\"effectivePollIntervalMs\":60000},"
                + "\"abrp\":{\"enabled\":true,\"hasToken\":true,\"maskedToken\":\"••••9999\",\"capacityKwh\":88.5,\"lastSentAtMs\":1798149000000,\"lastStatus\":\"OK\",\"lastError\":null}"
                + "}}";
        TripEfficiencyRecord.TripListPayload manualPayload = TripEfficiencyRecord.parseTripsPayload(manualWatchJson);
        assertNotNull(manualPayload.status.driveWatch);
        assertTrue(manualPayload.status.driveWatch.active);
        assertEquals("manual", manualPayload.status.driveWatch.source);
        assertEquals(60000L, manualPayload.status.driveWatch.effectivePollIntervalMs);
        assertEquals("Canlı · Sürüş Aktif (1 dk)", manualPayload.status.formatSummaryTr());
        assertNotNull(manualPayload.status.abrp);
        assertTrue(manualPayload.status.abrp.enabled);
        assertTrue(manualPayload.status.abrp.hasToken);
        assertEquals("••••9999", manualPayload.status.abrp.maskedToken);

        String btWatchJson = manualWatchJson.replace("\"source\":\"manual\"", "\"source\":\"bluetooth\"");
        TripEfficiencyRecord.TripListPayload btPayload = TripEfficiencyRecord.parseTripsPayload(btWatchJson);
        assertEquals("Canlı · Sürüş Aktif (BT · 1 dk)", btPayload.status.formatSummaryTr());
    }

    @Test
    public void scoreTierAndPercentFormattingMatchSpec() {
        assertEquals(TripEfficiencyRecord.ScoreTier.GRAY, TripEfficiencyRecord.resolveScoreTier(null));
        assertEquals(TripEfficiencyRecord.ScoreTier.RED, TripEfficiencyRecord.resolveScoreTier(0));
        assertEquals(TripEfficiencyRecord.ScoreTier.RED, TripEfficiencyRecord.resolveScoreTier(30));
        assertEquals(TripEfficiencyRecord.ScoreTier.AMBER, TripEfficiencyRecord.resolveScoreTier(31));
        assertEquals(TripEfficiencyRecord.ScoreTier.AMBER, TripEfficiencyRecord.resolveScoreTier(60));
        assertEquals(TripEfficiencyRecord.ScoreTier.BLUE, TripEfficiencyRecord.resolveScoreTier(61));
        assertEquals(TripEfficiencyRecord.ScoreTier.BLUE, TripEfficiencyRecord.resolveScoreTier(80));
        assertEquals(TripEfficiencyRecord.ScoreTier.GREEN, TripEfficiencyRecord.resolveScoreTier(81));
        assertEquals(TripEfficiencyRecord.ScoreTier.GREEN, TripEfficiencyRecord.resolveScoreTier(100));
        assertEquals("—", TripEfficiencyRecord.formatScorePercent(null));
        assertEquals("%0", TripEfficiencyRecord.formatScorePercent(-5));
        assertEquals("%74", TripEfficiencyRecord.formatScorePercent(74));
        assertEquals("%100", TripEfficiencyRecord.formatScorePercent(120));
    }

    @Test
    public void parsesWeeklyCurveMetadataWhenPresent() throws Exception {
        String json = "{"
                + "\"trips\":[],"
                + "\"status\":{"
                + "\"providerKind\":\"live\","
                + "\"liveSecretsConfigured\":true,"
                + "\"drivingState\":\"PARKED\","
                + "\"modelVersion\":\"ridge-hvac-v1.0\","
                + "\"weeklyCurve\":{\"weekKey\":\"2026-12-28\",\"computedAtMs\":1798426800000,\"nextRefreshAtMs\":1799031600000,\"sampleCount\":14,\"isBootstrap\":false}"
                + "}}";
        TripEfficiencyRecord.TripListPayload payload = TripEfficiencyRecord.parseTripsPayload(json);
        assertNotNull(payload.status.weeklyCurve);
        assertEquals("2026-12-28", payload.status.weeklyCurve.weekKey);
        assertEquals(14, payload.status.weeklyCurve.sampleCount);
        assertFalse(payload.status.weeklyCurve.isBootstrap);
    }

    @Test
    public void parsesOdoSegmentBoundsKm() {
        double[] bounds = TripEfficiencyRecord.parseOdoSegmentBoundsKm("odo-seg-710316-713882");
        assertNotNull(bounds);
        assertEquals(7103.16, bounds[0], 0.001);
        assertEquals(7138.82, bounds[1], 0.001);
        assertNull(TripEfficiencyRecord.parseOdoSegmentBoundsKm("odo-35779-17.01-29-30.0"));
        assertNull(TripEfficiencyRecord.parseOdoSegmentBoundsKm("syn-trip-001"));
        assertNull(TripEfficiencyRecord.parseOdoSegmentBoundsKm("odo-seg-bad-input"));
    }
}
