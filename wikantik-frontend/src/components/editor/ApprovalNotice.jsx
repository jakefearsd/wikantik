import { Link } from 'react-router-dom';
import Icon from '../ui/Icon';
import ApprovalDecisionLink from '../ApprovalDecisionLink';
import { approvalWords, approvalDiffPath } from '../../utils/approval';

/**
 * What saving does to an approved page, above the editor's fields and text (DPA-50), and on a changed page the link to
 * its decision (DPA-51, DPA-52). Pure function of props, so typing never changes it.
 */
export default function ApprovalNotice({ approval, pageName, currentVersion }) {
  const words = approvalWords(approval);
  if (!words) return null;

  const diffPath = approvalDiffPath(pageName, approval, currentVersion);
  return (
    <div className={`approval-banner${words.changed ? ' approval-banner-changed' : ''}`} role="note"
      data-testid="editor-approval-notice">
      <Icon name={words.changed ? 'warning' : 'check'} className="approval-banner-icon" />
      <div className="approval-banner-body">
        <div className="approval-banner-details">
          <span>{words.notice(approval.version)}</span>
          {diffPath && <Link to={diffPath}>{words.compare(approval.version)}</Link>}
          <ApprovalDecisionLink approval={approval} />
        </div>
        <div>A change note is optional, and it is what the approver reads first.</div>
      </div>
    </div>
  );
}
