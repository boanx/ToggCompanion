---
type: object
cluster: surfaces-phone-wear
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: wear/src/main/java/com/togg/companion/wear/MainActivity.java
description: Phone Wearable Data Layer bridge plus Galaxy Watch circular AMOLED app, Tile, and walk-to-car compass
---

# Wear OS Companion (`wearable/*` & `:wear` Module)

End-to-end smartwatch subsystem spanning the phone-side Google Wearable Data Layer bridge (`WearSyncManager`, `PhoneWearListenerService`) and the `:wear` Galaxy Watch module (`MainActivity`, `ToggTileService`, `WatchDataStore`, `WatchTelemetry`, `WatchWearableListenerService`).

## Why this shape

- Keeps Togg ID tokens and BLE keys strictly on the phone while projecting normalized telemetry (`WatchTelemetry`, preserving `-1` unknown charging kW and `0,0` unknown GPS) over Google Play Services Wearable Data Layer (`PutDataMapRequest` + `MessageClient`), requiring identical `applicationId` (`com.togg.companion`) and signing certificate on `:app` and `:wear`.

## Shape

- Phone side (`app/src/main/java/com/togg/companion/wearable/`):
  - `WearSyncManager` (`WearSyncManager.java:22`): pushes `syncTelemetry` (`:115`) and `syncDigitalKey` (`:63`) DataItems to connected watch nodes.
  - `PhoneWearListenerService` (`PhoneWearListenerService.java:24`, `app/src/main/AndroidManifest.xml:186`): handles watch messages (`onMessageReceived` `:28`) for live TVA telemetry refresh and BLE vehicle commands via `VehicleBleManager`.
- Watch side (`wear/src/main/java/com/togg/companion/wear/`):
  - `WatchWearableListenerService` (`WatchWearableListenerService.java:24`): receives DataItems (`onDataChanged` `:31`) and command replies (`onMessageReceived` `:105`), persisting to `WatchDataStore` (`WatchDataStore.java:15`) and refreshing `ToggTileService` (`ToggTileService.java:27`).
  - `WatchTelemetry` (`WatchTelemetry.java:15`): watch domain snapshot with relative age string (`:56`) and Haversine/bearing distance string (`:70`); never displays placeholder numbers before initial sync (`WatchDataStore.hasTelemetry` `:96`).
  - `wear/.../MainActivity` (`MainActivity.java:38`): circular AMOLED UI, haptic refresh request, GPS listener active strictly while visible (`onStop` unregisters), dynamic compass bearing, and one-tap Google Maps walk-to-car intent.

## Connected to

- **owns:** `WearSyncManager`, `PhoneWearListenerService`, and the entire `:wear` module (`wear/build.gradle.kts`, 5 Java classes, `wear/src/main/res/**`)
- **owned-by:** `:app` and `:wear` application manifests
- **joins:** [../telemetry-cloud/vehicle-telemetry.md](../telemetry-cloud/vehicle-telemetry.md), [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md), [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md), [../smart-access-ble/digital-key-gate.md](../smart-access-ble/digital-key-gate.md)
- **looks-like-but-is-not:** [home-screen-widget.md](home-screen-widget.md) (`ToggAppWidgetProvider` is the phone launcher `RemoteViews` widget; `ToggTileService` is a Wear OS ProtoLayout Tile)

## If you change this

- **Hits:** Both `WearSyncManager.java` (phone writer) and `WatchWearableListenerService.java` / `WatchTelemetry.java` / `ToggTileService.java` (watch readers) whenever a DataMap key or unit semantics (such as `chargingPowerKw = -1`) changes, plus requires rebuilding/installing **both** `:app` and `:wear` APKs with matching signatures.
- **Does not hit:** [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md) or [../navigation-integrations/odometer-saf-export.md](../navigation-integrations/odometer-saf-export.md) (phone-only background jobs).

## Surfaces

| Surface | Role |
|---|---|
| Galaxy Watch App (`wear/.../MainActivity`) | Displays HV/12V battery, tires, parked address/compass, refresh button, and walk-to-car action |
| Wear OS Tile (`ToggTileService`) | Quick-glance swipe tile on the watch face |
| Wearable Data Layer (`com.google.android.gms.wearable.DATA_CHANGED` / `MESSAGE_RECEIVED`) | Transport channel between `:app` and `:wear` |

## See

- Source: [MainActivity.java](../../../wear/src/main/java/com/togg/companion/wear/MainActivity.java)
- Reference: [setup-and-verification.md](../../../_shared/setup-and-verification.md)
