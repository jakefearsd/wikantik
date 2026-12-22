import { useCallback, useState } from 'react';
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { openDailyNote } from '../utils/dailyNote';
import { MAX_NAMES } from '../utils/pageNameQuery';

/**
 * Query keys for wiki pages. Everything about one page nests under `['page', name]`; lists that span pages
 * (recent changes, cluster lists, title lookups, ...) nest under `['pages']`. Invalidating `page(name)` therefore
 * reaches every per-page query, and `lists()` every cross-page one.
 */
export const pageKeys = {
  page: (name) => ['page', name],
  view: (name) => ['page', name, 'view'],
  previews: (name) => ['page', name, 'previews'],
  preview: (name, section) => ['page', name, 'previews', section ?? ''],
  backlinks: (name) => ['page', name, 'backlinks'],
  similar: (name, limit) => ['page', name, 'similar', limit],
  history: (name) => ['page', name, 'history'],
  diff: (name, from, to) => ['page', name, 'diff', from, to],
  source: (name) => ['page', name, 'source'],
  lists: () => ['pages'],
  recentChanges: (limit) => ['pages', 'recent-changes', limit],
  titles: (names) => ['pages', 'titles', names],
  clusters: () => ['pages', 'clusters'],
  clusterPages: (cluster) => ['pages', 'cluster-pages', cluster],
  pageCluster: (name) => ['pages', 'page-cluster', name],
  pageSearch: (term) => ['pages', 'search', term],
  myPages: () => ['pages', 'mine'],
  tags: () => ['pages', 'tags'],
  resolve: (names) => ['pages', 'resolve', names],
  missing: (names) => ['pages', 'missing', names],
  graph: () => ['pages', 'graph'],
};

/** Query keys for live frontmatter validation: one answer per serialized YAML. */
export const frontmatterKeys = {
  validation: (yaml) => ['frontmatter', 'validation', yaml],
};

/** One preview fetch: `{status:'ok',data}`, or `{status:'missing'}` for a 404 (absent or not viewable). */
export async function fetchPagePreview(name, section, signal) {
  try {
    return { status: 'ok', data: await api.getPagePreview(name, { section, signal }) };
  } catch (err) {
    if (err?.status !== 404) throw err;
    return { status: 'missing' };
  }
}

// The server-rendered data island (window.__WIKANTIK_PAGE__) seeds the first page view of a page load, once.
// It is never restored: a cache reset (identity change) must show loading, not the previous viewer's body.
let islandConsumed = false;

/** Test-only: forget that the island was consumed. */
export function resetIslandForTests() {
  islandConsumed = false;
}

function seedFromIsland(queryClient, name, initialData) {
  if (islandConsumed || !initialData || queryClient.getQueryData(pageKeys.view(name)) !== undefined) return;
  const island = initialData();
  if (island && island.name === name) {
    islandConsumed = true;
    // Safe during render: it runs once per page load, only fills an empty cache entry, and the useQuery below reads it.
    queryClient.setQueryData(pageKeys.view(name), island, { updatedAt: 0 });
  }
}

/**
 * The rendered page `name` (`api.getPage(name, { render: true })`).
 *
 * `initialData` is a function returning the island page (or null); it seeds the cache once per page load, only
 * when the island is for this page. It is written with `setQueryData` (updatedAt 0, so the mount refetches in the
 * background) rather than TanStack's `initialData` option, because `resetQueries` restores a query to its
 * `initialData` state and would bring the seed back after an identity change.
 */
export function usePageView(name, { initialData } = {}) {
  const queryClient = useQueryClient();
  seedFromIsland(queryClient, name, initialData);
  return useQuery({
    queryKey: pageKeys.view(name),
    queryFn: ({ signal }) => api.getPage(name, { render: true, signal }),
  });
}

/** Pages linking to `name` (`{ backlinks }`); idle without a name. */
export function useBacklinks(name) {
  return useQuery({
    queryKey: pageKeys.backlinks(name),
    queryFn: () => api.getBacklinks(name),
    enabled: !!name,
  });
}

/** Pages similar to `name` (`{ similar }`). Keeps the previous page's list showing until the new one arrives. */
export function useSimilarPages(name, limit = 5) {
  return useQuery({
    queryKey: pageKeys.similar(name, limit),
    queryFn: () => api.getSimilarPages(name, limit),
    enabled: !!name,
    placeholderData: keepPreviousData,
  });
}

/** Version history of `name` (`{ versions }`), newest first; `enabled` defers the fetch (default on). */
export function usePageHistory(name, { enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.history(name),
    queryFn: () => api.getHistory(name),
    enabled: enabled && !!name,
  });
}

/** The unrendered page `name` (permissions, source); DiffViewer reads `permissions.edit` from it. */
export function usePageSource(name) {
  return useQuery({
    queryKey: pageKeys.source(name),
    queryFn: ({ signal }) => api.getPage(name, { signal }),
    enabled: !!name,
  });
}

/** The rendered HTML diff of `name` between two versions (`{ diff }`); `enabled` gates it on a valid pair. */
export function usePageDiff(name, from, to, { enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.diff(name, from, to),
    queryFn: () => api.getDiff(name, from, to),
    enabled: enabled && !!name,
  });
}

/** The Page Graph snapshot behind `/page-graph`. */
export function usePageGraphSnapshot() {
  return useQuery({
    queryKey: pageKeys.graph(),
    queryFn: ({ signal }) => api.pageGraph.getSnapshot({ signal }),
    gcTime: 0, // the page always loads afresh (a cached copy is never shown), so keep nothing
  });
}

/** The newest changes (`{ changes }`, viewer-filtered); `enabled` defers the fetch (default on). */
export function useRecentChanges(limit, { enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.recentChanges(limit),
    queryFn: () => api.getRecentChanges(limit),
    enabled,
  });
}

/** The viewer's recently edited pages (`{ pages }`); `enabled` defers the fetch. */
export function useMyPagesQuery({ enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.myPages(),
    queryFn: () => api.getMyPages(), // the api function takes no signal
    enabled,
  });
}

const toTitleMap = (d) => Object.fromEntries((d?.pages || []).map((p) => [p.name, p.title]));

/** `{ name: title }` for the given page names. Dependent: idle while the list of names is empty. */
export function usePageTitles(names, { enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.titles(names),
    queryFn: ({ signal }) => api.listPages({ names, limit: names.length, signal }),
    enabled: enabled && names.length > 0,
    select: toTitleMap,
  });
}

/** Every declared cluster (`{ clusters }`); `enabled` defers the fetch until the tree is opened. */
export function useClusters({ enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.clusters(),
    queryFn: () => api.listClusters(),
    enabled,
  });
}

/** The pages of one cluster (`{ pages }`). */
export function useClusterPages(cluster, { enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.clusterPages(cluster),
    queryFn: ({ signal }) => api.listClusterPages(cluster, { signal }),
    enabled: enabled && !!cluster,
  });
}

/**
 * The cluster that holds page `name` (a string, or null). Keeps the previous page's answer showing until the new
 * one arrives, so the tree does not collapse while navigating.
 */
export function usePageCluster(name) {
  const query = useQuery({
    queryKey: pageKeys.pageCluster(name),
    queryFn: ({ signal }) => api.listPages({ names: [name], limit: 1, signal }),
    enabled: !!name,
    select: (d) => d?.pages?.[0]?.cluster || null,
    placeholderData: keepPreviousData,
  });
  // A failed lookup keeps the last answer (the open section stays open) instead of collapsing the tree.
  const [last, setLast] = useState(null);
  if (query.data !== undefined && query.data !== last) setLast(query.data);
  return query.isError ? { ...query, data: last } : query;
}

/** Page-name matches for `term` (`{ pages }`); keeps the previous suggestions while the next term loads. */
export function usePageNameSearch(term, { enabled = true } = {}) {
  return useQuery({
    queryKey: pageKeys.pageSearch(term),
    queryFn: ({ signal }) => api.listPages({ q: term, limit: 8, signal }),
    enabled: enabled && !!term,
    placeholderData: keepPreviousData,
  });
}

const toTagNames = (d) => (d?.tags || [])
  .slice()
  .sort((a, b) => (b.count - a.count) || a.tag.localeCompare(b.tag))
  .map((t) => t.tag);

/**
 * Every tag, as names ordered by usage count then name. One request serves every mount for the browser session
 * (`staleTime` Infinity); a failure is not kept as an answer, so a later mount retries.
 */
export function useTagList() {
  return useQuery({
    queryKey: pageKeys.tags(),
    queryFn: () => api.listTags(), // the api function takes no signal
    staleTime: Infinity,
    select: toTagNames,
  });
}

/**
 * One chunk (at most MAX_NAMES) of page-name lookups: the pages that exist among `names`, or with `resolve` the
 * canonical name of each. The editor hooks run it through `queryClient.fetchQuery` keyed by
 * `pageKeys.resolve(chunk)` / `pageKeys.missing(chunk)` with `gcTime: 0`: the query only shares an in-flight request.
 */
export function fetchPageNames(names, { resolve = false, signal } = {}) {
  return api.listPages({ names, ...(resolve ? { resolve: true } : {}), limit: MAX_NAMES, signal });
}

/** Which of `names` exist (`{ pages }`), for the editor's missing-link marks. */
export function fetchMissing(names, { signal } = {}) {
  return fetchPageNames(names, { signal });
}

/** Live frontmatter validation of serialized YAML (`{ violations }`); the editor injects its own in tests. */
export function validateFrontmatter(args) {
  return api.validateFrontmatter(args);
}

/** Returns `(go) => Promise`: open today's daily note, navigating with the guarded `go`. */
export function useOpenDailyNote() {
  return useCallback((go) => openDailyNote({ api, go }), []);
}

/**
 * The one rule after a successful page write: forget the rendered view (so the page opened next starts from its
 * loading state instead of showing the pre-edit body), invalidate everything else cached for the page, and the
 * cross-page lists. Used by the page mutations below and by the editor's direct saves.
 */
export function afterPageWrite(queryClient, name) {
  queryClient.removeQueries({ queryKey: pageKeys.view(name) });
  // Marked stale, not refetched now: the editor that just saved is still mounted, and refetching every list and
  // panel behind it (tags, recent changes, titles, backlinks ...) on each save is wasted traffic. Each refetches
  // when it is next mounted (invalidated queries are stale whatever their staleTime).
  queryClient.invalidateQueries({ queryKey: pageKeys.page(name), refetchType: 'none' });
  queryClient.invalidateQueries({ queryKey: pageKeys.lists(), refetchType: 'none' });
}

/** Delete a page: `mutate(name)`. */
export function useDeletePage() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (name) => api.deletePage(name),
    onSuccess: (_result, name) => afterPageWrite(queryClient, name),
  });
}

/** Rename a page: `mutate({ name, newName })`; resolves to the server result (`{ newName }`). */
export function useRenamePage() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ name, newName }) => api.renamePage(name, newName),
    onSuccess: (result, { name, newName }) => {
      afterPageWrite(queryClient, name);
      afterPageWrite(queryClient, result?.newName ?? newName);
    },
  });
}

/**
 * Give a block of `name` a stable id: `mutate(args)`. The page is on screen, so its view is invalidated (refetched
 * in the background, the new version arrives) rather than removed.
 */
export function useAssignBlockId(name) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (args) => api.assignBlockId(name, args),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: pageKeys.view(name) }),
  });
}
