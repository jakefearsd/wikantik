import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import AdminApiKeysPage from '../../components/admin/AdminApiKeysPage';
import { renderToolScreen } from '../../test/toolScreen';
import { api } from '../../api/client';

const key = (id, principalLogin, label, more) => ({ id, principalLogin, label, scope: 'tools', fingerprint: `abc${id}`, createdAt: '2026-04-01T10:00:00Z', lastUsedAt: null, active: true, ...more });
const KEYS = [key(1, 'alice', 'laptop'), key(3, 'charlie', 'ci-runner', { scope: 'mcp_admin', legacyScope: true }), key(2, 'bob', null, { active: false })];

beforeEach(() => {
  vi.spyOn(api.admin, 'listApiKeys').mockResolvedValue({ keys: KEYS });
  vi.spyOn(api.admin, 'revokeApiKey').mockResolvedValue({});
  vi.spyOn(api.admin, 'bulkApiKeyAction').mockResolvedValue({ succeeded: ['1', '3'], failed: [], status: 'completed', message: '2 keys revoked' });
});
afterEach(() => vi.restoreAllMocks());

const open = async () => { renderToolScreen(<AdminApiKeysPage />); await screen.findByText('laptop'); };
const dialog = () => within(screen.getByRole('dialog'));
const press = (name, where = screen) => fireEvent.click(where.getByRole('button', { name }));
const askToRevoke = (name) => { press(`More actions for ${name}`); fireEvent.click(screen.getByRole('menuitem', { name: 'Revoke' })); };

describe('API keys in the design system', () => {
  it('lists the keys in use; revoked ones on demand, with no act', async () => {
    await open();
    expect(screen.queryByText('bob')).toBeNull();
    expect(screen.getByText('abc1…')).toBeInTheDocument();
    expect(screen.getByText('Old name')).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText('Show revoked'));
    const revoked = (await screen.findByText('bob')).closest('tr');
    expect(within(revoked).getByText('Revoked')).toHaveClass('ui-lozenge');
    expect(within(revoked).queryByRole('button')).toBeNull();
  });

  it.each([['whom it runs as', 'Alice', 'laptop'], ['its label', 'ci-run', 'ci-runner'], ['its scope', 'mcp_admin', 'ci-runner']])(
    'finds a key by %s, and only that one', async (_, text, label) => {
      await open();
      fireEvent.change(screen.getByPlaceholderText('Filter keys…'), { target: { value: text } });
      expect(screen.getAllByRole('row').slice(1)).toEqual([screen.getByText(label).closest('tr')]);
    });

  it('makes a key and shows it once; only its button closes it', async () => {
    const created = { ...key(9, 'dora', 'new'), token: 'wkk_secret', internalBaseUrl: 'http://wiki.lan:8080' };
    const make = vi.spyOn(api.admin, 'createApiKey').mockResolvedValue(created);
    await open();
    press('New API key');
    fireEvent.change(dialog().getByLabelText(/Runs as/), { target: { value: 'dora' } });
    fireEvent.change(dialog().getByLabelText('Label'), { target: { value: 'new' } });
    fireEvent.change(dialog().getByLabelText('Scope'), { target: { value: 'attest' } });
    expect(dialog().getByText(/records design approvals/)).toBeInTheDocument();
    press('Create key', dialog());
    expect(await screen.findByText('wkk_secret')).toBeInTheDocument();
    expect(make).toHaveBeenCalledWith({ principalLogin: 'dora', label: 'new', scope: 'attest' });
    expect(dialog().getByText('http://wiki.lan:8080')).toBeInTheDocument();
    fireEvent(screen.getByRole('dialog'), new Event('cancel', { cancelable: true }));
    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    expect(screen.getByText('wkk_secret')).toBeInTheDocument();
    press('I have saved it');
    expect(screen.queryByText('wkk_secret')).toBeNull();
  });

  it('registers a program that brings an access token: no secret is made, so none is shown', async () => {
    const program = key(9, 'dora', 'svc-oncall', { scope: 'mcp_agent', kind: 'service', subject: 'sub-1', fingerprint: null });
    const make = vi.spyOn(api.admin, 'createApiKey').mockResolvedValue(program);
    await open();
    press('New API key');
    fireEvent.change(dialog().getByLabelText(/Runs as/), { target: { value: 'dora' } });
    fireEvent.change(dialog().getByLabelText(/Subject/), { target: { value: 'sub-1' } });
    fireEvent.change(dialog().getByLabelText('Scope'), { target: { value: 'mcp_agent' } });
    api.admin.listApiKeys.mockResolvedValue({ keys: [...KEYS, program] });
    press('Create key', dialog());
    const row = (await screen.findByText('svc-oncall')).closest('tr');
    expect(within(row).getByText('Access token')).toHaveAttribute('title', 'Subject sub-1');
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(make).toHaveBeenCalledWith({ principalLogin: 'dora', label: '', scope: 'mcp_agent', subject: 'sub-1' });
  });

  it('may limit a program to one page type, and says so on its row', async () => {
    const program = key(9, 'dora', 'svc-oncall', { scope: 'mcp_read', kind: 'service', subject: 'sub-1', pageType: 'runbook', fingerprint: null });
    const make = vi.spyOn(api.admin, 'createApiKey').mockResolvedValue(program);
    await open();
    press('New API key');
    expect(dialog().getByLabelText('May read')).toHaveDisplayValue('All pages its scope allows');
    fireEvent.change(dialog().getByLabelText(/Runs as/), { target: { value: 'dora' } });
    fireEvent.change(dialog().getByLabelText(/Subject/), { target: { value: 'sub-1' } });
    fireEvent.change(dialog().getByLabelText('May read'), { target: { value: 'runbook' } });
    api.admin.listApiKeys.mockResolvedValue({ keys: [...KEYS, program] });
    press('Create key', dialog());
    const row = (await screen.findByText('svc-oncall')).closest('tr');
    expect(within(row).getByText('runbook pages only')).toBeInTheDocument();
    expect(make).toHaveBeenCalledWith({ principalLogin: 'dora', label: '', scope: 'tools', subject: 'sub-1', pageType: 'runbook' });
  });

  it('sends no page type for a key', async () => {
    const make = vi.spyOn(api.admin, 'createApiKey').mockResolvedValue({ ...key(9, 'dora', 'new'), token: 'wkk_secret' });
    await open();
    press('New API key');
    fireEvent.change(dialog().getByLabelText(/Runs as/), { target: { value: 'dora' } });
    fireEvent.change(dialog().getByLabelText('May read'), { target: { value: 'runbook' } });
    press('Create key', dialog());
    expect(await screen.findByText('wkk_secret')).toBeInTheDocument();
    expect(make).toHaveBeenCalledWith({ principalLogin: 'dora', label: '', scope: 'tools' });
  });

  it('copies the key, and says so when it cannot', async () => {
    const writeText = vi.fn().mockResolvedValueOnce().mockRejectedValueOnce(new Error('denied'));
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    vi.spyOn(api.admin, 'createApiKey').mockResolvedValue({ ...key(9, 'dora', ''), token: 'wkk_secret' });
    await open();
    press('New API key');
    fireEvent.change(dialog().getByLabelText(/Runs as/), { target: { value: 'dora' } });
    press('Create key', dialog());
    fireEvent.click(await screen.findByRole('button', { name: 'Copy key' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Copied' }));
    expect(writeText).toHaveBeenCalledWith('wkk_secret');
    expect(await dialog().findByRole('alert')).toHaveTextContent('could not be copied');
    vi.unstubAllGlobals();
  });

  it('keeps the form open with the reason when the server refuses a key', async () => {
    vi.spyOn(api.admin, 'createApiKey').mockRejectedValue(new Error('No such user: nobody'));
    await open();
    press('New API key');
    fireEvent.change(dialog().getByLabelText(/Runs as/), { target: { value: 'nobody' } });
    press('Create key', dialog());
    expect(await dialog().findByRole('alert')).toHaveTextContent('No such user: nobody');
  });

  it('asks before it revokes, and names the key and its user', async () => {
    await open();
    askToRevoke('laptop');
    expect(screen.getByRole('dialog', { name: 'Revoke laptop?' })).toHaveTextContent('alice');
    press('Cancel', dialog());
    expect(api.admin.revokeApiKey).not.toHaveBeenCalled();
    askToRevoke('laptop');
    press('Revoke key', dialog());
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(api.admin.revokeApiKey).toHaveBeenCalledWith(1);
  });

  it('keeps the question open with the reason when revoking fails', async () => {
    api.admin.revokeApiKey.mockRejectedValue(new Error('The database is away.'));
    await open();
    askToRevoke('laptop');
    press('Revoke key', dialog());
    expect(await dialog().findByRole('alert')).toHaveTextContent('The database is away.');
  });

  it('revokes the selected keys after asking', async () => {
    await open();
    fireEvent.click(screen.getByLabelText('Select laptop'));
    fireEvent.click(screen.getByLabelText('Select ci-runner'));
    press('Revoke', within(screen.getByRole('toolbar')));
    expect(screen.getByRole('dialog')).toHaveTextContent('laptop (alice)');
    press('Revoke keys', dialog());
    expect(await screen.findByText('2 keys revoked')).toBeInTheDocument();
    expect(api.admin.bulkApiKeyAction).toHaveBeenCalledWith('revoke', expect.arrayContaining(['1', '3']));
  });

  it('offers the first key when there is none', async () => {
    api.admin.listApiKeys.mockResolvedValue({ keys: [] });
    renderToolScreen(<AdminApiKeysPage />);
    expect(await screen.findByText('Every API key in use is listed here.')).toBeInTheDocument();
    expect(screen.getAllByRole('button', { name: 'New API key' })).toHaveLength(2);
  });
});
