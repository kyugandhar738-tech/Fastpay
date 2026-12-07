'use client';

import React, { useEffect, useMemo, useState } from 'react';
import Link from 'next/link';
import { Plus, Search, AlertCircle, X, RefreshCw } from 'lucide-react';
import { createRefund, merchantFetch, parseJsonSafely } from '../../lib/api';

interface MerchantRefundRow {
  id: string;
  paymentId: string;
  amount: number;
  currency: string;
  status: string;
  reason?: string;
  createdAt?: string;
}

export default function RefundsPage() {
  const [refunds, setRefunds] = useState<MerchantRefundRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [searchQuery, setSearchQuery] = useState('');

  const [showModal, setShowModal] = useState(false);
  const [paymentIdInput, setPaymentIdInput] = useState('');
  const [amountRupees, setAmountRupees] = useState('');
  const [reason, setReason] = useState('CUSTOMER_REQUEST');
  const [submitting, setSubmitting] = useState(false);

  const fetchRefunds = async () => {
    setLoading(true);
    setError('');
    try {
      const res = await merchantFetch('/api/v1/merchant/refunds');
      const json = await parseJsonSafely<MerchantRefundRow[]>(res);
      if (!res.ok || !json?.success) {
        throw new Error(json?.error?.message || `Failed to load refunds (HTTP ${res.status})`);
      }
      setRefunds(json.data || []);
    } catch (err: any) {
      setError(err?.message || 'Unable to load refunds');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchRefunds();
  }, []);

  const filtered = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return refunds;
    return refunds.filter(
      (r) =>
        r.id.toLowerCase().includes(q) ||
        r.paymentId.toLowerCase().includes(q) ||
        (r.reason || '').toLowerCase().includes(q)
    );
  }, [refunds, searchQuery]);

  const totalPaise = refunds.reduce((sum, r) => sum + (r.amount || 0), 0);
  const pendingCount = refunds.filter((r) => r.status === 'REFUND_PENDING' || r.status === 'UNKNOWN').length;
  const failedCount = refunds.filter((r) => r.status === 'REFUND_FAILED' || r.status === 'FAILED').length;

  const handleSubmitRefund = async (e: React.FormEvent) => {
    e.preventDefault();
    const paise = Math.round(parseFloat(amountRupees) * 100);
    if (!paymentIdInput.trim() || isNaN(paise) || paise < 100) {
      setError('Valid payment ID and refund amount (>= ₹1.00) are required');
      return;
    }
    setSubmitting(true);
    setError('');
    try {
      await createRefund(paymentIdInput.trim(), paise, reason);
      setShowModal(false);
      setPaymentIdInput('');
      setAmountRupees('');
      await fetchRefunds();
    } catch (err: any) {
      setError(err?.message || 'Unable to submit refund');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">Refunds</h1>
          <p className="text-xs text-gray-500 mt-1">Manage and track live customer refunds.</p>
        </div>

        <div className="flex items-center space-x-2">
          <button
            onClick={fetchRefunds}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white hover:bg-gray-50 flex items-center space-x-1.5"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
            <span>Refresh</span>
          </button>
          <button
            onClick={() => setShowModal(true)}
            className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-xl text-xs font-bold shadow-xs transition-colors flex items-center space-x-1.5"
          >
            <Plus className="w-4 h-4" />
            <span>Refund Payment</span>
          </button>
        </div>
      </div>

      {error && (
        <div className="p-3 bg-rose-50 border border-rose-200 text-rose-700 rounded-xl text-xs font-medium flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      <div className="grid grid-cols-1 md:grid-cols-4 gap-4">
        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-2">
          <span className="text-[10px] font-bold uppercase tracking-wider text-gray-400">Total Refunds</span>
          <h2 className="text-2xl font-extrabold text-gray-900">
            ₹{(totalPaise / 100).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
          </h2>
        </div>

        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-2">
          <span className="text-[10px] font-bold uppercase tracking-wider text-gray-400">Refund Count</span>
          <h2 className="text-2xl font-extrabold text-gray-900">{refunds.length}</h2>
        </div>

        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-2">
          <span className="text-[10px] font-bold uppercase tracking-wider text-gray-400">Pending / Unknown</span>
          <h2 className="text-2xl font-extrabold text-gray-900">{pendingCount}</h2>
        </div>

        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-2">
          <span className="text-[10px] font-bold uppercase tracking-wider text-gray-400">Failed Refunds</span>
          <h2 className="text-2xl font-extrabold text-gray-900">{failedCount}</h2>
        </div>
      </div>

      <div className="bg-white border border-gray-200 rounded-xl shadow-2xs overflow-hidden space-y-4 p-5">
        <div className="relative flex-1 max-w-md">
          <Search className="w-3.5 h-3.5 text-gray-400 absolute left-3 top-2.5" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Search Refund ID, Payment ID, Reason..."
            className="w-full pl-8 pr-3 py-1.5 bg-gray-50 border border-gray-200 rounded-lg text-xs text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
          />
        </div>

        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-gray-50/80 text-gray-400 uppercase font-bold text-[10px] tracking-wider border-b border-gray-200">
              <tr>
                <th className="py-3 px-4">REFUND ID</th>
                <th className="py-3 px-4">PAYMENT ID</th>
                <th className="py-3 px-4">REASON</th>
                <th className="py-3 px-4">AMOUNT</th>
                <th className="py-3 px-4">STATUS</th>
                <th className="py-3 px-4">CREATED</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
              {loading ? (
                <tr>
                  <td colSpan={6} className="py-8 text-center text-gray-400 text-xs">
                    Loading live refunds...
                  </td>
                </tr>
              ) : filtered.length === 0 ? (
                <tr>
                  <td colSpan={6} className="py-8 text-center text-gray-400 text-xs">
                    No refunds found.
                  </td>
                </tr>
              ) : (
                filtered.map((r) => (
                  <tr key={r.id} className="hover:bg-gray-50/60 transition-colors">
                    <td className="py-3.5 px-4 font-mono font-bold text-blue-600">{r.id}</td>
                    <td className="py-3.5 px-4 font-mono text-gray-600 hover:underline">
                      <Link href={`/payments/${r.paymentId}`}>{r.paymentId}</Link>
                    </td>
                    <td className="py-3.5 px-4 text-gray-600">{r.reason || '—'}</td>
                    <td className="py-3.5 px-4 font-bold text-gray-900">
                      ₹{((r.amount || 0) / 100).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                    </td>
                    <td className="py-3.5 px-4">
                      <span className={`px-2.5 py-0.5 rounded-full text-[10px] font-bold border ${
                        r.status === 'REFUNDED' || r.status === 'PARTIALLY_REFUNDED'
                          ? 'text-emerald-700 bg-emerald-50 border-emerald-200'
                          : r.status === 'REFUND_FAILED' || r.status === 'FAILED'
                          ? 'text-rose-700 bg-rose-50 border-rose-200'
                          : 'text-amber-700 bg-amber-50 border-amber-200'
                      }`}>
                        {r.status}
                      </span>
                    </td>
                    <td className="py-3.5 px-4 text-gray-500 text-[11px]">
                      {r.createdAt ? new Date(r.createdAt).toLocaleString('en-IN') : '—'}
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>

      {showModal && (
        <div className="fixed inset-0 bg-slate-900/60 backdrop-blur-xs z-50 flex items-center justify-center p-4">
          <form onSubmit={handleSubmitRefund} className="bg-white border border-gray-200 rounded-2xl w-full max-w-md p-6 shadow-2xl space-y-4">
            <div className="flex items-center justify-between border-b border-gray-100 pb-3">
              <h3 className="font-bold text-sm text-gray-900">Issue Refund</h3>
              <button type="button" onClick={() => setShowModal(false)} className="text-gray-400 hover:text-gray-700">
                <X className="w-5 h-5" />
              </button>
            </div>
            <div className="space-y-3 text-xs">
              <div>
                <label className="block font-bold text-gray-700 mb-1">Payment ID (UUID) *</label>
                <input
                  type="text"
                  value={paymentIdInput}
                  onChange={(e) => setPaymentIdInput(e.target.value)}
                  placeholder="xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
                  className="w-full p-2.5 border border-gray-200 rounded-lg font-mono text-gray-900"
                  required
                />
              </div>
              <div>
                <label className="block font-bold text-gray-700 mb-1">Amount (₹) *</label>
                <input
                  type="number"
                  step="0.01"
                  min="1"
                  value={amountRupees}
                  onChange={(e) => setAmountRupees(e.target.value)}
                  className="w-full p-2.5 border border-gray-200 rounded-lg font-bold text-gray-900"
                  required
                />
              </div>
              <div>
                <label className="block font-bold text-gray-700 mb-1">Reason</label>
                <input
                  type="text"
                  value={reason}
                  onChange={(e) => setReason(e.target.value)}
                  className="w-full p-2.5 border border-gray-200 rounded-lg text-gray-900"
                />
              </div>
            </div>
            <div className="flex items-center justify-end space-x-2 pt-3 border-t border-gray-100 text-xs">
              <button
                type="button"
                onClick={() => setShowModal(false)}
                className="px-4 py-2 border border-gray-200 rounded-lg font-semibold text-gray-700"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={submitting}
                className="px-5 py-2 bg-blue-600 hover:bg-blue-700 text-white font-bold rounded-lg disabled:opacity-60"
              >
                {submitting ? 'Submitting...' : 'Submit Refund'}
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}
