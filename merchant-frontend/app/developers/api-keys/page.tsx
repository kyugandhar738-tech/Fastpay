'use client';

import React, { useEffect, useState } from 'react';
import {
  Plus,
  Copy,
  Check,
  AlertTriangle,
  AlertCircle,
  X,
  CheckCircle2,
  RefreshCw,
} from 'lucide-react';
import { merchantFetch, parseJsonSafely } from '../../../lib/api';

interface ApiKeyRow {
  id: string;
  keyId: string;
  isTestMode: boolean;
  createdAt: string;
  revokedAt?: string | null;
}

export default function ApiKeysPage() {
  const [activeTab, setActiveTab] = useState<'live' | 'test'>('test');
  const [keys, setKeys] = useState<ApiKeyRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [copiedKey, setCopiedKey] = useState<string | null>(null);

  const [showGenerateModal, setShowGenerateModal] = useState(false);
  const [newKeyEnv, setNewKeyEnv] = useState<'live' | 'test'>('test');
  const [creating, setCreating] = useState(false);
  const [revokingKeyId, setRevokingKeyId] = useState<string | null>(null);
  const [generatedKeyResult, setGeneratedKeyResult] = useState<{ keyId: string; secret: string } | null>(null);

  const fetchKeys = async () => {
    setLoading(true);
    setError('');
    try {
      const res = await merchantFetch('/api/v1/merchant/api-keys');
      const json = await parseJsonSafely<ApiKeyRow[]>(res);
      if (!res.ok || !json?.success) {
        throw new Error(json?.error?.message || `Failed to load API keys (HTTP ${res.status})`);
      }
      setKeys(json.data || []);
    } catch (err: any) {
      setError(err?.message || 'Unable to fetch merchant API keys');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    fetchKeys();
  }, []);

  const handleCopy = (keyStr: string, name: string) => {
    navigator.clipboard.writeText(keyStr);
    setCopiedKey(name);
    setTimeout(() => setCopiedKey(null), 2000);
  };

  const handleGenerateKeySubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setCreating(true);
    setError('');
    try {
      const res = await merchantFetch('/api/v1/merchant/api-keys', {
        method: 'POST',
        body: JSON.stringify({ isTestMode: newKeyEnv === 'test' }),
      });
      const json = await parseJsonSafely<{ keyId: string; secret: string }>(res);
      if (!res.ok || !json?.success || !json.data) {
        throw new Error(json?.error?.message || `Failed to generate API key (HTTP ${res.status})`);
      }
      setGeneratedKeyResult({ keyId: json.data.keyId, secret: json.data.secret });
      setShowGenerateModal(false);
      await fetchKeys();
    } catch (err: any) {
      setError(err?.message || 'Unable to generate API key');
    } finally {
      setCreating(false);
    }
  };

  const handleRevokeKey = async (keyId: string) => {
    setRevokingKeyId(keyId);
    setError('');
    try {
      const res = await merchantFetch(`/api/v1/merchant/api-keys/${encodeURIComponent(keyId)}/revoke`, {
        method: 'POST',
      });
      const json = await parseJsonSafely<any>(res);
      if (!res.ok || !json?.success) {
        throw new Error(json?.error?.message || `Failed to revoke API key (HTTP ${res.status})`);
      }
      await fetchKeys();
    } catch (err: any) {
      setError(err?.message || 'Unable to revoke API key');
    } finally {
      setRevokingKeyId(null);
    }
  };

  const filteredKeys = keys.filter((k) => (activeTab === 'test' ? k.isTestMode : !k.isTestMode));

  return (
    <div className="space-y-6 font-sans">
      <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-4">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">API Keys</h1>
          <p className="text-xs text-gray-500 mt-1">Manage credentials used to authenticate your server integrations with FastPay.</p>
        </div>

        <div className="flex items-center space-x-2">
          <button
            onClick={fetchKeys}
            className="px-3.5 py-2 border border-gray-200 rounded-xl text-xs font-semibold text-gray-700 bg-white hover:bg-gray-50 flex items-center space-x-1.5"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
            <span>Refresh</span>
          </button>
          <button
            onClick={() => {
              setNewKeyEnv(activeTab);
              setShowGenerateModal(true);
            }}
            className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white rounded-xl text-xs font-bold shadow-xs transition-colors flex items-center space-x-1.5"
          >
            <Plus className="w-4 h-4" />
            <span>Generate New Key</span>
          </button>
        </div>
      </div>

      {error && (
        <div className="p-3 bg-rose-50 border border-rose-200 text-rose-700 rounded-xl text-xs font-medium flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      <div className="p-4 bg-red-50/70 border border-red-200 rounded-xl flex items-start space-x-3 text-xs text-red-900 shadow-2xs">
        <AlertTriangle className="w-5 h-5 text-red-600 shrink-0 mt-0.5" />
        <div className="space-y-0.5">
          <p className="font-bold text-red-900 text-xs">
            {activeTab === 'live' ? 'Live keys can process real payments. Keep them secure.' : 'Security Warning: Never share your secret key'}
          </p>
          <p className="text-red-700 leading-relaxed">
            Secrets are hashed with BCrypt at rest on the server and displayed only once when generated.
          </p>
        </div>
      </div>

      <div className="border-b border-gray-200 flex items-center space-x-6 text-xs font-bold">
        <button
          onClick={() => setActiveTab('live')}
          className={`pb-3 transition-colors ${activeTab === 'live' ? 'text-blue-600 border-b-2 border-blue-600' : 'text-gray-500 hover:text-gray-900'}`}
        >
          LIVE KEYS
        </button>
        <button
          onClick={() => setActiveTab('test')}
          className={`pb-3 transition-colors ${activeTab === 'test' ? 'text-blue-600 border-b-2 border-blue-600' : 'text-gray-500 hover:text-gray-900'}`}
        >
          TEST KEYS
        </button>
      </div>

      <div className="bg-white border border-gray-200 rounded-xl shadow-2xs overflow-hidden">
        <table className="w-full text-left text-xs">
          <thead className="bg-gray-50/80 text-gray-400 uppercase font-bold text-[10px] tracking-wider border-b border-gray-200">
            <tr>
              <th className="py-3 px-4">KEY ID</th>
              <th className="py-3 px-4">ENVIRONMENT</th>
              <th className="py-3 px-4">STATUS</th>
              <th className="py-3 px-4">CREATED AT</th>
              <th className="py-3 px-4 text-right">ACTION</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
            {loading ? (
              <tr>
                <td colSpan={5} className="py-8 text-center text-gray-400 text-xs">Loading API keys...</td>
              </tr>
            ) : filteredKeys.length === 0 ? (
              <tr>
                <td colSpan={5} className="py-8 text-center text-gray-400 text-xs">
                  No {activeTab} API keys generated yet. Click "Generate New Key" to create one.
                </td>
              </tr>
            ) : (
              filteredKeys.map((k) => (
                <tr key={k.id} className="hover:bg-gray-50/60">
                  <td className="py-3.5 px-4 font-mono font-bold text-gray-900 flex items-center space-x-2">
                    <span>{k.keyId}</span>
                    <button
                      onClick={() => handleCopy(k.keyId, k.id)}
                      className="text-gray-400 hover:text-gray-700"
                      title="Copy Key ID"
                    >
                      {copiedKey === k.id ? <Check className="w-3.5 h-3.5 text-emerald-600" /> : <Copy className="w-3.5 h-3.5" />}
                    </button>
                  </td>
                  <td className="py-3.5 px-4">
                    <span className="px-2 py-0.5 bg-gray-100 text-gray-700 rounded text-[10px] font-bold">
                      {k.isTestMode ? 'TEST' : 'LIVE'}
                    </span>
                  </td>
                  <td className="py-3.5 px-4">
                    <span className={`px-2 py-0.5 rounded-full text-[10px] font-bold border ${
                      k.revokedAt ? 'text-rose-700 bg-rose-50 border-rose-200' : 'text-emerald-700 bg-emerald-50 border-emerald-200'
                    }`}>
                      {k.revokedAt ? 'REVOKED' : 'ACTIVE'}
                    </span>
                  </td>
                  <td className="py-3.5 px-4 text-gray-500 text-[11px]">
                    {k.createdAt ? new Date(k.createdAt).toLocaleString('en-IN') : '—'}
                  </td>
                  <td className="py-3.5 px-4 text-right">
                    {!k.revokedAt ? (
                      <button
                        onClick={() => handleRevokeKey(k.keyId)}
                        disabled={revokingKeyId === k.keyId}
                        className="px-2.5 py-1 text-[11px] font-bold text-rose-700 bg-rose-50 hover:bg-rose-100 border border-rose-200 rounded-lg disabled:opacity-50"
                      >
                        {revokingKeyId === k.keyId ? 'Revoking...' : 'Revoke'}
                      </button>
                    ) : (
                      <span className="text-[11px] text-gray-400">Revoked</span>
                    )}
                  </td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>

      {showGenerateModal && (
        <div className="fixed inset-0 bg-slate-900/60 backdrop-blur-xs z-50 flex items-center justify-center p-4">
          <form onSubmit={handleGenerateKeySubmit} className="bg-white border border-gray-200 rounded-2xl w-full max-w-md overflow-hidden shadow-2xl p-6 space-y-5">
            <div className="flex items-center justify-between border-b border-gray-100 pb-3">
              <h3 className="font-bold text-base text-gray-900">Generate New API Key</h3>
              <button type="button" onClick={() => setShowGenerateModal(false)} className="text-gray-400 hover:text-gray-700">
                <X className="w-5 h-5" />
              </button>
            </div>

            <div className="space-y-4 text-xs">
              <div>
                <label className="block font-bold text-gray-700 mb-1">Environment</label>
                <div className="grid grid-cols-2 gap-2">
                  <button
                    type="button"
                    onClick={() => setNewKeyEnv('live')}
                    className={`py-2 border rounded-lg font-bold text-xs ${
                      newKeyEnv === 'live' ? 'border-blue-600 bg-blue-50 text-blue-700' : 'border-gray-200 text-gray-600'
                    }`}
                  >
                    Live
                  </button>
                  <button
                    type="button"
                    onClick={() => setNewKeyEnv('test')}
                    className={`py-2 border rounded-lg font-bold text-xs ${
                      newKeyEnv === 'test' ? 'border-blue-600 bg-blue-50 text-blue-700' : 'border-gray-200 text-gray-600'
                    }`}
                  >
                    Test
                  </button>
                </div>
              </div>

              <div className="p-3 bg-amber-50 border border-amber-200 rounded-lg text-amber-900 text-[11px] leading-relaxed">
                Keep your secret key safe. Use <code className="font-mono">Authorization: Basic base64(keyId:secret)</code> or <code className="font-mono">X-Api-Secret</code> on server requests.
              </div>
            </div>

            <div className="flex items-center justify-end space-x-2 pt-2 border-t border-gray-100 text-xs">
              <button
                type="button"
                onClick={() => setShowGenerateModal(false)}
                className="px-4 py-2 border border-gray-200 rounded-lg font-semibold text-gray-600 hover:bg-gray-50"
              >
                Cancel
              </button>
              <button
                type="submit"
                disabled={creating}
                className="px-4 py-2 bg-blue-600 text-white font-bold rounded-lg shadow-xs disabled:opacity-60"
              >
                {creating ? 'Generating...' : 'Generate Key'}
              </button>
            </div>
          </form>
        </div>
      )}

      {generatedKeyResult && (
        <div className="fixed inset-0 bg-slate-900/60 backdrop-blur-xs z-50 flex items-center justify-center p-4">
          <div className="bg-white border border-gray-200 rounded-2xl w-full max-w-md overflow-hidden shadow-2xl p-6 space-y-5">
            <div className="flex items-center space-x-2 text-emerald-600 font-bold text-sm">
              <CheckCircle2 className="w-5 h-5" />
              <span>API Key Generated Successfully</span>
            </div>

            <div className="space-y-3 text-xs">
              <div>
                <span className="text-[10px] font-bold uppercase text-gray-400">KEY ID</span>
                <div className="p-2.5 bg-gray-50 border border-gray-200 rounded-lg font-mono font-bold text-gray-900 mt-1 flex justify-between items-center">
                  <span className="truncate">{generatedKeyResult.keyId}</span>
                  <button onClick={() => handleCopy(generatedKeyResult.keyId, 'gid')} className="text-blue-600 font-bold hover:underline ml-2">
                    {copiedKey === 'gid' ? 'Copied' : 'Copy'}
                  </button>
                </div>
              </div>

              <div>
                <span className="text-[10px] font-bold uppercase text-gray-400">SECRET KEY</span>
                <div className="p-2.5 bg-gray-50 border border-gray-200 rounded-lg font-mono font-bold text-gray-900 mt-1 flex justify-between items-center">
                  <span className="truncate">{generatedKeyResult.secret}</span>
                  <button onClick={() => handleCopy(generatedKeyResult.secret, 'gsec')} className="text-blue-600 font-bold hover:underline ml-2">
                    {copiedKey === 'gsec' ? 'Copied' : 'Copy'}
                  </button>
                </div>
              </div>

              <p className="text-rose-600 font-bold text-[11px] pt-1">
                This secret will only be shown once. Please copy and store it securely.
              </p>
            </div>

            <div className="pt-2 border-t border-gray-100 text-right">
              <button
                onClick={() => setGeneratedKeyResult(null)}
                className="px-5 py-2 bg-blue-600 text-white font-bold text-xs rounded-lg shadow-xs"
              >
                Done
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
