# Webhooks and Transactional Outbox

## Overview

FastPay handles both **inbound PSP webhooks** (from Razorpay, Cashfree, and Mock providers) and **outbound merchant webhooks** backed by durable PostgreSQL persistence and non-blocking dispatch.

## Inbound Webhooks (`WebhookController`, `WebhookService`)

1. **Signature Verification (`WebhookSignatureVerifier`)**:
   - **Razorpay / FastPay**: Hex-encoded HMAC-SHA256 checked with constant-time comparison (`MessageDigest.isEqual`).
   - **Cashfree**: Timestamped HMAC-SHA256 (`timestamp + rawPayload`) encoded as **Base64** (`x-webhook-signature` + `x-webhook-timestamp`).
2. **Deduplication & Async Processing**:
   - Events persist into `webhook_inbound_events` / `webhook_events`; duplicate event IDs return `WebhookIngestionResult.DUPLICATE_ALREADY_PROCESSED`.
   - Payment events (`payment.captured`, `payment.failed`) transition `Payment` state atomically; Razorpay refund events (`refund.processed`, `refund.failed`) resolve `REFUND_PENDING` records via `RefundService.processRefundStatusUpdate`.

## Transactional Outbox (`OutboxRelayScheduler`)

To prevent split-brain inconsistency between database commits and message publication, domain events are persisted into `outbox_events` in the **same PostgreSQL transaction** as the business state mutation.

```mermaid
flowchart LR
    TX1["Step 1: Short TX Claim (lockEligiblePendingEventsForUpdate -> status=DISPATCHING, next_retry_at=+60s)"] --> PUB["Step 2: Outside TX Publish (RabbitMQ + ApplicationEventPublisher)"]
    PUB -->|"Success"| TX2_OK["Step 3a: Short TX Ack (status=PUBLISHED, published_at=now)"]
    PUB -->|"Failure"| TX2_ERR["Step 3b: Short TX Backoff (PENDING + exponential next_retry_at) or FAILED after 10 attempts"]
```

- **Claim Lease Safety (`V13__outbox_claim_retry.sql`)**: `lockEligiblePendingEventsForUpdate` uses PostgreSQL `FOR UPDATE SKIP LOCKED` and claims rows under a 60-second `DISPATCHING` lease, preventing duplicate relay across workers while recovering safely if a worker crashes mid-publish.

## Outbound Merchant Webhooks (`OutboundWebhookService`)

1. **SSRF & Redirect Protection (`WebhookUrlValidator`)**:
   - Rejects non-HTTP(S) URLs, loopback/localhost, RFC1918 private networks, link-local / cloud metadata IPs (`169.254.169.254`), and resolves DNS before connecting.
   - `OutboundWebhookService` uses a custom `SimpleClientHttpRequestFactory` with `setInstanceFollowRedirects(false)` so `30x` redirects cannot smuggle requests onto internal targets.
2. **Signed Dispatch & Delivery History (`V14__outbound_webhook_deliveries.sql`)**:
   - Signs every delivery with header `X-FastPay-Signature: t=<epochSeconds>,v1=<hmacSha256Hex>`.
   - Persists every attempt in `webhook_deliveries` (`PENDING`, `DISPATCHING`, `DELIVERED`, `FAILED`), computes real 24h `successRate` & `lastDelivery` in `GET /api/v1/merchant/webhooks`, and exposes delivery logs at `GET /api/v1/merchant/webhooks/deliveries`.
