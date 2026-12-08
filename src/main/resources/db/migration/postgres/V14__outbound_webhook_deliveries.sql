-- V14__outbound_webhook_deliveries.sql
-- Tracks outbound merchant webhook delivery attempts, retries, and HTTP results

CREATE TABLE IF NOT EXISTS webhook_deliveries (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    webhook_id VARCHAR(64) NOT NULL,
    merchant_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    event_id VARCHAR(100) NOT NULL,
    target_url VARCHAR(500) NOT NULL,
    payload_json TEXT NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    http_status INTEGER,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ,
    last_error VARCHAR(500),
    delivered_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_wh_deliv_eligible ON webhook_deliveries (status, next_retry_at, created_at);
CREATE INDEX IF NOT EXISTS idx_wh_deliv_merchant ON webhook_deliveries (merchant_id, created_at);
CREATE INDEX IF NOT EXISTS idx_wh_deliv_webhook ON webhook_deliveries (webhook_id, created_at);
