'use client';

import React, { useEffect, useMemo, useState } from 'react';
import { Search, Download, RefreshCw, AlertCircle } from 'lucide-react';
import { listOrders, OrderResponse } from '../../lib/api';

export default function OrdersPage() {
  const [orders, setOrders] = useState<OrderResponse[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [query, setQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState('ALL');

  const fetchOrders = async () => {
    setLoading(true);
    setError('');
    try {
      const rows = await listOrders();
      setOrders(rows);
    } catch (err: any) {
      setError(err?.message || 'Unable to load orders');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchOrders();
  }, []);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return orders.filter((o) => {
      if (statusFilter !== 'ALL' && (o.status || '').toUpperCase() !== statusFilter) return false;
      if (!q) return true;
      return (
        o.id.toLowerCase().includes(q) ||
        (o.receipt || '').toLowerCase().includes(q)
      );
    });
  }, [orders, query, statusFilter]);

  const paidCount = orders.filter((o) => o.status === 'PAID').length;
  const pendingCount = orders.filter((o) => o.status === 'CREATED' || o.status === 'ATTEMPTED').length;
  const avgOrderRupees = orders.length
    ? Math.round(orders.reduce((sum, o) => sum + (o.amount || 0), 0) / orders.length / 100)
    : 0;

  const handleExportCsv = () => {
    const lines = [
      'Order ID,Receipt,Amount (INR),Currency,Status,Created At',
      ...filtered.map((o) => [o.id, o.receipt || '', ((o.amount || 0) / 100).toFixed(2), o.currency, o.status, o.createdAt].join(',')),
    ];
    const blob = new Blob([lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = 'fastpay-orders.csv';
    a.click();
    URL.revokeObjectURL(url);
  };

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold text-gray-900">Orders Management</h1>
          <p className="text-xs text-gray-500 mt-1">Track live merchant orders, receipts, and settlement status</p>
        </div>

        <div className="flex items-center space-x-2">
          <button
            onClick={fetchOrders}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white flex items-center space-x-1.5 shadow-2xs hover:bg-gray-50"
          >
            <RefreshCw className={`w-3.5 h-3.5 text-gray-500 ${loading ? 'animate-spin' : ''}`} />
            <span>Refresh</span>
          </button>
          <button
            onClick={handleExportCsv}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white flex items-center space-x-1.5 shadow-2xs hover:bg-gray-50"
          >
            <Download className="w-3.5 h-3.5 text-gray-500" />
            <span>Export Orders</span>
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
        <div className="p-4 border border-gray-200 rounded-2xl bg-white shadow-2xs">
          <p className="text-xs text-gray-500 font-medium">Total Orders</p>
          <h2 className="text-2xl font-extrabold text-gray-900 mt-1">{orders.length}</h2>
        </div>

        <div className="p-4 border border-gray-200 rounded-2xl bg-white shadow-2xs">
          <p className="text-xs text-gray-500 font-medium">Paid Orders</p>
          <h2 className="text-2xl font-extrabold text-gray-900 mt-1">{paidCount}</h2>
        </div>

        <div className="p-4 border border-gray-200 rounded-2xl bg-white shadow-2xs">
          <p className="text-xs text-gray-500 font-medium">Pending / Attempted</p>
          <h2 className="text-2xl font-extrabold text-gray-900 mt-1">{pendingCount}</h2>
        </div>

        <div className="p-4 border border-gray-200 rounded-2xl bg-white shadow-2xs">
          <p className="text-xs text-gray-500 font-medium">Average Order Value</p>
          <h2 className="text-2xl font-extrabold text-gray-900 mt-1">₹{avgOrderRupees.toLocaleString('en-IN')}</h2>
        </div>
      </div>

      <div className="p-4 border border-gray-200 rounded-2xl bg-white shadow-2xs space-y-4">
        <div className="flex items-center space-x-3">
          <div className="relative flex-1">
            <Search className="w-4 h-4 text-gray-400 absolute left-3.5 top-3" />
            <input
              type="text"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Search by Order ID or Receipt..."
              className="w-full pl-10 pr-4 py-2 bg-gray-50 border border-gray-200 rounded-xl text-xs text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
            />
          </div>
          <select
            value={statusFilter}
            onChange={(e) => setStatusFilter(e.target.value)}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white"
          >
            <option value="ALL">All Statuses</option>
            <option value="PAID">PAID</option>
            <option value="ATTEMPTED">ATTEMPTED</option>
            <option value="CREATED">CREATED</option>
          </select>
        </div>

        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-gray-50 text-gray-500 uppercase font-semibold text-[10px] tracking-wider border-b border-gray-200">
              <tr>
                <th className="py-3 px-4">Order ID</th>
                <th className="py-3 px-4">Receipt</th>
                <th className="py-3 px-4">Amount</th>
                <th className="py-3 px-4">Currency</th>
                <th className="py-3 px-4">Status</th>
                <th className="py-3 px-4">Date</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
              {loading ? (
                <tr>
                  <td colSpan={6} className="py-8 text-center text-gray-400 text-xs">
                    Loading live orders...
                  </td>
                </tr>
              ) : filtered.length === 0 ? (
                <tr>
                  <td colSpan={6} className="py-8 text-center text-gray-400 text-xs">
                    No matching orders found.
                  </td>
                </tr>
              ) : (
                filtered.map((ord) => (
                  <tr key={ord.id} className="hover:bg-gray-50 transition-colors">
                    <td className="py-3.5 px-4 font-mono font-bold text-blue-600">{ord.id}</td>
                    <td className="py-3.5 px-4 font-mono text-gray-500">{ord.receipt || '—'}</td>
                    <td className="py-3.5 px-4 font-bold text-gray-900">
                      ₹{((ord.amount || 0) / 100).toLocaleString('en-IN', { minimumFractionDigits: 2 })}
                    </td>
                    <td className="py-3.5 px-4">{ord.currency}</td>
                    <td className="py-3.5 px-4">
                      <span className={`px-2 py-0.5 rounded-md text-[10px] font-bold ${
                        ord.status === 'PAID'
                          ? 'text-emerald-700 bg-emerald-100'
                          : ord.status === 'ATTEMPTED'
                          ? 'text-amber-700 bg-amber-100'
                          : 'text-blue-700 bg-blue-100'
                      }`}>
                        {ord.status}
                      </span>
                    </td>
                    <td className="py-3.5 px-4 text-gray-500">
                      {ord.createdAt ? new Date(ord.createdAt).toLocaleString('en-IN') : '—'}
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
