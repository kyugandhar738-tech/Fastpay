'use client';

import React, { useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import {
  fetchMerchantGoogleNonce,
  loginMerchantWithGoogle,
  MerchantGoogleAuthResponse,
} from '../lib/api';
import { setMerchantKey } from '../lib/auth';

declare global {
  interface Window {
    google?: {
      accounts?: {
        id?: {
          initialize: (config: {
            client_id: string;
            callback: (response: { credential?: string }) => void;
            nonce?: string;
            auto_select?: boolean;
            cancel_on_tap_outside?: boolean;
            use_fedcm_for_prompt?: boolean;
          }) => void;
          renderButton: (
            parent: HTMLElement,
            options: {
              type?: 'standard' | 'icon';
              theme?: 'outline' | 'filled_blue' | 'filled_black';
              size?: 'large' | 'medium' | 'small';
              text?: 'signin_with' | 'signup_with' | 'continue_with' | 'signin';
              shape?: 'rectangular' | 'pill' | 'circle' | 'square';
              logo_alignment?: 'left' | 'center';
              width?: number;
            }
          ) => void;
        };
      };
    };
  }
}

interface GoogleSignInButtonProps {
  text?: 'signin_with' | 'signup_with' | 'continue_with' | 'signin';
  redirectTo?: string;
  onSuccess?: (result: MerchantGoogleAuthResponse) => void;
  onError?: (message: string) => void;
}

const GSI_SCRIPT_SRC = 'https://accounts.google.com/gsi/client';

function isConfiguredClientId(clientId: string): boolean {
  const trimmed = clientId.trim();
  const lower = trimmed.toLowerCase();
  return Boolean(
    trimmed &&
      !lower.includes('placeholder') &&
      !lower.includes('sampleplaceholder') &&
      !lower.startsWith('your-')
  );
}

let gsiScriptPromise: Promise<void> | null = null;

function ensureGsiScriptLoaded(): Promise<void> {
  if (typeof window === 'undefined') {
    return Promise.reject(new Error('Google Sign-In requires a browser environment.'));
  }
  if (window.google?.accounts?.id) {
    return Promise.resolve();
  }
  if (gsiScriptPromise) {
    return gsiScriptPromise;
  }

  gsiScriptPromise = new Promise<void>((resolve, reject) => {
    const startWait = Date.now();

    const existing = document.querySelector<HTMLScriptElement>(
      `script[src="${GSI_SCRIPT_SRC}"]`
    );

    const pollForReady = () => {
      if (window.google?.accounts?.id) {
        resolve();
        return;
      }
      if (Date.now() - startWait > 10000) {
        gsiScriptPromise = null;
        reject(new Error('Google Sign-In script timed out. Check network connectivity and refresh.'));
        return;
      }
      setTimeout(pollForReady, 50);
    };

    if (existing) {
      if (existing.dataset.gsiState === 'error') {
        gsiScriptPromise = null;
        reject(new Error('Failed to load Google Sign-In script from Google.'));
        return;
      }
      pollForReady();
      return;
    }

    const script = document.createElement('script');
    script.src = GSI_SCRIPT_SRC;
    script.async = true;
    script.defer = true;
    script.dataset.gsiState = 'loading';
    script.onload = () => {
      script.dataset.gsiState = 'loaded';
      pollForReady();
    };
    script.onerror = () => {
      script.dataset.gsiState = 'error';
      gsiScriptPromise = null;
      reject(new Error('Unable to load Google Identity Services. Check network or content blockers.'));
    };
    document.head.appendChild(script);
  });

  return gsiScriptPromise;
}

export function GoogleSignInButton({
  text = 'continue_with',
  redirectTo = '/dashboard',
  onSuccess,
  onError,
}: GoogleSignInButtonProps) {
  const router = useRouter();
  const buttonContainerRef = useRef<HTMLDivElement | null>(null);
  const nonceRef = useRef<string | null>(null);
  const submittingRef = useRef(false);
  const onSuccessRef = useRef(onSuccess);
  const onErrorRef = useRef(onError);
  onSuccessRef.current = onSuccess;
  onErrorRef.current = onError;

  const clientId = (process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID || '').trim();
  const configured = isConfiguredClientId(clientId);

  const [ready, setReady] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [localError, setLocalError] = useState('');

  const reportError = (message: string) => {
    setLocalError(message);
    onErrorRef.current?.(message);
  };

  useEffect(() => {
    if (!configured) {
      return;
    }

    let cancelled = false;

    async function initGoogleButton() {
      try {
        const [nonce] = await Promise.all([
          fetchMerchantGoogleNonce(),
          ensureGsiScriptLoaded(),
        ]);

        if (cancelled || !buttonContainerRef.current || !window.google?.accounts?.id) {
          return;
        }

        nonceRef.current = nonce;
        setLocalError('');

        window.google.accounts.id.initialize({
          client_id: clientId,
          nonce,
          cancel_on_tap_outside: true,
          use_fedcm_for_prompt: false,
          callback: async (response) => {
            if (submittingRef.current) {
              return;
            }
            const credential = response?.credential;
            if (!credential) {
              reportError('Google sign-in was cancelled or returned no credential.');
              return;
            }

            submittingRef.current = true;
            setSubmitting(true);
            setLocalError('');

            try {
              const auth = await loginMerchantWithGoogle(credential, nonceRef.current);
              setMerchantKey(auth.token);
              if (onSuccessRef.current) {
                onSuccessRef.current(auth);
              } else {
                router.push(redirectTo);
              }
            } catch (err: any) {
              reportError(err?.message || 'Google Sign-In failed. Please try again.');
              // Fetch a fresh nonce so the user can retry without reloading
              fetchMerchantGoogleNonce()
                .then((freshNonce) => {
                  nonceRef.current = freshNonce;
                })
                .catch(() => {});
            } finally {
              submittingRef.current = false;
              setSubmitting(false);
            }
          },
        });

        buttonContainerRef.current.innerHTML = '';
        const containerWidth = Math.min(
          Math.max(buttonContainerRef.current.clientWidth || 320, 220),
          400
        );

        window.google.accounts.id.renderButton(buttonContainerRef.current, {
          type: 'standard',
          theme: 'outline',
          size: 'large',
          text,
          shape: 'rectangular',
          logo_alignment: 'left',
          width: containerWidth,
        });

        if (!cancelled) {
          setReady(true);
        }
      } catch (err: any) {
        if (!cancelled) {
          reportError(
            err?.message ||
              'Unable to initialize Google Sign-In. Verify backend connectivity and try again.'
          );
        }
      }
    }

    initGoogleButton();

    return () => {
      cancelled = true;
    };
  }, [clientId, configured, redirectTo, router, text]);

  if (!configured) {
    return (
      <div
        data-testid="google-sso-unconfigured"
        className="w-full py-2.5 px-3 border border-gray-200 bg-gray-50 text-gray-500 text-[11px] font-medium rounded-lg text-center"
      >
        Google Sign-In is not configured. Set NEXT_PUBLIC_GOOGLE_CLIENT_ID in merchant-frontend/.env.local.
      </div>
    );
  }

  return (
    <div className="w-full space-y-2">
      <div className="relative w-full min-h-[42px] flex items-center justify-center">
        {!ready && !localError && (
          <div className="w-full py-2.5 border border-gray-200 rounded-lg text-xs text-gray-500 font-medium flex items-center justify-center space-x-2 bg-white">
            <span className="h-3.5 w-3.5 rounded-full border-2 border-blue-600 border-t-transparent animate-spin" />
            <span>Loading Google Sign-In...</span>
          </div>
        )}
        <div
          ref={buttonContainerRef}
          data-testid="merchant-google-button-container"
          className={`w-full flex justify-center ${!ready ? 'sr-only' : ''} ${
            submitting ? 'opacity-60 pointer-events-none' : ''
          }`}
        />
      </div>

      {submitting && (
        <p className="text-[11px] text-blue-600 font-medium text-center">
          Verifying Google account with FastPay...
        </p>
      )}

      {localError && (
        <p
          role="alert"
          className="text-[11px] text-rose-600 font-medium text-center"
        >
          {localError}
        </p>
      )}
    </div>
  );
}
