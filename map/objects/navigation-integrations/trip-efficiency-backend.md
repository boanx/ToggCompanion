---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-24
verified_commit: 5f2d8f5
entity: backend/src/index.ts
description: Independent Cloudflare Workers + D1 trip poller, efficiency scorer, web dashboard, and Android client with in-app cloud setup
---

# Trip History & Efficiency (`backend/`, `TripBackendApiClient`, `TripHistoryActivity`)

Independent Cloudflare Workers Free + D1 polling/scoring backend (`backend/src/index.ts`) paired with a Turkish static web dashboard (`backend/public/`) and a read-only trip viewer + authenticated provisioning Android UI client (`TripBackendApiClient`, `TripHistoryActivity`, `TripEfficiencyRecord`).

## Why this shape

- Keeps trip telemetry collection and efficiency modeling completely decoupled from the phone app's primary Togg session: for this feature, `:app` never polls Trumore, collects telemetry, or uploads trip data, and when provisioning the Worker from the app it opens an isolated `ToggLoginActivity` session (`EXTRA_BACKEND_POLLER_ACCOUNT`, `&prompt=login`) so refresh-token rotation never collides with the phone's `SecureTokenStorage`.
- Fits comfortably within Cloudflare Workers Free + D1 Free tier limits using a single 1-minute Cron Trigger (`* * * * *`) gated by D1 `next_poll_at_ms` (5-minute parked cadence, immediate 1-minute driving cadence, D1 lease locking, bounded request timeout, and exponential failure backoff).
- Keeps `TelemetryProvider` abstract (`synthetic-fixtures.ts` vs read-only `live-telemetry-provider.ts` + `togg-cloud-parser.ts`) backed by either in-app D1 configuration (`live_vehicle_config` via `0004_live_vehicle_config.sql`, verified via OAuth + `VehicleInfo` before saving) or Cloudflare Worker Secrets (`TOGG_VIN`, `TOGG_REFRESH_TOKEN`, optional `TOGG_OWNER_ID`) and D1 OAuth token rotation (`0002_live_oauth_session.sql`), failing closed (`LIVE_SECRETS_MISSING`) until configured and never fabricating missing `Auto`/`fanSpeed` or `myTrip` fields.

## Shape

- `backend/src/index.ts`: Worker `fetch` + `scheduled` entry authenticating `GET /api/v1/trips`, `GET /api/v1/trips/:id`, `GET /api/v1/status`, `POST /api/v1/config`, and `DELETE /api/v1/config` (with bounded 16 KB JSON parsing) using constant-time SHA-256 `Bearer` verification (`TRIP_API_TOKEN`), strict `405` on disallowed methods, and serving `backend/public/` static assets.
- `backend/src/providers/{live-telemetry-provider,togg-cloud-parser}.ts` & `backend/migrations/{0002_live_oauth_session,0004_live_vehicle_config,0005_live_trip_tracking}.sql`: read-only Togg Cloud `GET /info/api/v2/VehicleInfo` / `FriendVehicleInfo` poller with non-reversible VIN-hashed `sourceKey`, rotation-safe seed fingerprinting, `saveAndVerifyLiveConfig()` / `clearStoredLiveConfig()`, D1 `oauth_session_cache` refresh-token rotation, verified `TelemetryParser`-aligned JSON parsing (`isPlausibleSingleTripSummary()` rejects unreset cumulative `lastTripInfo.currentTrip` counters; extracts `tripCounters`, `batterySocRaw`, `batteryCapacityKwh`, `batteryEnergyKwh`, non-fabricated `null` HVAC, and standby charging state), plus local `backend/scripts/setup-togg-secrets.ts` PKCE secret setup wizard.
- `backend/src/polling/polling-engine.ts`: `runScheduledPollTick` managing `poller_state` (`next_poll_at_ms`, `lease_expires_at_ms`, `consecutive_failures`, `latest_snapshot_json` via `0003_live_vehicle_snapshot.sql`, and `last_odometer_km` / `last_moving_measured_at_ms` / `pending_trip_json` via `0005_live_trip_tracking.sql`) plus `telemetry_observations.battery_soc`. Because live T10F REST `VehicleInfo` omits `isReadyToDrive`/`powerMode`/`vehicleSpeed` and keeps `lastTripInfo.currentTrip` cumulative across drives, `polling-engine.ts` infers `DRIVING`/`PARKED` from meter-resolution odometer deltas with 4-minute stationary / post-drive telemetry-freeze confirmation, synthesizes per-drive trips (`odo-seg-*`) from odometer segment deltas + low-noise counter deltas or BMS energy/SoC deltas, and withholds short low-resolution drives as `COARSE_ENERGY_RESOLUTION` (`"Kısa sürüş (enerji çözünürlüğü düşük)"`, excluded from Ridge calibration). Separates `vehicle_measured_at_ms` vs `received_at_ms`, preserves traffic-light `0 km/h`, keeps 1-minute ready recheck for `LIVE_SECRETS_MISSING`, and deduplicates completed trips (`trip_dedup_key`).
- `.github/workflows/{backend-ci-deploy,android-ci-release}.yml`: Cloud CI/CD pipelines for automated Node 24 testing + optional secret-gated Cloudflare Worker/D1 deployment and automated Android/Wear debug APK artifacts & GitHub Releases for PC-less installation.
- `backend/src/model/{hvac-aggregator,consumption-model,efficiency-scorer}.ts`: bounded-span time-weighted HVAC integration (`MIN_HVAC_COVERAGE_RATIO = 0.60`), out-of-sample Ridge expected consumption model (`ridge-hvac-v1.0` with hard train/eval leakage check; calibrates live trips without explicit HVAC flags using cabin-vs-outside thermal features when observation coverage >= `0.60`), and decoupled `0–100` (`50` = expected) efficiency scorer choosing `NORMAL_CDF` vs `EMPIRICAL_PERCENTILE` from Jarque–Bera/skew/kurtosis residual diagnostics (or withholding as `"Klima verisi yetersiz"`, `"Kısa sürüş (enerji çözünürlüğü düşük)"`, or `"Kalibrasyon sürüyor"`).
- `TripBackendApiClient` (`app/src/main/java/com/togg/companion/data/remote/TripBackendApiClient.java`), `TripEfficiencyRecord` (`.../core/TripEfficiencyRecord.java`), and `TripHistoryActivity` (`.../ui/TripHistoryActivity.java`): HTTPS/loopback Android client (`fetchTrips`, `fetchTripDetailFull`, `saveLiveVehicleConfig`, `clearLiveVehicleConfig`) with `configSource` / `maskedVin` status fields, inline 1-card **Bulut Yolculuk Kurulumu** (pre-filled `DEFAULT_TRIP_BACKEND_URL`, API key, VIN, isolated Togg ID login), and simplified Turkish AMOLED trip list/detail UI launched from `MainActivity` (`page_drive` and `dialog_settings.xml`).

## Connected to

- **owns:** `backend/`, `TripBackendApiClient`, `TripEfficiencyRecord`, `TripHistoryActivity`
- **owned-by:** Cloudflare Cron/HTTP runtime (`backend/wrangler.toml`) and user navigation from `MainActivity` (`btn_open_trip_history`, `btn_settings_trip_history`)
- **joins:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md) (`trip_efficiency_backend_url`, `trip_efficiency_backend_token`, and isolated `EXTRA_BACKEND_POLLER_ACCOUNT` login)
- **looks-like-but-is-not:** [abrp-sync.md](abrp-sync.md) or [odometer-saf-export.md](odometer-saf-export.md) (`TripHistoryActivity` never reads `TvaApiClient` or uploads trip telemetry)

## If you change this

- **Hits:** `backend/public/app.js`, `TripEfficiencyRecord`, `TripBackendApiClient`, `TripHistoryActivity`, `backend/test/live-togg-provider.test.ts`, `backend/test/polling-and-scoring.test.ts`, and `TripEfficiencyRecordTest`.
- **Does not hit:** `TvaApiClient`, `AbrpSyncService`, `OdometerExportJobService`, `VehicleBleManager`, or `TvaClimateGrpcClient`.

## Surfaces

| Surface | Role |
|---|---|
| Web Dashboard (`backend/public/index.html`) | Read-only live vehicle snapshot bar (`status.latestVehicle`), Turkish trip list, trip detail metrics, SVG Bell Curve (`NORMAL_CDF`) or Empirical Histogram (`EMPIRICAL_PERCENTILE`) |
| Phone Activity (`TripHistoryActivity`) | Inline **Bulut Yolculuk Kurulumu** card (`POST/DELETE /api/v1/config` with isolated Togg ID OAuth), Turkish AMOLED **Son Araç Durumu** card, trip list, and simplified score-hero detail dialog |
| Worker API (`/api/v1/trips*`, `/api/v1/status`, `/api/v1/config`) | Authenticated JSON endpoints (`TRIP_API_TOKEN` Bearer); `GET` consumed identically by Web and Android clients, `POST/DELETE /api/v1/config` used for in-app live setup |

## See

- Source: [index.ts](../../../backend/src/index.ts), [TripHistoryActivity.java](../../../app/src/main/java/com/togg/companion/ui/TripHistoryActivity.java)
- Reference: [trip-history-and-efficiency.md](../../../_shared/features/trip-history-and-efficiency.md)
