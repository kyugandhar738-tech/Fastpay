'use client';

import React, { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import {
  Mail,
  Phone,
  Building,
  Laptop,
  Smartphone,
  Trash2,
  LogOut,
  AlertCircle,
  CheckCircle2,
  ShieldAlert,
  Lock,
} from 'lucide-react';
import {
  getMerchantProfile,
  changeMerchantPassword,
  toggleMerchant2FA,
  revokeMerchantSession,
  revokeAllMerchantSessions,
  logoutMerchantApi,
  deleteMerchantAccount,
  MerchantProfileResponse,
} from '../../lib/api';
import { logoutMerchant } from '../../lib/auth';

function formatRelativeTime(isoDate?: string | null): string {
  if (!isoDate) return 'Not set';
  const ts = new Date(isoDate).getTime();
  if (isNaN(ts)) return 'Recently';
  const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (diffSec < 60) return 'Active now';
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin} minute${diffMin === 1 ? '' : 's'} ago`;
  const diffHours = Math.floor(diffMin / 60);
  if (diffHours < 24) return `${diffHours} hour${diffHours === 1 ? '' : 's'} ago`;
  const diffDays = Math.floor(diffHours / 24);
  return `${diffDays} day${diffDays === 1 ? '' : 's'} ago`;
}

export default function ProfilePage() {
  const router = useRouter();
  const [profile, setProfile] = useState<MerchantProfileResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [feedback, setFeedback] = useState<{ type: 'success' | 'error'; message: string } | null>(null);

  // Change password state
  const [showPasswordModal, setShowPasswordModal] = useState(false);
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [confirmPassword, setConfirmPassword] = useState('');
  const [passwordSaving, setPasswordSaving] = useState(false);

  // 2FA & session action state
  const [toggling2FA, setToggling2FA] = useState(false);
  const [revokingId, setRevokingId] = useState<string | null>(null);
  const [revokingAll, setRevokingAll] = useState(false);
  const [loggingOut, setLoggingOut] = useState(false);

  // Delete account modal state
  const [showDeleteModal, setShowDeleteModal] = useState(false);
  const [deletePassword, setDeletePassword] = useState('');
  const [deleteConfirmText, setDeleteConfirmText] = useState('');
  const [deleting, setDeleting] = useState(false);

  const loadProfile = async () => {
    setLoading(true);
    setError('');
    try {
      const data = await getMerchantProfile();
      setProfile(data);
    } catch (err: any) {
      setError(err?.message || 'Unable to load merchant profile.');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadProfile();
  }, []);

  const handleLogout = async () => {
    setLoggingOut(true);
    await logoutMerchantApi();
    logoutMerchant();
  };

  const handlePasswordChange = async (e: React.FormEvent) => {
    e.preventDefault();
    setFeedback(null);
    if (newPassword.trim().length < 8) {
      setFeedback({ type: 'error', message: 'New password must be at least 8 characters long.' });
      return;
    }
    if (newPassword !== confirmPassword) {
      setFeedback({ type: 'error', message: 'New password and confirmation do not match.' });
      return;
    }

    setPasswordSaving(true);
    const hasExistingPassword = profile?.hasPassword !== false;
    try {
      const res = await changeMerchantPassword({
        ...(hasExistingPassword ? { currentPassword } : {}),
        newPassword,
        confirmPassword,
      });
      setProfile((prev) =>
        prev ? { ...prev, hasPassword: true, passwordUpdatedAt: res.passwordUpdatedAt } : prev
      );
      setCurrentPassword('');
      setNewPassword('');
      setConfirmPassword('');
      setShowPasswordModal(false);
      setFeedback({ type: 'success', message: res.message || 'Password updated successfully.' });
    } catch (err: any) {
      setFeedback({ type: 'error', message: err?.message || 'Unable to update password.' });
    } finally {
      setPasswordSaving(false);
    }
  };

  const handleToggle2FA = async () => {
    if (!profile) return;
    setFeedback(null);
    setToggling2FA(true);
    try {
      const nextState = !profile.twoFactorEnabled;
      const res = await toggleMerchant2FA(nextState);
      setProfile({ ...profile, twoFactorEnabled: res.twoFactorEnabled });
      setFeedback({ type: 'success', message: res.message });
    } catch (err: any) {
      setFeedback({ type: 'error', message: err?.message || 'Unable to update 2FA setting.' });
    } finally {
      setToggling2FA(false);
    }
  };

  const handleRevokeSession = async (sessionId: string) => {
    if (!profile) return;
    setFeedback(null);
    setRevokingId(sessionId);
    try {
      await revokeMerchantSession(sessionId);
      setProfile({
        ...profile,
        sessions: profile.sessions.filter((s) => s.id !== sessionId),
      });
      setFeedback({ type: 'success', message: 'Session revoked successfully.' });
    } catch (err: any) {
      setFeedback({ type: 'error', message: err?.message || 'Failed to revoke session.' });
    } finally {
      setRevokingId(null);
    }
  };

  const handleRevokeAll = async () => {
    if (!profile) return;
    setFeedback(null);
    setRevokingAll(true);
    try {
      const res = await revokeAllMerchantSessions();
      setProfile({
        ...profile,
        sessions: profile.sessions.filter((s) => s.current),
      });
      setFeedback({ type: 'success', message: res.message });
    } catch (err: any) {
      setFeedback({ type: 'error', message: err?.message || 'Failed to revoke other sessions.' });
    } finally {
      setRevokingAll(false);
    }
  };

  const handleDeleteAccount = async (e: React.FormEvent) => {
    e.preventDefault();
    setFeedback(null);
    if (deleteConfirmText.trim().toUpperCase() !== 'DELETE') {
      setFeedback({ type: 'error', message: 'Please type DELETE to confirm permanent account removal.' });
      return;
    }
    setDeleting(true);
    try {
      const hasExistingPassword = profile?.hasPassword !== false;
      await deleteMerchantAccount(
        hasExistingPassword
          ? deletePassword
          : { confirmText: deleteConfirmText.trim().toUpperCase() }
      );
      logoutMerchant();
    } catch (err: any) {
      setFeedback({ type: 'error', message: err?.message || 'Failed to delete account.' });
      setDeleting(false);
    }
  };

  if (loading) {
    return (
      <div className="py-20 text-center space-y-3">
        <div className="animate-spin h-7 w-7 border-2 border-blue-600 border-t-transparent rounded-full mx-auto" />
        <p className="text-xs text-gray-500">Loading merchant profile...</p>
      </div>
    );
  }

  if (error || !profile) {
    return (
      <div className="bg-white border border-rose-200 rounded-xl p-6 text-center space-y-3 max-w-lg mx-auto">
        <AlertCircle className="w-6 h-6 text-rose-600 mx-auto" />
        <p className="text-sm font-bold text-gray-900">Unable to load Profile</p>
        <p className="text-xs text-rose-700">{error || 'Profile unavailable'}</p>
        <button
          type="button"
          onClick={loadProfile}
          className="px-4 py-2 bg-blue-600 text-white text-xs font-bold rounded-lg hover:bg-blue-700"
        >
          Retry
        </button>
      </div>
    );
  }

  return (
    <div className="space-y-6">
      {/* PAGE HEADER */}
      <div className="flex flex-col sm:flex-row sm:items-center sm:justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">Profile</h1>
          <p className="text-xs text-gray-500 mt-1">Manage your personal information and security settings.</p>
        </div>

        <button
          type="button"
          onClick={handleLogout}
          disabled={loggingOut}
          className="inline-flex items-center space-x-1.5 px-4 py-2 border border-gray-200 bg-white hover:bg-gray-50 text-xs font-bold text-gray-700 rounded-xl shadow-2xs transition-colors disabled:opacity-60 self-start sm:self-auto"
        >
          <LogOut className="w-3.5 h-3.5 text-gray-500" />
          <span>{loggingOut ? 'Signing out...' : 'Logout'}</span>
        </button>
      </div>

      {feedback && (
        <div
          role="alert"
          className={`p-3.5 rounded-xl border text-xs font-semibold flex items-center space-x-2 ${
            feedback.type === 'success'
              ? 'bg-emerald-50 border-emerald-200 text-emerald-800'
              : 'bg-rose-50 border-rose-200 text-rose-700'
          }`}
        >
          {feedback.type === 'success' ? (
            <CheckCircle2 className="w-4 h-4 text-emerald-600 shrink-0" />
          ) : (
            <AlertCircle className="w-4 h-4 text-rose-600 shrink-0" />
          )}
          <span>{feedback.message}</span>
        </div>
      )}

      {/* GRID CONTAINER */}
      <div className="grid grid-cols-1 lg:grid-cols-12 gap-6">
        {/* LEFT COLUMN: USER PROFILE CARD */}
        <div className="lg:col-span-4 bg-white border border-gray-200 rounded-xl p-6 shadow-2xs flex flex-col items-center text-center space-y-4">
          <div className="w-24 h-24 rounded-full bg-blue-600 text-white font-extrabold text-3xl flex items-center justify-center shadow-md">
            {profile.initials}
          </div>

          <div>
            <h2 className="text-lg font-bold text-gray-900">{profile.name}</h2>
            <p className="text-xs text-blue-600 font-semibold">{profile.jobTitle || profile.role}</p>
          </div>

          <div className="w-full pt-4 border-t border-gray-100 space-y-3 text-xs text-gray-600 text-left">
            <div className="flex items-center space-x-2.5">
              <Mail className="w-4 h-4 text-gray-400 shrink-0" />
              <span className="truncate">{profile.email}</span>
            </div>

            <div className="flex items-center space-x-2.5">
              <Phone className="w-4 h-4 text-gray-400 shrink-0" />
              <span>{profile.phone || 'Not provided'}</span>
            </div>

            <div className="flex items-center space-x-2.5">
              <Building className="w-4 h-4 text-gray-400 shrink-0" />
              <span className="truncate">{profile.businessName}</span>
            </div>
          </div>

          <button
            type="button"
            onClick={() => router.push('/profile/edit')}
            className="w-full mt-2 py-2.5 border border-gray-200 rounded-xl text-xs font-bold text-gray-700 bg-white hover:bg-gray-50 transition-colors shadow-2xs"
          >
            Edit Profile
          </button>
        </div>

        {/* RIGHT COLUMN: SECURITY, SESSIONS & ACCOUNT DELETION */}
        <div className="lg:col-span-8 space-y-6">
          {/* SECURITY CARD */}
          <div className="bg-white border border-gray-200 rounded-xl p-6 shadow-2xs space-y-5">
            <h3 className="font-bold text-sm text-gray-900">Security</h3>

            <div className="space-y-4">
              {/* Password Row */}
              <div className="pb-4 border-b border-gray-100 space-y-4">
                <div className="flex items-center justify-between">
                  <div>
                    <p className="font-bold text-xs text-gray-900">Password</p>
                    <p className="text-[11px] text-gray-400 mt-0.5">
                      {profile.hasPassword === false
                        ? 'Signed in with Google — no local password set yet'
                        : `Last updated: ${formatRelativeTime(profile.passwordUpdatedAt)}`}
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      setShowPasswordModal((prev) => !prev);
                      setFeedback(null);
                    }}
                    className="px-3.5 py-1.5 border border-gray-200 rounded-lg text-xs font-semibold text-gray-700 hover:bg-gray-50 transition-colors"
                  >
                    {showPasswordModal
                      ? 'Cancel'
                      : profile.hasPassword === false
                        ? 'Set Password'
                        : 'Change Password'}
                  </button>
                </div>

                {showPasswordModal && (
                  <form onSubmit={handlePasswordChange} className="p-4 bg-slate-50 border border-gray-200 rounded-xl space-y-3">
                    {profile.hasPassword !== false && (
                      <div>
                        <label htmlFor="current-password" className="block text-[11px] font-bold text-gray-700 mb-1">
                          Current Password *
                        </label>
                        <input
                          id="current-password"
                          type="password"
                          value={currentPassword}
                          onChange={(e) => setCurrentPassword(e.target.value)}
                          required
                          className="w-full px-3 py-2 border border-gray-300 rounded-lg text-xs bg-white text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                        />
                      </div>
                    )}
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                      <div>
                        <label htmlFor="new-password" className="block text-[11px] font-bold text-gray-700 mb-1">
                          New Password *
                        </label>
                        <input
                          id="new-password"
                          type="password"
                          value={newPassword}
                          onChange={(e) => setNewPassword(e.target.value)}
                          placeholder="Min 8 characters"
                          required
                          className="w-full px-3 py-2 border border-gray-300 rounded-lg text-xs bg-white text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                        />
                      </div>
                      <div>
                        <label htmlFor="confirm-password" className="block text-[11px] font-bold text-gray-700 mb-1">
                          Confirm New Password *
                        </label>
                        <input
                          id="confirm-password"
                          type="password"
                          value={confirmPassword}
                          onChange={(e) => setConfirmPassword(e.target.value)}
                          placeholder="Re-enter password"
                          required
                          className="w-full px-3 py-2 border border-gray-300 rounded-lg text-xs bg-white text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600"
                        />
                      </div>
                    </div>
                    <div className="flex justify-end">
                      <button
                        type="submit"
                        disabled={passwordSaving}
                        className="px-4 py-2 bg-blue-600 hover:bg-blue-700 text-white text-xs font-bold rounded-lg transition-colors disabled:opacity-60 inline-flex items-center space-x-1.5"
                      >
                        <Lock className="w-3.5 h-3.5" />
                        <span>{passwordSaving ? 'Updating...' : 'Update Password'}</span>
                      </button>
                    </div>
                  </form>
                )}
              </div>

              {/* 2FA Row */}
              <div className="flex items-center justify-between pb-4 border-b border-gray-100">
                <div>
                  <div className="flex items-center space-x-2">
                    <p className="font-bold text-xs text-gray-900">Two-Factor Authentication (2FA)</p>
                    <span
                      className={`px-2 py-0.5 rounded text-[9px] font-bold border ${
                        profile.twoFactorEnabled
                          ? 'bg-emerald-50 text-emerald-700 border-emerald-200'
                          : 'bg-gray-100 text-gray-600 border-gray-200'
                      }`}
                    >
                      {profile.twoFactorEnabled ? 'ENABLED' : 'DISABLED'}
                    </span>
                  </div>
                  <p className="text-[11px] text-gray-400 mt-0.5">
                    Protect your account with an extra layer of security.
                  </p>
                </div>
                <button
                  type="button"
                  onClick={handleToggle2FA}
                  disabled={toggling2FA}
                  className="px-3.5 py-1.5 border border-gray-200 rounded-lg text-xs font-semibold text-gray-700 hover:bg-gray-50 transition-colors disabled:opacity-60"
                >
                  {toggling2FA ? 'Saving...' : profile.twoFactorEnabled ? 'Disable 2FA' : 'Enable 2FA'}
                </button>
              </div>

              {/* Delete Account Row */}
              <div className="space-y-3">
                <div className="flex items-center justify-between">
                  <div>
                    <p className="font-bold text-xs text-rose-700">Delete Account</p>
                    <p className="text-[11px] text-gray-400 mt-0.5">
                      Permanently remove your merchant login credentials and revoke all sessions.
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => {
                      setShowDeleteModal((prev) => !prev);
                      setFeedback(null);
                    }}
                    className="px-3.5 py-1.5 border border-rose-200 bg-rose-50 hover:bg-rose-100 text-rose-700 rounded-lg text-xs font-bold transition-colors"
                  >
                    {showDeleteModal ? 'Cancel' : 'Delete Account'}
                  </button>
                </div>

                {showDeleteModal && (
                  <form onSubmit={handleDeleteAccount} className="p-4 bg-rose-50/70 border border-rose-200 rounded-xl space-y-3">
                    <div className="flex items-start space-x-2 text-xs text-rose-800">
                      <ShieldAlert className="w-4 h-4 text-rose-600 shrink-0 mt-0.5" />
                      <span>This action permanently deletes your merchant login user and signs you out immediately.</span>
                    </div>
                    <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                      {profile.hasPassword !== false && (
                        <div>
                          <label htmlFor="delete-password" className="block text-[11px] font-bold text-rose-900 mb-1">
                            Current Password *
                          </label>
                          <input
                            id="delete-password"
                            type="password"
                            value={deletePassword}
                            onChange={(e) => setDeletePassword(e.target.value)}
                            required
                            className="w-full px-3 py-2 border border-rose-300 rounded-lg text-xs bg-white text-gray-900 focus:outline-none focus:ring-2 focus:ring-rose-500"
                          />
                        </div>
                      )}
                      <div>
                        <label htmlFor="delete-confirm" className="block text-[11px] font-bold text-rose-900 mb-1">
                          Type DELETE to confirm *
                        </label>
                        <input
                          id="delete-confirm"
                          type="text"
                          value={deleteConfirmText}
                          onChange={(e) => setDeleteConfirmText(e.target.value)}
                          placeholder="DELETE"
                          required
                          className="w-full px-3 py-2 border border-rose-300 rounded-lg text-xs bg-white text-gray-900 focus:outline-none focus:ring-2 focus:ring-rose-500"
                        />
                      </div>
                    </div>
                    <div className="flex justify-end">
                      <button
                        type="submit"
                        disabled={deleting}
                        className="px-4 py-2 bg-rose-600 hover:bg-rose-700 text-white text-xs font-bold rounded-lg transition-colors disabled:opacity-60"
                      >
                        {deleting ? 'Deleting Account...' : 'Confirm Permanent Delete'}
                      </button>
                    </div>
                  </form>
                )}
              </div>
            </div>
          </div>

          {/* ACTIVE SESSIONS CARD */}
          <div className="bg-white border border-gray-200 rounded-xl p-6 shadow-2xs space-y-4">
            <div className="flex items-center justify-between">
              <h3 className="font-bold text-sm text-gray-900">Active Sessions</h3>
              <button
                type="button"
                onClick={handleRevokeAll}
                disabled={revokingAll}
                className="text-xs font-bold text-blue-600 hover:underline disabled:opacity-50"
              >
                {revokingAll ? 'Revoking...' : 'Revoke All'}
              </button>
            </div>

            <div className="overflow-x-auto">
              <table className="w-full text-left text-xs">
                <thead className="bg-gray-50/80 text-gray-400 uppercase font-bold text-[10px] tracking-wider border-b border-gray-200">
                  <tr>
                    <th className="py-2.5 px-3">Device</th>
                    <th className="py-2.5 px-3">Location</th>
                    <th className="py-2.5 px-3">Last Active</th>
                    <th className="py-2.5 px-3 text-right">Action</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-gray-100 font-medium text-gray-700">
                  {profile.sessions.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="py-6 text-center text-gray-400 text-xs">
                        No active sessions recorded.
                      </td>
                    </tr>
                  ) : (
                    profile.sessions.map((session) => {
                      const isMobile = /iphone|android|mobile/i.test(session.deviceName + ' ' + session.userAgent);
                      return (
                        <tr key={session.id} className="hover:bg-gray-50/60">
                          <td className="py-3 px-3">
                            <div className="flex items-center space-x-2.5">
                              {isMobile ? (
                                <Smartphone className="w-4 h-4 text-gray-400 shrink-0" />
                              ) : (
                                <Laptop className="w-4 h-4 text-gray-400 shrink-0" />
                              )}
                              <div>
                                <p className="font-bold text-gray-900">{session.deviceName}</p>
                                <p className="text-[10px] text-gray-400 truncate max-w-[220px]">{session.userAgent}</p>
                              </div>
                            </div>
                          </td>
                          <td className="py-3 px-3 text-gray-600">
                            <span className="text-gray-500 text-[11px]">IP: {session.ipAddress}</span>
                          </td>
                          <td className="py-3 px-3">
                            {session.current ? (
                              <span className="inline-flex items-center space-x-1 text-emerald-600 font-bold text-[11px]">
                                <span>●</span>
                                <span>Active now</span>
                              </span>
                            ) : (
                              <span className="text-gray-500">{formatRelativeTime(session.lastActiveAt)}</span>
                            )}
                          </td>
                          <td className="py-3 px-3 text-right">
                            {session.current ? (
                              <span className="text-[10px] font-bold text-gray-400 uppercase">Current Session</span>
                            ) : (
                              <button
                                type="button"
                                aria-label={`Revoke session ${session.deviceName}`}
                                onClick={() => handleRevokeSession(session.id)}
                                disabled={revokingId === session.id}
                                className="text-gray-400 hover:text-red-600 p-1 disabled:opacity-50"
                              >
                                <Trash2 className="w-4 h-4" />
                              </button>
                            )}
                          </td>
                        </tr>
                      );
                    })
                  )}
                </tbody>
              </table>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
