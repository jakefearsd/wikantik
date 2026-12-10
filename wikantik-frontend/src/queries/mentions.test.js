import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import {
  mentionKeys, useMyMentions, useUnreadMentionCount, useMarkMentionRead, useMarkAllMentionsRead, useUnlinkedMentionScan,
} from './mentions';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';
import { api } from '../api/client';

vi.mock('../api/client', () => ({
  api: {
    listMyMentions: vi.fn(), getMyMentionsUnreadCount: vi.fn(),
    markMentionRead: vi.fn(), markAllMentionsRead: vi.fn(), scanMentions: vi.fn(),
  },
}));

const M1 = { id: 'm1', pageName: 'Foo', readAt: null };
const M2 = { id: 'm2', pageName: 'Bar', readAt: null };

beforeEach(() => { vi.resetAllMocks(); });
afterEach(() => { vi.useRealTimers(); });

describe('mentionKeys', () => {
  it('all roots every mentions query', () => {
    expect(mentionKeys.all()).toEqual(['mentions']);
    expect(mentionKeys.list('unread')).toEqual(['mentions', 'list', 'unread']);
    expect(mentionKeys.unreadCount()).toEqual(['mentions', 'unread-count']);
  });
});

describe('useUnreadMentionCount', () => {
  it('reads the count, and 0 when the response has none', async () => {
    api.getMyMentionsUnreadCount.mockResolvedValue({});
    const { result } = renderHook(() => useUnreadMentionCount(), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(result.current.data).toBe(0);
  });

  it('does not fetch when disabled', () => {
    renderHook(() => useUnreadMentionCount({ enabled: false }), { wrapper: queryClientWrapper() });
    expect(api.getMyMentionsUnreadCount).not.toHaveBeenCalled();
  });

  it('the unread count refetches when the tab becomes visible and not on an interval', async () => {
    api.getMyMentionsUnreadCount.mockResolvedValue({ count: 2 });
    renderHook(() => useUnreadMentionCount(), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(api.getMyMentionsUnreadCount).toHaveBeenCalledTimes(1));
    vi.useFakeTimers({ toFake: ['setInterval', 'setTimeout'] });
    await act(async () => { await vi.advanceTimersByTimeAsync(30 * 60_000); });
    expect(api.getMyMentionsUnreadCount).toHaveBeenCalledTimes(1);
    vi.useRealTimers();
    Object.defineProperty(document, 'visibilityState', { value: 'visible', configurable: true });
    await act(async () => { document.dispatchEvent(new Event('visibilitychange', { bubbles: true })); });
    await waitFor(() => expect(api.getMyMentionsUnreadCount).toHaveBeenCalledTimes(2));
  });
});

describe('marking mentions read', () => {
  it('marking a mention read updates the unread count', async () => {
    api.listMyMentions.mockResolvedValue({ mentions: [M1, M2] });
    api.getMyMentionsUnreadCount.mockResolvedValueOnce({ count: 2 }).mockResolvedValue({ count: 1 });
    api.markMentionRead.mockResolvedValue({ ok: true });
    const { result } = renderHook(
      () => ({ list: useMyMentions('unread'), count: useUnreadMentionCount(), mark: useMarkMentionRead() }),
      { wrapper: queryClientWrapper() },
    );
    await waitFor(() => expect(result.current.count.data).toBe(2));
    await waitFor(() => expect(result.current.list.data.mentions).toHaveLength(2));
    await act(async () => { await result.current.mark.mutateAsync('m1'); });
    expect(api.markMentionRead).toHaveBeenCalledWith('m1');
    await waitFor(() => expect(result.current.count.data).toBe(1));
  });

  it('a mark-read flips the row at once, before the request settles', async () => {
    api.listMyMentions.mockResolvedValue({ mentions: [M1, M2] });
    let resolveMark;
    api.markMentionRead.mockImplementation(() => new Promise((r) => { resolveMark = r; }));
    const { result } = renderHook(
      () => ({ list: useMyMentions('unread'), mark: useMarkMentionRead() }),
      { wrapper: queryClientWrapper() },
    );
    await waitFor(() => expect(result.current.list.data.mentions).toHaveLength(2));
    let p;
    act(() => { p = result.current.mark.mutateAsync('m1'); });
    await waitFor(() => expect(result.current.list.data.mentions[0].readAt).toBeTruthy());
    expect(result.current.list.data.mentions[1].readAt).toBeNull();
    await act(async () => { resolveMark({}); await p; });
  });

  it('a failed mark-all-read restores the list and the count', async () => {
    api.listMyMentions.mockResolvedValue({ mentions: [M1, M2] });
    api.getMyMentionsUnreadCount.mockResolvedValue({ count: 2 });
    let rejectAll;
    api.markAllMentionsRead.mockImplementation(() => new Promise((_, rej) => { rejectAll = rej; }));
    const { result } = renderHook(
      () => ({ list: useMyMentions('unread'), count: useUnreadMentionCount(), all: useMarkAllMentionsRead() }),
      { wrapper: queryClientWrapper(createTestQueryClient()) },
    );
    await waitFor(() => expect(result.current.count.data).toBe(2));
    await waitFor(() => expect(result.current.list.data.mentions).toHaveLength(2));
    let p;
    act(() => { p = result.current.all.mutateAsync().catch(() => {}); });
    await waitFor(() => expect(result.current.list.data.mentions.every((m) => m.readAt)).toBe(true));
    await act(async () => { rejectAll(new Error('no')); await p; });
    await waitFor(() => expect(result.current.list.data.mentions.map((m) => m.readAt)).toEqual([null, null]));
    await waitFor(() => expect(result.current.count.data).toBe(2));
  });
});

describe('useUnlinkedMentionScan', () => {
  it('is keyed by page and text and normalises line endings in the request', async () => {
    expect(mentionKeys.unlinked('P', 'a')).toEqual(['mentions', 'unlinked', 'P', 'a']);
    api.scanMentions.mockResolvedValue({ mentions: [{ target: 'T' }] });
    const { result } = renderHook(() => useUnlinkedMentionScan('P', 'a\r\nb'), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.data).toEqual({ mentions: [{ target: 'T' }] }));
    expect(api.scanMentions).toHaveBeenCalledWith({ page: 'P', text: 'a\nb', signal: expect.any(AbortSignal) });
  });

  it('is idle while disabled', () => {
    const { result } = renderHook(() => useUnlinkedMentionScan('P', 'a', { enabled: false }), { wrapper: queryClientWrapper() });
    expect(result.current.fetchStatus).toBe('idle');
    expect(api.scanMentions).not.toHaveBeenCalled();
  });

  it('a 503 retries after 5 s, and any other error does not retry', async () => {
    vi.useFakeTimers();
    api.scanMentions
      .mockRejectedValueOnce(Object.assign(new Error('warming'), { status: 503 }))
      .mockResolvedValueOnce({ mentions: [] });
    const { result } = renderHook(() => useUnlinkedMentionScan('P', 'a'), { wrapper: queryClientWrapper() });
    await act(async () => { await vi.advanceTimersByTimeAsync(10); });
    expect(api.scanMentions).toHaveBeenCalledTimes(1);
    expect(result.current.failureReason?.status).toBe(503);
    await act(async () => { await vi.advanceTimersByTimeAsync(4980); });
    expect(api.scanMentions).toHaveBeenCalledTimes(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(20); });
    expect(api.scanMentions).toHaveBeenCalledTimes(2);
    expect(result.current.data).toEqual({ mentions: [] });

    api.scanMentions.mockReset();
    api.scanMentions.mockRejectedValue(Object.assign(new Error('boom'), { status: 500 }));
    const other = renderHook(() => useUnlinkedMentionScan('P', 'b'), { wrapper: queryClientWrapper() });
    await act(async () => { await vi.advanceTimersByTimeAsync(20000); });
    expect(api.scanMentions).toHaveBeenCalledTimes(1);
    expect(other.result.current.isError).toBe(true);
  });

  it('an identical re-scan still delivers a new mentions array (the editor tells scans apart by identity)', async () => {
    api.scanMentions.mockResolvedValue({ mentions: [{ target: 'T' }] });
    const { result } = renderHook(() => useUnlinkedMentionScan('P', 'a'), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    const first = result.current.data.mentions;
    await act(async () => { await result.current.refetch(); });
    await waitFor(() => expect(api.scanMentions).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(result.current.data.mentions).not.toBe(first));
    expect(result.current.data.mentions).toEqual(first);
  });

  it('drops a superseded scan from the cache (the key holds the whole text)', async () => {
    api.scanMentions.mockResolvedValue({ mentions: [] });
    const client = createTestQueryClient();
    const { result, rerender } = renderHook(({ t }) => useUnlinkedMentionScan('P', t), {
      initialProps: { t: 'first text' }, wrapper: queryClientWrapper(client),
    });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    rerender({ t: 'second text' });
    await waitFor(() => expect(result.current.isPlaceholderData).toBe(false));
    expect(client.getQueryCache().find({ queryKey: mentionKeys.unlinked('P', 'first text'), exact: true })).toBeUndefined();
  });
});
