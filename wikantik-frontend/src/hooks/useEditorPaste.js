import { useCallback, useRef } from 'react';
import { formatKeys } from '../utils/keyHints';
import { useToast } from './useToast';

/**
 * Pasting text: `pastePlain` is the palette's "Paste as plain text", `onPasteConverted` (for CodeEditor) says what became
 * of a paste that was converted to Markdown.
 */
export function useEditorPaste(editorRef) {
  const toast = useToast();
  // The browser may refuse a programmatic clipboard read (permission prompt dismissed, insecure context, Firefox), so the
  // failure points at the shortcut, which always works.
  const pastePlain = useCallback(async () => {
    try {
      const text = await navigator.clipboard.readText();
      editorRef.current?.pasteText(text);
    } catch (err) {
      console.warn('[editor] clipboard read for plain-text paste failed', err?.message || err);
      toast.error(`The browser blocked clipboard access — press ${formatKeys('Mod-Shift-V')} to paste as plain text`);
    }
  }, [editorRef, toast]);

  // A paste converted to Markdown: the first one of the session says how to get plain text instead. Embedded raster
  // images upload in place (useEditorUploads); the ones that cannot (svg, blob:/file:/cid:, unreadable, oversize, past the
  // per-paste cap) are reported every time rather than dropped silently.
  const hintShownRef = useRef(false);
  const onPasteConverted = useCallback(({ kind, droppedImages }) => {
    const notes = [];
    if (kind === 'markdown' && !hintShownRef.current) {
      hintShownRef.current = true;
      notes.push(`Pasted as Markdown — ${formatKeys('Mod-Shift-V')} pastes plain text`);
    }
    if (droppedImages > 0) {
      notes.push(droppedImages === 1
        ? '1 embedded image could not be pasted — upload it as an attachment'
        : `${droppedImages} embedded images could not be pasted — upload them as attachments`);
    }
    if (notes.length) toast.info(notes.join('. '));
  }, [toast]);

  return { pastePlain, onPasteConverted };
}
