import { useState, useEffect, useMemo } from 'react';
import { useAdminResource } from '../../queries/admin';
import { api } from '../../api/client';

/**
 * Everything the Users screen does apart from drawing: the list, the acts on one account and on several, and which
 * dialog is open. The wiki's own look (AdminUsersPage) and the design system's (tools/admin/UsersScreen) draw from it.
 */
export function useUserAdmin() {
  const { data: loadedUsers, loading, error, reload: loadUsers } = useAdminResource(
    ['admin', 'users'],
    () => api.admin.listUsers().then(data => data.users || []),
  );
  const users = loadedUsers ?? [];
  const [currentUser, setCurrentUser] = useState(null);

  // Modal state
  const [modalOpen, setModalOpen] = useState(false);
  const [editingUser, setEditingUser] = useState(null);
  const [confirmDelete, setConfirmDelete] = useState(null);

  // Add-to-group modal state
  const [groupModalOpen, setGroupModalOpen] = useState(false);
  // Set while the group picker is open for a bulk add-to-group. `pendingBulkResolve(groupName)`
  // finishes the action (null = cancelled) and settles the promise handleBulkAction returned to the table.
  const [pendingBulkRows, setPendingBulkRows] = useState(null);
  const [pendingBulkResolve, setPendingBulkResolve] = useState(null);

  useEffect(() => {
    api.getUser().then(u => setCurrentUser(u)).catch(() => {});
  }, []);

  const handleCreate = async (form) => {
    await api.admin.createUser(form);
    await loadUsers();
  };

  const handleUpdate = async (form) => {
    const data = { fullName: form.fullName, email: form.email };
    if (form.password) data.password = form.password;
    await api.admin.updateUser(form.loginName, data);
    await loadUsers();
  };

  const handleDelete = async (loginName) => {
    await api.admin.deleteUser(loginName);
    setConfirmDelete(null);
    await loadUsers();
  };

  const handleToggleLock = async (user) => {
    if (user.locked) {
      await api.admin.unlockUser(user.loginName);
    } else {
      await api.admin.lockUser(user.loginName);
    }
    await loadUsers();
  };

  // Build bulk actions; disable delete when actor is in selected set.
  const bulkActions = useMemo(() => [
    {
      id: 'lock',
      label: 'Lock',
      variant: 'default',
      confirm: {
        title: 'Lock Users',
        body: (selected) => (
          <p>Lock {selected.length} user{selected.length !== 1 ? 's' : ''}? They will be unable to log in.</p>
        ),
        confirmLabel: 'Lock Users',
      },
    },
    {
      id: 'unlock',
      label: 'Unlock',
      variant: 'default',
      confirm: {
        title: 'Unlock Users',
        body: (selected) => (
          <p>Unlock {selected.length} user{selected.length !== 1 ? 's' : ''}?</p>
        ),
        confirmLabel: 'Unlock Users',
      },
    },
    {
      id: 'delete',
      label: 'Delete',
      variant: 'danger',
      confirm: {
        title: 'Delete Users',
        body: (selected) => (
          <p>
            Permanently delete{' '}
            <strong>{selected.length} user{selected.length !== 1 ? 's' : ''}</strong>? This cannot be undone.
          </p>
        ),
        confirmLabel: 'Delete Users',
      },
      disabled: (rows) =>
        currentUser && rows.some(r => r.loginName === currentUser.loginName)
          ? 'Cannot delete yourself'
          : false,
    },
    {
      id: 'add-to-group',
      label: 'Add to group…',
      variant: 'default',
      // No generic confirm — handled by the group picker modal.
    },
  ], [currentUser]);

  const handleBulkAction = async (action, selectedRows) => {
    const ids = selectedRows.map(u => u.loginName);

    if (action.id === 'add-to-group') {
      // Return a Promise that resolves when the group picker completes.
      return new Promise((resolve) => {
        setPendingBulkRows(selectedRows);
        setPendingBulkResolve(() => async (groupName) => {
          setGroupModalOpen(false);
          setPendingBulkRows(null);
          setPendingBulkResolve(null);
          if (!groupName) {
            // Cancelled — return a no-op result so the table clears selection.
            resolve({ succeeded: [], failed: [], status: 'completed', message: 'Cancelled' });
            return;
          }
          const result = await api.admin.bulkUserAction('add-to-group', ids, { group: groupName });
          await loadUsers();
          resolve(result);
        });
        setGroupModalOpen(true);
      });
    }

    const result = await api.admin.bulkUserAction(action.id, ids);
    await loadUsers();
    return result;
  };

  const rowAction = (u) => [
    {
      id: 'edit',
      label: 'Edit',
      variant: 'default',
      onClick: () => { setEditingUser(u); setModalOpen(true); },
    },
    {
      id: 'lock',
      label: u.locked ? 'Unlock' : 'Lock',
      variant: 'default',
      onClick: () => handleToggleLock(u),
    },
    {
      id: 'delete',
      label: 'Delete',
      variant: 'danger',
      onClick: () => setConfirmDelete(u.loginName),
    },
  ];

  return {
    users, loading, error, bulkActions, handleBulkAction, rowAction,
    handleCreate, handleUpdate, handleDelete, handleToggleLock,
    modalOpen, setModalOpen, editingUser, setEditingUser, confirmDelete, setConfirmDelete,
    groupModalOpen, pendingBulkRows, pendingBulkResolve,
  };
}

/** The names of the groups an account can be added to, for the bulk add-to-group dialog. */
export function useGroupNames() {
  const [groups, setGroups] = useState([]);
  const [selected, setSelected] = useState('');
  const [loadingGroups, setLoadingGroups] = useState(true);
  const [groupError, setGroupError] = useState(null);

  useEffect(() => {
    let cancelled = false;
    api.admin.listGroups()
      .then(data => {
        if (cancelled) return;
        setGroups((data.groups || []).map(g => g.name));
        setLoadingGroups(false);
      })
      .catch(err => {
        if (cancelled) return;
        setGroupError(err.message);
        setLoadingGroups(false);
      });
    return () => { cancelled = true; };
  }, []);

  return { groups, selected, setSelected, loadingGroups, groupError };
}
