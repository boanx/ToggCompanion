---
type: object
cluster: surfaces-phone-wear
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/ui/ToggActionReceiver.java
description: Launcher shortcuts, togg://action deep links, and permission-guarded automation broadcasts for BLE and TVA climate actions
---

# Headless Actions (`ToggActionActivity`, `ToggActionReceiver`, `shortcuts.xml`)

Transparent shortcut/deep-link dispatcher (`ToggActionActivity`) and permission-guarded automation `BroadcastReceiver` (`ToggActionReceiver`) protected by `com.togg.companion.permission.CONTROL_VEHICLE`.

## Why this shape

- Allows launcher long-press shortcuts (`res/xml/shortcuts.xml`), `togg://action?cmd=...` deep links, and local automation tools holding `CONTROL_VEHICLE` to trigger verified BLE lock/unlock/trunk/e-Motor-start, TVA gRPC remote climate start/stop, cloud refresh, or walk-to-car navigation without opening the full dashboard.
- **Universe split (`live` vs. `ghost`):**
  - **`live`:** `ACTION_LOCK`, `ACTION_UNLOCK`, `ACTION_TRUNK_TOGGLE` (`trunk_open`/`trunk_close`), `ACTION_EMOTOR_TOGGLE` (start only), `ACTION_CLIMATE_START`, `ACTION_CLIMATE_STOP`, `ACTION_LOCATE`, `ACTION_REFRESH`. (`climate_start` and `climate_stop` are also included in `isProtectedVehicleCommand` so untrusted browsable `togg://` deep links cannot trigger HVAC).
  - **`ghost`:** `ACTION_DEFROST` (`HvacInfo` proto has no defrost field) and `ACTION_DRIVE_MODE_ECO/COMFORT/SPORT/NEXT` toast honest unsupported messages without mutating local or vehicle state.

## Shape

- `ToggActionActivity` (`app/src/main/java/com/togg/companion/ui/ToggActionActivity.java:26`, `AndroidManifest.xml:128-154`): handles `res/xml/shortcuts.xml` intents and `togg://action` URIs, forwarding BLE commands, TVA gRPC climate commands (`TvaClimateGrpcClient.sendCommand`), refresh, or verified-coordinate map navigation.
- `ToggActionReceiver` (`app/src/main/java/com/togg/companion/ui/ToggActionReceiver.java:24`, `AndroidManifest.xml:156-168`): uses `goAsync()` around both `VehicleBleManager.sendCommand` and `TvaClimateGrpcClient.sendCommand`, persists updated `VehicleTelemetry` into `TelemetryDatabaseHelper` + `SecureTokenStorage` + `ToggAppWidgetProvider` + `WearSyncManager`, and rejects `ghost` defrost/drive-mode actions.

## Connected to

- **owns:** `ToggActionActivity`, `ToggActionReceiver`, `app/src/main/res/xml/shortcuts.xml`
- **owned-by:** Android OS intent resolution (`com.togg.companion.permission.CONTROL_VEHICLE`)
- **joins:** [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md), [../telemetry-cloud/tva-climate-grpc-client.md](../telemetry-cloud/tva-climate-grpc-client.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md), [wear-os-companion.md](wear-os-companion.md)
- **looks-like-but-is-not:** `AbrpWidgetToggleReceiver` in [home-screen-widget.md](home-screen-widget.md) (internal widget-only broadcast receiver)

## If you change this

- **Hits:** `app/src/main/AndroidManifest.xml:5-8, 128-168`, `app/src/main/res/xml/shortcuts.xml`, and [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md).
- **Does not hit:** [../navigation-integrations/gez-route-bridge.md](../navigation-integrations/gez-route-bridge.md) (`ACTION_LOCATE` opens pedestrian navigation to the parked car's coordinates; it does not post a destination to the vehicle).

## Surfaces

| Surface | Role |
|---|---|
| Android App Shortcuts (`shortcuts.xml`) | Long-press app icon shortcuts into `ToggActionActivity` |
| External Automation / Deep Links (`togg://action`, `com.togg.companion.ACTION_*`) | Triggers `ToggActionActivity` or `ToggActionReceiver` (requires `CONTROL_VEHICLE`) |

## See

- Source: [ToggActionReceiver.java](../../../app/src/main/java/com/togg/companion/ui/ToggActionReceiver.java)
- Reference: [channels-and-invariants.md](../../../_shared/architecture/channels-and-invariants.md)
