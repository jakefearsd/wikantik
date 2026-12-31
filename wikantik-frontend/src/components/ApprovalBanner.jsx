import { Link } from 'react-router-dom';
import Icon from './ui/Icon';

// Per state of the `approval` object (DPA-20). A state without an entry (draft, or one this build does not know)
// shows no banner.
const STATES = {
  approved: { words: (v) => `Approved at ${v}.` },
  changed_since_approval: { changed: true, words: (v) => `Changed since it was approved at ${v}.` },
  built: { words: (v) => `Built as approved at ${v}. This text describes what was built.` },
  changed_since_built: {
    changed: true,
    words: (v) => `Changed since it was confirmed as built. It was approved at ${v}.`,
  },
};

/** The date in the reader's own locale, in the short form used for page dates. */
function approvalDate(iso) {
  const date = new Date(iso);
  return Number.isNaN(date.getTime())
    ? iso
    : date.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
}

/** The work item, linked to the work product only for an http(s) address. */
function WorkItem({ item, url }) {
  return /^https?:\/\//i.test(url || '')
    ? <a href={url} target="_blank" rel="noopener noreferrer">{item}</a>
    : <span>{item}</span>;
}

/**
 * The approval state of a page, above its text (DPA-21). Pure function of props. The server sends `by`, `item` and
 * `url` only to a reader who may edit the page, and `changed` only while the approved text is still available; without
 * it there is no diff to offer (DPA-22).
 */
export default function ApprovalBanner({ approval, pageName, currentVersion }) {
  const state = approval && Object.hasOwn(STATES, approval.state) ? STATES[approval.state] : null;
  if (!state) return null;

  const { version, at, by, item, url, changed } = approval;
  const hasDiff = !!state.changed && Array.isArray(changed);
  return (
    <div
      className={`approval-banner${state.changed ? ' approval-banner-changed' : ''}`}
      role="status"
      data-testid="approval-banner"
    >
      <Icon name={state.changed ? 'warning' : 'check'} className="approval-banner-icon" />
      <div className="approval-banner-body">
        <div>{state.words(`version ${version} on ${approvalDate(at)}`)}</div>
        {(by || item) && (
          <div className="approval-banner-details">
            {by && <span>Approved by {by}</span>}
            {item && <span>Work item <WorkItem item={item} url={url} /></span>}
          </div>
        )}
        {hasDiff && (
          <div className="approval-banner-details">
            <Link to={`/diff/${encodeURIComponent(pageName)}?from=${version}&to=${currentVersion}`}>
              Show changes since version {version}
            </Link>
            {changed.length > 0 && <span>Changed requirements: {changed.join(', ')}</span>}
          </div>
        )}
      </div>
    </div>
  );
}
