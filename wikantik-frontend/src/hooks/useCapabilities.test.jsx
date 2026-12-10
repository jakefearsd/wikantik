import { describe, it, expect, vi, beforeEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';

vi.mock('../api/client', () => ({
  api: { getCapabilities: vi.fn(), getUser: vi.fn(), logout: vi.fn() },
}));

import { QueryClientProvider } from '@tanstack/react-query';
import { CapabilitiesProvider, useCapabilities } from './useCapabilities';
import { AuthProvider, useAuth } from './useAuth';
import { api } from '../api/client';
import { queryClientWrapper } from '../test/queryClient';
import { queryClient as appClient } from '../queryClient';

const DEFAULT_CAPABILITIES = {
  hybridSearch: true,
  genaiMode: 'full',
  connectors: true,
  citations: true,
};

beforeEach(() => {
  vi.clearAllMocks();
});

describe('useCapabilities outside a provider', () => {
  it('does not throw and returns fail-open defaults', () => {
    const { result } = renderHook(() => useCapabilities());
    expect(result.current).toEqual({ capabilities: DEFAULT_CAPABILITIES, loading: false });
  });
});

describe('CapabilitiesProvider', () => {
  let Providers; // a fresh client per test: capabilities never go stale, so a shared one would serve test 1's answer
  beforeEach(() => { Providers = queryClientWrapper(); });
  const wrapper = ({ children }) => <Providers><CapabilitiesProvider>{children}</CapabilitiesProvider></Providers>;

  it('starts loading with fail-open defaults before the fetch resolves', () => {
    api.getCapabilities.mockReturnValue(new Promise(() => {})); // never resolves
    const { result } = renderHook(() => useCapabilities(), { wrapper });

    expect(result.current.loading).toBe(true);
    expect(result.current.capabilities).toEqual(DEFAULT_CAPABILITIES);
  });

  it('merges a successful response over the defaults', async () => {
    api.getCapabilities.mockResolvedValue({ hybridSearch: false, genaiMode: 'lite' });
    const { result } = renderHook(() => useCapabilities(), { wrapper });

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.capabilities).toEqual({
      ...DEFAULT_CAPABILITIES,
      hybridSearch: false,
      genaiMode: 'lite',
    });
  });

  it('keeps the fail-open defaults when the response is falsy', async () => {
    api.getCapabilities.mockResolvedValue(null);
    const { result } = renderHook(() => useCapabilities(), { wrapper });

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.capabilities).toEqual(DEFAULT_CAPABILITIES);
  });

  it('fails open (keeps defaults, stops loading) when the fetch rejects', async () => {
    const warnSpy = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.getCapabilities.mockRejectedValue(new Error('network down'));
    const { result } = renderHook(() => useCapabilities(), { wrapper });

    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(result.current.capabilities).toEqual(DEFAULT_CAPABILITIES);
    expect(warnSpy).toHaveBeenCalled();
    warnSpy.mockRestore();
  });

  it('capabilities survive an identity change', async () => {
    appClient.clear();
    api.getCapabilities.mockResolvedValue({ hybridSearch: false });
    api.getUser.mockResolvedValue({ authenticated: true, username: 'janne' });
    api.logout.mockResolvedValue({});
    const both = ({ children }) => (
      <QueryClientProvider client={appClient}>
        <CapabilitiesProvider><AuthProvider>{children}</AuthProvider></CapabilitiesProvider>
      </QueryClientProvider>
    );
    const { result } = renderHook(() => ({ caps: useCapabilities(), auth: useAuth() }), { wrapper: both });
    await waitFor(() => expect(result.current.auth.user?.authenticated).toBe(true));
    await waitFor(() => expect(result.current.caps.loading).toBe(false));
    await act(async () => { await result.current.auth.logout(); });
    await waitFor(() => expect(result.current.auth.user?.authenticated).toBe(false));
    expect(result.current.caps.capabilities.hybridSearch).toBe(false);
    expect(result.current.caps.loading).toBe(false);
    expect(api.getCapabilities).toHaveBeenCalledTimes(1);
    appClient.clear();
  });
});
