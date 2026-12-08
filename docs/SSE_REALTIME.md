# Real-Time Checkout Updates (SSE)

## Architecture (`PaymentPushNotificationService` + `SseRedisPubSubConfig`)

Customer checkout pages (`/checkout/[orderId]/upi`, `/checkout/[orderId]/processing`, etc.) open a persistent Server-Sent Events (`EventSource`) stream against `GET /api/v1/payments/{paymentId}/stream`.

```mermaid
sequenceDiagram
    participant CF as Customer Frontend (sse.ts)
    participant STR as PaymentStreamController
    participant PUSH as PaymentPushNotificationService
    participant PUB as Redis Pub/Sub (fastpay:sse:payment-updates)

    CF->>STR: GET /api/v1/payments/{id}/stream?checkoutToken=...
    STR->>STR: Validate CheckoutToken (orderId / paymentId match)
    STR->>PUSH: registerEmitter(paymentId, currentSnapshot)
    PUSH-->>CF: Initial event payment_update ({ id, status, ... })
    Note over PUSH,CF: Keepalive heartbeat comment every 25s (timeout = 300,000ms)
    Note over PUB: Payment terminal state event arrives on Instance B
    PUB-->>PUSH: Fan out serialized update to Instance A emitters
    PUSH-->>CF: Final payment_update ({ id, status: SUCCESS/FAILED }) & complete emitter
```

## Key Implementation Details

1. **Aligned 300-Second Window**:
   - Backend (`payment.sse.timeout-ms: 300000` in `application.yml`) matches `customer-frontend/lib/sse.ts` (`300000ms` = 5 minutes).
2. **Heartbeat & Memory Hygiene**:
   - Scheduled heartbeat pings (`payment.sse.heartbeat-ms: 25000`) prevent reverse-proxy idle socket drops.
   - Emitters complete and clean up deterministically upon terminal states (`SUCCESS`, `FAILED`, `REFUNDED`, `EXPIRED`, `CANCELLED`).
3. **Consistent Event Schema**:
   - Both initial state sync and live updates send `id` (plus `status`, `errorCode`, `errorDescription`, `amount`) matching `PaymentSseEvent` in `customer-frontend/lib/sse.ts`.
4. **Multi-Instance Horizontal Scaling (`SseRedisPubSubConfig`, `@Profile("!test")`)**:
   - When an async webhook or worker updates a payment on instance B while the browser's `EventSource` is held by instance A, Redis Pub/Sub relays the update across instances.
5. **Fallback Recovery**:
   - If the SSE stream disconnects or reaches 300s without a terminal update, `customer-frontend` routes to `/checkout/[orderId]/uncertain`, which polls `GET /api/v1/checkout-session/payments/{paymentId}` with `X-Checkout-Token` and never advises blind double-payment.
