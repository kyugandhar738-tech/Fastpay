# FastPay — Complete Application Status & Technical Audit

**Audit Type:** Strict Read-Only Code, Architecture, Database, Infrastructure, & Test Verification  
**Repository:** `c:\Users\ilove\OneDrive\Desktop\razorpay`  
**Note on Credentials:** Per audit rules, all passwords, API secrets, HMAC keys, and JWT secrets are omitted.

---

## Phases 1 & 2 — Summary Reference

- **Backend**: Java `21`, Spring Boot `3.3.4`, `177` main Java source files, `49` test files, `19` Flyway migrations (`18` under `postgres/`, `1` under `mysql/`).
- **Frontends**: `customer-frontend` (Next.js `14.2.15`, React `18.3.1`, TypeScript `5.6.3`, Tailwind `3.4.14`, `:3000`) and `merchant-frontend` (Next.js `14.2.15`, React `18.3.1`, `:3001`).
- **Frontend Status Summary**: Checkout flows (`checkout/[orderId]`, `pay/[shortCode]`, `processing` with 300s SSE + polling) and core merchant pages (`dashboard`, `payments`, `orders`, `refunds`, `settlements`, `disputes`, `webhooks`, `developers/api-keys`, `routing`, `simulations`) call live backend APIs. Static/mocked pages remain on `merchant-frontend` for `/reports`, `/customers`, `/profile`, and `/notifications`; `merchant-frontend/app/layout.tsx` renders `<Sidebar />` + `<Navbar />` on `/login` & `/onboarding`; and `merchant-frontend/lib/sse.ts` lacks `?checkoutToken=` query propagation.

---

## Phase 3 — Complete Java Spring Boot Backend Audit

### 3.1 Request Flow Traces (Controller -> Service -> Repository -> DB)

1. **Merchant Order Creation (`POST /api/v1/orders`)**
   - `OrderController.createOrder` -> `IdempotencyService.executeIdempotent` (`idempotency_keys` + Redis lock `RedisIdempotencyLockService`) -> `OrderService.createOrder` (validates `amount >= 100` paise, currency `"INR"`, `expiresAt` default `+30m`, saves `Order` to `orders`) -> `CheckoutTokenService.issueToken` attaches scoped HMAC `checkoutToken`.
2. **Customer / Merchant Payment Execution (`POST /api/v1/payments`, `POST /api/v1/checkout-session/payments`, `POST /api/payments`)**
   - `PaymentController` / `CheckoutSessionController` -> verifies JWT/API key or `X-Checkout-Token` -> `IdempotencyService.executeIdempotent` -> `PaymentService.createPayment`:
     1. Fast idempotency check (`findByMerchantIdAndIdempotencyKey`) + amount/payload check + `awaitSettledOrLatestPayment` wait if `PROCESSING`.
     2. Short Postgres TX (`TransactionTemplate`): locks `Order` (`findByIdAndMerchantIdForUpdate`), validates expiry & currency match & non-duplicate active payment, saves `Payment` (`PROCESSING`) + `PaymentCreatedEvent` into `outbox_events`.
     3. Calls `PaymentOrchestrator.orchestratePayment` (or single `PaymentProvider`) **outside `@Transactional`**. `PaymentOrchestrator` acquires Redis lock `payment:lock:{paymentId}`, queries `SmartRoutingEngine`, creates `PaymentAttempt` (`payment_attempts`), invokes `PaymentProvider.createPayment`, records `ProviderHealthEngine` stats, and performs safe failover if `UNKNOWN`/pre-capture failure.
     4. Short Postgres TX writes final status (`SUCCESS`/`PENDING`/`FAILED`/`UNKNOWN`), inserts `PaymentEvent` (`payment_events`), credits double-entry `LedgerService` (`ledger_entries` with merchant row lock `findByIdForUpdate`), and enqueues `PaymentSucceededEvent` / `PaymentFailedEvent` into `outbox_events`.
3. **Merchant Refund Flow (`POST /api/v1/payments/{paymentId}/refunds`)**
   - `RefundController.createRefund` -> `IdempotencyService.executeIdempotent` -> `RefundService.createRefund`:
     - Acquires lock `refund:lock:{paymentId}` -> short TX locks `Payment`, verifies merchant ownership, state (`SUCCESS` / `PARTIALLY_REFUNDED`), remaining refundable cap, and PSP provider reference existence -> invokes `resolveTargetProvider.refundPayment(...)` **outside DB TX** -> short TX transitions `Refund` (`SUCCESS` / `REFUND_PENDING` / `REFUND_FAILED`) and `Payment` (`PARTIALLY_REFUNDED` / `REFUNDED` / `REFUND_PENDING`), recording `REFUND_DEBIT` via `LedgerService.recordRefund` + `RefundAttempt`.
4. **Inbound Webhooks (`POST /api/v1/webhooks/{provider}`)**
   - `WebhookController` -> `WebhookService.ingestWebhook` -> `WebhookSignatureVerifier` (Razorpay hex / Cashfree Base64) -> Postgres deduplication in `webhook_inbound_events` -> enqueues `WebhookReceivedEvent` in `outbox_events` -> `WebhookEventListener` updates `Payment` or `Refund` state via `WebhookService.processWebhookEvent`.
5. **Settlements & Disputes (`/api/v1/merchant/settlements`, `/api/v1/merchant/disputes`)**
   - `MerchantPlatformController` -> `SettlementService.processMerchantSettlement` locks merchant row (`findByIdForUpdate`), queries unsettled `LedgerEntry` rows (`NOT EXISTS` in `settlement_items`), writes `Settlement` + `settlement_items` (`UNIQUE(ledger_entry_id)`), and posts payout `DEBIT` ledger entry.
   - `DisputeService` transitions `Payment` `SUCCESS`/`SETTLED` -> `DISPUTED`, posts ledger hold `DEBIT`, records evidence (`UNDER_REVIEW`), and on `WON` restores `SUCCESS` + compensating `CREDIT`.

### 3.2 Architecture & Thread-Safety Findings

- **Exception Architecture**: `GlobalExceptionHandler` maps `BusinessException` -> `400`, `ResourceNotFoundException` -> `404`, `InvalidStateTransitionException` -> `422`, `IdempotencyConflictException` & `DataIntegrityViolationException` -> `409`, `ServiceUnavailableException` -> `503`, `UnauthorizedException` / Spring `AuthenticationException` -> `401`. Note: `MerchantPlatformController` also explicitly catches and returns `ApiResponse.error(...)` for specific domain codes like `RATE_LIMIT_EXCEEDED` (`429`) and `ACCOUNT_DISABLED` (`403`).
- **Transaction Boundaries**: External HTTP calls (`RazorpayProvider`, `CashfreeProvider`, `OutboundWebhookService`, `PaymentReconciliationScheduler`) and RabbitMQ publishing (`OutboxRelayScheduler`) execute cleanly **outside** `@Transactional` boundaries using `TransactionTemplate` + `next_retry_at` claim leases.

---

## Phase 4 — PostgreSQL, MySQL, H2, SQL, JDBC, JPA, Hibernate & Flyway Audit

### 4.1 JDBC vs JPA/Hibernate

- **Direct Application JDBC**: **None (`0` classes)** in `src/main/java` use `JdbcTemplate`, `NamedParameterJdbcTemplate`, `DriverManager`, or manual `DataSource.getConnection()`. (`DriverManagerDataSource` appears only in `FlywaySchemaValidationTest` under `src/test/java`).
- **ORM Stack**: **Spring Data JPA (`30` Postgres repositories + `2` MySQL repositories) over Hibernate ORM `6.5.3.Final` & HikariCP**.
- **Native SQL Queries**: Used deliberately only where row-locking extensions are needed (`OutboxEventRepository` and `PaymentRepository` `FOR UPDATE SKIP LOCKED` native queries).
- **Flyway**: Uses internal Flyway JDBC execution via [DualFlywayConfig.java](file:///c:/Users/ilove/OneDrive/Desktop/razorpay/src/main/java/com/thirdprd/payment/config/datasource/DualFlywayConfig.java) (`postgresFlyway` -> `classpath:db/migration/postgres`, `mysqlFlyway` -> `classpath:db/migration/mysql`).

### 4.2 Database Runtime Verification Status

- **H2 (`test` profile)**: Both PostgreSQL (`jdbc:h2:mem:testdb;MODE=PostgreSQL`) and MySQL (`jdbc:h2:mem:testdb_historian;MODE=MySQL`) connections, tables, writes, and reads are **actively verified** in all integration tests. Notice `test` profile sets `hibernate.ddl-auto: update` and `spring.flyway.enabled: false`.
- **Live PostgreSQL & Live MySQL**: Local port `5432` (PostgreSQL) was **CLOSED**; port `3306` (MySQL) was **OPEN**; neither live server was booted with application schema in this environment (`prod` `ddl-auto: validate` against live PostgreSQL 16 & MySQL 8 remains **unverified** on this host due to missing Docker/Postgres runtime).
- **Flyway H2 DDL Gap**: [FlywaySchemaValidationTest.java](file:///c:/Users/ilove/OneDrive/Desktop/razorpay/src/test/java/com/thirdprd/payment/config/datasource/FlywaySchemaValidationTest.java) executes MySQL `V1` cleanly on H2 MySQL mode and validates PostgreSQL `V1..V17` version ordering/table coverage, while H2 cannot execute PostgreSQL `V1__init.sql` verbatim due to `UUID PRIMARY KEY DEFAULT gen_random_uuid()` ordering syntax.

### 4.3 SQL Table <-> Java `@Entity` <-> `JpaRepository` Mapping

#### PostgreSQL (`postgresDataSource`, `V1`..`V17` + `V1_1`)
| SQL Table | Origin Migration(s) | Java `@Entity` | Spring Data Repository | Purpose |
|---|---|---|---|---|
| `merchants` | `V1`, `V1_1` | `Merchant` | `MerchantRepository` | Merchant accounts & pessimistic row lock anchor (`findByIdForUpdate`) |
| `merchant_api_keys` | `V1` | `MerchantApiKey` | `MerchantApiKeyRepository` | BCrypt-hashed merchant API keys & revocation timestamps |
| `customers` | `V1` | `Customer` | `CustomerRepository` | Customer contact metadata |
| `orders` | `V1`, `V11` | `Order` | `OrderRepository` | Order amounts (paise), `"INR"`, status, expiry |
| `payments` | `V1`, `V4`, `V5`, `V10`, `V12` | `Payment` | `PaymentRepository` | Authoritative payment state, PSP refs, reconciliation backoff |
| `payment_events` | `V1` | `PaymentEvent` | `PaymentEventRepository` | Payment state transition history |
| `idempotency_keys` | `V1` | `IdempotencyKey` | `IdempotencyKeyRepository` | Request payload hashes & cached JSON responses |
| `webhook_events` | `V2` | `WebhookEvent` | `WebhookEventRepository` | Legacy inbound webhook log entity |
| `provider_health` | `V3` | `ProviderHealth` | `ProviderHealthRepository` | Provider health metrics & status |
| `refunds` | `V6`, `V10` | `Refund` | `RefundRepository` | Refund lifecycle state & idempotency |
| `merchant_payment_methods` | `V8` | `MerchantPaymentMethod` | `MerchantPaymentMethodRepository` | Merchant payment method settings |
| `ledger_entries` | `V8`, `V10` | `LedgerEntry` | `LedgerRepository` | Append-only double-entry ledger (`@PreUpdate`/`@PreRemove` blocked) |
| `settlements` | `V8`, `V10`, `V17` | `Settlement` | `SettlementRepository` | Processed merchant settlement batches & UTRs |
| `settlement_items` | `V17` | `SettlementItem` | `SettlementItemRepository` | Prevents double-settlement (`UNIQUE(ledger_entry_id)`) |
| `outbox_events` | `V9`, `V13` | `OutboxEvent` | `OutboxEventRepository` | Transactional outbox rows & retry leases |
| `users` | `V10` | `User` | `UserRepository` | Merchant dashboard login credentials & roles |
| `audit_logs` | `V10` | `AuditLog` | `AuditLogRepository` | Synchronous dashboard audit trail |
| `payment_attempts` | `V10` | `PaymentAttempt` | `PaymentAttemptRepository` | Orchestration attempts & latency records |
| `refund_attempts` | `V10` | `RefundAttempt` | `RefundAttemptRepository` | Refund execution attempts |
| `payment_links` | `V10`, `V15` | `PaymentLink` | `PaymentLinkRepository` | Shareable payment links (`max_uses`, `used_count`, `@Version`) |
| `invoices` | `V10` | `Invoice` | `InvoiceRepository` | Merchant invoices |
| `disputes` | `V10`, `V17` | `Dispute` | `DisputeRepository` | Chargeback cases, evidence text & resolution outcomes |
| `webhooks` | `V10` | `MerchantWebhook` | `MerchantWebhookRepository` | Merchant webhook endpoints & secrets |
| `webhook_inbound_events` | `V10` | `WebhookInboundEvent` | `WebhookInboundEventRepository` | Inbound deduplication (`UNIQUE(provider, provider_event_id)`) |
| `payment_providers` | `V10` | `PaymentProviderEntity` | `PaymentProviderRepository` | Provider registry metadata |
| `routing_rules` | `V10` | `RoutingRule` | `RoutingRuleRepository` | Dynamic smart routing rules |
| `routing_decisions` | `V10` | `RoutingDecision` | `RoutingDecisionRepository` | Recorded routing audit trail |
| `webhook_deliveries` | `V14` | `WebhookDelivery` | `WebhookDeliveryRepository` | Outbound signed webhook delivery attempts & stats |
| `merchant_netbanking_banks` | `V16` | `MerchantNetbankingBank` | `MerchantNetbankingBankRepository` | Persisted per-merchant netbanking toggles |
| `merchant_team_members` | `V16` | `MerchantTeamMember` | `MerchantTeamMemberRepository` | Persisted RBAC team members |

#### MySQL (`mysqlDataSource`, `mysql/V1__historian_schema.sql`)
| SQL Table | Origin Migration | Java `@Entity` | Repository | Purpose / Status |
|---|---|---|---|---|
| `webhook_events` | `mysql/V1` | `HistorianWebhookEvent` | `HistorianWebhookEventRepository` | Async webhook audit trail (**Working** in H2 MySQL test mode) |
| `payment_events` | `mysql/V1` | `HistorianPaymentEvent` | `HistorianPaymentEventRepository` | Async payment state audit (**Working** in H2 MySQL test mode) |
| `provider_health_logs` | `mysql/V1` | *None* | *None* | **Unmapped orphan SQL table** (no JPA entity or writer in `historian` package) |

---

## Phase 5 — Redis, RabbitMQ, Transactional Outbox & Elasticsearch Audit

| Middleware | Implemented Features | Behavior When Unavailable / Test Profile | Local Live Status |
|---|---|---|---|
| **Redis** (`StringRedisTemplate`) | 1. `RedisIdempotencyLockService`: `SET NX EX` locks + atomic Lua token-compare-and-delete unlock.<br>2. `LoginRateLimiterService`: 5-failure lockout keys (`fastpay:auth:*`).<br>3. `SseRedisPubSubConfig`: cross-instance SSE fan-out (`@Profile("!test")`). | Degrades cleanly to local JVM `ReentrantLock` / `ConcurrentHashMap` fallback (configurable `idempotency.local-lock-fallback-allowed`); `SseRedisPubSubConfig` is disabled under `test`. | Port `6379` **CLOSED** (`test` exercises local fallback + Mockito unit verification) |
| **RabbitMQ** (`RabbitMQConfig`) | Topic exchange `payment.exchange`, DLX `payment.dlx`, 4 durable queues (`payment.events`, `payment.events.historian`, `webhook.events`, `webhook.events.historian`) + 2 DLQs, retry (`max-attempts: 3`). | `auto-startup: false` in `test`; consumers (`WebhookEventListener`, `HistorianEventListener`, `PaymentAnalyticsIndexer`) execute via Spring `AFTER_COMMIT` event fallback. | Port `5672` **CLOSED** (live AMQP broker delivery **unverified** locally) |
| **Transactional Outbox** | `PaymentEventPublisher` writes `OutboxEvent` inside Postgres TX; `OutboxRelayScheduler` runs `FOR UPDATE SKIP LOCKED` 60s claim lease -> external RabbitMQ/Spring publish -> Ack/Retry/`FAILED` (`10` retries); exposed in `/actuator/health` (`OutboxHealthIndicator`). | Verified end-to-end against H2 Postgres + Spring bus + failure backoff tests (`OutboxRelayComprehensiveIntegrationTest`). | **Working** |
| **Elasticsearch** | `PaymentAnalyticsDocument` (`@Document`), `PaymentAnalyticsRepository`, `PaymentAnalyticsIndexer`, `AnalyticsController` (`/api/v1/analytics/payments/search`, tenant-scoped). | Excluded via `application-test.yml` autoconfig exclusion; `AnalyticsController` returns `[]` if cluster offline. | Port `9200` **CLOSED** (live indexing/search **unverified** locally) |

---

## Phase 6 — Payment Lifecycle & Provider Integration Audit

- **Real External Adapters**:
  - `RazorpayProvider` (`com.razorpay:razorpay-java` `1.4.7`): Genuine SDK integration (`createOrder`, `fetchPayment`, `createRefund`, `verifySignature`). Refuses simulation when `payment.provider` is `razorpay-test` or `razorpay-live` if keys are uninitialized; returns sandbox orders **only** in `mock`/offline fallback mode. **Live API unverified** (no real sandbox keys on host).
  - `CashfreeProvider` (`RestClient`, PG API `2023-08-01`): Genuine REST integration (paise -> `BigDecimal` rupees, Base64 HMAC webhooks with timestamp). Verified via `MockRestServiceServer` HTTP contract tests (`CashfreeProviderTest`). **Live Sandbox API unverified** (no `CASHFREE_APP_ID`/`CASHFREE_SECRET_KEY`).
- **Simulated / Mock Providers**:
  - `UpiPaymentProvider` (`ZXing` `3.5.3` QR + `upi://pay` URI): Genuine Base64 PNG QR generator & VPA validation regex, but upstream UPI payment approval & bank status remain simulated (`pay_upi_col_*`).
  - `MockPaymentProvider` & `MockPaymentProviderB`: Strictly gated by `MockProviderGuard` (`payment.provider=mock` or `test` profile; throws `BusinessException` in non-test non-mock configs).
- **Failover & Reconciliation**: `PaymentOrchestrator` routes dynamically (`SmartRoutingEngine`) and queries upstream status on `UNKNOWN` before failover; `PaymentReconciliationScheduler` claims stale `PROCESSING`/`PENDING`/`UNKNOWN` payments without holding DB transactions during `getStatus(...)`, handles `razorpayOrderId` fallback, and marks orphaned payments `FAILED` after threshold.

---

## Phase 7 — Frontend/Backend & Infrastructure Connectivity

- **CORS (`SecurityConfig`)**: Explicit origin list (`cors.allowed-origins`, default `http://localhost:3000,http://localhost:3001`), allowed headers include `Authorization`, `Content-Type`, `Idempotency-Key`, `X-Request-ID`, `X-Checkout-Token`.
- **Docker Compose & CI**: [docker-compose.yml](file:///c:/Users/ilove/OneDrive/Desktop/razorpay/docker-compose.yml) defines `postgres:16-alpine`, `mysql:8.0`, `redis:7-alpine`, `rabbitmq:3-management-alpine`, `elasticsearch:8.11.0`, plus `full-stack` profile services (`backend`, `customer-frontend`, `merchant-frontend`) requiring non-empty `JWT_SECRET` & `WEBHOOK_SECRET`.
- **Host Connectivity Snapshot**: Only port `3306` (MySQL) is currently open on `127.0.0.1`; PostgreSQL (`5432`), Redis (`6379`), RabbitMQ (`5672`), Elasticsearch (`9200`), backend (`8080`), and frontends (`3000`, `3001`) are closed; `docker` CLI is absent (`exit 1`).

---

## Phase 8 — Actual Tests, Compilation & Build Results

All checks below were executed directly during this audit session:

| Check | Command | Exit Code | Exact Observed Output |
|---|---|---|---|
| **Backend Full Suite** | `mvn test "-Dspring.profiles.active=test"` | **`0`** | **`Tests run: 211, Failures: 0, Errors: 0, Skipped: 0` (`BUILD SUCCESS`, `01:02 min`)** |
| **Customer TypeScript** | `.\customer-frontend\node_modules\.bin\tsc -p customer-frontend\tsconfig.json --noEmit` | **`0`** | `customer_tsc_exit=0` (`0` errors) |
| **Customer Jest Suite** | `npm test -- --watchAll=false` (in `customer-frontend`) | **`0`** | **`Test Suites: 3 passed, 3 total; Tests: 9 passed, 9 total`** |
| **Customer Production Build** | `npm run build` (in `customer-frontend`) | **Failed (`next build` error)** | **`Error: EINVAL: invalid argument, readlink '...\customer-frontend\.next\static\...'`** (OneDrive cloud sync lock/reparse on existing `.next` dir) |
| **Merchant TypeScript** | `.\merchant-frontend\node_modules\.bin\tsc -p merchant-frontend\tsconfig.json --noEmit` | **`0`** | `merchant_tsc_exit=0` (`0` errors) |
| **Merchant Jest Suite** | `npm test -- --watchAll=false` (in `merchant-frontend`) | **`0`** | **`Test Suites: 2 passed, 2 total; Tests: 2 passed, 2 total`** |
| **Merchant Production Build** | `npm run build` (in `merchant-frontend`) | **Failed (`next build` error)** | **`Error: EINVAL: invalid argument, readlink '...\merchant-frontend\.next\server\font-manifest.json'`** (OneDrive sync reparse on existing `.next` dir) |
| **Docker CLI Check** | `docker --version` | **`1`** | `'docker' is not recognized` (Compose runtime unexecuted locally) |

---

## Phase 9 — Security & Production-Readiness Review

1. **Auth & Secret Hygiene**: JWT HMAC-SHA256 tokens (`24h`), `@PostConstruct` non-test rejection of default/short secrets (`>= 32` chars), BCrypt password/API key hashing with tenant-scoped revocation, constant-time signature checks (`MessageDigest.isEqual`), timing-defense dummy hash on login, disabled-user check after password check, brute-force lockout (`429` after 5 failures), `LogMaskingUtil` secret/card redaction.
2. **Checkout & Webhook Safety**: HMAC-scoped `X-Checkout-Token` enforcement on customer checkout & SSE streams; SSRF validator (`WebhookUrlValidator`) blocking private/loopback/metadata IPs with HTTP redirects disabled; `ROLE_ADMIN` gates on `/api/v1/admin/**` and `/api/v1/reconciliation/**`.
3. **Production-Readiness Gaps Remaining**:
   - External infrastructure (`PostgreSQL 16`, `MySQL 8`, `Redis`, `RabbitMQ`, `Elasticsearch`), `Flyway` live DB startup under `ddl-auto: validate`, and real `Razorpay`/`Cashfree` Sandbox HTTP transactions have not been exercised end-to-end against live containers/credentials on this host.
   - `forgot-password` endpoint returns an explicit demo-mode stub (no email delivery implemented).
   - 4 secondary merchant dashboard pages (`/reports`, `/customers`, `/profile`, `/notifications`) still display static UI content, and `merchant-frontend/app/layout.tsx` displays authenticated navigation chrome on `/login` & `/onboarding`.
   - `merchant-frontend/lib/sse.ts` lacks `?checkoutToken=` propagation for `EventSource`.
   - MySQL `provider_health_logs` DDL lacks a backing JPA entity/writer.
   - Running `next build` inside a Windows OneDrive-synced directory hits `EINVAL readlink` when `.next` is already present unless `.next` is excluded from OneDrive or built outside OneDrive.

---

## Phase 10 — Consolidated Feature Classification

| Area / Feature | Classification | Evidence Summary |
|---|---|---|
| Orders, Idempotency, State Machine, Double-Entry Ledger (`FeePolicy`), Settlements, Disputes, Refunds | **Working** (H2/test verified) | Verified across `211` passing Spring Boot integration/unit tests |
| Transactional Outbox, Reconciliation Scheduler, Outbound Signed Webhooks + SSRF Guard, Auth/JWT/API Key Revocation, Metrics/Actuator Health | **Working** (H2/test verified) | Out-of-tx claim-publish-ack, retry backoff, SSRF blocking & Micrometer tested |
| Customer Checkout Flow (`customer-frontend`) & Core Merchant Console Pages (`dashboard`, `payments`, `orders`, `refunds`, `settlements`, `disputes`, `webhooks`, `api-keys`) | **Working** | TypeScript `0` errors, Jest `9/9` + `2/2` passing, real backend endpoints wired |
| Razorpay Adapter, Cashfree Adapter, Analytics (`Elasticsearch`), Multi-instance Redis Locks/PubSub, Live RabbitMQ, Live Postgres/MySQL (`ddl-auto: validate`) | **Partially Implemented / Unverified Live** | Code & mocked contract tests pass; live containers/brokers/PSP credentials unavailable locally (`docker` missing; ports `5432`/`6379`/`5672`/`9200` closed) |
| `UpiPaymentProvider` payment execution, Merchant `reports` / `customers` / `profile` / `notifications` UI pages, `/forgot-password` email delivery | **Mocked** | Explicit simulated PSP IDs/flows & static UI/stub responses |
| `merchant-frontend` layout chrome on `/login` & `/onboarding`, `merchant-frontend/lib/sse.ts` token omission, `customer-frontend/lib/auth.ts` orphan helper, unmapped `provider_health_logs` SQL table, `next build` on OneDrive `.next` cache | **Broken / Architectural Gaps** | Observed directly in `layout.tsx`, `sse.ts`, `mysql/V1`, and `task-2540`/`task-2541` build errors |
