---
type: process
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
description: Google Maps link/address resolution into multi-stop GezPoint and TVA Companions DELETE-POST-GET route verification
consumes: [../objects/navigation-integrations/gez-route-bridge.md, ../objects/telemetry-cloud/auth-and-local-storage.md]
produces: [../objects/telemetry-cloud/tva-api-client.md]
---

# direct-route-transfer

Resolves a shared Google Maps URL, short link, `geo:` URI, or place query into ordered waypoint coordinates and transfers the route directly to Togg Navigation Cloud (`navigation-api.togg.cloud/c/api/Companions`) with read-back verification.

## Input → Movement → Output

Starts from text/URL input shared via Android `ACTION_SEND` or entered in `DirectionsPage` / `VehicleRouteDialog`. `GezRouteBridge` unwraps Google redirects, binds `!4m/!1m` wire coordinates to ordered stops without using map viewport centers, and calls `TvaApiClient.sendRouteToVehicle`. `TvaApiClient` executes `DELETE` → `POST` → `GET` on `/c/api/Companions` and surfaces a four-state outcome (`VERIFIED`, `ACCEPTED`, `UNCERTAIN`, `FAILED`) in `VehicleRouteDialog`.

## Why this shape

Following old host redirects (`HTTP 301`) silently dropped POST bodies; geocoding street names before reading embedded `!1m` route coordinates misresolved short Maps links; and collapsing `POST 2xx + GET mismatch` or scalar `false` into a generic failure caused users to re-send routes that had already appeared on the car screen.

## Steps

1. Capture shared route text in `MainActivity` or `DirectionsPage` (`app/src/main/java/com/togg/companion/ui/DirectionsPage.java:20`) and open `VehicleRouteDialog.show` (`app/src/main/java/com/togg/companion/ui/VehicleRouteDialog.java`). The **Hedefi önizle** button was removed in v1.3.1: pasting (`Panodan yapıştır` or prefill) resolves immediately, URL/coordinate input auto-resolves after a 150 ms debounce, and free-text address typing auto-resolves after 650 ms (superseding any in-flight request via generation token).
2. Resolve coordinates asynchronously via `GezRouteBridge.resolveAsync` (`app/src/main/java/com/togg/companion/core/GezRouteBridge.java:225`) -> `resolve` (`:153`), unwrapping Google redirects (`:264`), pairing `!1m` protobuf block coordinates to named stops in order, and falling back to `Geocoder` only when exact coordinates are absent.
3. Dispatch via `GezRouteBridge.dispatchToVehicleCloud` (`GezRouteBridge.java:533`) -> `TvaApiClient.sendRouteToVehicle` (`app/src/main/java/com/togg/companion/data/remote/TvaApiClient.java:60`) against `https://navigation-api.togg.cloud/c/api/Companions` (`:36`), clearing prior state via `DELETE` (continuing past literal `false`), sending `POST` with explicit `waypoints` array (`[]` when empty) and `SecureTokenStorage.getRouteClientId` (`SecureTokenStorage.java:85`), and reading back via `GET`.
4. Render exact user status in `VehicleRouteDialog`: `VERIFIED` (GET matched client, labels, and coordinates within ~1 m), `ACCEPTED` (POST 2xx succeeded, GET unconfirmed), `UNCERTAIN` (scalar `false` without matching GET — never auto-retried), or `FAILED` (without auto-launching Trumore).

## If you change this

- **Hits:** [../objects/navigation-integrations/gez-route-bridge.md](../objects/navigation-integrations/gez-route-bridge.md), [../objects/telemetry-cloud/tva-api-client.md](../objects/telemetry-cloud/tva-api-client.md), `GezRouteBridgeTest`, and `TvaApiClientTest`.
- **Does not hit:** [../objects/navigation-integrations/abrp-sync.md](../objects/navigation-integrations/abrp-sync.md) (ABRP never dispatches routes to the vehicle) or [ble-smart-access-command.md](ble-smart-access-command.md).

## Surfaces

| Surface | Role |
|---|---|
| Android Share Sheet (`ACTION_SEND` `text/plain`) | Sends Google Maps links directly into `VehicleRouteDialog` |
| `DirectionsPage` (**Yol Tarifi** tab) | Manual destination/link entry and preview before send |

## See

- Objects: [gez-route-bridge.md](../objects/navigation-integrations/gez-route-bridge.md), [tva-api-client.md](../objects/telemetry-cloud/tva-api-client.md)
- Source: [GezRouteBridge.java](../../app/src/main/java/com/togg/companion/core/GezRouteBridge.java)
