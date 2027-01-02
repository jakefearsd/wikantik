import { isDesignOn } from '../../tools/designOn';
import ApiKeysScreen from '../../tools/admin/ApiKeysScreen';
import { PAGE_TYPE_HINT, PAGE_TYPE_OPTIONS, SCOPE_OPTIONS, SUBJECT_HINT, useApiKeyAdmin, useApiKeyForm } from './useApiKeyAdmin';
import AdminPage from './AdminPage';
import PageHeader from './PageHeader';
import { AdminTable } from './table';
import RevealedTokenModal from '../apikeys/RevealedTokenModal';
import '../../styles/admin.css';

const BULK_ACTIONS = [
  {
    id: 'revoke',
    label: 'Revoke',
    variant: 'danger',
    confirm: {
      title: 'Revoke API Keys',
      body: (selected) => (
        <p>
          Revoke {selected.length} key{selected.length !== 1 ? 's' : ''}?
          Any client using {selected.length === 1 ? 'this token' : 'these tokens'} will
          start receiving HTTP 403.
        </p>
      ),
      confirmLabel: 'Revoke Keys',
    },
  },
];

const COLUMNS = [
  { id: 'principalLogin', label: 'Principal', sortable: true },
  {
    id: 'label',
    label: 'Label',
    render: (k) => (
      <>{k.label || '—'}</>
    ),
  },
  {
    id: 'scope',
    label: 'Scope',
    render: (k) => (
      <>
        <code>{k.scope}</code>
        {k.legacyScope && <span className="form-hint" title="Stored under the old name 'mcp'. Mint a replacement and revoke this key."> legacy 'mcp'</span>}
        {k.pageType && <span className="form-hint"> {k.pageType} pages only</span>}
      </>
    ),
  },
  {
    id: 'fingerprint',
    label: 'Fingerprint',
    render: (k) => (k.kind === 'service'
      ? <span title={`Subject ${k.subject}`}>Access token</span>
      : <code title="SHA-256 prefix">{k.fingerprint}…</code>),
  },
  {
    id: 'createdAt',
    label: 'Created',
    render: (k) => <span className="admin-cell-date">{formatDate(k.createdAt)}</span>,
    sortable: true,
  },
  {
    id: 'lastUsedAt',
    label: 'Last Used',
    render: (k) => <span className="admin-cell-date">{formatDate(k.lastUsedAt)}</span>,
    sortable: true,
  },
  {
    id: 'active',
    label: 'Status',
    render: (k) => (
      <span className={`admin-badge ${k.active ? 'active' : 'locked'}`}>
        {k.active ? 'Active' : 'Revoked'}
      </span>
    ),
  },
];

export default function AdminApiKeysPage() {
  return isDesignOn() ? <ApiKeysScreen /> : <WikiApiKeysPage />;
}

/** Admin view of every API key (issue for any principal, revoke singly or in bulk), in the wiki's own look. */
function WikiApiKeysPage() {
  const {
    loading, error, visible, showRevoked, setShowRevoked, handleGenerate, handleRevoke, handleBulkAction, rowAction,
    modalOpen, setModalOpen, revealed, setRevealed, confirmRevoke, setConfirmRevoke, revokeError,
  } = useApiKeyAdmin();

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading API keys…">
      <PageHeader
        title="API Keys"
        description="Issue and revoke programmatic access keys."
        actions={
          <button
            className="btn btn-primary"
            onClick={() => setModalOpen(true)}
          >
            + Generate Key
          </button>
        }
      />

      <div className="admin-toolbar">
        <label style={{ display: 'inline-flex', alignItems: 'center', gap: '6px' }}>
          <input
            type="checkbox"
            checked={showRevoked}
            onChange={(e) => setShowRevoked(e.target.checked)}
            aria-label="Show revoked"
          />
          Show revoked
        </label>
      </div>

      <AdminTable
        rows={visible}
        getRowKey={(k) => String(k.id)}
        columns={COLUMNS}
        selectable
        bulkActions={BULK_ACTIONS}
        onBulkAction={handleBulkAction}
        emptyMessage="No API keys found"
        rowAction={rowAction}
        kind="key"
        searchable={{ placeholder: 'Filter keys…' }}
        initialSort={{ columnId: 'createdAt', direction: 'desc' }}
      />

      <ApiKeyFormModal
        isOpen={modalOpen}
        onClose={() => setModalOpen(false)}
        onSave={handleGenerate}
      />

      {revealed && (
        <RevealedTokenModal
          token={revealed.token}
          record={revealed.record}
          onClose={() => setRevealed(null)}
        />
      )}

      {confirmRevoke && (
        <div className="modal-overlay" onClick={() => setConfirmRevoke(null)}>
          <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
              Revoke API Key
            </h3>
            <p>
              Revoke key <strong>{confirmRevoke.label || `#${confirmRevoke.id}`}</strong> belonging to{' '}
              <strong>{confirmRevoke.principalLogin}</strong>? Any client using this token will start receiving HTTP 403.
            </p>
            {revokeError && <div className="error-banner" role="alert">{revokeError}</div>}
            <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
              <button className="btn btn-ghost" onClick={() => setConfirmRevoke(null)}>Cancel</button>
              <button className="btn btn-primary btn-danger" onClick={() => handleRevoke(confirmRevoke.id)}>
                Revoke Key
              </button>
            </div>
          </div>
        </div>
      )}
    </AdminPage>
  );
}

/**
 * The "Generate API Key" dialog. `onSave(form)` must reject on failure (the message is shown in the dialog);
 * on success the dialog calls `onClose`. The form resets each time `isOpen` turns true.
 */
function ApiKeyFormModal({ isOpen, onClose, onSave }) {
  const { form, set, scopeDescription, saving, error, handleSubmit } = useApiKeyForm({ isOpen, onClose, onSave });

  if (!isOpen) return null;

  return (
    <div className="modal-overlay" onClick={onClose}>
      <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
        <h2 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-lg)' }}>
          Generate API Key
        </h2>

        {error && <div className="error-banner">{error}</div>}

        <form onSubmit={handleSubmit}>
          <div className="form-field">
            <label htmlFor="apikey-principal">Principal (login)</label>
            <input
              id="apikey-principal"
              type="text"
              required
              value={form.principalLogin}
              onChange={set('principalLogin')}
              placeholder="testbot"
              autoFocus
            />
            <p className="form-hint">
              Tool calls run as this user. Page ACLs and JAAS permissions apply accordingly.
            </p>
          </div>

          <div className="form-field">
            <label htmlFor="apikey-label">Label</label>
            <input
              id="apikey-label"
              type="text"
              value={form.label}
              onChange={set('label')}
              placeholder="OpenWebUI production"
            />
            <p className="form-hint">Free-form note to identify where the key is used.</p>
          </div>

          <div className="form-field">
            <label htmlFor="apikey-scope">Scope</label>
            <select id="apikey-scope" value={form.scope} onChange={set('scope')}>
              {SCOPE_OPTIONS.map(opt => (
                <option key={opt.value} value={opt.value}>{opt.label}</option>
              ))}
            </select>
            {scopeDescription && <p className="form-hint">{scopeDescription}</p>}
          </div>

          <div className="form-field">
            <label htmlFor="apikey-subject">Subject at the identity provider</label>
            <input id="apikey-subject" type="text" value={form.subject} onChange={set('subject')} />
            <p className="form-hint">{SUBJECT_HINT}</p>
          </div>

          <div className="form-field">
            <label htmlFor="apikey-pagetype">May read</label>
            <select id="apikey-pagetype" value={form.pageType} onChange={set('pageType')}>
              {PAGE_TYPE_OPTIONS.map(opt => (
                <option key={opt.value} value={opt.value}>{opt.label}</option>
              ))}
            </select>
            <p className="form-hint">{PAGE_TYPE_HINT}</p>
          </div>

          <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
            <button type="button" className="btn btn-ghost" onClick={onClose} disabled={saving}>
              Cancel
            </button>
            <button type="submit" className="btn btn-primary" disabled={saving}>
              {saving ? 'Generating…' : 'Generate'}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}

function formatDate(dateStr) {
  if (!dateStr) return '—';
  try {
    return new Date(dateStr).toLocaleString();
  } catch {
    return dateStr;
  }
}
