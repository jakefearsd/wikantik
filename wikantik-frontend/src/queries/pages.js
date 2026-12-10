import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';

/**
 * Query keys for wiki pages. Everything about one page nests under `['page', name]`; lists that span pages
 * (recent changes, cluster lists, title lookups, ...) nest under `['pages']`. Invalidating `page(name)` therefore
 * reaches every per-page query, and `lists()` every cross-page one.
 */
export const pageKeys = {
  page: (name) => ['page', name],
  view: (name) => ['page', name, 'view'],
  previews: (name) => ['page', name, 'previews'],
  preview: (name, section) => ['page', name, 'previews', section],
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
  resolve: (names) => ['pages', 'resolve', names],
  missing: (names) => ['pages', 'missing', names],
};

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

/**
 * The one rule after a successful page write: forget the rendered view (so the page opened next starts from its
 * loading state instead of showing the pre-edit body), invalidate everything else cached for the page, and the
 * cross-page lists. Used by the page mutations below and by the editor's direct saves.
 */
export function afterPageWrite(queryClient, name) {
  queryClient.removeQueries({ queryKey: pageKeys.view(name) });
  queryClient.invalidateQueries({ queryKey: pageKeys.page(name) });
  queryClient.invalidateQueries({ queryKey: pageKeys.lists() });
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
    onSuccess: () => queryClient.invalidateQueries({ queryKey: pageKeys.page(name) }),
  });
}
