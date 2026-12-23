import { useCallback } from 'react';
import { fetchDraftBlocks } from '../queries/editor';
import { draftBlockLink } from '../utils/draftBlockLink';
import { asDispatched } from '../utils/livePreview';
import { revealEffects } from '../utils/markdownFold';
import { useToast } from './useToast';

/**
 * Writes the text `pending` resolves to onto the clipboard: as a ClipboardItem of the pending text where the browser has
 * one (the write starts now, inside the user gesture, and the text follows), else with writeText once it is known.
 */
function writeClipboard(pending) {
  if (typeof ClipboardItem !== 'undefined' && navigator.clipboard?.write) {
    return navigator.clipboard.write([new ClipboardItem({ 'text/plain': pending.then((t) => new Blob([t], { type: 'text/plain' })) })]);
  }
  return pending.then((t) => navigator.clipboard.writeText(t));
}

/**
 * "Copy block link": the server reads the buffer and answers the block at the caret — its id, or the edit that gives
 * it one (applied as one undo step) — then `[[ThisPage#^id]]` is copied. The clipboard write starts before the
 * request is answered (a ClipboardItem of a pending link), inside the palette's user gesture, where the browser has one.
 * `metadataRef` holds the metadata the body is saved behind.
 */
export function useCopyBlockLink({ name, editorRef, metadataRef }) {
  const toast = useToast();
  return useCallback(async () => {
    const view = editorRef.current?.getView?.();
    if (!view) return;   // still loading: there is no text to read
    const pos = view.state.selection.main.head;
    const linked = draftBlockLink(view, pos, (text, offset) => fetchDraftBlocks(name, { text, metadata: metadataRef.current, offset }))
      .then(({ id, change }) => {
        // a resync remount while the server answered: this view is destroyed, and its text is not the editor's any more
        if (editorRef.current?.getView?.() !== view) throw Object.assign(new Error('Block link: changed'), { code: 'changed' });
        // The block needs an id written into the text, which a read-only document does not take (dispatch would).
        if (change && view.state.readOnly) throw Object.assign(new Error('Block link: read-only'), { code: 'read-only' });
        if (change) {
          view.dispatch({
            changes: change,
            effects: [...revealEffects(view.state, change.from), ...revealEffects(view.state, change.to)],
            // The server's change, exactly: not typing for the table grid's cell rules to rewrite.
            annotations: asDispatched.of(true),
            userEvent: 'input',
          });
        }
        return `[[${name}#^${id}]]`;
      });
    const copied = writeClipboard(linked);
    try {
      await linked;
    } catch (err) {
      copied.catch((e) => console.debug('[editor] block link not copied', e?.message || e));
      if (err?.code === 'no-block') toast.info('Put the cursor in a paragraph, list item or table');
      else if (err?.code === 'no-page') toast.info('Save the page first to link its blocks');
      else if (err?.code === 'refused') toast.error("Couldn't add a block id here");
      else if (err?.code === 'changed') toast.error('The text changed — copy the block link again');
      else if (err?.code === 'read-only') toast.info('This page is read-only right now — a block without an id cannot be linked');
      else {
        console.warn('[editor] could not get a block link', name, pos, err?.cause?.message || err?.message || err);
        toast.error("Couldn't get a block link — try again");
      }
      return;
    }
    try {
      await copied;
      toast.success('Block link copied');
    } catch (err) {
      console.warn('[editor] could not copy the block link', name, err?.message || err);
      toast.error("Couldn't copy link");
    }
  }, [name, toast, editorRef, metadataRef]);
}
