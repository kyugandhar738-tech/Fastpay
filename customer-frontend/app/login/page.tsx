'use client';

import React, { Suspense, useState } from 'react';
import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { FastPayLogo } from '../../components/ui/FastPayLogo';
import { GoogleSignInButton } from '../../components/auth/GoogleSignInButton';
import {
  loginCustomerWithGoogle,
  loginCustomerWithPassword,
  registerCustomerWithPassword,
} from '../../lib/api';
import { setCustomerSession } from '../../lib/auth';
import { AlertCircle, ArrowLeft, Lock } from 'lucide-react';

function resolveSafeRedirect(rawRedirect: string | null): string {
  if (!rawRedirect) return '/account';
  const trimmed = rawRedirect.trim();
  if (trimmed.startsWith('/') && !trimmed.startsWith('//')) {
    return trimmed;
  }
  return '/account';
}

function CustomerLoginForm() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const redirectTarget = resolveSafeRedirect(searchParams?.get('redirect') || null);

  const [mode, setMode] = useState<'login' | 'signup'>('login');
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [loading, setLoading] = useState(false);
  const [googleLoading, setGoogleLoading] = useState(false);
  const [error, setError] = useState('');
  const [successMessage, setSuccessMessage] = useState('');

  const handleGoogleCredential = async (credential: string, nonce?: string) => {
    setError('');
    setSuccessMessage('');
    setGoogleLoading(true);
    try {
      const auth = await loginCustomerWithGoogle(credential, nonce);
      setCustomerSession(auth.token, auth.customer);
      setSuccessMessage('Signed in with Google. Redirecting...');
      router.push(redirectTarget);
    } catch (err: any) {
      setError(err?.message || 'Unable to complete Google Sign-In.');
    } finally {
      setGoogleLoading(false);
    }
  };

  const handlePasswordSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError('');
    setSuccessMessage('');
    setLoading(true);
    try {
      const auth =
        mode === 'signup'
          ? await registerCustomerWithPassword(name, email, password)
          : await loginCustomerWithPassword(email, password);
      setCustomerSession(auth.token, auth.customer);
      setSuccessMessage('Authenticated. Redirecting...');
      router.push(redirectTarget);
    } catch (err: any) {
      setError(err?.message || 'Authentication failed. Please verify your details.');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="min-h-screen bg-[#111318] flex items-center justify-center p-4 sm:p-6 font-sans">
      <div className="w-full max-w-[420px] bg-white rounded-2xl shadow-2xl border border-gray-200 overflow-hidden">
        <div className="p-6 sm:p-7 space-y-6">
          <div className="flex items-center justify-between">
            <FastPayLogo size="sm" />
            <Link
              href={redirectTarget.startsWith('/checkout') ? redirectTarget : '/checkout/demo'}
              className="inline-flex items-center space-x-1 text-xs font-semibold text-gray-500 hover:text-gray-900"
            >
              <ArrowLeft className="w-3.5 h-3.5" />
              <span>Checkout</span>
            </Link>
          </div>

          <div>
            <h1 className="text-xl font-extrabold text-gray-900 tracking-tight">
              {mode === 'login' ? 'Sign in to FastPay' : 'Create your FastPay account'}
            </h1>
            <p className="text-xs text-gray-500 mt-1">
              {mode === 'login'
                ? 'Continue with Google or your registered email to access your FastPay customer session.'
                : 'Sign up with Google or create a password-protected FastPay customer account.'}
            </p>
          </div>

          {successMessage && (
            <div
              role="status"
              className="p-3 bg-emerald-50 border border-emerald-200 rounded-xl text-xs text-emerald-700 font-semibold"
            >
              {successMessage}
            </div>
          )}

          {error && (
            <div
              role="alert"
              className="p-3 bg-rose-50 border border-rose-200 rounded-xl text-xs text-rose-700 font-medium flex items-start space-x-2"
            >
              <AlertCircle className="w-4 h-4 text-rose-600 shrink-0 mt-0.5" />
              <span>{error}</span>
            </div>
          )}

          <GoogleSignInButton
            loading={googleLoading}
            disabled={loading}
            onCredential={handleGoogleCredential}
            onError={(msg) => setError(msg)}
          />

          <div className="relative flex items-center">
            <div className="flex-grow border-t border-gray-200" />
            <span className="shrink mx-3 text-[11px] font-bold text-gray-400 uppercase tracking-widest">OR</span>
            <div className="flex-grow border-t border-gray-200" />
          </div>

          <form onSubmit={handlePasswordSubmit} className="space-y-4">
            {mode === 'signup' && (
              <div>
                <label htmlFor="customer-name" className="block text-xs font-semibold text-gray-700 mb-1">
                  Full Name
                </label>
                <input
                  id="customer-name"
                  type="text"
                  value={name}
                  onChange={(e) => setName(e.target.value)}
                  placeholder="Ananya Sharma"
                  className="w-full px-3.5 py-2.5 border border-gray-300 rounded-xl text-sm text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                />
              </div>
            )}

            <div>
              <label htmlFor="customer-email" className="block text-xs font-semibold text-gray-700 mb-1">
                Email Address
              </label>
              <input
                id="customer-email"
                type="email"
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                placeholder="you@example.com"
                required
                className="w-full px-3.5 py-2.5 border border-gray-300 rounded-xl text-sm text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
              />
            </div>

            <div>
              <label htmlFor="customer-password" className="block text-xs font-semibold text-gray-700 mb-1">
                Password
              </label>
              <input
                id="customer-password"
                type="password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder={mode === 'signup' ? 'Minimum 8 characters' : 'Enter password'}
                minLength={mode === 'signup' ? 8 : undefined}
                required
                className="w-full px-3.5 py-2.5 border border-gray-300 rounded-xl text-sm text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
              />
            </div>

            <button
              type="submit"
              disabled={loading || googleLoading}
              className="w-full py-3 bg-blue-600 hover:bg-blue-700 text-white font-bold text-sm rounded-xl shadow-md transition-colors disabled:opacity-60"
            >
              {loading
                ? mode === 'login'
                  ? 'Signing in...'
                  : 'Creating account...'
                : mode === 'login'
                ? 'Sign in with Email'
                : 'Create Account'}
            </button>
          </form>

          <div className="pt-2 border-t border-gray-100 flex items-center justify-between text-xs text-gray-500">
            <span>{mode === 'login' ? 'New to FastPay?' : 'Already have an account?'}</span>
            <button
              type="button"
              onClick={() => {
                setMode(mode === 'login' ? 'signup' : 'login');
                setError('');
              }}
              className="text-blue-600 font-bold hover:underline"
            >
              {mode === 'login' ? 'Create account' : 'Sign in'}
            </button>
          </div>

          <div className="flex items-center justify-center space-x-1.5 text-[11px] text-gray-400">
            <Lock className="w-3 h-3" />
            <span>Protected by FastPay OIDC & JWT Security</span>
          </div>
        </div>
      </div>
    </div>
  );
}

export default function CustomerLoginPage() {
  return (
    <Suspense fallback={<div className="min-h-screen bg-[#111318]" />}>
      <CustomerLoginForm />
    </Suspense>
  );
}
