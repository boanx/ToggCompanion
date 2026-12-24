# `processes` — Verified Runtime Movements

Only movements that actually execute in `:app` and `:wear`. Open [processes/_index.md](_index.md) to browse all process cards with descriptions and verification status.

| Process card | Movement |
|---|---|
| [auth-and-telemetry-refresh.md](auth-and-telemetry-refresh.md) | Togg ID Bearer auth/refresh → TVA `VehicleInfo` → `TelemetryParser` → SQLite cache + Phone UI + Widget + Wear sync |
| [ble-smart-access-command.md](ble-smart-access-command.md) | Owner/Guest certificate & EC P-256 KeyStore → BLE GATT `TRANSPORT_LE` discovery → signed session handshake → command & signed status verification |
| [direct-route-transfer.md](direct-route-transfer.md) | Google Maps link/query → `GezRouteBridge` waypoint extraction → `TvaApiClient` `Companions` `DELETE`→`POST`→`GET` → `VERIFIED` / `ACCEPTED` / `UNCERTAIN` / `FAILED` |
| [background-exports.md](background-exports.md) | One-shot `DriveWatchSyncJobService` (`8206`, `"Sürüş Aktif"` / Car Bluetooth watch sync; ABRP upload moved to Cloudflare Worker) and scheduled SAF single-JSON `OdometerExportJobService` (`8204`/`8205`) |
| [wearable-sync.md](wearable-sync.md) | Phone `WearSyncManager` & `PhoneWearListenerService` ↔ Watch `WatchWearableListenerService`, `WatchDataStore`, `ToggTileService`, and walk-to-car compass |
