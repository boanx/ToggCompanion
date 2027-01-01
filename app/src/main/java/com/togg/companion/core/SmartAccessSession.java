package com.togg.companion.core;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;

/** A single serialized Smart Access exchange; transport writes never imply vehicle success. */
public final class SmartAccessSession {
    public interface Signer { byte[] sign(byte[] data) throws GeneralSecurityException; }
    public interface Transport { void send(byte[] frame); }
    public interface Listener {
        void onStage(String message);
        boolean onCarPublicKey(byte[] key);
        void onReady();
        void onStatus(SmartAccessProtocol.RawStatus status, long counter);
        void onCommandResult(boolean success, String message);
        void onError(String message);
    }

    private final SmartAccessCertificate certificate;
    private final Signer signer;
    private final Transport transport;
    private final Listener listener;
    private final SmartAccessProtocol.Reassembler incoming = new SmartAccessProtocol.Reassembler();
    private final SmartAccessProtocol.Reassembler statusIncoming = new SmartAccessProtocol.Reassembler();
    private byte[] carKey, ownNonce, samNonce;
    private List<byte[]> outgoing;
    private static final int MAX_CERTIFICATE_SENDS_PER_HANDSHAKE = 2;
    private int outgoingRequest, outgoingBlock, certificateSendCount, challengeSendCount;
    private int incomingRequest = SmartAccessProtocol.REQUEST_USER_CERTIFICATE;
    private long counter = -1;
    private volatile long statusAt;
    private boolean certificateAccepted, phoneProofAccepted, carProofAccepted, carKeyVerifiedInSession, postCertNudgeSent;
    private volatile boolean ready, closed;
    private volatile SmartAccessProtocol.RawStatus status;
    private byte[] lastSignedStatusPayload, pendingSignedCommandPayload;
    private SmartAccessProtocol.CarCommand command;
    private boolean commandSent, commandAcknowledged, commandPromptSeenAfterSend, commandResentAfterPrompt, awaitingCarKey, started;

    public SmartAccessSession(SmartAccessCertificate certificate, byte[] pinnedCarKey,
                              Signer signer, Transport transport, Listener listener) {
        if (certificate == null || !certificate.isActiveAt(System.currentTimeMillis()))
            throw new IllegalArgumentException("Geçerli araç sertifikası gerekli.");
        this.certificate = certificate;
        this.carKey = pinnedCarKey == null || pinnedCarKey.length == 0 ? new byte[0]
                : SmartAccessKeyStore.normalizePublicKey(pinnedCarKey);
        if (signer == null || transport == null || listener == null)
            throw new IllegalArgumentException("BLE oturum bağımlılıkları gerekli.");
        this.signer = signer; this.transport = transport; this.listener = listener;
    }

    public void start() {
        start(true);
    }
    public void start(boolean initiateExchange) {
        if (closed || started) return;
        started = true;
        incomingRequest = SmartAccessProtocol.REQUEST_USER_CERTIFICATE;
        awaitingCarKey = true;
        // A certificate request received while provisioning is replayed by the
        // manager. Do not initiate a second exchange ahead of that request.
        if (!initiateExchange) {
            listener.onStage("Alınmış araç sertifika isteği işleniyor.");
            return;
        }
        // Always initiate with FIRST_PACK_WAITING (0, 1): live T10F SAM firmware treats
        // PACK_COMPLETE (2, 0, 1) as a certificate reset/re-request loop.
        listener.onStage("Araç anahtarı ve sertifika alışverişi başlatılıyor.");
        transport.send(SmartAccessProtocol.encodeRequest(incomingRequest,
                SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
    }

    public boolean isReady() { return ready && !closed && certificate.isActiveAt(System.currentTimeMillis()); }
    public SmartAccessProtocol.RawStatus getStatus() { return status; }
    public long getStatusAt() { return statusAt; }
    public void close() {
        closed = true; ready = false; outgoing = null; incoming.reset(); statusIncoming.reset();
        clearPendingCommandState();
        if (ownNonce != null) Arrays.fill(ownNonce, (byte) 0);
        if (samNonce != null) Arrays.fill(samNonce, (byte) 0);
        if (lastSignedStatusPayload != null) Arrays.fill(lastSignedStatusPayload, (byte) 0);
        ownNonce = samNonce = lastSignedStatusPayload = null;
    }

    private void clearPendingCommandState() {
        command = null;
        commandSent = commandAcknowledged = commandPromptSeenAfterSend = commandResentAfterPrompt = false;
        if (pendingSignedCommandPayload != null) {
            Arrays.fill(pendingSignedCommandPayload, (byte) 0);
            pendingSignedCommandPayload = null;
        }
        if (outgoing != null && outgoingRequest == SmartAccessProtocol.REQUEST_APP_USER_CMD) {
            outgoing = null;
            outgoingBlock = 0;
            outgoingRequest = 0;
        }
    }

    public void receive(byte[] bytes) {
        if (closed) return;
        try {
            if (bytes == null || bytes.length < SmartAccessProtocol.HEADER_LENGTH)
                throw new IllegalArgumentException("Eksik BLE mesajı.");
            int id = bytes[0] & 255;
            if (id >= 0x10 && id <= 0x14) onRequest(SmartAccessProtocol.decodeRequest(bytes));
            else if (id == SmartAccessProtocol.SAM_APP_STATUS_MSG) {
                // Unauthenticated status broadcasts cannot establish or abort a session.
                if (!carProofAccepted) return;
                SmartAccessProtocol.Message message;
                try {
                    SmartAccessProtocol.DataFrame frame = SmartAccessProtocol.decodeDataFrame(bytes);
                    if (frame.block == 1) statusIncoming.reset();
                    message = statusIncoming.accept(frame);
                } catch (IllegalArgumentException statusFrameError) {
                    statusIncoming.reset();
                    // Do not tear down authentication or an active session on malformed/spurious 0x26 frames;
                    // authTimeout and the 20s statusAt freshness gate still fail closed.
                    return;
                }
                if (message == null) {
                    byte[] acknowledgment = statusIncoming.acknowledgment(SmartAccessProtocol.REQUEST_SAM_APP_STATUS);
                    if (!closed) transport.send(acknowledgment);
                    return;
                }
                statusIncoming.reset();
                // Live T10F SAM firmware treats [0x14, PACK_COMPLETE, 85, 0] on ch=2415 as a
                // status read offset/block request and emits a malformed 244-byte block=0 frame.
                // Never send PACK_COMPLETE after a complete 0x26 status broadcast.
                Runnable followUp = onMessage(message);
                if (!closed && followUp != null) followUp.run();
            } else {
                SmartAccessProtocol.DataFrame frame = SmartAccessProtocol.decodeDataFrame(bytes);
                if (frame.block == 1) {
                    if (incoming.receivedLength() != 0 && !incoming.isComplete())
                        throw new IllegalArgumentException("Tamamlanmamış BLE mesajıyla çakışan yeni mesaj.");
                    incoming.reset();
                }
                SmartAccessProtocol.Message message = incoming.accept(frame);
                byte[] acknowledgment = incoming.acknowledgment(incomingRequest);
                Runnable followUp = message == null ? null : onMessage(message);
                if (!closed) transport.send(acknowledgment);
                // The original receiver ACKs validated data before sending its next request/data.
                if (!closed && followUp != null) followUp.run();
            }
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            fail("BLE mesajı veya imza doğrulanamadı: " + error.getMessage());
        }
    }

    private void onRequest(SmartAccessProtocol.RequestFrame frame) throws GeneralSecurityException {
        if (frame.state == SmartAccessProtocol.RequestState.PRE_PACK_RECEIVED) {
            if (ready && command == null && outgoing == null
                    && frame.commandId == SmartAccessProtocol.REQUEST_APP_USER_CMD) {
                return;
            }
            if (outgoing == null || frame.commandId != outgoingRequest)
                throw new IllegalArgumentException("Beklenmeyen araç parça onayı.");
            if (outgoingBlock >= 2 && frame.rawJuu == outgoingBlock
                    && frame.rawIuu == sentPayloadLength(outgoingBlock - 1)) {
                return;
            }
            if (frame.rawJuu != outgoingBlock + 1 || frame.rawJuu > outgoing.size()
                    || frame.rawIuu != sentPayloadLength())
                throw new IllegalArgumentException("Araç parça onayı eşleşmiyor.");
            transport.send(outgoing.get(outgoingBlock++));
            return;
        }
        if (frame.state == SmartAccessProtocol.RequestState.FIRST_PACK_WAITING) {
            switch (frame.commandId) {
                case SmartAccessProtocol.REQUEST_USER_CERTIFICATE:
                    if (ready || phoneProofAccepted || carProofAccepted || command != null
                            || (outgoing != null && outgoingRequest != SmartAccessProtocol.REQUEST_USER_CERTIFICATE))
                        throw new IllegalArgumentException("Oturum yeniden yetkilendirme istiyor.");
                    if (outgoing != null) return; // Certificate transfer already in flight; ignore crossed duplicate prompt.
                    if (certificateSendCount >= MAX_CERTIFICATE_SENDS_PER_HANDSHAKE) {
                        fail("[SAM_CERT_REJECTED] Araç sertifikayı aldı ancak kabul etmedi. Aynı telefonda Trumore açıksa Zorla Durdur ile kapatın; Trumore > Paylaşılan Anahtarlar'da eski anahtarlar varsa silip yalnızca güncel anahtarı bırakın.");
                        return;
                    }
                    // SAM firmware can issue a fresh FIRST_PACK_WAITING right after
                    // acknowledging the initial certificate transfer (verified against
                    // Trumore 0x2295404 and live vehicle logs). Reset pending certificate
                    // state and answer cleanly instead of aborting the GATT session.
                    certificateSendCount++;
                    certificateAccepted = false;
                    if (samNonce != null) { Arrays.fill(samNonce, (byte) 0); samNonce = null; }
                    listener.onStage("Araç kullanıcı sertifikasını istiyor; sertifika gönderiliyor.");
                    sendData(SmartAccessProtocol.USER_CERTIFICATE_MSG, certificate.getRawCertificate(), frame.commandId);
                    break;
                case SmartAccessProtocol.REQUEST_SIGNED_CHALLENGE:
                    if (phoneProofAccepted && !carProofAccepted && ownNonce != null && command == null) return;
                    if (ready || phoneProofAccepted || carProofAccepted || command != null
                            || !certificateAccepted || samNonce == null || carKey.length == 0
                            || (outgoing != null && outgoingRequest != SmartAccessProtocol.REQUEST_SIGNED_CHALLENGE))
                        throw new IllegalArgumentException("İmzalanacak oturum challenge'ı alınmadı.");
                    if (outgoing != null) return; // Signed challenge already in flight; ignore crossed duplicate prompt.
                    if (challengeSendCount >= MAX_CERTIFICATE_SENDS_PER_HANDSHAKE)
                        throw new IllegalArgumentException("Challenge imza alışverişi tekrar sınırını aştı.");
                    challengeSendCount++;
                    listener.onStage("Telefon anahtarıyla araç challenge'ı imzalanıyor.");
                    byte[] signature = signer.sign(samNonce);
                    if (signature.length != 64) throw new GeneralSecurityException("İmza uzunluğu geçersiz.");
                    byte[] signed = Arrays.copyOf(samNonce, samNonce.length + signature.length);
                    System.arraycopy(signature, 0, signed, samNonce.length, signature.length);
                    sendData(SmartAccessProtocol.SIGNED_CHALLENGE_MSG, signed, frame.commandId);
                    break;
                case SmartAccessProtocol.REQUEST_APP_USER_CMD:
                    if (command != null) {
                        if (commandSent && !commandAcknowledged) commandPromptSeenAfterSend = true;
                        return;
                    }
                    listener.onStage("Araç istek türü: 0x" + Integer.toHexString(frame.commandId));
                    break;
                default:
                    // Permission/calibration/delete operations are never synthesized.
                    listener.onStage("Araç istek türü: 0x" + Integer.toHexString(frame.commandId));
            }
            return;
        }
        if (frame.state != SmartAccessProtocol.RequestState.PACK_COMPLETE) return;
        if (outgoing == null) {
            if (phoneProofAccepted && !carProofAccepted && ownNonce != null
                    && (frame.commandId == SmartAccessProtocol.REQUEST_SIGNED_CHALLENGE
                        || frame.commandId == SmartAccessProtocol.REQUEST_USER_CERTIFICATE)
                    && (frame.rawJuu == 0 || frame.rawJuu == 1)
                    && (frame.rawIuu == 0
                        || frame.rawIuu == SmartAccessProtocol.CHALLENGE_LENGTH
                        || frame.rawIuu == SmartAccessProtocol.CHALLENGE_LENGTH + SmartAccessProtocol.SIGNATURE_LENGTH)) {
                return;
            }
            if (ready && (command == null || commandAcknowledged)
                    && frame.commandId == SmartAccessProtocol.REQUEST_APP_USER_CMD) {
                return;
            }
            if (frame.commandId == SmartAccessProtocol.REQUEST_SAM_APP_STATUS) {
                return;
            }
            throw new IllegalArgumentException("Gönderilmiş mesajı olmayan araç tam mesaj onayı.");
        }
        if (frame.commandId != outgoingRequest)
            throw new IllegalArgumentException("Gönderilmiş mesajı olmayan araç tam mesaj onayı.");
        int total = 0;
        for (byte[] packet : outgoing) total += packet.length - 8;
        // Observed SAM firmware PACK_COMPLETE ACKs report rawIuu == 0 or exact total, and
        // single-block transfers may leave rawJuu == outgoing.size() (1) instead of zeroing it.
        if ((frame.rawIuu != total && frame.rawIuu != 0)
                || (frame.rawJuu != 0 && frame.rawJuu != outgoing.size())
                || outgoingBlock != outgoing.size())
            throw new IllegalArgumentException("Araç tam mesaj onayı eşleşmiyor.");
        outgoing = null;
        if (frame.commandId == SmartAccessProtocol.REQUEST_USER_CERTIFICATE) {
            certificateAccepted = true;
            incomingRequest = SmartAccessProtocol.REQUEST_USER_CERTIFICATE;
            if (!carKeyVerifiedInSession && samNonce == null) {
                awaitingCarKey = true;
                if ((certificateSendCount & 1) == 1) {
                    transport.send(SmartAccessProtocol.encodeRequest(incomingRequest,
                            SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
                }
            }
            listener.onStage("Kullanıcı sertifikası araç tarafından alındı; araç anahtarı doğrulanıyor.");
        } else if (frame.commandId == SmartAccessProtocol.REQUEST_SIGNED_CHALLENGE) {
            if (!certificateAccepted || samNonce == null)
                throw new IllegalArgumentException("Beklenmeyen challenge onayı.");
            phoneProofAccepted = true;
            listener.onStage("Telefon challenge imzası alındı; aracın imzası kontrol ediliyor.");
            ownNonce = new byte[SmartAccessProtocol.CHALLENGE_LENGTH];
            new SecureRandom().nextBytes(ownNonce);
            // Original 0x22963b0 sends the nonce and then asks for its signed reply.
            for (byte[] packet : SmartAccessProtocol.encodeDataFrames(SmartAccessProtocol.RAND_CHALLENGE_MSG,
                    ownNonce, packetCapacity)) transport.send(packet);
            incomingRequest = SmartAccessProtocol.REQUEST_SIGNED_CHALLENGE;
            transport.send(SmartAccessProtocol.initialRequest(incomingRequest));
        } else if (frame.commandId == SmartAccessProtocol.REQUEST_APP_USER_CMD && commandSent) {
            commandAcknowledged = true;
            listener.onStage("İmzalı komut alındı; fiziksel araç durumu bekleniyor.");
            requestStatus();
        }
    }

    private int packetCapacity = SmartAccessProtocol.DEFAULT_PACKET_CAPACITY;
    public void setPacketCapacity(int capacity) {
        if (capacity < 20 || capacity > SmartAccessProtocol.DEFAULT_PACKET_CAPACITY)
            throw new IllegalArgumentException("BLE paket kapasitesi geçersiz.");
        packetCapacity = capacity;
    }

    private int sentPayloadLength() {
        return sentPayloadLength(outgoingBlock);
    }

    private int sentPayloadLength(int blockCount) {
        int length = 0;
        for (int i = 0; i < blockCount; i++) length += outgoing.get(i).length - 8;
        return length;
    }

    private void sendData(int id, byte[] data, int requestId) {
        if (outgoing != null) throw new IllegalArgumentException("Önceki BLE mesajının onayı bekleniyor.");
        outgoing = SmartAccessProtocol.encodeDataFrames(id, data, packetCapacity);
        outgoingRequest = requestId; outgoingBlock = 1; incomingRequest = requestId;
        transport.send(outgoing.get(0));
    }

    private Runnable onMessage(SmartAccessProtocol.Message message) throws GeneralSecurityException {
        byte[] data = message.payload();
        switch (message.commandId) {
            case SmartAccessProtocol.USER_CERTIFICATE_MSG:
                if (!started || !awaitingCarKey || phoneProofAccepted || carProofAccepted
                        || (data.length != 64 && data.length != 65))
                    throw new IllegalArgumentException("Araç public key mesajı geçersiz.");
                SmartAccessKeyStore.normalizePublicKey(data);
                if (carKey.length != 0) {
                    if (!MessageDigest.isEqual(normalizeKey(carKey), normalizeKey(data)))
                        throw new GeneralSecurityException("Kayıtlı araç public key'i değişti.");
                } else {
                    if (!listener.onCarPublicKey(data)) throw new GeneralSecurityException("Araç anahtarı kaydedilemedi.");
                    carKey = data.clone();
                }
                awaitingCarKey = false;
                carKeyVerifiedInSession = true;
                return () -> listener.onStage("Araç anahtarı alındı; karşılıklı challenge bekleniyor.");
            case SmartAccessProtocol.RAND_CHALLENGE_MSG:
                if (data.length != SmartAccessProtocol.CHALLENGE_LENGTH)
                    throw new IllegalArgumentException("Challenge uzunluğu geçersiz.");
                if (command != null && isReady()) {
                    if (commandSent) throw new IllegalArgumentException("Komut challenge'ı tekrarlandı.");
                    byte[] signing = SmartAccessProtocol.commandSigningData(command, System.currentTimeMillis(), data);
                    byte[] payload = SmartAccessProtocol.signedCommandPayload(signing, signer.sign(signing));
                    pendingSignedCommandPayload = payload.clone();
                    commandPromptSeenAfterSend = false;
                    commandResentAfterPrompt = false;
                    commandSent = true;
                    return () -> {
                        listener.onStage("İmzalı araç komutu gönderiliyor.");
                        sendData(SmartAccessProtocol.APP_USER_CMD_MSG, payload, SmartAccessProtocol.REQUEST_APP_USER_CMD);
                    };
                } else {
                    if (ready) return null;
                    if (!certificateAccepted || carKey.length == 0 || phoneProofAccepted || samNonce != null)
                        throw new IllegalArgumentException("Beklenmeyen araç challenge'ı.");
                    awaitingCarKey = false;
                    carKeyVerifiedInSession = true;
                    samNonce = data.clone();
                    return () -> listener.onStage("Araç challenge'ı alındı; imza isteği bekleniyor.");
                }
            case SmartAccessProtocol.SIGNED_CHALLENGE_MSG:
                if (!phoneProofAccepted || carProofAccepted || ownNonce == null || carKey.length == 0 || data.length != 80
                        || !MessageDigest.isEqual(ownNonce, Arrays.copyOf(data, 10)))
                    throw new GeneralSecurityException("Araç challenge yanıtı eşleşmiyor.");
                if (!SmartAccessKeyStore.verify(Arrays.copyOf(data, 16), Arrays.copyOfRange(data, 16, 80), carKey))
                    throw new GeneralSecurityException("Araç challenge imzası geçersiz.");
                counter = littleEndian(data, 10, 6); carProofAccepted = true;
                Arrays.fill(ownNonce, (byte) 0); ownNonce = null;
                Arrays.fill(samNonce, (byte) 0); samNonce = null;
                return () -> {
                    listener.onStage("Karşılıklı imza doğrulandı; imzalı araç durumu bekleniyor.");
                    requestStatus();
                };
            case SmartAccessProtocol.SAM_APP_STATUS_MSG:
                if (!certificateAccepted || !phoneProofAccepted || !carProofAccepted || carKey.length == 0)
                    throw new GeneralSecurityException("Yetkilendirilmeden araç durumu alındı.");
                if (ready && lastSignedStatusPayload != null && MessageDigest.isEqual(lastSignedStatusPayload, data)) {
                    return null;
                }
                SmartAccessProtocol.SignedStatus incomingStatus = SmartAccessProtocol.decodeSignedStatus(data);
                if (!incomingStatus.isNewerThan(counter)
                        || !SmartAccessKeyStore.verify(incomingStatus.signedData(), incomingStatus.signature(), carKey))
                    throw new GeneralSecurityException("Araç durum imzası veya sayacı geçersiz.");
                if (!certificate.isActiveAt(System.currentTimeMillis())) throw new GeneralSecurityException("Sertifika süresi doldu.");
                lastSignedStatusPayload = data.clone();
                counter = incomingStatus.counter; status = incomingStatus.status; statusAt = System.currentTimeMillis();
                boolean becameReady = !ready; ready = true;
                boolean commandConfirmed = command != null && commandSent && commandAcknowledged && matches(command, status);
                if (commandConfirmed) clearPendingCommandState();
                SmartAccessProtocol.RawStatus publishedStatus = status;
                long publishedCounter = counter;
                return () -> {
                    listener.onStatus(publishedStatus, publishedCounter);
                    if (becameReady) listener.onReady();
                    if (commandConfirmed) listener.onCommandResult(true, "Komut sonucu imzalı araç durumuyla doğrulandı.");
                };
            default:
                throw new IllegalArgumentException("Desteklenmeyen BLE veri mesajı.");
        }
    }

    public boolean isAwaitingPostCertificateResponse() {
        return !closed && started && certificateAccepted && !carKeyVerifiedInSession
                && samNonce == null && !phoneProofAccepted && !carProofAccepted && outgoing == null;
    }

    public boolean isCarProofAccepted() {
        return carProofAccepted;
    }

    public boolean isAwaitingCommandPromptRetry() {
        return !closed && ready && command != null && commandSent && !commandAcknowledged
                && commandPromptSeenAfterSend && !commandResentAfterPrompt && pendingSignedCommandPayload != null;
    }

    public boolean resendPendingCommandIfUnacknowledged() {
        if (!isAwaitingCommandPromptRetry()) return false;
        commandResentAfterPrompt = true;
        outgoing = null;
        outgoingBlock = 0;
        sendData(SmartAccessProtocol.APP_USER_CMD_MSG, pendingSignedCommandPayload, SmartAccessProtocol.REQUEST_APP_USER_CMD);
        return true;
    }

    /**
     * Sends at most one FIRST_PACK_WAITING nudge per session if SAM remains silent for 1.5s
     * after acknowledging the user certificate (e.g. when start(false) skipped initial 0x10).
     */
    public boolean nudgeCarKeyRequestIfIdle() {
        if (!isAwaitingPostCertificateResponse() || postCertNudgeSent) return false;
        postCertNudgeSent = true;
        incomingRequest = SmartAccessProtocol.REQUEST_USER_CERTIFICATE;
        awaitingCarKey = true;
        transport.send(SmartAccessProtocol.encodeRequest(incomingRequest,
                SmartAccessProtocol.RequestState.FIRST_PACK_WAITING, 0, 1));
        return true;
    }

    public void requestStatus() {
        if (!closed && certificateAccepted && phoneProofAccepted && carProofAccepted)
            transport.send(SmartAccessProtocol.initialRequest(SmartAccessProtocol.REQUEST_SAM_APP_STATUS));
    }

    public void sendCommand(SmartAccessProtocol.CarCommand command) {
        if (command == null) throw new IllegalArgumentException("Araç komutu gerekli.");
        if (!isReady() || status == null) throw new IllegalStateException("Yetkili BLE oturumu hazır değil.");
        if (this.command != null || outgoing != null) throw new IllegalStateException("Önceki BLE işlemi tamamlanmadı.");
        if (System.currentTimeMillis() - statusAt > 20000) throw new IllegalStateException("Araç durumu güncel değil; oturumu yenileyin.");
        if (!status.isInRange) throw new IllegalStateException("Telefon araç erişim menzilinde değil.");
        switch (command) {
            case LOCK: case UNLOCK:
                if (!certificate.canDoorOpen) throw new IllegalStateException("Sertifikanın kapı yetkisi yok."); break;
            case TRUNK_OPEN: case TRUNK_CLOSE:
                if (!certificate.canTrunkOpen) throw new IllegalStateException("Sertifikanın bagaj yetkisi yok.");
                if (status.canETGOpen != SmartAccessProtocol.RangeState.IN_RANGE)
                    throw new IllegalStateException("Bagaj erişimi araç tarafından uygun görülmüyor."); break;
            case EMOTOR_START:
                if (!certificate.canDrive) throw new IllegalStateException("Sertifikanın sürüş yetkisi yok.");
                if (!status.canStart) throw new IllegalStateException("Araç başlatmaya hazır değil; telefonun araçtaki konumunu kontrol edin."); break;
        }
        this.command = command; commandSent = commandAcknowledged = commandPromptSeenAfterSend = commandResentAfterPrompt = false;
        incomingRequest = SmartAccessProtocol.REQUEST_APP_USER_CMD;
        listener.onStage("Araç komutu için yeni challenge isteniyor.");
        transport.send(SmartAccessProtocol.initialRequest(incomingRequest));
    }

    public void timeoutCommand() {
        if (command == null) return;
        String message = !commandSent
                ? "Araç komut challenge'ı göndermedi; BLE oturumu açık kaldı, tekrar deneyin."
                : !commandAcknowledged
                    ? "İmzalı komut onayı araçtan alınamadı; BLE oturumu açık kaldı, tekrar deneyin."
                    : "İmzalı komut araca iletildi ancak fiziksel durum değişmedi (kapı/koşul engeli olabilir).";
        clearPendingCommandState();
        incomingRequest = SmartAccessProtocol.REQUEST_APP_USER_CMD;
        listener.onCommandResult(false, message);
    }

    static boolean matches(SmartAccessProtocol.CarCommand command, SmartAccessProtocol.RawStatus status) {
        switch (command) {
            case LOCK: return status.lockState == SmartAccessProtocol.LockState.CLOSED;
            case UNLOCK: return status.lockState == SmartAccessProtocol.LockState.OPEN;
            case TRUNK_OPEN: return status.ajarTrunkLid;
            case TRUNK_CLOSE: return !status.ajarTrunkLid;
            case EMOTOR_START: return status.vehStat == SmartAccessProtocol.PowerState.DRIVING;
            default: return false;
        }
    }

    private void fail(String message) {
        boolean pending = command != null;
        close();
        if (pending) listener.onCommandResult(false, message);
        listener.onError(message);
    }

    private static byte[] normalizeKey(byte[] key) {
        return key.length == 65 && key[0] == 4 ? Arrays.copyOfRange(key, 1, 65) : key;
    }
    private static long littleEndian(byte[] data, int offset, int size) {
        long value = 0;
        for (int i = 0; i < size; i++) value |= (long) (data[offset+i] & 255) << (8*i);
        return value;
    }
}
