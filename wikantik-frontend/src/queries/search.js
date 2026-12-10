import { keepPreviousData, useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { api } from '../api/client';

export const searchKeys = {
  all: () => ['search'],
  query: (query) => ['search', 'query', query],
  tag: (tag) => ['search', 'tag', tag],
  typeahead: (term) => ['search', 'typeahead', term],
};

/** A structural-index page descriptor in the shape a search result card reads (no score: it is a list, not a ranking). */
function tagPageToResult(p) {
  return {
    name: p.slug,
    summary: p.summary,
    tags: p.tags,
    cluster: p.cluster,
    lastModified: p.updated,
  };
}

function selectSearch(data) {
  const pages = data.pages;
  return {
    ...pages[0],
    results: pages.flatMap((p) => p.results || []),
    nextCursor: pages[pages.length - 1]?.nextCursor,
  };
}

/**
 * The search page's data. With a `tag`, every page carrying the tag, in cursor batches (`fetchNextPage` loads the
 * next); otherwise one text search for `query`. Idle when both are empty. `data` is
 * `{ results, total, nextCursor }` with the rows of every loaded batch.
 */
export function useSearch({ query, tag }) {
  const q = useInfiniteQuery({
    queryKey: tag ? searchKeys.tag(tag) : searchKeys.query(query),
    enabled: !!(tag || query),
    initialPageParam: undefined,
    queryFn: ({ pageParam, signal }) => {
      if (!tag) return api.search(query, 50, { signal });
      return api.listPagesByTag(tag, { cursor: pageParam, signal }).then((d) => ({
        results: (d?.pages || []).map(tagPageToResult), total: d?.total, nextCursor: d?.next_cursor,
      }));
    },
    getNextPageParam: (last) => (tag ? last.nextCursor || undefined : undefined),
    select: selectSearch,
    ...(tag ? { gcTime: 0 } : {}), // tag view: a revisit starts from the first batch (a cached infinite query refetches every loaded batch)
  });
  return {
    data: q.data,
    isPending: q.isPending,
    // A failed "load more" keeps the loaded rows; the page reports it apart from a failed load.
    error: q.isFetchNextPageError ? null : q.error,
    loadMoreError: q.isFetchNextPageError ? q.error : null,
    fetchNextPage: q.fetchNextPage,
    hasNextPage: q.hasNextPage,
    isFetchingNextPage: q.isFetchingNextPage,
  };
}

/** The quick overlay's full-text suggestions (`{ results }`, 8 at most); keeps the old ones while the next term loads. */
export function useTypeaheadSearch(term, { enabled = true } = {}) {
  return useQuery({
    queryKey: searchKeys.typeahead(term),
    queryFn: ({ signal }) => api.search(term, 8, { typeahead: true, signal }),
    enabled: enabled && !!term,
    placeholderData: keepPreviousData,
  });
}
