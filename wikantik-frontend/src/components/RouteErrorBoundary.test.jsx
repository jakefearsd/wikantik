import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, act } from '@testing-library/react';
import { MemoryRouter, useNavigate } from 'react-router-dom';
import RouteErrorBoundary, { BootMarker } from './RouteErrorBoundary';
import { isLeaving, resetLeaving } from '../navigation/navigationGuard';

function Boom({ message, chunk }) {
  throw Object.assign(new Error(message), chunk ? { chunkName: chunk } : {});
}

const CHUNK = 'Failed to fetch dynamically imported module: /assets/Foo-abc.js';
const MARKER = '__wikantik_route_reload';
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
  resetLeaving();
});
afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

function param(url, name) {
  return new URL(url, 'http://localhost').searchParams.get(name);
}
function stripped(url) {
  const u = new URL(url, 'http://localhost');
  u.searchParams.delete('_rr');
  u.searchParams.delete('_cb');
  return u.pathname + u.search + u.hash;
}

describe('RouteErrorBoundary', () => {
  it('reloads once on a chunk failure, to the address asked for, with _rr naming the chunk and a cache buster', () => {
    const reload = vi.fn();
    mount(<Boom message={CHUNK} chunk="PageEditor" />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
    const url = reload.mock.calls[0][0];
    expect(stripped(url)).toBe('/wiki/Main?a=1#top');
    expect(param(url, '_rr')).toBe('PageEditor');
    expect(param(url, '_cb')).toBeTruthy();
    expect(param(url, '_r')).toBeNull();
    expect(sessionStorage.getItem(MARKER)).toBe('PageEditor');
    expect(screen.queryByText(MESSAGE)).not.toBeInTheDocument();
  });

  it('names the pathname when a chunk failure names no chunk', () => {
    const reload = vi.fn();
    mount(<Boom message={CHUNK} />, reload);
    expect(param(reload.mock.calls[0][0], '_rr')).toBe('/wiki/Main');
    expect(sessionStorage.getItem(MARKER)).toBe('/wiki/Main');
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

  it('shows the message with a Reload button on a second failure of the same chunk, and does not reload', () => {
    const reload = vi.fn();
    mount(<Boom message={CHUNK} chunk="PageEditor" />, reload).unmount();
    reload.mockClear();
    mount(<Boom message={CHUNK} chunk="PageEditor" />, reload);
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Reload' }));
    expect(reload).toHaveBeenCalledTimes(1);
    expect(stripped(reload.mock.calls[0][0])).toBe('/wiki/Main?a=1#top');
    expect(param(reload.mock.calls[0][0], '_rr')).toBe('PageEditor');
    expect(isLeaving()).toBe(true);
  });

  it('reloads for another chunk although one chunk has had its reload', () => {
    sessionStorage.setItem(MARKER, 'PageEditor');
    const reload = vi.fn();
    mount(<Boom message={CHUNK} chunk="DiffViewer" />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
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

  it('shows the message when the address already carries _rr, whatever its value', () => {
    setAddress('/wiki/Main?_rr=Anything&_cb=5');
    const reload = vi.fn();
    mount(<Boom message={CHUNK} chunk="PageEditor" />, reload);
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
  });

  it('does not look at the ladder\'s _r', () => {
    setAddress('/wiki/Main?_r=1&_cb=5');
    const reload = vi.fn();
    mount(<Boom message={CHUNK} chunk="PageEditor" />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('tells the editor\'s beforeunload guard that the user is leaving, before the reload', () => {
    const reload = vi.fn(() => { expect(isLeaving()).toBe(true); });
    mount(<Boom message={CHUNK} chunk="PageEditor" />, reload);
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('shows the message when the page is still there two seconds after the reload', () => {
    vi.useFakeTimers();
    mount(<Boom message={CHUNK} chunk="PageEditor" />, vi.fn());
    act(() => { vi.advanceTimersByTime(1900); });
    expect(screen.queryByText(MESSAGE)).not.toBeInTheDocument();
    act(() => { vi.advanceTimersByTime(200); });
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
  });

  it('reloads at most once when sessionStorage throws, because the count travels in the address', () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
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
    mount(<Boom message="x is not a function" chunk="PageEditor" />, reload);
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByText(MESSAGE)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Reload' }));
    expect(param(reload.mock.calls[0][0], '_rr')).toBeNull();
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

  it('BootMarker marks the app as started and settles the ladder\'s records, not the route\'s', () => {
    setAddress('/wiki/Main?a=1&_r=1&_cb=99&_rr=PageEditor#top');
    sessionStorage.setItem('__wikantik_reload', '{"attempt":1}');
    sessionStorage.setItem(MARKER, 'PageEditor');
    render(<BootMarker />);
    expect(window.__wikantikBooted).toBe(true);
    expect(window.location.search + window.location.hash).toBe('?a=1&_rr=PageEditor#top');
    expect(sessionStorage.getItem('__wikantik_reload')).toBeNull();
    expect(sessionStorage.getItem(MARKER)).toBe('PageEditor');
  });

  it('BootMarker does not throw when sessionStorage throws, and still cleans the address', () => {
    setAddress('/wiki/Main?_r=1');
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => { throw new Error('blocked'); });
    expect(() => render(<BootMarker />)).not.toThrow();
    expect(window.location.search).toBe('');
  });
});
