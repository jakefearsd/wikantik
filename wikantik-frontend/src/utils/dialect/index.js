import { Autolink, Strikethrough, TaskList, parser as baseParser } from '@lezer/markdown';
import { editorFoldConfig } from '../markdownFold';
import { mathExtension } from './math';
import { highlightExtension } from './highlight';
import { inlineTagExtension } from './inlineTags';
import { wikiLinkExtension, wikiLinkAwareAutolink } from './wikiLinks';
import { tableExtension } from './tables';
import { codeSpanExtension } from './codeSpans';

export { opaqueRanges } from './math';

/**
 * GFM (strikethrough, task lists, autolinks) without its `Table`: the wiki's own table (`./tables`) replaces it whole,
 * because `@lezer/markdown`'s table registers an `endLeaf` that cannot be removed and that ends a paragraph above a
 * table, which the reader never does. Its bare-URL autolink ends at the bracket that closes a wikilink (`wikiLinkAwareAutolink`).
 */
export const gfmWithoutTable = [TaskList, Strikethrough, wikiLinkAwareAutolink(Autolink)];

/** The wiki-specific parser extensions layered on commonmark + GFM: math, highlight, inline tags, wikilinks, tables, code spans. */
export const dialectExtensions = [mathExtension, highlightExtension, inlineTagExtension, wikiLinkExtension, tableExtension, codeSpanExtension];

/** commonmark + GFM + the dialect + fold config, as a standalone parser for callers with only text (no editor). */
export const dialectParser = baseParser.configure([...gfmWithoutTable, ...dialectExtensions, ...editorFoldConfig]);

