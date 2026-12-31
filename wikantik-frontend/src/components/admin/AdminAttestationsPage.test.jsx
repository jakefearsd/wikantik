import { screen, fireEvent, waitFor, within } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { MemoryRouter } from 'react-router-dom';
import AdminAttestationsPage from './AdminAttestationsPage';
import { api } from '../../api/client';

const live = {
  id: 2, kind: 'approved', canonicalId: '01LIVE', slug: 'OldName', version: 3, bodyHash: 'v1:abc',
  withdraws: null, by: { name: 'Dana Okafor', ref: 'kc:1' }, note: 'fine', at: '2026-12-30T10:00:00Z',
  recordedAt: '2026-12-30T10:00:01Z',
  source: { product: 'wikantikwork', item: 'PLAT-3', url: 'https://work.example.com/PLAT-3' },
  keyOwner: 'work-key', idempotencyKey: 'idem-1', requestHash: 'ffff',
  pageExists: true, pageName: 'Design Page', currentVersion: 5, textStatus: 'present',
};
const gone = {
  ...live, id: 1, canonicalId: '01GONE', slug: 'GonePage', pageExists: false, pageName: 'GonePage',
  currentVersion: null, textStatus: 'missing',
};

const answer = (attestations, hasMore = false) => ({ attestations, limit: 50, offset: 0, hasMore });

const show = () => renderWithQueryClient(<MemoryRouter><AdminAttestationsPage /></MemoryRouter>);

const rowOf = async (text) => (await screen.findByText(text)).closest('tr');

describe('AdminAttestationsPage', () => {
  beforeEach(() => {
    vi.spyOn(api.admin, 'listAttestations').mockResolvedValue(answer([live, gone]));
    vi.spyOn(api.admin, 'releaseAttestations').mockResolvedValue({ canonicalId: '01LIVE', released: 2 });
    vi.spyOn(api.admin, 'deleteAttestations').mockResolvedValue({ canonicalId: '01GONE', deleted: 1 });
  });

  afterEach(() => vi.restoreAllMocks());

  it('lists the records and links an existing page to the recorded version in its history', async () => {
    show();
    const row = await rowOf('Design Page');
    expect(within(row).getByRole('link', { name: 'v3' })).toHaveAttribute('href', '/diff/Design%20Page?from=3&to=5');
    expect(within(row).getByText('Dana Okafor')).toBeInTheDocument();
    expect(within(row).getByText('present')).toBeInTheDocument();
    expect(row).toHaveTextContent('kc:1');
    expect(row).toHaveTextContent('work-key');
    const goneRow = await rowOf('GonePage');
    expect(within(goneRow).queryByRole('link', { name: 'v3' })).not.toBeInTheDocument();
    expect(within(goneRow).getByText('gone')).toBeInTheDocument();
  });

  it('sends the chosen filters and pages with the offset', async () => {
    api.admin.listAttestations.mockResolvedValue(answer([live], true));
    show();
    await rowOf('Design Page');
    fireEvent.change(screen.getByLabelText('Page'), { target: { value: 'Design Page' } });
    fireEvent.change(screen.getByLabelText('Kind'), { target: { value: 'approved' } });
    fireEvent.change(screen.getByLabelText('Product'), { target: { value: 'wikantikwork' } });
    fireEvent.change(screen.getByLabelText('Page is gone'), { target: { value: 'true' } });
    fireEvent.change(screen.getByLabelText('Text status'), { target: { value: 'differs' } });
    fireEvent.click(screen.getByRole('button', { name: 'Filter' }));
    await waitFor(() => expect(api.admin.listAttestations).toHaveBeenLastCalledWith(
      {
        page: 'Design Page', kind: 'approved', product: 'wikantikwork', orphaned: 'true', textStatus: 'differs',
        limit: 50, offset: 0,
      },
      expect.anything(),
    ));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled());
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    await waitFor(() => expect(api.admin.listAttestations).toHaveBeenLastCalledWith(
      expect.objectContaining({ offset: 50 }), expect.anything(),
    ));
  });

  it('releases a page only with a note, then reloads and says how many', async () => {
    show();
    const row = await rowOf('Design Page');
    expect(within(row).queryByRole('button', { name: 'Delete records' })).not.toBeInTheDocument();
    fireEvent.click(within(row).getByRole('button', { name: 'Release page' }));
    const dialog = screen.getByRole('dialog');
    const confirm = within(dialog).getByRole('button', { name: 'Release' });
    expect(confirm).toBeDisabled();
    fireEvent.change(within(dialog).getByLabelText('Note'), { target: { value: '   ' } });
    expect(confirm).toBeDisabled();
    fireEvent.change(within(dialog).getByLabelText('Note'), { target: { value: 'legal asked' } });
    fireEvent.click(confirm);
    await waitFor(() => expect(api.admin.releaseAttestations).toHaveBeenCalledWith('01LIVE', 'legal asked'));
    expect(await screen.findByRole('status')).toHaveTextContent('Released 2 attestations');
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(api.admin.listAttestations.mock.calls.length).toBeGreaterThan(1);
  });

  it('deletes the records of a gone page after a confirmation', async () => {
    show();
    const row = await rowOf('GonePage');
    expect(within(row).queryByRole('button', { name: 'Release page' })).not.toBeInTheDocument();
    fireEvent.click(within(row).getByRole('button', { name: 'Delete records' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancel' }));
    expect(api.admin.deleteAttestations).not.toHaveBeenCalled();

    fireEvent.click(within(row).getByRole('button', { name: 'Delete records' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete' }));
    await waitFor(() => expect(api.admin.deleteAttestations).toHaveBeenCalledWith('01GONE', ''));
    expect(await screen.findByRole('status')).toHaveTextContent('Deleted 1 record');
  });

  it('keeps the dialog open and shows why when an act is refused', async () => {
    api.admin.deleteAttestations.mockRejectedValue(new Error('The page exists'));
    show();
    fireEvent.click(within(await rowOf('GonePage')).getByRole('button', { name: 'Delete records' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Delete' }));
    expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveTextContent('The page exists');
  });

  it('says the feature is off when the list call answers 404', async () => {
    api.admin.listAttestations.mockRejectedValue(Object.assign(new Error('x'), { status: 404 }));
    show();
    expect(await screen.findByText(/Attestations are switched off/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Filter' })).not.toBeInTheDocument();
  });

  it('shows another failure as an error', async () => {
    api.admin.listAttestations.mockRejectedValue(Object.assign(new Error('boom'), { status: 500 }));
    show();
    expect(await screen.findByText('boom')).toBeInTheDocument();
  });

  it('links a source URL only when it is a web address', async () => {
    api.admin.listAttestations.mockResolvedValue(answer([
      { ...live, source: { product: 'p', item: 'I-1', url: 'javascript:alert(1)' } },
    ]));
    show();
    const row = await rowOf('Design Page');
    expect(within(row).queryByRole('link', { name: 'I-1' })).not.toBeInTheDocument();
  });
});
