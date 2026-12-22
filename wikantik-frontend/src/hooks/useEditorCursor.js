import { useSyncExternalStore } from 'react';

/** The editor's cursor state (line, column, selection text, top line) from `store` (`{ subscribe, get }`, as `useSyncExternalStore` takes them). */
export function useEditorCursor(store) {
  return useSyncExternalStore(store.subscribe, store.get);
}
