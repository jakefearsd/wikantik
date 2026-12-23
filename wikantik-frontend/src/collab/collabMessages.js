import { describeMetaEdit } from './useCollabSession';

/** What the editor's toolbar shows for a session that has no joined editor. */
export const COLLAB_STATUS_LABEL = {
  joining: 'Joining…', live: 'Live', reconnecting: 'Reconnecting…', resync: 'Out of sync', frozen: 'Read-only',
  'auth-required': 'Signed out', forbidden: 'Read-only',
};
export const editorsLabel = (n) => `${n} editor${n === 1 ? '' : 's'}`;
/** "for all 3 editors", or "for everyone" when I am alone (a count of one reads oddly). */
export const forEditors = (n) => (n > 1 ? `all ${editorsLabel(n)}` : 'everyone');

export const LEAVE_NOTE = 'Your changes stay in the shared draft until someone publishes or discards them';
export const PURGE_NOTE = 'An administrator removed this shared draft, including its unpublished changes.';

/**
 * Resyncs that keep the shared draft as it was (the server still holds every edit that reached it), so "none of your
 * edits were lost" is true. A rejoin into a new draft or a server that is behind cannot tell a purge, an expiry or a lost
 * update apart, so it gets neutral wording instead.
 */
const DRAFT_KEPT_RESYNCS = new Set(['resync', 'oversize', 'bad-since', 'rejected', 'restart']);
export function resyncNothingUnsyncedNote(reason, purged) {
  if (purged) return PURGE_NOTE.replace('this shared draft', 'the shared draft');
  return DRAFT_KEPT_RESYNCS.has(reason) ? 'None of your edits were lost.' : 'You had no edits waiting to be sent.';
}

/** Whether `w` holds local work the server never got: `{ unsyncedText, metaEdits }`, or null. */
export const hasLocalWork = (w) => !!w && (!!w.unsyncedText || w.metaEdits?.length > 0);
/** Local work the server never got (unsynced text, field edits), as one text to copy. */
export function localWorkText(w) {
  return [w.unsyncedText, ...(w.metaEdits ?? []).map(describeMetaEdit)].filter(Boolean).join('\n');
}

/** Why a publish was refused, for the error banner (a 422 is placed in the violation UI instead). */
export function publishFailureMessage(res) {
  if (res.reason === 'not-live') return 'Not connected to the shared draft — your edits are kept; publish again once it reconnects.';
  if (res.reason === 'publish-in-progress') return 'Someone else is publishing this page — try again in a moment.';
  if (res.reason === 'retries-exhausted') return 'The page kept changing while publishing — try again.';
  if (res.reason === 'guarded') {
    return 'This draft held restricted content from a deleted page; an administrator must publish it.';
  }
  if (res.reason === 'no-create') {
    return 'This page was deleted, and recreating it needs permission to create pages, which you don\u2019t have. Copy your text to keep it.';
  }
  return res.message || 'Publish failed';
}
