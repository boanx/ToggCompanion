# `effects` — Change-Impact Index

Open the cards listed for your edit **before** touching source code. Each linked card owns its exact first-order **Hits / Does not hit** waterfall; do not duplicate waterfalls here.

## Outward: "I am changing X — which cards do I open?"

| Planned change | Primary object cards | Process cards to check |
|---|---|---|
| **Charging status / kW, battery SoC/temp/cycles, 12V, tires, warnings, drive mode, trip duration, or odometer parsing** | [vehicle-telemetry.md](../objects/telemetry-cloud/vehicle-telemetry.md), [telemetry-parser.md](../objects/telemetry-cloud/telemetry-parser.md) | [auth-and-telemetry-refresh.md](../processes/auth-and-telemetry-refresh.md), [background-exports.md](../processes/background-exports.md), [wearable-sync.md](../processes/wearable-sync.md) |
| **Remote climate HVAC status or start/stop/temperature gRPC control (`tva-api.togg.cloud:9443`)** | [tva-climate-grpc-client.md](../objects/telemetry-cloud/tva-climate-grpc-client.md), [phone-dashboard.md](../objects/surfaces-phone-wear/phone-dashboard.md), [headless-actions.md](../objects/surfaces-phone-wear/headless-actions.md) | [auth-and-telemetry-refresh.md](../processes/auth-and-telemetry-refresh.md) |
| **Togg ID login, token refresh, 401 handling, SQLite schema, or encrypted preferences** | [auth-and-local-storage.md](../objects/telemetry-cloud/auth-and-local-storage.md), [tva-api-client.md](../objects/telemetry-cloud/tva-api-client.md) | [auth-and-telemetry-refresh.md](../processes/auth-and-telemetry-refresh.md) |
| **BLE discovery, GATT connection, Smart Access certificates, guest invitations, or lock/trunk/e-Motor commands** | [vehicle-ble-manager.md](../objects/smart-access-ble/vehicle-ble-manager.md), [smart-access-protocol-session.md](../objects/smart-access-ble/smart-access-protocol-session.md), [smart-access-credentials.md](../objects/smart-access-ble/smart-access-credentials.md) | [ble-smart-access-command.md](../processes/ble-smart-access-command.md) |
| **Legacy key card display or key-sharing URL parsing (`leftover`)** | [digital-key-gate.md](../objects/smart-access-ble/digital-key-gate.md) | [wearable-sync.md](../processes/wearable-sync.md) |
| **Google Maps link parsing or sending a destination/route to the car** | [gez-route-bridge.md](../objects/navigation-integrations/gez-route-bridge.md), [tva-api-client.md](../objects/telemetry-cloud/tva-api-client.md) | [direct-route-transfer.md](../processes/direct-route-transfer.md) |
| **Cloud ABRP live sync or "Sürüş Aktif" / Car Bluetooth 1-minute watch** | [abrp-sync.md](../objects/navigation-integrations/abrp-sync.md), [home-screen-widget.md](../objects/surfaces-phone-wear/home-screen-widget.md) | [background-exports.md](../processes/background-exports.md) |
| **Google Drive / SAF odometer JSON scheduled export** | [odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md) | [background-exports.md](../processes/background-exports.md) |
| **Trip History & Efficiency Worker/D1 poller, consumption model, web dashboard, or Android read-only trip viewer** | [trip-efficiency-backend.md](../objects/navigation-integrations/trip-efficiency-backend.md), [phone-dashboard.md](../objects/surfaces-phone-wear/phone-dashboard.md) | — (independent Worker Cron + read-only HTTP GET) |
| **Phone dashboard tabs, card order, map WebView, or masked log export** | [phone-dashboard.md](../objects/surfaces-phone-wear/phone-dashboard.md) | [auth-and-telemetry-refresh.md](../processes/auth-and-telemetry-refresh.md) |
| **One UI home screen widget layout, colors, refresh job, or map thumbnail** | [home-screen-widget.md](../objects/surfaces-phone-wear/home-screen-widget.md), [phone-dashboard.md](../objects/surfaces-phone-wear/phone-dashboard.md) | [auth-and-telemetry-refresh.md](../processes/auth-and-telemetry-refresh.md) |
| **App shortcuts, `togg://action` deep links, or automation broadcasts** | [headless-actions.md](../objects/surfaces-phone-wear/headless-actions.md) | [ble-smart-access-command.md](../processes/ble-smart-access-command.md) |
| **Samsung Galaxy Watch UI, Wear OS Tile, compass, or phone↔watch sync** | [wear-os-companion.md](../objects/surfaces-phone-wear/wear-os-companion.md) | [wearable-sync.md](../processes/wearable-sync.md) |

## Inward: External callers & OS contracts pointing INTO the tree

Nothing inside Java imports references these external callers; breaking their names, IDs, or schemas causes silent runtime regressions on user devices:

| External caller / contract | Entry target in tree | Card |
|---|---|---|
| Android Share Sheet (`Intent.ACTION_SEND` `text/plain`, `geo:`, Google Maps URLs) | `MainActivity` (`AndroidManifest.xml:40-126`) → `VehicleRouteDialog` | [gez-route-bridge.md](../objects/navigation-integrations/gez-route-bridge.md) |
| Launcher Shortcuts & Automation (`com.togg.companion.ACTION_*`, `togg://action?cmd=...`, permission `CONTROL_VEHICLE`) | `ToggActionActivity` & `ToggActionReceiver` (`AndroidManifest.xml:5-8, 128-168`, `res/xml/shortcuts.xml`) | [headless-actions.md](../objects/surfaces-phone-wear/headless-actions.md) |
| Bluetooth ACL Connected / Disconnected Broadcasts (`android.bluetooth.device.action.ACL_CONNECTED`, `ACL_DISCONNECTED`) | `CarBluetoothConnectionReceiver` → `DriveWatchSyncJobService` (`JOB_ID = 8206` / retry `8207`) | [abrp-sync.md](../objects/navigation-integrations/abrp-sync.md) |
| Launcher `AppWidgetManager` & Refresh Broadcast (`com.togg.companion.widget.REFRESH`, `JOB_ID = 8203`) | `ToggAppWidgetProvider`, `WidgetRefreshJobService`, `AbrpWidgetToggleReceiver` (`AndroidManifest.xml:170-177, 207-209`) | [home-screen-widget.md](../objects/surfaces-phone-wear/home-screen-widget.md) |
| Persisted Android `JobScheduler` IDs (`8203` widget refresh, `8204` scheduled / `8205` manual odometer export, `8206` drive-watch sync / `8207` Bluetooth retry; `8201`/`8202` retired & cancelled) | `WidgetRefreshJobService`, `OdometerExportJobService`, `DriveWatchSyncJobService`, `BootCompletedReceiver` | [odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md), [abrp-sync.md](../objects/navigation-integrations/abrp-sync.md) |
| Persisted SAF Document URI & External Readers (`{odometerKm, vehicleUpdatedAt, retrievedAt}`) | `OdometerExportStore` & `OdometerExport.json` | [odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md) |
| Wearable Data Layer (`com.togg.companion` package + matching signing key across `:app` and `:wear`) | `PhoneWearListenerService` ↔ `WatchWearableListenerService` | [wear-os-companion.md](../objects/surfaces-phone-wear/wear-os-companion.md) |
| `FileProvider` (`com.togg.companion.fileprovider`, `res/xml/log_paths.xml`) | `AppLog.share` | [phone-dashboard.md](../objects/surfaces-phone-wear/phone-dashboard.md) |
