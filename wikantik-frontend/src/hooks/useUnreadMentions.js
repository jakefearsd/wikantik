import { useCallback } from 'react';
import { useUnreadMentionCount } from '../queries/mentions';

/** Tracks the per-user unread-mentions count: fetched on mount and again whenever the tab becomes visible
 *  (no interval). Returns `{count, refresh}`; `refresh` does nothing while disabled. */
export function useUnreadMentions({ enabled = true } = {}) {
  const { data, refetch } = useUnreadMentionCount({ enabled });
  const refresh = useCallback(() => (enabled ? refetch() : Promise.resolve()), [enabled, refetch]);
  return { count: data ?? 0, refresh };
}
