import { formatRelative } from '../utils/datetime';
import { editorsLabel } from './collabMessages';

/*
 * What useCollabJoin offers on the first join of a page: text from elsewhere that differs from the shared draft and is
 * put into it only when the user says so.
 */

/**
 * An offline (this browser's) draft of the page. Ruling P10: replacing the shared text with a stale local copy would
 * silently delete what others wrote since (undo is per author), so it is a restore only while I am `alone` in the
 * session; otherwise text to copy.
 */
export function OfflineDraftBanner({ offer, alone, readOnly, onRestore, onCopy, onDiscard }) {
  return (
    <div className="draft-restore-banner" role="status" data-testid="collab-offline-draft">
      {alone ? (
        <>
          <span className="draft-restore-text">
            You have an offline draft of this page from {formatRelative(offer.savedAt)}. Restore it into
            the shared draft? (Its text only; the frontmatter stays as it is.)
          </span>
          <button type="button" className="draft-btn draft-btn-restore" disabled={readOnly}
            onClick={onRestore}>
            Restore into the shared draft
          </button>
        </>
      ) : (
        <>
          <span className="draft-restore-text">
            You have an offline draft of this page from {formatRelative(offer.savedAt)}. Others are
            editing the shared draft now, so it is not applied: copy what you need from it and paste it in yourself.
          </span>
          <pre className="collab-recovery-text" data-testid="collab-offline-draft-text">{offer.text}</pre>
          <button type="button" className="draft-btn draft-btn-restore" onClick={onCopy}>
            Copy my offline text
          </button>
        </>
      )}
      <button type="button" className="draft-btn draft-btn-discard" onClick={onDiscard}>
        Discard it
      </button>
    </div>
  );
}

/** A restored version (`offer.from`) opened into a session others were already editing. */
export function RestoreOfferBanner({ offer, editorCount, readOnly, onApply, onDismiss }) {
  return (
    <div className="info-banner" role="status" data-testid="collab-restore-offer">
      <span>
        Others are already editing this page. Applying version {offer.from} changes the page for
        all {editorsLabel(editorCount)} (its text only; the frontmatter stays as it is).
      </span>
      <button type="button" className="btn btn-primary btn-sm" disabled={readOnly} onClick={onApply}>
        Apply version {offer.from}
      </button>
      <button type="button" className="btn-link" onClick={onDismiss}>Keep the shared text</button>
    </div>
  );
}
