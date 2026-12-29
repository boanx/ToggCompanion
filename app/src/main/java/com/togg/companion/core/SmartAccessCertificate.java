package com.togg.companion.core;

import org.json.JSONObject;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;
import java.util.UUID;

/** Version 1 user certificate layout recovered from Trumore 2.1.25 AOT. */
public final class SmartAccessCertificate {
    public static final int VERSION_1_LENGTH = 247;
    public static final long MAX_START_TIMEZONE_SKEW_MS = 14L * 60 * 60 * 1000;
    private static final long MIN_PLAUSIBLE_EPOCH_MS = 1577836800000L; // 2020-01-01T00:00:00Z
    private static final long MAX_PLAUSIBLE_EPOCH_MS = 4102444800000L; // 2100-01-01T00:00:00Z

    public final String vin;
    public final String truId;
    public final long validFromMillis;
    public final long validUntilMillis;
    public final long timestampMillis;
    public final int version;
    public final int userMode;
    public final boolean isOwner;
    public final boolean canDrive;
    public final boolean canDoorOpen;
    public final boolean canTrunkOpen;
    private final byte[] rawCertificate;
    private final byte[] phonePublicKey;

    private SmartAccessCertificate(byte[] bytes, long timestamp) {
        if (bytes == null || bytes.length != VERSION_1_LENGTH || bytes[0] != 1) {
            throw new IllegalArgumentException("Smart Access sertifikası desteklenen sürüm 1 biçiminde değil.");
        }
        rawCertificate = bytes.clone();
        version = 1;
        ByteBuffer identity = ByteBuffer.wrap(bytes, 1, 16);
        truId = new UUID(identity.getLong(), identity.getLong()).toString();
        vin = SmartAccessKeyStore.normalizeVin(new String(bytes, 17, 17, StandardCharsets.US_ASCII));
        long[] validity = decodeValidityWindow(bytes);
        validFromMillis = validity[0];
        validUntilMillis = validity[1];
        isOwner = readBoolean(bytes[46]);
        userMode = bytes[47] & 255;
        canDoorOpen = readBoolean(bytes[48]);
        canTrunkOpen = readBoolean(bytes[49]);
        canDrive = readBoolean(bytes[50]);
        phonePublicKey = SmartAccessKeyStore.normalizePublicKey(Arrays.copyOfRange(bytes, 54, 119));
        timestampMillis = Math.max(0, timestamp);
    }

    public static SmartAccessCertificate parseFromServer(JSONObject response, String expectedVin,
            String expectedTruId, byte[] localPhonePublicKey) {
        if (response == null) throw new IllegalArgumentException("Sertifika yanıtı boş.");
        JSONObject body = response;
        if (response.has("data")) {
            body = response.optJSONObject("data");
            if (body == null) throw new IllegalArgumentException("[CERT_ENVELOPE] Sertifika yanıtındaki data alanı nesne değil veya boş.");
        }
        requireCertificateSuccess(response);
        if (body != response) requireCertificateSuccess(body);
        Object vinValue = body.opt("vin");
        if (!(vinValue instanceof String)) throw new IllegalArgumentException("[CERT_VIN_MISSING] Sertifika yanıtında vin metni yok.");
        String vin = SmartAccessKeyStore.normalizeVin((String) vinValue);
        if (!vin.equals(SmartAccessKeyStore.normalizeVin(expectedVin))) throw new IllegalArgumentException("[CERT_VIN_MISMATCH] Sertifika VIN numarası araçla eşleşmiyor.");
        if (!body.has("certificateBase64")) throw new IllegalArgumentException("[CERT_MISSING] Sertifika yanıtında certificateBase64 alanı yok.");
        if (body.isNull("certificateBase64")) throw new IllegalArgumentException("[CERT_NULL] Sunucu certificateBase64 alanını null döndürdü; kullanılabilir sertifika yok.");
        Object encodedValue = body.opt("certificateBase64");
        if (!(encodedValue instanceof String)) throw new IllegalArgumentException("[CERT_TYPE] certificateBase64 alanı metin değil.");
        String encoded = (String) encodedValue;
        // Permit standard Base64 line wrapping, never ignore arbitrary non-alphabet characters.
        encoded = encoded.replace("\r", "").replace("\n", "").replace("\t", "").replace(" ", "");
        if (encoded.isEmpty()) throw new IllegalArgumentException("[CERT_EMPTY] Sunucu boş certificateBase64 döndürdü; kullanılabilir sertifika yok.");
        if (encoded.length() > 4096) throw new IllegalArgumentException("[CERT_SIZE] Kodlanmış sertifika boyut sınırını aştı.");
        byte[] raw;
        try { raw = Base64.getDecoder().decode(encoded); }
        catch (IllegalArgumentException error) { throw new IllegalArgumentException("[CERT_BASE64] Sertifika metni standart Base64 olarak çözümlenemedi."); }
        SmartAccessCertificate certificate;
        try { certificate = parse(raw, body.optLong("timestamp", 0)); }
        catch (IllegalArgumentException error) { throw new IllegalArgumentException("[CERT_FORMAT] " + error.getMessage()); }
        if (!certificate.isValidFor(expectedTruId, expectedVin, localPhonePublicKey)) {
            throw new IllegalArgumentException("[CERT_BINDING] Sertifika kullanıcı, araç, yerel açık anahtar veya geçerlilik tarihiyle eşleşmiyor.");
        }
        return certificate;
    }

    private static void requireCertificateSuccess(JSONObject body) {
        if (!body.has("resultEnum")) return; // Validated local cache records omit the server result envelope.
        Object result = body.opt("resultEnum");
        if (!(result instanceof String))
            throw new IllegalArgumentException("[CERT_RESULT_TYPE] Sertifika sonucundaki resultEnum alanı geçersiz.");
        if ("Success".equalsIgnoreCase((String) result)) return;
        if ("Failure".equalsIgnoreCase((String) result))
            throw new IllegalArgumentException("[CERT_SERVER_FAILURE] Sunucu sertifika isteğine Failure sonucu döndürdü. HTTP 200 sertifika verildiği anlamına gelmiyor.");
        if ("UpToDate".equalsIgnoreCase((String) result))
            throw new IllegalArgumentException("[CERT_NOT_MODIFIED] Sunucu UpToDate döndürdü; bu yanıt tek başına yeni bir sertifika içermiyor.");
        throw new IllegalArgumentException("[CERT_SERVER_RESULT] Sunucu sertifika isteğini Success olarak sonuçlandırmadı. Smart Access tanı bilgisini kontrol edin.");
    }

    /** Parsing alone does not establish server origin; callers must use the authenticated client. */
    public static SmartAccessCertificate parse(byte[] bytes, long timestamp) {
        return new SmartAccessCertificate(bytes, timestamp);
    }

    public boolean isValidAt(long nowMillis) {
        return nowMillis >= validFromMillis && nowMillis < validUntilMillis;
    }

    /**
     * Allows validFrom to be slightly ahead of UTC when encoded in local time (e.g. UTC+3),
     * while strictly enforcing validUntilMillis without extending expiry.
     */
    public boolean isActiveAt(long nowMillis) {
        return nowMillis < validUntilMillis
                && (nowMillis >= validFromMillis || validFromMillis - nowMillis <= MAX_START_TIMEZONE_SKEW_MS);
    }

    public boolean isValidFor(String expectedTruId, String expectedVin, byte[] localPhonePublicKey) {
        try {
            return truId.equals(SmartAccessKeyStore.normalizeTruId(expectedTruId))
                    && vin.equals(SmartAccessKeyStore.normalizeVin(expectedVin))
                    && MessageDigest.isEqual(phonePublicKey, SmartAccessKeyStore.normalizePublicKey(localPhonePublicKey))
                    && isActiveAt(System.currentTimeMillis());
        } catch (IllegalArgumentException error) { return false; }
    }

    public byte[] getRawCertificate() { return rawCertificate.clone(); }
    public byte[] getPhonePublicKey() { return phonePublicKey.clone(); }
    /** The SAM key is obtained and pinned by the BLE session; it is not this certificate's signature. */
    public byte[] getCarPublicKey() { return new byte[0]; }
    public byte[] getOwnerSignature() { return Arrays.copyOfRange(rawCertificate, 119, 183); }
    public byte[] getIssuerSignature() { return Arrays.copyOfRange(rawCertificate, 183, 247); }

    /** Original Android owner request defaults; authority is granted only by the server/SAM. */
    public static byte[] buildOwnerSigningData(String truId, String vin, byte[] phonePublicKey, long nowMillis) {
        String identity = SmartAccessKeyStore.normalizeTruId(truId);
        String vehicle = SmartAccessKeyStore.normalizeVin(vin);
        byte[] key = SmartAccessKeyStore.normalizePublicKey(phonePublicKey);
        byte[] result = new byte[119]; result[0] = 1;
        UUID uuid = UUID.fromString(identity);
        ByteBuffer.wrap(result, 1, 16).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
        System.arraycopy(vehicle.getBytes(StandardCharsets.US_ASCII), 0, result, 17, 17);
        encodeDate(result, 34, nowMillis);
        encodeDate(result, 40, Math.addExact(nowMillis, 365L * 24 * 60 * 60 * 1000));
        result[46] = 1; result[47] = 1;
        result[48] = 1; result[49] = 1; result[50] = 1;
        System.arraycopy(key, 0, result, 54, 65);
        return result;
    }

    public static byte[] appendOwnerSignature(byte[] signingData, byte[] signature) {
        if (signingData == null || signingData.length != 119 || signingData[0] != 1
                || signature == null || signature.length != 64
                || !SmartAccessKeyStore.verify(signingData, signature, Arrays.copyOfRange(signingData, 54, 119))) {
            throw new IllegalArgumentException("Kısa sertifika imzası yerel açık anahtarla doğrulanamadı.");
        }
        byte[] result = Arrays.copyOf(signingData, 183);
        System.arraycopy(signature, 0, result, 119, 64);
        return result;
    }

    public JSONObject toServerJson() {
        try {
            return new JSONObject().put("vin", vin)
                    .put("certificateBase64", Base64.getEncoder().encodeToString(rawCertificate))
                    .put("timestamp", timestampMillis);
        } catch (Exception error) { throw new IllegalStateException("Sertifika kaydı oluşturulamadı.", error); }
    }

    private static boolean readBoolean(byte value) {
        if (value != 0 && value != 1) throw new IllegalArgumentException("Sertifika yetki alanı geçersiz.");
        return value == 1;
    }

    private interface DateDecoder {
        Long decode(byte[] bytes, int offset);
    }

    // 1. Primary for owner certs (recovered b98e4c -> DateTime.utc): [hour, minute, day, month, year_LE16]
    private static final DateDecoder HM_DM_YLE =
        (b, o) -> decodeCalendar(u16Le(b, o + 4), u8(b, o + 3), u8(b, o + 2), u8(b, o), u8(b, o + 1), 1970, 9999);
    // 2. Primary for shared certs (owner=false): [minute, hour, day, month, year_LE16]
    private static final DateDecoder MH_DM_YLE =
        (b, o) -> decodeCalendar(u16Le(b, o + 4), u8(b, o + 3), u8(b, o + 2), u8(b, o + 1), u8(b, o), 2000, 2200);

    private static final DateDecoder[] DATE_DECODERS = new DateDecoder[] {
        HM_DM_YLE,
        MH_DM_YLE,
        // 3. Month before day: [hour, minute, month, day, year_LE16]
        (b, o) -> decodeCalendar(u16Le(b, o + 4), u8(b, o + 2), u8(b, o + 3), u8(b, o), u8(b, o + 1), 2000, 2200),
        // 4. Minute/hour + month/day: [minute, hour, month, day, year_LE16]
        (b, o) -> decodeCalendar(u16Le(b, o + 4), u8(b, o + 2), u8(b, o + 3), u8(b, o + 1), u8(b, o), 2000, 2200),
        // 5. Big-endian 16-bit year at +4..+5
        (b, o) -> decodeCalendar(u16Be(b, o + 4), u8(b, o + 3), u8(b, o + 2), u8(b, o), u8(b, o + 1), 2000, 2200),
        (b, o) -> decodeCalendar(u16Be(b, o + 4), u8(b, o + 3), u8(b, o + 2), u8(b, o + 1), u8(b, o), 2000, 2200),
        (b, o) -> decodeCalendar(u16Be(b, o + 4), u8(b, o + 2), u8(b, o + 3), u8(b, o), u8(b, o + 1), 2000, 2200),
        (b, o) -> decodeCalendar(u16Be(b, o + 4), u8(b, o + 2), u8(b, o + 3), u8(b, o + 1), u8(b, o), 2000, 2200),
        // 6. Year-first (matching BLE command date order)
        (b, o) -> decodeCalendar(u16Be(b, o), u8(b, o + 2), u8(b, o + 3), u8(b, o + 4), u8(b, o + 5), 2000, 2200),
        (b, o) -> decodeCalendar(u16Le(b, o), u8(b, o + 2), u8(b, o + 3), u8(b, o + 4), u8(b, o + 5), 2000, 2200),
        (b, o) -> decodeCalendar(u16Be(b, o), u8(b, o + 3), u8(b, o + 2), u8(b, o + 4), u8(b, o + 5), 2000, 2200),
        (b, o) -> decodeCalendar(u16Le(b, o), u8(b, o + 3), u8(b, o + 2), u8(b, o + 4), u8(b, o + 5), 2000, 2200),
        // 7. Two-digit year (20..99 -> 2020..2099 when high year byte is 0)
        (b, o) -> u8(b, o + 5) == 0 ? decodeCalendar(twoDigitYear(u8(b, o + 4)), u8(b, o + 3), u8(b, o + 2), u8(b, o), u8(b, o + 1), 2020, 2099) : null,
        (b, o) -> u8(b, o + 5) == 0 ? decodeCalendar(twoDigitYear(u8(b, o + 4)), u8(b, o + 3), u8(b, o + 2), u8(b, o + 1), u8(b, o), 2020, 2099) : null,
        (b, o) -> u8(b, o + 5) == 0 ? decodeCalendar(twoDigitYear(u8(b, o + 4)), u8(b, o + 2), u8(b, o + 3), u8(b, o), u8(b, o + 1), 2020, 2099) : null,
        (b, o) -> u8(b, o + 5) == 0 ? decodeCalendar(twoDigitYear(u8(b, o + 4)), u8(b, o + 2), u8(b, o + 3), u8(b, o + 1), u8(b, o), 2020, 2099) : null,
        (b, o) -> u8(b, o + 1) == 0 ? decodeCalendar(twoDigitYear(u8(b, o)), u8(b, o + 2), u8(b, o + 3), u8(b, o + 4), u8(b, o + 5), 2020, 2099) : null,
        // 8. 48-bit unsigned Unix epoch ms / seconds (LE and BE)
        (b, o) -> decodeEpochMs(u48Le(b, o)),
        (b, o) -> decodeEpochMs(u48Be(b, o)),
        (b, o) -> decodeEpochMs(u48Le(b, o) * 1000L),
        (b, o) -> decodeEpochMs(u48Be(b, o) * 1000L),
    };

    private static long[] decodeValidityWindow(byte[] bytes) {
        // Consistent pair decoding: BOTH validFrom and validUntil must pass the same strict decoder.
        // Shared certificates (owner=false) observed live encode UTC as [minute, hour, day, month, year_LE16].
        boolean sharedCert = bytes.length > 46 && bytes[46] == 0;
        if (sharedCert) {
            Long from = MH_DM_YLE.decode(bytes, 34);
            Long until = MH_DM_YLE.decode(bytes, 40);
            if (from != null && until != null) {
                if (until > from) return new long[] { from, until };
                throw new IllegalArgumentException("Sertifika geçerlilik aralığı hatalı.");
            }
        }
        for (DateDecoder decoder : DATE_DECODERS) {
            Long from = decoder.decode(bytes, 34);
            Long until = decoder.decode(bytes, 40);
            if (from != null && until != null) {
                if (until > from) return new long[] { from, until };
                throw new IllegalArgumentException("Sertifika geçerlilik aralığı hatalı.");
            }
        }
        // All-zero start sentinel is accepted only with a strictly decoded validUntil >= 2020-01-01.
        if (isAllZero(bytes, 34, 6) && !isAllZero(bytes, 40, 6)) {
            for (DateDecoder decoder : DATE_DECODERS) {
                Long until = decoder.decode(bytes, 40);
                if (until != null && until >= MIN_PLAUSIBLE_EPOCH_MS) {
                    return new long[] { 0L, until };
                }
            }
        }
        int failingOffset = DATE_DECODERS[0].decode(bytes, 34) == null ? 34 : 40;
        throw new IllegalArgumentException("[CERT_DATE] Sertifika tarihi geçersiz: alan=" + failingOffset + " " + formatDateDiagnostic(bytes));
    }

    private static Long decodeCalendar(int year, int month, int day, int hour, int minute, int minYear, int maxYear) {
        if (year < minYear || year > maxYear || month < 1 || month > 12 || day < 1 || day > 31) return null;
        if (minute < 0 || minute > 59 || hour < 0 || hour > 24 || (hour == 24 && minute != 0)) return null;
        long extraDayMs = 0L;
        int normalizedHour = hour;
        if (hour == 24) {
            normalizedHour = 0;
            extraDayMs = 24L * 60 * 60 * 1000;
        }
        GregorianCalendar calendar = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        calendar.clear();
        calendar.setLenient(false);
        calendar.set(year, month - 1, day, normalizedHour, minute, 0);
        try {
            return calendar.getTimeInMillis() + extraDayMs;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Long decodeEpochMs(long value) {
        return value >= MIN_PLAUSIBLE_EPOCH_MS && value <= MAX_PLAUSIBLE_EPOCH_MS ? value : null;
    }

    private static int twoDigitYear(int raw) {
        return raw >= 20 && raw <= 99 ? 2000 + raw : -1;
    }

    private static int u8(byte[] b, int o) { return b[o] & 255; }
    private static int u16Le(byte[] b, int o) { return u8(b, o) | (u8(b, o + 1) << 8); }
    private static int u16Be(byte[] b, int o) { return (u8(b, o) << 8) | u8(b, o + 1); }

    private static long u48Le(byte[] b, int o) {
        long val = 0L;
        for (int i = 5; i >= 0; i--) val = (val << 8) | u8(b, o + i);
        return val;
    }

    private static long u48Be(byte[] b, int o) {
        long val = 0L;
        for (int i = 0; i < 6; i++) val = (val << 8) | u8(b, o + i);
        return val;
    }

    private static boolean isAllZero(byte[] b, int offset, int length) {
        for (int i = 0; i < length; i++) if (b[offset + i] != 0) return false;
        return true;
    }

    /** Non-sensitive diagnostic: emits only unsigned integer values from date slots and userMode byte. */
    static String formatDateDiagnostic(byte[] bytes) {
        return "f=[" + u8(bytes, 34) + "," + u8(bytes, 35) + "," + u8(bytes, 36) + ","
                + u8(bytes, 37) + "," + u8(bytes, 38) + "," + u8(bytes, 39) + "] "
                + "u=[" + u8(bytes, 40) + "," + u8(bytes, 41) + "," + u8(bytes, 42) + ","
                + u8(bytes, 43) + "," + u8(bytes, 44) + "," + u8(bytes, 45) + "] "
                + "mode=" + u8(bytes, 47);
    }

    /** Non-sensitive diagnostic summary: emits only version, flags, validity epoch ms, and date/mode integers. */
    public String toDiagnosticSummary() {
        return "v=" + version
                + " owner=" + isOwner
                + " perms=" + (canDoorOpen ? 1 : 0) + "/" + (canTrunkOpen ? 1 : 0) + "/" + (canDrive ? 1 : 0)
                + " fromMs=" + validFromMillis
                + " untilMs=" + validUntilMillis
                + " " + formatDateDiagnostic(rawCertificate);
    }

    private static void encodeDate(byte[] bytes, int offset, long millis) {
        GregorianCalendar calendar = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        calendar.setTimeInMillis(millis);
        int year = calendar.get(Calendar.YEAR);
        if (year < 1970 || year > 9999) throw new IllegalArgumentException("Sertifika tarihi geçersiz.");
        bytes[offset] = (byte) calendar.get(Calendar.HOUR_OF_DAY);
        bytes[offset + 1] = (byte) calendar.get(Calendar.MINUTE);
        bytes[offset + 2] = (byte) calendar.get(Calendar.DAY_OF_MONTH);
        bytes[offset + 3] = (byte) (calendar.get(Calendar.MONTH) + 1);
        bytes[offset + 4] = (byte) year; bytes[offset + 5] = (byte) (year >> 8);
    }
}
