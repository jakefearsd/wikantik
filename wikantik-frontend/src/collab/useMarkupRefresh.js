import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchMarkupSyntax } from '../queries/editor';

/**
 * Keeps the editor's idea of the page's markup syntax in step with publishes made from any tab: the syntax travels
 * with a page version, so a "Convert and publish" elsewhere changes it here.
 *
 *   refreshMarkup()   re-reads it (twice before giving up) and hands it to `setMarkupSyntax`;
 *   markupStale       it could not be re-read: a later publish may state it wrongly;
 *   convertPending    R12: converted for everyone but not yet published as Markdown (the draft is never reverted); the
 *                     retry carries the flag. Set by the caller, cleared here once the page is stored as Markdown.
 */
export function useMarkupRefresh(name, setMarkupSyntax) {
  const [convertPending, setConvertPending] = useState(false);
  const convertPendingRef = useRef(false);
  useEffect(() => { convertPendingRef.current = convertPending; });
  const [markupStale, setMarkupStale] = useState(false);
  const refreshMarkup = useCallback(() => fetchMarkupSyntax(name)
    .catch((err) => {
      console.warn('[collab] could not refresh the page after a publish; retrying once', err?.message || err);
      return fetchMarkupSyntax(name);
    })
    .then((syntax) => {
      if (syntax === 'markdown') setConvertPending(false);
      // a converted, unpublished draft keeps its Markdown flag until it is published as such
      if (syntax === 'markdown' || !convertPendingRef.current) setMarkupSyntax(syntax);
      setMarkupStale(false);
    })
    .catch((err) => {
      console.warn('[collab] could not refresh the page after a publish', err?.message || err);
      setMarkupStale(true);
    }), [name, setMarkupSyntax]);
  return { refreshMarkup, markupStale, convertPending, setConvertPending };
}
