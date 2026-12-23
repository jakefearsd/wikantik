import { createElement, useCallback, useEffect, useState } from 'react';
import LinkPreviewCard from '../components/LinkPreviewCard';
import { loadPreview } from './usePagePreview';
import { wikiLinkTarget } from '../utils/wikiLinkTargets';

/**
 * Ctrl/Cmd-hover over a link in the source editor: `onLinkHover(url, rect)` goes to CodeEditor (without a url the hover
 * ended), `card` is the preview card to render, or null. Escape or letting go of the modifier key closes it.
 */
export function useSourceLinkPreview() {
  const [hover, setHover] = useState(null); // { url, rect }
  const [loaded, setLoaded] = useState(null); // { url, r }
  const onLinkHover = useCallback((url, rect) => {
    setHover((prev) => {
      if (!url || !rect) return prev ? null : prev;
      return prev && prev.url === url ? prev : { url, rect };
    });
  }, []);
  const url = hover?.url;
  const open = !!hover;
  useEffect(() => {
    if (!open) return undefined;
    const onKey = (e) => {
      if (e.type === 'keydown' ? e.key === 'Escape' : (e.key === 'Control' || e.key === 'Meta')) setHover(null);
    };
    window.addEventListener('keydown', onKey);
    window.addEventListener('keyup', onKey);
    return () => { window.removeEventListener('keydown', onKey); window.removeEventListener('keyup', onKey); };
  }, [open]);
  useEffect(() => {
    const target = url ? wikiLinkTarget(url) : null;
    if (!target) return undefined;
    const section = url.includes('#') ? url.slice(url.indexOf('#') + 1) : null;
    const ctl = new AbortController();
    loadPreview(target, section, ctl.signal)
      .then((r) => { if (!ctl.signal.aborted) setLoaded({ url, r }); })
      .catch((err) => {
        if (err?.name !== 'AbortError') console.warn('[link-preview] source preview failed', target, err?.message || err);
      });
    return () => ctl.abort();
  }, [url]);
  const card = hover && wikiLinkTarget(hover.url)
    ? createElement(LinkPreviewCard, { rect: hover.rect, result: loaded?.url === hover.url ? loaded.r : null }) : null;
  return { onLinkHover, card };
}
