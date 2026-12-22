import { useEffect, useMemo, useState } from 'react';
import { useSearchParams, Link } from 'react-router-dom';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { useSearch } from '../queries/search';
import { useDocumentTitle } from '../hooks/useDocumentTitle';
import { highlightTerms } from '../utils/highlight';
import { formatDate } from '../utils/datetime';
import { normaliseTag, tagViewHref } from '../utils/inlineTags';
import {
  deriveFacets,
  applyFacets,
  toggleValue,
  hasActiveFacets,
  EMPTY_SELECTION,
} from '../utils/searchFacets';
import SearchFacets from './SearchFacets';
import Card from './ui/Card';
import EmptyState from './ui/EmptyState';
import Icon from './ui/Icon';

const PAGE_SIZE = 20;

export default function SearchResultsPage() {
  const [params] = useSearchParams();
  // `/search?tag=x` is the tag view: every page carrying the tag, inline or frontmatter. A `q` beside it is not applied
  // to the tag list; the view offers a link that searches all pages for it instead.
  const tag = normaliseTag(params.get('tag') || '');
  const ignoredQuery = tag ? params.get('q') || '' : '';
  const query = tag ? '' : params.get('q') || '';
  const {
    data, isPending, error, loadMoreError, fetchNextPage, hasNextPage, isFetchingNextPage,
  } = useSearch({ query, tag });
  const [visibleCount, setVisibleCount] = useState(PAGE_SIZE);
  const [selection, setSelection] = useState(EMPTY_SELECTION);
  const [sinceKey, setSinceKey] = useState(null);

  const results = useMemo(() => data?.results || [], [data]);
  const nextCursor = hasNextPage ? data?.nextCursor : null;
  const total = tag && typeof data?.total === 'number' ? data.total : null;

  useEffect(() => {
    if (loadMoreError) console.warn('[search] could not load more tagged pages', loadMoreError.message || loadMoreError);
  }, [loadMoreError]);

  const loadMore = () => {
    setVisibleCount((c) => c + PAGE_SIZE);
    if (!nextCursor || isFetchingNextPage) return;
    fetchNextPage();
  };
  const facets = useMemo(() => deriveFacets(results), [results]);
  const filtered = useMemo(() => applyFacets(results, selection), [results, selection]);

  // Reset pagination and any active filters when the query changes — derived
  // during render (store-previous-and-compare) rather than an effect.
  const searchKey = tag ? `tag:${tag}` : query;
  const [prevQuery, setPrevQuery] = useState(searchKey);
  if (searchKey !== prevQuery) {
    setPrevQuery(searchKey);
    setVisibleCount(PAGE_SIZE);
    setSelection(EMPTY_SELECTION);
    setSinceKey(null);
  }

  // Set document title via hook — keeps the " - Wikantik" suffix consistent.
  const searchTitle = tag ? `Pages tagged #${tag}` : query ? `Search: ${query}` : 'Search';
  useDocumentTitle(searchTitle);

  if (!query && !tag) {
    return (
      <div className="page-enter" style={{ textAlign: 'center', padding: 'var(--space-2xl) 0' }}>
        <h1 style={{ fontFamily: 'var(--font-display)', fontSize: '2rem', marginBottom: 'var(--space-md)' }}>
          Search
        </h1>
        <p style={{ color: 'var(--text-muted)' }}>Enter a search term to find articles.</p>
      </div>
    );
  }

  if (isPending) return <div className="loading">{tag ? 'Loading…' : 'Searching…'}</div>;
  if (error) return <div className="error-banner">{tag ? 'Could not load the tag' : 'Search failed'}: {error.message}</div>;
  const heading = tag
    ? `${total ?? filtered.length} page${(total ?? filtered.length) !== 1 ? 's' : ''} tagged #${tag}`
    : `${filtered.length} result${filtered.length !== 1 ? 's' : ''} for "${query}"`;

  const visibleResults = filtered.slice(0, visibleCount);
  const hasMore = filtered.length > visibleCount || !!nextCursor;
  const filtersActive = hasActiveFacets(selection);
  // Facets are only useful once there is more than one result to narrow.
  const showFacets = results.length > 1;

  const handleToggle = (group, value) => setSelection(s => toggleValue(s, group, value));
  const handleSetSince = (since, key) => {
    setSelection(s => ({ ...s, since }));
    setSinceKey(key);
  };
  const handleClear = () => {
    setSelection(EMPTY_SELECTION);
    setSinceKey(null);
  };

  return (
    <div className="page-enter" data-testid="search-results-page" data-query={query} data-tag={tag || undefined}>
      {ignoredQuery && (
        <p data-testid="tag-query-note" style={{ color: 'var(--text-muted)', margin: '0 0 var(--space-md)' }}>
          Showing the pages tagged #{tag}.{' '}
          <Link to={`/search?q=${encodeURIComponent(ignoredQuery)}`}>Search all pages for “{ignoredQuery}”</Link>
        </p>
      )}
      {results.length === 0 ? (
        <EmptyState
          icon={<Icon name="search" />}
          message={tag ? `No pages are tagged #${tag}` : `No results for "${query}"`}
          action={<span>{tag ? 'Tags come from a page’s frontmatter or from #tags written in its text.' : 'Try different keywords or check spelling.'}</span>}
        />
      ) : (
      <div style={{ marginBottom: 'var(--space-xl)' }}>
        <h1
          data-testid="search-results-heading"
          style={{
            fontFamily: 'var(--font-display)',
            fontSize: '1.75rem',
            fontWeight: 700,
            marginBottom: 'var(--space-xs)',
          }}
        >
          {heading}
          {filtersActive && results.length !== filtered.length && (
            <span style={{ color: 'var(--text-muted)', fontWeight: 400, fontSize: '1rem' }}>
              {' '}(filtered from {results.length})
            </span>
          )}
        </h1>
        {loadMoreError && (
          <p role="alert" style={{ color: 'var(--danger, #b00020)', margin: 'var(--space-xs) 0 0' }}>
            Could not load more pages; try again.
          </p>
        )}
      </div>
      )}

      {results.length > 0 && (
        <div className="search-layout">
          {showFacets && (
            <SearchFacets
              facets={facets}
              selection={selection}
              sinceKey={sinceKey}
              onToggle={handleToggle}
              onSetSince={handleSetSince}
              onClear={handleClear}
            />
          )}

          <div className="search-results-column">
            {filtered.length === 0 ? (
              <EmptyState
                icon={<Icon name="search" />}
                message="No results match these filters"
                action={
                  <button type="button" className="facet-clear" onClick={handleClear}>
                    Clear all filters
                  </button>
                }
              />
            ) : (
              <>
                <div style={{ display: 'flex', flexDirection: 'column', gap: 'var(--space-lg)' }} data-testid="search-results-list">
                  {visibleResults.map((result, i) => (
                    <div
                      key={result.name}
                      className="stagger-in"
                      style={{ animationDelay: i < 10 ? `${i * 40}ms` : '400ms' }}
                    >
                      <SearchResultCard result={result} query={query} />
                    </div>
                  ))}
                </div>

                {hasMore && (
                  <div style={{ marginTop: 'var(--space-xl)', textAlign: 'center' }}>
                    <p
                      data-testid="results-count"
                      style={{ color: 'var(--text-muted)', fontSize: '0.9rem', marginBottom: 'var(--space-sm)' }}
                    >
                      Showing {Math.min(visibleCount, filtered.length)} of {total ?? filtered.length}
                    </p>
                    <button
                      data-testid="load-more-button"
                      disabled={isFetchingNextPage}
                      onClick={loadMore}
                      style={{
                        padding: 'var(--space-sm) var(--space-lg)',
                        borderRadius: 'var(--radius-md)',
                        border: '1px solid var(--border)',
                        background: 'var(--bg-elevated)',
                        color: 'var(--text)',
                        cursor: 'pointer',
                        fontSize: '0.95rem',
                        fontFamily: 'var(--font-body)',
                      }}
                    >
                      Load more
                    </button>
                  </div>
                )}
              </>
            )}
          </div>
        </div>
      )}
    </div>
  );
}

// Tight, inline-friendly overrides for ReactMarkdown when rendering preview
// snippets. The snippet container is small; default block margins/font sizes
// would overflow the card. Empty-href wikilinks (Lucene emits these for bare
// `[Page]()` fragments) render as plain text to avoid dead anchor styling.
const SNIPPET_COMPONENTS = {
  p:  ({ children }) => <p  style={{ margin: 0, display: 'inline' }}>{children}</p>,
  pre: ({ children }) => (
    <pre style={{
      margin: '4px 0',
      padding: '4px 8px',
      background: 'var(--code-bg)',
      borderRadius: 'var(--radius-sm)',
      fontSize: '0.78rem',
      overflowX: 'auto',
      whiteSpace: 'pre-wrap',
    }}>{children}</pre>
  ),
  // react-markdown 10 no longer passes `inline`: a fenced block's code has a language class or ends in a newline.
  code: ({ className, children }) => !className && !/\n/.test(String(children))
    ? <code style={{
        background: 'var(--code-bg)',
        padding: '0 4px',
        borderRadius: '3px',
        fontFamily: 'var(--font-mono)',
        fontSize: '0.85em',
      }}>{children}</code>
    : <code style={{ fontFamily: 'var(--font-mono)', fontSize: '0.85em' }}>{children}</code>,
  ul: ({ children }) => <ul style={{ margin: '4px 0', paddingLeft: '1.4em' }}>{children}</ul>,
  ol: ({ children }) => <ol style={{ margin: '4px 0', paddingLeft: '1.4em' }}>{children}</ol>,
  li: ({ children }) => <li style={{ margin: 0 }}>{children}</li>,
  h1: ({ children }) => <strong>{children}</strong>,
  h2: ({ children }) => <strong>{children}</strong>,
  h3: ({ children }) => <strong>{children}</strong>,
  h4: ({ children }) => <strong>{children}</strong>,
  h5: ({ children }) => <strong>{children}</strong>,
  h6: ({ children }) => <strong>{children}</strong>,
  a:  ({ href, children }) => (href ? <a href={href}>{children}</a> : <span>{children}</span>),
};

function SearchResultCard({ result, query }) {
  const date = result.lastModified ? formatDate(result.lastModified) : null;

  const tags = Array.isArray(result.tags) ? result.tags : result.tags ? [result.tags] : [];

  return (
    <Card
      as="article"
      data-testid="search-result-card"
      data-page-name={result.name}
    >
      {/* Title */}
      <Link
        to={`/wiki/${result.name}`}
        data-testid="search-result-link"
        className="search-result-title"
      >
        {highlightTerms(result.name, query)}
      </Link>
      {result.derived && (
        <span className="derived-badge" title="Synced from an external source" aria-label="Synced from an external source">↯</span>
      )}

      {/* Summary */}
      {result.summary && (
        <p className="search-result-summary">
          {highlightTerms(result.summary, query)}
        </p>
      )}

      {/* Context snippets — Markdown match fragments from the search engine.
          Rendered via react-markdown (same toolchain as the article view) so list
          items, code fences, links, etc. render as readable preview rather than
          raw markup. Fragments may start mid-element; react-markdown is forgiving
          enough to make sense of partial trees. */}
      {result.contexts && result.contexts.length > 0 && (
        <div className="search-result-snippet">
          {result.contexts.slice(0, 2).map((ctx, i) => (
            <div key={i} style={{ marginTop: i === 0 ? 0 : 'var(--space-xs)' }}>
              <span className="search-result-snippet-sep">…</span>
              <ReactMarkdown
                remarkPlugins={[[remarkGfm, { singleTilde: false }]]}
                components={SNIPPET_COMPONENTS}
              >
                {ctx}
              </ReactMarkdown>
              <span className="search-result-snippet-sep">…</span>
            </div>
          ))}
        </div>
      )}

      {/* Metadata row */}
      <div className="search-result-meta">
        {result.author && (
          <Link to={`/search?q=${encodeURIComponent(result.author)}`}
            className="search-result-meta-author"
          >{result.author}</Link>
        )}
        {date && (
          <>
            <span className="search-result-meta-sep">·</span>
            <span>{date}</span>
          </>
        )}
        {result.cluster && (
          <>
            <span className="search-result-meta-sep">·</span>
            <Link to={`/search?q=${encodeURIComponent(result.cluster)}`} className="tag">{result.cluster}</Link>
          </>
        )}
        {typeof result.score === 'number' && (
          <>
            <span className="search-result-meta-sep">·</span>
            <span className="search-result-meta-score">
              {Math.round(result.score)}% match
            </span>
          </>
        )}
      </div>

      {/* Tags */}
      {tags.length > 0 && (
        <div className="search-result-tags">
          {tags.map(tag => (
            <Link key={tag} to={tagViewHref(tag)} className="tag">{tag}</Link>
          ))}
        </div>
      )}
    </Card>
  );
}
