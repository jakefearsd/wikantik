import { useEffect, useRef, useState } from 'react';
import { publishFailureMessage } from './collabMessages';

/**
 * The state of the publish dialog (§8.3, §16 decision 1): the summary is fetched once every local edit has reached the
 * server, then shown. Arguments: the `collab` session, the editor's `syncedVersion` and the shared metadata's `metaSeq`
 * (each null when unknown), and `onError(message)` for a summary that could not be loaded (null clears it).
 *
 *   dialog       { mode: 'publish' | 'view', summary (null while loading), unsynced: display names }, or null (closed)
 *   newerEdits   edits that reached this editor after the summary was taken, text and fields (they are published too:
 *                publish takes the head and the draft's meta)
 *   open(mode)   false when it is already open, was closed meanwhile, or the summary failed;  close()
 */
export function usePublishDialog({ collab, syncedVersion, metaSeq, onError }) {
  const [dialog, setDialog] = useState(null);
  const dialogRef = useRef(null);
  useEffect(() => { dialogRef.current = dialog; });
  const summaryToken = useRef(0);

  const open = async (mode = 'publish') => {
    if (dialogRef.current) return false;
    const token = ++summaryToken.current;
    const pending = { mode, summary: null, unsynced: collab.unsyncedParticipants() };
    dialogRef.current = pending;
    setDialog(pending);
    onError(null);
    const res = await collab.draftSummary();
    if (token !== summaryToken.current) return false;
    if (!res.ok) {
      console.warn('[collab] could not load the draft summary', res.status, res.reason);
      dialogRef.current = null;
      setDialog(null);
      onError(res.reason === 'not-live' ? publishFailureMessage(res) : 'Could not load the changes to publish — try again.');
      return false;
    }
    setDialog((d) => (d ? { ...d, summary: res.summary, unsynced: collab.unsyncedParticipants() } : d));
    return true;
  };
  const close = () => {
    summaryToken.current += 1;
    dialogRef.current = null;
    setDialog(null);
  };

  const newerText = dialog?.summary?.version != null && syncedVersion != null
    ? Math.max(0, syncedVersion - dialog.summary.version) : 0;
  const newerMeta = dialog?.summary?.metaSeq != null && typeof metaSeq === 'number'
    ? Math.max(0, metaSeq - dialog.summary.metaSeq) : 0;
  return { dialog, newerEdits: newerText + newerMeta, open, close };
}
