import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import {
  track, trackPageview, stripCampaignParams, isTrackedRoute, routePath, resetAnalyticsState,
  setReaderPageContext, getReaderPageContext, primaryCluster,
  markStaffDevice, setCountMyVisits, isStaffDevice, countsMyVisits,
  beforeSend, installTrackerHooks, countWords,
} from './umami';

// Runs the function form of umami.track() against a fake default payload so tests see the final payload.
function fakeUmami() {
  const sent = [];
  const fn = vi.fn((arg) => {
    sent.push(typeof arg === 'function' ? arg({ website: 'w', url: '/landing', referrer: 'r' }) : arg);
    return Promise.resolve();
  });
  window.umami = { track: fn };
  return { fn, sent };
}

describe('umami wrapper', () => {
  beforeEach(() => { resetAnalyticsState(); window.history.replaceState(null, '', '/'); });
  afterEach(() => { delete window.umami; delete window.__WIKANTIK_BASE__; });

  it('track without window.umami does not throw', () => {
    expect(() => track('toc-click', { canonical_id: 'x' })).not.toThrow();
  });

  it('trackPageview without window.umami resolves', async () => {
    await expect(trackPageview()).resolves.toBe(false);
  });

  it('track swallows tracker errors with console.debug', () => {
    window.umami = { track: () => { throw new Error('boom'); } };
    const debug = vi.spyOn(console, 'debug').mockImplementation(() => {});
    expect(() => track('toc-click', {})).not.toThrow();
    expect(debug).toHaveBeenCalled();
    debug.mockRestore();
  });

  it('track sends name, data and the live url', () => {
    const { sent } = fakeUmami();
    window.history.replaceState(null, '', '/wiki/A?x=1');
    track('code-copy', { canonical_id: 'c1', lang: 'java' });
    expect(sent[0]).toMatchObject({ name: 'code-copy', data: { canonical_id: 'c1', lang: 'java' }, url: '/wiki/A?x=1' });
  });

  it('pageview carries the current url and the previous url as referrer after the first', async () => {
    const { sent } = fakeUmami();
    window.history.replaceState(null, '', '/wiki/A?utm_source=x');
    await trackPageview();
    window.history.replaceState(null, '', '/wiki/B');
    await trackPageview();
    expect(sent[0]).toMatchObject({ url: '/wiki/A?utm_source=x', referrer: 'r' });
    expect(sent[1]).toMatchObject({ url: '/wiki/B', referrer: '/wiki/A?utm_source=x' });
  });

  it('stripCampaignParams removes tracking params and keeps others, hash and history state', () => {
    window.history.replaceState({ usr: 1 }, '', '/wiki/A?utm_source=x&gclid=y&keep=1&msclkid=a&fbclid=b&li_fat_id=c&ttclid=d&twclid=e&utm_medium=m#h');
    stripCampaignParams();
    expect(window.location.search).toBe('?keep=1');
    expect(window.location.hash).toBe('#h');
    expect(window.history.state).toEqual({ usr: 1 });
  });

  it('stripCampaignParams leaves a clean URL alone', () => {
    window.history.replaceState(null, '', '/wiki/A?keep=1');
    const spy = vi.spyOn(window.history, 'replaceState');
    stripCampaignParams();
    expect(spy).not.toHaveBeenCalled();
    spy.mockRestore();
  });

  it('isTrackedRoute mirrors the server reader-route list', () => {
    ['/', '/index.html', '/wiki/A', '/wiki/A/B', '/search', '/page-graph'].forEach((p) => expect(isTrackedRoute(p)).toBe(true));
    ['/admin', '/admin/insights', '/edit/A', '/diff/A', '/preferences', '/work', '/work/p1', '/login',
      '/reset-password', '/change-password', '/me/mentions', '/wiki', '/searching'].forEach((p) => expect(isTrackedRoute(p)).toBe(false));
  });

  it('isTrackedRoute accounts for the router basename', () => {
    window.__WIKANTIK_BASE__ = '/ctx';
    expect(isTrackedRoute('/ctx/wiki/A')).toBe(true);
    expect(isTrackedRoute('/ctx')).toBe(true);
    expect(isTrackedRoute('/ctx/edit/A')).toBe(false);
    expect(isTrackedRoute('/wiki/A')).toBe(true);
    expect(routePath('/ctx/search')).toBe('/search');
  });

  it('page context is keyed by path and takes the first cluster of a list', () => {
    setReaderPageContext('/wiki/A', 'id-1', ['c1', 'c2']);
    expect(getReaderPageContext('/wiki/A')).toMatchObject({ canonicalId: 'id-1', cluster: 'c1' });
    expect(getReaderPageContext('/wiki/B').canonicalId).toBeUndefined();
    expect(primaryCluster('solo')).toBe('solo');
    expect(primaryCluster(undefined)).toBeUndefined();
  });

  describe('late tracker and /search privacy', () => {
    afterEach(() => { document.querySelectorAll('script[data-website-id]').forEach((n) => n.remove()); vi.useRealTimers(); });

    function addTag() {
      const tag = document.createElement('script');
      tag.setAttribute('data-website-id', 'w');
      document.head.appendChild(tag);
      return tag;
    }

    it('waits for a deferred tracker tag, then sends the pageview with the utm query', async () => {
      const tag = addTag();
      window.history.replaceState(null, '', '/wiki/A?utm_source=x');
      const pending = trackPageview();
      const { sent } = fakeUmami();
      tag.dispatchEvent(new Event('load'));
      await expect(pending).resolves.toBe(true);
      expect(sent[0].url).toBe('/wiki/A?utm_source=x');
    });

    it('gives up after the bounded wait when the tracker never arrives', async () => {
      vi.useFakeTimers();
      addTag();
      const pending = trackPageview();
      await vi.advanceTimersByTimeAsync(5001);
      await expect(pending).resolves.toBe(false);
    });

    it('resolves false on a script error event', async () => {
      const tag = addTag();
      const pending = trackPageview();
      tag.dispatchEvent(new Event('error'));
      await expect(pending).resolves.toBe(false);
    });

    it('sends /search without the reader query string, pageviews and events alike', async () => {
      const { sent } = fakeUmami();
      window.history.replaceState(null, '', '/search?q=my+secret+terms');
      await trackPageview();
      track('x', {});
      expect(sent[0].url).toBe('/search');
      expect(sent[1].url).toBe('/search');
    });
  });
});

describe('staff device switch (umami.disabled)', () => {
  beforeEach(() => { localStorage.clear(); resetAnalyticsState(); window.history.replaceState(null, '', '/wiki/A'); });
  afterEach(() => { localStorage.clear(); delete window.umami; });

  it('markStaffDevice sets the key the Umami tracker honours', () => {
    markStaffDevice();
    expect(localStorage.getItem('umami.disabled')).toBe('1');
    expect(isStaffDevice()).toBe(true);
  });

  it('a staff device sends no event and no pageview even with a tracker present', async () => {
    const { fn } = fakeUmami();
    markStaffDevice();
    track('toc-click', {});
    await expect(trackPageview()).resolves.toBe(false);
    expect(fn).not.toHaveBeenCalled();
  });

  it('count my visits clears the key and survives the next sign-in', () => {
    markStaffDevice();
    setCountMyVisits(true);
    expect(localStorage.getItem('umami.disabled')).toBeNull();
    expect(countsMyVisits()).toBe(true);
    markStaffDevice();
    expect(isStaffDevice()).toBe(false);
    const { fn } = fakeUmami();
    track('toc-click', {});
    expect(fn).toHaveBeenCalledTimes(1);
  });

  it('turning count my visits off marks the device as staff again', () => {
    setCountMyVisits(true);
    setCountMyVisits(false);
    expect(localStorage.getItem('umami.disabled')).toBe('1');
    expect(countsMyVisits()).toBe(false);
  });

  it('never throws when localStorage is unavailable', () => {
    // Storage disabled by the browser: touching window.localStorage itself throws.
    const real = Object.getOwnPropertyDescriptor(window, 'localStorage');
    Object.defineProperty(window, 'localStorage', { configurable: true, get: () => { throw new Error('denied'); } });
    const debug = vi.spyOn(console, 'debug').mockImplementation(() => {});
    try {
      expect(() => markStaffDevice()).not.toThrow();
      expect(() => setCountMyVisits(true)).not.toThrow();
      expect(isStaffDevice()).toBe(false);
      expect(debug).toHaveBeenCalled();
    } finally {
      if (real) Object.defineProperty(window, 'localStorage', real); else delete window.localStorage;
      debug.mockRestore();
    }
  });
});

describe('tracker before-send hook', () => {
  afterEach(() => { delete window.__WIKANTIK_BASE__; });

  it('passes performance payloads for reader routes', () => {
    for (const path of ['/wiki/Main', '/', '/search', '/page-graph']) {
      const payload = { url: `https://wiki.example${path}`, lcp: 1200 };
      expect(beforeSend('performance', payload)).toBe(payload);
    }
  });

  it('drops performance payloads for non-reader routes', () => {
    for (const path of ['/edit/Main', '/admin/insights', '/preferences']) {
      expect(beforeSend('performance', { url: `https://wiki.example${path}` })).toBeNull();
    }
  });

  it('honours the context path', () => {
    window.__WIKANTIK_BASE__ = '/ctx';
    const ok = { url: 'https://h/ctx/wiki/A' };
    expect(beforeSend('performance', ok)).toBe(ok);
    expect(beforeSend('performance', { url: 'https://h/ctx/admin' })).toBeNull();
  });

  it('filters only performance payloads', () => {
    const payload = { url: '/admin', name: 'x' };
    expect(beforeSend('event', payload)).toBe(payload);
    expect(beforeSend('identify', payload)).toBe(payload);
  });

  it('never throws on malformed or missing input', () => {
    const debug = vi.spyOn(console, 'debug').mockImplementation(() => {});
    try {
      expect(beforeSend('performance', { url: 'http://[bad' })).toBeNull();
      expect(beforeSend('performance', {})).toBeNull();
      expect(beforeSend('performance', undefined)).toBeNull();
      expect(beforeSend('event', undefined)).toBeUndefined();
    } finally {
      debug.mockRestore();
    }
  });

  it('passes the SPA pageview that carries campaign params (hook only classifies performance)', () => {
    const payload = { url: '/wiki/A?utm_source=x' };
    expect(beforeSend('event', payload)).toBe(payload);
  });

  it('scrubs the search query from the title of every payload type sent for /search', () => {
    for (const type of ['event', 'performance']) {
      const out = beforeSend(type, { url: 'https://wiki.example/search', title: 'Search: secret plans - Wikantik', lcp: 900 });
      expect(out.title).toBe('Search - Wikantik');
      expect(out.lcp).toBe(900);
    }
    expect(beforeSend('event', { url: '/search', title: 'Search: secret - Wikantik', name: 'page-exit' }).title)
      .toBe('Search - Wikantik');
  });

  it('scrubs a search title that is still set when the next page is sent', () => {
    // the next route's pageview can go out before React replaces document.title
    const out = beforeSend('event', { url: '/wiki/A', title: 'Search: secret - Wikantik' });
    expect(out.title).toBe('Search - Wikantik');
    expect(out.url).toBe('/wiki/A');
  });

  it('leaves ordinary titles alone', () => {
    const payload = { url: '/wiki/SearchEngines', title: 'Search Engines - Wikantik' };
    expect(beforeSend('event', payload)).toBe(payload);
  });

  it('scrubs the title even when a performance payload for /search is otherwise kept', () => {
    window.__WIKANTIK_BASE__ = '/ctx';
    expect(beforeSend('performance', { url: 'https://h/ctx/search', title: 'Search: x - Wikantik' }).title)
      .toBe('Search - Wikantik');
  });

  it('installTrackerHooks sets the hook on the given window', () => {
    const fakeWin = {};
    installTrackerHooks(fakeWin);
    expect(fakeWin.__wikantikUmamiBeforeSend).toBe(beforeSend);
  });
});

describe('countWords', () => {
  it('counts whitespace-separated words', () => {
    expect(countWords('  one two\nthree\t ')).toBe(3);
    expect(countWords('')).toBe(0);
    expect(countWords(null)).toBe(0);
  });
});

describe('page context words', () => {
  beforeEach(() => resetAnalyticsState());
  it('stores words as the fourth argument', () => {
    setReaderPageContext('/wiki/A', 'ID', 'c', 420);
    expect(getReaderPageContext('/wiki/A').words).toBe(420);
  });
});
