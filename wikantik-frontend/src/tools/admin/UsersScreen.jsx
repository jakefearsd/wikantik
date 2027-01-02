import Button from '../../design-system/Button';
import EmptyState from '../../design-system/EmptyState';
import Field from '../../design-system/Field';
import FormDialog from '../../design-system/FormDialog';
import Lozenge from '../../design-system/Lozenge';
import Select from '../../design-system/Select';
import AdminPage from '../../components/admin/AdminPage';
import PageHeader from '../../components/admin/PageHeader';
import { useGroupNames, useUserAdmin } from '../../components/admin/useUserAdmin';
import { useToast } from '../../hooks/useToast';
import useAsyncAction from '../../hooks/useAsyncAction';
import ToolConfirm from '../ToolConfirm';
import ToolTable from '../ToolTable';
import { Person, When, filterBy, nameList } from '../cells';
import UserDialog from './UserDialog';

const COLUMNS = [
  { id: 'loginName', label: 'Login', sortable: true, render: (u) => <Person name={u.fullName || u.loginName}>{u.loginName}</Person> },
  { id: 'fullName', label: 'Display name', sortable: true, render: (u) => u.fullName || '—' },
  { id: 'locked', label: 'Status', render: (u) => (u.locked ? <Lozenge tone="warning">Locked</Lozenge> : <Lozenge tone="done">Active</Lozenge>) },
  { id: 'email', label: 'Email', render: (u) => u.email || '—' },
  { id: 'created', label: 'Created', sortable: true, render: (u) => <When at={u.created} /> },
  { id: 'lastLogin', label: 'Last login', sortable: true, render: (u) => <When at={u.lastLogin} never="Never" /> },
];

const SEARCH = { placeholder: 'Filter users…', filterFn: filterBy('loginName', 'fullName', 'email') };

const logins = (rows) => <p className="tool-quiet">{nameList(rows.map((u) => u.loginName))}</p>;

/** The system's words for the acts on several accounts; what each does and when it is refused is useUserAdmin's. */
const BULK_WORDS = {
  lock: { title: 'Lock the selected users?', confirmLabel: 'Lock users', body: (rows) => <><p>They cannot sign in until they are unlocked.</p>{logins(rows)}</> },
  unlock: { title: 'Unlock the selected users?', confirmLabel: 'Unlock users', body: (rows) => <><p>They can sign in again.</p>{logins(rows)}</> },
  delete: { title: 'Delete the selected users?', confirmLabel: 'Delete users', body: (rows) => <><p>This cannot be undone. Their pages stay, and nobody can register their login names again.</p>{logins(rows)}</> },
};

/** Administration > Users in the design system. */
export default function UsersScreen() {
  const {
    users, loading, error, bulkActions, handleBulkAction, rowAction, handleCreate, handleUpdate, handleDelete, handleToggleLock,
    modalOpen, setModalOpen, editingUser, setEditingUser, confirmDelete, setConfirmDelete,
    groupModalOpen, pendingBulkRows, pendingBulkResolve,
  } = useUserAdmin();
  const toast = useToast();
  const deletion = useAsyncAction(handleDelete, { fallbackMessage: 'The user could not be deleted.' });

  const toggleLock = async (u) => {
    try {
      await handleToggleLock(u);
      toast.success(u.locked ? `${u.loginName} can sign in again.` : `${u.loginName} is locked.`);
    } catch (e) {
      console.warn('[users] lock or unlock failed', e);
      toast.error(`${u.loginName} could not be ${u.locked ? 'unlocked' : 'locked'}: ${e.message || 'the server refused it'}`);
    }
  };
  const acts = (u) => rowAction(u).map((a) => (a.id === 'lock' ? { ...a, onClick: () => toggleLock(u) } : a));
  const bulk = bulkActions.map((a) => (BULK_WORDS[a.id] ? { ...a, confirm: BULK_WORDS[a.id] } : a));
  const newUser = () => { setEditingUser(null); setModalOpen(true); };
  const closeForm = () => { setModalOpen(false); setEditingUser(null); };

  return (
    <AdminPage loading={loading} error={error} loadingLabel="Loading users…">
      <PageHeader title="Users" description="Who can sign in to the wiki."
        actions={<Button variant="primary" onClick={newUser}>New user</Button>} />

      <ToolTable rows={users} getRowKey={(u) => u.loginName} columns={COLUMNS} selectable bulkActions={bulk} onBulkAction={handleBulkAction}
        rowAction={acts} kindLabel="users" searchable={SEARCH} initialSort={{ columnId: 'loginName', direction: 'asc' }}
        emptyMessage={users.length === 0
          ? <EmptyState message="Everybody who can sign in to the wiki is listed here." action={<Button onClick={newUser}>New user</Button>} />
          : 'No user matches the filter.'} />

      {modalOpen && <UserDialog user={editingUser} onClose={closeForm} onSave={editingUser ? handleUpdate : handleCreate} />}

      {confirmDelete && (
        <ToolConfirm title={`Delete ${confirmDelete}?`} confirmLabel="Delete user" busy={deletion.busy} error={deletion.error}
          onConfirm={() => deletion.run(confirmDelete)} onCancel={() => { deletion.reset(); setConfirmDelete(null); }}>
          <p>This cannot be undone. The pages of this user stay, and nobody can register the login name again.</p>
          <p>To keep the account and only stop it signing in, lock it instead.</p>
        </ToolConfirm>
      )}

      {groupModalOpen && <AddToGroup count={pendingBulkRows?.length ?? 0} onDone={pendingBulkResolve} />}
    </AdminPage>
  );
}

/** Chooses the group for the selected accounts; `onDone(name)`, or `onDone(null)` when it is left. */
function AddToGroup({ count, onDone }) {
  const { groups, selected, setSelected, loadingGroups, groupError } = useGroupNames();
  const none = !loadingGroups && !groupError && groups.length === 0;
  return (
    <FormDialog title={`Add ${count} ${count === 1 ? 'user' : 'users'} to a group`} onClose={() => onDone(null)}>
      {groupError && <div className="error-banner" role="alert">{groupError}</div>}
      {none ? <p>There is no group yet. Groups are made under Security.</p> : (
        <Field label="Group">
          {({ id }) => <Select id={id} value={selected} options={groups} onChange={setSelected} disabled={loadingGroups}
            placeholder={loadingGroups ? 'Loading groups…' : 'Choose a group'} />}
        </Field>
      )}
      <div className="modal-actions">
        <Button variant="subtle" onClick={() => onDone(null)}>Cancel</Button>
        <Button variant="primary" disabled={!selected} onClick={() => onDone(selected)}>Add to group</Button>
      </div>
    </FormDialog>
  );
}
