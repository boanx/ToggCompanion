-- 0007_charging_costs.sql
-- Consumption cost tracking: charging invoices (compatible with weekly Drive JSON summaries),
-- historical odometer anchors, auto-detected charging sessions, and future-ready home tariff settings.

ALTER TABLE poller_state ADD COLUMN active_charge_json TEXT;

CREATE TABLE IF NOT EXISTS charging_invoices (
    id TEXT PRIMARY KEY,
    dedup_key TEXT NOT NULL UNIQUE,
    invoice_no TEXT NOT NULL DEFAULT '',
    charged_date TEXT,
    charged_at_ms INTEGER,
    provider TEXT NOT NULL,
    entry_type TEXT NOT NULL DEFAULT 'sarj',
    kwh REAL NOT NULL DEFAULT 0,
    total_try REAL NOT NULL DEFAULT 0,
    unit_price_try REAL,
    pdf_available INTEGER NOT NULL DEFAULT 0,
    source_note TEXT NOT NULL DEFAULT '',
    odometer_km REAL,
    created_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_charging_invoices_date
    ON charging_invoices(charged_date DESC, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS odometer_anchors (
    anchor_date TEXT PRIMARY KEY,
    odometer_km REAL NOT NULL,
    source TEXT NOT NULL DEFAULT 'import',
    updated_at_ms INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS charging_sessions (
    id TEXT PRIMARY KEY,
    source_key TEXT NOT NULL,
    started_measured_at_ms INTEGER NOT NULL,
    ended_measured_at_ms INTEGER NOT NULL,
    charged_date TEXT NOT NULL,
    odometer_km REAL,
    soc_start REAL,
    soc_end REAL,
    estimated_kwh REAL NOT NULL DEFAULT 0,
    max_power_kw REAL,
    latitude REAL,
    longitude REAL,
    is_home INTEGER NOT NULL DEFAULT 0,
    matched_invoice_id TEXT,
    estimated_cost_try REAL,
    created_at_ms INTEGER NOT NULL,
    UNIQUE(source_key, started_measured_at_ms)
);

CREATE INDEX IF NOT EXISTS idx_charging_sessions_date
    ON charging_sessions(charged_date DESC, ended_measured_at_ms DESC);

CREATE TABLE IF NOT EXISTS cost_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    home_charging_enabled INTEGER NOT NULL DEFAULT 0,
    home_tariff_try_per_kwh REAL NOT NULL DEFAULT 2.59,
    home_ac_loss_pct REAL NOT NULL DEFAULT 10.0,
    home_lat REAL,
    home_lon REAL,
    home_radius_m REAL NOT NULL DEFAULT 150.0,
    fallback_try_per_kwh REAL NOT NULL DEFAULT 9.50,
    include_gift_cards INTEGER NOT NULL DEFAULT 1,
    include_idle_fees INTEGER NOT NULL DEFAULT 1,
    updated_at_ms INTEGER NOT NULL
);
