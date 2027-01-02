import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { act, renderHook, render, screen, waitFor } from '@testing-library/react';
import { QueryClientProvider } from '@tanstack/react-query';
import { useAdminResource } from '../queries/admin';
import { AuthProvider, useAuth } from './useAuth';
import { api } from '../api/client';
import { loadPreview } from './usePagePreview';
import { queryClient } from '../queryClient';

vi.mock('../api/client', () => ({
  api: {
    getUser: vi.fn(),
    login: vi.fn(),
    logout: vi.fn(),
    getPagePreview: vi.fn(),
  },
}));

const wrapper = ({ children }) => (
  <QueryClientProvider client={queryClient}><AuthProvider>{children}</AuthProvider></QueryClientProvider>
);

beforeEach(() => {
  vi.clearAllMocks();
  queryClient.clear();
});

describe('useAuth.logout', () => {
  it('flips user to anonymous after successful logout', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.logout.mockResolvedValueOnce({ success: true });

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));

    await act(async () => { await result.current.logout(); });

    expect(result.current.user).toEqual({
      authenticated: false,
      username: 'anonymous',
      roles: [],
    });
  });

  it('still flips to anonymous even if api.logout rejects', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.logout.mockRejectedValueOnce(new Error('network down'));

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));

    await act(async () => {
      await result.current.logout().catch(() => {});
    });

    expect(result.current.user.authenticated).toBe(false);
  });
});

describe('useAuth.logout after single sign-on', () => {
  const signedOutBy = async (answer) => {
    const assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
    try {
      api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
      api.logout.mockResolvedValueOnce(answer);
      const { result } = renderHook(() => useAuth(), { wrapper });
      await waitFor(() => expect(result.current.user?.authenticated).toBe(true));
      let leaving;
      await act(async () => { leaving = await result.current.logout(); });
      expect(result.current.user.authenticated).toBe(false);
      return { assign, leaving };
    } finally {
      vi.unstubAllGlobals();
    }
  };

  it("visits the provider's sign-out address when the server names one", async () => {
    const { assign, leaving } = await signedOutBy({ success: true, signOutUrl: 'https://auth.example/logout?x=1' });
    expect(assign).toHaveBeenCalledWith('https://auth.example/logout?x=1');
    expect(leaving).toBe(true);
  });

  it('stays on the wiki otherwise', async () => {
    const { assign, leaving } = await signedOutBy({ success: true });
    expect(assign).not.toHaveBeenCalled();
    expect(leaving).toBe(false);
  });
});

describe('useAuth.chooseOtherAccount', () => {
  const SSO = { enabled: true, loginUrl: '/sso/login', providerLabel: 'Google' };
  const CHOOSER = '/sso/login?prompt=select_account';
  let assign;
  beforeEach(() => {
    sessionStorage.clear();
    assign = vi.fn();
    vi.stubGlobal('location', { ...window.location, assign });
  });
  afterEach(() => { vi.unstubAllGlobals(); sessionStorage.clear(); api.getUser.mockReset(); });

  const anonymous = { authenticated: false, username: 'anonymous', roles: [], sso: SSO };
  const mounted = async () => {
    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.loading).toBe(false));
    return { result };
  };

  it("ends the provider's session and leaves the chooser's address for the page it comes back to", async () => {
    api.getUser.mockResolvedValue(anonymous);
    // What the browser does on the server's answer (Clear-Site-Data): anything stored before it is gone.
    api.logout.mockImplementationOnce(async () => {
      sessionStorage.clear();
      return { success: true, signOutUrl: 'https://auth.example/logout' };
    });
    const { result } = await mounted();
    await act(async () => { await result.current.chooseOtherAccount(); });
    expect(assign.mock.calls).toEqual([['https://auth.example/logout']]);
    expect(sessionStorage.getItem('wikantik.sso.goOnTo')).toBe(CHOOSER);
  });

  it('goes straight to the account chooser when the provider has no sign-out address', async () => {
    api.getUser.mockResolvedValue(anonymous);
    api.logout.mockResolvedValueOnce({ success: true });
    const { result } = await mounted();
    await act(async () => { await result.current.chooseOtherAccount(); });
    expect(assign.mock.calls).toEqual([[CHOOSER]]);
  });

  it('still leads to the account chooser when signing out fails', async () => {
    api.getUser.mockResolvedValue(anonymous);
    api.logout.mockRejectedValueOnce(new Error('network down'));
    const { result } = await mounted();
    await act(async () => { await result.current.chooseOtherAccount(); });
    expect(assign.mock.calls).toEqual([[CHOOSER]]);
  });
});

describe('useAuth identity change drops cached link previews (through the query reset)', () => {
  it('an identity change drops previews', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.logout.mockResolvedValueOnce({ success: true });
    api.getPagePreview.mockResolvedValue({ name: 'Secret', excerpt: 'restricted text' });

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));
    await loadPreview('Secret', null);
    await loadPreview('Secret', null);
    expect(api.getPagePreview).toHaveBeenCalledTimes(1); // cached while the identity is unchanged

    await act(async () => { await result.current.logout(); });
    await loadPreview('Secret', null);
    expect(api.getPagePreview).toHaveBeenCalledTimes(2);
  });

  it('admin data cached in the query client does not outlive the identity that fetched it', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.logout.mockResolvedValueOnce({ success: true });

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));
    queryClient.setQueryData(['admin', 'users'], [{ login: 'janne' }]);

    await act(async () => { await result.current.logout(); });
    expect(queryClient.getQueryData(['admin', 'users'])).toBeUndefined();
  });

  it('a page mounted when the identity changes still gets its data (the cache reset refetches, it does not strand the fetch)', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.logout.mockResolvedValueOnce({ success: true });
    // the first fetch is in flight when the identity changes and never settles; any later one answers
    const fetcher = vi.fn().mockReturnValueOnce(new Promise(() => {})).mockResolvedValue('fresh');
    let auth;
    function Probe() {
      auth = useAuth();
      const { data, loading } = useAdminResource(['admin', 'probe'], fetcher);
      return <span data-testid="probe">{loading ? 'loading' : data}</span>;
    }
    render(
      <QueryClientProvider client={queryClient}>
        <AuthProvider><Probe /></AuthProvider>
      </QueryClientProvider>,
    );
    await waitFor(() => expect(auth.user?.authenticated).toBe(true));
    await act(async () => { await auth.logout(); });
    await waitFor(() => expect(screen.getByTestId('probe')).toHaveTextContent('fresh'));
    queryClient.clear();
  });

  it('a preview cached anonymously is refetched after login', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: false, username: 'anonymous' })
      .mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.login.mockResolvedValueOnce({ success: true });
    api.getPagePreview.mockRejectedValue(Object.assign(new Error('nf'), { status: 404 }));

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.username).toBe('anonymous'));
    expect(await loadPreview('Members', null)).toEqual({ status: 'missing' });

    await act(async () => { await result.current.login('janne', 'pw'); });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));
    await loadPreview('Members', null);
    expect(api.getPagePreview).toHaveBeenCalledTimes(2);
  });
});

describe('useAuth staff device (reader analytics)', () => {
  beforeEach(() => { localStorage.clear(); });

  it('a signed-in session marks the browser as a staff device, and sign-out leaves it marked', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    api.logout.mockResolvedValueOnce({ success: true });
    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(localStorage.getItem('umami.disabled')).toBe('1'));
    await act(async () => { await result.current.logout(); });
    expect(localStorage.getItem('umami.disabled')).toBe('1');
  });

  it('an anonymous session does not mark the browser', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: false, username: 'anonymous' });
    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.loading).toBe(false));
    expect(localStorage.getItem('umami.disabled')).toBeNull();
  });
});

describe('useAuth identity reset rule', () => {
  beforeEach(() => { queryClient.clear(); });

  it('the first identity resolution does not reset the cache', async () => {
    const fetcher = vi.fn().mockResolvedValue('seeded');
    await queryClient.fetchQuery({ queryKey: ['page', 'X', 'view'], queryFn: fetcher });
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'janne' });

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));
    await new Promise((r) => setTimeout(r, 20));

    expect(queryClient.getQueryData(['page', 'X', 'view'])).toBe('seeded');
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('a change from one known identity to another resets every query except capabilities', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: true, username: 'alice' });
    api.logout.mockResolvedValueOnce({ success: true });
    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.authenticated).toBe(true));
    queryClient.setQueryData(['page', 'X', 'view'], 'alice-body');
    queryClient.setQueryData(['capabilities'], { dense: true });

    await act(async () => { await result.current.logout(); });

    expect(queryClient.getQueryData(['page', 'X', 'view'])).toBeUndefined();
    expect(queryClient.getQueryData(['capabilities'])).toEqual({ dense: true });
  });
});

describe('useAuth.login when the post-login probe fails (bughunt S8)', () => {
  it('rejects instead of resolving as if signed in', async () => {
    api.getUser.mockResolvedValueOnce({ authenticated: false, username: 'anonymous' })
      .mockRejectedValueOnce(new Error('network'));
    api.login.mockResolvedValueOnce({ success: true });
    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.user?.username).toBe('anonymous'));
    await expect(act(async () => { await result.current.login('janne', 'pw'); })).rejects.toThrow();
  });
});

describe('useAuth when the question who is signed in does not reach the server', () => {
  const lost = () => new TypeError('Failed to fetch'); // what fetch rejects with: the network went away or changed
  beforeEach(() => { api.getUser.mockReset(); vi.useFakeTimers(); vi.spyOn(console, 'warn').mockImplementation(() => {}); });
  afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks(); });

  it('asks again and calls nobody signed out meanwhile', async () => {
    api.getUser.mockRejectedValueOnce(lost()).mockRejectedValueOnce(lost()).mockResolvedValueOnce({ authenticated: true, username: 'janne' });
    const { result } = renderHook(() => useAuth(), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });
    expect(result.current.user).toBeNull();
    expect(result.current.loading).toBe(true);
    await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
    expect(result.current.user?.username).toBe('janne');
  });

  it('goes on as a guest when it stays away', async () => {
    api.getUser.mockImplementation(() => Promise.reject(lost()));
    const { result } = renderHook(() => useAuth(), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
    expect(result.current.user).toEqual({ authenticated: false, username: 'anonymous' });
    expect(api.getUser).toHaveBeenCalledTimes(3);
  });

  it('takes an answer of the server as it is, a refusal too', async () => {
    api.getUser.mockRejectedValueOnce(Object.assign(new Error('down'), { status: 503 }));
    const { result } = renderHook(() => useAuth(), { wrapper });
    await act(async () => { await vi.advanceTimersByTimeAsync(2000); });
    expect(result.current.user?.username).toBe('anonymous');
    expect(api.getUser).toHaveBeenCalledTimes(1);
  });
});
