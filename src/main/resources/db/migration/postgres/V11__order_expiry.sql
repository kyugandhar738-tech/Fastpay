-- V11__order_expiry.sql
-- Adds nullable expires_at column to orders for enforcing order expiration before payment initiation

ALTER TABLE orders ADD COLUMN IF NOT EXISTS expires_at TIMESTAMPTZ;
