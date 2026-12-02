// Bookkeeping for the one automatic reload a route gets when its code cannot be fetched. Two records of the same fact:
// `_rr=<chunk>` in the address bounds it even when storage is blocked, the sessionStorage marker bounds it after an
// in-app navigation has dropped the parameter. Only the chunk itself arriving clears them (see lazyRoute).
const ROUTE_MARKER = '__wikantik_route_reload';
const ROUTE_PARAM = '_rr';
const LADDER_KEY = '__wikantik_reload';

function storageGet(key) {
  try {
    return sessionStorage.getItem(key);
  } catch (e) {
    console.warn('[route] sessionStorage unavailable; the address carries the reload', e);
    return null;
  }
}

function storageSet(key, value) {
  try {
    sessionStorage.setItem(key, value);
  } catch (e) {
    console.warn('[route] sessionStorage unavailable; the address carries the reload', e);
  }
}

function storageRemove(key) {
  try {
    sessionStorage.removeItem(key);
  } catch (e) {
    console.warn('[route] sessionStorage unavailable; nothing to clear', e);
  }
}

function addressWith(params) {
  const query = params.toString();
  return window.location.pathname + (query ? '?' + query : '') + window.location.hash;
}

/** Takes parameters out of the address without a navigation; the router's own history state stays. */
function dropParams(...names) {
  const params = new URLSearchParams(window.location.search);
  if (!names.some((n) => params.has(n))) return;
  names.forEach((n) => params.delete(n));
  window.history.replaceState(window.history.state, '', addressWith(params));
}

/** False when this address, or this chunk, has already had its reload. */
export function mayReload(name) {
  return !new URLSearchParams(window.location.search).has(ROUTE_PARAM) && storageGet(ROUTE_MARKER) !== name;
}

export function rememberReload(name) {
  storageSet(ROUTE_MARKER, name);
}

/** The current address with a cache buster, and with the chunk's name when there is one. */
export function reloadAddress(name) {
  const params = new URLSearchParams(window.location.search);
  if (name) params.set(ROUTE_PARAM, name);
  params.set('_cb', String(Date.now()));
  return addressWith(params);
}

export function reloadTo(url) {
  window.location.replace(url);
}

/** A chunk arrived: its own reload record is settled. Another chunk's is not touched. */
export function chunkLoaded(name) {
  if (storageGet(ROUTE_MARKER) === name) storageRemove(ROUTE_MARKER);
  if (new URLSearchParams(window.location.search).get(ROUTE_PARAM) === name) dropParams(ROUTE_PARAM);
}

/** The app has started, so the index.html ladder's own records are settled. */
export function appBooted() {
  storageRemove(LADDER_KEY);
  dropParams('_r', '_cb');
}
