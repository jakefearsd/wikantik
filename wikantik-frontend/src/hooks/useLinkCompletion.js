import { useEffect, useMemo, useRef } from 'react';
import {
  assignPageBlockId, fetchDraftBlocks, fetchPageBlocks, fetchPageHeadings, searchPageNames,
} from '../queries/editor';
import { headingsFromMarkdown } from '../utils/headings';
import { useToast } from './useToast';

/**
 * [[Page#^ completion: a page's first BLOCK_LIST_LIMIT blocks (the server's maximum) are fetched once and filtered
 * locally; when the server cut the listing there, each query goes to the server instead, BLOCK_QUERY_LIMIT rows.
 */
const BLOCK_LIST_LIMIT = 100;
const BLOCK_QUERY_LIMIT = 20;

/**
 * What the editor's `[[` completion asks (utils/wikiLinkComplete.js): server-ranked, ACL-filtered page search, and the
 * headings, blocks and attachments of a page. The heading and block lists of another page are fetched once per editing
 * session; the page being edited (`name`) uses the live draft: the editor's text, else `bodyRef`, behind the metadata in
 * `metadataRef`. `attachments` is that page's attachment list.
 */
export function useLinkCompletion({ name, attachments, editorRef, bodyRef, metadataRef }) {
  const toast = useToast();
  const headingCacheRef = useRef(new Map());
  const blockCacheRef = useRef(new Map());
  const attachmentNamesRef = useRef([]);
  useEffect(() => {
    attachmentNamesRef.current = (attachments || []).map((a) => a.fileName);
  });
  return useMemo(() => ({
    searchPages: searchPageNames,
    getHeadings: (page) => {
      if (!page) return Promise.resolve(headingsFromMarkdown(bodyRef.current));
      const cache = headingCacheRef.current;
      if (!cache.has(page)) {
        cache.set(page, fetchPageHeadings(page)
          .catch((err) => {
            // A page that doesn't exist has no headings — remember that; evict any other failure to retry.
            if (err?.status === 404) return [];
            cache.delete(page);
            throw err;
          }));
      }
      return cache.get(page);
    },
    getAttachmentNames: () => attachmentNamesRef.current,
    // [[Page#^ completion. Block identity is the server's, for this page too: this page's blocks are the server's
    // reading of the live text (the editor's, which bodyRef lags by a render — POST /blocks/draft, never cached, the
    // buffer changes), and an id is added by the edit the server answers (draftLink); another page's come from its
    // saved text, cached per page for the session, and are tagged by the server's index/version.
    getBlocks: (page, q) => {
      if (!page || page === name) {
        const text = editorRef.current?.getText?.() ?? bodyRef.current;
        const metadata = metadataRef.current;
        return (q ? fetchDraftBlocks(name, { text, metadata, q, limit: BLOCK_QUERY_LIMIT }) : fetchDraftBlocks(name, { text, metadata, limit: BLOCK_LIST_LIMIT }))
          .then((l) => ({ local: true, canAssign: true, complete: q ? true : (l.blocks || []).length < BLOCK_LIST_LIMIT, text, blocks: l.blocks || [] }));
      }
      // Per page: '' → the first BLOCK_LIST_LIMIT blocks (complete when the server returned fewer), q → the server's
      // own search for q (it matches whole block text). The completion asks with q only when the first is incomplete.
      const cache = blockCacheRef.current;
      if (!cache.has(page)) cache.set(page, new Map());
      const perPage = cache.get(page);
      const key = q || '';
      if (!perPage.has(key)) {
        const request = q
          ? fetchPageBlocks(page, { q, limit: BLOCK_QUERY_LIMIT })
          : fetchPageBlocks(page, { limit: BLOCK_LIST_LIMIT })
            .then((l) => ({ ...l, complete: (l.blocks || []).length < BLOCK_LIST_LIMIT }));
        perPage.set(key, request.catch((err) => {
          // A page that doesn't exist (or can't be seen) has no blocks — remember that; evict anything else.
          if (err?.status === 404) return { version: 0, canAssign: false, blocks: [], complete: true };
          perPage.delete(key);
          throw err;
        }));
      }
      return perPage.get(key);
    },
    // The page has a new version after an assign (or a stale listing after a refusal): drop every listing of it.
    draftLink: (text, offset) => fetchDraftBlocks(name, { text, metadata: metadataRef.current, offset }),
    assignBlock: (page, version, index) => assignPageBlockId(page, { version, index })
      .finally(() => blockCacheRef.current.delete(page)),
    notify: (message) => toast.error(message),
  }), [name, toast, editorRef, bodyRef, metadataRef]);
}
