---
type: process
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
description: Bidirectional Google Wearable Data Layer telemetry/key sync and watch-to-phone refresh/command relay
consumes: [../objects/telemetry-cloud/vehicle-telemetry.md, ../objects/smart-access-ble/vehicle-ble-manager.md]
produces: [../objects/surfaces-phone-wear/wear-os-companion.md]
---

# wearable-sync

Synchronizes normalized vehicle telemetry and key metadata from `:app` to `:wear` over the Google Wearable Data Layer and relays watch refresh or BLE command taps back to the phone.

## Input → Movement → Output

Starts whenever the phone receives updated `VehicleTelemetry` (from `MainActivity`, `WidgetRefreshJobService`, `ToggActionReceiver`, or BLE feedback) or when the watch sends a Data Layer `MessageEvent`. `WearSyncManager` publishes a `DataMap` to connected Wear nodes; `WatchWearableListenerService` persists it into `WatchDataStore`, notifies the visible watch `MainActivity`, and triggers a `ToggTileService` redraw. Reverse watch messages hit `PhoneWearListenerService`, which executes `TvaApiClient.fetchTelemetry` or `VehicleBleManager.sendCommand` on the phone and syncs the verified result back.

## Why this shape

Keeping OAuth tokens and BLE cryptographic keys off the watch avoids duplicate login UX and `OverwriteDetection` key conflicts while guaranteeing the watch Tile and app stay consistent with the phone's single verified telemetry store.

## Steps

1. Phone calls `WearSyncManager.syncTelemetry` (`app/src/main/java/com/togg/companion/wearable/WearSyncManager.java:115`) or `syncDigitalKey` (`:63`), writing normalized values (preserving `chargingPowerKw = -1` when unknown and `0,0` when GPS is absent) to Wearable `DataClient`.
2. Watch receives the update in `WatchWearableListenerService.onDataChanged` (`wear/src/main/java/com/togg/companion/wear/WatchWearableListenerService.java:31`), saves `WatchTelemetry` via `WatchDataStore.saveTelemetry` (`wear/src/main/java/com/togg/companion/wear/WatchDataStore.java:48`), notifies active UI listeners, and calls `ToggTileService.requestTileUpdate` (`wear/src/main/java/com/togg/companion/wear/ToggTileService.java:30`).
3. When the watch user taps Sync or a vehicle action in `wear/.../MainActivity` (`wear/src/main/java/com/togg/companion/wear/MainActivity.java:38`), `MessageClient` delivers the path to `PhoneWearListenerService.onMessageReceived` (`app/src/main/java/com/togg/companion/wearable/PhoneWearListenerService.java:28`), which invokes `TvaApiClient.fetchTelemetry` or `VehicleBleManager.sendCommand` and replies with fresh synced state.
4. While visible, `wear/.../MainActivity` listens to watch GPS (`onLocationChanged` `:416`), computes distance/compass bearing to parked coordinates via `WatchTelemetry.calculateDistanceString` (`WatchTelemetry.java:70`), and unregisters GPS on `onStop`.

## If you change this

- **Hits:** [../objects/surfaces-phone-wear/wear-os-companion.md](../objects/surfaces-phone-wear/wear-os-companion.md) on **both** `:app` and `:wear` sides (`WearSyncManager` ↔ `WatchWearableListenerService`), requiring both APKs to be packaged with the same `com.togg.companion` application ID and signing key.
- **Does not hit:** [../objects/surfaces-phone-wear/home-screen-widget.md](../objects/surfaces-phone-wear/home-screen-widget.md) (`ToggAppWidgetProvider` is phone-local).

## Surfaces

| Surface | Role |
|---|---|
| Galaxy Watch App & Tile (`:wear`) | Reads `WatchDataStore`, displays circular AMOLED cards, requests live sync |
| Phone Wearable Services (`:app`) | Publishes DataItems and executes cloud/BLE actions on behalf of the watch |

## See

- Objects: [wear-os-companion.md](../objects/surfaces-phone-wear/wear-os-companion.md), [vehicle-telemetry.md](../objects/telemetry-cloud/vehicle-telemetry.md), [vehicle-ble-manager.md](../objects/smart-access-ble/vehicle-ble-manager.md)
- Source: [WearSyncManager.java](../../app/src/main/java/com/togg/companion/wearable/WearSyncManager.java)
