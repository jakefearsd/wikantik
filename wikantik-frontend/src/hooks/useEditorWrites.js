import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { minimalChange } from '../components/CodeEditor';
import { attachmentLinkChanges, rewriteAttachmentLinks } from '../utils/attachmentLinks';
import { anchoredInsertPos, replaceInUnplaced } from '../collab/queuedInserts';
import { useToast } from './useToast';

/**
 * The page editor's programmatic writes to the body: everything that changes the text other than typing (uploads,
 * drops, attachment renames, conversion, restores).
 *
 * They go through the editor as transactions: a React `value` change can be deferred by @uiw/react-codemirror while the
 * user types, and the editor's onChange would then overwrite it. `setBody` is the fallback for a missing view only, and
 * never in collab mode, where the uncontrolled editor would diverge from React state (A4). Writes that cannot reach a
 * collab editor that is joining or stopped (resync, frozen) are queued and applied once a writable editor is mounted,
 * never dropped silently.
 *
 * Arguments:
 *   editorRef, bodyRef   the CodeEditor handle and the body as last rendered;
 *   setBody              the body state's setter;
 *   collabMode           collaborative mode is on;
 *   blocked              it is on, and the editor takes no writes now;
 *   frozen               ... because the page was deleted: writes are refused (and toasted), not queued.
 * Returns:
 *   editorEdits        { insertText(pos, text), replaceText(find, replacement) }: false when there is no editor view, and
 *                      the caller then falls back to `fallbackSetBody`; queued writes are reported as handled;
 *   fallbackSetBody    the body writer without a view (false in collab mode);
 *   replaceBody(raw)   replaces the whole body; answers whether the editor now holds the text;
 *   renameLinks(oldName, newName)   rewrites the links to a renamed attachment;
 *   applyPendingWrites()   applies the queue; a no-op while the editor takes no writes. The CALLER runs it when `blocked`
 *                      ends (from an effect after those that keep its refs current) and on every view change;
 *   onEditorReady      for CodeEditor: a fresh view takes the queue;
 *   unplaced, dismissUnplaced   queued inserts whose place in the remounted document is ambiguous: handed back to the
 *                      user, never guessed.
 */
export function useEditorWrites({ editorRef, bodyRef, setBody, collabMode, blocked, frozen }) {
  const toast = useToast();
  const [unplaced, setUnplaced] = useState([]);
  // the ref is the source of truth, kept in step synchronously: a replace arriving before the next render must see it
  const unplacedRef = useRef(unplaced);
  const updateUnplaced = useCallback((next, { defer = false } = {}) => {
    unplacedRef.current = next;
    if (defer) queueMicrotask(() => setUnplaced(next)); else setUnplaced(next);
  }, []);
  const dismissUnplaced = useCallback(() => updateUnplaced([]), [updateUnplaced]);

  const collabModeRef = useRef(collabMode);
  const blockedRef = useRef(blocked);
  const frozenRef = useRef(false);
  useEffect(() => {
    collabModeRef.current = collabMode;
    blockedRef.current = blocked;
    frozenRef.current = frozen;
  });
  const pendingWritesRef = useRef([]);

  const fallbackSetBody = useCallback((update) => {
    if (collabModeRef.current) {
      console.warn('[collab] body update skipped: the collab editor view is not mounted');
      return false;
    }
    setBody(update);
    return true;
  }, [setBody]);
  // The editor refuses writes to a read-only document (CodeEditor's applyEdit / applyChanges answer false, as they do
  // without a view): asked here first, because a refusal must never be taken for "no view" and sent to the fallback.
  const editorIsReadOnly = useCallback(() => editorRef.current?.getView?.()?.state?.readOnly === true, [editorRef]);

  const queueCollabWrite = useCallback((op) => {
    if (frozenRef.current) {
      console.warn('[collab] write refused: the page is read-only', op.kind);
      toast.error('This page is read-only now — the change to its text was not applied');
      return;
    }
    pendingWritesRef.current.push(op);
  }, [toast]);

  const editorEdits = useMemo(() => ({
    insertText: (pos, text) => {
      if (blockedRef.current) {
        // remember the text around the insert point: the offset means nothing in the remounted document
        const around = editorRef.current?.getText?.() ?? bodyRef.current ?? '';
        const at = Math.max(0, Math.min(pos, around.length));
        queueCollabWrite({ kind: 'insert', before: around.slice(Math.max(0, at - 40), at), after: around.slice(at, at + 40), text });
        return true;
      }
      return editorRef.current?.insertText?.(pos, text) ?? false;
    },
    replaceText: (find, replacement) => {
      if (blockedRef.current) { queueCollabWrite({ kind: 'replace', find, replacement }); return true; }
      // a finished upload whose placeholder was handed back (not placed): its link follows it into the recovery panel
      const live = editorRef.current?.getText?.();
      if (live != null && !live.includes(find) && unplacedRef.current.some((t) => t.includes(find))) {
        updateUnplaced(replaceInUnplaced(unplacedRef.current, find, replacement));
        return true;
      }
      return editorRef.current?.replaceText?.(find, replacement) ?? false;
    },
  }), [editorRef, bodyRef, queueCollabWrite, updateUnplaced]);

  // Replace the whole body while the editor is open (conversion, draft restore, conflict reload): through the view
  // as one undoable transaction touching only the changed span, so the caret is mapped and nothing is parked behind
  // react-codemirror's typing latch to be replayed over later keystrokes. setBody only when there is no view.
  // Incoming text is normalised to LF first: the server stores CRLF, the editor always holds LF, and text that
  // differs only in line endings must not count as a change.
  // Answers whether the editor now holds the text: false when the write was refused (a read-only document, or a shared
  // draft whose editor is not mounted) — the caller must then not go on as if it had been written.
  const replaceBody = useCallback((raw) => {
    const text = String(raw ?? '').replace(/\r\n?/g, '\n');
    const editor = editorRef.current;
    const live = editor?.getText?.();
    if (live === text) return true;
    if (editorIsReadOnly()) {
      console.warn('[editor] body not replaced: the document is read-only');
      return false;
    }
    if (live != null && editor.applyChanges?.([minimalChange(live, text)])) return true;
    return fallbackSetBody(text);
  }, [editorRef, fallbackSetBody, editorIsReadOnly]);

  const renameLinks = useCallback((oldName, newName) => {
    // Also when the editor itself is read-only: its refusal is not "no view", and must not reach the fallback below.
    if (blockedRef.current || editorIsReadOnly()) {
      queueCollabWrite({ kind: 'rename', oldName, newName });
      return;
    }
    // A rename resolves at an arbitrary moment, typically while the user types. Rewrite the links in the LIVE editor
    // text as one transaction (the caret is mapped through it); a setBody here would be parked by the typing
    // latch and later replayed stale over the keystrokes typed in between.
    const editor = editorRef.current;
    const live = editor?.getText?.();
    if (live != null && editor.applyChanges?.(attachmentLinkChanges(live, oldName, newName))) return;
    fallbackSetBody((prev) => rewriteAttachmentLinks(prev, oldName, newName));
  }, [editorRef, fallbackSetBody, queueCollabWrite, editorIsReadOnly]);

  // Queued collab writes (see queueCollabWrite) go in once the editor takes writes again, each as one transaction.
  const applyPendingWrites = useCallback(() => {
    const ops = pendingWritesRef.current;
    const editor = editorRef.current;
    // A read-only editor takes none of them: they stay queued (the next view change offers them again).
    if (!ops.length || blockedRef.current || editor?.getText?.() == null || editorIsReadOnly()) return;
    pendingWritesRef.current = [];
    let handedBack = unplacedRef.current;
    for (const op of ops) {
      if (op.kind === 'rename') {
        // refused after all (it turned read-only under the loop): kept, not dropped
        if (editor.applyChanges(attachmentLinkChanges(editor.getText(), op.oldName, op.newName)) === false) pendingWritesRef.current.push(op);
      } else if (op.kind === 'replace') {
        // a placeholder handed back below (an upload that finished while out of sync) gets its final link there
        if (!editor.getText().includes(op.find) && handedBack.some((t) => t.includes(op.find))) {
          handedBack = replaceInUnplaced(handedBack, op.find, op.replacement);
        } else editor.replaceText(op.find, op.replacement);
      } else if (op.kind === 'insert') {
        const at = anchoredInsertPos(editor.getText(), op);
        if (at === null) handedBack = [...handedBack, op.text]; else editor.insertText(at, op.text);
      }
    }
    // (state outside the caller's effect: the panel is news for the next render, not a cascade of this one)
    if (handedBack !== unplacedRef.current) updateUnplaced(handedBack, { defer: true });
  }, [editorRef, updateUnplaced, editorIsReadOnly]);
  // A fresh view: its mount runs inside react-codemirror's layout effect, before this hook's refs are updated.
  const onEditorReady = useCallback(() => { setTimeout(applyPendingWrites, 0); }, [applyPendingWrites]);

  return {
    editorEdits, fallbackSetBody, replaceBody, renameLinks, applyPendingWrites, onEditorReady, unplaced, dismissUnplaced,
  };
}
