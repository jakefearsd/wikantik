import { renderHook, waitFor } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { createTestQueryClient, queryClientWrapper } from '../test/queryClient';

vi.mock('../api/client', () => ({ api: { listTags: vi.fn() } }));
import { api } from '../api/client';
import { useTagSuggestions } from './useTagSuggestions';

describe('useTagSuggestions', () => {
  beforeEach(() => { vi.clearAllMocks(); });

  it('returns tag names ordered by usage count, then name', async () => {
    api.listTags.mockResolvedValue({ tags: [
      { tag: 'b-tag', count: 2 }, { tag: 'a-tag', count: 2 }, { tag: 'top', count: 9 },
    ] });
    const { result } = renderHook(() => useTagSuggestions(), { wrapper: queryClientWrapper() });
    await waitFor(() => expect(result.current).toEqual(['top', 'a-tag', 'b-tag']));
  });

  it('one listTags request serves every mount', async () => {
    api.listTags.mockResolvedValue({ tags: [{ tag: 'x', count: 1 }] });
    const client = createTestQueryClient();
    const a = renderHook(() => useTagSuggestions(), { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(a.result.current).toEqual(['x']));
    const b = renderHook(() => useTagSuggestions(), { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(b.result.current).toEqual(['x']));
    expect(api.listTags).toHaveBeenCalledTimes(1);
  });

  it('degrades to no suggestions and logs when the fetch fails; a later mount retries', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.listTags.mockRejectedValueOnce(new Error('down')).mockResolvedValueOnce({ tags: [{ tag: 'y', count: 1 }] });
    const client = createTestQueryClient();
    const { result } = renderHook(() => useTagSuggestions(), { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(warn).toHaveBeenCalled());
    expect(result.current).toEqual([]);
    const later = renderHook(() => useTagSuggestions(), { wrapper: queryClientWrapper(client) });
    await waitFor(() => expect(later.result.current).toEqual(['y']));
    warn.mockRestore();
  });
});
