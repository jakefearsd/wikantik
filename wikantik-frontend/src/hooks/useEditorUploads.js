import { useCallback, useRef, useState } from 'react';
import { useAttachmentUpload } from './useAttachmentUpload';
import { dragCarriesFiles, filesFromDrop } from '../utils/editorFileEvents';
import { useToast } from './useToast';

/**
 * Files that arrive in the editor (dropped, pasted, picked, or embedded in a converted paste) and become attachments.
 * Attachments need an existing page, so on a new page (`isNew`) the placeholders are inserted at once and the uploads
 * wait for a first save. `attachments` is useAttachments' result, `editorEdits` and `fallbackSetBody` are
 * useEditorWrites', `getDropOffset()` is where a drop beside the text goes.
 *
 *   handleFiles(files, pos, opts)    uploads each file with a placeholder at `pos`
 *   handlePasteImages(images, text)  for CodeEditor: the pasted text with a placeholder per image, and `begin()`
 *   waiting                          uploads wait for the first save:
 *   startWaiting(), cancelWaiting()  upload them (the page exists now), or remove their placeholders
 *   isDragging, dragHandlers         a file drag is over the editor pane; the pane's drag event props
 */
export function useEditorUploads({ attachments, isNew, editorEdits, fallbackSetBody, getDropOffset }) {
  const toast = useToast();
  const { uploadFiles, uploadPlaced } = useAttachmentUpload({
    existingNames: (attachments.list || []).map((a) => a.fileName),
    upload: attachments.uploadAttachment,
    updateBody: fallbackSetBody,
    editor: editorEdits,
    toast,
  });
  const [pending, setPending] = useState(null); // { handles: [{ start, cancel }] }
  const handleFiles = useCallback((files, pos, opts) => {
    if (isNew) {
      uploadFiles(files, pos, { ...opts, defer: true }).then((handle) => {
        if (handle) setPending((prev) => ({ handles: [...(prev?.handles || []), handle] }));
      }).catch((err) => console.warn('[editor] could not queue upload', err?.message || err));
      return;
    }
    uploadFiles(files, pos, opts);
  }, [isNew, uploadFiles]);

  // Embedded data: images of a converted paste: placeholders go in with the pasted text, at each image's position.
  // On a new page the uploads wait for the first save, exactly as handleFiles defers them.
  const handlePasteImages = useCallback((images, text) => {
    const placed = uploadPlaced(images, text);
    const begin = isNew
      ? () => setPending((prev) => ({ handles: [...(prev?.handles || []), { start: placed.start, cancel: placed.cancel }] }))
      : () => {
        placed.start().catch((err) => {
          console.warn('[editor] pasted image upload failed', err?.message || err);
          toast.error(`Pasted image upload failed: ${err?.message || err}`);
        });
      };
    return { text: placed.text, begin };
  }, [isNew, uploadPlaced, toast]);

  const startWaiting = async () => {
    setPending(null);
    for (const h of pending.handles) await h.start();
  };
  const cancelWaiting = () => {
    pending.handles.forEach((h) => h.cancel());
    setPending(null);
  };

  const [isDragging, setIsDragging] = useState(false);
  const dragCounterRef = useRef(0);
  const onDragEnter = useCallback((e) => {
    if (!dragCarriesFiles(e.dataTransfer)) return;
    dragCounterRef.current += 1;
    setIsDragging(true);
  }, []);
  const onDragLeave = useCallback((e) => {
    if (!dragCarriesFiles(e.dataTransfer)) return;
    dragCounterRef.current -= 1;
    if (dragCounterRef.current <= 0) {
      dragCounterRef.current = 0;
      setIsDragging(false);
    }
  }, []);
  const onDragOver = useCallback((e) => {
    if (dragCarriesFiles(e.dataTransfer)) e.preventDefault();
  }, []);
  const onDrop = useCallback((e) => {
    dragCounterRef.current = 0;
    setIsDragging(false);
    // A file dropped on the pane's padding (outside CodeMirror's content) is not handled by the editor:
    // cancel the browser's open-the-file default and upload at the caret instead.
    if (!e.defaultPrevented && dragCarriesFiles(e.dataTransfer)) {
      e.preventDefault();
      handleFiles(filesFromDrop(e.dataTransfer), getDropOffset(), { pasted: false });
    }
  }, [handleFiles, getDropOffset]);

  return {
    handleFiles, handlePasteImages, waiting: pending !== null, startWaiting, cancelWaiting,
    isDragging, dragHandlers: { onDragEnter, onDragLeave, onDragOver, onDrop },
  };
}
