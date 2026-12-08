# FastPay MongoDB Integration — Phase 1 Baseline Inspection

**Captured:** 2026-12-08

## 1. Current Technology & Build Baseline

- **Maven Build (`pom.xml`)**: Spring Boot `3.3.4`, Java `21`.
  - Present starters: `spring-boot-starter-web`, `spring-boot-starter-security`, `spring-boot-starter-validation`, `spring-boot-starter-actuator`, `spring-boot-starter-data-jpa`, `spring-boot-starter-data-elasticsearch`, `spring-boot-starter-data-redis`, `spring-boot-starter-amqp`.
  - **Missing**: `spring-boot-starter-data-mongodb` (not yet in `pom.xml`).
- **Dual Relational Datasources**:
  - **PostgreSQL (`PostgresConfig.java`, `@Primary`)**: Explicitly scans 17 entity/repository packages under `com.thirdprd.payment.*` with `postgresEntityManagerFactory`, `postgresTransactionManager`, `ddl-auto: validate` in `application.yml`, and Flyway `classpath:db/migration/postgres` (`V1..V17`).
  - **MySQL (`MysqlConfig.java`)**: Scans `com.thirdprd.payment.historian.entity` & `com.thirdprd.payment.historian.repository` (`HistorianWebhookEvent`, `HistorianPaymentEvent`, `ProviderHealthLog`) with `mysqlTransactionManager` and Flyway `classpath:db/migration/mysql` (`V1`).
- **Test Profile (`src/test/resources/application-test.yml`)**:
  - Uses dual H2 in-memory DBs (`MODE=PostgreSQL` and `MODE=MySQL`), `flyway.enabled: false`, `ddl-auto: update`, RabbitMQ listener `auto-startup: false`, Elasticsearch auto-configuration excluded, and `management.health.{redis,rabbit,elasticsearch}.enabled: false`.
  - Current full backend test suite status: **211/211 tests passing**.
- **Host Infrastructure Constraint**: Local `docker` CLI is not installed on this Windows host, so Docker Compose validation and live MongoDB/Testcontainers container execution cannot run locally unless a Docker daemon or local `mongod` is available; repository persistence and graceful unavailability must be verified thoroughly via unit/integration tests and mock/in-memory abstractions as well as Testcontainers-compatible configuration.

---

## 2. Current Webhook Processing Flow

1. `WebhookController` receives `POST /api/v1/webhooks/{provider}` with raw body, signature header, event ID header, and optional timestamp header (`CASHFREE`).
2. `WebhookService.ingestWebhook(...)`:
   - Resolves provider webhook secret (`RazorpayConfig` / `CashfreeConfig`) and verifies HMAC signature via `WebhookSignatureVerifier` (Razorpay hex or Cashfree Base64).
   - If signature fails: publishes `WebhookReceivedEvent` (`signatureValid = false`) for audit archival and returns `INVALID_SIGNATURE` without touching payment state.
   - If signature passes: checks & inserts into PostgreSQL `webhook_inbound_events` (`WebhookInboundEventRepository`, unique `(provider, provider_event_id)`). Duplicates return `DUPLICATE_ALREADY_PROCESSED`.
   - Valid non-duplicate webhooks call `PaymentEventPublisher.publishWebhookReceived(event)`.
3. `WebhookEventListener` consumes from `RabbitMQConfig.WEBHOOK_EVENTS_QUEUE` (`webhook.events`) in non-test environments (or `@TransactionalEventListener(AFTER_COMMIT)` fallback when `test` profile / `auto-startup=false`) and calls `WebhookService.processWebhookEvent(event)` to transition `Payment` / `Refund` state in PostgreSQL.

---

## 3. Current Transactional Outbox & RabbitMQ Pipeline

1. **Outbox Storage (`OutboxEvent`, `OutboxEventRepository`)**:
   - `PaymentEventPublisher.publishEventInternal(routingKey, payload)` serializes the event to JSON and saves an `OutboxEvent` row into PostgreSQL `outbox_events` **within the active database transaction**.
   - Registers a `TransactionSynchronization.afterCommit()` hook to trigger immediate dispatch via `OutboxRelayScheduler.dispatchById(outboxId)`.
2. **Relay Worker (`OutboxRelayScheduler`)**:
   - Claims eligible `PENDING` / expired `DISPATCHING` rows in a short Postgres TX (`lockEligiblePendingEventsForUpdate`, `FOR UPDATE SKIP LOCKED`, 60s lease).
   - Publishes outside TX to `RabbitTemplate.convertAndSend("payment.exchange", routingKey, payload)` + Spring `ApplicationEventPublisher`.
   - Marks `PUBLISHED` on success or retries with exponential backoff up to `MAX_RETRIES = 10` before marking `FAILED`.
3. **RabbitMQ Topology (`RabbitMQConfig`)**:
   - Topic exchange: `payment.exchange`; Dead-letter exchange: `payment.dlx`.
   - Existing queues & consumers:
     - `payment.events` (`payment.#`) -> `PaymentAnalyticsIndexer` (Elasticsearch)
     - `payment.events.historian` (`payment.#`) -> `HistorianEventListener` (MySQL)
     - `webhook.events` (`webhook.#`) -> `WebhookEventListener` (Payment/Refund transitions)
     - `webhook.events.historian` (`webhook.#`) -> `HistorianEventListener` (MySQL)
     - DLQs: `payment.events.dlq`, `webhook.events.dlq`.
   - Spring AMQP retry config (`application.yml`): `max-attempts: 3`, initial `1000ms`, multiplier `2.0`, `default-requeue-rejected: false` (routes exhausted messages to `payment.dlx`).

---

## 4. Existing Webhook History, Audit Logging, & Provider Response Storage

| Capability | Current Implementation | Gap for Hybrid MongoDB Architecture |
|---|---|---|
| **Webhook History** | PostgreSQL `webhook_inbound_events` stores `(provider, provider_event_id, payload_hash, status)`; MySQL `webhook_events` stores unredacted raw payload; PostgreSQL `webhook_deliveries` stores outbound webhook attempts. | No sanitized, redacted, query-indexed NoSQL `webhook_event_history` document store with `eventId`, `paymentId`, `merchantId`, `processingStatus`, `retryCount`, and `payloadMetadata`. |
| **Audit Logs** | PostgreSQL `audit_logs` (`AuditLog`, `AuditLogRepository`) used synchronously in `MerchantPlatformController.logAuditAction(...)` for merchant console actions (`/login`, `/register`, team, API keys, settlements, disputes). | No unified redacted NoSQL `audit_logs` collection capturing async payment/refund/webhook/security/admin audit events with `requestCorrelationId` and extensible `metadata`. |
| **Provider Response Archives** | PostgreSQL `payment_attempts` & `refund_attempts` persist flat fields (`provider`, `status`, `latency_ms`, `failure_code`, `provider_reference`). | No flexible NoSQL `provider_response_archives` collection preserving multi-PSP response shapes (`Razorpay`, `Cashfree`, `UPI`, `Mock`) with strict secret/PII redaction. |

---

## 5. Reusable Existing Components (Zero Duplication Plan)

- `PaymentEventPublisher`, `OutboxEvent`, `OutboxRelayScheduler` -> Reuse directly to enqueue & publish archival events via `payment.exchange` without introducing a second outbox.
- `RabbitMQConfig` -> Add dedicated durable archival queue(s) + DLQ bindings to `payment.exchange` & `payment.dlx` without disturbing existing `*.historian`, `payment.events`, or `webhook.events` queues.
- `LogMaskingUtil` & `TraceIdFilter` -> Extend / reuse for consistent field redaction and correlation ID (`traceId` / `correlationId`) propagation into MongoDB documents.
- `PaymentCreatedEvent`, `PaymentSucceededEvent`, `PaymentFailedEvent`, `WebhookReceivedEvent` -> Already emitted via outbox + RabbitMQ.
