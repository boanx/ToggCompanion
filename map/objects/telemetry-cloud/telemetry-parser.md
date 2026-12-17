---
type: object
cluster: telemetry-cloud
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/TelemetryParser.java
description: Defensive TVA VehicleInfo JSON parser normalizing charging, trips, odometer, and timestamps
---

# TelemetryParser

Stateless JSON-to-domain parser converting TVA `VehicleInfo` responses into [vehicle-telemetry.md](vehicle-telemetry.md) without inventing fallback values when optional telemetry blocks are absent.

## Why this shape

- TVA `VehicleInfo` payloads vary across firmware/charging states (nested arrays, textual booleans, `CHRGMODE_*` enums, split hour+minute vs. total-minute trip fields). Isolating normalization here prevents UI, widget, and background services from diverging on unit conversions.

## Shape

- `TelemetryParser.parse(jsonString, defaultVin, defaultPlate)` (`app/src/main/java/com/togg/companion/core/TelemetryParser.java:31`): extracts `plateNumber`, HV/12V battery + pack `temperature`/`cycle`, `ChargingInfo` state & kW, `DriveMode`, true total odometer, `odometerStatus.odometerStatusContent.{insideTemp,outsideTemp}` (`Double.NaN` when absent so HV battery temperature never leaks into cabin temperature), three trip buckets (`currentTrip`, `lastChargeTrip`, `myTrip`), tire pressures + SNA-guarded tire temperatures (`UNKNOWN_TIRE_TEMP` on sentinels like `402.8`), `NO_FAILURE`-safe 4-wheel `tirePressureSensors` status, `breakWarning`/`engineWarning`, `cpdInfo`, `versionInfo.version`, and GPS coordinates (`0,0` when unknown).
- `parseTimestamp(val, fallback)` (`:575`): normalizes epoch seconds/milliseconds and ISO/Turkish timestamps for `vehicleUpdatedAt`.
- `createDemoSnapshot(vin, plate)` (`:655`): explicit simulation-only factory used strictly when demo mode is active.

## Connected to

- **owns:** JSON extraction and unit normalization rules tested in `TelemetryParserTest`
- **owned-by:** [tva-api-client.md](tva-api-client.md)
- **joins:** [vehicle-telemetry.md](vehicle-telemetry.md)
- **looks-like-but-is-not:** `SmartAccessProtocol.decodeSignedStatus` in [../smart-access-ble/smart-access-protocol-session.md](../smart-access-ble/smart-access-protocol-session.md) (binary BLE status frame decoder)

## If you change this

- **Hits:** [vehicle-telemetry.md](vehicle-telemetry.md), `app/src/test/java/com/togg/companion/core/TelemetryParserTest.java`, [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md) (`myTrip.avgConsumption` feeding ABRP), and [../navigation-integrations/odometer-saf-export.md](../navigation-integrations/odometer-saf-export.md) (`odometerKm` & `vehicleUpdatedAt`).
- **Does not hit:** [tva-api-client.md](tva-api-client.md) OAuth token refresh or `Companions` route transfer payloads.

## Surfaces

| Surface | Role |
|---|---|
| `TvaApiClient.fetchTelemetry` | Calls `TelemetryParser.parse` on HTTP 200 `VehicleInfo` JSON |
| `MainActivity` (demo mode only) | Calls `createDemoSnapshot` when explicit demo mode is enabled |
| `TelemetryParserTest` | JVM regression suite for charging, drive mode, odometer, and trip duration |

## See

- Source: [TelemetryParser.java](../../../app/src/main/java/com/togg/companion/core/TelemetryParser.java)
- Reference: [trip-duration.md](../../../_shared/features/trip-duration.md)
