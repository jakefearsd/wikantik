import { describe, it, expect, vi, beforeEach } from 'vitest';
import { screen, fireEvent, waitFor } from '@testing-library/react';
import { renderWithQueryClient } from '../test/queryClient';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router-dom';

vi.mock('../api/client', () => ({
  api: { search: vi.fn(), listPagesByTag: vi.fn() },
}));

import SearchResultsPage from './SearchResultsPage';
import { api } from '../api/client';

const makeResults = (n) =>
  Array.from({ length: n }, (_, i) => ({
    name: `Page${i + 1}`,
    summary: `Summary for page ${i + 1}`,
    score: 0.9,
  }));

const tagPage = (p) => ({ slug: p.name, summary: p.summary, tags: p.tags, cluster: p.cluster });
const mockTag = (results, extra = {}) => api.listPagesByTag.mockResolvedValue({ pages: results.map(tagPage), ...extra });
const mockSearch = (results) => api.search.mockResolvedValue({ results });
const cards = () => screen.findAllByTestId('search-result-card');

const renderPage = (search = '') =>
  renderWithQueryClient(
    <MemoryRouter initialEntries={[`/search${search}`]}>
      <Routes>
        <Route path="/search" element={<SearchResultsPage />} />
      </Routes>
    </MemoryRouter>
  );

// For tests that need to change the query on an already-mounted page (MemoryRouter's
// initialEntries only applies at mount) — a sibling nav button pushes a new URL.
function NavTo({ to, children }) {
  const navigate = useNavigate();
  return <button onClick={() => navigate(to)}>{children}</button>;
}

const renderPageWithNav = (search = '', to = '/search?q=other') =>
  renderWithQueryClient(
    <MemoryRouter initialEntries={[`/search${search}`]}>
      <NavTo to={to}>go to other query</NavTo>
      <Routes>
        <Route path="/search" element={<SearchResultsPage />} />
      </Routes>
    </MemoryRouter>
  );

beforeEach(() => {
  vi.resetAllMocks();
  api.search.mockResolvedValue({ results: [] });
  api.listPagesByTag.mockResolvedValue({ pages: [], total: 0 });
});

describe('SearchResultsPage tag view', () => {
  const TAGGED = [
    { name: 'Alpha', summary: 'First', tags: ['foo', 'bar-baz'], cluster: 'c1' },
    { name: 'Beta', summary: 'Second', tags: ['foo'] },
  ];

  it('/search?tag=foo with no q lists the tagged pages', async () => {
    mockTag(TAGGED);
    renderPage('?tag=foo');
    expect(await cards()).toHaveLength(2);
    expect(screen.getByTestId('search-results-heading')).toHaveTextContent('2 pages tagged #foo');
  });

  it('normalises the tag it was given', async () => {
    mockTag(TAGGED);
    renderPage('?tag=Foo');
    expect(await screen.findByTestId('search-results-heading')).toHaveTextContent('tagged #foo');
  });

  it('asks the structural index for the tag rather than running a text search', async () => {
    api.listPagesByTag.mockResolvedValue({
      pages: [{ slug: 'Alpha', summary: 'First', tags: ['foo'], cluster: 'c1', updated: '2026-01-02T00:00:00Z' }],
    });
    renderPage('?tag=foo');
    await cards();
    expect(api.listPagesByTag).toHaveBeenCalledWith('foo', { cursor: undefined, signal: expect.any(AbortSignal) });
    expect(api.search).not.toHaveBeenCalled();
  });

  it('shows the true total and loads the next batch with the cursor instead of truncating', async () => {
    const first = Array.from({ length: 20 }, (_, i) => ({ name: `P${i}`, tags: ['foo'] }));
    api.listPagesByTag
      .mockResolvedValueOnce({ pages: first.map(tagPage), total: 121, next_cursor: 'CUR1' })
      .mockResolvedValueOnce({ pages: [{ slug: 'Late', tags: ['foo'] }], total: 121 });
    renderPage('?tag=foo');
    expect(await screen.findByTestId('results-count')).toHaveTextContent('Showing 20 of 121');
    expect(screen.getByTestId('search-results-heading')).toHaveTextContent('121 pages tagged #foo');
    fireEvent.click(screen.getByTestId('load-more-button'));
    expect(await screen.findByText('Late')).toBeInTheDocument();
    expect(api.listPagesByTag).toHaveBeenLastCalledWith('foo', { cursor: 'CUR1', signal: expect.any(AbortSignal) });
  });

  it('load more appends the next cursor page', async () => {
    const first = Array.from({ length: 20 }, (_, i) => ({ name: `P${i}`, tags: ['foo'] }));
    api.listPagesByTag
      .mockResolvedValueOnce({ pages: first.map(tagPage), total: 22, next_cursor: 'CUR1' })
      .mockResolvedValueOnce({ pages: [{ slug: 'L1' }, { slug: 'L2' }], total: 22, next_cursor: null });
    renderPage('?tag=foo');
    await cards();
    expect(screen.getAllByTestId('search-result-card')).toHaveLength(20);
    fireEvent.click(screen.getByTestId('load-more-button'));
    await waitFor(() => expect(screen.getAllByTestId('search-result-card')).toHaveLength(22));
    expect(screen.getByText('L1')).toBeInTheDocument();
    expect(screen.getByText('P0')).toBeInTheDocument();
    expect(screen.queryByTestId('load-more-button')).toBeNull();
  });

  it('changing the tag drops the loaded-more rows', async () => {
    const first = Array.from({ length: 20 }, (_, i) => ({ name: `P${i}`, tags: ['foo'] }));
    api.listPagesByTag.mockImplementation(async (tag, { cursor } = {}) => {
      if (tag === 'foo') {
        return cursor
          ? { pages: [{ slug: 'Late' }], total: 21, next_cursor: null }
          : { pages: first.map(tagPage), total: 21, next_cursor: 'CUR1' };
      }
      return { pages: [{ slug: 'Other' }], total: 1 };
    });
    renderPageWithNav('?tag=foo', '/search?tag=bar');
    await cards();
    fireEvent.click(screen.getByTestId('load-more-button'));
    expect(await screen.findByText('Late')).toBeInTheDocument();
    fireEvent.click(screen.getByText('go to other query'));
    expect(await screen.findByText('Other')).toBeInTheDocument();
    expect(screen.queryByText('Late')).toBeNull();
    expect(screen.queryByText('P0')).toBeNull();
  });

  it('a failed load more keeps the rows and says so', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    const first = Array.from({ length: 20 }, (_, i) => ({ name: `P${i}`, tags: ['foo'] }));
    api.listPagesByTag
      .mockResolvedValueOnce({ pages: first.map(tagPage), total: 40, next_cursor: 'CUR1' })
      .mockRejectedValueOnce(new Error('boom'));
    renderPage('?tag=foo');
    await cards();
    fireEvent.click(screen.getByTestId('load-more-button'));
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load more pages; try again.');
    expect(screen.getAllByTestId('search-result-card')).toHaveLength(20);
    expect(warn).toHaveBeenCalled();
  });

  it('with q beside tag, lists the tag and offers a link that searches all pages for q', async () => {
    mockTag(TAGGED);
    renderPage('?tag=foo&q=bar');
    expect(await cards()).toHaveLength(2);
    const link = screen.getByRole('link', { name: /Search all pages for/ });
    expect(link.getAttribute('href')).toBe('/search?q=bar');
  });

  it('result tag chips link to the tag view', async () => {
    mockTag(TAGGED);
    renderPage('?tag=foo');
    await cards();
    const hrefs = [...document.querySelectorAll('.search-result-tags a')].map((a) => a.getAttribute('href'));
    expect(hrefs).toContain('/search?tag=bar-baz');
    expect(hrefs.every((h) => h.startsWith('/search?tag='))).toBe(true);
  });

  it('says so when no page carries the tag', async () => {
    renderPage('?tag=nothing');
    expect(await screen.findByText('No pages are tagged #nothing')).toBeInTheDocument();
  });

  it('shows the loading text, then the error banner on failure', async () => {
    api.listPagesByTag.mockRejectedValue(new Error('down'));
    renderPage('?tag=foo');
    expect(screen.getByText('Loading…')).toBeInTheDocument();
    expect(await screen.findByText(/Could not load the tag: down/)).toBeInTheDocument();
  });
});

describe('SearchResultsPage', () => {
  it('shows empty search state with no query', () => {
    renderPage();
    expect(screen.getByText('Enter a search term to find articles.')).toBeInTheDocument();
  });

  it('shows Searching… then the failure banner', async () => {
    api.search.mockRejectedValue(new Error('nope'));
    renderPage('?q=x');
    expect(screen.getByText('Searching…')).toBeInTheDocument();
    expect(await screen.findByText(/Search failed: nope/)).toBeInTheDocument();
    expect(api.search).toHaveBeenCalledWith('x', 50, { signal: expect.any(AbortSignal) });
  });

  it('renders result cards', async () => {
    mockSearch(makeResults(3));
    renderPage('?q=page');
    expect(await cards()).toHaveLength(3);
  });

  it('shows no figure for the score: it is the search engine\'s own number, not a share of anything', async () => {
    mockSearch([{ name: 'Alpha', score: 2458 }]);
    renderPage('?q=alpha');
    expect((await cards())[0]).not.toHaveTextContent(/2458|%/);
  });

  it('#27 highlights query terms in result titles', async () => {
    mockSearch([{ name: 'Hello World', summary: '', score: 1 }]);
    renderPage('?q=hello');
    await cards();
    const marks = document.querySelectorAll('mark');
    expect(marks.length).toBeGreaterThanOrEqual(1);
    expect(marks[0].textContent).toBe('Hello');
  });

  it('#27 highlights query terms in summaries', async () => {
    mockSearch([{ name: 'MyPage', summary: 'This page is about testing', score: 1 }]);
    renderPage('?q=testing');
    await cards();
    const matchTexts = Array.from(document.querySelectorAll('mark')).map((m) => m.textContent);
    expect(matchTexts).toContain('testing');
  });

  // ── #28: Pagination / load-more ──────────────────────────────────────────

  it('#28 shows first 20 results initially when more than 20 exist', async () => {
    mockSearch(makeResults(25));
    renderPage('?q=page');
    await cards();
    expect(screen.getAllByTestId('search-result-card')).toHaveLength(20);
    expect(screen.getByTestId('load-more-button')).toBeInTheDocument();
    expect(screen.getByTestId('results-count')).toHaveTextContent('Showing 20 of 25');
  });

  it('#28 clicking Load more shows all results and hides the button', async () => {
    mockSearch(makeResults(25));
    renderPage('?q=page');
    await cards();
    fireEvent.click(screen.getByTestId('load-more-button'));
    expect(screen.getAllByTestId('search-result-card')).toHaveLength(25);
    expect(screen.queryByTestId('load-more-button')).not.toBeInTheDocument();
    expect(api.search).toHaveBeenCalledTimes(1);
  });

  it('#28 resets pagination to the first page when the query changes', async () => {
    mockSearch(makeResults(25));
    renderPageWithNav('?q=page');
    await cards();
    fireEvent.click(screen.getByTestId('load-more-button'));
    expect(screen.getAllByTestId('search-result-card')).toHaveLength(25);

    fireEvent.click(screen.getByText('go to other query'));
    expect(await screen.findByTestId('results-count')).toHaveTextContent('Showing 20 of 25');
  });

  it('#28 does not show load-more when 20 or fewer results', async () => {
    mockSearch(makeResults(20));
    renderPage('?q=page');
    expect(await cards()).toHaveLength(20);
    expect(screen.queryByTestId('load-more-button')).not.toBeInTheDocument();
  });

  // ── Search faceting ──────────────────────────────────────────────────────

  const facetedResults = [
    { name: 'P1', summary: '', score: 1, cluster: 'Security', author: 'alice', tags: ['acl'] },
    { name: 'P2', summary: '', score: 1, cluster: 'Security', author: 'bob', tags: [] },
    { name: 'P3', summary: '', score: 1, cluster: 'Operations', author: 'alice', tags: [] },
  ];

  it('filters results when a facet chip is selected', async () => {
    mockSearch(facetedResults);
    renderPage('?q=page');
    expect(await cards()).toHaveLength(3);

    // Selecting the Operations topic narrows to the single matching result.
    fireEvent.click(screen.getByRole('button', { name: /Operations/ }));
    const filtered = screen.getAllByTestId('search-result-card');
    expect(filtered).toHaveLength(1);
    expect(filtered[0]).toHaveAttribute('data-page-name', 'P3');
    expect(screen.getByTestId('search-results-heading')).toHaveTextContent('filtered from 3');
  });

  it('shows a no-match state with a clear control when filters exclude everything', async () => {
    mockSearch(facetedResults);
    renderPage('?q=page');
    await cards();
    // Operations AND author bob never co-occur → empty.
    fireEvent.click(screen.getByRole('button', { name: /Operations/ }));
    fireEvent.click(screen.getByRole('button', { name: /bob/ }));
    expect(screen.queryAllByTestId('search-result-card')).toHaveLength(0);
    expect(screen.getByText('No results match these filters')).toBeInTheDocument();

    // Clearing restores the full set.
    fireEvent.click(screen.getByRole('button', { name: /Clear all filters/ }));
    expect(screen.getAllByTestId('search-result-card')).toHaveLength(3);
  });

  // ── Derived-page badge ───────────────────────────────────────────────────

  it('shows the derived badge for a result synced from an external source', async () => {
    mockSearch([{ name: 'X', summary: '', score: 1, derived: true }]);
    renderPage('?q=page');
    await cards();
    expect(screen.getByTitle('Synced from an external source')).toBeInTheDocument();
  });

  it('does not show the derived badge for a non-derived result', async () => {
    mockSearch([{ name: 'X', summary: '', score: 1 }]);
    renderPage('?q=page');
    await cards();
    expect(screen.queryByTitle('Synced from an external source')).not.toBeInTheDocument();
  });

  // #55 friendly empty state
  it('#55 shows EmptyState when search returns zero results', async () => {
    renderPage('?q=nothing');
    expect(await screen.findByText(/No results for "nothing"/)).toBeInTheDocument();
    expect(screen.getByTestId('search-results-page')).toBeInTheDocument();
    expect(screen.queryAllByTestId('search-result-card')).toHaveLength(0);
  });
});

describe('SearchResultsPage snippet code', () => {
  it('styles inline code as inline and fenced code as a block', async () => {
    mockSearch([{ name: 'Alpha', summary: 's', score: 0.9, contexts: ['Call `doIt()` first.\n\n```js\nlet a = 1;\n```'] }]);
    renderPage('?q=doIt');
    const card = (await cards())[0];
    const inline = Array.from(card.querySelectorAll('code')).find((c) => c.textContent === 'doIt()');
    const block = Array.from(card.querySelectorAll('pre code'))[0];
    expect(inline.style.padding).toBe('0px 4px');
    expect(block.style.padding).toBe('');
  });
});
