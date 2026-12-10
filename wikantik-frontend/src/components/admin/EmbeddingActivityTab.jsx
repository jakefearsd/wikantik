import { useState } from 'react';
import { api } from '../../api/client';
import { useAdminResource } from '../../queries/admin';

const FAST_POLL_MS = 2000;
const SLOW_POLL_MS = 10000;

const SUBSYSTEM_LABELS = {
  EMBEDDING: 'embedding',
};

const SUBSYSTEM_BADGE_CLASS = {
  EMBEDDING: 'embedding-activity-badge-embedding',
};

// Filter chip options: { value, label }. 'all' matches everything.
const STATUS_FILTERS = [
  { value: 'all', label: 'All' },
  { value: 'OK', label: 'OK' },
  { value: 'ERROR', label: 'Error' },
  { value: 'IN_FLIGHT', label: 'In-flight' },
];

function fmtTime(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleTimeString();
}

function fmtDuration(ms, status) {
  if (status === 'IN_FLIGHT') return '…';
  if (ms == null || ms < 0) return '—';
  return `${ms.toLocaleString()}ms`;
}

export default function EmbeddingActivityTab() {
  const [expanded, setExpanded] = useState(null);
  const [statusFilter, setStatusFilter] = useState('all');

  // Fast while a call is in flight, slow otherwise; an error replaces the tab until the next poll succeeds.
  const { data: snapshot, error } = useAdminResource(
    ['admin', 'embeddings', 'activity'],
    async () => (await api.admin.embeddings.getEmbeddingActivity({ limit: 200 })) || {},
    { refetchInterval: (query) => ((query.state.data?.inFlight || 0) > 0 ? FAST_POLL_MS : SLOW_POLL_MS) },
  );

  if (error !== null) {
    return (
      <div className="admin-message error" role="alert">
        {error || 'Failed to load Embedding activity'}
      </div>
    );
  }
  if (!snapshot) return <div className="admin-loading">Loading Embedding activity…</div>;

  if (!snapshot.enabled) {
    return (
      <div className="admin-message warning" role="status">
        Embedding activity recording is disabled. Set{' '}
        <code>wikantik.embedding_activity.enabled = true</code> to enable it.
      </div>
    );
  }

  const calls = snapshot.calls || [];
  const errorCount = calls.filter((c) => c.status === 'ERROR').length;

  // Client-side filtering of the already-fetched list. 'all' matches everything.
  const filtered = calls.filter(
    (c) => statusFilter === 'all' || c.status === statusFilter,
  );
  const filterActive = statusFilter !== 'all';

  return (
    <div>
      <div className="admin-section-header">
        <strong>{snapshot.inFlight || 0} in-flight</strong>
        {' · '}
        {calls.length} calls in the last {snapshot.windowMinutes} min
        {' · '}
        {errorCount} error{errorCount === 1 ? '' : 's'}
      </div>

      <div className="embedding-activity-filter-bar">
        <FilterChipGroup
          label="Status"
          options={STATUS_FILTERS}
          selected={statusFilter}
          onSelect={setStatusFilter}
        />
      </div>

      {filtered.length === 0 ? (
        <div className="admin-empty">
          {filterActive
            ? 'No embedding calls match the current filter.'
            : 'No embedding calls recorded in the current window.'}
        </div>
      ) : (
        <table className="admin-table">
          <thead>
            <tr>
              <th>Time</th>
              <th>Subsystem</th>
              <th>Model</th>
              <th>Op</th>
              <th>Duration</th>
              <th>Status</th>
            </tr>
          </thead>
          <tbody>
            {filtered.map((c) => (
              <ActivityRow
                key={c.seq}
                call={c}
                expanded={expanded === c.seq}
                onToggle={() => setExpanded(expanded === c.seq ? null : c.seq)}
              />
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}

function FilterChipGroup({ label, options, selected, onSelect }) {
  return (
    <div className="embedding-activity-filter-group">
      <span className="embedding-activity-filter-label">{label}</span>
      {options.map((opt) => (
        <button
          key={opt.value}
          type="button"
          className={`embedding-activity-chip${selected === opt.value ? ' embedding-activity-chip-active' : ''}`}
          aria-pressed={selected === opt.value}
          onClick={() => onSelect(opt.value)}
        >
          {opt.label}
        </button>
      ))}
    </div>
  );
}

function ActivityRow({ call, expanded, onToggle }) {
  const rowClass =
    call.status === 'ERROR'
      ? 'row-error'
      : call.status === 'IN_FLIGHT'
        ? 'row-inflight'
        : '';
  return (
    <>
      <tr className={rowClass} onClick={onToggle} style={{ cursor: 'pointer' }}>
        <td>{fmtTime(call.startedAt)}</td>
        <td>
          <span
            className={`embedding-activity-badge ${
              SUBSYSTEM_BADGE_CLASS[call.subsystem] || ''
            }`}
          >
            {SUBSYSTEM_LABELS[call.subsystem] || call.subsystem}
          </span>
        </td>
        <td>{call.model}</td>
        <td>{call.operation}</td>
        <td>{fmtDuration(call.durationMs, call.status)}</td>
        <td>
          {call.status}
          {call.status === 'ERROR' && call.errorMessage && (
            <span className="row-error-message"> — {call.errorMessage}</span>
          )}
        </td>
      </tr>
      {expanded && (
        <tr className="row-detail">
          <td colSpan={6}>
            <div>
              <strong>Prompt:</strong> {call.promptPreview || '—'}
            </div>
            <div>
              <strong>Response:</strong> {call.responsePreview || '—'}
            </div>
            {call.errorMessage && (
              <div>
                <strong>Error:</strong> {call.errorMessage}
              </div>
            )}
          </td>
        </tr>
      )}
    </>
  );
}
