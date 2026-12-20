---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-10
verified_commit: 8f6ae31f
entity: backend/src/index.ts
description: Independent Cloudflare Workers + D1 trip poller, efficiency scorer, web dashboard, and read-only Android client
---

# Trip History & Efficiency (`backend/`, `TripBackendApiClient`, `TripHistoryActivity`)

Independent Cloudflare Workers Free + D1 polling/scoring backend (`backend/src/index.ts`) paired with a Turkish static web dashboard (`backend/public/`) and a strictly read-only Android UI client (`TripBackendApiClient`, `TripHistoryActivity`, `TripEfficiencyRecord`).

## Why this shape

- Keeps trip telemetry collection and efficiency modeling completely decoupled from the phone app: for this feature, `:app` never polls Trumore, collects telemetry, uploads trip data, or forwards phone OAuth tokens/VINs to the backend.
- Fits comfortably within Cloudflare Workers Free + D1 Free tier limits using a single 1-minute Cron Trigger (`* * * * *`) gated by D1 `next_poll_at_ms` (5-minute parked cadence, immediate 1-minute driving cadence, D1 lease locking, bounded request timeout, and exponential failure backoff).
- Keeps `TelemetryProvider` abstract (`synthetic-fixtures.ts` vs read-only `live-telemetry-provider.ts` + `togg-cloud-parser.ts`) backed solely by Cloudflare Worker Secrets (`TOGG_VIN`, `TOGG_REFRESH_TOKEN`, optional `TOGG_OWNER_ID`) and D1 OAuth token rotation (`0002_live_oauth_session.sql`), failing closed (`LIVE_SECRETS_MISSING`) until secrets are added and never fabricating missing `Auto`/`fanSpeed` or `myTrip` fields.

## Shape

- `backend/src/index.ts`: Worker `fetch` + `scheduled` entry authenticating read-only `GET /api/v1/trips`, `GET /api/v1/trips/:id`, and `GET /api/v1/status` with constant-time SHA-256 `Bearer` verification (`TRIP_API_TOKEN`) and serving `backend/public/` static assets.
- `backend/src/providers/{live-telemetry-provider,togg-cloud-parser}.ts` & `backend/migrations/0002_live_oauth_session.sql`: read-only Togg Cloud `GET /info/api/v2/VehicleInfo` / `FriendVehicleInfo` poller with non-reversible VIN-hashed `sourceKey`, D1 `oauth_session_cache` refresh-token rotation, verified `TelemetryParser`-aligned JSON parsing (`currentTrip`-only parked dedup via 0.2 km odometer bucket, non-fabricated `null` HVAC), plus local `backend/scripts/setup-togg-secrets.ts` PKCE secret setup wizard.
- `backend/src/polling/polling-engine.ts`: `runScheduledPollTick` managing `poller_state` (`next_poll_at_ms`, `lease_expires_at_ms`, `consecutive_failures`, `latest_snapshot_json` via `0003_live_vehicle_snapshot.sql`), separate `vehicle_measured_at_ms` vs `received_at_ms`, traffic-light `0 km/h` preservation, 1-minute ready recheck for `LIVE_SECRETS_MISSING`, and idempotent trip deduplication (`trip_dedup_key`).
- `.github/workflows/{backend-ci-deploy,android-ci-release}.yml`: Cloud CI/CD pipelines for automated Node 24 testing + optional secret-gated Cloudflare Worker/D1 deployment and automated Android/Wear debug APK artifacts & GitHub Releases for PC-less installation.
- `backend/src/model/{hvac-aggregator,consumption-model,efficiency-scorer}.ts`: bounded-span time-weighted HVAC integration (`MIN_HVAC_COVERAGE_RATIO = 0.60`), out-of-sample Ridge expected consumption model (`ridge-hvac-v1.0` with hard train/eval leakage check), and decoupled `0–100` (`50` = expected) efficiency scorer choosing `NORMAL_CDF` vs `EMPIRICAL_PERCENTILE` from Jarque–Bera/skew/kurtosis residual diagnostics (or withholding as `"Klima verisi yetersiz"` / `"Kalibrasyon sürüyor"`).
- `TripBackendApiClient` (`app/src/main/java/com/togg/companion/data/remote/TripBackendApiClient.java`), `TripEfficiencyRecord` (`.../core/TripEfficiencyRecord.java`), and `TripHistoryActivity` (`.../ui/TripHistoryActivity.java`): read-only HTTPS/loopback Android client (`fetchTrips`, `fetchTripDetailFull`) and Turkish AMOLED list/detail UI rendering the **Son Araç Durumu** snapshot card (`status.latestVehicle` with `"Haritada Aç"`), `hvacSegmentLabels` timeline, and live-fetched LOOCV calibration `distribution` summary, launched from `MainActivity` (`page_drive` and `dialog_settings.xml`).

## Connected to

- **owns:** `backend/`, `TripBackendApiClient`, `TripEfficiencyRecord`, `TripHistoryActivity`
- **owned-by:** Cloudflare Cron/HTTP runtime (`backend/wrangler.toml`) and user navigation from `MainActivity` (`btn_open_trip_history`, `btn_settings_trip_history`)
- **joins:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md) (`trip_efficiency_backend_url` & `trip_efficiency_backend_token` only)
- **looks-like-but-is-not:** [abrp-sync.md](abrp-sync.md) or [odometer-saf-export.md](odometer-saf-export.md) (`TripHistoryActivity` never reads `TvaApiClient` or uploads vehicle data)

## If you change this

- **Hits:** `backend/public/app.js`, `TripEfficiencyRecord`, `TripBackendApiClient`, `TripHistoryActivity`, `backend/test/polling-and-scoring.test.ts`, and `TripEfficiencyRecordTest`.
- **Does not hit:** `TvaApiClient`, `AbrpSyncService`, `OdometerExportJobService`, `VehicleBleManager`, or `TvaClimateGrpcClient`.

## Surfaces

| Surface | Role |
|---|---|
| Web Dashboard (`backend/public/index.html`) | Read-only live vehicle snapshot bar (`status.latestVehicle`), Turkish trip list, trip detail metrics, SVG Bell Curve (`NORMAL_CDF`) or Empirical Histogram (`EMPIRICAL_PERCENTILE`) |
| Phone Activity (`TripHistoryActivity`) | Turkish AMOLED read-only **Son Araç Durumu** card, trip list, detail dialog (`hvacSegmentLabels` + LOOCV distribution), and backend URL/Bearer token settings |
| Worker Read-Only API (`/api/v1/trips*`) | Authenticated JSON endpoints consumed identically by Web and Android clients |

## See

- Source: [index.ts](../../../backend/src/index.ts), [TripHistoryActivity.java](../../../app/src/main/java/com/togg/companion/ui/TripHistoryActivity.java)
- Reference: [trip-history-and-efficiency.md](../../../_shared/features/trip-history-and-efficiency.md)
