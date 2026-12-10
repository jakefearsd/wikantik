import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import {
  attachmentKeys, useAttachmentList, useUploadAttachment, useRenameAttachment, useDeleteAttachment,
} from './attachments';
import { pageKeys } from './pages';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';
import { api } from '../api/client';

vi.mock('../api/client', () => ({
  api: {
    listAttachments: vi.fn(), uploadAttachment: vi.fn(), renameAttachment: vi.fn(), deleteAttachment: vi.fn(),
  },
}));

beforeEach(() => { vi.resetAllMocks(); });

describe('attachmentKeys', () => {
  it('list(name) is ["attachments", name]', () => {
    expect(attachmentKeys.list('Foo')).toEqual(['attachments', 'Foo']);
  });
});

describe('useAttachmentList', () => {
  it('flags image files and is idle without a page name', async () => {
    api.listAttachments.mockResolvedValue({ attachments: [{ fileName: 'a.PNG' }, { fileName: 'b.txt' }] });
    const { result } = renderHook(() => useAttachmentList('P'), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current.data).toEqual([
      { fileName: 'a.PNG', isImage: true }, { fileName: 'b.txt', isImage: false },
    ]));
    const idle = renderHook(() => useAttachmentList(undefined), { wrapper: queryClientWrapper() });
    expect(idle.result.current.fetchStatus).toBe('idle');
    expect(api.listAttachments).toHaveBeenCalledTimes(1);
  });
});

describe('attachment writes', () => {
  async function mounted() {
    const client = createTestQueryClient();
    api.listAttachments.mockResolvedValue({ attachments: [] });
    const spy = vi.spyOn(client, 'invalidateQueries');
    const list = renderHook(() => useAttachmentList('P'), { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(list.result.current.isSuccess).toBe(true));
    return { client, spy, list };
  }

  it.each([
    ['upload', () => useUploadAttachment('P'), 'uploadAttachment', { file: 'F', name: 'n.png' }, ['P', 'F', 'n.png']],
    ['rename', () => useRenameAttachment('P'), 'renameAttachment', { oldName: 'a', newName: 'b' }, ['P', 'a', 'b']],
    ['delete', () => useDeleteAttachment('P'), 'deleteAttachment', { name: 'a' }, ['P', 'a']],
  ])('%s invalidates the list and the page view, refetching the list once', async (_n, useHook, apiFn, vars, args) => {
    const { client, spy } = await mounted();
    api[apiFn].mockResolvedValue({ ok: true });
    const { result } = renderHook(useHook, { wrapper: queryClientWrapper(client) });
    await act(async () => { await result.current.mutateAsync(vars); });
    expect(api[apiFn]).toHaveBeenCalledWith(...args);
    expect(spy).toHaveBeenCalledWith({ queryKey: attachmentKeys.list('P') });
    expect(spy).toHaveBeenCalledWith({ queryKey: pageKeys.view('P') });
    expect(api.listAttachments).toHaveBeenCalledTimes(2);
  });
});
