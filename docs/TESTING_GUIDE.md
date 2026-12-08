# Testing Guide

## Test Profiles & Environments

- **Backend (`test` profile — `src/test/resources/application-test.yml`)**:
  - Uses dual H2 in-memory databases: `MODE=PostgreSQL` (`testdb`) and `MODE=MySQL` (`testdb_historian`).
  - Disables RabbitMQ listener auto-startup and Elasticsearch repositories so tests run deterministically offline without external brokers.
  - Note on Windows IDE builds: if Eclipse JDT writes stale class files under `target/`, clear compiled directories before invoking Maven:

```powershell
Remove-Item -Path "target\classes\com","target\classes\db","target\test-classes\com" -Recurse -Force -ErrorAction SilentlyContinue
mvn test "-Dspring.profiles.active=test"
```

## Suite Breakdown

1. **Core Payment Lifecycle, Idempotency & Concurrency**:
   - `PaymentLifecycleValidationIntegrationTest` (order expiry, currency mismatch/whitelist, UTC alignment)
   - `IdempotencyComprehensiveIntegrationTest`, `IdempotencyConcurrencyIntegrationTest`, `IdempotencyLockInterruptIntegrationTest`, `IdempotencyServiceTest` (payload conflict `409`, Lua lock token ownership, Redis outage fallback, Postgres crash recovery)
   - `CheckoutSecurityAndPaymentLinkIntegrationTest` (atomic single/multi-use `PaymentLink` redemption, `X-Checkout-Token` enforcement)
2. **PSP Adapters, Webhooks & Outbox**:
   - `CashfreeProviderTest` (`MockRestServiceServer` HTTP contract tests + Base64 HMAC webhook tests; *note: live Cashfree Sandbox testing requires real `CASHFREE_APP_ID`/`CASHFREE_SECRET_KEY`/`CASHFREE_WEBHOOK_SECRET`*)
   - `RazorpayProviderTest`, `ProviderRouterTest`, `MockPaymentProviderTest`
   - `WebhookIntegrationTest`, `WebhookServiceTest`, `OutboundWebhookIntegrationTest` (SSRF rejection, HMAC signing, backoff retries, delivery logs)
   - `OutboxRelayComprehensiveIntegrationTest`, `DlqAndResilienceIntegrationTest`
3. **Accounting, Settlements, Disputes & Reconciliation**:
   - `LedgerComprehensiveIntegrationTest`, `AuditSecurityAndLedgerFixesIntegrationTest`
   - `SettlementIntegrationTest`, `DisputeIntegrationTest`
   - `PaymentReconciliationSchedulerIntegrationTest`, `PaymentReconciliationIntegrationTest`
   - `FastPayCompleteMerchantLifecycleE2ETest` (30-step full merchant & customer lifecycle)
4. **Security, SSE, Schema & Observability**:
   - `AuthenticationSecurityIntegrationTest` (brute-force Redis/fallback lockout `429`, disabled account blocking `403`, weak password rejection, API key revocation)
   - `PaymentSseMultiInstanceIntegrationTest` (300s timeout, heartbeat, Redis Pub/Sub cross-node delivery)
   - `FlywaySchemaValidationTest` (`mysql` Flyway migration + `postgres` 18-version graph & table parity)
   - `ObservabilityMetricsIntegrationTest` (`/actuator/health` `outbox` indicator, Micrometer metrics, `LogMaskingUtil`)

## Frontend Verification Commands

```powershell
# Customer Checkout Frontend
.\customer-frontend\node_modules\.bin\tsc -p customer-frontend\tsconfig.json --noEmit
Push-Location customer-frontend; npm test -- --watchAll=false; npm run build; Pop-Location

# Merchant Dashboard Frontend
.\merchant-frontend\node_modules\.bin\tsc -p merchant-frontend\tsconfig.json --noEmit
Push-Location merchant-frontend; npm test -- --watchAll=false; npm run build; Pop-Location
```

## Docker Verification Note

- CI (`.github/workflows/ci.yml`) validates `docker compose --profile full-stack config --quiet`.
- On hosts without a local `docker` CLI/daemon installed, Docker image builds and multi-container runtime smoke tests must be executed in CI or a Docker-enabled environment using `.env` populated from `.env.example`.
