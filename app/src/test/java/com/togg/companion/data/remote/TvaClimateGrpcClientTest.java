package com.togg.companion.data.remote;

import com.togg.companion.core.ClimateControlStatus;
import com.togg.companion.core.ClimateProtoCodec;
import com.togg.companion.core.VehicleTelemetry;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

import static org.junit.Assert.*;

public class TvaClimateGrpcClientTest {
    private static final MediaType GRPC = MediaType.parse("application/grpc");

    private static final class FakeCredentials implements TvaClimateGrpcClient.CredentialSource {
        boolean demoMode = false;
        String vin = "NL1T10F9991234567";
        String accessToken = "live-jwt-token";
        String refreshToken = "";
        double targetTemp = 22.0;

        @Override public boolean isDemoMode() { return demoMode; }
        @Override public boolean hasValidToken() { return !accessToken.isEmpty(); }
        @Override public boolean isDemoVin() { return vin.isEmpty(); }
        @Override public String getVin() { return vin; }
        @Override public String getAccessToken() { return accessToken; }
        @Override public String getRefreshToken() { return refreshToken; }
        @Override public void setTokens(String access, String refresh) { accessToken = access; refreshToken = refresh; }
        @Override public double getClimateTargetTemp() { return targetTemp; }
        @Override public void setClimateTargetTemp(double celsius) { targetTemp = celsius; }
        @Override public VehicleTelemetry getActiveTelemetry() { return null; }
    }

    @Test
    public void fetchStatusReadsFirstGrpcFrameFromTvaHostAndUpdatesTargetTemp() throws Exception {
        FakeCredentials creds = new FakeCredentials();
        List<String> requestedUrls = new ArrayList<>();
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    Request req = chain.request();
                    requestedUrls.add(req.url().toString());
                    assertEquals("Bearer live-jwt-token", req.header("authorization"));
                    assertEquals("trailers", req.header("te"));
                    Buffer reqBuf = new Buffer();
                    assertNotNull(req.body());
                    req.body().writeTo(reqBuf);
                    byte[] payload = ClimateProtoCodec.readFirstGrpcFrame(reqBuf.inputStream());
                    assertArrayEquals(ClimateProtoCodec.encodeGetStatusRequest(creds.vin), payload);

                    byte[] statusFrame = ClimateProtoCodec.frameGrpcMessage(encodeStatusProto(true, 24.5f));
                    return new Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_2)
                            .code(200)
                            .message("OK")
                            .header("content-type", "application/grpc")
                            .body(ResponseBody.create(statusFrame, GRPC))
                            .build();
                })
                .build();

        TvaClimateGrpcClient grpc = new TvaClimateGrpcClient(creds, client, TvaClimateGrpcClient.DEFAULT_BASE_URL);
        AtomicReference<ClimateControlStatus> got = new AtomicReference<>();
        AtomicReference<String> err = new AtomicReference<>();
        grpc.fetchStatusSync(new TvaClimateGrpcClient.StatusCallback() {
            @Override public void onSuccess(ClimateControlStatus status, boolean isLive) {
                assertTrue(isLive);
                got.set(status);
            }
            @Override public void onError(String message) { err.set(message); }
        }, false);

        assertNull(err.get());
        assertNotNull(got.get());
        assertTrue(got.get().active);
        assertEquals(24.5, got.get().targetTemperatureCelsius, 0.001);
        assertEquals(24.5, creds.targetTemp, 0.001);
        assertEquals("https://tva-api.togg.cloud:9443/tr.com.togg.tva.remotecontrol.gRpcRemoteControlService/GetClimateControlStatus",
                requestedUrls.get(0));
    }

    @Test
    public void sendCommandDistinguishesConfirmedActivationFromQueuedPendingWakeup() throws Exception {
        FakeCredentials creds = new FakeCredentials();
        final boolean[] vehicleAwake = {false};
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    Request req = chain.request();
                    byte[] bodyBytes;
                    if (req.url().encodedPath().endsWith("/SendClimateControlCommand")) {
                        ByteArrayOutputStream cmdResp = new ByteArrayOutputStream();
                        byte[] id = "cmd-abc-123".getBytes(StandardCharsets.UTF_8);
                        cmdResp.write(0x0A); cmdResp.write(id.length); cmdResp.write(id);
                        bodyBytes = ClimateProtoCodec.frameGrpcMessage(cmdResp.toByteArray());
                    } else {
                        bodyBytes = ClimateProtoCodec.frameGrpcMessage(encodeStatusProto(vehicleAwake[0], 23.0f));
                    }
                    return new Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_2)
                            .code(200)
                            .message("OK")
                            .header("grpc-status", "0")
                            .body(ResponseBody.create(bodyBytes, GRPC))
                            .build();
                })
                .build();

        TvaClimateGrpcClient grpc = new TvaClimateGrpcClient(creds, client, TvaClimateGrpcClient.DEFAULT_BASE_URL);

        // 1. Vehicle still asleep (status readback still false): reports honest onAccepted, not confirmed
        final String[] state = {""};
        grpc.executeCommandSync(true, 23.0, new TvaClimateGrpcClient.CommandCallback() {
            @Override public void onSuccess(ClimateControlStatus status, String message, boolean isLive) { state[0] = "confirmed"; }
            @Override public void onAccepted(ClimateControlStatus optimisticStatus, String message) { state[0] = "accepted:" + message; }
            @Override public void onError(String message) { state[0] = "error:" + message; }
        }, false);
        assertTrue(state[0], state[0].startsWith("accepted:"));
        assertTrue(state[0].contains("cmd-abc-123"));

        // 2. Vehicle awake (status readback confirms active == true): reports onSuccess
        vehicleAwake[0] = true;
        grpc.executeCommandSync(true, 23.0, new TvaClimateGrpcClient.CommandCallback() {
            @Override public void onSuccess(ClimateControlStatus status, String message, boolean isLive) { state[0] = "confirmed"; }
            @Override public void onAccepted(ClimateControlStatus optimisticStatus, String message) { state[0] = "accepted"; }
            @Override public void onError(String message) { state[0] = "error"; }
        }, false);
        assertEquals("confirmed", state[0]);
    }

    @Test
    public void grpcPermissionDeniedNeverReportsClimateSuccess() {
        FakeCredentials creds = new FakeCredentials();
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> new Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_2)
                        .code(200)
                        .message("OK")
                        .header("grpc-status", "7")
                        .header("grpc-message", "Vehicle%20access%20denied")
                        .body(ResponseBody.create(new byte[0], GRPC))
                        .build())
                .build();

        TvaClimateGrpcClient grpc = new TvaClimateGrpcClient(creds, client, TvaClimateGrpcClient.DEFAULT_BASE_URL);
        AtomicReference<String> error = new AtomicReference<>();
        grpc.executeCommandSync(true, 22.0, new TvaClimateGrpcClient.CommandCallback() {
            @Override public void onSuccess(ClimateControlStatus status, String message, boolean isLive) { fail("Must not succeed"); }
            @Override public void onError(String message) { error.set(message); }
        }, false);
        assertNotNull(error.get());
        assertTrue(error.get().contains("reddedildi"));
    }

    @Test
    public void detectsExpiredJwtSafelyAndRetriesOnceWhenTokenRotatedConcurrently() {
        long nowSec = 1_800_000_000L;
        assertFalse(TvaClimateGrpcClient.isJwtExpiredOrNearExpiry("live-jwt-token", nowSec));
        assertFalse(TvaClimateGrpcClient.isJwtExpiredOrNearExpiry(fakeJwt(nowSec + 120), nowSec));
        assertTrue(TvaClimateGrpcClient.isJwtExpiredOrNearExpiry(fakeJwt(nowSec + 10), nowSec));
        assertTrue(TvaClimateGrpcClient.isJwtExpiredOrNearExpiry(fakeJwt(nowSec - 60), nowSec));

        FakeCredentials creds = new FakeCredentials();
        creds.accessToken = "stale-token";
        List<String> authHeaders = new ArrayList<>();
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    Request req = chain.request();
                    String auth = req.header("authorization");
                    authHeaders.add(auth);
                    if ("Bearer stale-token".equals(auth)) {
                        // Simulate concurrent refresh by TvaApiClient while this call was in flight
                        creds.accessToken = "rotated-fresh-token";
                        return new Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_2)
                                .code(200)
                                .message("OK")
                                .header("grpc-status", "7")
                                .header("grpc-message", "You%20are%20not%20authorized%20to%20perform%20this%20action")
                                .body(ResponseBody.create(new byte[0], GRPC))
                                .build();
                    }
                    byte[] statusFrame = ClimateProtoCodec.frameGrpcMessage(encodeStatusProto(true, 23.0f));
                    return new Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_2)
                            .code(200)
                            .message("OK")
                            .header("content-type", "application/grpc")
                            .body(ResponseBody.create(statusFrame, GRPC))
                            .build();
                })
                .build();

        TvaClimateGrpcClient grpc = new TvaClimateGrpcClient(creds, client, TvaClimateGrpcClient.DEFAULT_BASE_URL);
        AtomicReference<ClimateControlStatus> got = new AtomicReference<>();
        AtomicReference<String> err = new AtomicReference<>();
        grpc.fetchStatusSync(new TvaClimateGrpcClient.StatusCallback() {
            @Override public void onSuccess(ClimateControlStatus status, boolean isLive) { got.set(status); }
            @Override public void onError(String message) { err.set(message); }
        }, true);

        assertNull(err.get());
        assertNotNull(got.get());
        assertTrue(got.get().active);
        assertEquals(2, authHeaders.size());
        assertEquals("Bearer stale-token", authHeaders.get(0));
        assertEquals("Bearer rotated-fresh-token", authHeaders.get(1));
    }

    private static String fakeJwt(long expEpochSeconds) {
        String header = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        String payload = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"exp\":" + expEpochSeconds + "}").getBytes(StandardCharsets.UTF_8));
        return header + "." + payload + ".sig";
    }

    private static byte[] encodeStatusProto(boolean active, float tempC) {
        int bits = Float.floatToRawIntBits(tempC);
        byte[] hvac = new byte[]{
                0x08, (byte) (active ? 1 : 0),
                0x12, 0x05, 0x0D,
                (byte) (bits & 0xFF),
                (byte) ((bits >>> 8) & 0xFF),
                (byte) ((bits >>> 16) & 0xFF),
                (byte) ((bits >>> 24) & 0xFF)
        };
        byte[] outer = new byte[2 + hvac.length];
        outer[0] = 0x0A;
        outer[1] = (byte) hvac.length;
        System.arraycopy(hvac, 0, outer, 2, hvac.length);
        return outer;
    }
}
