import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';

export const mentionKeys = {
  all: () => ['mentions'],
  list: (status) => ['mentions', 'list', status],
  unreadCount: () => ['mentions', 'unread-count'],
  unlinked: (page, text) => ['mentions', 'unlinked', page, text],
};

/** The viewer's mentions for a status filter (`unread` | `all`): data is `{ mentions }`. Keeps the previous filter's rows until the new ones arrive. */
export function useMyMentions(status) {
  return useQuery({
    queryKey: mentionKeys.list(status),
    queryFn: () => api.listMyMentions({ status, limit: 50 }), // the api function takes no signal
    placeholderData: keepPreviousData,
  });
}

/**
 * The unread-mentions count (a number). Refetched when the tab becomes visible again (TanStack's focus manager listens
 * to `visibilitychange`), never on an interval. An error reads as 0.
 */
export function useUnreadMentionCount({ enabled = true } = {}) {
  const query = useQuery({
    queryKey: mentionKeys.unreadCount(),
    queryFn: async () => {
      const res = await api.getMyMentionsUnreadCount();
      return typeof res?.count === 'number' ? res.count : 0;
    },
    enabled,
    refetchOnWindowFocus: true,
  });
  return { ...query, data: query.isError ? 0 : query.data };
}

/**
 * The server scan for unlinked mentions in `text` of `page` (`{ mentions }`). The editor document is LF-only; the text
 * is normalised so the server's offsets index the same string. Not a viewer-independent list: the key carries page
 * and text, so a stale scan never answers for other text.
 */
export function scanUnlinkedMentions({ page, text, signal }) {
  return api.scanMentions({ page, text: text.replace(/\r\n?/g, '\n'), signal })
    .then((d) => ({ ...d, mentions: [...(d?.mentions || [])] })); // a new array per scan: the editor tells scans apart by identity
}

/** A 503 means the mention index is still warming: retry (every 5 s), nothing else. */
const retryWarming = (_count, err) => err?.status === 503;

/** `useQuery` over `scanUnlinkedMentions`; the caller debounces `text` and passes `enabled`. */
export function useUnlinkedMentionScan(page, text, { enabled = true } = {}) {
  return useQuery({
    queryKey: mentionKeys.unlinked(page, text),
    queryFn: ({ signal }) => scanUnlinkedMentions({ page, text, signal }),
    enabled: enabled && !!text,
    retry: retryWarming,
    retryDelay: 5000,
    gcTime: 0, // the key holds the whole document text: drop a superseded scan at once
    structuralSharing: false, // an identical re-scan must still arrive as a new `mentions` array
    placeholderData: keepPreviousData,
  });
}

// Marking read flips the cached rows at once, restores them when the request fails, and invalidates every mention
// query on settle (so the unread badge follows the list).
function useMarkReadMutation(mutationFn, markRows) {
  const queryClient = useQueryClient();
  const listRoot = ['mentions', 'list'];
  return useMutation({
    mutationFn,
    onMutate: async (id) => {
      await queryClient.cancelQueries({ queryKey: listRoot });
      const previous = queryClient.getQueriesData({ queryKey: listRoot });
      const now = new Date().toISOString();
      queryClient.setQueriesData({ queryKey: listRoot }, (data) => (data
        ? { ...data, mentions: (data.mentions || []).map((m) => markRows(m, id, now)) }
        : data));
      return { previous };
    },
    onError: (_err, _id, context) => {
      (context?.previous || []).forEach(([key, data]) => queryClient.setQueryData(key, data));
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: mentionKeys.all() }),
  });
}

/** `mutate(id)`. */
export function useMarkMentionRead() {
  return useMarkReadMutation((id) => api.markMentionRead(id), (m, id, now) => (m.id === id ? { ...m, readAt: now } : m));
}

/** `mutate()`. */
export function useMarkAllMentionsRead() {
  return useMarkReadMutation(() => api.markAllMentionsRead(), (m, _id, now) => ({ ...m, readAt: m.readAt || now }));
}
