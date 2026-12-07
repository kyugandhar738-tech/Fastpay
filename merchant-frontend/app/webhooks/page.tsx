'use client';

import React, { useEffect, useState } from 'react';
import { Plus, X, AlertCircle, CheckCircle2 } from 'lucide-react';
import { merchantFetch, parseJsonSafely } from '../../lib/api';

export default function WebhooksPage() {
  const [webhooks, setWebhooks] = useState<any[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [showModal, setShowModal] = useState(false);
  const [webhookUrl, setWebhookUrl] = useState('');
  const [saving, setSaving] = useState(false);
  const [createdSecret, setCreatedSecret] = useState<string | null>(null);

  const fetchWebhooks = async () => {
    setError('');
    try {
      const res = await merchantFetch('/api/v1/merchant/webhooks');
      const data = await parseJsonSafely<any[]>(res);
      if (!res.ok || !data?.success) {
        throw new Error(data?.error?.message || `Failed to load webhooks (HTTP ${res.status})`);
      }
      setWebhooks(data.data || []);
    } catch (err: any) {
      setError(err?.message || 'Failed to load webhooks');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchWebhooks();
  }, []);

  const handleCreateWebhook = async (e: React.FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setError('');
    try {
      const res = await merchantFetch('/api/v1/merchant/webhooks', {
        method: 'POST',
        body: JSON.stringify({ url: webhookUrl.trim() }),
      });
      const json = await parseJsonSafely<any>(res);
      if (!res.ok || !json?.success || !json.data) {
        throw new Error(json?.error?.message || `Failed to create webhook (HTTP ${res.status})`);
      }
      setCreatedSecret(json.data.secret || null);
      setWebhookUrl('');
      setShowModal(false);
      await fetchWebhooks();
    } catch (err: any) {
      setError(err?.message || 'Unable to register webhook endpoint');
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="space-y-6">
      {/* PAGE HEADER */}
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">Webhooks</h1>
          <p className="text-xs text-gray-500 mt-1">Manage endpoints receiving real-time event notifications.</p>
        </div>

        <button
          onClick={() => setShowModal(true)}
          className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-xl text-xs font-bold shadow-xs transition-colors flex items-center space-x-1.5"
        >
          <Plus className="w-4 h-4" />
          <span>Add webhook</span>
        </button>
      </div>

      {error && (
        <div className="p-3 bg-rose-50 border border-rose-200 text-rose-700 rounded-xl text-xs font-medium flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {createdSecret && (
        <div className="p-4 bg-emerald-50 border border-emerald-200 text-emerald-900 rounded-xl text-xs space-y-1">
          <div className="flex items-center justify-between">
            <span className="font-bold flex items-center space-x-1.5">
              <CheckCircle2 className="w-4 h-4 text-emerald-600" />
              <span>Webhook registered. Save your signing secret (shown once):</span>
            </span>
            <button onClick={() => setCreatedSecret(null)} className="text-emerald-700 hover:underline font-semibold">
              Dismiss
            </button>
          </div>
          <p className="font-mono font-bold text-emerald-950 break-all">{createdSecret}</p>
        </div>
      )}

      {/* WEBHOOKS TABLE IN BOX SHAPE CONTAINER */}
      <div className="bg-white border border-gray-200 rounded-xl shadow-2xs overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full text-left text-xs">
            <thead className="bg-gray-50/80 text-gray-400 uppercase font-bold text-[10px] tracking-wider border-b border-gray-200">
              <tr>
                <th className="py-3 px-4">ENDPOINT</th>
                <th className="py-3 px-4">EVENTS</th>
                <th className="py-3 px-4">STATUS</th>
                <th className="py-3 px-4">LAST DELIVERY</th>
                <th className="py-3 px-4">SUCCESS RATE (24H)</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
              {loading ? (
                <tr>
                  <td colSpan={5} className="py-8 text-center text-gray-400 text-xs">
                    Loading live webhooks configuration...
                  </td>
                </tr>
              ) : webhooks.length === 0 ? (
                <tr>
                  <td colSpan={5} className="py-8 text-center text-gray-400 text-xs">
                    No webhooks configured yet. Click "Add webhook" to register an endpoint.
                  </td>
                </tr>
              ) : (
                webhooks.map((w) => (
                  <tr key={w.id} className="hover:bg-gray-50/60 transition-colors">
                    <td className="py-4 px-4">
                      <p className="font-bold text-gray-900 font-mono hover:text-blue-600 cursor-pointer">{w.url}</p>
                      <p className="text-[10px] text-gray-400 font-mono mt-0.5">{w.secret}</p>
                    </td>
                    <td className="py-4 px-4">
                      <div className="flex flex-wrap gap-1">
                        {(w.events || ['payment.captured', 'payment.failed']).map((evt: string) => (
                          <span key={evt} className="px-2 py-0.5 bg-gray-100 text-gray-700 rounded text-[10px] font-mono border border-gray-200">
                            {evt}
                          </span>
                        ))}
                      </div>
                    </td>
                    <td className="py-4 px-4">
                      <span className="px-2.5 py-0.5 rounded-full text-[10px] font-bold text-emerald-700 bg-emerald-50 border border-emerald-200">
                        ● {w.status || 'ACTIVE'}
                      </span>
                    </td>
                    <td className="py-4 px-4 font-semibold text-gray-900">
                      {w.lastDelivery || '—'}
                    </td>
                    <td className="py-4 px-4 font-bold text-xs text-gray-900">
                      {w.successRate || '100%'}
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
          <form onSubmit={handleCreateWebhook} className="bg-white border border-gray-200 rounded-2xl w-full max-w-md p-6 shadow-2xl space-y-4">
            <div className="flex items-center justify-between border-b border-gray-100 pb-3">
              <h3 className="font-bold text-sm text-gray-900">Register Webhook Endpoint</h3>
              <button type="button" onClick={() => setShowModal(false)} className="text-gray-400 hover:text-gray-700">
                <X className="w-5 h-5" />
              </button>
            </div>
            <div className="space-y-2 text-xs">
              <label className="block font-bold text-gray-700">Endpoint URL *</label>
              <input
                type="url"
                value={webhookUrl}
                onChange={(e) => setWebhookUrl(e.target.value)}
                placeholder="https://merchant.example.com/webhooks/fastpay"
                className="w-full p-2.5 border border-gray-200 rounded-lg text-xs text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                required
              />
            </div>
            <div className="flex items-center justify-end space-x-2 pt-3 border-t border-gray-100 text-xs">
              <button
                type="button"
                onClick={() => setShowModal(false)}
                className="px-4 py-2 border border-gray-200 rounded-lg font-semibold text-gray-700 hover:bg-gray-50"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={saving}
                className="px-5 py-2 bg-blue-600 hover:bg-blue-700 text-white font-bold rounded-lg disabled:opacity-60"
              >
                {saving ? 'Saving...' : 'Add Webhook'}
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}
