import { useCallback, useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { mentionKeys, useUnlinkedMentionScan } from '../queries/mentions';

const DEBOUNCE_MS = 1500;
const NONE = [];

/**
 * Unlinked-mention scan of the editor text. The text is debounced here (input handling); the scan itself is a query
 * keyed by page and the settled text, which retries a 503 (index warming) every 5 s. `status` is one of
 * 'idle' | 'loading' | 'ok' | 'warming' | 'error'; `rescan` asks again at once.
 */
export function useUnlinkedMentions({ page, text, enabled }) {
  const queryClient = useQueryClient();
  const [scan, setScan] = useState(null); // the settled { page, text } the query runs on
  const scanRef = useRef(null);
  const [nonce, setNonce] = useState(0);
  const rescan = useCallback(() => setNonce((n) => n + 1), []);
  const latest = useRef(nonce);

  useEffect(() => {
    if (!enabled || !text) return undefined;
    const immediate = nonce !== latest.current;
    latest.current = nonce;
    const id = setTimeout(() => {
      const prev = scanRef.current;
      if (prev && prev.page === page && prev.text === text) {
        // A cancelled first scan reverts to pending/idle, so an unsettled entry is refetched too (never stranded).
        const key = mentionKeys.unlinked(page, text);
        if (immediate || queryClient.getQueryState(key)?.status !== 'success') {
          queryClient.refetchQueries({ queryKey: key, exact: true });
        }
        return;
      }
      scanRef.current = { page, text };
      setScan({ page, text });
    }, immediate ? 0 : DEBOUNCE_MS);
    return () => {
      clearTimeout(id);
      // A superseded scan (new text, rescan, closed rail) is abandoned: abort it, and a warming retry loop with it.
      const live = scanRef.current;
      if (live) queryClient.cancelQueries({ queryKey: mentionKeys.unlinked(live.page, live.text), exact: true });
    };
  }, [page, text, enabled, nonce, queryClient]);

  const query = useUnlinkedMentionScan(scan?.page, scan?.text, { enabled: !!scan && enabled });

  const error = query.isError ? query.error : null;
  useEffect(() => {
    if (error) console.warn('[mentions] scan failed', error?.message || error);
  }, [error]);

  if (!scan) return { status: 'idle', mentions: NONE, rescan };
  // A 503 while retrying: the index is warming, nothing to show yet.
  if (query.failureReason?.status === 503 && !query.isSuccess) return { status: 'warming', mentions: NONE, rescan };
  if (query.isError) return { status: 'error', mentions: NONE, rescan };
  const mentions = query.data?.mentions || NONE;
  if (query.isPlaceholderData || query.isPending) return { status: 'loading', mentions, rescan };
  return { status: 'ok', mentions, rescan };
}
