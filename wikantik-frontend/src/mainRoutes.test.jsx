import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { screen, waitFor, act, fireEvent } from '@testing-library/react';
import { useEffect, useState } from 'react';
import { Outlet, useNavigate } from 'react-router-dom';

// The real main.jsx route tree with the real layouts (AdminLayout, WorkGate, WorkLayout); only their data hooks and the
// API are replaced. A missing chunk is a module whose import rejects. A layout that waits for its data shows a spinner or
// nothing, so the Suspense commits long before the leaf's code is asked for: that must not count as "the page rendered".
const CHUNK = 'Failed to fetch dynamically imported module: /assets/x.js';
const MESSAGE = 'This page could not be loaded. A new version of the wiki may be available.';
const MARKER = '__wikantik_route_reload';
const data = vi.hoisted(() => ({ gate: null, release: null, reload: null, usersMissing: true }));

// vitest wraps an error thrown by a mock factory; give the rejection the message a browser gives a missing chunk.
vi.mock('./navigation/lazyRoute', async (importOriginal) => {
  const actual = await importOriginal();
  return {
    ...actual,
    lazyRoute: (name, loader) => actual.lazyRoute(name, () => loader().catch(() => { throw new Error(CHUNK); })),
  };
});
vi.mock('./navigation/routeReload', async (importOriginal) => ({
  ...(await importOriginal()),
  reloadTo: (url) => data.reload(url),
}));
// Data arrives when the test opens the gate, as it would from the server.
function useGated(value) {
  const [loading, setLoading] = useState(true);
  useEffect(() => { data.gate.then(() => setLoading(false)); }, []);
  return loading ? { loading } : { loading, ...value };
}
vi.mock('./hooks/useAuth', () => ({
  AuthProvider: ({ children }) => children,
  useAuth: () => useGated({ user: { authenticated: true, roles: ['Admin'] } }),
}));
vi.mock('./hooks/useCapabilities', () => ({
  CapabilitiesProvider: ({ children }) => children,
  useCapabilities: () => useGated({ capabilities: { work: true } }),
}));
vi.mock('./api/work', () => ({
  getProject: async () => { await data.gate; return { key: 'P', name: 'Project', role: 'lead' }; },
  listSprints: async () => [],
}));
vi.mock('./styles/globals.css', () => ({}));
vi.mock('./styles/work.css', () => ({}));
vi.mock('./App', () => ({ default: () => <div data-testid="app"><Outlet /></div> }));
vi.mock('./components/PageView', () => ({
  default: function PageView() {
    const navigate = useNavigate();
    return <button type="button" onClick={() => navigate('/admin/users')}>to users</button>;
  },
}));
vi.mock('./components/pagegraph/PageGraphView.jsx', async () => {
  await data.gate;
  throw new Error(CHUNK);
});
vi.mock('./components/admin/AdminUsersPage', () => { throw new Error(CHUNK); });
vi.mock('./components/work/WorkDates', () => { throw new Error(CHUNK); });
vi.mock('./components/LoginPage', () => ({ default: () => <p>login form</p> }));

const address = () => window.location.pathname + window.location.search;
function setAddress(url) {
  window.history.replaceState(null, '', url);
}
const settle = () => act(() => new Promise((r) => setTimeout(r, 50)));

async function boot() {
  document.body.innerHTML = '<div id="root"></div>';
  data.gate = new Promise((r) => { data.release = r; });
  vi.resetModules();
  await act(() => import('./main.jsx'));
}

beforeEach(() => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  sessionStorage.clear();
  data.reload = vi.fn();
});
afterEach(() => vi.restoreAllMocks());

function blockStorage() {
  const blocked = () => { throw new Error('blocked'); };
  vi.spyOn(console, 'warn').mockImplementation(() => {});
  for (const m of ['getItem', 'setItem', 'removeItem']) vi.spyOn(Storage.prototype, m).mockImplementation(blocked);
}

// Starts at a URL and follows reloads the way a browser would, up to a limit; returns how many there were.
async function followReloads(start) {
  let url = start;
  for (let n = 0; n < 4; n++) {
    data.reload = vi.fn();
    setAddress(url);
    await boot();
    await settle();
    await act(async () => { data.release(); });
    await settle();
    if (data.reload.mock.calls.length === 0) return n;
    expect(data.reload).toHaveBeenCalledTimes(1);
    [[url]] = data.reload.mock.calls;
  }
  return 4;
}

const MISSING = [
  ['/admin/users', 'AdminUsersPage'],
  ['/work/P/dates', 'WorkDates'],
  ['/page-graph', 'PageGraphView'],
];

describe('main.jsx route tree', () => {
  it('has exactly one Suspense', () => {
    const source = readFileSync(resolve(__dirname, 'main.jsx'), 'utf8');
    expect(source.match(/<Suspense\b/g)).toHaveLength(1);
  });

  it('loads every lazy route through lazyRoute, under its own name', () => {
    const source = readFileSync(resolve(__dirname, 'main.jsx'), 'utf8');
    expect(source).not.toMatch(/\blazy\(/);
    const names = [...source.matchAll(/const (\w+) = lazyRoute\('(\w+)', \(\) => import\(/g)];
    expect(names.length).toBeGreaterThan(40);
    for (const [, variable, name] of names) expect(name).toBe(variable);
  });

  it.each(MISSING)('a missing leaf at %s reloads exactly once, then shows the message', async (path, name) => {
    expect(await followReloads(path)).toBe(1);
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
    expect(new URLSearchParams(window.location.search).get('_rr')).toBe(name);
    expect(sessionStorage.getItem(MARKER)).toBe(name);
  });

  it.each(MISSING)('a missing leaf at %s reloads exactly once when storage is blocked', async (path) => {
    blockStorage();
    expect(await followReloads(path)).toBe(1);
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
  });

  it.each(MISSING)('%s already carrying _rr shows the message without another reload', async (path, name) => {
    expect(await followReloads(`${path}?_rr=${name}`)).toBe(0);
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
    expect(address()).toBe(`${path}?_rr=${name}`);
  });

  it('a reload by the ladder (_r) is not a reload of this route: _r and _cb go at boot, and the route gets its own', async () => {
    setAddress('/admin/users?a=1&_r=1&_cb=5');
    sessionStorage.setItem('__wikantik_reload', '{"attempt":1}');
    await boot();
    expect(address()).toBe('/admin/users?a=1');
    expect(sessionStorage.getItem('__wikantik_reload')).toBeNull();
    await act(async () => { data.release(); });
    await waitFor(() => expect(data.reload).toHaveBeenCalledTimes(1));
    const url = new URL(data.reload.mock.calls[0][0], 'http://localhost');
    expect(url.pathname).toBe('/admin/users');
    expect(Object.fromEntries(url.searchParams)).toEqual({ a: '1', _rr: 'AdminUsersPage', _cb: expect.any(String) });
  });

  it('on client-side navigation, a failing leaf reloads once and its marker survives the layout loading', async () => {
    setAddress('/');
    await boot();
    fireEvent.click(await screen.findByText('to users'));
    await act(async () => { data.release(); });
    await waitFor(() => expect(sessionStorage.getItem(MARKER)).toBe('AdminUsersPage'));
    expect(data.reload).toHaveBeenCalledTimes(1);
  });

  it('a chunk that loads clears its own marker and _rr, and no other', async () => {
    sessionStorage.setItem(MARKER, 'LoginPage');
    setAddress('/login?a=1&_rr=LoginPage');
    await boot();
    expect(await screen.findByText('login form')).toBeInTheDocument();
    expect(sessionStorage.getItem(MARKER)).toBeNull();
    expect(address()).toBe('/login?a=1');

    sessionStorage.setItem(MARKER, 'WorkDates');
    setAddress('/login?_rr=WorkDates');
    await boot();
    expect(await screen.findByText('login form')).toBeInTheDocument();
    expect(sessionStorage.getItem(MARKER)).toBe('WorkDates');
    expect(address()).toBe('/login?_rr=WorkDates');
  });
});
