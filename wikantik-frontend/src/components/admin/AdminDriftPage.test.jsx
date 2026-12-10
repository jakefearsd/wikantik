import { screen, waitFor, fireEvent, act } from '@testing-library/react';
import { renderWithQueryClient } from '../../test/queryClient';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import AdminDriftPage from './AdminDriftPage';

vi.mock('../../api/client', () => ({
  api: {
    admin: {
      getDriftSummary: vi.fn(),
      getDriftTrend: vi.fn(),
      getDriftPages: vi.fn(),
      runDriftSweep: vi.fn(),
      getDriftStatus: vi.fn(),
    },
  },
}));

import { api } from '../../api/client';

const SUMMARY = {
  sweptAt: '2026-06-09T05:00:00Z',
  pagesScanned: 120,
  durationMs: 4200,
  triggeredBy: 'scheduled',
  counts: [
    { family: 'frontmatter', code: 'status.noncanonical', severity: 'WARNING', count: 5, delta: -3 },
  ],
};

const TREND = {
  sweeps: [
    { sweptAt: '2026-06-08T05:00:00Z',
      counts: [{ family: 'frontmatter', code: 'status.noncanonical', severity: 'WARNING', count: 8 }] },
    { sweptAt: '2026-06-09T05:00:00Z',
      counts: [{ family: 'frontmatter', code: 'status.noncanonical', severity: 'WARNING', count: 5 }] },
  ],
};

beforeEach(() => {
  vi.clearAllMocks();
  api.admin.getDriftSummary.mockResolvedValue(SUMMARY);
  api.admin.getDriftTrend.mockResolvedValue(TREND);
  api.admin.getDriftStatus.mockResolvedValue({ running: false, phase: null, pagesScanned: 0, totalPages: 0 });
});

describe('AdminDriftPage', () => {
  it('renders the latest sweep summary with counts and deltas', async () => {
    renderWithQueryClient(<AdminDriftPage />);
    expect(await screen.findByText('status.noncanonical')).toBeInTheDocument();
    expect(screen.getByTestId('drift-pages-scanned')).toHaveTextContent('120');
    expect(screen.getByTestId('delta-status.noncanonical')).toHaveTextContent('-3');
  });

  it('shows the empty state before the first sweep', async () => {
    api.admin.getDriftSummary.mockResolvedValue({ sweptAt: null, counts: [] });
    api.admin.getDriftTrend.mockResolvedValue({ sweeps: [] });
    renderWithQueryClient(<AdminDriftPage />);
    expect(await screen.findByTestId('drift-empty-state')).toBeInTheDocument();
  });

  it('expanding a row fetches the live page list', async () => {
    api.admin.getDriftPages.mockResolvedValue({
      pages: [{ pageName: 'Drifty', field: 'status', severity: 'WARNING',
                code: 'status.noncanonical', message: 'Non-canonical status', suggestion: 'active' }],
    });
    renderWithQueryClient(<AdminDriftPage />);
    expect(await screen.findByText('status.noncanonical')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('expand-frontmatter|status.noncanonical'));
    expect(await screen.findByText('Drifty')).toBeInTheDocument();
    expect(api.admin.getDriftPages).toHaveBeenCalledWith('frontmatter', 'status.noncanonical');
    expect(screen.getByText(/active/)).toBeInTheDocument();
  });

  it('shows a determinate progress bar with phase label while sweeping', async () => {
    vi.useFakeTimers();
    try {
      api.admin.getDriftStatus
        .mockResolvedValueOnce({ running: false, phase: null, pagesScanned: 0, totalPages: 0 }) // mount
        .mockResolvedValueOnce({ running: true, phase: 'frontmatter', pagesScanned: 84, totalPages: 312 }) // 1st poll
        .mockResolvedValue({ running: false, phase: null, pagesScanned: 0, totalPages: 0 }); // then idle
      api.admin.runDriftSweep.mockResolvedValue({ state: 'RUNNING' });
      api.admin.getDriftSummary
        .mockResolvedValueOnce(SUMMARY)                                    // mount
        .mockResolvedValue({ ...SUMMARY, sweptAt: '2026-06-10T06:00:00Z' }); // completion check

      renderWithQueryClient(<AdminDriftPage />);
      // TanStack Query delivers results on a zero-delay timer, which the fake clock holds until advanced.
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      fireEvent.click(screen.getByTestId('drift-run-now'));
      // eslint-disable-next-line testing-library/no-unnecessary-act -- required to flush state updates with fake timers
      await act(async () => {});

      expect(screen.getByTestId('drift-progress')).toBeInTheDocument();
      expect(screen.getByTestId('drift-progress-label'))
        .toHaveTextContent('84 / 312 pages — validating frontmatter');

      await act(async () => { await vi.advanceTimersByTimeAsync(1000); });
      // eslint-disable-next-line testing-library/no-unnecessary-act -- required to flush state updates after advancing fake timers
      await act(async () => {});
      expect(screen.queryByTestId('drift-progress')).not.toBeInTheDocument();
      expect(screen.getByTestId('drift-run-now')).toBeEnabled();
    } finally {
      vi.useRealTimers();
    }
  });

  it('detects an in-flight sweep on mount and shows the bar', async () => {
    api.admin.getDriftStatus.mockResolvedValue(
      { running: true, phase: 'frontmatter', pagesScanned: 10, totalPages: 50 });
    renderWithQueryClient(<AdminDriftPage />);
    expect(await screen.findByTestId('drift-progress')).toBeInTheDocument();
    expect(screen.getByTestId('drift-run-now')).toBeDisabled();
    expect(screen.getByTestId('drift-progress-label'))
      .toHaveTextContent('10 / 50 pages — validating frontmatter');
  });

  it('shows the page-level error when the initial load fails', async () => {
    api.admin.getDriftSummary.mockRejectedValue(new Error('boom'));
    renderWithQueryClient(<AdminDriftPage />);
    expect(await screen.findByText('boom')).toBeInTheDocument();
  });

  it('run-now surfaces a 409 as "already running" and re-enables the button', async () => {
    const err = new Error('conflict');
    err.status = 409;
    api.admin.runDriftSweep.mockRejectedValue(err);
    renderWithQueryClient(<AdminDriftPage />);
    await waitFor(() => expect(screen.getByTestId('drift-run-now')).toBeEnabled());

    fireEvent.click(screen.getByTestId('drift-run-now'));
    expect(await screen.findByText('A sweep is already running.')).toBeInTheDocument();
    expect(screen.getByTestId('drift-run-now')).toBeEnabled();
  });

  it('surfaces a failed sweep instead of hanging the progress bar', async () => {
    // Sweep fails server-side: status returns running:false with a lastError, and sweptAt never advances.
    api.admin.getDriftStatus
      .mockResolvedValueOnce({ running: false, phase: null, pagesScanned: 0, totalPages: 0, lastError: null }) // mount
      .mockResolvedValue({ running: false, phase: null, pagesScanned: 0, totalPages: 0,
        lastError: 'drift sweep persistence failed' });
    api.admin.runDriftSweep.mockResolvedValue({ state: 'RUNNING' });
    api.admin.getDriftSummary.mockResolvedValue(SUMMARY); // sweptAt stays put

    renderWithQueryClient(<AdminDriftPage />);
    await waitFor(() => expect(screen.getByTestId('drift-run-now')).toBeEnabled());

    fireEvent.click(screen.getByTestId('drift-run-now'));
    expect(await screen.findByText(/Sweep failed: drift sweep persistence failed/)).toBeInTheDocument();
    expect(screen.getByTestId('drift-run-now')).toBeEnabled();
    expect(screen.queryByTestId('drift-progress')).not.toBeInTheDocument();
  });

  describe('status poll timing', () => {
    const tick = (ms) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
    afterEach(() => { vi.useRealTimers(); });
    const startSweep = async () => {
      api.admin.runDriftSweep.mockResolvedValue({ state: 'RUNNING' });
      const view = renderWithQueryClient(<AdminDriftPage />);
      await tick(0);
      fireEvent.click(screen.getByTestId('drift-run-now'));
      await tick(0);
      return view;
    };

    it('polls every second, ignores a transient error and gives up after 120 polls', async () => {
      vi.useFakeTimers();
      // mount: idle; then every poll: idle with no new sweep (startup window) except one error
      api.admin.getDriftStatus
        .mockResolvedValueOnce({ running: false })
        .mockRejectedValueOnce(new Error('blip'))
        .mockResolvedValue({ running: false });
      await startSweep();
      const polls = () => api.admin.getDriftStatus.mock.calls.length - 1;
      expect(polls()).toBe(1);
      await tick(1000);
      expect(polls()).toBe(2);
      await tick(10000);
      expect(polls()).toBe(12);
      await tick(120000);
      expect(polls()).toBe(120);
      expect(screen.getByText(/did not complete within 2 minutes/)).toBeInTheDocument();
      expect(screen.getByTestId('drift-run-now')).toBeEnabled();
    });

    it('stops polling on unmount', async () => {
      vi.useFakeTimers();
      api.admin.getDriftStatus
        .mockResolvedValueOnce({ running: false })
        .mockResolvedValue({ running: true, phase: 'frontmatter', pagesScanned: 1, totalPages: 9 });
      const { unmount } = await startSweep();
      const before = api.admin.getDriftStatus.mock.calls.length;
      unmount();
      await tick(10000);
      expect(api.admin.getDriftStatus).toHaveBeenCalledTimes(before);
    });
  });
});
