import { describe, it, expect } from 'vitest';
import { queryClient } from './queryClient';

describe('the app QueryClient defaults', () => {
  it('neither retries nor refetches on focus or reconnect (admin pages keep their local edits and fetch once)', () => {
    const q = queryClient.getDefaultOptions().queries;
    expect(q.retry).toBe(false);
    expect(q.refetchOnWindowFocus).toBe(false);
    expect(q.refetchOnReconnect).toBe(false);
  });
});
