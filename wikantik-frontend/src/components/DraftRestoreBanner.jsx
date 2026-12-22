import { useMemo, useState } from 'react';
import ConflictDiff, { MAX_DIFF_CHARS } from './ConflictDiff';
import { lineDiff, diffIsApproximate } from '../utils/lineDiff';
import { formatRelative } from '../utils/datetime';

const plural = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;

/** "2 lines added, 1 line removed" for the draft against the server text, or null when too large to count. */
function diffSummary(serverText, draftText) {
  if (serverText == null) return null;
  const server = serverText.replace(/\r\n/g, '\n');
  const draft = draftText.replace(/\r\n/g, '\n');
  if (server.length > MAX_DIFF_CHARS || draft.length > MAX_DIFF_CHARS) return null;
  if (diffIsApproximate(server, draft)) return null;
  const d = lineDiff(server, draft);
  const added = d.filter((l) => l.type === 'add').length;
  const removed = d.filter((l) => l.type === 'del').length;
  if (!added && !removed) return 'no line differences';
  return [added && `${plural(added, 'line')} added`, removed && `${plural(removed, 'line')} removed`].filter(Boolean).join(', ');
}

/**
 * The local-draft restore offer: how old the draft is, how much differs from the server, and a diff before choosing.
 * `draft` is `{ content, savedAt }`; `serverText` (null while unknown) is the saved page body to compare against.
 * The parent owns the draft: `onRestore`, `onDiscard` (deletes it) and `onDismiss` (hides the notice, keeps it).
 */
export default function DraftRestoreBanner({ draft, serverText, onRestore, onDiscard, onDismiss }) {
  const [showDiff, setShowDiff] = useState(false);
  const server = serverText || '';
  const summary = useMemo(() => diffSummary(serverText, draft.content || ''), [serverText, draft.content]);
  return (
    <div className="draft-restore-banner" role="status" data-testid="draft-restore-banner">
      <span className="draft-restore-text" data-testid="draft-restore-text" title={new Date(draft.savedAt).toLocaleString()}>
        You have unsaved changes from {formatRelative(draft.savedAt)}
        {summary ? ` (${summary} compared with the saved page).` : '.'}
      </span>
      <button type="button" className="draft-btn draft-btn-restore" onClick={onRestore}>Restore</button>
      <button type="button" className="draft-btn" aria-expanded={showDiff} onClick={() => setShowDiff((v) => !v)}>
        {showDiff ? 'Hide differences' : 'View differences'}
      </button>
      <button type="button" className="draft-btn draft-btn-discard" onClick={onDiscard}>Discard</button>
      <button type="button" className="draft-btn-dismiss" aria-label="Dismiss draft notice" onClick={onDismiss}>
        <span aria-hidden="true">×</span>
      </button>
      {showDiff && (
        <div style={{ flexBasis: '100%' }}>
          <ConflictDiff serverText={server} myText={draft.content || ''}
            label="Differences between the saved page and your local draft" />
        </div>
      )}
    </div>
  );
}
