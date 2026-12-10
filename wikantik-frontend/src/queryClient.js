import { QueryClient } from '@tanstack/react-query';

/**
 * The app's one QueryClient. `retry: false` shows an admin error at once; `refetchOnWindowFocus: false`
 * and `refetchOnReconnect: false` keep local `setData` edits from being overwritten (and a page's fetch side
 * effects, such as the drift page starting its poll, from running again) on focus or reconnect. `staleTime` stays 0 and
 * `gcTime` the 5-minute default, so a revisited admin page shows its last data at once and refreshes.
 */
export const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false, refetchOnReconnect: false } },
});
