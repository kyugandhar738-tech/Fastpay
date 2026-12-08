# FastPay Remediation Baseline Report

**Captured:** 2026-12-07 (Commit `315707e5`)

## 1. Repository & Build Inventory
- **Backend:** Java 21 target (Maven `pom.xml`, Spring Boot `3.3.4`), `155` main Java source files, `33` test files (`143` JUnit tests).
- **Customer Frontend:** `customer-frontend/` (Next.js `14.2.15`, React `18.3.1`, TypeScript `5.6.3`, Jest `29.7.0`).
- **Merchant Frontend:** `merchant-frontend/` (Next.js `14.2.15`, React `18.3.1`, TypeScript `5.6.3`, Jest `29.7.0`).
- **Migrations:**
  - Active Flyway Postgres path: `classpath:db/migration/postgres` (`V1`..`V10`).
  - Active Flyway MySQL path: `classpath:db/migration/mysql` (`V1`).
  - Legacy duplicate directory (unreferenced at runtime): `src/main/resources/db/migration/` (`V1`..`V12`).
- **Profiles & Config:** `src/main/resources/application.yml` (`ddl-auto: validate`, `flyway.enabled: true`) and `src/test/resources/application-test.yml` (H2 PostgreSQL/MySQL modes, `flyway.enabled: false`, `ddl-auto: update`, RabbitMQ auto-startup disabled, Elasticsearch excluded).

## 2. Baseline Execution Results
| Check | Command | Exit Code | Result Summary |
|---|---|---|---|
| Backend Compilation & Tests | `mvn test "-Dspring.profiles.active=test"` | `1` | Compiled cleanly (`155` main, `33` test). **Tests run: 143, Failures: 0, Errors: 109, Skipped: 0.** All `@SpringBootTest` tests failed context startup due to `Ambiguous mapping` (`V1PaymentController` vs `CheckoutSessionController`). |
| Customer Frontend TypeScript | `cd customer-frontend && npx tsc --noEmit` | `0` | Passed (0 type errors). |
| Merchant Frontend TypeScript | `cd merchant-frontend && npx tsc --noEmit` | `0` | Passed (0 type errors). |
| Customer Frontend Jest | `npm --prefix customer-frontend test -- --watchAll=false` | `1` | **Test Suites: 1 failed, 2 passed, 3 total; Tests: 1 failed, 7 passed, 8 total.** Failure in `__tests__/screens.test.tsx:26` due to rejected `fetch` mock in `jest.setup.js`. |
| Merchant Frontend Jest | `npm --prefix merchant-frontend test -- --watchAll=false` | `0` | Passed (`2/2` suites, `2/2` tests). |
| Customer Production Build | `cd customer-frontend && npm run build` | `0` | Built 10 routes. |
| Merchant Production Build | `cd merchant-frontend && npm run build` | `0` | Built 33 routes. |
| Docker Compose Validation | `docker compose --profile full-stack config --quiet` | `1` | Unavailable in host environment (`docker` CLI not installed). |

## 3. Critical Baseline Findings
1. **Startup Blocker (`BUG-001`)**: `com.thirdprd.payment.api.v1.V1PaymentController` and `com.thirdprd.payment.api.CheckoutSessionController` both declare `@RequestMapping("/api/v1/checkout-session")`, causing `IllegalStateException: Ambiguous mapping` on `/orders/{orderId}`, `/payments`, and `/payments/{paymentId}`. `V1PaymentController` also uses `@CrossOrigin(origins = "*")` and in-memory `ConcurrentHashMap` stubs returning fake `CAPTURED`/`REFUNDED` statuses.
2. **Customer Test Failure**: `customer-frontend/__tests__/screens.test.tsx` fails because `jest.setup.js` rejects all `fetch` calls while `MethodSelectionPage` properly shows `Checkout Unavailable` instead of mocking fake data.
3. **Reconciliation Lock/Tx Holding**: `PaymentReconciliationScheduler.reconcileNow()` runs `@Transactional` around external `activeProvider.getStatus(...)` network calls and skips rows missing `providerPaymentId`.
4. **Idempotency Crash-Recovery Edge Case**: `PaymentController` and `RefundController` gate crash recovery (`findByIdempotencyKey`) on `lockToken != null`.
5. **Outbox Relay Lock Holding**: `OutboxRelayScheduler.dispatchSingle` sends to RabbitMQ and local `ApplicationEventPublisher` inside the `@Transactional` `FOR UPDATE SKIP LOCKED` transaction.
6. **Missing Outbound Merchant Webhooks**: `MerchantWebhook` CRUD exists, but no outbound HTTP dispatcher, HMAC signer, retry policy, SSRF guard, or delivery history exists.
7. **SSE Mismatches**: `PaymentPushNotificationService` uses 180s timeout (vs 300s frontend), emits `"paymentId"` instead of `"id"` on initial sync, and holds emitters only in local JVM memory.
8. **Checkout Session & Link Security**: `Order` lacks `expires_at`, `PaymentLink` allows unlimited reuse without updating `amount_collected`/`status`, and `/api/v1/checkout-session/**` & `/stream` lack scoped checkout tokens.
9. **In-Memory Merchant State & Static Mappings**: `MerchantPlatformController` stores netbanking bank toggles (`netbankingBanksDb`), team members (`teamMembersDb`), and login rate limits in JVM memory; `PaymentMethodsController` uses a separate hardcoded bank map.
10. **Ledger vs Settlement Fee Mismatch**: `LedgerService` defaults to `1.8% + 18% GST`, whereas `MerchantPlatformController.getSettlements` hardcodes `2% + ₹2 + 18% GST` with an illustrative `₹5,000.00` fallback.
11. **Missing Real Cashfree Adapter & Settlement Payout Execution**: Only Razorpay has an external SDK adapter (`Cashfree` is absent; `UpiPaymentProvider` is simulated); settlements are read-only derived summaries with no batch payout job.
12. **Duplicate Flyway Directory**: `src/main/resources/db/migration/` duplicates `postgres/` migrations.
