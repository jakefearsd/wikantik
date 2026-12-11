import { describe, it, vi, beforeEach, expect } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import { renderWithQueryClient } from '../test/queryClient';
import { queryClient as appQueryClient } from '../queryClient';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { AuthProvider } from '../hooks/useAuth';
import { ToastProvider } from '../components/ui/ToastProvider';
import { api } from '../api/client';
import PageView from './PageView';
import { resetIslandForTests } from '../queries/pages';

vi.mock('../utils/math', () => ({ renderMath: vi.fn(() => Promise.resolve()) }));
vi.mock('../utils/fences/renderFences', () => ({ renderFences: vi.fn(() => Promise.resolve()) }));
vi.mock('./MetadataPanel', () => ({ default: () => null }));
vi.mock('./SimilarPagesPanel', () => ({ default: () => null }));
vi.mock('./BacklinksPanel', () => ({ default: () => null }));
vi.mock('./ChangeNotesPanel', () => ({ default: () => null }));
vi.mock('./PageMeta', () => ({ default: () => null }));

vi.mock('../api/client', () => ({
  api: {
    getUser: vi.fn(),
    getPage: vi.fn(),
    listCommentThreads: vi.fn(),
    getSimilarPages: vi.fn(),
    getHistory: vi.fn(),
    listMentionableUsers: vi.fn(),
  },
}));

const RECENT_KEY = 'wikantik.recent.alice';

function mount(path) {
  return renderWithQueryClient(
    <MemoryRouter initialEntries={[path]}>
      <ToastProvider>
        <AuthProvider>
          <Routes>
            <Route path="/wiki/:name" element={<PageView />} />
          </Routes>
        </AuthProvider>
      </ToastProvider>
    </MemoryRouter>,
  );
}

function notFound() {
  return Object.assign(new Error('Page not found'), { status: 404 });
}

beforeEach(() => {
  vi.resetAllMocks();
  resetIslandForTests();
  appQueryClient.clear();
  localStorage.clear();
  document.title = 'Stale Previous Title';
  api.getUser.mockResolvedValue({ authenticated: true, username: 'alice', loginPrincipal: 'alice', roles: [] });
  api.listCommentThreads.mockResolvedValue({ threads: [] });
  api.getSimilarPages.mockResolvedValue({ pages: [] });
  api.getHistory.mockResolvedValue({ versions: [] });
  api.listMentionableUsers.mockResolvedValue({ users: [] });
});

describe('PageView for a page that does not exist', () => {
  it('D1: does not record a 404 page as recently viewed', async () => {
    // The user resolves before the page fetch does (the real-world order): the 404 arrives later.
    api.getPage.mockImplementation(() => new Promise((_, reject) => setTimeout(() => reject(notFound()), 80)));
    mount('/wiki/NoSuchPageXyz');
    expect(await screen.findByText('Page not found')).toBeInTheDocument();
    expect(localStorage.getItem(RECENT_KEY)).toBeNull();
  });

  it('D1: records a page once it has loaded', async () => {
    api.getPage.mockImplementation(async (name) => ({ name, contentHtml: '<p>hi</p>', permissions: {}, metadata: {} }));
    mount('/wiki/RealPage');
    await waitFor(() => expect(localStorage.getItem(RECENT_KEY)).toContain('RealPage'));
  });

  it('D2: does not request comment threads for a page that 404s', async () => {
    api.getPage.mockRejectedValue(notFound());
    mount('/wiki/NoSuchPageXyz');
    expect(await screen.findByText('Page not found')).toBeInTheDocument();
    expect(api.listCommentThreads).not.toHaveBeenCalled();
  });

  it('D2: still requests comment threads for a page that exists', async () => {
    api.getPage.mockImplementation(async (name) => ({ name, contentHtml: '<p>hi</p>', permissions: {}, metadata: {} }));
    mount('/wiki/RealPage');
    await waitFor(() => expect(api.listCommentThreads).toHaveBeenCalledWith('RealPage', 'all'));
  });

  it('D3: a 400 (encoded slash) renders the not-found state and a matching title', async () => {
    api.getPage.mockRejectedValue(Object.assign(new Error('Bad Request'), { status: 400, body: { message: 'Bad Request' } }));
    mount('/wiki/a%2Fb');
    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('Not Found - Wikantik'));
    expect(api.listCommentThreads).not.toHaveBeenCalled();
  });

  it('D3: a 400 from the page API itself stays a generic error, not "invalid page name"', async () => {
    api.getPage.mockRejectedValue(Object.assign(new Error('Invalid version number: x'),
      { status: 400, body: { error: true, status: 400, message: 'Invalid version number: x' } }));
    mount('/wiki/Foo');
    expect(await screen.findByText(/Failed to load page: Invalid version number/)).toBeInTheDocument();
    expect(screen.queryByText('Page not found')).toBeNull();
  });
});
