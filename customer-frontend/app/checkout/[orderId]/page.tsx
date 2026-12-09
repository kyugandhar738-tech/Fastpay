'use client';

import React, { useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import { useRouter, useParams } from 'next/navigation';
import { getOrder, createDemoOrder, createPayment, verifyUpiId, clearAttemptIdempotencyKey, PaymentResponse, OrderResponse, UpiVerificationResponse } from '../../../lib/api';
import { CustomerSessionProfile, getCustomerProfile, getCustomerToken, logoutCustomer } from '../../../lib/auth';
import { PaymentSseClient } from '../../../lib/sse';
import { FastPayLogo } from '../../../components/ui/FastPayLogo';
import {
  ArrowLeft,
  ChevronRight,
  ShieldCheck,
  CheckCircle2,
  X,
  Lock,
  QrCode,
  CreditCard,
  Building2,
  Wallet,
  Smartphone,
  RefreshCw,
  AlertCircle
} from 'lucide-react';

export default function MethodSelectionPage() {
  const router = useRouter();
  const params = useParams();
  const orderId = (params?.orderId as string) || 'demo';

  const [order, setOrder] = useState<OrderResponse | null>(null);
  const [loading, setLoading] = useState<boolean>(true);
  const [loadError, setLoadError] = useState<string>('');
  const [submitError, setSubmitError] = useState<string>('');
  const [submitting, setSubmitting] = useState<boolean>(false);

  // View state: 'MAIN' | 'UPI' | 'CARD'
  const [activeScreen, setActiveScreen] = useState<'MAIN' | 'UPI' | 'CARD'>('MAIN');

  // Form Inputs
  const [vpaInput, setVpaInput] = useState<string>('');
  const [vpaStatus, setVpaStatus] = useState<'idle' | 'checking' | 'valid' | 'invalid'>('idle');
  const [vpaCheck, setVpaCheck] = useState<UpiVerificationResponse | null>(null);
  const vpaCheckSeqRef = useRef<number>(0);
  const [cardNumber, setCardNumber] = useState<string>('');
  const [cardExpiry, setCardExpiry] = useState<string>('');
  const [cardCvv, setCardCvv] = useState<string>('');
  const [cardName, setCardName] = useState<string>('');
  const [saveCard, setSaveCard] = useState<boolean>(true);

  // Session UPI QR Data
  const [upiQrData, setUpiQrData] = useState<string>('upi://pay?pa=merchant@upi&pn=Acme%20Store&am=7000&cu=INR');
  const [activePayment, setActivePayment] = useState<PaymentResponse | null>(null);
  const [customerSession, setCustomerSessionState] = useState<CustomerSessionProfile | null>(null);

  useEffect(() => {
    if (getCustomerToken()) {
      setCustomerSessionState(getCustomerProfile());
    }
  }, []);

  const loadCheckoutOrder = async () => {
    if (!orderId) return;
    setLoading(true);
    setLoadError('');

    const initPageSession = (resolvedId: string, amt: number) => {
      const amountRupees = (amt / 100).toFixed(0);
      const generatedUpiData = `upi://pay?pa=merchant@upi&pn=Acme%20Store&am=${amountRupees}&cu=INR`;
      setUpiQrData(generatedUpiData);

      if (typeof window !== 'undefined') {
        sessionStorage.setItem('upiQrData', generatedUpiData);
        sessionStorage.setItem(`order_amount_${resolvedId}`, String(amt));
      }
    };

    try {
      if (orderId === 'demo') {
        const demoOrder = await createDemoOrder();
        initPageSession(demoOrder.id, demoOrder.amount || 700000);
        setOrder(demoOrder);
        router.replace(`/checkout/${demoOrder.id}`);
        return;
      }

      const data = await getOrder(orderId);
      setOrder(data);
      initPageSession(data.id, data.amount || 700000);
    } catch (err: any) {
      setLoadError(err?.message || 'Unable to load checkout order from FastPay backend.');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadCheckoutOrder();
  }, [orderId]);

  const runInlineUpiVerification = async (rawVpa: string): Promise<UpiVerificationResponse> => {
    const trimmed = rawVpa.trim();
    const seq = ++vpaCheckSeqRef.current;
    if (!trimmed) {
      const emptyRes: UpiVerificationResponse = {
        valid: false,
        vpa: '',
        errorCode: 'EMPTY_VPA',
        message: 'Please enter a UPI ID (for example: username@okicici).',
      };
      setVpaStatus('invalid');
      setVpaCheck(emptyRes);
      return emptyRes;
    }
    setVpaStatus('checking');
    setVpaCheck(null);
    try {
      const res = await verifyUpiId(trimmed, order?.id || orderId);
      if (seq === vpaCheckSeqRef.current) {
        setVpaCheck(res);
        setVpaStatus(res.valid ? 'valid' : 'invalid');
      }
      return res;
    } catch (err: any) {
      const errRes: UpiVerificationResponse = {
        valid: false,
        vpa: trimmed,
        errorCode: 'VERIFICATION_UNAVAILABLE',
        message: err?.message || 'Unable to verify UPI ID right now.',
      };
      if (seq === vpaCheckSeqRef.current) {
        setVpaCheck(errRes);
        setVpaStatus('invalid');
      }
      return errRes;
    }
  };

  useEffect(() => {
    const trimmed = vpaInput.trim();
    if (!trimmed) {
      vpaCheckSeqRef.current++;
      setVpaStatus('idle');
      setVpaCheck(null);
      return;
    }
    const timer = setTimeout(() => {
      runInlineUpiVerification(trimmed);
    }, 350);
    return () => clearTimeout(timer);
  }, [vpaInput]);

  const handleInitiatePayment = async (method: 'UPI' | 'CARD') => {
    if (!order?.id || orderId === 'demo') {
      setSubmitError('Checkout order is not ready yet. Please refresh.');
      return;
    }
    setSubmitError('');

    let resolvedVpa = vpaInput;
    if (method === 'UPI' && vpaInput.trim().length > 0) {
      if (vpaStatus === 'invalid') {
        setSubmitError(vpaCheck?.message || 'Please enter a valid UPI ID before paying.');
        return;
      }
      if (vpaStatus !== 'valid' || vpaCheck?.vpa !== vpaInput.trim()) {
        const res = await runInlineUpiVerification(vpaInput.trim());
        if (!res.valid) {
          setSubmitError(res.message);
          return;
        }
        resolvedVpa = res.vpa;
      }
    }

    setSubmitting(true);
    const amountToPay = order.amount || 700000;
    try {
      const payment = await createPayment(order.id, method, { vpa: resolvedVpa, amount: amountToPay });
      setActivePayment(payment);
      if (typeof window !== 'undefined') {
        sessionStorage.setItem(`payment_${order.id}`, JSON.stringify(payment));
        sessionStorage.setItem(`payment_${payment.id}`, JSON.stringify(payment));
      }
      if (payment.status === 'SUCCESS') {
        router.push(`/checkout/${order.id}/success?paymentId=${payment.id}`);
      } else if (payment.status === 'FAILED') {
        clearAttemptIdempotencyKey(order.id, method);
        router.push(`/checkout/${order.id}/failed?paymentId=${payment.id}&code=${payment.errorCode || ''}&desc=${encodeURIComponent(payment.errorDescription || '')}`);
      } else {
        router.push(`/checkout/${order.id}/processing?paymentId=${payment.id}`);
      }
    } catch (err: any) {
      setSubmitError(err?.message || 'Unable to initiate payment. Please try again.');
    } finally {
      setSubmitting(false);
    }
  };

  const amountPaise = order?.amount || 700000;
  const formattedAmount = (amountPaise / 100).toLocaleString('en-IN', {
    style: 'currency',
    currency: 'INR',
    minimumFractionDigits: 2,
  });

  const formattedAmountShort = (amountPaise / 100).toLocaleString('en-IN', {
    style: 'currency',
    currency: 'INR',
    maximumFractionDigits: 0,
  });

  const qrImageUrl = `https://api.qrserver.com/v1/create-qr-code/?size=220x220&data=${encodeURIComponent(upiQrData)}`;

  if (loading) {
    return (
      <div className="flex items-center justify-center min-h-screen bg-slate-900 text-white">
        <div className="text-center">
          <div className="animate-spin h-8 w-8 border-3 border-blue-500 border-t-transparent rounded-full mx-auto" />
          <p className="text-slate-400 text-xs mt-3">Loading FastPay Checkout...</p>
        </div>
      </div>
    );
  }

  if (loadError) {
    return (
      <div className="min-h-screen bg-[#111318] flex items-center justify-center p-4 font-sans">
        <div className="w-full max-w-[390px] bg-white rounded-xl shadow-2xl p-6 text-center space-y-4">
          <div className="w-12 h-12 rounded-full bg-rose-100 text-rose-600 flex items-center justify-center mx-auto">
            <AlertCircle className="w-6 h-6" />
          </div>
          <h2 className="text-lg font-bold text-gray-900">Checkout Unavailable</h2>
          <p className="text-xs text-gray-600">{loadError}</p>
          <button
            onClick={loadCheckoutOrder}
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
    <div className="min-h-screen bg-[#111318] flex items-center justify-center p-4 sm:p-6 font-sans">
      <div className="w-full max-w-[390px] bg-white rounded-xl shadow-2xl overflow-hidden border border-gray-200 flex flex-col min-h-[672px]">


        {/* SCREEN 1: MAIN PAYMENT OPTIONS */}
        {activeScreen === 'MAIN' && (
          <div className="flex-1 flex flex-col p-6">
            {/* Header: Store Name & Close */}
            <div className="flex items-center justify-between mb-6">
              <div className="flex items-center space-x-2">
                <div className="w-6 h-6 rounded-full bg-blue-600 text-white flex items-center justify-center text-xs">
                  ✓
                </div>
                <span className="font-bold text-gray-900 text-sm">Acme Store</span>
              </div>
              <button onClick={() => router.back()} className="text-gray-400 hover:text-gray-600 transition-colors">
                <X className="w-5 h-5" />
              </button>
            </div>

            {/* Optional Customer Session Bar */}
            <div className="mb-4 px-3 py-2 rounded-xl bg-slate-50 border border-gray-200 flex items-center justify-between text-[11px]">
              {customerSession ? (
                <>
                  <span className="text-gray-700 font-medium truncate">
                    Signed in as <strong className="text-gray-900">{customerSession.email}</strong>
                  </span>
                  <div className="flex items-center space-x-2 shrink-0 ml-2">
                    <Link href="/account" className="text-blue-600 font-bold hover:underline">
                      Account
                    </Link>
                    <button
                      type="button"
                      onClick={() => {
                        logoutCustomer();
                        setCustomerSessionState(null);
                      }}
                      className="text-gray-500 hover:text-rose-600 font-semibold"
                    >
                      Sign out
                    </button>
                  </div>
                </>
              ) : (
                <>
                  <span className="text-gray-500">Paying as guest</span>
                  <Link
                    href={`/login?redirect=${encodeURIComponent(`/checkout/${orderId}`)}`}
                    className="text-blue-600 font-bold hover:underline shrink-0"
                  >
                    Continue with Google
                  </Link>
                </>
              )}
            </div>

            {/* Order Info */}
            <div className="text-center mb-6">
              <p className="text-xs text-gray-400 font-medium">Order #{order?.receipt || 'FP102938'}</p>
              <h1 className="text-3xl font-extrabold text-gray-900 mt-1">{formattedAmount}</h1>
            </div>

            {/* Payment Methods Card */}
            <div className="border border-gray-200 rounded-2xl overflow-hidden bg-white shadow-xs mb-6">
              {/* UPI Option */}
              <button
                onClick={() => router.push(`/checkout/${orderId}/upi`)}
                className="w-full p-4 flex items-center justify-between border-b border-gray-100 hover:bg-gray-50 transition-colors text-left group"
              >
                <div className="flex items-center space-x-3.5">
                  <div className="w-10 h-10 rounded-xl bg-blue-50 text-blue-600 flex items-center justify-center shrink-0">
                    <Smartphone className="w-5 h-5" />
                  </div>
                  <div>
                    <h3 className="font-bold text-sm text-gray-900 group-hover:text-blue-600 transition-colors">UPI</h3>
                    <p className="text-xs text-gray-400">GPay, PhonePe, Paytm</p>
                  </div>
                </div>
                <ChevronRight className="w-5 h-5 text-gray-300 group-hover:text-blue-600 transition-colors" />
              </button>

              {/* Card Option */}
              <button
                onClick={() => router.push(`/checkout/${orderId}/card`)}
                className="w-full p-4 flex items-center justify-between border-b border-gray-100 hover:bg-gray-50 transition-colors text-left group"
              >
                <div className="flex items-center space-x-3.5">
                  <div className="w-10 h-10 rounded-xl bg-blue-50 text-blue-600 flex items-center justify-center shrink-0">
                    <CreditCard className="w-5 h-5" />
                  </div>
                  <div>
                    <h3 className="font-bold text-sm text-gray-900 group-hover:text-blue-600 transition-colors">Card</h3>
                    <p className="text-xs text-gray-400">Visa, Mastercard, RuPay</p>
                  </div>
                </div>
                <ChevronRight className="w-5 h-5 text-gray-300 group-hover:text-blue-600 transition-colors" />
              </button>

              {/* Netbanking Option */}
              <button
                onClick={() => router.push(`/checkout/${orderId}/netbanking`)}
                className="w-full p-4 flex items-center justify-between border-b border-gray-100 hover:bg-gray-50 transition-colors text-left group"
              >
                <div className="flex items-center space-x-3.5">
                  <div className="w-10 h-10 rounded-xl bg-blue-50 text-blue-600 flex items-center justify-center shrink-0">
                    <Building2 className="w-5 h-5" />
                  </div>
                  <div>
                    <h3 className="font-bold text-sm text-gray-900 group-hover:text-blue-600 transition-colors">Netbanking</h3>
                    <p className="text-xs text-gray-400">All major Indian banks</p>
                  </div>
                </div>
                <ChevronRight className="w-5 h-5 text-gray-300 group-hover:text-blue-600 transition-colors" />
              </button>

              {/* Wallets Option */}
              <button
                onClick={() => router.push(`/checkout/${orderId}/upi`)}
                className="w-full p-4 flex items-center justify-between hover:bg-gray-50 transition-colors text-left group"
              >
                <div className="flex items-center space-x-3.5">
                  <div className="w-10 h-10 rounded-xl bg-blue-50 text-blue-600 flex items-center justify-center shrink-0">
                    <Wallet className="w-5 h-5" />
                  </div>
                  <div>
                    <h3 className="font-bold text-sm text-gray-900 group-hover:text-blue-600 transition-colors">Wallets</h3>
                    <p className="text-xs text-gray-400">Paytm, Amazon Pay</p>
                  </div>
                </div>
                <ChevronRight className="w-5 h-5 text-gray-300 group-hover:text-blue-600 transition-colors" />
              </button>
            </div>

            {/* Footer */}
            <div className="mt-auto text-center space-y-1 pt-4">
              <div className="flex items-center justify-center space-x-1 text-xs font-medium text-gray-500">
                <Lock className="w-3.5 h-3.5 text-gray-400" />
                <span>Secured by <b className="text-gray-700">FastPay</b></span>
              </div>
              <div className="text-[10px] text-gray-400 space-x-2">
                <a href="#" className="hover:underline">Privacy Policy</a>
                <span>•</span>
                <a href="#" className="hover:underline">Terms of Service</a>
              </div>
            </div>
          </div>
        )}

        {/* SCREEN 2 & 3: PAY USING UPI & QR CODE */}
        {activeScreen === 'UPI' && (
          <div className="flex-1 flex flex-col">
            {/* Header */}
            <div className="p-4 border-b border-gray-100 flex items-center space-x-3">
              <button onClick={() => setActiveScreen('MAIN')} className="text-gray-700 hover:text-black">
                <ArrowLeft className="w-5 h-5" />
              </button>
              <h2 className="font-bold text-base text-gray-900">Pay using UPI</h2>
            </div>

            <div className="flex-1 p-5 overflow-y-auto space-y-5">
              {/* Recommended UPI Apps (2x2 Grid) */}
              <div>
                <p className="text-xs font-semibold text-gray-500 mb-3">Recommended UPI Apps</p>
                <div className="grid grid-cols-2 gap-3">
                  <button
                    onClick={() => handleInitiatePayment('UPI')}
                    className="p-3.5 border border-gray-200 rounded-xl bg-white hover:border-blue-500 hover:bg-blue-50/40 transition-all flex flex-col items-center justify-center space-y-2 shadow-2xs"
                  >
                    <div className="w-10 h-10 rounded-full bg-blue-100 text-blue-700 font-bold flex items-center justify-center text-xs">
                      G
                    </div>
                    <span className="text-xs font-semibold text-gray-800">Google Pay</span>
                  </button>

                  <button
                    onClick={() => handleInitiatePayment('UPI')}
                    className="p-3.5 border border-gray-200 rounded-xl bg-white hover:border-blue-500 hover:bg-blue-50/40 transition-all flex flex-col items-center justify-center space-y-2 shadow-2xs"
                  >
                    <div className="w-10 h-10 rounded-full bg-purple-100 text-purple-700 font-bold flex items-center justify-center text-xs">
                      पे
                    </div>
                    <span className="text-xs font-semibold text-gray-800">PhonePe</span>
                  </button>

                  <button
                    onClick={() => handleInitiatePayment('UPI')}
                    className="p-3.5 border border-gray-200 rounded-xl bg-white hover:border-blue-500 hover:bg-blue-50/40 transition-all flex flex-col items-center justify-center space-y-2 shadow-2xs"
                  >
                    <div className="w-10 h-10 rounded-full bg-sky-100 text-sky-700 font-bold flex items-center justify-center text-xs">
                      paytm
                    </div>
                    <span className="text-xs font-semibold text-gray-800">Paytm</span>
                  </button>

                  <button
                    onClick={() => handleInitiatePayment('UPI')}
                    className="p-3.5 border border-gray-200 rounded-xl bg-white hover:border-blue-500 hover:bg-blue-50/40 transition-all flex flex-col items-center justify-center space-y-2 shadow-2xs"
                  >
                    <div className="w-10 h-10 rounded-full bg-orange-100 text-orange-700 font-bold flex items-center justify-center text-xs">
                      BHIM
                    </div>
                    <span className="text-xs font-semibold text-gray-800">BHIM</span>
                  </button>
                </div>
              </div>

              {/* Scan QR Code Box */}
              <div className="pt-2">
                <p className="text-xs font-semibold text-gray-500 mb-2.5">Scan QR Code</p>
                <div className="p-4 border border-gray-200 rounded-2xl bg-white shadow-2xs flex flex-col items-center text-center">
                  <div className="relative p-2 border border-gray-200 rounded-xl bg-white shadow-xs">
                    <img src={qrImageUrl} alt="UPI QR Code" className="w-44 h-44 object-contain" />
                  </div>
                  <p className="text-xs text-gray-500 mt-2 font-medium">Scan using any UPI app to pay</p>
                </div>
              </div>

              {/* Separator */}
              <div className="relative flex py-1 items-center">
                <div className="flex-grow border-t border-gray-200"></div>
                <span className="shrink mx-3 text-[11px] font-bold text-gray-400 uppercase tracking-widest">OR</span>
                <div className="flex-grow border-t border-gray-200"></div>
              </div>

              {/* Enter UPI ID / VPA */}
              <div>
                <label className="block text-xs font-semibold text-gray-700 mb-1.5">Enter UPI ID / VPA</label>
                <div className="flex items-stretch space-x-2">
                  <input
                    type="text"
                    value={vpaInput}
                    onChange={(e) => {
                      setVpaInput(e.target.value);
                      setSubmitError('');
                      setVpaStatus('idle');
                      setVpaCheck(null);
                    }}
                    placeholder="Ex: username@okicici"
                    className={`flex-1 px-3.5 py-3 border rounded-xl text-sm text-gray-900 focus:outline-none focus:ring-2 focus:border-transparent ${
                      vpaStatus === 'valid'
                        ? 'border-emerald-500 focus:ring-emerald-500'
                        : vpaStatus === 'invalid'
                        ? 'border-rose-500 focus:ring-rose-500'
                        : 'border-gray-300 focus:ring-blue-600'
                    }`}
                  />
                  <button
                    type="button"
                    onClick={() => runInlineUpiVerification(vpaInput)}
                    className="px-3.5 py-2 border border-gray-300 hover:border-blue-500 text-xs font-bold text-gray-700 rounded-xl shrink-0"
                  >
                    {vpaStatus === 'checking' ? 'Checking...' : 'Verify'}
                  </button>
                </div>
                {vpaStatus === 'valid' && vpaCheck && (
                  <p className="mt-1.5 text-xs text-emerald-700 font-medium">
                    Valid UPI ID{vpaCheck.pspName ? ` • ${vpaCheck.pspName}` : ''}
                  </p>
                )}
                {vpaStatus === 'invalid' && vpaCheck && (
                  <p className="mt-1.5 text-xs text-rose-700 font-medium">{vpaCheck.message}</p>
                )}
                <div className="flex items-center space-x-1 mt-2 text-[11px] text-gray-500">
                  <Lock className="w-3 h-3 text-gray-400" />
                  <span>Your connection is secure</span>
                </div>
              </div>
            </div>

            {/* Bottom Sticky Blue Button */}
            <div className="p-4 border-t border-gray-100 bg-white space-y-2">
              {submitError && (
                <p className="text-xs text-rose-600 font-medium">{submitError}</p>
              )}
              <button
                onClick={() => handleInitiatePayment('UPI')}
                disabled={submitting || vpaStatus === 'checking' || (vpaInput.trim().length > 0 && vpaStatus === 'invalid')}
                className="w-full py-3.5 bg-blue-600 hover:bg-blue-700 text-white font-bold text-sm rounded-xl shadow-md transition-colors flex items-center justify-center space-x-2"
              >
                <span>Pay {formattedAmountShort}</span>
                <Lock className="w-4 h-4" />
              </button>
            </div>
          </div>
        )}

        {/* SCREEN 4: ENTER CARD DETAILS */}
        {activeScreen === 'CARD' && (
          <div className="flex-1 flex flex-col">
            {/* Header */}
            <div className="p-4 border-b border-gray-100 flex items-center space-x-3">
              <button onClick={() => setActiveScreen('MAIN')} className="text-gray-700 hover:text-black">
                <ArrowLeft className="w-5 h-5" />
              </button>
              <h2 className="font-bold text-base text-gray-900">Enter card details</h2>
            </div>

            <div className="flex-1 p-5 overflow-y-auto space-y-4">
              {/* Merchant Row */}
              <div className="flex items-center justify-between pb-3 border-b border-gray-100">
                <div className="flex items-center space-x-2">
                  <div className="w-7 h-7 rounded-lg bg-blue-100 text-blue-700 flex items-center justify-center font-bold text-xs">
                    🏪
                  </div>
                  <div>
                    <span className="font-bold text-xs text-gray-900 block">Acme Store</span>
                    <span className="text-[10px] text-gray-400 flex items-center space-x-1">
                      <Lock className="w-2.5 h-2.5 text-emerald-600" />
                      <span>Secured connection</span>
                    </span>
                  </div>
                </div>
                <span className="font-extrabold text-sm text-gray-900">{formattedAmountShort}</span>
              </div>

              {/* Card Number Input */}
              <div>
                <label className="block text-xs font-semibold text-gray-700 mb-1">Card Number</label>
                <div className="relative">
                  <input
                    type="text"
                    value={cardNumber}
                    onChange={(e) => setCardNumber(e.target.value)}
                    placeholder="0000 0000 0000 0000"
                    maxLength={19}
                    className="w-full px-3.5 py-3 border border-gray-300 rounded-xl text-sm font-mono text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                  />
                  <div className="absolute right-3 top-3 flex space-x-1 text-[10px] font-bold text-gray-400">
                    <span className="px-1 bg-gray-100 rounded">VISA</span>
                    <span className="px-1 bg-gray-100 rounded">MC</span>
                  </div>
                </div>
              </div>

              {/* Expiry & CVV */}
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-xs font-semibold text-gray-700 mb-1">Expiry</label>
                  <input
                    type="text"
                    value={cardExpiry}
                    onChange={(e) => setCardExpiry(e.target.value)}
                    placeholder="MM/YY"
                    maxLength={5}
                    className="w-full px-3.5 py-3 border border-gray-300 rounded-xl text-sm font-mono text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                  />
                </div>
                <div>
                  <label className="block text-xs font-semibold text-gray-700 mb-1">CVV</label>
                  <input
                    type="password"
                    value={cardCvv}
                    onChange={(e) => setCardCvv(e.target.value)}
                    placeholder="123"
                    maxLength={4}
                    className="w-full px-3.5 py-3 border border-gray-300 rounded-xl text-sm font-mono text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                  />
                </div>
              </div>

              {/* Cardholder Name */}
              <div>
                <label className="block text-xs font-semibold text-gray-700 mb-1">Cardholder Name</label>
                <input
                  type="text"
                  value={cardName}
                  onChange={(e) => setCardName(e.target.value)}
                  placeholder="Name on card"
                  className="w-full px-3.5 py-3 border border-gray-300 rounded-xl text-sm text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                />
              </div>

              {/* Save Card Checkbox */}
              <div className="flex items-start space-x-2 pt-1">
                <input
                  type="checkbox"
                  id="saveCard"
                  checked={saveCard}
                  onChange={(e) => setSaveCard(e.target.checked)}
                  className="mt-0.5 h-4 w-4 text-blue-600 border-gray-300 rounded focus:ring-blue-500"
                />
                <label htmlFor="saveCard" className="text-xs text-gray-700">
                  <span className="font-semibold block">Save card securely</span>
                  <span className="text-[11px] text-gray-400">For faster checkouts next time. CVV is never saved.</span>
                </label>
              </div>

              {/* Security Banner */}
              <div className="p-3 bg-blue-50/60 border border-blue-100 rounded-xl flex items-start space-x-2 text-[11px] text-blue-900">
                <ShieldCheck className="w-4 h-4 text-blue-600 shrink-0 mt-0.5" />
                <span>Your payment info is stored securely using banking-grade 256-bit encryption.</span>
              </div>
            </div>

            {/* Bottom Sticky Blue Button */}
            <div className="p-4 border-t border-gray-100 bg-white">
              <button
                onClick={() => handleInitiatePayment('CARD')}
                disabled={submitting}
                className="w-full py-3.5 bg-blue-600 hover:bg-blue-700 text-white font-bold text-sm rounded-xl shadow-md transition-colors flex items-center justify-center space-x-2"
              >
                <Lock className="w-4 h-4" />
                <span>Pay {formattedAmountShort}</span>
              </button>
            </div>
          </div>
        )}

      </div>
    </div>
  );
}
