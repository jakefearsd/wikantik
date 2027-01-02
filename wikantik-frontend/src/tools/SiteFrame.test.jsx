import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { act, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { renderWithQueryClient } from '../test/queryClient';
import { renderToolScreen, switchDesignOn } from '../test/toolScreen';
import { useAuth } from '../hooks/useAuth';
import { runCommand } from '../commands/registry';
import { api } from '../api/client';
import { SideNav, SiteFooter, TopBar } from './SiteFrame';

vi.mock('../hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../newpage/NewPageProvider', () => ({ useNewPage: () => ({ openNewPage }) }));
vi.mock('../navigation/NavigationGuardProvider', () => ({ useGuardedNavigate: () => go }));
vi.mock('../commands/registry', async (original) => ({ ...(await original()), runCommand: vi.fn() }));
vi.mock('../components/LoginForm', () => ({ default: () => <div role="dialog" aria-label="Sign in" /> }));
vi.mock('../components/ExportDialog', () => ({ default: ({ isOpen }) => (isOpen ? <div role="dialog" aria-label="Export" /> : null) }));
vi.mock('../components/ImportDialog', () => ({ default: ({ isOpen }) => (isOpen ? <div role="dialog" aria-label="Import" /> : null) }));

const openNewPage = vi.fn();
const go = vi.fn();
const logout = vi.fn();
const MARTA = { authenticated: true, username: 'Marta Bianchi', loginPrincipal: 'marta', roles: ['Authenticated'], canCreatePages: true };
const as = (user) => useAuth.mockReturnValue({ user, logout });
const phone = (is) => { window.matchMedia = (query) => ({ matches: is && query.includes('max-width'), addEventListener() {}, removeEventListener() {} }); };
const matchMedia = window.matchMedia;

beforeEach(() => {
  vi.clearAllMocks();
  localStorage.clear();
  phone(false);
  vi.spyOn(api, 'getMyMentionsUnreadCount').mockResolvedValue({ count: 0 });
  vi.spyOn(api, 'getMyPages').mockResolvedValue({ pages: [], drafts: [] });
  vi.spyOn(api, 'listClusters').mockResolvedValue({ clusters: [{ name: 'hand-saws', article_count: 2, hub_page: { slug: 'HandSawsHub', title: 'Hand saws' } },
    { name: 'hand-saws/rip-cuts', article_count: 1 }] });
  vi.spyOn(api, 'listPages').mockResolvedValue({ pages: [{ name: 'RipSaw', cluster: 'hand-saws' }] });
  vi.spyOn(api, 'listClusterPages').mockResolvedValue({ pages: [] });
});
afterEach(() => { window.matchMedia = matchMedia; vi.restoreAllMocks(); });

const bar = (props) => renderToolScreen(<TopBar menuOpen={false} onMenu={() => {}} onSearch={() => {}} {...props} />);
const identity = () => screen.getByRole('button', { name: 'Signed in as Marta Bianchi' });

describe('the top bar', () => {
  it('has its parts in the order every tool has them, the person last', () => {
    as(MARTA);
    bar();
    const parts = [...screen.getByRole('banner').querySelectorAll('a, button')];
    const names = ['Menu', 'Wikantik', 'Recent changes', 'Page index', 'Page graph', 'Create', /Search/, 'Mentions', 'Signed in as Marta Bianchi'];
    expect(parts).toHaveLength(names.length);
    names.forEach((name, i) => expect(parts[i]).toHaveAccessibleName(name instanceof RegExp ? expect.stringMatching(name) : name));
  });

  it('keeps a place for the buttons of the page between Create and the search', () => {
    as(MARTA);
    bar();
    const place = document.querySelector('.site-page');
    expect(place).toBeEmptyDOMElement();
    expect(place.previousElementSibling).toContainElement(screen.getByRole('button', { name: 'Create' }));
    expect(place.nextElementSibling).toBe(screen.getByTestId('sidebar-search-trigger'));
  });

  it('shows who is signed in and passes only what the session knows', () => {
    as(MARTA);
    bar();
    fireEvent.click(identity());
    const menu = screen.getByRole('menu', { name: 'Marta Bianchi' });
    expect(within(menu).getByText('marta')).toBeInTheDocument();
    expect(menu).not.toHaveTextContent(/Signed in with|Administrator|Other tools/);
    expect(within(menu).getAllByRole('menuitem').map((i) => i.textContent)).toEqual(['Preferences', 'Export to Obsidian…', 'Dark theme', 'Sign out']);
  });

  it('calls an administrator one and leads to the administration', () => {
    as({ ...MARTA, roles: ['Authenticated', 'Admin'] });
    bar();
    fireEvent.click(identity());
    expect(screen.getByText('Administrator')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('menuitem', { name: 'Administration' }));
    expect(go).toHaveBeenCalledWith('/admin');
  });

  it('leads an administrator signed in as a reader to the staff sign-in, a page of the server', () => {
    const sso = { enabled: true, staffLoginUrl: '/sso/staff/login' };
    useAuth.mockReturnValue({ user: { ...MARTA, administrationWithheld: true }, sso, logout });
    const { unmount } = bar();
    fireEvent.click(identity());
    expect(screen.getByRole('menuitem', { name: 'Sign in as staff' })).toHaveAttribute('href', '/sso/staff/login?return=%2Fadmin');
    expect(screen.queryByRole('menuitem', { name: 'Administration' })).toBeNull();
    unmount();

    useAuth.mockReturnValue({ user: MARTA, sso, logout });
    bar();
    fireEvent.click(identity());
    expect(screen.queryByRole('menuitem', { name: 'Sign in as staff' })).toBeNull();
  });

  it('signs out with the wiki\'s own sign-out', () => {
    as(MARTA);
    bar();
    fireEvent.click(identity());
    fireEvent.click(screen.getByRole('menuitem', { name: 'Sign out' }));
    expect(logout).toHaveBeenCalledWith();
  });

  it('switches the theme from the menu and names the one it leads to', () => {
    as(MARTA);
    bar();
    fireEvent.click(identity());
    fireEvent.click(screen.getByRole('menuitem', { name: 'Dark theme' }));
    expect(document.documentElement).toHaveAttribute('data-theme', 'dark');
    fireEvent.click(identity());
    fireEvent.click(screen.getByRole('menuitem', { name: 'Light theme' }));
    expect(document.documentElement).toHaveAttribute('data-theme', 'light');
  });

  it('lets a signed-out reader sign in and choose the theme, and offers nothing else of a person\'s', () => {
    as({ authenticated: false, username: 'anonymous', roles: [] });
    bar();
    expect(screen.queryByRole('button', { name: 'Create' })).toBeNull();
    expect(screen.queryByRole('link', { name: /Mentions/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Dark theme' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(screen.getByRole('dialog', { name: 'Sign in' })).toBeInTheDocument();
  });

  it('keeps the person\'s place while it is not known who it is', () => {
    as(null);
    bar();
    expect(screen.queryByRole('button', { name: 'Sign in' })).toBeNull();
    expect(document.querySelector('.site-person')).toBeInTheDocument();
  });

  it('creates what the person may make from one menu', () => {
    as(MARTA);
    bar();
    const pick = (name) => { fireEvent.click(screen.getByRole('button', { name: 'Create' })); fireEvent.click(screen.getByRole('menuitem', { name })); };
    pick('New page');
    expect(openNewPage).toHaveBeenCalledTimes(1);
    pick('Today\'s daily note');
    expect(runCommand).toHaveBeenCalledWith('daily-note', expect.anything());
    pick('Import an Obsidian vault…');
    expect(screen.getByRole('dialog', { name: 'Import' })).toBeInTheDocument();
  });

  it('has no Create for a person who may make nothing', () => {
    as({ ...MARTA, canCreatePages: false });
    bar();
    expect(screen.queryByRole('button', { name: 'Create' })).toBeNull();
  });

  it('says how many mentions are unread', async () => {
    api.getMyMentionsUnreadCount.mockResolvedValue({ count: 3 });
    as(MARTA);
    bar();
    expect(await screen.findByRole('link', { name: 'Mentions, 3 unread' })).toHaveAttribute('href', '/me/mentions');
  });

  const menu = () => screen.getByRole('button', { name: 'Menu' });

  it('opens the search', () => {
    as(MARTA);
    const onSearch = vi.fn();
    bar({ onSearch });
    fireEvent.click(screen.getByTestId('sidebar-search-trigger'));
    expect(onSearch).toHaveBeenCalledTimes(1);
  });

  it('puts the navigation away and says whether it stands there', () => {
    as(MARTA);
    const onCollapse = vi.fn();
    const onMenu = vi.fn();
    bar({ onCollapse, onMenu, collapsed: false });
    expect(menu()).toHaveAttribute('aria-expanded', 'true');
    fireEvent.click(menu());
    expect(onCollapse).toHaveBeenCalledTimes(1);
    expect(onMenu).not.toHaveBeenCalled();
  });

  it('on a phone opens it as a drawer that Escape closes, with the focus back on the button', () => {
    phone(true);
    as(MARTA);
    const onMenu = vi.fn();
    bar({ onMenu, menuOpen: true });
    expect(menu()).toHaveAttribute('aria-expanded', 'true');
    expect(screen.queryByRole('link', { name: 'Page index' })).toBeNull(); // no room: the drawer has them
    fireEvent.keyDown(document.body, { key: 'Escape' });
    expect(onMenu).toHaveBeenCalledTimes(1);
    expect(menu()).toHaveFocus();
  });
});

describe('the side navigation', () => {
  const nav = (props) => renderToolScreen(<SideNav open={false} collapsed={false} onClose={() => {}} {...props} />);

  it('is the tree of clusters, called by their names in words', async () => {
    as({ authenticated: false, roles: [] });
    nav();
    expect(await screen.findByRole('button', { name: /Hand Saws/ })).toBeInTheDocument();
    const sub = screen.getByRole('button', { name: /^Rip Cuts/ }); // under its cluster, whose name it does not repeat
    expect(sub.parentElement).toHaveClass('site-nav-sub');
    expect(screen.queryByText('Yours')).toBeNull();
    expect(document.body.textContent).not.toMatch(/[▸▾]/);
  });

  it('is drawn once, when it is known which cluster holds the page', async () => {
    let answer;
    api.listPages.mockReturnValue(new Promise((resolve) => { answer = resolve; }));
    as({ authenticated: false, roles: [] });
    switchDesignOn();
    renderWithQueryClient(
      <MemoryRouter initialEntries={['/wiki/RipSaw']}><Routes><Route path="/wiki/:name" element={<SideNav open={false} collapsed={false} onClose={() => {}} />} /></Routes></MemoryRouter>,
    );
    await waitFor(() => expect(api.listClusters).toHaveBeenCalled());
    await act(async () => {});
    expect(screen.queryByRole('button', { name: /Hand Saws/ })).toBeNull();
    await act(async () => answer({ pages: [{ name: 'RipSaw', cluster: 'hand-saws' }] }));
    expect(await screen.findByRole('button', { name: /Hand Saws/ })).toHaveAttribute('aria-expanded', 'true');
  });

  it('holds what is the person\'s above the tree', async () => {
    as(MARTA);
    nav();
    expect(screen.getByRole('button', { name: /Your pages/ })).toBeInTheDocument();
    expect(screen.queryAllByRole('heading')).toEqual([]); // the headings of a page are its article's
    expect(screen.getByRole('button', { name: /Recently viewed/ })).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: /Hand Saws/ })).toBeInTheDocument();
  });

  it('waits until it is known who reads, so that nothing in it moves', () => {
    as(null);
    nav();
    expect(screen.queryByRole('navigation')).toBeNull();
    expect(api.listClusters).not.toHaveBeenCalled();
  });

  it('on a phone asks for nothing until it is opened, then also holds the main places; a link closes it', async () => {
    phone(true);
    as({ authenticated: false, roles: [] });
    const onClose = vi.fn();
    const { unmount } = nav({ onClose });
    expect(api.listClusters).not.toHaveBeenCalled();
    unmount();
    nav({ open: true, onClose });
    expect(screen.getByRole('link', { name: 'Recent changes' })).toBeInTheDocument();
    expect(await screen.findByRole('button', { name: /Hand Saws/ })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('link', { name: 'Recent changes' }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});

it('the footer keeps the legal links and the version', () => {
  renderToolScreen(<SiteFooter version="v9.9.9" />);
  const footer = screen.getByRole('contentinfo');
  expect(within(footer).getByRole('link', { name: 'Privacy policy' })).toHaveAttribute('href', '/privacy-policy.html');
  expect(within(footer).getByRole('link', { name: 'Terms of service' })).toHaveAttribute('href', '/terms-of-service.html');
  expect(within(footer).getByTestId('app-version')).toHaveTextContent('v9.9.9');
});
