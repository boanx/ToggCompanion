-- Stores rotated Togg ID OAuth access/refresh tokens for server-side read-only polling.
-- Re-seeded automatically whenever the Cloudflare Worker secret fingerprint changes.
CREATE TABLE IF NOT EXISTS oauth_session_cache (
    source_key TEXT PRIMARY KEY,
    seed_fingerprint TEXT NOT NULL,
    access_token TEXT NOT NULL,
    refresh_token TEXT,
    access_expires_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
);
