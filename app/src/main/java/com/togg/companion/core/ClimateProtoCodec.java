package com.togg.companion.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Pure-Java gRPC length-prefixed frame and Protobuf wire codec for
 * {@code tr.com.togg.tva.remotecontrol.gRpcRemoteControlService}.
 *
 * <p>Verified wire layout from Trumore 2.1.25 AOT ({@code libapp.so}):
 * <ul>
 *   <li>{@code GetClimateControlRequest}: {@code string vin = 1;}</li>
 *   <li>{@code ClimateControlStatusResponse}: {@code HvacInfo hvac_info = 1;}</li>
 *   <li>{@code ClimateControlCommandRequest}: {@code string vin = 1; HvacInfo hvac_info = 2;}</li>
 *   <li>{@code HvacInfo}: {@code bool activate = 1; google.protobuf.FloatValue main_temperature = 2;}</li>
 *   <li>{@code CommandResponse}: {@code string command_request_id = 1; string command_status = 2;
 *       string command_response_code = 3; string command_response_payload = 4;}</li>
 * </ul>
 */
public final class ClimateProtoCodec {
    public static final int MAX_GRPC_FRAME_BYTES = 65536;

    private static final int WIRE_VARINT = 0;
    private static final int WIRE_FIXED64 = 1;
    private static final int WIRE_BYTES = 2;
    private static final int WIRE_FIXED32 = 5;

    private ClimateProtoCodec() {}

    /** Wraps a protobuf message in a 5-byte uncompressed gRPC frame {@code [0x00, uint32_be(len), data]}. */
    public static byte[] frameGrpcMessage(byte[] protoBytes) {
        byte[] payload = protoBytes != null ? protoBytes : new byte[0];
        int len = payload.length;
        byte[] framed = new byte[5 + len];
        framed[0] = 0x00; // uncompressed
        framed[1] = (byte) ((len >>> 24) & 0xFF);
        framed[2] = (byte) ((len >>> 16) & 0xFF);
        framed[3] = (byte) ((len >>> 8) & 0xFF);
        framed[4] = (byte) (len & 0xFF);
        System.arraycopy(payload, 0, framed, 5, len);
        return framed;
    }

    /**
     * Reads the first length-prefixed gRPC message frame from {@code stream}.
     * Returns {@code null} on immediate EOF (for example, a Trailers-Only gRPC error response).
     */
    public static byte[] readFirstGrpcFrame(InputStream stream) throws IOException {
        if (stream == null) return null;
        int compressedFlag = stream.read();
        if (compressedFlag == -1) {
            return null;
        }
        if (compressedFlag != 0) {
            throw new IOException("Compressed gRPC frame unsupported (flag=" + compressedFlag + ")");
        }
        byte[] lenBytes = readExact(stream, 4);
        int len = ((lenBytes[0] & 0xFF) << 24)
                | ((lenBytes[1] & 0xFF) << 16)
                | ((lenBytes[2] & 0xFF) << 8)
                | (lenBytes[3] & 0xFF);
        if (len < 0 || len > MAX_GRPC_FRAME_BYTES) {
            throw new IOException("Invalid gRPC frame length: " + len);
        }
        return readExact(stream, len);
    }

    /** Encodes {@code GetClimateControlRequest { string vin = 1; }}. */
    public static byte[] encodeGetStatusRequest(String vin) {
        if (vin == null || vin.trim().isEmpty()) {
            throw new IllegalArgumentException("VIN required");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(24);
        writeStringField(out, 1, vin.trim());
        return out.toByteArray();
    }

    /**
     * Encodes {@code ClimateControlCommandRequest { string vin = 1; HvacInfo hvac_info = 2; }}
     * with {@code HvacInfo.activate} (explicit bool field 1) and {@code google.protobuf.FloatValue}
     * {@code main_temperature} (field 2, inner fixed32 float tag {@code 0x0d}).
     */
    public static byte[] encodeCommandRequest(String vin, boolean activate, double targetTemperatureCelsius) {
        if (vin == null || vin.trim().isEmpty()) {
            throw new IllegalArgumentException("VIN required");
        }
        float clampedTemp = (float) ClimateControlStatus.clampTemperature(targetTemperatureCelsius);
        ByteArrayOutputStream floatWrapper = new ByteArrayOutputStream(5);
        writeFixed32Field(floatWrapper, 1, Float.floatToRawIntBits(clampedTemp));

        ByteArrayOutputStream hvacInfo = new ByteArrayOutputStream(12);
        // Dart GeneratedMessage ($pb.PbFieldType.OB) tracks explicit bool presence,
        // so serialize field 1 even when activate == false.
        writeTag(hvacInfo, 1, WIRE_VARINT);
        writeVarint(hvacInfo, activate ? 1L : 0L);
        writeBytesField(hvacInfo, 2, floatWrapper.toByteArray());

        ByteArrayOutputStream request = new ByteArrayOutputStream(36);
        writeStringField(request, 1, vin.trim());
        writeBytesField(request, 2, hvacInfo.toByteArray());
        return request.toByteArray();
    }

    /** Decodes {@code ClimateControlStatusResponse { HvacInfo hvac_info = 1; }}. */
    public static ClimateControlStatus decodeStatusResponse(byte[] proto, long timestampMillis) throws IOException {
        if (proto == null || proto.length == 0) {
            return new ClimateControlStatus(false, Double.NaN, false, timestampMillis);
        }
        ProtoReader reader = new ProtoReader(proto);
        while (!reader.isAtEnd()) {
            int tag = (int) reader.readVarint();
            if (tag == 0) break;
            int fieldNumber = tag >>> 3;
            int wireType = tag & 0x07;
            if (fieldNumber == 1 && wireType == WIRE_BYTES) {
                byte[] hvacBytes = reader.readBytes();
                return decodeHvacInfo(hvacBytes, timestampMillis);
            } else {
                reader.skipField(wireType);
            }
        }
        return new ClimateControlStatus(false, Double.NaN, false, timestampMillis);
    }

    /** Decodes {@code HvacInfo { bool activate = 1; google.protobuf.FloatValue main_temperature = 2; }}. */
    public static ClimateControlStatus decodeHvacInfo(byte[] hvacBytes, long timestampMillis) throws IOException {
        boolean active = false;
        double temp = Double.NaN;
        boolean hasTemp = false;
        if (hvacBytes != null && hvacBytes.length > 0) {
            ProtoReader reader = new ProtoReader(hvacBytes);
            while (!reader.isAtEnd()) {
                int tag = (int) reader.readVarint();
                if (tag == 0) break;
                int fieldNumber = tag >>> 3;
                int wireType = tag & 0x07;
                if (fieldNumber == 1 && wireType == WIRE_VARINT) {
                    active = reader.readVarint() != 0L;
                } else if (fieldNumber == 2 && wireType == WIRE_BYTES) {
                    byte[] wrapper = reader.readBytes();
                    double parsed = decodeFloatOrDoubleWrapper(wrapper);
                    if (Double.isFinite(parsed) && parsed >= 15.0 && parsed <= 32.0) {
                        temp = parsed;
                        hasTemp = true;
                    }
                } else if (fieldNumber == 2 && wireType == WIRE_FIXED32) {
                    float direct = Float.intBitsToFloat(reader.readFixed32());
                    if (Float.isFinite(direct) && direct >= 15.0f && direct <= 32.0f) {
                        temp = direct;
                        hasTemp = true;
                    }
                } else if (fieldNumber == 2 && wireType == WIRE_FIXED64) {
                    double direct = Double.longBitsToDouble(reader.readFixed64());
                    if (Double.isFinite(direct) && direct >= 15.0 && direct <= 32.0) {
                        temp = direct;
                        hasTemp = true;
                    }
                } else {
                    reader.skipField(wireType);
                }
            }
        }
        return new ClimateControlStatus(active, temp, hasTemp, timestampMillis);
    }

    /** Decodes {@code CommandResponse} returned by {@code SendClimateControlCommand}. */
    public static ClimateControlStatus.CommandAck decodeCommandResponse(byte[] proto) throws IOException {
        String requestId = "";
        String status = "";
        String code = "";
        String payload = "";
        if (proto != null && proto.length > 0) {
            ProtoReader reader = new ProtoReader(proto);
            while (!reader.isAtEnd()) {
                int tag = (int) reader.readVarint();
                if (tag == 0) break;
                int fieldNumber = tag >>> 3;
                int wireType = tag & 0x07;
                if (wireType == WIRE_BYTES) {
                    String text = new String(reader.readBytes(), StandardCharsets.UTF_8);
                    switch (fieldNumber) {
                        case 1: requestId = text; break;
                        case 2: status = text; break;
                        case 3: code = text; break;
                        case 4: payload = text; break;
                        default: break;
                    }
                } else {
                    reader.skipField(wireType);
                }
            }
        }
        return new ClimateControlStatus.CommandAck(requestId, status, code, payload);
    }

    private static double decodeFloatOrDoubleWrapper(byte[] wrapper) throws IOException {
        if (wrapper == null || wrapper.length == 0) {
            return 0.0;
        }
        double value = 0.0;
        ProtoReader reader = new ProtoReader(wrapper);
        while (!reader.isAtEnd()) {
            int tag = (int) reader.readVarint();
            if (tag == 0) break;
            int fieldNumber = tag >>> 3;
            int wireType = tag & 0x07;
            if (fieldNumber == 1 && wireType == WIRE_FIXED32) {
                value = Float.intBitsToFloat(reader.readFixed32());
            } else if (fieldNumber == 1 && wireType == WIRE_FIXED64) {
                value = Double.longBitsToDouble(reader.readFixed64());
            } else {
                reader.skipField(wireType);
            }
        }
        return value;
    }

    private static byte[] readExact(InputStream stream, int count) throws IOException {
        byte[] buffer = new byte[count];
        int offset = 0;
        while (offset < count) {
            int read = stream.read(buffer, offset, count - offset);
            if (read == -1) {
                throw new EOFException("Unexpected EOF inside gRPC frame (" + offset + "/" + count + ")");
            }
            offset += read;
        }
        return buffer;
    }

    private static void writeTag(ByteArrayOutputStream out, int fieldNumber, int wireType) {
        writeVarint(out, ((long) fieldNumber << 3) | (wireType & 0x07));
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while ((v & ~0x7FL) != 0L) {
            out.write((int) ((v & 0x7FL) | 0x80L));
            v >>>= 7;
        }
        out.write((int) (v & 0x7FL));
    }

    private static void writeFixed32Field(ByteArrayOutputStream out, int fieldNumber, int bits) {
        writeTag(out, fieldNumber, WIRE_FIXED32);
        out.write(bits & 0xFF);
        out.write((bits >>> 8) & 0xFF);
        out.write((bits >>> 16) & 0xFF);
        out.write((bits >>> 24) & 0xFF);
    }

    private static void writeBytesField(ByteArrayOutputStream out, int fieldNumber, byte[] bytes) {
        writeTag(out, fieldNumber, WIRE_BYTES);
        writeVarint(out, bytes.length);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeStringField(ByteArrayOutputStream out, int fieldNumber, String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        writeBytesField(out, fieldNumber, utf8);
    }

    private static final class ProtoReader {
        private final byte[] data;
        private int pos;

        ProtoReader(byte[] data) {
            this.data = data;
            this.pos = 0;
        }

        boolean isAtEnd() {
            return pos >= data.length;
        }

        long readVarint() throws IOException {
            long result = 0L;
            int shift = 0;
            while (shift < 64) {
                if (pos >= data.length) {
                    throw new EOFException("Truncated protobuf varint");
                }
                byte b = data[pos++];
                result |= (long) (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
                shift += 7;
            }
            throw new IOException("Malformed protobuf varint");
        }

        int readFixed32() throws IOException {
            if (pos + 4 > data.length) {
                throw new EOFException("Truncated protobuf fixed32");
            }
            int v = (data[pos] & 0xFF)
                    | ((data[pos + 1] & 0xFF) << 8)
                    | ((data[pos + 2] & 0xFF) << 16)
                    | ((data[pos + 3] & 0xFF) << 24);
            pos += 4;
            return v;
        }

        long readFixed64() throws IOException {
            if (pos + 8 > data.length) {
                throw new EOFException("Truncated protobuf fixed64");
            }
            long lo = readFixed32() & 0xFFFFFFFFL;
            long hi = readFixed32() & 0xFFFFFFFFL;
            return lo | (hi << 32);
        }

        byte[] readBytes() throws IOException {
            long lenLong = readVarint();
            if (lenLong < 0 || lenLong > data.length - pos) {
                throw new EOFException("Invalid protobuf length-delimited field: " + lenLong);
            }
            int len = (int) lenLong;
            byte[] slice = new byte[len];
            System.arraycopy(data, pos, slice, 0, len);
            pos += len;
            return slice;
        }

        void skipField(int wireType) throws IOException {
            switch (wireType) {
                case WIRE_VARINT:
                    readVarint();
                    break;
                case WIRE_FIXED64:
                    readFixed64();
                    break;
                case WIRE_BYTES:
                    long len = readVarint();
                    if (len < 0 || len > data.length - pos) {
                        throw new EOFException("Truncated skipped bytes field");
                    }
                    pos += (int) len;
                    break;
                case WIRE_FIXED32:
                    readFixed32();
                    break;
                default:
                    throw new IOException("Unsupported protobuf wire type: " + wireType);
            }
        }
    }
}
