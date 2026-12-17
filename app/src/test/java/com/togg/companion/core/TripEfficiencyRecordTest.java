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
        assertFalse(parsed.status.liveSecretsConfigured);
        assertEquals(2, parsed.status.missingSecrets.size());
        assertEquals("LIVE_SECRETS_MISSING", parsed.status.lastErrorCode);
        assertTrue(parsed.status.formatSummaryTr().contains("TOGG_VIN, TOGG_REFRESH_TOKEN"));
        assertTrue(parsed.status.formatEmptyListMessageTr().contains("npm run setup:togg"));
    }
}
