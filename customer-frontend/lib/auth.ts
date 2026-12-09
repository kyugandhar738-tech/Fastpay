export interface CustomerSessionProfile {
  id: string;
  name?: string | null;
  email: string;
  authProvider: 'GOOGLE' | 'LOCAL' | string;
  emailVerified: boolean;
  profilePictureUrl?: string | null;
  role: string;
}

const CUSTOMER_TOKEN_STORAGE = 'fastpay_customer_token';
const CUSTOMER_PROFILE_STORAGE = 'fastpay_customer_profile';
const MERCHANT_KEY_STORAGE = 'fastpay_merchant_key';

export function getCustomerToken(): string | null {
  if (typeof window !== 'undefined') {
    return sessionStorage.getItem(CUSTOMER_TOKEN_STORAGE);
  }
  return null;
}

export function getCustomerProfile(): CustomerSessionProfile | null {
  if (typeof window === 'undefined') return null;
  const raw = sessionStorage.getItem(CUSTOMER_PROFILE_STORAGE);
  if (!raw) return null;
  try {
    return JSON.parse(raw) as CustomerSessionProfile;
  } catch {
    return null;
  }
}

export function setCustomerSession(token: string, customer: CustomerSessionProfile): void {
  if (typeof window !== 'undefined') {
    sessionStorage.setItem(CUSTOMER_TOKEN_STORAGE, token);
    sessionStorage.setItem(CUSTOMER_PROFILE_STORAGE, JSON.stringify(customer));
  }
}

export function logoutCustomer(): void {
  if (typeof window !== 'undefined') {
    sessionStorage.removeItem(CUSTOMER_TOKEN_STORAGE);
    sessionStorage.removeItem(CUSTOMER_PROFILE_STORAGE);
  }
}

export function getMerchantKey(): string | null {
  if (typeof window !== 'undefined') {
    const key = sessionStorage.getItem(MERCHANT_KEY_STORAGE);
    if (key) return key;
  }
  return null;
}

export function setMerchantKey(key: string): void {
  if (typeof window !== 'undefined') {
    sessionStorage.setItem(MERCHANT_KEY_STORAGE, key);
  }
}

export function logoutMerchant(): void {
  if (typeof window !== 'undefined') {
    sessionStorage.removeItem(MERCHANT_KEY_STORAGE);
  }
}
