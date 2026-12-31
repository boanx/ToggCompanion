package com.togg.companion.data.remote;

import com.togg.companion.core.CostOverviewRecord;
import com.togg.companion.core.TripEfficiencyRecord;
import com.togg.companion.data.SecureTokenStorage;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * HTTP client for the Trip History &amp; Efficiency Cloudflare Worker API.
 *
 * <p>Security invariants:
 * <ul>
 *   <li>Reads trips via {@code GET /api/v1/trips} and {@code GET /api/v1/trips/{id}}.</li>
 *   <li>Provisions/clears the Worker's dedicated live polling credentials only on explicit user
 *       action via {@code POST /api/v1/config} and {@code DELETE /api/v1/config}.</li>
 *   <li>Requires {@code https://} for remote hosts and refuses redirects so the
 *       {@code Authorization: Bearer} token is never forwarded to another origin.</li>
 * </ul>
 */
public final class TripBackendApiClient {
    private static final int MAX_RESPONSE_CHARS = 262_144;

    public interface TripListCallback {
        void onSuccess(TripEfficiencyRecord.TripListPayload payload);
        void onError(String message);
    }

    public interface TripDetailCallback {
        void onSuccess(TripEfficiencyRecord detail);
        void onError(String message);
    }

    public interface TripDetailFullCallback {
        void onSuccess(TripEfficiencyRecord.TripDetailPayload detail);
        void onError(String message);
    }

    public interface ConfigActionCallback {
        void onSuccess(String maskedVin);
        void onError(String message);
    }

    private final SecureTokenStorage storage;

    public TripBackendApiClient(SecureTokenStorage storage) {
        this.storage = storage;
    }

    public void fetchTrips(int limit, TripListCallback callback) {
        fetchTrips(limit, false, callback);
    }

    public void fetchTrips(int limit, boolean forceRefresh, TripListCallback callback) {
        if (callback == null) return;
        final int clampedLimit = Math.max(1, Math.min(100, limit));
        final String query = "/api/v1/trips?limit=" + clampedLimit + (forceRefresh ? "&refresh=1" : "");
        new Thread(() -> {
            try {
                String baseUrl = normalizeAndValidateBaseUrl(storage.getTripBackendUrl());
                String token = requireApiToken(storage.getTripBackendToken());
                String body = executeReadOnlyGet(baseUrl + query, token);
                TripEfficiencyRecord.TripListPayload parsed = TripEfficiencyRecord.parseTripsPayload(body);
                callback.onSuccess(parsed);
            } catch (IllegalArgumentException configError) {
                callback.onError(configError.getMessage());
            } catch (ApiException apiError) {
                callback.onError(apiError.getMessage());
            } catch (Exception error) {
                callback.onError("Bulut sunucusuna ulaşılamadı. Bağlantıyı ve adresi kontrol edin.");
            }
        }, "togg-trip-history-list").start();
    }

    public void fetchTripDetail(String tripId, TripDetailCallback callback) {
        if (callback == null) return;
        fetchTripDetailFull(tripId, new TripDetailFullCallback() {
            @Override public void onSuccess(TripEfficiencyRecord.TripDetailPayload detail) {
                callback.onSuccess(detail.trip);
            }
            @Override public void onError(String message) {
                callback.onError(message);
            }
        });
    }

    public void fetchTripDetailFull(String tripId, TripDetailFullCallback callback) {
        if (callback == null) return;
        if (tripId == null || tripId.trim().isEmpty()) {
            callback.onError("Geçersiz yolculuk kimliği.");
            return;
        }
        final String trimmedId = tripId.trim();
        new Thread(() -> {
            try {
                String baseUrl = normalizeAndValidateBaseUrl(storage.getTripBackendUrl());
                String token = requireApiToken(storage.getTripBackendToken());
                String encodedId = URLEncoder.encode(trimmedId, StandardCharsets.UTF_8.name());
                String body = executeReadOnlyGet(baseUrl + "/api/v1/trips/" + encodedId, token);
                TripEfficiencyRecord.TripDetailPayload detail = TripEfficiencyRecord.parseTripDetailFullPayload(body);
                callback.onSuccess(detail);
            } catch (IllegalArgumentException configError) {
                callback.onError(configError.getMessage());
            } catch (ApiException apiError) {
                callback.onError(apiError.getMessage());
            } catch (Exception error) {
                callback.onError("Yolculuk detayı okunamadı. Bağlantıyı kontrol edin.");
            }
        }, "togg-trip-history-detail").start();
    }

    public void saveLiveVehicleConfig(String rawVin, String ownerId, String refreshToken, ConfigActionCallback callback) {
        if (callback == null) return;
        new Thread(() -> {
            try {
                String baseUrl = normalizeAndValidateBaseUrl(storage.getTripBackendUrl());
                String token = requireApiToken(storage.getTripBackendToken());
                String vin = rawVin == null ? "" : rawVin.trim().toUpperCase(Locale.ROOT);
                if (!vin.matches("[A-HJ-NPR-Z0-9]{17}") || SecureTokenStorage.DEMO_VIN.equalsIgnoreCase(vin)) {
                    throw new IllegalArgumentException("17 haneli geçerli bir araç şasi numarası (VIN) girin.");
                }
                String rt = refreshToken == null ? "" : refreshToken.trim();
                if (rt.length() < 20) {
                    throw new IllegalArgumentException("Geçerli bir Togg ID oturum yenileme anahtarı alınamadı.");
                }
                JSONObject payload = new JSONObject();
                payload.put("vin", vin);
                payload.put("ownerId", ownerId == null ? "" : ownerId.trim());
                payload.put("refreshToken", rt);
                String body = executeConfigRequest(baseUrl + "/api/v1/config", "POST", token, payload.toString());
                JSONObject res = new JSONObject(body);
                callback.onSuccess(res.optString("maskedVin", ""));
            } catch (IllegalArgumentException configError) {
                callback.onError(configError.getMessage());
            } catch (ApiException apiError) {
                callback.onError(apiError.getMessage());
            } catch (Exception error) {
                callback.onError("Bulut araç bağlantısı kaydedilemedi. Bağlantıyı kontrol edin.");
            }
        }, "togg-trip-config-save").start();
    }

    public void clearLiveVehicleConfig(ConfigActionCallback callback) {
        if (callback == null) return;
        new Thread(() -> {
            try {
                String baseUrl = normalizeAndValidateBaseUrl(storage.getTripBackendUrl());
                String token = requireApiToken(storage.getTripBackendToken());
                executeConfigRequest(baseUrl + "/api/v1/config", "DELETE", token, null);
                callback.onSuccess("");
            } catch (IllegalArgumentException configError) {
                callback.onError(configError.getMessage());
            } catch (ApiException apiError) {
                callback.onError(apiError.getMessage());
            } catch (Exception error) {
                callback.onError("Bulut araç bağlantısı kaldırılamadı.");
            }
        }, "togg-trip-config-clear").start();
    }

    public static final class DriveWatchResponse {
        public final boolean active;
        public final long untilMs;
        public final String source;
        public final String drivingState;
        public final TripEfficiencyRecord.AbrpCloudInfo abrp;

        public DriveWatchResponse(boolean active, long untilMs, String source, String drivingState,
                                  TripEfficiencyRecord.AbrpCloudInfo abrp) {
            this.active = active;
            this.untilMs = untilMs;
            this.source = source != null ? source : "";
            this.drivingState = drivingState != null ? drivingState : "UNKNOWN";
            this.abrp = abrp;
        }
    }

    public interface DriveWatchCallback {
        void onSuccess(DriveWatchResponse response);
        void onError(String message);
    }

    public interface AbrpActionCallback {
        void onSuccess(TripEfficiencyRecord.AbrpCloudInfo abrp);
        void onError(String message);
    }

    private String resolveBaseUrl() {
        String saved = storage.getTripBackendUrl();
        if (saved.isEmpty()) saved = SecureTokenStorage.DEFAULT_TRIP_BACKEND_URL;
        return normalizeAndValidateBaseUrl(saved);
    }

    public DriveWatchResponse setDriveWatchSync(boolean active, String source) throws Exception {
        String baseUrl = resolveBaseUrl();
        String token = requireApiToken(storage.getTripBackendToken());
        String cleanSource = "bluetooth".equals(source) ? "bluetooth" : "manual";
        JSONObject payload = new JSONObject();
        payload.put("active", active);
        payload.put("source", cleanSource);
        String body = executeConfigRequest(baseUrl + "/api/v1/drive-watch", "POST", token, payload.toString());
        JSONObject root = new JSONObject(body);
        TripEfficiencyRecord.DriveWatchInfo dw = TripEfficiencyRecord.parseDriveWatchObject(root.optJSONObject("driveWatch"));
        TripEfficiencyRecord.AbrpCloudInfo abrp = TripEfficiencyRecord.parseAbrpObject(root.optJSONObject("abrp"));
        boolean resActive = dw != null && dw.active;
        long resUntil = dw != null ? dw.untilMs : 0L;
        String resSource = dw != null ? dw.source : "";
        storage.setDriveWatchState(resActive ? resUntil : 0L, resActive ? resSource : "");
        if (abrp != null) {
            storage.setCloudAbrpCachedStatus(abrp.enabled, abrp.hasToken, abrp.maskedToken,
                    abrp.capacityKwh, abrp.lastSentAtMs, abrp.lastError);
        }
        return new DriveWatchResponse(resActive, resUntil, resSource, root.optString("drivingState", "UNKNOWN"), abrp);
    }

    public void setDriveWatch(boolean active, String source, DriveWatchCallback callback) {
        new Thread(() -> {
            try {
                DriveWatchResponse res = setDriveWatchSync(active, source);
                if (callback != null) callback.onSuccess(res);
            } catch (IllegalArgumentException | ApiException err) {
                if (callback != null) callback.onError(err.getMessage());
            } catch (Exception err) {
                if (callback != null) callback.onError("Sürüş Aktif güncellenemedi. Bağlantıyı kontrol edin.");
            }
        }, "togg-drive-watch").start();
    }

    public void saveCloudAbrpConfig(boolean enabled, String tokenOrEmptyToKeep, double capacityKwh,
                                    AbrpActionCallback callback) {
        new Thread(() -> {
            try {
                String baseUrl = resolveBaseUrl();
                String apiToken = requireApiToken(storage.getTripBackendToken());
                JSONObject payload = new JSONObject();
                payload.put("enabled", enabled);
                if (tokenOrEmptyToKeep != null && !tokenOrEmptyToKeep.trim().isEmpty()) {
                    payload.put("token", tokenOrEmptyToKeep.trim());
                }
                if (Double.isFinite(capacityKwh) && capacityKwh >= 20.0 && capacityKwh <= 200.0) {
                    payload.put("capacityKwh", capacityKwh);
                }
                String body = executeConfigRequest(baseUrl + "/api/v1/abrp", "POST", apiToken, payload.toString());
                JSONObject root = new JSONObject(body);
                TripEfficiencyRecord.AbrpCloudInfo abrp = TripEfficiencyRecord.parseAbrpObject(root.optJSONObject("abrp"));
                if (abrp != null) {
                    storage.setCloudAbrpCachedStatus(abrp.enabled, abrp.hasToken, abrp.maskedToken,
                            abrp.capacityKwh, abrp.lastSentAtMs, abrp.lastError);
                }
                if (callback != null) callback.onSuccess(abrp);
            } catch (IllegalArgumentException | ApiException err) {
                if (callback != null) callback.onError(err.getMessage());
            } catch (Exception err) {
                if (callback != null) callback.onError("Bulut ABRP ayarları kaydedilemedi.");
            }
        }, "togg-abrp-config").start();
    }

    public void sendCloudAbrpNow(AbrpActionCallback callback) {
        new Thread(() -> {
            try {
                String baseUrl = resolveBaseUrl();
                String apiToken = requireApiToken(storage.getTripBackendToken());
                String body = executeConfigRequest(baseUrl + "/api/v1/abrp/send-now", "POST", apiToken, "{}");
                JSONObject root = new JSONObject(body);
                TripEfficiencyRecord.AbrpCloudInfo abrp = TripEfficiencyRecord.parseAbrpObject(root.optJSONObject("abrp"));
                if (abrp != null) {
                    storage.setCloudAbrpCachedStatus(abrp.enabled, abrp.hasToken, abrp.maskedToken,
                            abrp.capacityKwh, abrp.lastSentAtMs, abrp.lastError);
                }
                if (callback != null) callback.onSuccess(abrp);
            } catch (IllegalArgumentException | ApiException err) {
                if (callback != null) callback.onError(err.getMessage());
            } catch (Exception err) {
                if (callback != null) callback.onError("ABRP gönderilemedi. Bağlantıyı kontrol edin.");
            }
        }, "togg-abrp-send-now").start();
    }

    public interface CostOverviewCallback {
        void onSuccess(CostOverviewRecord overview);
        void onError(String message);
    }

    public interface InvoiceImportCallback {
        void onSuccess(CostOverviewRecord.InvoiceImportResult result);
        void onError(String message);
    }

    public interface SimpleActionCallback {
        void onSuccess();
        void onError(String message);
    }

    public interface CostSettingsCallback {
        void onSuccess(CostOverviewRecord.CostSettings settings);
        void onError(String message);
    }

    public void fetchCostOverview(int days, CostOverviewCallback callback) {
        if (callback == null) return;
        final String daysQuery = days >= 3650 ? "all" : String.valueOf(Math.max(1, days));
        new Thread(() -> {
            try {
                String baseUrl = resolveBaseUrl();
                String token = requireApiToken(storage.getTripBackendToken());
                String body = executeReadOnlyGet(baseUrl + "/api/v1/costs?days=" + daysQuery, token);
                CostOverviewRecord parsed = CostOverviewRecord.parseOverview(body);
                callback.onSuccess(parsed);
            } catch (IllegalArgumentException | ApiException err) {
                callback.onError(err.getMessage());
            } catch (Exception err) {
                callback.onError("Maliyet verileri okunamadı. Bağlantıyı kontrol edin.");
            }
        }, "togg-cost-overview").start();
    }

    public void uploadInvoiceJson(String rawJson, InvoiceImportCallback callback) {
        if (callback == null) return;
        new Thread(() -> {
            try {
                String trimmed = rawJson == null ? "" : rawJson.trim();
                if (trimmed.isEmpty()) {
                    throw new IllegalArgumentException("JSON içeriği boş.");
                }
                // Validate locally as a JSON object before sending.
                new JSONObject(trimmed);
                String baseUrl = resolveBaseUrl();
                String token = requireApiToken(storage.getTripBackendToken());
                String body = executeConfigRequest(baseUrl + "/api/v1/invoices", "POST", token, trimmed);
                callback.onSuccess(CostOverviewRecord.parseImportResult(body));
            } catch (org.json.JSONException invalid) {
                callback.onError("Seçilen dosya geçerli bir JSON nesnesi değil.");
            } catch (IllegalArgumentException | ApiException err) {
                callback.onError(err.getMessage());
            } catch (Exception err) {
                callback.onError("Faturalar yüklenemedi. Bağlantıyı kontrol edin.");
            }
        }, "togg-invoice-upload").start();
    }

    public void updateInvoice(String invoiceId, String rawJson, SimpleActionCallback callback) {
        if (callback == null) return;
        new Thread(() -> {
            try {
                if (invoiceId == null || invoiceId.trim().isEmpty()) {
                    throw new IllegalArgumentException("Geçersiz fatura kimliği.");
                }
                String trimmed = rawJson == null ? "" : rawJson.trim();
                if (trimmed.isEmpty()) {
                    throw new IllegalArgumentException("Fatura verisi boş.");
                }
                new JSONObject(trimmed);
                String baseUrl = resolveBaseUrl();
                String token = requireApiToken(storage.getTripBackendToken());
                String encoded = URLEncoder.encode(invoiceId.trim(), StandardCharsets.UTF_8.name());
                executeConfigRequest(baseUrl + "/api/v1/invoices/" + encoded, "PUT", token, trimmed);
                callback.onSuccess();
            } catch (org.json.JSONException invalid) {
                callback.onError("Fatura verisi geçerli JSON değil.");
            } catch (IllegalArgumentException | ApiException err) {
                callback.onError(err.getMessage());
            } catch (Exception err) {
                callback.onError("Fatura güncellenemedi. Bağlantıyı kontrol edin.");
            }
        }, "togg-invoice-update").start();
    }

    public void deleteInvoice(String invoiceId, SimpleActionCallback callback) {
        if (callback == null) return;
        new Thread(() -> {
            try {
                if (invoiceId == null || invoiceId.trim().isEmpty()) {
                    throw new IllegalArgumentException("Geçersiz fatura kimliği.");
                }
                String baseUrl = resolveBaseUrl();
                String token = requireApiToken(storage.getTripBackendToken());
                String encoded = URLEncoder.encode(invoiceId.trim(), StandardCharsets.UTF_8.name());
                executeConfigRequest(baseUrl + "/api/v1/invoices/" + encoded, "DELETE", token, null);
                callback.onSuccess();
            } catch (IllegalArgumentException | ApiException err) {
                callback.onError(err.getMessage());
            } catch (Exception err) {
                callback.onError("Fatura silinemedi. Bağlantıyı kontrol edin.");
            }
        }, "togg-invoice-delete").start();
    }

    public void saveCostSettings(CostOverviewRecord.CostSettings settings, CostSettingsCallback callback) {
        if (callback == null) return;
        new Thread(() -> {
            try {
                String baseUrl = resolveBaseUrl();
                String token = requireApiToken(storage.getTripBackendToken());
                JSONObject payload = new JSONObject();
                payload.put("homeChargingEnabled", settings.homeChargingEnabled);
                payload.put("homeTariffTryPerKwh", settings.homeTariffTryPerKwh);
                payload.put("homeAcLossPct", settings.homeAcLossPct);
                payload.put("fallbackTryPerKwh", settings.fallbackTryPerKwh);
                payload.put("includeGiftCards", settings.includeGiftCards);
                payload.put("includeIdleFees", settings.includeIdleFees);
                String body = executeConfigRequest(baseUrl + "/api/v1/costs/settings", "POST", token, payload.toString());
                JSONObject root = new JSONObject(body);
                JSONObject st = root.optJSONObject("settings");
                CostOverviewRecord.CostSettings saved = st == null ? settings : new CostOverviewRecord.CostSettings(
                        st.optBoolean("homeChargingEnabled", settings.homeChargingEnabled),
                        st.optDouble("homeTariffTryPerKwh", settings.homeTariffTryPerKwh),
                        st.optDouble("homeAcLossPct", settings.homeAcLossPct),
                        st.optDouble("fallbackTryPerKwh", settings.fallbackTryPerKwh),
                        st.optBoolean("includeGiftCards", settings.includeGiftCards),
                        st.optBoolean("includeIdleFees", settings.includeIdleFees)
                );
                callback.onSuccess(saved);
            } catch (IllegalArgumentException | ApiException err) {
                callback.onError(err.getMessage());
            } catch (Exception err) {
                callback.onError("Tarife ayarları kaydedilemedi.");
            }
        }, "togg-cost-settings").start();
    }

    public static String normalizeAndValidateBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Önce sunucu adresini girin.");
        }
        String candidate = rawUrl.trim();
        URL parsed;
        try {
            parsed = new URL(candidate);
        } catch (MalformedURLException invalid) {
            throw new IllegalArgumentException("Sunucu adresi geçerli bir URL değil (Örn: https://ornek.workers.dev).");
        }
        if (parsed.getUserInfo() != null && !parsed.getUserInfo().isEmpty()) {
            throw new IllegalArgumentException("Sunucu adresinde kullanıcı adı/parola bulunmamalıdır.");
        }
        if (parsed.getQuery() != null || parsed.getRef() != null) {
            throw new IllegalArgumentException("Sunucu kök adresinde sorgu parametresi bulunmamalıdır.");
        }
        String protocol = parsed.getProtocol().toLowerCase(Locale.ROOT);
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if (host.isEmpty()) {
            throw new IllegalArgumentException("Sunucu alanı (host) eksik.");
        }
        boolean isLocalLoopback = "127.0.0.1".equals(host) || "localhost".equals(host) || "10.0.2.2".equals(host);
        if (!"https".equals(protocol) && !("http".equals(protocol) && isLocalLoopback)) {
            throw new IllegalArgumentException("Güvenlik için uzak sunucu HTTPS kullanmalıdır.");
        }
        String path = parsed.getPath() == null ? "" : parsed.getPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.endsWith("/api/v1/trips")) {
            path = path.substring(0, path.length() - "/api/v1/trips".length());
        } else if (path.endsWith("/api/v1/config")) {
            path = path.substring(0, path.length() - "/api/v1/config".length());
        } else if (path.endsWith("/api/v1/status")) {
            path = path.substring(0, path.length() - "/api/v1/status".length());
        } else if (path.endsWith("/api/v1/drive-watch")) {
            path = path.substring(0, path.length() - "/api/v1/drive-watch".length());
        } else if (path.endsWith("/api/v1/abrp/send-now")) {
            path = path.substring(0, path.length() - "/api/v1/abrp/send-now".length());
        } else if (path.endsWith("/api/v1/abrp")) {
            path = path.substring(0, path.length() - "/api/v1/abrp".length());
        } else if (path.endsWith("/api/v1/costs/settings")) {
            path = path.substring(0, path.length() - "/api/v1/costs/settings".length());
        } else if (path.endsWith("/api/v1/costs")) {
            path = path.substring(0, path.length() - "/api/v1/costs".length());
        } else if (path.endsWith("/api/v1/invoices")) {
            path = path.substring(0, path.length() - "/api/v1/invoices".length());
        } else if (path.endsWith("/api/v1")) {
            path = path.substring(0, path.length() - "/api/v1".length());
        }
        int port = parsed.getPort();
        String portSuffix = port > 0 && port != parsed.getDefaultPort() ? ":" + port : "";
        return protocol + "://" + host + portSuffix + path;
    }

    static String requireApiToken(String rawToken) {
        if (rawToken == null || rawToken.trim().length() < 12) {
            throw new IllegalArgumentException("Geçerli API anahtarı (en az 12 karakter) gerekli.");
        }
        return rawToken.trim();
    }

    private static String executeReadOnlyGet(String requestUrl, String bearerToken) throws IOException, ApiException {
        return executeHttp(requestUrl, "GET", bearerToken, null, 12_000, 12_000);
    }

    private static String executeConfigRequest(String requestUrl, String method, String bearerToken, String jsonBody)
            throws IOException, ApiException {
        return executeHttp(requestUrl, method, bearerToken, jsonBody, 15_000, 20_000);
    }

    private static String executeHttp(String requestUrl, String method, String bearerToken, String jsonBody,
                                      int connectTimeoutMs, int readTimeoutMs) throws IOException, ApiException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(requestUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Cache-Control", "no-store");
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            if (jsonBody != null) {
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(bytes);
                }
            }

            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String body = stream != null ? readBoundedStream(stream) : "";

            if (code >= 200 && code < 300) {
                return body;
            }
            String serverMsg = extractSafeErrorField(body);
            if (code == 401 || code == 403) {
                throw new ApiException(serverMsg.isEmpty()
                        ? "Yetkisiz erişim (HTTP " + code + "). API anahtarını kontrol edin."
                        : serverMsg);
            }
            if (code == 404) {
                throw new ApiException(serverMsg.isEmpty()
                        ? "Kayıt veya adres bulunamadı (HTTP 404)."
                        : serverMsg);
            }
            if (code >= 300 && code < 400) {
                throw new ApiException("Sunucu yönlendirmesi güvenlik nedeniyle reddedildi (HTTP " + code + ").");
            }
            throw new ApiException(serverMsg.isEmpty()
                    ? "Sunucu hatası (HTTP " + code + ")."
                    : serverMsg);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readBoundedStream(InputStream stream) throws IOException {
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            StringBuilder out = new StringBuilder();
            char[] buf = new char[2048];
            int count;
            while ((count = reader.read(buf)) != -1) {
                if (out.length() + count > MAX_RESPONSE_CHARS) {
                    throw new IOException("Response exceeded safe size limit");
                }
                out.append(buf, 0, count);
            }
            return out.toString();
        }
    }

    private static String extractSafeErrorField(String body) {
        if (body == null || body.trim().isEmpty()) return "";
        try {
            JSONObject obj = new JSONObject(body);
            String msg = obj.optString("error", "").replaceAll("[\\r\\n\\t]+", " ").trim();
            return msg.length() > 140 ? msg.substring(0, 140) + "..." : msg;
        } catch (Exception ignored) {
            return "";
        }
    }

    private static final class ApiException extends Exception {
        ApiException(String message) {
            super(message);
        }
    }
}
