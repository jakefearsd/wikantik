import { Component, useLayoutEffect } from 'react';
import { useLocation } from 'react-router-dom';
import { markLeaving } from '../navigation/navigationGuard';
import { appBooted, mayReload, rememberReload, reloadAddress, reloadTo } from '../navigation/routeReload';

const CHUNK_FAILURE = /dynamically imported module|Importing a module script failed|error loading dynamically imported module|Unable to preload CSS/i;
// A reload that has not replaced the page by then was stopped (the browser asked, and the user stayed).
const RELOAD_GRACE_MS = 2000;

function homeAddress() {
  const base = (typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '';
  return base.replace(/\/$/, '') + '/';
}

function isChunkFailure(error) {
  return CHUNK_FAILURE.test(String(error?.message ?? error ?? ''));
}

/** The chunk a failed import was for (lazyRoute names it); the path when the error names none; null for other errors. */
function chunkOf(error) {
  if (!isChunkFailure(error)) return null;
  return error?.chunkName || window.location.pathname;
}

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
    const chunk = chunkOf(error);
    if (!chunk || !mayReload(chunk)) return;
    rememberReload(chunk);
    this.setState({ reloading: true });
    clearTimeout(this.graceTimer);
    this.graceTimer = setTimeout(() => this.setState({ reloading: false }), RELOAD_GRACE_MS);
    this.reload(chunk);
  }

  componentDidUpdate(prevProps) {
    if (prevProps.locationKey !== this.props.locationKey && this.state.error) {
      clearTimeout(this.graceTimer);
      this.setState({ error: null, reloading: false });
    }
  }

  componentWillUnmount() {
    clearTimeout(this.graceTimer);
  }

  // The user has already left the page (or asked for the reload), so the editor must not ask again.
  reload(chunk) {
    markLeaving();
    this.props.reload(reloadAddress(chunk));
  }

  render() {
    if (!this.state.error) return this.props.children;
    if (this.state.reloading) return <div className="route-loading" aria-busy="true" />;
    return (
      <div className="page-enter route-error" role="alert" style={{ textAlign: 'center', padding: 'var(--space-2xl) var(--space-lg)' }}>
        <p style={{ color: 'var(--text-muted)', marginBottom: 'var(--space-lg)' }}>
          This page could not be loaded. A new version of the wiki may be available.
        </p>
        <button type="button" className="btn btn-primary" onClick={() => this.reload(chunkOf(this.state.error))}>Reload</button>
        <p style={{ marginTop: 'var(--space-lg)' }}>
          <a href={homeAddress()}>Go to the main page</a>
        </p>
      </div>
    );
  }
}

/**
 * Catches a route whose code could not be fetched (a tab open across a release asks for chunks the new
 * build no longer has). One automatic reload per chunk, then a message; any other error shows the message only.
 */
export default function RouteErrorBoundary({ reload = reloadTo, children }) {
  const location = useLocation();
  return <Boundary reload={reload} locationKey={location.key}>{children}</Boundary>;
}

/**
 * Marks the app as started, which hands failures to the boundary instead of the index.html reload ladder, and settles
 * the ladder's own records. A layout effect: it must run before the first route's import can fail.
 */
export function BootMarker() {
  useLayoutEffect(() => {
    window.__wikantikBooted = true;
    appBooted();
  }, []);
  return null;
}
