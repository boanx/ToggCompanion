-- 0006_cloud_abrp_and_drive_watch.sql
-- Adds 1-minute pre-drive watch state to poller_state (reduces poll timer without marking DRIVING)
-- and stores optional cloud ABRP live telemetry push configuration.

ALTER TABLE poller_state ADD COLUMN fast_poll_until_ms INTEGER NOT NULL DEFAULT 0;
ALTER TABLE poller_state ADD COLUMN fast_poll_source TEXT;

CREATE TABLE IF NOT EXISTS abrp_config (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    enabled INTEGER NOT NULL DEFAULT 0,
    token TEXT NOT NULL DEFAULT '',
    capacity_kwh REAL NOT NULL DEFAULT 88.5,
    last_sent_vehicle_measured_at_ms INTEGER,
    last_sent_at_ms INTEGER,
    last_status TEXT,
    last_error TEXT,
    updated_at_ms INTEGER NOT NULL
);
