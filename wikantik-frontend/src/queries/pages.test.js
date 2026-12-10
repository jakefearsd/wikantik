import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import { pageKeys, usePageView, resetIslandForTests } from './pages';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';
import { api } from '../api/client';

vi.mock('../api/client', () => ({ api: { getPage: vi.fn() } }));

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
