import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { MemoryRouter, useNavigate } from 'react-router-dom';
import RouteErrorBoundary, { RouteRendered, BootMarker } from './RouteErrorBoundary';

function Boom({ message }) {
  throw new Error(message);
}

const CHUNK = 'Failed to fetch dynamically imported module: /assets/Foo-abc.js';
const MESSAGE = 'This page could not be loaded. A new version of the wiki may be available.';

function setAddress(url) {
  window.history.replaceState(null, '', url);
}

function mount(child, reload) {
  return render(
    <MemoryRouter>
      <RouteErrorBoundary reload={reload}>{child}</RouteErrorBoundary>
    </MemoryRouter>,
  );
}

// React logs a caught render error; keep the output readable.
beforeEach(() => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  sessionStorage.clear();
  setAddress('/wiki/Main?a=1#top');
  delete window.__wikantikBooted;
});
afterEach(() => {
  vi.restoreAllMocks();
});

function stripped(url) {
  const u = new URL(url, 'http://localhost');
  u.searchParams.delete('_r');
  u.searchParams.delete('_cb');
  return u.pathname + u.search + u.hash;
}

describe('RouteErrorBoundary', () => {
  it('reloads once on a chunk failure, to the address asked for, with _r=1 and a cache buster', () => {
    const reload = vi.fn();
    mount(<Boom message={CHUNK} />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
    const url = reload.mock.calls[0][0];
    expect(stripped(url)).toBe('/wiki/Main?a=1#top');
    expect(new URL(url, 'http://localhost').searchParams.get('_r')).toBe('1');
    expect(new URL(url, 'http://localhost').searchParams.get('_cb')).toBeTruthy();
    expect(screen.queryByText(MESSAGE)).not.toBeInTheDocument();
  });

  it.each([
    'Importing a module script failed.',
    'error loading dynamically imported module',
    'Unable to preload CSS for /assets/x.css',
  ])('treats "%s" as a chunk failure', (message) => {
    const reload = vi.fn();
    mount(<Boom message={message} />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('shows the message with a Reload button on a second failure at the same address, and does not reload', () => {
    const reload = vi.fn();
    mount(<Boom message={CHUNK} />, reload).unmount();
    reload.mockClear();
    mount(<Boom message={CHUNK} />, reload);
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Reload' }));
    expect(reload).toHaveBeenCalledTimes(1);
    expect(stripped(reload.mock.calls[0][0])).toBe('/wiki/Main?a=1#top');
  });

  it('offers a plain link to the main page, honouring the base path', () => {
    window.__WIKANTIK_BASE__ = '/wiki-app/';
    try {
      mount(<Boom message="x is not a function" />, vi.fn());
      expect(screen.getByRole('link', { name: 'Go to the main page' })).toHaveAttribute('href', '/wiki-app/');
    } finally {
      delete window.__WIKANTIK_BASE__;
    }
  });

  it('shows the message when the address already carries _r=1 (the ladder reloaded first)', () => {
    setAddress('/wiki/Main?_r=1&_cb=5');
    const reload = vi.fn();
    mount(<Boom message={CHUNK} />, reload);
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
  });

  it('reloads at most once when sessionStorage throws, because the count travels in the address', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked'); });
    const reload = vi.fn((url) => setAddress(url));
    mount(<Boom message={CHUNK} />, reload).unmount();
    expect(reload).toHaveBeenCalledTimes(1);
    mount(<Boom message={CHUNK} />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
  });

  it('never reloads for an error that is not a chunk failure', () => {
    const reload = vi.fn();
    mount(<Boom message="x is not a function" />, reload);
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
  });

  it('resets when the location changes, so the user can reach a page that is loaded', () => {
    const reload = vi.fn();
    function Nav() {
      const navigate = useNavigate();
      return <button type="button" onClick={() => navigate('/elsewhere')}>go</button>;
    }
    const state = { broken: true };
    function Maybe() { if (state.broken) throw new Error('x is not a function'); return <p>fine</p>; }
    render(
      <MemoryRouter>
        <Nav />
        <RouteErrorBoundary reload={reload}><Maybe /></RouteErrorBoundary>
      </MemoryRouter>,
    );
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
    state.broken = false;
    fireEvent.click(screen.getByText('go'));
    expect(screen.getByText('fine')).toBeInTheDocument();
  });

  it('RouteRendered clears the markers and the _r/_cb parameters once rendered', () => {
    setAddress('/wiki/Main?a=1&_r=1&_cb=99#top');
    sessionStorage.setItem('__wikantik_reload', '{"attempt":1}');
    sessionStorage.setItem('__wikantik_route_reload', '/wiki/Main?a=1#top');
    render(<RouteRendered />);
    expect(window.location.pathname + window.location.search + window.location.hash).toBe('/wiki/Main?a=1#top');
    expect(sessionStorage.getItem('__wikantik_reload')).toBeNull();
    expect(sessionStorage.getItem('__wikantik_route_reload')).toBeNull();
  });

  it('RouteRendered does not throw when sessionStorage throws', () => {
    setAddress('/wiki/Main?_r=1');
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => { throw new Error('blocked'); });
    expect(() => render(<RouteRendered />)).not.toThrow();
    expect(window.location.search).toBe('');
  });

  it('BootMarker sets window.__wikantikBooted', () => {
    render(<BootMarker />);
    expect(window.__wikantikBooted).toBe(true);
  });
});
