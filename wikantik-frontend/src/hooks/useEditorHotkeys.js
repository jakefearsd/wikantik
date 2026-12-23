import { useEffect } from 'react';
import { flushSync } from 'react-dom';

/**
 * The editor page's window-wide shortcuts: Mod-S saves, Mod-E switches between Source and Rich. The Mod-S listener is
 * registered once and calls the LATEST save through `latestSaveRef`, so it always saves the current body/metadata (not a
 * stale first-render closure); `savingRef` is true while a save is running, `flushLinkCardRef` writes what the link card
 * holds (false when it refuses). `toggleEditorMode` must be stable.
 */
export function useEditorHotkeys({ editorRef, savingRef, latestSaveRef, flushLinkCardRef, toggleEditorMode }) {
  useEffect(() => {
    const handler = (e) => {
      const hotkey = (e.metaKey || e.ctrlKey);
      if (!hotkey) return;
      if (e.key === 's') {
        e.preventDefault();
        if (savingRef.current) return;
        // With the focus in the link card, what the card holds is written first, as when the focus leaves it; a value
        // it refuses keeps the card open with the reason, and nothing is saved around it. Synchronously, so that the
        // save below is the one of the render that has the card's change.
        const inCard = !!document.activeElement?.closest?.('.link-card');
        let flushed = true;
        flushSync(() => { flushed = flushLinkCardRef.current?.() !== false; });
        if (!flushed) return;
        if (inCard) editorRef.current?.focus?.(); // the card is gone, and the focus with it
        latestSaveRef.current?.();
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [editorRef, savingRef, latestSaveRef, flushLinkCardRef]);

  // Mod-e: Source <-> Rich (Obsidian's binding for its own mode switch), wherever focus is. CodeMirror does not bind Mod-e.
  useEffect(() => {
    const handler = (e) => {
      if (e.defaultPrevented || e.repeat || e.isComposing || !(e.metaKey || e.ctrlKey) || e.altKey || e.shiftKey) return;
      // Not while a dialog/overlay (QuickOverlay, ConfirmDialog, Modal) is open over the editor.
      if (document.querySelector('[aria-modal="true"],[role="dialog"]')) return;
      // e.key is a deliberate fallback to e.code so the shortcut still works on non-QWERTY layouts.
      if (e.code === 'KeyE' || e.key === 'e' || e.key === 'E') { e.preventDefault(); toggleEditorMode(); }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [toggleEditorMode]);
}
