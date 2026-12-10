// Reader analytics: a thin, always-safe wrapper over the Umami tracker the server injects on reader pages
// (see SpaRoutingFilter). `window.umami` exists only when analytics is configured, the reader landed on a reader
// route and no blocker removed the script, so every call here must be a no-op without it.
//
// The tracker is injected with auto-track on (it follows history changes; Umami starts its Web Vitals collector only
// from auto-track) but data-auto-pageview off, so it sends no pageviews of its own, and data-exclude-search /
// data-exclude-hash keep its own URL free of query and hash. This wrapper still overrides url (and, for pageviews
// after the first, referrer) explicitly on every payload it sends, through the function form of umami.track(),
// which v3 supports. The tracker calls window.__wikantikUmamiBeforeSend (installTrackerHooks) before each send; it
// drops performance (Web Vitals) payloads for routes outside the reader list.

const CAMPAIGN_PARAMS = /^(utm_.*|gclid|msclkid|fbclid|li_fat_id|ttclid|twclid)$/i;

function basePath() {
  const base = (typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '';
  return base.replace(/\/+$/, '');
}

/** Router-relative path: strips the BrowserRouter basename if present. Idempotent for already-relative paths. */
export function routePath(pathname) {
  const base = basePath();
  let p = pathname || '/';
  if (base && (p === base || p.startsWith(`${base}/`))) p = p.slice(base.length) || '/';
  return p;
}

/**
 * Mirrors the server's reader-route list exactly (SpaRoutingFilter.readerRoute): `/`, `/index.html`, `/wiki/*`,
 * `/search`, `/page-graph`. Everything else (admin, editor, diff, preferences, work, auth pages, mentions) is untracked.
 */
export function isTrackedRoute(pathname) {
  const p = routePath(pathname);
  return p === '/' || p === '/index.html' || p.startsWith('/wiki/') || p === '/search' || p === '/page-graph';
}

// ---- staff device switch ----
// A browser that has signed in is a staff device: it sets `umami.disabled`, which the Umami tracker honours (it then
// sends nothing), and this wrapper honours it too, so no call reaches the tracker whatever its version does. The key
// stays set after sign-out. "Count my visits" (preferences) clears it and records the choice, so the next sign-in
// does not set it again.
const STAFF_KEY = 'umami.disabled';
const COUNT_ME_KEY = 'wikantik.analytics.countMe';

function storageGet(key) {
  try {
    return window.localStorage.getItem(key);
  } catch (e) {
    console.debug('[analytics] localStorage unreadable', e?.message || e);
    return null;
  }
}

function storageSet(key, value) {
  try {
    if (value === null) window.localStorage.removeItem(key);
    else window.localStorage.setItem(key, value);
  } catch (e) {
    console.debug('[analytics] localStorage unwritable', e?.message || e);
  }
}

/** True when this browser chose to be counted ("count my visits"). */
export function countsMyVisits() {
  return storageGet(COUNT_ME_KEY) === '1';
}

/** True when this browser sends no analytics. */
export function isStaffDevice() {
  return storageGet(STAFF_KEY) !== null;
}

/** Called on every signed-in session: marks the browser as staff unless it chose to be counted. */
export function markStaffDevice() {
  if (!countsMyVisits()) storageSet(STAFF_KEY, '1');
}

/** The preferences toggle: true counts this browser's visits again, false marks it as staff. */
export function setCountMyVisits(count) {
  storageSet(COUNT_ME_KEY, count ? '1' : null);
  storageSet(STAFF_KEY, count ? null : '1');
}

function umami() {
  if (typeof window === 'undefined' || isStaffDevice()) return null;
  const u = window.umami;
  return u && typeof u.track === 'function' ? u : null;
}

// /search carries the reader's free-text query, which must never reach the analytics store: send the path only.
function currentUrl() {
  const { pathname, search } = window.location;
  return routePath(pathname) === '/search' ? pathname : pathname + search;
}

const TRACKER_WAIT_MS = 5000;

/** True when a tracker is, or is about to be, on the page: `window.umami` exists or its tag was injected. */
export function hasTracker() {
  return umami() !== null || (typeof document !== 'undefined' && document.querySelector('script[data-website-id]') !== null);
}

/**
 * Resolves the tracker once usable. The injected tag is `defer`, so it can arrive after React's first render: wait for
 * that tag's load/error (bounded) before giving up. Resolves null when there is no tracker or it never arrives.
 */
function whenTracker() {
  const now = umami();
  if (now) return Promise.resolve(now);
  const tag = typeof document !== 'undefined' ? document.querySelector('script[data-website-id]') : null;
  if (!tag) return Promise.resolve(null);
  return new Promise((resolve) => {
    let timer;
    const done = () => {
      clearTimeout(timer);
      tag.removeEventListener('load', done);
      tag.removeEventListener('error', done);
      resolve(umami());
    };
    tag.addEventListener('load', done);
    tag.addEventListener('error', done);
    timer = setTimeout(done, TRACKER_WAIT_MS);
  });
}

// url of the previous tracked pageview; the referrer of the next one. null until the first pageview is sent.
let previousUrl = null;

/**
 * Sends a custom event. No-op without the tracker; never throws. `url` overrides the stamped URL (default: the
 * current location); an exit sent during a route change must pass the page being left.
 */
export function track(name, props, url = currentUrl()) {
  const u = umami();
  if (!u) return;
  try {
    const result = u.track((p) => ({ ...p, url, name, data: props }));
    if (result && typeof result.catch === 'function') {
      result.catch((e) => console.debug('[analytics] event failed', name, e?.message || e));
    }
  } catch (e) {
    console.debug('[analytics] event failed', name, e?.message || e);
  }
}

/**
 * Sends a pageview for the current URL (campaign params included, so Umami can attribute them). Resolves true once
 * the pageview was handed to the tracker, false when there is no tracker (callers must then keep the params).
 */
export async function trackPageview() {
  const url = currentUrl();
  const u = umami() || await whenTracker();
  if (!u) return false;
  const referrer = previousUrl;
  previousUrl = url;
  try {
    await u.track((p) => ({ ...p, url, ...(referrer ? { referrer } : {}) }));
  } catch (e) {
    console.debug('[analytics] pageview failed', e?.message || e);
  }
  return true;
}

export function currentPageUrl() {
  return currentUrl();
}

/** Removes campaign/click-id params from the address bar (after the pageview carried them). */
export function stripCampaignParams() {
  try {
    const params = new URLSearchParams(window.location.search);
    const doomed = [...params.keys()].filter((k) => CAMPAIGN_PARAMS.test(k));
    if (doomed.length === 0) return;
    doomed.forEach((k) => params.delete(k));
    const qs = params.toString();
    const next = window.location.pathname + (qs ? `?${qs}` : '') + window.location.hash;
    window.history.replaceState(window.history.state, '', next);
  } catch (e) {
    console.debug('[analytics] could not strip campaign params', e?.message || e);
  }
}

// ---- page context shared between PageView (which loads the page) and the App-level hook / small widgets ----

let pageContext = { path: null, canonicalId: undefined, cluster: undefined, words: undefined };

/** First entry when `cluster` is a list; undefined when absent. */
export function primaryCluster(cluster) {
  const c = Array.isArray(cluster) ? cluster[0] : cluster;
  return c ? String(c) : undefined;
}

export function setReaderPageContext(path, canonicalId, cluster, words) {
  pageContext = { path: routePath(path), canonicalId, cluster: primaryCluster(cluster), words };
}

/** Context of the page at `path` (default: the browser's current path); empty when it is not the loaded page. */
export function getReaderPageContext(path = window.location.pathname) {
  return pageContext.path === routePath(path) ? pageContext : { path: routePath(path) };
}

/** Test seam: forget module state. */
export function resetAnalyticsState() {
  previousUrl = null;
  pageContext = { path: null, canonicalId: undefined, cluster: undefined, words: undefined };
}

/** Whitespace-separated word count of `text`; 0 for null/empty. */
export function countWords(text) {
  return (String(text ?? '').match(/\S+/g) || []).length;
}

// ---- tracker hook ----

/**
 * Umami's before-send hook (data-before-send): returns the payload to send it, or null to drop it. Every payload has
 * a search query scrubbed from its title (scrubSearchTitle). `performance` (Web Vitals) payloads are then kept for
 * reader routes and dropped for any other route or when the URL cannot be classified. Never throws.
 */
export function beforeSend(type, payload) {
  const scrubbed = scrubSearchTitle(payload);
  if (type !== 'performance') return scrubbed;
  return keepReaderRoute(scrubbed);
}

const SEARCH_TITLE = 'Search - Wikantik';
const SEARCH_TITLE_WITH_QUERY = /^Search: /;

function payloadPath(payload) {
  return new URL(payload.url, window.location.href).pathname;
}

/**
 * The search page titles itself `Search: <query> - Wikantik`, and every tracker payload carries document.title, so
 * the query would reach the analytics store through the title. Replaced for any payload sent for /search, and for
 * any payload still carrying that title (the next route's pageview can go out before React replaces the title).
 */
function scrubSearchTitle(payload) {
  if (typeof payload?.title !== 'string') return payload;
  let onSearch = false;
  if (typeof payload.url === 'string' && payload.url !== '') {
    try {
      onSearch = routePath(payloadPath(payload)) === '/search';
    } catch (e) {
      console.debug('[analytics] payload url unreadable for the title check', e?.message || e);
    }
  }
  if (!onSearch && !SEARCH_TITLE_WITH_QUERY.test(payload.title)) return payload;
  return { ...payload, title: SEARCH_TITLE };
}

function keepReaderRoute(payload) {
  try {
    if (typeof payload?.url !== 'string' || payload.url === '') throw new Error('performance payload has no url');
    return isTrackedRoute(payloadPath(payload)) ? payload : null;
  } catch (e) {
    console.debug('[analytics] unclassifiable performance payload dropped', e?.message || e);
    return null;
  }
}

/** Installs the before-send hook under the name the injected tracker tag references. Call once at startup. */
export function installTrackerHooks(win = window) {
  win.__wikantikUmamiBeforeSend = beforeSend;
}
