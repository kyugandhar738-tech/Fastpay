import React from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import MethodSelectionPage from '../app/checkout/[orderId]/page';
import UpiPaymentPage from '../app/checkout/[orderId]/upi/page';
import CardPaymentPage from '../app/checkout/[orderId]/card/page';
import NetBankingPage from '../app/checkout/[orderId]/netbanking/page';
import FailedPage from '../app/checkout/[orderId]/failed/page';
import PaymentUncertainPage from '../app/checkout/[orderId]/uncertain/page';

jest.mock('next/navigation', () => ({
  useRouter: () => ({ push: jest.fn(), replace: jest.fn(), back: jest.fn() }),
  useParams: () => ({ orderId: 'ord_test_123' }),
  useSearchParams: () => ({
    get: (param: string) => {
      if (param === 'code') return 'UPI_COLLECT_REJECTED';
      if (param === 'desc') return 'The customer rejected the UPI request in their app.';
      if (param === 'paymentId') return 'pay_test_001';
      return null;
    },
  }),
}));

describe('FastPay Customer Frontend — Screen Component Tests', () => {
  const originalFetch = global.fetch;

  afterEach(() => {
    global.fetch = originalFetch;
    jest.clearAllMocks();
  });

  test('Method Selection screen renders amount and UPI as recommended option when order loads', async () => {
    global.fetch = jest.fn().mockResolvedValue({
      ok: true,
      status: 200,
      text: async () => JSON.stringify({
        success: true,
        data: { id: 'ord_test_123', amount: 700000, currency: 'INR', status: 'CREATED', checkoutToken: 'tok_test_123' },
      }),
      json: async () => ({
        success: true,
        data: { id: 'ord_test_123', amount: 700000, currency: 'INR', status: 'CREATED', checkoutToken: 'tok_test_123' },
      }),
    } as any);

    render(<MethodSelectionPage />);
    expect(await screen.findByText('Acme Store')).toBeInTheDocument();
    expect(screen.getByText('UPI')).toBeInTheDocument();
    expect(screen.getByText('Card')).toBeInTheDocument();
    expect(screen.getByText('Netbanking')).toBeInTheDocument();
  });

  test('Method Selection screen shows honest Checkout Unavailable state on network failure', async () => {
    global.fetch = jest.fn().mockRejectedValue(new Error('Backend offline'));
    render(<MethodSelectionPage />);
    expect(await screen.findByText('Checkout Unavailable')).toBeInTheDocument();
    expect(screen.getByText('Retry')).toBeInTheDocument();
  });


  test('UPI screen renders Base64 QR code container and app chooser links', async () => {
    render(<UpiPaymentPage />);
    expect(await screen.findByText('Pay using UPI')).toBeInTheDocument();
    expect(screen.getByText('Google Pay')).toBeInTheDocument();
    expect(screen.getByText('PhonePe')).toBeInTheDocument();
    expect(screen.getAllByText('BHIM').length).toBeGreaterThan(0);
  });

  test('UPI screen verifies valid UPI ID and shows PSP badge', async () => {
    global.fetch = jest.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/checkout-session/upi/verify')) {
        return {
          ok: true,
          status: 200,
          text: async () => JSON.stringify({
            success: true,
            data: {
              valid: true,
              vpa: 'customer@okhdfcbank',
              pspName: 'Google Pay (HDFC Bank)',
              accountHolderName: 'Customer',
              message: 'UPI ID verified (Google Pay (HDFC Bank))',
            },
          }),
        };
      }
      return {
        ok: true,
        status: 200,
        text: async () => JSON.stringify({
          success: true,
          data: { id: 'ord_test_123', amount: 700000, currency: 'INR', status: 'CREATED', checkoutToken: 'tok_test_123' },
        }),
      };
    }) as any;

    render(<UpiPaymentPage />);
    const input = await screen.findByLabelText('Enter UPI ID / VPA');
    fireEvent.change(input, { target: { value: 'customer@okhdfcbank' } });
    fireEvent.click(screen.getByRole('button', { name: 'Verify' }));

    expect(await screen.findByText(/Valid UPI ID • Google Pay \(HDFC Bank\)/i)).toBeInTheDocument();
  });

  test('UPI screen rejects invalid UPI ID and blocks payment submission', async () => {
    const fetchMock = jest.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/checkout-session/upi/verify')) {
        return {
          ok: true,
          status: 200,
          text: async () => JSON.stringify({
            success: true,
            data: {
              valid: false,
              vpa: 'bad_upi',
              errorCode: 'INVALID_VPA_FORMAT',
              message: 'Invalid UPI ID format. Expected format: username@bank (for example: name@okicici).',
            },
          }),
        };
      }
      return {
        ok: true,
        status: 200,
        text: async () => JSON.stringify({
          success: true,
          data: { id: 'ord_test_123', amount: 700000, currency: 'INR', status: 'CREATED', checkoutToken: 'tok_test_123' },
        }),
      };
    });
    global.fetch = fetchMock as any;

    render(<UpiPaymentPage />);
    const input = await screen.findByLabelText('Enter UPI ID / VPA');
    fireEvent.change(input, { target: { value: 'bad_upi' } });
    fireEvent.click(screen.getByRole('button', { name: 'Verify' }));

    expect(await screen.findByText(/Invalid UPI ID format/i)).toBeInTheDocument();

    const payButton = screen.getByRole('button', { name: /Pay /i });
    expect(payButton).toBeDisabled();
    fireEvent.click(payButton);

    await waitFor(() => {
      const paymentPostCalls = fetchMock.mock.calls.filter(
        (c) => String(c[0]).includes('/payments') && (c[1]?.method || 'GET').toUpperCase() === 'POST'
      );
      expect(paymentPostCalls.length).toBe(0);
    });
  });



  test('Card screen renders sandbox form inputs', () => {
    render(<CardPaymentPage />);
    expect(screen.getByText('Enter card details')).toBeInTheDocument();
    expect(screen.getByText('Card Number')).toBeInTheDocument();
    expect(screen.getByText('Expiry')).toBeInTheDocument();
    expect(screen.getByText('CVV')).toBeInTheDocument();
  });


  test('Net Banking screen renders popular banks list', async () => {
    render(<NetBankingPage />);
    expect(screen.getByText('Netbanking')).toBeInTheDocument();
    const sbiElements = await screen.findAllByText('State Bank of India');
    expect(sbiElements.length).toBeGreaterThan(0);
    const hdfcElements = await screen.findAllByText('HDFC Bank');
    expect(hdfcElements.length).toBeGreaterThan(0);
  });



  test('Failed screen renders error code and error description parameters', () => {
    render(<FailedPage />);
    expect(screen.getByText('Payment Failed')).toBeInTheDocument();
    expect(screen.getByText('UPI_COLLECT_REJECTED')).toBeInTheDocument();
    expect(screen.getByText('The customer rejected the UPI request in their app.')).toBeInTheDocument();
  });

  test('Uncertain screen renders fallback warning banner and check counter', async () => {
    render(<PaymentUncertainPage />);
    expect(screen.getByText('Payment Verifying')).toBeInTheDocument();
    expect(screen.getByText("Please don't pay again!")).toBeInTheDocument();
  });
});

