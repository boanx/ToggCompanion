---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/service/AbrpSyncService.java
description: User-toggled 1-minute foreground ABRP live telemetry push (plus leftover AbrpActivity trampoline)
---

# ABRP Live Sync (`AbrpSyncService`, `AbrpSyncEngine`, `AbrpClient`, `AbrpActivity`)

User-initiated 1-minute `dataSync` foreground service (`AbrpSyncService`), live-only telemetry dispatch engine (`AbrpSyncEngine`), Iternio HTTP client (`AbrpClient`), and a **`leftover`** 13-line notification trampoline (`AbrpActivity`).

## Why this shape

- Replaces the retired **`ghost`** `AbrpJobService` (4-minute background telemetry + automatic ABRP route-to-car polling, which was removed on user request and cancels legacy job IDs `8201`/`8202` via `cancelLegacyJobs`).
- Enforces Android 15+ `dataSync` foreground service rules (persistent notification with Stop action, 6-hour max session / `onTimeout` shutdown) and refuses to push cached or demo snapshots to ABRP.

## Shape

- `AbrpSyncService` (`app/src/main/java/com/togg/companion/service/AbrpSyncService.java:15`): 60-second handler loop, `cancelLegacyJobs` (`:36`), `start` (`:40`), `stop` (`:51`), 6-hour cap and `onTimeout` cleanup.
- `AbrpSyncEngine` (`app/src/main/java/com/togg/companion/service/AbrpSyncEngine.java:14`): polls fresh `TvaApiClient.fetchTelemetry`, verifies `isLive` + real VIN + active toggle, sends via `AbrpClient`, and records `SecureTokenStorage.setAbrpLastSync` + widget update (`:17`).
- `AbrpClient` (`app/src/main/java/com/togg/companion/data/remote/AbrpClient.java:14`): posts to `https://api.iternio.com/1/tlm/send` (`:15`); `buildTlmJson` (`:19`) includes `myTrip.avgConsumption` (**Yolculuğum**) only when finite and positive.
- `AbrpActivity` (`app/src/main/java/com/togg/companion/ui/AbrpActivity.java:6`, **`leftover`**): compatibility trampoline forwarding existing notification intents to `MainActivity` with `EXTRA_DIRECTIONS = true`.

## Connected to

- **owns:** `AbrpSyncService`, `AbrpSyncEngine`, `AbrpClient`, `AbrpActivity` (`leftover`)
- **owned-by:** User toggle in `DirectionsPage` or `AbrpWidgetToggleReceiver`
- **joins:** [../telemetry-cloud/tva-api-client.md](../telemetry-cloud/tva-api-client.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md)
- **looks-like-but-is-not:** [gez-route-bridge.md](gez-route-bridge.md) (ABRP sync only **uploads** battery/trip telemetry to Iternio; it never pulls ABRP routes back into the vehicle)

## If you change this

- **Hits:** [gez-route-bridge.md](gez-route-bridge.md) (`DirectionsPage`), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md) (`AbrpWidgetToggleReceiver` & widget pill state), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md) (`abrp_*` prefs), and `AbrpClientTest`.
- **Does not hit:** [gez-route-bridge.md](gez-route-bridge.md) `Companions` vehicle route transfer (automatic ABRP→vehicle route sync no longer exists).

## Surfaces

| Surface | Role |
|---|---|
| `DirectionsPage` & Home card | Configures ABRP token/capacity and toggles `AbrpSyncService` |
| `AbrpWidgetToggleReceiver` | Toggles `AbrpSyncService` directly from the home screen widget |
| System Foreground Notification | Displays active sync status and Stop action |

## See

- Source: [AbrpSyncService.java](../../../app/src/main/java/com/togg/companion/service/AbrpSyncService.java)
- Reference: [abrp-sync.md](../../../_shared/features/abrp-sync.md)
