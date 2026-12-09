# FastPay — Google Authentication Test Report

**Date:** 2026-12-09  
**Profile:** Backend `test` (H2 PostgreSQL-mode + H2 MySQL-mode, Redis/RabbitMQ mocked/degraded-mode checks, Flyway DDL checked separately against H2 PostgreSQL mode in `FlywaySchemaValidationTest`); Frontend Jest + jsdom + TypeScript strict typecheck.

---

## 1. Test Execution Summary

| Component | Command | Result | Scope & Coverage |
|---|---|---|---|
| **Backend (Full Maven Suite)** | `mvn.cmd test` | **PASS — 236/236 (0 failures, 0 errors, 0 skipped)** | All unit & integration tests, including `SpringGoogleTokenVerifierTest` (8), `CustomerGoogleAuthIntegrationTest` (4), and `FlywaySchemaValidationTest` (2) |
| **Customer Frontend** | `npx tsc --noEmit; npm test -- --watchAll=false` | **PASS — 4/4 suites, 14/14 tests** | Includes `customer-google-auth.test.tsx` (3 tests) and all checkout screen & SSE tests (11 tests) |
| **Merchant Frontend** | `npx tsc --noEmit; npm test -- --watchAll=false` | **PASS — 3/3 suites, 3/3 tests** | Existing merchant dashboard/refund tests plus onboarding state/UT test |

---

## 2. Google Authentication Scenarios Verified

### 2.1 Cryptographic & Claims Verification (`SpringGoogleTokenVerifierTest` — 8/8 Passed)
Using real 2048-bit RSA keys (`RSAKeyGenerator`) + RS256 signed JWTs (`SignedJWT`) decoded by Spring Security's `NimbusJwtDecoder`:
1. Valid Google ID token (`iss = https://accounts.google.com`, matching `aud`, `email_verified = true`, valid `exp`) → extracts normalized lowercase email, `sub`, `name`, `picture`.
2. Valid Google ID token (`iss = accounts.google.com`) → accepted per OpenID Connect spec.
3. Invalid RSA signature (signed by wrong private key) → rejected (`UnauthorizedException`).
4. Expired token (`exp` 600s in the past) → rejected (`UnauthorizedException`).
5. Incorrect audience (`aud` mismatch) → rejected (`UnauthorizedException`).
6. Incorrect issuer (`https://attacker.example.com`) → rejected (`UnauthorizedException`).
7. Unverified email (`email_verified = false`) → rejected (`UnauthorizedException`).
8. Missing `GOOGLE_CLIENT_ID` configuration → rejected (`ServiceUnavailableException` / HTTP `503`).

### 2.2 End-to-End API, Database & Role Isolation (`CustomerGoogleAuthIntegrationTest` — 4/4 Passed)
1. **New Google Customer Registration (`POST /api/v1/auth/google`)**: Saves new `Customer` in DB with `googleSub`, `authProvider = "GOOGLE"`, `emailVerified = true`, `profilePictureUrl`, and returns FastPay HS256 JWT (`role = "CUSTOMER"`) distinct from the Google ID token.
2. **Repeated Login Without Duplicate Records**: Subsequent `POST /api/v1/auth/google` with same `sub` reuses existing `Customer.id`, updates display name/picture, and keeps `customerRepository.count() == 1`.
3. **Customer JWT Role Isolation (`ROLE_CUSTOMER`)**:
   - Customer JWT succeeds (`200 OK`) on `GET /api/v1/auth/me`.
   - Customer JWT is rejected (`403 Forbidden`) on merchant endpoints (`GET /api/v1/orders`, `GET /api/v1/merchant/profile`).
4. **Password Account Collision Protection**: Registering a `LOCAL` password customer and calling `POST /api/v1/auth/google` with that same email returns `409 Conflict` (`ACCOUNT_LINKING_REQUIRED`), preserves `googleSub == null`, and leaves existing password login working (`200 OK`).
5. **Existing Merchant Authentication Isolation**: `POST /api/v1/merchant/register` and `POST /api/v1/merchant/login` continue issuing merchant `OWNER` tokens (`isCustomerToken == false`), and merchant tokens receive `403 Forbidden` on `/api/v1/auth/me`.

### 2.3 Flyway Schema Validation (`FlywaySchemaValidationTest` — 2/2 Passed)
- Applied all 19 sequential PostgreSQL migrations (`V1`, `V1_1`, `V2`..`V18` including `V18__customer_google_auth.sql`) cleanly with zero duplicate versions.

### 2.4 Customer Frontend UI Tests (`customer-google-auth.test.tsx` — 3/3 Passed)
1. Renders `/login` with Google Identity Services Sign-In and email/password form; exchanges Google `credential` via `POST /api/v1/auth/google`, stores `fastpay_customer_token`, and redirects to `?redirect=/checkout/ord_abc_123`.
2. Handles cancelled Google sign-in (missing credential) and `409 ACCOUNT_LINKING_REQUIRED` responses cleanly with inline `role="alert"` error messages without navigating.
3. Preserves email/password sign-in (`POST /api/v1/auth/login`) -> redirects to `/account`.

---

## 3. Limitations & Manual Verification Pending Live Google Client ID

- Cryptographic verification tests used locally generated RSA keypairs (`NimbusJwtDecoder.withPublicKey`) and MockMvc mocked `GoogleTokenVerifier` for controller integration tests; live Google Cloud OAuth consent popup + live `https://www.googleapis.com/oauth2/v3/certs` JWKS round-trip could not run here because no real `GOOGLE_CLIENT_ID` has been provisioned yet.
- To enable live browser Google Sign-In on `http://localhost:3000/login`, set `GOOGLE_CLIENT_ID` and `NEXT_PUBLIC_GOOGLE_CLIENT_ID` per `docs/GOOGLE_AUTH_IMPLEMENTATION.md` and restart both services.
