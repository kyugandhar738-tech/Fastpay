import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import CustomerLoginPage from '../app/login/page';

const mockPush = jest.fn();
let mockRedirectParam: string | null = null;

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, replace: jest.fn(), back: jest.fn() }),
  useSearchParams: () => ({
    get: (key: string) => (key === 'redirect' ? mockRedirectParam : null),
  }),
}));

describe('Customer Portal — Continue with Google & Email Authentication', () => {
  const originalFetch = global.fetch;
  const originalClientId = process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID;

  beforeEach(() => {
    mockPush.mockClear();
    mockRedirectParam = null;
    sessionStorage.clear();
    delete (window as any).google;
  });

  afterEach(() => {
    global.fetch = originalFetch;
    process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID = originalClientId;
    jest.clearAllMocks();
  });

  test('renders Continue with Google alongside email/password sign-in and authenticates via Google callback', async () => {
    process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID = 'test-client-id.apps.googleusercontent.com';
    mockRedirectParam = '/checkout/ord_abc_123';

    let capturedCallback: ((resp: { credential?: string }) => void) | null = null;
    (window as any).google = {
      accounts: {
        id: {
          initialize: (cfg: any) => {
            capturedCallback = cfg.callback;
          },
          renderButton: (el: HTMLElement) => {
            el.innerHTML = '<button type="button">Google Rendered</button>';
          },
          prompt: jest.fn(),
        },
      },
    };

    const fetchMock = jest.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/auth/google/nonce')) {
        return {
          ok: true,
          status: 200,
          text: async () => JSON.stringify({ success: true, data: { nonce: 'fpn_test_nonce_123' } }),
        };
      }
      return {
        ok: true,
        status: 200,
        text: async () =>
          JSON.stringify({
            success: true,
            data: {
              token: 'fastpay.customer.jwt',
              tokenType: 'Bearer',
              role: 'CUSTOMER',
              customer: {
                id: 'cust-001',
                name: 'Priya Patel',
                email: 'priya@gmail.com',
                authProvider: 'GOOGLE',
                emailVerified: true,
                role: 'CUSTOMER',
              },
            },
          }),
      };
    });
    global.fetch = fetchMock as any;

    render(<CustomerLoginPage />);

    expect(screen.getByText('Sign in to FastPay')).toBeInTheDocument();
    expect(screen.getByLabelText('Email Address')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toBeInTheDocument();

    await waitFor(() => expect(capturedCallback).not.toBeNull());
    capturedCallback!({ credential: 'mock-google-id-token' });

    await waitFor(() => {
      expect(fetchMock).toHaveBeenCalledWith(
        expect.stringContaining('/api/v1/auth/google'),
        expect.objectContaining({
          method: 'POST',
          body: JSON.stringify({ credential: 'mock-google-id-token', nonce: 'fpn_test_nonce_123' }),
        })
      );
      expect(sessionStorage.getItem('fastpay_customer_token')).toBe('fastpay.customer.jwt');
      expect(mockPush).toHaveBeenCalledWith('/checkout/ord_abc_123');
    });
  });

  test('handles cancelled Google login and backend conflict error gracefully', async () => {
    process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID = 'test-client-id.apps.googleusercontent.com';
    let capturedCallback: ((resp: { credential?: string }) => void) | null = null;
    (window as any).google = {
      accounts: {
        id: {
          initialize: (cfg: any) => {
            capturedCallback = cfg.callback;
          },
          renderButton: () => {},
          prompt: jest.fn(),
        },
      },
    };

    render(<CustomerLoginPage />);
    await waitFor(() => expect(capturedCallback).not.toBeNull());

    // Cancelled / empty credential
    capturedCallback!({});
    expect(await screen.findByRole('alert')).toHaveTextContent(/cancelled/i);
    expect(mockPush).not.toHaveBeenCalled();

    // Backend 409 conflict
    global.fetch = jest.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/auth/google/nonce')) {
        return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: { nonce: 'fpn_conflict_nonce' } }) };
      }
      return {
        ok: false,
        status: 409,
        text: async () =>
          JSON.stringify({
            success: false,
            error: {
              code: 'ACCOUNT_LINKING_REQUIRED',
              message: 'An account with this email already exists using password sign-in.',
            },
          }),
      };
    }) as any;

    capturedCallback!({ credential: 'collision-token' });
    expect(await screen.findByRole('alert')).toHaveTextContent(/already exists using password sign-in/i);
  });

  test('preserves email/password login flow', async () => {
    const fetchMock = jest.fn().mockResolvedValue({
      ok: true,
      status: 200,
      text: async () =>
        JSON.stringify({
          success: true,
          data: {
            token: 'fastpay.local.jwt',
            tokenType: 'Bearer',
            role: 'CUSTOMER',
            customer: {
              id: 'cust-002',
              name: 'Local User',
              email: 'local@example.com',
              authProvider: 'LOCAL',
              emailVerified: false,
              role: 'CUSTOMER',
            },
          },
        }),
    });
    global.fetch = fetchMock as any;

    render(<CustomerLoginPage />);
    fireEvent.change(screen.getByLabelText('Email Address'), { target: { value: 'local@example.com' } });
    fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'Password123!' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in with Email' }));

    await waitFor(() => {
      expect(fetchMock).toHaveBeenCalledWith(
        expect.stringContaining('/api/v1/auth/login'),
        expect.objectContaining({
          method: 'POST',
          body: JSON.stringify({ email: 'local@example.com', password: 'Password123!' }),
        })
      );
      expect(sessionStorage.getItem('fastpay_customer_token')).toBe('fastpay.local.jwt');
      expect(mockPush).toHaveBeenCalledWith('/account');
    });
  });
});
