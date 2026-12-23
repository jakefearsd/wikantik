import { useCallback, useState } from 'react';
import { asOwnBlock } from '../utils/youtube';

/**
 * The commands that ask for something before they insert: the access-rule form and the video form. `pick…` is the
 * command (it opens the form); `accessRuleForm` and `videoForm` are the props of AccessRuleForm and YouTubeForm, whose
 * Insert writes at the caret the editor kept meanwhile. `applyFormat(command, arg)` writes the rule.
 */
export function useInsertForms({ editorRef, applyFormat }) {
  const [accessRuleOpen, setAccessRuleOpen] = useState(false);
  const pickAccessRule = useCallback(() => {
    if (editorRef.current?.getView?.()?.state?.readOnly) return; // nothing could be inserted
    setAccessRuleOpen(true);
  }, [editorRef]);
  const closeAccessRule = useCallback(() => setAccessRuleOpen(false), []);
  const insertAccessRule = useCallback((rule) => {
    setAccessRuleOpen(false);
    applyFormat('accessrule', rule);
    // After the dialog's focus trap has handed focus back to whatever opened it (a toolbar button, the palette).
    requestAnimationFrame(() => editorRef.current?.focus());
  }, [editorRef, applyFormat]);

  const [videoOpen, setVideoOpen] = useState(false);
  const pickVideo = useCallback(() => {
    if (editorRef.current?.getView?.()?.state?.readOnly) return; // nothing could be inserted
    setVideoOpen(true);
  }, [editorRef]);
  const closeVideo = useCallback(() => setVideoOpen(false), []);
  const insertVideo = useCallback((text) => {
    setVideoOpen(false);
    // The call is block-level: give it its own paragraph instead of landing mid-line.
    const state = editorRef.current?.getView?.()?.state;
    let block = `\n\n${text}\n\n`;
    if (state) {
      const from = state.selection.main.from;
      const line = state.doc.lineAt(from);
      const prev = line.number > 1 ? state.doc.line(line.number - 1).text : '';
      block = asOwnBlock(line.text, from - line.from, text, prev);
    }
    editorRef.current?.pasteText?.(block);
    requestAnimationFrame(() => editorRef.current?.focus());
  }, [editorRef]);

  return {
    pickAccessRule, pickVideo,
    accessRuleForm: { open: accessRuleOpen, onClose: closeAccessRule, onInsert: insertAccessRule },
    videoForm: { open: videoOpen, onClose: closeVideo, onInsert: insertVideo },
  };
}
