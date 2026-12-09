# FastPay — Customer "Continue with Google" Implementation Guide

## 1. Architecture Overview

FastPay implements **customer Google Sign-In / Sign-Up** using **Google Identity Services (OpenID Connect ID Token flow)** on `customer-frontend` paired with **Spring Security JOSE (`NimbusJwtDecoder`)** cryptographic verification on the Spring Boot backend.

### Strict Separation of Customer vs Merchant Authentication

| Concern | Merchant Portal (`merchant-frontend`) | Customer Portal (`customer-frontend`) |
|---|---|---|
| Table / Entity | `users` (`User.java`) | `customers` (`Customer.java`) |
| Auth Endpoints | `/api/v1/merchant/login`, `/api/v1/merchant/register` | `/api/v1/auth/google`, `/api/v1/auth/login`, `/api/v1/auth/register`, `/api/v1/auth/me` |
| JWT Claims | `merchantId`, `email`, `role` (`OWNER` / `MERCHANT` / `ADMIN` / etc.) | `tokenType="CUSTOMER"`, `customerId`, `email`, `name`, `authProvider`, `role="CUSTOMER"` |
| Spring Security Principal | `MerchantAuthenticationToken` (`UUID` principal) | `CustomerAuthenticationToken` (`CustomerPrincipal` record) |
| Browser Session Key | `fastpay_merchant_key` | `fastpay_customer_token`, `fastpay_customer_profile` |
| Access Isolation | Accesses merchant APIs (`/api/v1/orders`, `/api/v1/payments`, `/api/v1/merchant/**`), returns `403` on `/api/v1/auth/me` | Accesses `/api/v1/auth/me` (`ROLE_CUSTOMER`), returns `403` on all merchant & ledger APIs |

---

## 2. End-to-End Authentication Flow

```
Customer Browser (Desktop / Mobile)
  └─ Clicks "Continue with Google" on /login (or Checkout header)
       │
       ▼
Google Identity Services (https://accounts.google.com/gsi/client)
  └─ Opens Google account chooser popup/selector -> Returns signed Google OIDC ID token
       │
       ▼
POST /api/v1/auth/google  { "idToken": "<google_oidc_jwt>" }
  └─ SpringGoogleTokenVerifier (NimbusJwtDecoder + Google JWKS)
       ├─ Validates RS256 signature against https://www.googleapis.com/oauth2/v3/certs
       ├─ Validates exp / nbf timestamps
       ├─ Validates iss is accounts.google.com or https://accounts.google.com
       ├─ Validates aud contains GOOGLE_CLIENT_ID
       └─ Requires non-empty sub, email, and email_verified == true
       │
       ▼
CustomerAuthService (PostgreSQL)
  ├─ Lookup by google_sub:
  │    ├─ Found -> Updates display profile & issues FastPay Customer JWT
  │    └─ Not Found -> Checks email uniqueness:
  │         ├─ Existing LOCAL password account (or different google_sub) -> 409 ACCOUNT_LINKING_REQUIRED
  │         └─ New customer -> Inserts row into customers (auth_provider='GOOGLE', email_verified=true)
  └─ Issues HMAC-SHA256 FastPay Customer JWT (NEVER returns Google ID token as session token)
```

---

## 3. PostgreSQL Database Migration (`V18__customer_google_auth.sql`)

Location: `src/main/resources/db/migration/postgres/V18__customer_google_auth.sql`

- Preserves all existing `merchants`, `users`, and `customers` rows.
- Relaxes `customers.merchant_id` (`DROP NOT NULL`) so standalone customer portal accounts are supported alongside merchant-linked guest customer records.
- Adds columns cleanly with `ADD COLUMN IF NOT EXISTS`:
  - `name VARCHAR(255)`
  - `password_hash VARCHAR(255)` (null for Google OIDC accounts)
  - `google_sub VARCHAR(255)` (stable immutable Google OpenID `sub`)
  - `auth_provider VARCHAR(30) NOT NULL DEFAULT 'LOCAL'` (`GOOGLE` or `LOCAL`)
  - `email_verified BOOLEAN NOT NULL DEFAULT FALSE`
  - `profile_picture_url TEXT`
  - `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`
- Enforces uniqueness constraints:
  - `idx_customers_google_sub` (`UNIQUE` on `google_sub WHERE google_sub IS NOT NULL`)
  - `idx_customers_email_lower` (`UNIQUE` on `LOWER(email) WHERE email IS NOT NULL`)

---

## 4. API Reference

### `POST /api/v1/auth/google`
Verifies Google OIDC ID token and returns a FastPay Customer session.

Request:
```json
{
  "idToken": "eyJhbGciOiJSUzI1NiIsImtpZCI6..."
}
```

Success Response (`200 OK`):
```json
{
  "success": true,
  "data": {
    "token": "<fastpay-hmac-sha256-customer-jwt>",
    "tokenType": "Bearer",
    "role": "CUSTOMER",
    "customer": {
      "id": "b6b8d2d2-8a4f-4d27-a52e-8fd4db3b1024",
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

Error Scenarios:
- `401 UNAUTHORIZED`: Invalid signature, expired token, wrong audience/issuer, or `email_verified=false`.
- `409 CONFLICT` (`ACCOUNT_LINKING_REQUIRED`): Existing password (`LOCAL`) customer account already owns that email address; prevents insecure silent account hijacking.
- `503 SERVICE_UNAVAILABLE`: `GOOGLE_CLIENT_ID` not configured on backend.

### Existing Password Parity & Session Endpoints
- `POST /api/v1/auth/register`: `{ "name", "email", "password" }` → `201 Created` returning identical `CustomerAuthResponse`.
- `POST /api/v1/auth/login`: `{ "email", "password" }` → `200 OK` (with BCrypt + constant-time `DUMMY_HASH` + Redis `LoginRateLimiterService`).
- `GET /api/v1/auth/me` (Requires `Authorization: Bearer <customer_jwt>` with `ROLE_CUSTOMER`) → `200 OK` returning `CustomerProfileDto`.

---

## 5. Environment Variables

Backend (`src/main/resources/application.yml` & `docker-compose.yml`):
- `GOOGLE_CLIENT_ID` — Google OAuth 2.0 Web Client ID (used to validate `aud` claim).
- `GOOGLE_JWK_SET_URI` — Optional override, defaults to `https://www.googleapis.com/oauth2/v3/certs`.

Customer Frontend (`customer-frontend`):
- `NEXT_PUBLIC_GOOGLE_CLIENT_ID` — Public Google OAuth 2.0 Client ID loaded by Google Identity Services (`components/auth/GoogleSignInButton.tsx`). No client secret is ever placed in frontend env vars.

Placeholders are documented in `.env.example`.

---

## 6. Google Cloud Console Setup Instructions

1. **Create or Select a Google Cloud Project**:
   - Open https://console.cloud.google.com/ and create/select a project (e.g., `FastPay Auth`).
2. **Configure OAuth Consent Screen**:
   - Navigate to **APIs & Services → OAuth consent screen**.
   - Choose **External**, fill in App name (`FastPay`), Support email, Developer contact email.
   - Add OpenID Connect scopes: `openid`, `email`, `profile`.
   - Under **Authorized domains**, add your production domain (e.g., `fastpay.example.com`; `localhost` works in Testing mode without an authorized domain).
   - Add test Google accounts under **Test users** while publishing status is *Testing*, or submit for verification for public production use.
3. **Create OAuth 2.0 Client ID**:
   - Navigate to **APIs & Services → Credentials → Create Credentials → OAuth client ID**.
   - Application type: **Web application**.
   - **Authorized JavaScript origins**:
     - Local development: `http://localhost:3000` (and `http://127.0.0.1:3000` if needed; never add `3001` unless enabling merchant OAuth separately)
     - Production: `https://checkout.yourdomain.com`
   - **Authorized redirect URIs**:
     - Not required for the GIS ID Token popup/One-Tap callback flow (`ux_mode: 'popup'`), or optionally `http://localhost:3000/login` if later adding server-side authorization code exchange.
4. **Configure Environment Variables**:
   - Copy the generated **Client ID** (`<id>.apps.googleusercontent.com`). Never expose any Client Secret in frontend files.
   - Set:
     - `GOOGLE_CLIENT_ID=<your-client-id>.apps.googleusercontent.com`
     - `NEXT_PUBLIC_GOOGLE_CLIENT_ID=<your-client-id>.apps.googleusercontent.com`
   - Restart backend (`8080`) and `customer-frontend` (`3000`).
