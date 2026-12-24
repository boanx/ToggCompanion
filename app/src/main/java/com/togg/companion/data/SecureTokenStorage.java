package com.togg.companion.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;
import com.togg.companion.core.VehicleTelemetry;
import org.json.JSONObject;

import java.util.Map;

/**
 * Encapsulates persistent app settings and authorization tokens.
 */
public final class SecureTokenStorage {
    private static final String PREFS_NAME = "togg_companion_secure_prefs";
    private static final String ENCRYPTED_PREFS_NAME = "togg_companion_secure_prefs_encrypted";
    private static final String KEY_ENCRYPTED_MIGRATION_COMPLETE = "__encrypted_migration_complete";
    private static final String TAG = "SecureTokenStorage";
    private static final String KEY_ACCESS_TOKEN = "access_token";
    private static final String KEY_REFRESH_TOKEN = "refresh_token";
    private static final String KEY_VIN = "vehicle_vin";
    private static final String KEY_OWNER_ID = "vehicle_owner_id";
    private static final String KEY_PLATE = "vehicle_plate";
    private static final String KEY_DEMO_MODE = "is_demo_mode";
    private static final String KEY_API_ENDPOINT = "api_endpoint";
    private static final String KEY_LAST_SYNC = "last_sync_millis";
    private static final String KEY_LAST_REFRESH = "key_last_refresh";
    private static final String KEY_ACTIVE_TELEMETRY = "active_telemetry_json";
    private static final String KEY_VEHICLE_CUSTOM_NAME = "vehicle_custom_name";
    private static final String KEY_ABRP_ENABLED = "abrp_enabled";
    private static final String KEY_ABRP_TOKEN = "abrp_token";
    private static final String KEY_ABRP_CAPACITY = "abrp_capacity";
    private static final String KEY_ABRP_LAST_SYNC = "abrp_last_sync";
    private static final String DEFAULT_VEHICLE_NAME = "Togg T10F Fastback";

    public static final String DEFAULT_API_ENDPOINT = "https://tva-api.togg.cloud/info/api/v2/VehicleInfo";

    private final SharedPreferences prefs;
    private final Context appContext;
    private final boolean isEncrypted;

    public SecureTokenStorage(Context context) {
        appContext = context.getApplicationContext();
        SharedPreferences legacyPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SharedPreferences selectedPrefs;
        boolean encrypted = false;
        try {
            MasterKey masterKey = new MasterKey.Builder(appContext)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build();
            selectedPrefs = EncryptedSharedPreferences.create(
                    appContext,
                    ENCRYPTED_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
            migratePlaintextPreferences(legacyPrefs, selectedPrefs);
            encrypted = true;
        } catch (Throwable error) {
            Log.e(TAG, "SECURITY ALERT: EncryptedSharedPreferences unavailable; MasterKey generation failed.", error);
            selectedPrefs = legacyPrefs;
        }
        this.prefs = selectedPrefs;
        this.isEncrypted = encrypted;
        if (!prefs.getBoolean("home_cards_catalog_v2", false)) {
            String oldOrder = prefs.getString("home_cards_order", com.togg.companion.core.HomeCardLayout.DEFAULT_ORDER);
            String oldVisible = prefs.getString("home_cards_visible", com.togg.companion.core.HomeCardLayout.DEFAULT_ORDER);
            prefs.edit().putString("home_cards_order", com.togg.companion.core.HomeCardLayout.order(oldOrder))
                    .putString("home_cards_visible", com.togg.companion.core.HomeCardLayout.upgradeVisible(oldOrder, oldVisible))
                    .putBoolean("home_cards_catalog_v2", true).apply();
        }
        if (!prefs.getBoolean("home_cards_catalog_v3", false)) {
            String oldOrder = prefs.getString("home_cards_order", "odometer,battery,drive,tires,location,12v,abrp");
            String oldVisible = prefs.getString("home_cards_visible", oldOrder);
            prefs.edit().putString("home_cards_order", com.togg.companion.core.HomeCardLayout.order(oldOrder))
                    .putString("home_cards_visible", com.togg.companion.core.HomeCardLayout.upgradeVisible(oldOrder, oldVisible))
                    .putBoolean("home_cards_catalog_v3", true).apply();
        }
        if (!prefs.getBoolean("home_cards_catalog_v4", false)) {
            String currentOrder = prefs.getString(KEY_HOME_CARDS_ORDER, "");
            String currentVisible = prefs.getString(KEY_HOME_CARDS_VISIBLE, "");
            String legacyOrderA = "odometer,battery,drive,tires,climate,location,12v,abrp";
            String legacyOrderB = "odometer,battery,drive,tires,location,12v,abrp,climate";
            SharedPreferences.Editor editor = prefs.edit().putBoolean("home_cards_catalog_v4", true);
            if (currentOrder.isEmpty() || legacyOrderA.equals(currentOrder) || legacyOrderB.equals(currentOrder)) {
                editor.putString(KEY_HOME_CARDS_ORDER, com.togg.companion.core.HomeCardLayout.DEFAULT_ORDER);
            }
            java.util.Set<String> visSet = new java.util.HashSet<>();
            for (String s : currentVisible.split(",")) {
                String k = s.trim();
                if (!k.isEmpty()) visSet.add(k);
            }
            java.util.Set<String> allLegacy = new java.util.HashSet<>(
                    java.util.Arrays.asList("odometer", "battery", "drive", "tires", "climate", "location", "12v", "abrp"));
            if (currentVisible.isEmpty() || visSet.equals(allLegacy)) {
                editor.putString(KEY_HOME_CARDS_VISIBLE, com.togg.companion.core.HomeCardLayout.DEFAULT_VISIBLE);
            }
            editor.apply();
        }
        SharedPreferences.Editor cleanup = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("abrp_route_") || key.equals("abrp_last_dispatched_stop")
                    || key.equals("abrp_last_route_check") || key.equals("abrp_active_stop_name")) cleanup.remove(key);
        }
        cleanup.apply();
    }

    public boolean isEncryptedStorageActive() { return isEncrypted; }

    /** Local route-sharing client identity; never reuse VIN or Trumore analytics IDs. */
    public synchronized String getRouteClientId() {
        String value = prefs.getString("route_client_installation_id", "");
        if (value == null || value.isEmpty()) {
            value = java.util.UUID.randomUUID().toString();
            if (!prefs.edit().putString("route_client_installation_id", value).commit())
                throw new IllegalStateException("Rota istemci kimliği kaydedilemedi.");
        }
        return value;
    }


    public boolean isAbrpEnabled() { return prefs.getBoolean(KEY_ABRP_ENABLED, false); }
    public void setAbrpEnabled(boolean enabled) { prefs.edit().putBoolean(KEY_ABRP_ENABLED, enabled).apply(); }
    public String getAbrpToken() { return prefs.getString(KEY_ABRP_TOKEN, ""); }
    public void setAbrpToken(String token) {
        String value = token == null ? "" : token.trim();
        SharedPreferences.Editor edit = prefs.edit().putString(KEY_ABRP_TOKEN, value);
        if (!value.equals(getAbrpToken())) edit.remove(KEY_ABRP_LAST_SYNC);
        edit.apply();
    }
    public double getAbrpCapacity() { return Double.longBitsToDouble(prefs.getLong(KEY_ABRP_CAPACITY, Double.doubleToLongBits(88.5))); }
    public void setAbrpCapacity(double capacity) { prefs.edit().putLong(KEY_ABRP_CAPACITY, Double.doubleToLongBits(capacity)).apply(); }
    /** Accept sanitized charging evidence, never a raw HTTP response. */
    public void logChargingDiagnostic(String evidence) { com.togg.companion.core.AppLog.event(appContext, "CHARGING", evidence); }
    public long getAbrpLastSync() { return getAbrpSyncScope().equals(prefs.getString("abrp_last_sync_scope", "")) ? prefs.getLong(KEY_ABRP_LAST_SYNC, 0L) : 0L; }
    public void setAbrpLastSync(long millis) { prefs.edit().putLong(KEY_ABRP_LAST_SYNC, millis).putString("abrp_last_sync_scope", getAbrpSyncScope()).apply(); }
    public String getAbrpSyncScope() {
        String account = getAccessToken();
        try {
            String[] parts = account.split("\\.");
            if (parts.length == 3) {
                JSONObject claims = new JSONObject(new String(java.util.Base64.getUrlDecoder().decode(parts[1]), java.nio.charset.StandardCharsets.UTF_8));
                if (!claims.optString("sub", "").isEmpty()) account = claims.optString("iss", "") + "|" + claims.getString("sub");
            }
        } catch (Exception invalidClaims) { /* Hash the original token if claims cannot be decoded. */ }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(
                    (getVin() + "|" + account + "|" + getAbrpToken() + "|" + getAbrpCapacity()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hash = new StringBuilder();
            for (byte value : digest) hash.append(String.format(java.util.Locale.US, "%02x", value & 255));
            return hash.toString();
        } catch (Exception invalid) { throw new IllegalStateException("ABRP oturum kimliği oluşturulamadı."); }
    }

    private static void migratePlaintextPreferences(SharedPreferences legacy, SharedPreferences encrypted) {
        if (encrypted.getBoolean(KEY_ENCRYPTED_MIGRATION_COMPLETE, false)) {
            if (!legacy.getAll().isEmpty()) legacy.edit().clear().commit();
            return;
        }
        Map<String, ?> values = legacy.getAll();
        SharedPreferences.Editor editor = encrypted.edit();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (encrypted.contains(key)) continue;
            if (value instanceof String) editor.putString(key, (String) value);
            else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
            else if (value instanceof Integer) editor.putInt(key, (Integer) value);
            else if (value instanceof Long) editor.putLong(key, (Long) value);
            else if (value instanceof Float) editor.putFloat(key, (Float) value);
            else if (value instanceof java.util.Set<?>) {
                @SuppressWarnings("unchecked") java.util.Set<String> stringSet = (java.util.Set<String>) value;
                editor.putStringSet(key, stringSet);
            }
        }
        editor.putBoolean(KEY_ENCRYPTED_MIGRATION_COMPLETE, true);
        if (editor.commit()) legacy.edit().clear().commit();
        else throw new IllegalStateException("Unable to migrate private preferences");
    }

    public String getAccessToken() {
        return prefs.getString(KEY_ACCESS_TOKEN, "");
    }

    public void setAccessToken(String token) {
        prefs.edit().putString(KEY_ACCESS_TOKEN, token != null ? token.trim() : "").apply();
    }

    public String getRefreshToken() {
        return prefs.getString(KEY_REFRESH_TOKEN, "");
    }

    public void setRefreshToken(String token) {
        prefs.edit().putString(KEY_REFRESH_TOKEN, token != null ? token.trim() : "").apply();
    }

    public static final String DEMO_VIN = "NL1CFB0P800100522";

    public String getVin() {
        return prefs.getString(KEY_VIN, DEMO_VIN);
    }

    public boolean isDemoVin() {
        String v = getVin();
        return v == null || v.trim().isEmpty() || v.equalsIgnoreCase(DEMO_VIN) || v.equalsIgnoreCase("T10F-AWD-LONG");
    }

    public void setVin(String vin) {
        prefs.edit().putString(KEY_VIN, vin != null ? vin.trim().toUpperCase() : "").apply();
    }

    public String getOwnerId() {
        String ownerId = prefs.getString(KEY_OWNER_ID, "");
        return ownerId != null ? ownerId.trim() : "";
    }

    public void setOwnerId(String ownerId) {
        prefs.edit().putString(KEY_OWNER_ID, ownerId != null ? ownerId.trim() : "").apply();
    }

    public String getPlate() {
        return prefs.getString(KEY_PLATE, "06GDU258");
    }

    public void setPlate(String plate) {
        prefs.edit().putString(KEY_PLATE, plate).apply();
    }

    public String getVehicleName() {
        String name = prefs.getString(KEY_VEHICLE_CUSTOM_NAME, null);
        return (name != null && !name.trim().isEmpty()) ? name.trim() : DEFAULT_VEHICLE_NAME;
    }

    public void setVehicleName(String name) {
        prefs.edit().putString(KEY_VEHICLE_CUSTOM_NAME, name != null ? name.trim() : "").apply();
    }

    public boolean isDemoMode() {
        return prefs.getBoolean(KEY_DEMO_MODE, true);
    }

    public void setDemoMode(boolean demo) {
        prefs.edit().putBoolean(KEY_DEMO_MODE, demo).apply();
    }

    public String getApiEndpoint() {
        String ep = prefs.getString(KEY_API_ENDPOINT, DEFAULT_API_ENDPOINT);
        if (ep == null || ep.trim().isEmpty() || ep.equals("https://tva-api.togg.cloud/info/") || ep.endsWith("/info/")) {
            ep = DEFAULT_API_ENDPOINT;
            setApiEndpoint(ep);
        }
        return ep;
    }

    public void setApiEndpoint(String endpoint) {
        prefs.edit().putString(KEY_API_ENDPOINT, endpoint).apply();
    }

    public long getLastSync() {
        return prefs.getLong(KEY_LAST_SYNC, 0L);
    }

    public void setLastSync(long millis) {
        prefs.edit().putLong(KEY_LAST_SYNC, millis).apply();
    }

    public long getLastRefresh() { return prefs.getLong(KEY_LAST_REFRESH, 0L); }

    public void setLastRefresh(long millis) { prefs.edit().putLong(KEY_LAST_REFRESH, millis).apply(); }

    public void saveActiveTelemetry(VehicleTelemetry t) {
        if (t == null) return;
        try {
            JSONObject json = new JSONObject();
            json.put("vin", t.vin); json.put("plate", t.plate);
            json.put("soc", t.batterySocPercent); json.put("range", t.estimatedRangeKm);
            json.put("charging", t.isCharging); json.put("chargePower", t.chargePowerKw);
            json.put("chargeMode", t.chargeMode); json.put("chargeMinutes", t.chargeRemainingMinutes);
            json.put("chargeLimit", t.targetChargeLimitPercent); json.put("capacity", t.batteryTotalCapacityKwh);
            putFiniteDouble(json, "lastEnergy", t.lastChargeEnergyKwh); json.put("12v", t.lowVoltage12vPercent);
            putFiniteDouble(json, "12vVolts", t.lowVoltage12vVolts);
            json.put("tfl", t.tirePressureFL); json.put("ttfl", t.tireTempFL);
            json.put("tfr", t.tirePressureFR); json.put("ttfr", t.tireTempFR);
            json.put("trl", t.tirePressureRL); json.put("ttrl", t.tireTempRL);
            json.put("trr", t.tirePressureRR); json.put("ttrr", t.tireTempRR); json.put("tpms", t.tpmsSensorOk);
            putFiniteDouble(json, "cabin", t.cabinTempCelsius);
            putFiniteDouble(json, "targetHvac", t.targetHvacCelsius);
            putFiniteDouble(json, "outside", t.outdoorTempCelsius);
            json.put("climate", t.isClimateActive);
            json.put("defrost", t.isDefrostActive); json.put("seatDriver", t.seatHeaterDriver);
            json.put("seatPassenger", t.seatHeaterPassenger); json.put("steering", t.steeringHeaterActive);
            json.put("locked", t.isLocked); json.put("doorFL", t.doorOpenFL); json.put("doorFR", t.doorOpenFR);
            json.put("doorRL", t.doorOpenRL); json.put("doorRR", t.doorOpenRR); json.put("trunk", t.trunkOpen);
            json.put("frunk", t.frunkOpen); json.put("windows", t.windowsOpen); json.put("chargePort", t.chargePortOpen);
            json.put("winFL", t.windowOpenFL); json.put("winFR", t.windowOpenFR);
            json.put("winRL", t.windowOpenRL); json.put("winRR", t.windowOpenRR);
            json.put("hasBleWin", t.hasBleWindowTelemetry);
            json.put("bleInRange", t.bleInRange); json.put("bleCanStart", t.bleCanStart);
            json.put("bleCanTrunk", t.bleCanTrunkOpen); json.put("bleCanWin", t.bleCanWindowControl);
            json.put("blePower", t.blePowerState);
            putFiniteDouble(json, "battTemp", t.batteryTempCelsius);
            json.put("battCycles", t.batteryCycleCount);
            json.put("brakeWarn", t.brakeWarning); json.put("engineWarn", t.engineWarning);
            json.put("cpd", t.cpdDetected);
            json.put("vehModel", t.vehicleModel); json.put("vehYear", t.vehicleYear);
            json.put("vehColor", t.vehicleColor); json.put("fwVer", t.firmwareVersion);
            json.put("sam", t.samConnected); json.put("headlights", t.headlightsOn); json.put("ready", t.isReadyToDrive);
            json.put("odometer", t.odometerKm); json.put("driveMode", t.driveMode);
            json.put("tripDistance", t.lastTripDistanceKm); json.put("tripDuration", t.lastTripDurationMin);
            json.put("tripConsumption", t.lastTripAvgConsumption); json.put("tripSpeed", t.lastTripAvgSpeed);
            json.put("lat", t.latitude); json.put("lon", t.longitude); json.put("address", t.parkAddress);
            json.put("parkDuration", t.parkDurationMinutes); json.put("timestamp", t.timestampMillis);
            putTrip(json, "currentTrip", t.currentTrip); putTrip(json, "lastChargeTrip", t.lastChargeTrip);
            putTrip(json, "myTrip", t.myTrip);
            prefs.edit().putString(KEY_ACTIVE_TELEMETRY, json.toString()).apply();
        } catch (Exception ignored) { }
    }

    private static void putFiniteDouble(JSONObject json, String key, double value) throws Exception {
        if (Double.isFinite(value)) {
            json.put(key, value);
        }
    }

    private static void putTrip(JSONObject json, String key, VehicleTelemetry.TripData trip) throws Exception {
        JSONObject value = new JSONObject();
        value.put("distance", trip.distanceKm); value.put("duration", trip.durationMinutes);
        value.put("consumption", trip.avgConsumption); value.put("speed", trip.avgSpeed);
        json.put(key, value);
    }

    public VehicleTelemetry getActiveTelemetry() {
        String value = prefs.getString(KEY_ACTIVE_TELEMETRY, null);
        if (value == null) return null;
        try {
            JSONObject j = new JSONObject(value);
            return new VehicleTelemetry(j.optString("vin"), j.optString("plate"), j.optInt("soc"), j.optInt("range"),
                    j.optBoolean("charging"), j.optDouble("chargePower", -1.0), j.optString("chargeMode"), j.optInt("chargeMinutes"),
                    j.optInt("chargeLimit", 80), j.optDouble("capacity", 88.5), j.optDouble("lastEnergy", Double.NaN),
                    j.optInt("12v"), j.optDouble("12vVolts", Double.NaN), j.optDouble("tfl"), j.optInt("ttfl"),
                    j.optDouble("tfr"), j.optInt("ttfr"), j.optDouble("trl"), j.optInt("ttrl"), j.optDouble("trr"), j.optInt("ttrr"),
                    j.optBoolean("tpms", true), j.optDouble("cabin", Double.NaN), j.optDouble("targetHvac", Double.NaN), j.optDouble("outside", Double.NaN),
                    j.optBoolean("climate"), j.optBoolean("defrost"), j.optInt("seatDriver"), j.optInt("seatPassenger"),
                    j.optBoolean("steering"), j.optBoolean("locked"), j.optBoolean("doorFL"), j.optBoolean("doorFR"),
                    j.optBoolean("doorRL"), j.optBoolean("doorRR"), j.optBoolean("trunk"), j.optBoolean("frunk"),
                    j.optBoolean("windows"), j.optBoolean("chargePort"), j.optBoolean("sam"), j.optLong("odometer"),
                    j.optString("driveMode"), j.optDouble("tripDistance"), j.optInt("tripDuration"),
                    j.optDouble("tripConsumption"), j.optInt("tripSpeed"), j.optDouble("lat"), j.optDouble("lon"),
                    j.optString("address"), j.optInt("parkDuration"), j.optLong("timestamp"),
                    getTrip(j, "currentTrip"), getTrip(j, "lastChargeTrip"), getTrip(j, "myTrip"),
                    j.optBoolean("headlights"), j.optBoolean("ready"),
                    new VehicleTelemetry.ExtraTelemetry(
                            j.optBoolean("winFL"), j.optBoolean("winFR"),
                            j.optBoolean("winRL"), j.optBoolean("winRR"),
                            j.optBoolean("hasBleWin"), j.optBoolean("bleInRange"),
                            j.optBoolean("bleCanStart"), j.optBoolean("bleCanTrunk"),
                            j.optBoolean("bleCanWin"), j.optString("blePower", ""),
                            j.optDouble("battTemp", Double.NaN), j.optInt("battCycles", -1),
                            j.optBoolean("brakeWarn"), j.optBoolean("engineWarn"),
                            j.optBoolean("cpd"), j.optString("vehModel", ""),
                            j.optString("vehYear", ""), j.optString("vehColor", ""),
                            j.optString("fwVer", "")));
        } catch (Exception ignored) { return null; }
    }

    public VehicleTelemetry getActiveTelemetry(Context context) {
        return context == null ? getActiveTelemetry() : new SecureTokenStorage(context).getActiveTelemetry();
    }

    private static VehicleTelemetry.TripData getTrip(JSONObject json, String key) {
        JSONObject trip = json.optJSONObject(key);
        return trip == null ? null : new VehicleTelemetry.TripData(trip.optDouble("distance"),
                trip.optInt("duration"), trip.optDouble("consumption"), trip.optInt("speed"));
    }

    public boolean hasValidToken() {
        String token = getAccessToken();
        return token != null && !token.trim().isEmpty();
    }

    public void clearTokens() {
        prefs.edit().remove(KEY_ACCESS_TOKEN).remove(KEY_REFRESH_TOKEN).apply();
    }

    private static final String KEY_HOME_CARDS_ORDER = "home_cards_order";
    private static final String KEY_HOME_CARDS_VISIBLE = "home_cards_visible";
    public static final String DEFAULT_HOME_CARDS = com.togg.companion.core.HomeCardLayout.DEFAULT_ORDER;
    public static final String DEFAULT_HOME_CARDS_VISIBLE = com.togg.companion.core.HomeCardLayout.DEFAULT_VISIBLE;

    public String getHomeCardsOrder() {
        return com.togg.companion.core.HomeCardLayout.order(prefs.getString(KEY_HOME_CARDS_ORDER, DEFAULT_HOME_CARDS));
    }

    public void setHomeCardsOrder(String order) {
        prefs.edit().putString(KEY_HOME_CARDS_ORDER, order).apply();
    }

    public String getHomeCardsVisible() {
        return com.togg.companion.core.HomeCardLayout.visible(prefs.getString(KEY_HOME_CARDS_VISIBLE, DEFAULT_HOME_CARDS_VISIBLE));
    }

    public void setHomeCardsVisible(String visible) {
        prefs.edit().putString(KEY_HOME_CARDS_VISIBLE, visible).apply();
    }

    public void setHomeCards(String order, String visible) {
        prefs.edit().putString(KEY_HOME_CARDS_ORDER, com.togg.companion.core.HomeCardLayout.order(order))
                .putString(KEY_HOME_CARDS_VISIBLE, com.togg.companion.core.HomeCardLayout.visible(visible)).apply();
    }

    private static final String KEY_LAST_KNOWN_LAT = "last_known_lat";
    private static final String KEY_LAST_KNOWN_LON = "last_known_lon";
    private static final String KEY_LAST_KNOWN_ADDR = "last_known_addr";
    private static final String KEY_QUICK_ACTIONS_ORDER = "quick_actions_order";
    private static final String KEY_HEADLIGHTS_ON = "headlights_on";
    private static final String KEY_CLIMATE_TARGET_TEMP = "climate_target_temp_c";
    private static final String KEY_TRIP_BACKEND_URL = "trip_efficiency_backend_url";
    private static final String KEY_TRIP_BACKEND_TOKEN = "trip_efficiency_backend_token";
    public static final String DEFAULT_TRIP_BACKEND_URL = "https://togg-companion-trip-efficiency.ahmetyozyurt.workers.dev";

    public static final String DEFAULT_QUICK_ACTIONS = "lock,trunk,climate";

    private static final String KEY_APP_THEME = "app_theme";

    public String getAppTheme() { return prefs.getString(KEY_APP_THEME, "system"); }

    public void setAppTheme(String theme) {
        if (!"dark".equals(theme) && !"light".equals(theme)) theme = "system";
        prefs.edit().putString(KEY_APP_THEME, theme).apply();
    }

    public void saveLastLocation(double lat, double lon, String addr) {
        if (lat == 0.0 && lon == 0.0) return;
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_LAST_KNOWN_LAT, String.valueOf(lat));
        ed.putString(KEY_LAST_KNOWN_LON, String.valueOf(lon));
        if (addr != null && !addr.trim().isEmpty() && !addr.contains("belirleniyor")) {
            ed.putString(KEY_LAST_KNOWN_ADDR, addr.trim());
        }
        ed.apply();
    }

    public boolean hasSavedLocation() {
        return prefs.contains(KEY_LAST_KNOWN_LAT) && prefs.contains(KEY_LAST_KNOWN_LON);
    }

    public double getLastLat() {
        String s = prefs.getString(KEY_LAST_KNOWN_LAT, null);
        if (s == null) return 0.0;
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0.0;
        }
    }

    public double getLastLon() {
        String s = prefs.getString(KEY_LAST_KNOWN_LON, null);
        if (s == null) return 0.0;
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0.0;
        }
    }

    public String getLastAddress() {
        return prefs.getString(KEY_LAST_KNOWN_ADDR, "");
    }

    public String getQuickActionsOrder() {
        return prefs.getString(KEY_QUICK_ACTIONS_ORDER, DEFAULT_QUICK_ACTIONS);
    }

    public void setQuickActionsOrder(String order) {
        prefs.edit().putString(KEY_QUICK_ACTIONS_ORDER, order != null ? order : DEFAULT_QUICK_ACTIONS).apply();
    }

    public boolean isHeadlightsOn() {
        return prefs.getBoolean(KEY_HEADLIGHTS_ON, false);
    }

    public void setHeadlightsOn(boolean on) {
        prefs.edit().putBoolean(KEY_HEADLIGHTS_ON, on).apply();
    }

    public double getClimateTargetTemp() {
        long raw = prefs.getLong(KEY_CLIMATE_TARGET_TEMP,
                Double.doubleToLongBits(com.togg.companion.core.ClimateControlStatus.DEFAULT_TEMP_C));
        return com.togg.companion.core.ClimateControlStatus.clampTemperature(Double.longBitsToDouble(raw));
    }

    public void setClimateTargetTemp(double celsius) {
        double clamped = com.togg.companion.core.ClimateControlStatus.clampTemperature(celsius);
        prefs.edit().putLong(KEY_CLIMATE_TARGET_TEMP, Double.doubleToLongBits(clamped)).apply();
    }

    public String getTripBackendUrl() {
        String url = prefs.getString(KEY_TRIP_BACKEND_URL, "");
        return url != null ? url.trim() : "";
    }

    public void setTripBackendUrl(String url) {
        prefs.edit().putString(KEY_TRIP_BACKEND_URL, url != null ? url.trim() : "").apply();
    }

    public String getTripBackendToken() {
        String token = prefs.getString(KEY_TRIP_BACKEND_TOKEN, "");
        return token != null ? token.trim() : "";
    }

    public void setTripBackendToken(String token) {
        prefs.edit().putString(KEY_TRIP_BACKEND_TOKEN, token != null ? token.trim() : "").apply();
    }

    public boolean hasTripBackendConfig() {
        return getTripBackendToken().length() >= 12
                && (!getTripBackendUrl().isEmpty() || !DEFAULT_TRIP_BACKEND_URL.isEmpty());
    }

    private static final String KEY_DRIVE_WATCH_UNTIL_MS = "drive_watch_until_ms";
    private static final String KEY_DRIVE_WATCH_SOURCE = "drive_watch_source";
    private static final String KEY_CAR_BT_WATCH_ADDRESS = "car_bt_watch_address";
    private static final String KEY_CAR_BT_WATCH_NAME = "car_bt_watch_name";
    private static final String KEY_CLOUD_ABRP_ENABLED = "cloud_abrp_enabled";
    private static final String KEY_CLOUD_ABRP_HAS_TOKEN = "cloud_abrp_has_token";
    private static final String KEY_CLOUD_ABRP_MASKED_TOKEN = "cloud_abrp_masked_token";
    private static final String KEY_CLOUD_ABRP_LAST_SENT_MS = "cloud_abrp_last_sent_ms";
    private static final String KEY_CLOUD_ABRP_LAST_ERROR = "cloud_abrp_last_error";

    public long getDriveWatchUntilMs() {
        return prefs.getLong(KEY_DRIVE_WATCH_UNTIL_MS, 0L);
    }

    public String getDriveWatchSource() {
        String s = prefs.getString(KEY_DRIVE_WATCH_SOURCE, "");
        return s != null ? s.trim() : "";
    }

    public boolean isDriveWatchActiveNow() {
        return getDriveWatchUntilMs() > System.currentTimeMillis();
    }

    public void setDriveWatchState(long untilMs, String source) {
        String cleanSource = ("manual".equals(source) || "bluetooth".equals(source)) && untilMs > 0L
                ? source : "";
        prefs.edit()
                .putLong(KEY_DRIVE_WATCH_UNTIL_MS, Math.max(0L, untilMs))
                .putString(KEY_DRIVE_WATCH_SOURCE, cleanSource)
                .apply();
    }

    public String getCarBtWatchAddress() {
        String addr = prefs.getString(KEY_CAR_BT_WATCH_ADDRESS, "");
        return addr != null ? addr.trim().toUpperCase(java.util.Locale.ROOT) : "";
    }

    public String getCarBtWatchName() {
        String name = prefs.getString(KEY_CAR_BT_WATCH_NAME, "");
        return name != null ? name.trim() : "";
    }

    public void setCarBtWatchDevice(String address, String name) {
        String cleanAddr = address == null ? "" : address.trim().toUpperCase(java.util.Locale.ROOT);
        String cleanName = cleanAddr.isEmpty() || name == null ? "" : name.trim();
        prefs.edit()
                .putString(KEY_CAR_BT_WATCH_ADDRESS, cleanAddr)
                .putString(KEY_CAR_BT_WATCH_NAME, cleanName)
                .apply();
    }

    public boolean isCloudAbrpEnabled() {
        return prefs.getBoolean(KEY_CLOUD_ABRP_ENABLED, false);
    }

    public boolean hasCloudAbrpToken() {
        return prefs.getBoolean(KEY_CLOUD_ABRP_HAS_TOKEN, false);
    }

    public String getCloudAbrpMaskedToken() {
        String s = prefs.getString(KEY_CLOUD_ABRP_MASKED_TOKEN, "");
        return s != null ? s.trim() : "";
    }

    public long getCloudAbrpLastSentMs() {
        return prefs.getLong(KEY_CLOUD_ABRP_LAST_SENT_MS, 0L);
    }

    public String getCloudAbrpLastError() {
        String s = prefs.getString(KEY_CLOUD_ABRP_LAST_ERROR, "");
        return s != null ? s.trim() : "";
    }

    public void setCloudAbrpCachedStatus(boolean enabled, boolean hasToken, String maskedToken,
                                         double capacityKwh, long lastSentMs, String lastError) {
        SharedPreferences.Editor ed = prefs.edit()
                .putBoolean(KEY_CLOUD_ABRP_ENABLED, enabled)
                .putBoolean(KEY_CLOUD_ABRP_HAS_TOKEN, hasToken)
                .putString(KEY_CLOUD_ABRP_MASKED_TOKEN, maskedToken != null ? maskedToken.trim() : "")
                .putLong(KEY_CLOUD_ABRP_LAST_SENT_MS, Math.max(0L, lastSentMs))
                .putString(KEY_CLOUD_ABRP_LAST_ERROR, lastError != null ? lastError.trim() : "");
        if (Double.isFinite(capacityKwh) && capacityKwh >= 20.0 && capacityKwh <= 200.0) {
            ed.putLong(KEY_ABRP_CAPACITY, Double.doubleToLongBits(capacityKwh));
        }
        ed.apply();
    }
}
