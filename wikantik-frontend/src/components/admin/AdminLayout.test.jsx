// AdminLayout.test.jsx
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import AdminLayout from './AdminLayout';

// Mutable auth value so each test can set the user/loading shape it needs.
let authValue = { user: { authenticated: true, roles: ['Admin'] }, loading: false };
vi.mock('../../hooks/useAuth', () => ({
  useAuth: () => authValue,
}));

beforeEach(() => {
  authValue = { user: { authenticated: true, roles: ['Admin'] }, loading: false };
});

// Renders AdminLayout under a router with a child route and a separate
// destination route so a <Navigate> redirect is observable by content.
function renderWithRoutes(address = '/admin/users') {
  return render(
    <MemoryRouter initialEntries={[address]}>
      <Routes>
        <Route path="/admin" element={<AdminLayout />}>
          <Route path="users" element={<div>USERS CONTENT</div>} />
        </Route>
        <Route path="/" element={<div>WIKI MAIN PAGE</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('AdminLayout', () => {
  it('renders the routed child and no longer renders the old top-nav', () => {
    renderWithRoutes();
    expect(screen.getByText('USERS CONTENT')).toBeInTheDocument();
    // The old in-content nav link is gone (nav now lives in AdminSidebar).
    expect(screen.queryByRole('link', { name: 'Knowledge Graph' })).toBeNull();
  });

  it('redirects an authenticated non-admin to /', () => {
    authValue = { user: { authenticated: true, roles: ['User'] }, loading: false };
    renderWithRoutes();
    expect(screen.queryByText('USERS CONTENT')).toBeNull();
    expect(screen.getByText('WIKI MAIN PAGE')).toBeInTheDocument();
  });

  it('redirects an unauthenticated user to /', () => {
    authValue = { user: null, loading: false };
    renderWithRoutes();
    expect(screen.queryByText('USERS CONTENT')).toBeNull();
    expect(screen.getByText('WIKI MAIN PAGE')).toBeInTheDocument();
  });

  describe('when staff have a sign-in of their own', () => {
    const sso = { enabled: true, loginUrl: '/sso/login', staffLoginUrl: '/sso/staff/login' };

    it.each([
      ['an administrator signed in as a reader', { authenticated: true, roles: ['Authenticated'], administrationWithheld: true }],
      ['somebody who is not signed in', { authenticated: false, roles: [] }],
      ['somebody unknown', null],
    ])('offers it to %s, and comes back to the same page', (_who, user) => {
      authValue = { user, sso, loading: false };
      renderWithRoutes('/admin/users?q=a b');
      expect(screen.queryByText('USERS CONTENT')).toBeNull();
      expect(screen.queryByText('WIKI MAIN PAGE')).toBeNull();
      expect(screen.getByRole('link', { name: 'Sign in as staff' }))
        .toHaveAttribute('href', `/sso/staff/login?return=${encodeURIComponent('/admin/users?q=a b')}`);
    });

    it('sends a reader who administers nothing away, as ever', () => {
      authValue = { user: { authenticated: true, roles: ['Authenticated'], administrationWithheld: false }, sso, loading: false };
      renderWithRoutes();
      expect(screen.getByText('WIKI MAIN PAGE')).toBeInTheDocument();
    });
  });

  it('renders nothing (no child, no redirect) while auth is loading', () => {
    authValue = { user: null, loading: true };
    renderWithRoutes();
    expect(screen.queryByText('USERS CONTENT')).toBeNull();
    // Still loading — must not have redirected to the wiki yet either.
    expect(screen.queryByText('WIKI MAIN PAGE')).toBeNull();
  });
});
