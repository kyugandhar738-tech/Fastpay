# FastPay — Google SSO Test Report

**Date:** 2026-12-09  
**Test Environment:** Backend `test` profile (`H2 PostgreSQL` + `H2 MySQL`, Flyway schema validated separately via `FlywaySchemaValidationTest`); Frontend Jest + jsdom + strict TypeScript (`tsc --noEmit`).

---

## 1. Automated Verification Results

| Target | Exact Command | Result | Coverage Summary |
|---|---|---|---|
| **Backend Full Suite** | `mvn.cmd test` | **PASS — 239 run, 0 failures, 0 errors, 0 skipped** (exit `0`) | Includes `SpringGoogleTokenVerifierTest` (9), `CustomerGoogleAuthIntegrationTest` (4), `FlywaySchemaValidationTest` (2), `MerchantProfileManagementIntegrationTest` (2), and all existing payment, ledger, webhook, and security tests |
| **Customer Frontend** | `cd customer-frontend; npx tsc --noEmit; npm test -- --watchAll=false` | **PASS — 4/4 suites, 14/14 tests** (exit `0`) | Includes `customer-google-auth.test.tsx` (3 tests verifying GIS credential `{ credential, nonce }`, cancellation/409 handling, and email/password parity) + checkout UI/SSE tests (11) |
| **Merchant Frontend** | `cd merchant-frontend; npx tsc --noEmit; npm test -- --watchAll=false` | **PASS — 4/4 suites, 5/5 tests** (exit `0`) | Existing merchant tests plus onboarding state/UT and profile management tests |

---

## 2. Google SSO Scenarios Tested

1. **Cryptographic RS256 ID Token Verification (`SpringGoogleTokenVerifierTest` — 9/9 Passed)**:
   - Valid Google RS256 token (`https://accounts.google.com` and `accounts.google.com`, valid `aud`, valid `exp`, `email_verified = true`).
   - Invalid signature (wrong RSA private key) → `UnauthorizedException`.
   - Expired token → `UnauthorizedException`.
   - Wrong audience (`aud` mismatch) → `UnauthorizedException`.
   - Wrong issuer → `UnauthorizedException`.
   - Unverified email (`email_verified = false`) → `UnauthorizedException`.
   - Missing `GOOGLE_CLIENT_ID` → `ServiceUnavailableException` (`503`).
   - **Single-use server nonce (`GoogleNonceService`)**: matching nonce (`fpn_...`) passes once, mismatched nonce throws `UnauthorizedException`, and replaying the same token/nonce a second time is rejected.

2. **Customer Auth Lifecycle & Security Isolation (`CustomerGoogleAuthIntegrationTest` — 4/4 Passed)**:
   - `GET /api/v1/auth/google/nonce` issues `fpn_...` single-use nonce (`200 OK`).
   - `POST /api/v1/auth/google` with `{ "credential": "...", "nonce": "..." }` creates new `Customer` (`authProvider="GOOGLE"`, `emailVerified=true`), returns FastPay JWT (`role="CUSTOMER"`, distinct from Google token), and reuses the same customer record on repeat logins without duplicates.
   - `ROLE_CUSTOMER` JWT accesses `GET /api/v1/auth/me` (`200 OK`) and is blocked (`403 Forbidden`) from merchant APIs (`/api/v1/orders`, `/api/v1/merchant/profile`).
   - Existing password account collision rejects Google login with `409 Conflict` (`ACCOUNT_LINKING_REQUIRED`), preserving `googleSub == null` and keeping email/password login functional.
   - Merchant registration/login (`POST /api/v1/merchant/register`, `/login`) remains isolated and receives `403 Forbidden` on `/api/v1/auth/me`.

3. **Flyway Migrations (`FlywaySchemaValidationTest` — 2/2 Passed)**:
   - Applied all 20 PostgreSQL migrations (`V1`, `V1_1`, `V2`..`V19`) cleanly in H2 PostgreSQL mode.

4. **Frontend UI & State Handling (`customer-google-auth.test.tsx` — 3/3 Passed)**:
   - Verifies `/login` renders **Continue with Google** + Email/Password form, fetches `/api/v1/auth/google/nonce`, posts `{ credential, nonce }` to `/api/v1/auth/google`, stores `fastpay_customer_token`, and redirects cleanly to `?redirect=/checkout/ord_abc_123`.
   - Verifies cancelled popup and `409 ACCOUNT_LINKING_REQUIRED` display inline `role="alert"` errors without navigating.
   - Verifies existing email/password login flow remains intact.

---

## 3. Live Environment Note

- Automated tests validate RS256 verification using test RSA keys and MockMvc mocks (`GoogleTokenVerifier`). End-to-end Google Cloud consent popup in a live browser requires setting your real `GOOGLE_CLIENT_ID` in root `.env` and `NEXT_PUBLIC_GOOGLE_CLIENT_ID` in `customer-frontend/.env.local` and restarting both servers.
