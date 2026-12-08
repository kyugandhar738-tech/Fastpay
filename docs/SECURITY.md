# Security Architecture

## Authentication Mechanisms

1. **Merchant Dashboard JWT (`JwtService`, `ApiKeyAuthenticationFilter`)**:
   - Issues HMAC-SHA256 JWT tokens on `/api/v1/merchant/login` and `/api/v1/merchant/register` containing `merchantId`, `email`, `role`, `iat`, and `exp` (24-hour expiry).
   - Signatures are verified via constant-time `MessageDigest.isEqual`.
   - `@PostConstruct validateSecret()` enforces `jwt.secret` >= 32 characters and blocks the default dev secret outside the `test` profile.
2. **Server-to-Server Merchant API Keys (`MerchantApiKey`, `ApiKeyAuthenticationFilter`)**:
   - Supports HTTP `Basic base64(keyId:secret)` and `Bearer keyId:secret` (or `X-Api-Secret` header).
   - Secrets are BCrypt-hashed (`passwordEncoder.encode`) when generated (`POST /api/v1/merchant/api-keys`), returned once on creation, never exposed in `GET /api-keys`, and immediately rejected once revoked via `POST /api/v1/merchant/api-keys/{keyId}/revoke` or `DELETE /api/v1/merchant/api-keys/{keyId}`.
3. **Scoped Customer Checkout Tokens (`CheckoutTokenService`)**:
   - Checkout sessions (`GET /api/v1/checkout-session/orders/{orderId}`, `POST /api/v1/checkout-session/payments`, `GET /api/v1/payments/{id}/stream`) require an HMAC-SHA256 `X-Checkout-Token` (or `?checkoutToken=` for `EventSource`) bound to the specific `orderId` or `paymentId` + expiration timestamp.

## Authorization, Rate Limiting & Hardening

| Control | Implementation |
|---|---|
| **RBAC Role Guards (`SecurityConfig`)** | `/api/v1/admin/**` and `/api/v1/reconciliation/**` require `ROLE_ADMIN`; all merchant and payment APIs require authenticated `MerchantAuthenticationToken`. |
| **Tenant Isolation** | Controllers derive `merchantId` from `SecurityContextHolder` / verified JWT and enforce resource ownership (`403` / `401` on cross-tenant access). |
| **Brute-Force Lockout (`LoginRateLimiterService`)** | Redis-backed attempt counter & 15-minute lockout after 5 failures (`fastpay:auth:fail:*`, `fastpay:auth:lockout:*`) with bounded local fallback when Redis is offline. |
| **Timing Attack & Status Probe Defense** | Unknown emails execute a dummy BCrypt check (`DUMMY_HASH`); disabled users (`isActive = false`) fail with `401` on wrong password and `403 ACCOUNT_DISABLED` only when credentials match. |
| **SSRF Protection (`WebhookUrlValidator`)** | Blocks private/loopback/metadata hosts, non-HTTP(S) schemes, and HTTP redirects for outbound webhooks. |
| **Strict CORS (`SecurityConfig`)** | Configured from explicit `cors.allowed-origins` (`http://localhost:3000,http://localhost:3001`), never `*` in production controllers. |
| **Secret Log Sanitization (`LogMaskingUtil`)** | Helpers redact bearer tokens, API secrets, and card PANs (`411111******1111`) before logging. |
