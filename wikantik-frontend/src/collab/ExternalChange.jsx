import Modal from '../components/ui/Modal';
import { DiffHtml } from '../components/DiffViewer';

/** "Updated by …": an outside save was merged into the session (see useExternalChange). */
export function ExternalChangeBanner({ change, onViewDiff, onDismiss }) {
  if (!change) return null;
  return (
    <div className="info-banner collab-external-change" role="status" data-testid="collab-external-change">
      <span>Updated by {change.source || 'an outside change'}.</span>
      {Number.isInteger(change.pageVersion) && change.pageVersion > 1 && (
        <button type="button" className="btn btn-ghost btn-sm" onClick={onViewDiff}>View diff</button>
      )}
      <button type="button" className="btn-link" onClick={onDismiss}>Dismiss</button>
    </div>
  );
}

/** The diff of the outside change: `diff` is `{ pageVersion, html, error }` (html null while loading), or null (closed). */
export function ExternalDiffDialog({ diff, onClose }) {
  return (
    <Modal isOpen={!!diff} onClose={onClose} labelledBy="collab-diff-title" testId="collab-diff"
      className="collab-diff-modal">
      <h2 id="collab-diff-title" className="collab-diff-title">
        Outside change: version {diff ? diff.pageVersion - 1 : ''} → {diff?.pageVersion}
      </h2>
      {diff?.error && <div className="error-banner">{diff.error}</div>}
      {diff && !diff.error && diff.html == null && <p className="field-hint">Loading…</p>}
      {diff?.html != null && <DiffHtml html={diff.html} />}
      <div className="modal-actions">
        <button type="button" className="btn btn-secondary" onClick={onClose}>Close</button>
      </div>
    </Modal>
  );
}
