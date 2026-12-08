-- Phase 14 & 15: Settlement reconciliation mapping and persistent dispute lifecycle fields

ALTER TABLE settlements ADD COLUMN IF NOT EXISTS utr VARCHAR(64);
ALTER TABLE settlements ADD COLUMN IF NOT EXISTS adjustments BIGINT NOT NULL DEFAULT 0;
ALTER TABLE settlements ADD COLUMN IF NOT EXISTS currency VARCHAR(3) NOT NULL DEFAULT 'INR';
ALTER TABLE settlements ADD COLUMN IF NOT EXISTS processed_at TIMESTAMPTZ;

CREATE TABLE IF NOT EXISTS settlement_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    settlement_id UUID NOT NULL REFERENCES settlements(id),
    ledger_entry_id UUID NOT NULL UNIQUE REFERENCES ledger_entries(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_settlement_items_settlement_id ON settlement_items(settlement_id);

ALTER TABLE disputes ADD COLUMN IF NOT EXISTS evidence_text TEXT;
ALTER TABLE disputes ADD COLUMN IF NOT EXISTS evidence_submitted_at TIMESTAMPTZ;
ALTER TABLE disputes ADD COLUMN IF NOT EXISTS resolved_at TIMESTAMPTZ;
ALTER TABLE disputes ADD COLUMN IF NOT EXISTS resolution_notes TEXT;
