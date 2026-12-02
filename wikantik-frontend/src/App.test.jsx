import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

// Mock all the heavy dependencies
vi.mock('./hooks/useAuth', () => ({ useAuth: vi.fn() }));
// Sidebar mock captures and exposes the onOpenSearch prop so App tests can
// fire the sidebar search trigger and verify the single shared overlay opens.
let capturedOnOpenSearch = null;
let capturedOnMobileOpen = null;
vi.mock('./components/Sidebar', () => ({
  default: (props) => {
    capturedOnOpenSearch = props.onOpenSearch;
    capturedOnMobileOpen = props.onMobileOpen;
    return <div data-testid="sidebar" />;
  },
}));
vi.mock('./components/admin/AdminSidebar', () => ({ default: () => <div data-testid="admin-sidebar" /> }));
vi.mock('./components/QuickOverlay', () => ({
  default: ({ onClose }) => (
    <div data-testid="search-overlay">
      <input data-testid="search-overlay-input" autoFocus />
      <button onClick={onClose}>Close</button>
    </div>
  ),
}));

import App from './App';
import { useAuth } from './hooks/useAuth';
import { act } from '@testing-library/react';

function renderApp(initialPath = '/') {
  return render(
    <MemoryRouter initialEntries={[initialPath]}>
      <Routes>
        <Route path="/*" element={<App />} />
      </Routes>
    </MemoryRouter>
  );
}

beforeEach(() => {
  vi.clearAllMocks();
  capturedOnOpenSearch = null;
  capturedOnMobileOpen = null;
  useAuth.mockReturnValue({ user: { authenticated: false, roles: [] } });
});

describe('App — mobile sidebar closes on authentication', () => {
  it('closes an open mobile sidebar once the user becomes authenticated', () => {
    useAuth.mockReturnValue({ user: { authenticated: false, roles: [] } });
    const { rerender } = render(
      <MemoryRouter initialEntries={['/wiki/Main']}>
        <Routes><Route path="/*" element={<App />} /></Routes>
      </MemoryRouter>,
    );
    act(() => { capturedOnMobileOpen(); });
    expect(document.querySelector('.sidebar-backdrop')).toBeInTheDocument();

    useAuth.mockReturnValue({ user: { authenticated: true, roles: [] } });
    rerender(
      <MemoryRouter initialEntries={['/wiki/Main']}>
        <Routes><Route path="/*" element={<App />} /></Routes>
      </MemoryRouter>,
    );
    expect(document.querySelector('.sidebar-backdrop')).not.toBeInTheDocument();
  });

  it('does not reopen or reclose the sidebar on an unrelated re-render with the same auth state', () => {
    useAuth.mockReturnValue({ user: { authenticated: false, roles: [] } });
    const { rerender } = render(
      <MemoryRouter initialEntries={['/wiki/Main']}>
        <Routes><Route path="/*" element={<App />} /></Routes>
      </MemoryRouter>,
    );
    act(() => { capturedOnMobileOpen(); });
    expect(document.querySelector('.sidebar-backdrop')).toBeInTheDocument();

    // Same (unauthenticated) auth state — re-render must not clobber the open sidebar.
    rerender(
      <MemoryRouter initialEntries={['/wiki/Main']}>
        <Routes><Route path="/*" element={<App />} /></Routes>
      </MemoryRouter>,
    );
    expect(document.querySelector('.sidebar-backdrop')).toBeInTheDocument();
  });
});

describe('App #23 — single shared QuickOverlay', () => {
  it('passes onOpenSearch prop to Sidebar', async () => {
    renderApp('/wiki/Main');
    expect(typeof capturedOnOpenSearch).toBe('function');
  });

  it('sidebar onOpenSearch opens the single shared overlay (exactly one)', async () => {
    renderApp('/wiki/Main');
    expect(screen.queryByTestId('search-overlay')).not.toBeInTheDocument();
    await act(async () => { capturedOnOpenSearch(); });
    // Only one search-overlay in the entire tree.
    expect(screen.getAllByTestId('search-overlay').length).toBe(1);
  });

  it('Cmd+K and sidebar onOpenSearch both open the same overlay — still only one', async () => {
    renderApp('/wiki/Main');
    await act(async () => { capturedOnOpenSearch(); });
    // Fire Cmd+K while already open — should not duplicate.
    fireEvent.keyDown(window, { key: 'k', metaKey: true });
    await waitFor(() =>
      expect(screen.getAllByTestId('search-overlay').length).toBe(1));
  });
});

describe('App — footer version', () => {
  it('shows the build version in the footer on reader routes', () => {
    renderApp('/wiki/Main');
    const version = screen.getByTestId('app-version');
    expect(version).toBeInTheDocument();
    // The vite build-version plugin define falls back to 'dev' in tests.
    expect(version).toHaveTextContent('dev');
  });

  it('hides the footer version on admin routes', () => {
    renderApp('/admin/users');
    expect(screen.queryByTestId('app-version')).not.toBeInTheDocument();
  });
});

describe('App #23-finish — Cmd+K search on all routes', () => {
  it('Cmd+K opens search overlay on a regular wiki route', async () => {
    renderApp('/wiki/Main');
    expect(screen.queryByTestId('search-overlay')).not.toBeInTheDocument();

    fireEvent.keyDown(window, { key: 'k', metaKey: true });

    await waitFor(() => {
      expect(screen.getByTestId('search-overlay')).toBeInTheDocument();
    });
  });

  it('Cmd+K opens search overlay on an admin route', async () => {
    renderApp('/admin/users');
    expect(screen.queryByTestId('search-overlay')).not.toBeInTheDocument();

    fireEvent.keyDown(window, { key: 'k', metaKey: true });

    await waitFor(() => {
      expect(screen.getByTestId('search-overlay')).toBeInTheDocument();
    });
  });

  it('Ctrl+K also opens search overlay', async () => {
    renderApp('/admin');
    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });

    await waitFor(() => {
      expect(screen.getByTestId('search-overlay')).toBeInTheDocument();
    });
  });

  it('search overlay can be closed', async () => {
    renderApp('/admin/content');
    fireEvent.keyDown(window, { key: 'k', metaKey: true });
    expect(await screen.findByTestId('search-overlay')).toBeInTheDocument();

    fireEvent.click(screen.getByText('Close'));
    await waitFor(() => expect(screen.queryByTestId('search-overlay')).not.toBeInTheDocument());
  });
});

describe('App — a failed part of a page', () => {
  it('shows the update toast on vite:preloadError, does not reload, and keeps typed text', () => {
    sessionStorage.removeItem('__wikantik_dismissed_version');
    const reload = vi.fn();
    const original = window.location;
    Object.defineProperty(window, 'location', { configurable: true, value: { ...original, reload, replace: reload } });
    try {
      render(
        <MemoryRouter initialEntries={['/wiki/Main']}>
          <Routes>
            <Route path="/*" element={<App />}>
              <Route path="*" element={<textarea aria-label="comment" />} />
            </Route>
          </Routes>
        </MemoryRouter>,
      );
      fireEvent.change(screen.getByLabelText('comment'), { target: { value: 'my draft' } });
      act(() => { window.dispatchEvent(new Event('vite:preloadError')); });
      expect(screen.getByText('A new version is available.')).toBeInTheDocument();
      expect(reload).not.toHaveBeenCalled();
      expect(screen.getByLabelText('comment')).toHaveValue('my draft');
    } finally {
      Object.defineProperty(window, 'location', { configurable: true, value: original });
    }
  });

  it('still shows and dismisses the toast when sessionStorage throws', () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked'); });
    render(
      <MemoryRouter initialEntries={['/wiki/Main']}>
        <Routes><Route path="/*" element={<App />} /></Routes>
      </MemoryRouter>,
    );
    act(() => { window.dispatchEvent(new Event('vite:preloadError')); });
    expect(screen.getByText('A new version is available.')).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText('Dismiss'));
    expect(screen.queryByText('A new version is available.')).not.toBeInTheDocument();
  });
});
