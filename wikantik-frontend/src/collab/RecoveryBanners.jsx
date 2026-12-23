import { describeMetaEdit } from './useCollabSession';
import { PURGE_NOTE, hasLocalWork, localWorkText, resyncNothingUnsyncedNote } from './collabMessages';

/*
 * The banners that hand local work back to its author when it could not reach the shared draft: shown as text to copy,
 * never applied by guess and never dropped. `onCopy(text)` puts the text on the clipboard.
 */

/** Inserts queued while the editor was out of sync whose place in the remounted document is ambiguous. */
export function UnplacedInsertsBanner({ texts, onCopy, onDismiss }) {
  if (texts.length === 0) return null;
  return (
    <div className="warning-banner" role="alert" data-testid="collab-insert-recovery">
      <strong>Text added while your editor was out of sync could not be placed.</strong>{' '}
      <span>The text around it now appears more than once, so it was not inserted. Copy it and paste it where it belongs:</span>
      <pre className="collab-recovery-text">{texts.join('\n')}</pre>
      <button type="button" className="btn btn-ghost btn-sm" onClick={() => onCopy(texts.join('\n'))}>Copy</button>
      <button type="button" className="btn btn-ghost btn-sm" onClick={onDismiss}>Dismiss</button>
    </div>
  );
}

/**
 * The session lost its place (`resync`: `{ unsyncedText, reason }`). While the editor is still `stopped` it offers to
 * go on editing (a restart); after a rejoin it is only a notice.
 */
export function ResyncBanner({ resync, purged, stopped, onCopy, onRestart, onDismiss }) {
  if (!resync) return null;
  return (
    <div className="warning-banner" role="alert" data-testid="collab-recovery">
      <strong>Your editor lost its place in the shared draft.</strong>{' '}
      {resync.unsyncedText ? (
        <>
          <span>These edits of yours did not reach it. Copy them, then paste them back where they belong:</span>
          <pre className="collab-recovery-text" data-testid="collab-recovery-text">{resync.unsyncedText}</pre>
          <button type="button" className="btn btn-ghost btn-sm" onClick={() => onCopy(resync.unsyncedText)}>Copy my text</button>
        </>
      ) : <span>{resyncNothingUnsyncedNote(resync.reason, purged)}</span>}
      {stopped
        ? <button type="button" className="btn btn-primary btn-sm" onClick={onRestart}>Continue editing</button>
        : <button type="button" className="btn btn-ghost btn-sm" onClick={onDismiss}>Dismiss</button>}
    </div>
  );
}

/** Local work (`{ unsyncedText, metaEdits }`, or null) that recreating a deleted page cannot carry. */
export function RecreateRecoveryBanner({ work, onCopy, onDismiss }) {
  if (!work) return null;
  return (
    <div className="warning-banner" role="alert" data-testid="collab-recreate-recovery">
      <strong>These edits of yours never reached the shared draft, so recreating the page will not include them.</strong>
      {work.unsyncedText && <pre className="collab-recovery-text">{work.unsyncedText}</pre>}
      {work.metaEdits.length > 0 && (
        <ul className="collab-recovery-meta-list">
          {work.metaEdits.map((e, i) => <li key={i}>{describeMetaEdit(e)}</li>)}
        </ul>
      )}
      <button type="button" className="btn btn-ghost btn-sm" onClick={() => onCopy(localWorkText(work))}>Copy my text</button>
      <button type="button" className="btn btn-ghost btn-sm" onClick={onDismiss}>Dismiss</button>
    </div>
  );
}

/** The joined editor was told it may no longer edit, or the draft was `purged`; `work` is what had not reached it. */
export function EvictedBanner({ purged, work, onCopy }) {
  return (
    <div className="warning-banner" role="alert" data-testid="collab-evicted">
      <span>
        {purged
          ? `${PURGE_NOTE} The editor is read-only.`
          : 'You no longer have permission to edit this page, so the editor is read-only.'}
        {/* a purge deleted the synced, unpublished edits too: never "none were lost" for it */}
        {hasLocalWork(work)
          ? (purged
            ? ' Your edits below had not reached the draft before it was removed — copy them if you need them.'
            : ' Your edits that had not reached the shared draft were not saved — copy it if you need it.')
          : (purged ? '' : ' None of your edits were lost.')}
      </span>
      {hasLocalWork(work) && (
        <>
          <pre className="collab-recovery-text" data-testid="collab-evicted-text">{localWorkText(work)}</pre>
          <button type="button" className="btn btn-ghost btn-sm" onClick={() => onCopy(localWorkText(work))}>Copy</button>
        </>
      )}
    </div>
  );
}

/** Field edits carried over a rejoin (`meta.carried`): applied one by one, on request. `meta` may be null. */
export function CarriedFieldsBanner({ meta, readOnly, onCopy }) {
  if (!(meta?.carried.length > 0)) return null;
  return (
    <div className="warning-banner" role="alert" data-testid="collab-recovery-meta">
      <strong>Your unsaved field changes did not reach the shared draft.</strong>{' '}
      <span>They are not applied automatically, because the fields may have changed since. Apply the ones you still want:</span>
      <ul className="collab-recovery-meta-list">
        {meta.carried.map((e, i) => (
          <li key={i}>
            <code>{describeMetaEdit(e)}</code>{' '}
            <button type="button" className="btn btn-ghost btn-sm" disabled={readOnly}
              onClick={() => meta.applyCarried(e)}>Apply</button>
          </li>
        ))}
      </ul>
      <button type="button" className="btn btn-ghost btn-sm"
        onClick={() => onCopy(meta.carried.map(describeMetaEdit).join('\n'))}>Copy</button>
      <button type="button" className="btn-link" onClick={meta.dismissCarried}>Discard them</button>
    </div>
  );
}
