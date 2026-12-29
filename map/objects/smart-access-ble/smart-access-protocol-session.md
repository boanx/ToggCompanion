---
type: object
cluster: smart-access-ble
universe: live
status: verified
verified_at: 2026-12-25
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/SmartAccessSession.java
description: Pure Java BLE packet framing/reassembly, ECDSA challenge signing, and signed SAM status state machine
---

# SmartAccessProtocol & SmartAccessSession

Android-free binary framing codec (`SmartAccessProtocol`) and stateful cryptographic handshake/command session (`SmartAccessSession`) implementing the Togg SAM BLE protocol recovered from Trumore 2.1.25/2.1.26 AOT binaries.

## Why this shape

- Keeps packet chunking (`encodeDataFrames` / `Reassembler`), request states (`FIRST`, `CONTINUE`, `LAST`, `ACK`), ECDSA challenge signing, monotonic counter checks (`SignedStatus.isNewerThan`), and command-outcome matching pure Java so the entire protocol state machine is deterministically testable on the JVM without Android `BluetoothGatt` mocks.

## Shape

- `SmartAccessProtocol` (`app/src/main/java/com/togg/companion/core/SmartAccessProtocol.java:19`):
  - `CarCommand` (`:41`), `RequestState` (`:47`), `LockState`/`RangeState`/`PowerState` (`:57-59`).
  - `commandSigningData` (`:74`), `signedCommandPayload` (`:82`), `encodeDataFrames` (`:118`), `Reassembler` (`:202`), and `decodeSignedStatus` (`:166`) producing `SignedStatus` (`:273`) with replay protection (`isNewerThan`, `:284`).
- `SmartAccessSession` (`app/src/main/java/com/togg/companion/core/SmartAccessSession.java:10`):
  - Abstracts `Signer` (`:11`), `Transport` (`:12`), and `Listener` (`:13`); uses separate `incoming` / `statusIncoming` reassemblers, always initiates `start(true)` with `FIRST_PACK_WAITING (0, 1)`, sets `awaitingCarKey = true` on both `start(true)` and `start(false)`, uses a hybrid post-certificate `0x10` policy (immediately sends `FIRST_PACK_WAITING (0, 1)` after `PACK_COMPLETE` on odd attempt 1 matching Trumore `0x2295404`, and stays silent with a single `1.5s` `nudgeCarKeyRequestIfIdle()` fallback on even attempt 2), exposes `isCarProofAccepted()` for unauthenticated `0x26` broadcast detection, ignores crossed-in-flight duplicate `0x10`/`0x11` `FIRST_PACK_WAITING` prompts and duplicate `PRE_PACK_RECEIVED` ACKs, accepts zero-length `PACK_COMPLETE` ACKs and benign `ownNonce` ACKs, bounds retries (`MAX_CERTIFICATE_SENDS_PER_HANDSHAKE = 2`, failing with `[SAM_CERT_REJECTED]` on a 3rd `0x10 FIRST_PACK_WAITING`), enforces pinned SAM key verification, MTU capacity (`setPacketCapacity`), `sendCommand`, and `timeoutCommand`.

## Connected to

- **owns:** `SmartAccessProtocol` (frames, `Reassembler`, `RawStatus`, `SignedStatus`), `SmartAccessSession`
- **owned-by:** [vehicle-ble-manager.md](vehicle-ble-manager.md)
- **joins:** [smart-access-credentials.md](smart-access-credentials.md) (`SmartAccessCertificate` + `SmartAccessKeyStore` ECDSA signer)
- **looks-like-but-is-not:** [../telemetry-cloud/telemetry-parser.md](../telemetry-cloud/telemetry-parser.md) (cloud JSON telemetry parser)

## If you change this

- **Hits:** [vehicle-ble-manager.md](vehicle-ble-manager.md), [../telemetry-cloud/vehicle-telemetry.md](../telemetry-cloud/vehicle-telemetry.md) (`withSmartAccessStatus`), `SmartAccessProtocolTest`, and `SmartAccessSessionTest`.
- **Does not hit:** [smart-access-credentials.md](smart-access-credentials.md) HTTP certificate provisioning endpoints (`tva-api.togg.cloud/smart-access/api/v1`).

## Surfaces

| Surface | Role |
|---|---|
| `VehicleBleManager` | Instantiates `SmartAccessSession`, feeds GATT notification bytes into `receive()`, and writes outbound frames |
| `SmartAccessProtocolTest` & `SmartAccessSessionTest` | Verifies framing, chunk reassembly, counter replay rejection, and command feedback |

## See

- Source: [SmartAccessSession.java](../../../app/src/main/java/com/togg/companion/core/SmartAccessSession.java)
- Reference: [trumore-2.1.25-apk-verification.md](../../../_shared/protocols/trumore-2.1.25-apk-verification.md)
