import { useState } from 'react';
import * as api from '../../api/index.js';

/**
 * High-impact centered confirmation dialog for permanent account deletion.
 * Requires the user's current password before sending DELETE /auth/me.
 */
export default function DeleteAccountModal({ onCancel, onDeleted }) {
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  async function handleConfirm(e) {
    e.preventDefault();
    if (!password) {
      setError('Please enter your current password to confirm.');
      return;
    }
    setError(null);
    setBusy(true);
    try {
      await api.deleteAccount(password);
      onDeleted();
    } catch (err) {
      setError(
        err.detail ||
        (err.status === 409
          ? 'You must assign another manager to shared projects before deleting your account.'
          : err.status === 400
            ? 'The password you entered is incorrect.'
            : 'Could not delete your account. Please try again.')
      );
      setBusy(false);
    }
  }

  return (
    <div
      className="scrim center"
      style={{ zIndex: 70 }}
      onClick={() => !busy && onCancel()}
    >
      <div
        className="sheet delete-account-sheet"
        role="alertdialog"
        aria-modal="true"
        aria-labelledby="delete-account-title"
        aria-describedby="delete-account-desc"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="sheet-head delete-account-head">
          <h2 id="delete-account-title">Permanently delete your account?</h2>
          <p id="delete-account-desc">
            This action cannot be undone. Your account, active sessions, profile photo,
            notifications, and any personal projects where you are the only member will be
            permanently removed. Shared projects where you are the sole manager must have
            another manager assigned first.
          </p>
        </div>

        <form onSubmit={handleConfirm}>
          <div className="sheet-body delete-account-body">
            {error && <div className="banner warn" role="alert">{error}</div>}

            <div className="field" style={{ marginBottom: 0 }}>
              <label htmlFor="delete-account-password">Confirm with your current password</label>
              <input
                id="delete-account-password"
                type="password"
                autoComplete="current-password"
                placeholder="Enter your password"
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                disabled={busy}
                autoFocus
                required
              />
            </div>
          </div>

          <div className="sheet-foot delete-account-foot">
            <button
              type="button"
              className="btn btn-ghost"
              style={{ padding: '11px 18px', fontSize: '14px' }}
              onClick={onCancel}
              disabled={busy}
            >
              Cancel
            </button>
            <button
              type="submit"
              className="btn btn-danger-solid"
              disabled={busy || !password}
            >
              {busy ? 'Deleting account…' : 'Delete my account permanently'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
