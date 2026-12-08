# Payment State Machine

FastPay enforces explicit lifecycle transitions via **`PaymentStateMachine`** (`com.thirdprd.payment.statemachine.PaymentStateMachine`), rejecting illegal jumps with `InvalidStateTransitionException` (`HTTP 400 / INVALID_STATE_TRANSITION`).

## State Transition Diagram

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> INITIATED
    CREATED --> ROUTING
    CREATED --> PENDING
    CREATED --> PROCESSING
    CREATED --> SUCCESS
    CREATED --> FAILED
    CREATED --> CANCELLED
    CREATED --> EXPIRED

    INITIATED --> ROUTING
    INITIATED --> PROCESSING
    INITIATED --> FAILED
    INITIATED --> CANCELLED

    ROUTING --> PROCESSING
    ROUTING --> FAILED
    ROUTING --> UNKNOWN

    PENDING --> PROCESSING
    PENDING --> SUCCESS
    PENDING --> FAILED
    PENDING --> EXPIRED
    PENDING --> UNKNOWN

    PROCESSING --> PENDING
    PROCESSING --> SUCCESS
    PROCESSING --> FAILED
    PROCESSING --> UNKNOWN
    PROCESSING --> TIMEOUT

    TIMEOUT --> UNKNOWN
    TIMEOUT --> FAILED
    TIMEOUT --> SUCCESS

    UNKNOWN --> PROCESSING
    UNKNOWN --> SUCCESS
    UNKNOWN --> FAILED

    SUCCESS --> SETTLEMENT_PENDING
    SUCCESS --> REFUND_PENDING
    SUCCESS --> DISPUTED

    SETTLEMENT_PENDING --> SETTLED
    SETTLED --> DISPUTED

    REFUND_PENDING --> PARTIALLY_REFUNDED
    REFUND_PENDING --> REFUNDED
    REFUND_PENDING --> REFUND_FAILED
    REFUND_PENDING --> DISPUTED

    PARTIALLY_REFUNDED --> REFUND_PENDING
    PARTIALLY_REFUNDED --> REFUNDED
    PARTIALLY_REFUNDED --> DISPUTED

    REFUND_FAILED --> REFUND_PENDING

    DISPUTED --> SUCCESS: Dispute WON
```

## Key Guardrails

- **Idempotent Self-Transitions**: `PaymentStateMachine.isValidTransition(s, s)` returns `true` cleanly for duplicate webhook or retry deliveries reporting the already-reached terminal state.
- **No Silent Success Without Verification**: Payments only enter `SUCCESS` upon verified synchronous PSP response (`ProviderResponse`), verified inbound webhook (`WebhookService`), or verified status inquiry (`PaymentReconciliationScheduler` / `ExternalPaymentController`).
- **Dispute & Refund Protections**:
  - `FAILED`, `EXPIRED`, and `CANCELLED` are terminal and cannot transition to `SUCCESS`, `REFUND_PENDING`, or `DISPUTED`.
  - Refunds are guarded by pre-PSP provider reference validation (`providerPaymentId` / `razorpayOrderId`) and cumulative refunded amount checks (`amount <= payment.amount - totalRefunded`), supporting `PARTIALLY_REFUNDED` -> `REFUNDED` and async webhook resolution (`refund.processed`, `refund.failed`).
  - Disputes transition `SUCCESS` / `SETTLED` / `PARTIALLY_REFUNDED` -> `DISPUTED`; resolving `"WON"` restores `DISPUTED -> SUCCESS` and credits back the held funds atomically.
