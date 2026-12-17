---
type: process
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
description: Owner/guest certificate provisioning, TRANSPORT_LE GATT discovery, signed SAM session handshake, and command verification
consumes: [../objects/smart-access-ble/smart-access-credentials.md, ../objects/smart-access-ble/smart-access-protocol-session.md]
produces: [../objects/smart-access-ble/vehicle-ble-manager.md, ../objects/telemetry-cloud/vehicle-telemetry.md]
---

# ble-smart-access-command

Provisions an owner or shared-guest 247-byte SAM certificate backed by an AndroidKeyStore EC P-256 key, establishes a signed BLE GATT session over `TRANSPORT_LE`, and confirms vehicle commands only against newer signed SAM status frames.

## Input → Movement → Output

Starts from a cached or freshly fetched `SmartAccessCertificate` (either owner key via `SmartAccessCertificateClient` or isolated guest key via `SmartAccessAccountStorage` + `SmartAccessInvitationClient`) and a scanned/paired Togg BLE peripheral. Connects GATT strictly with `TRANSPORT_LE`, subscribes to feedback notifications, runs the chunked `SmartAccessSession` certificate/challenge handshake, and transmits an ECDSA-signed `CarCommand`. Applies state updates (`withSmartAccessStatus`) only when a newer monotonic `SignedStatus` frame confirms the command outcome.

## Why this shape

Reporting success on Classic Bluetooth (`ACTION_ACL_CONNECTED`), raw GATT characteristic writes, or unauthenticated `DigitalKey` URL parsing produces false lock/unlock confirmations without moving physical vehicle actuators, while enrolling a second owner key with `overwritePhoneRelation=true` would silently revoke the user's official Trumore digital key.

## Steps

1. Generate/load the hardware-backed EC P-256 key in `SmartAccessKeyStore` (`app/src/main/java/com/togg/companion/core/SmartAccessKeyStore.java:33, 37`) and obtain the 247-byte `SmartAccessCertificate` via owner `SmartAccessCertificateClient.fetch` / `createOwner` (`SmartAccessCertificateClient.java:77, 91` — halting on `OverwriteDetection` / `OWNER_PHONE_CONFLICT`) or guest `SmartAccessInvitationClient.accept` + `fetchCertificate` (`SmartAccessInvitationClient.java:42, 93`).
2. Scan and connect to the vehicle BLE target in `VehicleBleManager.scanForToggDevices` / `connectToVehicle` (`TRANSPORT_LE`), subscribing both `f0002413-...` (session/command) and `f0002415-...` (status `0x14`/`0x26`) before entering `TRANSPORT_READY`, where `tryAutoAuthenticateOnConnect` immediately launches authentication if a valid owner or offline guest (`getStoredSubject()`) certificate is cached.
3. Run `VehicleBleManager.authenticateSmartAccess` -> `SmartAccessSession.start`, routing `0x14` status requests/ACKs on `2415` and session/command frames on `2413`, recovering cleanly if SAM re-issues `REQUEST_USER_CERTIFICATE` `FIRST_PACK_WAITING` after a zero-length `PACK_COMPLETE` ACK, until `session.isReady()`.
4. Dispatch supported commands (`LOCK`, `UNLOCK`, `TRUNK*`, `EMOTOR_START`; `EMOTOR_STOP` is `ghost`/blocked) via `VehicleBleManager.sendCommand` -> `SmartAccessSession.sendCommand`, signing `(command, timestamp, challenge)` and verifying the returned `SignedStatus` signature and counter before overlaying lock, individual doors, individual open windows (`windowOpenFL/FR/RL/RR`), proximity gates, and `PowerState` via `VehicleTelemetry.withSmartAccessStatus`.

## If you change this

- **Hits:** [../objects/smart-access-ble/vehicle-ble-manager.md](../objects/smart-access-ble/vehicle-ble-manager.md), [../objects/smart-access-ble/smart-access-protocol-session.md](../objects/smart-access-ble/smart-access-protocol-session.md), [../objects/smart-access-ble/smart-access-credentials.md](../objects/smart-access-ble/smart-access-credentials.md), and callers in [../objects/surfaces-phone-wear/headless-actions.md](../objects/surfaces-phone-wear/headless-actions.md) & [wearable-sync.md](wearable-sync.md).
- **Does not hit:** [direct-route-transfer.md](direct-route-transfer.md) or [auth-and-telemetry-refresh.md](auth-and-telemetry-refresh.md) cloud `VehicleInfo` polling.

## Surfaces

| Surface | Role |
|---|---|
| `SmartAccessSetupDialog` & `MainActivity` | Interactive enrollment, diagnostics, and vehicle control buttons |
| `ToggActionActivity` & `ToggActionReceiver` | Headless shortcut/broadcast BLE command dispatch |
| `PhoneWearListenerService` | Executes watch-initiated BLE commands when phone session is ready |

## See

- Objects: [vehicle-ble-manager.md](../objects/smart-access-ble/vehicle-ble-manager.md), [smart-access-protocol-session.md](../objects/smart-access-ble/smart-access-protocol-session.md), [smart-access-credentials.md](../objects/smart-access-ble/smart-access-credentials.md)
- Source: [VehicleBleManager.java](../../app/src/main/java/com/togg/companion/core/VehicleBleManager.java)
