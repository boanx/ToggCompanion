package com.togg.companion.data.remote;

import com.togg.companion.core.TripEfficiencyRecord;
import com.togg.companion.data.SecureTokenStorage;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Strictly read-only HTTP client for the independent Trip History &amp; Efficiency backend API.
 *
 * <p>Security &amp; isolation invariants:
 * <ul>
 *   <li>Only performs {@code GET /api/v1/trips} and {@code GET /api/v1/trips/{id}}.</li>
 *   <li>Never polls Trumore/TVA, never collects local vehicle telemetry, never uploads trips,
 *       and never reads or transmits Togg ID OAuth tokens or vehicle VINs.</li>
 *   <li>Requires {@code https://} for remote hosts and refuses redirects so the read-only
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

    private final SecureTokenStorage storage;

    public TripBackendApiClient(SecureTokenStorage storage) {
        this.storage = storage;
    }

    public void fetchTrips(int limit, TripListCallback callback) {
        if (callback == null) return;
        final int clampedLimit = Math.max(1, Math.min(100, limit));
        new Thread(() -> {
            try {
                String baseUrl = normalizeAndValidateBaseUrl(storage.getTripBackendUrl());
                String token = requireApiToken(storage.getTripBackendToken());
                String body = executeReadOnlyGet(baseUrl + "/api/v1/trips?limit=" + clampedLimit, token);
                TripEfficiencyRecord.TripListPayload parsed = TripEfficiencyRecord.parseTripsPayload(body);
                callback.onSuccess(parsed);
            } catch (IllegalArgumentException configError) {
                callback.onError(configError.getMessage());
            } catch (ApiException apiError) {
                callback.onError(apiError.getMessage());
            } catch (Exception error) {
                callback.onError("Yolculuk geçmişi sunucusuna ulaşılamadı. Bağlantıyı ve sunucu adresini kontrol edin.");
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

    public static String normalizeAndValidateBaseUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("Önce Sunucu Ayarları ekranından yolculuk sunucusu adresini girin.");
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
            throw new IllegalArgumentException("Güvenlik için uzak yolculuk sunucusu HTTPS kullanmalıdır.");
        }
        String path = parsed.getPath() == null ? "" : parsed.getPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        if (path.endsWith("/api/v1/trips")) {
            path = path.substring(0, path.length() - "/api/v1/trips".length());
        } else if (path.endsWith("/api/v1")) {
            path = path.substring(0, path.length() - "/api/v1".length());
        }
        int port = parsed.getPort();
        String portSuffix = port > 0 && port != parsed.getDefaultPort() ? ":" + port : "";
        return protocol + "://" + host + portSuffix + path;
    }

    static String requireApiToken(String rawToken) {
        if (rawToken == null || rawToken.trim().length() < 12) {
            throw new IllegalArgumentException("Geçerli salt okunur API erişim anahtarı (en az 12 karakter) gerekli.");
        }
        return rawToken.trim();
    }

    private static String executeReadOnlyGet(String requestUrl, String bearerToken) throws IOException, ApiException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(requestUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(12_000);
            conn.setReadTimeout(12_000);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Cache-Control", "no-store");
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);

            int code = conn.getResponseCode();
            InputStream stream = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String body = stream != null ? readBoundedStream(stream) : "";

            if (code >= 200 && code < 300) {
                return body;
            }
            if (code == 401 || code == 403) {
                throw new ApiException("Yetkisiz erişim (HTTP " + code + "). Sunucu API erişim anahtarını kontrol edin.");
            }
            if (code == 404) {
                throw new ApiException("Yolculuk kaydı veya API yolu bulunamadı (HTTP 404).");
            }
            if (code >= 300 && code < 400) {
                throw new ApiException("Sunucu yönlendirmesi güvenlik nedeniyle reddedildi (HTTP " + code + "). Doğrudan HTTPS adresini girin.");
            }
            String serverMsg = extractSafeErrorField(body);
            throw new ApiException("Sunucu hatası (HTTP " + code + ")" + (serverMsg.isEmpty() ? "." : ": " + serverMsg));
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
            return msg.length() > 120 ? msg.substring(0, 120) + "..." : msg;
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
