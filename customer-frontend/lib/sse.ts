import { PaymentResponse, getCheckoutTokenForPayment, getPayment, normalizePayment } from './api';

export interface SseOptions {
  paymentId: string;
  onUpdate: (payment: PaymentResponse) => void;
  onTimeoutOrError: (errorReason?: string) => void;
  timeoutMs?: number;
}

const BASE_URL = process.env.NEXT_PUBLIC_API_URL || 'http://localhost:8080';

export class PaymentSseClient {
  private eventSource: EventSource | null = null;
  private timeoutTimer: ReturnType<typeof setTimeout> | null = null;
  private pollTimer: ReturnType<typeof setInterval> | null = null;
  private isTerminalReached: boolean = false;

  constructor(private options: SseOptions) {}

  public connect(): void {
    const { paymentId, onUpdate, onTimeoutOrError, timeoutMs = 300000 } = this.options;

    if (!paymentId) {
      return;
    }

    const syncStatus = () => {
      if (this.isTerminalReached) return;
      getPayment(paymentId)
        .then((payment) => {
          if (payment && !this.isTerminalReached) {
            onUpdate(payment);
            if (payment.status === 'SUCCESS' || payment.status === 'FAILED') {
              this.isTerminalReached = true;
              this.close();
            }
          }
        })
        .catch((err) => {
          console.warn('Payment status sync warning:', err);
        });
    };

    // 1. Initial State Sync on Connect + resilient 4s polling fallback
    syncStatus();
    this.pollTimer = setInterval(syncStatus, 4000);

    // 2. Setup 5-minute timeout timer (300,000 ms)
    this.timeoutTimer = setTimeout(() => {
      if (!this.isTerminalReached) {
        console.warn(`SSE stream timeout reached (${timeoutMs}ms) without terminal status`);
        this.close();
        onTimeoutOrError('Payment session timeout after 5 minutes');
      }
    }, timeoutMs);

    // 3. Establish SSE EventSource Connection with resilient reconnect
    try {
      const chkToken = getCheckoutTokenForPayment(paymentId);
      const tokenQuery = chkToken ? `?checkoutToken=${encodeURIComponent(chkToken)}` : '';
      const url = `${BASE_URL}/api/v1/payments/${paymentId}/stream${tokenQuery}`;
      this.eventSource = new EventSource(url);

      this.eventSource.onmessage = (event) => {
        this.handleRawData(event.data);
      };

      this.eventSource.addEventListener('payment-status', (event: any) => {
        this.handleRawData(event.data);
      });

      this.eventSource.onerror = (err) => {
        console.warn('SSE EventSource temporary connection pause (reconnecting...):', err);
      };
    } catch (err: any) {
      console.error('Failed to create EventSource:', err);
    }
  }

  private handleRawData(rawData: string): void {
    try {
      const parsed = typeof rawData === 'string' ? JSON.parse(rawData) : rawData;
      const data: PaymentResponse = normalizePayment(parsed);
      if (data && data.status && !this.isTerminalReached) {
        this.options.onUpdate(data);
        if (data.status === 'SUCCESS' || data.status === 'FAILED') {
          this.isTerminalReached = true;
          this.close();
        }
      }
    } catch (e) {
      console.warn('Failed to parse SSE payload:', rawData, e);
    }
  }

  public close(): void {
    if (this.timeoutTimer) {
      clearTimeout(this.timeoutTimer);
      this.timeoutTimer = null;
    }
    if (this.pollTimer) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
    if (this.eventSource) {
      this.eventSource.close();
      this.eventSource = null;
    }
  }
}
