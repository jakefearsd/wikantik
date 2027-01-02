import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import AdminUsersPage from '../../components/admin/AdminUsersPage';
import { renderToolScreen } from '../../test/toolScreen';
import { api } from '../../api/client';

vi.mock('../../api/client', () => ({
  api: {
    admin: Object.fromEntries(['listUsers', 'createUser', 'updateUser', 'deleteUser', 'lockUser', 'unlockUser', 'bulkUserAction', 'listGroups'].map((n) => [n, vi.fn()])),
    getUser: vi.fn(),
  },
}));

const USERS = [
  { loginName: 'alice', fullName: 'Alice Admin', email: 'alice@example.com', created: '2024-01-01T10:00:00Z', lastLogin: '2026-06-20T09:12:00Z', locked: false },
  { loginName: 'bob', fullName: 'Bob Builder', email: '', created: '2024-01-02T10:00:00Z', lastLogin: null, locked: false },
  { loginName: 'charlie', fullName: '', email: 'c@example.com', created: '2024-01-03T10:00:00Z', lastLogin: null, locked: true },
];

beforeEach(() => {
  vi.clearAllMocks();
  api.admin.listUsers.mockResolvedValue({ users: USERS });
  api.getUser.mockResolvedValue({ loginName: 'admin' });
  api.admin.listGroups.mockResolvedValue({ groups: [{ name: 'editors' }, { name: 'readers' }] });
  api.admin.bulkUserAction.mockResolvedValue({ succeeded: ['alice', 'bob'], failed: [], status: 'completed', message: '2 of 2 users locked' });
});

const open = async () => { renderToolScreen(<AdminUsersPage />); await screen.findByText('alice'); };
const row = (login) => screen.getByText(login).closest('tr');
const button = (name, within_ = screen) => within_.getByRole('button', { name });
const dialog = () => within(screen.getByRole('dialog'));
const askToDelete = (login) => {
  fireEvent.click(button(`More actions for ${login}`));
  fireEvent.click(screen.getByRole('menuitem', { name: 'Delete' }));
};
const select = (...names) => names.forEach((n) => fireEvent.click(screen.getByLabelText(`Select ${n}`)));
const bulk = (name) => fireEvent.click(button(name, within(screen.getByRole('toolbar', { name: 'Bulk actions' }))));

describe('Users in the design system', () => {
  it('lists each account with its state, and keeps deleting in the menu', async () => {
    await open();
    expect(screen.getByRole('heading', { level: 1, name: 'Users' })).toBeInTheDocument();
    expect(within(row('alice')).getByText('Active')).toHaveClass('ui-lozenge');
    expect(within(row('charlie')).getByText('Locked')).toHaveClass('ui-lozenge');
    expect(within(row('bob')).getByText('Never')).toBeInTheDocument();
    expect(within(row('alice')).queryByText('Delete')).toBeNull();
    expect(document.querySelectorAll('.ui-page-header .btn-primary')).toHaveLength(1);
  });

  it.each([['the login name', 'BOB', 'bob'], ['the display name', 'Bob Builder', 'bob'], ['the email address', ' c@example ', 'charlie']])(
    'finds a user by %s, and only that one', async (_, text, login) => {
      await open();
      fireEvent.change(screen.getByPlaceholderText('Filter users…'), { target: { value: text } });
      expect(screen.getAllByRole('row').slice(1)).toEqual([row(login)]);
    });

  it('creates a user', async () => {
    api.admin.createUser.mockResolvedValue({});
    await open();
    fireEvent.click(button('New user'));
    fireEvent.change(dialog().getByLabelText(/Login name/), { target: { value: 'dora' } });
    fireEvent.change(dialog().getByLabelText(/Display name/), { target: { value: 'Dora Doe' } });
    fireEvent.change(dialog().getByLabelText(/Password/), { target: { value: 'longenough' } });
    fireEvent.click(dialog().getByRole('button', { name: 'Create user' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(api.admin.createUser).toHaveBeenCalledWith(expect.objectContaining({ loginName: 'dora', fullName: 'Dora Doe', password: 'longenough' }));
    expect(api.admin.listUsers).toHaveBeenCalledTimes(2);
  });

  it('refuses a display name the rules forbid, and says so at the field', async () => {
    await open();
    fireEvent.click(button('New user'));
    const name = dialog().getByLabelText(/Display name/);
    fireEvent.change(name, { target: { value: 'a@b' } });
    fireEvent.submit(name.closest('form'));
    expect(await dialog().findByRole('alert')).toBeInTheDocument();
    expect(name).toHaveAttribute('aria-invalid', 'true');
    expect(api.admin.createUser).not.toHaveBeenCalled();
  });

  it('edits a user without changing the login name, and stays open when the server refuses', async () => {
    api.admin.updateUser.mockRejectedValue(Object.assign(new Error('The mail server is down.'), { status: 500 }));
    await open();
    fireEvent.click(button('Edit', within(row('alice'))));
    expect(dialog().getByLabelText(/Login name/)).toBeDisabled();
    fireEvent.change(dialog().getByLabelText('Email'), { target: { value: 'new@example.com' } });
    fireEvent.click(dialog().getByRole('button', { name: 'Save changes' }));
    expect(await dialog().findByRole('alert')).toBeInTheDocument();
    expect(api.admin.updateUser).toHaveBeenCalledWith('alice', { fullName: 'Alice Admin', email: 'new@example.com' });
  });

  it('locks at once and says so; a refusal is said too', async () => {
    api.admin.lockUser.mockResolvedValueOnce({}).mockRejectedValueOnce(new Error('You cannot lock yourself.'));
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    await open();
    fireEvent.click(button('Lock', within(row('alice'))));
    expect(await screen.findByText('alice is locked.')).toBeInTheDocument();
    fireEvent.click(button('Lock', within(row('bob'))));
    expect(await screen.findByText('bob could not be locked: You cannot lock yourself.')).toBeInTheDocument();
  });

  it('unlocks a locked account', async () => {
    api.admin.unlockUser.mockResolvedValue({});
    await open();
    fireEvent.click(button('Unlock', within(row('charlie'))));
    await waitFor(() => expect(api.admin.unlockUser).toHaveBeenCalledWith('charlie'));
    expect(api.admin.lockUser).not.toHaveBeenCalled();
  });

  it('asks before it deletes, and names the user', async () => {
    api.admin.deleteUser.mockResolvedValue({});
    await open();
    askToDelete('bob');
    expect(screen.getByRole('dialog', { name: 'Delete bob?' })).toHaveTextContent('This cannot be undone');
    fireEvent.click(dialog().getByRole('button', { name: 'Cancel' }));
    expect(api.admin.deleteUser).not.toHaveBeenCalled();
    askToDelete('bob');
    fireEvent.click(dialog().getByRole('button', { name: 'Delete user' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(api.admin.deleteUser).toHaveBeenCalledWith('bob');
  });

  it('keeps the question open with the reason when deleting is refused', async () => {
    api.admin.deleteUser.mockRejectedValue(Object.assign(new Error('You cannot delete your own account.'), { status: 409 }));
    await open();
    askToDelete('alice');
    fireEvent.click(dialog().getByRole('button', { name: 'Delete user' }));
    expect(await dialog().findByRole('alert')).toHaveTextContent('You cannot delete your own account.');
  });

  it('locks the selected accounts after asking', async () => {
    await open();
    select('alice', 'bob');
    expect(screen.getByText('2 selected')).toBeInTheDocument();
    bulk('Lock');
    expect(screen.getByRole('dialog')).toHaveTextContent('alice, bob');
    fireEvent.click(dialog().getByRole('button', { name: 'Lock users' }));
    expect(await screen.findByText('2 of 2 users locked')).toBeInTheDocument();
    expect(api.admin.bulkUserAction).toHaveBeenCalledWith('lock', ['alice', 'bob']);
  });

  it('does not delete the one who asks, and says why', async () => {
    api.getUser.mockResolvedValue({ loginName: 'alice' });
    await open();
    select('alice');
    expect(await screen.findByText('Cannot delete yourself')).toBeInTheDocument();
    expect(button('Delete', within(screen.getByRole('toolbar', { name: 'Bulk actions' })))).toBeDisabled();
  });

  it('adds the selected accounts to a group, or to none when it is left', async () => {
    await open();
    select('alice', 'bob');
    bulk('Add to group…');
    fireEvent.click(dialog().getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(api.admin.bulkUserAction).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.getByLabelText('Select alice')).not.toBeChecked());
    select('alice', 'bob');
    bulk('Add to group…');
    await dialog().findByRole('option', { name: 'editors' });
    expect(dialog().getByRole('button', { name: 'Add to group' })).toBeDisabled();
    fireEvent.change(dialog().getByLabelText('Group'), { target: { value: 'editors' } });
    fireEvent.click(dialog().getByRole('button', { name: 'Add to group' }));
    await waitFor(() => expect(api.admin.bulkUserAction).toHaveBeenCalledWith('add-to-group', ['alice', 'bob'], { group: 'editors' }));
  });

  it('tells an empty wiki from a filter that matches nothing', async () => {
    await open();
    fireEvent.change(screen.getByLabelText('Search'), { target: { value: 'zzz' } });
    expect(await screen.findByText('No user matches the filter.')).toBeInTheDocument();
  });

  it('says what belongs in the list when there is nobody', async () => {
    api.admin.listUsers.mockResolvedValue({ users: [] });
    renderToolScreen(<AdminUsersPage />);
    expect(await screen.findByText('Everybody who can sign in to the wiki is listed here.')).toBeInTheDocument();
  });

  it('shows why the list could not be loaded', async () => {
    api.admin.listUsers.mockRejectedValue(new Error('Forbidden'));
    renderToolScreen(<AdminUsersPage />);
    expect(await screen.findByText(/Forbidden/)).toBeInTheDocument();
  });
});
