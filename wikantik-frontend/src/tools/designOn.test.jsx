import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { act, fireEvent, renderHook, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import App from '../App';
import { ICON, facesEarly, turnOn } from '../../scripts/designShell.js';
import { SCOPE_ATTRIBUTE } from '../../scripts/toolScope.js';
import { useAuth } from '../hooks/useAuth';
import { useToast } from '../hooks/useToast';
import { switchDesignOn } from '../test/toolScreen';
import { renderWithQueryClient } from '../test/queryClient';
import { DESIGN_MARK, isDesignOn } from './designOn';
import { loadSiteFrame } from './siteFrameSlot';

vi.mock('../hooks/useAuth', () => ({ useAuth: vi.fn() }));
vi.mock('../components/Sidebar', () => ({ default: () => <div data-testid="sidebar" /> }));

const SHELL = readFileSync(resolve(process.cwd(), 'index.html'), 'utf8');

/** Runs the shell's theme script, as the browser does before it draws anything. */
const runThemeScript = () => {
  const script = [...SHELL.matchAll(/<script>([\s\S]*?)<\/script>/g)].map((m) => m[1]).find((s) => s.includes('wikantik-theme-choice'));
  new Function(script)();
};

function Screen() {
  const toast = useToast();
  return <button type="button" onClick={() => toast.info('Said')}>say</button>;
}
const show = (path) => renderWithQueryClient(
  <MemoryRouter initialEntries={[path]}>
    <Routes><Route path="/" element={<App />}><Route path="*" element={<Screen />} /></Route></Routes>
  </MemoryRouter>,
);

beforeEach(() => {
  useAuth.mockReturnValue({ user: { authenticated: true, roles: ['Admin'] } });
  localStorage.clear();
  document.documentElement.removeAttribute('data-theme');
});

describe('the switch of the design system', () => {
  it('is the mark the server writes and the style sheets ask for', () => {
    expect(DESIGN_MARK).toBe(SCOPE_ATTRIBUTE);
    expect(isDesignOn()).toBe(false);
    switchDesignOn();
    expect(isDesignOn()).toBe(true);
  });

  it('draws the wiki\'s own administration while it is off', () => {
    show('/admin/users');
    expect(document.querySelector('.admin-sidebar, .app-sidebar')).not.toHaveClass('tool-nav');
  });

  it('draws the system\'s from the first render, without asking the server', async () => {
    switchDesignOn();
    await loadSiteFrame(); // as main.jsx does before it draws
    const fetch = vi.spyOn(globalThis, 'fetch');
    await act(async () => { show('/admin/users'); await import('../components/admin/AdminLayout'); });
    expect(screen.getByTestId('admin-sidebar')).toHaveClass('tool-nav');
    expect(screen.getByRole('banner')).toHaveTextContent('Wikantik');
    expect(fetch.mock.calls.filter(([url]) => String(url).includes('capabilities'))).toEqual([]);
    fetch.mockRestore();
    fireEvent.click(screen.getByText('say'));
    expect(screen.getByText('Said')).toBeInTheDocument();
  });
});

describe('the page shell', () => {
  it('has the mark and the system\'s icon only when it is turned on', () => {
    expect(SHELL).not.toMatch(new RegExp(`<html[^>]*${DESIGN_MARK}`));
    const on = turnOn(SHELL);
    expect(on).toMatch(new RegExp(`<html ${DESIGN_MARK} lang="en">`));
    expect(on).toContain(`href="/${ICON}"`);
    expect(on).not.toContain('href="/favicon.svg"');
  });

  it.each([[null, 'light'], ['light', 'light'], ['dark', 'dark']])(
    'sets the theme before anything is drawn: chosen %s gives %s, whatever an earlier visit left', (chosen, theme) => {
      localStorage.setItem('wikantik-theme', 'dark'); // written on every visit, so no proof of a choice
      if (chosen) localStorage.setItem('wikantik-theme-choice', chosen);
      switchDesignOn();
      runThemeScript();
      expect(document.documentElement).toHaveAttribute('data-theme', theme);
    });

  it('asks early for the faces a page needs, and for none with the switch off', () => {
    const script = facesEarly(['sans.woff2', 'serif.woff2']).replace(/<\/?script>/g, '');
    const asked = (pathname) => {
      document.head.innerHTML = '';
      new Function('location', script)({ pathname });
      return [...document.head.querySelectorAll('link[rel=preload][as=font]')].map((l) => l.getAttribute('href'));
    };
    expect(asked('/wiki/Saws')).toEqual([]);
    switchDesignOn();
    expect(asked('/w/wiki/Saws')).toEqual(['/assets/sans.woff2', '/assets/serif.woff2']);
    expect(asked('/')).toEqual(['/assets/sans.woff2', '/assets/serif.woff2']);
    expect(asked('/admin/users')).toEqual(['/assets/sans.woff2']);
    expect(script.match(/href="\/assets\//g)).toHaveLength(2); // the form the server prefixes (SpaShellHtml)
    document.head.innerHTML = '';
  });

  it('leaves the theme alone with the switch off', () => {
    localStorage.setItem('wikantik-theme-choice', 'dark');
    runThemeScript();
    expect(document.documentElement).not.toHaveAttribute('data-theme');
  });
});

describe('useDarkMode with the design system on', () => {
  const load = async () => { vi.resetModules(); return (await import('../hooks/useDarkMode')).useDarkMode; };

  it('is light until the toggle chose dark, and remembers only the choice', async () => {
    switchDesignOn();
    localStorage.setItem('wikantik-theme', 'dark');
    const useDarkMode = await load();
    const { result } = renderHook(() => useDarkMode());
    expect(result.current[0]).toBe(false);
    expect(document.documentElement).toHaveAttribute('data-theme', 'light');
    expect(localStorage.getItem('wikantik-theme-choice')).toBeNull();
    act(() => result.current[1]());
    expect(document.documentElement).toHaveAttribute('data-theme', 'dark');
    expect(localStorage.getItem('wikantik-theme-choice')).toBe('dark');
    expect(localStorage.getItem('wikantik-theme')).toBe('dark'); // the other look's own, untouched
    const again = await load();
    expect(renderHook(() => again()).result.current[0]).toBe(true);
  });

  it('writes nothing new with the switch off', async () => {
    const useDarkMode = await load();
    const { result } = renderHook(() => useDarkMode());
    act(() => result.current[1]());
    expect(Object.keys({ ...localStorage })).not.toContain('wikantik-theme-choice');
    expect(localStorage.getItem('wikantik-theme')).not.toBeNull();
  });
});
