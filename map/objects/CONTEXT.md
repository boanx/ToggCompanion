# `objects` — Noun Clusters by Editor Intent

Object cards are grouped by **how an editor asks a question**, not by Java package layout. Jump into one cluster's generated `_index.md` and open only the cards your change touches.

| Cluster | Index | Questions it answers |
|---|---|---|
| `telemetry-cloud` | [telemetry-cloud/_index.md](telemetry-cloud/_index.md) | How do TVA Cloud auth, `VehicleInfo` REST parsing (battery, temperatures, warnings, charging kW, drive mode, trips, odometer), TVA gRPC remote climate (`tva-api.togg.cloud:9443`), and SQLite / encrypted storage work? |
| `smart-access-ble` | [smart-access-ble/_index.md](smart-access-ble/_index.md) | How do AndroidKeyStore EC P-256 keys, owner vs. shared guest certificates, dual-channel (`2413`/`2415`) BLE GATT sessions, signed SAM status/window frames, and legacy `DigitalKey` gating interact? |
| `navigation-integrations` | [navigation-integrations/_index.md](navigation-integrations/_index.md) | How are Google Maps URLs parsed and sent to TVA `Companions`/`PlannedJourneys`? How do 1-min ABRP foreground sync, SAF Odometer JSON export, and `TrumoreBridge` work? |
| `surfaces-phone-wear` | [surfaces-phone-wear/_index.md](surfaces-phone-wear/_index.md) | How do `MainActivity`, custom home card layout, masked `AppLog`, One UI home widget (`widget_map_v2.bin`), headless shortcuts/intents, and the Galaxy Watch Wear OS app + Tile read and trigger state? |
