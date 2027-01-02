// The frame of every page with the design system on (SDS-20): the top bar, the side navigation below it and the
// footer. A chunk of its own, loaded before the first render (tools/siteFrameSlot.js), so that nobody else carries it.
import { useEffect, useMemo, useRef, useState } from 'react';
import { Link, NavLink, useHref, useLocation, useParams } from 'react-router-dom';
import { getReaderPageContext, track } from '../analytics/umami';
import { useRegisterCommands, useRunCommand } from '../commands/useCommands';
import ClusterTree from '../components/ClusterTree';
import CollapsibleSection from '../components/CollapsibleSection';
import ExportDialog from '../components/ExportDialog';
import ImportDialog from '../components/ImportDialog';
import LoginForm from '../components/LoginForm';
import { PreviewList } from '../components/PersonalZone';
import Button from '../design-system/Button';
import Icon from '../design-system/Icon';
import IdentityMenu from '../design-system/IdentityMenu';
import Menu from '../design-system/Menu';
import ProductMark from '../design-system/ProductMark';
import { useAuth } from '../hooks/useAuth';
import { useDarkMode } from '../hooks/useDarkMode';
import { useDrafts } from '../hooks/useDrafts';
import { useMedia } from '../hooks/useMedia';
import { useMyPages } from '../hooks/useMyPages';
import { useRecentlyViewed } from '../hooks/useRecentlyViewed';
import { useUnreadMentions } from '../hooks/useUnreadMentions';
import { useGuardedNavigate } from '../navigation/NavigationGuardProvider';
import { useNewPage } from '../newpage/NewPageProvider';
import { HOME_PAGE, HOME_PATH } from '../utils/homePage';
import { formatKeys } from '../utils/keyHints';
import { BLOG_URL } from '../utils/siteLinks';
import { staffSignInHref } from '../utils/staffSignIn';
import { setBarSlot } from './barSlot';

const PHONE = '(max-width: 768px)';
/** From here down the main places stand in the navigation: the bar has no room for them on one line. */
const NARROW = '(max-width: 1100px)';
/** The id of the navigation the bar folds, the administration's (ToolAdminSidebar) too. */
const SIDE_NAV_ID = 'site-nav';
const isAdmin = (user) => !!user?.authenticated && !!user.roles?.includes('Admin');

/** The page being read; the front page has no name in its address. */
function useActivePage() {
  const { name } = useParams();
  const { pathname } = useLocation();
  return name ?? (pathname === HOME_PATH ? HOME_PAGE : undefined);
}

function Places({ className, onNavigate }) {
  const page = useActivePage();
  const linkClass = ({ isActive }) => `site-place${isActive ? ' is-active' : ''}`;
  return (
    <nav aria-label="Main places" className={className}>
      <NavLink to="/wiki/RecentChanges" className={linkClass} onClick={onNavigate}>Recent changes</NavLink>
      <NavLink to="/wiki/PageIndex" className={linkClass} onClick={onNavigate}>Page index</NavLink>
      <NavLink to={page ? `/page-graph?focus=${encodeURIComponent(page)}` : '/page-graph'} className={linkClass} onClick={onNavigate}>Page graph</NavLink>
    </nav>
  );
}

/** Everything the person may make, in one menu (SDS-21). */
function Create({ onImport }) {
  const { openNewPage } = useNewPage();
  const run = useRunCommand();
  return (
    <Menu
      label="Create"
      align="start"
      buttonClassName="btn btn-primary site-create"
      items={[
        { id: 'page', label: 'New page', onSelect: () => openNewPage() },
        { id: 'daily', label: 'Today\'s daily note', onSelect: () => run('daily-note') },
        { id: 'import', label: 'Import an Obsidian vault…', divided: true, onSelect: onImport },
      ]}
    >
      <Icon name="plus" size={16} /><span className="site-create-word">Create</span>
    </Menu>
  );
}

function SignIn() {
  const [dark, toggleDark] = useDarkMode();
  const [asked, setAsked] = useState(false);
  const theme = dark ? 'Light theme' : 'Dark theme';
  return (
    <>
      <button type="button" className="site-icon-button" aria-label={theme} title={theme} onClick={toggleDark}><Icon name={dark ? 'sun' : 'moon'} size={18} /></button>
      <div data-testid="user-badge" data-authenticated="false">
        <Button
          data-testid="user-badge-signin"
          onClick={() => {
            track('sign-in-click', { canonical_id: getReaderPageContext().canonicalId });
            setAsked(true);
          }}
        >
          Sign in
        </Button>
      </div>
      {asked && <LoginForm onClose={() => setAsked(false)} />}
    </>
  );
}

/** The person: what waits for them, and the identity every tool shows at this place (SA-121, contract SA-123). */
function Person({ user, onExport }) {
  const go = useGuardedNavigate();
  const { logout, sso } = useAuth();
  const adminHref = useHref('/admin');
  const [dark, toggleDark] = useDarkMode();
  const { count } = useUnreadMentions();
  const narrow = useMedia(PHONE);
  const admin = isAdmin(user);
  const items = [
    { id: 'preferences', label: 'Preferences', onSelect: () => go('/preferences') },
    { id: 'export', label: 'Export to Obsidian…', onSelect: onExport },
    { id: 'theme', label: dark ? 'Light theme' : 'Dark theme', icon: dark ? 'sun' : 'moon', divided: true, onSelect: toggleDark },
    ...(admin ? [{ id: 'administration', label: 'Administration', onSelect: () => go('/admin') }] : []),
    // An administrator who came through the readers' sign-in
    ...(user.administrationWithheld && sso?.staffLoginUrl
      ? [{ id: 'staff', label: 'Sign in as staff', href: staffSignInHref(sso, adminHref) }] : []),
  ];
  return (
    <>
      <Link to="/me/mentions" className="site-icon-button" title="Mentions" aria-label={count > 0 ? `Mentions, ${count} unread` : 'Mentions'}>
        <Icon name="inbox" size={18} />{count > 0 && <span className="site-count" aria-hidden="true">{count}</span>}
      </Link>
      <div data-testid="user-badge" data-authenticated="true" data-username={user.username} data-login-name={user.loginPrincipal || user.username}>
        <IdentityMenu
          name={user.username}
          detail={user.loginPrincipal}
          role={admin ? 'Administrator' : undefined}
          toolName="Wikantik"
          appItems={items}
          onSignOut={() => logout()}
          compact={narrow}
        />
      </div>
    </>
  );
}

/**
 * The bar at the top of every page. Its first button folds the navigation below it: on a phone that is a drawer
 * (`menuOpen`, `onMenu`), elsewhere a column that stands open until it is put away (`collapsed`, `onCollapse`).
 */
export function TopBar({ menuOpen, onMenu, collapsed, onCollapse, onSearch }) {
  useDarkMode(); // the theme stands on the page also while it is not known who reads
  const { user } = useAuth();
  const [dialog, setDialog] = useState(null); // null | 'export' | 'import'
  const phone = useMedia(PHONE);
  const narrow = useMedia(NARROW);
  const menu = useRef(null);
  const shown = phone ? menuOpen : !collapsed;
  useEffect(() => {
    if (!phone || !menuOpen) return undefined;
    const onKey = (e) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return;
      onMenu();
      menu.current?.focus();
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [phone, menuOpen, onMenu]);
  const importCommands = useMemo(() => (user?.canCreatePages
    ? [{ id: 'import-vault', title: 'Import Obsidian vault…', section: 'Page', run: () => setDialog('import') }]
    : []), [user?.canCreatePages]);
  useRegisterCommands(importCommands, [importCommands]);
  return (
    <header className="site-bar">
      <button type="button" className="site-icon-button site-menu" ref={menu} aria-label="Menu" aria-expanded={shown} aria-controls={SIDE_NAV_ID} onClick={phone ? onMenu : onCollapse}>
        <Icon name={phone && menuOpen ? 'close' : 'menu'} size={20} />
      </button>
      <Link to={HOME_PATH} className="site-brand"><ProductMark product="wiki" size={26} /><span>Wikantik</span></Link>
      {!narrow && <Places className="site-places" />}
      {user?.canCreatePages && <Create onImport={() => setDialog('import')} />}
      <div className="site-page" ref={setBarSlot} />
      <button type="button" className="site-search" data-testid="sidebar-search-trigger" onClick={onSearch}>
        <Icon name="search" size={16} /><span className="site-search-word">Search or go to a page</span><kbd aria-hidden="true">{formatKeys('Mod-K')}</kbd>
      </button>
      {/* One place of a fixed width: what stands left of it does not move when the session is known. */}
      <div className="site-person">
        {user && (user.authenticated ? <Person user={user} onExport={() => setDialog('export')} /> : <SignIn />)}
      </div>
      <ExportDialog isOpen={dialog === 'export'} onClose={() => setDialog(null)} />
      <ImportDialog isOpen={dialog === 'import'} onClose={() => setDialog(null)} />
    </header>
  );
}

function Yours({ user, onNavigate }) {
  const login = user.loginPrincipal;
  const { pages } = useMyPages({ enabled: true });
  const { items: recent } = useRecentlyViewed({ login, enabled: true });
  const { drafts, removeDraft } = useDrafts({ login, enabled: true });
  const toPage = (p) => <Link key={p.slug} to={`/wiki/${p.slug}`} className="sidebar-link" onClick={onNavigate}>{p.title}</Link>;
  return (
    <section className="site-nav-part" aria-label="Yours">
      <div className="site-nav-title">Yours</div>
      {drafts.length > 0 && (
        <CollapsibleSection id="drafts" title="Unsaved drafts" count={drafts.length}>
          {drafts.map((d) => (
            <div key={d.pageId} className="personal-draft-row">
              <Link to={`/edit/${d.pageId}`} className="sidebar-link" onClick={onNavigate}>{d.title}</Link>
              <button type="button" className="site-icon-button" aria-label={`Discard draft for ${d.title}`} onClick={() => removeDraft(d.pageId)}><Icon name="close" size={14} /></button>
            </div>
          ))}
        </CollapsibleSection>
      )}
      <CollapsibleSection id="site-my-pages" title="Your pages" defaultOpen={false}>
        <PreviewList items={pages} emptyLabel="No pages yet." render={toPage} />
      </CollapsibleSection>
      <CollapsibleSection id="site-recent" title="Recently viewed" defaultOpen={false}>
        <PreviewList items={recent} emptyLabel="Pages you view will appear here." render={toPage} />
      </CollapsibleSection>
    </section>
  );
}

/**
 * The navigation beside a page: the person's own places and the tree of clusters. On a phone it is a drawer the bar
 * opens; until then it is not filled, so that a phone asks for no tree it does not show.
 */
export function SideNav({ open, collapsed, onClose }) {
  const { user } = useAuth();
  const activePage = useActivePage();
  const phone = useMedia(PHONE);
  const narrow = useMedia(NARROW);
  const filled = !!user && (open || !phone);
  return (
    <aside id={SIDE_NAV_ID} className={`app-sidebar site-nav${collapsed ? ' collapsed' : ''}${open ? ' open' : ''}`}>
      {filled && (
        <>
          {narrow && <Places className="site-nav-places" onNavigate={onClose} />}
          {user.authenticated && <Yours user={user} onNavigate={onClose} />}
          <nav className="site-nav-part" aria-label="Clusters">
            <div className="site-nav-title">Clusters</div>
            <ClusterTree activePage={activePage} onNavigate={onClose} />
          </nav>
          {isAdmin(user) && (
            <nav className="site-nav-part" aria-label="Upkeep">
              <div className="site-nav-title">Upkeep</div>
              <Link to="/wiki/UnusedPages" className="sidebar-link" onClick={onClose}>Unused pages</Link>
              <Link to="/wiki/UndefinedPages" className="sidebar-link" onClick={onClose}>Undefined pages</Link>
            </nav>
          )}
        </>
      )}
    </aside>
  );
}

export function SiteFooter({ version }) {
  return (
    <footer className="site-footer">
      <Link to="/wiki/About">About</Link>
      <a href={BLOG_URL}>Blog</a>
      <Link to="/wiki/SystemInfo">System info</Link>
      <a href="/privacy-policy.html">Privacy policy</a>
      <a href="/terms-of-service.html">Terms of service</a>
      <span className="site-footer-version" data-testid="app-version" title="Wikantik version">{version}</span>
    </footer>
  );
}
