---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/GezRouteBridge.java
description: Google Maps URL/coordinate resolver and direct TVA Cloud route-sharing UI (DirectionsPage, VehicleRouteDialog)
---

# GezRouteBridge (`DirectionsPage`, `VehicleRouteDialog`)

Google Maps URL/coordinate/short-link parser (`GezRouteBridge`) paired with the **Yol Tarifi / Akıllı Cihazıma Aktar** UI (`DirectionsPage` and `VehicleRouteDialog`).

## Why this shape

- Shared Google Maps links arrive in many shapes (short `maps.app.goo.gl` redirects, `!4m/!1m` protobuf wire tokens, `dir/` multi-stop paths, viewport `@lat,lon` cameras, or plain street queries). `GezRouteBridge` resolves exact waypoint coordinates without mistaking map camera centers for destinations, then delegates delivery to `TvaApiClient` (`Companions` `DELETE`→`POST`→`GET`) without silently opening Trumore on failure.

## Shape

- `GezRouteBridge` (`app/src/main/java/com/togg/companion/core/GezRouteBridge.java:27`):
  - `GezPoint` (`:53`) with multi-stop `stops` (`:68`) and `upcomingDestinations` (`:70`).
  - `parseDirect` (`:77`), network redirect + `!1m` block coordinate matcher + `Geocoder` `resolve` (`:153`, `resolveAsync` `:225`), and `dispatchToVehicleCloud` (`:529`, `:533`) forwarding `onVerified` / `onAccepted` / `onUncertain` / `onError`.
  - Explicit manual deep-link helpers (`openCarDisplayDirections` `:514`, `openInTrumore` `:554`, `openInNavigation` `:587`) used only when the user explicitly taps an external-app action.
- `VehicleRouteDialog` (`app/src/main/java/com/togg/companion/ui/VehicleRouteDialog.java:30`): maps the four `Outcome` states (`VERIFIED`, `ACCEPTED`, `UNCERTAIN`, `FAILED`, `:47`) to distinct user messages and disables duplicate resend on `VERIFIED` / `ACCEPTED`.
- `DirectionsPage` (`app/src/main/java/com/togg/companion/ui/DirectionsPage.java:20`): binds the **Yol Tarifi** tab combining route transfer entry points and ABRP live sync controls.

## Connected to

- **owns:** `GezRouteBridge` (`GezPoint`), `DirectionsPage`, `VehicleRouteDialog`
- **owned-by:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md) (`MainActivity` Directions tab & `ACTION_SEND` share receiver)
- **joins:** [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md), [abrp-sync.md](abrp-sync.md)
- **looks-like-but-is-not:** [trumore-bridge.md](trumore-bridge.md) (`TrumoreBridge` launches generic Trumore superapp URLs; it cannot resolve Google Maps links or post routes to TVA Cloud)

## If you change this

- **Hits:** [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md) (`sendRouteToVehicle` / `DestinationCallback`), [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md) (`ACTION_SEND` / `ACTION_VIEW` geo/Maps intent handling), and `GezRouteBridgeTest`.
- **Does not hit:** [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md) (routes never use BLE GATT).

## Surfaces

| Surface | Role |
|---|---|
| Android Share Sheet (`ACTION_SEND` / `geo:` / Google Maps URLs) | Prefills `VehicleRouteDialog` via `MainActivity` |
| `DirectionsPage` (**Yol Tarifi** tab) | Launches `VehicleRouteDialog` and ABRP controls |
| `GezRouteBridgeTest` | Verifies short-link `!1m` block binding, viewport exclusion, and multi-stop ordering |

## See

- Source: [GezRouteBridge.java](../../../app/src/main/java/com/togg/companion/core/GezRouteBridge.java)
- Reference: [direct-vehicle-route-transfer.md](../../../_shared/features/direct-vehicle-route-transfer.md)
