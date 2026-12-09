# FastPay Architecture

## System Overview

FastPay is a payment orchestration platform built with **Spring Boot 3.3.4 (Java 21)** and two **Next.js 14 (React 18, TypeScript, Tailwind CSS)** web applications:

1. **`customer-frontend` (Port 3000)**: Hosted checkout application (`/checkout/[orderId]`, `/checkout/[orderId]/upi`, `/card`, `/netbanking`, `/processing`, `/success`, `/failed`, `/uncertain`, and `/pay/[shortCode]`).
2. **`merchant-frontend` (Port 3001)**: Merchant operations console (`/login`, `/onboarding`, `/dashboard`, `/payments`, `/orders`, `/refunds`, `/settlements`, `/disputes`, `/webhooks`, `/developers/api-keys`, `/links`, `/payment-methods/netbanking`, `/team`, `/audit-logs`, `/reconciliation`).
3. **Backend (`src/`, Port 8080)**: Single-module Spring Boot application with modular domain packages, dual datasource persistence, distributed locking, asynchronous outbox/messaging, and multi-PSP routing.

## High-Level Component Diagram

```mermaid
flowchart TD
    CF["Customer Frontend (Next.js :3000)"] -->|"REST + X-Checkout-Token"| API["Spring Security Filter Chain (:8080)"]
    MF["Merchant Frontend (Next.js :3001)"] -->|"REST + JWT Bearer / API Key"| API
    PSP["PSP Webhooks (Razorpay / Cashfree / Mock)"] -->|"HMAC-SHA256 Signed POST"| WHC["WebhookController"]

    API --> CTRL["REST Controllers (Orders, Payments, Refunds, Merchant, Checkout)"]
    WHC --> WHS["WebhookService + WebhookSignatureVerifier"]

    CTRL --> IDEM["IdempotencyService + RedisIdempotencyLockService"]
    CTRL --> SVC["Core Services (Order, Payment, Refund, Settlement, Dispute)"]
    SVC --> SM["PaymentStateMachine"]
    SVC --> ROUTER["ProviderRouter + PaymentProvider Adapters"]

    ROUTER --> RZP["RazorpayProvider"]
    ROUTER --> CF_PSP["CashfreeProvider"]
    ROUTER --> UPI["UpiPaymentProvider / MockProviders"]

    SVC --> PG[("PostgreSQL Primary OLTP")]
    SVC --> OUTBOX["OutboxEventRepository (Same DB Tx)"]
    SVC --> LEDGER["LedgerService + FeePolicy"]
    SVC --> HIST["PaymentHistorianService -> MySQL"]

    OUTBOX --> RELAY["OutboxRelayScheduler (Claim-Publish-Ack)"]
    RELAY --> RMQ["RabbitMQ Exchange"]
    RELAY --> SSE_PUB["PaymentPushNotificationService (+ Redis Pub/Sub)"]
    RELAY --> OUT_WH["OutboundWebhookService (HMAC + SSRF Guard)"]
```

## Persistence & Infrastructure Topology

| Component | Purpose | Configuration |
|---|---|---|
| **PostgreSQL** (`postgresDataSource`) | Primary transactional OLTP store: `merchants`, `orders`, `payments`, `payment_attempts`, `refunds`, `refund_attempts`, `ledger_entries`, `settlements`, `settlement_items`, `disputes`, `outbox_events`, `webhooks`, `webhook_deliveries`, `payment_links`, `merchant_api_keys`, `merchant_netbanking_banks`, `merchant_team_members` | `PostgresConfig` + Flyway `classpath:db/migration/postgres` (`V1..V17`) |
| **MySQL** (`mysqlDataSource`) | Historian audit/event store: `webhook_events`, `payment_events`, `provider_health_logs` | `MysqlConfig` + Flyway `classpath:db/migration/mysql` (`V1`) |
| **Redis** (`StringRedisTemplate`) | Distributed idempotency locks (`RedisIdempotencyLockService`), login rate limiting (`LoginRateLimiterService`), and multi-instance SSE fan-out (`SseRedisPubSubConfig`) | `spring.data.redis` |
| **RabbitMQ** | Durable asynchronous domain event messaging via `RabbitMQConfig` (`OutboxRelayScheduler`) | `spring.rabbitmq` |
| **Elasticsearch** | Analytics indexing pipeline (excluded in `test` profile when cluster unavailable) | `ElasticsearchConfig` |

## Cross-Cutting Guarantees

- **No External HTTP Calls Inside DB Transactions**: `PaymentOrchestrator`, `RefundService`, `PaymentReconciliationScheduler`, `OutboxRelayScheduler`, and `OutboundWebhookService` claim state with short transactions, release DB locks, call external HTTP/broker endpoints outside `@Transactional`, and persist outcomes in short subsequent transactions.
- **UTC Time Alignment**: `PaymentPlatformApplication`, `PostgresConfig`, `MysqlConfig`, and `application.yml` (`hibernate.jdbc.time_zone: UTC`) standardize timestamps to UTC.
- **Strict Tenant Isolation**: Authenticated merchant requests extract `merchantId` from `MerchantAuthenticationToken` (`SecurityContextHolder`), verified by `ApiKeyAuthenticationFilter`. Checkout endpoints enforce HMAC-signed scoped `CheckoutTokenService` tokens (`X-Checkout-Token`).

## Architectural Decisions (QA Remediation)

- **ADR-01 — Obsolete `provider_health_logs` MySQL Table (`BUG-QA-04`):** `src/main/resources/db/migration/mysql/V1__historian_schema.sql` creates `provider_health_logs`, which has no JPA entity in `com.thirdprd.payment.historian.entity`. Active provider health state is stored in PostgreSQL `provider_health` (`ProviderHealth` updated by `ProviderHealthEngine.syncHealthStatusWithDb`), while sliding-window latency and failure metrics are maintained in memory by `ProviderHealthEngine` (`/api/v1/routing/providers/health`). `provider_health_logs` is therefore obsolete; `V1__historian_schema.sql` is preserved untouched to protect Flyway checksums and existing schemas, and no unused JPA entity is introduced.
- **ADR-02 — Separate Resilience4j `CircuitBreakerRegistry` Instances (`BUG-ADV-03`):** `ProviderRouter` maintains a dedicated execution `CircuitBreakerRegistry` for fallback routing (reused across all adapters including `CashfreeProvider`, with automatic `OPEN -> HALF_OPEN` transitions enabled), while `ProviderHealthEngine` maintains its own `CircuitBreakerRegistry` for health telemetry and `provider_health` DB syncing. Sharing a single `CircuitBreaker` instance across both would double-count calls (`executeSupplier(...)` plus `recordHealthTelemetry(...)`), and `PaymentOrchestrator` intentionally avoids declarative `@CircuitBreaker` annotations so `UNKNOWN` upstream timeouts are verified before any failover attempt.
