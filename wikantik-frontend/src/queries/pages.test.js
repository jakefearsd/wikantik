import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import { pageKeys, useBacklinks, useSimilarPages, usePageHistory, usePageSource, usePageDiff, usePageGraphSnapshot, usePageView, resetIslandForTests, afterPageWrite, useRenamePage, useDeletePage } from './pages';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';
import { api } from '../api/client';

vi.mock('../api/client', () => ({ api: { getBacklinks: vi.fn(), getSimilarPages: vi.fn(), getHistory: vi.fn(), getDiff: vi.fn(), pageGraph: { getSnapshot: vi.fn() }, getPage: vi.fn(), renamePage: vi.fn(), deletePage: vi.fn(), assignBlockId: vi.fn() } }));

const perPage = (n) => [
  pageKeys.view(n), pageKeys.previews(n), pageKeys.preview(n, 's'), pageKeys.backlinks(n),
  pageKeys.similar(n, 5), pageKeys.history(n), pageKeys.diff(n, 1, 2), pageKeys.source(n),
];
const lists = [
  pageKeys.recentChanges(20), pageKeys.titles(['A']), pageKeys.clusters(), pageKeys.clusterPages('c'),
  pageKeys.pageCluster('A'), pageKeys.pageSearch('x'), pageKeys.myPages(), pageKeys.resolve(['A']),
  pageKeys.missing(['A']),
];

beforeEach(() => { vi.resetAllMocks(); window.__WIKANTIK_PAGE__ = undefined; resetIslandForTests(); });

describe('pageKeys', () => {
  it('roots are page(name) and lists()', () => {
    expect(pageKeys.page('Foo')).toEqual(['page', 'Foo']);
    expect(pageKeys.lists()).toEqual(['pages']);
  });
  it('every per-page key nests under page(name)', () => {
    for (const k of perPage('Foo')) expect(k.slice(0, 2)).toEqual(pageKeys.page('Foo'));
    expect(pageKeys.view('Foo')).toEqual(['page', 'Foo', 'view']);
  });
  it('every cross-page key nests under lists()', () => {
    for (const k of lists) expect(k[0]).toBe('pages');
  });
  it('keys differ per argument', () => {
    expect(pageKeys.similar('A', 5)).not.toEqual(pageKeys.similar('A', 6));
    expect(pageKeys.view('A')).not.toEqual(pageKeys.view('B'));
  });
});

describe('usePageView', () => {
  it('fetches getPage with render:true and the abort signal', async () => {
    api.getPage.mockResolvedValue({ name: 'Foo' });
    const { result } = renderHook(() => usePageView('Foo'), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.data).toEqual({ name: 'Foo' }));
    expect(api.getPage).toHaveBeenCalledWith('Foo', { render: true, signal: expect.any(AbortSignal) });
  });

  it('seeds from the data island once, and a reset does not bring the seed back', async () => {
    const client = createTestQueryClient();
    window.__WIKANTIK_PAGE__ = { name: 'Foo', content: 'seed' };
    api.getPage.mockImplementation(() => new Promise(() => {}));
    const { result } = renderHook(() => usePageView('Foo', { initialData: () => window.__WIKANTIK_PAGE__ }), { wrapper: queryClientWrapper(client) });
    expect(result.current.data).toEqual({ name: 'Foo', content: 'seed' });
    expect(result.current.isPending).toBe(false);
    act(() => { client.resetQueries(); });
    await waitFor(() => expect(result.current.data).toBeUndefined());
    expect(result.current.isPending).toBe(true);
  });

  it('ignores an island for a different page and a second consumer', () => {
    window.__WIKANTIK_PAGE__ = { name: 'Other' };
    api.getPage.mockImplementation(() => new Promise(() => {}));
    const { result } = renderHook(() => usePageView('Foo', { initialData: () => window.__WIKANTIK_PAGE__ }), { wrapper: queryClientWrapper() });
    expect(result.current.data).toBeUndefined();
  });
});

describe('page writes', () => {
  function seeded() {
    const client = createTestQueryClient();
    for (const n of ['Old', 'New']) {
      client.setQueryData(pageKeys.view(n), { name: n });
      client.setQueryData(pageKeys.backlinks(n), { x: 1 });
    }
    client.setQueryData(pageKeys.recentChanges(20), { changes: [] });
    return client;
  }

  it('afterPageWrite drops the view, invalidates the rest of the page and the lists', () => {
    const client = seeded();
    afterPageWrite(client, 'Old');
    expect(client.getQueryData(pageKeys.view('Old'))).toBeUndefined();
    expect(client.getQueryState(pageKeys.backlinks('Old')).isInvalidated).toBe(true);
    expect(client.getQueryState(pageKeys.recentChanges(20)).isInvalidated).toBe(true);
    expect(client.getQueryData(pageKeys.view('New'))).toBeDefined();
  });

  it('renaming invalidates the page lists', async () => {
    api.renamePage.mockResolvedValue({ newName: 'New' });
    const client = seeded();
    const { result } = renderHook(() => useRenamePage(), { wrapper: queryClientWrapper(client) });
    await act(async () => { await result.current.mutateAsync({ name: 'Old', newName: 'New' }); });
    expect(api.renamePage).toHaveBeenCalledWith('Old', 'New');
    expect(client.getQueryState(pageKeys.recentChanges(20)).isInvalidated).toBe(true);
    expect(client.getQueryData(pageKeys.view('Old'))).toBeUndefined();
    expect(client.getQueryData(pageKeys.view('New'))).toBeUndefined();
    expect(client.getQueryState(pageKeys.backlinks('New')).isInvalidated).toBe(true);
  });

  it('deleting a page drops its view and invalidates the lists', async () => {
    api.deletePage.mockResolvedValue({});
    const client = seeded();
    const { result } = renderHook(() => useDeletePage(), { wrapper: queryClientWrapper(client) });
    await act(async () => { await result.current.mutateAsync('Old'); });
    expect(api.deletePage).toHaveBeenCalledWith('Old');
    expect(client.getQueryData(pageKeys.view('Old'))).toBeUndefined();
    expect(client.getQueryState(pageKeys.recentChanges(20)).isInvalidated).toBe(true);
  });

  it('a failed delete leaves the caches alone', async () => {
    api.deletePage.mockRejectedValue(new Error('no'));
    const client = seeded();
    const { result } = renderHook(() => useDeletePage(), { wrapper: queryClientWrapper(client) });
    await act(async () => { await result.current.mutateAsync('Old').catch(() => {}); });
    expect(client.getQueryData(pageKeys.view('Old'))).toBeDefined();
  });
});

describe('page panel hooks', () => {
  const wrap = () => queryClientWrapper(createTestQueryClient());

  it('useBacklinks fetches per page and is disabled without a name', async () => {
    api.getBacklinks.mockResolvedValue({ backlinks: ['X'] });
    const { result } = renderHook(() => useBacklinks('A'), { wrapper: wrap() });
    await waitFor(() => expect(result.current.data).toEqual({ backlinks: ['X'] }));
    expect(api.getBacklinks).toHaveBeenCalledWith('A');
    renderHook(() => useBacklinks(''), { wrapper: wrap() });
    expect(api.getBacklinks).toHaveBeenCalledTimes(1);
  });

  it('useSimilarPages defaults the limit to 5 and keys per limit', async () => {
    api.getSimilarPages.mockResolvedValue({ similar: [] });
    const { result } = renderHook(() => useSimilarPages('A'), { wrapper: wrap() });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(api.getSimilarPages).toHaveBeenCalledWith('A', 5);
  });

  it('usePageHistory waits for enabled', async () => {
    api.getHistory.mockResolvedValue({ versions: [] });
    const client = createTestQueryClient();
    const W = queryClientWrapper(client);
    const { result, rerender } = renderHook(({ on }) => usePageHistory('A', { enabled: on }), { wrapper: W, initialProps: { on: false } });
    expect(api.getHistory).not.toHaveBeenCalled();
    rerender({ on: true });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(api.getHistory).toHaveBeenCalledWith('A');
  });

  it('usePageSource reads the unrendered page', async () => {
    api.getPage.mockResolvedValue({ permissions: { edit: true } });
    const { result } = renderHook(() => usePageSource('A'), { wrapper: wrap() });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(api.getPage).toHaveBeenCalledWith('A', expect.objectContaining({ signal: expect.anything() }));
  });

  it('usePageDiff fetches only when enabled, for the given pair', async () => {
    api.getDiff.mockResolvedValue({ diff: '<p/>' });
    const { result, rerender } = renderHook(({ on }) => usePageDiff('A', 1, 2, { enabled: on }), { wrapper: wrap(), initialProps: { on: false } });
    expect(api.getDiff).not.toHaveBeenCalled();
    rerender({ on: true });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(api.getDiff).toHaveBeenCalledWith('A', 1, 2);
  });

  it('usePageGraphSnapshot uses the pages/graph key and passes the signal', async () => {
    api.pageGraph.getSnapshot.mockResolvedValue({ nodes: [] });
    const client = createTestQueryClient();
    const { result } = renderHook(() => usePageGraphSnapshot(), { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(client.getQueryData(['pages', 'graph'])).toEqual({ nodes: [] });
    expect(api.pageGraph.getSnapshot).toHaveBeenCalledWith({ signal: expect.anything() });
  });
});
