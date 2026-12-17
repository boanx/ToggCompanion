package com.togg.companion.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class TelemetryParserTest {

    @Test public void nestedVehicleEcoModeDoesNotBecomeComfort() {
        VehicleTelemetry t = TelemetryParser.parse("{\"data\":{\"telemetry\":{\"driveMode\":{\"content\":{\"driveModeState\":{\"driveMode\":\"DRIVEMODE_ECO\"}}}}}}", "VIN", "PLATE");
        assertEquals("Eco", t.driveMode);
        assertEquals("Eco", DriveMode.label(t.driveMode));
    }
    @Test public void absentAndUnavailableModesNeverDefaultToComfort() {
        assertEquals("", TelemetryParser.parse("{\"data\":{\"telemetry\":{}}}", "VIN", "PLATE").driveMode);
        assertEquals("", TelemetryParser.parse("{\"data\":{\"telemetry\":{\"driveMode\":\"DRIVEMODE_SNA\"}}}", "VIN", "PLATE").driveMode);
    }
    @Test public void modeEnumLabelAliasIsParsedWithoutGuessingNumericValues() {
        assertEquals("Eco", TelemetryParser.parse("{\"data\":{\"telemetry\":{\"driveMode\":{\"driveModeEnumValue\":\"DRIVEMODE_ECO\"}}}}", "VIN", "PLATE").driveMode);
        assertEquals("", TelemetryParser.parse("{\"data\":{\"telemetry\":{\"driveMode\":1}}}", "VIN", "PLATE").driveMode);
    }
    @Test public void durationUnitsArePreservedForAllThreeTripTabs() {
        VehicleTelemetry t = TelemetryParser.parse("{\"data\":{\"telemetry\":{},\"lastTripInfo\":{"
                + "\"currentTrip\":{\"duration\":{\"hours\":0,\"minutes\":35}},"
                + "\"lastChargeTrip\":{\"duration\":{\"hours\":1,\"minutes\":35}},"
                + "\"myTrip\":{\"duration\":{\"hours\":0,\"minutes\":32}}}}}", "VIN", "PLATE");
        assertEquals(35, t.currentTrip.durationMinutes);
        assertEquals(95, t.lastChargeTrip.durationMinutes);
        assertEquals(32, t.myTrip.durationMinutes);
    }
    @Test public void flatAndLongMinuteValuesAreNeverDividedByTen() {
        String[] inputs = {"\"durationMinutes\":35", "\"minutes\":220", "\"duration\":720", "\"hours\":1,\"durationMinutes\":95", "\"hours\":1,\"duration\":95"};
        int[] expected = {35, 220, 720, 95, 95};
        for (int i = 0; i < inputs.length; i++) {
            VehicleTelemetry t = TelemetryParser.parse("{\"data\":{\"telemetry\":{},\"lastTripInfo\":{\"myTrip\":{" + inputs[i] + "}}}}", "VIN", "PLATE");
            assertEquals(expected[i], t.myTrip.durationMinutes);
        }
    }
    @Test public void hourOnlyDurationAndMissingChargeDurationAreNotInvented() {
        VehicleTelemetry t = TelemetryParser.parse("{\"data\":{\"telemetry\":{},\"lastTripInfo\":{\"myTrip\":{\"duration\":{\"hours\":2}},\"lastChargeTrip\":{}}}}", "VIN", "PLATE");
        assertEquals(120, t.myTrip.durationMinutes);
        assertEquals(0, t.lastChargeTrip.durationMinutes);
    }
    @Test public void vehicleOdometerDoesNotComeFromTripRecords() {
        VehicleTelemetry telemetry = TelemetryParser.parse("{\"data\":{\"telemetry\":{\"odometerStatus\":{\"odometerStatusContent\":{\"odometer\":{\"odometerValue\":16387900}}}},\"lastTripInfo\":{\"myTrip\":{\"distance\":4500},\"currentTrip\":{\"distance\":1200}}}}", "VIN", "PLATE");
        assertEquals(16387L, telemetry.odometerKm);
        assertNotEquals(telemetry.myTrip.distanceKm, telemetry.odometerKm, 0.001);
    }
    @Test public void missingOdometerDoesNotInventAMileage() {
        assertEquals(0L, TelemetryParser.parse("{\"data\":{\"telemetry\":{},\"lastTripInfo\":{\"myTrip\":{\"distance\":100000}}}}", "VIN", "PLATE").odometerKm);
    }
    @Test public void explicitKilometersAreNotMistakenForMeters() {
        assertEquals(75000L, TelemetryParser.parse("{\"data\":{\"telemetry\":{\"odometerKm\":75000}}}", "VIN", "PLATE").odometerKm);
    }
    @Test
    public void testReadyToDriveFromVehicleStatus() {
        assertTrue(TelemetryParser.parse("{\"data\":{\"telemetry\":{\"vehicleStatus\":{\"vehicleStatusValueEnum\":\"READY\"}}}}", "VIN", "PLATE").isReadyToDrive);
        assertTrue(TelemetryParser.parse("{\"data\":{\"telemetry\":{\"vehicleStatus\":{\"vehicleStatusValueEnum\":\"DRIVE\"}}}}", "VIN", "PLATE").isReadyToDrive);
    }

    @Test
    public void testReadyToDriveFromPositiveSpeed() {
        assertTrue(TelemetryParser.parse("{\"data\":{\"telemetry\":{\"vehicleSpeed\":1}}}", "VIN", "PLATE").isReadyToDrive);
    }

    @Test
    public void testReadyToDriveFromBooleanFlag() {
        assertTrue(TelemetryParser.parse("{\"data\":{\"telemetry\":{\"isReadyToDrive\":true}}}", "VIN", "PLATE").isReadyToDrive);
    }

    @Test public void negativeAndAccessoryStatesAreNotReady() {
        for (String status : new String[]{"NOT_READY", "INACTIVE", "IGNITION_OFF", "ACCESSORY"}) {
            String json = "{\"data\":{\"telemetry\":{\"vehicleStatus\":{\"vehicleStatusValueEnum\":\""
                    + status + "\"},\"powerMode\":\"" + status + "\"}}}";
            assertFalse(status, TelemetryParser.parse(json, "VIN", "PLATE").isReadyToDrive);
        }
        assertFalse(TelemetryParser.parse("{\"data\":{\"telemetry\":{\"powerMode\":\"ON\"}}}", "VIN", "PLATE").isReadyToDrive);
    }

    @Test public void explicitNotReadyOverridesOtherSignals() {
        assertFalse(TelemetryParser.parse("{\"data\":{\"telemetry\":{\"isReadyToDrive\":false,\"powerMode\":\"READY\",\"vehicleSpeed\":1}}}", "VIN", "PLATE").isReadyToDrive);
    }

    @Test public void missingCoordinateDoesNotCreateAUsableLocation() {
        VehicleTelemetry missingLat = TelemetryParser.parse("{\"data\":{\"telemetry\":{\"location\":{\"longitude\":32.8}}}}", "VIN", "PLATE");
        assertEquals(0.0, missingLat.latitude, 0.0);
        assertEquals(0.0, missingLat.longitude, 0.0);
        VehicleTelemetry south = TelemetryParser.parse("{\"data\":{\"telemetry\":{\"location\":{\"latitude\":-33.8,\"longitude\":151.2}}}}", "VIN", "PLATE");
        assertEquals(-33.8, south.latitude, 0.0);
        assertEquals(151.2, south.longitude, 0.0);
    }

    @Test
    public void testParseTimestampIsoVariantsAndEpochs() {
        long expected = java.time.Instant.parse("2026-10-01T10:15:30Z").toEpochMilli();
        assertEquals(expected, TelemetryParser.parseTimestamp("2026-10-01T10:15:30Z", -1));
        assertEquals(expected, TelemetryParser.parseTimestamp("2026-10-01T13:15:30+03:00", -1));
        assertEquals(expected + 123, TelemetryParser.parseTimestamp("2026-10-01T10:15:30.123Z", -1));
        assertEquals(java.time.LocalDateTime.parse("2026-10-01T10:15:30")
                .atZone(java.time.ZoneId.of("Europe/Istanbul")).toInstant().toEpochMilli(),
                TelemetryParser.parseTimestamp("2026-10-01T10:15:30", -1));
        assertEquals(1727777730000L, TelemetryParser.parseTimestamp(1727777730000L, -1));
        assertEquals(1727777730000L, TelemetryParser.parseTimestamp("1727777730", -1));
    }

    @Test
    public void testVehicleUpdatedOnIsNotSyncTimestamp() {
        String json = "{\"data\":{\"telemetry\":{\"updatedOn\":\"2026-10-01T10:15:30\",\"batterySoc\":82}}}";
        VehicleTelemetry telemetry = TelemetryParser.parse(json, "VIN", "PLATE");
        assertEquals(0L, telemetry.timestampMillis);
    }

    @Test
    public void testTurkishVehicleSyncDates() {
        long expected = java.time.LocalDateTime.of(2026, 9, 30, 15, 50)
                .atZone(java.time.ZoneId.of("Europe/Istanbul")).toInstant().toEpochMilli();
        assertEquals(expected, TelemetryParser.parseTimestamp("30 Eylül 2026 - 15:50", -1));
        assertEquals(expected, TelemetryParser.parseTimestamp("30.09.2026 15:50", -1));
        assertEquals(expected, TelemetryParser.parse("{\"data\":{\"dateFormat\":\"30 Eylül 2026 - 15:50\",\"telemetry\":{\"updatedOn\":\"2026-10-01T10:15:30Z\"}}}", "VIN", "PLATE").timestampMillis);
        assertEquals(expected, TelemetryParser.parse("{\"timestamp\":\"30.09.2026 15:50\",\"data\":{\"telemetry\":{}}}", "VIN", "PLATE").timestampMillis);
    }

    @Test
    public void testComponentProducedOnAndLocalStateChangesKeepVehicleSync() {
        String json = "{\"data\":{\"telemetry\":{\"updatedOn\":\"2026-10-01T12:00:00Z\","
                + "\"battery\":{\"producedOn\":\"2026-09-30T12:50:00Z\"}}}}";
        VehicleTelemetry telemetry = TelemetryParser.parse(json, "VIN", "PLATE");
        long expected = java.time.Instant.parse("2026-09-30T12:50:00Z").toEpochMilli();
        assertEquals(expected, telemetry.timestampMillis);
        assertEquals(expected, telemetry.withLock(false).withTrunk(true).withReadyToDrive(true).timestampMillis);
    }

    @Test
    public void testProducedOnPrioritizedOverUpdatedOn() {
        String json = "{\"data\":{\"telemetry\":{" +
                "\"updatedOn\":\"2026-10-01T10:15:30Z\"," +
                "\"tirePressureSensors\":{\"producedOn\":\"2026-10-01T09:00:00Z\"}," +
                "\"batterySoc\":82}}}";
        VehicleTelemetry telemetry = TelemetryParser.parse(json, "VIN", "PLATE");
        assertEquals(java.time.Instant.parse("2026-10-01T09:00:00Z").toEpochMilli(), telemetry.timestampMillis);
    }

    @Test
    public void testRootVehicleTimestampIsParsed() {
        String json = "{\"data\":{\"timestamp\":\"2026-10-01T10:15:30Z\",\"telemetry\":{\"batterySoc\":82}}}";
        VehicleTelemetry telemetry = TelemetryParser.parse(json, "VIN", "PLATE");
        assertEquals(java.time.Instant.parse("2026-10-01T10:15:30Z").toEpochMilli(), telemetry.timestampMillis);
    }

    @Test
    public void testRootVehicleTimestampPrecedesSensorTimestamp() {
        String json = "{\"data\":{\"timestamp\":\"2026-10-01T10:15:30Z\",\"telemetry\":{" +
                "\"updatedOn\":\"2026-10-01T11:00:00Z\",\"tirePressureSensors\":{\"producedOn\":\"2026-10-01T09:00:00Z\"}}}}";
        VehicleTelemetry telemetry = TelemetryParser.parse(json, "VIN", "PLATE");
        assertEquals(java.time.Instant.parse("2026-10-01T10:15:30Z").toEpochMilli(), telemetry.timestampMillis);
    }

    @Test
    public void testRealToggOdometerMetersConvertedToKilometers() {
        String json = "{\"data\":{\"telemetry\":{\"odometerStatus\":{" +
                "\"odometerStatusContent\":{\"odometer\":{\"odometerValue\":536384}}}}}}";
        VehicleTelemetry telemetry = TelemetryParser.parse(json, "VIN", "PLATE");
        assertEquals(536L, telemetry.odometerKm);
        // A lifetime odometer is not the distance of a missing My Trip record.
        assertEquals(0.0, telemetry.myTrip.distanceKm, 0.001);
    }

    @Test
    public void testMissingVehicleTimestampIsNotInvented() {
        VehicleTelemetry telemetry = TelemetryParser.parse("{\"data\":{\"telemetry\":{\"batterySoc\":82}}}", "VIN", "PLATE");
        assertEquals(0L, telemetry.timestampMillis);
    }

    @Test
    public void testDefaultDemoSnapshot() {
        VehicleTelemetry t = TelemetryParser.createDemoSnapshot("T10F-001", "34 TOGG 10");
        assertNotNull(t);
        assertEquals("T10F-001", t.vin);
        assertEquals("34 TOGG 10", t.plate);
        assertEquals(82, t.batterySocPercent);
        assertEquals(426, t.estimatedRangeKm);
        assertEquals(94, t.lowVoltage12vPercent);
        assertFalse(t.is12vBatteryLow());
        assertFalse(t.isAnyTireLow());
        assertEquals(2.5, t.tirePressureFL, 0.01);
        assertEquals(2.6, t.tirePressureRR, 0.01);
    }

    @Test
    public void testJsonParsingStandardPayload() {
        String json = "{\n" +
                "  \"data\": {\n" +
                "    \"vin\": \"T10F-VIN-TEST\",\n" +
                "    \"plate\": \"06 TGG 99\",\n" +
                "    \"batterySoc\": 88,\n" +
                "    \"estimatedRange\": 450,\n" +
                "    \"isCharging\": true,\n" +
                "    \"chargePowerKw\": 22.0,\n" +
                "    \"lowVoltageSoc\": 96,\n" +
                "    \"cabinTemperature\": 21.0,\n" +
                "    \"targetHvacTemperature\": 20.5,\n" +
                "    \"outdoorTemperature\": 15.0,\n" +
                "    \"tirePressure\": {\n" +
                "      \"fl\": 2.4,\n" +
                "      \"fr\": 2.4,\n" +
                "      \"rl\": 2.5,\n" +
                "      \"rr\": 2.5\n" +
                "    },\n" +
                "    \"tireTemperature\": {\n" +
                "      \"fl\": 20,\n" +
                "      \"fr\": 20,\n" +
                "      \"rl\": 21,\n" +
                "      \"rr\": 21\n" +
                "    },\n" +
                "    \"odometer\": 5500,\n" +
                "    \"isLocked\": true\n" +
                "  }\n" +
                "}";

        VehicleTelemetry t = TelemetryParser.parse(json, "FALLBACK", "FALLBACK");
        assertNotNull(t);
        assertEquals("T10F-VIN-TEST", t.vin);
        assertEquals("06 TGG 99", t.plate);
        assertEquals(88, t.batterySocPercent);
        assertEquals(450, t.estimatedRangeKm);
        assertTrue(t.isCharging);
        assertEquals(22.0, t.chargePowerKw, 0.1);
        assertEquals(96, t.lowVoltage12vPercent);
        assertEquals(2.4, t.tirePressureFL, 0.01);
        assertEquals(2.5, t.tirePressureRR, 0.01);
        assertEquals(5500L, t.odometerKm);
        assertTrue(t.isLocked);
    }

    @Test
    public void testLow12vBatteryWarning() {
        VehicleTelemetry critical = new VehicleTelemetry(
                "VIN", "PLATE", 50, 200, false, 0.0,
                45, // 12V is 45% -> should warn!
                20.0, 20.0, 15.0,
                2.4, 20, 2.4, 20, 2.5, 20, 2.5, 20,
                1000, true, System.currentTimeMillis()
        );
        assertTrue("45% should trigger 12V warning", critical.is12vBatteryLow());

        VehicleTelemetry safe = new VehicleTelemetry(
                "VIN", "PLATE", 50, 200, false, 0.0,
                85, // 12V is 85% -> safe
                20.0, 20.0, 15.0,
                2.4, 20, 2.4, 20, 2.5, 20, 2.5, 20,
                1000, true, System.currentTimeMillis()
        );
        assertFalse("85% should not trigger 12V warning", safe.is12vBatteryLow());
    }

    @Test
    public void testLowTirePressureWarning() {
        VehicleTelemetry flatTire = new VehicleTelemetry(
                "VIN", "PLATE", 80, 400, false, 0.0,
                90,
                20.0, 20.0, 15.0,
                1.8, 20, // 1.8 bar -> dangerously low!
                2.5, 20, 2.5, 20, 2.5, 20,
                1000, true, System.currentTimeMillis()
        );
        assertTrue("1.8 bar should trigger TPMS warning", flatTire.isAnyTireLow());
    }

    @Test
    public void malformedTelemetryDoesNotBecomeDemoData() {
        assertNull(TelemetryParser.parse("{invalid:json", "DEF-VIN", "DEF-PLATE"));
        assertNull(TelemetryParser.parse("", "DEF-VIN", "DEF-PLATE"));
        assertNull(TelemetryParser.parse(null, "DEF-VIN", "DEF-PLATE"));
    }

    @Test
    public void parsesRealToggOdometerTemperaturesPlateNumberWarningsAndMetadata() {
        String json = "{"
                + "\"data\":{"
                + "\"vin\":\"NL1T10F0000001234\","
                + "\"plateNumber\":\"34 TOGG 2026\","
                + "\"model\":\"T10F\","
                + "\"year\":\"2026\","
                + "\"color\":\"Kula\","
                + "\"versionInfo\":{\"version\":\"1.7.2\"},"
                + "\"cpdInfo\":{\"cpd1\":false,\"cpd2\":true},"
                + "\"telemetry\":{"
                + "\"breakWarning\":true,"
                + "\"engineWarning\":false,"
                + "\"battery\":{\"content\":{\"batteryStateOfCharge\":{\"batteryStateOfChargeValue\":77},"
                + "\"temperature\":26.4,\"cycle\":48}},"
                + "\"odometerStatus\":{\"odometerStatusContent\":{"
                + "\"odometer\":{\"odometerValue\":12400000},"
                + "\"outsideTemp\":{\"outsideTempValue\":18.5},"
                + "\"insideTemp\":{\"insideTempValue\":23.0}}},"
                + "\"tireTemperature\":{\"tireTemperatureContent\":{"
                + "\"frontLeftTireTemp\":{\"frontLeftTireTempValue\":402.8},"
                + "\"frontRightTireTemp\":{\"frontRightTireTempValue\":27.0}}},"
                + "\"tirePressureSensors\":{\"content\":{"
                + "\"frontLeftTireSensorFailureStatus\":\"NO_FAILURE\","
                + "\"rearRightTireSensorFailureStatus\":\"SENSOR_FAILURE\"}}"
                + "}}}";
        VehicleTelemetry t = TelemetryParser.parse(json, "FALLBACK", "FALLBACK");
        assertNotNull(t);
        assertEquals("34 TOGG 2026", t.plate);
        assertEquals("T10F", t.vehicleModel);
        assertEquals("2026", t.vehicleYear);
        assertEquals("Kula", t.vehicleColor);
        assertEquals("1.7.2", t.firmwareVersion);
        assertTrue(t.cpdDetected);
        assertTrue(t.brakeWarning);
        assertFalse(t.engineWarning);
        assertEquals(26.4, t.batteryTempCelsius, 0.01);
        assertEquals(48, t.batteryCycleCount);
        assertEquals(23.0, t.cabinTempCelsius, 0.01);
        assertEquals(18.5, t.outdoorTempCelsius, 0.01);
        assertFalse("402.8 SNA sentinel must not render as 403 C", VehicleTelemetry.hasKnownTireTemp(t.tireTempFL));
        assertEquals(27, t.tireTempFR);
        assertFalse("Rear-right sensor failure must mark tpmsSensorOk=false", t.tpmsSensorOk);
    }

    @Test
    public void missingCloudTemperaturesStayNaNAndNoFailureTpmsStaysHealthy() {
        String json = "{\"data\":{\"telemetry\":{\"battery\":{\"content\":{\"temperature\":29.0}},"
                + "\"tirePressureSensors\":{\"content\":{"
                + "\"frontLeftTireSensorFailureStatus\":\"TIRE_SENSOR_NO_FAILURE\","
                + "\"frontRightTireSensorFailureStatus\":\"NO_ERROR\"}}}}}";
        VehicleTelemetry t = TelemetryParser.parse(json, "VIN", "PLATE");
        assertNotNull(t);
        assertEquals("Battery pack temp must not leak into cabin temp", 29.0, t.batteryTempCelsius, 0.01);
        assertTrue(Double.isNaN(t.cabinTempCelsius));
        assertTrue(Double.isNaN(t.outdoorTempCelsius));
        assertTrue(t.tpmsSensorOk);
    }

    @Test
    public void smartAccessStatusOverlayPreservesIndividualOpenWindowsAndCapabilities() {
        VehicleTelemetry base = TelemetryParser.parse("{\"data\":{\"versionInfo\":{\"version\":\"1.6.0\"},\"telemetry\":{\"batterySoc\":65}}}", "VIN", "PLATE");
        byte[] rawStatus = new byte[]{
                1, // canStart
                1, // isInRange
                1, // lockState = CLOSED
                0, 1, 0, 0, // ajarCoDriver = true
                0, // ajarTrunkLid = false
                1, 0, 0, 1, // windowFrontLeft = true, windowRearRight = true
                1, // canETGOpen = IN_RANGE
                1, // canWindowOpenClose = IN_RANGE
                2  // vehStat = AWAKE
        };
        SmartAccessProtocol.RawStatus decoded = SmartAccessProtocol.decodeSignedStatus(
                java.util.Arrays.copyOf(rawStatus, SmartAccessProtocol.SIGNED_STATUS_LENGTH)).status;
        VehicleTelemetry overlaid = base.withSmartAccessStatus(decoded).withLocation(41.0, 29.0, "Istanbul");
        assertTrue(overlaid.hasBleWindowTelemetry);
        assertTrue(overlaid.windowOpenFL);
        assertFalse(overlaid.windowOpenFR);
        assertFalse(overlaid.windowOpenRL);
        assertTrue(overlaid.windowOpenRR);
        assertTrue(overlaid.windowsOpen);
        assertTrue(overlaid.isAnyWindowOpen());
        assertTrue(overlaid.getOpenWindowsSummary().contains("Sol Ön"));
        assertTrue(overlaid.getOpenWindowsSummary().contains("Sağ Arka"));
        assertTrue(overlaid.doorOpenFR);
        assertTrue(overlaid.bleInRange);
        assertTrue(overlaid.bleCanStart);
        assertTrue(overlaid.bleCanTrunkOpen);
        assertTrue(overlaid.bleCanWindowControl);
        assertEquals("AWAKE", overlaid.blePowerState);
        assertEquals("1.6.0", overlaid.firmwareVersion);
    }
}
