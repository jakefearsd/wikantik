import { screen, fireEvent } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import { describe, it, expect, vi, afterEach } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import AdminApiKeysPage from './AdminApiKeysPage';
import { api } from '../../api/client';

describe('AdminApiKeysPage generate-key modal accessible names (bughunt)', () => {
  afterEach(() => vi.restoreAllMocks());

  it('associates the Principal, Label and Scope labels with their controls', async () => {
    vi.spyOn(api.admin, 'listApiKeys').mockResolvedValue({ keys: [] });
    renderWithQueryClient(<MemoryRouter><AdminApiKeysPage /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: /\+ Generate Key/i }));
    expect(screen.getByLabelText(/^principal/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/^label/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/^scope/i)).toBeInTheDocument();
  });
});
