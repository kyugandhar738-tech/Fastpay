'use client';

import React, { useEffect, useState } from 'react';
import { useParams, useRouter } from 'next/navigation';
import { createOrderFromPaymentLink } from '../../../lib/api';
import { AlertCircle, RefreshCw } from 'lucide-react';

export default function PublicPaymentLinkPage() {
  const params = useParams();
  const router = useRouter();
  const shortCode = params?.shortCode as string;

  const [error, setError] = useState<string>('');

  const initializeLinkCheckout = async () => {
    if (!shortCode) return;
    setError('');
    try {
      const { order, merchantName, description } = await createOrderFromPaymentLink(shortCode);
      if (typeof window !== 'undefined') {
        sessionStorage.setItem(`order_amount_${order.id}`, String(order.amount));
        sessionStorage.setItem(`order_merchant_${order.id}`, merchantName || 'FastPay Merchant');
        if (description) {
          sessionStorage.setItem(`order_desc_${order.id}`, description);
        }
      }
      router.replace(`/checkout/${order.id}`);
    } catch (err: any) {
      setError(err?.message || 'Unable to load payment link.');
    }
  };

  useEffect(() => {
    initializeLinkCheckout();
  }, [shortCode]);

  if (error) {
    return (
      <div className="min-h-screen bg-[#111318] flex items-center justify-center p-4 font-sans">
        <div className="w-full max-w-[390px] bg-white rounded-xl shadow-2xl p-6 text-center space-y-4">
          <div className="w-12 h-12 rounded-full bg-rose-100 text-rose-600 flex items-center justify-center mx-auto">
            <AlertCircle className="w-6 h-6" />
          </div>
          <h1 className="text-lg font-bold text-gray-900">Payment Link Unavailable</h1>
          <p className="text-xs text-gray-500">{error}</p>
          <button
            onClick={initializeLinkCheckout}
            className="w-full py-3 bg-blue-600 hover:bg-blue-700 text-white font-bold text-xs rounded-xl flex items-center justify-center space-x-2"
          >
            <RefreshCw className="w-4 h-4" />
            <span>Retry</span>
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-screen bg-[#111318] flex items-center justify-center p-4 text-white font-sans">
      <div className="text-center">
        <div className="animate-spin h-8 w-8 border-3 border-blue-500 border-t-transparent rounded-full mx-auto" />
        <p className="text-slate-400 text-xs mt-3">Preparing FastPay Checkout...</p>
      </div>
    </div>
  );
}
