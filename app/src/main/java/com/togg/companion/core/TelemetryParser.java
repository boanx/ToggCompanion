package com.togg.companion.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Parses JSON payloads returned by Togg TVA (Telematics & Vehicle Access) endpoints
 * into strongly-typed VehicleTelemetry instances.
 *
 * Parses the supported DeviceInformationResponse fields and common aliases:
 *   - DeviceInformationResponse -> telemetry -> battery -> content -> batteryStateOfCharge -> batteryStateOfChargeValue
 *   - DeviceInformationResponse -> telemetry -> vehicleRange -> content -> estRange -> range
 *   - DeviceInformationResponse -> telemetry -> batteryPowerStatus -> batteryPowerStatusContent -> lowVoltageStateOfChargeValue
 *   - DeviceInformationResponse -> telemetry -> tirePressure -> content -> frontLeft/frontRight/rearLeft/rearRight -> ...Value
 *   - DeviceInformationResponse -> telemetry -> tireTemperature -> tireTemperatureContent -> ...TempValue
 *   - DeviceInformationResponse -> telemetry -> odometerStatus -> odometerStatusContent -> odometer -> odometerValue
 *   - DeviceInformationResponse -> telemetry -> obcState -> content -> chargeMode -> chargeModeEnumValue
 *   - DeviceInformationResponse -> telemetry -> vehicleStatus -> content -> vehicleStat -> vehicleStatusValueEnum
 *   - DeviceInformationResponse -> telemetry -> driveMode -> content -> driveModeState -> driveMode
 *   - DeviceInformationResponse -> telemetry -> location -> content -> latitude/longitude -> ...Value
 *   - DeviceInformationResponse -> lastTripInfo -> currentTrip / myTrip / lastChargeTrip
 */
public final class TelemetryParser {

    public static VehicleTelemetry parse(String jsonString, String defaultVin, String defaultPlate) {
        if (jsonString == null || jsonString.trim().isEmpty()) {
            return null;
        }

        try {
            JSONObject root = new JSONObject(jsonString);
            JSONObject data = root.optJSONObject("data");
            if (data == null) {
                data = root;
            }

            JSONObject telem = data.optJSONObject("telemetry");
            if (telem == null) {
                telem = data;
            }

            // VIN & Plate
            String vin = findString(data, defaultVin != null ? defaultVin : "NL1CFB0P800100522", "vin", "vinNumber", "vehicleId");
            String plate = findString(data, defaultPlate != null ? defaultPlate : "06GDU258", "plate", "licensePlate", "plateNumber");

            // Sub-objects in telemetry
            JSONObject batteryObj = telem.optJSONObject("battery");
            JSONObject battPowerObj = telem.optJSONObject("batteryPowerStatus");
            JSONObject rangeObj = telem.optJSONObject("vehicleRange");
            JSONObject tpmsObj = telem.optJSONObject("tirePressure");
            JSONObject tpmsSensorsObj = telem.optJSONObject("tirePressureSensors");
            JSONObject ttObj = telem.optJSONObject("tireTemperature");
            JSONObject vehStatusObj = telem.optJSONObject("vehicleStatus");
            JSONObject odoObj = telem.optJSONObject("odometerStatus");
            JSONObject obcObj = telem.optJSONObject("obcState");
            JSONObject driveModeObj = telem.optJSONObject("driveMode");
            JSONObject locObj = telem.optJSONObject("location");
            JSONObject tripObj = data.optJSONObject("lastTripInfo");

            // 1. Batarya & Şarj
            // Real Togg schema: battery -> content -> batteryStateOfCharge -> batteryStateOfChargeValue
            double socDouble = findDouble(batteryObj, -1.0,
                    "batteryStateOfChargeValue", "batteryStateOfCharge", "soc", "batterySoc", "value");
            if (socDouble < 0) {
                socDouble = findDouble(telem, 82.0, "batteryStateOfChargeValue", "batterySoc", "soc");
            }
            int batterySoc = (int) Math.round(socDouble);

            // Estimated Range: vehicleRange -> content -> estRange -> range
            double rangeDouble = findDouble(rangeObj, -1.0,
                    "range", "estimatedRange", "estRange", "vehicleRange", "value");
            if (rangeDouble < 0) {
                rangeDouble = findDouble(telem, 426.0, "estimatedRange", "range");
            }
            int rangeKm = (int) Math.round(rangeDouble);

            // Charging State & Mode: obcState -> content -> chargeMode -> chargeModeEnumValue
            String chargeModeStr = findString(obcObj, null, "chargeModeEnumValue", "chargeMode", "chargingMode");
            if (chargeModeStr == null) {
                chargeModeStr = findString(telem, "Bağlı Değil", "chargeMode", "chargingMode");
            }

            String parsedChargeMode = ChargingInfo.mode(chargeModeStr);
            boolean isCharging = !parsedChargeMode.isEmpty();
            Boolean directCharging = ChargingInfo.directState(telem);
            if (directCharging != null) isCharging = directCharging;
            double chargePowerKw = isCharging ? ChargingInfo.readPower(telem) : 0.0;
            String chargeModeDisplay = !isCharging ? "Bağlı Değil"
                    : parsedChargeMode.isEmpty() ? "Şarj Oluyor" : parsedChargeMode;

            int chargeRemainingMin = (int) Math.round(findDouble(telem, isCharging ? 45.0 : 0.0, "chargeRemainingMinutes", "remainingChargingTime"));
            int targetChargeLimit = (int) Math.round(findDouble(telem, 80.0, "targetChargeLimitPercent", "targetSoc"));
            double batteryCapacity = findDouble(batteryObj, 88.5, "batteryTotalEnergyValue", "batteryTotalEnergy", "totalCapacity", "capacity");
            double lastChargeKwh = findDouble(data, Double.NaN, "lastChargeEnergyKwh", "lastChargeKwh", "energyConsumed");
            double rawBattTemp = findDouble(batteryObj, Double.NaN,
                    "batteryTemperatureValue", "batteryTemperature", "packTemperature", "temperature");
            if (!Double.isFinite(rawBattTemp)) {
                rawBattTemp = findDouble(telem, Double.NaN,
                        "batteryTemperatureValue", "batteryTemperature", "packTemperature");
            }
            double batteryTempC = isPlausibleTemp(rawBattTemp, -55.0, 120.0) ? rawBattTemp : Double.NaN;
            double rawCycles = findDouble(batteryObj, -1.0, "batteryCycleValue", "cycleCount", "cycle", "cycles");
            int batteryCycles = Double.isFinite(rawCycles) && rawCycles >= 0 ? (int) Math.round(rawCycles) : -1;

            // 2. 12V Destek Aküsü
            // Real Togg schema: batteryPowerStatus -> batteryPowerStatusContent -> lowVoltageStateOfChargeValue -> lowVoltageStateOfChargeValue
            double lvSoc = findDouble(battPowerObj, -1.0, "lowVoltageStateOfChargeValue", "lowVoltageSoc", "auxBatterySoc");
            if (lvSoc < 0) {
                lvSoc = findDouble(vehStatusObj, -1.0, "lowVoltageStateOfChargeValue", "lowVoltageSoc");
            }
            if (lvSoc < 0) {
                lvSoc = findDouble(telem, 94.0, "lowVoltageSoc", "lowVoltageStateOfChargeValue");
            }
            int lowVoltageSoc = (int) Math.round(lvSoc);

            double lowVoltageVolts = findDouble(battPowerObj, -1.0, "lowVoltageVolts", "lowVoltageVoltage", "auxBatteryVolts", "voltage");
            if (lowVoltageVolts < 0) {
                lowVoltageVolts = findDouble(vehStatusObj, -1.0, "lowVoltageVolts", "lowVoltageVoltage");
            }
            if (lowVoltageVolts < 0) {
                lowVoltageVolts = findDouble(telem, Double.NaN, "lowVoltageVolts", "lowVoltageVoltage");
            }

            // 3. Lastikler ve TPMS
            // Real Togg schema: tirePressure -> content -> frontLeft -> frontLeftValue
            JSONObject tpContent = tpmsObj != null ? tpmsObj.optJSONObject("content") : null;
            if (tpContent == null && tpmsObj != null) tpContent = tpmsObj;

            double rawFL = findDouble(tpContent != null ? tpContent.optJSONObject("frontLeft") : null, -1.0, "frontLeftValue", "value", "pressure");
            if (rawFL < 0) rawFL = findDouble(tpmsObj, 2.5, "frontLeftValue", "frontLeft", "fl");

            double rawFR = findDouble(tpContent != null ? tpContent.optJSONObject("frontRight") : null, -1.0, "frontRightValue", "value", "pressure");
            if (rawFR < 0) rawFR = findDouble(tpmsObj, 2.5, "frontRightValue", "frontRight", "fr");

            double rawRL = findDouble(tpContent != null ? tpContent.optJSONObject("rearLeft") : null, -1.0, "rearLeftValue", "value", "pressure");
            if (rawRL < 0) rawRL = findDouble(tpmsObj, 2.6, "rearLeftValue", "rearLeft", "rl");

            double rawRR = findDouble(tpContent != null ? tpContent.optJSONObject("rearRight") : null, -1.0, "rearRightValue", "value", "pressure");
            if (rawRR < 0) rawRR = findDouble(tpmsObj, 2.6, "rearRightValue", "rearRight", "rr");

            double tpFL = normalizePressureToBar(rawFL);
            double tpFR = normalizePressureToBar(rawFR);
            double tpRL = normalizePressureToBar(rawRL);
            double tpRR = normalizePressureToBar(rawRR);

            // Tire Temperatures: tireTemperature -> tireTemperatureContent -> frontLeftTireTemp -> frontLeftTireTempValue
            // Guard against CAN SNA / Kelvin sentinels (e.g. 402.8) and do not fabricate 23/24 C when absent.
            JSONObject ttContent = ttObj != null ? ttObj.optJSONObject("tireTemperatureContent") : null;
            if (ttContent == null && ttObj != null) ttContent = ttObj.optJSONObject("content");
            if (ttContent == null && ttObj != null) ttContent = ttObj;

            int ttFL = parseTireTemp(ttContent, ttObj, "frontLeftTireTemp", "frontLeftTireTempValue", "fl");
            int ttFR = parseTireTemp(ttContent, ttObj, "frontRightTireTemp", "frontRightTireTempValue", "fr");
            int ttRL = parseTireTemp(ttContent, ttObj, "rearLeftTireTemp", "rearLeftTireTempValue", "rl");
            int ttRR = parseTireTemp(ttContent, ttObj, "rearRightTireTemp", "rearRightTireTempValue", "rr");

            boolean tpmsOk = !hasAnyTpmsSensorFailure(tpmsSensorsObj);

            // 4. İklimlendirme (HVAC) & OdometerStatus Temperatures
            // Real Togg VehicleInfo nests outsideTemp.outsideTempValue and insideTemp.insideTempValue
            // under telemetry.odometerStatus.odometerStatusContent. Never fabricate 22.0/17.5 C when absent.
            JSONObject hvacObj = telem.optJSONObject("hvac");
            double rawCabinTemp = findDouble(odoObj, Double.NaN,
                    "insideTempValue", "cabinTemperature", "insideTemperature", "cabinTemp");
            if (!isPlausibleTemp(rawCabinTemp, -55.0, 95.0) && hvacObj != null) {
                rawCabinTemp = findDouble(hvacObj, Double.NaN,
                        "cabinTemperature", "insideTemperature", "cabinTemp", "insideTempValue", "temperature");
            }
            if (!isPlausibleTemp(rawCabinTemp, -55.0, 95.0)) {
                rawCabinTemp = findDouble(telem, Double.NaN,
                        "cabinTemperature", "insideTemperature", "cabinTemp", "insideTempValue");
            }
            double cabinTemp = isPlausibleTemp(rawCabinTemp, -55.0, 95.0) ? rawCabinTemp : Double.NaN;

            JSONObject hvacTarget = hvacObj != null ? hvacObj : telem;
            double rawTargetHvac = findDouble(hvacTarget, Double.NaN,
                    "targetHvacTemperature", "targetTemperature", "setTemp");
            double targetHvac = isPlausibleTemp(rawTargetHvac, 15.0, 32.0) ? rawTargetHvac : Double.NaN;

            double rawOutdoorTemp = findDouble(odoObj, Double.NaN,
                    "outsideTempValue", "outdoorTemperature", "ambientTemperature", "outsideTemperature");
            if (!isPlausibleTemp(rawOutdoorTemp, -55.0, 95.0)) {
                rawOutdoorTemp = findDouble(hvacTarget, Double.NaN,
                        "outdoorTemperature", "ambientTemperature", "outsideTempValue", "outsideTemperature", "outsideTemp");
            }
            double outdoorTemp = isPlausibleTemp(rawOutdoorTemp, -55.0, 95.0) ? rawOutdoorTemp : Double.NaN;
            boolean isClimateActive = findBoolean(hvacTarget, false, "isClimateActive", "hvacActive", "climateStatus");
            boolean isDefrostActive = findBoolean(hvacTarget, false, "isDefrostActive", "defrostActive");
            int seatDriver = (int) Math.round(findDouble(hvacTarget, 0.0, "seatHeaterDriver", "driverSeatHeater"));
            int seatPass = (int) Math.round(findDouble(hvacTarget, 0.0, "seatHeaterPassenger", "passengerSeatHeater"));
            boolean steeringHeater = findBoolean(hvacTarget, false, "steeringHeaterActive", "steeringWheelHeater");

            // 5. Güvenlik, Kapılar ve Erişim
            // Real Togg schema: vehicleStatus -> content -> vehicleStat -> vehicleStatusValueEnum
            String vStat = findString(vehStatusObj, "LOCKED", "vehicleStatusValueEnum", "vehicleStat", "status");
            boolean isLocked = !vStat.toUpperCase().contains("UNLOCK") && !vStat.toUpperCase().contains("OPEN");
            String readyStatus = findString(vehStatusObj, "", "vStat", "vehicleStatusValueEnum", "vehicleStat");
            String powerStatus = findString(telem, "", "powerMode", "ignitionState", "powerStatus", "powerState", "vehiclePowerStatus");
            Boolean readyFlag = findBoolean(telem, null, "isReadyToDrive", "readyToDrive", "ready", "driveReady");
            double vehicleSpeed = findDouble(telem, 0.0, "speed", "vehicleSpeed", "currentSpeed", "carSpeed");
            boolean isReadyToDrive = readyFlag != null ? readyFlag
                    : matchesAnyState(readyStatus, "READY", "DRIVE", "DRIVING", "RUNNING", "MOVING")
                        || matchesAnyState(powerStatus, "READY", "DRIVE", "DRIVING") || vehicleSpeed > 0;
            boolean headlightsOn = findBoolean(telem, false, "headlightsOn", "headlights", "lightsOn");

            JSONObject secObj = telem.optJSONObject("security");
            JSONObject secTarget = secObj != null ? secObj : telem;
            boolean doorFL = findBoolean(secTarget, false, "doorOpenFL", "frontLeftDoorOpen");
            boolean doorFR = findBoolean(secTarget, false, "doorOpenFR", "frontRightDoorOpen");
            boolean doorRL = findBoolean(secTarget, false, "doorOpenRL", "rearLeftDoorOpen");
            boolean doorRR = findBoolean(secTarget, false, "doorOpenRR", "rearRightDoorOpen");
            boolean trunkOpen = findBoolean(secTarget, false, "trunkOpen", "tailgateOpen");
            boolean frunkOpen = findBoolean(secTarget, false, "frunkOpen", "hoodOpen");
            boolean windowsOpen = findBoolean(secTarget, false, "windowsOpen");
            boolean chargePortOpen = findBoolean(secTarget, false, "chargePortOpen", "chargingFlapOpen");
            boolean samConnected = findBoolean(secTarget, true, "samConnected", "cloudConnected");

            // 6. Sürüş İstatistikleri
            // Real Togg schema: odometerStatus -> odometerStatusContent -> odometer -> odometerValue
            double meters = findDouble(odoObj, -1.0, "odometerValue", "odometer", "totalDistance");
            double odoDouble;
            if (Double.isFinite(meters) && meters >= 0) odoDouble = meters / 1000.0;
            else {
                // Explicit kilometer fields retain their unit even above 50,000 km.
                odoDouble = findDouble(telem, -1.0, "odometerKm");
                if (!Double.isFinite(odoDouble) || odoDouble < 0) {
                    odoDouble = findDouble(telem, 0.0, "odometer", "odometerValue");
                    // Preserve compatibility for the legacy flat meter payload.
                    if (odoDouble >= 50000.0) odoDouble /= 1000.0;
                }
            }
            // Missing data must never become a fabricated 14,280 km reading.
            long odometer = Double.isFinite(odoDouble) && odoDouble >= 0 ? (long) Math.floor(odoDouble) : 0L;

            // Drive Mode: driveMode -> content -> driveModeState -> driveMode
            String rawDriveMode = findString(driveModeObj, null, "driveModeEnumValue", "driveModeValueEnum", "driveModeStateValueEnum", "driveMode", "driveModeState");
            if (rawDriveMode == null) rawDriveMode = findString(telem, null, "driveModeEnumValue", "driveModeValueEnum", "driveModeStateValueEnum", "driveMode", "driveModeState");
            String driveMode = DriveMode.canonical(rawDriveMode);

            // Last Trip Info: tripObj has currentTrip, lastChargeTrip, myTrip
            JSONObject curTripObj = tripObj != null ? tripObj.optJSONObject("currentTrip") : null;
            JSONObject chargeTripObj = tripObj != null ? tripObj.optJSONObject("lastChargeTrip") : null;
            JSONObject myTripObj = tripObj != null ? tripObj.optJSONObject("myTrip") : null;

            VehicleTelemetry.TripData currentTrip = parseTripData(curTripObj, 0.0, 0, 0.0, 0);
            VehicleTelemetry.TripData lastChargeTrip = parseTripData(chargeTripObj, 0.0, 0, 0.0, 0);
            VehicleTelemetry.TripData myTrip = parseTripData(myTripObj, 0.0, 0, 0.0, 0);

            double lastTripDist = currentTrip.distanceKm;
            int lastTripDur = currentTrip.durationMinutes;
            double lastTripAvgCons = currentTrip.avgConsumption;
            int lastTripAvgSpd = currentTrip.avgSpeed;

            // 7. Konum ve Park
            // Real Togg schema: location -> content -> latitude -> latitudeValue
            JSONObject locContent = locObj != null ? locObj.optJSONObject("content") : null;
            if (locContent == null && locObj != null) locContent = locObj;

            double lat = findDouble(locContent != null ? locContent.optJSONObject("latitude") : null, Double.NaN, "latitudeValue", "latitude", "lat");
            if (!isValidLatitude(lat)) lat = findDouble(locObj, Double.NaN, "latitudeValue", "latitude", "lat");

            double lon = findDouble(locContent != null ? locContent.optJSONObject("longitude") : null, Double.NaN, "longitudeValue", "longitude", "lon", "lng");
            if (!isValidLongitude(lon)) lon = findDouble(locObj, Double.NaN, "longitudeValue", "longitude", "lon", "lng");
            if (!isValidLatitude(lat) || !isValidLongitude(lon)) { lat = 0.0; lon = 0.0; }

            String parkAddr = findString(locObj, null, "parkAddress", "address");
            if (parkAddr == null || parkAddr.trim().isEmpty() || parkAddr.equalsIgnoreCase("Ankara, Çankaya")) {
                parkAddr = "Aracın konumu belirleniyor...";
            }
            int parkDur = (int) Math.round(findDouble(locObj, 0.0, "parkDurationMinutes", "parkDuration"));

            // 5b. Warnings & Vehicle Metadata (Cloud DeviceInformationResponse)
            boolean brakeWarning = parseWarningFlag(telem, "breakWarning", "brakeWarning", "breakWarningValue", "brakeWarningValue");
            boolean engineWarning = parseWarningFlag(telem, "engineWarning", "engineWarningValue", "motorWarning");
            JSONObject cpdObj = data.optJSONObject("cpdInfo");
            boolean cpdDetected = parseWarningFlag(cpdObj, "cpd1", "cpd2", "cpdDetected");
            String vehicleModel = findString(data, "", "model", "vehicleModel");
            String vehicleYear = findString(data, "", "year", "modelYear");
            String vehicleColor = findString(data, "", "color", "exteriorColor");
            JSONObject versionObj = data.optJSONObject("versionInfo");
            String firmwareVersion = versionObj != null
                    ? findString(versionObj, "", "version", "softwareVersion", "firmwareVersion")
                    : findString(data, "", "firmwareVersion", "softwareVersion");

            // Timestamp parsing
            long timestamp = findPublishTimestamp(root, data, telem, batteryObj, vehStatusObj, locObj,
                    tpmsSensorsObj, tripObj, obcObj, driveModeObj);

            VehicleTelemetry.ExtraTelemetry extra = new VehicleTelemetry.ExtraTelemetry(
                    false, false, false, false, false,
                    false, false, false, false, "",
                    batteryTempC, batteryCycles, brakeWarning, engineWarning, cpdDetected,
                    vehicleModel, vehicleYear, vehicleColor, firmwareVersion);

            return new VehicleTelemetry(
                    vin, plate,
                    batterySoc, rangeKm, isCharging, chargePowerKw, chargeModeDisplay, chargeRemainingMin,
                    targetChargeLimit, batteryCapacity, lastChargeKwh,
                    lowVoltageSoc, lowVoltageVolts,
                    tpFL, ttFL, tpFR, ttFR, tpRL, ttRL, tpRR, ttRR, tpmsOk,
                    cabinTemp, targetHvac, outdoorTemp, isClimateActive, isDefrostActive,
                    seatDriver, seatPass, steeringHeater,
                    isLocked, doorFL, doorFR, doorRL, doorRR, trunkOpen, frunkOpen, windowsOpen, chargePortOpen, samConnected,
                    odometer, driveMode, lastTripDist, lastTripDur, lastTripAvgCons, lastTripAvgSpd,
                    lat, lon, parkAddr, parkDur,
                    timestamp, currentTrip, lastChargeTrip, myTrip, headlightsOn, isReadyToDrive, extra
            );
        } catch (JSONException e) {
            return null;
        }
    }

    private static boolean isPlausibleTemp(double value, double minC, double maxC) {
        return Double.isFinite(value) && value >= minC && value <= maxC;
    }

    private static int parseTireTemp(JSONObject ttContent, JSONObject ttObj,
                                     String wheelKey, String valueKey, String shortKey) {
        double raw = findDouble(ttContent != null ? ttContent.optJSONObject(wheelKey) : null,
                Double.NaN, valueKey, "value", "temp");
        if (!Double.isFinite(raw)) {
            raw = findDouble(ttObj, Double.NaN, valueKey, wheelKey, shortKey);
        }
        if (!Double.isFinite(raw)) {
            return VehicleTelemetry.UNKNOWN_TIRE_TEMP;
        }
        int rounded = (int) Math.round(raw);
        return VehicleTelemetry.hasKnownTireTemp(rounded) ? rounded : VehicleTelemetry.UNKNOWN_TIRE_TEMP;
    }

    private static boolean hasAnyTpmsSensorFailure(JSONObject tpmsSensorsObj) {
        if (tpmsSensorsObj == null) return false;
        String[] keys = {
                "frontLeftTireSensorFailureStatus", "frontRightTireSensorFailureStatus",
                "rearLeftTireSensorFailureStatus", "rearRightTireSensorFailureStatus",
                "frontLeftTireSensorFailureValue", "frontRightTireSensorFailureValue",
                "rearLeftTireSensorFailureValue", "rearRightTireSensorFailureValue",
                "frontLeftTireSensorFailure", "frontRightTireSensorFailure",
                "rearLeftTireSensorFailure", "rearRightTireSensorFailure",
                "status"
        };
        return containsFailureRecursive(tpmsSensorsObj, keys, 0);
    }

    private static boolean containsFailureRecursive(JSONObject obj, String[] keys, int depth) {
        if (obj == null || depth > 5) return false;
        for (String key : keys) {
            if (!obj.has(key)) continue;
            Object val = obj.opt(key);
            if (val instanceof Boolean) {
                if ((Boolean) val && key.toLowerCase(Locale.ROOT).contains("fail")) return true;
            } else if (val instanceof Number) {
                int n = ((Number) val).intValue();
                if (n != 0 && key.toLowerCase(Locale.ROOT).contains("fail")) return true;
            } else if (val instanceof String) {
                if (isFailureToken((String) val)) return true;
            }
        }
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            JSONObject child = obj.optJSONObject(it.next());
            if (child != null && containsFailureRecursive(child, keys, depth + 1)) return true;
        }
        return false;
    }

    private static boolean isFailureToken(String raw) {
        if (raw == null) return false;
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if (u.isEmpty() || u.contains("NO_FAIL") || u.contains("NO_ERROR") || u.contains("NO_FAULT")
                || "OK".equals(u) || "NORMAL".equals(u) || "NONE".equals(u) || "FALSE".equals(u)
                || "0".equals(u) || u.endsWith("_SNA") || "SNA".equals(u)) {
            return false;
        }
        return u.contains("FAIL") || u.contains("ERROR") || u.contains("FAULT")
                || u.contains("MALFUNCTION") || u.contains("DEFECT") || "TRUE".equals(u);
    }

    private static boolean parseWarningFlag(JSONObject obj, String... keys) {
        if (obj == null) return false;
        for (String key : keys) {
            Boolean directBool = searchExactWarningRecursive(obj, key, 0);
            if (Boolean.TRUE.equals(directBool)) return true;
        }
        return false;
    }

    private static Boolean searchExactWarningRecursive(JSONObject obj, String key, int depth) {
        if (obj == null || depth > 4) return null;
        if (obj.has(key)) {
            Object v = obj.opt(key);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).intValue() != 0;
            if (v instanceof String) {
                String u = ((String) v).trim().toUpperCase(Locale.ROOT);
                if (u.isEmpty() || "FALSE".equals(u) || "0".equals(u) || "OFF".equals(u)
                        || "OK".equals(u) || "NORMAL".equals(u) || "NONE".equals(u)
                        || u.contains("NO_WARN") || u.contains("INACTIVE") || u.endsWith("_SNA") || "SNA".equals(u)) {
                    return false;
                }
                if ("TRUE".equals(u) || "1".equals(u) || "ON".equals(u) || "ACTIVE".equals(u)
                        || u.contains("WARN") || u.contains("ALERT") || u.contains("DETECTED")) {
                    return true;
                }
            }
            JSONObject nested = obj.optJSONObject(key);
            if (nested != null) {
                for (String sub : new String[]{"value", key + "Value", key + "Enum", "status"}) {
                    Boolean inner = searchExactWarningRecursive(nested, sub, depth + 1);
                    if (inner != null) return inner;
                }
            }
        }
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            JSONObject child = obj.optJSONObject(it.next());
            if (child != null) {
                Boolean found = searchExactWarningRecursive(child, key, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean matchesAnyState(String value, String... tokens) {
        String upper = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        for (String token : tokens) if (upper.equals(token)) return true;
        return false;
    }

    private static boolean isValidLatitude(double value) {
        return Double.isFinite(value) && value >= -90.0 && value <= 90.0;
    }

    private static boolean isValidLongitude(double value) {
        return Double.isFinite(value) && value >= -180.0 && value <= 180.0;
    }

    private static VehicleTelemetry.TripData parseTripData(JSONObject tripObj, double fallbackDist, int fallbackDur, double fallbackCons, int fallbackSpd) {
        if (tripObj == null) {
            return new VehicleTelemetry.TripData(fallbackDist, fallbackDur, fallbackCons, fallbackSpd);
        }
        double rawDist = findDouble(tripObj, -1.0, "distance", "lastTripDistanceKm", "tripDistance");
        double distKm;
        if (rawDist > 50.0) {
            // Togg sends distance in meters (e.g. 3000m = 3.0 km)
            distKm = rawDist / 1000.0;
        } else if (rawDist >= 0) {
            distKm = rawDist;
        } else {
            distKm = fallbackDist;
        }

        // Named hour/minute fields retain their units; never infer a 10x scale from magnitude.
        JSONObject durObj = tripObj.optJSONObject("duration");
        JSONObject durationSource = durObj != null ? durObj : tripObj;
        double explicitTotal = durObj == null ? findDouble(tripObj, -1.0, "durationMinutes", "duration") : -1.0;
        double hours = findDouble(durationSource, -1.0, "hours");
        double minutes = findDouble(durationSource, -1.0, "minutes");
        boolean validHours = Double.isFinite(hours) && hours >= 0;
        boolean validMinutes = Double.isFinite(minutes) && minutes >= 0;
        boolean validTotal = Double.isFinite(explicitTotal) && explicitTotal >= 0;
        double totalMinutes = validTotal ? explicitTotal
                : (validHours ? hours * 60.0 : 0.0) + (validMinutes ? minutes : 0.0);
        int durationMin = (validTotal || validHours || validMinutes) && Double.isFinite(totalMinutes)
                ? (int) Math.min(Integer.MAX_VALUE, Math.round(totalMinutes)) : fallbackDur;

        // Avg consumption: in 0.1 kWh/100km (e.g. 168 -> 16.8)
        double rawCons = findDouble(tripObj, -1.0, "avgConsumptions", "avgConsumption", "consumption");
        double cons;
        if (rawCons > 50.0) {
            cons = rawCons / 10.0;
        } else if (rawCons >= 0) {
            cons = rawCons;
        } else {
            cons = fallbackCons;
        }

        // Avg speed: km/h
        double rawSpd = findDouble(tripObj, -1.0, "avgSpeed", "speed");
        int spd;
        if (rawSpd > 250.0) {
            spd = (int) Math.round(rawSpd / 10.0);
        } else if (rawSpd >= 0) {
            spd = (int) Math.round(rawSpd);
        } else {
            spd = fallbackSpd;
        }

        return new VehicleTelemetry.TripData(distKm, durationMin, cons, spd);
    }

    /**
     * Converts raw pressure to bar.
     * If sensor outputs in kPa (> 100): divide by 100.
     * If sensor outputs in psi (> 15 && <= 100): convert to bar.
     * If sensor outputs in bar (<= 15): keep as bar.
     */
    private static double normalizePressureToBar(double raw) {
        if (raw <= 0) return 2.5;
        if (raw > 100.0) return raw / 100.0;
        if (raw > 15.0 && raw <= 100.0) return raw / 14.50377;
        return raw;
    }

    /**
     * Deep search for a numeric double across direct keys and recursively in child JSONObjects.
     */
    private static double findDouble(JSONObject obj, double fallback, String... keys) {
        if (obj == null) return fallback;
        Double found = searchDoubleRecursive(obj, keys, 0);
        return found != null ? found : fallback;
    }

    private static Double searchDoubleRecursive(JSONObject obj, String[] keys, int depth) {
        if (obj == null || depth > 5) return null;
        for (String k : keys) {
            if (obj.has(k)) {
                Object v = obj.opt(k);
                if (v instanceof Number) return ((Number) v).doubleValue();
                if (v instanceof String) {
                    try { return Double.parseDouble(((String) v).trim()); } catch (Exception ignored) {}
                }
            }
        }
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String childKey = it.next();
            JSONObject child = obj.optJSONObject(childKey);
            if (child != null) {
                Double res = searchDoubleRecursive(child, keys, depth + 1);
                if (res != null) return res;
            }
        }
        return null;
    }

    /**
     * Deep search for a string across direct keys and recursively in child JSONObjects.
     */
    private static String findString(JSONObject obj, String fallback, String... keys) {
        if (obj == null) return fallback;
        String found = searchStringRecursive(obj, keys, 0);
        return found != null ? found : fallback;
    }

    private static String searchStringRecursive(JSONObject obj, String[] keys, int depth) {
        if (obj == null || depth > 5) return null;
        for (String k : keys) {
            if (obj.has(k)) {
                Object v = obj.opt(k);
                if (v instanceof String && !((String) v).trim().isEmpty()) {
                    return ((String) v).trim();
                }
                if (v instanceof Number) return String.valueOf(v);
            }
        }
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String childKey = it.next();
            JSONObject child = obj.optJSONObject(childKey);
            if (child != null) {
                String res = searchStringRecursive(child, keys, depth + 1);
                if (res != null) return res;
            }
        }
        return null;
    }

    /**
     * Deep search for a boolean across direct keys and recursively in child JSONObjects.
     */
    private static Boolean findBoolean(JSONObject obj, Boolean fallback, String... keys) {
        if (obj == null) return fallback;
        Boolean found = searchBooleanRecursive(obj, keys, 0);
        return found != null ? found : fallback;
    }

    private static Boolean searchBooleanRecursive(JSONObject obj, String[] keys, int depth) {
        if (obj == null || depth > 5) return null;
        for (String k : keys) {
            if (obj.has(k)) {
                Object v = obj.opt(k);
                if (v instanceof Boolean) return (Boolean) v;
                if (v instanceof Number) return ((Number) v).intValue() != 0;
                if (v instanceof String) return Boolean.parseBoolean(((String) v).trim());
            }
        }
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String childKey = it.next();
            JSONObject child = obj.optJSONObject(childKey);
            if (child != null) {
                Boolean res = searchBooleanRecursive(child, keys, depth + 1);
                if (res != null) return res;
            }
        }
        return null;
    }

    public static long parseTimestamp(Object val, long fallback) {
        if (val == null) return fallback;
        if (val instanceof Number) return normalizeEpoch(((Number) val).longValue());
        if (val instanceof String) {
            String s = ((String) val).trim();
            if (s.isEmpty()) return fallback;
            try {
                return normalizeEpoch(Long.parseLong(s));
            } catch (Exception ignored) {}
            try {
                return java.time.Instant.parse(s).toEpochMilli();
            } catch (Exception ignored) {}
            try {
                return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
            try {
                return java.time.LocalDateTime.parse(s.replace(" ", "T"))
                        .atZone(java.time.ZoneId.of("Europe/Istanbul")).toInstant().toEpochMilli();
            } catch (Exception ignored) {}
            String[] patterns = {
                    "d MMMM yyyy - HH:mm", "d MMMM yyyy HH:mm",
                    "dd MMMM yyyy - HH:mm", "dd MMMM yyyy HH:mm", "d MMMM yyyy",
                    "dd.MM.yyyy - HH:mm",
                    "yyyy-MM-dd'T'HH:mm:ss.SSSSSSXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'",
                    "yyyy-MM-dd'T'HH:mm:ss.SSSSSS", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss.SSS",
                    "yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss'Z'",
                    "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss.SSS",
                    "yyyy-MM-dd HH:mm:ss", "dd.MM.yyyy HH:mm:ss", "dd.MM.yyyy HH:mm"
            };
            for (String pattern : patterns) {
                try {
                    SimpleDateFormat sdf = new SimpleDateFormat(pattern, new Locale("tr", "TR"));
                    sdf.setLenient(false);
                    sdf.setTimeZone(TimeZone.getTimeZone("Europe/Istanbul"));
                    Date d = sdf.parse(s);
                    if (d != null) return d.getTime();
                } catch (Exception ignored) {}
            }
        }
        return fallback;
    }

    private static long normalizeEpoch(long value) {
        return value > 0 && value < 100000000000L ? value * 1000L : value;
    }

    private static long findPublishTimestamp(JSONObject root, JSONObject data, JSONObject telem, JSONObject battery, JSONObject vehicleStatus,
                                             JSONObject location, JSONObject tpmsSensors, JSONObject trip,
                                             JSONObject obc, JSONObject driveMode) {
        long rootTimestamp = parseTimestamp(data != null ? data.opt("timestamp") : null, -1L);
        if (rootTimestamp <= 0) rootTimestamp = parseTimestamp(root != null ? root.opt("timestamp") : null, -1L);
        if (rootTimestamp <= 0) rootTimestamp = parseTimestamp(data != null ? data.opt("dateFormat") : null, -1L);
        if (rootTimestamp <= 0) {
            rootTimestamp = parseTimestamp(data != null ? data.opt("producedOn") : null, -1L);
        }
        if (rootTimestamp > 0) return rootTimestamp;
        String[] vehicleKeys = {"producedOn", "lastEventTimeMs", "eventTime", "recordTime", "deviceSyncTime",
                "smartDeviceSync", "lastConnection", "lastSyncTime", "lastSynchronized"};
        JSONObject[] sources = {tpmsSensors, trip, obc, driveMode, battery, vehicleStatus, location, telem};
        for (JSONObject source : sources) {
            Object value = searchTimestampRecursive(source, vehicleKeys, 0);
            long parsed = parseTimestamp(value, -1L);
            if (parsed > 0) return parsed;
        }
        return 0L;
    }

    private static Object searchTimestampRecursive(JSONObject obj, String[] keys, int depth) {
        if (obj == null || depth > 5) return null;
        for (String key : keys) if (obj.has(key) && obj.opt(key) != JSONObject.NULL) return obj.opt(key);
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            JSONObject child = obj.optJSONObject(it.next());
            Object found = searchTimestampRecursive(child, keys, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    public static VehicleTelemetry createDemoSnapshot(String vin, String plate) {
        return new VehicleTelemetry(
                vin != null ? vin : "NL1CFB0P800100522",
                plate != null ? plate : "06GDU258",
                // 1. Batarya & Şarj
                82,         // %82 Doluluk
                426,        // 426 km Menzil
                false,      // Şarjda Değil
                0.0,        // 0 kW
                "Bağlı Değil",
                0,
                80,         // Hedef şarj limiti %80
                88.5,       // 88.5 kWh Net Batarya
                34.2,       // Son şarjda 34.2 kWh alındı
                // 2. 12V Akü
                94,         // %94 (Sağlıklı)
                13.4,       // 13.4 Volt
                // 3. Lastikler & TPMS (2.5 bar = 36.3 PSI)
                2.5, 23,    // Ön Sol: 2.5 bar, 23°C
                2.5, 23,    // Ön Sağ: 2.5 bar, 23°C
                2.6, 24,    // Arka Sol: 2.6 bar, 24°C
                2.6, 24,    // Arka Sağ: 2.6 bar, 24°C
                true,       // TPMS Sensörleri Sağlıklı
                // 4. İklimlendirme (HVAC)
                22.0,       // Kabin İçi 22.0°C
                21.5,       // Hedef 21.5°C
                17.5,       // Dış Ortam 17.5°C
                false,      // Klima Kapalı
                false,      // Buğu Çözme Kapalı
                0,          // Sürücü Koltuk Isıtma (Kapalı)
                0,          // Yolcu Koltuk Isıtma (Kapalı)
                false,      // Direksiyon Isıtma Kapalı
                // 5. Güvenlik & Kapılar
                true,       // Merkezi Kilitli
                false,      // Ön Sol Kapı Kapalı
                false,      // Ön Sağ Kapı Kapalı
                false,      // Arka Sol Kapı Kapalı
                false,      // Arka Sağ Kapı Kapalı
                false,      // Bagaj Kapalı
                false,      // Ön Kaput (Frunk) Kapalı
                false,      // Camlar Kapalı
                false,      // Şarj Kapağı Kapalı
                true,       // SAM Bulut Bağlantısı Aktif
                // 6. Sürüş İstatistikleri
                14280L,     // 14.280 km Toplam Kilometre
                "Comfort",  // Sürüş Modu
                38.4,       // Son Sürüş 38.4 km
                42,         // 42 Dakika
                16.8,       // 16.8 kWh/100km Tüketim
                58,         // Ortalama 58 km/s
                // 7. Konum & Park
                 0.0, 0.0, // Konum yok: demo verisi gerçek araç konumu gibi kullanılmamalı
                "Aracın konumu belirleniyor...",
                0,        // Park süresi hesaplanır
                System.currentTimeMillis() - 75 * 60 * 1000L,
                new VehicleTelemetry.TripData(38.4, 42, 16.8, 58),
                new VehicleTelemetry.TripData(85.0, 110, 17.2, 54),
                new VehicleTelemetry.TripData(14280.0, 14500, 17.8, 56)
        );
    }
}
