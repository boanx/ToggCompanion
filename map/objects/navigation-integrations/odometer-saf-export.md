---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/service/OdometerExportJobService.java
description: Scheduled Storage Access Framework single-JSON odometer exporter for Google Drive providers
---

# Odometer SAF Export (`OdometerExport`, `OdometerExportStore`, `OdometerExportJobService`, `OdometerExportActivity`)

Scheduled and manual exporter (product name: **Ayarlar → Kilometre Paylaşımı**) writing a minimal odometer-only JSON file to a user-selected Android Storage Access Framework (SAF) document URI (typically Google Drive).

## Why this shape

- Uses Android's `ACTION_CREATE_DOCUMENT` SAF persistent URI permission instead of bundling Google Drive OAuth credentials or third-party cloud servers, and exports **only** total `odometerKm`, `vehicleUpdatedAt`, and `retrievedAt` (no GPS, VIN, or tokens).
- Tracks a `generation` UUID and `accountScope` (`ownerId/token` + `vin`) so changing vehicle/account or rescheduling invalidates stale `JobScheduler` runs.

## Shape

- `OdometerExport` (`app/src/main/java/com/togg/companion/core/OdometerExport.java:7`): pure serializer `json(odometerKm, vehicleTime, retrievedTime)` (`:12`) and next-run calculator `nextTime(first, intervalMinutes, now)` enforcing ≥15-minute intervals (`:21`).
- `OdometerExportStore` (`app/src/main/java/com/togg/companion/data/OdometerExportStore.java:12`): persists `enabled`, SAF `uri`, `generation`, `scope` (`accountScope` `:41`), `first`, `minutes`, `last`, `next`, and human `status`.
- `OdometerExportJobService` (`app/src/main/java/com/togg/companion/service/OdometerExportJobService.java:19`): `JobScheduler` jobs `SCHEDULED = 8204` (persisted across reboot) and `MANUAL = 8205` (`:20`), `schedule` (`:36`), and `sendNow` (`:51`); fetches fresh TVA telemetry before truncating/writing the SAF `ParcelFileDescriptor`.
- `OdometerExportActivity` (`app/src/main/java/com/togg/companion/ui/OdometerExportActivity.java:18`): SAF file picker, start date/time & interval configuration, and manual trigger UI.

## Connected to

- **owns:** `OdometerExport`, `OdometerExportStore`, `OdometerExportJobService`, `OdometerExportActivity`
- **owned-by:** Settings flow in [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md)
- **joins:** [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md)
- **looks-like-but-is-not:** [abrp-sync.md](abrp-sync.md) (ABRP runs a 1-minute foreground service to `api.iternio.com`; Odometer export runs an inexact persisted `JobService` ≥15 minutes writing a local/Drive SAF document)

## If you change this

- **Hits:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md) (Settings launch point in `MainActivity.java:2588`), `app/src/main/AndroidManifest.xml:201-206`, and `OdometerExportTest`.
- **Does not hit:** [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md) or [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md).

## Surfaces

| Surface | Role |
|---|---|
| `OdometerExportActivity` (**Ayarlar → Kilometre paylaşımı**) | Acquires persisted SAF write grant, saves schedule, and triggers `sendNow` |
| Android `JobScheduler` (`8204` / `8205`) | Executes background TVA fetch + SAF JSON overwrite |
| External SAF Document Provider (e.g., Google Drive) | Syncs the single JSON document to the user's cloud drive |

## See

- Source: [OdometerExportJobService.java](../../../app/src/main/java/com/togg/companion/service/OdometerExportJobService.java)
- Reference: [odometer-json-export.md](../../../_shared/features/odometer-json-export.md)
