-- V15__payment_link_redemption.sql
-- Enforces atomic single-use / bounded max_uses tracking with optimistic locking on payment_links

ALTER TABLE payment_links ADD COLUMN IF NOT EXISTS max_uses INTEGER NOT NULL DEFAULT 1;
ALTER TABLE payment_links ADD COLUMN IF NOT EXISTS used_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE payment_links ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
