import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import { searchKeys, useSearch, useTypeaheadSearch } from './search';
import { queryClientWrapper } from '../test/queryClient';
import { api } from '../api/client';

vi.mock('../api/client', () => ({ api: { search: vi.fn(), listPagesByTag: vi.fn() } }));

beforeEach(() => { vi.resetAllMocks(); });

describe('searchKeys', () => {
  it('start with the search root and differ per argument', () => {
    expect(searchKeys.query('a')[0]).toBe('search');
    expect(searchKeys.tag('a')[0]).toBe('search');
    expect(searchKeys.query('a')).not.toEqual(searchKeys.tag('a'));
    expect(searchKeys.query('a')).not.toEqual(searchKeys.query('b'));
  });
});

describe('useSearch', () => {
  it('runs a text search for 50 results with the signal', async () => {
    api.search.mockResolvedValue({ results: [{ name: 'A' }], total: 1 });
    const { result } = renderHook(() => useSearch({ query: 'foo', tag: '' }), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.data?.results).toEqual([{ name: 'A' }]));
    expect(api.search).toHaveBeenCalledWith('foo', 50, { signal: expect.any(AbortSignal) });
    expect(result.current.hasNextPage).toBe(false);
  });

  it('does nothing without a query or tag', () => {
    renderHook(() => useSearch({ query: '', tag: '' }), { wrapper: queryClientWrapper() });
    expect(api.search).not.toHaveBeenCalled();
    expect(api.listPagesByTag).not.toHaveBeenCalled();
  });

  it('tag view maps pages, then appends the next cursor page', async () => {
    api.listPagesByTag
      .mockResolvedValueOnce({ pages: [{ slug: 'A', tags: ['t'], updated: 'u' }], total: 2, next_cursor: 'C1' })
      .mockResolvedValueOnce({ pages: [{ slug: 'B' }], total: 2, next_cursor: null });
    const { result } = renderHook(() => useSearch({ query: '', tag: 't' }), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.data?.results).toHaveLength(1));
    expect(api.listPagesByTag).toHaveBeenCalledWith('t', { cursor: undefined, signal: expect.any(AbortSignal) });
    expect(result.current.data).toMatchObject({ total: 2, nextCursor: 'C1' });
    expect(result.current.hasNextPage).toBe(true);
    await act(async () => { await result.current.fetchNextPage(); });
    expect(api.listPagesByTag).toHaveBeenLastCalledWith('t', { cursor: 'C1', signal: expect.any(AbortSignal) });
    await waitFor(() => expect(result.current.data.results.map((r) => r.name)).toEqual(['A', 'B']));
    expect(result.current.data.nextCursor).toBeNull();
    expect(result.current.hasNextPage).toBe(false);
  });
});

describe('useSearch tag view revisit', () => {
  it('a remount after load-more makes one request, not one per loaded batch', async () => {
    api.listPagesByTag
      .mockResolvedValueOnce({ pages: [{ slug: 'A' }], total: 2, next_cursor: 'C1' })
      .mockResolvedValueOnce({ pages: [{ slug: 'B' }], total: 2, next_cursor: null })
      .mockResolvedValue({ pages: [{ slug: 'A' }], total: 2, next_cursor: 'C1' });
    const wrapper = queryClientWrapper();
    const first = renderHook(() => useSearch({ query: '', tag: 't' }), { wrapper });
    await waitFor(() => expect(first.result.current.data?.results).toHaveLength(1));
    await act(async () => { await first.result.current.fetchNextPage(); });
    await waitFor(() => expect(first.result.current.data.results).toHaveLength(2));
    first.unmount();
    await act(async () => { await new Promise((r) => setTimeout(r, 10)); });
    api.listPagesByTag.mockClear();
    const second = renderHook(() => useSearch({ query: '', tag: 't' }), { wrapper });
    await waitFor(() => expect(api.listPagesByTag).toHaveBeenCalled());
    await act(async () => { await new Promise((r) => setTimeout(r, 30)); });
    expect(api.listPagesByTag).toHaveBeenCalledTimes(1);
    expect(second.result.current.data?.results).toHaveLength(1);
  });
});

describe('useTypeaheadSearch', () => {
  it('asks for 8 typeahead results with the signal, only with a term', async () => {
    api.search.mockResolvedValue({ results: [{ name: 'A' }] });
    renderHook(() => useTypeaheadSearch(''), { wrapper: queryClientWrapper() });
    expect(api.search).not.toHaveBeenCalled();
    const { result } = renderHook(() => useTypeaheadSearch('foo'), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.data).toEqual({ results: [{ name: 'A' }] }));
    expect(api.search).toHaveBeenCalledWith('foo', 8, { typeahead: true, signal: expect.any(AbortSignal) });
  });
});
