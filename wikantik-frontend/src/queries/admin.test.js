import { describe, it, expect, vi, afterEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import { useAdminResource } from './admin';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';

function setup(hook, initialProps) {
  const client = createTestQueryClient();
  const utils = renderHook(hook, { wrapper: queryClientWrapper(client), initialProps });
  return { client, ...utils };
}

describe('useAdminResource', () => {
  it('first load: loading with no data, then the data', async () => {
    const { result } = setup(() => useAdminResource(['t', 1], () => Promise.resolve(['a'])));
    expect(result.current.loading).toBe(true);
    expect(result.current.data).toBeNull();
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.data).toEqual(['a']);
    expect(result.current.error).toBeNull();
  });

  it('reload is silent: data stays and loading stays false, then the new data lands', async () => {
    const fetcher = vi.fn().mockResolvedValueOnce(1).mockResolvedValueOnce(2);
    const { result } = setup(() => useAdminResource(['t', 2], fetcher));
    await waitFor(() => expect(result.current.loading).toBe(false));
    const seen = [];
    let reloading;
    act(() => { reloading = result.current.reload(); });
    seen.push([result.current.loading, result.current.data]);
    await act(async () => { await reloading; });
    await waitFor(() => expect(result.current.data).toBe(2));
    seen.push([result.current.loading, result.current.data]);
    expect(seen).toEqual([[false, 1], [false, 2]]);
  });

  it('a key change keeps the previous data and loading false by default', async () => {
    const fetcher = vi.fn();
    let resolveNext;
    fetcher.mockImplementation(() => new Promise((r) => { resolveNext = r; }));
    const { result, rerender } = setup(({ k }) => useAdminResource(['t', 3, k], fetcher), { k: 1 });
    await act(async () => { resolveNext('one'); });
    await waitFor(() => expect(result.current.data).toBe('one'));
    rerender({ k: 2 });
    expect(result.current.loading).toBe(false);
    expect(result.current.data).toBe('one');
    await act(async () => { resolveNext('two'); });
    await waitFor(() => expect(result.current.data).toBe('two'));
  });

  it('with refetchShowsLoading a key change sets loading and clears error until the new key loads', async () => {
    const calls = [];
    const fetcher = vi.fn(() => new Promise((resolve, reject) => calls.push({ resolve, reject })));
    const { result, rerender } = setup(
      ({ k }) => useAdminResource(['t', 4, k], fetcher, { refetchShowsLoading: true }), { k: 1 });
    await waitFor(() => expect(calls).toHaveLength(1));
    await act(async () => { calls[0].reject(new Error('bad')); });
    await waitFor(() => expect(result.current.error).toBe('bad'));
    expect(result.current.loading).toBe(false);
    rerender({ k: 2 });
    expect(result.current.loading).toBe(true);
    expect(result.current.error).toBeNull();
    await waitFor(() => expect(calls).toHaveLength(2));
    await act(async () => { calls[1].resolve('ok'); });
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.data).toBe('ok');
    act(() => { result.current.reload(); });
    expect(result.current.loading).toBe(false);
  });

  it('reports a failure as the message string, an empty message as empty, a non-error as its string form', async () => {
    const a = setup(() => useAdminResource(['t', 5], () => Promise.reject(new Error('boom'))));
    await waitFor(() => expect(a.result.current.loading).toBe(false));
    expect(a.result.current.error).toBe('boom');
    expect(a.result.current.data).toBeNull();
    const b = setup(() => useAdminResource(['t', 6], () => Promise.reject(new Error(''))));
    await waitFor(() => expect(b.result.current.loading).toBe(false));
    expect(b.result.current.error).toBe('');
    const c = setup(() => useAdminResource(['t', 7], () => Promise.reject('offline')));
    await waitFor(() => expect(c.result.current.loading).toBe(false));
    expect(c.result.current.error).toBe('offline');
  });

  it('a successful reload clears an earlier error', async () => {
    const fetcher = vi.fn().mockRejectedValueOnce(new Error('x')).mockResolvedValueOnce('ok');
    const { result } = setup(() => useAdminResource(['t', 8], fetcher));
    await waitFor(() => expect(result.current.error).toBe('x'));
    await act(async () => { await result.current.reload(); });
    await waitFor(() => expect(result.current.error).toBeNull());
    expect(result.current.data).toBe('ok');
  });

  it('setData writes the cache, in value and updater form', async () => {
    const { result, client } = setup(() => useAdminResource(['t', 9], () => Promise.resolve(1)));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => result.current.setData(9));
    await waitFor(() => expect(result.current.data).toBe(9));
    expect(client.getQueryData(['t', 9])).toBe(9);
    act(() => result.current.setData((old) => old + 1));
    await waitFor(() => expect(result.current.data).toBe(10));
    expect(client.getQueryData(['t', 9])).toBe(10);
  });

  it('reload resolves and never rejects, even when the fetch fails', async () => {
    const fetcher = vi.fn().mockResolvedValueOnce(1).mockRejectedValueOnce(new Error('later'));
    const { result } = setup(() => useAdminResource(['t', 10], fetcher));
    await waitFor(() => expect(result.current.loading).toBe(false));
    await act(async () => { await expect(result.current.reload()).resolves.toBeUndefined(); });
    await waitFor(() => expect(result.current.error).toBe('later'));
  });

  it('hands the fetcher an AbortSignal, aborted when the query is cancelled by unmount', async () => {
    let signal;
    const fetcher = vi.fn((s) => { signal = s; return new Promise(() => {}); });
    const { unmount } = setup(() => useAdminResource(['t', 11], fetcher));
    await waitFor(() => expect(signal).toBeInstanceOf(AbortSignal));
    expect(signal.aborted).toBe(false);
    unmount();
    expect(signal.aborted).toBe(true);
  });

  it("a stale key's late result never replaces the current key's data", async () => {
    const calls = {};
    const fetcher = (k) => () => new Promise((resolve) => { calls[k] = resolve; });
    const { result, rerender } = setup(({ k }) => useAdminResource(['t', 12, k], fetcher(k)), { k: 1 });
    rerender({ k: 2 });
    await waitFor(() => expect(calls[2]).toBeTypeOf('function'));
    await act(async () => { calls[2]('new'); });
    await waitFor(() => expect(result.current.data).toBe('new'));
    await act(async () => { calls[1]('old'); });
    await new Promise((r) => setTimeout(r, 20));
    expect(result.current.data).toBe('new');
  });

  describe('refetchInterval', () => {
    afterEach(() => { vi.useRealTimers(); });

    it('refetchInterval polls', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: false });
      const fetcher = vi.fn().mockResolvedValue('x');
      setup(() => useAdminResource(['t', 'poll'], fetcher, { refetchInterval: 1000 }));
      await act(async () => { await vi.advanceTimersByTimeAsync(10); });
      expect(fetcher).toHaveBeenCalledTimes(1);
      await act(async () => { await vi.advanceTimersByTimeAsync(1000); });
      expect(fetcher.mock.calls.length).toBeGreaterThanOrEqual(2);
    });

    it('without refetchInterval nothing polls', async () => {
      vi.useFakeTimers({ shouldAdvanceTime: false });
      const fetcher = vi.fn().mockResolvedValue('x');
      setup(() => useAdminResource(['t', 'nopoll'], fetcher));
      await act(async () => { await vi.advanceTimersByTimeAsync(10); });
      await act(async () => { await vi.advanceTimersByTimeAsync(5000); });
      expect(fetcher).toHaveBeenCalledTimes(1);
    });
  });
});
