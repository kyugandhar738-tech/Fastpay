-- V13__outbox_claim_retry.sql
-- Adds bounded backoff retry / claim lease timestamp on outbox_events

ALTER TABLE outbox_events ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_outbox_eligible_retry ON outbox_events (status, next_retry_at, created_at);
