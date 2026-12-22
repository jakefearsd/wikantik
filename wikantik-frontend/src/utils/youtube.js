// Click-to-play for the server's YouTube plugin figure (`figure.wk-youtube`). The server writes a thumbnail
// link to the watch page; here it gains a play button, and a plain click swaps in the youtube-nocookie player.
// DOM is built with createElement/setAttribute only — the title is data, never markup.

const WATCH_HOSTS = new Set(['youtube.com', 'www.youtube.com', 'm.youtube.com']);
const VIDEO_ID = /^[A-Za-z0-9_-]{11}$/;
const START = /^(\d{1,9})s?$/; // 1-9 digits: the server's START_PATTERN

/** @returns {{id: string, start: number} | null} for an https?://(www.|m.)youtube.com/watch?v=ID[&t=N[s]] link. */
export function parseYouTubeLink(href) {
  if (typeof href !== 'string') return null;
  let url;
  try {
    url = new URL(href);
  } catch {
    return null;
  }
  if ((url.protocol !== 'https:' && url.protocol !== 'http:') || !WATCH_HOSTS.has(url.hostname)) return null;
  if (url.pathname !== '/watch') return null;
  const id = url.searchParams.get('v');
  if (!id || !VIDEO_ID.test(id)) return null;
  let start = 0;
  const t = url.searchParams.get('t');
  if (t !== null) {
    const m = START.exec(t);
    if (m) start = parseInt(m[1], 10);
  }
  return { id, start };
}

function linkOf(figure) {
  return figure.querySelector('a.wk-youtube-link');
}

function titleOf(link) {
  const img = link.querySelector('img');
  return (img && img.getAttribute('alt')) || link.getAttribute('title') || '';
}

function playButton(title) {
  const ns = 'http://www.w3.org/2000/svg';
  const button = document.createElement('button');
  button.setAttribute('type', 'button');
  button.setAttribute('class', 'wk-youtube-play');
  button.setAttribute('aria-label', `Play video: ${title}`);
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const tri = document.createElementNS(ns, 'path');
  tri.setAttribute('d', 'M8 5v14l11-7z');
  svg.appendChild(tri);
  button.appendChild(svg);
  return button;
}

/** Adds a play button to each not-yet-ready YouTube figure under `root`. Idempotent. */
export function hydrateYouTube(root) {
  if (!root) return;
  root.querySelectorAll('figure.wk-youtube:not([data-yt-ready])').forEach((figure) => {
    const link = linkOf(figure);
    if (!link || !parseYouTubeLink(link.getAttribute('href'))) return;
    link.after(playButton(titleOf(link)));
    figure.setAttribute('data-yt-ready', '');
  });
}

/** Replaces the thumbnail with the player. @returns {boolean} true when it swapped, false for a no-op. */
export function playYouTube(figure, { focus = false } = {}) {
  if (!figure || figure.hasAttribute('data-yt-playing')) return false;
  const link = linkOf(figure);
  const parsed = link && parseYouTubeLink(link.getAttribute('href'));
  if (!parsed) return false;
  let src = `https://www.youtube-nocookie.com/embed/${parsed.id}?autoplay=1&rel=0`;
  if (parsed.start > 0) src += `&start=${parsed.start}`;

  const iframe = document.createElement('iframe');
  iframe.setAttribute('src', src);
  iframe.setAttribute('title', titleOf(link));
  iframe.setAttribute('referrerpolicy', 'strict-origin-when-cross-origin');
  iframe.setAttribute('allow', 'autoplay; encrypted-media; picture-in-picture; fullscreen');
  iframe.setAttribute('allowfullscreen', '');
  const frame = document.createElement('div');
  frame.setAttribute('class', 'wk-youtube-frame');
  frame.appendChild(iframe);

  figure.querySelectorAll('button.wk-youtube-play').forEach((b) => b.remove());
  link.replaceWith(frame);
  figure.setAttribute('data-yt-playing', '');
  // The focused play button/link was just removed; keep keyboard users in place.
  if (focus) iframe.focus();
  return true;
}

/**
 * Delegated-click helper: plays the video when `e` is a plain primary click on a figure's play button or
 * thumbnail link. @returns {string|null} the video id when it handled the click (it has called preventDefault),
 * else null so the caller's other click logic runs unchanged.
 */
export function handleYouTubeClick(e) {
  if (e.button !== 0 || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return null;
  const target = e.target;
  if (!target || !target.closest) return null;
  const figure = target.closest('figure.wk-youtube');
  if (!figure) return null;
  if (!target.closest('.wk-youtube-play') && !target.closest('a.wk-youtube-link')) return null;
  const link = linkOf(figure);
  const parsed = link && parseYouTubeLink(link.getAttribute('href'));
  if (!parsed) return null;
  e.preventDefault();
  playYouTube(figure, { focus: true });
  return parsed.id;
}

const ANY_HOSTS = new Set([...WATCH_HOSTS, 'youtu.be', 'youtube-nocookie.com', 'www.youtube-nocookie.com']);

/**
 * Editor input to a video: a YouTube address (watch, youtu.be, shorts or embed form) or a bare 11-character id.
 * @returns {{id: string, start: number} | null} start comes from a `t=` param when present, else 0.
 */
export function videoIdFrom(input) {
  if (typeof input !== 'string') return null;
  const text = input.trim();
  if (VIDEO_ID.test(text)) return { id: text, start: 0 };
  let url;
  try {
    url = new URL(text);
  } catch {
    return null;
  }
  if ((url.protocol !== 'https:' && url.protocol !== 'http:') || !ANY_HOSTS.has(url.hostname)) return null;
  let id = null;
  if (url.hostname === 'youtu.be') {
    id = url.pathname.slice(1);
  } else if (url.pathname === '/watch') {
    id = url.searchParams.get('v');
  } else {
    const m = /^\/(?:shorts|embed)\/([^/]+)\/?$/.exec(url.pathname);
    if (m) id = m[1];
  }
  if (!id || !VIDEO_ID.test(id)) return null;
  const t = START.exec(url.searchParams.get('t') ?? '');
  return { id, start: t ? parseInt(t[1], 10) : 0 };
}

/**
 * Text to insert so a block-level call lands on its own paragraph: a blank line before unless the caret sits on an
 * empty line (one newline when the line above holds text, so the call does not join that paragraph), and always a
 * blank line after so following text starts a new paragraph.
 * @param {string} lineText the text of the line holding the caret
 * @param {number} column the caret's offset in that line (unused when the line is empty)
 * @param {string} text the block-level markup to insert
 * @param {string} [prevLineText] the line above the caret's line, if any
 */
export function asOwnBlock(lineText, column, text, prevLineText = '') {
  const onEmptyLine = lineText.length === 0 && column === 0;
  let lead = '\n\n';
  if (onEmptyLine) lead = prevLineText.trim() === '' ? '' : '\n';
  return `${lead}${text}\n\n`;
}
