import { useCallback } from 'react';
import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/react-query';

/**
 * Loads one resource for an admin page: `data`, a first-load `loading` flag and a
 * message-string `error`, as `AdminPage` expects them. A thin adapter over TanStack
 * `useQuery`; abort, race handling and caching belong to it.
 *
 * `queryKey` starts with a stable resource name (`['admin', 'users', ...]`) and includes
 * everything the fetcher closes over. `fetcher` receives the query's `AbortSignal`.
 *
 * `loading` is true only while the current key has no data yet; `reload()` is silent (data stays).
 * When the key changes the previous key's data stays as `data` while the new key loads. With
 * `refetchShowsLoading`, that load also sets `loading` and clears `error`.
 *
 * @param {readonly any[]} queryKey
 * @param {(signal: AbortSignal) => Promise<any>} fetcher
 * `refetchInterval` (a number of ms, `false` or a function) goes straight to `useQuery`; absent means no polling.
 *
 * @param {{refetchShowsLoading?: boolean, refetchInterval?: number|false|Function}} [options]
 * @returns {{data: any, setData: Function, loading: boolean, error: string|null, reload: () => Promise<void>}}
 *   `error` is the thrown error's message (possibly empty) or, for a thrown non-error, its string form.
 */
export function useAdminResource(queryKey, fetcher, { refetchShowsLoading = false, refetchInterval } = {}) {
  const queryClient = useQueryClient();
  const query = useQuery({
    queryKey,
    queryFn: ({ signal }) => fetcher(signal),
    placeholderData: keepPreviousData,
    refetchInterval,
  });

  const keyHash = JSON.stringify(queryKey);
  const setData = useCallback((valueOrUpdater) => {
    queryClient.setQueryData(JSON.parse(keyHash), typeof valueOrUpdater === 'function'
      ? (old) => valueOrUpdater(old ?? null)
      : valueOrUpdater);
  }, [queryClient, keyHash]);

  const { refetch } = query;
  const reload = useCallback(async () => {
    await refetch();
  }, [refetch]);

  const showsLoading = refetchShowsLoading && query.isPlaceholderData;
  const failed = query.isError && !showsLoading;
  const err = query.error;
  return {
    data: query.data ?? null,
    setData,
    loading: query.isPending || showsLoading,
    // An Error's message as-is, even an empty one (falsy: no banner); anything else as a string
    error: failed ? (typeof err?.message === 'string' ? err.message : String(err)) : null,
    reload,
  };
}
