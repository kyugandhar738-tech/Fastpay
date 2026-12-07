'use client';

import React, { useEffect, useState } from 'react';
import Link from 'next/link';
import {
  BarChart3,
  CheckCircle2,
  RotateCcw,
  Activity,
  AlertCircle,
  RefreshCw,
} from 'lucide-react';
import { merchantFetch, parseJsonSafely } from '../../lib/api';

interface DashboardSummary {
  totalPaymentsCount: number;
  totalVolumePaise: number;
  successfulVolumePaise: number;
  successRatePercent: number;
  refundsCount: number;
  refundsVolumePaise: number;
  methodCounts: Record<string, number>;
  recentPayments: Array<{
    id: string;
    orderId: string;
    amount: number;
    currency: string;
    method: string;
    provider?: string;
    status: string;
    createdAt?: string;
  }>;
}

function formatInr(paise: number): string {
  return (paise / 100).toLocaleString('en-IN', {
    style: 'currency',
    currency: 'INR',
    maximumFractionDigits: 2,
  });
}

export default function DashboardPage() {
  const [summary, setSummary] = useState<DashboardSummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  const loadSummary = async () => {
    setLoading(true);
    setError('');
    try {
      const res = await merchantFetch('/api/v1/merchant/dashboard-summary');
      const json = await parseJsonSafely<DashboardSummary>(res);
      if (!res.ok || !json?.success || !json.data) {
        throw new Error(json?.error?.message || `Failed to load dashboard metrics (HTTP ${res.status})`);
      }
      setSummary(json.data);
    } catch (err: any) {
      setError(err?.message || 'Unable to load merchant dashboard metrics.');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadSummary();
  }, []);

  const methodEntries = Object.entries(summary?.methodCounts || {});
  const totalMethodCount = methodEntries.reduce((sum, [, count]) => sum + count, 0);

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">Dashboard</h1>
          <p className="text-xs text-gray-500 mt-1">Live merchant payment and refund telemetry.</p>
        </div>
        <button
          onClick={loadSummary}
          className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white hover:bg-gray-50 flex items-center space-x-1.5 shadow-2xs"
        >
          <RefreshCw className={`w-3.5 h-3.5 text-gray-500 ${loading ? 'animate-spin' : ''}`} />
          <span>Refresh</span>
        </button>
      </div>

      {error && (
        <div className="p-3 bg-rose-50 border border-rose-200 text-rose-700 rounded-xl text-xs font-medium flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {/* TOP 4 STAT CARDS */}
      <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-4 gap-4">
        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-3">
          <div className="flex items-center justify-between">
            <span className="text-[11px] font-bold uppercase tracking-wider text-gray-400">TOTAL PAYMENTS</span>
            <BarChart3 className="w-4 h-4 text-gray-400" />
          </div>
          <h2 className="text-2xl font-extrabold text-gray-900 tracking-tight">
            {formatInr(summary?.totalVolumePaise || 0)}
          </h2>
          <span className="inline-flex items-center px-2 py-0.5 rounded-md text-[11px] font-semibold text-gray-700 bg-gray-100 border border-gray-200">
            {summary?.totalPaymentsCount || 0} transactions
          </span>
        </div>

        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-3">
          <div className="flex items-center justify-between">
            <span className="text-[11px] font-bold uppercase tracking-wider text-gray-400">SUCCESSFUL PAYMENTS</span>
            <CheckCircle2 className="w-4 h-4 text-gray-400" />
          </div>
          <h2 className="text-2xl font-extrabold text-gray-900 tracking-tight">
            {formatInr(summary?.successfulVolumePaise || 0)}
          </h2>
          <span className="inline-flex items-center px-2 py-0.5 rounded-md text-[11px] font-semibold text-blue-700 bg-blue-50 border border-blue-200">
            {summary?.successRatePercent ?? 0}% success rate
          </span>
        </div>

        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-3">
          <div className="flex items-center justify-between">
            <span className="text-[11px] font-bold uppercase tracking-wider text-gray-400">REFUNDS</span>
            <RotateCcw className="w-4 h-4 text-gray-400" />
          </div>
          <h2 className="text-2xl font-extrabold text-gray-900 tracking-tight">
            {formatInr(summary?.refundsVolumePaise || 0)}
          </h2>
          <span className="inline-flex items-center px-2 py-0.5 rounded-md text-[11px] font-semibold text-amber-700 bg-amber-50 border border-amber-200">
            {summary?.refundsCount || 0} refunds
          </span>
        </div>

        <div className="p-5 bg-white border border-gray-200 rounded-xl shadow-2xs space-y-3">
          <div className="flex items-center justify-between">
            <span className="text-[11px] font-bold uppercase tracking-wider text-gray-400">NET VOLUME</span>
            <Activity className="w-4 h-4 text-gray-400" />
          </div>
          <h2 className="text-2xl font-extrabold text-gray-900 tracking-tight">
            {formatInr(Math.max(0, (summary?.successfulVolumePaise || 0) - (summary?.refundsVolumePaise || 0)))}
          </h2>
          <Link href="/settlements" className="inline-flex items-center px-2 py-0.5 rounded-md text-[11px] font-semibold text-blue-600 bg-blue-50 border border-blue-200 hover:underline">
            View Settlements →
          </Link>
        </div>
      </div>

      {/* PAYMENT METHODS BREAKDOWN */}
      <div className="bg-white border border-gray-200 rounded-xl p-5 shadow-2xs space-y-4">
        <h3 className="font-bold text-sm text-gray-900">Payment Method Distribution</h3>
        {methodEntries.length === 0 ? (
          <p className="text-xs text-gray-400">No transactions recorded yet for this merchant.</p>
        ) : (
          <div className="grid grid-cols-1 sm:grid-cols-3 gap-4">
            {methodEntries.map(([method, count]) => {
              const pct = totalMethodCount > 0 ? Math.round((count * 1000) / totalMethodCount) / 10 : 0;
              return (
                <div key={method} className="p-4 rounded-xl bg-gray-50 border border-gray-200 space-y-2">
                  <div className="flex items-center justify-between text-xs font-bold">
                    <span className="text-gray-800">{method}</span>
                    <span className="text-blue-600">{pct}% ({count})</span>
                  </div>
                  <div className="w-full bg-gray-200 h-2 rounded-full overflow-hidden">
                    <div className="bg-blue-600 h-full" style={{ width: `${pct}%` }} />
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* RECENT PAYMENTS TABLE */}
      <div className="bg-white border border-gray-200 rounded-xl p-5 shadow-2xs space-y-4">
        <div className="flex items-center justify-between">
          <h3 className="font-bold text-base text-gray-900">Recent payments</h3>
          <Link href="/payments" className="text-xs font-semibold text-blue-600 hover:underline flex items-center space-x-1">
            <span>View all</span>
            <span>→</span>
          </Link>
        </div>

        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs border-collapse">
            <thead className="bg-gray-50/80 text-gray-400 uppercase font-bold text-[10px] tracking-wider border-b border-gray-100">
              <tr>
                <th className="py-3 px-4">PAYMENT ID</th>
                <th className="py-3 px-4">ORDER ID</th>
                <th className="py-3 px-4">AMOUNT</th>
                <th className="py-3 px-4">METHOD</th>
                <th className="py-3 px-4">PROVIDER</th>
                <th className="py-3 px-4">STATUS</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
              {loading ? (
                <tr>
                  <td colSpan={6} className="py-8 text-center text-gray-400 text-xs">
                    Loading recent payments...
                  </td>
                </tr>
              ) : (summary?.recentPayments || []).length === 0 ? (
                <tr>
                  <td colSpan={6} className="py-8 text-center text-gray-400 text-xs">
                    No payments yet. Create an order or open Customer Checkout to process your first transaction.
                  </td>
                </tr>
              ) : (
                (summary?.recentPayments || []).map((p) => (
                  <tr key={p.id} className="hover:bg-gray-50/60 transition-colors">
                    <td className="py-3.5 px-4 font-mono text-blue-600 font-semibold text-[11px] hover:underline">
                      <Link href={`/payments/${p.id}`}>{p.id}</Link>
                    </td>
                    <td className="py-3.5 px-4 font-mono text-gray-500 text-[11px]">{p.orderId}</td>
                    <td className="py-3.5 px-4 font-bold text-gray-900">{formatInr(p.amount)}</td>
                    <td className="py-3.5 px-4">
                      <span className="px-2 py-1 bg-gray-100 text-gray-700 rounded-md text-[10px] font-bold border border-gray-200">
                        {p.method}
                      </span>
                    </td>
                    <td className="py-3.5 px-4 font-mono text-gray-500 text-[11px]">{p.provider || '—'}</td>
                    <td className="py-3.5 px-4">
                      <span className={`inline-flex items-center px-2.5 py-0.5 rounded-full text-[10px] font-bold border ${
                        p.status === 'SUCCESS' || p.status === 'SETTLED'
                          ? 'text-emerald-700 bg-emerald-50 border-emerald-200'
                          : p.status === 'FAILED'
                          ? 'text-rose-700 bg-rose-50 border-rose-200'
                          : 'text-amber-700 bg-amber-50 border-amber-200'
                      }`}>
                        {p.status}
                      </span>
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}
