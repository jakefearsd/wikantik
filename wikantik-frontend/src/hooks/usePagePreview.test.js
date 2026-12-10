import { describe, it, expect, vi, beforeEach } from 'vitest';
vi.mock('../api/client', () => ({ api: { getPagePreview: vi.fn() } }));
import { api } from '../api/client';
import { queryClient } from '../queryClient';
import { pageKeys } from '../queries/pages';
import { loadPreview, evictPreview } from './usePagePreview';

describe('page preview cache (in the query cache)', () => {
  beforeEach(() => { vi.clearAllMocks(); queryClient.clear(); });

  it('a preview is fetched once and then served from cache', async () => {
    api.getPagePreview.mockResolvedValue({ name: 'A', title: 'A', excerpt: 'x' });
    expect(await loadPreview('A', null)).toEqual({ status: 'ok', data: { name: 'A', title: 'A', excerpt: 'x' } });
    await loadPreview('A', null);
    expect(api.getPagePreview).toHaveBeenCalledTimes(1);
    expect(queryClient.getQueryData(pageKeys.preview('A', null))).toEqual(
      { status: 'ok', data: { name: 'A', title: 'A', excerpt: 'x' } });
  });

  it('caches a 404 as missing', async () => {
    api.getPagePreview.mockRejectedValue(Object.assign(new Error('nf'), { status: 404 }));
    expect(await loadPreview('Gone', null)).toEqual({ status: 'missing' });
    expect(await loadPreview('Gone', null)).toEqual({ status: 'missing' });
    expect(api.getPagePreview).toHaveBeenCalledTimes(1);
  });

  it('a non-404 failure is not cached', async () => {
    api.getPagePreview.mockRejectedValueOnce(Object.assign(new Error('boom'), { status: 500 }))
      .mockResolvedValueOnce({ name: 'B' });
    await expect(loadPreview('B', null)).rejects.toThrow('boom');
    expect(queryClient.getQueryData(pageKeys.preview('B', null))).toBeUndefined();
    expect((await loadPreview('B', null)).status).toBe('ok');
    expect(api.getPagePreview).toHaveBeenCalledTimes(2);
  });

  it('evictPreview drops every section of a page', async () => {
    api.getPagePreview.mockResolvedValue({ name: 'C' });
    await loadPreview('C', null);
    await loadPreview('C', 'usage');
    evictPreview('C');
    await loadPreview('C', null);
    expect(api.getPagePreview).toHaveBeenCalledTimes(3);
  });

  it('evictPreview removes previews but not a mounted page view', async () => {
    api.getPagePreview.mockResolvedValue({ name: 'F' });
    queryClient.setQueryData(pageKeys.view('F'), { name: 'F', body: 'view' });
    await loadPreview('F', null);
    expect(queryClient.getQueryData(pageKeys.preview('F', null))).toBeDefined();
    evictPreview('F');
    expect(queryClient.getQueryData(pageKeys.preview('F', null))).toBeUndefined();
    expect(queryClient.getQueryData(pageKeys.view('F'))).toEqual({ name: 'F', body: 'view' });
  });

  it('passes the section through', async () => {
    api.getPagePreview.mockResolvedValue({ name: 'D' });
    await loadPreview('D', 'setup');
    expect(api.getPagePreview).toHaveBeenCalledWith('D', expect.objectContaining({ section: 'setup' }));
  });
});
