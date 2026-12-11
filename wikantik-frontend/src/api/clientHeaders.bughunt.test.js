import { describe, it, expect, beforeEach, vi } from 'vitest';
import { api } from './client.js';

describe('request() header merging (bughunt S3)', () => {
  beforeEach(() => {
    global.fetch = vi.fn().mockResolvedValue({
      ok: true, status: 204, statusText: 'ok',
      headers: { get: () => null }, json: async () => ({}),
    });
  });

  it('keeps the default Accept header when a caller supplies its own headers', async () => {
    await api.connectors.setCredential('c1', 'token', 'secret');
    const init = global.fetch.mock.calls[0][1];
    expect(init.headers['Content-Type']).toBe('text/plain');
    expect(init.headers.Accept).toBe('application/json');
  });
});
