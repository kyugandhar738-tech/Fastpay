'use client';

import React, { useEffect, useRef, useState } from 'react';
import { Loader2 } from 'lucide-react';
import { fetchGoogleAuthNonce } from '../../lib/api';

declare global {
  interface Window {
    google?: {
      accounts?: {
        id?: {
          initialize: (config: {
            client_id: string;
            callback: (response: { credential?: string }) => void;
            nonce?: string;
            cancel_on_tap_outside?: boolean;
            ux_mode?: 'popup' | 'redirect';
            auto_select?: boolean;
          }) => void;
          renderButton: (
            parent: HTMLElement,
            options: {
              theme?: 'outline' | 'filled_blue' | 'filled_black';
              size?: 'large' | 'medium' | 'small';
              text?: 'signin_with' | 'signup_with' | 'continue_with' | 'signin';
              shape?: 'rectangular' | 'pill' | 'circle' | 'square';
              width?: number;
            }
          ) => void;
          prompt: (momentListener?: (notification: {
            isNotDisplayed?: () => boolean;
            isSkippedMoment?: () => boolean;
            isDismissedMoment?: () => boolean;
            getDismissedReason?: () => string;
          }) => void) => void;
        };
      };
    };
  }
}

interface GoogleSignInButtonProps {
  onCredential: (credential: string, nonce?: string) => Promise<void> | void;
  onError: (message: string) => void;
  loading?: boolean;
  disabled?: boolean;
}

const GOOGLE_SCRIPT_SRC = 'https://accounts.google.com/gsi/client';

function isConfiguredClientId(rawId: string): boolean {
  const trimmed = rawId.trim();
  if (!trimmed) return false;
  const lower = trimmed.toLowerCase();
  return !lower.startsWith('your-') && !lower.includes('your_google_client_id') && !lower.includes('sampleplaceholder');
}

export function GoogleSignInButton({
  onCredential,
  onError,
  loading = false,
  disabled = false,
}: GoogleSignInButtonProps) {
  const buttonContainerRef = useRef<HTMLDivElement | null>(null);
  const onCredentialRef = useRef(onCredential);
  const onErrorRef = useRef(onError);
  const activeNonceRef = useRef<string | undefined>(undefined);
  const submissionInFlightRef = useRef(false);
  const [gsiReady, setGsiReady] = useState(false);
  const [scriptFailed, setScriptFailed] = useState(false);

  const rawClientId = (process.env.NEXT_PUBLIC_GOOGLE_CLIENT_ID || '').trim();
  const hasValidClientId = isConfiguredClientId(rawClientId);

  useEffect(() => {
    onCredentialRef.current = onCredential;
    onErrorRef.current = onError;
  }, [onCredential, onError]);

  useEffect(() => {
    if (!hasValidClientId) {
      return;
    }

    let cancelled = false;

    const initializeGsi = async () => {
      if (cancelled || !window.google?.accounts?.id || !buttonContainerRef.current) {
        return;
      }

      const issuedNonce = await fetchGoogleAuthNonce();
      if (cancelled || !window.google?.accounts?.id || !buttonContainerRef.current) {
        return;
      }
      activeNonceRef.current = issuedNonce;

      window.google.accounts.id.initialize({
        client_id: rawClientId,
        nonce: issuedNonce,
        ux_mode: 'popup',
        cancel_on_tap_outside: true,
        auto_select: false,
        callback: async (response) => {
          if (submissionInFlightRef.current) {
            return;
          }
          if (!response?.credential) {
            onErrorRef.current('Google Sign-In was cancelled or did not return an ID token.');
            return;
          }
          submissionInFlightRef.current = true;
          try {
            await onCredentialRef.current(response.credential, activeNonceRef.current);
          } catch (err: any) {
            onErrorRef.current(err?.message || 'Google Sign-In failed. Please try again.');
          } finally {
            submissionInFlightRef.current = false;
            // Refresh single-use nonce for any subsequent sign-in attempt
            fetchGoogleAuthNonce().then((nextNonce) => {
              if (!cancelled && nextNonce && window.google?.accounts?.id) {
                activeNonceRef.current = nextNonce;
                window.google.accounts.id.initialize({
                  client_id: rawClientId,
                  nonce: nextNonce,
                  ux_mode: 'popup',
                  cancel_on_tap_outside: true,
                  auto_select: false,
                  callback: (nextResp) => {
                    if (submissionInFlightRef.current) return;
                    if (!nextResp?.credential) {
                      onErrorRef.current('Google Sign-In was cancelled or did not return an ID token.');
                      return;
                    }
                    submissionInFlightRef.current = true;
                    Promise.resolve(onCredentialRef.current(nextResp.credential, activeNonceRef.current))
                      .catch((err: any) => onErrorRef.current(err?.message || 'Google Sign-In failed.'))
                      .finally(() => {
                        submissionInFlightRef.current = false;
                      });
                  },
                });
              }
            });
          }
        },
      });

      buttonContainerRef.current.innerHTML = '';
      const containerWidth = Math.min(Math.max(buttonContainerRef.current.offsetWidth || 340, 260), 400);
      window.google.accounts.id.renderButton(buttonContainerRef.current, {
        theme: 'outline',
        size: 'large',
        text: 'continue_with',
        shape: 'rectangular',
        width: containerWidth,
      });

      setGsiReady(true);
    };

    if (window.google?.accounts?.id) {
      initializeGsi();
      return () => {
        cancelled = true;
      };
    }

    const existingScript = document.querySelector(`script[src="${GOOGLE_SCRIPT_SRC}"]`) as HTMLScriptElement | null;
    if (existingScript) {
      existingScript.addEventListener('load', initializeGsi);
      return () => {
        cancelled = true;
        existingScript.removeEventListener('load', initializeGsi);
      };
    }

    const script = document.createElement('script');
    script.src = GOOGLE_SCRIPT_SRC;
    script.async = true;
    script.defer = true;
    script.onload = () => {
      initializeGsi();
    };
    script.onerror = () => {
      if (!cancelled) {
        setScriptFailed(true);
      }
    };
    document.head.appendChild(script);

    return () => {
      cancelled = true;
    };
  }, [hasValidClientId, rawClientId]);

  const handleFallbackClick = () => {
    if (!hasValidClientId) {
      onError('Google Sign-In is not configured yet. Set NEXT_PUBLIC_GOOGLE_CLIENT_ID in customer-frontend/.env.local and GOOGLE_CLIENT_ID in .env.');
      return;
    }
    if (scriptFailed || !window.google?.accounts?.id) {
      onError('Unable to load Google Identity Services. Please check your internet connection and retry.');
      return;
    }
    window.google.accounts.id.prompt((notification) => {
      if (notification?.isDismissedMoment?.() || notification?.isSkippedMoment?.()) {
        onError('Google Sign-In prompt was cancelled. Please select a Google account to continue.');
      }
    });
  };

  return (
    <div className="w-full space-y-2">
      {loading && (
        <div className="w-full py-2.5 px-4 border border-blue-200 bg-blue-50 text-blue-700 rounded-xl text-xs font-semibold flex items-center justify-center space-x-2">
          <Loader2 className="w-4 h-4 animate-spin" />
          <span>Signing in with Google...</span>
        </div>
      )}

      {hasValidClientId && !scriptFailed && (
        <div
          ref={buttonContainerRef}
          aria-label="Google Sign-In container"
          className={`w-full flex justify-center min-h-[44px] ${loading || disabled ? 'pointer-events-none opacity-60' : ''}`}
        />
      )}

      {(!hasValidClientId || scriptFailed || !gsiReady) && (
        <button
          type="button"
          onClick={handleFallbackClick}
          disabled={loading || disabled}
          className="w-full py-2.5 px-4 border border-gray-300 hover:bg-gray-50 bg-white text-gray-800 rounded-xl text-xs font-bold flex items-center justify-center space-x-2.5 shadow-2xs transition-colors disabled:opacity-60"
        >
          <svg className="w-4 h-4 shrink-0" viewBox="0 0 24 24" aria-hidden="true">
            <path
              fill="#4285F4"
              d="M23.745 12.27c0-.7-.06-1.4-.19-2.07H12v4.51h6.6c-.29 1.52-1.14 2.82-2.4 3.68v3.05h3.88c2.27-2.09 3.665-5.17 3.665-9.17Z"
            />
            <path
              fill="#34A853"
              d="M12 24c3.24 0 5.95-1.08 7.93-2.91l-3.88-3.05c-1.08.72-2.45 1.16-4.05 1.16-3.12 0-5.77-2.11-6.72-4.96H1.29v3.14C3.26 21.3 7.31 24 12 24Z"
            />
            <path
              fill="#FBBC05"
              d="M5.28 14.24c-.24-.72-.38-1.49-.38-2.24s.14-1.52.38-2.24V6.62H1.29C.47 8.24 0 10.06 0 12s.47 3.76 1.29 5.38l3.99-3.14Z"
            />
            <path
              fill="#EA4335"
              d="M12 4.75c1.77 0 3.35.61 4.6 1.8l3.42-3.42C17.95 1.19 15.24 0 12 0 7.31 0 3.26 2.7 1.29 6.62l3.99 3.14c.95-2.85 3.6-4.96 6.72-4.96Z"
            />
          </svg>
          <span>Continue with Google</span>
        </button>
      )}
    </div>
  );
}
