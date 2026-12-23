import { api } from '../api/client';
import { headingsFromMarkdown } from '../utils/headings';

/*
 * The page editor's one-off reads and its block calls: plain requests, not cached queries. They answer for the text or
 * the version of this moment, or their hook keeps what it needs for the editing session.
 */

/** Page names matching `q`, server-ranked and ACL-filtered. */
export function searchPageNames(q) {
  return api.listPages({ q, limit: 20 }).then((d) => (d.pages || []).map((p) => p.name));
}

/** The headings of a saved page. */
export function fetchPageHeadings(page) {
  return api.getPage(page).then((p) => headingsFromMarkdown(p.content || ''));
}

/** The blocks the server reads in the unsaved buffer of `name`, or its answer for the block at `args.offset`. */
export function fetchDraftBlocks(name, args) {
  return api.draftBlocks(name, args);
}

/** The blocks of a saved page: the first `limit`, or those matching `q`. */
export function fetchPageBlocks(page, args) {
  return api.getPageBlocks(page, args);
}

/** Gives the block at `index` of `page`, as of `version`, a stable id. */
export function assignPageBlockId(page, args) {
  return api.assignBlockId(page, args);
}

/** The rendered HTML diff of one version of `name` against the version before it. */
export function fetchVersionDiff(name, version) {
  return api.getDiff(name, version - 1, version).then((d) => d?.diff || '');
}

/** The markup syntax the current version of `name` is stored in. */
export function fetchMarkupSyntax(name) {
  return api.getPage(name).then((page) => page?.markupSyntax || 'markdown');
}
