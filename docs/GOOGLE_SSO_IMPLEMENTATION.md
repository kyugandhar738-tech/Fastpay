# FastPay — Google Sign-In (Google Identity Services) Implementation Guide

## 1. Google Cloud Console Setup

1. Open Google Cloud Console (`https://console.cloud.google.com/`) and select your project.
2. Go to **APIs & Services → OAuth consent screen**:
   - Select **External**, fill App Name (`FastPay`), Support Email, and Developer Contact.
   - Add OpenID Connect scopes: `openid`, `email`, `profile`.
   - Under **Authorized domains**, add your production domain (e.g., `fastpay.example.com`; `localhost` requires no custom domain in *Testing* mode).
   - Add your test Gmail account(s) under **Test users** while publishing status is *Testing*.
3. Go to **APIs & Services → Credentials → OAuth 2.0 Client ID**:
   - Verify credential JSON type is **`web`** (not `installed`).
   - Under **Authorized JavaScript origins**, add:
     - Local development: `http://localhost:3000` (and `http://127.0.0.1:3000` if used)
     - Production: `https://checkout.yourdomain.com`
   - Under **Authorized redirect URIs**, redirect URIs are optional for the Google Identity Services (`ux_mode: 'popup'`) ID token flow (or set `http://localhost:3000/login` if needed).
4. Copy **Client ID** (`<id>.apps.googleusercontent.com`).
   - **Important:** Do **not** place your Google **Client Secret** in frontend code or frontend environment variables. The GIS ID-token flow validates signatures asymmetrically using Google's public JWKS certificates (`https://www.googleapis.com/oauth2/v3/certs`), so only the public **Client ID** is required.

---

## 2. Environment Variables & Sample Files

### Root Backend Environment (`.env` — create from `.env.example`, never commit)
```env
GOOGLE_CLIENT_ID=YOUR_CLIENT_ID_FROM_GOOGLE_CLOUD.apps.googleusercontent.com
```
- Loaded in Spring Boot via `src/main/resources/application.yml` (`google.auth.client-id: ${GOOGLE_CLIENT_ID:}`).
- Optional override: `GOOGLE_JWK_SET_URI` (defaults to `https://www.googleapis.com/oauth2/v3/certs`).

### Customer Frontend Environment (`customer-frontend/.env.local` — create from `customer-frontend/.env.example`, never commit)
```env
NEXT_PUBLIC_API_URL=http://localhost:8080
NEXT_PUBLIC_GOOGLE_CLIENT_ID=YOUR_CLIENT_ID_FROM_GOOGLE_CLOUD.apps.googleusercontent.com
```
- Notice both `GOOGLE_CLIENT_ID` and `NEXT_PUBLIC_GOOGLE_CLIENT_ID` must use the exact same **Web** Client ID string (`<digits>-<hash>.apps.googleusercontent.com`).
- Downloaded JSON credential files (`client_secret*.json`, `*oauth*credentials*.json`, `google-credentials*.json`) and `.env` / `.env.local` files are excluded in `.gitignore`.

---

## 3. Frontend & Backend Authentication Flow

1. **Single-Use Nonce Issuance (`GET /api/v1/auth/google/nonce`)**:
   - `GoogleSignInButton` (`customer-frontend/components/auth/GoogleSignInButton.tsx`) requests a single-use server nonce (`fpn_<32-hex>`) from `GoogleNonceService` (5-minute TTL).
2. **Google Account Selection (Google Identity Services)**:
   - `window.google.accounts.id.initialize({ client_id, nonce, ux_mode: 'popup', cancel_on_tap_outside: true, callback })` renders Google's official **Continue with Google** button (`renderButton`) on `/login` (`customer-frontend/app/login/page.tsx`) for desktop and mobile browsers.
   - Users select their Google account directly inside Google's UI; FastPay never asks for or touches the user's Google password.
3. **Token Submission (`POST /api/v1/auth/google`)**:
   - Frontend sends `{ "credential": "<google_id_token>", "nonce": "fpn_..." }` (and blocks concurrent duplicate clicks via `submissionInFlightRef`).
4. **Backend Cryptographic Verification (`SpringGoogleTokenVerifier`)**:
   - Uses `spring-security-oauth2-jose` (`NimbusJwtDecoder.withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs")`).
   - Validates RS256 signature against Google's JWKS keys, `exp`/`nbf` timestamps, `iss` (`https://accounts.google.com` or `accounts.google.com`), `aud` containing `GOOGLE_CLIENT_ID`, `email_verified == true`, non-empty `sub` + `email`, and single-use `nonce` match/consumption.
5. **User Lookup / Registration (`CustomerAuthService`)**:
   - Looks up `customers` by `google_sub`. Existing Google customers are updated with latest name/picture without duplicate rows.
   - If `google_sub` is absent but an email match exists on an active `LOCAL` password account (or a different `google_sub`), rejects with `409 Conflict` (`ACCOUNT_LINKING_REQUIRED`) rather than silently auto-linking.
   - New Google customers are inserted with `auth_provider = 'GOOGLE'`, `email_verified = true`, `password_hash = null`.
6. **FastPay Session Generation (`JwtService`)**:
   - Returns FastPay's own HS256 JWT (`role = "CUSTOMER"`, `tokenType = "CUSTOMER"`, never Google's ID token) in the exact `CustomerAuthResponse` format shared with `/api/v1/auth/login` and `/api/v1/auth/register`.
   - `ApiKeyAuthenticationFilter` and `SecurityConfig` bind `ROLE_CUSTOMER` to `CustomerAuthenticationToken` (`CustomerPrincipal`), preventing customers from calling merchant APIs (`403 Forbidden`) and isolating `merchant-frontend` authentication cleanly.

---

## 4. Database Schema Changes

- Migration: `src/main/resources/db/migration/postgres/V18__customer_google_auth.sql` (applied sequentially without altering historical migrations).
- Extends `customers` with `name`, `password_hash`, `google_sub`, `auth_provider`, `email_verified`, `profile_picture_url`, `updated_at`, nullable `merchant_id`, plus unique partial indexes `idx_customers_google_sub` and `idx_customers_email_lower`.

---

## 5. API Examples

### Issue Nonce
`GET /api/v1/auth/google/nonce`
```json
{
  "success": true,
  "data": {
    "nonce": "fpn_8f1c9a..."
  }
}
```

### Authenticate with Google ID Token
`POST /api/v1/auth/google`
```json
{
  "credential": "<GOOGLE_OIDC_ID_TOKEN>",
  "nonce": "fpn_8f1c9a..."
}
```
Response (`200 OK`):
```json
{
  "success": true,
  "data": {
    "token": "<FASTPAY_CUSTOMER_JWT>",
    "tokenType": "Bearer",
    "role": "CUSTOMER",
    "customer": {
      "id": "...",
      "name": "Priya Patel",
      "email": "priya.patel@gmail.com",
      "authProvider": "GOOGLE",
      "emailVerified": true,
      "profilePictureUrl": "https://lh3.googleusercontent.com/...",
      "role": "CUSTOMER"
    }
  }
}
```

---

## 6. Local Testing & Production Checklist

1. Create `.env` (setting `GOOGLE_CLIENT_ID`) and `customer-frontend/.env.local` (setting `NEXT_PUBLIC_GOOGLE_CLIENT_ID`).
2. Start backend (`mvn.cmd spring-boot:test-run` or Docker Compose PostgreSQL profile) on `:8080` and `customer-frontend` on `:3000`.
3. Open `http://localhost:3000/login` (or click **Continue with Google** from `/checkout/demo`), choose a Google account, and verify redirect to `/account` or checkout.
4. **Production Requirements**:
   - Serve backend and Next.js frontend strictly over **HTTPS**.
   - Set a strong >= 32-char `JWT_SECRET` (enforced by `JwtService` in non-`test` profiles).
   - Restrict `CORS_ALLOWED_ORIGINS` and Google Authorized JavaScript Origins strictly to your production HTTPS domains.
