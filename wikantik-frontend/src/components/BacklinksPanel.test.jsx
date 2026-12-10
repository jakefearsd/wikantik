import { describe, it, expect, vi, beforeEach } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';

vi.mock('../api/client', () => ({
  api: { getBacklinks: vi.fn() },
}));

import BacklinksPanel from './BacklinksPanel';
import { api } from '../api/client';
import { renderWithQueryClient } from '../test/queryClient';

const renderPanel = (pageName = 'TargetPage') =>
  renderWithQueryClient(
    <MemoryRouter>
      <BacklinksPanel pageName={pageName} />
    </MemoryRouter>
  );

beforeEach(() => {
  vi.clearAllMocks();
  api.getBacklinks.mockResolvedValue({ name: 'TargetPage', backlinks: [], count: 0 });
});

describe('BacklinksPanel', () => {
  it('shows emptyText when there are no backlinks and emptyText is given', async () => {
    renderWithQueryClient(<MemoryRouter><BacklinksPanel pageName="T" emptyText="No backlinks yet" /></MemoryRouter>);
    expect(await screen.findByText('No backlinks yet')).toBeInTheDocument();
  });

  it('lists pages that link to this page', async () => {
    api.getBacklinks.mockResolvedValue({
      name: 'TargetPage',
      backlinks: ['Alpha', 'Beta'],
      count: 2,
    });
    renderPanel();
    expect(await screen.findByRole('link', { name: 'Alpha' })).toHaveAttribute('href', '/wiki/Alpha');
    expect(screen.getByRole('link', { name: 'Beta' })).toHaveAttribute('href', '/wiki/Beta');
  });

  it('renders nothing when there are no backlinks', async () => {
    const { container } = renderPanel();
    // Give the resolved (empty) promise a tick to settle.
    await waitFor(() => expect(api.getBacklinks).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('renders nothing (degrades silently) when the API errors', async () => {
    api.getBacklinks.mockRejectedValue(new Error('boom'));
    const { container } = renderPanel();
    await waitFor(() => expect(api.getBacklinks).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('does not call the API without a page name', () => {
    renderWithQueryClient(
      <MemoryRouter>
        <BacklinksPanel />
      </MemoryRouter>
    );
    expect(api.getBacklinks).not.toHaveBeenCalled();
  });

  it('M13: with emptyText, shows Loading while pending and never claims "No backlinks yet" early', async () => {
    let resolve;
    api.getBacklinks.mockReturnValue(new Promise((r) => { resolve = r; }));
    renderWithQueryClient(<MemoryRouter><BacklinksPanel pageName="T" emptyText="No backlinks yet" /></MemoryRouter>);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByText('No backlinks yet')).toBeNull();
    resolve({ backlinks: [] });
    expect(await screen.findByText('No backlinks yet')).toBeInTheDocument();
  });

  it('M13: a failure is logged with context and (with emptyText) shown as unavailable', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.getBacklinks.mockRejectedValue(new Error('boom'));
    renderWithQueryClient(<MemoryRouter><BacklinksPanel pageName="T" emptyText="No backlinks yet" /></MemoryRouter>);
    expect(await screen.findByText('Backlinks unavailable')).toBeInTheDocument();
    expect(warn).toHaveBeenCalledWith('[backlinks] could not load backlinks for', 'T', 'boom');
    warn.mockRestore();
  });

  it('backlinks of page A are not shown while page B loads', async () => {
    api.getBacklinks.mockImplementation((n) =>
      n === 'A' ? Promise.resolve({ backlinks: ['FromA'] }) : new Promise(() => {}));
    const ui = (p) => <MemoryRouter><BacklinksPanel pageName={p} emptyText="No backlinks yet" /></MemoryRouter>;
    const { rerender } = renderWithQueryClient(ui('A'));
    expect(await screen.findByRole('link', { name: 'FromA' })).toBeInTheDocument();
    rerender(ui('B'));
    expect(screen.queryByRole('link', { name: 'FromA' })).toBeNull();
    expect(screen.getByText('Loading…')).toBeInTheDocument();
  });
});
