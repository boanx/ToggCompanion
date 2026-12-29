---
type: object
cluster: smart-access-ble
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/VehicleBleManager.java
description: Singleton BLE GATT manager, Smart Access session orchestrator, and setup dialog
---

# VehicleBleManager (`SmartAccessSetupDialog`)

Singleton Bluetooth LE GATT transport and command gate (`VehicleBleManager`) paired with the interactive enrollment/diagnostics UI (`SmartAccessSetupDialog`, product name: **Smart Access / BLE Araç Kontrolü**).

## Why this shape

- Enforces the hard boundary between **GATT transport readiness** (`isGattReady()` — `TRANSPORT_LE`, service `f0002412-...`, command char `f0002413-...`, feedback char `f0002415-...`, CCCD subscription) and **command authorization** (`isCommandReady()` — valid certificate + active signed `SmartAccessSession`), preventing Classic Bluetooth A2DP/HFP (`ACTION_ACL_CONNECTED`) or unauthenticated GATT writes from being reported as vehicle control.

## Shape

- `VehicleBleManager` (`app/src/main/java/com/togg/companion/core/VehicleBleManager.java:44`):
  - GATT UUIDs & Dual-Channel Routing: `UUID_SERVICE_SMART_ACCESS` (`f0002412-0451-4000-b000-000000000000`), `UUID_CHAR_COMMAND` (`f0002413-...`, session & command frames `0x10..0x13`, `0x21..0x23`, `0x27`), and `UUID_CHAR_FEEDBACK` (`f0002415-...`, status `0x14` `REQUEST_SAM_APP_STATUS` writes/ACKs and `0x26` `SAM_APP_STATUS_MSG` notifications, suppressing duplicate non-status echoes when both channels notify).
  - `VehicleCommand`: `LOCK`, `UNLOCK`, `TRUNK`, `TRUNK_OPEN`, `TRUNK_CLOSE`, `EMOTOR_START` (`live`), plus `EMOTOR_STOP` (**`ghost`** — blocked pending verified READY→accessory evidence).
  - Discovery, auto-auth & connection: `scanForToggDevices` (prioritizes advertised Smart Access service UUID / `My T-SAS` evidence, tracks and stops active scanner via `stopActiveScan`), `connectToVehicle` (`TRANSPORT_LE`, waits for any closing GATT plus `POST_CLOSE_CONNECT_SETTLE_MS = 200L` before opening a new connection), two-phase asynchronous `disconnect` (disables local notifications, calls `disconnect()`, waits for `STATE_DISCONNECTED` or `GATT_CLOSE_FALLBACK_MS = 750L` before `close()`), `releaseIfUnauthenticated` (called from `MainActivity.onStop`), `tryAutoAuthenticateOnConnect` (immediately starts handshake upon `TRANSPORT_READY` when a valid owner or offline guest certificate is cached), `authenticateSmartAccess`, fast `CONCURRENT_BLE_SESSION` failure when `ch=2415` streams `>= 4` unauthenticated `0x26` frames for `>= 2.5s` with zero `ch=2413` responses (e.g., Trumore holding the active SAM session), and `sendCommand`.
- `SmartAccessSetupDialog` (`app/src/main/java/com/togg/companion/ui/SmartAccessSetupDialog.java:23`): owner certificate check, explanation of AndroidKeyStore hardware UID isolation (why Trumore master keys cannot be copied across apps/phones under the same username without `OWNER_PHONE_CONFLICT`), separate guest OAuth login, invitation `sessionDetail` preview/accept, and BLE diagnostics display.

## Connected to

- **owns:** `VehicleBleManager`, `SmartAccessSetupDialog`
- **owned-by:** App process singleton (`VehicleBleManager.getInstance`)
- **joins:** [smart-access-protocol-session.md](smart-access-protocol-session.md), [smart-access-credentials.md](smart-access-credentials.md), [digital-key-gate.md](digital-key-gate.md), [../telemetry-cloud/vehicle-telemetry.md](../telemetry-cloud/vehicle-telemetry.md)
- **looks-like-but-is-not:** [../navigation-integrations/trumore-bridge.md](../navigation-integrations/trumore-bridge.md) (opens external Trumore app; holds no BLE keys) and [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md) (cloud eSIM HTTP, not local BLE)

## If you change this

- **Hits:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../surfaces-phone-wear/headless-actions.md](../surfaces-phone-wear/headless-actions.md) (`ToggActionActivity` / `ToggActionReceiver`), [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md) (`PhoneWearListenerService` watch commands), and `VehicleBleManagerTest`.
- **Does not hit:** [../navigation-integrations/gez-route-bridge.md](../navigation-integrations/gez-route-bridge.md) (navigation destinations never travel over BLE GATT).

## Surfaces

| Surface | Role |
|---|---|
| `MainActivity` & `SmartAccessSetupDialog` | Drives BLE scan/connect, guest/owner certificate setup, and lock/trunk/e-Motor buttons |
| `ToggActionActivity` & `ToggActionReceiver` | Dispatches shortcut, intent, and `togg://action` BLE commands |
| `PhoneWearListenerService` | Relays Galaxy Watch lock/unlock/trunk requests into `VehicleBleManager.sendCommand` |

## See

- Source: [VehicleBleManager.java](../../../app/src/main/java/com/togg/companion/core/VehicleBleManager.java)
- Reference: [smart-access-implementation.md](../../../_shared/protocols/smart-access-implementation.md)
