import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import LoginPage from '../app/login/page';
import OnboardingPage from '../app/onboarding/page';
import ProfilePage from '../app/profile/page';

const mockPush = jest.fn();

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, replace: jest.fn(), back: jest.fn() }),
}));

function mockResponse(status: number, body: unknown): Response {
  const payload = JSON.stringify(body);
  return {
    ok: status >= 200 && status < 300,
    status,
    text: async () => payload,
    json: async () => body,
  } as Response;
}

describe('Merchant Google Sign-In & Sign-Up SSO', () => {
  const originalFetch = global.fetch;
  const originalClientId = process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID;
  const originalGoogle = (window as any).google;

  let capturedCallback: ((resp: { credential?: string }) => Promise<void> | void) | null = null;
  let capturedInitConfig: any = null;
  let capturedRenderOptions: any = null;

  beforeEach(() => {
    jest.clearAllMocks();
    sessionStorage.clear();
    capturedCallback = null;
    capturedInitConfig = null;
    capturedRenderOptions = null;

    process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID =
      '877251900771-testclientid.apps.googleusercontent.com';

    (window as any).google = {
      accounts: {
        id: {
          initialize: jest.fn((cfg: any) => {
            capturedInitConfig = cfg;
            capturedCallback = cfg.callback;
          }),
          renderButton: jest.fn((el: HTMLElement, opts: any) => {
            capturedRenderOptions = opts;
            const btn = document.createElement('button');
            btn.type = 'button';
            btn.textContent = opts?.text === 'signup_with' ? 'Sign up with Google' : 'Continue with Google';
            btn.onclick = () => capturedCallback?.({ credential: 'mock-google-id-token' });
            el.appendChild(btn);
          }),
        },
      },
    };
  });

  afterEach(() => {
    global.fetch = originalFetch;
    process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID = originalClientId;
    (window as any).google = originalGoogle;
  });

  it('initializes Google Sign-In on login page, exchanges token for FastPay JWT, and navigates to /dashboard', async () => {
    global.fetch = jest.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.endsWith('/api/v1/merchant/google/nonce')) {
        return mockResponse(200, { success: true, data: { nonce: 'fpn_login_nonce' } });
      }
      if (url.endsWith('/api/v1/merchant/google')) {
        return mockResponse(200, {
          success: true,
          data: {
            token: 'fastpay-jwt-login',
            merchantId: 'merch-123',
            newAccount: false,
            user: { id: 'u1', email: 'owner@acme.in', name: 'Asha Rao', role: 'OWNER' },
          },
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    }) as jest.Mock;

    render(<LoginPage />);

    const googleBtn = await screen.findByRole('button', { name: 'Continue with Google' });
    expect(capturedInitConfig?.client_id).toBe('877251900771-testclientid.apps.googleusercontent.com');
    expect(capturedInitConfig?.nonce).toBe('fpn_login_nonce');
    expect(capturedRenderOptions?.text).toBe('continue_with');

    fireEvent.click(googleBtn);

    await waitFor(() => {
      expect(sessionStorage.getItem('fastpay_merchant_key')).toBe('fastpay-jwt-login');
      expect(mockPush).toHaveBeenCalledWith('/dashboard');
    });
  });

  it('renders Google Sign-Up button on onboarding page and signs up merchant cleanly', async () => {
    global.fetch = jest.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.endsWith('/api/v1/merchant/google/nonce')) {
        return mockResponse(200, { success: true, data: { nonce: 'fpn_signup_nonce' } });
      }
      if (url.endsWith('/api/v1/merchant/google')) {
        return mockResponse(200, {
          success: true,
          data: {
            token: 'fastpay-jwt-signup',
            merchantId: 'merch-new',
            newAccount: true,
            user: { id: 'u2', email: 'new@merchant.in', name: 'Vikram Singh', role: 'OWNER' },
          },
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    }) as jest.Mock;

    render(<OnboardingPage />);

    const signupBtn = await screen.findByRole('button', { name: 'Sign up with Google' });
    expect(capturedRenderOptions?.text).toBe('signup_with');
    expect(capturedInitConfig?.nonce).toBe('fpn_signup_nonce');

    fireEvent.click(signupBtn);

    await waitFor(() => {
      expect(sessionStorage.getItem('fastpay_merchant_key')).toBe('fastpay-jwt-signup');
      expect(mockPush).toHaveBeenCalledWith('/dashboard');
    });
  });

  it('displays conflict error message when backend rejects silent auto-linking (409)', async () => {
    global.fetch = jest.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.endsWith('/api/v1/merchant/google/nonce')) {
        return mockResponse(200, { success: true, data: { nonce: 'fpn_conflict_nonce' } });
      }
      if (url.endsWith('/api/v1/merchant/google')) {
        return mockResponse(409, {
          success: false,
          error: {
            code: 'ACCOUNT_LINKING_REQUIRED',
            message:
              'An existing merchant account already uses owner@acme.in. Please sign in with your registered email and password.',
          },
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    }) as jest.Mock;

    render(<LoginPage />);

    const googleBtn = await screen.findByRole('button', { name: 'Continue with Google' });
    fireEvent.click(googleBtn);

    await waitFor(() => {
      expect(
        screen.getAllByText(/An existing merchant account already uses owner@acme\.in/i).length
      ).toBeGreaterThan(0);
    });
    expect(sessionStorage.getItem('fastpay_merchant_key')).toBeNull();
    expect(mockPush).not.toHaveBeenCalled();
  });

  it('shows configuration notice when NEXT_PUBLIC_GOOGLE_CLIENT_ID is missing', () => {
    process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID = '';
    render(<LoginPage />);
    expect(screen.getByTestId('google-sso-unconfigured')).toBeInTheDocument();
  });

  it('allows a Google-authenticated merchant without a password to set an initial password in Profile', async () => {
    sessionStorage.setItem('fastpay_merchant_key', 'jwt-google-merchant');
    global.fetch = jest.fn(async (input: RequestInfo | URL) => {
      const url = typeof input === 'string' ? input : input.toString();
      if (url.endsWith('/api/v1/merchant/profile')) {
        return mockResponse(200, {
          success: true,
          data: {
            userId: 'u-google',
            merchantId: 'm-google',
            name: 'Meera Nair',
            firstName: 'Meera',
            lastName: 'Nair',
            initials: 'MN',
            email: 'meera@google.test',
            phone: '',
            businessName: 'Meera Store',
            role: 'OWNER',
            jobTitle: 'Owner',
            twoFactorEnabled: false,
            hasPassword: false,
            authProvider: 'GOOGLE',
            passwordUpdatedAt: null,
            sessions: [],
          },
        });
      }
      if (url.endsWith('/api/v1/merchant/profile/change-password')) {
        return mockResponse(200, {
          success: true,
          data: {
            message: 'Password updated successfully',
            passwordUpdatedAt: new Date().toISOString(),
          },
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    }) as jest.Mock;

    render(<ProfilePage />);

    const setPwdBtn = await screen.findByRole('button', { name: 'Set Password' });
    fireEvent.click(setPwdBtn);

    expect(screen.queryByLabelText(/Current Password/i)).not.toBeInTheDocument();
    fireEvent.change(screen.getByLabelText(/^New Password \*/i), {
      target: { value: 'NewStrongPass99!' },
    });
    fireEvent.change(screen.getByLabelText(/^Confirm New Password \*/i), {
      target: { value: 'NewStrongPass99!' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'Update Password' }));

    await waitFor(() => {
      expect(screen.getByText('Password updated successfully')).toBeInTheDocument();
    });
  });
});
