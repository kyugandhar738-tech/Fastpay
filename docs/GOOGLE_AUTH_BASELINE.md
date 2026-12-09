# FastPay — Google Authentication Baseline & Implementation Plan

## 1. Existing Authentication & Database Inspection

### 1.1 Separation Between Merchant and Customer Auth
- **Merchant Authentication (`users` table)**:
  - Entity: `src/main/java/com/thirdprd/payment/user/entity/User.java` (`@Table(name = "users")`, `role = "OWNER"`).
  - Repository: `src/main/java/com/thirdprd/payment/user/repository/UserRepository.java` (`findByEmail`).
  - Controller: `src/main/java/com/thirdprd/payment/merchant/MerchantPlatformController.java`:
    - `POST /api/v1/merchant/login` (BCrypt verification + Redis `LoginRateLimiterService` + constant-time `DUMMY_HASH`)
    - `POST /api/v1/merchant/register` (BCrypt + `OWNER` role + `Merchant` lookup/creation)
    - `POST /api/v1/merchant/forgot-password` (demo stub)
  - Frontend: `merchant-frontend/app/login/page.tsx` posts to `/api/v1/merchant/login`, stores JWT in `sessionStorage` (`fastpay_merchant_key`), and intentionally displays a disabled notice on its Google SSO button. **Merchant auth must remain isolated from customer Google Sign-In.**

- **Customer Domain (`customers` table)**:
  - Migration: `src/main/resources/db/migration/postgres/V1__init.sql` defines `customers (id UUID PRIMARY KEY, merchant_id UUID NOT NULL REFERENCES merchants(id), email VARCHAR(255), phone VARCHAR(20), created_at TIMESTAMPTZ NOT NULL)`.
  - Entity: `src/main/java/com/thirdprd/payment/customer/entity/Customer.java`.
  - Repository: `src/main/java/com/thirdprd/payment/customer/repository/CustomerRepository.java` (`findByIdAndMerchantId`), currently unused by any controller or service.
  - Current `customers` schema lacks `name`, `password_hash`, `google_sub`, `auth_provider`, `email_verified`, `profile_picture_url`, `updated_at`, and requires `merchant_id NOT NULL`, which prevents standalone customer login/registration.

### 1.2 Spring Security, JWT, and Filter Architecture
- **`JwtService.java`** (`src/main/java/com/thirdprd/payment/config/security/JwtService.java`):
  - HMAC-SHA256 JWT implementation (`24h` expiration) issuing `{ merchantId, email, role, iat, exp }`.
  - Enforces non-default `jwt.secret` (>= 32 chars) in non-`test` profiles.
- **`ApiKeyAuthenticationFilter.java`** (`src/main/java/com/thirdprd/payment/config/security/ApiKeyAuthenticationFilter.java`):
  - Handles HTTP Basic API key, Bearer JWT, and Bearer/Header API key authentication.
  - Previously extracted `"merchantId"` from every valid JWT and populated `MerchantAuthenticationToken(UUID, ..., ROLE_<role>)`.
- **`SecurityConfig.java`** (`src/main/java/com/thirdprd/payment/config/security/SecurityConfig.java`):
  - Previously used `.requestMatchers("/api/v1/routing/**", "/api/payments/**", "/api/v1/**").authenticated()`, which would allow a customer JWT with `ROLE_CUSTOMER` to reach merchant endpoints unless merchant endpoints explicitly restrict roles and principals.
  - Because existing merchant controllers cast `(UUID) authentication.getPrincipal()`, customer authentication MUST use a distinct `CustomerPrincipal` / `CustomerAuthenticationToken` and explicit `ROLE_CUSTOMER` vs merchant-role route matchers.

### 1.3 Frontend Auth & Routing Baseline
- **`customer-frontend`** (`http://localhost:3000`):
  - Only contains checkout flow routes (`/`, `/checkout/[orderId]`, `/checkout/[orderId]/upi|card|netbanking|processing|success|failed|uncertain`, `/pay/[shortCode]`).
  - No customer `/login` or `/account` route exists yet.
  - `customer-frontend/lib/auth.ts` only contains unused `fastpay_merchant_key` placeholder helpers.
- **`merchant-frontend`** (`http://localhost:3001`):
  - Merchant login/onboarding/dashboard portal using `fastpay_merchant_key`.

### 1.4 Dependency Baseline
- `pom.xml` currently does not include `spring-security-oauth2-jose` or `google-api-client`.
- Local `.m2` cache check confirmed `spring-security-oauth2-jose` is not yet downloaded locally and will be added using Spring Boot 3.3.4's BOM-managed `org.springframework.security:spring-security-oauth2-jose` dependency (`NimbusJwtDecoder` backed by Google JWKS `https://www.googleapis.com/oauth2/v3/certs`).

---

## 2. Implementation Plan

1. **Phase 1 — Database & Customer Entity Extension**
   - Add `src/main/resources/db/migration/postgres/V18__customer_google_auth.sql`:
     - Allow nullable `merchant_id` on `customers` for standalone customer portal accounts.
     - Add `name`, `password_hash`, `google_sub`, `auth_provider` (`DEFAULT 'LOCAL'`), `email_verified` (`DEFAULT FALSE`), `profile_picture_url`, `updated_at`.
     - Add unique index `idx_customers_google_sub` (`WHERE google_sub IS NOT NULL`) and `idx_customers_email_lower` (`ON customers(LOWER(email)) WHERE email IS NOT NULL`).
   - Update `Customer.java` and `CustomerRepository.java` (`findByGoogleSub`, `findByEmailIgnoreCase`).

2. **Phase 2 — OIDC Verification & Isolated Customer Auth Backend**
   - Add `org.springframework.security:spring-security-oauth2-jose` in `pom.xml`.
   - Implement `GoogleTokenVerifier` + `SpringGoogleTokenVerifier` using `NimbusJwtDecoder.withJwkSetUri(...)` verifying signature, `iss` (`https://accounts.google.com` or `accounts.google.com`), `aud` (`GOOGLE_CLIENT_ID`), `exp`/`nbf`, `sub`, `email`, and `email_verified == true`.
   - Implement `CustomerAuthService` and `CustomerAuthController` (`/api/v1/auth/google`, `/api/v1/auth/register`, `/api/v1/auth/login`, `/api/v1/auth/me`) returning a unified `CustomerAuthResponse` (`token`, `customer`).
   - Enforce safe email collision handling: if an account exists by email with password (`LOCAL`) or a different `google_sub`, reject with HTTP `409 Conflict` (`ACCOUNT_LINKING_REQUIRED`) rather than auto-linking.
   - Update `JwtService`, `CustomerPrincipal`, `CustomerAuthenticationToken`, `ApiKeyAuthenticationFilter`, and `SecurityConfig` to strictly isolate `ROLE_CUSTOMER` from merchant/admin endpoints.

3. **Phase 3 — Customer Frontend Integration & Google Cloud Docs**
   - Update `customer-frontend/lib/auth.ts` and `customer-frontend/lib/api.ts` for isolated customer JWT storage and auth API calls.
   - Implement `customer-frontend/components/auth/GoogleSignInButton.tsx` (Google Identity Services), `customer-frontend/app/login/page.tsx`, `customer-frontend/app/account/page.tsx`, and checkout header sign-in integration in `customer-frontend/app/checkout/[orderId]/page.tsx`.
   - Update `application.yml`, `docker-compose.yml`, and `.env.example` with `GOOGLE_CLIENT_ID` / `NEXT_PUBLIC_GOOGLE_CLIENT_ID` placeholders.

4. **Phase 4 — Verification & Deliverables**
   - Add comprehensive backend unit + MockMvc integration tests (real RS256 JWT tests against `NimbusJwtDecoder` + mocked `GoogleTokenVerifier` scenarios + role-isolation tests) and frontend Jest tests.
   - Document `docs/GOOGLE_AUTH_IMPLEMENTATION.md` and `docs/GOOGLE_AUTH_TEST_REPORT.md` (with Google Cloud Console setup steps and exact test results).
