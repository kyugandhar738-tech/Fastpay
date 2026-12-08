# Payment Lifecycle

## End-to-End Flow

```mermaid
sequenceDiagram
    participant M as Merchant / Checkout Client
    participant OC as OrderController / CheckoutSessionController
    participant PC as PaymentController / ExternalPaymentController
    participant IDEM as IdempotencyService + Lock
    participant PS as PaymentService / PaymentOrchestrator
    participant PSP as ProviderRouter -> PaymentProvider
    participant PG as PostgreSQL (Payments + Ledger + Outbox)
    participant RELAY as OutboxRelayScheduler
    participant SSE as PaymentPushNotificationService

    M->>OC: POST /api/v1/orders (amount paise, currency=INR)
    OC->>PG: Save Order (CREATED, expiresAt = now + ttl)
    OC-->>M: 201 Created + order.id + checkoutToken

    M->>PC: POST /api/v1/payments (Idempotency-Key, orderId, method)
    PC->>IDEM: Acquire lock + check idempotency_records
    PC->>PS: Validate order ownership, currency match, expiry, amount
    PS->>PG: TX 1: Persist Payment (PROCESSING) + increment Attempt
    PS->>PSP: External PSP HTTP call (OUTSIDE DB TX & DB lock)
    PSP-->>PS: ProviderResponse (SUCCESS / PENDING / FAILED + errorCategory)
    PS->>PG: TX 2: State transition -> record Ledger + OutboxEvent + History
    IDEM-->>PC: Store serialized response hash & release lock
    PC-->>M: 201 PaymentResponse (+ intentUri / qrCodeBase64 for UPI)

    RELAY->>PG: Claim PENDING OutboxEvent (DISPATCHING + 60s lease)
    RELAY->>SSE: Publish event (Redis Pub/Sub + local emitters)
    SSE-->>M: SSE payment_update (id, status, errorCode)
```

## Detailed Lifecycle Guarantees

1. **Order Validation (`OrderService`)**:
   - Enforces positive integer minor units (paise), `"INR"` currency whitelist, persistent `expires_at` (defaults to configurable TTL), and strict merchant ownership checks.
   - Rejects expired orders (`BAD_REQUEST`) before payment initiation.
2. **Scoped Checkout Sessions (`CheckoutSessionController`, `CheckoutTokenService`)**:
   - Customer-facing endpoints verify an HMAC-SHA256 signed `X-Checkout-Token` scoped to `orderId` (or issued via public payment link redemption `/api/v1/links/public/{shortCode}/redeem`).
   - `PaymentLink` redemption locks the link row (`findByShortCodeForUpdate`), increments `used_count` atomically up to `max_uses`, transitions to `COMPLETED` once exhausted, and rejects expired or exhausted links.
3. **Orchestration & Provider Routing (`PaymentOrchestrator`, `ProviderRouter`)**:
   - External PSP execution (`RazorpayProvider`, `CashfreeProvider`, `UpiPaymentProvider`, and test-gated `MockPaymentProvider`/`MockPaymentProviderB`) executes strictly outside `@Transactional`.
   - `ProviderErrorNormalizer` categorizes errors via `ProviderErrorCategory` (`RETRYABLE_TRANSIENT`, `TERMINAL_DECLINE`, `VALIDATION_ERROR`, `AUTH_OR_CONFIG_ERROR`, `UNKNOWN`).
   - Safe failover to secondary providers occurs only on eligible pre-capture/routing failures (`failoverEligible` checks).
4. **Reconciliation Safety Net (`PaymentReconciliationScheduler`)**:
   - Claims eligible `PROCESSING` / `PENDING` / `UNKNOWN` payments via short lease (`findEligibleStuckPaymentsForUpdate` updating `next_retry_at` and `reconciliation_attempts`), queries `provider.getStatus(...)` outside DB transactions (with `razorpayOrderId` fallback when `providerPaymentId` is null), and applies exponential backoff or terminal stale failure (`RECONCILIATION_STALE_NO_PROVIDER_REF`).
