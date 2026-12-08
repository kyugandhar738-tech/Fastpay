# FastPay Architecture & System Design — Interview Preparation

## 1. Key Engineering Tradeoffs & Production Patterns Solved

### Why separate Claim / External HTTP / Acknowledge in Reconciliation & Outbox?
- **Problem**: Holding a PostgreSQL `FOR UPDATE` row lock or `@Transactional` connection open while calling Razorpay/Cashfree HTTP APIs or RabbitMQ exhausts the HikariCP connection pool under slow third-party latency.
- **Solution**:
  - **Outbox (`OutboxRelayScheduler`)**: `Step 1` claims eligible rows in a short DB tx (`status = DISPATCHING`, `next_retry_at = now + 60s`); `Step 2` publishes to RabbitMQ/local bus *outside* any transaction; `Step 3` marks `PUBLISHED` or schedules exponential backoff (`FAILED` after 10 attempts).
  - **Reconciliation (`PaymentReconciliationScheduler`)**: Short claim tx updates `next_retry_at` and increments `reconciliation_attempts`; external `provider.getStatus(...)` runs outside `@Transactional` (with `razorpayOrderId` fallback); short write tx transitions payment state and appends ledger/outbox entries.

### How does Idempotency stay safe if Redis crashes or a JVM dies mid-flight?
- `RedisIdempotencyLockService` acquires a `SET NX EX` lock with a unique UUID owner token and releases it using an atomic **Lua compare-and-delete script** (`releaseLockWithToken`).
- Crash recovery (`IdempotencyService.clearUnfinishedProcessingRecord`) is **lock-independent**: if an `idempotency_records` row is stuck in `PROCESSING`, the next retry checks PostgreSQL (`payments` / `refunds`). If committed in DB, it adopts that committed outcome; otherwise it clears the stale `PROCESSING` marker and re-executes safely.

### How is Double-Settlement Prevented Without Mutating Ledger Entries?
- `LedgerEntry` rows enforce `@PreUpdate` / `@PreRemove` immutability (append-only double-entry book).
- `SettlementService` locks the merchant row (`findByIdForUpdate`), aggregates unsettled `CREDIT`, `FEE`, `TAX`, `REFUND_DEBIT`, `REFUND_CREDIT`, and `DEBIT` entries via `NOT EXISTS (SELECT 1 FROM settlement_items si WHERE si.ledger_entry_id = l.id)`, inserts `settlement_items` (enforced by a database `UNIQUE(ledger_entry_id)` constraint), and posts a `DEBIT` payout entry that is also linked into `settlement_items`.

### How do Scoped Checkout Tokens & Payment Links Work Safely?
- Public payment links (`POST /api/v1/checkout-session/links/{shortCode}/order`) acquire `findByShortCodeForUpdate`, check expiry & `used_count < max_uses`, increment `used_count`, and transition exhausted links to `COMPLETED`.
- Customer checkout APIs validate an HMAC-SHA256 `X-Checkout-Token` (`CheckoutTokenService`) scoped to the specific `orderId`/`paymentId`, preventing anonymous enumeration or cross-order tampering.

### How does Horizontal Scaling Work for Real-Time Checkout (SSE)?
- `SseRedisPubSubConfig` subscribes every application node to `fastpay:sse:payment-updates`. When a webhook hits Node B while the customer browser's `EventSource` is connected to Node A, Node B publishes the state change over Redis Pub/Sub and Node A flushes it down the open SSE emitter (`300s` timeout + `25s` keepalive pings).
