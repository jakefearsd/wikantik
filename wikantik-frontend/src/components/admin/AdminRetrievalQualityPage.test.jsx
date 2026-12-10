import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { screen, waitFor, fireEvent } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import AdminRetrievalQualityPage from './AdminRetrievalQualityPage';
import { api } from '../../api/client';

// `request()` auto-unwraps single-key `{data: ...}` envelopes — mock at the
// unwrapped shape since that's what the api method returns in production.
const twoRuns = {
  recent_runs: [
    {
      query_set_id: 'core-agent-queries',
      mode: 'hybrid',
      ndcg_at_5: 0.42,
      ndcg_at_10: 0.55,
      recall_at_20: 0.71,
      mrr: 0.38,
    },
    {
      query_set_id: 'core-agent-queries',
      mode: 'hybrid',
      ndcg_at_5: 0.45,
      ndcg_at_10: 0.58,
      recall_at_20: 0.74,
      mrr: 0.40,
    },
  ],
  count: 2,
};

describe('AdminRetrievalQualityPage', () => {
  let listSpy;
  let runSpy;

  beforeEach(() => {
    listSpy = vi.spyOn(api.admin, 'listRetrievalRuns').mockResolvedValue(twoRuns);
    runSpy = vi.spyOn(api.admin, 'runRetrievalNow').mockResolvedValue({});
  });

  // Restore spies between tests: vitest 4 keeps spyOn call counts on the
  // underlying method across tests, so without this the per-test
  // toHaveBeenCalledTimes assertions see cumulative counts.
  afterEach(() => { vi.restoreAllMocks(); });

  it('renders one row per (set, mode) bucket with the latest value + sparkline', async () => {
    renderWithQueryClient(<AdminRetrievalQualityPage />);
    await screen.findByText('core-agent-queries');
    // 'hybrid' appears twice: once in the mode <option>, once in the table cell.
    expect(screen.getAllByText('hybrid').length).toBeGreaterThanOrEqual(1);
    expect(screen.getByText('0.420')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Run now/ })).toBeInTheDocument();
  });

  it('offers only live modes in the filter, but still shows retired history rows without a Run now button', async () => {
    listSpy.mockResolvedValue({
      recent_runs: [{
        query_set_id: 'core-agent-queries', mode: 'hybrid_graph',
        ndcg_at_5: 0.3, ndcg_at_10: 0.4, recall_at_20: 0.5, mrr: 0.2,
      }],
      count: 1,
    });
    renderWithQueryClient(<AdminRetrievalQualityPage />);
    // The retired mode appears as the history row's cell only, never as a filter <option>.
    expect(await screen.findByText('hybrid_graph')).toBeInTheDocument();
    expect(screen.getAllByText('hybrid_graph')).toHaveLength(1);
    expect(screen.getByRole('option', { name: 'bm25' })).toBeInTheDocument();
    expect(screen.getByRole('option', { name: 'hybrid' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Run now/ })).not.toBeInTheDocument();
  });

  it('renders the empty state when no runs exist', async () => {
    listSpy.mockResolvedValueOnce({ recent_runs: [], count: 0 });
    renderWithQueryClient(<AdminRetrievalQualityPage />);
    await screen.findByText(/No runs yet\./);
  });

  it('renders the error banner when the list call rejects', async () => {
    listSpy.mockRejectedValueOnce(new Error('upstream is down'));
    renderWithQueryClient(<AdminRetrievalQualityPage />);
    await screen.findByText('upstream is down');
  });

  it('clicking Run now POSTs with the row coordinates and re-fetches', async () => {
    renderWithQueryClient(<AdminRetrievalQualityPage />);
    await screen.findByText('core-agent-queries');
    expect(listSpy).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByRole('button', { name: /Run now/ }));

    await waitFor(() => expect(runSpy).toHaveBeenCalledWith('core-agent-queries', 'hybrid'));
    await waitFor(() => expect(listSpy).toHaveBeenCalledTimes(2));
  });

  it('changing the mode filter re-issues the list call with the mode parameter', async () => {
    renderWithQueryClient(<AdminRetrievalQualityPage />);
    await screen.findByText('core-agent-queries');
    expect(listSpy).toHaveBeenLastCalledWith({
      querySetId: undefined, mode: undefined, limit: 30,
    });

    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'bm25' } });

    await waitFor(() => expect(listSpy).toHaveBeenLastCalledWith({
      querySetId: undefined, mode: 'bm25', limit: 30,
    }));
  });
});
