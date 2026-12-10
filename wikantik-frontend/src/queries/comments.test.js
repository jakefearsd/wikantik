import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import { commentKeys, useCommentThreads, useCreateThread, useResolveThread, fetchMentionableUsers } from './comments';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';
import { queryClient as appClient } from '../queryClient';
import { api } from '../api/client';

vi.mock('../api/client', () => ({
  api: {
    listCommentThreads: vi.fn(), createCommentThread: vi.fn(), addCommentReply: vi.fn(),
    deleteCommentThread: vi.fn(), resolveCommentThread: vi.fn(), reopenCommentThread: vi.fn(),
    listMentionableUsers: vi.fn(),
  },
}));

beforeEach(() => { vi.resetAllMocks(); appClient.clear(); });

describe('commentKeys', () => {
  it('threads(name)', () => expect(commentKeys.threads('A')).toEqual(['comments', 'A', 'threads']));
});

describe('comment threads', () => {
  it('creating a thread refetches the thread list', async () => {
    api.listCommentThreads.mockResolvedValueOnce({ threads: [], mentions: {} })
      .mockResolvedValue({ threads: [{ id: 'T1', status: 'open', comments: [] }], mentions: {} });
    api.createCommentThread.mockResolvedValue({});
    const wrapper = queryClientWrapper();
    const { result } = renderHook(() => ({ q: useCommentThreads('A'), c: useCreateThread('A') }), { wrapper });
    await waitFor(() => expect(result.current.q.data).toEqual({ threads: [], mentions: {} }));
    await act(async () => { await result.current.c.mutateAsync({ text: 'hi' }); });
    expect(api.createCommentThread).toHaveBeenCalledWith('A', { text: 'hi' });
    await waitFor(() => expect(result.current.q.data.threads).toHaveLength(1));
    expect(api.listCommentThreads).toHaveBeenCalledTimes(2);
    expect(api.listCommentThreads).toHaveBeenCalledWith('A', 'all');
  });

  it('a failed resolve restores the thread status', async () => {
    const thread = { id: 'T1', status: 'open', comments: [] };
    api.listCommentThreads.mockResolvedValue({ threads: [thread], mentions: {} });
    let rejectResolve;
    api.resolveCommentThread.mockImplementation(() => new Promise((_, rej) => { rejectResolve = rej; }));
    const client = createTestQueryClient();
    const { result } = renderHook(() => ({ q: useCommentThreads('A'), r: useResolveThread('A') }),
      { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(result.current.q.data.threads[0].status).toBe('open'));
    let p;
    act(() => { p = result.current.r.mutateAsync('T1').catch(() => {}); });
    await waitFor(() => expect(result.current.q.data.threads[0].status).toBe('resolved'));
    await act(async () => { rejectResolve(new Error('no')); await p; });
    await waitFor(() => expect(result.current.q.data.threads[0].status).toBe('open'));
  });
});

describe('fetchMentionableUsers', () => {
  it('returns the users and caches per query for a minute', async () => {
    api.listMentionableUsers.mockResolvedValue({ users: [{ id: 'u' }] });
    expect(await fetchMentionableUsers('al')).toEqual([{ id: 'u' }]);
    expect(await fetchMentionableUsers('al')).toEqual([{ id: 'u' }]);
    expect(api.listMentionableUsers).toHaveBeenCalledTimes(1);
    expect(appClient.getQueryData(['users', 'mentionable', 'al'])).toBeDefined();
  });
  it('errors become [] with a warning', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.listMentionableUsers.mockRejectedValue(new Error('x'));
    expect(await fetchMentionableUsers('zz')).toEqual([]);
    expect(warn).toHaveBeenCalled();
  });
});
