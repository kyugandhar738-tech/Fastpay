-- V16__merchant_config_tables.sql
-- Moves merchant netbanking bank toggles and team member records from in-memory maps to PostgreSQL

CREATE TABLE IF NOT EXISTS merchant_netbanking_banks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    merchant_id UUID NOT NULL,
    bank_code VARCHAR(32) NOT NULL,
    bank_name VARCHAR(120) NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'ENABLED',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_merchant_netbanking_code UNIQUE (merchant_id, bank_code)
);

CREATE TABLE IF NOT EXISTS merchant_team_members (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    merchant_id UUID NOT NULL,
    email VARCHAR(255) NOT NULL,
    name VARCHAR(255) NOT NULL,
    role VARCHAR(50) NOT NULL DEFAULT 'MEMBER',
    status VARCHAR(30) NOT NULL DEFAULT 'INVITED',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_merchant_team_email UNIQUE (merchant_id, email)
);

CREATE INDEX IF NOT EXISTS idx_merchant_nb_merchant ON merchant_netbanking_banks (merchant_id);
CREATE INDEX IF NOT EXISTS idx_merchant_team_merchant ON merchant_team_members (merchant_id);
