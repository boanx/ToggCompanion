---
type: process
status: verified
verified_at: 2026-12-25
verified_commit: v1.5.1
description: One-shot "Sürüş Aktif" / Car Bluetooth watch-mode sync job (8206/8207) and persisted SAF single-JSON odometer export (8204/8205)
consumes: [../objects/telemetry-cloud/tva-api-client.md, ../objects/telemetry-cloud/auth-and-local-storage.md]
produces: [../objects/navigation-integrations/abrp-sync.md, ../objects/navigation-integrations/odometer-saf-export.md, ../objects/surfaces-phone-wear/home-screen-widget.md]
---

# background-exports

Executes the two active background jobs on the phone: one-shot `"Sürüş Aktif"` watch-mode sync (`DriveWatchSyncJobService`, `JOB_ID = 8206` / delayed Bluetooth retry `8207`, while live ABRP telemetry uploads now run inside the Cloudflare Worker `backend/src/integrations/abrp-sender.ts`) and ≥15-minute Storage Access Framework single-JSON odometer writes (`OdometerExportJobService`, `8204`/`8205`).

## Input → Movement → Output

- **Drive-watch sync:** Triggered by toggling **"Sürüş Aktif"** (`DirectionsPage`, `TripHistoryActivity`, `MainActivity`, or `AbrpWidgetToggleReceiver`) or by an exact-MAC `ACL_CONNECTED`/`ACL_DISCONNECTED` broadcast in `CarBluetoothConnectionReceiver`. `DriveWatchSyncJobService` sends `POST /api/v1/drive-watch` via `TripBackendApiClient.setDriveWatchSync()`, persisting the returned `driveWatch` status and refreshing widgets.
- **Odometer SAF export:** Triggered by scheduling/running **Ayarlar → Kilometre paylaşımı** (`OdometerExportActivity`). Requests a fresh live `VehicleTelemetry` snapshot from `TvaApiClient.fetchTelemetry`, validates account/VIN scope, and overwrites the user-chosen SAF document URI with `{odometerKm, vehicleUpdatedAt, retrievedAt}` JSON.

## Why this shape

- Moving ABRP uploads (`https://api.iternio.com/1/tlm/send`) to Cloudflare Worker cron (`0006_cloud_abrp_and_drive_watch.sql`) eliminates phone foreground notifications, wake locks, and Android 15+ `dataSync` 6-hour limits.
- Bundling Google Drive OAuth secrets or full vehicle telemetry for odometer sharing would expand privacy/credential scope when Android SAF single-document URI permissions suffice.
- Using distinct `JobScheduler` IDs (`8203` widget refresh, `8204`/`8205` odometer export, `8206`/`8207` drive-watch sync and Bluetooth retry) prevents jobs from overwriting or cancelling each other.

## Steps

1. **Drive-watch / Cloud ABRP flow:** `AbrpWidgetToggleReceiver`, `MainActivity`, `DirectionsPage`, `TripHistoryActivity`, or `CarBluetoothConnectionReceiver` (strictly matching `storage.getCarBtWatchAddress()` with `BLUETOOTH_CONNECT` check) calls `DriveWatchSyncJobService.enqueue(context, active, source)` (`JOB_ID = 8206`, cancelling pending `8207` retry).
2. `DriveWatchSyncJobService` executes serially on a single-thread executor with generation gating, retries transient `IOException` once inline (and schedules delayed `RETRY_JOB_ID = 8207` for Bluetooth network handoff failures), calls `TripBackendApiClient.setDriveWatchSync()` (`POST /api/v1/drive-watch`), stores the returned `driveWatch` state in `SecureTokenStorage`, notifies active UI listeners, and calls `ToggAppWidgetProvider.updateAllWidgets()`. Separately, the Cloudflare Worker handles live ABRP uploads during cron polls (`maybePushSampleToAbrp` in `backend/src/integrations/abrp-sender.ts`).
3. **Odometer SAF loop:** `OdometerExportActivity` (`app/src/main/java/com/togg/companion/ui/OdometerExportActivity.java:18`) acquires persisted `ACTION_CREATE_DOCUMENT` write permission, saves config in `OdometerExportStore` (`app/src/main/java/com/togg/companion/data/OdometerExportStore.java:25`), and calls `OdometerExportJobService.schedule` (`SCHEDULED = 8204`) or `sendNow` (`MANUAL = 8205`) (`app/src/main/java/com/togg/companion/service/OdometerExportJobService.java:20, 36, 51`).
4. On trigger, `OdometerExportJobService` verifies `generation` and `OdometerExportStore.accountScope` (`OdometerExportStore.java:41`), fetches fresh telemetry, serializes via `OdometerExport.json` (`app/src/main/java/com/togg/companion/core/OdometerExport.java:12`), writes UTF-8 bytes to the SAF `ParcelFileDescriptor`, and schedules the next run (`OdometerExport.nextTime`, `:21`).

## If you change this

- **Hits:** [../objects/navigation-integrations/abrp-sync.md](../objects/navigation-integrations/abrp-sync.md), [../objects/navigation-integrations/odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md), [../objects/surfaces-phone-wear/home-screen-widget.md](../objects/surfaces-phone-wear/home-screen-widget.md), `backend/test/abrp-and-drive-watch.test.ts`, and `OdometerExportTest`.
- **Does not hit:** [direct-route-transfer.md](direct-route-transfer.md) or [wearable-sync.md](wearable-sync.md).

## Surfaces

| Surface | Role |
|---|---|
| `DirectionsPage`, `TripHistoryActivity`, `MainActivity`, `AbrpWidgetToggleReceiver`, `CarBluetoothConnectionReceiver` | Enqueues `DriveWatchSyncJobService` (`8206`) for `"Sürüş Aktif"` |
| `OdometerExportActivity` | Selects SAF document URI, schedule interval (≥15 min), and manual export (`8204`/`8205`) |

## See

- Objects: [abrp-sync.md](../objects/navigation-integrations/abrp-sync.md), [odometer-saf-export.md](../objects/navigation-integrations/odometer-saf-export.md)
- Source: [DriveWatchSyncJobService.java](../../app/src/main/java/com/togg/companion/service/DriveWatchSyncJobService.java), [OdometerExportJobService.java](../../app/src/main/java/com/togg/companion/service/OdometerExportJobService.java)
