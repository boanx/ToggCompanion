---
type: process
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
description: OIDC Bearer authorization/refresh, TVA VehicleInfo + gRPC climate fetch, TelemetryParser normalization, and multi-surface persistence
consumes: [../objects/telemetry-cloud/auth-and-local-storage.md, ../objects/telemetry-cloud/tva-api-client.md, ../objects/telemetry-cloud/tva-climate-grpc-client.md, ../objects/telemetry-cloud/telemetry-parser.md]
produces: [../objects/telemetry-cloud/vehicle-telemetry.md, ../objects/surfaces-phone-wear/phone-dashboard.md, ../objects/surfaces-phone-wear/home-screen-widget.md, ../objects/surfaces-phone-wear/wear-os-companion.md]
---

# auth-and-telemetry-refresh

Authenticates against Togg ID / TVA Cloud, parses `VehicleInfo` JSON into an immutable `VehicleTelemetry` snapshot, and fans persisted updates out to phone UI, SQLite, home widget, and Wear OS.

## Input → Movement → Output

Starts from stored OAuth tokens and selected VIN in `SecureTokenStorage` (or an interactive PKCE code exchange in `ToggLoginActivity`). Executes `GET /info/api/v2/VehicleInfo` with a single-retry Bearer refresh guard, normalizes all metrics through `TelemetryParser`, and writes the resulting `VehicleTelemetry` to `TelemetryDatabaseHelper` and `SecureTokenStorage`. Emits updated snapshots to `MainActivity`, `ToggAppWidgetProvider`, and `WearSyncManager` while preserving separate `vehicleUpdatedAt` vs. `lastRefresh` timestamps.

## Why this shape

Treating every HTTP 401 as an expired token causes infinite refresh loops when a user lacks vehicle permission (`FriendVehicleInfo`), and letting each UI surface parse raw TVA JSON or invent fallback defaults (`11 kW`, `Comfort`, `/10` trip minutes) causes phone, widget, ABRP, and watch displays to contradict one another.

## Steps

1. Acquire OIDC PKCE tokens via `ToggLoginActivity` (`app/src/main/java/com/togg/companion/ui/ToggLoginActivity.java:174`) and `ToggAuthManager.exchangeCodeForToken` (`app/src/main/java/com/togg/companion/core/ToggAuthManager.java:77`), storing tokens and VIN in `SecureTokenStorage` (`app/src/main/java/com/togg/companion/data/SecureTokenStorage.java:159, 182`).
2. Poll `TvaApiClient.fetchTelemetry` (`app/src/main/java/com/togg/companion/data/remote/TvaApiClient.java:439`) and (on interactive refresh) `TvaClimateGrpcClient.fetchStatus` (`TvaClimateGrpcClient.java:142` against `tva-api.togg.cloud:9443`); on HTTP 401 or `grpc-status == 16`, distinguish token expiry from VIN/permission errors and attempt at most one `ToggAuthManager.refreshAccessToken`.
3. Normalize the raw JSON in `TelemetryParser.parse` (`app/src/main/java/com/togg/companion/core/TelemetryParser.java:31`) using `ChargingInfo` (`ChargingInfo.java:28, 72`) and `DriveMode` (`DriveMode.java:6`), logging redacted charging field diagnostics via `SecureTokenStorage.logChargingDiagnostic` (`SecureTokenStorage.java:108`).
4. Persist into `TelemetryDatabaseHelper.insert` (`app/src/main/java/com/togg/companion/data/TelemetryDatabaseHelper.java:120`) and `SecureTokenStorage.saveActiveTelemetry` (`SecureTokenStorage.java:245`), then notify `MainActivity.onSuccess` (`MainActivity.java:1115`), `ToggAppWidgetProvider.updateAllWidgets` (`ToggAppWidgetProvider.java:59`), and `WearSyncManager.syncTelemetry` (`WearSyncManager.java:115`).

## If you change this

- **Hits:** [../objects/telemetry-cloud/tva-api-client.md](../objects/telemetry-cloud/tva-api-client.md), [../objects/telemetry-cloud/telemetry-parser.md](../objects/telemetry-cloud/telemetry-parser.md), [../objects/telemetry-cloud/auth-and-local-storage.md](../objects/telemetry-cloud/auth-and-local-storage.md), and downstream background callers in [background-exports.md](background-exports.md).
- **Does not hit:** [ble-smart-access-command.md](ble-smart-access-command.md) guest OAuth storage (`SmartAccessAccountStorage` is isolated from `SecureTokenStorage`).

## Surfaces

| Surface | Role |
|---|---|
| `MainActivity` pull-to-refresh / startup | Interactive foreground refresh + WebView map snapshot update |
| `WidgetRefreshJobService` (`JOB_ID = 8203`) | Expedited background refresh triggered from the home screen widget |
| `PhoneWearListenerService` | On-demand refresh requested by the Galaxy Watch |

## See

- Objects: [tva-api-client.md](../objects/telemetry-cloud/tva-api-client.md), [tva-climate-grpc-client.md](../objects/telemetry-cloud/tva-climate-grpc-client.md), [telemetry-parser.md](../objects/telemetry-cloud/telemetry-parser.md), [vehicle-telemetry.md](../objects/telemetry-cloud/vehicle-telemetry.md), [auth-and-local-storage.md](../objects/telemetry-cloud/auth-and-local-storage.md)
- Source: [TvaApiClient.java](../../app/src/main/java/com/togg/companion/data/remote/TvaApiClient.java)
