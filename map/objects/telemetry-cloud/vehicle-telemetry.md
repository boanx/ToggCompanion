---
type: object
cluster: telemetry-cloud
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/VehicleTelemetry.java
description: Immutable vehicle snapshot model plus strict ChargingInfo and DriveMode domain rules
---

# VehicleTelemetry (`ChargingInfo`, `DriveMode`)

Immutable vehicle state snapshot (`VehicleTelemetry`) paired with strict charging (`ChargingInfo`) and drive-mode (`DriveMode`) rules used across phone UI, SQLite, widget, ABRP, SAF odometer export, and Wear sync.

## Why this shape

- Separates unknown cloud values (`chargingPowerKw = -1`, `DriveMode = "UNKNOWN"`, coordinates `0.0, 0.0`) from real measurements so missing TVA fields never render fake defaults like `11 kW`, `Comfort`, or sample odometer/GPS numbers.
- Distinguishes the vehicle's own publish timestamp (`vehicleUpdatedAt`) from the phone's HTTP poll timestamp (`timestamp` / `lastRefresh`).

## Shape

- `VehicleTelemetry` (`app/src/main/java/com/togg/companion/core/VehicleTelemetry.java:9`), `TripData`, and `ExtraTelemetry`: immutable fields with `withSmartAccessStatus` (preserving individual BLE open windows `windowOpenFL/FR/RL/RR`, proximity gates `bleInRange`/`bleCanStart`/`bleCanTrunkOpen`/`bleCanWindowControl`, and `blePowerState` alongside Cloud `batteryTempCelsius`, `batteryCycleCount`, `brakeWarning`, `engineWarning`, `cpdDetected`, and `firmwareVersion`), `withClimate`, `withLock`, `withDriveMode`, `withTrunk`, `withReadyToDrive`, `getOpenWindowsSummary()`, `hasKnownTireTemp()`, and BAR→PSI helpers.
- `ChargingInfo` (`app/src/main/java/com/togg/companion/core/ChargingInfo.java:8`): recognizes `CHRGMODE_CHARGE` (`:55`) vs. `CHRGMODE_STANDBY` (`:58`), keeps `-1` for unknown kW (`:10`, `:72`), and emits `"Şarj oluyor"` without invented kW when power is absent (`:14`).
- `DriveMode` (`app/src/main/java/com/togg/companion/core/DriveMode.java:4`): canonicalizes textual modes (`ECO`, `COMFORT`, `SPORT`, `UNKNOWN`) via `canonical()` (`:6`) and localized `label()` (`:19`).

## Connected to

- **owns:** `VehicleTelemetry.TripData`, `ChargingInfo`, `DriveMode`
- **owned-by:** [telemetry-parser.md](telemetry-parser.md)
- **joins:** [auth-and-local-storage.md](auth-and-local-storage.md), [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md), [../surfaces-phone-wear/home-screen-widget.md](../surfaces-phone-wear/home-screen-widget.md), [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md)
- **looks-like-but-is-not:** `SmartAccessProtocol.RawStatus` in [../smart-access-ble/smart-access-protocol-session.md](../smart-access-ble/smart-access-protocol-session.md) (signed local BLE lock/power bitmask, merged only via `withSmartAccessStatus`)

## If you change this

- **Hits:** [telemetry-parser.md](telemetry-parser.md), [auth-and-local-storage.md](auth-and-local-storage.md) (`TelemetryDatabaseHelper` columns & `SecureTokenStorage` active snapshot), [../navigation-integrations/abrp-sync.md](../navigation-integrations/abrp-sync.md), [../surfaces-phone-wear/wear-os-companion.md](../surfaces-phone-wear/wear-os-companion.md) (`WatchTelemetry` projection).
- **Does not hit:** [../smart-access-ble/smart-access-protocol-session.md](../smart-access-ble/smart-access-protocol-session.md) BLE frame wire encoding (BLE never carries battery/range/trip telemetry).

## Surfaces

| Surface | Role |
|---|---|
| `TelemetryParser` & `VehicleBleManager` | Creates or derives updated immutable `VehicleTelemetry` instances |
| `TelemetryDatabaseHelper` & `SecureTokenStorage` | Persists and reloads latest snapshot across app/widget/job restarts |
| `MainActivity`, `ToggAppWidgetProvider`, `WearSyncManager`, `AbrpClient`, `OdometerExportJobService` | Reads fields for display and external sync |

## See

- Source: [VehicleTelemetry.java](../../../app/src/main/java/com/togg/companion/core/VehicleTelemetry.java)
- Reference: [charging-power.md](../../../_shared/features/charging-power.md)
