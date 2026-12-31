// Attestations of page text (design approvals): every record with the condition of its page and text, a release
// (withdraws what protects a page, note required) and the deletion of the records of a page that is gone.
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { deleteAttestations, releaseAttestations, useAttestationList } from '../../queries/attestations';
import AdminPage from './AdminPage';
import PageHeader from './PageHeader';
import { AdminTable } from './table';
import '../../styles/admin.css';

const PAGE_SIZE = 50;
const NO_FILTERS = { page: '', kind: '', product: '', orphaned: '', textStatus: '' };
const DESCRIPTION = 'Approvals and confirmations recorded against page text. A release frees a page to be '
  + 'deleted or purged; it removes nothing.';

/** "v3" linking to that version against the current one, when the page is there to have a history. */
function Version({ row }) {
  if (row.version == null) return '—';
  if (!row.pageExists) return `v${row.version}`;
  const to = `/diff/${encodeURIComponent(row.pageName)}?from=${row.version}&to=${row.currentVersion ?? row.version}`;
  return <Link to={to}>v{row.version}</Link>;
}

/** The source URL is the calling product's: it is a link only when it is a web address. */
function Source({ source }) {
  const item = source.item || (source.url ? 'link' : '');
  const linked = /^https?:\/\//i.test(source.url || '');
  return (
    <>
      {source.product}{' '}
      {linked ? <a href={source.url} target="_blank" rel="noreferrer noopener">{item}</a> : item}
    </>
  );
}

const COLUMNS = [
  {
    id: 'pageName',
    label: 'Page',
    render: (r) => (
      <>
        <div>{r.pageName}</div>
        {!r.pageExists && <span className="admin-badge locked">gone</span>}
        <div className="form-hint"><code>{r.canonicalId}</code></div>
      </>
    ),
  },
  {
    id: 'kind',
    label: 'Kind',
    render: (r) => (
      <>
        #{r.id} {r.kind}
        {r.withdraws != null && <div className="form-hint">withdraws #{r.withdraws}</div>}
      </>
    ),
  },
  { id: 'version', label: 'Version', render: (r) => <Version row={r} /> },
  { id: 'textStatus', label: 'Text', render: (r) => r.textStatus || '—' },
  {
    id: 'by',
    label: 'By',
    render: (r) => (
      <>
        <div>{r.by.name}</div>
        {r.by.ref && <div className="form-hint">{r.by.ref}</div>}
        <div className="form-hint">{r.keyOwner}</div>
      </>
    ),
  },
  {
    id: 'at',
    label: 'When',
    render: (r) => (
      <>
        <div className="admin-cell-date">{formatDate(r.at)}</div>
        <div className="form-hint">recorded {formatDate(r.recordedAt)}</div>
      </>
    ),
  },
  { id: 'source', label: 'Source', render: (r) => <Source source={r.source} /> },
  { id: 'note', label: 'Note', render: (r) => r.note || '—' },
  {
    id: 'details',
    label: 'Details',
    render: (r) => (
      <details>
        <summary>more</summary>
        <div className="form-hint">recorded name: {r.slug}</div>
        <div className="form-hint">body hash: {r.bodyHash || '—'}</div>
        <div className="form-hint">idempotency key: {r.idempotencyKey}</div>
        <div className="form-hint">request hash: {r.requestHash}</div>
      </details>
    ),
  },
];

function formatDate(value) {
  return value ? new Date(value).toLocaleString() : '—';
}

/** The release or delete confirmation. A release needs a note; a delete may have one. */
function ActDialog({ act, onClose, onDone }) {
  const release = act.type === 'release';
  const [note, setNote] = useState('');
  const [error, setError] = useState(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const result = release
        ? await releaseAttestations(act.row.canonicalId, note.trim())
        : await deleteAttestations(act.row.canonicalId, note.trim());
      const count = release ? result.released : result.deleted;
      const noun = release ? 'attestation' : 'record';
      await onDone(`${release ? 'Released' : 'Deleted'} ${count} ${noun}${count === 1 ? '' : 's'} of ${act.row.pageName}.`);
    } catch (err) {
      setError(err.message || 'The call failed');
      setBusy(false);
    }
  };

  return (
    <div className="modal-overlay" onClick={onClose}>
      <form className="modal-content admin-modal" role="dialog" aria-modal="true" onSubmit={submit}
        onClick={(e) => e.stopPropagation()}>
        <h3 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
          {release ? 'Release page' : 'Delete records'}
        </h3>
        <p>
          {release
            ? <>Withdraw every attestation of <strong>{act.row.pageName}</strong>. The records stay; the page
              becomes a draft and can be deleted or purged.</>
            : <>Delete every record of the gone page <strong>{act.row.pageName}</strong>. This cannot be undone.</>}
        </p>
        <label>
          Note
          <input type="text" className="admin-search-input" value={note} maxLength={500} style={{ width: '100%' }}
            onChange={(e) => setNote(e.target.value)} />
        </label>
        {error && <div className="error-banner" role="alert">{error}</div>}
        <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
          <button type="button" className="btn btn-ghost" onClick={onClose}>Cancel</button>
          <button type="submit" className="btn btn-primary btn-danger" disabled={busy || (release && !note.trim())}>
            {release ? 'Release' : 'Delete'}
          </button>
        </div>
      </form>
    </div>
  );
}

function Filters({ onApply }) {
  const [draft, setDraft] = useState(NO_FILTERS);
  const field = (key) => ({
    value: draft[key],
    onChange: (e) => setDraft((d) => ({ ...d, [key]: e.target.value })),
    className: 'admin-search-input',
  });
  const submit = (e) => {
    e.preventDefault();
    onApply(draft);
  };
  return (
    <form className="admin-toolbar" onSubmit={submit} style={{ flexWrap: 'wrap', gap: 'var(--space-sm)' }}>
      <label>Page <input type="text" placeholder="Name or canonical id" {...field('page')} /></label>
      <label>
        Kind{' '}
        <select {...field('kind')}>
          <option value="">Any</option>
          <option value="approved">approved</option>
          <option value="built">built</option>
          <option value="withdrawn">withdrawn</option>
        </select>
      </label>
      <label>Product <input type="text" {...field('product')} /></label>
      <label>
        Page is gone{' '}
        <select {...field('orphaned')}>
          <option value="">Any</option>
          <option value="true">Yes</option>
          <option value="false">No</option>
        </select>
      </label>
      <label>
        Text status{' '}
        <select {...field('textStatus')}>
          <option value="">Any</option>
          <option value="present">present</option>
          <option value="missing">missing</option>
          <option value="differs">differs</option>
        </select>
      </label>
      <button type="submit" className="btn btn-ghost">Filter</button>
    </form>
  );
}

export default function AdminAttestationsPage() {
  const [query, setQuery] = useState({ filters: NO_FILTERS, offset: 0 });
  const [act, setAct] = useState(null); // { type: 'release' | 'delete', row }
  const [notice, setNotice] = useState(null);
  const { data, loading, error, reload } = useAttestationList(query.filters, PAGE_SIZE, query.offset);

  const done = async (message) => {
    setAct(null);
    setNotice(message);
    await reload();
  };

  const rowAction = (row) => {
    if (!row.pageExists) {
      return [{
        id: 'delete', label: 'Delete records', variant: 'danger', onClick: () => setAct({ type: 'delete', row }),
      }];
    }
    if (row.kind === 'withdrawn') return [];
    return [{ id: 'release', label: 'Release page', onClick: () => setAct({ type: 'release', row }) }];
  };

  if (data?.off) {
    return (
      <div className="admin-users page-enter">
        <PageHeader title="Attestations" description={DESCRIPTION} />
        <p>Attestations are switched off on this wiki (<code>wikantik.attestation.enabled</code>).</p>
      </div>
    );
  }

  const rows = data?.attestations ?? [];
  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading attestations…">
      <PageHeader title="Attestations" description={DESCRIPTION} />
      {notice && <div role="status" className="admin-toolbar">{notice}</div>}
      <Filters onApply={(filters) => setQuery({ filters, offset: 0 })} />
      <AdminTable
        rows={rows}
        getRowKey={(r) => String(r.id)}
        columns={COLUMNS}
        rowAction={rowAction}
        emptyMessage="No attestations found"
      />
      <div className="admin-toolbar" style={{ gap: 'var(--space-sm)' }}>
        <button type="button" className="btn btn-ghost" disabled={query.offset === 0}
          onClick={() => setQuery((q) => ({ ...q, offset: Math.max(0, q.offset - PAGE_SIZE) }))}>
          Previous
        </button>
        <button type="button" className="btn btn-ghost" disabled={!data?.hasMore}
          onClick={() => setQuery((q) => ({ ...q, offset: q.offset + PAGE_SIZE }))}>
          Next
        </button>
      </div>
      {act && <ActDialog act={act} onClose={() => setAct(null)} onDone={done} />}
    </AdminPage>
  );
}
