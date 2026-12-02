import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { Component, Suspense } from 'react';
import { render, screen } from '@testing-library/react';
import { lazyRoute } from './lazyRoute';

const MARKER = '__wikantik_route_reload';

class Catch extends Component {
  constructor(props) {
    super(props);
    this.state = { error: null };
  }
  static getDerivedStateFromError(error) { return { error }; }
  render() {
    const { error } = this.state;
    return error ? <p>{`${error.chunkName}: ${error.message}`}</p> : this.props.children;
  }
}

function show(Lazy) {
  render(<Catch><Suspense fallback={null}><Lazy /></Suspense></Catch>);
}

beforeEach(() => {
  vi.spyOn(console, 'error').mockImplementation(() => {});
  sessionStorage.clear();
  window.history.replaceState(null, '', '/x');
});
afterEach(() => vi.restoreAllMocks());

describe('lazyRoute', () => {
  it('renders the module and clears the marker and _rr that name it, keeping the rest of the address and state', async () => {
    sessionStorage.setItem(MARKER, 'Mine');
    window.history.replaceState({ idx: 3 }, '', '/x?a=1&_rr=Mine#top');
    show(lazyRoute('Mine', async () => ({ default: () => <p>loaded</p> })));
    expect(await screen.findByText('loaded')).toBeInTheDocument();
    expect(sessionStorage.getItem(MARKER)).toBeNull();
    expect(window.location.search + window.location.hash).toBe('?a=1#top');
    expect(window.history.state).toEqual({ idx: 3 });
  });

  it('leaves another chunk\'s marker and _rr alone', async () => {
    sessionStorage.setItem(MARKER, 'Other');
    window.history.replaceState(null, '', '/x?_rr=Other');
    show(lazyRoute('Mine', async () => ({ default: () => <p>loaded</p> })));
    expect(await screen.findByText('loaded')).toBeInTheDocument();
    expect(sessionStorage.getItem(MARKER)).toBe('Other');
    expect(window.location.search).toBe('?_rr=Other');
  });

  it('a failed import carries the chunk name and clears nothing', async () => {
    sessionStorage.setItem(MARKER, 'Mine');
    show(lazyRoute('Mine', () => Promise.reject(new Error('gone'))));
    expect(await screen.findByText('Mine: gone')).toBeInTheDocument();
    expect(sessionStorage.getItem(MARKER)).toBe('Mine');
  });

  it('a rejection that is not an Error still carries the chunk name', async () => {
    show(lazyRoute('Mine', () => Promise.reject('gone')));
    expect(await screen.findByText('Mine: gone')).toBeInTheDocument();
  });

  it('still loads when sessionStorage throws', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
    window.history.replaceState(null, '', '/x?_rr=Mine');
    show(lazyRoute('Mine', async () => ({ default: () => <p>loaded</p> })));
    expect(await screen.findByText('loaded')).toBeInTheDocument();
    expect(window.location.search).toBe('');
  });
});
