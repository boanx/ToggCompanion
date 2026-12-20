---
type: object
cluster: surfaces-phone-wear
universe: live
status: verified
verified_at: 2026-12-20
verified_commit: b2365f12
entity: app/src/main/java/com/togg/companion/ui/MainActivity.java
description: Streamlined 4-tab AMOLED visual phone UI, custom canvas views, HomeCardLayout ordering, WebView map capture, and masked AppLog
---

# Phone Dashboard (`MainActivity`, `HomeCardLayout`, `AppLog`)

Primary phone user interface (`MainActivity`), custom visual canvas components (`BatteryArcGaugeView`, `ClimateDialView`, `VehicleStatusVisualView`), persisted home-tab card layout model (`HomeCardLayout`), and PII-masking rotating diagnostic logger (`AppLog`).

## Why this shape

- Coordinates all three channels (TVA Cloud telemetry, BLE Smart Access controls, and Directions/route transfer) in one zero-dependency native Activity with a concise 4-tab consumer layout (`Araç`, `İklim`, `Sürüş`, `Harita`) and drill-down sub-views while keeping pure layout ordering (`HomeCardLayout`) and secret-redacted logging (`AppLog`) in standalone, unit-tested core helpers.
- Captures map snapshots strictly by drawing the attached/visible map `WebView` onto its own `Canvas` after `postVisualStateCallback` (never via window `PixelCopy`, which previously leaked other tabs into the home widget).

## Shape

- `MainActivity` (`app/src/main/java/com/togg/companion/ui/MainActivity.java`): 4-tab segmented dashboard (`Araç`, `İklim`, `Sürüş`, `Harita` with `page_directions` nested inside `Harita`), drill-down detail views (`battery`, `12v`, `tires`, `security`) with `"← Araç"` back pills, live/cached telemetry + gRPC climate status binding (`refreshClimateStatus`, `sendClimateCommand`, `setTargetTemperature` preserving live gRPC climate state across REST `VehicleInfo` refreshes), customizable quick actions (`lock`, `trunk`, `climate`, `route`, `locate` via long-press or Settings `showQuickActionsEditorDialog`), static launcher shortcuts (`shortcuts.xml`), consumer-simplified Security bindings (`updateSecurityTelemetryUi` hides BLE-only door/window rows when disconnected), Smart Access action dispatch (`executeDigitalKeyAction`), and embedded Google Maps `WebView` feeding `WidgetMapSnapshotStore`.
- Custom visual views: `BatteryArcGaugeView` (240° glowing SoC arc gauge & range), `ClimateDialView` (interactive `16.0–30.0°C` circular thermostat dial with `0.5°C` snap), and `VehicleStatusVisualView` (top-down Fastback silhouette with 4 tire PSI badges, roof lock state, and amber door/trunk/window highlights).
- Restyled dark-glass secondary surfaces: grouped `dialog_settings.xml` (incl. `btn_settings_open_trumore`), compact `DirectionsPage`, pill-toggled `SmartAccessSetupDialog`, dark `VehicleRouteDialog`, and `OdometerExportActivity`.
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
