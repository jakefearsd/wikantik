import { useReaderAnalytics } from './analytics/useReaderAnalytics';
import { useState, useEffect, useCallback } from 'react';
import { Outlet, useLocation, useNavigate } from 'react-router-dom';
import Sidebar from './components/Sidebar';
import AdminSidebar from './components/admin/AdminSidebar';
import { siteFrame } from './tools/siteFrameSlot';
import { lazyRoute } from './navigation/lazyRoute';
import { useAuth } from './hooks/useAuth';
import { ToastProvider } from './components/ui/ToastProvider';
import { NavigationGuardProvider } from './navigation/NavigationGuardProvider';
import { NewPageProvider } from './newpage/NewPageProvider';
import QuickOverlay from './components/QuickOverlay';
import { useGlobalHotkeys } from './hooks/useGlobalHotkeys';
import { runCommand } from './commands/registry';
import { useGlobalCommands } from './commands/useGlobalCommands';

// From the administration's own chunk, which the route asks for at the same time, so that an article does not carry it.
const ToolAdminSidebar = lazyRoute('AdminLayout', () => import('./components/admin/AdminLayout').then((m) => ({ default: m.ToolAdminSidebar })));

// Needs the NavigationGuardProvider context, so it renders inside it rather than in App's own body.
function GlobalCommands(props) {
  useGlobalCommands(props);
  return null;
}

/* global __APP_VERSION__ */
// Semantic version baked in at build time (Maven project.version → vite define).
// Defensive typeof guard for any context where the define isn't applied.
const APP_VERSION = typeof __APP_VERSION__ !== 'undefined' ? __APP_VERSION__ : 'dev';
// Prefix "v" only for real release/snapshot versions (e.g. 2.0.11), not for "dev".
const APP_VERSION_LABEL = /^\d/.test(APP_VERSION) ? `v${APP_VERSION}` : APP_VERSION;

/** The navigation beside the page: of the administration or of the wiki, in the design system's frame or in today's. */
function Navigation({ frame, admin, collapsed, mobileOpen, onMobileClose, ...rest }) {
  if (admin) return frame ? <ToolAdminSidebar open={mobileOpen} collapsed={collapsed} onClose={onMobileClose} /> : <AdminSidebar />;
  if (frame) return <frame.SideNav open={mobileOpen} collapsed={collapsed} onClose={onMobileClose} />;
  return <Sidebar collapsed={collapsed} mobileOpen={mobileOpen} onMobileClose={onMobileClose} {...rest} />;
}

function Footer() {
  return (
    <footer className="site-footer">
      <a href="/privacy-policy.html">Privacy Policy</a>
      <span className="site-footer-sep" aria-hidden="true">·</span>
      <a href="/terms-of-service.html">Terms of Service</a>
      <span className="site-footer-sep" aria-hidden="true">·</span>
      <span className="site-footer-version" data-testid="app-version" title="Wikantik version">{APP_VERSION_LABEL}</span>
    </footer>
  );
}

export default function App() {
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);
  const [mobileOpen, setMobileOpen] = useState(false);
  const [updateAvailable, setUpdateAvailable] = useState(false);
  const [overlayMode, setOverlayMode] = useState(null); // null | 'pages' | 'commands'
  const { user } = useAuth();

  // Mod-K/O open the quick overlay on pages, Mod-P on commands, from any route (admin or wiki)
  const openOverlay = useCallback((mode) => setOverlayMode(mode), []);
  const openDailyNoteCmd = useCallback(() => {
    Promise.resolve(runCommand('daily-note')).catch((err) => console.warn('[daily-note] command failed', err?.message || err));
  }, []);
  useGlobalHotkeys({ onOpenOverlay: openOverlay, onDailyNote: openDailyNoteCmd });
  const toggleSidebar = useCallback(() => setSidebarCollapsed((c) => !c), []);
  const location = useLocation();
  useReaderAnalytics();
  const navigate = useNavigate();
  const isEditorRoute = location.pathname.startsWith('/edit/');
  const isAdminRoute = location.pathname.startsWith('/admin');
  const isGraphRoute = location.pathname === '/page-graph';
  const frame = siteFrame();
  const closeMobile = useCallback(() => setMobileOpen(false), []);
  const toggleMobile = useCallback(() => setMobileOpen((o) => !o), []);

  // Close mobile sidebar when user successfully authenticates. Derived during
  // render (store-previous-and-compare) rather than an effect, so the close
  // happens in the same commit as the auth transition instead of one render late.
  const [prevAuthenticated, setPrevAuthenticated] = useState(user?.authenticated);
  if (user?.authenticated !== prevAuthenticated) {
    setPrevAuthenticated(user?.authenticated);
    if (user?.authenticated) setMobileOpen(false);
  }

  // Mid-session flag: if the server marks the account must-change-password
  // (e.g. after a 403 PASSWORD_CHANGE_REQUIRED fires wikantik:auth-required →
  // refresh()), redirect to the change-password form from any route.
  useEffect(() => {
    if (user?.authenticated && user.mustChangePassword
        && location.pathname !== '/change-password') {
      navigate('/change-password', { replace: true });
    }
  }, [user, location.pathname, navigate]);

  // Listen for server version mismatch
  useEffect(() => {
    function onVersionMismatch(e) {
      let dismissed = null;
      try {
        dismissed = sessionStorage.getItem('__wikantik_dismissed_version');
      } catch (err) {
        console.warn('[update] sessionStorage unavailable; showing the update notice', err);
      }
      if (dismissed !== e.detail.serverVersion) {
        setUpdateAvailable(e.detail.serverVersion);
      }
    }
    window.addEventListener('wikantik:version-mismatch', onVersionMismatch);
    return () => window.removeEventListener('wikantik:version-mismatch', onVersionMismatch);
  }, []);

  // A part of a page (math, diagrams, highlighting) that cannot be fetched means the server has a newer build.
  // Routes are handled by RouteErrorBoundary; the importing code still sees its own rejection.
  useEffect(() => {
    function onPreloadError() {
      window.dispatchEvent(new CustomEvent('wikantik:version-mismatch', { detail: { serverVersion: 'unknown' } }));
    }
    window.addEventListener('vite:preloadError', onPreloadError);
    return () => window.removeEventListener('vite:preloadError', onPreloadError);
  }, []);

  const dismissUpdate = useCallback(() => {
    try {
      sessionStorage.setItem('__wikantik_dismissed_version', updateAvailable);
    } catch (err) {
      console.warn('[update] sessionStorage unavailable; the notice is dismissed for this page only', err);
    }
    setUpdateAvailable(false);
  }, [updateAvailable]);

  return (
    <ToastProvider>
    <NavigationGuardProvider>
    <NewPageProvider>
    <GlobalCommands openOverlay={openOverlay} toggleSidebar={toggleSidebar} />
    <div className="app-layout">
      <a href="#main-content" className="skip-link">Skip to content</a>
      {updateAvailable && (
        <div className="update-toast" role="status">
          <span>A new version is available.</span>
          <button onClick={() => window.location.reload()}>Reload</button>
          <button onClick={dismissUpdate} aria-label="Dismiss">&times;</button>
        </div>
      )}
      {mobileOpen && (
        <div className="sidebar-backdrop" onClick={() => setMobileOpen(false)} />
      )}
      {frame && <frame.TopBar menuOpen={mobileOpen} onMenu={toggleMobile} collapsed={sidebarCollapsed} onCollapse={toggleSidebar} onSearch={() => openOverlay('pages')} />}
      <Navigation frame={frame} admin={isAdminRoute} collapsed={sidebarCollapsed} onToggle={toggleSidebar}
        mobileOpen={mobileOpen} onMobileClose={closeMobile} onMobileOpen={() => setMobileOpen(true)} onOpenSearch={() => openOverlay('pages')} />
      <main className={`app-main ${sidebarCollapsed ? 'expanded' : ''}`}>
        <div id="main-content" className={`app-content${(isEditorRoute || isAdminRoute) ? ' app-content-wide' : ''}${isGraphRoute ? ' app-content-full' : ''}`}>
          <Outlet />
        </div>
        {!isAdminRoute && !isEditorRoute && (frame ? <frame.SiteFooter version={APP_VERSION_LABEL} /> : <Footer />)}
      </main>
    </div>
      {overlayMode !== null && <QuickOverlay mode={overlayMode} onClose={() => setOverlayMode(null)} />}
    </NewPageProvider>
    </NavigationGuardProvider>
    </ToastProvider>
  );
}
