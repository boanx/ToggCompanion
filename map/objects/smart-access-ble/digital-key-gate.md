---
type: object
cluster: smart-access-ble
universe: leftover
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/DigitalKeyManager.java
description: Legacy local key-metadata model and preference gate retained for UI and Wear sync compatibility
---

# DigitalKey & DigitalKeyManager (`leftover`)

Early local key-metadata model (`DigitalKey`) and preference manager (`DigitalKeyManager`) originally built to parse Trumore `KeySharing` URLs/JSON and gate UI controls before the real cryptographic `SmartAccess*` stack was recovered.

## Why this shape

- Kept as a **`leftover`** compatibility layer because `MainActivity`, `ToggActionActivity`, `ToggActionReceiver`, `WearSyncManager`, and `WatchDataStore.WatchDigitalKey` still read `DigitalKey` metadata (expiry, permissions summary, vehicle label) to display key status cards on phone and watch; `VehicleBleManager.getSmartAccessKeyMetadata()` bridges real `SmartAccessCertificate` metadata into a `DigitalKey` view object.
- **Critical boundary:** Parsing a URL into `DigitalKeyManager` does **not** provision an AndroidKeyStore key or authorize BLE vehicle commands.

## Shape

- `DigitalKey` (`app/src/main/java/com/togg/companion/core/DigitalKey.java:13`): serializable value object with expiry/validity (`:63-67`), permission labels (`:90`), JSON serialization (`:120-142`), and demo sample generator (`:163`).
- `DigitalKeyManager` (`app/src/main/java/com/togg/companion/core/DigitalKeyManager.java:22`): encrypted-preference persistence (`saveKey` `:87`, `getActiveKey` `:93`, `removeKey` `:110`) and URI/JSON text parsers (`parseFromInput` `:130`, `parseFromUri` `:194`).

## Connected to

- **owns:** `DigitalKey`, `DigitalKeyManager`
- **owned-by:** Legacy key-status consumers in phone UI and Wear sync
- **joins:** [vehicle-ble-manager.md](vehicle-ble-manager.md) (`getSmartAccessKeyMetadata` at `VehicleBleManager.java:205`), [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md) (`WearSyncManager.syncDigitalKey`)
- **looks-like-but-is-not:** [smart-access-credentials.md](smart-access-credentials.md) (`SmartAccessCertificate` + `SmartAccessKeyStore` + `SmartAccessInvitationClient`, which perform actual TVA server enrollment and ECDSA BLE signing)

## If you change this

- **Hits:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../surfaces-phone-wear/headless-actions.md](../surfaces-phone-wear/headless-actions.md), [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md), and `DigitalKeyTest`.
- **Does not hit:** [smart-access-protocol-session.md](smart-access-protocol-session.md) BLE cryptographic authentication (saving a `DigitalKey` never satisfies `SmartAccessSession.isReady()`).

## Surfaces

| Surface | Role |
|---|---|
| `MainActivity` & `WearSyncManager` | Reads key summary/validity and syncs `WatchDigitalKey` metadata to Wear OS |
| `ToggActionActivity` & `ToggActionReceiver` | Checks key presence alongside `VehicleBleManager` readiness |
| `DigitalKeyTest` | Unit tests for URI/JSON redemption parsing and expiry formatting |

## See

- Source: [DigitalKeyManager.java](../../../app/src/main/java/com/togg/companion/core/DigitalKeyManager.java)
- Reference: [smart-access-enrollment-research.md](../../../_shared/protocols/smart-access-enrollment-research.md)
