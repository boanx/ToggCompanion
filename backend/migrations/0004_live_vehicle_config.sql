-- Stores vehicle polling credentials provisioned directly from the Togg Companion mobile app.
-- Single-row table (id = 1) protected behind constant-time TRIP_API_TOKEN Bearer authentication.
CREATE TABLE IF NOT EXISTS live_vehicle_config (
  id INTEGER PRIMARY KEY CHECK (id = 1),
  vin TEXT NOT NULL,
  owner_id TEXT NOT NULL DEFAULT '',
  refresh_token TEXT NOT NULL,
  updated_at_ms INTEGER NOT NULL
);
