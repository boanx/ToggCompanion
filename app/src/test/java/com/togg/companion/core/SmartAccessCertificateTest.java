package com.togg.companion.core;

import org.json.JSONObject;
import org.junit.Test;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.TimeZone;
import java.util.UUID;
import static org.junit.Assert.*;

public class SmartAccessCertificateTest {
    private static final String USER = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String VIN = "NL1CFB0P800100522";

    @Test public void originalVersion1OffsetsReadIdentityDatesAndPermissions() {
        SmartAccessCertificate certificate = SmartAccessCertificate.parse(fixture(), 1234);
        assertEquals(USER, certificate.truId); assertEquals(VIN, certificate.vin);
        assertEquals(1, certificate.version); assertTrue(certificate.isOwner);
        assertTrue(certificate.canDrive); assertTrue(certificate.canDoorOpen); assertFalse(certificate.canTrunkOpen);
        Calendar start = new GregorianCalendar(TimeZone.getTimeZone("UTC")); start.clear(); start.set(2020, 0, 2, 3, 4, 0);
        assertEquals(start.getTimeInMillis(), certificate.validFromMillis);
        assertEquals(1234, certificate.timestampMillis);
        assertTrue(certificate.isValidAt(certificate.validFromMillis));
        assertFalse(certificate.isValidAt(certificate.validUntilMillis));
        assertEquals(0, certificate.getCarPublicKey().length);
        byte[] copy = certificate.getRawCertificate(); copy[17] = 'X';
        assertEquals('N', certificate.getRawCertificate()[17]);
    }

    @Test public void serverBindingRejectsOtherVinUserKeyAndExpiredCertificate() throws Exception {
        byte[] bytes = fixture(); byte[] publicKey = java.util.Arrays.copyOfRange(bytes, 54, 119);
        JSONObject response = new JSONObject().put("vin", VIN).put("certificateBase64", Base64.getEncoder().encodeToString(bytes)).put("timestamp", "1234");
        SmartAccessCertificate certificate = SmartAccessCertificate.parseFromServer(response, VIN, USER, publicKey);
        assertTrue(certificate.isValidFor(USER, VIN, publicKey));
        assertFalse(certificate.isValidFor("ffeeddcc-bbaa-9988-7766-554433221100", VIN, publicKey));
        publicKey[1] ^= 1; assertFalse(certificate.isValidFor(USER, VIN, publicKey));
        try { SmartAccessCertificate.parseFromServer(response, "NL1CFB0P800100523", USER, publicKey); fail("Wrong VIN"); } catch (IllegalArgumentException expected) { }
        bytes[44] = (byte) (2021 & 255); bytes[45] = (byte) (2021 >> 8);
        response.put("certificateBase64", Base64.getEncoder().encodeToString(bytes));
        try { SmartAccessCertificate.parseFromServer(response, VIN, USER, certificate.getPhonePublicKey()); fail("Expired certificate"); } catch (IllegalArgumentException expected) { }
    }

    @Test public void malformedOrUnmappedSchemasNeverGrantAccess() {
        byte[] bytes = fixture(); bytes[0] = 0;
        try { SmartAccessCertificate.parse(bytes, 0); fail("Legacy schema has unverified permissions"); } catch (IllegalArgumentException expected) { }
        bytes = fixture(); bytes[37] = 13;
        try { SmartAccessCertificate.parse(bytes, 0); fail("Invalid month"); } catch (IllegalArgumentException expected) { }
        bytes = fixture(); bytes[48] = 2;
        try { SmartAccessCertificate.parse(bytes, 0); fail("Invalid permission boolean"); } catch (IllegalArgumentException expected) { }
        try { SmartAccessCertificate.parse(new byte[183], 0); fail("Short certificate is not a server certificate"); } catch (IllegalArgumentException expected) { }
    }

    @Test public void ownerRequestMatchesRecoveredLayoutAndRequiresMatchingPrivateKey() throws Exception {
        java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("EC");
        generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
        java.security.KeyPair pair = generator.generateKeyPair();
        byte[] key = SmartAccessKeyStore.encodePublicKey((java.security.interfaces.ECPublicKey) pair.getPublic());
        Calendar start = new GregorianCalendar(TimeZone.getTimeZone("UTC")); start.clear(); start.set(2030, 9, 12, 10, 20, 0);
        byte[] data = SmartAccessCertificate.buildOwnerSigningData(USER, VIN, key, start.getTimeInMillis());
        assertEquals(119, data.length);
        java.security.Signature signer = java.security.Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate()); signer.update(data);
        byte[] signature = SmartAccessKeyStore.derToRaw(signer.sign());
        byte[] shortCertificate = SmartAccessCertificate.appendOwnerSignature(data, signature);
        assertEquals(183, shortCertificate.length);
        SmartAccessCertificate decoded = SmartAccessCertificate.parse(java.util.Arrays.copyOf(shortCertificate, 247), 0);
        assertEquals(start.getTimeInMillis(), decoded.validFromMillis);
        assertEquals(start.getTimeInMillis() + 365L * 24 * 3600 * 1000, decoded.validUntilMillis);
        assertTrue(decoded.canDrive); assertTrue(decoded.canDoorOpen); assertTrue(decoded.canTrunkOpen);
        assertEquals(1, decoded.userMode);
        signature[0] ^= 1;
        try { SmartAccessCertificate.appendOwnerSignature(data, signature); fail("Wrong key signature"); } catch (IllegalArgumentException expected) { }
    }

    @Test public void supportsConsistentAlternateDateEncodingsAndAllZeroStart() {
        // MH_DM_YLE: [minute=47, hour=10, day=25, month=12, year_LE16=2026/2027]
        byte[] mhDm = fixtureWithDates(
                new byte[] { 47, 10, 25, 12, (byte) (2026 & 255), (byte) (2026 >> 8) },
                new byte[] { 47, 10, 25, 12, (byte) (2027 & 255), (byte) (2027 >> 8) });
        SmartAccessCertificate parsedMhDm = SmartAccessCertificate.parse(mhDm, 0);
        assertEquals(utcMillis(2026, 12, 25, 10, 47), parsedMhDm.validFromMillis);
        assertEquals(utcMillis(2027, 12, 25, 10, 47), parsedMhDm.validUntilMillis);

        // HM_MD_YLE: [hour=10, minute=47, month=12, day=25, year_LE16=2026/2027]
        byte[] hmMd = fixtureWithDates(
                new byte[] { 10, 47, 12, 25, (byte) (2026 & 255), (byte) (2026 >> 8) },
                new byte[] { 10, 47, 12, 25, (byte) (2027 & 255), (byte) (2027 >> 8) });
        SmartAccessCertificate parsedHmMd = SmartAccessCertificate.parse(hmMd, 0);
        assertEquals(utcMillis(2026, 12, 25, 10, 47), parsedHmMd.validFromMillis);
        assertEquals(utcMillis(2027, 12, 25, 10, 47), parsedHmMd.validUntilMillis);

        // YBE_MD_HM: [year_BE16, month, day, hour, minute]
        byte[] ybe = fixtureWithDates(
                new byte[] { (byte) (2026 >> 8), (byte) (2026 & 255), 12, 25, 10, 47 },
                new byte[] { (byte) (2027 >> 8), (byte) (2027 & 255), 12, 25, 10, 47 });
        SmartAccessCertificate parsedYbe = SmartAccessCertificate.parse(ybe, 0);
        assertEquals(utcMillis(2026, 12, 25, 10, 47), parsedYbe.validFromMillis);
        assertEquals(utcMillis(2027, 12, 25, 10, 47), parsedYbe.validUntilMillis);

        // Two-digit year (high byte 0): [hour, minute, day, month, 26, 0] -> 2026
        byte[] yy = fixtureWithDates(
                new byte[] { 10, 47, 25, 12, 26, 0 },
                new byte[] { 10, 47, 25, 12, 27, 0 });
        SmartAccessCertificate parsedYy = SmartAccessCertificate.parse(yy, 0);
        assertEquals(utcMillis(2026, 12, 25, 10, 47), parsedYy.validFromMillis);
        assertEquals(utcMillis(2027, 12, 25, 10, 47), parsedYy.validUntilMillis);

        // 48-bit little-endian epoch milliseconds
        long fromMs = utcMillis(2026, 12, 25, 10, 47);
        long untilMs = utcMillis(2027, 12, 25, 10, 47);
        byte[] epoch = fixtureWithDates(encodeU48Le(fromMs), encodeU48Le(untilMs));
        SmartAccessCertificate parsedEpoch = SmartAccessCertificate.parse(epoch, 0);
        assertEquals(fromMs, parsedEpoch.validFromMillis);
        assertEquals(untilMs, parsedEpoch.validUntilMillis);

        // All-zero start sentinel with valid end >= 2020-01-01
        byte[] zeroStart = fixtureWithDates(
                new byte[] { 0, 0, 0, 0, 0, 0 },
                new byte[] { 10, 47, 25, 12, (byte) (2027 & 255), (byte) (2027 >> 8) });
        SmartAccessCertificate parsedZero = SmartAccessCertificate.parse(zeroStart, 0);
        assertEquals(0L, parsedZero.validFromMillis);
        assertEquals(untilMs, parsedZero.validUntilMillis);

        // All-zero start AND end must still fail with non-sensitive integer diagnostic
        byte[] bothZero = fixtureWithDates(new byte[6], new byte[6]);
        try {
            SmartAccessCertificate.parse(bothZero, 0);
            fail("All-zero validity window must be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("[CERT_DATE]"));
            assertTrue(expected.getMessage().contains("f=[0,0,0,0,0,0]"));
            assertTrue(expected.getMessage().contains("u=[0,0,0,0,0,0]"));
        }
    }

    @Test public void localTimezoneStartSkewAllowedWithoutExtendingExpiry() throws Exception {
        long now = System.currentTimeMillis();
        long startUtcPlus3 = now + 3L * 60 * 60 * 1000;
        long end = now + 365L * 24 * 60 * 60 * 1000;
        byte[] bytes = fixture();
        writeHmDmLe(bytes, 34, startUtcPlus3);
        writeHmDmLe(bytes, 40, end);
        byte[] pub = java.util.Arrays.copyOfRange(bytes, 54, 119);
        JSONObject response = new JSONObject()
                .put("vin", VIN)
                .put("certificateBase64", Base64.getEncoder().encodeToString(bytes))
                .put("timestamp", "1234");
        SmartAccessCertificate cert = SmartAccessCertificate.parseFromServer(response, VIN, USER, pub);
        assertTrue(cert.isActiveAt(now));
        assertFalse(cert.isValidAt(now)); // strict UTC check remains unchanged
        assertFalse(cert.isActiveAt(cert.validUntilMillis)); // expiry is never extended

        long startTooFar = now + 24L * 60 * 60 * 1000;
        writeHmDmLe(bytes, 34, startTooFar);
        SmartAccessCertificate futureCert = SmartAccessCertificate.parse(bytes, 0);
        assertFalse(futureCert.isActiveAt(now));
    }

    @Test public void diagnosticSummaryExcludesSensitiveIdentifiersAndKeys() {
        SmartAccessCertificate cert = SmartAccessCertificate.parse(fixture(), 1234);
        String summary = cert.toDiagnosticSummary();
        assertTrue(summary.contains("v=1"));
        assertTrue(summary.contains("owner=true"));
        assertTrue(summary.contains("perms=1/0/1"));
        assertTrue(summary.contains("f=["));
        assertTrue(summary.contains("u=["));
        assertTrue(summary.contains("mode=1"));
        assertFalse(summary.contains(VIN));
        assertFalse(summary.contains(USER));
    }

    @Test public void sharedCertificatePrioritizesMinuteHourUtcEncodingEvenWhenBothUnder24() {
        // Live shared cert sample (owner=false, mode=4): f=[3, 20, 25, 12, 234, 7] -> 2026-12-25T20:03:00Z
        byte[] liveSample = fixtureWithDates(
                new byte[] { 3, 20, 25, 12, (byte) (2026 & 255), (byte) (2026 >> 8) },
                new byte[] { 3, 20, 25, 12, (byte) (2027 & 255), (byte) (2027 >> 8) });
        liveSample[46] = 0;
        liveSample[47] = 4;
        SmartAccessCertificate parsedLive = SmartAccessCertificate.parse(liveSample, 0);
        assertFalse(parsedLive.isOwner);
        assertEquals(4, parsedLive.userMode);
        assertEquals(utcMillis(2026, 12, 25, 20, 3), parsedLive.validFromMillis);
        assertEquals(utcMillis(2027, 12, 25, 20, 3), parsedLive.validUntilMillis);

        // Early UTC day case where minute (20) > hour (0) and both <= 23:
        // MH_DM_YLE decodes 00:20 UTC (active at 00:21 UTC); HM_DM_YLE would shift +19h40m to 20:00 UTC.
        byte[] earlyUtc = fixtureWithDates(
                new byte[] { 20, 0, 26, 12, (byte) (2026 & 255), (byte) (2026 >> 8) },
                new byte[] { 20, 0, 26, 12, (byte) (2027 & 255), (byte) (2027 >> 8) });
        earlyUtc[46] = 0;
        earlyUtc[47] = 4;
        SmartAccessCertificate parsedEarly = SmartAccessCertificate.parse(earlyUtc, 0);
        assertEquals(utcMillis(2026, 12, 26, 0, 20), parsedEarly.validFromMillis);
        assertEquals(utcMillis(2027, 12, 26, 0, 20), parsedEarly.validUntilMillis);
        assertTrue(parsedEarly.isValidAt(utcMillis(2026, 12, 26, 0, 21)));
        assertTrue(parsedEarly.isActiveAt(utcMillis(2026, 12, 26, 0, 21)));
    }

    private static byte[] fixture() {
        byte[] bytes = new byte[247]; bytes[0] = 1;
        UUID uuid = UUID.fromString(USER); ByteBuffer.wrap(bytes, 1, 16).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
        System.arraycopy(VIN.getBytes(StandardCharsets.US_ASCII), 0, bytes, 17, 17);
        date(bytes, 34, 2020, 1, 2, 3, 4); date(bytes, 40, 2099, 12, 31, 23, 59);
        bytes[46] = 1; bytes[47] = 1; bytes[48] = 1; bytes[49] = 0; bytes[50] = 1; bytes[54] = 4;
        return bytes;
    }

    private static byte[] fixtureWithDates(byte[] from, byte[] until) {
        byte[] bytes = fixture();
        System.arraycopy(from, 0, bytes, 34, 6);
        System.arraycopy(until, 0, bytes, 40, 6);
        return bytes;
    }

    private static long utcMillis(int year, int month, int day, int hour, int minute) {
        Calendar cal = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        cal.clear();
        cal.set(year, month - 1, day, hour, minute, 0);
        return cal.getTimeInMillis();
    }

    private static byte[] encodeU48Le(long value) {
        byte[] out = new byte[6];
        for (int i = 0; i < 6; i++) out[i] = (byte) ((value >>> (8 * i)) & 255);
        return out;
    }

    private static void writeHmDmLe(byte[] bytes, int offset, long millis) {
        Calendar cal = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(millis);
        date(bytes, offset, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
    }

    private static void date(byte[] bytes, int offset, int year, int month, int day, int hour, int minute) {
        bytes[offset] = (byte) hour; bytes[offset + 1] = (byte) minute; bytes[offset + 2] = (byte) day; bytes[offset + 3] = (byte) month;
        bytes[offset + 4] = (byte) year; bytes[offset + 5] = (byte) (year >> 8);
    }
}
