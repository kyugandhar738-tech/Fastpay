'use client';

import React, { useEffect, useMemo, useState } from 'react';
import Link from 'next/link';
import {
  Search,
  Download,
  Plus,
  AlertCircle,
  RefreshCw,
} from 'lucide-react';
import { listPayments, PaymentResponse } from '../../lib/api';

function formatRupees(paise?: number): string {
  return ((paise || 0) / 100).toLocaleString('en-IN', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  });
}

function mapStatusType(status: string): 'success' | 'pending' | 'failed' | 'refunded' {
  const s = (status || '').toUpperCase();
  if (s === 'SUCCESS' || s === 'CAPTURED' || s === 'SETTLED' || s === 'SETTLEMENT_PENDING') return 'success';
  if (s === 'REFUNDED' || s === 'PARTIALLY_REFUNDED') return 'refunded';
  if (s === 'FAILED') return 'failed';
  return 'pending';
}

export default function PaymentsListPage() {
  const [payments, setPayments] = useState<PaymentResponse[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [searchQuery, setSearchQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState('All');
  const [methodFilter, setMethodFilter] = useState('All');

  const fetchPayments = async () => {
    setLoading(true);
    setError('');
    try {
      const rows = await listPayments();
      setPayments(rows);
    } catch (err: any) {
      setError(err?.message || 'Unable to load payments');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchPayments();
  }, []);

  const filtered = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    return payments.filter((p) => {
      if (statusFilter !== 'All' && (p.status || '').toUpperCase() !== statusFilter) return false;
      if (methodFilter !== 'All' && (p.method || '').toUpperCase() !== methodFilter) return false;
      if (!q) return true;
      return (
        p.id.toLowerCase().includes(q) ||
        (p.orderId || '').toLowerCase().includes(q) ||
        (p.providerPaymentId || '').toLowerCase().includes(q) ||
        (p.vpa || '').toLowerCase().includes(q)
      );
    });
  }, [payments, searchQuery, statusFilter, methodFilter]);

  const handleExportCsv = () => {
    const header = ['Payment ID', 'Order ID', 'Amount (INR)', 'Method', 'Provider', 'Status', 'Created At'];
    const lines = [
      header.join(','),
      ...filtered.map((p) =>
        [
          p.id,
          p.orderId,
          ((p.amount || 0) / 100).toFixed(2),
          p.method || '',
          p.provider || '',
          p.status,
          p.createdAt || '',
        ].join(',')
      ),
    ];
    const blob = new Blob([lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'fastpay-payments.csv';
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="space-y-5">
      {/* PAGE HEADER ROW */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">Payments</h1>
          <p className="text-xs text-gray-500 mt-1">Manage and track all your live transactions.</p>
        </div>

        {/* RIGHT ACTIONS */}
        <div className="flex items-center space-x-3">
          <button
            onClick={fetchPayments}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white hover:bg-gray-50 flex items-center space-x-1.5 shadow-2xs transition-colors"
          >
            <RefreshCw className={`w-3.5 h-3.5 text-gray-500 ${loading ? 'animate-spin' : ''}`} />
            <span>Refresh</span>
          </button>

          <button
            onClick={handleExportCsv}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white hover:bg-gray-50 flex items-center space-x-1.5 shadow-2xs transition-colors"
          >
            <Download className="w-3.5 h-3.5 text-gray-500" />
            <span>Export</span>
          </button>

          <Link
            href="/links/create"
            className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-xl text-xs font-bold flex items-center space-x-1.5 shadow-xs transition-colors"
          >
            <Plus className="w-4 h-4" />
            <span>Create Payment</span>
          </Link>
        </div>
      </div>

      {error && (
        <div className="p-3 bg-rose-50 border border-rose-200 text-rose-700 rounded-xl text-xs font-medium flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {/* FILTER BAR */}
      <div className="p-4 bg-white border border-gray-200 rounded-xl shadow-2xs flex flex-wrap items-center justify-between gap-3">
        <div className="relative flex-1 min-w-[240px]">
          <Search className="w-4 h-4 text-gray-400 absolute left-3.5 top-2.5" />
          <input
            type="text"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Search payment ID, order ID, provider ref, VPA..."
            className="w-full pl-9 pr-4 py-1.5 bg-gray-50 border border-gray-200 rounded-lg text-xs text-gray-900 placeholder-gray-400 focus:outline-none focus:ring-2 focus:ring-blue-600 focus:bg-white"
          />
        </div>

        <div className="flex flex-wrap items-center space-x-2 text-xs">
          <select
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
            className="px-3 py-1.5 border border-gray-200 rounded-lg bg-white text-gray-700 font-medium"
          >
            <option value="All">Status: All</option>
            <option value="SUCCESS">SUCCESS</option>
            <option value="PROCESSING">PROCESSING</option>
            <option value="PENDING">PENDING</option>
            <option value="FAILED">FAILED</option>
            <option value="REFUNDED">REFUNDED</option>
            <option value="PARTIALLY_REFUNDED">PARTIALLY_REFUNDED</option>
          </select>

          <select
            value={methodFilter}
            onChange={(e) => setMethodFilter(e.target.value)}
            className="px-3 py-1.5 border border-gray-200 rounded-lg bg-white text-gray-700 font-medium"
          >
            <option value="All">Method: All</option>
            <option value="UPI">UPI</option>
            <option value="CARD">CARD</option>
            <option value="NETBANKING">NETBANKING</option>
          </select>
        </div>
      </div>

      {/* TABLE */}
      <div className="bg-white border border-gray-200 rounded-xl shadow-2xs overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-gray-50/80 text-gray-400 uppercase font-bold text-[10px] tracking-wider border-b border-gray-200">
              <tr>
                <th className="py-3 px-4">PAYMENT ID</th>
                <th className="py-3 px-4">ORDER ID</th>
                <th className="py-3 px-4">PROVIDER / VPA</th>
                <th className="py-3 px-4">AMOUNT (₹)</th>
                <th className="py-3 px-4">METHOD</th>
                <th className="py-3 px-4">STATUS</th>
                <th className="py-3 px-4">CREATED DATE</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
              {loading ? (
                <tr>
                  <td colSpan={7} className="py-10 text-center text-gray-400 text-xs">
                    Loading live merchant payments...
                  </td>
                </tr>
              ) : filtered.length === 0 ? (
                <tr>
                  <td colSpan={7} className="py-10 text-center text-gray-400 text-xs">
                    No matching payments found.
                  </td>
                </tr>
              ) : (
                filtered.map((p) => {
                  const statusType = mapStatusType(p.status);
                  return (
                    <tr key={p.id} className="hover:bg-gray-50/60 transition-colors">
                      <td className="py-3.5 px-4 font-mono font-bold text-blue-600 hover:underline">
                        <Link href={`/payments/${p.id}`}>{p.id}</Link>
                      </td>
                      <td className="py-3.5 px-4 font-mono text-gray-500">{p.orderId}</td>
                      <td className="py-3.5 px-4 text-gray-600 font-mono text-[11px]">
                        {p.vpa || p.provider || '—'}
                      </td>
                      <td className="py-3.5 px-4 font-bold text-gray-900">₹{formatRupees(p.amount)}</td>
                      <td className="py-3.5 px-4">
                        <span className="px-2 py-0.5 bg-gray-100 text-gray-700 rounded text-[10px] font-semibold border border-gray-200">
                          {p.method || 'N/A'}
                        </span>
                      </td>
                      <td className="py-3.5 px-4">
                        {statusType === 'success' && (
                          <span className="px-2.5 py-0.5 rounded-full text-[10px] font-bold text-emerald-700 bg-emerald-50 border border-emerald-200">
                            {p.status}
                          </span>
                        )}
                        {statusType === 'pending' && (
                          <span className="px-2.5 py-0.5 rounded-full text-[10px] font-bold text-amber-700 bg-amber-50 border border-amber-200">
                            {p.status}
                          </span>
                        )}
                        {statusType === 'failed' && (
                          <span className="px-2.5 py-0.5 rounded-full text-[10px] font-bold text-rose-700 bg-rose-50 border border-rose-200">
                            {p.status}
                          </span>
                        )}
                        {statusType === 'refunded' && (
                          <span className="px-2.5 py-0.5 rounded-full text-[10px] font-bold text-slate-600 bg-slate-100 border border-slate-200">
                            {p.status}
                          </span>
                        )}
                      </td>
                      <td className="py-3.5 px-4 text-gray-500 text-[11px]">
                        {p.createdAt ? new Date(p.createdAt).toLocaleString('en-IN') : '—'}
                      </td>
                    </tr>
                  );
                })
              )}
            </tbody>
          </table>
        </div>

        <div className="p-4 bg-gray-50/50 border-t border-gray-100 flex items-center justify-between text-xs text-gray-500">
          <span>Showing {filtered.length} of {payments.length} payments</span>
        </div>
      </div>
    </div>
  );
}
