import { describe, it, expect, vi, beforeEach } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { screen, waitFor, act, fireEvent } from '@testing-library/react';
import { Outlet, useNavigate } from 'react-router-dom';

// The real main.jsx route tree, with every heavy module replaced. A lazy chunk that is missing is a module whose
// import rejects, so each mock below either throws (missing chunk) or waits on a gate.
const CHUNK = 'Failed to fetch dynamically imported module: /assets/x.js';
const MESSAGE = 'This page could not be loaded. A new version of the wiki may be available.';
const gate = vi.hoisted(() => ({ release: null, promise: null }));

// vitest wraps an error thrown by a mock factory; give the rejection the message a browser gives a missing chunk.
vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal();
  const lazy = (load) => actual.lazy(() => load().catch(() => { throw new Error(CHUNK); }));
  return { ...actual, lazy, default: { ...actual.default, lazy } };
});
vi.mock('./hooks/useAuth', () => ({ AuthProvider: ({ children }) => children }));
vi.mock('./hooks/useCapabilities', () => ({ CapabilitiesProvider: ({ children }) => children }));
vi.mock('./styles/globals.css', () => ({}));
vi.mock('./App', () => ({ default: () => <div data-testid="app"><Outlet /></div> }));
vi.mock('./components/PageView', () => ({
  default: function PageView() {
    const navigate = useNavigate();
    return <button type="button" onClick={() => navigate('/admin/users')}>to users</button>;
  },
}));
vi.mock('./components/pagegraph/PageGraphView.jsx', async () => {
  await gate.promise;
  throw new Error(CHUNK);
});
vi.mock('./components/admin/AdminLayout', () => ({ default: () => <div data-testid="layout"><Outlet /></div> }));
vi.mock('./components/admin/AdminUsersPage', async () => {
  await gate.promise;
  throw new Error(CHUNK);
});

function setAddress(url) {
  window.history.replaceState(null, '', url);
}

async function boot() {
  document.body.innerHTML = '<div id="root"></div>';
  vi.resetModules();
  await import('./main.jsx');
}

beforeEach(() => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  
  sessionStorage.clear();
  gate.promise = new Promise((r) => { gate.release = r; });
});

describe('main.jsx route tree', () => {
  it('has exactly one Suspense, so nothing renders as "done" while a route is still loading', () => {
    const source = readFileSync(resolve(__dirname, 'main.jsx'), 'utf8');
    expect(source.match(/<Suspense\b/g)).toHaveLength(1);
  });

  it('a missing /page-graph chunk after a reload shows the message instead of reloading again', async () => {
    setAddress('/page-graph?_r=1&_cb=5');
    await boot();
    // The chunk is still being fetched: nothing may have been declared a success yet.
    await act(() => new Promise((r) => setTimeout(r, 50)));
    expect(window.location.search).toBe('?_r=1&_cb=5');
    await act(async () => { gate.release(); });
    expect(await screen.findByText(MESSAGE)).toBeInTheDocument();
    expect(sessionStorage.getItem('__wikantik_route_reload')).toBeNull();
  });

  it('keeps _r and _cb while a lazy child of a layout route is still loading, and after it failed', async () => {
    setAddress('/admin/users?_r=1&_cb=5');
    await boot();
    await act(() => new Promise((r) => setTimeout(r, 50)));
    expect(window.location.search).toBe('?_r=1&_cb=5');
    await act(async () => { gate.release(); });
    expect(await screen.findByText(MESSAGE)).toBeInTheDocument();
    expect(window.location.search).toBe('?_r=1&_cb=5');
    expect(sessionStorage.getItem('__wikantik_route_reload')).toBeNull();
  });

  it('on client-side navigation, a failing lazy child reloads once and the marker survives', async () => {
    setAddress('/');
    await boot();
    fireEvent.click(await screen.findByText('to users'));
    await act(async () => { gate.release(); });
    await waitFor(() => expect(sessionStorage.getItem('__wikantik_route_reload')).toBe('/admin/users'));
  });
});
