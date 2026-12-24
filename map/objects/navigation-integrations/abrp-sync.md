---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-24
verified_commit: v1.5.0
entity: backend/src/integrations/abrp-sender.ts
description: Cloud Cloudflare Worker ABRP live telemetry push (replacing retired phone foreground service) plus Sürüş Aktif / Car Bluetooth 1-minute watch triggers
---

# Cloud ABRP Live Sync (`abrp-sender.ts`) & "Sürüş Aktif" Watch Mode

Cloud-hosted ABRP telemetry upload module (`backend/src/integrations/abrp-sender.ts`) executed inside the existing Cloudflare Worker cron tick (`0006_cloud_abrp_and_drive_watch.sql`), paired with Android's `"Sürüş Aktif"` watch-mode triggers (`DriveWatchSyncJobService`, `CarBluetoothConnectionReceiver`) that replaced the retired phone foreground service.

## Why this shape

- Migrates ABRP pushes (`https://api.iternio.com/1/tlm/send`) off the phone to the Cloudflare Worker so uploads work without phone battery drain, foreground notifications, or Android 15+ `dataSync` 6-hour quotas (`AbrpSyncService`, `AbrpSyncEngine`, `AbrpClient`, `AbrpActivity`, and `AbrpClientTest` were deleted, and `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` / `WAKE_LOCK` permissions were removed from `AndroidManifest.xml`).
- Reuses the Worker's single `* * * * *` Cron Trigger and existing fresh `VehicleInfo` poll sample; `fast_poll_until_ms` (`"Sürüş Aktif"` manual 30-minute TTL or explicit paired Car Bluetooth 45-minute TTL) **only** lowers non-driving poll interval from 5 minutes to 1 minute and never records `driving_state = 'DRIVING'` unless the odometer advances.

## Shape

- `backend/migrations/0006_cloud_abrp_and_drive_watch.sql`: adds `fast_poll_until_ms` / `fast_poll_source` to `poller_state` and creates singleton `abrp_config` (`id=1`, `enabled`, `token`, `capacity_kwh`, `last_sent_vehicle_measured_at_ms`, `last_sent_at_ms`, `last_status`, `last_error`, `updated_at_ms`).
- `backend/src/integrations/abrp-sender.ts`: `buildAbrpTlmPayload()` (omits `0`/`null` odometer, uses strictly `tripCounters.myTrip` `consumption`, computes `soe`, sets negative charging `power`, safely omits `ext_temp`), `maskAbrpToken()`, `inspectAbrpStatus()`, `saveAbrpConfig()`, `clearAbrpConfig()`, and `maybePushSampleToAbrp()` (`redirect: 'manual'`, 5s timeout, 64 KiB cap, `vehicleMeasuredAtMs` dedup, `force` option, error isolation into `last_error`).
- `backend/src/index.ts`: authenticated `POST /api/v1/drive-watch` (15s cooldown before immediate poll), `POST`/`DELETE /api/v1/abrp`, and `POST /api/v1/abrp/send-now` (polls first if stale/missing, then pushes with `force: true`); `GET /api/v1/trips` (`status`) and `GET /api/v1/status` include `driveWatch` and `abrp`.
- `DriveWatchSyncJobService` (`app/src/main/java/com/togg/companion/service/DriveWatchSyncJobService.java`, `JOB_ID = 8206`) & `CarBluetoothConnectionReceiver` (`.../service/CarBluetoothConnectionReceiver.java`): exact paired-device `MAC` address matching (`storage.getCarBtWatchAddress()`, `BLUETOOTH_CONNECT` check, zero heuristic name matching) on `ACL_CONNECTED` / `ACL_DISCONNECTED`; syncs watch toggle with the Worker via `TripBackendApiClient.setDriveWatchSync()`.

## Connected to

- **owns:** `backend/src/integrations/abrp-sender.ts`, `backend/test/abrp-and-drive-watch.test.ts`, `DriveWatchSyncJobService`, `CarBluetoothConnectionReceiver`
- **owned-by:** Cloudflare Cron/HTTP runtime and user controls in `DirectionsPage`, `TripHistoryActivity`, `MainActivity`, `AbrpWidgetToggleReceiver`, and `backend/public/index.html`
- **joins:** [trip-efficiency-backend.md](trip-efficiency-backend.md), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md)
- **looks-like-but-is-not:** [gez-route-bridge.md](gez-route-bridge.md) (cloud ABRP only **uploads** telemetry to Iternio; it never pulls ABRP routes back into the vehicle)

## If you change this

- **Hits:** [trip-efficiency-backend.md](trip-efficiency-backend.md), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md), `DirectionsPage`, `TripHistoryActivity`, `MainActivity`, `TripBackendApiClient`, `TripEfficiencyRecord`, `backend/public/app.js`, and `backend/test/abrp-and-drive-watch.test.ts`.
- **Does not hit:** `TvaApiClient` or `TvaClimateGrpcClient` (phone no longer runs background ABRP polling).

## Surfaces

| Surface | Role |
|---|---|
| `DirectionsPage` (**Harita** tab) | Two cards: **Sürüş Aktif** (toggle + explicit **Araç Bluetooth Cihazı Seç** paired MAC picker) and **Bulut ABRP Eşitleme** (cloud toggle, **Şimdi Gönder**, **ABRP Ayarı**, **ABRP Uygulamasını Aç**) |
| `MainActivity` & `TripHistoryActivity` | One-tap **Sürüş Aktif** card, quick action (`drive_active`), and toolbar button synced with `driveWatch`/`abrp` status |
| `AbrpWidgetToggleReceiver` & Widget | Optimistically toggles **Sürüş Aktif** (30-min manual TTL) via `DriveWatchSyncJobService` |
| Web Dashboard (`backend/public/index.html`) | `#btn-drive-watch` (**Sürüş Aktif** / **Sürüş Aktif · 1 dk**) and `ABRP Bulut` status chip |

## See

- Source: [abrp-sender.ts](../../../backend/src/integrations/abrp-sender.ts), [DriveWatchSyncJobService.java](../../../app/src/main/java/com/togg/companion/service/DriveWatchSyncJobService.java), [CarBluetoothConnectionReceiver.java](../../../app/src/main/java/com/togg/companion/service/CarBluetoothConnectionReceiver.java)
- Reference: [abrp-sync.md](../../../_shared/features/abrp-sync.md)
