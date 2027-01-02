import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import AdminTable from '../components/admin/table/AdminTable';
import OverviewDashboard from '../components/admin/OverviewDashboard';
import ConfirmDialog from '../components/ui/ConfirmDialog';
import { api } from '../api/client';
import { renderToolScreen } from '../test/toolScreen';
import ToolAdminSidebar from './ToolAdminSidebar';
import { When, nameList } from './cells';

const ROWS = [{ id: 'b', n: 2 }, { id: 'a', n: 1 }, { id: 'c', n: 3 }];
const COLUMNS = [{ id: 'id', label: 'Name', sortable: true }, { id: 'n', label: 'Number' }];
const names = () => screen.getAllByRole('row').slice(1).map((r) => r.querySelector('td:not(.tool-cell-check)').textContent);

describe('the table of a tool screen', () => {
  it('sorts by a click on a column and says so', () => {
    renderToolScreen(<AdminTable rows={ROWS} getRowKey={(r) => r.id} columns={COLUMNS} />);
    fireEvent.click(screen.getByRole('button', { name: 'Name' }));
    expect(names()).toEqual(['a', 'b', 'c']);
    expect(screen.getByRole('columnheader', { name: 'Name' })).toHaveAttribute('aria-sort', 'ascending');
    fireEvent.click(screen.getByRole('button', { name: 'Name' }));
    expect(names()).toEqual(['c', 'b', 'a']);
  });

  it('shows at most two acts and keeps the rest, and every ending act, in the menu', () => {
    const act_ = (id, variant) => ({ id, label: id, variant, onClick: vi.fn() });
    const acts = [act_('edit'), act_('lock'), act_('export'), act_('delete', 'danger')];
    renderToolScreen(<AdminTable rows={ROWS.slice(0, 1)} getRowKey={(r) => r.id} columns={COLUMNS} rowAction={() => acts} />);
    expect(within(screen.getAllByRole('row')[1]).getAllByRole('button').map((b) => b.textContent || b.getAttribute('aria-label'))).toEqual(['edit', 'lock', 'More actions for b']);
    fireEvent.click(screen.getByRole('button', { name: 'More actions for b' }));
    expect(screen.getAllByRole('menuitem').map((b) => b.textContent)).toEqual(['export', 'delete']);
    fireEvent.click(screen.getByRole('menuitem', { name: 'export' }));
    expect(acts[2].onClick).toHaveBeenCalledWith(ROWS[0]);
  });

  it('selects all, clears, and retries what failed', async () => {
    const onBulkAction = vi.fn().mockResolvedValue({ succeeded: ['a', 'b'], failed: [{ id: 'c', reason: 'x' }], status: 'partial', message: '2 of 3' });
    renderToolScreen(<AdminTable rows={ROWS} getRowKey={(r) => r.id} columns={COLUMNS} selectable bulkActions={[{ id: 'go', label: 'Go' }]} onBulkAction={onBulkAction} />);
    fireEvent.click(screen.getByLabelText('Select all'));
    expect(screen.getByText('3 selected')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Clear selection' }));
    expect(screen.queryByRole('toolbar')).toBeNull();
    fireEvent.click(screen.getByLabelText('Select all'));
    fireEvent.click(screen.getByRole('button', { name: 'Go' }));
    expect(await screen.findByText(/2 succeeded, 1 failed/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry failed' }));
    await waitFor(() => expect(onBulkAction).toHaveBeenCalledTimes(2));
    expect(onBulkAction.mock.calls[1][1]).toEqual([ROWS[2]]);
  });

  it('takes no second act while one runs', async () => {
    let finish;
    const onBulkAction = vi.fn(() => new Promise((resolve) => { finish = resolve; }));
    renderToolScreen(<AdminTable rows={ROWS} getRowKey={(r) => r.id} columns={COLUMNS} selectable bulkActions={[{ id: 'go', label: 'Go' }]} onBulkAction={onBulkAction} />);
    fireEvent.click(screen.getByLabelText('Select all'));
    fireEvent.click(screen.getByRole('button', { name: 'Go' }));
    for (const name of ['Go', 'Clear selection']) expect(screen.getByRole('button', { name })).toBeDisabled();
    fireEvent.click(screen.getByRole('button', { name: 'Go' }));
    expect(onBulkAction).toHaveBeenCalledTimes(1);
    expect(document.querySelector('.tool-table-card')).toHaveAttribute('inert');
    await act(async () => finish({ succeeded: [], failed: [{ id: 'a' }], status: 'failed' }));
    expect(screen.getByRole('button', { name: 'Go' })).toBeEnabled();
    expect(document.querySelector('.tool-table-card')).not.toHaveAttribute('inert');
  });

  it('keeps the selection when Escape leaves the question, and clears it when Escape comes from the table', () => {
    const go = { id: 'go', label: 'Go', confirm: { title: 'Go?', confirmLabel: 'Go on' } };
    renderToolScreen(<AdminTable rows={ROWS} getRowKey={(r) => r.id} columns={COLUMNS} selectable bulkActions={[go]} onBulkAction={vi.fn()} />);
    fireEvent.click(screen.getByLabelText('Select all'));
    fireEvent.click(screen.getByRole('button', { name: 'Go' }));
    fireEvent.keyDown(screen.getByRole('button', { name: 'Go on' }), { key: 'Escape' });
    expect(screen.getByText('3 selected')).toBeInTheDocument();
    fireEvent.keyDown(screen.getByLabelText('Select a'), { key: 'Escape' });
    expect(screen.queryByText('3 selected')).toBeNull();
  });

  it('pages, and says it is loading or empty', () => {
    const onChange = vi.fn();
    const props = { getRowKey: (r) => r.id, columns: COLUMNS };
    const { unmount } = renderToolScreen(<AdminTable {...props} rows={ROWS} pagination={{ currentPage: 0, pageSize: 3, totalCount: 9, onPageChange: onChange }} />);
    fireEvent.click(screen.getByRole('button', { name: /next/i }));
    expect(onChange).toHaveBeenCalledWith(1);
    unmount();
    const second = renderToolScreen(<AdminTable {...props} rows={[]} loading />);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    second.unmount();
    renderToolScreen(<AdminTable {...props} rows={[]} />);
    expect(screen.getByText('No items found.')).toBeInTheDocument();
  });
});

describe('the other parts of a tool screen', () => {
  it('asks with the system\'s dialog, and acts only on the answer', () => {
    const onConfirm = vi.fn();
    const onCancel = vi.fn();
    renderToolScreen(<ConfirmDialog open title="Remove it?" message="It goes." confirmLabel="Remove" onConfirm={onConfirm} onCancel={onCancel} />);
    expect(screen.getByRole('dialog', { name: 'Remove it?' })).toHaveTextContent('It goes.');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onConfirm).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Remove' }));
    expect(onConfirm).toHaveBeenCalledTimes(1);
  });

  it('navigates to every place of the administration and unfolds on a phone', () => {
    document.documentElement.removeAttribute('data-theme');
    renderToolScreen(<ToolAdminSidebar />);
    expect(screen.getByRole('link', { name: 'Users' })).toHaveAttribute('href', '/admin/users');
    expect(screen.getByRole('link', { name: 'Overview' })).toHaveAttribute('href', '/admin');
    const menu = screen.getByRole('button', { name: 'Menu' });
    expect(menu).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(menu);
    expect(menu).toHaveAttribute('aria-expanded', 'true');
    expect(document.documentElement).toHaveAttribute('data-theme'); // the device's theme, also without the reading sidebar
  });

  it('gives the overview headings', async () => {
    vi.spyOn(api.admin, 'getOverview').mockResolvedValue({ users: { users: 5, apiKeys: 3, locked: 1 } });
    renderToolScreen(<OverviewDashboard />);
    expect(await screen.findByText('3 keys · 1 locked')).toBeInTheDocument();
    expect(screen.getAllByRole('heading', { level: 2 }).map((h) => h.textContent)).toEqual(['Status', 'System metrics']);
    vi.restoreAllMocks();
  });
});

describe('cells', () => {
  beforeEach(() => vi.useFakeTimers({ now: new Date('2026-06-20T12:00:00Z') }));
  afterEach(() => vi.useRealTimers());

  it('writes a time as an age within a day, else as a date, and says never', () => {
    renderToolScreen(<><When at="2026-06-20T10:00:00Z" /><When at="2026-06-01T10:00:00Z" /><When at={null} never="Never" /></>);
    const [recent, old] = document.querySelectorAll('time');
    expect(recent).toHaveTextContent('2h ago');
    expect(old).toHaveTextContent(/2026/);
    expect(screen.getByText('Never')).toBeInTheDocument();
  });

  it('names a few of a selection and counts the rest', () => {
    expect(nameList(['a', 'b'])).toBe('a, b');
    expect(nameList(['a', 'b', 'c'], 2)).toBe('a, b and 1 more');
  });
});
