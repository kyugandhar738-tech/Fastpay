# FastPay — Merchant Google Sign-In & Sign-Up (Google Identity Services)

## 1. Overview
Google Sign-In / Sign-Up is implemented exclusively for the **Merchant Portal** (`merchant-frontend` on `http://localhost:3001`) backed by PostgreSQL (`users` + `merchants` tables) and Spring Security JOSE (`spring-security-oauth2-jose`).

Customer Google authentication and customer login/account pages have been completely removed; `customer-frontend` (`http://localhost:3000`) operates purely as a guest checkout flow.

---

## 2. Google Cloud Console Setup

1. Open [Google Cloud Console](https://console.cloud.google.com/) and select your project.
2. Go to **APIs & Services → OAuth consent screen**:
   - Select **External**, configure App Name (`FastPay`), Support Email, and Developer Contact.
   - Ensure OpenID Connect scopes `openid`, `email`, `profile` are enabled.
   - Add your test Google account(s) under **Test users** while the app is in *Testing* status.
3. Go to **APIs & Services → Credentials → OAuth 2.0 Client IDs**:
   - Confirm the OAuth Client type is **Web application** (`web`).
   - Under **Authorized JavaScript origins**, add:
     - Local development: `http://localhost:3001` (and `http://127.0.0.1:3001` if accessed by IP)
     - Production: `https://merchant.yourdomain.com`
   - Copy the **Client ID** (`<id>.apps.googleusercontent.com`).
   - Do **not** expose any Google Client Secret in frontend files or environment variables.

---

## 3. Environment Variables

### Backend (`.env` in repository root — never commit)
```env
GOOGLE_CLIENT_ID=YOUR_CLIENT_ID_FROM_GOOGLE_CLOUD.apps.googleusercontent.com
```
Loaded via `src/main/resources/application.yml` (`google.auth.client-id: ${GOOGLE_CLIENT_ID:}`). Optional override: `GOOGLE_JWK_SET_URI` (defaults to `https://www.googleapis.com/oauth2/v3/certs`).

### Merchant Frontend (`merchant-frontend/.env.local` — never commit; see `merchant-frontend/.env.example`)
```env
NEXT_PUBLIC_API_URL=http://localhost:8080
NEXT_PUBLIC_GOOGLE_CLIENT_ID=YOUR_CLIENT_ID_FROM_GOOGLE_CLOUD.apps.googleusercontent.com
```
Both `GOOGLE_CLIENT_ID` and `NEXT_PUBLIC_GOOGLE_CLIENT_ID` must match the exact same Google Web Client ID. Additionally, `merchant-frontend/next.config.js` configures `Cross-Origin-Opener-Policy: same-origin-allow-popups` so the Google Identity Services popup/credential callback communicates cleanly with `localhost:3001`.

---

## 4. Authentication Flow (`3001` → `8080`)

1. **Nonce Request (`GET /api/v1/merchant/google/nonce`)**:
   - `GoogleSignInButton` (`merchant-frontend/components/GoogleSignInButton.tsx`), mounted on both `/login` (`continue_with`) and `/onboarding` (`signup_with`), requests a single-use server nonce (`fpn_<32-hex>`, 5-minute TTL) from `GoogleNonceService`.
2. **Google Account Selection (GIS)**:
   - Initializes `window.google.accounts.id` with `{ client_id, nonce, cancel_on_tap_outside: true, use_fedcm_for_prompt: false }` and renders the official Google Sign-In / Sign-Up button.
3. **Backend Verification (`POST /api/v1/merchant/google`)**:
   - `MerchantPlatformController#loginWithGoogle` validates `{ "credential": "<GOOGLE_ID_TOKEN>", "nonce": "fpn_..." }` via `SpringGoogleTokenVerifier`.
   - `SpringGoogleTokenVerifier` uses `NimbusJwtDecoder.withJwkSetUri(...)` to cryptographically verify RS256 signatures, `exp`/`nbf` timestamps, `iss` (`https://accounts.google.com` or `accounts.google.com`), `aud` (`GOOGLE_CLIENT_ID`), `email_verified == true`, non-empty `sub` + `email`, and single-use `nonce`.
4. **Merchant User & Tenant Lookup**:
   - Looks up `users` by `google_sub`. Existing Google users update profile metadata (without clobbering user-edited names) and issue a session.
   - If `google_sub` is not found but `email` matches an existing `LOCAL` password account, the backend rejects silent auto-linking with **`409 Conflict` (`ACCOUNT_LINKING_REQUIRED`)**.
   - Brand-new Google sign-ups create a `User` (`role = "OWNER"`, `authProvider = "GOOGLE"`, `emailVerified = true`, `passwordHash = null`) and resolve/create the corresponding `Merchant` record in PostgreSQL.
5. **FastPay Merchant Session**:
   - Generates a FastPay HS256 JWT (`role = "OWNER"`, `merchantId`), creates a `MerchantSession` row + audit log entry, and returns `{ token, merchantId, newAccount, user }` stored in `sessionStorage` (`fastpay_merchant_key`), then redirects to `/dashboard`.
   - In `/profile`, Google SSO merchants without a local password see **Set Password** (skipping Current Password) and confirm account deletion with `DELETE` instead of an unset password.

---

## 5. Database Schema Changes

- Migration: `src/main/resources/db/migration/postgres/V18__merchant_google_sso.sql`
  - Drops `NOT NULL` on `users.password_hash`.
  - Adds `google_sub VARCHAR(255)`, `auth_provider VARCHAR(30) NOT NULL DEFAULT 'LOCAL'`, and `profile_picture_url TEXT`.
  - Creates unique partial index `idx_users_google_sub` on `users(google_sub) WHERE google_sub IS NOT NULL`.
