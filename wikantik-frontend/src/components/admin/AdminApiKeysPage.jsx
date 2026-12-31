import { useState, useMemo } from 'react';
import { useAdminResource } from '../../queries/admin';
import useAsyncAction from '../../hooks/useAsyncAction';
import { api } from '../../api/client';
import AdminPage from './AdminPage';
import PageHeader from './PageHeader';
import { AdminTable } from './table';
import RevealedTokenModal from '../apikeys/RevealedTokenModal';
import '../../styles/admin.css';

const UNSET = Symbol('unset');
const EMPTY_KEY_FORM = { principalLogin: '', label: '', scope: 'tools' };

const SCOPE_OPTIONS = [
  { value: 'tools', label: 'Tools (OpenAPI)' },
  { value: 'mcp_read', label: 'MCP read (knowledge consumer)' },
  { value: 'mcp_agent', label: 'MCP agent (read, private clusters included)' },
  { value: 'mcp_admin', label: 'MCP admin (full)' },
  { value: 'all', label: 'All (MCP admin + Tools)' },
  {
    value: 'attest',
    label: 'Attest (record design approvals)',
    description: 'For a product that records design approvals. It reads the pin data of every page, private '
      + 'clusters included, and does nothing else. No other scope, not even All, includes it.',
  },
];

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
      </>
    ),
  },
  {
    id: 'fingerprint',
    label: 'Fingerprint',
    render: (k) => <code title="SHA-256 prefix">{k.fingerprint}…</code>,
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


const NO_KEYS = [];

/**
 * Admin view of every API key (issue for any principal, revoke singly or in bulk). The list is a cached admin
 * resource that is reloaded after each write; a bulk revoke also marks the succeeded keys inactive locally
 * so the table updates before the reload lands.
 */
export default function AdminApiKeysPage() {
  const { data: loadedKeys, setData: setKeys, loading, error, reload: loadKeys } = useAdminResource(
    ['admin', 'apikeys'],
    () => api.admin.listApiKeys().then(data => data.keys || []),
  );
  const keys = loadedKeys ?? NO_KEYS;
  const [showRevoked, setShowRevoked] = useState(false);
  const [modalOpen, setModalOpen] = useState(false);
  const [revealed, setRevealed] = useState(null); // { token, record }
  const [confirmRevoke, setConfirmRevoke] = useState(null);
  const [revokeError, setRevokeError] = useState(null);

  const visible = useMemo(() => {
    return showRevoked ? keys : keys.filter(k => k.active);
  }, [keys, showRevoked]);

  const handleGenerate = async (form) => {
    const result = await api.admin.createApiKey(form);
    setRevealed({ token: result.token, record: result });
    await loadKeys();
  };

  const handleRevoke = async (id) => {
    try {
      await api.admin.revokeApiKey(id);
      setConfirmRevoke(null);
      setRevokeError(null);
      await loadKeys();
    } catch (err) {
      // e.g. a 409 from a stale tab: the key became an agent's. Keep the dialog open and say what the server said.
      setRevokeError(err.message || 'Failed to revoke key');
    }
  };

  const handleBulkAction = async (action, selectedRows) => {
    const ids = selectedRows.map(k => String(k.id));
    const result = await api.admin.bulkApiKeyAction(action.id, ids);
    // Remove succeeded keys from local state for immediate UI feedback
    if (result.succeeded && result.succeeded.length > 0) {
      const succeededSet = new Set(result.succeeded);
      setKeys(prev => (prev ?? []).map(k =>
        succeededSet.has(String(k.id)) ? { ...k, active: false } : k
      ));
    }
    return result;
  };

  const rowAction = (k) => {
    if (!k.active) return [];
    return [
      {
        id: 'revoke',
        label: 'Revoke',
        variant: 'danger',
        onClick: () => { setRevokeError(null); setConfirmRevoke(k); },
      },
    ];
  };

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
  const [form, setForm] = useState(EMPTY_KEY_FORM);
  const { run: save, busy: saving, error, setError } = useAsyncAction(onSave, {
    fallbackMessage: 'Failed to generate API key',
    onSuccess: () => onClose(),
  });

  // Adjusting state when a prop changes (react.dev/learn/you-might-not-need-an-effect):
  // compare against the previous isOpen during render instead of syncing in an effect,
  // so the form resets in the same render pass the modal opens in.
  const [prevIsOpen, setPrevIsOpen] = useState(UNSET);
  if (isOpen !== prevIsOpen) {
    setPrevIsOpen(isOpen);
    if (isOpen) {
      setForm(EMPTY_KEY_FORM);
      setError(null);
    }
  }

  if (!isOpen) return null;

  const set = (key) => (e) => setForm(f => ({ ...f, [key]: e.target.value }));
  const scopeDescription = SCOPE_OPTIONS.find(opt => opt.value === form.scope)?.description;

  const handleSubmit = (e) => {
    e.preventDefault();
    return save(form);
  };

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
