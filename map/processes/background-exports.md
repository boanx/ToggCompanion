---
type: process
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
description: User-toggled 1-min ABRP foreground telemetry push and persisted SAF single-JSON odometer export
consumes: [../objects/telemetry-cloud/tva-api-client.md, ../objects/telemetry-cloud/auth-and-local-storage.md]
produces: [../objects/navigation-integrations/abrp-sync.md, ../objects/navigation-integrations/odometer-saf-export.md, ../objects/surfaces-phone-wear/home-screen-widget.md]
---

# background-exports

Executes the two outbound telemetry export loops on the phone: 1-minute live ABRP battery/consumption sync (`AbrpSyncService`) and ≥15-minute Storage Access Framework single-JSON odometer writes (`OdometerExportJobService`).

## Input → Movement → Output

Triggered either by toggling ABRP sync (`DirectionsPage` / `AbrpWidgetToggleReceiver`) or by scheduling/running **Ayarlar → Kilometre paylaşımı** (`OdometerExportActivity`). Each cycle requests a fresh live `VehicleTelemetry` snapshot from `TvaApiClient.fetchTelemetry` and validates account/VIN scope before writing outbound data. ABRP receives live SoC, power, and positive `myTrip.avgConsumption` over HTTPS, while the user-chosen SAF document URI is overwritten with `{odometerKm, vehicleUpdatedAt, retrievedAt}` JSON.

## Why this shape

Pushing cached or demo telemetry to ABRP corrupts live trip state, and bundling Google Drive OAuth secrets or full vehicle telemetry for odometer sharing would expand privacy/credential scope when Android SAF single-document URI permissions suffice.

## Steps

1. **ABRP loop:** `AbrpSyncService.start` (`app/src/main/java/com/togg/companion/service/AbrpSyncService.java:40`) cancels legacy jobs `8201`/`8202` (`:36`), posts a `dataSync` foreground notification with a 6-hour cap, and ticks every 60 seconds into `AbrpSyncEngine.send` (`app/src/main/java/com/togg/companion/service/AbrpSyncEngine.java:17`).
2. `AbrpSyncEngine` calls `TvaApiClient.fetchTelemetry` (`TvaApiClient.java:439`), requires `isLive` + real VIN, builds payload in `AbrpClient.buildTlmJson` (`app/src/main/java/com/togg/companion/data/remote/AbrpClient.java:19` using `myTrip.avgConsumption` only), posts to `https://api.iternio.com/1/tlm/send` (`:15`), updates `SecureTokenStorage.setAbrpLastSync` (`SecureTokenStorage.java:110`), and refreshes widget pills (`ToggAppWidgetProvider.updateAllWidgets`).
3. **Odometer SAF loop:** `OdometerExportActivity` (`app/src/main/java/com/togg/companion/ui/OdometerExportActivity.java:18`) acquires persisted `ACTION_CREATE_DOCUMENT` write permission, saves config in `OdometerExportStore` (`app/src/main/java/com/togg/companion/data/OdometerExportStore.java:25`), and calls `OdometerExportJobService.schedule` (`JOB_ID = 8204`) or `sendNow` (`JOB_ID = 8205`) (`app/src/main/java/com/togg/companion/service/OdometerExportJobService.java:20, 36, 51`).
4. On trigger, `OdometerExportJobService` verifies `generation` and `OdometerExportStore.accountScope` (`OdometerExportStore.java:41`), fetches fresh telemetry, serializes via `OdometerExport.json` (`app/src/main/java/com/togg/companion/core/OdometerExport.java:12`), writes UTF-8 bytes to the SAF `ParcelFileDescriptor`, and schedules the next run (`OdometerExport.nextTime`, `:21`).

## If you change this

- **Hits:** [../objects/navigation-integrations/abrp-sync.md](../objects/navigation-integrations/abrp-sync.md), [../objects/navigation-integrations/odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md), [../objects/surfaces-phone-wear/home-screen-widget.md](../objects/surfaces-phone-wear/home-screen-widget.md), `AbrpClientTest`, and `OdometerExportTest`.
- **Does not hit:** [direct-route-transfer.md](direct-route-transfer.md) or [wearable-sync.md](wearable-sync.md).

## Surfaces

| Surface | Role |
|---|---|
| `DirectionsPage` & `AbrpWidgetToggleReceiver` | Starts/stops `AbrpSyncService` |
| `OdometerExportActivity` | Selects SAF document URI, schedule interval (≥15 min), and manual export |

## See

- Objects: [abrp-sync.md](../objects/navigation-integrations/abrp-sync.md), [odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md)
- Source: [AbrpSyncEngine.java](../../app/src/main/java/com/togg/companion/service/AbrpSyncEngine.java)
