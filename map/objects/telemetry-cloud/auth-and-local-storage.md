---
type: object
cluster: telemetry-cloud
universe: live
status: verified
verified_at: 2026-12-20
verified_commit: b2365f12
entity: app/src/main/java/com/togg/companion/data/SecureTokenStorage.java
description: Togg ID OIDC PKCE auth, EncryptedSharedPreferences session/config store, and SQLite telemetry history
---

# Auth & Local Storage (`ToggAuthManager`, `ToggLoginActivity`, `SecureTokenStorage`, `TelemetryDatabaseHelper`)

Primary Togg ID OIDC PKCE login/refresh pipeline, encrypted preference store for tokens/VIN/UI/ABRP preferences, and SQLite telemetry cache (`telemetry_history`).

## Why this shape

- Keeps secrets (`accessToken`, `refreshToken`, `abrpToken`, `routeClientId`) inside AndroidX `EncryptedSharedPreferences` (`SecureTokenStorage`) while storing structured telemetry snapshots in SQLite (`TelemetryDatabaseHelper`) so widgets, headless receivers, and offline app launches can render cached state with explicit timestamps.
- Scopes ABRP sync timestamps (`getAbrpSyncScope` by account + VIN + ABRP token) so switching vehicles or accounts never leaks stale sync state.

## Shape

- `ToggAuthManager` (`app/src/main/java/com/togg/companion/core/ToggAuthManager.java:23`): PKCE verifier/challenge (`:38`, `:48`), `AUTH_ENDPOINT` (`:27`) & `TOKEN_ENDPOINT` (`:28`) on `toggid.togg.cloud`, code exchange (`:77`), and token refresh (`:147`), driven interactively by `ToggLoginActivity` (`app/src/main/java/com/togg/companion/ui/ToggLoginActivity.java`), which also supports `EXTRA_BACKEND_POLLER_ACCOUNT` (`&prompt=login`, returning `RESULT_EXTRA_REFRESH_TOKEN` without overwriting primary `SecureTokenStorage` tokens).
- `SecureTokenStorage` (`app/src/main/java/com/togg/companion/data/SecureTokenStorage.java`): manages OAuth tokens, VIN/plate/ownerId, `routeClientId`, ABRP preferences, `DEFAULT_TRIP_BACKEND_URL` and trip backend settings, active telemetry & last park coordinates, and home card layout preferences.
- `TelemetryDatabaseHelper` (`app/src/main/java/com/togg/companion/data/TelemetryDatabaseHelper.java:19`): SQLite table `telemetry_history` (`:24`, `:62`) with `insert` (`:120`), `getLatest` (`:165`), and `getHistory` (`:177`).

## Connected to

- **owns:** `ToggAuthManager`, `ToggLoginActivity`, `SecureTokenStorage`, `TelemetryDatabaseHelper`
- **owned-by:** App process (`:app`)
- **joins:** [tva-api-client.md](tva-api-client.md), [vehicle-telemetry.md](vehicle-telemetry.md), [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md)
- **looks-like-but-is-not:** `SmartAccessAccountStorage` in [../smart-access-ble/smart-access-credentials.md](../smart-access-ble/smart-access-credentials.md) (isolated encrypted OAuth/certificate store for a secondary shared Smart Access guest account) and `OdometerExportStore` in [../navigation-integrations/odometer-saf-export.md](../navigation-integrations/odometer-saf-export.md)

## If you change this

- **Hits:** [tva-api-client.md](tva-api-client.md), [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md), [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md), and [../navigation-integrations/odometer-saf-export.md](../navigation-integrations/odometer-saf-export.md) (`accountScope` invalidation).
- **Does not hit:** Watch-local `WatchDataStore` in [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md) (the watch never holds Togg ID OAuth tokens).

## Surfaces

| Surface | Role |
|---|---|
| `ToggLoginActivity` | Writes OAuth tokens and selected vehicle context into `SecureTokenStorage` |
| `TvaApiClient` | Reads/refreshes Bearer token; reads VIN and `routeClientId` |
| `MainActivity`, `WidgetRefreshJobService`, `ToggAppWidgetProvider`, `ToggActionReceiver` | Reads/writes `TelemetryDatabaseHelper` and `SecureTokenStorage` |

## See

- Source: [SecureTokenStorage.java](../../../app/src/main/java/com/togg/companion/data/SecureTokenStorage.java)
- Reference: [channels-and-invariants.md](../../../_shared/architecture/channels-and-invariants.md)
