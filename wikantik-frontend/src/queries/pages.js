import { useQuery, useQueryClient } from '@tanstack/react-query';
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
