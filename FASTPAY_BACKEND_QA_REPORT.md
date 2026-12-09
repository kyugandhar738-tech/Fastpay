# FastPay — Complete Backend QA Report

**Role:** Senior Backend QA Engineer  
**Target:** FastPay Payment Platform (`c:\Users\ilove\OneDrive\Desktop\razorpay`)  
**Policy Compliance:** Zero application source files, configurations, migrations, or existing tests were modified during this QA assessment. No credentials or secrets are exposed.  

---

## Executive Test Execution Metrics

| Metric | Count / Value | Notes |
|---|---|---|
| **Maven Automated Tests (`mvn test "-Dspring.profiles.active=test"`)** | **211** run | **211 PASS**, **0 FAIL**, **0 ERROR**, **0 SKIPPED** (`task-2539`, exit `0`) |
| **Live Black-Box HTTP Probes (`spring-boot:test-run` port `18089`)** | **49** scenarios (`QA-01`..`QA-49`) | **45 PASS**, **4 FAIL** (3 real HTTP `500` error-handling bugs + 1 JSON unknown-field silent ignore observation; startup bug also recorded on `spring-boot:run`) |
| **Live Startup Check (`mvn spring-boot:run -Dspring-boot.run.profiles=test`)** | **1** scenario | **FAIL** (`Access denied for user 'mysqluser'@'localhost'` — `application-test.yml` & `h2` reside in test scope) |
| **JaCoCo Code Coverage** | **Not Configured** | `jacoco-maven-plugin` is absent in `pom.xml`; numeric coverage % cannot be claimed |
| **Live External Infrastructure Scenarios** | **8 BLOCKED / NOT TESTED** | Local `docker` CLI missing (`exit 1`); ports `5432` (Postgres), `6379` (Redis), `5672` (RabbitMQ), `9200` (ES) closed; live Razorpay/Cashfree sandbox creds absent |

---

## Phase 1 — Application Startup & Environment Verification

| Check | Command | Exit Code | Result | Evidence |
|---|---|---|---|---|
| **Java & Maven Versions** | `java -version; mvn -version` | `0` | **PASS** | Oracle JDK `25.0.2+10-LTS-69`, Apache Maven `3.9.16`, pom target Java `21`, Spring Boot `3.3.4` |
| **Backend Compilation** | `mvn test-compile "-Dspring.profiles.active=test" -DskipTests` | `0` | **PASS** | Compiled `177` main + `49` test Java classes (`BUILD SUCCESS`) |
| **Main Startup w/ `test` profile** | `mvn spring-boot:run -Dspring-boot.run.profiles=test` (`task-2571`) | `1` | **FAIL** | `DualFlywayConfig.mysqlFlyway` failed (`java.sql.SQLException: Access denied for user 'mysqluser'@'localhost'`) because `src/test/resources/application-test.yml` and test-scoped `h2` are absent on main runtime classpath |
| **Test-Scope Server Startup** | `mvn spring-boot:test-run -Dspring-boot.run.profiles=test` (`task-2581`) | `0` | **PASS** | Booted cleanly on port `18089`; `postgresDataSource` (H2), `mysqlDataSource` (H2), `outbox`, Security chain & Actuator initialized |
| **Health & OpenAPI Endpoints** | `GET /actuator/health`, `GET /v3/api-docs` | `200` | **PASS** | `status=UP`, `db.postgresDataSource=H2`, `db.mysqlDataSource=H2`, `outbox=UP`, OpenAPI JSON `32,513` bytes |
| **Flyway SQL Validation** | `FlywaySchemaValidationTest` | `0` | **PASS** | MySQL `V1` migrated on H2 MySQL; Postgres `V1..V17` (`18` versions) validated unique/non-conflicting & core tables present |

---

## Phase 2–12 — Complete Live HTTP & Functional QA Execution Matrix

> Executed against live Spring Boot (`test` profile, port `18089`, `task-2581` & `task-2591`) plus H2-backed Spring Boot automated suites (`task-2539`).

### Complete Endpoint & Scenario Results Table

| Test ID | Module | Scenario | Expected Result | Actual Result | Status | Evidence | Severity | Finding |
|---|---|---|---|---|---|---|---|---|
| **QA-01** | Startup/Health | `GET /actuator/health` | `200 UP` with `db` + `outbox` | `200`, `postgresDataSource=H2`, `mysqlDataSource=H2`, `outbox=UP` | **PASS** | `task-2591` | Info | — |
| **QA-02** | OpenAPI | `GET /v3/api-docs` | `200` JSON spec | `200`, `len=32513` | **PASS** | `task-2591` | Info | — |
| **QA-03** | Security/Actuator | Unauth `GET /actuator/metrics/fastpay.payments.total` | `401 UNAUTHORIZED` | `401 UNAUTHORIZED` | **PASS** | `task-2591` | Info | — |
| **QA-04** | Auth/Register | `POST /api/v1/merchant/register` weak password (`"123"`) | `400 WEAK_PASSWORD` | `400 WEAK_PASSWORD` | **PASS** | `task-2591` | Info | — |
| **QA-05** | Auth/Register | Valid registration | `200`, JWT + `merch_FP...` | `200`, `mid=merch_FPc7faf0db` | **PASS** | `task-2591` | Info | — |
| **QA-06** | Auth/Register | Duplicate email registration | `409 EMAIL_EXISTS` | `409 EMAIL_EXISTS` | **PASS** | `task-2591` | Info | — |
| **QA-07** | API/Method | Wrong HTTP method `GET /api/v1/merchant/login` | `405 Method Not Allowed` | **`500 INTERNAL_ERROR`** | **FAIL** | `task-2591` | **High** | **`BUG-QA-02`**: Missing `HttpRequestMethodNotSupportedException` handler in `GlobalExceptionHandler` |
| **QA-08** | Security/SQLi | Valid JSON SQLi `"admin' OR '1'='1"` in `/login` | `401 UNAUTHORIZED` (parameterized) | `401 UNAUTHORIZED` | **PASS** | `task-2591` | Info | Safe JPA query binding confirmed |
| **QA-09** | API/JSON | Malformed JSON body to `/login` | `400 Bad Request` | **`500 INTERNAL_ERROR`** | **FAIL** | `task-2591` | **High** | **`BUG-QA-02`**: Missing `HttpMessageNotReadableException` handler in `GlobalExceptionHandler` |
| **QA-10** | Security/RateLimit | 6th login after 5 bad passwords | `429 RATE_LIMIT_EXCEEDED` | `429 RATE_LIMIT_EXCEEDED` | **PASS** | `task-2591` | Info | Local fallback active when Redis offline |
| **QA-11** | Security/RBAC | Merchant JWT on `POST /api/v1/reconciliation/run` | `403 FORBIDDEN` | `403 FORBIDDEN` | **PASS** | `task-2591` | Info | — |
| **QA-12** | Security/JWT | Tampered JWT on `GET /api/v1/orders` | `401 UNAUTHORIZED` | `401 UNAUTHORIZED` | **PASS** | `task-2591` | Info | — |
| **QA-13** | APIKey | `POST /api/v1/merchant/api-keys` | `201` w/ raw secret once | `201`, `keyId=rzp_test_3b75849fd970` | **PASS** | `task-2591` | Info | — |
| **QA-14** | APIKey | `GET /api/v1/orders` w/ Basic `keyId:secret` | `200` | `200` (`bodyLen=71`) | **PASS** | `task-2591` | Info | — |
| **QA-15** | APIKey | `POST /api/v1/merchant/api-keys/{keyId}/revoke` | `200 status=REVOKED` | `200 status=REVOKED` | **PASS** | `task-2591` | Info | — |
| **QA-16** | APIKey | Reuse revoked key | `401 UNAUTHORIZED` | `401 UNAUTHORIZED` | **PASS** | `task-2591` | Info | — |
| **QA-17** | Order | `POST /api/v1/orders` amount `< 100` (`50`) | `400 BAD_REQUEST` | `400` validation error | **PASS** | `task-2591` | Info | — |
| **QA-18** | Order | `POST /api/v1/orders` currency `"USD"` | `400 BAD_REQUEST` | `400 Unsupported currency: USD` | **PASS** | `task-2591` | Info | — |
| **QA-19** | Order/Validation | `GET /api/v1/orders/not-a-uuid` (bad UUID) | `400 Bad Request` | **`500 INTERNAL_ERROR`** | **FAIL** | `task-2591` | **High** | **`BUG-QA-02`**: Missing `MethodArgumentTypeMismatchException` handler in `GlobalExceptionHandler` |
| **QA-20** | Order | Nonexistent UUID `GET /api/v1/orders/{uuid}` | `404 RESOURCE_NOT_FOUND` | `404 RESOURCE_NOT_FOUND` | **PASS** | `task-2591` | Info | — |
| **QA-21** | Order | Create order w/ past `expiresAt` | `201` (order saved w/ expiry) | `201` | **PASS** | `task-2591` | Info | — |
| **QA-22** | Payment | Pay expired order | `400 Order has expired` | `400 Order has expired` | **PASS** | `task-2591` | Info | — |
| **QA-23** | Order | Valid `POST /api/v1/orders` (`100000` paise) | `201` + `checkoutToken` | `201` | **PASS** | `task-2591` | Info | — |
| **QA-24** | Security/Tenant | Merchant B accesses Merchant A order | `404` / `403` isolated | `404 RESOURCE_NOT_FOUND` | **PASS** | `task-2591` | Info | — |
| **QA-25** | CheckoutSecurity | `GET /api/v1/checkout-session/orders/{id}` without token | `401` | `401` | **PASS** | `task-2591` | Info | — |
| **QA-26** | CheckoutSecurity | Token from Order 2 used on Order 1 | `401` | `401` scoped mismatch | **PASS** | `task-2591` | Info | — |
| **QA-27** | CheckoutSecurity | Valid `X-Checkout-Token` | `200`, `amount=100000` | `200`, `amount=100000` | **PASS** | `task-2591` | Info | — |
| **QA-28** | Payment | `POST /api/v1/payments` (`CARD`, valid key) | `201 SUCCESS` | `201 status=SUCCESS,provider=PSP_B` | **PASS** | `task-2591` | Info | — |
| **QA-29** | Idempotency | Replay same key + same body | `201` identical ID | `201 sameId=True` | **PASS** | `task-2591` | Info | — |
| **QA-30a** | Idempotency | Reuse `POST /api/v1/payments` key w/ unknown `"amount": 99900` | `400`/`409` or explicit schema error | **`201` replay (ignored `"amount"`)** | **FAIL** | `task-2581` | **Low** | **`BUG-QA-03`**: `CreatePaymentRequest` lacks `amount` & Jackson drops unknown properties silently |
| **QA-30b** | Idempotency | Reuse `POST /api/v1/payments` key w/ different `method` (`CARD->UPI`) | `409 IDEMPOTENCY_CONFLICT` | `409 IDEMPOTENCY_CONFLICT` | **PASS** | `task-2591` | Info | — |
| **QA-31** | Payment | Different key paying already-paid Order 1 | `400 Order has already been paid` | `400 Order has already been paid` | **PASS** | `task-2591` | Info | Prevents double payment of orders |
| **QA-32** | Ledger | `GET /api/v1/ledger` after ₹1,000 payment | `200`, `netBalance=97876` | `200 netBalance=97876` | **PASS** | `task-2591` | Low | Exact math (`100000 - 1800 - 324`); raw `Map` schema (**`BUG-QA-05`**) |
| **QA-33** | Refund | `POST /api/v1/payments/{id}/refunds` (`20000` paise) | `201 SUCCESS` | `201 status=SUCCESS` | **PASS** | `task-2591` | Info | — |
| **QA-34** | Refund | Over-refund (`90000` > remaining `80000`) | `400` | `400 Refund amount exceeds remaining` | **PASS** | `task-2591` | Info | — |
| **QA-35** | Settlement | `POST /api/v1/merchant/settlements` | `201`, `netAmount=77876` + UTR | `201`, `netAmount=77876,gross=100000,fees=1800,gst=324,refunds=20000` | **PASS** | `task-2591` | Info | — |
| **QA-36** | Settlement | Immediate duplicate `POST /settlements` | `400` (cannot double-settle) | `400 No positive unsettled ledger balance` | **PASS** | `task-2591` | Info | — |
| **QA-37** | Dispute | `POST /api/v1/merchant/disputes` | `201 NEEDS_RESPONSE` | `201 status=NEEDS_RESPONSE` | **PASS** | `task-2591` | Info | — |
| **QA-38** | Dispute | `POST /disputes/{id}/respond` | `200 UNDER_REVIEW` | `200 status=UNDER_REVIEW` | **PASS** | `task-2591` | Info | — |
| **QA-39** | Dispute | `POST /disputes/{id}/resolve` (`WON`) | `200 WON` + balance restored | `200 status=WON` | **PASS** | `task-2591` | Info | — |
| **QA-40** | Dispute | Duplicate resolve on `WON` dispute | `422` / `400 INVALID_STATE_TRANSITION` | `400 code=INVALID_STATE_TRANSITION` | **PASS** | `task-2591` | Info | BusinessException maps to `400` |
| **QA-41** | Webhook/Inbound | `POST /api/v1/webhooks/razorpay` bad sig | `400 INVALID_SIGNATURE` | `400 INVALID_SIGNATURE` | **PASS** | `task-2591` | Info | — |
| **QA-42** | Webhook/SSRF | Register `http://127.0.0.1:8080/internal` | `400` SSRF blocked | `400` SSRF error | **PASS** | `task-2591` | Info | — |
| **QA-43** | Webhook/SSRF | Register `http://169.254.169.254/latest/meta-data` | `400` metadata IP blocked | `400` SSRF error | **PASS** | `task-2591` | Info | — |
| **QA-44** | PaymentLink | 1st link redemption (`maxUses=1`) | `201` + order created | `201` | **PASS** | `task-2591` | Info | — |
| **QA-45** | PaymentLink | 2nd redemption (`maxUses=1`) | `400` expired/inactive | `400` blocked | **PASS** | `task-2591` | Info | — |
| **QA-46** | PaymentMethods | `GET /api/v1/payment-methods/netbanking` | `200` list of banks | `200` (`len=1562`) | **PASS** | `task-2591` | Info | — |
| **QA-47** | Routing | `GET /api/v1/routing/rules` | `200` array | `200 []` | **PASS** | `task-2591` | Info | — |
| **QA-48** | Analytics | `GET /api/v1/analytics/payments/search` (ES offline) | `200 []` graceful fallback | `200 data=[]` | **PASS** | `task-2591` | Info | — |
| **QA-49** | Admin/Sim | Merchant JWT on `GET /api/v1/admin/simulations` | `403 FORBIDDEN` | `403 FORBIDDEN` | **PASS** | `task-2591` | Info | — |

---

## Phase 13 — Automated Maven Test Suite Breakdown (`211 / 211` Passed)

Command: `mvn test "-Dspring.profiles.active=test"` -> **Exit `0`** (`Tests run: 211, Failures: 0, Errors: 0, Skipped: 0`, `01:02 min` in `task-2539`).

- **Unit & Domain Tests**: `IdempotencyServiceTest` (`2`), `PaymentStateMachineTest` (`2`), `PaymentEventPublisherTest` (`3`), `CashfreeProviderTest` (`4`), `RazorpayProviderTest` (`7`), `RazorpayConfigTest` (`3`), `MockPaymentProviderTest` (`2`), `UpiPaymentProviderTest` (`6`), `ProviderRouterTest` (`3`), `RefundServiceTest` (`4`), `WebhookServiceTest` (`2`), `FlywaySchemaValidationTest` (`2`).
- **Controller, Service, Ledger & Security Integration Suites**: `CheckoutSecurityAndPaymentLinkIntegrationTest` (`2`), `AuditSecurityAndLedgerFixesIntegrationTest` (`5`), `AuthenticationSecurityIntegrationTest` (`3`), `ObservabilityMetricsIntegrationTest` (`2`), `DisputeIntegrationTest` (`1`), `SettlementIntegrationTest` (`1`), `LedgerComprehensiveIntegrationTest` (`2`), `MerchantConfigPersistenceIntegrationTest` (`2`), `MerchantRegistrationIntegrationTest` (`1`), `PaymentLifecycleValidationIntegrationTest` (`4`), `PaymentSseMultiInstanceIntegrationTest` (`2`), `PaymentReconciliationIntegrationTest` (`1`), `PaymentReconciliationSchedulerIntegrationTest` (`2`), `RefundComprehensiveIntegrationTest` (`3`), `RefundIntegrationTest` (`1`), `OutboxRelayComprehensiveIntegrationTest` (`2`), `OutboundWebhookIntegrationTest` (`2`), `WebhookIntegrationTest` (`4`), `DlqAndResilienceIntegrationTest` (`1`), `AnalyticsPipelineIntegrationTest` (`2`), `HistorianFailureIsolationIntegrationTest` (`1`), `MultiDatastoreIntegrationTest` (`1`), `UpiIntegrationTest` (`2`), `RazorpayIntegrationTest` (`1`), `ProviderFailoverIntegrationTest` (`1`), `Phase8BackendIntegrationTest` (`9`), `Phase9ObservabilityIntegrationTest` (`3`), `Phase10OpenApiIntegrationTest` (`2`), `PaymentPlatformIntegrationTest` (`1`), `LiveApiVerificationRunnerTest` (`1`).
- **Concurrency & E2E Suites**: `IdempotencyComprehensiveIntegrationTest` (`4`), `IdempotencyConcurrencyIntegrationTest` (`1`), `IdempotencyLockInterruptIntegrationTest` (`1`), `FastPay21ReliabilityLoadIntegrationTest` (`4`), `PaymentOrchestrationPlatformIntegrationTest` (`15`), `FastPayCompleteMerchantLifecycleE2ETest` (`31`), `FastPay21CustomerE2ETest` (`50`).

---

## Infrastructure & External Dependencies Status (Blocked / Not Tested Live)

| Component / Scenario | Status | Why Blocked / Unverified Locally |
|---|---|---|
| Live PostgreSQL `16` + `ddl-auto: validate` + `Flyway` | **BLOCKED / NOT TESTED** | Port `5432` closed & `docker` CLI missing (`test` runs H2 `MODE=PostgreSQL` w/ `ddl-auto: update`) |
| Live MySQL `8.0` Historian DB | **BLOCKED / NOT TESTED** | Port `3306` open, but `mysqluser` credentials unavailable (`test` runs H2 `MODE=MySQL`); plus `provider_health_logs` SQL table has no JPA entity (`BUG-QA-04`) |
| Live Redis Cluster (`SET NX EX`, Lua script, Rate limit, SSE Pub/Sub) | **BLOCKED / NOT TESTED** | Port `6379` closed (verified via local fallback + Mockito unit mocks) |
| Live RabbitMQ Broker AMQP + DLQ Routing | **BLOCKED / NOT TESTED** | Port `5672` closed (`auto-startup: false` in `test`; verified via Spring `AFTER_COMMIT` event bus) |
| Live Elasticsearch Cluster Indexing & Search | **BLOCKED / NOT TESTED** | Port `9200` closed (auto-config excluded in `test`; graceful empty fallback verified) |
| Live Razorpay & Cashfree Sandbox API Calls | **NOT TESTED** | Real sandbox credentials unavailable (verified via SDK offline fallback & `MockRestServiceServer` contract tests) |
| Docker Compose Multi-Container Stack | **BLOCKED** | `docker` CLI is not installed on this Windows host (`exit 1`) |

---

## Consolidated Findings & Prioritized Remediation Roadmap

1. **`BUG-QA-02` [High] Missing Spring MVC Client Error Handlers in `GlobalExceptionHandler`**: `HttpRequestMethodNotSupportedException`, `HttpMessageNotReadableException`, and `MethodArgumentTypeMismatchException` currently fall through to `@ExceptionHandler(Exception.class)` and return `500 INTERNAL_ERROR` with stack-trace logging instead of proper `405` / `400` responses.
2. **`BUG-QA-01` [High] `spring-boot:run -Dspring-boot.run.profiles=test` Startup Failure**: Putting `application-test.yml` and `h2` solely in `src/test/` causes `mvn spring-boot:run` with `test` profile to attempt live MySQL connections and crash in `DualFlywayConfig`. Provide a `local-h2` runtime profile or document `mvn spring-boot:test-run` clearly.
3. **`BUG-QA-04` [Medium] Unmapped MySQL `provider_health_logs` Table**: Either add the missing historian JPA entity/listener writer or remove/document the unused SQL table in a future migration.
4. **`BUG-QA-03` [Low] `CreatePaymentRequest` Silently Ignores Unknown `amount` Property**: Enable `@JsonIgnoreProperties(ignoreUnknown = false)` or reject unexpected `amount` inputs on `POST /api/v1/payments` so integrators don't mistakenly assume their JSON amount overrode the Order amount.
5. **`BUG-QA-05` [Low] Minor Response Envelope Inconsistency & Missing JaCoCo**: Align `LedgerController` (`Map.of`) and `SecurityConfig` (`error.message`) to match `ApiResponse` (`error.description`), and add `jacoco-maven-plugin` to `pom.xml` if automated branch/line coverage thresholds are needed in CI.
6. **Verify Live Infra Stack in Docker/CI**: Run `docker compose --profile full-stack up` on a Docker-enabled Linux/CI runner to validate Postgres `ddl-auto: validate`, Flyway `V1..V17`, Redis Pub/Sub, RabbitMQ DLQ routing, and Elasticsearch indexing under real containers.

---

## Continuation — Advanced QA Investigation

- See [FASTPAY_ADVANCED_QA_REPORT.md](file:///c:/Users/ilove/OneDrive/Desktop/razorpay/FASTPAY_ADVANCED_QA_REPORT.md) for the subsequent read-only advanced assessment (`TEST 1` through `TEST 10`) covering live payment/refund concurrency, ledger arithmetic integrity, webhook fail-closed signature verification, cross-merchant tenant isolation, outbox/DLQ & reconciliation suites, Resilience4j registry wiring (`BUG-ADV-03`), oversized `100KB` column overflow handling (`BUG-ADV-01`), and `DELETE /api/v1/ledger` (`BUG-ADV-02`).

---

## Remediation Status Update (Phases 1–5)

Following the QA assessments, targeted fixes were implemented and verified across **218 / 218** automated Maven tests (`mvn test "-Dspring.profiles.active=test"`, exit `0`, `BUILD SUCCESS`), plus **11 / 11** payment/refund/ledger concurrency regression tests (exit `0`).

| Defect ID | Resolution Status | Fix Summary & Regression Verification |
|---|---|---|
| **`BUG-QA-02`** | **FIXED & VERIFIED** | Added `HttpRequestMethodNotSupportedException` (`405` + `Allow` header), `HttpMessageNotReadableException` (`400`), `MethodArgumentTypeMismatchException` (`400`), `MissingServletRequestParameterException` (`400`), `ConstraintViolationException` (`400`), `AccessDeniedException` (`403`), and `NoResourceFoundException` (`404`) handlers in `GlobalExceptionHandler.java`, plus `METHOD_NOT_ALLOWED` / `FORBIDDEN` in `ErrorCode.java`. Verified in `GlobalExceptionHandlerIntegrationTest` (`3/3` passed, exit `0`). |
| **`BUG-QA-03`** | **FIXED & VERIFIED** | Updated `CreatePaymentRequest.java` to reject unknown JSON properties via `@JsonAnySetter` + `@AssertTrue` (bypassing Spring Boot's `FAIL_ON_UNKNOWN_PROPERTIES=false` default), added optional frontend-compatible `amount`, `bank`, and `confirm` fields, and enforced strict `request.getAmount().equals(order.getAmount())` checks in `PaymentService.java` so clients cannot override order amounts (`400`) or spoof mismatched amounts on idempotent retries (`409`). Verified in `Phase2InputValidationIntegrationTest` (`2/2` passed, exit `0`). |
| **`BUG-QA-04`** | **CLOSED AS OBSOLETE (ADR-01)** | Confirmed `provider_health_logs` in `src/main/resources/db/migration/mysql/V1__historian_schema.sql` is superseded by PostgreSQL `provider_health` (`ProviderHealthEngine.syncHealthStatusWithDb`) and in-memory telemetry. No unused entity or migration deletion was introduced; architectural decision recorded in `docs/ARCHITECTURE.md` (`ADR-01`). |
| **`BUG-QA-05`** | **FIXED & VERIFIED** (JaCoCo remains **UNRESOLVED / OUT OF SCOPE**) | Added `message` alongside `description` in `ApiResponse.ErrorDetails` (satisfying both backend `$.error.description` tests and frontend `error?.message` consumers), updated `SecurityConfig.java` handlers to serialize `ApiResponse.error(...)` with ISO timestamps, introduced typed `LedgerResponse.java` in `LedgerController.java` (preserving backward-compatible top-level ledger fields + `data` envelope), and aligned `RoutingRulesController.java` errors to `ApiResponse.error(...)`. Verified in `AuditSecurityAndLedgerFixesIntegrationTest` (`5/5`), `AuthenticationSecurityIntegrationTest` (`3/3`), and `Phase8BackendIntegrationTest` (`9/9`). `jacoco-maven-plugin` remains absent in `pom.xml`. |
| **`BUG-QA-01`** | **UNRESOLVED (By Design for Test Profile)** | `mvn spring-boot:run -Dspring-boot.run.profiles=test` still omits test-scoped `h2` & `application-test.yml`; local H2 execution uses `mvn spring-boot:test-run -Dspring-boot.run.profiles=test` (`READY=True`, exit `0`). |
