-- Tracks odometer movement, last moving measurement timestamp, and active currentTrip snapshot
-- so live vehicles whose REST VehicleInfo omits explicit powerState/speedKmh/isReadyToDrive
-- accurately transition PARKED <-> DRIVING (1-min cadence) and record completed trips.
ALTER TABLE poller_state ADD COLUMN last_odometer_km REAL;
ALTER TABLE poller_state ADD COLUMN last_moving_measured_at_ms INTEGER;
ALTER TABLE poller_state ADD COLUMN pending_trip_json TEXT;
ALTER TABLE telemetry_observations ADD COLUMN battery_soc REAL;
