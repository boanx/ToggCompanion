-- Cloudflare D1 schema for Togg Companion Trip History & Efficiency
-- Separates vehicle_measured_at_ms from backend receipt/recorded timestamps,
-- enforces next_poll_at_ms + lease expiry, and deduplicates completed trips.

CREATE TABLE IF NOT EXISTS poller_state (
    id TEXT PRIMARY KEY,
    driving_state TEXT NOT NULL DEFAULT 'UNKNOWN',
    next_poll_at_ms INTEGER NOT NULL DEFAULT 0,
    lease_owner TEXT,
    lease_expires_at_ms INTEGER NOT NULL DEFAULT 0,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    last_attempt_at_ms INTEGER,
    last_success_receipt_at_ms INTEGER,
    last_vehicle_measured_at_ms INTEGER,
    last_seen_completed_key TEXT,
    active_drive_started_measured_at_ms INTEGER,
    active_drive_start_lat REAL,
    active_drive_start_lon REAL,
    last_error_code TEXT,
    updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS telemetry_observations (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    source_key TEXT NOT NULL,
    vehicle_measured_at_ms INTEGER NOT NULL,
    received_at_ms INTEGER NOT NULL,
    driving_state TEXT NOT NULL,
    speed_kmh REAL,
    odometer_km REAL,
    latitude REAL,
    longitude REAL,
    outside_temp_c REAL,
    cabin_temp_c REAL,
    setpoint_temp_c REAL,
    hvac_active INTEGER,
    hvac_auto INTEGER,
    fan_speed INTEGER,
    UNIQUE(source_key, vehicle_measured_at_ms)
);

CREATE INDEX IF NOT EXISTS idx_obs_source_measured
    ON telemetry_observations(source_key, vehicle_measured_at_ms);

CREATE TABLE IF NOT EXISTS trips (
    id TEXT PRIMARY KEY,
    source_key TEXT NOT NULL,
    dedup_key TEXT NOT NULL UNIQUE,
    source_trip_id TEXT,
    started_measured_at_ms INTEGER,
    ended_measured_at_ms INTEGER NOT NULL,
    recorded_at_ms INTEGER NOT NULL,
    duration_minutes REAL NOT NULL,
    distance_km REAL NOT NULL,
    actual_consumption_kwh_per_100km REAL NOT NULL,
    avg_speed_kmh REAL,
    start_lat REAL,
    start_lon REAL,
    end_lat REAL,
    end_lon REAL,
    route_bearing_deg REAL,
    route_sector TEXT,
    outside_temp_mean_c REAL,
    cabin_temp_start_c REAL,
    cabin_temp_end_c REAL,
    setpoint_mean_c REAL,
    heating_degree_minutes REAL,
    cooling_degree_minutes REAL,
    warmup_cooldown_delta_c REAL,
    hvac_active_ratio REAL,
    hvac_auto_ratio REAL,
    fan_speed_time_weighted REAL,
    hvac_summary TEXT NOT NULL,
    hvac_segments_json TEXT NOT NULL,
    observation_count INTEGER NOT NULL DEFAULT 0,
    observation_coverage_ratio REAL NOT NULL DEFAULT 0,
    hvac_coverage_ratio REAL NOT NULL DEFAULT 0,
    expected_consumption_kwh_per_100km REAL,
    residual_kwh_per_100km REAL,
    efficiency_score INTEGER,
    scoring_method TEXT,
    score_withheld_reason TEXT,
    data_status_label TEXT NOT NULL,
    model_version TEXT NOT NULL,
    calibration_trip_count INTEGER NOT NULL DEFAULT 0,
    captured_between_polls INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_trips_source_ended
    ON trips(source_key, ended_measured_at_ms DESC);

CREATE TABLE IF NOT EXISTS synthetic_cursor (
    source_key TEXT PRIMARY KEY,
    scenario_name TEXT NOT NULL,
    step_index INTEGER NOT NULL DEFAULT 0,
    updated_at_ms INTEGER NOT NULL
);
