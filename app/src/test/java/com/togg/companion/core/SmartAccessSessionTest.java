package com.togg.companion.core;

import org.junit.Test;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** Local SAM simulation using real P-256 signatures; no vehicle or server calls. */
public class SmartAccessSessionTest {
    private static final String USER = "00112233-4455-6677-8899-aabbccddeeff";
    private static final String VIN = "NL1CFB0P800100522";

    @Test public void reactiveHandshakeUsesRealSignaturesAndAcknowledgesBeforeFollowUp() throws Exception {
        Fixture fixture = new Fixture(false);
        fixture.toCarProof();
        assertFalse(fixture.session.isReady());
        fixture.status(101, 1, false, 3);
        assertTrue(fixture.session.isReady());
        assertEquals(1, fixture.events.ready);
        assertEquals(1, fixture.events.statuses);
        assertEquals(SmartAccessProtocol.PowerState.ON, fixture.session.getStatus().vehStat);
        // Live T10F trace (2026-12-31 22:14:27): never send [0x14, PACK_COMPLETE, 85, 0] on ch=2415
        // because SAM treats it as a read offset/block request and emits a malformed 244-byte block=0 frame.
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void cachedSamKeyUsesFirstPackWaitingAndVerifiesPinnedKey() throws Exception {
        Fixture fixture = new Fixture(true);
        fixture.certificateAccepted();
        assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
        fixture.events.clearFrames();
        fixture.data(0x21, fixture.samPublicKey);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 65, 0);
        fixture.events.clearFrames();
        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        fixture.data(0x27, samNonce);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 10, 0);
        fixture.events.clearFrames();
        fixture.request(0x11, 0, 0, 1);
        fixture.events.clearFrames();
        fixture.request(0x11, 2, 74, 0);
        fixture.ownNonce = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0)).payload();
        fixture.events.clearFrames();
        fixture.finishCarProof();
        fixture.status(101, 1, false, 4);
        assertTrue(fixture.session.isReady());
        assertEquals(0, fixture.events.keyPins);

        // When SAM skips 0x21 and sends 0x27 directly with a pinned key, handshake still succeeds.
        Fixture skippedKey = new Fixture(true);
        skippedKey.certificateAccepted();
        assertRequest(skippedKey.events.onlyFrame(), 0x10, 0, 0, 1);
        skippedKey.events.clearFrames();
        skippedKey.toPhoneProof();
        skippedKey.finishCarProof();
        skippedKey.status(101, 1, false, 4);
        assertTrue(skippedKey.session.isReady());
        assertEquals(0, skippedKey.events.keyPins);

        // When SAM sends a different 0x21 public key while pinned, session must reject and close.
        Fixture mismatched = new Fixture(true);
        mismatched.certificateAccepted();
        mismatched.events.clearFrames();
        byte[] otherKey = SmartAccessKeyStore.encodePublicKey((ECPublicKey) keyPair().getPublic());
        mismatched.data(0x21, otherKey);
        assertClosed(mismatched);
        assertEquals(0, mismatched.events.keyPins);
        assertEquals(0, mismatched.events.frames.size());
    }

    @Test public void replaysLiveT10fAttempt1DoubleSignedChallengeRequestAndZeroLengthAcks() throws Exception {
        Fixture fixture = new Fixture(false);
        fixture.session.setPacketCapacity(244);
        fixture.request(0x10, 0, 0, 1);
        assertEquals(244, fixture.events.onlyFrame().length);
        assertEquals(236, SmartAccessProtocol.decodeDataFrame(fixture.events.onlyFrame()).payload().length);
        fixture.events.clearFrames();

        fixture.request(0x10, 1, 236, 2);
        assertEquals(19, fixture.events.onlyFrame().length);
        assertEquals(11, SmartAccessProtocol.decodeDataFrame(fixture.events.onlyFrame()).payload().length);
        fixture.events.clearFrames();

        // Odd attempt 1 immediately sends [0x10, FIRST_PACK_WAITING, 0, 1] (matching Trumore 0x2295404 / live 19:32:15).
        fixture.request(0x10, 2, 0, 0);
        assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
        fixture.events.clearFrames();
        assertTrue(fixture.session.isAwaitingPostCertificateResponse());

        fixture.data(0x21, fixture.samPublicKey);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 65, 0);
        fixture.events.clearFrames();

        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        fixture.data(0x27, samNonce);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 10, 0);
        fixture.events.clearFrames();

        // First 0x11 FIRST_PACK_WAITING transmits 82-byte 0x22 signed challenge frame.
        fixture.request(0x11, 0, 0, 1);
        assertEquals(82, fixture.events.onlyFrame().length);
        byte[] phoneProof = SmartAccessProtocol.decodeDataFrame(fixture.events.onlyFrame()).payload();
        assertEquals(74, phoneProof.length);
        assertTrue(SmartAccessKeyStore.verify(samNonce, Arrays.copyOfRange(phoneProof, 10, 74), fixture.phonePublicKey));
        fixture.events.clearFrames();

        // Crossed duplicate 0x11 FIRST_PACK_WAITING while 0x22 is in flight must be ignored cleanly.
        fixture.request(0x11, 0, 0, 1);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        // Zero-length SAM 0x11 PACK_COMPLETE ACK advances to sending ownNonce + (0x11, 0, 0, 0).
        fixture.request(0x11, 2, 0, 0);
        assertEquals(2, fixture.events.frames.size());
        SmartAccessProtocol.DataFrame ownNonceFrame = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0));
        assertEquals(0x27, ownNonceFrame.commandId);
        fixture.ownNonce = ownNonceFrame.payload();
        assertRequest(fixture.events.frames.get(1), 0x11, 0, 0, 1);
        fixture.events.clearFrames();

        // Benign SAM PACK_COMPLETE ACK for Phone's 0x27 ownNonce must not abort the session.
        fixture.request(0x11, 2, 0, 0);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        fixture.finishCarProof();
        fixture.status(101, 1, false, 3);
        assertTrue(fixture.session.isReady());
        fixture.events.clearFrames();

        // Verify downstream command tolerates duplicate 0x12 FIRST and zero-length 0x12 PACK_COMPLETE ACK.
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.UNLOCK);
        assertRequest(fixture.events.onlyFrame(), 0x12, 0, 0, 1);
        fixture.events.clearFrames();
        byte[] cmdNonce = new byte[10]; Arrays.fill(cmdNonce, (byte) 0x55);
        fixture.data(0x27, cmdNonce);
        assertEquals(2, fixture.events.frames.size());
        assertRequest(fixture.events.frames.get(0), 0x12, 2, 10, 0);
        assertEquals(90, fixture.events.frames.get(1).length);
        fixture.events.clearFrames();

        fixture.request(0x12, 0, 0, 1);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        fixture.request(0x12, 2, 0, 0);
        assertRequest(fixture.events.onlyFrame(), 0x14, 0, 0, 1);
        fixture.events.clearFrames();
        fixture.status(102, 2, false, 3);
        assertEquals(Arrays.asList(true), fixture.events.results);
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void replaysLiveT10fNonZeroJuuPackCompleteOnSignedChallengeAndCommand() throws Exception {
        // Exact replay of 2026-12-30 08:07:37 T10F trace where SAM replied PACK_COMPLETE(length=74, next=1)
        Fixture fixture = new Fixture(false);
        fixture.session.setPacketCapacity(244);

        fixture.request(0x10, 0, 0, 1);
        assertEquals(244, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();
        fixture.request(0x10, 1, 236, 2);
        assertEquals(19, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();
        fixture.request(0x10, 2, 0, 0);
        assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
        fixture.events.clearFrames();

        fixture.data(0x21, fixture.samPublicKey);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 65, 0);
        assertEquals(1, fixture.events.keyPins);
        fixture.events.clearFrames();

        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        fixture.data(0x27, samNonce);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 10, 0);
        fixture.events.clearFrames();

        fixture.request(0x11, 0, 0, 1);
        assertEquals(82, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();

        // Crossed duplicate 0x11 FIRST_PACK_WAITING while 0x22 is in flight
        fixture.request(0x11, 0, 0, 1);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        // Live T10F firmware ACK: PACK_COMPLETE with rawIuu=74 and rawJuu=1
        fixture.request(0x11, 2, 74, 1);
        assertEquals(2, fixture.events.frames.size());
        SmartAccessProtocol.DataFrame ownNonceFrame = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0));
        assertEquals(0x27, ownNonceFrame.commandId);
        fixture.ownNonce = ownNonceFrame.payload();
        assertRequest(fixture.events.frames.get(1), 0x11, 0, 0, 1);
        fixture.events.clearFrames();

        // Benign PACK_COMPLETE(10, 1) for 0x27 ownNonce and late crossed 0x11(0, 1) must be ignored cleanly
        fixture.request(0x11, 2, 10, 1);
        fixture.request(0x11, 0, 0, 1);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        fixture.finishCarProof();
        fixture.status(101, 1, false, 3);
        assertTrue(fixture.session.isReady());
        fixture.events.clearFrames();

        // Command ACK with rawIuu=82 and rawJuu=1 plus duplicate PACK_COMPLETE(82, 1)
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.UNLOCK);
        assertRequest(fixture.events.onlyFrame(), 0x12, 0, 0, 1);
        fixture.events.clearFrames();
        byte[] cmdNonce = new byte[10]; Arrays.fill(cmdNonce, (byte) 0x55);
        fixture.data(0x27, cmdNonce);
        assertEquals(2, fixture.events.frames.size());
        assertRequest(fixture.events.frames.get(0), 0x12, 2, 10, 0);
        assertEquals(90, fixture.events.frames.get(1).length);
        fixture.events.clearFrames();

        fixture.request(0x12, 2, 82, 1);
        assertRequest(fixture.events.onlyFrame(), 0x14, 0, 0, 1);
        fixture.events.clearFrames();

        fixture.request(0x12, 2, 82, 1);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        fixture.status(102, 2, false, 3);
        assertEquals(Arrays.asList(true), fixture.events.results);
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void replaysLiveT10fAttempt4CrossedConnectCertificateFirstPackWaiting() throws Exception {
        Fixture fixture = new Fixture(true);
        fixture.session.setPacketCapacity(244);

        fixture.request(0x10, 0, 0, 1);
        assertEquals(244, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();

        // Crossed duplicate 0x10 FIRST_PACK_WAITING while Block 1 is in flight must not resend Block 1.
        fixture.request(0x10, 0, 0, 1);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        fixture.request(0x10, 1, 236, 2);
        assertEquals(19, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();

        // Duplicate PRE_PACK_RECEIVED for already-sent Block 2 must be ignored cleanly.
        fixture.request(0x10, 1, 236, 2);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());

        // Odd attempt 1 immediately sends [0x10, FIRST_PACK_WAITING, 0, 1].
        fixture.request(0x10, 2, 0, 0);
        assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
        fixture.events.clearFrames();
        assertTrue(fixture.session.isAwaitingPostCertificateResponse());

        fixture.data(0x21, fixture.samPublicKey);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 65, 0);
        fixture.events.clearFrames();

        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        fixture.data(0x27, samNonce);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 10, 0);
        fixture.events.clearFrames();

        fixture.request(0x11, 0, 0, 1);
        assertEquals(82, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();

        fixture.request(0x11, 2, 0, 0);
        assertEquals(2, fixture.events.frames.size());
        fixture.ownNonce = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0)).payload();
        fixture.events.clearFrames();

        fixture.finishCarProof();
        fixture.status(101, 1, false, 3);
        assertTrue(fixture.session.isReady());
        assertEquals(0, fixture.events.keyPins);
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void startFalseSetsAwaitingCarKeyAndSinglePostCertIdleNudgeDoesNotLoop() throws Exception {
        KeyPair phone = keyPair(), sam = keyPair();
        byte[] phonePublicKey = SmartAccessKeyStore.encodePublicKey((ECPublicKey) phone.getPublic());
        byte[] samPublicKey = SmartAccessKeyStore.encodePublicKey((ECPublicKey) sam.getPublic());
        byte[] certificate = Arrays.copyOf(SmartAccessCertificate.buildOwnerSigningData(USER, VIN,
                phonePublicKey, System.currentTimeMillis() - 60000), 247);

        Events events = new Events();
        SmartAccessSession session = new SmartAccessSession(SmartAccessCertificate.parse(certificate, 0),
                null, data -> sign(phone, data), events, events);
        session.setPacketCapacity(244);
        session.start(false);
        assertEquals(0, events.frames.size());

        // Replayed deferred 0x10 FIRST -> 2-chunk transfer -> zero-length PACK_COMPLETE.
        session.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
        assertEquals(244, events.onlyFrame().length);
        events.clearFrames();
        session.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.PRE_PACK_RECEIVED, 236, 2));
        assertEquals(19, events.onlyFrame().length);
        events.clearFrames();
        session.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.PACK_COMPLETE, 0, 0));
        assertRequest(events.onlyFrame(), 0x10, 0, 0, 1);
        events.clearFrames();
        assertTrue(session.isAwaitingPostCertificateResponse());

        // SAM sending 0x21 directly must be accepted because start(false) set awaitingCarKey = true.
        for (byte[] f : SmartAccessProtocol.encodeDataFrames(0x21, samPublicKey, 247)) session.receive(f);
        assertRequest(events.onlyFrame(), 0x10, 2, 65, 0);
        assertEquals(1, events.keyPins);
        assertFalse(session.isAwaitingPostCertificateResponse());
        events.clearFrames();

        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        for (byte[] f : SmartAccessProtocol.encodeDataFrames(0x27, samNonce, 247)) session.receive(f);
        events.clearFrames();
        session.receive(SmartAccessProtocol.encodeRequest(0x11, SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
        events.clearFrames();
        session.receive(SmartAccessProtocol.encodeRequest(0x11, SmartAccessProtocol.RequestState.PACK_COMPLETE, 0, 0));
        byte[] ownNonce = SmartAccessProtocol.decodeDataFrame(events.frames.get(0)).payload();
        events.clearFrames();
        byte[] proof = Arrays.copyOf(ownNonce, 80); proof[10] = 100;
        System.arraycopy(sign(sam, Arrays.copyOf(proof, 16)), 0, proof, 16, 64);
        for (byte[] f : SmartAccessProtocol.encodeDataFrames(0x22, proof, 247)) session.receive(f);
        events.clearFrames();
        byte[] status = new byte[85]; status[0] = status[1] = 1; status[2] = 1;
        status[12] = status[13] = 1; status[14] = 3; status[15] = 101;
        System.arraycopy(sign(sam, Arrays.copyOf(status, 21)), 0, status, 21, 64);
        for (byte[] f : SmartAccessProtocol.encodeDataFrames(0x26, status, 247)) session.receive(f);
        assertTrue(session.isReady());

        // Second start(false) session: attempt 1 emits immediate 0x10 (0, 1); even attempt 2 stays silent
        // and allows nudgeCarKeyRequestIfIdle to fire AT MOST once; attempt 3 emits immediate 0x10 (0, 1).
        Events silentEvents = new Events();
        SmartAccessSession silent = new SmartAccessSession(SmartAccessCertificate.parse(certificate, 0),
                null, data -> sign(phone, data), silentEvents, silentEvents);
        silent.setPacketCapacity(244);
        silent.start(false);
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
        silentEvents.clearFrames();
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.PRE_PACK_RECEIVED, 236, 2));
        silentEvents.clearFrames();
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.PACK_COMPLETE, 0, 0));
        assertRequest(silentEvents.onlyFrame(), 0x10, 0, 0, 1);
        silentEvents.clearFrames();

        // Even attempt 2 stays silent after PACK_COMPLETE, allowing single fallback nudge.
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
        silentEvents.clearFrames();
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.PRE_PACK_RECEIVED, 236, 2));
        silentEvents.clearFrames();
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.PACK_COMPLETE, 0, 0));
        assertEquals(0, silentEvents.frames.size());
        assertTrue(silent.nudgeCarKeyRequestIfIdle());
        assertRequest(silentEvents.onlyFrame(), 0x10, 0, 0, 1);
        silentEvents.clearFrames();
        assertFalse(silent.nudgeCarKeyRequestIfIdle());
        assertEquals(0, silentEvents.frames.size());

        // 3rd FIRST_PACK_WAITING exceeds the 2-send cap and closes with [SAM_CERT_REJECTED].
        silent.receive(SmartAccessProtocol.encodeRequest(0x10, SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
        assertFalse(silent.isReady());
        assertEquals(1, silentEvents.errors.size());
        assertTrue(silentEvents.errors.get(0).contains("[SAM_CERT_REJECTED]"));
        assertEquals(0, silentEvents.frames.size());
        assertFalse(silent.nudgeCarKeyRequestIfIdle());
        assertEquals(0, silentEvents.frames.size());
    }

    @Test public void repeatedCertificateFirstPackWaitingAfterZeroLengthAckRecoversHandshake() throws Exception {
        // Odd attempt 1 sends immediate [0x10, 0, 0, 1] after zero-length PACK_COMPLETE ACK;
        // if SAM still re-requests FIRST_PACK_WAITING, even attempt 2 stays silent and recovers.
        Fixture fixture = new Fixture(false);
        fixture.certAttempt++;
        fixture.request(0x10, 0, 0, 0);
        assertEquals(239, SmartAccessProtocol.decodeDataFrame(fixture.events.onlyFrame()).payload().length);
        fixture.events.clearFrames();
        fixture.request(0x10, 1, 239, 2);
        assertEquals(8, SmartAccessProtocol.decodeDataFrame(fixture.events.onlyFrame()).payload().length);
        fixture.events.clearFrames();
        fixture.request(0x10, 2, 0, 0); // Real SAM zero-length certificate PACK_COMPLETE ACK
        assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
        fixture.events.clearFrames();

        // SAM sends second FIRST_PACK_WAITING right after attempt 1: even attempt 2 stays silent on PACK_COMPLETE.
        fixture.certificateAccepted();
        assertEquals(0, fixture.events.frames.size());
        fixture.data(0x21, Arrays.copyOfRange(fixture.samPublicKey, 1, 65));
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 64, 0);
        fixture.events.clearFrames();
        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        fixture.data(0x27, samNonce);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 10, 0);
        fixture.events.clearFrames();
        fixture.request(0x11, 0, 0, 0);
        fixture.events.clearFrames();
        fixture.request(0x11, 2, 74, 0);
        fixture.ownNonce = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0)).payload();
        fixture.events.clearFrames();
        fixture.finishCarProof();
        fixture.status(101, 1, false, 3);
        assertTrue(fixture.session.isReady());
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void excessiveCertificateReRequestsStillBoundedAgainstInfiniteLoop() throws Exception {
        Fixture fixture = new Fixture(false);
        for (int i = 0; i < 2; i++) {
            fixture.certificateAccepted();
            if ((i & 1) == 0) assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
            else assertEquals(0, fixture.events.frames.size());
            fixture.events.clearFrames();
        }
        fixture.request(0x10, 0, 0, 0);
        assertClosed(fixture);
        assertTrue(fixture.events.errors.get(0).contains("[SAM_CERT_REJECTED]"));
    }

    @Test public void commandRequiresAcknowledgmentAndFreshSignedPhysicalStatus() throws Exception {
        Fixture fixture = new Fixture(false); fixture.ready(); fixture.events.clearFrames();
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.UNLOCK);
        assertRequest(fixture.events.onlyFrame(), 0x12, 0, 0, 1);
        fixture.events.clearFrames();
        byte[] nonce = new byte[10]; Arrays.fill(nonce, (byte) 0x42);
        fixture.data(0x27, nonce);
        assertRequest(fixture.events.frames.get(0), 0x12, 2, 10, 0);
        byte[] payload = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(1)).payload();
        assertEquals(82, payload.length); assertEquals(2, payload[0]);
        assertArrayEquals(nonce, Arrays.copyOfRange(payload, 8, 18));
        assertTrue(SmartAccessKeyStore.verify(Arrays.copyOf(payload, 18),
                Arrays.copyOfRange(payload, 18, 82), fixture.phonePublicKey));
        fixture.events.clearFrames();
        fixture.status(102, 2, false, 3);
        assertEquals(0, fixture.events.results.size());
        fixture.events.clearFrames();
        fixture.request(0x12, 2, 82, 0);
        assertRequest(fixture.events.onlyFrame(), 0x14, 0, 0, 1);
        fixture.events.clearFrames(); fixture.status(103, 2, false, 3);
        assertEquals(Arrays.asList(true), fixture.events.results);
        assertTrue(fixture.session.isReady());
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.LOCK);
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void motorReadyRequiresDrivingAndNotAccessoryOn() throws Exception {
        Fixture fixture = new Fixture(false); fixture.ready(); fixture.events.clearFrames();
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.EMOTOR_START);
        fixture.events.clearFrames(); fixture.data(0x27, new byte[10]);
        fixture.events.clearFrames(); fixture.request(0x12, 2, 82, 0);
        fixture.events.clearFrames(); fixture.status(102, 1, false, 3);
        assertEquals(0, fixture.events.results.size());
        fixture.events.clearFrames(); fixture.status(103, 1, false, 4);
        assertEquals(Arrays.asList(true), fixture.events.results);
    }

    @Test public void unsolicitedCertificateCompleteCannotAuthorize() throws Exception {
        Fixture fixture = new Fixture(false);
        fixture.request(0x10, 2, 0, 0);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void unsolicitedChallengeCompleteCannotAcceptPhoneProof() throws Exception {
        Fixture fixture = new Fixture(false); fixture.toSamNonce(); fixture.events.clearFrames();
        fixture.request(0x11, 2, 74, 0);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void incompleteCertificateCannotBeAcknowledgedAsComplete() throws Exception {
        Fixture fixture = new Fixture(false); fixture.request(0x10, 0, 0, 0);
        fixture.events.clearFrames(); fixture.request(0x10, 2, 247, 0);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void partialAcknowledgmentMustMatchLengthAndNextBlock() throws Exception {
        Fixture fixture = new Fixture(false); fixture.request(0x10, 0, 0, 0);
        fixture.events.clearFrames(); fixture.request(0x10, 1, 239, 3);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void completeAcknowledgmentMustMatchExactPayloadLength() throws Exception {
        Fixture fixture = new Fixture(false); fixture.request(0x10, 0, 0, 0);
        fixture.request(0x10, 1, 239, 2); fixture.events.clearFrames();
        fixture.request(0x10, 2, 246, 0);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void unknownEarlyStatusDoesNotAbortOrAuthorizeHandshake() throws Exception {
        Fixture fixture = new Fixture(false);
        fixture.session.receive(new byte[] {0x26, 1, 0, 0, 0, 0, 0, 0});
        assertFalse(fixture.session.isReady()); assertEquals(0, fixture.events.errors.size());
        assertEquals(0, fixture.events.frames.size());
        fixture.ready(); assertTrue(fixture.session.isReady());
    }

    @Test public void overlappingIncomingFirstBlockClosesSession() throws Exception {
        Fixture fixture = new Fixture(false); fixture.certificateAccepted(); fixture.events.clearFrames();
        List<byte[]> keyPackets = SmartAccessProtocol.encodeDataFrames(0x21, fixture.samPublicKey, 20);
        fixture.session.receive(keyPackets.get(0));
        assertRequest(fixture.events.onlyFrame(), 0x10, 1, 12, 2);
        fixture.events.clearFrames(); fixture.session.receive(keyPackets.get(0));
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void invalidCarProofSignatureNeverGetsCompleteAck() throws Exception {
        Fixture fixture = new Fixture(false); fixture.toPhoneProof();
        byte[] proof = fixture.carProof(); proof[16] ^= 1;
        fixture.data(0x22, proof);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void carProofMustContainThePhoneNonce() throws Exception {
        Fixture fixture = new Fixture(false); fixture.toPhoneProof();
        byte[] proof = fixture.carProof(); proof[0] ^= 1;
        byte[] signature = sign(fixture.sam, Arrays.copyOf(proof, 16));
        System.arraycopy(signature, 0, proof, 16, 64);
        fixture.data(0x22, proof);
        assertClosed(fixture); assertEquals(0, fixture.events.frames.size());
    }

    @Test public void invalidSignedStatusNeverPublishesOrGetsCompleteAck() throws Exception {
        Fixture fixture = new Fixture(false); fixture.toCarProof(); fixture.events.clearFrames();
        byte[] status = fixture.statusPayload(101, 1, false, 3); status[21] ^= 1;
        fixture.data(0x26, status);
        assertClosed(fixture); assertEquals(0, fixture.events.statuses);
        assertEquals(0, fixture.events.frames.size());
    }

    @Test public void statusCounterMustAdvanceBeyondChallengeAndCannotReplay() throws Exception {
        Fixture fixture = new Fixture(false); fixture.toCarProof(); fixture.events.clearFrames();
        fixture.status(100, 1, false, 3);
        assertClosed(fixture); assertEquals(0, fixture.events.statuses);
        Fixture ready = new Fixture(false); ready.ready(); ready.events.clearFrames();
        ready.status(101, 2, false, 3);
        assertClosed(ready); assertEquals(1, ready.events.statuses);
        assertEquals(0, ready.events.frames.size());
    }

    @Test public void commandTimeoutPreservesReadySessionAndIgnoresLateNonceAndAcknowledgments() throws Exception {
        Fixture fixture = new Fixture(false); fixture.ready(); fixture.events.clearFrames();
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.UNLOCK);
        fixture.events.clearFrames();
        fixture.session.timeoutCommand();
        assertTrue(fixture.session.isReady());
        assertEquals(Arrays.asList(false), fixture.events.results);
        assertEquals(0, fixture.events.errors.size());

        // Late 0x27 nonce, 0x12 PRE_PACK_RECEIVED, and 0x12 PACK_COMPLETE after timeout must be ignored cleanly.
        fixture.events.clearFrames();
        fixture.data(0x27, new byte[10]);
        fixture.request(0x12, 1, 82, 2);
        fixture.request(0x12, 2, 82, 0);
        assertEquals(1, fixture.events.frames.size()); // Only the 0x12 ACK for the late 0x27 data frame; NO 0x23 command sent.
        assertRequest(fixture.events.onlyFrame(), 0x12, 2, 10, 0);
        assertEquals(1, fixture.events.results.size());
        assertEquals(0, fixture.events.errors.size());
        assertTrue(fixture.session.isReady());

        // Follow-up command on the preserved READY session completes normally.
        fixture.events.clearFrames();
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.LOCK);
        assertRequest(fixture.events.onlyFrame(), 0x12, 0, 0, 1);
        fixture.events.clearFrames();
        byte[] freshNonce = new byte[10]; Arrays.fill(freshNonce, (byte) 0x66);
        fixture.data(0x27, freshNonce);
        assertEquals(2, fixture.events.frames.size());
        assertRequest(fixture.events.frames.get(0), 0x12, 2, 10, 0);
        assertEquals(90, fixture.events.frames.get(1).length);
        fixture.events.clearFrames();
        fixture.request(0x12, 2, 82, 1);
        assertRequest(fixture.events.onlyFrame(), 0x14, 0, 0, 1);
        fixture.events.clearFrames();
        fixture.status(102, 1, false, 3);
        assertEquals(Arrays.asList(false, true), fixture.events.results);
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void commandResendsSignedPayloadOnceIfSamPromptsFirstPackWaitingWithoutAck() throws Exception {
        Fixture fixture = new Fixture(false); fixture.ready(); fixture.events.clearFrames();
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.UNLOCK);
        assertRequest(fixture.events.onlyFrame(), 0x12, 0, 0, 1);
        fixture.events.clearFrames();
        byte[] nonce = new byte[10]; Arrays.fill(nonce, (byte) 0x77);
        fixture.data(0x27, nonce);
        assertEquals(2, fixture.events.frames.size());
        byte[] firstCmdFrame = fixture.events.frames.get(1);
        assertEquals(90, firstCmdFrame.length);
        assertFalse(fixture.session.isAwaitingCommandPromptRetry());
        fixture.events.clearFrames();

        // SAM prompts [0x12, FIRST_PACK_WAITING, 0, 1] without acknowledging 0x23.
        fixture.request(0x12, 0, 0, 1);
        assertTrue(fixture.session.isAwaitingCommandPromptRetry());
        assertEquals(0, fixture.events.frames.size());

        // Single prompt-gated resend re-transmits the exact 90-byte 0x23 frame once.
        assertTrue(fixture.session.resendPendingCommandIfUnacknowledged());
        assertArrayEquals(firstCmdFrame, fixture.events.onlyFrame());
        assertFalse(fixture.session.isAwaitingCommandPromptRetry());
        assertFalse(fixture.session.resendPendingCommandIfUnacknowledged());
        fixture.events.clearFrames();

        fixture.request(0x12, 2, 82, 1);
        assertRequest(fixture.events.onlyFrame(), 0x14, 0, 0, 1);
        fixture.events.clearFrames();
        fixture.status(102, 2, false, 3);
        assertEquals(Arrays.asList(true), fixture.events.results);
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void carKeyChangingDuringBindingIsRejected() throws Exception {
        Fixture fixture = new Fixture(false); fixture.certificateAccepted(); fixture.events.clearFrames();
        byte[] invalidKey = new byte[65]; invalidKey[0] = 3;
        fixture.data(0x21, invalidKey);
        assertClosed(fixture); assertEquals(0, fixture.events.keyPins);
        assertEquals(0, fixture.events.frames.size());
    }

    @Test public void duplicateSamNonceCannotReplaceTheNonceBeingSigned() throws Exception {
        Fixture fixture = new Fixture(false); fixture.toSamNonce(); fixture.events.clearFrames();
        fixture.data(0x27, new byte[10]); assertClosed(fixture);
        assertEquals(0, fixture.events.frames.size());
    }

    @Test public void minimumMtuFragmentsCertificateProofCommandAndSignedStatus() throws Exception {
        Fixture fixture = new Fixture(false);
        fixture.session.setPacketCapacity(20);
        fixture.request(0x10, 0, 0, 0);
        assertEquals(247, outgoing(fixture, 0x10, 0x21).length);
        fixture.events.clearFrames();
        incomingSmall(fixture, 0x21, Arrays.copyOfRange(fixture.samPublicKey, 1, 65));
        fixture.events.clearFrames();
        byte[] nonce = new byte[10]; Arrays.fill(nonce, (byte) 0x31);
        incomingSmall(fixture, 0x27, nonce); fixture.events.clearFrames();
        fixture.request(0x11, 0, 0, 0);
        byte[] proof = outgoing(fixture, 0x11, 0x22);
        assertEquals(74, proof.length);
        assertTrue(SmartAccessKeyStore.verify(nonce, Arrays.copyOfRange(proof, 10, 74), fixture.phonePublicKey));
        fixture.ownNonce = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0)).payload();
        fixture.events.clearFrames(); incomingSmall(fixture, 0x22, fixture.carProof());
        fixture.events.clearFrames(); incomingSmall(fixture, 0x26, fixture.statusPayload(101, 1, false, 3));
        assertTrue(fixture.session.isReady());
        assertFalse(fixture.events.frames.isEmpty());
        for (byte[] ack : fixture.events.frames) {
            assertEquals(SmartAccessProtocol.REQUEST_SAM_APP_STATUS, ack[0] & 0xFF);
            assertEquals(SmartAccessProtocol.RequestState.PRE_PACK_RECEIVED.ordinal(), ack[1] & 0xFF);
        }
        fixture.events.clearFrames(); fixture.session.sendCommand(SmartAccessProtocol.CarCommand.UNLOCK);
        fixture.events.clearFrames(); incomingSmall(fixture, 0x27, nonce);
        // Nonce ACK comes before the first command fragment.
        fixture.events.frames.remove(0);
        assertEquals(82, outgoing(fixture, 0x12, 0x23).length);
        fixture.events.clearFrames(); incomingSmall(fixture, 0x26, fixture.statusPayload(102, 2, false, 3));
        assertEquals(Arrays.asList(true), fixture.events.results);
        for (byte[] ack : fixture.events.frames) {
            assertEquals(SmartAccessProtocol.REQUEST_SAM_APP_STATUS, ack[0] & 0xFF);
            assertEquals(SmartAccessProtocol.RequestState.PRE_PACK_RECEIVED.ordinal(), ack[1] & 0xFF);
        }
        assertEquals(0, fixture.events.errors.size());
    }

    @Test public void replaysLiveT10fPostAuthReadyStatusStreamWithout2415CompleteAckAndIgnoresMalformedOrDuplicateBroadcast() throws Exception {
        // Exact replay of 2026-12-31 22:14:25-22:14:27 T10F trace (vmpu7s.log lines 2457-2498).
        Fixture fixture = new Fixture(true);
        fixture.session.setPacketCapacity(244);

        fixture.request(0x10, 0, 0, 1);
        assertEquals(244, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();
        fixture.request(0x10, 1, 236, 2);
        assertEquals(19, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();
        fixture.request(0x10, 2, 0, 0);
        assertRequest(fixture.events.onlyFrame(), 0x10, 0, 0, 1);
        fixture.events.clearFrames();

        fixture.data(0x21, fixture.samPublicKey);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 65, 0);
        fixture.events.clearFrames();

        byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
        fixture.data(0x27, samNonce);
        assertRequest(fixture.events.onlyFrame(), 0x10, 2, 10, 0);
        fixture.events.clearFrames();

        fixture.request(0x11, 0, 0, 1);
        assertEquals(82, fixture.events.onlyFrame().length);
        fixture.events.clearFrames();
        fixture.request(0x11, 2, 74, 1);
        assertEquals(2, fixture.events.frames.size());
        fixture.ownNonce = SmartAccessProtocol.decodeDataFrame(fixture.events.frames.get(0)).payload();
        assertRequest(fixture.events.frames.get(1), 0x11, 0, 0, 1);
        fixture.events.clearFrames();

        fixture.finishCarProof();

        // Malformed 244-byte 0x26 frame arriving BEFORE first valid 93-byte 0x26 must NOT abort authentication.
        byte[] preReadyMalformed = new byte[244];
        preReadyMalformed[0] = (byte) SmartAccessProtocol.SAM_APP_STATUS_MSG;
        preReadyMalformed[1] = 0; // block=0
        preReadyMalformed[2] = (byte) 236;
        preReadyMalformed[4] = (byte) 236;
        preReadyMalformed[6] = 1;
        fixture.session.receive(preReadyMalformed);
        assertFalse(fixture.session.isReady());
        assertEquals(0, fixture.events.errors.size());

        byte[] statusPayload = new byte[85];
        statusPayload[0] = statusPayload[1] = 1;
        statusPayload[2] = 2; // OPEN
        statusPayload[8] = 1; // windowFrontLeft nonzero as observed on T10F at 22:14:27
        statusPayload[12] = statusPayload[13] = 1;
        statusPayload[14] = 3; // ON
        statusPayload[15] = 101;
        System.arraycopy(sign(fixture.sam, Arrays.copyOf(statusPayload, 21)), 0, statusPayload, 21, 64);

        fixture.data(0x26, statusPayload);
        assertTrue(fixture.session.isReady());
        assertTrue(fixture.session.getStatus().windowFrontLeft);
        assertEquals(1, fixture.events.ready);
        assertEquals(1, fixture.events.statuses);
        assertEquals(0, fixture.events.frames.size());

        // Malformed 244-byte 0x26 frame with block=0 and count=236 must NOT abort READY session.
        byte[] malformed = new byte[244];
        malformed[0] = (byte) SmartAccessProtocol.SAM_APP_STATUS_MSG;
        malformed[1] = 0; // block=0
        malformed[2] = (byte) 236;
        malformed[4] = (byte) 236;
        malformed[6] = 1;
        fixture.session.receive(malformed);
        assertTrue(fixture.session.isReady());
        assertEquals(0, fixture.events.errors.size());

        // Exact byte-for-byte duplicate 0x26 re-broadcast is ignored without incrementing statuses or failing.
        fixture.data(0x26, statusPayload);
        assertTrue(fixture.session.isReady());
        assertEquals(1, fixture.events.statuses);
        assertEquals(0, fixture.events.errors.size());

        // Benign 0x14 PACK_COMPLETE echo on ch=2415 when outgoing == null is ignored cleanly.
        fixture.request(0x14, 2, 85, 0);
        assertTrue(fixture.session.isReady());
        assertEquals(0, fixture.events.errors.size());

        // Follow-up LOCK command completes and confirms against fresh signed 0x26 status.
        fixture.session.sendCommand(SmartAccessProtocol.CarCommand.LOCK);
        assertRequest(fixture.events.onlyFrame(), 0x12, 0, 0, 1);
        fixture.events.clearFrames();
        byte[] cmdNonce = new byte[10]; Arrays.fill(cmdNonce, (byte) 0x55);
        fixture.data(0x27, cmdNonce);
        assertEquals(2, fixture.events.frames.size());
        assertRequest(fixture.events.frames.get(0), 0x12, 2, 10, 0);
        fixture.events.clearFrames();
        fixture.request(0x12, 2, 82, 1);
        assertRequest(fixture.events.onlyFrame(), 0x14, 0, 0, 1);
        fixture.events.clearFrames();
        fixture.status(102, 1, false, 3); // CLOSED
        assertEquals(Arrays.asList(true), fixture.events.results);
        assertEquals(0, fixture.events.frames.size());
        assertEquals(0, fixture.events.errors.size());
        assertTrue(fixture.session.isReady());
    }

    private static void incomingSmall(Fixture fixture, int id, byte[] payload) {
        for (byte[] packet : SmartAccessProtocol.encodeDataFrames(id, payload, 20)) fixture.session.receive(packet);
    }
    private static byte[] outgoing(Fixture fixture, int requestId, int dataId) {
        SmartAccessProtocol.Reassembler buffer = new SmartAccessProtocol.Reassembler();
        while (true) {
            byte[] packet = fixture.events.onlyFrame(); assertTrue(packet.length <= 20);
            SmartAccessProtocol.DataFrame frame = SmartAccessProtocol.decodeDataFrame(packet);
            assertEquals(dataId, frame.commandId);
            SmartAccessProtocol.Message complete = buffer.accept(frame); fixture.events.clearFrames();
            if (complete != null) {
                fixture.request(requestId, 2, buffer.receivedLength(), 0); return complete.payload();
            }
            fixture.request(requestId, 1, buffer.receivedLength(), frame.block + 1);
        }
    }

    private static void assertClosed(Fixture fixture) {
        assertFalse(fixture.session.isReady()); assertEquals(1, fixture.events.errors.size());
    }

    private static void assertRequest(byte[] bytes, int id, int state, int length, long nextBlock) {
        SmartAccessProtocol.RequestFrame frame = SmartAccessProtocol.decodeRequest(bytes);
        assertEquals(id, frame.commandId); assertEquals(state, frame.state.ordinal());
        assertEquals(length, frame.rawIuu); assertEquals(nextBlock, frame.rawJuu);
    }

    private static byte[] sign(KeyPair pair, byte[] data) throws GeneralSecurityException {
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(pair.getPrivate()); signature.update(data);
        return SmartAccessKeyStore.derToRaw(signature.sign());
    }

    private static KeyPair keyPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1")); return generator.generateKeyPair();
    }

    private static final class Events implements SmartAccessSession.Listener, SmartAccessSession.Transport {
        final List<byte[]> frames = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        final List<Boolean> results = new ArrayList<>();
        int ready, statuses, keyPins;
        @Override public void send(byte[] frame) { frames.add(frame.clone()); }
        @Override public void onStage(String message) { }
        @Override public boolean onCarPublicKey(byte[] key) { keyPins++; return true; }
        @Override public void onReady() { ready++; }
        @Override public void onStatus(SmartAccessProtocol.RawStatus status, long counter) { statuses++; }
        @Override public void onCommandResult(boolean success, String message) { results.add(success); }
        @Override public void onError(String message) { errors.add(message); }
        void clearFrames() { frames.clear(); }
        byte[] onlyFrame() { assertEquals(1, frames.size()); return frames.get(0); }
    }

    private static final class Fixture {
        final KeyPair phone = keyPair(), sam = keyPair();
        final byte[] phonePublicKey = SmartAccessKeyStore.encodePublicKey((ECPublicKey) phone.getPublic());
        final byte[] samPublicKey = SmartAccessKeyStore.encodePublicKey((ECPublicKey) sam.getPublic());
        final Events events = new Events();
        final SmartAccessSession session;
        final boolean cached;
        int certAttempt;
        byte[] ownNonce;
        Fixture(boolean cached) throws GeneralSecurityException {
            this.cached = cached;
            byte[] certificate = Arrays.copyOf(SmartAccessCertificate.buildOwnerSigningData(USER, VIN,
                    phonePublicKey, System.currentTimeMillis() - 60000), 247);
            session = new SmartAccessSession(SmartAccessCertificate.parse(certificate, 0),
                    cached ? samPublicKey : null, data -> sign(phone, data), events, events);
            session.start();
            // Production now always initiates with FIRST_PACK_WAITING (0, 1).
            assertRequest(events.onlyFrame(), 0x10, 0, 0, 1);
            events.clearFrames();
        }
        void request(int id, int state, int length, long nextBlock) {
            session.receive(SmartAccessProtocol.encodeRequest(id,
                    SmartAccessProtocol.RequestState.values()[state], length, nextBlock));
        }
        void data(int id, byte[] payload) {
            for (byte[] frame : SmartAccessProtocol.encodeDataFrames(id, payload, 247)) session.receive(frame);
        }
        void certificateAccepted() {
            certAttempt++;
            request(0x10, 0, 0, 0);
            assertEquals(239, SmartAccessProtocol.decodeDataFrame(events.onlyFrame()).payload().length);
            events.clearFrames(); request(0x10, 1, 239, 2);
            assertEquals(8, SmartAccessProtocol.decodeDataFrame(events.onlyFrame()).payload().length);
            events.clearFrames(); request(0x10, 2, 247, 0);
            if ((certAttempt & 1) == 1) assertRequest(events.onlyFrame(), 0x10, 0, 0, 1);
            else assertEquals(0, events.frames.size());
        }
        void toSamNonce() {
            certificateAccepted(); events.clearFrames();
            if (!cached) {
                data(0x21, Arrays.copyOfRange(samPublicKey, 1, 65));
                assertRequest(events.onlyFrame(), 0x10, 2, 64, 0); events.clearFrames();
            }
            byte[] samNonce = new byte[10]; Arrays.fill(samNonce, (byte) 0x31);
            data(0x27, samNonce); assertRequest(events.onlyFrame(), 0x10, 2, 10, 0);
        }
        void toPhoneProof() {
            if (!cached || !session.isAwaitingPostCertificateResponse() || !events.frames.isEmpty()) toSamNonce();
            else {
                // The cached-key test already completed the certificate step.
                events.clearFrames(); byte[] nonce = new byte[10]; Arrays.fill(nonce, (byte) 0x31);
                data(0x27, nonce);
            }
            events.clearFrames(); request(0x11, 0, 0, 0);
            byte[] phoneProof = SmartAccessProtocol.decodeDataFrame(events.onlyFrame()).payload();
            assertEquals(74, phoneProof.length);
            assertTrue(SmartAccessKeyStore.verify(Arrays.copyOf(phoneProof, 10),
                    Arrays.copyOfRange(phoneProof, 10, 74), phonePublicKey));
            events.clearFrames(); request(0x11, 2, 74, 0);
            assertEquals(2, events.frames.size());
            SmartAccessProtocol.DataFrame frame = SmartAccessProtocol.decodeDataFrame(events.frames.get(0));
            assertEquals(0x27, frame.commandId); ownNonce = frame.payload();
            assertRequest(events.frames.get(1), 0x11, 0, 0, 1); events.clearFrames();
        }
        byte[] carProof() throws GeneralSecurityException {
            byte[] result = Arrays.copyOf(ownNonce, 80); result[10] = 100;
            System.arraycopy(sign(sam, Arrays.copyOf(result, 16)), 0, result, 16, 64); return result;
        }
        void finishCarProof() throws GeneralSecurityException {
            data(0x22, carProof()); assertEquals(2, events.frames.size());
            assertRequest(events.frames.get(0), 0x11, 2, 80, 0);
            assertRequest(events.frames.get(1), 0x14, 0, 0, 1); events.clearFrames();
        }
        void toCarProof() throws GeneralSecurityException { toPhoneProof(); finishCarProof(); }
        byte[] statusPayload(long counter, int lock, boolean trunkOpen, int power) throws GeneralSecurityException {
            byte[] result = new byte[85]; result[0] = result[1] = 1; result[2] = (byte) lock;
            result[7] = (byte) (trunkOpen ? 1 : 0); result[12] = result[13] = 1; result[14] = (byte) power;
            for (int i = 0; i < 6; i++) result[15 + i] = (byte) (counter >> (8 * i));
            System.arraycopy(sign(sam, Arrays.copyOf(result, 21)), 0, result, 21, 64); return result;
        }
        void status(long counter, int lock, boolean trunkOpen, int power) throws GeneralSecurityException {
            data(0x26, statusPayload(counter, lock, trunkOpen, power));
        }
        void ready() throws GeneralSecurityException { toCarProof(); status(101, 1, false, 3); }
    }
}
