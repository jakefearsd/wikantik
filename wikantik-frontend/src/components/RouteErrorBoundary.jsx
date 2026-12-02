import { Component, useEffect } from 'react';
import { useLocation } from 'react-router-dom';

const ROUTE_MARKER = '__wikantik_route_reload';
const LADDER_KEY = '__wikantik_reload';
const CHUNK_FAILURE = /dynamically imported module|Importing a module script failed|error loading dynamically imported module|Unable to preload CSS/i;

function storageGet(key) {
  try {
    return sessionStorage.getItem(key);
  } catch (e) {
    console.warn('[route] sessionStorage unavailable; the address carries the reload count', e);
    return null;
  }
}

function storageSet(key, value) {
  try {
    sessionStorage.setItem(key, value);
  } catch (e) {
    console.warn('[route] sessionStorage unavailable; the address carries the reload count', e);
  }
}

function storageRemove(key) {
  try {
    sessionStorage.removeItem(key);
  } catch (e) {
    console.warn('[route] sessionStorage unavailable; nothing to clear', e);
  }
}

/** The address as the user asked for it: path, query and hash, without the reload bookkeeping. */
function cleanAddress() {
  const params = new URLSearchParams(window.location.search);
  params.delete('_r');
  params.delete('_cb');
  const query = params.toString();
  return window.location.pathname + (query ? '?' + query : '') + window.location.hash;
}

function reloadAddress() {
  const params = new URLSearchParams(window.location.search);
  params.set('_r', '1');
  params.set('_cb', String(Date.now()));
  return window.location.pathname + '?' + params.toString() + window.location.hash;
}

function homeAddress() {
  const base = (typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '';
  return base.replace(/\/$/, '') + '/';
}

export function isChunkFailure(error) {
  return CHUNK_FAILURE.test(String(error?.message ?? error ?? ''));
}

const defaultReload = (url) => window.location.replace(url);

class Boundary extends Component {
  constructor(props) {
    super(props);
    this.state = { error: null, reloading: false };
  }

  static getDerivedStateFromError(error) {
    return { error };
  }

  componentDidCatch(error, info) {
    console.error('RouteErrorBoundary caught:', error, info);
    if (!isChunkFailure(error)) return;
    const address = cleanAddress();
    const fromUrl = parseInt(new URLSearchParams(window.location.search).get('_r') || '0', 10) || 0;
    if (fromUrl >= 1 || storageGet(ROUTE_MARKER) === address) return;
    storageSet(ROUTE_MARKER, address);
    this.setState({ reloading: true });
    this.props.reload(reloadAddress());
  }

  componentDidUpdate(prevProps) {
    if (prevProps.locationKey !== this.props.locationKey && this.state.error) {
      this.setState({ error: null, reloading: false });
    }
  }

  render() {
    if (!this.state.error) return this.props.children;
    if (this.state.reloading) return <div className="route-loading" aria-busy="true" />;
    return (
      <div className="page-enter route-error" role="alert" style={{ textAlign: 'center', padding: 'var(--space-2xl) var(--space-lg)' }}>
        <p style={{ color: 'var(--text-muted)', marginBottom: 'var(--space-lg)' }}>
          This page could not be loaded. A new version of the wiki may be available.
        </p>
        <button type="button" className="btn btn-primary" onClick={() => this.props.reload(reloadAddress())}>Reload</button>
        <p style={{ marginTop: 'var(--space-lg)' }}>
          <a href={homeAddress()}>Go to the main page</a>
        </p>
      </div>
    );
  }
}

/**
 * Catches a route whose code could not be fetched (a tab open across a release asks for chunks the new
 * build no longer has). One automatic reload per address, then a message; any other error shows the message only.
 */
export default function RouteErrorBoundary({ reload = defaultReload, children }) {
  const location = useLocation();
  return <Boundary reload={reload} locationKey={location.key}>{children}</Boundary>;
}

/** Marks the app as rendered, which hands failures to the boundary instead of the index.html reload ladder. */
export function BootMarker() {
  useEffect(() => { window.__wikantikBooted = true; }, []);
  return null;
}

/** Mounted inside the Suspense, so it runs only when no route is suspended: the page really rendered. */
export function RouteRendered() {
  useEffect(() => {
    storageRemove(LADDER_KEY);
    storageRemove(ROUTE_MARKER);
    const params = new URLSearchParams(window.location.search);
    if (params.has('_r') || params.has('_cb')) {
      params.delete('_r');
      params.delete('_cb');
      const query = params.toString();
      window.history.replaceState(null, '', window.location.pathname + (query ? '?' + query : '') + window.location.hash);
    }
  }, []);
  return null;
}
