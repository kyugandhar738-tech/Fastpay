'use client';

import React, { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import { AlertCircle, ArrowLeft, CheckCircle2, ShieldCheck } from 'lucide-react';
import { getMerchantProfile, updateMerchantProfile } from '../../../lib/api';

export default function EditProfilePage() {
  const router = useRouter();

  const [firstName, setFirstName] = useState('');
  const [lastName, setLastName] = useState('');
  const [email, setEmail] = useState('');
  const [mobile, setMobile] = useState('');
  const [businessName, setBusinessName] = useState('');
  const [jobTitle, setJobTitle] = useState('');
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [errorMessage, setErrorMessage] = useState('');
  const [toastMessage, setToastMessage] = useState<string | null>(null);

  useEffect(() => {
    getMerchantProfile()
      .then((profile) => {
        setFirstName(profile.firstName || '');
        setLastName(profile.lastName || '');
        setEmail(profile.email || '');
        setMobile(profile.phone || '');
        setBusinessName(profile.businessName || '');
        setJobTitle(profile.jobTitle || profile.role || 'Owner');
      })
      .catch((err: any) => {
        setErrorMessage(err?.message || 'Unable to load current profile details.');
      })
      .finally(() => setLoading(false));
  }, []);

  const computedInitials = (() => {
    const f = firstName.trim();
    const l = lastName.trim();
    if (f && l) return `${f[0]}${l[0]}`.toUpperCase();
    if (f) return f.slice(0, 2).toUpperCase();
    return 'FP';
  })();

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    setErrorMessage('');
    setToastMessage(null);

    const fullName = [firstName.trim(), lastName.trim()].filter(Boolean).join(' ').trim();
    if (!fullName) {
      setErrorMessage('First name is required.');
      return;
    }

    setSaving(true);
    try {
      await updateMerchantProfile({
        name: fullName,
        phone: mobile.trim(),
        businessName: businessName.trim(),
        jobTitle: jobTitle.trim(),
      });
      setToastMessage('Profile updated successfully.');
      setTimeout(() => {
        router.push('/profile');
      }, 600);
    } catch (err: any) {
      setErrorMessage(err?.message || 'Failed to update profile.');
    } finally {
      setSaving(false);
    }
  };

  if (loading) {
    return (
      <div className="py-20 text-center space-y-3">
        <div className="animate-spin h-7 w-7 border-2 border-blue-600 border-t-transparent rounded-full mx-auto" />
        <p className="text-xs text-gray-500">Loading profile details...</p>
      </div>
    );
  }

  return (
    <div className="space-y-6 max-w-3xl mx-auto font-sans">
      {/* HEADER */}
      <div className="flex items-center space-x-3">
        <button
          type="button"
          onClick={() => router.push('/profile')}
          className="p-2 text-gray-500 hover:text-gray-900 rounded-lg hover:bg-gray-100"
        >
          <ArrowLeft className="w-5 h-5" />
        </button>
        <div>
          <h1 className="text-2xl font-bold text-gray-900 tracking-tight">Edit Profile</h1>
          <p className="text-xs text-gray-500 mt-0.5">Manage your personal account information and business display details.</p>
        </div>
      </div>

      {toastMessage && (
        <div className="p-4 bg-emerald-50 border border-emerald-200 text-emerald-800 text-xs font-bold rounded-xl shadow-2xs flex items-center space-x-2">
          <CheckCircle2 className="w-4 h-4 text-emerald-600" />
          <span>{toastMessage}</span>
        </div>
      )}

      {errorMessage && (
        <div role="alert" className="p-4 bg-rose-50 border border-rose-200 text-rose-700 text-xs font-bold rounded-xl flex items-center space-x-2">
          <AlertCircle className="w-4 h-4 text-rose-600 shrink-0" />
          <span>{errorMessage}</span>
        </div>
      )}

      <form onSubmit={handleSave} className="bg-white border border-gray-200 rounded-xl p-6 md:p-8 shadow-2xs space-y-6">
        {/* AVATAR INITIALS PREVIEW */}
        <div className="flex items-center space-x-4 border-b border-gray-100 pb-6">
          <div className="w-16 h-16 rounded-full bg-blue-600 text-white font-extrabold text-xl flex items-center justify-center shadow-xs">
            {computedInitials}
          </div>
          <div className="space-y-1">
            <h4 className="font-bold text-xs text-gray-900">Account Initials Avatar</h4>
            <p className="text-[11px] text-gray-500">Automatically generated from your updated name.</p>
          </div>
        </div>

        {/* FIELDS GRID */}
        <div className="grid grid-cols-1 md:grid-cols-2 gap-5 text-xs">
          <div>
            <label htmlFor="edit-first-name" className="block font-bold text-gray-700 mb-1">First Name *</label>
            <input
              id="edit-first-name"
              type="text"
              value={firstName}
              onChange={(e) => setFirstName(e.target.value)}
              className="w-full px-3.5 py-2.5 border border-gray-200 rounded-lg text-xs font-medium text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600 bg-gray-50/50"
              required
            />
          </div>

          <div>
            <label htmlFor="edit-last-name" className="block font-bold text-gray-700 mb-1">Last Name</label>
            <input
              id="edit-last-name"
              type="text"
              value={lastName}
              onChange={(e) => setLastName(e.target.value)}
              className="w-full px-3.5 py-2.5 border border-gray-200 rounded-lg text-xs font-medium text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600 bg-gray-50/50"
            />
          </div>

          <div>
            <div className="flex justify-between items-center mb-1">
              <label htmlFor="edit-email" className="block font-bold text-gray-700">Email Address</label>
              <span className="text-[10px] font-bold text-emerald-600 flex items-center space-x-0.5">
                <ShieldCheck className="w-3 h-3" />
                <span>Registered Identity</span>
              </span>
            </div>
            <input
              id="edit-email"
              type="email"
              value={email}
              readOnly
              className="w-full px-3.5 py-2.5 border border-gray-200 rounded-lg text-xs font-medium text-gray-500 bg-gray-100 cursor-not-allowed"
            />
          </div>

          <div>
            <label htmlFor="edit-mobile" className="block font-bold text-gray-700 mb-1">Mobile Number</label>
            <input
              id="edit-mobile"
              type="text"
              value={mobile}
              onChange={(e) => setMobile(e.target.value)}
              placeholder="+91 98765 43210"
              className="w-full px-3.5 py-2.5 border border-gray-200 rounded-lg text-xs font-medium text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600 bg-gray-50/50"
            />
          </div>

          <div>
            <label htmlFor="edit-business-name" className="block font-bold text-gray-700 mb-1">Business Name</label>
            <input
              id="edit-business-name"
              type="text"
              value={businessName}
              onChange={(e) => setBusinessName(e.target.value)}
              className="w-full px-3.5 py-2.5 border border-gray-200 rounded-lg text-xs font-medium text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600 bg-gray-50/50"
            />
          </div>

          <div>
            <label htmlFor="edit-job-title" className="block font-bold text-gray-700 mb-1">Job Title / Role</label>
            <input
              id="edit-job-title"
              type="text"
              value={jobTitle}
              onChange={(e) => setJobTitle(e.target.value)}
              className="w-full px-3.5 py-2.5 border border-gray-200 rounded-lg text-xs font-medium text-gray-900 focus:outline-none focus:ring-2 focus:ring-blue-600 bg-gray-50/50"
            />
          </div>
        </div>

        {/* BUTTONS */}
        <div className="flex items-center justify-end space-x-3 pt-4 border-t border-gray-100 text-xs">
          <button
            type="button"
            onClick={() => router.push('/profile')}
            className="px-4 py-2 border border-gray-200 rounded-lg font-semibold text-gray-700 hover:bg-gray-50"
          >
            Cancel
          </button>
          <button
            type="submit"
            disabled={saving}
            className="px-5 py-2 bg-blue-600 hover:bg-blue-700 text-white font-bold rounded-lg shadow-xs transition-colors disabled:opacity-60"
          >
            {saving ? 'Saving...' : 'Save Changes'}
          </button>
        </div>
      </form>
    </div>
  );
}
