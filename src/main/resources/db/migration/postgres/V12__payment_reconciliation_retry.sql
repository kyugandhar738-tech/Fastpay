-- V12__payment_reconciliation_retry.sql
-- Adds bounded reconciliation retry tracking columns on payments

ALTER TABLE payments ADD COLUMN IF NOT EXISTS reconciliation_attempts INTEGER NOT NULL DEFAULT 0;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS next_retry_at TIMESTAMPTZ;
CREATE INDEX IF NOT EXISTS idx_payments_recon_eligible ON payments (status, next_retry_at, updated_at);
