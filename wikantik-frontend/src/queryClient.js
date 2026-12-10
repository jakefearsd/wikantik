import { QueryClient } from '@tanstack/react-query';

/**
 * The app's one QueryClient. `retry: false` shows an admin error at once; `refetchOnWindowFocus: false`
 * keeps local `setData` edits from being overwritten when the tab regains focus. `staleTime` stays 0 and
 * `gcTime` the 5-minute default, so a revisited admin page shows its last data at once and refreshes.
 */
export const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false, refetchOnWindowFocus: false } },
});
