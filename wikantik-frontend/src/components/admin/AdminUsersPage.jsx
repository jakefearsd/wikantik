import { useToolScope } from '../../tools/ToolScope';
import UsersScreen from '../../tools/admin/UsersScreen';
import { useGroupNames, useUserAdmin } from './useUserAdmin';
import AdminPage from './AdminPage';
import PageHeader from './PageHeader';
import UserFormModal from './UserFormModal';
import { AdminTable } from './table';
import '../../styles/admin.css';

const COLUMNS = [
  { id: 'loginName', label: 'Login', sortable: true },
  { id: 'fullName', label: 'Display name', render: (u) => u.fullName || '—', sortable: true },
  { id: 'email', label: 'Email', render: (u) => u.email || '—' },
  {
    id: 'created',
    label: 'Created',
    render: (u) => <span className="admin-cell-date">{formatDate(u.created)}</span>,
    sortable: true,
  },
  {
    id: 'lastLogin',
    label: 'Last login',
    render: (u) => <span className="admin-cell-date">{formatDateTime(u.lastLogin)}</span>,
    sortable: true,
  },
  {
    id: 'locked',
    label: 'Status',
    render: (u) => (
      <span className={`admin-badge ${u.locked ? 'locked' : 'active'}`}>
        {u.locked ? 'Locked' : 'Active'}
      </span>
    ),
  },
];

export default function AdminUsersPage() {
  return useToolScope() ? <UsersScreen /> : <WikiUsersPage />;
}

/** The screen in the wiki's own look. */
function WikiUsersPage() {
  const {
    users, loading, error, bulkActions, handleBulkAction, rowAction, handleCreate, handleUpdate, handleDelete,
    modalOpen, setModalOpen, editingUser, setEditingUser, confirmDelete, setConfirmDelete,
    groupModalOpen, pendingBulkRows, pendingBulkResolve,
  } = useUserAdmin();

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading users…">
      <PageHeader
        title="Users"
        description="Manage accounts, roles, and access."
        actions={
          <button
            className="btn btn-primary"
            onClick={() => { setEditingUser(null); setModalOpen(true); }}
          >
            + Create User
          </button>
        }
      />

      <AdminTable
        rows={users}
        getRowKey={(u) => u.loginName}
        columns={COLUMNS}
        selectable
        bulkActions={bulkActions}
        onBulkAction={handleBulkAction}
        emptyMessage="No users found"
        rowAction={rowAction}
        kindLabel="users"
        searchable={{ placeholder: 'Filter users…' }}
        initialSort={{ columnId: 'loginName', direction: 'asc' }}
      />

      <UserFormModal
        isOpen={modalOpen}
        user={editingUser}
        onClose={() => { setModalOpen(false); setEditingUser(null); }}
        onSave={editingUser ? handleUpdate : handleCreate}
      />

      {confirmDelete && (
        <div className="modal-overlay" onClick={() => setConfirmDelete(null)}>
          <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
            <h3 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
              Delete User
            </h3>
            <p>Are you sure you want to delete <strong>{confirmDelete}</strong>? This cannot be undone.</p>
            <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
              <button className="btn btn-ghost" onClick={() => setConfirmDelete(null)}>Cancel</button>
              <button className="btn btn-primary btn-danger" onClick={() => handleDelete(confirmDelete)}>
                Delete User
              </button>
            </div>
          </div>
        </div>
      )}

      {groupModalOpen && (
        <BulkAddToGroupModal
          rows={pendingBulkRows}
          onConfirm={pendingBulkResolve}
        />
      )}
    </AdminPage>
  );
}

// ---------------------------------------------------------------------------
// BulkAddToGroupModal — inline group picker for the bulk add-to-group action.
// `onConfirm(groupName)` is called with the chosen group, or with null on cancel/backdrop click.
// ---------------------------------------------------------------------------

function BulkAddToGroupModal({ rows, onConfirm }) {
  const { groups, selected, setSelected, loadingGroups, groupError } = useGroupNames();

  const userCount = rows ? rows.length : 0;

  return (
    <div className="modal-overlay" onClick={() => onConfirm(null)}>
      <div className="modal-content admin-modal" onClick={(e) => e.stopPropagation()}>
        <h3 style={{ fontFamily: 'var(--font-display)', marginBottom: 'var(--space-md)' }}>
          Add to Group
        </h3>
        <p style={{ marginBottom: 'var(--space-md)' }}>
          Add {userCount} user{userCount !== 1 ? 's' : ''} to a group:
        </p>

        {groupError && <div className="error-banner">{groupError}</div>}

        {loadingGroups ? (
          <p>Loading groups&hellip;</p>
        ) : (
          <div className="form-field">
            <label htmlFor="bulk-group-select">Group</label>
            {groups.length > 0 ? (
              <select
                id="bulk-group-select"
                value={selected}
                onChange={(e) => setSelected(e.target.value)}
                autoFocus
              >
                <option value="">— select a group —</option>
                {groups.map(g => (
                  <option key={g} value={g}>{g}</option>
                ))}
              </select>
            ) : (
              <p style={{ color: 'var(--text-muted)' }}>No groups exist yet. Create a group first.</p>
            )}
          </div>
        )}

        <div className="modal-actions" style={{ marginTop: 'var(--space-lg)' }}>
          <button className="btn btn-ghost" onClick={() => onConfirm(null)}>Cancel</button>
          <button
            className="btn btn-primary"
            disabled={!selected}
            onClick={() => onConfirm(selected)}
          >
            Add to Group
          </button>
        </div>
      </div>
    </div>
  );
}

function formatDate(dateStr) {
  if (!dateStr) return '—';
  try {
    return new Date(dateStr).toLocaleDateString();
  } catch {
    return dateStr;
  }
}

// Last-login wants the time of day too (date + short time), and renders an
// em dash when the account has never authenticated since tracking began.
function formatDateTime(dateStr) {
  if (!dateStr) return '—';
  try {
    return new Date(dateStr).toLocaleString([], {
      year: 'numeric', month: 'short', day: 'numeric',
      hour: '2-digit', minute: '2-digit',
    });
  } catch {
    return dateStr;
  }
}
