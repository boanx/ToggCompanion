---
type: object
cluster: telemetry-cloud
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/data/remote/TvaApiClient.java
description: HTTP client for TVA VehicleInfo telemetry and navigation-api Companions/PlannedJourneys route share
---

# TvaApiClient

Authenticated HTTP client covering Togg Cloud vehicle telemetry (`tva-api.togg.cloud`) and direct vehicle route sharing (`navigation-api.togg.cloud`).

## Why this shape

- Centralizes Bearer authorization, single-attempt 401 token refresh (`ToggAuthManager.refreshAccessToken`) vs. VIN/permission denial detection (`FriendVehicleInfo`), and the three-step `Companions` `DELETE` → `POST` → `GET` verification state machine.

## Shape

- Endpoints (`app/src/main/java/com/togg/companion/data/remote/TvaApiClient.java:36-38`, `SecureTokenStorage.java:38`):
  - Telemetry: `GET https://tva-api.togg.cloud/info/api/v2/VehicleInfo?vin=...` via `fetchTelemetry` (`TvaApiClient.java:439`), also logging masked charging schema diagnostics (`SecureTokenStorage.logChargingDiagnostic`).
  - Route share: `COMPANIONS_ENDPOINT = "https://navigation-api.togg.cloud/c/api/Companions"` (`:36`) and `PLANNED_JOURNEYS_ENDPOINT = "https://navigation-api.togg.cloud/j/api/PlannedJourneys"` (`:38`) via `sendDestinationToVehicle` (`:56`) and `sendRouteToVehicle` (`:60`).
- Route transfer rules: proceeds past `DELETE` literal `false`, always serializes `waypoints` (`[]` when empty), reads back via `GET /c/api/Companions` matching `device_Id` (`SecureTokenStorage.getRouteClientId`), coordinates (~1 m), and labels, distinguishing `onVerified`, `onAccepted`, `onUncertain`, and `onError` (`DestinationCallback` `:29`).

## Connected to

- **owns:** `TvaApiClient.TelemetryCallback`, `TvaApiClient.DestinationCallback`
- **owned-by:** Callers in UI, widget, Wear listener, and background export services
- **joins:** [auth-and-local-storage.md](auth-and-local-storage.md), [telemetry-parser.md](telemetry-parser.md), [../navigation-integrations/gez-route-bridge.md](../navigation-integrations/gez-route-bridge.md)
- **looks-like-but-is-not:** `SmartAccessCertificateClient` / `SmartAccessInvitationClient` in [../smart-access-ble/smart-access-credentials.md](../smart-access-ble/smart-access-credentials.md) (separate `/smart-access/api/v1` endpoints that may run under a separate guest OAuth account)

## If you change this

- **Hits:** [../navigation-integrations/gez-route-bridge.md](../navigation-integrations/gez-route-bridge.md) (`VehicleRouteDialog` outcome mapping), [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md), [../navigation-integrations/odometer-saf-export.md](../navigation-integrations/odometer-saf-export.md), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md), and `TvaApiClientTest`.
- **Does not hit:** [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md) GATT command transport (BLE never sends routes or polls `VehicleInfo`).

## Surfaces

| Surface | Role |
|---|---|
| `MainActivity`, `WidgetRefreshJobService`, `PhoneWearListenerService` | Calls `fetchTelemetry` for interactive or widget/watch refresh |
| `AbrpSyncEngine`, `OdometerExportJobService` | Calls `fetchTelemetry` from background jobs/foreground service |
| `GezRouteBridge` / `VehicleRouteDialog` | Calls `sendDestinationToVehicle` / `sendRouteToVehicle` |

## See

- Source: [TvaApiClient.java](../../../app/src/main/java/com/togg/companion/data/remote/TvaApiClient.java)
- Reference: [direct-vehicle-route-transfer.md](../../../_shared/features/direct-vehicle-route-transfer.md)
