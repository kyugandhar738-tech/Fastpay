export interface ApiResponse<T> {
  success: boolean;
  data?: T;
  error?: {
    code: string;
    message: string;
    description?: string;
  };
}

export interface OrderResponse {
  id: string;
  merchantId: string;
  amount: number;
  currency: string;
  status: string;
  receipt?: string;
  expiresAt?: string;
  createdAt: string;
  checkoutToken?: string;
}

export interface PaymentResponse {
  id: string;
  orderId: string;
  merchantId: string;
  amount: number;
  currency: string;
  status: 'CREATED' | 'PROCESSING' | 'PENDING' | 'SUCCESS' | 'FAILED' | 'REFUNDED' | 'PARTIALLY_REFUNDED' | 'REFUND_PENDING';
  provider?: string;
  providerPaymentId?: string;
  method?: string;
  errorCode?: string;
  errorDescription?: string;
  upiReferenceId?: string;
  vpa?: string;
  intentUri?: string;
  qrCodeBase64?: string;
  expiresAt?: string;
  createdAt?: string;
  updatedAt?: string;
  checkoutToken?: string;
}

export interface UpiVerificationResponse {
  valid: boolean;
  vpa: string;
  pspName?: string | null;
  accountHolderName?: string | null;
  errorCode?: string | null;
  message: string;
}

export interface RefundResponse {
  id: string;
  paymentId: string;
  merchantId: string;
  amount: number;
  currency: string;
  status: 'REFUND_PENDING' | 'REFUNDED' | 'PARTIALLY_REFUNDED' | 'REFUND_FAILED';
  providerRefundId?: string;
  reason?: string;
  idempotencyKey?: string;
  errorCode?: string;
  errorDescription?: string;
  createdAt?: string;
  updatedAt?: string;
}

const BASE_URL = process.env.NEXT_PUBLIC_API_URL || 'http://localhost:8080';

async function parseJsonSafely<T>(res: Response): Promise<ApiResponse<T> | null> {
  try {
    const text = await res.text();
    if (!text) return null;
    return JSON.parse(text) as ApiResponse<T>;
  } catch {
    return null;
  }
}

export function getOrCreateAttemptIdempotencyKey(orderId: string, method: string): string {
  const storageKey = `fastpay_idem_${orderId}_${method}`;
  if (typeof window !== 'undefined') {
    const existing = sessionStorage.getItem(storageKey);
    if (existing) return existing;
    const generated = `chk_${orderId}_${method}_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
    sessionStorage.setItem(storageKey, generated);
    return generated;
  }
  return `chk_${orderId}_${method}_${Date.now()}`;
}

export function clearAttemptIdempotencyKey(orderId: string, method?: string): void {
  if (typeof window === 'undefined') return;
  if (method) {
    sessionStorage.removeItem(`fastpay_idem_${orderId}_${method}`);
    return;
  }
  ['UPI', 'CARD', 'NETBANKING'].forEach((m) => {
    sessionStorage.removeItem(`fastpay_idem_${orderId}_${m}`);
  });
}

function storeOrderCheckoutToken(orderId?: string, token?: string): void {
  if (typeof window === 'undefined' || !orderId || !token) return;
  sessionStorage.setItem(`fastpay_chk_ord_${orderId}`, token);
}

function storePaymentCheckoutToken(paymentId?: string, token?: string): void {
  if (typeof window === 'undefined' || !paymentId || !token) return;
  sessionStorage.setItem(`fastpay_chk_pay_${paymentId}`, token);
}

export function getCheckoutTokenForOrder(orderId?: string): string {
  if (typeof window === 'undefined' || !orderId) return '';
  return sessionStorage.getItem(`fastpay_chk_ord_${orderId}`) || '';
}

export function getCheckoutTokenForPayment(paymentId?: string, orderId?: string): string {
  if (typeof window === 'undefined') return '';
  if (paymentId) {
    const t = sessionStorage.getItem(`fastpay_chk_pay_${paymentId}`);
    if (t) return t;
  }
  if (orderId) {
    return sessionStorage.getItem(`fastpay_chk_ord_${orderId}`) || '';
  }
  return '';
}

function getAuthHeader(customKey?: string): string {
  if (customKey) return `Bearer ${customKey}`;
  if (typeof window !== 'undefined') {
    const storedKey = sessionStorage.getItem('fastpay_merchant_key');
    if (storedKey) return `Bearer ${storedKey}`;
  }
  return '';
}

export async function createDemoOrder(amountPaise?: number): Promise<OrderResponse> {
  const qs = amountPaise && amountPaise >= 100 ? `?amount=${amountPaise}` : '';
  const res = await fetch(`${BASE_URL}/api/v1/checkout-session/demo-order${qs}`, {
    method: 'POST',
  });
  const json = await parseJsonSafely<OrderResponse>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Failed to create demo checkout session (HTTP ${res.status})`);
  }
  storeOrderCheckoutToken(json.data.id, json.data.checkoutToken);
  return json.data;
}

export async function createOrderFromPaymentLink(shortCode: string): Promise<{
  order: OrderResponse;
  merchantName: string;
  description: string;
  shortCode: string;
  checkoutToken?: string;
}> {
  const res = await fetch(`${BASE_URL}/api/v1/checkout-session/links/${encodeURIComponent(shortCode)}/order`, {
    method: 'POST',
  });
  const json = await parseJsonSafely<{
    order: OrderResponse;
    merchantName: string;
    description: string;
    shortCode: string;
    checkoutToken?: string;
  }>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Payment link is invalid or expired (HTTP ${res.status})`);
  }
  storeOrderCheckoutToken(json.data.order?.id, json.data.checkoutToken || json.data.order?.checkoutToken);
  return json.data;
}

export async function createOrder(amountPaise: number, currency: string = 'INR', receipt: string = 'rcpt_001', apiKey?: string): Promise<OrderResponse> {
  const res = await fetch(`${BASE_URL}/api/v1/orders`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Authorization': getAuthHeader(apiKey),
    },
    body: JSON.stringify({ amount: amountPaise, currency, receipt }),
  });
  const json = await parseJsonSafely<OrderResponse>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Failed to create order (HTTP ${res.status})`);
  }
  storeOrderCheckoutToken(json.data.id, json.data.checkoutToken);
  return json.data;
}

export function normalizePayment(payment: any): PaymentResponse {
  if (payment && payment.status === 'CAPTURED') {
    return { ...payment, status: 'SUCCESS' };
  }
  return payment;
}

export async function getOrder(orderId: string, apiKey?: string): Promise<OrderResponse> {
  const auth = getAuthHeader(apiKey);
  const endpoint = auth
    ? `${BASE_URL}/api/v1/orders/${orderId}`
    : `${BASE_URL}/api/v1/checkout-session/orders/${orderId}`;
  const headers: Record<string, string> = {};
  if (auth) {
    headers['Authorization'] = auth;
  } else {
    const chkToken = getCheckoutTokenForOrder(orderId);
    if (chkToken) headers['X-Checkout-Token'] = chkToken;
  }
  const res = await fetch(endpoint, {
    method: 'GET',
    headers,
  });
  const json = await parseJsonSafely<OrderResponse>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Failed to fetch order (HTTP ${res.status})`);
  }
  storeOrderCheckoutToken(json.data.id, json.data.checkoutToken);
  return json.data;
}

export async function createPayment(
  orderId: string,
  method: string,
  extraParams: Record<string, any> = {},
  idempotencyKey?: string,
  apiKey?: string
): Promise<PaymentResponse> {
  const key = idempotencyKey || getOrCreateAttemptIdempotencyKey(orderId, method);
  const auth = getAuthHeader(apiKey);
  const endpoint = auth
    ? `${BASE_URL}/api/v1/payments`
    : `${BASE_URL}/api/v1/checkout-session/payments`;
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    'Idempotency-Key': key,
  };
  if (auth) {
    headers['Authorization'] = auth;
  } else {
    const chkToken = getCheckoutTokenForOrder(orderId);
    if (chkToken) headers['X-Checkout-Token'] = chkToken;
  }
  const res = await fetch(endpoint, {
    method: 'POST',
    headers,
    body: JSON.stringify({
      orderId,
      method,
      ...extraParams,
    }),
  });
  const json = await parseJsonSafely<PaymentResponse>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Failed to initiate payment (HTTP ${res.status})`);
  }
  storePaymentCheckoutToken(json.data.id, json.data.checkoutToken);
  return normalizePayment(json.data);
}

export async function verifyUpiId(vpa: string, orderId?: string): Promise<UpiVerificationResponse> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
  };
  const chkToken = getCheckoutTokenForOrder(orderId);
  if (chkToken) {
    headers['X-Checkout-Token'] = chkToken;
  }
  const res = await fetch(`${BASE_URL}/api/v1/checkout-session/upi/verify`, {
    method: 'POST',
    headers,
    body: JSON.stringify({ vpa }),
  });
  const json = await parseJsonSafely<UpiVerificationResponse>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Unable to verify UPI ID (HTTP ${res.status})`);
  }
  return json.data;
}

export async function getPayment(paymentId: string, apiKey?: string): Promise<PaymentResponse> {
  const auth = getAuthHeader(apiKey);
  const endpoint = auth
    ? `${BASE_URL}/api/v1/payments/${paymentId}`
    : `${BASE_URL}/api/v1/checkout-session/payments/${paymentId}`;
  const headers: Record<string, string> = {};
  if (auth) {
    headers['Authorization'] = auth;
  } else {
    const chkToken = getCheckoutTokenForPayment(paymentId);
    if (chkToken) headers['X-Checkout-Token'] = chkToken;
  }
  const res = await fetch(endpoint, {
    method: 'GET',
    headers,
  });
  const json = await parseJsonSafely<PaymentResponse>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Failed to fetch payment status (HTTP ${res.status})`);
  }
  return normalizePayment(json.data);
}

export async function createRefund(
  paymentId: string,
  amountPaise: number,
  reason: string = 'CUSTOMER_REQUEST',
  idempotencyKey?: string,
  apiKey?: string
): Promise<RefundResponse> {
  const key = idempotencyKey || `ref_${paymentId}_${Date.now()}`;
  const res = await fetch(`${BASE_URL}/api/v1/payments/${paymentId}/refunds`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Authorization': getAuthHeader(apiKey),
      'Idempotency-Key': key,
    },
    body: JSON.stringify({
      amount: amountPaise,
      reason,
    }),
  });
  const json: ApiResponse<RefundResponse> = await res.json();
  if (!res.ok || !json.success || !json.data) {
    throw new Error(json.error?.message || 'Failed to submit refund');
  }
  return json.data;
}

export async function getRefunds(paymentId: string, apiKey?: string): Promise<RefundResponse[]> {
  const res = await fetch(`${BASE_URL}/api/v1/payments/${paymentId}/refunds`, {
    method: 'GET',
    headers: {
      'Authorization': getAuthHeader(apiKey),
    },
  });
  const json: ApiResponse<RefundResponse[]> = await res.json();
  if (!res.ok || !json.success || !json.data) {
    throw new Error(json.error?.message || 'Failed to fetch refund history');
  }
  return json.data;
}

export async function searchAnalyticsPayments(
  query?: string,
  merchantId?: string,
  status?: string,
  apiKey?: string
): Promise<any[]> {
  const params = new URLSearchParams();
  if (query) params.append('query', query);
  if (merchantId) params.append('merchantId', merchantId);
  if (status) params.append('status', status);

  const res = await fetch(`${BASE_URL}/api/v1/analytics/payments/search?${params.toString()}`, {
    method: 'GET',
    headers: {
      'Authorization': getAuthHeader(apiKey),
    },
  });
  const json: ApiResponse<any[]> = await res.json();
  if (!res.ok || !json.success) {
    return [];
  }
  return json.data || [];
}

export async function getNetbankingBanks(): Promise<Record<string, string>> {
  try {
    const res = await fetch(`${BASE_URL}/api/v1/payment-methods/netbanking`);
    const json = await res.json();
    if (res.ok && json.success && json.data) {
      return json.data;
    }
  } catch (err) {
    console.warn('Backend netbanking API fallback:', err);
  }

  return {
    "SBIN": "State Bank of India",
    "HDFC": "HDFC Bank",
    "ICIC": "ICICI Bank",
    "UTIB": "Axis Bank",
    "KKBK": "Kotak Mahindra Bank",
    "BARB_R": "Bank of Baroda",
    "CNRB": "Canara Bank",
    "PUNB_R": "Punjab National Bank",
    "UBIN": "Union Bank of India",
    "BKID": "Bank of India",
    "IDIB": "Indian Bank",
    "CBIN": "Central Bank of India",
    "IOBA": "Indian Overseas Bank",
    "MAHB": "Bank of Maharashtra",
    "PSIB": "Punjab & Sind Bank",
    "UCBA": "UCO Bank",
    "INDB": "IndusInd Bank",
    "IDFB": "IDFC FIRST Bank",
    "YESB": "Yes Bank",
    "FDRL": "Federal Bank",
    "RATN": "RBL Bank",
    "SIBL": "South Indian Bank",
    "KVBL": "Karur Vysya Bank",
    "CIUB": "City Union Bank",
    "KARB": "Karnataka Bank",
    "TMBL": "Tamilnad Mercantile Bank",
    "JAKA": "Jammu & Kashmir Bank",
    "BDBL": "Bandhan Bank",
    "DCBL": "DCB Bank",
    "DLXB": "Dhanlaxmi Bank",
    "IBKL": "IDBI Bank",
    "CSBK": "CSB Bank",
    "NTBL": "Nainital Bank",
    "AUBL": "AU Small Finance Bank",
    "ESFB": "Equitas Small Finance Bank",
    "UJJN": "Ujjivan Small Finance Bank",
    "JSFB": "Jana Small Finance Bank",
    "CSFB": "Capital Small Finance Bank",
    "FCSB": "Fincare Small Finance Bank",
    "SSFB": "Suryoday Small Finance Bank",
    "USFB": "Utkarsh Small Finance Bank",
    "SHIV": "Shivalik Small Finance Bank",
    "UNTY": "Unity Small Finance Bank",
    "AIRP": "Airtel Payments Bank",
    "IPPB": "India Post Payments Bank",
    "PYTM": "Paytm Payments Bank",
    "FINO": "Fino Payments Bank",
    "NSDL": "NSDL Payments Bank",
    "JIOB": "Jio Payments Bank",
    "DBSS": "DBS Bank India",
    "DEUT": "Deutsche Bank",
    "SCBL": "Standard Chartered Bank",
    "HSBC": "HSBC Bank India",
    "CITI": "Citibank India",
    "BARC": "Barclays Bank",
    "BOFA": "Bank of America",
    "SBM": "State Bank of Mauritius",
  };
}

export interface CustomerProfile {
  id: string;
  name?: string | null;
  email: string;
  authProvider: string;
  emailVerified: boolean;
  profilePictureUrl?: string | null;
  role: string;
}

export interface CustomerAuthResponse {
  token: string;
  tokenType: string;
  role: string;
  customer: CustomerProfile;
}

export async function fetchGoogleAuthNonce(): Promise<string | undefined> {
  try {
    const res = await fetch(`${BASE_URL}/api/v1/auth/google/nonce`, {
      method: 'GET',
    });
    const json = await parseJsonSafely<{ nonce?: string }>(res);
    if (res.ok && json?.success && json.data?.nonce) {
      return json.data.nonce;
    }
  } catch {
    // Nonce endpoint unavailable -> proceed without server nonce
  }
  return undefined;
}

export async function loginCustomerWithGoogle(credential: string, nonce?: string): Promise<CustomerAuthResponse> {
  const payload: Record<string, string> = { credential };
  if (nonce) {
    payload.nonce = nonce;
  }
  const res = await fetch(`${BASE_URL}/api/v1/auth/google`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
  });
  const json = await parseJsonSafely<CustomerAuthResponse>(res);
  if (!res.ok || !json?.success || !json.data?.token) {
    throw new Error(json?.error?.message || `Google Sign-In failed (HTTP ${res.status})`);
  }
  return json.data;
}

export async function loginCustomerWithPassword(email: string, password: string): Promise<CustomerAuthResponse> {
  const res = await fetch(`${BASE_URL}/api/v1/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ email, password }),
  });
  const json = await parseJsonSafely<CustomerAuthResponse>(res);
  if (!res.ok || !json?.success || !json.data?.token) {
    throw new Error(json?.error?.message || `Sign in failed (HTTP ${res.status})`);
  }
  return json.data;
}

export async function registerCustomerWithPassword(name: string, email: string, password: string): Promise<CustomerAuthResponse> {
  const res = await fetch(`${BASE_URL}/api/v1/auth/register`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ name, email, password }),
  });
  const json = await parseJsonSafely<CustomerAuthResponse>(res);
  if (!res.ok || !json?.success || !json.data?.token) {
    throw new Error(json?.error?.message || `Registration failed (HTTP ${res.status})`);
  }
  return json.data;
}

export async function fetchCurrentCustomer(token: string): Promise<CustomerProfile> {
  const res = await fetch(`${BASE_URL}/api/v1/auth/me`, {
    method: 'GET',
    headers: {
      Authorization: `Bearer ${token}`,
    },
  });
  const json = await parseJsonSafely<CustomerProfile>(res);
  if (!res.ok || !json?.success || !json.data) {
    throw new Error(json?.error?.message || `Session expired (HTTP ${res.status})`);
  }
  return json.data;
}
