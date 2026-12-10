import { describe, it, expect, vi, beforeEach } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';

vi.mock('../api/client', () => ({
  api: { getSimilarPages: vi.fn() },
}));

import SimilarPagesPanel from './SimilarPagesPanel';
import { api } from '../api/client';
import { renderWithQueryClient } from '../test/queryClient';

const renderPanel = (pageName = 'SourcePage') =>
  renderWithQueryClient(
    <MemoryRouter>
      <SimilarPagesPanel pageName={pageName} />
    </MemoryRouter>
  );

beforeEach(() => {
  vi.clearAllMocks();
  api.getSimilarPages.mockResolvedValue({ similar: [] });
});

describe('SimilarPagesPanel', () => {
  it('lists similar pages with links', async () => {
    api.getSimilarPages.mockResolvedValue({
      similar: [{ name: 'Alpha' }, { name: 'Beta' }],
    });
    renderPanel();
    expect(await screen.findByRole('link', { name: 'Alpha' })).toHaveAttribute('href', '/wiki/Alpha');
    expect(screen.getByRole('link', { name: 'Beta' })).toHaveAttribute('href', '/wiki/Beta');
    expect(api.getSimilarPages).toHaveBeenCalledWith('SourcePage', 5);
  });

  it('renders nothing when there are no similar pages', async () => {
    const { container } = renderPanel();
    await waitFor(() => expect(api.getSimilarPages).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('renders nothing (degrades silently) when the API errors', async () => {
    api.getSimilarPages.mockRejectedValue(new Error('boom'));
    const { container } = renderPanel();
    await waitFor(() => expect(api.getSimilarPages).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
  });

  it('does not call the API without a page name', () => {
    renderWithQueryClient(
      <MemoryRouter>
        <SimilarPagesPanel />
      </MemoryRouter>
    );
    expect(api.getSimilarPages).not.toHaveBeenCalled();
  });

  it('keeps the previous page list until the new page list arrives', async () => {
    let resolveB;
    api.getSimilarPages.mockImplementation((n) =>
      n === 'A' ? Promise.resolve({ similar: [{ name: 'SimA' }] }) : new Promise((r) => { resolveB = r; }));
    const ui = (p) => <MemoryRouter><SimilarPagesPanel pageName={p} /></MemoryRouter>;
    const { rerender } = renderWithQueryClient(ui('A'));
    expect(await screen.findByRole('link', { name: 'SimA' })).toBeInTheDocument();
    rerender(ui('B'));
    await waitFor(() => expect(api.getSimilarPages).toHaveBeenCalledWith('B', 5));
    expect(screen.getByRole('link', { name: 'SimA' })).toBeInTheDocument();
    resolveB({ similar: [{ name: 'SimB' }] });
    expect(await screen.findByRole('link', { name: 'SimB' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'SimA' })).toBeNull();
  });
});
