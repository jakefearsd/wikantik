import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import MyApiKeys from './MyApiKeys';
import { api } from '../api/client';
import { useAuth } from '../hooks/useAuth';
import { MemoryRouter } from 'react-router-dom';

vi.mock('../hooks/useAuth', () => ({ useAuth: vi.fn() }));

vi.mock('../api/client', () => ({
  api: { self: {
    listApiKeys: vi.fn(),
    createApiKey: vi.fn(),
    rotateApiKey: vi.fn(),
    revokeApiKey: vi.fn(),
  } },
}));

const KEYS = [
  { id: 1, label: 'laptop', scope: 'tools', createdAt: '2026-06-01T10:00:00Z', lastUsedAt: '2026-06-18T14:40:00Z' },
  { id: 2, label: null, scope: 'mcp_admin', legacyScope: true, createdAt: '2026-06-02T10:00:00Z', lastUsedAt: null },
];

beforeEach(() => {
  vi.clearAllMocks();
  api.self.listApiKeys.mockResolvedValue({ keys: KEYS });
  useAuth.mockReturnValue({ user: { authenticated: true, roles: ['Authenticated'] } });
});

async function openScopeOptions() {
  render(<MemoryRouter><MyApiKeys /></MemoryRouter>);
  await screen.findByText('laptop');
  fireEvent.click(screen.getByRole('button', { name: /new key/i }));
  return within(screen.getByRole('combobox')).getAllByRole('option').map((o) => o.value);
}

describe('MyApiKeys', () => {
  it('lists the user’s keys', async () => {
    render(<MemoryRouter><MyApiKeys /></MemoryRouter>);
    await screen.findByText('laptop');
    expect(screen.getByText('tools')).toBeInTheDocument();
  });

  it('generates a key and reveals the token once', async () => {
    api.self.createApiKey.mockResolvedValue({ id: 3, label: 'ci', scope: 'all', token: 'wkk_SECRET' });
    render(<MemoryRouter><MyApiKeys /></MemoryRouter>);
    await screen.findByText('laptop');

    // Toolbar "+ New key" opens the form; the form's "Generate key" submit does the work.
    fireEvent.click(screen.getByRole('button', { name: /new key/i }));
    fireEvent.click(screen.getByRole('button', { name: /generate key/i }));
    // Reveal modal shows the token once.
    expect(await screen.findByText('wkk_SECRET')).toBeInTheDocument();
    expect(api.self.createApiKey).toHaveBeenCalled();
  });

  it('revokes a key after confirmation', async () => {
    api.self.revokeApiKey.mockResolvedValue({ success: true, id: 1 });
    render(<MemoryRouter><MyApiKeys /></MemoryRouter>);
    await screen.findByText('laptop');

    // The row's "Revoke" opens a confirm whose primary button is "Revoke key".
    const row = screen.getByText('laptop').closest('tr');
    fireEvent.click(within(row).getByRole('button', { name: /revoke/i }));
    fireEvent.click(await screen.findByRole('button', { name: /revoke key/i }));
    await waitFor(() => expect(api.self.revokeApiKey).toHaveBeenCalledWith(1));
  });

  it('marks a key stored under the legacy mcp scope name', async () => {
    render(<MemoryRouter><MyApiKeys /></MemoryRouter>);
    const cell = (await screen.findByText('mcp_admin')).closest('td');
    expect(within(cell).getByText(/legacy 'mcp'/)).toBeInTheDocument();
    const toolsCell = screen.getByText('tools', { selector: 'code' }).closest('td');
    expect(within(toolsCell).queryByText(/legacy/)).toBeNull();
  });

  it('offers no Rotate on an attest key, which only the admin key screen reissues', async () => {
    api.self.listApiKeys.mockResolvedValue({ keys: [
      ...KEYS, { id: 9, label: 'work approvals', scope: 'attest', createdAt: '2026-12-31T10:00:00Z', lastUsedAt: null },
    ] });
    render(<MemoryRouter><MyApiKeys /></MemoryRouter>);
    const row = (await screen.findByText('work approvals')).closest('tr');
    expect(within(row).queryByRole('button', { name: 'Rotate' })).toBeNull();
    expect(within(row).getByRole('button', { name: 'Revoke' })).toBeInTheDocument();
    expect(within(row).getByText(/reissued by an administrator/i)).toBeInTheDocument();
    const laptop = screen.getByText('laptop').closest('tr');
    expect(within(laptop).getByRole('button', { name: 'Rotate' })).toBeInTheDocument();
  });

  it('offers a non-admin the self-service scopes', async () => {
    expect(await openScopeOptions()).toEqual(['tools', 'mcp_read']);
  });

  it('offers an admin every scope', async () => {
    useAuth.mockReturnValue({ user: { authenticated: true, roles: ['Authenticated', 'Admin'] } });
    expect(await openScopeOptions()).toEqual(['tools', 'mcp_read', 'mcp_agent', 'mcp_admin', 'all']);
  });
});
