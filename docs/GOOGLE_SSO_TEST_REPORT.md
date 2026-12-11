# FastPay — Merchant Google SSO Test Report

**Date:** 2026-12-10  
**Scope:** Merchant Portal Google Sign-In & Sign-Up (`merchant-frontend` + `MerchantPlatformController` + `com.thirdprd.payment.merchant.auth`) after removing all customer Google authentication code.

---

## 1. Automated Test Execution Summary

| Suite | Exact Command | Outcome | Notes |
|---|---|---|---|
| **Backend Full Suite** | `mvn test` | **PASS — 239 tests run, 0 failures, 0 errors, 0 skipped** (exit `0`) | Runs `SpringGoogleTokenVerifierTest` (9), `MerchantGoogleSsoIntegrationTest` (4), `MerchantProfileManagementIntegrationTest` (2), `FlywaySchemaValidationTest` (2), and all existing payment, ledger, webhook, reconciliation, and security tests |
| **Merchant Frontend** | `cd merchant-frontend; npx tsc --noEmit; npm test -- --watchAll=false` | **PASS — 5/5 suites, 10/10 tests** (exit `0`) | Strict TypeScript passed; Jest verified `merchant-google-sso.test.tsx`, `profile-management.test.tsx`, `onboarding-state-options.test.tsx`, `dashboard-table.test.tsx`, and `refund-idempotency.test.tsx` |
| **Customer Frontend** | `cd customer-frontend; npx tsc --noEmit; npm test -- --watchAll=false` | **PASS — 3/3 suites, 11/11 tests** (exit `0`) | Strict TypeScript passed after removing all customer login/Google files; existing checkout/SSE tests pass |

---

## 2. Verified Merchant Google SSO Scenarios

1. **`SpringGoogleTokenVerifierTest` (9 tests passed)**:
   - Valid RS256 ID token + single-use server nonce (`fpn_...`) passes and rejects replay of the same nonce.
   - Wrong RSA key signature, expired token, wrong `aud`, wrong `iss`, `email_verified = false`, mismatched nonce, and forged `fpn_` nonce all throw `UnauthorizedException`.
   - Blank or placeholder `GOOGLE_CLIENT_ID` throws `ServiceUnavailableException` (`503`).
2. **`MerchantGoogleSsoIntegrationTest` (4 tests passed)**:
   - `GET /api/v1/merchant/google/nonce` issues unique single-use `fpn_` nonces.
   - First `POST /api/v1/merchant/google` creates `User` (`authProvider="GOOGLE"`, `passwordHash=null`, `role="OWNER"`) + `Merchant` record and returns FastPay JWT (`newAccount=true`); repeat login reuses the same merchant (`newAccount=false`) with zero duplicates; Google-only login fails cleanly with `401` on password `/login`; Google-only user can delete their account using `confirmText="DELETE"`.
   - Email collision against an existing `LOCAL` password account rejects with `409 Conflict` (`ACCOUNT_LINKING_REQUIRED`), preserving password login.
   - Invalid tokens, unverified emails (`401`), and missing credentials (`400`) are rejected.
3. **`merchant-google-sso.test.tsx` (5 tests passed)**:
   - Renders Google Identity Services Sign-In button on `/login` (`continue_with`) and Sign-Up button on `/onboarding` (`signup_with`), exchanges `{ credential, nonce }` with `/api/v1/merchant/google`, stores `fastpay_merchant_key`, and navigates to `/dashboard`.
   - Displays `409 ACCOUNT_LINKING_REQUIRED` inline errors without storing a session token.
   - Displays clear notice when `NEXT_PUBLIC_GOOGLE_CLIENT_ID` is unconfigured.
   - Allows Google SSO users with `hasPassword === false` to click **Set Password** in `/profile` without entering a current password.

---

## 3. Environment Note

- Automated backend integration tests mock `GoogleTokenVerifier` at the Spring context boundary while `SpringGoogleTokenVerifierTest` exercises live RS256 JOSE decoding against generated RSA keys. Interactive Google popup selection in a browser requires `http://localhost:3001` to be added under **Authorized JavaScript origins** in Google Cloud Console alongside matching `GOOGLE_CLIENT_ID` (`.env`) and `NEXT_PUBLIC_GOOGLE_CLIENT_ID` (`merchant-frontend/.env.local`).
