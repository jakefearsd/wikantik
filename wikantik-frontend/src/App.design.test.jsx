import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

vi.mock('./hooks/useAuth', () => ({ useAuth: () => ({ user: { authenticated: false, roles: [] } }) }));
vi.mock('./components/Sidebar', () => ({ default: () => <div data-testid="todays-sidebar" /> }));
vi.mock('./components/admin/AdminSidebar', () => ({ default: () => <div data-testid="todays-admin" /> }));
vi.mock('./components/admin/AdminLayout', () => ({ ToolAdminSidebar: ({ open }) => <div data-testid="system-admin" data-open={open} />, default: () => null }));
vi.mock('./components/QuickOverlay', () => ({ default: () => <div data-testid="overlay" /> }));

import App from './App';
import { loadSiteFrame } from './tools/siteFrameSlot';
import { switchDesignOn } from './test/toolScreen';

const FRAME = {
  TopBar: ({ onMenu, onSearch }) => <header><button onClick={onMenu}>Menu</button><button onClick={onSearch}>Search</button></header>,
  SideNav: ({ open }) => <div data-testid="system-nav" data-open={open} />,
  SiteFooter: ({ version }) => <footer>{version}</footer>,
};
const at = (path) => render(
  <MemoryRouter initialEntries={[path]}><Routes><Route path="/*" element={<App />} /></Routes></MemoryRouter>,
);

describe('App in the design system\'s frame', () => {
  beforeEach(async () => {
    switchDesignOn();
    await loadSiteFrame(async () => FRAME);
  });

  it('has the bar, the navigation it opens and the footer in place of today\'s', () => {
    at('/wiki/Main');
    expect(screen.queryByTestId('todays-sidebar')).toBeNull();
    expect(screen.getByRole('contentinfo')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Menu' }));
    expect(screen.getByTestId('system-nav')).toHaveAttribute('data-open', 'true');
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    expect(screen.getByTestId('overlay')).toBeInTheDocument();
  });

  it('has the same bar above the administration', async () => {
    at('/admin/users');
    expect(await screen.findByTestId('system-admin')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Menu' }));
    expect(screen.getByTestId('system-admin')).toHaveAttribute('data-open', 'true');
    expect(screen.queryByTestId('todays-admin')).toBeNull();
  });

  it('keeps today\'s frame whole where the new one could not be loaded', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    await loadSiteFrame(async () => { throw new Error('gone'); });
    at('/wiki/Main');
    expect(screen.getByTestId('todays-sidebar')).toBeInTheDocument();
    warn.mockRestore();
  });
});
