'use client';

import React, { useEffect, useState } from 'react';
import { useRouter, useParams } from 'next/navigation';
import { createRefund, getPayment, getRefunds, PaymentResponse, RefundResponse } from '../../../lib/api';
import { ArrowLeft, RotateCcw, AlertCircle, X, CheckCircle2 } from 'lucide-react';

export default function PaymentDetailsPage() {
  const router = useRouter();
  const params = useParams();
  const paymentId = params?.id as string;

  const [payment, setPayment] = useState<PaymentResponse | null>(null);
  const [refunds, setRefunds] = useState<RefundResponse[]>([]);
  const [loading, setLoading] = useState<boolean>(true);
  const [error, setError] = useState<string>('');

  const [showRefundModal, setShowRefundModal] = useState<boolean>(false);
  const [refundRupees, setRefundRupees] = useState<string>('');
  const [refundReason, setRefundReason] = useState<string>('CUSTOMER_REQUEST');
  const [refundSubmitting, setRefundSubmitting] = useState<boolean>(false);
  const [refundError, setRefundError] = useState<string>('');
  const [refundSuccess, setRefundSuccess] = useState<string>('');

  const loadPaymentDetails = async () => {
    if (!paymentId) return;
    setLoading(true);
    setError('');
    try {
      const [payData, refundList] = await Promise.all([
        getPayment(paymentId),
        getRefunds(paymentId).catch(() => []),
      ]);
      setPayment(payData);
      setRefunds(refundList);
      setRefundRupees(((payData.amount || 0) / 100).toFixed(2));
    } catch (err: any) {
      setError(err?.message || 'Unable to load payment details.');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadPaymentDetails();
  }, [paymentId]);

  const currentStatus = payment?.status || 'UNKNOWN';
  const isRefundable = currentStatus === 'SUCCESS' || currentStatus === 'PARTIALLY_REFUNDED';

  const handleIssueRefund = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!payment) return;
    const amtPaise = Math.round(parseFloat(refundRupees) * 100);
    if (isNaN(amtPaise) || amtPaise < 100) {
      setRefundError('Refund amount must be at least ₹1.00');
      return;
    }
    setRefundSubmitting(true);
    setRefundError('');
    try {
      const created = await createRefund(payment.id, amtPaise, refundReason);
      setRefundSuccess(`Refund ${created.id} submitted (${created.status}).`);
      setShowRefundModal(false);
      await loadPaymentDetails();
    } catch (err: any) {
      setRefundError(err?.message || 'Refund submission failed');
    } finally {
      setRefundSubmitting(false);
    }
  };

  if (loading) {
    return (
      <div className="max-w-4xl mx-auto p-10 text-center text-xs text-gray-500">
        Loading payment details...
      </div>
    );
  }

  if (error || !payment) {
    return (
      <div className="max-w-4xl mx-auto space-y-4">
        <button onClick={() => router.back()} className="p-2 text-gray-500 hover:text-gray-900 rounded-lg hover:bg-gray-100">
          <ArrowLeft className="w-5 h-5" />
        </button>
        <div className="p-5 bg-rose-50 border border-rose-200 rounded-xl text-xs text-rose-800 flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error || 'Payment not found'}</span>
        </div>
      </div>
    );
  }

  const formattedAmount = ((payment.amount || 0) / 100).toLocaleString('en-IN', {
    style: 'currency',
    currency: payment.currency || 'INR',
    minimumFractionDigits: 2,
  });

  return (
    <div className="space-y-6 max-w-4xl mx-auto font-sans">
      {/* PAGE HEADER */}
      <div className="flex items-center justify-between">
        <div className="flex items-center space-x-3">
          <button onClick={() => router.back()} className="p-2 text-gray-500 hover:text-gray-900 rounded-lg hover:bg-gray-100 transition-colors">
            <ArrowLeft className="w-5 h-5" />
          </button>
          <div>
            <div className="flex items-center space-x-2">
              <h1 className="text-xl font-bold text-gray-900 tracking-tight font-mono">{payment.id}</h1>
              <span className={`px-2.5 py-0.5 rounded-full text-[10px] font-bold ${
                currentStatus === 'SUCCESS'
                  ? 'text-emerald-700 bg-emerald-50 border border-emerald-200'
                  : currentStatus === 'FAILED'
                  ? 'text-rose-700 bg-rose-50 border border-rose-200'
                  : currentStatus === 'REFUNDED' || currentStatus === 'PARTIALLY_REFUNDED'
                  ? 'text-purple-700 bg-purple-50 border border-purple-200'
                  : 'text-amber-700 bg-amber-50 border border-amber-200'
              }`}>
                ● {currentStatus}
              </span>
            </div>
            <p className="text-xs text-gray-500 mt-0.5">
              Created on {payment.createdAt ? new Date(payment.createdAt).toLocaleString('en-IN') : '—'}
            </p>
          </div>
        </div>

        <div className="flex items-center space-x-2">
          {isRefundable ? (
            <button
              onClick={() => {
                setRefundError('');
                setShowRefundModal(true);
              }}
              className="px-3.5 py-2 border border-rose-200 text-rose-700 rounded-xl text-xs font-bold bg-rose-50 hover:bg-rose-100 flex items-center space-x-1.5 shadow-2xs cursor-pointer"
            >
              <RotateCcw className="w-3.5 h-3.5" />
              <span>Issue Refund</span>
            </button>
          ) : (
            <button
              disabled
              title={`Refunds not permitted for payment status: ${currentStatus}`}
              className="px-3.5 py-2 border border-gray-200 text-gray-400 rounded-xl text-xs font-bold bg-gray-100 flex items-center space-x-1.5 cursor-not-allowed opacity-60"
            >
              <RotateCcw className="w-3.5 h-3.5" />
              <span>Issue Refund ({currentStatus})</span>
            </button>
          )}
        </div>
      </div>

      {refundSuccess && (
        <div className="p-3 bg-emerald-50 border border-emerald-200 text-emerald-800 rounded-xl text-xs font-medium flex items-center space-x-2">
          <CheckCircle2 className="w-4 h-4 text-emerald-600 shrink-0" />
          <span>{refundSuccess}</span>
        </div>
      )}

      {/* TOP SUMMARY BANNER */}
      <div className="p-6 bg-white border border-gray-200 rounded-xl shadow-2xs flex flex-col md:flex-row items-start md:items-center justify-between gap-4">
        <div>
          <p className="text-xs font-bold uppercase tracking-wider text-gray-400">Total Amount Charged</p>
          <h2 className="text-3xl font-extrabold text-gray-900 mt-1">{formattedAmount}</h2>
          <p className="text-xs text-gray-500 font-medium mt-1">
            Order ID: <span className="font-mono text-gray-800 font-bold">{payment.orderId}</span>
          </p>
        </div>

        <div className="p-4 bg-gray-50 border border-gray-200 rounded-lg text-xs space-y-1">
          <p className="text-gray-500">Method: <span className="font-bold text-gray-900">{payment.method || '—'}</span></p>
          <p className="text-gray-500">Provider: <span className="font-mono text-gray-800">{payment.provider || '—'}</span></p>
          <p className="text-gray-500">Provider Ref: <span className="font-mono text-gray-800">{payment.providerPaymentId || '—'}</span></p>
          {payment.vpa && <p className="text-gray-500">VPA: <span className="font-mono text-gray-800">{payment.vpa}</span></p>}
        </div>
      </div>

      {/* REFUND HISTORY */}
      <div className="p-6 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-4">
        <h3 className="font-bold text-sm text-gray-900 border-b border-gray-100 pb-3">Refund History</h3>
        {refunds.length === 0 ? (
          <p className="text-xs text-gray-400">No refunds issued for this payment.</p>
        ) : (
          <div className="divide-y divide-gray-100 text-xs">
            {refunds.map((r) => (
              <div key={r.id} className="py-3 flex items-center justify-between">
                <div>
                  <p className="font-mono font-bold text-gray-900">{r.id}</p>
                  <p className="text-[11px] text-gray-500">{r.reason || 'CUSTOMER_REQUEST'}</p>
                </div>
                <div className="text-right">
                  <p className="font-bold text-gray-900">₹{((r.amount || 0) / 100).toFixed(2)}</p>
                  <span className="text-[10px] font-bold px-2 py-0.5 rounded bg-gray-100 text-gray-700">{r.status}</span>
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {showRefundModal && (
        <div className="fixed inset-0 bg-slate-900/60 backdrop-blur-xs z-50 flex items-center justify-center p-4">
          <form onSubmit={handleIssueRefund} className="bg-white border border-gray-200 rounded-2xl w-full max-w-md p-6 shadow-2xl space-y-4">
            <div className="flex items-center justify-between border-b border-gray-100 pb-3">
              <h3 className="font-bold text-sm text-gray-900">Issue Refund</h3>
              <button type="button" onClick={() => setShowRefundModal(false)} className="text-gray-400 hover:text-gray-700">
                <X className="w-5 h-5" />
              </button>
            </div>
            {refundError && (
              <div className="p-2.5 bg-rose-50 border border-rose-200 text-rose-700 rounded-lg text-xs">
                {refundError}
              </div>
            )}
            <div className="space-y-3 text-xs">
              <div>
                <label className="block font-bold text-gray-700 mb-1">Refund Amount (₹) *</label>
                <input
                  type="number"
                  step="0.01"
                  min="1"
                  value={refundRupees}
                  onChange={(e) => setRefundRupees(e.target.value)}
                  className="w-full p-2.5 border border-gray-200 rounded-lg font-bold text-gray-900"
                  required
                />
              </div>
              <div>
                <label className="block font-bold text-gray-700 mb-1">Reason</label>
                <input
                  type="text"
                  value={refundReason}
                  onChange={(e) => setRefundReason(e.target.value)}
                  className="w-full p-2.5 border border-gray-200 rounded-lg text-gray-900"
                />
              </div>
            </div>
            <div className="flex items-center justify-end space-x-2 pt-3 border-t border-gray-100 text-xs">
              <button
                type="button"
                onClick={() => setShowRefundModal(false)}
                className="px-4 py-2 border border-gray-200 rounded-lg font-semibold text-gray-700"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={refundSubmitting}
                className="px-5 py-2 bg-rose-600 hover:bg-rose-700 text-white font-bold rounded-lg disabled:opacity-60"
              >
                {refundSubmitting ? 'Submitting...' : 'Confirm Refund'}
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}
