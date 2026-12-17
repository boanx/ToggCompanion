---
type: object
cluster: navigation-integrations
universe: leftover
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/TrumoreBridge.java
description: Legacy deep-link launcher opening the official Trumore superapp for fallback actions
---

# TrumoreBridge (`leftover`)

Thin intent helper launching the official Trumore app (`com.togg.toggmobile`) or `superapp-api.channels.togg.cloud` URLs (`SmartDevice`, `SmartAccess`, `EvPlanner`).

## Why this shape

- Built before direct TVA Cloud route sharing and BLE Smart Access existed. Retained as **`leftover`** solely for explicit user "Open Trumore" fallback buttons in `MainActivity`; never used as an automatic silent fallback when direct BLE or TVA Cloud operations fail.

## Shape

- `TrumoreBridge` (`app/src/main/java/com/togg/companion/core/TrumoreBridge.java:14`):
  - Constants: `TRUMORE_PACKAGE = "com.togg.toggmobile"` (`:15`), `URI_SMART_DEVICE` (`:16`), `URI_SMART_ACCESS` (`:17`), `URI_EV_PLANNER` (`:18`).
  - Helpers: `isInstalled` (`:20`), `openSmartDevice` / `openSmartAccess` / `openDoorControl` / `openTrunkControl` / `openClimateControl` / `openEvPlanner` (`:28-50`), and `launchTrumoreApp` (`:52`).

## Connected to

- **owns:** `TrumoreBridge`
- **owned-by:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md)
- **joins:** External `com.togg.toggmobile` package via `Intent.ACTION_VIEW`
- **looks-like-but-is-not:** [gez-route-bridge.md](gez-route-bridge.md) (`GezRouteBridge` resolves Google Maps routes and dispatches directly to TVA Cloud) and [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md) (direct signed BLE GATT control)

## If you change this

- **Hits:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md) (`MainActivity.java:504, 1391`) and unused import in `ToggActionActivity.java:13`.
- **Does not hit:** Direct TVA Cloud route sharing or BLE Smart Access session execution.

## Surfaces

| Surface | Role |
|---|---|
| `MainActivity` | Explicit user action to open Trumore when installed |

## See

- Source: [TrumoreBridge.java](../../../app/src/main/java/com/togg/companion/core/TrumoreBridge.java)
- Reference: [channels-and-invariants.md](../../../_shared/architecture/channels-and-invariants.md)
