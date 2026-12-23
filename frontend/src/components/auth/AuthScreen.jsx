import { useState } from 'react';
import { PRODUCT } from '../../config.js';
import { ProjectCubeIcon } from '../Icon.jsx';
import * as api from '../../api/index.js';

/**
 * Minimal centered auth screen (sign in, sign up, and 6-digit email OTP verification).
 * Intentionally free of marketing copy — a dedicated landing page will live separately.
 */
export default function AuthScreen({ mode, onMode, onDone }) {
  const isSignup = mode === 'signup';
  const [form, setForm] = useState({ username: '', email: '', password: '' });
  const [otpSent, setOtpSent] = useState(false);
  const [otp, setOtp] = useState('');
  const [info, setInfo] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  const set = (key) => (e) => setForm((f) => ({ ...f, [key]: e.target.value }));

  const hasMinLen = form.password.length >= 8;
  const hasNumber = /\d/.test(form.password);
  const hasSpecial = /[^A-Za-z0-9\s]/.test(form.password);
  const isPasswordValid = hasMinLen && hasNumber && hasSpecial;

  function switchMode(nextMode) {
    setError(null);
    setInfo(null);
    setOtpSent(false);
    setOtp('');
    onMode(nextMode);
  }

  async function submit(e) {
    e.preventDefault();
    setError(null);
    setInfo(null);

    if (!isSignup) {
      setBusy(true);
      try {
        const me = await api.login(form.email.trim(), form.password);
        onDone(me);
      } catch (err) {
        setError(
          err.status === 401 ? 'Incorrect email or password.'
          : err.status === 400 ? (err.detail || 'Check your email and password.')
          : 'Could not reach the server on port 8080.'
        );
        setBusy(false);
      }
      return;
    }

    if (!otpSent) {
      if (!form.username.trim() || !form.email.trim()) {
        setError('Enter your name and email address.');
        return;
      }
      if (!isPasswordValid) {
        setError('Password needs 8+ characters, 1 number, and 1 symbol.');
        return;
      }
      setBusy(true);
      try {
        await api.sendSignupOtp(form.email.trim());
        setOtpSent(true);
        setOtp('');
        setInfo(`Verification code sent to ${form.email.trim()}.`);
      } catch (err) {
        setError(
          err.status === 409 ? 'An account already uses that email.'
          : err.status === 400 ? (err.detail || 'Enter a valid email address.')
          : 'Could not reach the server on port 8080.'
        );
      } finally {
        setBusy(false);
      }
      return;
    }

    if (!/^\d{6}$/.test(otp.trim())) {
      setError('Enter the 6-digit verification code.');
      return;
    }

    setBusy(true);
    try {
      await api.verifySignupOtp(form.email.trim(), otp.trim());
      const me = await api.signup(form.username.trim(), form.email.trim(), form.password, otp.trim());
      onDone(me);
    } catch (err) {
      setError(
        err.status === 409 ? 'An account already uses that email.'
        : err.status === 400 ? (err.detail || 'Invalid or expired code.')
        : 'Could not reach the server on port 8080.'
      );
      setBusy(false);
    }
  }

  async function handleResendOtp() {
    setError(null);
    setInfo(null);
    setBusy(true);
    try {
      await api.sendSignupOtp(form.email.trim());
      setOtp('');
      setInfo(`Sent a new code to ${form.email.trim()}.`);
    } catch (err) {
      setError(err.detail || 'Could not resend code.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="auth-shell">
      <div className="auth-brand">
        <span className="auth-brand-mark" aria-hidden="true">
          <ProjectCubeIcon size={16} />
        </span>
        <span className="auth-brand-name">{PRODUCT}</span>
      </div>

      <section className="auth-box" aria-label={isSignup ? 'Create account' : 'Sign in'}>
        <header className="auth-head">
          <h1>
            {!isSignup
              ? `Sign in to ${PRODUCT}`
              : otpSent
                ? 'Verify email'
                : 'Create account'}
          </h1>
          {isSignup && otpSent && (
            <p>Enter the 6-digit code sent to {form.email.trim()}.</p>
          )}
        </header>

        {error && <div className="banner warn" role="alert">{error}</div>}
        {info && !error && <div className="banner info" role="status">{info}</div>}

        <form onSubmit={submit} noValidate>
          {isSignup && otpSent ? (
            <>
              <div className="field">
                <label htmlFor="otp">Verification code</label>
                <input
                  id="otp"
                  className="auth-otp-input"
                  type="text"
                  inputMode="numeric"
                  pattern="\d{6}"
                  maxLength={6}
                  value={otp}
                  onChange={(e) => setOtp(e.target.value.replace(/\D/g, '').slice(0, 6))}
                  placeholder="000000"
                  autoFocus
                  required
                />
                <p className="hint">Expires in 5 minutes.</p>
              </div>

              <button className="btn btn-primary" type="submit" disabled={busy || otp.length !== 6}>
                {busy ? 'Creating account…' : 'Verify & continue'}
              </button>

              <div className="auth-otp-links">
                <button
                  type="button"
                  onClick={() => { setOtpSent(false); setError(null); setInfo(null); }}
                  disabled={busy}
                >
                  ← Back
                </button>
                <button
                  type="button"
                  className="accent"
                  onClick={handleResendOtp}
                  disabled={busy}
                >
                  Resend code
                </button>
              </div>
            </>
          ) : (
            <>
              {isSignup && (
                <div className="field">
                  <label htmlFor="username">Name</label>
                  <input
                    id="username"
                    value={form.username}
                    onChange={set('username')}
                    autoComplete="name"
                    placeholder="Your name"
                    autoFocus
                    required
                  />
                </div>
              )}

              <div className="field">
                <label htmlFor="email">Email</label>
                <input
                  id="email"
                  type="email"
                  value={form.email}
                  onChange={set('email')}
                  autoComplete="email"
                  placeholder="you@example.com"
                  autoFocus={!isSignup}
                  required
                />
              </div>

              <div className="field">
                <label htmlFor="password">Password</label>
                <input
                  id="password"
                  type="password"
                  value={form.password}
                  onChange={set('password')}
                  autoComplete={isSignup ? 'new-password' : 'current-password'}
                  placeholder="••••••••"
                  minLength={isSignup ? 8 : undefined}
                  required
                />
                {isSignup && (
                  <p className="auth-req">
                    <span className={hasMinLen ? 'ok' : ''}>8+ chars</span>
                    <span aria-hidden="true">·</span>
                    <span className={hasNumber ? 'ok' : ''}>1 number</span>
                    <span aria-hidden="true">·</span>
                    <span className={hasSpecial ? 'ok' : ''}>1 symbol</span>
                  </p>
                )}
              </div>

              <button className="btn btn-primary" type="submit" disabled={busy}>
                {busy
                  ? (isSignup ? 'Sending code…' : 'Signing in…')
                  : 'Continue'}
              </button>
            </>
          )}
        </form>
      </section>

      <p className="auth-footer">
        {isSignup ? 'Already have an account? ' : 'New here? '}
        <button type="button" onClick={() => switchMode(isSignup ? 'login' : 'signup')}>
          {isSignup ? 'Sign in' : 'Create account'}
        </button>
      </p>
    </main>
  );
}
