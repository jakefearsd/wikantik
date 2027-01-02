import { useState, useEffect, useRef, createContext, useContext } from 'react';
import { api } from '../api/client';
import { useQueryClient } from '@tanstack/react-query';
import { markStaffDevice } from '../analytics/umami';

const AuthContext = createContext(null);

// SSO availability is static server configuration, not per-session state, so we
// cache it. This keeps the "Continue with <provider>" button stable: it renders
// immediately on load (seeded from cache, no first-probe race) and never
// disappears when the /api/auth/user probe is in flight or fails transiently.
const SSO_CACHE_KEY = 'wikantik.sso';

// Set for the trip to the provider's sign-out address, which ends at the front page: where to go on to from there.
// Read by the first script in index.html.
const GO_ON_TO_KEY = 'wikantik.sso.goOnTo';

const accountChooser = (loginUrl) => `${loginUrl}?prompt=select_account`;

function readCachedSso() {
  try {
    const raw = window.localStorage.getItem(SSO_CACHE_KEY);
    return raw ? JSON.parse(raw) : null;
  } catch {
    return null;
  }
}

function writeCachedSso(sso) {
  try {
    window.localStorage.setItem(SSO_CACHE_KEY, JSON.stringify(sso));
  } catch {
    /* localStorage unavailable or over quota — non-fatal, button just won't pre-seed */
  }
}

/** How long to wait before asking again who is signed in, when the question did not reach the server. */
const ASK_AGAIN_MS = [300, 1500];

/**
 * Who is signed in. The browser drops what is under way when the network changes (another Wi-Fi, a VPN), and this is the
 * first request of a page: taken as an answer, that would show a signed-in person as a guest until the next load. Only
 * such a loss (fetch rejects with a TypeError) is asked again; an answer of the server, an error too, is one.
 */
async function whoIsSignedIn() {
  for (const ms of ASK_AGAIN_MS) {
    try {
      return await api.getUser();
    } catch (err) {
      if (!(err instanceof TypeError)) throw err;
      console.warn('[auth] could not ask who is signed in; asking again:', err.message);
      await new Promise((resolve) => { setTimeout(resolve, ms); });
    }
  }
  return api.getUser();
}

export function AuthProvider({ children }) {
  const queryClient = useQueryClient();
  const [user, setUser] = useState(null);
  const [loading, setLoading] = useState(true);
  const [sso, setSso] = useState(readCachedSso);

  // A promise chain (not async/await) so every setState call lives inside a
  // .then/.catch/.finally closure — safe to invoke directly from an effect.
  const refresh = () =>
    whoIsSignedIn()
      .then((data) => {
        setUser(data);
        // Update the sticky SSO config from the probe when present; never clear it
        // on a response that happens to omit it.
        if (data && data.sso) {
          setSso(data.sso);
          writeCachedSso(data.sso);
        }
        return data;
      })
      .catch(() => {
        // A failed probe means an unknown session, not "SSO is gone" — leave the
        // cached `sso` in place so the login button stays put.
        setUser({ authenticated: false, username: 'anonymous' });
        return null;
      })
      .finally(() => {
        setLoading(false);
      });

  useEffect(() => { refresh(); }, []);

  // Query-cached data (link previews included) is filtered by what the viewer may see, so none of it may outlive the
  // identity that fetched it (a restricted page's preview would otherwise reach the next anonymous hover, and an
  // admin table the next person to open that route, while its refetch is refused).
  const identity = user ? `${user.authenticated ? 'auth' : 'anon'}:${user.username ?? ''}` : null;
  const previousIdentity = useRef(null);
  // resetQueries, not clear: clear() destroys a query mid-fetch and strands a page mounted in the same commit on its
  // spinner; a reset drops every cached value and refetches the queries a mounted page is watching. The first
  // resolution (null -> identity) resets nothing: whatever is cached was fetched by that same viewer. Capabilities
  // are server configuration, the same for every viewer, so they survive.
  useEffect(() => {
    const previous = previousIdentity.current;
    previousIdentity.current = identity;
    if (previous !== null && previous !== identity) {
      queryClient.resetQueries({ predicate: (q) => q.queryKey[0] !== 'capabilities' });
    }
  }, [identity, queryClient]);

  // A browser that has signed in stops counting itself in reader analytics (it stays marked after sign-out).
  const signedIn = user?.authenticated === true;
  useEffect(() => { if (signedIn) markStaffDevice(); }, [signedIn]);

  // When a request returns 401/403, /api/auth/user gets re-queried so
  // RequireAuth can route to login. Debounced via `pending` so a burst of
  // failing /admin/* fetches doesn't spawn N parallel auth probes.
  useEffect(() => {
    let pending = false;
    const onAuthRequired = () => {
      if (pending) return;
      pending = true;
      Promise.resolve(refresh()).finally(() => { pending = false; });
    };
    window.addEventListener('wikantik:auth-required', onAuthRequired);
    return () => window.removeEventListener('wikantik:auth-required', onAuthRequired);
  }, []);

  const login = async (username, password) => {
    const result = await api.login(username, password);
    const probed = await refresh();
    // The credentials were accepted but the session could not be confirmed:
    // do not let the caller navigate on as if signed in.
    if (!probed?.authenticated) {
      throw new Error('Signed in, but the session could not be confirmed');
    }
    return result;
  };

  // Resolves to true when the browser is leaving for the identity provider's sign-out address, which ends that session
  // too and comes back to the front page: the caller must then not navigate. `signOutUrl` is for a caller that already
  // has the address (account deletion, whose own answer carries it because the session is gone afterwards).
  const logout = async ({ signOutUrl } = {}) => {
    const leaveFor = await endSession() || signOutUrl;
    if (!leaveFor) return false;
    window.location.assign(leaveFor);
    return true;
  };

  // The way out of a refused single sign-on: ends the provider's session, which would only answer with the same person,
  // and leads to its account chooser: the staff provider's for a refused staff sign-in. Resolves to false when single
  // sign-on is off.
  const chooseOtherAccount = async ({ staff = false } = {}) => {
    if (!sso?.enabled) return false;
    const chooser = accountChooser((staff && sso.staffLoginUrl) || sso.loginUrl);
    const signOutUrl = await endSession().catch((err) => {
      console.warn('[auth] signing out of the refused sign-in failed:', err?.message || err);
      return null;
    });
    // Only now: the answer to signing out carries Clear-Site-Data, which wipes the storage of this site.
    if (signOutUrl) sessionStorage.setItem(GO_ON_TO_KEY, chooser);
    window.location.assign(signOutUrl || chooser);
    return true;
  };

  // Ends the wiki's session; resolves to the provider's sign-out address, if there is one.
  const endSession = async () => {
    // Flip local state to anonymous unconditionally. The POST invalidates
    // the server session; we don't depend on its response completing, and
    // we don't rely on refresh() running, because either can be dropped
    // (promise rejection, browser tab throttling, connection reset) and
    // leave the UI stuck on an authenticated badge pointing at a dead
    // session.
    try {
      return (await api.logout())?.signOutUrl;
    } finally {
      setUser({ authenticated: false, username: 'anonymous', roles: [] });
    }
  };

  return (
    <AuthContext.Provider value={{ user, loading, sso, login, logout, chooseOtherAccount, refresh }}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
}
