import { useState, useMemo, useRef, useEffect, useCallback } from 'react';
import { useAdminResource } from '../../queries/admin';
import { api } from '../../api/client';
import AdminPage from './AdminPage';
import PageHeader from './PageHeader';
import GroupFormModal from './GroupFormModal';
import PolicyGrantFormModal from './PolicyGrantFormModal';
import '../../styles/admin.css';

const MESSAGE_VISIBLE_MS = 4000;

// Status banner state shared by both sections: `show(text, type)` replaces any
// current message and clears it after MESSAGE_VISIBLE_MS; the pending timer is
// cancelled on a newer message and on unmount.
function useTransientMessage() {
  const [message, setMessage] = useState(null);
  const timer = useRef(null);
  useEffect(() => () => clearTimeout(timer.current), []);
  const show = useCallback((text, type) => {
    clearTimeout(timer.current);
    setMessage({ text, type });
    timer.current = setTimeout(() => setMessage(null), MESSAGE_VISIBLE_MS);
  }, []);
  return [message, show];
}

export default function AdminSecurityPage() {
  const [section, setSection] = useState('groups');

  return (
    <div className="admin-security page-enter">
      <PageHeader
        title="Security"
        description="Policy grants and groups."
      />
      <div style={{ display: 'flex', gap: 'var(--space-sm)', marginBottom: 'var(--space-lg)' }}>
        <button
          className={`btn ${section === 'groups' ? 'btn-primary' : 'btn-ghost'}`}
          onClick={() => setSection('groups')}
        >
          Groups
        </button>
        <button
          className={`btn ${section === 'grants' ? 'btn-primary' : 'btn-ghost'}`}
          onClick={() => setSection('grants')}
        >
          Policy Grants
        </button>
      </div>

      {section === 'groups' ? <GroupsSection /> : <GrantsSection />}
    </div>
  );
}

/* ─── Groups Section ────────────────────────────────────────── */

const NO_GROUPS = [];

function GroupsSection() {
  const { data: loadedGroups, loading, error, reload: loadGroups } = useAdminResource(
    ['admin', 'security', 'groups'],
    () => api.admin.listGroups().then(data => data.groups || []),
  );
  const groups = loadedGroups ?? NO_GROUPS;
  const [search, setSearch] = useState('');
  const [sortKey, setSortKey] = useState('name');
  const [sortAsc, setSortAsc] = useState(true);
  const [message, showMessage] = useTransientMessage();

  // Modal state
  const [modalOpen, setModalOpen] = useState(false);
  const [editingGroup, setEditingGroup] = useState(null);
  const [confirmDelete, setConfirmDelete] = useState(null);

  const filtered = useMemo(() => {
    const q = search.toLowerCase();
    let list = groups;
    if (q) {
      list = list.filter(g =>
        g.name?.toLowerCase().includes(q) ||
        (g.members || []).some(m => m.toLowerCase().includes(q))
      );
    }
    list = [...list].sort((a, b) => {
      let va, vb;
      if (sortKey === 'count') {
        va = (a.members || []).length;
        vb = (b.members || []).length;
        return sortAsc ? va - vb : vb - va;
      }
      va = (a[sortKey] || '').toString().toLowerCase();
      vb = (b[sortKey] || '').toString().toLowerCase();
      return sortAsc ? va.localeCompare(vb) : vb.localeCompare(va);
    });
    return list;
  }, [groups, search, sortKey, sortAsc]);

  const handleSort = (key) => {
    if (sortKey === key) {
      setSortAsc(!sortAsc);
    } else {
      setSortKey(key);
      setSortAsc(true);
    }
  };

  const handleSave = async ({ name, members }) => {
    await api.admin.updateGroup(name, { members });
    await loadGroups();
    showMessage(editingGroup ? `Group "${name}" updated` : `Group "${name}" created`, 'success');
  };

  const handleDelete = async (name) => {
    try {
      await api.admin.deleteGroup(name);
      setConfirmDelete(null);
      await loadGroups();
      showMessage(`Group "${name}" deleted`, 'success');
    } catch (err) {
      showMessage(err.message || 'Failed to delete group', 'error');
      setConfirmDelete(null);
    }
  };

  const sortIcon = (key) => {
    if (sortKey !== key) return '';
    return sortAsc ? ' \u25B2' : ' \u25BC';
  };

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading groups…" className="">
      {message && (
        <div className={`admin-message ${message.type}`}>{message.text}</div>
      )}

      <div className="admin-toolbar">
        <input
          type="text"
          className="admin-search"
          placeholder="Search groups…"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
        />
        <button
          className="btn btn-primary"
          onClick={() => { setEditingGroup(null); setModalOpen(true); }}
        >
          + Create Group
        </button>
      </div>

      <div className="admin-table-wrapper">
        <table className="admin-table">
          <thead>
            <tr>
              <th onClick={() => handleSort('name')}>Name{sortIcon('name')}</th>
              <th>Members</th>
              <th onClick={() => handleSort('count')}>Count{sortIcon('count')}</th>
              <th>Actions</th>
            </tr>
          </thead>
          <tbody>
            {filtered.length === 0 ? (
              <tr><td colSpan="4" className="admin-empty">No groups found</td></tr>
            ) : filtered.map(g => (
              <tr key={g.name}>
                <td className="admin-cell-primary">{g.name}</td>
                <td>{(g.members || []).join(', ') || '—'}</td>
                <td>
                  <span className="admin-badge active">{(g.members || []).length}</span>
                </td>
                <td className="admin-cell-actions">
                  <button
                    className="btn btn-ghost btn-sm"
                    onClick={() => { setEditingGroup(g); setModalOpen(true); }}
                  >
                    Edit
                  </button>
                  <button
                    className="btn btn-ghost btn-sm btn-danger"
                    onClick={() => setConfirmDelete(g.name)}
                    disabled={g.name === 'Admin'}
                  >
                    Delete
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <GroupFormModal
        isOpen={modalOpen}
        group={editingGroup}
        onClose={() => { setModalOpen(false); setEditingGroup(null); }}
        onSave={handleSave}
      />

      {confirmDelete && (
        <div className="modal-overlay" onClick={() => setConfirmDelete(null)}>
          <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
              Delete Group
            </h3>
            <p>Are you sure you want to delete group <strong>{confirmDelete}</strong>? This cannot be undone.</p>
            <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
              <button className="btn btn-ghost" onClick={() => setConfirmDelete(null)}>Cancel</button>
              <button className="btn btn-primary btn-danger" onClick={() => handleDelete(confirmDelete)}>
                Delete Group
              </button>
            </div>
          </div>
        </div>
      )}
    </AdminPage>
  );
}

/* ─── Grants Section ────────────────────────────────────────── */

const NO_GRANTS = [];

function GrantsSection() {
  const { data: loadedGrants, loading, error, reload: loadGrants } = useAdminResource(
    ['admin', 'security', 'grants'],
    () => api.admin.listPolicyGrants().then(data => data.grants || []),
  );
  const grants = loadedGrants ?? NO_GRANTS;
  const [message, showMessage] = useTransientMessage();

  // Modal state
  const [modalOpen, setModalOpen] = useState(false);
  const [editingGrant, setEditingGrant] = useState(null);
  const [confirmDelete, setConfirmDelete] = useState(null);

  const handleSave = async (data, id) => {
    if (id != null) {
      await api.admin.updatePolicyGrant(id, data);
    } else {
      await api.admin.createPolicyGrant(data);
    }
    await loadGrants();
    showMessage(id != null ? 'Policy grant updated' : 'Policy grant created', 'success');
  };

  const handleDelete = async (id) => {
    try {
      await api.admin.deletePolicyGrant(id);
      setConfirmDelete(null);
      await loadGrants();
      showMessage('Policy grant deleted', 'success');
    } catch (err) {
      showMessage(err.message || 'Failed to delete policy grant', 'error');
      setConfirmDelete(null);
    }
  };

  const isAllPermission = (grant) =>
    grant.permissionType === 'all' || grant.actions === '*';

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading policy grants…" className="">
      {message && (
        <div className={`admin-message ${message.type}`}>{message.text}</div>
      )}

      <div className="admin-toolbar">
        <span />
        <button
          className="btn btn-primary"
          onClick={() => { setEditingGrant(null); setModalOpen(true); }}
        >
          + Create Grant
        </button>
      </div>

      <div className="admin-table-wrapper">
        <table className="admin-table">
          <thead>
            <tr>
              <th>Principal</th>
              <th>Type</th>
              <th>Target</th>
              <th style={{ width: '40%' }}>Actions</th>
              <th style={{ width: '120px', textAlign: 'right' }}>Manage</th>
            </tr>
          </thead>
          <tbody>
            {grants.length === 0 ? (
              <tr><td colSpan="5" className="admin-empty">No policy grants found</td></tr>
            ) : grants.map(g => (
              <tr key={g.id}>
                <td className="admin-cell-primary">
                  <span className="admin-badge active" style={{ marginRight: 'var(--space-xs)' }}>
                    {g.principalType}
                  </span>
                  {g.principalName}
                </td>
                <td>{isAllPermission(g) ? 'AllPermission' : g.permissionType}</td>
                <td>{g.target || '*'}</td>
                <td>
                  {isAllPermission(g) ? (
                    <span
                      className="admin-badge"
                      style={{
                        background: 'var(--color-warning, #f59e0b)',
                        color: '#000',
                      }}
                    >
                      * (all)
                    </span>
                  ) : (
                    (g.actions || '').split(',').filter(Boolean).map(action => (
                      <span
                        key={action}
                        className="admin-badge active"
                        style={{ marginRight: 'var(--space-xs)', marginBottom: 'var(--space-xs)', display: 'inline-block' }}
                      >
                        {action.trim()}
                      </span>
                    ))
                  )}
                </td>
                <td className="admin-cell-actions" style={{ justifyContent: 'flex-end' }}>
                  <button
                    className="btn btn-ghost btn-sm"
                    onClick={() => { setEditingGrant(g); setModalOpen(true); }}
                  >
                    Edit
                  </button>
                  <button
                    className="btn btn-ghost btn-sm btn-danger"
                    onClick={() => setConfirmDelete(g.id)}
                  >
                    Delete
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <PolicyGrantFormModal
        isOpen={modalOpen}
        grant={editingGrant}
        onClose={() => { setModalOpen(false); setEditingGrant(null); }}
        onSave={handleSave}
      />

      {confirmDelete != null && (
        <div className="modal-overlay" onClick={() => setConfirmDelete(null)}>
          <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
              Delete Policy Grant
            </h3>
            <p>Are you sure you want to delete this policy grant? This cannot be undone.</p>
            <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
              <button className="btn btn-ghost" onClick={() => setConfirmDelete(null)}>Cancel</button>
              <button className="btn btn-primary btn-danger" onClick={() => handleDelete(confirmDelete)}>
                Delete Grant
              </button>
            </div>
          </div>
        </div>
      )}
    </AdminPage>
  );
}
