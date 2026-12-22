import { useRef, useState } from 'react';
import { fetchMentionableUsers } from '../queries/comments';
import { useMentionPicker } from '../hooks/useMentionPicker';
import MentionPicker from './MentionPicker';
import CommentBody from './CommentBody';
import EmptyState from './ui/EmptyState';
import Icon from './ui/Icon';
import Badge from './ui/Badge';

function ThreadCard({
  thread, detached, canModerate, canMention, focusedThreadId, mentionNames, currentUserId,
  onReply, onResolve, onReopen, onDeleteThread, onFocusThread,
}) {
  const [reply, setReply] = useState('');
  const [confirmingDelete, setConfirmingDelete] = useState(false);
  const replyRef = useRef(null);
  const isFocused = thread.id === focusedThreadId;
  // Match the composer's auto-grow behaviour: set the textarea's height to its
  // scrollHeight on every change so the input expands with the user's text and
  // wraps within the drawer's width. Capped with internal scroll via CSS.
  const growReply = (el) => { el.style.height = 'auto'; el.style.height = el.scrollHeight + 'px'; };
  const submitReply = () => {
    if (!reply.trim()) return;
    onReply(thread.id, reply.trim());
    setReply('');
    if (replyRef.current) replyRef.current.style.height = 'auto';
  };
  // @-mention picker against the reply textarea. Mirrors the composer's wiring
  // in PageView — the hook handles debounce + caret tracking; we just feed the
  // existing textarea handlers and render the dumb popover.
  const picker = useMentionPicker({
    textareaRef: replyRef,
    fetchCandidates: async (q) => {
      // The directory is for signed-in users only (the server answers 401 to anonymous callers).
      if (!canMention) return [];
      return fetchMentionableUsers(q);
    },
  });
  const acceptCandidate = (candidate) => {
    const { replacement, selectionStart } = picker.accept(candidate);
    setReply(replacement);
    setTimeout(() => {
      const ta = replyRef.current;
      if (!ta) return;
      ta.setSelectionRange(selectionStart, selectionStart);
      growReply(ta);
      ta.focus();
    }, 0);
  };
  // In-app two-step delete (no native confirm dialog): the first click reveals
  // the confirm row; the second click commits. Cancel reverts.
  const deleteButton = canModerate && (
    <button
      type="button"
      className="comment-thread-delete"
      title="Delete thread"
      onClick={() => setConfirmingDelete(true)}
    >
      🗑 Delete
    </button>
  );
  return (
    <div className={`comment-thread${isFocused ? ' focused' : ''}`} onClick={() => onFocusThread(thread.id)}>
      <div className="comment-thread-anchor">“{thread.anchor?.exact}”</div>
      {thread.status === 'dismissed' && (
        <Badge variant="warning" className="comment-dismissed-badge" title="An agent dismissed this thread; its last comment gives the reason">
          Dismissed by agent
        </Badge>
      )}
      {thread.comments.map((c) => {
        // `author` is a display name; `authorId` is the opaque uid the viewer's own
        // `user.userId` is compared with. Anonymous viewers have no id, so nothing is "mine".
        const mine = !!currentUserId && c.authorId === currentUserId;
        return (
          <div key={c.id} className={`comment-item${mine ? ' mine' : ''}`}>
            <span className="comment-author">{c.author}</span>
            {c.viaAgent && <Badge variant="default" className="comment-agent-badge" title="Posted by an agent">agent</Badge>}
            {mine && <span className="comment-author-you">(you)</span>}
            <CommentBody body={c.body} mentionNames={mentionNames} />
          </div>
        );
      })}
      {confirmingDelete ? (
        <div className="comment-thread-confirm" onClick={(e) => e.stopPropagation()}>
          <span className="comment-thread-confirm-text">Delete this thread permanently?</span>
          <button
            type="button"
            className="comment-thread-confirm-cancel"
            onClick={() => setConfirmingDelete(false)}
          >
            Cancel
          </button>
          <button
            type="button"
            className="comment-thread-confirm-yes"
            onClick={() => { setConfirmingDelete(false); onDeleteThread(thread.id); }}
          >
            Delete
          </button>
        </div>
      ) : thread.status === 'open' && !detached ? (
        <div
          className="comment-reply-block"
          onClick={(e) => e.stopPropagation()}
        >
          <textarea
            ref={replyRef}
            className="comment-reply-input"
            placeholder="Reply…"
            value={reply}
            rows={1}
            onChange={(e) => { setReply(e.target.value); growReply(e.target); picker.onChange(e); }}
            onKeyDown={(e) => {
              if (picker.onKeyDown(e)) {
                if (e.key === 'Enter' || e.key === 'Tab') {
                  const sel = picker.candidates[picker.selectedIndex];
                  if (sel) acceptCandidate(sel);
                }
                return;
              }
              if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') { e.preventDefault(); submitReply(); }
            }}
          />
          <div className="comment-reply-actions">
            <button onClick={submitReply}>Reply</button>
            <button onClick={() => onResolve(thread.id)}>Resolve</button>
            {deleteButton}
          </div>
          <MentionPicker
            open={picker.open}
            candidates={picker.candidates}
            selectedIndex={picker.selectedIndex}
            onSelect={acceptCandidate}
            anchorPos={picker.anchorPos}
          />
        </div>
      ) : (
        <div className="comment-reply-row" onClick={(e) => e.stopPropagation()}>
          {(thread.status === 'resolved' || thread.status === 'dismissed') && (
            <button onClick={() => onReopen(thread.id)}>Reopen</button>
          )}
          {deleteButton}
        </div>
      )}
    </div>
  );
}

/**
 * Side drawer of reader comment threads, filtered by `statusFilter` ('open' | 'resolved' | 'dismissed' | 'all').
 * It owns no data: `threads`, the filter and the focused thread come from the page view, which also handles the
 * callbacks (`onReply(threadId, text)`, `onResolve/onReopen/onDeleteThread/onFocusThread(threadId)`).
 * `detachedIds` lists threads whose anchor text is no longer on the page; they are shown apart and cannot be
 * replied to. `canMention` enables the @-picker (directory is signed-in only); `currentUserId` marks own comments.
 */
export default function CommentsDrawer({
  open, threads, detachedIds = [], statusFilter, canModerate = false,
  canMention = false, focusedThreadId = null, mentionNames = {}, currentUserId = null,
  onStatusFilter, onReply, onResolve, onReopen, onDeleteThread = () => {},
  onFocusThread, onClose,
}) {
  if (!open) return null;
  const isDetached = (id) => detachedIds.includes(id);
  const visible = threads.filter((t) => {
    if (statusFilter === 'open') return t.status === 'open';
    if (statusFilter === 'resolved') return t.status === 'resolved';
    if (statusFilter === 'dismissed') return t.status === 'dismissed';
    return true;
  });
  const attached = visible.filter((t) => !isDetached(t.id));
  const detached = visible.filter((t) => isDetached(t.id));
  const cardProps = {
    canModerate, canMention, focusedThreadId, mentionNames, currentUserId,
    onReply, onResolve, onReopen, onDeleteThread, onFocusThread,
  };

  return (
    <aside className="comments-drawer">
      <div className="comments-drawer-header">
        <span>Comments</span>
        <select value={statusFilter} onChange={(e) => onStatusFilter(e.target.value)}>
          <option value="open">Open</option>
          <option value="resolved">Resolved</option>
          <option value="dismissed">Dismissed</option>
          <option value="all">All</option>
        </select>
        <button aria-label="Close comments" onClick={onClose}>✕</button>
      </div>
      <div className="comments-drawer-body">
        {attached.map((t) => (
          <ThreadCard key={t.id} thread={t} detached={false} {...cardProps} />
        ))}
        {detached.length > 0 && (
          <div className="comments-detached">
            <div className="comments-detached-label">Detached</div>
            {detached.map((t) => (
              <ThreadCard key={t.id} thread={t} detached {...cardProps} />
            ))}
          </div>
        )}
        {visible.length === 0 && (
          <EmptyState
            icon={<Icon name="comment" />}
            message="No comments yet."
          />
        )}
      </div>
    </aside>
  );
}
