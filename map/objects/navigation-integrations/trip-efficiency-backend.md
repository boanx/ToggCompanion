---
type: object
cluster: navigation-integrations
universe: live
status: verified
verified_at: 2026-12-28
verified_commit: v1.6.0
entity: backend/src/index.ts
description: Independent Cloudflare Workers + D1 trip poller, efficiency scorer, charging cost tracker, cloud ABRP sender, Sürüş Aktif watch mode, web dashboard, and Android client
---

# Trip History, Efficiency & Cost Tracking (`backend/`, `TripBackendApiClient`, `TripHistoryActivity`, `CostTrackingActivity`)

Independent Cloudflare Workers Free + D1 polling/scoring backend (`backend/src/index.ts`) paired with a cloud charging cost tracker (`backend/src/costs/cost-tracker.ts`), cloud ABRP telemetry sender (`backend/src/integrations/abrp-sender.ts`), Turkish static web dashboard (`backend/public/`), and Android UI clients (`TripBackendApiClient`, `TripHistoryActivity`, `CostTrackingActivity`, `TripEfficiencyRecord`, `CostOverviewRecord`).

## Why this shape

- Keeps trip telemetry collection and efficiency modeling completely decoupled from the phone app's primary Togg session: for this feature, `:app` never polls Trumore, collects telemetry, or uploads trip data, and when provisioning the Worker from the app it opens an isolated `ToggLoginActivity` session (`EXTRA_BACKEND_POLLER_ACCOUNT`, `&prompt=login`) so refresh-token rotation never collides with the phone's `SecureTokenStorage`.
- Fits comfortably within Cloudflare Workers Free + D1 Free tier limits using a single 1-minute Cron Trigger (`* * * * *`) gated by D1 `next_poll_at_ms` (5-minute parked cadence, 1-minute cadence during active driving, charging, or `"Sürüş Aktif"` watch mode, D1 lease locking, bounded request timeout, and exponential failure backoff).
- Keeps `TelemetryProvider` abstract (`synthetic-fixtures.ts` vs read-only `live-telemetry-provider.ts` + `togg-cloud-parser.ts`) backed by either in-app D1 configuration (`live_vehicle_config` via `0004_live_vehicle_config.sql`, verified via OAuth + `VehicleInfo` before saving) or Cloudflare Worker Secrets (`TOGG_VIN`, `TOGG_REFRESH_TOKEN`, optional `TOGG_OWNER_ID`) and D1 OAuth token rotation (`0002_live_oauth_session.sql`), failing closed (`LIVE_SECRETS_MISSING`) until configured and never fabricating missing `Auto`/`fanSpeed` or `myTrip` fields.
- Replaces unreliable phone-to-Drive odometer exports for cost tracking by computing daily Istanbul-timezone distance/kWh/cost directly from D1 `telemetry_observations` + `trips` + idempotent `charging_invoices` (accepting weekly Drive JSON summaries natively via `POST /api/v1/invoices` and auto-detecting charging sessions for future Home AC auto-pricing).

## Shape

- `backend/src/index.ts`: Worker `fetch` + `scheduled` entry authenticating `GET /api/v1/trips`, `GET /api/v1/trips/:id`, `GET /api/v1/status`, `POST/DELETE /api/v1/config`, `POST /api/v1/drive-watch`, `POST/DELETE /api/v1/abrp`, `POST /api/v1/abrp/send-now`, `GET /api/v1/costs`, `POST /api/v1/invoices` (256 KiB bounded JSON), `DELETE /api/v1/invoices/:id`, and `POST /api/v1/costs/settings` using constant-time SHA-256 `Bearer` verification (`TRIP_API_TOKEN`), strict `405` on disallowed methods, and serving `backend/public/` static assets.
- `backend/src/costs/cost-tracker.ts` & `backend/migrations/0007_charging_costs.sql`: `charging_invoices`, `odometer_anchors`, `charging_sessions`, and singleton `cost_settings` (Home AC disabled by default), plus `poller_state.active_charge_json`. Parses weekly cumulative Drive JSON summaries (`sarj_kayitlari`, `hediye_kartlari`, `kilometre_gecmisi`) and single-invoice JSON idempotently, calculates daily Istanbul-day rollups (`Europe/Istanbul`), and matches/auto-prices charging sessions. Helper script `backend/scripts/google-apps-script-drive-sync.gs` syncs weekly Drive JSON every Monday at `06:00+`.
- `backend/src/integrations/abrp-sender.ts` & `backend/migrations/0006_cloud_abrp_and_drive_watch.sql`: singleton `abrp_config` table and cloud ABRP telemetry sender (`buildAbrpTlmPayload`, `maybePushSampleToAbrp`, `inspectAbrpStatus`, `saveAbrpConfig`, `clearAbrpConfig`) reusing fresh poll samples without extra Togg calls, deduplicating by `vehicleMeasuredAtMs`, and isolating ABRP errors into `last_error`.
- `backend/src/providers/{live-telemetry-provider,togg-cloud-parser}.ts` & `backend/migrations/{0002_live_oauth_session,0004_live_vehicle_config,0005_live_trip_tracking}.sql`: read-only Togg Cloud `GET /info/api/v2/VehicleInfo` / `FriendVehicleInfo` poller with non-reversible VIN-hashed `sourceKey`, rotation-safe seed fingerprinting, `saveAndVerifyLiveConfig()` / `clearStoredLiveConfig()`, D1 `oauth_session_cache` refresh-token rotation, verified `TelemetryParser`-aligned JSON parsing (`isPlausibleSingleTripSummary()` rejects unreset cumulative `lastTripInfo.currentTrip` counters; extracts `tripCounters`, `batterySocRaw`, `batteryCapacityKwh`, `batteryEnergyKwh`, non-fabricated `null` HVAC, and standby charging state), plus local `backend/scripts/setup-togg-secrets.ts` PKCE secret setup wizard.
- `backend/src/polling/polling-engine.ts`: `runScheduledPollTick` managing `poller_state` (`next_poll_at_ms`, `lease_expires_at_ms`, `consecutive_failures`, `latest_snapshot_json` via `0003_live_vehicle_snapshot.sql`, `last_odometer_km` / `last_moving_measured_at_ms` / `pending_trip_json` via `0005_live_trip_tracking.sql`, `fast_poll_until_ms` / `fast_poll_source` via `0006_cloud_abrp_and_drive_watch.sql`, and `active_charge_json` via `0007_charging_costs.sql`) plus `telemetry_observations.battery_soc`. `computeDriveWatchStatus()` and `setDriveWatchMode()` enforce that `"Sürüş Aktif"` (manual 30-min TTL or explicit Car Bluetooth 45-min TTL) only drops non-driving polling from 5 min to 1 min and never sets `driving_state = 'DRIVING'` unless the odometer advances; `DRIVING -> PARKED` and post-drive freeze auto-clear `fast_poll_*`.
- `.github/workflows/{backend-ci-deploy,android-ci-release}.yml`: Cloud CI/CD pipelines for automated Node 24 testing + optional secret-gated Cloudflare Worker/D1 deployment and automated Android/Wear debug APK artifacts & GitHub Releases for PC-less installation.
- `backend/src/model/{hvac-aggregator,consumption-model,efficiency-scorer}.ts`: bounded-span time-weighted HVAC integration (`MIN_HVAC_COVERAGE_RATIO = 0.60`), out-of-sample Ridge expected consumption model (`ridge-hvac-v1.0` with hard train/eval leakage check; calibrates live trips without explicit HVAC flags using cabin-vs-outside thermal features when observation coverage >= `0.60`), and decoupled `0–100` (`50` = expected) efficiency scorer choosing `NORMAL_CDF` vs `EMPIRICAL_PERCENTILE` from Jarque–Bera/skew/kurtosis residual diagnostics (or withholding as `"Klima verisi yetersiz"`, `"Kısa sürüş (enerji çözünürlüğü düşük)"`, or `"Kalibrasyon sürüyor"`).
- `TripBackendApiClient` (`app/src/main/java/com/togg/companion/data/remote/TripBackendApiClient.java`), `TripEfficiencyRecord` (`.../core/TripEfficiencyRecord.java`), `CostOverviewRecord` (`.../core/CostOverviewRecord.java`), `TripHistoryActivity` (`.../ui/TripHistoryActivity.java`), and `CostTrackingActivity` (`.../ui/CostTrackingActivity.java`): HTTPS/loopback Android client supporting trips, drive-watch, cloud ABRP, and consumption cost overview / JSON file import / manual invoice add & delete / home tariff settings.

## Connected to

- **owns:** `backend/`, `TripBackendApiClient`, `TripEfficiencyRecord`, `CostOverviewRecord`, `TripHistoryActivity`, `CostTrackingActivity`
- **owned-by:** Cloudflare Cron/HTTP runtime (`backend/wrangler.toml`) and user navigation from `MainActivity` (`btn_open_trip_history`, `btn_open_cost_tracking`, `btn_settings_trip_history`, `btn_settings_cost_tracking`)
- **joins:** [abrp-sync.md](abrp-sync.md), [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md) (`trip_efficiency_backend_url`, `trip_efficiency_backend_token`, `drive_watch_*`, `car_bt_watch_*`, `cloud_abrp_*`, and isolated `EXTRA_BACKEND_POLLER_ACCOUNT` login)
- **looks-like-but-is-not:** [odometer-saf-export.md](odometer-saf-export.md) (`TripHistoryActivity` never reads `TvaApiClient` or uploads trip telemetry)

## If you change this

- **Hits:** `backend/public/{index.html,app.js,styles.css}`, `TripEfficiencyRecord`, `CostOverviewRecord`, `TripBackendApiClient`, `TripHistoryActivity`, `CostTrackingActivity`, `DirectionsPage`, `DriveWatchSyncJobService`, `backend/test/{live-togg-provider,polling-and-scoring,abrp-and-drive-watch,cost-tracking}.test.ts`, `TripEfficiencyRecordTest`, and `CostOverviewRecordTest`.
- **Does not hit:** `TvaApiClient`, `OdometerExportJobService`, `VehicleBleManager`, or `TvaClimateGrpcClient`.

## Surfaces

| Surface | Role |
|---|---|
| Web Dashboard (`backend/public/index.html`) | Top view switcher (**Yolculuklar** \| **Maliyet ve Faturalar**), read-only live vehicle snapshot bar, **Sürüş Aktif**, Turkish trip list/detail/SVG chart, plus KPI cards, daily cost table, provider bars, invoice import/add/delete, auto-detected charging sessions, and home tariff settings |
| Phone Activities (`TripHistoryActivity`, `CostTrackingActivity`) | Inline **Bulut Yolculuk Kurulumu**, **Sürüş Aktif**, trip list & score hero, and full **Tüketim Maliyeti** screen with period pills, KPI grid, `ACTION_OPEN_DOCUMENT` JSON import, manual invoice add/delete, and future Home AC tariff settings |
| Worker API (`/api/v1/trips*`, `/api/v1/status`, `/api/v1/config`, `/api/v1/drive-watch`, `/api/v1/abrp*`, `/api/v1/costs*`, `/api/v1/invoices*`) | Authenticated JSON endpoints (`TRIP_API_TOKEN` Bearer) consumed identically by Web, Android, and the weekly Drive Apps Script sync |

## See

- Source: [index.ts](../../../backend/src/index.ts), [cost-tracker.ts](../../../backend/src/costs/cost-tracker.ts), [TripHistoryActivity.java](../../../app/src/main/java/com/togg/companion/ui/TripHistoryActivity.java), [CostTrackingActivity.java](../../../app/src/main/java/com/togg/companion/ui/CostTrackingActivity.java)
- Reference: [trip-history-and-efficiency.md](../../../_shared/features/trip-history-and-efficiency.md)
