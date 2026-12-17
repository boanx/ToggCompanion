-- Adds optional JSON snapshot of the latest read-only vehicle telemetry poll
-- so the web dashboard displays Battery/Range/12V/Temp/Location without extra queries or vehicle commands.
ALTER TABLE poller_state ADD COLUMN latest_snapshot_json TEXT;
