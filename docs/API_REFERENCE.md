# FastPay API Reference

> Base URL (local): `http://localhost:8080`
> Response wrapper: Standard endpoints return `ApiResponse<T>` (`{ "success": true|false, "data": ..., "error": { "code", "message", "description" } }`).

---

## 1. Merchant Authentication & API Keys (`/api/v1/merchant`)

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/merchant/register` | Public | Register merchant user (password >= 8 chars), issue JWT & create Merchant |
| `POST` | `/api/v1/merchant/login` | Public | Authenticate email/password with Redis rate-limiter (`429` after 5 failures) & JWT |
| `POST` | `/api/v1/merchant/forgot-password` | Public | Demo-mode stub disclaimer (constant response, no user enumeration) |
| `GET` | `/api/v1/merchant/api-keys` | Merchant JWT / API Key | List API key metadata (`keyId`, `isTestMode`, `createdAt`, `revokedAt`) |
| `POST` | `/api/v1/merchant/api-keys` | Merchant JWT / API Key | Generate new API key (`secret` returned once, stored BCrypt-hashed) |
| `POST` | `/api/v1/merchant/api-keys/{keyId}/revoke` | Merchant JWT | Tenant-scoped key revocation (`revokedAt = now()`) |
| `DELETE` | `/api/v1/merchant/api-keys/{keyId}` | Merchant JWT | Tenant-scoped key revocation alias |

## 2. Core Orders, Payments & Refunds

| Method | Path | Auth | Idempotency | Description |
|---|---|---|---|---|
| `POST` | `/api/v1/orders` | Merchant | `Idempotency-Key` | Create order (minor units paise, `"INR"`, expiry TTL) + `checkoutToken` |
| `GET` | `/api/v1/orders` | Merchant | — | List merchant orders |
| `GET` | `/api/v1/orders/{id}` | Merchant | — | Get order by ID |
| `POST` | `/api/v1/payments` | Merchant | `Idempotency-Key` | Initiate payment orchestration |
| `GET` | `/api/v1/payments` | Merchant | — | List merchant payments |
| `GET` | `/api/v1/payments/{id}` | Merchant | — | Fetch payment status |
| `POST` | `/api/v1/payments/{paymentId}/refunds` | Merchant | `Idempotency-Key` | Execute full or partial refund |
| `GET` | `/api/v1/payments/{paymentId}/refunds` | Merchant | — | List refunds for a payment |
| `POST` | `/api/payments` | Merchant | `Idempotency-Key` | Orchestrated external payment endpoint (with concurrent `PROCESSING` wait) |
| `GET` | `/api/payments` / `GET /api/payments/{id}` | Merchant | — | List/get merchant payments |

## 3. Customer Checkout & Payment Links

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/links/public/{shortCode}` | Public | Fetch public payment link details (checks expiry & redemption limit) |
| `POST` | `/api/v1/checkout-session/demo-order` | Public | Create demo order + scoped `checkoutToken` |
| `POST` | `/api/v1/checkout-session/links/{shortCode}/order` | Public | Atomically redeem `PaymentLink` (`max_uses`, `used_count`) & issue scoped order + `checkoutToken` |
| `GET` | `/api/v1/checkout-session/orders/{orderId}` | `X-Checkout-Token` | Read checkout order summary |
| `POST` | `/api/v1/checkout-session/payments` | `X-Checkout-Token` + `Idempotency-Key` | Submit customer payment attempt |
| `GET` | `/api/v1/checkout-session/payments/{paymentId}` | `X-Checkout-Token` | Poll checkout payment status |
| `GET` | `/api/v1/payments/{paymentId}/stream` | `?checkoutToken=` | SSE stream (`text/event-stream`, 300s timeout, 25s heartbeat) |
| `GET` | `/api/v1/payment-methods/netbanking` | Public (`?merchantId=`) | DB-backed netbanking catalog filtered by merchant |

## 4. Merchant Dashboard, Ledger, Settlements & Disputes (`/api/v1/merchant` & `/api/v1/ledger`)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/merchant/dashboard-summary` | Merchant | Volume, success rate, refund totals, method counts, recent payments |
| `GET` | `/api/v1/ledger` | Merchant | Query immutable double-entry ledger entries & net balance |
| `GET` | `/api/v1/merchant/settlements` | Merchant | List persisted settlement batches with UTR |
| `GET` | `/api/v1/merchant/settlements/summary` | Merchant | Live `unsettledBalancePaise` & `settledTotalPaise` |
| `POST` | `/api/v1/merchant/settlements` | Merchant | Trigger atomic settlement payout & post `DEBIT` ledger entry |
| `GET` / `POST` | `/api/v1/merchant/disputes` | Merchant | List disputes or open dispute (`DISPUTED` + ledger hold `DEBIT`) |
| `POST` | `/api/v1/merchant/disputes/{id}/respond` | Merchant | Submit evidence -> `UNDER_REVIEW` |
| `POST` | `/api/v1/merchant/disputes/{id}/resolve` | Merchant | Resolve `WON` (releases hold credit & restores `SUCCESS`) or `LOST` |
| `GET` / `POST` | `/api/v1/merchant/webhooks` | Merchant | Register webhook (SSRF-validated) & view 24h `successRate` / `lastDelivery` |
| `GET` | `/api/v1/merchant/webhooks/deliveries` | Merchant | View outbound webhook delivery attempt history |
| `GET` / `PUT` | `/api/v1/merchant/payment-methods/netbanking/...` | Merchant | Persist merchant netbanking bank toggles |
| `GET` / `POST` | `/api/v1/merchant/team`, `/invoices`, `/links`, `/logs`, `/refunds`, `/payment-methods` | Merchant | Persisted merchant operations |

## 5. Webhooks, Routing & Admin

| Method | Path | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/webhooks/{provider}` | Provider HMAC Signature | Ingest Razorpay / Cashfree / Mock webhook events |
| `GET` / `POST` / `DELETE` | `/api/v1/routing/...` | Merchant | Manage routing rules, check provider health & routing decisions |
| `GET` / `POST` | `/api/v1/reconciliation/run` | `ROLE_ADMIN` | Manual payment reconciliation run |
| `POST` | `/api/v1/reconciliation/settlements/run` | `ROLE_ADMIN` | Batch settlement run across all merchants |
| `GET` / `POST` | `/api/v1/admin/simulations/...` | `ROLE_ADMIN` | Simulation chaos toggles (non-prod) |
| `GET` | `/actuator/health`, `/actuator/info`, `/actuator/prometheus` | Public | Health (`db`, `outbox`) & Prometheus scrape endpoint |
| `GET` | `/actuator/metrics/**` | Authenticated | Micrometer metrics JSON inspection |
