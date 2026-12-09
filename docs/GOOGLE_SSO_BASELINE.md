# FastPay — Google SSO Baseline Inspection & Implementation Plan (Phase 1 & Phase 2)

> **Scope & Status:** Read-only baseline inspection of the existing FastPay codebase (`src/`, `customer-frontend/`, `merchant-frontend/`, migrations, environment files, and `.gitignore`). No source code was modified during Phase 1.

---

## Phase 1 — Existing Architecture Inspection

### 1. Downloaded Google OAuth Credentials File Status
- Searched the entire workspace (`C:\Users\ilove\OneDrive\Desktop\razorpay`, excluding `node_modules`, `target`, `.next`, `.git`) for JSON and `.env*` files.
- **Finding:** **No downloaded Google OAuth JSON credentials file** (e.g., `client_secret_*.json`, `credentials.json`) and no active `.env` / `.env.local` file currently exists inside the workspace. Only `.env.example` (root) was found.
- **`.gitignore` Audit** (`.gitignore`):
  - Currently ignores `.env`, `.env.local`, `.env.*.local`, and explicitly keeps `!.env.example`.
  - **Gap:** Does **not** yet ignore Google OAuth JSON download patterns (`client_secret*.json`, `*credentials*.json`, `google-oauth*.json`).

### 2. Backend Authentication, Security & JWT Architecture
FastPay maintains **strictly separated Merchant and Customer authentication systems**:

1. **Merchant Authentication (`users` & `merchants` tables)**:
   - **Entity / Repository:** `User` (`src/main/java/com/thirdprd/payment/user/entity/User.java`, `@Table(name = "users")`) and `UserRepository`. Also `MerchantSession` (`merchant_sessions`) for session tracking/revocation.
   - **Controller:** `MerchantPlatformController` (`@RequestMapping("/api/v1/merchant")`) handles `POST /login`, `POST /register`, `POST /forgot-password`, `POST /logout`, `GET/PUT /profile`, `POST /profile/change-password`, `POST /profile/2fa`, and `DELETE /profile`.
   - **Roles & Principal:** Roles `OWNER`, `MERCHANT`, `ADMIN`, `FINANCE`, `DEVELOPER`, `VIEWER`, `MEMBER`. Authenticated via `MerchantAuthenticationToken` whose principal is the merchant's `UUID`.

2. **Customer Authentication (`customers` table)**:
   - **Schema & Entity:** `Customer` (`src/main/java/com/thirdprd/payment/customer/entity/Customer.java`, `@Table(name = "customers")`) and `CustomerRepository` (`findByIdAndMerchantId`, `findByGoogleSub`, `findByEmailIgnoreCase`).
   - **Flyway Migrations:** `V1__init.sql` through `V19__merchant_profile_and_sessions.sql` in `src/main/resources/db/migration/postgres`. Specifically, `V18__customer_google_auth.sql` already added nullable `merchant_id`, `name`, `password_hash`, `google_sub`, `auth_provider` (`DEFAULT 'LOCAL'`), `email_verified`, `profile_picture_url`, `updated_at`, plus unique partial indexes `idx_customers_google_sub` and `idx_customers_email_lower`.
   - **Existing Customer Auth Endpoints (`CustomerAuthController`, `@RequestMapping("/api/v1/auth")`)**:
     - `POST /api/v1/auth/google` — delegates to `CustomerAuthService.authenticateWithGoogle(...)`. Request DTO `CustomerAuthDtos.GoogleAuthRequest` binds `idToken` with `@JsonAlias({"credential", "id_token"})`.
     - `POST /api/v1/auth/register` — password-based customer signup (`BCryptPasswordEncoder`, `authProvider = "LOCAL"`).
     - `POST /api/v1/auth/login` — password-based customer login (`BCryptPasswordEncoder` + `LoginRateLimiterService` + constant-time `DUMMY_HASH`).
     - `GET /api/v1/auth/me` — returns authenticated `CustomerProfileDto` (`ROLE_CUSTOMER`).
   - **Existing Google ID Token Verifier (`SpringGoogleTokenVerifier`)**:
     - Uses Spring Boot 3.3.4 BOM-managed `org.springframework.security:spring-security-oauth2-jose` (`NimbusJwtDecoder.withJwkSetUri(...)`).
     - Configured via `application.yml` keys `google.auth.client-id: ${GOOGLE_CLIENT_ID:}` and `google.auth.jwk-set-uri: ${GOOGLE_JWK_SET_URI:https://www.googleapis.com/oauth2/v3/certs}`.
     - Validates RS256 JWKS signature, `exp`/`nbf`, `iss` (`https://accounts.google.com` or `accounts.google.com`), `aud` (`GOOGLE_CLIENT_ID`), `sub`, `email`, and `email_verified == true`. Throws `503 SERVICE_UNAVAILABLE` if `GOOGLE_CLIENT_ID` is unset.

3. **JWT & Filter Isolation (`JwtService`, `ApiKeyAuthenticationFilter`, `SecurityConfig`)**:
   - `JwtService` issues separate HMAC-SHA256 tokens (`24h` expiry):
     - Merchant tokens (`generateToken`): `merchantId`, `email`, `role`.
     - Customer tokens (`generateCustomerToken`): `tokenType = "CUSTOMER"`, `customerId`, `email`, `name`, `authProvider`, `role = "CUSTOMER"` (no `merchantId`).
   - `ApiKeyAuthenticationFilter` validates Bearer JWTs and routes customer tokens to `CustomerAuthenticationToken` (`CustomerPrincipal`, `ROLE_CUSTOMER`) and merchant tokens to `MerchantAuthenticationToken` (`UUID` principal) while checking `merchantSessionRepository.existsByTokenFingerprintAndRevokedAtIsNotNull(...)`.
   - `SecurityConfig` permits `/api/v1/auth/google`, `/api/v1/auth/login`, `/api/v1/auth/register`, requires `ROLE_CUSTOMER` for `/api/v1/auth/me`, and enforces merchant/admin roles (`MERCHANT`, `OWNER`, `ADMIN`, `FINANCE`, `DEVELOPER`, `VIEWER`, `MEMBER`) on merchant routes (`/api/v1/**`, `/api/payments/**`, `/api/ledger/**`, `/api/v1/routing/**`).

### 3. Frontend Inspection (`customer-frontend` vs `merchant-frontend`)
- **`customer-frontend` (port `3000`)**:
  - `customer-frontend/lib/auth.ts`: Stores customer JWT and profile separately under `sessionStorage` keys `fastpay_customer_token` and `fastpay_customer_profile`.
  - `customer-frontend/lib/api.ts`: Implements `loginCustomerWithGoogle`, `loginCustomerWithPassword`, `registerCustomerWithPassword`, `fetchCurrentCustomer`.
    - **Minor mismatch observed:** `loginCustomerWithGoogle` currently posts `{ idToken }` whereas Section 4 specifies `{ "credential": "GOOGLE_ID_TOKEN" }`. Backend `@JsonAlias` accepts both, so updating frontend to `{ credential }` is clean and consistent.
  - `customer-frontend/components/auth/GoogleSignInButton.tsx`: Loads `https://accounts.google.com/gsi/client`, initializes GIS (`ux_mode: 'popup'`), renders Google's official `renderButton` when `NEXT_PUBLIC_GOOGLE_CLIENT_ID` is set, shows loading state, handles cancellation, and avoids exposing any Client Secret.
    - **Enhancement opportunity (Nonce/CSRF hardening):** GIS `initialize` / ID token validation does not yet pass and verify a cryptographic per-attempt `nonce` claim when executing the popup flow.
  - `customer-frontend/app/login/page.tsx`: Provides `"Continue with Google"` alongside Sign In / Create Account tabs (preserving email/password auth and safe `?redirect=/...` navigation) and `customer-frontend/app/account/page.tsx` renders the customer session profile.
- **`merchant-frontend` (port `3001`)**:
  - `merchant-frontend/app/login/page.tsx` (lines `147-173`) renders a UI button **"Continue with Google"** whose `onClick` displays `'Google SSO is not configured in this environment. Please sign in with your registered email and password.'`.
  - Per architectural separation, merchant auth uses `users` + `fastpay_merchant_key` and remains separate from customer Google Sign-In.

---

## Phase 2 — Proposed Implementation Plan & Required Configuration

1. **Inspect & Configure Google OAuth Credentials JSON (Blocked Pending File / Client ID)**:
   - User shares path or places the downloaded Google OAuth JSON file in a secure local path outside Git (or verifies its structure: `web` vs `installed` object; GIS requires a **`web`** OAuth 2.0 Client ID with `http://localhost:3000` in Authorized JavaScript origins).
   - Add `client_secret*.json`, `*oauth*.json`, and credential patterns to `.gitignore`.
   - Provision `.env` (root backend `GOOGLE_CLIENT_ID`) and `customer-frontend/.env.local` (`NEXT_PUBLIC_GOOGLE_CLIENT_ID`) without exposing Client Secret or committing real credentials. Add `customer-frontend/.env.example` placeholder.

2. **Align Request Payload, Nonce Hardening & Auth Checks (Backend + Frontend)**:
   - Align `customer-frontend/lib/api.ts` `loginCustomerWithGoogle` to send `{ credential: idToken }` matching Section 4 (`CustomerAuthDtos.GoogleAuthRequest` supports both `credential` and `idToken`).
   - Optionally add single-use OIDC `nonce` generation on `GoogleSignInButton.tsx` (passing `nonce` to `google.accounts.id.initialize`) or GIS state verification so replay protection is strengthened end-to-end without breaking popup UX.
   - Verify whether Merchant Portal (`merchant-frontend/app/login/page.tsx`) should intentionally keep Google SSO disabled (Customer-only Google Sign-In per Section 6 isolation) or also support a separate isolated Merchant Google Sign-In flow later.

3. **Schema & Migration Verification**:
   - Reuse existing `V18__customer_google_auth.sql` (do not alter applied migrations). Only add a new Flyway migration (`V20__...`) if any additional constraint/column is required after credential inspection.

4. **Test Expansion & Documentation**:
   - Expand/verify unit & integration tests covering: `credential` JSON payload handling, RS256 signature verification, invalid/expired/wrong-audience/unverified-email rejection, duplicate `google_sub` prevention, `LOCAL` password collision rejection (`409 ACCOUNT_LINKING_REQUIRED`), isolated customer vs merchant JWT authorization, and frontend Jest states.
   - Create `docs/GOOGLE_SSO_IMPLEMENTATION.md` and `docs/GOOGLE_SSO_TEST_REPORT.md` after final verification.
