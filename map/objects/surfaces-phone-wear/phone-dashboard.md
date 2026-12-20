---
type: object
cluster: surfaces-phone-wear
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/ui/MainActivity.java
description: Primary AMOLED phone UI, persisted HomeCardLayout ordering, WebView map capture, and masked AppLog
---

# Phone Dashboard (`MainActivity`, `HomeCardLayout`, `AppLog`)

Primary phone user interface (`MainActivity`), persisted home-tab card layout model (`HomeCardLayout`), and PII-masking rotating diagnostic logger (`AppLog`).

## Why this shape

- Coordinates all three channels (TVA Cloud telemetry, BLE Smart Access controls, and Directions/route transfer) in one zero-dependency native Activity while keeping pure layout ordering (`HomeCardLayout`) and secret-redacted logging (`AppLog`) in standalone, unit-tested core helpers.
- Captures map snapshots strictly by drawing the attached/visible map `WebView` onto its own `Canvas` after `postVisualStateCallback` (never via window `PixelCopy`, which previously leaked other tabs into the home widget).

## Shape

- `MainActivity` (`app/src/main/java/com/togg/companion/ui/MainActivity.java`): 9-tab dashboard (`selectTab` — Home, Battery, 12V, Tires, Climate `TAB_CLIMATE`, Security `TAB_SECURITY`, Drive/Trips, Location, Directions via `DirectionsPage`), live/cached telemetry + gRPC climate status binding (`refreshClimateStatus`, `sendClimateCommand`, preserving live gRPC climate state across REST `VehicleInfo` refreshes), customizable quick actions (`lock`, `trunk`, `climate`, `route`, `locate` via long-press or Settings `showQuickActionsEditorDialog`), static launcher shortcuts (`shortcuts.xml`: Lock, Unlock, Climate Start, Locate), per-window/per-door/BLE-capability & cloud-warning Security bindings (`updateSecurityTelemetryUi` + home alert banner), Smart Access action dispatch (`executeDigitalKeyAction`), and embedded Google Maps `WebView` feeding `WidgetMapSnapshotStore`.
- `HomeCardLayout` (`app/src/main/java/com/togg/companion/core/HomeCardLayout.java`): normalizes saved card order (`order`), visibility migration (`upgradeVisible`, v3 adds `climate`), full-width cards (`location`, `odometer`, `abrp`), and 2-column row packing (`rows`).
- `AppLog` (`app/src/main/java/com/togg/companion/core/AppLog.java`): rotating internal log (`event`, `share` via `FileProvider`) masking Bearer tokens, URLs, emails, UUIDs, VINs, hex keys, and coordinate pairs.

## Connected to

- **owns:** `MainActivity`, `HomeCardLayout`, `AppLog`, `res/layout/activity_main.xml`, `res/layout/dialog_settings.xml`
- **owned-by:** Android launcher entry (`app/src/main/AndroidManifest.xml:40`)
- **joins:** [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md), [../telemetry-cloud/tva-climate-grpc-client.md](../telemetry-cloud/tva-climate-grpc-client.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md), [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md), [../navigation-integrations/gez-route-bridge.md](../navigation-integrations/gez-route-bridge.md), [../navigation-integrations/trip-efficiency-backend.md](../navigation-integrations/trip-efficiency-backend.md), [home-screen-widget.md](home-screen-widget.md), [wear-os-companion.md](wear-os-companion.md)
- **looks-like-but-is-not:** `wear/.../MainActivity` in [wear-os-companion.md](wear-os-companion.md) (watch-only circular UI reading Data Layer state)

## If you change this

- **Hits:** `app/src/main/res/layout/activity_main.xml`, [home-screen-widget.md](home-screen-widget.md) (`ToggAppWidgetProvider.updateAllWidgets` & `WidgetMapSnapshotStore.save`), [wear-os-companion.md](wear-os-companion.md) (`WearSyncManager.syncTelemetry`), `HomeCardLayoutTest`, and `AppLogTest`.
- **Does not hit:** Background `OdometerExportJobService` execution when the UI is closed.

## Surfaces

| Surface | Role |
|---|---|
| Phone User (Launcher / Share Sheet) | Views telemetry, reorders cards, runs Smart Access commands, sends routes, shares masked logs |
| `FileProvider` (`res/xml/log_paths.xml`) | Exports masked `AppLog` files when user taps **Uygulama günlüğünü paylaş** |

## See

- Source: [MainActivity.java](../../../app/src/main/java/com/togg/companion/ui/MainActivity.java)
- Reference: [home-layout-and-odometer.md](../../../_shared/features/home-layout-and-odometer.md)
