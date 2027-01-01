import { approvalDecision } from '../utils/approval';

/**
 * The link to the work item where a changed page is decided on, named for the act (DPA-52); nothing when there is no
 * decision to link. The address is the one the approval was recorded with: the wiki calls nothing.
 */
export default function ApprovalDecisionLink({ approval }) {
  const decision = approvalDecision(approval);
  if (!decision) return null;
  return <a href={decision.url} target="_blank" rel="noopener noreferrer">Decide on {decision.item}</a>;
}
