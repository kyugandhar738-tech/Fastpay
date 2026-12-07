-- V10__align_full_schema.sql
-- Unifies PostgreSQL Flyway schema under classpath:db/migration/postgres for strict ddl-auto=validate

-- 1. Align existing tables with JPA @Entity columns
ALTER TABLE payments ADD COLUMN IF NOT EXISTS customer_id UUID;
ALTER TABLE payments ADD COLUMN IF NOT EXISTS razorpay_order_id VARCHAR(100);
ALTER TABLE payments ADD COLUMN IF NOT EXISTS upi_reference_id VARCHAR(100);
ALTER TABLE payments ADD COLUMN IF NOT EXISTS vpa VARCHAR(100);
ALTER TABLE payments ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE refunds ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE ledger_entries ADD COLUMN IF NOT EXISTS correlation_id VARCHAR(255);

ALTER TABLE settlements ADD COLUMN IF NOT EXISTS currency VARCHAR(3) NOT NULL DEFAULT 'INR';
ALTER TABLE settlements ADD COLUMN IF NOT EXISTS adjustments BIGINT NOT NULL DEFAULT 0;
ALTER TABLE settlements ADD COLUMN IF NOT EXISTS processed_at TIMESTAMPTZ;

-- 2. Users & Audit Logs
CREATE TABLE IF NOT EXISTS users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email VARCHAR(255) UNIQUE NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    name VARCHAR(255) NOT NULL,
    phone VARCHAR(20),
    role VARCHAR(50) NOT NULL DEFAULT 'OWNER',
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    is_email_verified BOOLEAN NOT NULL DEFAULT FALSE,
    is_mobile_verified BOOLEAN NOT NULL DEFAULT FALSE,
    two_factor_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    audit_id VARCHAR(64) UNIQUE NOT NULL,
    merchant_id UUID REFERENCES merchants(id),
    user_id UUID,
    user_name VARCHAR(255),
    action VARCHAR(100) NOT NULL,
    resource_type VARCHAR(50) NOT NULL,
    resource_id VARCHAR(100),
    ip_address VARCHAR(50),
    user_agent TEXT,
    before_data JSONB,
    after_data JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 3. Payment & Refund Execution Attempts
CREATE TABLE IF NOT EXISTS payment_attempts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    attempt_id VARCHAR(64) UNIQUE NOT NULL,
    payment_id UUID NOT NULL REFERENCES payments(id),
    method VARCHAR(50) NOT NULL,
    provider VARCHAR(50) NOT NULL,
    status VARCHAR(30) NOT NULL,
    amount BIGINT NOT NULL,
    attempt_number INT DEFAULT 1,
    latency_ms INT DEFAULT 0,
    is_safe_failover BOOLEAN DEFAULT FALSE,
    failure_code VARCHAR(50),
    failure_reason VARCHAR(255),
    provider_reference VARCHAR(100),
    metadata JSONB,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ
);

CREATE TABLE IF NOT EXISTS refund_attempts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    attempt_id VARCHAR(64) UNIQUE NOT NULL,
    refund_id UUID NOT NULL REFERENCES refunds(id),
    provider VARCHAR(50) NOT NULL,
    status VARCHAR(30) NOT NULL,
    amount BIGINT NOT NULL,
    latency_ms INT DEFAULT 0,
    error_code VARCHAR(50),
    error_description VARCHAR(255),
    provider_reference VARCHAR(100),
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ
);

-- 4. Payment Links, Invoices, Disputes, Merchant Webhooks
CREATE TABLE IF NOT EXISTS payment_links (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    payment_link_id VARCHAR(64) UNIQUE NOT NULL,
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    customer_id UUID REFERENCES customers(id),
    order_id UUID REFERENCES orders(id),
    amount BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'INR',
    description TEXT,
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    short_code VARCHAR(50) UNIQUE NOT NULL,
    allow_partial_payment BOOLEAN NOT NULL DEFAULT FALSE,
    amount_collected BIGINT NOT NULL DEFAULT 0,
    expires_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS invoices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    invoice_id VARCHAR(64) UNIQUE NOT NULL,
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    customer_id UUID REFERENCES customers(id),
    payment_link_id UUID REFERENCES payment_links(id),
    invoice_number VARCHAR(100) NOT NULL,
    subtotal BIGINT NOT NULL,
    discount BIGINT NOT NULL DEFAULT 0,
    tax BIGINT NOT NULL DEFAULT 0,
    total BIGINT NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'INR',
    status VARCHAR(30) NOT NULL DEFAULT 'DRAFT',
    issue_date DATE NOT NULL DEFAULT CURRENT_DATE,
    due_date DATE,
    notes TEXT,
    terms TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS disputes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    dispute_id VARCHAR(64) UNIQUE NOT NULL,
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    payment_id UUID NOT NULL REFERENCES payments(id),
    customer_id UUID REFERENCES customers(id),
    amount BIGINT NOT NULL,
    reason VARCHAR(255) NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'NEEDS_RESPONSE',
    response_deadline TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS webhooks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    webhook_id VARCHAR(64) UNIQUE NOT NULL,
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    url VARCHAR(500) NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    secret_encrypted VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS webhook_inbound_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider VARCHAR(50) NOT NULL,
    provider_event_id VARCHAR(100) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'PROCESSED',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_webhook_inbound UNIQUE (provider, provider_event_id)
);

-- 5. Orchestration & Smart Routing Tables
CREATE TABLE IF NOT EXISTS payment_providers (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider_code VARCHAR(50) UNIQUE NOT NULL,
    name VARCHAR(100) NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    priority INT NOT NULL DEFAULT 10,
    base_fee_paise BIGINT NOT NULL DEFAULT 0,
    percentage_fee NUMERIC(5, 2) NOT NULL DEFAULT 0.00,
    supported_methods JSONB NOT NULL DEFAULT '["CARD", "UPI", "NETBANKING"]'::jsonb,
    configuration JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS routing_rules (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(100) NOT NULL,
    merchant_id UUID REFERENCES merchants(id),
    payment_method VARCHAR(50),
    min_amount BIGINT DEFAULT 0,
    max_amount BIGINT DEFAULT 100000000,
    target_provider VARCHAR(50) NOT NULL,
    priority INT NOT NULL DEFAULT 1,
    weight INT NOT NULL DEFAULT 100,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    conditions JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS routing_decisions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    decision_id VARCHAR(64) UNIQUE NOT NULL,
    payment_id UUID NOT NULL REFERENCES payments(id),
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    chosen_provider VARCHAR(50) NOT NULL,
    rule_applied_id UUID REFERENCES routing_rules(id),
    algorithm VARCHAR(50) NOT NULL DEFAULT 'WEIGHTED_MULTI_FACTOR',
    scores_json JSONB NOT NULL,
    reasons TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 6. Financial Integrity & Performance Indexes
CREATE UNIQUE INDEX IF NOT EXISTS uq_payments_active_order
    ON payments(order_id)
    WHERE status IN ('PROCESSING', 'PENDING', 'SUCCESS', 'UNKNOWN', 'SETTLEMENT_PENDING', 'SETTLED');

CREATE UNIQUE INDEX IF NOT EXISTS uq_ledger_payment_type
    ON ledger_entries(payment_id, type)
    WHERE payment_id IS NOT NULL AND refund_id IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_ledger_refund_type
    ON ledger_entries(refund_id, type)
    WHERE refund_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_payments_provider_ref ON payments(provider_payment_id);
CREATE INDEX IF NOT EXISTS idx_payments_order ON payments(order_id);
CREATE INDEX IF NOT EXISTS idx_payment_attempts_payment ON payment_attempts(payment_id);
CREATE INDEX IF NOT EXISTS idx_refund_attempts_refund ON refund_attempts(refund_id);
CREATE INDEX IF NOT EXISTS idx_routing_rules_merchant ON routing_rules(merchant_id);
CREATE INDEX IF NOT EXISTS idx_routing_decisions_payment ON routing_decisions(payment_id);
CREATE INDEX IF NOT EXISTS idx_audit_logs_merchant ON audit_logs(merchant_id);
CREATE INDEX IF NOT EXISTS idx_webhook_inbound_created ON webhook_inbound_events(created_at);

-- 7. Seed Default Providers
INSERT INTO payment_providers (provider_code, name, is_active, priority, base_fee_paise, percentage_fee, supported_methods)
VALUES
    ('PSP_A', 'Mock PSP-A (High Reliability)', TRUE, 10, 500, 1.50, '["CARD", "UPI", "NETBANKING", "WALLET"]'::jsonb),
    ('PSP_B', 'Mock PSP-B (Low Latency)', TRUE, 9, 300, 1.20, '["CARD", "UPI", "NETBANKING", "EMI"]'::jsonb),
    ('PSP_C', 'Mock PSP-C (Cost Optimized)', TRUE, 8, 200, 0.90, '["CARD", "UPI", "NETBANKING"]'::jsonb),
    ('RAZORPAY', 'Razorpay Production Gateway', TRUE, 5, 400, 2.00, '["CARD", "UPI", "NETBANKING"]'::jsonb),
    ('UPI_QR', 'FastPay Native UPI QR Engine', TRUE, 7, 0, 0.00, '["UPI"]'::jsonb)
ON CONFLICT (provider_code) DO NOTHING;

INSERT INTO provider_health (provider, status, consecutive_failures)
VALUES
    ('PSP_A', 'HEALTHY', 0),
    ('PSP_B', 'HEALTHY', 0),
    ('PSP_C', 'HEALTHY', 0)
ON CONFLICT (provider) DO NOTHING;
