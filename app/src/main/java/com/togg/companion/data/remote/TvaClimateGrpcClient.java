package com.togg.companion.data.remote;

import com.togg.companion.core.ClimateControlStatus;
import com.togg.companion.core.ClimateProtoCodec;
import com.togg.companion.core.ToggAuthManager;
import com.togg.companion.core.VehicleTelemetry;
import com.togg.companion.data.SecureTokenStorage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * HTTP/2 gRPC client for Togg TVA remote climate control
 * ({@code tr.com.togg.tva.remotecontrol.gRpcRemoteControlService} on {@code tva-api.togg.cloud:9443}).
 *
 * <p>Implements both {@code GetClimateControlStatus} (reading the initial frame from the
 * server-streaming RPC and closing the stream cleanly) and {@code SendClimateControlCommand}
 * (unary RPC with post-command readback verification and single-flight command serialization).
 */
public final class TvaClimateGrpcClient {
    public static final String DEFAULT_BASE_URL = "https://tva-api.togg.cloud:9443";
    public static final String SERVICE_PATH = "/tr.com.togg.tva.remotecontrol.gRpcRemoteControlService";
    public static final String GET_STATUS_PATH = SERVICE_PATH + "/GetClimateControlStatus";
    public static final String SEND_COMMAND_PATH = SERVICE_PATH + "/SendClimateControlCommand";

    private static final MediaType GRPC_MEDIA_TYPE = MediaType.parse("application/grpc");
    private static final AtomicBoolean COMMAND_IN_FLIGHT = new AtomicBoolean(false);

    // gRPC canonical status codes
    private static final int GRPC_OK = 0;
    private static final int GRPC_NOT_FOUND = 5;
    private static final int GRPC_PERMISSION_DENIED = 7;
    private static final int GRPC_RESOURCE_EXHAUSTED = 8;
    private static final int GRPC_UNAVAILABLE = 14;
    private static final int GRPC_UNAUTHENTICATED = 16;

    private static volatile OkHttpClient sharedHttpClient;

    public interface StatusCallback {
        void onSuccess(ClimateControlStatus status, boolean isLive);
        void onError(String message);
    }

    public interface CommandCallback {
        /** Command accepted by TVA and confirmed by status readback (or Demo simulation). */
        void onSuccess(ClimateControlStatus status, String message, boolean isLive);
        /** Command accepted by TVA ({@code grpc-status == 0}), vehicle wake/apply still pending. */
        default void onAccepted(ClimateControlStatus optimisticStatus, String message) {
            onSuccess(optimisticStatus, message, true);
        }
        void onError(String message);
    }

    interface CredentialSource {
        boolean isDemoMode();
        boolean hasValidToken();
        boolean isDemoVin();
        String getVin();
        String getAccessToken();
        String getRefreshToken();
        void setTokens(String accessToken, String refreshToken);
        double getClimateTargetTemp();
        void setClimateTargetTemp(double celsius);
        VehicleTelemetry getActiveTelemetry();
    }

    private static final class StorageCredentialSource implements CredentialSource {
        private final SecureTokenStorage storage;
        StorageCredentialSource(SecureTokenStorage storage) { this.storage = storage; }
        @Override public boolean isDemoMode() { return storage.isDemoMode(); }
        @Override public boolean hasValidToken() { return storage.hasValidToken(); }
        @Override public boolean isDemoVin() { return storage.isDemoVin(); }
        @Override public String getVin() { return storage.getVin(); }
        @Override public String getAccessToken() { return storage.getAccessToken(); }
        @Override public String getRefreshToken() { return storage.getRefreshToken(); }
        @Override public void setTokens(String accessToken, String refreshToken) {
            storage.setAccessToken(accessToken);
            storage.setRefreshToken(refreshToken);
        }
        @Override public double getClimateTargetTemp() { return storage.getClimateTargetTemp(); }
        @Override public void setClimateTargetTemp(double celsius) { storage.setClimateTargetTemp(celsius); }
        @Override public VehicleTelemetry getActiveTelemetry() { return storage.getActiveTelemetry(); }
    }

    private final CredentialSource storage;
    private final OkHttpClient httpClient;
    private final String baseUrl;

    public TvaClimateGrpcClient(SecureTokenStorage storage) {
        this(storage, getSharedClient(), DEFAULT_BASE_URL);
    }

    public TvaClimateGrpcClient(SecureTokenStorage storage, OkHttpClient httpClient, String baseUrl) {
        this(new StorageCredentialSource(storage), httpClient, baseUrl);
    }

    TvaClimateGrpcClient(CredentialSource storage, OkHttpClient httpClient, String baseUrl) {
        this.storage = storage;
        this.httpClient = httpClient != null ? httpClient : getSharedClient();
        String normalized = baseUrl != null && !baseUrl.trim().isEmpty() ? baseUrl.trim() : DEFAULT_BASE_URL;
        this.baseUrl = normalized.endsWith("/") ? normalized.substring(0, normalized.length() - 1) : normalized;
    }

    private static OkHttpClient getSharedClient() {
        OkHttpClient client = sharedHttpClient;
        if (client == null) {
            synchronized (TvaClimateGrpcClient.class) {
                client = sharedHttpClient;
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .protocols(Arrays.asList(Protocol.HTTP_2, Protocol.HTTP_1_1))
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .readTimeout(20, TimeUnit.SECONDS)
                            .writeTimeout(15, TimeUnit.SECONDS)
                            .retryOnConnectionFailure(false)
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .build();
                    sharedHttpClient = client;
                }
            }
        }
        return client;
    }

    /** Asynchronously fetches current remote climate state from TVA (or Demo snapshot in Demo Mode). */
    public void fetchStatus(StatusCallback callback) {
        if (callback == null) return;
        new Thread(() -> fetchStatusSync(callback, true), "togg-climate-status").start();
    }

    /** Asynchronously sends a remote climate activation/temperature or stop command to TVA. */
    public void sendCommand(boolean activate, double targetTemperatureCelsius, CommandCallback callback) {
        if (callback == null) return;
        if (!COMMAND_IN_FLIGHT.compareAndSet(false, true)) {
            callback.onError("Başka bir iklimlendirme komutu sürüyor. Sonucunu bekleyin.");
            return;
        }
        AtomicBoolean completed = new AtomicBoolean(false);
        CommandCallback once = new CommandCallback() {
            @Override
            public void onSuccess(ClimateControlStatus status, String message, boolean isLive) {
                if (completed.compareAndSet(false, true)) {
                    COMMAND_IN_FLIGHT.set(false);
                    callback.onSuccess(status, message, isLive);
                }
            }

            @Override
            public void onAccepted(ClimateControlStatus optimisticStatus, String message) {
                if (completed.compareAndSet(false, true)) {
                    COMMAND_IN_FLIGHT.set(false);
                    callback.onAccepted(optimisticStatus, message);
                }
            }

            @Override
            public void onError(String message) {
                if (completed.compareAndSet(false, true)) {
                    COMMAND_IN_FLIGHT.set(false);
                    callback.onError(message);
                }
            }
        };
        new Thread(() -> {
            try {
                executeCommandSync(activate, ClimateControlStatus.clampTemperature(targetTemperatureCelsius), once, true);
            } catch (Exception unexpected) {
                once.onError("İklimlendirme komutu gönderilemedi. Bağlantıyı ve oturumu kontrol edin.");
            }
        }, "togg-climate-command").start();
    }

    void fetchStatusSync(StatusCallback callback, boolean allowRefresh) {
        if (storage.isDemoMode()) {
            VehicleTelemetry cached = storage.getActiveTelemetry();
            boolean demoActive = cached != null && cached.isClimateActive;
            double demoTarget = cached != null && Double.isFinite(cached.targetHvacCelsius) && cached.targetHvacCelsius >= 15.0
                    ? cached.targetHvacCelsius : storage.getClimateTargetTemp();
            callback.onSuccess(new ClimateControlStatus(demoActive, demoTarget, true, System.currentTimeMillis()), false);
            return;
        }
        if (!storage.hasValidToken()) {
            callback.onError("Uzaktan iklimlendirme durumu için Togg ID oturumu gereklidir.");
            return;
        }
        String vin = storage.getVin();
        if (vin == null || vin.trim().isEmpty() || storage.isDemoVin()) {
            callback.onError("Gerçek araç şasi numarası (VIN) olmadan iklimlendirme durumu okunamaz.");
            return;
        }

        final String trimmedVin = vin.trim();
        final String accessToken = storage.getAccessToken();
        final String refreshToken = storage.getRefreshToken();

            if (allowRefresh && refreshToken != null && !refreshToken.isEmpty()
                    && isJwtExpiredOrNearExpiry(accessToken, System.currentTimeMillis() / 1000L)) {
                refreshAndRetry(trimmedVin, accessToken, refreshToken,
                        () -> fetchStatusSync(callback, false),
                        callback::onError);
                return;
            }

            byte[] framedRequest = ClimateProtoCodec.frameGrpcMessage(
                    ClimateProtoCodec.encodeGetStatusRequest(trimmedVin));
            Request request = buildGrpcRequest(GET_STATUS_PATH, accessToken, framedRequest);
            Call call = httpClient.newCall(request);
            try (Response response = call.execute()) {
                int httpCode = response.code();
                int headerGrpcStatus = parseGrpcStatus(response.header("grpc-status"));
                String headerGrpcMessage = decodeGrpcMessage(response.header("grpc-message"));

                if (isAuthExpired(httpCode, headerGrpcStatus) && allowRefresh
                        && refreshToken != null && !refreshToken.isEmpty()) {
                    refreshAndRetry(trimmedVin, accessToken, refreshToken,
                            () -> fetchStatusSync(callback, false),
                            callback::onError);
                    return;
                }
                if (isPermissionDenied(httpCode, headerGrpcStatus) && allowRefresh) {
                    if (tryRetryIfTokenRotatedOrExpired(trimmedVin, accessToken, refreshToken,
                            () -> fetchStatusSync(callback, false), callback::onError)) {
                        return;
                    }
                }
                if (httpCode != 200) {
                    callback.onError(formatClimateError(httpCode, headerGrpcStatus, headerGrpcMessage));
                    return;
                }
                if (headerGrpcStatus != -1 && headerGrpcStatus != GRPC_OK) {
                    callback.onError(formatClimateError(httpCode, headerGrpcStatus, headerGrpcMessage));
                    return;
                }

                ResponseBody body = response.body();
                byte[] firstFrame = body != null ? ClimateProtoCodec.readFirstGrpcFrame(body.byteStream()) : null;
                if (firstFrame != null) {
                    // Server-streaming RPC stays open after delivering current status; cancel cleanly.
                    call.cancel();
                    ClimateControlStatus status = ClimateProtoCodec.decodeStatusResponse(firstFrame, System.currentTimeMillis());
                    if (status.hasTemperature) {
                        storage.setClimateTargetTemp(status.targetTemperatureCelsius);
                    }
                    callback.onSuccess(status, true);
                    return;
                }

                // EOF without a message frame: inspect HTTP/2 trailers for gRPC status.
                Headers trailers = safeTrailers(response);
                int trailerStatus = trailers != null ? parseGrpcStatus(trailers.get("grpc-status")) : -1;
                String trailerMessage = trailers != null ? decodeGrpcMessage(trailers.get("grpc-message")) : "";
                int effectiveGrpc = trailerStatus != -1 ? trailerStatus : headerGrpcStatus;
                String effectiveMsg = !trailerMessage.isEmpty() ? trailerMessage : headerGrpcMessage;

                if (isAuthExpired(httpCode, effectiveGrpc) && allowRefresh
                        && refreshToken != null && !refreshToken.isEmpty()) {
                    refreshAndRetry(trimmedVin, accessToken, refreshToken,
                            () -> fetchStatusSync(callback, false),
                            callback::onError);
                    return;
                }
                if (isPermissionDenied(httpCode, effectiveGrpc) && allowRefresh) {
                    if (tryRetryIfTokenRotatedOrExpired(trimmedVin, accessToken, refreshToken,
                            () -> fetchStatusSync(callback, false), callback::onError)) {
                        return;
                    }
                }
                if (effectiveGrpc != -1 && effectiveGrpc != GRPC_OK) {
                    callback.onError(formatClimateError(httpCode, effectiveGrpc, effectiveMsg));
                } else {
                    callback.onError("Togg iklimlendirme servisi boş durum yanıtı döndürdü.");
                }
            } catch (IOException ioError) {
                callback.onError("İklimlendirme durumu okunamadı: bağlantı kurulamadı veya zaman aşımına uğradı.");
            }
        }

        void executeCommandSync(boolean activate, double targetTempC, CommandCallback callback, boolean allowRefresh) {
            storage.setClimateTargetTemp(targetTempC);
            if (storage.isDemoMode()) {
                ClimateControlStatus demoStatus = new ClimateControlStatus(activate, targetTempC, true, System.currentTimeMillis());
                String demoMsg = activate
                        ? String.format(Locale.US, "Demo Modu: İklimlendirme %.1f°C hedefiyle simüle edildi (gerçek araca gönderilmedi).", targetTempC)
                        : "Demo Modu: İklimlendirme kapatma simüle edildi (gerçek araca gönderilmedi).";
                callback.onSuccess(demoStatus, demoMsg, false);
                return;
            }
            if (!storage.hasValidToken()) {
                callback.onError("Uzaktan iklimlendirme için Togg ID ile giriş yapın.");
                return;
            }
            String vin = storage.getVin();
            if (vin == null || vin.trim().isEmpty() || storage.isDemoVin()) {
                callback.onError("Gerçek araç şasi numarası (VIN) olmadan iklimlendirme komutu gönderilemez.");
                return;
            }

            final String trimmedVin = vin.trim();
            final String accessToken = storage.getAccessToken();
            final String refreshToken = storage.getRefreshToken();

            if (allowRefresh && refreshToken != null && !refreshToken.isEmpty()
                    && isJwtExpiredOrNearExpiry(accessToken, System.currentTimeMillis() / 1000L)) {
                refreshAndRetry(trimmedVin, accessToken, refreshToken,
                        () -> executeCommandSync(activate, targetTempC, callback, false),
                        callback::onError);
                return;
            }

            byte[] framedRequest = ClimateProtoCodec.frameGrpcMessage(
                    ClimateProtoCodec.encodeCommandRequest(trimmedVin, activate, targetTempC));
            Request request = buildGrpcRequest(SEND_COMMAND_PATH, accessToken, framedRequest);
            Call call = httpClient.newCall(request);
            try (Response response = call.execute()) {
                int httpCode = response.code();
                int headerGrpcStatus = parseGrpcStatus(response.header("grpc-status"));
                String headerGrpcMessage = decodeGrpcMessage(response.header("grpc-message"));

                if (isAuthExpired(httpCode, headerGrpcStatus) && allowRefresh
                        && refreshToken != null && !refreshToken.isEmpty()) {
                    refreshAndRetry(trimmedVin, accessToken, refreshToken,
                            () -> executeCommandSync(activate, targetTempC, callback, false),
                            callback::onError);
                    return;
                }
                if (isPermissionDenied(httpCode, headerGrpcStatus) && allowRefresh) {
                    if (tryRetryIfTokenRotatedOrExpired(trimmedVin, accessToken, refreshToken,
                            () -> executeCommandSync(activate, targetTempC, callback, false), callback::onError)) {
                        return;
                    }
                }
                if (httpCode != 200) {
                    callback.onError(formatClimateError(httpCode, headerGrpcStatus, headerGrpcMessage));
                    return;
                }
                if (headerGrpcStatus != -1 && headerGrpcStatus != GRPC_OK) {
                    callback.onError(formatClimateError(httpCode, headerGrpcStatus, headerGrpcMessage));
                    return;
                }

                ResponseBody body = response.body();
                byte[] frame = null;
                if (body != null) {
                    InputStream stream = body.byteStream();
                    frame = ClimateProtoCodec.readFirstGrpcFrame(stream);
                    drainQuietly(stream);
                }
                Headers trailers = safeTrailers(response);
                int trailerStatus = trailers != null ? parseGrpcStatus(trailers.get("grpc-status")) : -1;
                String trailerMessage = trailers != null ? decodeGrpcMessage(trailers.get("grpc-message")) : "";
                int effectiveGrpc = trailerStatus != -1 ? trailerStatus : headerGrpcStatus;
                String effectiveMsg = !trailerMessage.isEmpty() ? trailerMessage : headerGrpcMessage;

                if (isAuthExpired(httpCode, effectiveGrpc) && allowRefresh
                        && refreshToken != null && !refreshToken.isEmpty()) {
                    refreshAndRetry(trimmedVin, accessToken, refreshToken,
                            () -> executeCommandSync(activate, targetTempC, callback, false),
                            callback::onError);
                    return;
                }
                if (isPermissionDenied(httpCode, effectiveGrpc) && allowRefresh) {
                    if (tryRetryIfTokenRotatedOrExpired(trimmedVin, accessToken, refreshToken,
                            () -> executeCommandSync(activate, targetTempC, callback, false), callback::onError)) {
                        return;
                    }
                }
                if (effectiveGrpc != -1 && effectiveGrpc != GRPC_OK) {
                    callback.onError(formatClimateError(httpCode, effectiveGrpc, effectiveMsg));
                    return;
                }

                ClimateControlStatus.CommandAck ack = ClimateProtoCodec.decodeCommandResponse(frame);
                if (ack.isExplicitFailure()) {
                    String detail = !ack.commandStatus.isEmpty() ? ack.commandStatus : ack.commandResponseCode;
                    callback.onError("Togg iklimlendirme servisi komutu reddetti (" + detail + ").");
                    return;
                }

                // Perform readback via GetClimateControlStatus to check if vehicle already reflects state.
                ClimateControlStatus optimistic = new ClimateControlStatus(activate, targetTempC, true, System.currentTimeMillis());
                fetchStatusSync(new StatusCallback() {
                    @Override
                    public void onSuccess(ClimateControlStatus verified, boolean isLive) {
                        ClimateControlStatus merged = verified.hasTemperature
                                ? verified
                                : new ClimateControlStatus(verified.active, targetTempC, true, verified.timestampMillis);
                        if (verified.active == activate) {
                            String msg = activate
                                    ? String.format(Locale.US, "İklimlendirme %.1f°C hedefiyle etkinleştirildi (%d dk boyunca açık kalır).",
                                            merged.targetOrDefault(targetTempC), ClimateControlStatus.RUNTIME_MINUTES)
                                    : "İklimlendirme kapatıldı.";
                            callback.onSuccess(merged, msg, true);
                        } else {
                            String reqSuffix = ack.commandRequestId.isEmpty() ? "" : " [İstek: " + shortenId(ack.commandRequestId) + "]";
                            String msg = (activate
                                    ? String.format(Locale.US, "İklimlendirme başlatma komutu (%.1f°C) Togg sunucusu tarafından kabul edildi. Aracın uyanıp etkinleşmesi 1-2 dakika sürebilir.", targetTempC)
                                    : "İklimlendirme kapatma komutu Togg sunucusu tarafından kabul edildi. Araca iletilmesi 1-2 dakika sürebilir.")
                                    + reqSuffix;
                            callback.onAccepted(optimistic, msg);
                        }
                    }

                    @Override
                    public void onError(String readbackError) {
                        String msg = activate
                                ? String.format(Locale.US, "İklimlendirme başlatma komutu (%.1f°C) sunucuya iletildi; anlık durum geri okunamadı. Aracın uyanması 1-2 dakika sürebilir.", targetTempC)
                                : "İklimlendirme kapatma komutu sunucuya iletildi; anlık durum geri okunamadı.";
                        callback.onAccepted(optimistic, msg);
                    }
                }, false);
            } catch (IOException ioError) {
                callback.onError("İklimlendirme komutu yanıtı alınamadı. İnternet bağlantısını ve araç durumunu kontrol edin.");
            }
        }

        private Request buildGrpcRequest(String rpcPath, String accessToken, byte[] framedPayload) {
            return new Request.Builder()
                    .url(baseUrl + rpcPath)
                    .post(RequestBody.create(framedPayload, GRPC_MEDIA_TYPE))
                    .header("content-type", "application/grpc")
                    .header("te", "trailers")
                    .header("grpc-accept-encoding", "identity")
                    .header("user-agent", "dart-grpc/2.0.0")
                    .header("authorization", "Bearer " + accessToken)
                    .build();
        }

        private boolean tryRetryIfTokenRotatedOrExpired(String expectedVin, String sentAccessToken,
                                                         String refreshToken, Runnable retryAction,
                                                         java.util.function.Consumer<String> onError) {
            String currentAccess = storage.getAccessToken();
            if (currentAccess != null && !currentAccess.isEmpty() && !currentAccess.equals(sentAccessToken)) {
                retryAction.run();
                return true;
            }
            if (refreshToken != null && !refreshToken.isEmpty()
                    && isJwtExpiredOrNearExpiry(sentAccessToken, System.currentTimeMillis() / 1000L)) {
                refreshAndRetry(expectedVin, sentAccessToken, refreshToken, retryAction, onError);
                return true;
            }
            return false;
        }

        private void refreshAndRetry(String expectedVin, String previousAccessToken, String refreshToken,
                                     Runnable retryAction, java.util.function.Consumer<String> onError) {
            ToggAuthManager.refreshAccessToken(refreshToken, new ToggAuthManager.TokenCallback() {
                @Override
                public void onSuccess(String newAccessToken, String newRefreshToken) {
                    if (storage.isDemoMode() || !expectedVin.equals(storage.getVin() != null ? storage.getVin().trim() : "")
                            || !previousAccessToken.equals(storage.getAccessToken())) {
                        onError.accept("Hesap veya araç bilgisi değişti. İşlemi yeniden deneyin.");
                        return;
                    }
                    storage.setTokens(newAccessToken, newRefreshToken);
                    retryAction.run();
                }

                @Override
                public void onError(String message) {
                    onError.accept("Togg ID oturum süresi doldu ve yenilenemedi. Lütfen yeniden giriş yapın.");
                }
            });
        }

        private static boolean isAuthExpired(int httpCode, int grpcStatus) {
            return httpCode == 401 || grpcStatus == GRPC_UNAUTHENTICATED;
        }

        private static boolean isPermissionDenied(int httpCode, int grpcStatus) {
            return httpCode == 403 || grpcStatus == GRPC_PERMISSION_DENIED;
        }

        static boolean isJwtExpiredOrNearExpiry(String token, long nowEpochSeconds) {
            if (token == null) return false;
            String[] parts = token.split("\\.");
            if (parts.length != 3) return false;
            try {
                byte[] decoded = java.util.Base64.getUrlDecoder().decode(parts[1]);
                org.json.JSONObject claims = new org.json.JSONObject(new String(decoded, StandardCharsets.UTF_8));
                if (!claims.has("exp") || claims.isNull("exp")) return false;
                long exp = claims.getLong("exp");
                return exp > 0 && exp <= nowEpochSeconds + 15L;
            } catch (Exception ignored) {
                return false;
            }
        }

    private static int parseGrpcStatus(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String decodeGrpcMessage(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        try {
            return URLDecoder.decode(raw.trim(), StandardCharsets.UTF_8.name());
        } catch (Exception ignored) {
            return raw.trim();
        }
    }

    private static Headers safeTrailers(Response response) {
        try {
            return response.trailers();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void drainQuietly(InputStream stream) {
        try {
            byte[] buf = new byte[256];
            int total = 0;
            int read;
            while ((read = stream.read(buf)) != -1) {
                total += read;
                if (total > 8192) break;
            }
        } catch (Exception ignored) {
        }
    }

    private static String shortenId(String id) {
        String trimmed = id.trim();
        return trimmed.length() <= 12 ? trimmed : trimmed.substring(0, 12);
    }

    static String formatClimateError(int httpCode, int grpcStatus, String serverMessage) {
        String cleanDetail = sanitizeServerMessage(serverMessage);
        if (httpCode == 401 || grpcStatus == GRPC_UNAUTHENTICATED) {
            return "İklimlendirme yetki hatası: Togg ID oturum süresi doldu. Lütfen yeniden giriş yapın.";
        }
        if (httpCode == 403 || grpcStatus == GRPC_PERMISSION_DENIED) {
            return "İklimlendirme erişim izni reddedildi. Bu hesap için uzaktan kontrol yetkisini ve VIN numarasını kontrol edin."
                    + (cleanDetail.isEmpty() ? "" : " (" + cleanDetail + ")");
        }
        if (httpCode == 404 || grpcStatus == GRPC_NOT_FOUND) {
            return "Araç veya uzaktan iklimlendirme servisi bulunamadı. VIN numarasını kontrol edin.";
        }
        if (httpCode == 429 || grpcStatus == GRPC_RESOURCE_EXHAUSTED) {
            return "Çok sık iklimlendirme isteği gönderildi. Lütfen kısa bir süre bekleyip tekrar deneyin.";
        }
        if (httpCode >= 500 || grpcStatus == GRPC_UNAVAILABLE) {
            return "Togg uzaktan kontrol servisi şu anda yanıt veremiyor. Daha sonra tekrar deneyin.";
        }
        String codeTag = grpcStatus > 0 ? "gRPC " + grpcStatus : "HTTP " + httpCode;
        return "İklimlendirme işlemi başarısız (" + codeTag + ")"
                + (cleanDetail.isEmpty() ? "." : ": " + cleanDetail);
    }

    private static String sanitizeServerMessage(String msg) {
        if (msg == null) return "";
        String cleaned = msg.replaceAll("[\\r\\n\\t]+", " ").trim();
        if (cleaned.toLowerCase(Locale.ROOT).contains("bearer ")) return "";
        return cleaned.length() > 120 ? cleaned.substring(0, 120) + "..." : cleaned;
    }
}
