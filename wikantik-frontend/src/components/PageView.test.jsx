import { describe, it, vi, beforeEach, afterEach, expect } from 'vitest';
import { screen, fireEvent, act, waitFor } from '@testing-library/react';
import { renderWithQueryClient, createTestQueryClient } from '../test/queryClient';
import { queryClient as appQueryClient } from '../queryClient';
import { MemoryRouter, Route, Routes, useNavigate, useLocation } from 'react-router-dom';
import { AuthProvider } from '../hooks/useAuth';
import { ToastProvider } from '../components/ui/ToastProvider';
import { api } from '../api/client';
import PageView from './PageView';
import { resetIslandForTests, afterPageWrite, pageKeys } from '../queries/pages';
import { renderMath } from '../utils/math';
import { renderFences } from '../utils/fences/renderFences';
import { loadLowlight } from '../utils/codeHighlight';

// ---------------------------------------------------------------------------
// Determinism strategy (see the note at the bottom for the prior-flake history):
//   * Mock every heavy collaborator so the render is cheap and never starves a
//     parallel worker's event loop: ../utils/math (renderMath → no-op) and the
//     side panels (MetadataPanel/SimilarPagesPanel/BacklinksPanel/
//     ChangeNotesPanel/PageMeta → () => null). CommentsDrawer, commentAnchor and commentHighlight
//     stay REAL — they are the integration under test.
//   * Mock ../api/client fully; every method resolves IMMEDIATELY (microtasks,
//     not timers), so waitFor settles in a couple of ticks with no wall-clock
//     dependency — a busy worker cannot time us out.
//   * The ONE real timer in the component is focusThread's 1200ms pulse
//     setTimeout. A leaked real 1200ms timer competing for the worker loop was a
//     prime flake suspect, so the single test that triggers it switches to FAKE
//     timers locally (withFakeTimers) to flush it synchronously — no leak.
//   * Stub the browser APIs happy-dom lacks (scrollIntoView,
//     getBoundingClientRect) and a controllable window.getSelection per-test.
// ---------------------------------------------------------------------------
vi.mock('../utils/math', () => ({ renderMath: vi.fn(() => Promise.resolve()) }));
vi.mock('../utils/fences/renderFences', () => ({ renderFences: vi.fn(() => Promise.resolve()) }));
vi.mock('../utils/codeHighlight', async () => {
  const actual = await vi.importActual('../utils/codeHighlight');
  const { createLowlight, common } = await vi.importActual('lowlight');
  return { ...actual, loadLowlight: vi.fn(() => Promise.resolve(createLowlight(common))) };
});
vi.mock('../hooks/usePagePreview', () => ({
  loadPreview: vi.fn(async () => ({ status: 'ok', data: { title: 'Linked Hub', summary: 'About the hub.' } })),
  evictPreview: vi.fn(),
}));
vi.mock('./MetadataPanel', () => ({ default: () => null }));
vi.mock('./SimilarPagesPanel', () => ({ default: () => null }));
vi.mock('./BacklinksPanel', () => ({ default: () => null }));
vi.mock('./ChangeNotesPanel', () => ({ default: () => null }));
vi.mock('./PageMeta', () => ({ default: () => null }));
vi.mock('../utils/caretCoords', () => ({ getCaretCoordinates: vi.fn(() => ({ top: 1, left: 2 })) }));

const PAGE = {
  name: 'Foo',
  // contentHtml carries the thread anchor text "quick brown" so anchorThreads
  // locates it and inserts a <mark>.
  contentHtml: '<p>The quick brown fox jumps</p>',
  permissions: { edit: true },
  metadata: {},
};

const THREAD = {
  id: 'T1',
  status: 'open',
  anchor: { exact: 'quick brown', prefix: 'The ', suffix: ' fox' },
  comments: [{ id: 'C1', author: 'alice', body: 'first comment', createdAt: '2026-01-01T00:00:00Z' }],
};

vi.mock('../api/client', () => ({
  api: {
    getUser: vi.fn(),
    login: vi.fn(),
    logout: vi.fn(),
    getPage: vi.fn(),
    listCommentThreads: vi.fn(),
    createCommentThread: vi.fn(),
    addCommentReply: vi.fn(),
    resolveCommentThread: vi.fn(),
    reopenCommentThread: vi.fn(),
    deleteCommentThread: vi.fn(),
    deletePage: vi.fn(),
    renamePage: vi.fn(),
    getSimilarPages: vi.fn(),
    getHistory: vi.fn(),
    listMentionableUsers: vi.fn(),
    assignBlockId: vi.fn(),
  },
}));

const FIXED_RECT = { top: 10, bottom: 30, left: 20, right: 120, width: 100, height: 20, x: 20, y: 10 };

beforeEach(() => {
  // resetAllMocks (not clearAllMocks): vitest 4 no longer drains a leftover
  // mockResolvedValueOnce queue between tests, so a prior test's unconsumed
  // `...Once` value would leak here. reset clears the once-queue + impl; the
  // defaults below re-establish everything this suite relies on.
  vi.resetAllMocks();
  resetIslandForTests();
  appQueryClient.clear(); // the @-mention lookups are cached in the app client

  api.getUser.mockResolvedValue({ authenticated: true, username: 'alice', roles: [] });
  // Return a FRESH page object per call (mirrors real fetch responses). PageView
  // refetches getPage after a cache reset, and its highlight/math effects key on
  // the `page` REFERENCE — so a shared object would skip re-anchoring after the
  // refetch reset the article DOM, dropping the <mark>.
  api.getPage.mockImplementation(async () => ({ ...PAGE }));
  api.listCommentThreads.mockResolvedValue({ threads: [THREAD] });
  api.createCommentThread.mockResolvedValue({});
  api.addCommentReply.mockResolvedValue({});
  api.resolveCommentThread.mockResolvedValue({});
  api.reopenCommentThread.mockResolvedValue({});
  api.deleteCommentThread.mockResolvedValue({});
  api.getSimilarPages.mockResolvedValue({ pages: [] });
  api.getHistory.mockResolvedValue({ versions: [] });
  api.deletePage.mockResolvedValue({});
  api.renamePage.mockResolvedValue({ newName: 'FooRenamed' });
  api.listMentionableUsers.mockResolvedValue({ users: [] });

  // happy-dom lacks layout: stub the APIs the comment paths reach for.
  Element.prototype.scrollIntoView = vi.fn();
  Element.prototype.getBoundingClientRect = vi.fn(() => ({ ...FIXED_RECT }));
  Range.prototype.getBoundingClientRect = vi.fn(() => ({ ...FIXED_RECT }));
});

afterEach(() => {
  vi.restoreAllMocks();
});

function renderPageView(initialEntry = '/wiki/Foo') {
  return renderWithQueryClient(
    <MemoryRouter initialEntries={[initialEntry]}>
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

// Mount and wait until the page render + the loadThreads effect have settled,
// signalled by the Comments toggle showing the loaded thread count. waitFor
// polls on real timers but the api mocks resolve in microtasks, so this returns
// after a couple of ticks — no wall-clock dependency, no event-loop starvation.
// Wait for the STABLE loaded state. AuthProvider starts with user=null then
// refresh() flips it to authenticated. getPage fires once (the first identity resolution does not reset the
// cache). Gate on the fetch, THEN on the loaded markers, so every later synchronous getBy* runs against settled DOM. Polling re-queries each tick and
// the mocks resolve in microtasks, so this is deterministic with no wall clock.
async function awaitStableLoaded() {
  await waitFor(() => expect(api.getPage.mock.calls.length).toBeGreaterThanOrEqual(1));
  await waitFor(() => {
    expect(screen.getByTestId('page-view')).toBeInTheDocument();
    expect(screen.getByTestId('comments-toggle-button')).toBeInTheDocument();
  });
}

async function mountAndSettle() {
  const utils = renderPageView();
  await awaitStableLoaded();
  return utils;
}

// Run `fn` with fake timers installed, then drain pending timers and restore
// real timers. Used only by the pulse test so the 1200ms focusThread timeout is
// flushed synchronously and never leaks a real timer into the worker pool.
async function withFakeTimers(fn) {
  vi.useFakeTimers();
  try {
    await fn();
  } finally {
    vi.runOnlyPendingTimers();
    vi.useRealTimers();
  }
}

const TEST_TIMEOUT = 15000;

describe('PageView at the home route', () => {
  it('renders the front page at "/" without moving the URL to /wiki/Main', async () => {
    api.getPage.mockImplementation(async (name) => ({
      ...PAGE, name, metadata: {},
    }));
    function LocationProbe() {
      return <div data-testid="loc">{useLocation().pathname}</div>;
    }
    renderWithQueryClient(
      <MemoryRouter initialEntries={['/']}>
        <ToastProvider>
          <AuthProvider>
            <LocationProbe />
            <Routes>
              <Route path="/" element={<PageView />} />
            </Routes>
          </AuthProvider>
        </ToastProvider>
      </MemoryRouter>,
    );
    await waitFor(() => expect(screen.getByTestId('page-view')).toBeInTheDocument());
    expect(api.getPage).toHaveBeenCalledWith('Main', expect.anything());
    await waitFor(() => expect(document.title).toBe('Main - Wikantik'));
    expect(screen.getByTestId('loc')).toHaveTextContent(/^\/$/);
  }, TEST_TIMEOUT);
});

describe('PageView approval banner', () => {
  const markup = () => screen.getByTestId('page-view').innerHTML;

  it('adds nothing to a page without an approval object, and only the banner to one with it', async () => {
    const plain = await mountAndSettle();
    await waitFor(() => expect(screen.getByTestId('page-view').querySelector('mark')).not.toBeNull());
    expect(screen.queryByTestId('approval-banner')).not.toBeInTheDocument();
    const before = markup();
    plain.unmount();
    resetIslandForTests();

    api.getPage.mockImplementation(async () => ({
      ...PAGE, version: 12, approval: { state: 'approved', version: 9, at: '2027-01-04T10:30:00Z' },
    }));
    await mountAndSettle();
    await waitFor(() => expect(screen.getByTestId('page-view').querySelector('mark')).not.toBeNull());
    const banner = screen.getByTestId('approval-banner');
    expect(banner).toHaveAttribute('role', 'status');
    // Above the page text.
    const article = screen.getByTestId('page-view').querySelector('article');
    expect(banner.compareDocumentPosition(article) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    banner.remove();
    expect(markup()).toBe(before);
  }, TEST_TIMEOUT);

  it('links the diff from the approved version to the version on screen', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE, name: 'Foo', version: 12,
      approval: { state: 'changed_since_approval', version: 9, at: '2027-01-04T10:30:00Z', changed: [] },
    }));
    await mountAndSettle();
    expect(screen.getByRole('link', { name: 'Show changes since version 9' }))
      .toHaveAttribute('href', '/diff/Foo?from=9&to=12');
  }, TEST_TIMEOUT);
});

describe('PageView comment integration', () => {
  it('renders the page and the Comments toggle reflecting the loaded thread count', async () => {
    await mountAndSettle();
    expect(screen.getByTestId('page-view')).toBeInTheDocument();
    expect(screen.getByTestId('comments-toggle-button')).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('sets document.title from the frontmatter title in the server format', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE, name: 'NoSqlDatabaseTypes', metadata: { title: 'NoSQL Database Types' },
    }));
    renderPageView('/wiki/NoSqlDatabaseTypes');
    await waitFor(() => expect(document.title).toBe('NoSQL Database Types - Wikantik'));
  }, TEST_TIMEOUT);

  it('falls back to the page name when there is no frontmatter title', async () => {
    await mountAndSettle();
    await waitFor(() => expect(document.title).toBe('Foo - Wikantik'));
  }, TEST_TIMEOUT);

  it('hands renderMath the article and a staleness probe that flips on unmount', async () => {
    const { unmount } = await mountAndSettle();
    const call = renderMath.mock.calls.at(-1);
    expect(call[0]).toBe(screen.getByTestId('page-view').querySelector('article') ?? call[0]);
    expect(call[1]()).toBe(false);
    unmount();
    expect(call[1]()).toBe(true);
  }, TEST_TIMEOUT);

  it('hands renderFences the article and a staleness probe that flips on unmount', async () => {
    const { unmount } = await mountAndSettle();
    const call = renderFences.mock.calls.at(-1);
    expect(call[0]).toBe(screen.getByTestId('page-view').querySelector('article') ?? call[0]);
    expect(call[0]).toBeInstanceOf(Element);
    expect(call[1]()).toBe(false);
    unmount();
    expect(call[1]()).toBe(true);
  }, TEST_TIMEOUT);

  it('does not download the highlighter when the only language-tagged code is a rendered-fence source', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      contentHtml: PAGE.contentHtml + '<figure class="wk-fence" data-fence="mermaid" data-fence-kind="browser">\n'
        + '<pre class="wk-fence-source"><code class="language-mermaid">flowchart TD</code></pre>\n</figure>',
    }));
    await mountAndSettle();
    expect(loadLowlight).not.toHaveBeenCalled();
  }, TEST_TIMEOUT);

  it('downloads the highlighter for ordinary language-tagged code beside a fence', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      contentHtml: PAGE.contentHtml + '<pre class="wk-fence-source"><code class="language-mermaid">x</code></pre>'
        + '<pre><code class="language-js">const x = 1;</code></pre>',
    }));
    await mountAndSettle();
    await waitFor(() => expect(loadLowlight).toHaveBeenCalled());
  }, TEST_TIMEOUT);

  it('anchors the open thread as a <mark> in the rendered article', async () => {
    const { container } = await mountAndSettle();
    // The highlight effect wraps the anchor text in a <mark>. Query it afresh on each poll: a late re-render
    // re-anchors, unwrapping (and emptying) the mark an earlier query returned.
    await waitFor(() => expect(
      container.querySelector('mark.comment-highlight[data-thread-id="T1"]')?.textContent).toBe('quick brown'));
  }, TEST_TIMEOUT);

  it('clicking the highlight mark opens the drawer and focuses the thread (pulse)', async () => {
    const { container } = await mountAndSettle();
    const selector = 'mark.comment-highlight[data-thread-id="T1"]';
    await waitFor(() => expect(container.querySelector(selector)).not.toBeNull());
    // Query again now rather than keeping the poll's result: a late re-render re-anchors and detaches older marks.
    const mark = container.querySelector(selector);

    await withFakeTimers(async () => {
      fireEvent.click(mark);

      // Drawer opened: the thread comment body renders.
      expect(screen.getByText(/first comment/)).toBeInTheDocument();
      // focusThread scrolled to + pulsed the mark.
      expect(Element.prototype.scrollIntoView).toHaveBeenCalled();
      expect(mark.classList.contains('comment-highlight-pulse')).toBe(true);

      // Advance past the 1200ms pulse → class removed, no leaked timer.
      await act(async () => { vi.advanceTimersByTime(1300); });
      expect(mark.classList.contains('comment-highlight-pulse')).toBe(false);
    });
  }, TEST_TIMEOUT);

  it('toggle button opens the drawer showing the loaded thread', async () => {
    await mountAndSettle();
    const toggle = screen.getByTestId('comments-toggle-button');
    fireEvent.click(toggle);
    expect(screen.getByText(/first comment/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('mouse-up over a text selection renders the floating Comment button and createThread posts', async () => {
    const { container } = await mountAndSettle();
    const article = container.querySelector('article.article-prose');

    // After anchoring, the paragraph is split into
    //   ["The "][<mark>quick brown</mark>][" fox jumps"]
    // so select "fox" inside the trailing plain text node (a range over the
    // highlighted segment would straddle the <mark> and be unstable). Locate the
    // text node containing "fox" and build a range over just that word, so
    // captureSelection's selectorFromRange yields a selector; then point
    // window.getSelection at it.
    const p = article.querySelector('p');
    const foxNode = Array.from(p.childNodes).find(
      (n) => n.nodeType === Node.TEXT_NODE && n.data.includes('fox'));
    const foxStart = foxNode.data.indexOf('fox');
    const range = document.createRange();
    range.setStart(foxNode, foxStart);
    range.setEnd(foxNode, foxStart + 3); // "fox"
    const fakeSelection = {
      rangeCount: 1,
      isCollapsed: false,
      getRangeAt: () => range,
      removeAllRanges: vi.fn(),
    };
    vi.spyOn(window, 'getSelection').mockReturnValue(fakeSelection);

    fireEvent.mouseUp(article);

    const floating = await screen.findByTestId('comment-add-floating');
    expect(floating).toBeInTheDocument();

    // createThread: floating button opens the composer popover; the user types
    // into the textarea and clicks "Comment". Replaces the old window.prompt flow.
    fireEvent.click(floating);
    const textarea = await screen.findByPlaceholderText('Add a comment');
    fireEvent.change(textarea, { target: { value: 'a new comment' } });
    fireEvent.click(screen.getByRole('button', { name: /^Comment$/ }));

    await waitFor(() => expect(api.createCommentThread).toHaveBeenCalledTimes(1));
    const [pageName, payload] = api.createCommentThread.mock.calls[0];
    expect(pageName).toBe('Foo');
    expect(payload.exact).toBe('fox');
    expect(payload.text).toBe('a new comment');
    // createThread opens the drawer after reload.
    expect(await screen.findByText(/first comment/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  async function openComposer() {
    const { container } = await mountAndSettle();
    const article = container.querySelector('article.article-prose');
    const p = article.querySelector('p');
    const foxNode = Array.from(p.childNodes).find(
      (n) => n.nodeType === Node.TEXT_NODE && n.data.includes('fox'));
    const foxStart = foxNode.data.indexOf('fox');
    const range = document.createRange();
    range.setStart(foxNode, foxStart);
    range.setEnd(foxNode, foxStart + 3);
    vi.spyOn(window, 'getSelection').mockReturnValue({
      rangeCount: 1, isCollapsed: false, getRangeAt: () => range, removeAllRanges: vi.fn(),
    });
    fireEvent.mouseUp(article);
    fireEvent.click(await screen.findByTestId('comment-add-floating'));
    const textarea = await screen.findByPlaceholderText('Add a comment');
    fireEvent.change(textarea, { target: { value: 'a new comment' } });
  }

  it('ticks "Agents may respond to this comment" by default and submits agentAvailable: true', async () => {
    await openComposer();
    const box = screen.getByLabelText('Agents may respond to this comment');
    expect(box.checked).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: /^Comment$/ }));
    await waitFor(() => expect(api.createCommentThread).toHaveBeenCalledTimes(1));
    expect(api.createCommentThread.mock.calls[0][1].agentAvailable).toBe(true);
  }, TEST_TIMEOUT);

  it('submits agentAvailable: false when the box is unticked', async () => {
    await openComposer();
    fireEvent.click(screen.getByLabelText('Agents may respond to this comment'));
    fireEvent.click(screen.getByRole('button', { name: /^Comment$/ }));
    await waitFor(() => expect(api.createCommentThread).toHaveBeenCalledTimes(1));
    expect(api.createCommentThread.mock.calls[0][1].agentAvailable).toBe(false);
  }, TEST_TIMEOUT);

  it('selection over math renders the math hint instead of the Comment button', async () => {
    const { container } = await mountAndSettle();
    const article = container.querySelector('article.article-prose');

    // Inject a KaTeX-like node and select inside it so selectionTouchesMath wins.
    const mathSpan = document.createElement('span');
    mathSpan.className = 'katex';
    mathSpan.textContent = 'x^2';
    article.appendChild(mathSpan);
    const range = document.createRange();
    range.selectNodeContents(mathSpan);
    vi.spyOn(window, 'getSelection').mockReturnValue({
      rangeCount: 1,
      isCollapsed: false,
      getRangeAt: () => range,
      removeAllRanges: vi.fn(),
    });

    fireEvent.mouseUp(article);

    expect(screen.getByText(/Can.t comment on math/)).toBeInTheDocument();
    expect(screen.queryByTestId('comment-add-floating')).toBeNull();
  }, TEST_TIMEOUT);

  it('selection over a drawn diagram renders the diagram hint instead of the Comment button', async () => {
    const { container } = await mountAndSettle();
    const article = container.querySelector('article.article-prose');
    const drawing = document.createElement('div');
    drawing.className = 'wk-fence-drawing';
    drawing.textContent = 'Node A';
    article.appendChild(drawing);
    const range = document.createRange();
    range.selectNodeContents(drawing);
    vi.spyOn(window, 'getSelection').mockReturnValue({
      rangeCount: 1,
      isCollapsed: false,
      getRangeAt: () => range,
      removeAllRanges: vi.fn(),
    });

    fireEvent.mouseUp(article);

    expect(screen.getByText(/Can.t comment on diagrams/)).toBeInTheDocument();
    expect(screen.queryByTestId('comment-add-floating')).toBeNull();
  }, TEST_TIMEOUT);

  it('drawer Reply and Resolve callbacks call the api then reload threads', async () => {
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));

    // Reply.
    const replyInput = screen.getByPlaceholderText('Reply…');
    fireEvent.change(replyInput, { target: { value: 'thanks' } });
    fireEvent.click(screen.getByRole('button', { name: 'Reply' }));
    await waitFor(() => expect(api.addCommentReply).toHaveBeenCalledWith('T1', 'thanks'));

    // Resolve → api.resolveCommentThread + loadThreads reload (finally block).
    const callsBefore = api.listCommentThreads.mock.calls.length;
    fireEvent.click(screen.getByRole('button', { name: 'Resolve' }));
    await waitFor(() => expect(api.resolveCommentThread).toHaveBeenCalledWith('T1'));
    await waitFor(() =>
      expect(api.listCommentThreads.mock.calls.length).toBeGreaterThan(callsBefore));
  }, TEST_TIMEOUT);

  it('toggle is hidden when no threads exist at all', async () => {
    api.listCommentThreads.mockResolvedValue({ threads: [] });
    renderPageView();
    // awaitStableLoaded gates on the toggle being present, which never happens
    // in this scenario — wait for the page-view marker + the fetch instead.
    await waitFor(() => expect(api.getPage.mock.calls.length).toBeGreaterThanOrEqual(1));
    expect(await screen.findByTestId('page-view')).toBeInTheDocument();
    // No threads → don't render the toggle, period.
    expect(screen.queryByTestId('comments-toggle-button')).toBeNull();
  }, TEST_TIMEOUT);

  it('toggle stays visible with (0) when only resolved threads exist', async () => {
    api.listCommentThreads.mockResolvedValue({ threads: [{ ...THREAD, status: 'resolved' }] });
    renderPageView();
    await awaitStableLoaded();
    // 1 thread total (resolved), 0 open → "(0)" so the user can still click through.
    expect(screen.getByTestId('comments-toggle-button')).toHaveTextContent('Comments (0)');
  }, TEST_TIMEOUT);

  it('count reflects open threads only, not total', async () => {
    api.listCommentThreads.mockResolvedValue({
      threads: [
        { ...THREAD, id: 'T1', status: 'open' },
        { ...THREAD, id: 'T2', status: 'open' },
        { ...THREAD, id: 'T3', status: 'resolved' },
      ],
    });
    renderPageView();
    await awaitStableLoaded();
    // 2 open + 1 resolved → "(2)".
    expect(screen.getByTestId('comments-toggle-button')).toHaveTextContent('Comments (2)');
    // No "(3)" anywhere (total count would be wrong).
    expect(screen.getByTestId('comments-toggle-button')).not.toHaveTextContent('(3)');
  }, TEST_TIMEOUT);

  it('drawer Reopen callback calls api.reopenCommentThread then reloads', async () => {
    // Seed a resolved thread up front so the Reopen button is present.
    api.listCommentThreads.mockResolvedValue({ threads: [{ ...THREAD, status: 'resolved' }] });
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));

    // Default filter is "open"; switch to "resolved" to reveal the thread + Reopen.
    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'resolved' } });
    const reopen = await screen.findByRole('button', { name: 'Reopen' });
    const callsBefore = api.listCommentThreads.mock.calls.length;
    fireEvent.click(reopen);
    await waitFor(() => expect(api.reopenCommentThread).toHaveBeenCalledWith('T1'));
    await waitFor(() =>
      expect(api.listCommentThreads.mock.calls.length).toBeGreaterThan(callsBefore));
  }, TEST_TIMEOUT);

  // --- error paths: every comment api call is wrapped in try/catch so a
  // transient failure logs a warning and keeps the UI alive rather than
  // throwing. These drive each catch branch deterministically by rejecting the
  // mock; console.warn is silenced so the failure is expected, not noise. ---

  it('listCommentThreads failure is swallowed (page still renders, toggle hidden)', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.listCommentThreads.mockRejectedValue(new Error('boom'));
    renderPageView();
    await waitFor(() => expect(api.getPage.mock.calls.length).toBeGreaterThanOrEqual(1));
    // Page renders; with zero threads (the failure left state at []), the
    // comments toggle is intentionally NOT rendered at all. Assert both in one
    // waitFor so a loading transient between queries can't trip us.
    await waitFor(() => {
      expect(screen.getByTestId('page-view')).toBeInTheDocument();
      expect(screen.queryByTestId('comments-toggle-button')).toBeNull();
    });
    await waitFor(() => expect(warn).toHaveBeenCalledWith('Failed to load comment threads', expect.any(Error)));
  }, TEST_TIMEOUT);

  it('createCommentThread failure is swallowed (drawer still opens)', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.createCommentThread.mockRejectedValue(new Error('nope'));
    const { container } = await mountAndSettle();
    const article = container.querySelector('article.article-prose');
    const p = article.querySelector('p');
    const foxNode = Array.from(p.childNodes).find(
      (n) => n.nodeType === Node.TEXT_NODE && n.data.includes('fox'));
    const foxStart = foxNode.data.indexOf('fox');
    const range = document.createRange();
    range.setStart(foxNode, foxStart);
    range.setEnd(foxNode, foxStart + 3);
    vi.spyOn(window, 'getSelection').mockReturnValue({
      rangeCount: 1, isCollapsed: false, getRangeAt: () => range, removeAllRanges: vi.fn(),
    });
    fireEvent.mouseUp(article);
    const floating = await screen.findByTestId('comment-add-floating');
    fireEvent.click(floating);
    const textarea = await screen.findByPlaceholderText('Add a comment');
    fireEvent.change(textarea, { target: { value: 'hi' } });
    fireEvent.click(screen.getByRole('button', { name: /^Comment$/ }));
    await waitFor(() => expect(warn).toHaveBeenCalledWith('Failed to create comment thread', expect.any(Error)));
    // createThread still reloads + opens the drawer despite the failure.
    expect(await screen.findByText(/first comment/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('drawer Reply and Resolve api failures are swallowed (warn logged)', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.addCommentReply.mockRejectedValue(new Error('x'));
    api.resolveCommentThread.mockRejectedValue(new Error('x'));
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));

    // Reply failure → warn + finally reload.
    fireEvent.change(screen.getByPlaceholderText('Reply…'), { target: { value: 'r' } });
    fireEvent.click(screen.getByRole('button', { name: 'Reply' }));
    await waitFor(() => expect(warn).toHaveBeenCalledWith('Failed to add reply', expect.any(Error)));

    // Resolve failure → warn + finally reload.
    fireEvent.click(screen.getByRole('button', { name: 'Resolve' }));
    await waitFor(() => expect(warn).toHaveBeenCalledWith('Failed to resolve thread', expect.any(Error)));
  }, TEST_TIMEOUT);

  it('drawer Reopen api failure is swallowed (warn logged)', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.reopenCommentThread.mockRejectedValue(new Error('x'));
    // Seed a resolved thread up front so the Reopen button is present.
    api.listCommentThreads.mockResolvedValue({ threads: [{ ...THREAD, status: 'resolved' }] });
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'resolved' } });
    const reopen = await screen.findByRole('button', { name: 'Reopen' });
    fireEvent.click(reopen);
    await waitFor(() => expect(warn).toHaveBeenCalledWith('Failed to reopen thread', expect.any(Error)));
  }, TEST_TIMEOUT);

  // --- thread-delete (moderator-only) wiring -------------------------------

  it('non-moderator viewers do NOT see the thread-delete control', async () => {
    // page.permissions.delete falsy → canModerate=false → no Delete button in the drawer.
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    expect(screen.queryByTitle('Delete thread')).toBeNull();
  }, TEST_TIMEOUT);

  it('moderator: two-step confirm → api.deleteCommentThread + threads reload', async () => {
    // page.permissions.delete=true → canModerate prop turns on the Delete button.
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, delete: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    const callsBefore = api.listCommentThreads.mock.calls.length;

    // First click reveals the in-app confirm — api is NOT called yet.
    fireEvent.click(screen.getByTitle('Delete thread'));
    expect(screen.getByText(/delete this thread permanently/i)).toBeInTheDocument();
    expect(api.deleteCommentThread).not.toHaveBeenCalled();

    // Second click commits.
    fireEvent.click(screen.getByRole('button', { name: /^Delete$/ }));
    await waitFor(() => expect(api.deleteCommentThread).toHaveBeenCalledWith('T1'));
    // Reload happens in the finally block.
    await waitFor(() =>
      expect(api.listCommentThreads.mock.calls.length).toBeGreaterThan(callsBefore));
  }, TEST_TIMEOUT);

  // --- deep link from mentions feed -----------------------------------------

  it('deep link ?thread=<id> opens the drawer, sets filter=all, focuses, and strips params', async () => {
    // Mix one open + one resolved thread. The open one (T1) gets a <mark> in the
    // article (anchorThreads only anchors open threads) so focusThread has
    // something to scroll/pulse. The resolved one (T2) becomes visible only when
    // statusFilter switches to 'all' — that's how we verify the filter changed.
    const T2 = { ...THREAD, id: 'T2', status: 'resolved',
                 comments: [{ id: 'C2', author: 'bob', body: 'resolved body', createdAt: '2026-01-02T00:00:00Z' }] };
    api.listCommentThreads.mockResolvedValue({ threads: [THREAD, T2] });
    // MemoryRouter manages router state in memory, so `useSearchParams` reflects
    // the MemoryRouter initialEntries — but `window.location.search` stays empty
    // unless the app pushes to it. Spy on history.replaceState directly to
    // confirm the strip call happened with the expected target URL.
    const replaceSpy = vi.spyOn(window.history, 'replaceState');
    const { container } = renderPageView('/wiki/Foo?thread=T1&comment=C1');
    // Wait for the fetch + page-view marker (sibling of awaitStableLoaded).
    await waitFor(() => expect(api.getPage.mock.calls.length).toBeGreaterThanOrEqual(1));
    expect(await screen.findByTestId('page-view')).toBeInTheDocument();

    // Drawer opened with both threads visible (filter=all → resolved body shows).
    expect(await screen.findByText(/first comment/)).toBeInTheDocument();
    expect(await screen.findByText(/resolved body/)).toBeInTheDocument();
    // The open thread's <mark> exists (anchorThreads picked it up).
    await waitFor(() =>
      expect(container.querySelector('mark[data-thread-id="T1"]')).toBeTruthy());
    // focusThread fired (via deferred setTimeout 0) — scrollIntoView was called.
    // Under parallel load the setTimeout(0) + anchoring/render settle can take
    // longer than the default 1000ms waitFor budget.
    await waitFor(
      () => expect(Element.prototype.scrollIntoView).toHaveBeenCalled(),
      { timeout: 4000 },
    );
    // The deep-link effect calls history.replaceState with a URL that has no
    // query string (the third arg = pathname + hash, no search).
    await waitFor(() => expect(replaceSpy).toHaveBeenCalled());
    const stripCall = replaceSpy.mock.calls.find((args) => !String(args[2] || '').includes('?'));
    expect(stripCall).toBeTruthy();

    // The 1200ms pulse-cleanup setTimeout is a REAL timer (focusThread ran under
    // real timers, scheduled before we could install fakes). Wait it out so it
    // doesn't fire mid-next-test and remove the pulse class on a stale node.
    await waitFor(() => {
      const m = container.querySelector('mark[data-thread-id="T1"]');
      expect(m && m.classList.contains('comment-highlight-pulse')).toBe(false);
    }, { timeout: 2000 });
  }, TEST_TIMEOUT);

  it('moderator: deleteCommentThread failure is swallowed (warn + reload)', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.deleteCommentThread.mockRejectedValue(new Error('nope'));
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, delete: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.click(screen.getByTitle('Delete thread'));
    fireEvent.click(screen.getByRole('button', { name: /^Delete$/ }));
    await waitFor(() => expect(warn).toHaveBeenCalledWith('Failed to delete thread', expect.any(Error)));
  }, TEST_TIMEOUT);

  // --- toast integration: #1-apply -------------------------------------------

  it('[#1] createCommentThread failure shows an error toast with the reason', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.createCommentThread.mockRejectedValue(new Error('server exploded'));
    const { container } = await mountAndSettle();
    const article = container.querySelector('article.article-prose');
    const p = article.querySelector('p');
    const foxNode = Array.from(p.childNodes).find(
      (n) => n.nodeType === Node.TEXT_NODE && n.data.includes('fox'));
    const foxStart = foxNode.data.indexOf('fox');
    const range = document.createRange();
    range.setStart(foxNode, foxStart);
    range.setEnd(foxNode, foxStart + 3);
    vi.spyOn(window, 'getSelection').mockReturnValue({
      rangeCount: 1, isCollapsed: false, getRangeAt: () => range, removeAllRanges: vi.fn(),
    });
    fireEvent.mouseUp(article);
    const floating = await screen.findByTestId('comment-add-floating');
    fireEvent.click(floating);
    const textarea = await screen.findByPlaceholderText('Add a comment');
    fireEvent.change(textarea, { target: { value: 'hi' } });
    fireEvent.click(screen.getByRole('button', { name: /^Comment$/ }));
    expect(await screen.findByText(/Couldn't post comment.*server exploded/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('[#1] addCommentReply failure shows an error toast with the reason', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.addCommentReply.mockRejectedValue(new Error('network down'));
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.change(screen.getByPlaceholderText('Reply…'), { target: { value: 'r' } });
    fireEvent.click(screen.getByRole('button', { name: 'Reply' }));
    expect(await screen.findByText(/Couldn't post reply.*network down/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('[#1] resolve failure shows error toast and revert shows original status', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.resolveCommentThread.mockRejectedValue(new Error('forbidden'));
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.click(screen.getByRole('button', { name: 'Resolve' }));
    expect(await screen.findByText(/Couldn't update thread.*forbidden/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('[#1] resolve success shows a success toast', async () => {
    api.resolveCommentThread.mockResolvedValue({});
    // After resolve, loadThreads returns the thread as resolved
    api.listCommentThreads
      .mockResolvedValueOnce({ threads: [THREAD] })
      .mockResolvedValueOnce({ threads: [THREAD] })
      .mockResolvedValueOnce({ threads: [{ ...THREAD, status: 'resolved' }] });
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.click(screen.getByRole('button', { name: 'Resolve' }));
    expect(await screen.findByText('Thread resolved')).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('[#1] delete failure shows error toast', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    api.deleteCommentThread.mockRejectedValue(new Error('gone'));
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, delete: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.click(screen.getByTitle('Delete thread'));
    fireEvent.click(screen.getByRole('button', { name: /^Delete$/ }));
    expect(await screen.findByText(/Couldn't delete thread.*gone/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('[#1] delete success shows a success toast', async () => {
    api.deleteCommentThread.mockResolvedValue({});
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, delete: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    fireEvent.click(screen.getByTitle('Delete thread'));
    fireEvent.click(screen.getByRole('button', { name: /^Delete$/ }));
    expect(await screen.findByText('Thread deleted')).toBeInTheDocument();
  }, TEST_TIMEOUT);

  // --- optimistic resolve/reopen: #54 ----------------------------------------

  it('[#54] resolve flips thread status optimistically before API responds', async () => {
    // Hold the resolve promise until we assert the optimistic state.
    let resolveResolve;
    api.resolveCommentThread.mockReturnValue(new Promise((res) => { resolveResolve = res; }));
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));

    // Resolve button visible for the open thread.
    const resolveBtn = screen.getByRole('button', { name: 'Resolve' });
    fireEvent.click(resolveBtn);

    // Optimistic: drawer switches to "no open threads" view immediately (Resolve
    // button disappears, Reopen appears for the now-resolved thread).
    // With the default 'open' filter, the thread disappears from view.
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Resolve' })).toBeNull());

    // Let the API call complete.
    await act(async () => { resolveResolve({}); });
    await waitFor(() => expect(api.resolveCommentThread).toHaveBeenCalledWith('T1'));
  }, TEST_TIMEOUT);

  it('[#54] resolve failure reverts status and shows error toast', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    // First reject, keep threads returning open so revert is visible.
    api.resolveCommentThread.mockRejectedValue(new Error('forbidden'));
    await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));

    const resolveBtn = screen.getByRole('button', { name: 'Resolve' });
    fireEvent.click(resolveBtn);

    // After rejection, thread reverts to open → Resolve button is back.
    expect(await screen.findByRole('button', { name: 'Resolve' })).toBeInTheDocument();
    // Error toast with reason.
    expect(await screen.findByText(/Couldn't update thread.*forbidden/)).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('[#54] reopen flips thread status optimistically before API responds', async () => {
    let resolveReopen;
    api.reopenCommentThread.mockReturnValue(new Promise((res) => { resolveReopen = res; }));
    api.listCommentThreads.mockResolvedValue({ threads: [{ ...THREAD, status: 'resolved' }] });
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    // Switch to 'resolved' filter to see the resolved thread.
    fireEvent.change(screen.getByRole('combobox'), { target: { value: 'resolved' } });
    const reopenBtn = await screen.findByRole('button', { name: 'Reopen' });
    fireEvent.click(reopenBtn);

    // Optimistic: resolved thread disappears from 'resolved' filter immediately.
    await waitFor(() => expect(screen.queryByRole('button', { name: 'Reopen' })).toBeNull());

    await act(async () => { resolveReopen({}); });
    await waitFor(() => expect(api.reopenCommentThread).toHaveBeenCalledWith('T1'));
  }, TEST_TIMEOUT);

  it('puts a table of the page into a scroll container, so it cannot run under the table of contents', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      contentHtml: '<p>The quick brown fox jumps</p><table><tbody><tr><td>cell</td></tr></tbody></table>',
    }));
    const { container } = renderPageView();
    expect(await screen.findByTestId('page-view')).toBeInTheDocument();
    await waitFor(() => expect(container.querySelector('article > .table-scroll > table')).not.toBeNull());
  }, TEST_TIMEOUT);

  // --- code-copy clipboard failure: #12 ----------------------------------------

  it('[#12] clipboard write failure in addCopyButtons shows an error toast', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    // Inject a <pre><code> block into the page HTML so addCopyButtons has something to inject.
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      contentHtml: '<p>The quick brown fox jumps</p><pre><code>some code</code></pre>',
    }));
    // Clipboard will reject — simulating a permissions-denied scenario.
    const writeText = vi.fn().mockRejectedValue(new Error('NotAllowedError'));
    vi.stubGlobal('navigator', { ...globalThis.navigator, clipboard: { writeText } });

    const { container } = renderPageView();
    // Wait for page to load fully.
    await waitFor(() => expect(api.getPage.mock.calls.length).toBeGreaterThanOrEqual(1));
    expect(await screen.findByTestId('page-view')).toBeInTheDocument();

    // addCopyButtons effect will have run; find the injected button inside the <pre>.
    const copyBtn = await waitFor(() => {
      const btn = container.querySelector('.code-copy-btn');
      if (!btn) throw new Error('copy button not yet injected');
      return btn;
    });

    await act(async () => { copyBtn.click(); });

    // Flush the rejected promise chain.
    await new Promise((r) => setTimeout(r, 0));

    // Error toast must appear.
    expect(await screen.findByText(/Couldn't copy to clipboard/i)).toBeInTheDocument();
    // console.warn is still called for diagnostics.
    expect(console.warn).toHaveBeenCalledWith(
      '[codeCopy] clipboard write failed',
      expect.anything(),
    );
  }, TEST_TIMEOUT);

  it('highlights fenced code blocks that declare a language', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      contentHtml: '<pre><code class="language-js">const x = 1;</code></pre>',
    }));
    const { container } = renderPageView();
    expect(await screen.findByTestId('page-view')).toBeInTheDocument();
    await waitFor(() => expect(container.querySelector('.article-prose .hljs-keyword')).not.toBeNull());
    expect(container.querySelector('code.language-js').textContent).toBe('const x = 1;');
  }, TEST_TIMEOUT);

  // --- Modal shell for delete and rename: #31/#33 ----------------------------

  it('[#31] delete modal uses Modal shell (role=dialog, Esc closes)', async () => {
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, delete: true, rename: true } }));
    renderPageView();
    await awaitStableLoaded();

    // Open delete modal.
    fireEvent.click(screen.getByTestId('delete-page-button'));
    const dialog = screen.getByRole('dialog');
    expect(dialog).toBeInTheDocument();
    expect(screen.getByText(/Are you sure you want to delete/)).toBeInTheDocument();

    // Esc closes.
    fireEvent(document.querySelector('dialog[open]'), new Event('cancel', { cancelable: true })); // native Esc on a modal dialog
    expect(screen.queryByRole('dialog')).toBeNull();
  }, TEST_TIMEOUT);

  it('[#31] delete modal Delete button calls api.deletePage', async () => {
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, delete: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('delete-page-button'));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^Delete$/ }));
    await waitFor(() => expect(api.deletePage).toHaveBeenCalledWith('Foo'));
  }, TEST_TIMEOUT);

  it('[#33] rename modal uses Modal shell (role=dialog, Esc closes)', async () => {
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, rename: true } }));
    renderPageView();
    await awaitStableLoaded();

    // Open rename modal.
    fireEvent.click(screen.getByTestId('rename-page-button'));
    const dialog = screen.getByRole('dialog');
    expect(dialog).toBeInTheDocument();
    expect(screen.getByLabelText(/New name for/)).toBeInTheDocument();

    // Esc closes.
    fireEvent(document.querySelector('dialog[open]'), new Event('cancel', { cancelable: true })); // native Esc on a modal dialog
    expect(screen.queryByRole('dialog')).toBeNull();
  }, TEST_TIMEOUT);

  it('[#33] rename modal Rename button calls api.renamePage', async () => {
    api.getPage.mockImplementation(async () => ({ ...PAGE, permissions: { edit: true, rename: true } }));
    renderPageView();
    await awaitStableLoaded();
    fireEvent.click(screen.getByTestId('rename-page-button'));
    const dialog = await screen.findByRole('dialog');
    // Query within the modal dialog to avoid clashing with the trigger button.
    const input = dialog.querySelector('input[type="text"]');
    fireEvent.change(input, { target: { value: 'NewName' } });
    // The submit "Rename" button inside the modal has class btn-primary.
    const submitBtn = dialog.querySelector('.btn-primary');
    fireEvent.click(submitBtn);
    await waitFor(() => expect(api.renamePage).toHaveBeenCalledWith('Foo', 'NewName'));
  }, TEST_TIMEOUT);
});

describe('PageView SSR data-island seeding', () => {
  afterEach(() => { delete window.__WIKANTIK_PAGE__; });

  it('renders content from window.__WIKANTIK_PAGE__ without waiting for the fetch', async () => {
    // Crawler / first-paint scenario: the SSR data island supplies content. Even
    // if the /api/pages fetch never resolves (a crawler's renderer may not reach
    // it), the reader must show content — not a Loading spinner (the Soft 404
    // cause). Seeded data + PageView's spinner guard make that hold.
    window.__WIKANTIK_PAGE__ = {
      name: 'Foo',
      contentHtml: '<p>SEEDED island content</p>',
      content: 'SEEDED island content',
      permissions: {},
      metadata: {},
      exists: true,
    };
    let resolveGet;
    api.getPage.mockImplementation(() => new Promise((res) => { resolveGet = res; }));

    renderPageView('/wiki/Foo');

    await waitFor(() => {
      expect(screen.getByText('SEEDED island content')).toBeInTheDocument();
    });
    expect(screen.queryByText('Loading…')).toBeNull();

    // Resolve the dangling fetch so the unhandled promise doesn't leak into the
    // worker pool.
    resolveGet?.({ ...PAGE });
  }, TEST_TIMEOUT);

  function seedIsland() {
    window.__WIKANTIK_PAGE__ = {
      name: 'Foo',
      contentHtml: '<p>SEEDED island content</p>',
      content: 'SEEDED island content',
      permissions: {},
      metadata: {},
      exists: true,
    };
  }

  it('first render shows the seeded page with no loading element and no request before paint', () => {
    seedIsland();
    api.getPage.mockImplementation(() => new Promise(() => {}));
    renderPageView('/wiki/Foo');
    // Synchronously after the first render: content is there, no spinner.
    expect(screen.getByText('SEEDED island content')).toBeInTheDocument();
    expect(document.querySelector('.loading')).toBeNull();
    expect(screen.queryByText('Loading…')).toBeNull();
    // One background refresh, not a refetch storm.
    expect(api.getPage.mock.calls.length).toBeLessThanOrEqual(1);
  });

  it('after an identity change the seeded body is not shown again', async () => {
    seedIsland();
    let resolveGet;
    api.getPage.mockImplementation(() => new Promise((res) => { resolveGet = res; }));
    const { queryClient } = renderPageView('/wiki/Foo');
    expect(screen.getByText('SEEDED island content')).toBeInTheDocument();

    act(() => { queryClient.resetQueries(); });

    expect(await screen.findByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByText('SEEDED island content')).toBeNull();

    await act(async () => { resolveGet({ ...PAGE, contentHtml: '<p>fresh body</p>' }); });
    expect(await screen.findByText('fresh body')).toBeInTheDocument();
    expect(screen.queryByText('SEEDED island content')).toBeNull();
  });

  it('a background refresh keeps the current page visible', async () => {
    api.getPage.mockImplementation(async () => ({ ...PAGE, contentHtml: '<p>current body</p>' }));
    const { queryClient } = renderPageView('/wiki/Foo');
    expect(await screen.findByText('current body')).toBeInTheDocument();
    let resolveGet;
    api.getPage.mockImplementation(() => new Promise((res) => { resolveGet = res; }));
    let refetching;
    act(() => { refetching = queryClient.refetchQueries({ queryKey: ['page', 'Foo', 'view'] }); });
    await waitFor(() => expect(resolveGet).toBeTypeOf('function'));
    expect(screen.getByText('current body')).toBeInTheDocument();
    expect(screen.queryByText('Loading…')).toBeNull();
    await act(async () => { resolveGet({ ...PAGE, contentHtml: '<p>newer body</p>' }); await refetching; });
    expect(await screen.findByText('newer body')).toBeInTheDocument();
  });
});

describe('PageView export-cluster entry point', () => {
  it('shows the export-cluster button for an authenticated user on a hub page with a known cluster', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      metadata: { type: 'hub', cluster: 'finance' },
    }));
    await mountAndSettle();
    expect(screen.getByTestId('export-cluster-button')).toBeInTheDocument();
  }, TEST_TIMEOUT);

  it('does not show the export-cluster button for a non-hub page', async () => {
    await mountAndSettle();
    expect(screen.queryByTestId('export-cluster-button')).toBeNull();
  }, TEST_TIMEOUT);
});

describe('PageView frontmatter tag chips', () => {
  it('links each chip to the tag view by the normalised tag, so it lands where an inline #tag lands', async () => {
    api.getPage.mockImplementation(async () => ({ ...PAGE, metadata: { tags: ['Foo', 'Team/Core'] } }));
    const { container } = await mountAndSettle();
    const hrefs = [...container.querySelectorAll('a.tag')].map((a) => a.getAttribute('href'));
    expect(hrefs).toEqual(['/search?tag=foo', '/search?tag=team-core']);
  }, TEST_TIMEOUT);
});

describe('PageView link previews', () => {
  it('hovering an internal link in the article shows the preview card after the open delay', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      contentHtml: '<p>See <a href="/wiki/LinkedHub">the hub</a></p>',
    }));
    const { container } = await mountAndSettle();
    const link = container.querySelector('a[href="/wiki/LinkedHub"]');
    expect(link).toBeTruthy();
    vi.useFakeTimers();
    try {
      fireEvent.mouseOver(link);
      await act(async () => { await vi.advanceTimersByTimeAsync(400); });
    } finally {
      vi.useRealTimers();
    }
    expect(screen.getByTestId('link-preview-card')).toHaveTextContent('About the hub.');
  }, TEST_TIMEOUT);
});

describe('PageView comment composer @-mention autocomplete', () => {
  // Opens the inline composer over the word "fox", types "hi @al" with the caret
  // at the end, and returns once the picker's 150 ms debounce has comfortably elapsed.
  async function typeMentionInComposer(container) {
    const article = container.querySelector('article.article-prose');
    const p = article.querySelector('p');
    const foxNode = Array.from(p.childNodes).find(
      (n) => n.nodeType === Node.TEXT_NODE && n.data.includes('fox'));
    const foxStart = foxNode.data.indexOf('fox');
    const range = document.createRange();
    range.setStart(foxNode, foxStart);
    range.setEnd(foxNode, foxStart + 3);
    vi.spyOn(window, 'getSelection').mockReturnValue({
      rangeCount: 1, isCollapsed: false, getRangeAt: () => range, removeAllRanges: vi.fn(),
    });
    fireEvent.mouseUp(article);
    fireEvent.click(await screen.findByTestId('comment-add-floating'));
    const textarea = await screen.findByPlaceholderText('Add a comment');
    fireEvent.change(textarea, { target: { value: 'hi @al', selectionStart: 6, selectionEnd: 6 } });
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 400)); });
  }

  it('signed-in viewer: typing @al queries the mentionable-users endpoint', async () => {
    const { container } = await mountAndSettle();
    await typeMentionInComposer(container);
    expect(api.listMentionableUsers).toHaveBeenCalledWith('al');
  }, TEST_TIMEOUT);

  it('picking a candidate inserts the stored display-name token into the composer', async () => {
    api.listMentionableUsers.mockResolvedValue({ users: [{ id: 'u-alice', displayName: 'Alice A' }] });
    const { container } = await mountAndSettle();
    await typeMentionInComposer(container);
    const textarea = screen.getByPlaceholderText('Add a comment');
    fireEvent.keyDown(textarea, { key: 'Enter' });
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 50)); });
    expect(textarea.value).toBe('hi @[Alice A](user:u-alice) ');
  }, TEST_TIMEOUT);

  it('anonymous viewer: typing @al never queries the mentionable-users endpoint', async () => {
    // /api/users/mentionable answers 401 to anonymous callers (login names are email
    // addresses under SSO), and a 401 would fire the global re-auth event on every keystroke.
    api.getUser.mockResolvedValue({ authenticated: false, roles: [] });
    const { container } = renderPageView();
    await waitFor(() => {
      expect(screen.getByTestId('page-view')).toBeInTheDocument();
      expect(screen.getByTestId('comments-toggle-button')).toBeInTheDocument();
    });
    await typeMentionInComposer(container);
    expect(api.listMentionableUsers).not.toHaveBeenCalled();
  }, TEST_TIMEOUT);
});

describe('PageView display names in comments', () => {
  const MENTION_THREAD = {
    id: 'T5',
    status: 'open',
    anchor: { exact: 'quick brown', prefix: 'The ', suffix: ' fox' },
    comments: [
      { id: 'C5', author: 'Bob B', authorId: 'u-bob', body: 'cc @[Old Name](user:u-carol)', createdAt: '2026-01-01T00:00:00Z' },
      { id: 'C6', author: 'Alice A', authorId: 'u-alice', body: 'mine', createdAt: '2026-01-02T00:00:00Z' },
    ],
  };

  it('passes the mentions map to the drawer so chips show the current display name', async () => {
    api.listCommentThreads.mockResolvedValue({ threads: [MENTION_THREAD], mentions: { 'u-carol': 'Carol C' } });
    const { container } = await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    await waitFor(() => expect(container.querySelector('.comment-mention-chip')?.textContent).toBe('@Carol C'));
  }, TEST_TIMEOUT);

  it('renders a token as plain @snapshot text, not a chip, when the response carries no mentions map', async () => {
    api.listCommentThreads.mockResolvedValue({ threads: [MENTION_THREAD] });
    const { container } = await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    await waitFor(() => expect(container.querySelector('.comment-item')?.textContent).toContain('cc @Old Name'));
    expect(container.querySelector('.comment-mention-chip')).toBeNull();
  }, TEST_TIMEOUT);

  it('marks the signed-in member\'s own comment using user.userId from /api/auth/user', async () => {
    api.getUser.mockResolvedValue({ authenticated: true, username: 'Alice A', userId: 'u-alice', roles: [] });
    api.listCommentThreads.mockResolvedValue({ threads: [MENTION_THREAD], mentions: {} });
    const { container } = await mountAndSettle();
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    await waitFor(() => expect(container.querySelectorAll('.comment-item.mine')).toHaveLength(1));
    expect(container.querySelector('.comment-item.mine').textContent).toContain('mine');
  }, TEST_TIMEOUT);

  it('an anonymous viewer never has a comment marked as theirs', async () => {
    api.getUser.mockResolvedValue({ authenticated: false, roles: [] });
    api.listCommentThreads.mockResolvedValue({ threads: [MENTION_THREAD], mentions: {} });
    const { container } = renderPageView();
    fireEvent.click(await screen.findByTestId('comments-toggle-button'));
    await waitFor(() => expect(container.querySelectorAll('.comment-item').length).toBeGreaterThan(0));
    expect(container.querySelector('.comment-item.mine')).toBeNull();
  }, TEST_TIMEOUT);
});

describe('PageView section deep links', () => {
  // The browser's own fragment scroll runs against the server-rendered layout, which createRoot
  // replaces with a taller SPA layout, so PageView must land the reader on the section itself
  // (pinFragmentTarget — its drift / reader-input / settle behaviour is covered in fragmentScroll.test.js).
  const SECTIONED = {
    ...PAGE,
    contentHtml: '<h2>Intro</h2><p>a</p><h2>Second Part</h2><p>b</p><h3>Deep Detail</h3><p>c</p>',
  };
  const headingScrolls = () =>
    Element.prototype.scrollIntoView.mock.contexts.filter((el) => /^H[23]$/.test(el?.tagName));

  // PageView reads the fragment from the real URL, as a cold-loaded deep link presents it.
  function renderAt(url) {
    window.history.replaceState(null, '', url);
    return renderPageView(url);
  }

  beforeEach(() => {
    api.getPage.mockImplementation(async () => ({ ...SECTIONED }));
  });

  afterEach(() => {
    window.history.replaceState(null, '', '/');
  });

  it('scrolls the fragment\'s heading into view exactly once, once the page has loaded', async () => {
    renderAt('/wiki/Foo#second-part');
    await awaitStableLoaded();

    await waitFor(() => expect(headingScrolls()).toHaveLength(1));
    expect(headingScrolls()[0].id).toBe('second-part');
    expect(Element.prototype.scrollIntoView).toHaveBeenCalledWith({ block: 'start', behavior: 'instant' });
  }, TEST_TIMEOUT);

  it('keeps the section pinned while the page settles, and lets go when the page unmounts', async () => {
    const { unmount } = renderAt('/wiki/Foo#second-part');
    await awaitStableLoaded();
    await waitFor(() => expect(headingScrolls()).toHaveLength(1));

    // Late layout work (a web-font swap) pushes the section down: the pin re-lands it.
    Element.prototype.getBoundingClientRect = vi.fn(() => ({ ...FIXED_RECT, top: 1138 }));
    await waitFor(() => expect(headingScrolls().length).toBeGreaterThanOrEqual(1));

    // Unmounting stops the pin: its frame loop and reader-input listeners do not outlive the page.
    const removeSpy = vi.spyOn(window, 'removeEventListener');
    unmount();
    expect(removeSpy.mock.calls.some(([type, , capture]) => type === 'wheel' && capture === true)).toBe(true);
  }, TEST_TIMEOUT);

  it('scrolls nothing when the URL has no fragment', async () => {
    renderAt('/wiki/Foo');
    await awaitStableLoaded();

    expect(headingScrolls()).toHaveLength(0);
  }, TEST_TIMEOUT);

  it('navigating to Bar#section waits for Bar instead of pinning the previous page still on screen', async () => {
    // The first render after an in-app navigation still shows Foo's article — which carries the same
    // heading ids — before the query flips to loading; pinning then would scroll Foo's content.
    let resolveBar;
    api.getPage.mockImplementation((pageName) => (pageName === 'Bar'
      ? new Promise((resolve) => { resolveBar = () => resolve({ ...SECTIONED, name: 'Bar' }); })
      : Promise.resolve({ ...SECTIONED })));
    let navigateTo;
    function NavProbe() {
      navigateTo = useNavigate();
      return null;
    }
    window.history.replaceState(null, '', '/wiki/Foo');
    renderWithQueryClient(
      <MemoryRouter initialEntries={['/wiki/Foo']}>
        <ToastProvider>
          <AuthProvider>
            <NavProbe />
            <Routes>
              <Route path="/wiki/:name" element={<PageView />} />
            </Routes>
          </AuthProvider>
        </ToastProvider>
      </MemoryRouter>,
    );
    await awaitStableLoaded();

    // BrowserRouter pushes the URL before rendering; mirror that for the in-memory router.
    window.history.replaceState(null, '', '/wiki/Bar#second-part');
    act(() => navigateTo('/wiki/Bar#second-part'));
    await waitFor(() => expect(resolveBar).toBeTypeOf('function'));
    expect(headingScrolls()).toHaveLength(0);

    await act(async () => resolveBar());
    await waitFor(() => expect(screen.getByTestId('page-view').dataset.pageName).toBe('Bar'));
    await waitFor(() => expect(headingScrolls()).toHaveLength(1));
    expect(headingScrolls()[0].id).toBe('second-part');
  }, TEST_TIMEOUT);

  it('clicking a heading anchor copies the section link and confirms with a toast', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    try {
      const { container } = renderAt('/wiki/Foo');
      await awaitStableLoaded();
      await waitFor(() => expect(container.querySelector('#second-part a.heading-anchor')).toBeTruthy());

      fireEvent.click(container.querySelector('#second-part a.heading-anchor'));

      expect(await screen.findByText('Link copied')).toBeInTheDocument();
      expect(writeText).toHaveBeenCalledWith(expect.stringMatching(/#second-part$/));
    } finally {
      vi.unstubAllGlobals();
    }
  }, TEST_TIMEOUT);
});

describe('PageView block references', () => {
  const BLOCKS = {
    ...PAGE,
    version: 5,
    contentHtml: '<div class="inserted-page"><p id="^abc" data-block="0" class="inc">included</p></div>'
      + '<p id="^abc" data-block="0" class="own">own block</p><p data-block="1" class="plain">plain block</p>',
  };
  const flashed = () => document.querySelector('.block-target-flash');

  function renderAt(url) {
    window.history.replaceState(null, '', url);
    return renderPageView(url);
  }

  beforeEach(() => {
    api.getPage.mockImplementation(async () => ({ ...BLOCKS }));
  });

  afterEach(() => {
    window.history.replaceState(null, '', '/');
  });

  it('lands on an encoded block fragment, on the page own element, and flashes it', async () => {
    renderAt('/wiki/Foo#%5Eabc');
    await awaitStableLoaded();
    await waitFor(() => expect(flashed()).toBeTruthy());
    expect(flashed().className).toContain('own');
    expect(Element.prototype.scrollIntoView.mock.contexts.some((el) => el.className.includes('own'))).toBe(true);
    expect(Element.prototype.scrollIntoView.mock.contexts.some((el) => el.className === 'inc')).toBe(false);
  }, TEST_TIMEOUT);

  it('toasts when the block is missing', async () => {
    renderAt('/wiki/Foo#^nope');
    await awaitStableLoaded();
    expect(await screen.findByText('Block ^nope not found on this page')).toBeInTheDocument();
    expect(flashed()).toBeNull();
  }, TEST_TIMEOUT);

  it('adds block link buttons only to the page own blocks, and edit-capable pages can assign', async () => {
    const { container } = renderAt('/wiki/Foo');
    await awaitStableLoaded();
    await waitFor(() => expect(container.querySelectorAll('.block-link-btn').length).toBe(2));
    expect(container.querySelector('.inserted-page .block-link-btn')).toBeNull();
  }, TEST_TIMEOUT);

  it('hides id-less buttons without edit permission or on a derived page', async () => {
    api.getPage.mockImplementation(async () => ({ ...BLOCKS, permissions: { edit: false } }));
    const { container, unmount } = renderAt('/wiki/Foo');
    await awaitStableLoaded();
    await waitFor(() => expect(container.querySelectorAll('.block-link-btn').length).toBe(1));
    unmount();
    api.getPage.mockImplementation(async () => ({ ...BLOCKS, metadata: { derived_from: 'x.pdf' } }));
    const again = renderAt('/wiki/Foo');
    await awaitStableLoaded();
    await waitFor(() => expect(again.container.querySelectorAll('.block-link-btn').length).toBe(1));
  }, TEST_TIMEOUT);

  it('assigns with the page version, then copies the wikilink and toasts', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    api.assignBlockId.mockResolvedValue({ id: 'new123', version: 6 });
    try {
      const { container } = renderAt('/wiki/Foo');
      await awaitStableLoaded();
      await waitFor(() => expect(container.querySelector('.plain .block-link-btn')).toBeTruthy());
      fireEvent.click(container.querySelector('.plain .block-link-btn'));
      expect(await screen.findByText('Link copied')).toBeInTheDocument();
      expect(api.assignBlockId).toHaveBeenCalledWith('Foo', expect.objectContaining({ version: 5, index: 1 }));
      expect(writeText).toHaveBeenCalledWith('[[Foo#^new123]]');
    } finally {
      vi.unstubAllGlobals();
    }
  }, TEST_TIMEOUT);

  it('shows the error toast for a copy failure', async () => {
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn().mockRejectedValue(new Error('no')) } });
    try {
      const { container } = renderAt('/wiki/Foo');
      await awaitStableLoaded();
      await waitFor(() => expect(container.querySelector('.own .block-link-btn')).toBeTruthy());
      fireEvent.click(container.querySelector('.own .block-link-btn'));
      expect(await screen.findByText("Couldn't copy link")).toBeInTheDocument();
    } finally {
      vi.unstubAllGlobals();
    }
  }, TEST_TIMEOUT);

  it('a toast after landing does not re-scroll, re-flash or re-toast, and a dismissed missing-block toast stays dismissed', async () => {
    renderAt('/wiki/Foo#^nope');
    await awaitStableLoaded();
    const toastText = 'Block ^nope not found on this page';
    expect(await screen.findByText(toastText)).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText('Dismiss'));
    expect(screen.queryByText(toastText)).toBeNull();
    // another toast re-renders the provider
    const writeText = vi.fn().mockRejectedValue(new Error('no'));
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    try {
      const own = document.querySelector('.own .block-link-btn');
      await waitFor(() => expect(document.querySelector('.own .block-link-btn')).toBeTruthy());
      fireEvent.click(own);
      expect(await screen.findByText("Couldn't copy link")).toBeInTheDocument();
      expect(screen.queryByText(toastText)).toBeNull();
    } finally { vi.unstubAllGlobals(); }
  }, TEST_TIMEOUT);

  it('does not scroll again when a toast appears after landing', async () => {
    renderAt('/wiki/Foo#^abc');
    await awaitStableLoaded();
    await waitFor(() => expect(flashed()).toBeTruthy());
    const scrolls = Element.prototype.scrollIntoView.mock.calls.length;
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn().mockRejectedValue(new Error('no')) } });
    try {
      fireEvent.click(document.querySelector('.own .block-link-btn'));
      expect(await screen.findByText("Couldn't copy link")).toBeInTheDocument();
      expect(Element.prototype.scrollIntoView.mock.calls.length).toBe(scrolls);
    } finally { vi.unstubAllGlobals(); }
  }, TEST_TIMEOUT);

  it('two consecutive assigns send the bumped version the second time', async () => {
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn().mockResolvedValue(undefined) } });
    api.getPage.mockImplementation(async () => ({ ...BLOCKS, contentHtml: '<p data-block="0" class="a">a</p><p data-block="1" class="b">b</p>' }));
    api.assignBlockId.mockResolvedValueOnce({ id: 'aaa111', version: 6 }).mockResolvedValueOnce({ id: 'bbb222', version: 7 });
    try {
      const { container } = renderAt('/wiki/Foo');
      await awaitStableLoaded();
      await waitFor(() => expect(container.querySelector('.b .block-link-btn')).toBeTruthy());
      fireEvent.click(container.querySelector('.a .block-link-btn'));
      expect(await screen.findByText('Link copied')).toBeInTheDocument();
      fireEvent.click(container.querySelector('.b .block-link-btn'));
      await waitFor(() => expect(api.assignBlockId).toHaveBeenCalledTimes(2));
      expect(api.assignBlockId.mock.calls[1][1].version).toBe(6);
    } finally { vi.unstubAllGlobals(); }
  }, TEST_TIMEOUT);

  it('lands and flashes when a same-page block link is clicked', async () => {
    api.getPage.mockImplementation(async () => ({ ...BLOCKS,
      contentHtml: '<a class="lnk" href="/wiki/Foo#^abc">jump</a><p id="^abc" data-block="0" class="own">own</p>' }));
    const { container } = renderAt('/wiki/Foo');
    await awaitStableLoaded();
    expect(flashed()).toBeNull();
    fireEvent.click(container.querySelector('a.lnk'));
    await waitFor(() => expect(flashed()).toBeTruthy());
  }, TEST_TIMEOUT);

  it('decodes the fragment exactly once (an id containing %)', async () => {
    api.getPage.mockImplementation(async () => ({ ...BLOCKS, contentHtml: '<p id="x%41">t</p><p id="xA">u</p>' }));
    renderAt('/wiki/Foo#x%2541');
    await awaitStableLoaded();
    await waitFor(() => expect(Element.prototype.scrollIntoView.mock.contexts.some((el) => el.id === 'x%41')).toBe(true));
    expect(Element.prototype.scrollIntoView.mock.contexts.some((el) => el.id === 'xA')).toBe(false);
  }, TEST_TIMEOUT);
});

describe('PageView locked access rules banner (#104)', () => {
  it('shows administrators why the page is locked: a body line, or the frontmatter field', async () => {
    api.getPage.mockImplementation(async () => ({
      ...PAGE,
      accessRules: {
        locked: true,
        reasons: [
          { shape: 'IN_FRONTMATTER', field: 'summary', text: '[{ALLOW view Admin}]' },
          { shape: 'DENY', line: 3, text: '[{DENY view Bob}]' },
        ],
      },
    }));
    await mountAndSettle();
    const banner = screen.getByTestId('locked-access-rules-banner');
    expect(banner).toHaveTextContent("Access rules on this page can't be read");
    // A persistent banner, not an interruption: announced politely, not as an alert on every view.
    expect(banner).toHaveAttribute('role', 'status');
    const items = banner.querySelectorAll('li');
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent('Frontmatter field summary');
    expect(items[0]).not.toHaveTextContent('Line');
    expect(items[0]).toHaveTextContent('IN_FRONTMATTER');
    expect(items[1]).toHaveTextContent('Line 3');
    expect(items[1]).toHaveTextContent('[{DENY view Bob}]');
    expect(items[1]).toHaveTextContent('DENY');
  }, TEST_TIMEOUT);

  it('renders no banner when the payload carries no accessRules key', async () => {
    await mountAndSettle();
    expect(screen.queryByTestId('locked-access-rules-banner')).not.toBeInTheDocument();
  }, TEST_TIMEOUT);
});

describe('PageView reader analytics events', () => {
  let sent;
  beforeEach(() => {
    sent = [];
    // The suite signs in as alice, and a signed-in browser counts as staff and sends nothing (SA-42): this browser
    // has opted back in ("Count my visits"), so the events below are the ones any reader sends.
    localStorage.setItem('wikantik.analytics.countMe', '1');
    localStorage.removeItem('umami.disabled');
    window.umami = { track: vi.fn((arg) => { sent.push(typeof arg === 'function' ? arg({}) : arg); return Promise.resolve(); }) };
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn(() => Promise.resolve()) } });
  });
  afterEach(() => { delete window.umami; vi.unstubAllGlobals(); localStorage.removeItem('wikantik.analytics.countMe'); localStorage.removeItem('umami.disabled'); });

  const events = (name) => sent.filter((p) => p.name === name);

  async function mountWith(html, metadata = { canonical_id: 'cid-1', cluster: ['hubA', 'hubB'] }) {
    api.getPage.mockImplementation(async () => ({ ...PAGE, contentHtml: html, metadata }));
    return mountAndSettle();
  }

  it('wikilink-click carries the canonical_id and the target slug', async () => {
    const { container } = await mountWith('<p><a href="/wiki/Other%20Page?x=1#h">o</a></p>');
    fireEvent.click(container.querySelector('article a'));
    expect(events('wikilink-click')[0].data).toEqual({ canonical_id: 'cid-1', target: 'Other Page' });
  }, TEST_TIMEOUT);

  it('a signed-in browser that has not opted back in sends nothing (SA-42 staff device)', async () => {
    localStorage.removeItem('wikantik.analytics.countMe');
    const { container } = await mountWith('<p><a href="/wiki/Other">o</a> <a href="https://example.com/">x</a></p>');
    const links = container.querySelectorAll('article a');
    fireEvent.click(links[0]);
    fireEvent.click(links[1]);
    expect(localStorage.getItem('umami.disabled')).toBe('1');
    expect(window.umami.track).not.toHaveBeenCalled();
  }, TEST_TIMEOUT);

  it('outbound-click carries the destination host only', async () => {
    const { container } = await mountWith('<p><a href="https://example.com:8443/a/b?q=1">x</a></p>');
    fireEvent.click(container.querySelector('article a'));
    expect(events('outbound-click')[0].data).toEqual({ canonical_id: 'cid-1', dest: 'example.com' });
    expect(events('wikilink-click')).toHaveLength(0);
  }, TEST_TIMEOUT);

  it('a same-origin absolute link is not outbound', async () => {
    const { container } = await mountWith(`<p><a href="${window.location.origin}/somewhere">x</a></p>`);
    fireEvent.click(container.querySelector('article a'));
    expect(events('outbound-click')).toHaveLength(0);
  }, TEST_TIMEOUT);

  it('diagram-interact reports the fence kind for a toolbar button', async () => {
    const { container } = await mountWith('<figure class="wk-fence" data-fence="mermaid"><div class="wk-fence-toolbar"><button class="wk-fence-btn">Expand</button></div></figure>');
    fireEvent.click(container.querySelector('.wk-fence-btn'));
    expect(events('diagram-interact')[0].data).toEqual({ canonical_id: 'cid-1', kind: 'mermaid' });
  }, TEST_TIMEOUT);

  it('diagram-interact reports math for a click on rendered KaTeX', async () => {
    const { container } = await mountWith('<p><span class="katex"><span id="k">x</span></span></p>');
    fireEvent.click(container.querySelector('#k'));
    expect(events('diagram-interact')[0].data).toEqual({ canonical_id: 'cid-1', kind: 'math' });
  }, TEST_TIMEOUT);

  it('video-play carries canonical_id and video_id (not id)', async () => {
    const yt = 'dQw4w9WgXcQ';
    const { container } = await mountWith(`<figure class="wk-youtube"><a class="wk-youtube-link" href="https://www.youtube.com/watch?v&#61;${yt}" title="Intro"><img alt="Intro"></a></figure>`);
    fireEvent.click(container.querySelector('img'));
    await waitFor(() => expect(events('video-play')).toHaveLength(1));
    expect(events('video-play')[0].data).toEqual({ canonical_id: 'cid-1', video_id: yt });
  }, TEST_TIMEOUT);

  it('code-copy carries the language', async () => {
    const { container } = await mountWith('<pre><code class="language-java">int x;</code></pre>');
    fireEvent.click(container.querySelector('.code-copy-btn'));
    await waitFor(() => expect(events('code-copy')).toHaveLength(1));
    expect(events('code-copy')[0].data).toEqual({ canonical_id: 'cid-1', lang: 'java' });
  }, TEST_TIMEOUT);
});


describe('PageView YouTube thumbnails', () => {
  const YT = 'dQw4w9WgXcQ';
  const html = `<figure class="wk-youtube"><a class="wk-youtube-link" href="https://www.youtube.com/watch?v&#61;${YT}" title="Intro">`
    + `<img src="https://i.ytimg.com/vi/${YT}/hqdefault.jpg" alt="Intro" width="480" height="360" /></a>`
    + `<figcaption><a href="https://www.youtube.com/watch?v&#61;${YT}">Intro</a> (YouTube)</figcaption></figure>`;

  async function mountVideo() {
    api.getPage.mockImplementation(async () => ({ ...PAGE, contentHtml: html }));
    const view = renderPageView();
    await waitFor(() => expect(view.container.querySelector('button.wk-youtube-play')).not.toBeNull());
    return view;
  }

  it('a plain click on the thumbnail swaps in the player', async () => {
    const { container } = await mountVideo();
    fireEvent.click(container.querySelector('img'));
    await waitFor(() => expect(container.querySelector('iframe')?.getAttribute('src'))
      .toBe(`https://www.youtube-nocookie.com/embed/${YT}?autoplay=1&rel=0`));
    expect(container.querySelector('a.wk-youtube-link')).toBeNull();
  }, TEST_TIMEOUT);

  it('a ctrl-click leaves the thumbnail alone', async () => {
    const { container } = await mountVideo();
    fireEvent.click(container.querySelector('img'), { ctrlKey: true });
    expect(container.querySelector('iframe')).toBeNull();
    expect(container.querySelector('a.wk-youtube-link')).not.toBeNull();
  }, TEST_TIMEOUT);

  it('two figures on one page each play their own id', async () => {
    const other = 'abcdefghijk';
    const second = html.replaceAll(YT, other);
    api.getPage.mockImplementation(async () => ({ ...PAGE, contentHtml: html + second }));
    const { container } = renderPageView();
    await waitFor(() => expect(container.querySelectorAll('button.wk-youtube-play')).toHaveLength(2));
    const imgs = container.querySelectorAll('img');
    fireEvent.click(imgs[1]);
    fireEvent.click(imgs[0]);
    await waitFor(() => expect(container.querySelectorAll('iframe')).toHaveLength(2));
    const srcs = [...container.querySelectorAll('iframe')].map((i) => i.getAttribute('src'));
    expect(srcs[0]).toContain(`/embed/${YT}?`);
    expect(srcs[1]).toContain(`/embed/${other}?`);
  }, TEST_TIMEOUT);
});

describe('PageView writes and comment threads through the query cache', () => {
  it('a page reopened after a save shows the loading state, not the pre-edit body', async () => {
    const client = createTestQueryClient();
    client.setQueryData(pageKeys.view('Foo'), { ...PAGE, contentHtml: '<p>pre-edit body</p>' });
    afterPageWrite(client, 'Foo');
    api.getPage.mockImplementation(() => new Promise(() => {}));
    renderWithQueryClient(
      <MemoryRouter initialEntries={['/wiki/Foo']}>
        <ToastProvider><AuthProvider>
          <Routes><Route path="/wiki/:name" element={<PageView />} /></Routes>
        </AuthProvider></ToastProvider>
      </MemoryRouter>,
      { client },
    );
    expect(await screen.findByText('Loading…')).toBeInTheDocument();
    expect(screen.queryByText('pre-edit body')).toBeNull();
  }, TEST_TIMEOUT);

  it('threads of page A are never shown under page B', async () => {
    let resolveBThreads;
    api.getPage.mockImplementation(async (n) => ({ ...PAGE, name: n }));
    api.listCommentThreads.mockImplementation((n) => (n === 'Bar'
      ? new Promise((resolve) => { resolveBThreads = () => resolve({ threads: [], mentions: {} }); })
      : Promise.resolve({ threads: [THREAD], mentions: {} })));
    let navigateTo;
    function NavProbe() { navigateTo = useNavigate(); return null; }
    renderWithQueryClient(
      <MemoryRouter initialEntries={['/wiki/Foo']}>
        <ToastProvider><AuthProvider>
          <NavProbe />
          <Routes><Route path="/wiki/:name" element={<PageView />} /></Routes>
        </AuthProvider></ToastProvider>
      </MemoryRouter>,
    );
    await waitFor(() => expect(screen.getByText(/Comments \(1\)/)).toBeInTheDocument());
    fireEvent.click(screen.getByTestId('comments-toggle-button'));
    expect(await screen.findByText('first comment')).toBeInTheDocument();

    act(() => { navigateTo('/wiki/Bar'); });
    await waitFor(() => expect(document.querySelector('[data-page-name="Bar"]')).not.toBeNull());
    expect(screen.queryByText('first comment')).toBeNull();
    await act(async () => { resolveBThreads(); });
    expect(screen.queryByText('first comment')).toBeNull();
  }, TEST_TIMEOUT);
});
