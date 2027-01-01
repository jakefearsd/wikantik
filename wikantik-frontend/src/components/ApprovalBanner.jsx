import { Link } from 'react-router-dom';
import Icon from './ui/Icon';
import { approvalWords, approvalDiffPath } from '../utils/approval';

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
 * `url` only to a reader who may edit the page.
 */
export default function ApprovalBanner({ approval, pageName, currentVersion }) {
  const state = approvalWords(approval);
  if (!state) return null;

  const { version, at, by, item, url, changed } = approval;
  const diffPath = approvalDiffPath(pageName, approval, currentVersion);
  return (
    <div
      className={`approval-banner${state.changed ? ' approval-banner-changed' : ''}`}
      role="status"
      data-testid="approval-banner"
    >
      <Icon name={state.changed ? 'warning' : 'check'} className="approval-banner-icon" />
      <div className="approval-banner-body">
        <div>{state.banner(`version ${version} on ${approvalDate(at)}`)}</div>
        {(by || item) && (
          <div className="approval-banner-details">
            {by && <span>Approved by {by}</span>}
            {item && <span>Work item <WorkItem item={item} url={url} /></span>}
          </div>
        )}
        {diffPath && (
          <div className="approval-banner-details">
            <Link to={diffPath}>
              Show changes since version {version}
            </Link>
            {changed.length > 0 && <span>Changed requirements: {changed.join(', ')}</span>}
          </div>
        )}
      </div>
    </div>
  );
}
