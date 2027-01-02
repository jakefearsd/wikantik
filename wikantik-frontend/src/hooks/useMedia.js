import { useCallback, useSyncExternalStore } from 'react';

/** Whether the window matches a media query such as `(max-width: 768px)`; follows it as it changes. */
export function useMedia(query) {
  const subscribe = useCallback((onChange) => {
    const list = window.matchMedia(query);
    list.addEventListener('change', onChange);
    return () => list.removeEventListener('change', onChange);
  }, [query]);
  return useSyncExternalStore(subscribe, () => window.matchMedia(query).matches);
}
