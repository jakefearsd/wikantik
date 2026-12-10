import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useMarkAllMentionsRead, useMarkMentionRead, useMyMentions } from '../queries/mentions';
import { useToast } from '../hooks/useToast';
import { useDocumentTitle } from '../hooks/useDocumentTitle';
import { formatRelative } from '../utils/datetime';
import { flattenMentions } from '../utils/mentionTokens';
import EmptyState from './ui/EmptyState';
import Icon from './ui/Icon';
import Badge from './ui/Badge';

export default function MentionsPage() {
  const [status, setStatus] = useState('unread');
  const query = useMyMentions(status);
  const markRead = useMarkMentionRead();
  const markAllRead = useMarkAllMentionsRead();
  const toast = useToast();
  useDocumentTitle('My mentions');

  // Today's states: loading while any fetch runs (first load, a filter change, the reload after a write); an error
  // shows no rows. A failed write restores the rows (the mutation rolls back) and toasts.
  const loading = query.isFetching;
  const error = query.isError ? (query.error?.message || String(query.error)) : null;
  const items = query.isError ? [] : query.data?.mentions || [];

  const markOne = (id) => markRead.mutateAsync(id).catch((err) => {
    console.warn('Failed to mark mention as read', err);
    toast.error('Failed to mark mention as read');
  });

  const markAll = () => markAllRead.mutateAsync().catch((err) => {
    console.warn('Failed to mark all mentions as read', err);
    toast.error('Failed to mark all mentions as read');
  });

  return (
    <div className="mentions-page page-enter">
      <header className="mentions-page-header">
        <h1>My mentions</h1>
        <div className="mentions-page-controls">
          <div className="mentions-filter" role="tablist">
            <button
              type="button"
              role="tab"
              aria-selected={status === 'unread'}
              className={status === 'unread' ? 'mentions-filter-tab active' : 'mentions-filter-tab'}
              onClick={() => setStatus('unread')}
            >
              Unread
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={status === 'all'}
              className={status === 'all' ? 'mentions-filter-tab active' : 'mentions-filter-tab'}
              onClick={() => setStatus('all')}
            >
              All
            </button>
          </div>
          <button type="button" className="mentions-mark-all" onClick={markAll}>Mark all read</button>
        </div>
      </header>
      {loading && <p className="mentions-empty">Loading…</p>}
      {error && <p className="mentions-error">Failed to load: {error}</p>}
      {!loading && !error && items.length === 0 && (
        <EmptyState
          icon={<Icon name="comment" />}
          message="No mentions yet."
        />
      )}
      <ul className="mentions-list">
        {items.map((m, i) => (
          <li
            key={m.id}
            className={`mentions-item stagger-in ${m.readAt ? 'read' : 'unread'} ${m.isOwnerMention ? 'owner' : ''}`}
            style={{ animationDelay: i < 10 ? `${i * 40}ms` : '400ms' }}
          >
            <div className="mentions-item-meta">
              <span className="mentions-item-author">{m.mentionedBy}</span>
              {m.viaAgent && <Badge variant="default" className="comment-agent-badge" title="Posted by an agent">agent</Badge>}
              <span className="mentions-item-context">
                on <Link
                  to={`/wiki/${encodeURIComponent(m.pageName)}?thread=${encodeURIComponent(m.threadId)}&comment=${encodeURIComponent(m.commentId)}`}
                >{m.pageName}</Link>
              </span>
              {m.isOwnerMention && <span className="mentions-item-owner-tag">(your page)</span>}
              <span className="mentions-item-when">{formatRelative(m.mentionedAt)}</span>
              {!m.readAt && (
                <button
                  type="button"
                  className="mentions-item-dismiss"
                  title="Mark read"
                  aria-label="Mark read"
                  onClick={() => markOne(m.id)}
                >✕</button>
              )}
            </div>
            {m.snippet ? (
              <div className="mentions-item-snippet">&quot;{flattenMentions(m.snippet)}&quot;</div>
            ) : (
              // The server omits the snippet when the viewer can no longer see the page.
              <div className="mentions-item-snippet">
                You can no longer view this comment.
              </div>
            )}
          </li>
        ))}
      </ul>
    </div>
  );
}

