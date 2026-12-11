import { useCallback, useMemo } from 'react';
import { draftKey } from '../utils/draftKeys';

/**
 * Editor autosave for a single page, persisted to localStorage namespaced by login.
 * @param {{login:string|null, pageId:string|null, enabled:boolean}} opts
 */
export function useDraft({ login, pageId, enabled }) {
  const active = enabled && !!login && !!pageId;
  const key = active ? draftKey(login, pageId) : null;

  // Re-read whenever the key changes, so an editor instance reused across
  // routes (/edit/A -> /edit/B) offers the draft of the page now being edited.
  const draft = useMemo(() => {
    if (!key) return null;
    try {
      const raw = localStorage.getItem(key);
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      console.warn('useDraft: failed to read draft', e);
      return null;
    }
  }, [key]);

  const saveDraft = useCallback((fields) => {
    if (!key) return;
    try {
      localStorage.setItem(key, JSON.stringify({ ...fields, savedAt: Date.now() }));
    } catch (e) {
      // Quota or serialization failure — drafts are best-effort; don't break editing.
      console.warn('useDraft: failed to persist draft', e);
    }
  }, [key]);

  const clearDraft = useCallback(() => {
    if (key) localStorage.removeItem(key);
  }, [key]);

  return { draft, saveDraft, clearDraft };
}
