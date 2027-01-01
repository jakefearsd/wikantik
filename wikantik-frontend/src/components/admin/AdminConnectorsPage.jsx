// AdminConnectorsPage.jsx
//
// Connectors admin list page. Loads api.connectors.list() — { syncingEnabled,
// credentialStoreEnabled, connectors[] } — and renders a table with per-row Sync Now (and, for rows defined in
// the properties file, Import) actions. The detail (connectors/:id) and create (connectors/new) views are
// separate routes; this page only links to them.
import { useEffect, useState } from 'react';
import { useAdminResource } from '../../queries/admin';
import { useLocation, useNavigate, Link } from 'react-router-dom';
import { api } from '../../api/client';
import AdminPage from './AdminPage';
import PageHeader from './PageHeader';
import { AdminTable } from './table';
import { formatRelative } from '../../utils/datetime';
import '../../styles/admin.css';

// Plain-text glyphs — no icon font/SVG dependency for the admin table.
const TYPE_ICONS = {
  webcrawler: '🕸',
  sitemap: '🗺',
  feed: '📰',
  gdrive: '📁',
  github: '🐙',
  confluence: '🌀',
  filesystem: '💾',
};

// What a removal from the detail screen could not delete. Stays until dismissed or the screen is left.
function RemovalNotice({ removal, onDismiss }) {
  return (
    <div className="warning-banner" data-testid="connector-removal-notice" role="status">
      <p>
        Connector {removal.connectorId} was removed. Pages deleted: {removal.pagesDeleted}. Pages kept:{' '}
        {removal.keptPages.length}. The kept pages are now ordinary wiki pages:
      </p>
      <ul>
        {removal.keptPages.map((p) => (
          <li key={p.pageName}>
            <Link to={`/wiki/${p.pageName}`}>{p.pageName}</Link>: {p.reason}
          </li>
        ))}
      </ul>
      <button type="button" className="btn btn-ghost btn-sm" onClick={onDismiss}>Dismiss</button>
    </div>
  );
}

export default function AdminConnectorsPage() {
  const navigate = useNavigate();
  const location = useLocation();

  // Taken from the navigation state once; the history entry then gives it up, so Back or a reload does not
  // repeat it.
  const [removal, setRemoval] = useState(() => location.state?.removal || null);
  useEffect(() => {
    if (location.state?.removal) navigate(location.pathname, { replace: true, state: null });
  }, [location.pathname, location.state, navigate]);

  const { data: listing, loading, error, reload: load } = useAdminResource(['admin', 'connectors'], () => api.connectors.list());
  const connectors = listing?.connectors || [];
  const syncingEnabled = listing?.syncingEnabled !== false;
  const credentialStoreEnabled = listing?.credentialStoreEnabled !== false;

  // Per-row sync-in-flight tracking + inline error surfacing (e.g. a 409
  // "sync already running" from ConnectorRuntime).
  const [syncingIds, setSyncingIds] = useState(() => new Set());
  const [rowMessages, setRowMessages] = useState({});

  // Same pattern, separate keyspace — a properties-origin row's Import
  // button is independent of its Sync Now button.
  const [importingIds, setImportingIds] = useState(() => new Set());
  const [importMessages, setImportMessages] = useState({});

  const goToWizard = () => navigate('/admin/connectors/new');

  // Runs one row action: clears the row's old message, marks the row busy in `setBusyIds`, reloads the list on
  // success and shows a failure (e.g. a 409 "sync already running") under the row via `setMessages`.
  const runRowAction = async (id, action, setBusyIds, setMessages) => {
    setMessages((prev) => {
      if (!(id in prev)) return prev;
      const next = { ...prev };
      delete next[id];
      return next;
    });
    setBusyIds((prev) => new Set(prev).add(id));
    try {
      await action(id);
      await load();
    } catch (err) {
      setMessages((prev) => ({ ...prev, [id]: err.message || String(err) }));
    } finally {
      setBusyIds((prev) => {
        const next = new Set(prev);
        next.delete(id);
        return next;
      });
    }
  };

  const handleSync = (id) => runRowAction(id, api.connectors.sync, setSyncingIds, setRowMessages);
  const handleImport = (id) => runRowAction(id, api.connectors.importFromProperties, setImportingIds, setImportMessages);

  const columns = [
    {
      id: 'type',
      label: 'Type',
      render: (c) => <span>{TYPE_ICONS[c.type] || '❔'} {c.type}</span>,
    },
    {
      id: 'id',
      label: 'ID',
      render: (c) => (
        <Link to={`/admin/connectors/${encodeURIComponent(c.id)}`} data-testid={`connector-link-${c.id}`}>
          {c.id}
        </Link>
      ),
    },
    {
      id: 'origin',
      label: 'Origin',
      render: (c) => (
        <span
          className="admin-badge badge-default"
          title={c.origin === 'properties' ? 'Defined in wikantik-custom.properties' : undefined}
        >
          {c.origin === 'properties' ? 'config file' : 'database'}
        </span>
      ),
    },
    {
      id: 'enabled',
      label: 'Enabled',
      render: (c) => (
        <span className={`admin-badge ${c.enabled ? 'active' : 'locked'}`}>
          {c.enabled ? 'Enabled' : 'Disabled'}
        </span>
      ),
    },
    {
      id: 'syncIntervalHours',
      label: 'Interval',
      render: (c) => (c.syncIntervalHours ? `${c.syncIntervalHours}h` : 'manual'),
    },
    {
      id: 'lastRun',
      label: 'Last Run',
      render: (c) => (c.lastRun ? formatRelative(c.lastRun) : '—'),
    },
    {
      id: 'lastStatus',
      label: 'Last Status',
      render: (c) => c.lastStatus || '—',
    },
    {
      id: 'pageCount',
      label: 'Pages',
      render: (c) => c.pageCount ?? 0,
    },
    {
      id: 'actions',
      label: 'Actions',
      render: (c) => {
        const busy = syncingIds.has(c.id);
        const importBusy = importingIds.has(c.id);
        return (
          <div className="admin-cell-actions">
            <button
              type="button"
              className="btn btn-ghost btn-sm"
              data-testid={`sync-${c.id}`}
              disabled={busy}
              onClick={() => handleSync(c.id)}
            >
              {busy ? 'Syncing…' : 'Sync Now'}
            </button>
            {c.origin === 'properties' && (
              <button
                type="button"
                className="btn btn-ghost btn-sm"
                data-testid={`import-${c.id}`}
                disabled={importBusy}
                onClick={() => handleImport(c.id)}
              >
                {importBusy ? 'Importing…' : 'Import'}
              </button>
            )}
            {rowMessages[c.id] && (
              <div className="admin-row-message" data-testid={`sync-message-${c.id}`} role="alert">
                {rowMessages[c.id]}
              </div>
            )}
            {importMessages[c.id] && (
              <div className="admin-row-message" data-testid={`import-message-${c.id}`} role="alert">
                {importMessages[c.id]}
              </div>
            )}
          </div>
        );
      },
    },
  ];

  const hasConnectors = connectors.length > 0;

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading connectors…">
      <PageHeader
        title="Connectors"
        description="Sync external sources — websites, feeds, Google Drive folders, GitHub repos, Confluence spaces — into wiki pages."
        actions={
          <button
            type="button"
            className="btn btn-primary"
            data-testid="add-connector-button"
            onClick={goToWizard}
          >
            + Add Connector
          </button>
        }
      />

      {removal && <RemovalNotice removal={removal} onDismiss={() => setRemoval(null)} />}

      {!syncingEnabled && (
        <div className="warning-banner" data-testid="connectors-disabled-banner">
          Connector syncing is disabled by the operator (<code>wikantik.connectors.enabled=false</code> in
          wikantik-custom.properties). Configuration remains editable; syncs will not run.
        </div>
      )}

      {!credentialStoreEnabled && (
        <div className="warning-banner" data-testid="credstore-disabled-banner">
          Credential storage is not configured, so GitHub / Confluence / Google Drive connectors cannot store
          secrets. Web crawler, sitemap and feed connectors still work. To enable: generate a key with{' '}
          <code>openssl rand -base64 32</code> and set <code>wikantik.connectors.crypto.key=&lt;key&gt;</code> in
          wikantik-custom.properties, then restart.
        </div>
      )}

      {hasConnectors ? (
        <AdminTable
          rows={connectors}
          getRowKey={(c) => String(c.id)}
          columns={columns}
          emptyMessage="No connectors found."
          kindLabel="connectors"
        />
      ) : (
        <div className="admin-empty-state" data-testid="connectors-empty-state">
          <p>
            Connectors sync external sources — websites, feeds, Google Drive folders, GitHub repos, Confluence
            spaces — into wiki pages marked with their origin.
          </p>
          <button
            type="button"
            className="btn btn-primary"
            data-testid="add-connector-button-empty"
            onClick={goToWizard}
          >
            + Add Connector
          </button>
        </div>
      )}
    </AdminPage>
  );
}
