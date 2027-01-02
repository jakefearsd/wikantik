import { useState } from 'react';
import { useSearchParams, useNavigate, useHref } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';
import SsoLoginButton from './SsoLoginButton';
import { HOME_PATH } from '../utils/homePage';
import { staffSignInHref } from '../utils/staffSignIn';

const SSO_ERROR_MESSAGES = {
  sso_callback_failed: 'Single sign-on could not be completed. Please try signing in again.',
  no_sso_client: 'Single sign-on is not configured. Contact your administrator.',
  sso_redirect_failed: 'Could not start single sign-on. Please try again.',
  sso_unavailable: 'Single sign-on is unavailable right now. You can still read the wiki, and sign in with a password.',
  sso_account_exists: 'An account with this email address already exists and is not linked to this sign-in. Sign in with its password instead.',
  sso_account_locked: 'This account is locked. Contact an administrator.',
  sso_refused: 'This sign-in could not be matched to one account. Contact an administrator.',
};

// Refusals of a person the provider did sign in: that session would answer the next try with the same person.
const REFUSED_CODES = ['sso_account_exists', 'sso_account_locked', 'sso_refused'];

function ssoErrorMessage(code, providerLabel) {
  if (!code) return null;
  if (code === 'sso_unavailable' && providerLabel === 'Google') {
    return SSO_ERROR_MESSAGES[code].replace('Single sign-on', 'Google sign-in');
  }
  return SSO_ERROR_MESSAGES[code] ?? 'Sign-in failed. Please try again.';
}

/**
 * The `return` parameter names the in-app page to go back to after signing in
 * (e.g. /login?return=/page-graph). Only an in-app path is honoured: a value
 * starting with // or carrying a backslash could point at another host. This is an open-redirect
 * guard: a rejected value returns null and the caller falls back to the home page.
 */
function safeReturnPath(raw) {
  if (!raw || !raw.startsWith('/') || raw.startsWith('//') || raw.includes('\\')) return null;
  if (/^\/(login|logout|sso)(?:[/?#]|$)/i.test(raw)) return null;
  return raw;
}

/**
 * The `/login` route. A successful sign-in goes to `/change-password` when the server says the password must
 * be changed, else to the safe `return` path, else home. `?error=<code>` carries an SSO failure from the callback.
 */
export default function LoginPage() {
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  const { login, chooseOtherAccount, sso } = useAuth();

  const errorCode = searchParams.get('error');
  const refused = REFUSED_CODES.includes(errorCode);
  const ssoMessage = ssoErrorMessage(errorCode, sso?.providerLabel);
  const returnPath = safeReturnPath(searchParams.get('return'));
  // The SSO servlet needs the full browser path (router basename included).
  const returnHref = useHref(returnPath ?? HOME_PATH);

  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [credError, setCredError] = useState(null);
  const [loading, setLoading] = useState(false);

  const handleOtherAccount = async () => {
    if (!await chooseOtherAccount({ staff: searchParams.get('from') === 'staff' })) navigate('/login', { replace: true });
  };

  const handleSubmit = async (e) => {
    e.preventDefault();
    setLoading(true);
    setCredError(null);
    try {
      const result = await login(username, password);
      navigate(result?.mustChangePassword ? '/change-password' : (returnPath ?? HOME_PATH));
    } catch (err) {
      // 401/403 (and other 4xx) are bad credentials; a network failure (no status) or 5xx is not.
      const serviceProblem = !err?.status || err.status >= 500;
      setCredError(serviceProblem
        ? 'Could not sign in right now. Please try again.'
        : 'Invalid credentials');
    } finally {
      setLoading(false);
    }
  };

  return (
    <div data-testid="login-page" style={{ display: 'flex', justifyContent: 'center', padding: 'var(--space-xl)' }}>
      <div style={{ maxWidth: '380px', width: '100%' }}>
        {ssoMessage && (
          <div className="error-banner" data-testid="sso-error" style={{ marginBottom: 'var(--space-md)' }}>
            {ssoMessage}
            {refused && (
              <button type="button" className="btn btn-ghost" data-testid="sso-other-account" onClick={handleOtherAccount}>
                Use a different account
              </button>
            )}
          </div>
        )}

        <form onSubmit={handleSubmit} data-testid="login-form" style={{ padding: 'var(--space-xl)', border: '1px solid var(--border)', borderRadius: 'var(--radius-lg)' }}>
          <div style={{ textAlign: 'center', marginBottom: 'var(--space-lg)' }}>
            <img
              src="/favicon.svg"
              alt="Wikantik"
              width="48"
              height="48"
              style={{ display: 'block', margin: '0 auto var(--space-sm)' }}
            />
            <h2 style={{
              fontFamily: 'var(--font-display)',
              fontSize: '1.5rem',
              margin: 0,
              lineHeight: 1.2,
            }}>
              Sign in to Wikantik
            </h2>
            <div style={{
              fontFamily: 'var(--font-ui)',
              fontSize: '0.8rem',
              color: 'var(--text-muted)',
              marginTop: 'var(--space-xs)',
            }}>
              wiki.wikantik.com
            </div>
          </div>

          <SsoLoginButton returnTo={returnPath ? returnHref : null} onOtherAccount={refused ? handleOtherAccount : undefined} />

          {credError && (
            <div className="error-banner" data-testid="login-error" style={{ marginBottom: 'var(--space-md)' }}>
              {credError}
            </div>
          )}

          <div style={{ marginBottom: 'var(--space-md)' }}>
            <label style={{
              display: 'block',
              fontSize: '0.8rem',
              fontWeight: 500,
              color: 'var(--text-muted)',
              marginBottom: 'var(--space-xs)',
            }}>Username</label>
            <input
              type="text"
              name="username"
              data-testid="login-username"
              autoComplete="username"
              value={username}
              onChange={e => setUsername(e.target.value)}
              autoFocus
              style={{
                width: '100%',
                padding: 'var(--space-sm) var(--space-md)',
                border: '1px solid var(--border)',
                borderRadius: 'var(--radius-md)',
                fontSize: '1rem',
                background: 'var(--bg)',
              }}
            />
          </div>

          <div style={{ marginBottom: 'var(--space-lg)' }}>
            <label style={{
              display: 'block',
              fontSize: '0.8rem',
              fontWeight: 500,
              color: 'var(--text-muted)',
              marginBottom: 'var(--space-xs)',
            }}>Password</label>
            <input
              type="password"
              name="password"
              data-testid="login-password"
              autoComplete="current-password"
              value={password}
              onChange={e => setPassword(e.target.value)}
              style={{
                width: '100%',
                padding: 'var(--space-sm) var(--space-md)',
                border: '1px solid var(--border)',
                borderRadius: 'var(--radius-md)',
                fontSize: '1rem',
                background: 'var(--bg)',
              }}
            />
          </div>

          <button
            type="submit"
            className="btn btn-primary"
            data-testid="login-submit"
            disabled={loading}
            style={{ width: '100%', justifyContent: 'center', padding: 'var(--space-sm) var(--space-lg)' }}
          >
            {loading ? 'Signing in...' : 'Sign in'}
          </button>
        </form>
        {sso?.staffLoginUrl && (
          <p style={{ textAlign: 'center', fontSize: '0.8rem', marginTop: 'var(--space-md)' }}>
            <a href={staffSignInHref(sso, returnPath ? returnHref : null)}>Staff sign-in</a>
          </p>
        )}
      </div>
    </div>
  );
}
