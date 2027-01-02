import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClientProvider } from '@tanstack/react-query';
import { createTestQueryClient } from '../test/queryClient';
import { AuthProvider } from '../hooks/useAuth';
import LoginPage from './LoginPage';
import { api } from '../api/client';

// ---------------------------------------------------------------------------
// Mock api/client so AuthProvider.useEffect does not fire real HTTP calls.
// ---------------------------------------------------------------------------
vi.mock('../api/client', () => ({
  api: {
    getUser: vi.fn().mockResolvedValue({ authenticated: false, username: 'anonymous', roles: [] }),
    login: vi.fn(),
    logout: vi.fn(),
    updateProfile: vi.fn(),
  },
}));

beforeEach(() => {
  vi.clearAllMocks();
});

/**
 * Render LoginPage inside a MemoryRouter with the given initial URL.
 * AuthProvider wraps it so useAuth() does not throw.
 * A / and /change-password stub route are included to capture navigation.
 */
function renderLoginPage(initialEntry = '/login') {
  return render(
    <MemoryRouter initialEntries={[initialEntry]}>
      <QueryClientProvider client={createTestQueryClient()}>
<AuthProvider>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route path="/" element={<div data-testid="wiki-main">Wiki Main</div>} />
          <Route path="/change-password" element={<div data-testid="change-password-page">Change Password</div>} />
          <Route path="/wiki/:name" element={<div data-testid="returned-page">Returned</div>} />
        </Routes>
      </AuthProvider>
</QueryClientProvider>
    </MemoryRouter>,
  );
}

describe('LoginPage', () => {
  it('renders the login page container', () => {
    renderLoginPage('/login');
    expect(screen.getByTestId('login-page')).toBeInTheDocument();
  });

  it('shows the sso-error banner with sso_callback_failed message', () => {
    renderLoginPage('/login?error=sso_callback_failed');
    const banner = screen.getByTestId('sso-error');
    expect(banner).toBeInTheDocument();
    expect(banner).toHaveTextContent(
      'Single sign-on could not be completed. Please try signing in again.',
    );
  });

  it('shows the sso-error banner with no_sso_client message', () => {
    renderLoginPage('/login?error=no_sso_client');
    const banner = screen.getByTestId('sso-error');
    expect(banner).toBeInTheDocument();
    expect(banner).toHaveTextContent(
      'Single sign-on is not configured. Contact your administrator.',
    );
  });

  it('shows the sso-error banner with sso_redirect_failed message', () => {
    renderLoginPage('/login?error=sso_redirect_failed');
    const banner = screen.getByTestId('sso-error');
    expect(banner).toBeInTheDocument();
    expect(banner).toHaveTextContent(
      'Could not start single sign-on. Please try again.',
    );
  });

  describe('after a refused sign-in', () => {
    const SSO = { enabled: true, loginUrl: '/sso/login', providerLabel: 'Google' };
    let assign;
    beforeEach(() => {
      assign = vi.fn();
      vi.stubGlobal('location', { ...window.location, assign });
      api.getUser.mockResolvedValue({ authenticated: false, username: 'anonymous', roles: [], sso: SSO });
      api.logout.mockResolvedValue({ success: true, signOutUrl: 'https://auth.example/logout' });
    });
    afterEach(() => { vi.unstubAllGlobals(); sessionStorage.clear(); });

    it.each([
      ['sso_account_exists', 'Sign in with its password instead.'],
      ['sso_account_locked', 'This account is locked.'],
      ['sso_refused', 'could not be matched to one account'],
    ])('explains the refusal %s and offers another account', async (code, text) => {
      renderLoginPage(`/login?error=${code}`);
      expect(screen.getByTestId('sso-error')).toHaveTextContent(text);
      await screen.findByTestId('sso-login-button');
      fireEvent.click(screen.getByTestId('sso-other-account'));
      await waitFor(() => expect(assign).toHaveBeenCalledWith('https://auth.example/logout'));
    });

    it('the provider button leads to another account too: the same one would only be refused again', async () => {
      renderLoginPage('/login?error=sso_account_exists');
      const notPrevented = fireEvent.click(await screen.findByTestId('sso-login-button'));
      expect(notPrevented).toBe(false);
      await waitFor(() => expect(assign).toHaveBeenCalledWith('https://auth.example/logout'));
    });
  });

  describe('staff sign-in', () => {
    const sso = { enabled: true, loginUrl: '/sso/login', providerLabel: 'Google', staffLoginUrl: '/sso/staff/login' };
    let assign;
    beforeEach(() => {
      assign = vi.fn();
      vi.stubGlobal('location', { ...window.location, assign });
    });
    afterEach(() => { vi.unstubAllGlobals(); sessionStorage.clear(); localStorage.clear(); });

    it('is a quiet link that keeps the page to return to', async () => {
      api.getUser.mockResolvedValue({ authenticated: false, username: 'anonymous', roles: [], sso });
      renderLoginPage('/login?return=/wiki/Foo');
      expect(await screen.findByRole('link', { name: 'Staff sign-in' })).toHaveAttribute('href', '/sso/staff/login?return=%2Fwiki%2FFoo');
    });

    it('is not there without a staff provider', async () => {
      api.getUser.mockResolvedValue({ authenticated: false, username: 'anonymous', roles: [], sso: { ...sso, staffLoginUrl: undefined } });
      renderLoginPage('/login');
      await screen.findByTestId('sso-login-button');
      expect(screen.queryByRole('link', { name: 'Staff sign-in' })).toBeNull();
    });

    it('after a refused staff sign-in another account is chosen at the staff provider', async () => {
      api.getUser.mockResolvedValue({ authenticated: false, username: 'anonymous', roles: [], sso });
      api.logout.mockResolvedValue({ success: true });
      renderLoginPage('/login?error=sso_account_exists&from=staff');
      await screen.findByRole('link', { name: 'Staff sign-in' });
      fireEvent.click(screen.getByTestId('sso-other-account'));
      await waitFor(() => expect(assign).toHaveBeenCalledWith('/sso/staff/login?prompt=select_account'));
    });
  });

  it('says Google sign-in is unavailable while the provider is down, and keeps the password form', async () => {
    api.getUser.mockResolvedValue({
      authenticated: false, username: 'anonymous', roles: [],
      sso: { enabled: true, loginUrl: '/sso/login', providerLabel: 'Google' },
    });
    renderLoginPage('/login?error=sso_unavailable');
    await waitFor(() => expect(screen.getByTestId('sso-error')).toHaveTextContent('Google sign-in is unavailable right now.'));
    expect(screen.queryByTestId('sso-other-account')).not.toBeInTheDocument();
    expect(screen.getByTestId('login-password')).toBeInTheDocument();
  });

  it('shows a generic message for an unknown error code', () => {
    renderLoginPage('/login?error=mystery_code');
    const banner = screen.getByTestId('sso-error');
    expect(banner).toBeInTheDocument();
    expect(banner).toHaveTextContent('Sign-in failed. Please try again.');
  });

  it('does NOT render the sso-error banner when no error param is present', () => {
    renderLoginPage('/login');
    expect(screen.queryByTestId('sso-error')).not.toBeInTheDocument();
  });

  it('renders the username, password and submit fields', () => {
    renderLoginPage('/login');
    expect(screen.getByTestId('login-username')).toBeInTheDocument();
    expect(screen.getByTestId('login-password')).toBeInTheDocument();
    expect(screen.getByTestId('login-submit')).toBeInTheDocument();
  });

  it('navigates to /change-password when login resolves with mustChangePassword: true', async () => {
    const { api } = await import('../api/client');
    // login returns a token + mustChangePassword flag; getUser reflects the
    // new authenticated state on the subsequent refresh() probe.
    api.login.mockResolvedValue({ success: true, mustChangePassword: true });
    api.getUser.mockResolvedValue({ authenticated: true, username: 'bob', roles: ['Authenticated'], mustChangePassword: true });

    renderLoginPage('/login');

    fireEvent.change(screen.getByTestId('login-username'), { target: { value: 'bob' } });
    fireEvent.change(screen.getByTestId('login-password'), { target: { value: 'temppass' } });
    fireEvent.click(screen.getByTestId('login-submit'));

    await waitFor(() => {
      expect(screen.getByTestId('change-password-page')).toBeInTheDocument();
    });
  });

  describe('return parameter (land back on the page you signed in from)', () => {
    async function signIn(entry) {
      const { api } = await import('../api/client');
      api.login.mockResolvedValue({ success: true });
      api.getUser.mockResolvedValue({ authenticated: true, username: 'bob', roles: ['Authenticated'] });
      renderLoginPage(entry);
      fireEvent.change(screen.getByTestId('login-username'), { target: { value: 'bob' } });
      fireEvent.change(screen.getByTestId('login-password'), { target: { value: 'pw' } });
      fireEvent.click(screen.getByTestId('login-submit'));
    }

    it('password sign-in navigates to the return path', async () => {
      await signIn('/login?return=%2Fwiki%2FSomePage');
      expect(await screen.findByTestId('returned-page')).toBeInTheDocument();
    });

    it('password sign-in ignores an off-site return path and goes home', async () => {
      await signIn('/login?return=%2F%2Fevil.example%2Fwiki%2FX');
      expect(await screen.findByTestId('wiki-main')).toBeInTheDocument();
    });

    it('hands the return path to the SSO button', async () => {
      const { api } = await import('../api/client');
      api.getUser.mockResolvedValue({
        authenticated: false, username: 'anonymous', roles: [],
        sso: { enabled: true, loginUrl: '/sso/login', providerLabel: 'Google' },
      });
      renderLoginPage('/login?return=%2Fwiki%2FSomePage');
      const link = await screen.findByTestId('sso-login-button');
      expect(link.getAttribute('href')).toBe('/sso/login?return=%2Fwiki%2FSomePage');
    });

    it('sends the SSO button no return path when none was given', async () => {
      const { api } = await import('../api/client');
      api.getUser.mockResolvedValue({
        authenticated: false, username: 'anonymous', roles: [],
        sso: { enabled: true, loginUrl: '/sso/login', providerLabel: 'Google' },
      });
      renderLoginPage('/login');
      const link = await screen.findByTestId('sso-login-button');
      expect(link.getAttribute('href')).toBe('/sso/login');
    });
  });

  describe('failure messages (bughunt S8)', () => {
    async function submit(rejection) {
      const { api } = await import('../api/client');
      api.login.mockRejectedValue(rejection);
      renderLoginPage('/login');
      fireEvent.change(screen.getByTestId('login-username'), { target: { value: 'bob' } });
      fireEvent.change(screen.getByTestId('login-password'), { target: { value: 'pw' } });
      fireEvent.click(screen.getByTestId('login-submit'));
    }

    it('still says Invalid credentials for a 401', async () => {
      await submit(Object.assign(new Error('bad'), { status: 401 }));
      expect(await screen.findByText(/invalid credentials/i)).toBeInTheDocument();
    });

    it('does not call a server error or network failure invalid credentials', async () => {
      await submit(Object.assign(new Error('boom'), { status: 503 }));
      expect(await screen.findByText(/try again/i)).toBeInTheDocument();
      expect(screen.queryByText(/invalid credentials/i)).toBeNull();
    });
  });
});
