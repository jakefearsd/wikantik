import { useEffect } from 'react';
import { useTagList } from '../queries/pages';

const NONE = [];

// One request per browser session, shared by every editor that mounts (a failure lets a later mount retry).
export function useTagSuggestions() {
  const { data, error } = useTagList();
  useEffect(() => {
    if (error) console.warn('[tag-suggestions] could not load tags; free entry still works', error?.message || error);
  }, [error]);
  return data ?? NONE;
}
