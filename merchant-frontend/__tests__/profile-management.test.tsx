import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import ProfilePage from '../app/profile/page';
import EditProfilePage from '../app/profile/edit/page';

const mockPush = jest.fn();

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: mockPush, replace: jest.fn(), back: jest.fn() }),
}));

describe('Merchant Profile & Edit Profile Pages', () => {
  const originalFetch = global.fetch;

  const sampleProfile = {
    userId: 'user-1',
    merchantId: 'merch-1',
    name: 'Rohan Verma',
    firstName: 'Rohan',
    lastName: 'Verma',
    initials: 'RV',
    email: 'rohan@nimbus.test',
    phone: '+91 98111 22333',
    businessName: 'Nimbus Commerce',
    role: 'OWNER',
    jobTitle: 'Founder',
    twoFactorEnabled: true,
    passwordUpdatedAt: new Date().toISOString(),
    sessions: [
      {
        id: 'sess-current',
        deviceName: 'Windows Desktop',
        userAgent: 'Chrome 120',
        ipAddress: '127.0.0.1',
        lastActiveAt: new Date().toISOString(),
        current: true,
      },
      {
        id: 'sess-mobile',
        deviceName: 'iPhone Safari',
        userAgent: 'iPhone OS 17',
        ipAddress: '10.0.0.5',
        lastActiveAt: new Date(Date.now() - 3600000).toISOString(),
        current: false,
      },
    ],
  };

  beforeEach(() => {
    mockPush.mockClear();
    sessionStorage.setItem('fastpay_merchant_key', 'jwt.merchant.token');
  });

  afterEach(() => {
    global.fetch = originalFetch;
    sessionStorage.clear();
    jest.clearAllMocks();
  });

  test('Profile page loads dynamic data and executes password change, 2FA toggle, session revoke, logout, and delete', async () => {
    const fetchMock = jest.fn().mockImplementation(async (url: string, opts?: RequestInit) => {
      const target = String(url);
      const method = (opts?.method || 'GET').toUpperCase();

      if (target.endsWith('/api/v1/merchant/profile') && method === 'GET') {
        return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: sampleProfile }) };
      }
      if (target.endsWith('/api/v1/merchant/profile/change-password') && method === 'POST') {
        return {
          ok: true,
          status: 200,
          text: async () => JSON.stringify({
            success: true,
            data: { message: 'Password updated successfully', passwordUpdatedAt: new Date().toISOString() },
          }),
        };
      }
      if (target.endsWith('/api/v1/merchant/profile/2fa') && method === 'POST') {
        return {
          ok: true,
          status: 200,
          text: async () => JSON.stringify({
            success: true,
            data: { twoFactorEnabled: false, message: 'Two-factor authentication disabled' },
          }),
        };
      }
      if (target.endsWith('/api/v1/merchant/profile/sessions/sess-mobile') && method === 'DELETE') {
        return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: { revokedSessionId: 'sess-mobile' } }) };
      }
      if (target.endsWith('/api/v1/merchant/logout') && method === 'POST') {
        return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: { loggedOut: true } }) };
      }
      if (target.endsWith('/api/v1/merchant/profile') && method === 'DELETE') {
        return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: { deleted: true } }) };
      }
      return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: {} }) };
    });
    global.fetch = fetchMock as any;

    render(<ProfilePage />);

    expect(await screen.findByText('Rohan Verma')).toBeInTheDocument();
    expect(screen.getByText('rohan@nimbus.test')).toBeInTheDocument();
    expect(screen.getByText('Nimbus Commerce')).toBeInTheDocument();
    expect(screen.getByText('ENABLED')).toBeInTheDocument();

    // Edit Profile button navigates to /profile/edit
    fireEvent.click(screen.getByRole('button', { name: 'Edit Profile' }));
    expect(mockPush).toHaveBeenCalledWith('/profile/edit');

    // Change Password works
    fireEvent.click(screen.getByRole('button', { name: 'Change Password' }));
    fireEvent.change(screen.getByLabelText(/Current Password/i), { target: { value: 'OldPass2026!' } });
    fireEvent.change(screen.getByLabelText(/^New Password/i), { target: { value: 'NewPass2026!' } });
    fireEvent.change(screen.getByLabelText(/Confirm New Password/i), { target: { value: 'NewPass2026!' } });
    fireEvent.click(screen.getByRole('button', { name: 'Update Password' }));

    expect(await screen.findByText('Password updated successfully')).toBeInTheDocument();

    // Toggle 2FA works
    fireEvent.click(screen.getByRole('button', { name: 'Disable 2FA' }));
    expect(await screen.findByText('DISABLED')).toBeInTheDocument();

    // Revoke single non-current session works
    fireEvent.click(screen.getByLabelText('Revoke session iPhone Safari'));
    await waitFor(() => expect(screen.queryByText('iPhone Safari')).not.toBeInTheDocument());

    // Delete account flow calls DELETE /api/v1/merchant/profile
    fireEvent.click(screen.getByRole('button', { name: 'Delete Account' }));
    const pwdInputs = screen.getAllByLabelText(/Current Password/i);
    fireEvent.change(pwdInputs[pwdInputs.length - 1], { target: { value: 'NewPass2026!' } });
    fireEvent.change(screen.getByLabelText(/Type DELETE to confirm/i), { target: { value: 'DELETE' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm Permanent Delete' }));

    await waitFor(() => {
      const delCall = fetchMock.mock.calls.find(
        (c) => String(c[0]).endsWith('/api/v1/merchant/profile') && (c[1]?.method || '').toUpperCase() === 'DELETE'
      );
      expect(delCall).toBeDefined();
    });
  });

  test('Edit Profile page loads real fields and submits updated name to backend', async () => {
    const fetchMock = jest.fn().mockImplementation(async (url: string, opts?: RequestInit) => {
      const method = (opts?.method || 'GET').toUpperCase();
      if (method === 'GET') {
        return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: sampleProfile }) };
      }
      return { ok: true, status: 200, text: async () => JSON.stringify({ success: true, data: { ...sampleProfile, name: 'Ananya Rao' } }) };
    });
    global.fetch = fetchMock as any;

    render(<EditProfilePage />);
    const firstInput = (await screen.findByLabelText(/First Name/i)) as HTMLInputElement;
    const lastInput = screen.getByLabelText(/Last Name/i) as HTMLInputElement;
    expect(firstInput.value).toBe('Rohan');
    expect(lastInput.value).toBe('Verma');

    fireEvent.change(firstInput, { target: { value: 'Ananya' } });
    fireEvent.change(lastInput, { target: { value: 'Rao' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save Changes' }));

    await waitFor(() => {
      const putCall = fetchMock.mock.calls.find(
        (c) => String(c[0]).endsWith('/api/v1/merchant/profile') && (c[1]?.method || '').toUpperCase() === 'PUT'
      );
      expect(putCall).toBeDefined();
      expect(JSON.parse(String(putCall![1]!.body))).toMatchObject({ name: 'Ananya Rao' });
    });
  });
});
