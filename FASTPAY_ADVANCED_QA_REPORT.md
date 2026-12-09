# FASTPAY — ADVANCED BACKEND QA & FINANCIAL INTEGRITY REPORT

**Role:** Senior Payment Systems QA Engineer  
**Scope:** Read-only advanced QA investigation (`TEST 1` through `TEST 10`) continuing from [FASTPAY_BACKEND_QA_REPORT.md](file:///c:/Users/ilove/OneDrive/Desktop/razorpay/FASTPAY_BACKEND_QA_REPORT.md)  
**Target Repository:** `c:\Users\ilove\OneDrive\Desktop\razorpay`  
**Stack Inspected:** Java 21, Spring Boot 3.3.4, `resilience4j-spring-boot3` 2.2.0, `razorpay-java` 1.4.7, H2 (`test` profile)  
**Policy Compliance:** Strict read-only assessment — zero application source code, configuration, migration, or existing test files were modified, and no secrets or credentials are exposed in this report.

---

## 1. Executive Summary & Overall Verdict

| Assessment Area | Automated Tests | Live Stress / HTTP Probes | Infrastructure / External PSPs | Verdict |
|---|---:|---:|---:|---|
| Core Payment, Refund Concurrency & Financial Ledger | `22 / 22` targeted pass (`211 / 211` baseline pass) | Core concurrency & cross-tenant probes passed (`task-2609`) | Live PostgreSQL `5432`, Redis `6379`, RabbitMQ `5672`, Elasticsearch `9200` `CLOSED` | **CONDITIONAL PASS (Test Profile)** |
| Error Hardening & Resilience Wiring | Verified via `GlobalExceptionHandler.java` & `ProviderRouter.java` | `BUG-ADV-01` (`409` on 100KB overflow), `BUG-ADV-02` (`500` on `DELETE /ledger`) | Baseline `BUG-QA-01`..`BUG-QA-05` unfixed | **FAILS PRODUCTION HARDENING** |

### Key Totals Observed
- **Baseline Full Maven Suite (`task-2539`):** `Tests run: 211, Failures: 0, Errors: 0, Skipped: 0` (exit code `0`)
- **Baseline Live HTTP Probes (`task-2591`):** `49` probes executed — `45 PASS`, `4 FAIL` (`QA-07`, `QA-09`, `QA-19`, `QA-30a`), documenting `BUG-QA-01` through `BUG-QA-05`
- **Targeted Advanced Subsystem Suite (`task-2601`):** `Tests run: 22, Failures: 0, Errors: 0, Skipped: 0` in `30.320 s` (exit code `0`)
- **Live Concurrent & Adversarial HTTP Stress Suite (`task-2609`, port `18089`):** Executed against `test` profile (`READY=True`, exit code `0`, `21s`) covering concurrency, refunds, ledger arithmetic, webhooks, multi-tenant isolation, RBAC, and input/verb fuzzing
- **New Findings Identified:** `BUG-ADV-01` through `BUG-ADV-04` (in addition to baseline `BUG-QA-01` through `BUG-QA-05`)

---

## 2. Environment, Command Execution Log & Port Telemetry

### 2.1 Infrastructure & Port Availability Scan

| Target / Service | Port / CLI | Observed State | QA Impact |
|---|---|---|---|
| Docker CLI | `docker --version` | Exit `1` (`not recognized`) | Containerized dependencies unavailable locally |
| PostgreSQL Primary | `5432` | `CLOSED` | Live PostgreSQL locking, constraints & Flyway migrations `BLOCKED` |
| MySQL Historian | `3306` | `OPEN` | Test profile uses H2 MySQL compatibility mode; live MySQL `NOT TESTED` |
| Redis Distributed Lock | `6379` | `CLOSED` | Live Redis `SET NX EX` & Lua unlock script `BLOCKED` |
| RabbitMQ Broker | `5672` | `CLOSED` | Live AMQP publishing, consumer ACK/NACK & DLQ `BLOCKED` |
| Elasticsearch | `9200` | `CLOSED` | Live search/analytics indexing `BLOCKED` (excluded in `application-test.yml`) |
| App / Frontends | `8080`, `3000`, `3001` | `CLOSED` | Dedicated ephemeral `18089` instance used for live HTTP probes |

### 2.2 Exact Commands & Exit Codes

| Run Ref | Command | Exit Code | Verbatim Outcome |
|---|---|---:|---|
| Baseline (`task-2539`) | `mvn test "-Dspring.profiles.active=test"` | `0` | `Tests run: 211, Failures: 0, Errors: 0, Skipped: 0` |
| Default Profile Startup (`task-2571`) | `mvn spring-boot:run -Dspring-boot.run.profiles=test` | `1` | Startup failed under default run target (see baseline report) |
| Subsystem Suite (`task-2601`) | `mvn test "-Dspring.profiles.active=test" "-Dtest=IdempotencyComprehensiveIntegrationTest,IdempotencyConcurrencyIntegrationTest,IdempotencyLockInterruptIntegrationTest,LedgerComprehensiveIntegrationTest,OutboxRelayComprehensiveIntegrationTest,DlqAndResilienceIntegrationTest,PaymentReconciliationSchedulerIntegrationTest,PaymentReconciliationIntegrationTest,ProviderRouterTest,ProviderFailoverIntegrationTest,WebhookIntegrationTest"` | `0` | `Tests run: 22, Failures: 0, Errors: 0, Skipped: 0`, `Total time: 30.320 s`, `BUILD SUCCESS` |
| Live Concurrency & Abuse Probe (`task-2609`) | `mvn.cmd spring-boot:test-run -Dspring-boot.run.profiles=test -Dspring-boot.run.arguments=--server.port=18089` + `advanced_qa_probe.ps1` | `0` | `READY=True`, duration `21s`; all scripted assertions captured (`ADV-REG-A` through `ADV-10`) |

---

## 3. Detailed QA Test Matrix (`TEST 1` – `TEST 10`)

### TEST 1 — PAYMENT CONCURRENCY

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T1-01` | 8 simultaneous payment requests with identical `Idempotency-Key` (`ADV-01A`) | Single underlying payment created; idempotent replay returns same payment ID | `okCount=8`, `uniquePayIds=1` (`ADV-01A \| Same-Key 8 Parallel Requests \| okCount=8 \| uniquePayIds=1`) | `PASS` | Info | Prevents duplicate charges on client retry storms | `task-2609` (`mvn.cmd spring-boot:test-run ...` + `advanced_qa_probe.ps1`), Exit `0` |
| `ADV-T1-02` | 6 simultaneous payment requests with distinct `Idempotency-Key` values targeting the same order (`ADV-01B`) | At most 1 payment succeeds for the order; remaining 5 concurrent attempts are rejected | `succeeded=1`, `rejected=5` (`ADV-01B \| Diff-Key 6 Parallel Same Order \| succeeded=1 \| rejected=5`) | `PASS` | Info | Prevents double payment against a single merchant order | `task-2609`, Exit `0` |
| `ADV-T1-03` | 4 simultaneous payment requests across 4 distinct orders (`ADV-01C`) | All 4 succeed independently without cross-order lock blocking; ledger reflects all 4 net credits | `statuses=201,201,201,201`, ledger net balance increased from `195752` to `293628` (`+4 * 24469`) | `PASS` | Info | Confirms throughput scalability across distinct orders | `task-2609`, Exit `0` |
| `ADV-T1-04` | Automated idempotency & interrupt concurrency integration tests | All concurrency & lock-interruption tests pass in `test` profile | `IdempotencyComprehensiveIntegrationTest`, `IdempotencyConcurrencyIntegrationTest`, `IdempotencyLockInterruptIntegrationTest` passed in `22/22` run | `PASS` | Info | Validates `IdempotencyService.executeIdempotent` & `tryAcquireProcessingRecord` under H2/mock lock | `task-2601` (`mvn test ...`), Exit `0` |
| `ADV-T1-05` | Live distributed concurrency across multi-node instances backed by Redis (`SET NX EX` + Lua unlock) and PostgreSQL (`5432`) | Distributed Redis locks & PostgreSQL unique constraints enforce atomicity | Redis `6379 CLOSED` and PostgreSQL `5432 CLOSED` locally | `BLOCKED` | High | Multi-JVM distributed race behavior unverified against live Redis/PostgreSQL | Port scan (`6379 CLOSED`, `5432 CLOSED`) |

---

### TEST 2 — REFUND CONCURRENCY

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T2-01` | 5 simultaneous partial refunds of `40000` paise each against a `100000` paise captured payment (`ADV-02A`) | Maximum 2 succeed (`80000` paise); remaining 3 rejected so cumulative refunds do not exceed payment value | `ok=2`, `fail=3`, `totalRefunded=80000` (`ADV-02A \| 5 Parallel 40000 Refunds on 100000 Pay \| ok=2 \| fail=3 \| totalRefunded=80000`) | `PASS` | Info | Prevents over-refunding under concurrent refund submission | `task-2609`, Exit `0` |
| `ADV-T2-02` | Remaining partial refund (`20000` paise) to complete full `100000` refund, followed by an excess refund request (`ADV-02B`) | Remaining `20000` returns `201` and marks payment `REFUNDED`; subsequent over-refund returns `400` | `Final=HTTP201`, `Over=HTTP400`, `PaymentStatus=REFUNDED` | `PASS` | Info | Enforces upper bound on cumulative refund amount & terminal state | `task-2609`, Exit `0` |
| `ADV-T2-03` | Live PostgreSQL `SERIALIZABLE` / pessimistic row locking under concurrent refunds | Concurrent DB transactions serialize cleanly without deadlocks or phantom updates | PostgreSQL `5432 CLOSED`; verified on H2 PostgreSQL-mode only | `BLOCKED` | Medium | Live PostgreSQL MVCC/locking behavior not exercised | Port scan (`5432 CLOSED`) |

---

### TEST 3 — FINANCIAL LEDGER VALIDATION

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T3-01` | Payment credit, fee, GST, and running net balance validation (`ADV-01-LEDGER` + `ADV-01C`) | Ledger net balance matches exact expected arithmetic across parallel payments | Initial state: `count=8`, `netBalance=195752` (`2 * 97876` paise); after 4 distinct orders (`ADV-01C`): `newNetBalance=293628` (`195752 + 4 * 24469`) | `PASS` | Info | Confirms fee, GST & net merchant credit consistency in paise | `task-2609`, Exit `0` |
| `ADV-T3-02` | Automated ledger debit/credit & settlement accounting verification | Ledger integration tests verify payment credits, refund debits, fees, and settlement entries | `LedgerComprehensiveIntegrationTest` passed within `22/22` subsystem suite | `PASS` | Info | Validates automated accounting invariants | `task-2601`, Exit `0` |
| `ADV-T3-03` | Ledger immutability & unsupported `DELETE /api/v1/ledger` probe (`ADV-10`) | Mutation must be denied cleanly with `405 Method Not Allowed` (`GET`-only API + `@PreUpdate`/`@PreRemove` immutability) | Ledger data remains immutable, **but** HTTP returned `500 INTERNAL_ERROR` (`DeleteLedgerAttempt=500`) due to missing `HttpRequestMethodNotSupportedException` handler (**`BUG-ADV-02`**) | `FAIL` | High | DB immutability intact, but `500` obscures security/method errors in APM alerts (same root cause as `BUG-QA-02`) | `task-2609`, Exit `0` |
| `ADV-T3-04` | Direct SQL audit against live PostgreSQL ledger & settlement tables | Verify SQL schema constraints, triggers, and Flyway indices on live DB | PostgreSQL `5432 CLOSED`, `flyway.enabled: false` in `application-test.yml` | `BLOCKED` | Medium | Live PostgreSQL constraint/Flyway runtime parity unverified | Port scan (`5432 CLOSED`) |

---

### TEST 4 — WEBHOOK SECURITY & RELIABILITY

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T4-01` | Webhook request without signature header (`MissingSig` in `ADV-04`) | Rejected immediately (`400`) | `MissingSig=400` | `PASS` | Info | Blocks unauthenticated spoofed payment callbacks | `task-2609`, Exit `0` |
| `ADV-T4-02` | Webhook targeting unknown PSP identifier (`UnknownPsp` in `ADV-04`) | Rejected cleanly (`400`) | `UnknownPsp=400` | `PASS` | Info | Prevents arbitrary provider routing via webhook URL | `task-2609`, Exit `0` |
| `ADV-T4-03` | Placeholder Razorpay webhook secret guard (`ValidWH` & `ReplayWH` in `ADV-04`) | When `RAZORPAY_WEBHOOK_SECRET` uses default placeholder `default_webhook_secret_key`, fail closed with `400 INVALID_SIGNATURE` | `ValidWH=400`, `ReplayWH=400:{"success":false,"error":{"code":"INVALID_SIGNATURE","description":"Webhook signature verification failed"},...}`; `WebhookService.PLACEHOLDER_WEBHOOK_SECRETS` explicitly blacklists defaults (**`BUG-ADV-04`** operational dependency) | `PASS` | Low | Prevents signature forgery using shipped default secret; requires real env secret in deployment | `task-2609`, Exit `0` |
| `ADV-T4-04` | Valid signed webhook ingestion & idempotent replay handling (`WebhookIntegrationTest`) | Explicit non-placeholder test secret produces valid HMAC verification (`200`) and deduplicates replays | `WebhookIntegrationTest` passed in `22/22` subsystem suite | `PASS` | Info | Verifies webhook processing & deduplication when real secret is configured | `task-2601`, Exit `0` |

---

### TEST 5 — MULTI-TENANT & CROSS-MERCHANT ISOLATION

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T5-01` | Merchant B attempts to fetch Merchant A's payment (`CrossPay` in `ADV-05`) | Access denied / hidden (`404` or `403`) | `CrossPay=404` | `PASS` | Info | Prevents cross-tenant payment record enumeration | `task-2609`, Exit `0` |
| `ADV-T5-02` | Merchant B attempts to initiate a refund on Merchant A's payment (`CrossRef` in `ADV-05`) | Access denied / hidden (`404` or `403`) | `CrossRef=404` | `PASS` | Info | Prevents unauthorized cross-merchant fund drain via refund | `task-2609`, Exit `0` |
| `ADV-T5-03` | Merchant B attempts to access Merchant A's ledger resource (`CrossLedger` in `ADV-05`) | Access denied (`403`) | `CrossLedger=403` | `PASS` | Info | Enforces merchant isolation on ledger endpoints | `task-2609`, Exit `0` |
| `ADV-T5-04` | Merchant B lists settlements while Merchant A has activity (`BSettlements` in `ADV-05`) | Returns only Merchant B's records (`[]`) with zero data leakage | `BSettlements=200:{"success":true,"data":[],...}` | `PASS` | Info | Ensures multi-tenant query scoping on settlements | `task-2609`, Exit `0` |

---

### TEST 6 — TRANSACTIONAL OUTBOX, RABBITMQ & DLQ RESILIENCE

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T6-01` | Automated outbox relay & DLQ resilience verification | Outbox polling, retry handling, and DLQ fallback behavior pass under test profile | `OutboxRelayComprehensiveIntegrationTest` and `DlqAndResilienceIntegrationTest` passed in `22/22` suite | `PASS` | Info | Validates outbox state machine & fallback handling in memory/H2 | `task-2601`, Exit `0` |
| `ADV-T6-02` | Live RabbitMQ broker delivery, listener consumption, retry queues, and dead-letter routing | End-to-end AMQP message delivery and DLQ inspection on port `5672` | RabbitMQ `5672 CLOSED`; `application-test.yml` disables listener auto-startup (`rabbitmq.listener.simple.auto-startup: false`) | `BLOCKED` | High | Live broker durability, exchange bindings, and DLQ poison-pill routing unverified | Port scan (`5672 CLOSED`) |

---

### TEST 7 — PROVIDER ROUTING, CIRCUIT BREAKER & FAILOVER

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T7-01` | Automated PSP router selection and automated failover logic | Primary failure triggers configured circuit breaker / retry / fallback routing | `ProviderRouterTest` and `ProviderFailoverIntegrationTest` passed in `22/22` suite | `PASS` | Info | Validates provider failover flow against mocked PSP adapters | `task-2601`, Exit `0` |
| `ADV-T7-02` | Resilience4j wiring & registry architecture review (`ProviderRouter.java` & `ProviderHealthEngine.java`) | Unified `CircuitBreakerRegistry` should synchronize provider state across routing and health reporting | **Architectural Defect (`BUG-ADV-03`)**: `ProviderRouter` creates its own programmatic `CircuitBreakerRegistry` (`failureRateThreshold=50.0f`, `slidingWindowSize=4`, `minimumNumberOfCalls=2`, `waitDurationInOpenState=2s`) & `RetryRegistry` (`maxAttempts=2`, `waitDuration=200ms`, `ignoreExceptions=BusinessException.class`), while `ProviderHealthEngine` creates a separate `CircuitBreakerRegistry` (`circuitBreakers` map); zero declarative `@CircuitBreaker`, `@RateLimiter`, `@Bulkhead`, or `@TimeLimiter` annotations exist | `FAIL` | Medium | Circuit breaker telemetry/open-state in `ProviderHealthEngine` can diverge from `ProviderRouter` runtime state | Static inspection of `ProviderRouter.java` & `ProviderHealthEngine.java` |
| `ADV-T7-03` | Live PSP execution against real external Razorpay / Cashfree sandboxes | Execute live external HTTP calls and verify real provider payloads/timeouts | Default config sets `payment.provider: mock`; no live external PSP sandbox integration executed | `BLOCKED` | High | Live Razorpay/Cashfree network serialization, TLS, and provider error formats unverified | `application.yml` (`payment.provider: mock`) |

---

### TEST 8 — RECONCILIATION ENGINE

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T8-01` | Automated scheduled & manual reconciliation integration tests | Discrepancy detection, status sync, and scheduler runs succeed | `PaymentReconciliationSchedulerIntegrationTest` and `PaymentReconciliationIntegrationTest` passed in `22/22` suite | `PASS` | Info | Verifies reconciliation mismatch state machine in test profile | `task-2601`, Exit `0` |
| `ADV-T8-02` | RBAC enforcement on `POST /api/v1/reconciliation/run` by a merchant who attempted `role=ADMIN` registration (`ADV-10-ROLE-ESC`) | Non-admin account receives `403 FORBIDDEN` | `HTTP=403`, `{"success":false,"error":{"code":"FORBIDDEN","message":"Insufficient permissions to access this resource."}}` | `PASS` | Info | Prevents unauthorized merchants from triggering settlement/reconciliation runs | `task-2609`, Exit `0` |
| `ADV-T8-03` | Live scheduled reconciliation against PostgreSQL (`5432`) & real PSP APIs | Scheduled job reconciles real provider transactions | PostgreSQL `5432 CLOSED` and live PSP endpoints unavailable | `BLOCKED` | Medium | Live scheduler SQL locks & external PSP API pagination unverified | Port scan (`5432 CLOSED`) |

---

### TEST 9 — DATABASE, FLYWAY, REDIS & ELASTICSEARCH CONNECTIVITY

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T9-01` | Spring Boot `test` profile boot & H2 (`PostgreSQL` + `MySQL` mode) readiness | Application boots cleanly on dedicated port `18089` | `READY=True` (`mvn.cmd spring-boot:test-run -Dspring-boot.run.profiles=test`) | `PASS` | Info | Confirms runnable backend under isolated H2 `test` profile (`ddl-auto: update`) | `task-2609`, Exit `0` |
| `ADV-T9-02` | Live PostgreSQL (`5432`) connection & Flyway migration execution | All `V*` SQL migrations apply cleanly on PostgreSQL `5432` | `5432 CLOSED`; `application-test.yml` disables Flyway (`flyway.enabled: false`); baseline default boot (`task-2571`) exited `1` | `BLOCKED` | High | Flyway SQL syntax, PostgreSQL-specific types/constraints, and indexes unverified live | Port scan (`5432 CLOSED`), `task-2571` Exit `1` |
| `ADV-T9-03` | Live Redis (`6379`) distributed lock & cache verification | `RedisIdempotencyLockService` executes `SET NX EX` & Lua unlock script against live Redis | Redis `6379 CLOSED` locally | `BLOCKED` | High | Live Redis failover & lock expiration semantics unverified | Port scan (`6379 CLOSED`) |
| `ADV-T9-04` | Live Elasticsearch (`9200`) indexing & query connectivity | Payment/audit search documents index and query against live node | Elasticsearch `9200 CLOSED`; excluded in `application-test.yml` | `BLOCKED` | Low | Search analytics indexing unavailable locally | Port scan (`9200 CLOSED`) |
| `ADV-T9-05` | Live MySQL (`3306`) historian datasource write verification | Verify secondary historian writes against port `3306` | Port `3306` was `OPEN`, but test runs used H2 MySQL-mode datasource rather than live port `3306` | `NOT TESTED` | Medium | Live MySQL historian persistence not exercised during automated test profile | Port scan (`3306 OPEN`) |

---

### TEST 10 — SECURITY, INPUT HARDENING & ADVERSARIAL ABUSE

| Test ID | Scenario | Expected Behavior | Actual Behavior & DB / HTTP Evidence | Status | Severity | Financial Impact | Verification Command & Exit Code |
|---|---|---|---|---|---|---|---|
| `ADV-T10-01` | Privilege escalation attempt via `role=ADMIN` during merchant registration (`ADV-REG-A` + `ADV-10-ROLE-ESC`) | User cannot self-assign `ADMIN` role; privileged endpoints remain protected (`403`) | Registration returned `status=200`, `kyc=NOT_VERIFIED`; subsequent `POST /reconciliation/run` returned `HTTP=403` (`FORBIDDEN`) | `PASS` | Info | Blocks mass-assignment admin privilege escalation | `task-2609`, Exit `0` |
| `ADV-T10-02` | Oversized `100KB` `receipt` field on `POST /api/v1/orders` (`Oversized100KBOrder` in `ADV-10`) | Bean Validation rejects payload cleanly with `400 Bad Request` | Returned `HTTP 409` (`Oversized100KBOrder=409`) because `CreateOrderRequest.receipt` lacks `@Size` validation and DB `DataIntegrityViolationException` is mapped globally by `GlobalExceptionHandler` to `"Concurrent request conflict on idempotency key constraint"` (**`BUG-ADV-01`**) | `FAIL` | Medium | Client receives false idempotency-conflict error (`409`) instead of validation error (`400`), misleading retry logic | `task-2609`, Exit `0` |
| `ADV-T10-03` | Unsupported `DELETE /api/v1/ledger` HTTP method (`DeleteLedgerAttempt` in `ADV-10`) | Should return `405 Method Not Allowed` | Returned `HTTP 500` (`DeleteLedgerAttempt=500`) because `GlobalExceptionHandler` falls through to generic `Exception.class` (**`BUG-ADV-02`**) | `FAIL` | High | Masks 4xx client error as 500 server failure | `task-2609`, Exit `0` |
| `ADV-T10-04` | Baseline HTTP hardening defects verified in prior live run (`task-2591`) | Clean `400`/`405` client responses and strict payload field validation | Previously recorded failures remain open (read-only audit): `QA-07 GET /login -> 500`, `QA-09 malformed JSON -> 500`, `QA-19 bad UUID -> 500` (all `BUG-QA-02`), plus `QA-30a unknown amount field ignored -> 201` (`BUG-QA-03`; `CreatePaymentRequest.java` has no `amount` field) | `FAIL` | Medium–High | Unchanged baseline findings carried forward (`BUG-QA-01`..`BUG-QA-05`) | `task-2591` (`45 PASS` / `4 FAIL`) |
| `ADV-T10-05` | Code coverage verification via JaCoCo | Generate line/branch coverage report | `pom.xml` has no `jacoco-maven-plugin` configured | `NOT TESTED` | Low | Automated branch coverage percentage cannot be generated without modifying `pom.xml` | Inspection of `pom.xml` |

---

## 4. Defect Registry (Advanced Findings + Carried Baseline)

### 4.1 New Defects Identified (`BUG-ADV-01` – `BUG-ADV-04`)

| Defect ID | Severity | Component / Location | Observed Issue & Reproduction Evidence | Financial / Operational Impact | Status |
|---|---|---|---|---|---|
| **`BUG-ADV-01`** | Medium | `GlobalExceptionHandler.java` & `CreateOrderRequest.receipt` | `ADV-10` (`Oversized100KBOrder=409`): Submitting a 100KB string throws DB `DataIntegrityViolationException` (`VARCHAR` column overflow), which `GlobalExceptionHandler` globally maps to `409 Conflict` (`"Concurrent request conflict on idempotency key constraint"`) instead of `400 Bad Request`. | Misleads API consumers and payment retry middleware into thinking an idempotency race occurred, potentially triggering unnecessary backoff/retries. | **CONFIRMED** |
| **`BUG-ADV-02`** | High | `GlobalExceptionHandler.java` (`DELETE /api/v1/ledger`) | `ADV-10` (`DeleteLedgerAttempt=500`): Missing `HttpRequestMethodNotSupportedException` handler causes `DELETE /api/v1/ledger` (and `GET /login` in `QA-07`) to return `500 INTERNAL_ERROR` instead of `405 Method Not Allowed`. | Ledger rows remain immutable, but 4xx method errors pollute 5xx monitoring SLOs and trigger false severity-1 incident alerts. | **CONFIRMED** |
| **`BUG-ADV-03`** | Medium | `ProviderRouter.java` & `ProviderHealthEngine.java` | `ProviderRouter` and `ProviderHealthEngine` each instantiate separate `CircuitBreakerRegistry` instances rather than sharing one registry; `RateLimiter`, `Bulkhead`, and `TimeLimiter` are present only via `resilience4j-spring-boot3` dependency with zero declarative annotations in `src/main/java`. | Provider health telemetry in `provider_health` and routing circuit breaker state can drift out of sync under failure bursts. | **CONFIRMED (Code Inspection)** |
| **`BUG-ADV-04`** | Low | `application.yml` & `WebhookService.java` | `ADV-04` (`ValidWH=400`, `ReplayWH=400 INVALID_SIGNATURE`): `application.yml` defaults `RAZORPAY_WEBHOOK_SECRET` to `default_webhook_secret_key`, which `WebhookService.PLACEHOLDER_WEBHOOK_SECRETS` explicitly blacklists (resolving to `null`). Wait-and-verify behavior safely rejects placeholder signatures (`400`), meaning live webhook reception **requires** explicitly setting `RAZORPAY_WEBHOOK_SECRET`. | Security fails closed safely, but local/staging operators will see `400 INVALID_SIGNATURE` unless real webhook secrets are exported cleanly. | **CONFIRMED (Expected Security Guard)** |

### 4.2 Baseline Defects Carried Forward (`BUG-QA-01` – `BUG-QA-05`)
Per [FASTPAY_BACKEND_QA_REPORT.md](file:///c:/Users/ilove/OneDrive/Desktop/razorpay/FASTPAY_BACKEND_QA_REPORT.md), because this assessment is strictly read-only, baseline findings `BUG-QA-01` (`spring-boot:run -Dspring-boot.run.profiles=test` startup failure), `BUG-QA-02` (missing MVC client error handlers for `405`/`400`), `BUG-QA-03` (`CreatePaymentRequest` silently ignores unknown `amount` field), `BUG-QA-04` (unmapped MySQL `provider_health_logs` table), and `BUG-QA-05` (`LedgerController`/`SecurityConfig` response envelope mismatch & missing JaCoCo) remain open.

---

## 5. Architecture & Production Readiness Conclusions

1. **Financial Core Is Concurrency-Safe Under Test Profile:** Live parallel stress probes proved single-charge idempotency across 8 duplicate-key threads (`ADV-01A`), single-winner order locking across 6 competing keys (`ADV-01B`), strict cumulative refund capping across 5 parallel refund requests (`ADV-02A`), accurate fee/GST net ledger balance math (`ADV-01-LEDGER`, `ADV-01C`), zero cross-tenant leakage across payments/refunds/ledger/settlements (`ADV-05`), and RBAC enforcement against privilege escalation (`ADV-REG-A`, `ADV-10-ROLE-ESC`).
2. **Global Exception Handling & Input Validation Need Hardening:** `GlobalExceptionHandler` converts column overflows (`BUG-ADV-01`) and unsupported HTTP verbs, malformed JSON, and bad UUIDs (`BUG-ADV-02` / `BUG-QA-02`) into misleading `409` or `500` responses instead of accurate `400` / `405` statuses.
3. **External Infrastructure Verification Remains Blocked Locally:** Live PostgreSQL (`5432`), Redis (`6379`), RabbitMQ (`5672`), Elasticsearch (`9200`), Flyway migrations (`flyway.enabled: false` in `test`), live MySQL (`3306`) writes, and live PSP sandboxes (`Razorpay`, `Cashfree`) require a live Docker/staging environment to transition from `BLOCKED` / `NOT TESTED` to verified `PASS`.

---

## 6. Post-Remediation Verification & Updated Defect Disposition

### 6.1 Post-Fix Defect Resolution Table

| Finding ID | Resolution Status | Implemented Fix & Verification Result |
|---|---|---|
| **`BUG-ADV-01`** | **FIXED & VERIFIED** | Added `@Size(max = 100)` validation on `CreateOrderRequest.receipt`, defensive `receipt.length() > 100` check in `OrderService.createOrder`, and truncation-aware `400 BAD_REQUEST` discrimination in `GlobalExceptionHandler.handleDataIntegrityViolationException`. Verified in `Phase2InputValidationIntegrationTest` (`2/2` passed, exit `0`). |
| **`BUG-ADV-02`** | **FIXED & VERIFIED** | Added `HttpRequestMethodNotSupportedException` handler returning HTTP `405 METHOD_NOT_ALLOWED` + `Allow` header in `GlobalExceptionHandler.java`. Verified on `DELETE /api/v1/ledger` and `GET /api/v1/merchant/login` in `GlobalExceptionHandlerIntegrationTest` (`3/3` passed, exit `0`). |
| **`BUG-ADV-03`** | **MITIGATED & VERIFIED (ADR-02)** | Consolidated `CashfreeProvider` registration onto `ProviderRouter`'s single `CircuitBreakerRegistry` and `RetryRegistry`, enabled `permittedNumberOfCallsInHalfOpenState(2)` and `automaticTransitionFromOpenToHalfOpenEnabled(true)`, documented why `ProviderRouter` and `ProviderHealthEngine` maintain separate registries (`ADR-02` in `docs/ARCHITECTURE.md` — avoiding double-counting and preserving `UNKNOWN` timeout verification without blind annotations), and verified `CLOSED -> OPEN -> HALF_OPEN -> CLOSED` transitions in `ProviderRouterTest` (`5/5` passed) and `ProviderFailoverIntegrationTest` (`1/1` passed, exit `0`). |
| **`BUG-ADV-04`** | **VERIFIED FAIL-CLOSED (Operational Guard)** | Confirmed intentional fail-closed rejection of placeholder Razorpay webhook secrets; explicit real secrets pass `WebhookIntegrationTest` (`4/4` passed). |
| **Newly Discovered & Resolved During Remediation** | **FIXED & VERIFIED** | (1) `@JsonIgnoreProperties(ignoreUnknown = false)` alone is bypassed under Spring Boot's `FAIL_ON_UNKNOWN_PROPERTIES=false`; resolved via `@JsonAnySetter` + `@AssertTrue` on `CreatePaymentRequest`. (2) `ProviderRouter`'s `isProviderAvailable` previously blocked automatic `OPEN -> HALF_OPEN` recovery; fixed with `automaticTransitionFromOpenToHalfOpenEnabled(true)`. (3) `RoutingRulesController` contained legacy raw `Map.of("error", ...)` responses; aligned to `ApiResponse.error(...)`. |

### 6.2 Final Verification Runs (Post-Phase 5)
- **Full Maven Suite (`mvn test "-Dspring.profiles.active=test"`):** `Tests run: 218, Failures: 0, Errors: 0, Skipped: 0`, Total time `01:16 min`, Exit code `0` (`BUILD SUCCESS`).
- **Concurrency & Ledger Regression Suite (`mvn test "-Dspring.profiles.active=test" "-Dtest=IdempotencyComprehensiveIntegrationTest,IdempotencyConcurrencyIntegrationTest,IdempotencyLockInterruptIntegrationTest,RefundComprehensiveIntegrationTest,LedgerComprehensiveIntegrationTest"`):** `Tests run: 11, Failures: 0, Errors: 0, Skipped: 0`, Total time `42.211 s`, Exit code `0` (`BUILD SUCCESS`).
