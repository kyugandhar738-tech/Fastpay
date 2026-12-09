-- V19__merchant_profile_and_sessions.sql
-- Adds merchant user profile security metadata and active session tracking

ALTER TABLE users ADD COLUMN IF NOT EXISTS job_title VARCHAR(120) DEFAULT 'Owner';
ALTER TABLE users ADD COLUMN IF NOT EXISTS password_updated_at TIMESTAMPTZ;

UPDATE users SET password_updated_at = created_at WHERE password_updated_at IS NULL;

CREATE TABLE IF NOT EXISTS merchant_sessions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    user_id UUID REFERENCES users(id) ON DELETE CASCADE,
    token_fingerprint VARCHAR(64) NOT NULL,
    device_name VARCHAR(255) NOT NULL,
    user_agent VARCHAR(500),
    ip_address VARCHAR(64),
    last_active_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_merchant_sessions_merchant ON merchant_sessions(merchant_id, revoked_at);
CREATE UNIQUE INDEX IF NOT EXISTS idx_merchant_sessions_fingerprint
    ON merchant_sessions(merchant_id, token_fingerprint) WHERE revoked_at IS NULL;
