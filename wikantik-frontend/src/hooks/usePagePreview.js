import { queryClient } from '../queryClient';
import { fetchPagePreview, pageKeys } from '../queries/pages';

/**
 * Loads a page preview: `{status:'ok',data}` or `{status:'missing'}` (404 — absent or not viewable). Previews live
 * in the app query cache under `['page', name, 'previews', section]`, so a page write, a rename or an identity
 * change reaches them like any other page data. A success never goes stale on its own (`staleTime: Infinity`) and
 * is garbage-collected after the default `gcTime`; a failure other than 404 is rethrown and keeps no data.
 */
export function loadPreview(name, section, signal) {
  return queryClient.fetchQuery({
    queryKey: pageKeys.preview(name, section),
    queryFn: ({ signal: querySignal }) => fetchPagePreview(name, section, signal ?? querySignal),
    staleTime: Infinity,
  });
}

/** Drops every cached preview of a page (all sections), leaving a mounted page view alone. */
export function evictPreview(name) {
  queryClient.removeQueries({ queryKey: pageKeys.previews(name) });
}
