import { useCallback, useState } from 'react';
import { useUnlinkedMentions } from './useUnlinkedMentions';
import { locatePhrase, linkMarkup } from '../utils/mentionLink';
import { useToast } from './useToast';

/**
 * The outline rail's unlinked mentions: the scan of the page's text, and what each row does. Answers the props of
 * UnlinkedMentionsPanel. `fallbackSetBody` writes the link when there is no editor view (useEditorWrites).
 */
export function useMentionLinking({ page, body, enabled, editorRef, bodyRef, fallbackSetBody }) {
  const toast = useToast();
  const [ignored, setIgnored] = useState(() => new Set());
  // Linked targets stay hidden only until the next scan result (identity of `mentions` changes), so an
  // Undo of the link makes the row reappear; Ignore is session-long.
  const [justLinked, setJustLinked] = useState({ forScan: null, targets: new Set() });
  const { status, mentions: currentScan, rescan } = useUnlinkedMentions({ page, text: body, enabled });
  const linkedNow = justLinked.forScan === currentScan ? justLinked.targets : null;
  const mentions = currentScan.filter((m) => !ignored.has(m.target) && !linkedNow?.has(m.target));
  const onIgnore = useCallback((m) => setIgnored((s) => new Set(s).add(m.target)), []);

  // Server offsets index the LF-only editor document, so locate against its live text.
  const onLink = useCallback((m) => {
    const text = editorRef.current?.getText?.() ?? bodyRef.current;
    const loc = locatePhrase(text, m);
    if (!loc) {
      toast.info('Text changed — rescanned');
      rescan();
      return;
    }
    const markup = linkMarkup(text.slice(loc.from, loc.to), m.target);
    if (!editorRef.current?.replaceRange?.(loc.from, loc.to, markup)) {
      fallbackSetBody((prev) => prev.slice(0, loc.from) + markup + prev.slice(loc.to));
    }
    setJustLinked((prev) => {
      const forScan = currentScan;
      const targets = new Set(prev.forScan === forScan ? prev.targets : []);
      return { forScan, targets: targets.add(m.target) };
    });
  }, [editorRef, bodyRef, toast, rescan, currentScan, fallbackSetBody]);

  const onJump = useCallback((m) => {
    const text = editorRef.current?.getText?.() ?? bodyRef.current;
    const loc = locatePhrase(text, m) || m;
    editorRef.current?.setSelection(loc.from, loc.to);
    editorRef.current?.scrollToLine(m.line);
  }, [editorRef, bodyRef]);

  return { status, mentions, onLink, onIgnore, onJump, onRetry: rescan };
}
