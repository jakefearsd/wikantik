import Modal from '../ui/Modal';
import ConflictDiff, { serverVersionLine } from '../ConflictDiff';
import { reconstructContent } from '../../utils/frontmatterUtils';

/**
 * A single-author save met a newer version on the server: what differs, and the three ways on. `conflict` is the
 * server's page (`{ serverMetadata, serverBody, serverVersion, serverAuthor, serverModified }`) or null (closed);
 * `myText` is the full text of the editor. While `saving` the dialog stays open.
 */
export default function ConflictDialog({ conflict, myText, saving, onClose, onOverwrite, onDiscard, onCopyAndLoad }) {
  return (
    <Modal isOpen={!!conflict} onClose={() => { if (!saving) onClose(); }} labelledBy="conflict-title" testId="conflict-dialog"
      className="admin-modal">
      {conflict && (
        <>
          <h3 id="conflict-title" style={{
            fontFamily: 'var(--font-display)',
            fontSize: '1.25rem',
            fontWeight: 600,
            marginBottom: 'var(--space-md)',
          }}>
            Version Conflict
          </h3>
          <p style={{
            fontFamily: 'var(--font-ui)',
            fontSize: '0.9rem',
            color: 'var(--text-secondary)',
            lineHeight: 1.6,
            marginBottom: 'var(--space-md)',
          }}>
            Someone else edited this page while you were working. Choose how to proceed:
          </p>
          <p className="field-hint" data-testid="conflict-server-version">
            Server: {serverVersionLine(conflict)}. Removed lines (-) exist only on the server; added lines (+) only in your text.
          </p>
          <ConflictDiff serverText={reconstructContent(conflict.serverMetadata, conflict.serverBody)} myText={myText} />
          <div className="modal-actions" style={{ flexDirection: 'column', alignItems: 'stretch' }}>
            <button className="btn btn-primary" onClick={onOverwrite} disabled={saving}>
              {saving ? 'Saving...' : 'Overwrite with my version'}
            </button>
            <button className="btn btn-ghost" onClick={onDiscard}>
              Discard my changes (load server version)
            </button>
            <button className="btn btn-ghost" onClick={onCopyAndLoad}>
              Copy my text to clipboard, then load server version
            </button>
          </div>
        </>
      )}
    </Modal>
  );
}
