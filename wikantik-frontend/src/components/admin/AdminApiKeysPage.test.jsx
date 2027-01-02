import { screen, fireEvent, waitFor, within } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import AdminApiKeysPage from './AdminApiKeysPage';
import { api } from '../../api/client';
import { MemoryRouter } from 'react-router-dom';

const activeKey = {
    id: 1,
    principalLogin: 'alice',
    label: 'laptop',
    scope: 'tools',
    fingerprint: 'abcdef012345',
    createdAt: '2026-04-01T10:00:00Z',
    createdBy: 'admin',
    lastUsedAt: '2026-04-18T12:00:00Z',
    revokedAt: null,
    revokedBy: null,
    active: true,
};

const activeKey2 = {
    id: 3,
    principalLogin: 'charlie',
    label: 'ci-runner',
    scope: 'mcp_admin',
    legacyScope: true,
    fingerprint: 'deadbeef1234',
    createdAt: '2026-04-05T10:00:00Z',
    createdBy: 'admin',
    lastUsedAt: null,
    revokedAt: null,
    revokedBy: null,
    active: true,
};

const revokedKey = {
    id: 2,
    principalLogin: 'bob',
    label: null,
    scope: 'mcp_admin',
    fingerprint: 'ffffffffffff',
    createdAt: '2026-04-02T10:00:00Z',
    createdBy: 'admin',
    lastUsedAt: null,
    revokedAt: '2026-04-04T12:00:00Z',
    revokedBy: 'admin',
    active: false,
};

describe('AdminApiKeysPage', () => {
    beforeEach(() => {
        vi.spyOn(api.admin, 'listApiKeys').mockResolvedValue({
            keys: [activeKey, revokedKey],
        });
    });

    afterEach(() => {
        vi.restoreAllMocks();
    });

    it('hides revoked keys by default and reveals them when the toggle flips', async () => {
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);

        expect(await screen.findByText('alice')).toBeInTheDocument();
        expect(screen.queryByText('bob')).not.toBeInTheDocument();

        fireEvent.click(screen.getByLabelText(/Show revoked/i));
        expect(screen.getByText('bob')).toBeInTheDocument();
    });

    it('offers every current scope in the generate form', async () => {
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        fireEvent.click(await screen.findByRole('button', { name: /\+ Generate Key/i }));
        const values = Array.from(screen.getByRole('combobox', { name: 'Scope' }).querySelectorAll('option')).map((o) => o.value);
        expect(values).toEqual(['tools', 'mcp_read', 'mcp_agent', 'mcp_admin', 'all', 'attest']);
    });

    it('labels and describes the attest scope', async () => {
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        fireEvent.click(await screen.findByRole('button', { name: /\+ Generate Key/i }));
        expect(screen.queryByText(/records design approvals/i)).not.toBeInTheDocument();
        expect(screen.getByRole('option', { name: 'Attest (record design approvals)' })).toHaveValue('attest');
        fireEvent.change(screen.getByRole('combobox', { name: 'Scope' }), { target: { value: 'attest' } });
        expect(screen.getByText(/records design approvals/i)).toHaveTextContent('not even All');
    });

    it('marks a key stored under the legacy mcp scope name', async () => {
        api.admin.listApiKeys.mockResolvedValue({ keys: [activeKey, activeKey2] });
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        const row = (await screen.findByText('charlie')).closest('tr');
        expect(row.textContent).toContain("legacy 'mcp'");
        expect(screen.getByText('alice').closest('tr').textContent).not.toContain('legacy');
    });

    it('renders fingerprint but never the full hash', async () => {
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();
        expect(screen.getByText(/abcdef012345/)).toBeInTheDocument();
        expect(screen.queryByText(/abcdef0123456789/)).not.toBeInTheDocument();
    });

    it('shows Active/Revoked badges and hides Revoke button for revoked keys', async () => {
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        const activeRow = screen.getByText('alice').closest('tr');
        expect(within(activeRow).getByText('Active')).toBeInTheDocument();
        expect(within(activeRow).getByRole('button', { name: /Revoke/i })).toBeInTheDocument();

        fireEvent.click(screen.getByLabelText(/Show revoked/i));
        const revokedRow = screen.getByText('bob').closest('tr');
        expect(within(revokedRow).getByText('Revoked')).toBeInTheDocument();
        expect(within(revokedRow).queryByRole('button', { name: /Revoke/i })).not.toBeInTheDocument();
    });

    it('shows the empty-state message when no keys are returned', async () => {
        api.admin.listApiKeys.mockResolvedValueOnce({ keys: [] });
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText(/No API keys found/i)).toBeInTheDocument();
    });

    it('surfaces a list error in the banner', async () => {
        api.admin.listApiKeys.mockRejectedValueOnce(new Error('boom'));
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('boom')).toBeInTheDocument();
    });

    it('generate flow reveals plaintext token exactly once and refreshes the list', async () => {
        const create = vi.spyOn(api.admin, 'createApiKey').mockResolvedValue({
            id: 99,
            principalLogin: 'alice',
            label: 'new',
            scope: 'tools',
            fingerprint: '0123456789ab',
            createdAt: '2026-04-19T09:00:00Z',
            active: true,
            token: 'wkk_plaintext-once',
        });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        fireEvent.click(screen.getByRole('button', { name: /\+ Generate Key/i }));

        fireEvent.change(screen.getByPlaceholderText(/testbot/i), { target: { value: 'alice' } });
        fireEvent.change(screen.getByPlaceholderText(/OpenWebUI/i), { target: { value: 'new' } });
        fireEvent.change(screen.getByRole('combobox', { name: 'Scope' }), { target: { value: 'tools' } });

        fireEvent.click(screen.getByRole('button', { name: /^Generate$/i }));

        await waitFor(() => expect(create).toHaveBeenCalledWith({
            principalLogin: 'alice', label: 'new', scope: 'tools',
        }));

        // Plaintext reveal must be visible after create
        expect(screen.getByText('wkk_plaintext-once')).toBeInTheDocument();
        expect(screen.getByText(/only time you will see the plaintext/i)).toBeInTheDocument();

        // List reloads: listApiKeys called twice (initial + post-create)
        expect(api.admin.listApiKeys).toHaveBeenCalledTimes(2);

        // Dismissing the reveal hides the token
        fireEvent.click(screen.getByRole('button', { name: /I've saved it/i }));
        expect(screen.queryByText('wkk_plaintext-once')).not.toBeInTheDocument();
    });

    it('keeps the generate modal open and shows an error when the API rejects', async () => {
        vi.spyOn(api.admin, 'createApiKey').mockRejectedValue(
            Object.assign(new Error('principalLogin is required'), { status: 400 })
        );

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        fireEvent.click(screen.getByRole('button', { name: /\+ Generate Key/i }));
        fireEvent.change(screen.getByPlaceholderText(/testbot/i), { target: { value: 'x' } });
        fireEvent.click(screen.getByRole('button', { name: /^Generate$/i }));

        expect(await screen.findByText(/principalLogin is required/i)).toBeInTheDocument();
        // Modal stays open after failure so the operator can retry.
        expect(screen.getByRole('button', { name: /^Generate$/i })).toBeInTheDocument();
    });

    it('revoke flow opens confirmation, calls API, and refreshes the list', async () => {
        const revoke = vi.spyOn(api.admin, 'revokeApiKey').mockResolvedValue({ success: true, id: 1 });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        const row = screen.getByText('alice').closest('tr');
        fireEvent.click(within(row).getByRole('button', { name: /Revoke/i }));

        // Confirmation modal must identify the key being revoked
        expect(screen.getByText(/Revoke API Key/i)).toBeInTheDocument();
        expect(screen.getByText(/HTTP 403/)).toBeInTheDocument();

        fireEvent.click(screen.getByRole('button', { name: /Revoke Key/i }));

        await waitFor(() => expect(revoke).toHaveBeenCalledWith(1));
        expect(api.admin.listApiKeys).toHaveBeenCalledTimes(2);
    });

    it('cancel on the revoke dialog does not call the API', async () => {
        const revoke = vi.spyOn(api.admin, 'revokeApiKey').mockResolvedValue({ success: true });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        const row = screen.getByText('alice').closest('tr');
        fireEvent.click(within(row).getByRole('button', { name: /Revoke/i }));
        fireEvent.click(screen.getByRole('button', { name: /Cancel/i }));

        expect(revoke).not.toHaveBeenCalled();
        expect(screen.queryByText(/Revoke API Key/i)).not.toBeInTheDocument();
    });
});

describe('AdminApiKeysPage — bulk-revoke', () => {
    beforeEach(() => {
        vi.spyOn(api.admin, 'listApiKeys').mockResolvedValue({
            keys: [activeKey, activeKey2, revokedKey],
        });
    });

    afterEach(() => {
        vi.restoreAllMocks();
    });

    it('selecting rows surfaces the bulk-action bar', async () => {
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        // Select alice's row checkbox
        const row = screen.getByText('alice').closest('tr');
        fireEvent.click(within(row).getByRole('checkbox'));

        // Selection bar should appear with count and Revoke bulk action
        expect(await screen.findByText(/1 selected/i)).toBeInTheDocument();
        const toolbar = screen.getByRole('toolbar', { name: /Bulk actions/i });
        expect(within(toolbar).getByRole('button', { name: /^Revoke$/i })).toBeInTheDocument();
    });

    it('bulk-revoke happy path: calls bulkApiKeyAction and updates state', async () => {
        const bulkRevoke = vi.spyOn(api.admin, 'bulkApiKeyAction').mockResolvedValue({
            succeeded: ['1'],
            failed: [],
            status: 'completed',
            message: '1 of 1 keys revoked',
        });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        // Select alice
        const aliceRow = screen.getByText('alice').closest('tr');
        fireEvent.click(within(aliceRow).getByRole('checkbox'));

        expect(await screen.findByText(/1 selected/i)).toBeInTheDocument();
        const toolbar = screen.getByRole('toolbar', { name: /Bulk actions/i });
        fireEvent.click(within(toolbar).getByRole('button', { name: /^Revoke$/i }));

        // Confirm modal should show
        expect(await screen.findByText(/Revoke API Keys/i)).toBeInTheDocument();
        fireEvent.click(screen.getByRole('button', { name: /Revoke Keys/i }));

        await waitFor(() => expect(bulkRevoke).toHaveBeenCalledWith('revoke', ['1']));
        // AdminTable's success toast prefers `result.message` from the server when present.
        expect(await screen.findByText(/1 of 1 keys revoked/i)).toBeInTheDocument();
    });

    it('bulk-revoke partial failure: shows failed count in result banner', async () => {
        const bulkRevoke = vi.spyOn(api.admin, 'bulkApiKeyAction').mockResolvedValue({
            succeeded: ['1'],
            failed: [{ id: '3', error: 'Key not found or already revoked' }],
            status: 'completed',
            message: '1 of 2 keys revoked',
        });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        // Select alice and charlie
        const aliceRow = screen.getByText('alice').closest('tr');
        const charlieRow = screen.getByText('charlie').closest('tr');
        fireEvent.click(within(aliceRow).getByRole('checkbox'));
        fireEvent.click(within(charlieRow).getByRole('checkbox'));

        expect(await screen.findByText(/2 selected/i)).toBeInTheDocument();
        const toolbar = screen.getByRole('toolbar', { name: /Bulk actions/i });
        fireEvent.click(within(toolbar).getByRole('button', { name: /^Revoke$/i }));

        expect(await screen.findByText(/Revoke API Keys/i)).toBeInTheDocument();
        fireEvent.click(screen.getByRole('button', { name: /Revoke Keys/i }));

        await waitFor(() => expect(bulkRevoke).toHaveBeenCalledWith('revoke', expect.arrayContaining(['1', '3'])));
        expect(await screen.findByText(/1 failed/i)).toBeInTheDocument();
    });

    it('cancel on the bulk confirm dialog does not call the API', async () => {
        const bulkRevoke = vi.spyOn(api.admin, 'bulkApiKeyAction').mockResolvedValue({
            succeeded: [],
            failed: [],
            status: 'completed',
            message: '0 of 1 keys revoked',
        });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        const aliceRow = screen.getByText('alice').closest('tr');
        fireEvent.click(within(aliceRow).getByRole('checkbox'));

        expect(await screen.findByText(/1 selected/i)).toBeInTheDocument();
        const toolbar = screen.getByRole('toolbar', { name: /Bulk actions/i });
        fireEvent.click(within(toolbar).getByRole('button', { name: /^Revoke$/i }));

        expect(await screen.findByText(/Revoke API Keys/i)).toBeInTheDocument();
        fireEvent.click(screen.getByRole('button', { name: /Cancel/i }));

        expect(bulkRevoke).not.toHaveBeenCalled();
    });

    it('per-row Revoke button still works after AdminTable adoption', async () => {
        const revoke = vi.spyOn(api.admin, 'revokeApiKey').mockResolvedValue({ success: true, id: 1 });

        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        expect(await screen.findByText('alice')).toBeInTheDocument();

        const aliceRow = screen.getByText('alice').closest('tr');
        fireEvent.click(within(aliceRow).getByRole('button', { name: /Revoke/i }));

        expect(screen.getByText(/Revoke API Key/i)).toBeInTheDocument();
        fireEvent.click(screen.getByRole('button', { name: /Revoke Key/i }));

        await waitFor(() => expect(revoke).toHaveBeenCalledWith(1));
        expect(api.admin.listApiKeys).toHaveBeenCalledTimes(2);
    });
});


describe('AdminApiKeysPage — a program limited to one page type', () => {
    afterEach(() => vi.restoreAllMocks());

    it('sends the type with the subject and shows it on the row', async () => {
        const program = { ...activeKey, id: 9, label: 'svc-oncall', kind: 'service', subject: 'sub-1', fingerprint: null, pageType: 'runbook' };
        vi.spyOn(api.admin, 'listApiKeys').mockResolvedValue({ keys: [program] });
        const make = vi.spyOn(api.admin, 'createApiKey').mockResolvedValue(program);
        renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
        const row = (await screen.findByText('svc-oncall')).closest('tr');
        expect(within(row).getByText('runbook pages only')).toBeInTheDocument();
        fireEvent.click(screen.getByRole('button', { name: '+ Generate Key' }));
        fireEvent.change(screen.getByLabelText('Principal (login)'), { target: { value: 'dora' } });
        fireEvent.change(screen.getByLabelText('Subject at the identity provider'), { target: { value: 'sub-1' } });
        fireEvent.change(screen.getByLabelText('May read'), { target: { value: 'runbook' } });
        fireEvent.click(screen.getByRole('button', { name: 'Generate' }));
        await waitFor(() => expect(make).toHaveBeenCalledWith(
            { principalLogin: 'dora', label: '', scope: 'tools', subject: 'sub-1', pageType: 'runbook' }));
    });
});
