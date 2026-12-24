---
type: object
cluster: surfaces-phone-wear
universe: live
status: verified
verified_at: 2026-12-24
verified_commit: v1.5.0
entity: app/src/main/java/com/togg/companion/widget/ToggAppWidgetProvider.java
description: Resizable One UI home screen widget, VIN+coordinate-keyed map snapshot store, refresh job, and Sürüş Aktif toggle
---

# Home Screen Widget (`ToggAppWidgetProvider`, `WidgetMapSnapshotStore`, `WidgetRefreshJobService`, `AbrpWidgetToggleReceiver`)

Resizable Android home screen `AppWidgetProvider` rendering pure-black One UI telemetry cards, VIN+GPS-verified map thumbnails, expedited background refresh, and an inline **"Sürüş Aktif"** cloud watch-mode toggle.

## Why this shape

- `BroadcastReceiver.onReceive` cannot safely run network I/O under Android background limits, so manual widget refresh schedules an expedited `JobService` (`WidgetRefreshJobService`, `JOB_ID = 8203`) and toggling **"Sürüş Aktif"** schedules `DriveWatchSyncJobService` (`JOB_ID = 8206`).
- `WidgetMapSnapshotStore` binds the cached PNG header atomically to `(version, vin, lat, lon)` inside `widget_map_v2.bin` so a stale map from another vehicle or old park location is never shown.

## Shape

- `ToggAppWidgetProvider` (`app/src/main/java/com/togg/companion/widget/ToggAppWidgetProvider.java`): height/width-responsive `RemoteViews` (`res/layout/widget_togg.xml`), HV/12V color thresholds (`res/values/widget_colors.xml`), vehicle snapshot timestamp display, `"Sürüş Aktif · 1 dk"` / `"Sürüş Aktif"` pill state (opening `TripHistoryActivity` when cloud backend is unconfigured), and `updateAllWidgets`.
- `WidgetMapSnapshotStore` (`app/src/main/java/com/togg/companion/widget/WidgetMapSnapshotStore.java:8`): `AtomicFile` `widget_map_v2.bin` (`:11`), `matches` (`:12`), `save` (`:17`), and `load` (`:27`).
- `WidgetRefreshJobService` (`app/src/main/java/com/togg/companion/widget/WidgetRefreshJobService.java:20`): `JOB_ID = 8203` (`:21`), expedited `request` (`:26`), polls `TvaApiClient.fetchTelemetry`, updates SQLite + `WearSyncManager`, and redraws widgets.
- `AbrpWidgetToggleReceiver` (`app/src/main/java/com/togg/companion/widget/AbrpWidgetToggleReceiver.java`): optimistically toggles **"Sürüş Aktif"** (30-minute manual TTL) in `SecureTokenStorage` and enqueues `DriveWatchSyncJobService`.

## Connected to

- **owns:** `ToggAppWidgetProvider`, `WidgetMapSnapshotStore`, `WidgetRefreshJobService`, `AbrpWidgetToggleReceiver`, `res/layout/widget_togg.xml`, `res/xml/widget_togg_info.xml`
- **owned-by:** Android Launcher `AppWidgetManager` (`app/src/main/AndroidManifest.xml`)
- **joins:** [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md), [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md), [phone-dashboard.md](phone-dashboard.md)
- **looks-like-but-is-not:** `ToggTileService` in [wear-os-companion.md](wear-os-companion.md) (Wear OS ProtoLayout Tile on Galaxy Watch)

## If you change this

- **Hits:** `app/src/main/res/layout/widget_togg.xml`, [phone-dashboard.md](phone-dashboard.md) (`MainActivity` WebView Canvas snapshot writer), [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md), and `WidgetMapSnapshotStoreTest`.
- **Does not hit:** [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md) (widget does not open BLE GATT sessions).

## Surfaces

| Surface | Role |
|---|---|
| Android Home Screen (`AppWidgetManager`) | Displays SoC, range, charging state, tire status, vehicle timestamp, map thumbnail, and **Sürüş Aktif** toggle |
| `MainActivity` Map `WebView` | Writes `widget_map_v2.bin` via `WidgetMapSnapshotStore.save` |

## See

- Source: [ToggAppWidgetProvider.java](../../../app/src/main/java/com/togg/companion/widget/ToggAppWidgetProvider.java)
- Reference: [widget-one-ui.md](../../../_shared/features/widget-one-ui.md)
