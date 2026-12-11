// OverviewDashboard.test.jsx
import { screen, waitFor, act } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import { MemoryRouter } from 'react-router-dom';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { api } from '../../api/client';
import OverviewDashboard from './OverviewDashboard';

vi.mock('../../api/client', () => ({ api: { admin: { getOverview: vi.fn() } } }));

const payload = {
  load: { inflight: 3, permitsMax: 390, rejected: 0 },
  users: { users: 5, apiKeys: 3, locked: 1 },
  auth: { logins: 42, failed: 3 },
  agentSurface: { hubSummaryOverlays: 7, hintFailures: 0, forAgentBytes: 1024, forAgentCount: 15 },
  contentQuality: { authoritative: 80, provisional: 15, stale: 5, noVerification: 10 },
  retrievalModes: { bm25: 100, hybrid: 250, hybridGraph: 30 },
  attachments: { provider: 'BasicAttachmentProvider', maxSize: '10MB', allowedCount: 200, forbiddenCount: 0 },
  degraded: ['retrieval'],
};

beforeEach(() => { api.admin.getOverview.mockResolvedValue(payload); });

describe('OverviewDashboard', () => {
  it('renders the status band cards from the payload', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('3 keys · 1 locked')).toBeInTheDocument();
    expect(screen.getByText('Status & action')).toBeInTheDocument();
    expect(screen.getByText('System metrics')).toBeInTheDocument();
  });

  it('renders a degraded card in its unavailable state', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    await waitFor(() => expect(screen.getAllByText(/unavailable/i).length).toBeGreaterThan(0));
  });

  it('enriched users card shows api keys and locked count', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('3 keys · 1 locked')).toBeInTheDocument();
  });

  it('enriched auth card shows failed count in meta', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('3 failed')).toBeInTheDocument();
  });

  it('enriched agentSurface card shows forAgentBytes and hintFailures in meta', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('hub overlays · 1024B avg · 0 hint fails')).toBeInTheDocument();
  });

  it('new contentQuality card renders authoritative value and breakdown meta', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('15 prov · 5 stale · 10 none')).toBeInTheDocument();
  });

  it('new retrievalModes card renders hybrid value and bm25/hybrid/graph meta', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('bm25 100 · hybrid 250 · graph 30')).toBeInTheDocument();
  });

  it('new attachments card renders provider value and maxSize/allowedCount meta', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('10MB · 200 allowed')).toBeInTheDocument();
  });

  it('D5: search tile says the percentage is of chunks, not pages', async () => {
    api.admin.getOverview.mockResolvedValue({ ...payload, searchIndex: { indexable: 1181, total: 1199, embeddingsPct: 97 } });
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('/1199 pages · 97% of chunks embedded')).toBeInTheDocument();
  });

  it('D5: attachments card never prints "undefined" when the server omits unset fields', async () => {
    api.admin.getOverview.mockResolvedValue({ ...payload, attachments: { provider: 'BasicAttachmentProvider' } });
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    const card = await screen.findByTestId('metric-card-attachments');
    await waitFor(() => expect(card).toHaveTextContent('BasicAttachmentProvider'));
    expect(card.textContent).not.toMatch(/undefined/);
  });

  it('testid: admin-overview root and metric-card-users wrapper exist', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByTestId('admin-overview')).toBeInTheDocument();
    expect(screen.getByTestId('metric-card-users')).toBeInTheDocument();
  });

  it('testid: metric-card-contentQuality, metric-card-retrievalModes, metric-card-attachments exist', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByTestId('admin-overview')).toBeInTheDocument();
    expect(screen.getByTestId('metric-card-contentQuality')).toBeInTheDocument();
    expect(screen.getByTestId('metric-card-retrievalModes')).toBeInTheDocument();
    expect(screen.getByTestId('metric-card-attachments')).toBeInTheDocument();
  });

  it('has no Knowledge Graph cards', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByTestId('admin-overview')).toBeInTheDocument();
    for (const k of ['kgProposals', 'kgSize', 'extractor', 'judge']) {
      expect(screen.queryByTestId(`metric-card-${k}`)).toBeNull();
    }
  });

  it('link card: users renders an anchor to /admin/users', async () => {
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('5')).toBeInTheDocument();
    const link = screen.getByRole('link', { name: /users/i });
    expect(link).toHaveAttribute('href', '/admin/users');
  });

  it('error state: renders error banner when API rejects', async () => {
    api.admin.getOverview.mockRejectedValueOnce(new Error('boom'));
    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
    expect(await screen.findByText('boom')).toBeInTheDocument();
    expect(document.querySelector('.error-banner')).not.toBeNull();
  });

  it('polling: calls getOverview again after POLL_MS elapses', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    api.admin.getOverview.mockResolvedValue(payload);

    renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);

    // Drain microtasks so the initial async load resolves
    await act(async () => {
      await Promise.resolve();
    });

    const callsAfterFirst = api.admin.getOverview.mock.calls.length;
    expect(callsAfterFirst).toBeGreaterThanOrEqual(1);

    // Advance past POLL_MS (20000ms) to trigger the interval callback, then drain
    await act(async () => {
      await vi.advanceTimersByTimeAsync(20001);
    });

    expect(api.admin.getOverview.mock.calls.length).toBeGreaterThanOrEqual(2);

    vi.useRealTimers();
  });

  it('polls every 20 s and the error replaces the page until the next success', async () => {
    vi.useFakeTimers();
    try {
      api.admin.getOverview.mockReset();
      api.admin.getOverview
        .mockResolvedValueOnce(payload)
        .mockRejectedValueOnce(new Error('boom'))
        .mockResolvedValue(payload);
      renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(api.admin.getOverview).toHaveBeenCalledTimes(1);
      await act(async () => { await vi.advanceTimersByTimeAsync(19000); });
      expect(api.admin.getOverview).toHaveBeenCalledTimes(1);
      await act(async () => { await vi.advanceTimersByTimeAsync(1000); });
      expect(api.admin.getOverview).toHaveBeenCalledTimes(2);
      await act(async () => { await vi.advanceTimersByTimeAsync(50); });
      expect(screen.getByText('boom')).toBeInTheDocument();
      await act(async () => { await vi.advanceTimersByTimeAsync(20000); });
      expect(api.admin.getOverview).toHaveBeenCalledTimes(3);
      await act(async () => { await vi.advanceTimersByTimeAsync(50); });
      expect(screen.queryByText('boom')).not.toBeInTheDocument();
      expect(screen.getByTestId('admin-overview')).toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });

  it('stops polling on unmount', async () => {
    vi.useFakeTimers();
    try {
      api.admin.getOverview.mockReset();
      api.admin.getOverview.mockResolvedValue(payload);
      const { unmount } = renderWithQueryClient(<MemoryRouter><OverviewDashboard /></MemoryRouter>);
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      unmount();
      await act(async () => { await vi.advanceTimersByTimeAsync(60000); });
      expect(api.admin.getOverview).toHaveBeenCalledTimes(1);
    } finally {
      vi.useRealTimers();
    }
  });
});
