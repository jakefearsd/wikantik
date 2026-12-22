import { useEffect, useMemo, useRef, useState } from 'react';
import { loadEmbed, clearEmbedCache } from '../utils/embedCache';
import { wikiLinkFragment } from '../utils/wikiLinkSyntax';
import { isBlockRef } from '../utils/blockIds';
import { renderFences } from '../utils/fences/renderFences';

const BASE = (typeof window !== 'undefined' && window.__WIKANTIK_BASE__) || '';

/** Drop every cached embed so the next render re-fetches (called when the editor preview is reopened). */
export function clearWikiEmbedCache() {
  clearEmbedCache();
}

/**
 * Live preview of a `![[Page#Section]]` embed: fetched by `target` (the name as written; the server
 * resolves it), titled and linked by `page` (the canonical name, once known). `id` is the anchor id of the
 * embed element. The body html is produced by the server (sanitized when allowHtml is on, built from
 * escaped markdown otherwise) — the same trust posture as PageView rendering page.contentHtml — and is
 * inserted unescaped, so this component must only be fed server embed output. The title is rendered here.
 */
export default function WikiEmbed({ page, target = page, section = null, id = undefined }) {
  const [result, setResult] = useState({ key: null, state: 'loading', html: '' });
  const key = `${target}#${section || ''}`;

  useEffect(() => {
    let live = true;
    loadEmbed(target, section).then(
      (r) => { if (live) setResult({ key, state: 'ok', html: r?.html || '' }); },
      (err) => {
        if (!live) return;
        if (err?.status === 403) {
          setResult({ key, state: 'restricted', html: '' });
        } else {
          console.warn(`[wiki-embed] could not load embed of "${key}":`, err?.message);
          setResult({ key, state: 'error', html: '' });
        }
      },
    );
    return () => { live = false; };
  }, [target, section, key]);

  const state = result.key === key ? result.state : 'loading';
  const html = result.key === key ? result.html : '';

  // React 19 re-applies dangerouslySetInnerHTML on every re-render, wiping DOM mutated since; memoize the host.
  const bodyRef = useRef(null);
  const host = useMemo(() => <div ref={bodyRef} dangerouslySetInnerHTML={{ __html: html }} />, [html]);

  // Draw the diagrams (rendered-fence envelopes) in the embedded body, as PageView does for the article: the
  // memoized host keeps them across re-renders, and a pass the body has moved on from writes nothing.
  useEffect(() => {
    if (!html || !bodyRef.current) return undefined;
    let stale = false;
    renderFences(bodyRef.current, () => stale)
      .catch((e) => console.warn('[fences] drawing the diagrams in an embed failed', e));
    return () => { stale = true; };
  }, [html]);

  // A block embed (`^id`) is titled by its page alone: "› ^id" is noise to a reader.
  const isBlock = isBlockRef(section);
  const label = section && !isBlock ? `${page} › ${section}` : page;
  const fragment = wikiLinkFragment(section);
  const href = `${BASE}/wiki/${encodeURIComponent(page)}${fragment ? '#' + fragment : ''}`;

  let body;
  if (state === 'ok') body = host;
  else if (state === 'restricted') body = <p className="wiki-embed-restricted">You don't have access to this page.</p>;
  else if (state === 'error') body = <p className="wiki-embed-error">Embed could not be loaded</p>;
  else body = <p className="wiki-embed-loading">Loading…</p>;

  return (
    <div className="wiki-embed" id={id || undefined} data-embed={page} data-section={section || undefined}>
      <div className="wiki-embed-title">
        {state === 'restricted' ? label : <a className="wikipage" href={href}>{label}</a>}
      </div>
      <div className="wiki-embed-body">{body}</div>
    </div>
  );
}

/** react-markdown components adapter for the `wiki-embed` element emitted by remarkWikiLinks. */
export function WikiEmbedElement(props) {
  const page = props['data-page'];
  return <WikiEmbed page={page} target={props['data-target'] || page} section={props['data-section'] || null} id={props.id} />;
}
