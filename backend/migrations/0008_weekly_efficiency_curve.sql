-- 0008_weekly_efficiency_curve.sql
-- Persisted weekly Monday 06:00 Europe/Istanbul (03:00 UTC) consumption & residual distribution curve.
CREATE TABLE IF NOT EXISTS efficiency_curve_snapshots (
    source_key TEXT PRIMARY KEY,
    week_key TEXT NOT NULL,
    scheduled_cutoff_ms INTEGER NOT NULL,
    computed_at_ms INTEGER NOT NULL,
    is_bootstrap INTEGER NOT NULL DEFAULT 0,
    sample_count INTEGER NOT NULL DEFAULT 0,
    models_json TEXT NOT NULL DEFAULT '{}',
    distribution_json TEXT NOT NULL DEFAULT '{}'
);
