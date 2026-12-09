'use client';

import React, { useEffect, useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { fetchCurrentCustomer, CustomerProfile } from '../../lib/api';
import { getCustomerProfile, getCustomerToken, logoutCustomer, setCustomerSession } from '../../lib/auth';
import { FastPayLogo } from '../../components/ui/FastPayLogo';
import { CheckCircle2, CreditCard, LogOut, ShieldCheck, User } from 'lucide-react';

export default function CustomerAccountPage() {
  const router = useRouter();
  const [customer, setCustomer] = useState<CustomerProfile | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    const token = getCustomerToken();
    if (!token) {
      router.replace('/login?redirect=/account');
      return;
    }

    const cached = getCustomerProfile();
    if (cached) {
      setCustomer(cached);
    }

    fetchCurrentCustomer(token)
      .then((fresh) => {
        setCustomer(fresh);
        setCustomerSession(token, fresh);
      })
      .catch(() => {
        logoutCustomer();
        router.replace('/login?redirect=/account');
      })
      .finally(() => setLoading(false));
  }, [router]);

  const handleLogout = () => {
    logoutCustomer();
    router.push('/login');
  };

  if (loading && !customer) {
    return (
      <div className="min-h-screen bg-[#111318] flex items-center justify-center text-white font-sans">
        <div className="text-center space-y-3">
          <div className="animate-spin h-8 w-8 border-2 border-blue-500 border-t-transparent rounded-full mx-auto" />
          <p className="text-xs text-slate-400">Loading your FastPay account...</p>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-screen bg-[#111318] flex items-center justify-center p-4 sm:p-6 font-sans">
      <div className="w-full max-w-[440px] bg-white rounded-2xl shadow-2xl border border-gray-200 p-6 sm:p-7 space-y-6">
        <div className="flex items-center justify-between border-b border-gray-100 pb-4">
          <FastPayLogo size="sm" />
          <button
            type="button"
            onClick={handleLogout}
            className="inline-flex items-center space-x-1.5 text-xs font-semibold text-gray-600 hover:text-rose-600 transition-colors"
          >
            <LogOut className="w-3.5 h-3.5" />
            <span>Sign out</span>
          </button>
        </div>

        <div className="flex items-center space-x-4">
          {customer?.profilePictureUrl ? (
            <img
              src={customer.profilePictureUrl}
              alt={customer.name || customer.email}
              className="w-14 h-14 rounded-full object-cover border border-gray-200"
              referrerPolicy="no-referrer"
            />
          ) : (
            <div className="w-14 h-14 rounded-full bg-blue-50 text-blue-600 flex items-center justify-center border border-blue-100">
              <User className="w-6 h-6" />
            </div>
          )}

          <div className="min-w-0">
            <h1 className="text-lg font-extrabold text-gray-900 truncate">
              {customer?.name || 'FastPay Customer'}
            </h1>
            <p className="text-xs text-gray-500 truncate">{customer?.email}</p>
            <div className="flex items-center flex-wrap gap-2 mt-2">
              <span className="inline-flex items-center space-x-1 px-2 py-0.5 rounded-full text-[11px] font-bold bg-blue-50 text-blue-700 border border-blue-100">
                <ShieldCheck className="w-3 h-3" />
                <span>{customer?.authProvider === 'GOOGLE' ? 'Google Sign-In' : 'Email & Password'}</span>
              </span>
              {customer?.emailVerified && (
                <span className="inline-flex items-center space-x-1 px-2 py-0.5 rounded-full text-[11px] font-bold bg-emerald-50 text-emerald-700 border border-emerald-200">
                  <CheckCircle2 className="w-3 h-3" />
                  <span>Verified Email</span>
                </span>
              )}
            </div>
          </div>
        </div>

        <div className="p-4 bg-slate-50 border border-gray-200 rounded-xl space-y-2 text-xs text-gray-600">
          <div className="flex justify-between">
            <span className="font-semibold text-gray-500">Customer ID</span>
            <span className="font-mono text-gray-900">{customer?.id}</span>
          </div>
          <div className="flex justify-between">
            <span className="font-semibold text-gray-500">Role</span>
            <span className="font-bold text-gray-900">{customer?.role || 'CUSTOMER'}</span>
          </div>
        </div>

        <div className="space-y-3">
          <Link
            href="/checkout/demo"
            className="w-full py-3 bg-blue-600 hover:bg-blue-700 text-white font-bold text-sm rounded-xl shadow-md transition-colors flex items-center justify-center space-x-2"
          >
            <CreditCard className="w-4 h-4" />
            <span>Continue to Demo Checkout</span>
          </Link>
        </div>
      </div>
    </div>
  );
}
