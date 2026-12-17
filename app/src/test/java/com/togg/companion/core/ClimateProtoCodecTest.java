package com.togg.companion.core;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class ClimateProtoCodecTest {

    @Test
    public void encodeGetStatusRequestMatchesProtoWireFormat() {
        String vin = "NL1T10F9991234567";
        byte[] encoded = ClimateProtoCodec.encodeGetStatusRequest(vin);
        assertEquals(2 + vin.length(), encoded.length);
        assertEquals(0x0A, encoded[0] & 0xFF); // field 1, length-delimited
        assertEquals(17, encoded[1] & 0xFF);
        assertEquals(vin, new String(encoded, 2, 17, StandardCharsets.UTF_8));
    }

    @Test
    public void encodeCommandRequestSerializesExplicitActivateAndFloatValueWrapper() throws IOException {
        String vin = "NL1T10F9991234567";
        byte[] startCmd = ClimateProtoCodec.encodeCommandRequest(vin, true, 22.5);
        // Field 1: VIN (19 bytes), Field 2: HvacInfo submessage
        assertEquals(0x0A, startCmd[0] & 0xFF);
        assertEquals(17, startCmd[1] & 0xFF);
        assertEquals(0x12, startCmd[19] & 0xFF); // field 2: hvac_info
        assertEquals(9, startCmd[20] & 0xFF);    // 2 bytes activate + 7 bytes FloatValue field
        assertEquals(0x08, startCmd[21] & 0xFF); // HvacInfo.activate tag
        assertEquals(0x01, startCmd[22] & 0xFF); // activate = true
        assertEquals(0x12, startCmd[23] & 0xFF); // HvacInfo.main_temperature tag (field 2, bytes)
        assertEquals(0x05, startCmd[24] & 0xFF); // FloatValue length = 5
        assertEquals(0x0D, startCmd[25] & 0xFF); // FloatValue.value tag (field 1, fixed32)

        int bits = (startCmd[26] & 0xFF)
                | ((startCmd[27] & 0xFF) << 8)
                | ((startCmd[28] & 0xFF) << 16)
                | ((startCmd[29] & 0xFF) << 24);
        assertEquals(22.5f, Float.intBitsToFloat(bits), 0.0001f);

        // Verify stop command still serializes explicit field 1 = 0 (matching Dart GeneratedMessage OB)
        byte[] stopCmd = ClimateProtoCodec.encodeCommandRequest(vin, false, 21.0);
        assertEquals(0x08, stopCmd[21] & 0xFF);
        assertEquals(0x00, stopCmd[22] & 0xFF);
    }

    @Test
    public void decodeStatusResponseReadsActiveAndFloatValueAndIgnoresZeroSentinel() throws IOException {
        // Wrap HvacInfo inside ClimateControlStatusResponse (field 1 = 0x0A)
        int bits235 = Float.floatToRawIntBits(23.5f);
        byte[] hvacActive = new byte[]{
                0x08, 0x01,
                0x12, 0x05, 0x0D,
                (byte) (bits235 & 0xFF),
                (byte) ((bits235 >>> 8) & 0xFF),
                (byte) ((bits235 >>> 16) & 0xFF),
                (byte) ((bits235 >>> 24) & 0xFF)
        };
        ByteArrayOutputStream resp = new ByteArrayOutputStream();
        resp.write(0x0A);
        resp.write(hvacActive.length);
        resp.write(hvacActive);

        ClimateControlStatus parsed = ClimateProtoCodec.decodeStatusResponse(resp.toByteArray(), 1234L);
        assertTrue(parsed.active);
        assertTrue(parsed.hasTemperature);
        assertEquals(23.5, parsed.targetTemperatureCelsius, 0.001);
        assertEquals(1234L, parsed.timestampMillis);

        // Inactive status with empty FloatValue (0.0f) does not overwrite user target temp with 0.0 C
        byte[] inactiveZero = new byte[]{0x0A, 0x04, 0x08, 0x00, 0x12, 0x00};
        ClimateControlStatus off = ClimateProtoCodec.decodeStatusResponse(inactiveZero, 5678L);
        assertFalse(off.active);
        assertFalse(off.hasTemperature);
        assertEquals(22.0, off.targetOrDefault(22.0), 0.001);
    }

    @Test
    public void grpcFramingReadsFirstFrameFromMultiFrameServerStream() throws IOException {
        byte[] frame1 = ClimateProtoCodec.frameGrpcMessage(new byte[]{0x0A, 0x02, 0x08, 0x01});
        byte[] frame2 = ClimateProtoCodec.frameGrpcMessage(new byte[]{0x0A, 0x02, 0x08, 0x00});
        ByteArrayOutputStream combined = new ByteArrayOutputStream();
        combined.write(frame1);
        combined.write(frame2);

        ByteArrayInputStream stream = new ByteArrayInputStream(combined.toByteArray());
        byte[] first = ClimateProtoCodec.readFirstGrpcFrame(stream);
        assertNotNull(first);
        assertTrue(ClimateProtoCodec.decodeStatusResponse(first, 100L).active);

        byte[] second = ClimateProtoCodec.readFirstGrpcFrame(stream);
        assertNotNull(second);
        assertFalse(ClimateProtoCodec.decodeStatusResponse(second, 200L).active);

        assertNull(ClimateProtoCodec.readFirstGrpcFrame(stream));
    }

    @Test
    public void decodeCommandResponseParsesAllFourFieldsAndDetectsExplicitFailure() throws IOException {
        ByteArrayOutputStream proto = new ByteArrayOutputStream();
        writeString(proto, 1, "req-987654");
        writeString(proto, 2, "ACCEPTED");
        writeString(proto, 3, "202");
        writeString(proto, 4, "{\"queued\":true}");

        ClimateControlStatus.CommandAck ack = ClimateProtoCodec.decodeCommandResponse(proto.toByteArray());
        assertEquals("req-987654", ack.commandRequestId);
        assertEquals("ACCEPTED", ack.commandStatus);
        assertEquals("202", ack.commandResponseCode);
        assertEquals("{\"queued\":true}", ack.commandResponsePayload);
        assertFalse(ack.isExplicitFailure());

        ClimateControlStatus.CommandAck failed = new ClimateControlStatus.CommandAck("req-1", "REJECTED", "403", "");
        assertTrue(failed.isExplicitFailure());
    }

    @Test
    public void temperatureClampingAndHalfDegreeSteppingFollowTrumoreBounds() {
        assertEquals(16.0, ClimateControlStatus.clampTemperature(12.0), 0.001);
        assertEquals(30.0, ClimateControlStatus.clampTemperature(35.0), 0.001);
        assertEquals(21.5, ClimateControlStatus.clampTemperature(21.49), 0.001);
        assertEquals(22.0, ClimateControlStatus.stepTemperature(21.5, 0.5), 0.001);
        assertEquals(16.0, ClimateControlStatus.stepTemperature(16.0, -0.5), 0.001);
    }

    private static void writeString(ByteArrayOutputStream out, int field, String val) throws IOException {
        byte[] utf8 = val.getBytes(StandardCharsets.UTF_8);
        out.write((field << 3) | 2);
        out.write(utf8.length);
        out.write(utf8);
    }
}
