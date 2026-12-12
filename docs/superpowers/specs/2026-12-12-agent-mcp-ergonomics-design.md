# Agent MCP ergonomics: compact bundles, captions kept with code, honest tool hints

Date: 2026-12-12. Status: approved by the owner in session ("plan and execute those 3 changes now").

## Why

A blind coding exercise on 2026-12-12 (field report 116) had an agent build a small web application
from the knowledge MCP alone. Three things on the tool side cost it the most:

1. `assemble_bundle` sends every section's text twice (`text` and `citation.span`), always returns
   12 sections, and cannot be limited to a cluster. 13-30k characters a call, about half duplicate;
   generic essays outranked the platform's own pages.
2. A code block is separated from the short line that introduces it. `ContentChunker.flushBlocks`
   holds a caption below `mergeForwardTokens` back when it meets a fenced block or table, emits the
   block alone, then merges the caption into the prose after it. In a bundle the code comes before
   "Returns:", and the code is embedded with no label.
3. `get_page_for_agent` sends the reader to `get_page` for the body, which returns metadata only.
   `get_briefing` called without `clusters` gives no hint which cluster names exist.

## Goals and non-goals

- Goal: an agent gets the same evidence in about half the characters, can scope it, and reads code
  directly under its caption.
- Non-goal: the REST `GET /api/bundle` and `GET /api/briefing` shapes do not change.
- Non-goal: coverage calibration ("strong" on an absent answer) and the missing HTTP API reference
  page. Both are recorded in report 116 and are separate work.

## Approaches considered

- Bundle size: (a) a `compact` flag defaulting to off; (b) compact by default in the MCP tool only;
  (c) change the shared `ContextBundle`. Chosen (b): agents do not pass optional flags, the saving
  has to be the default, and REST consumers are left alone. (c) would bind every REST consumer.
- Cluster scope: (a) push a filter into the candidate sources; (b) over-fetch through the existing
  `BundleOptions.maxSections` and filter in the tool, as the briefing already does. Chosen (b): no
  retrieval-pipeline change, same mechanism as the briefing.
- Caption: (a) emit a held caption together with the atomic block that follows it; (b) reorder at
  bundle time. Chosen (a): it also fixes what gets embedded, not only the reading order.

## Design

### 1. `assemble_bundle` (MCP tool only)

- Section shape: `slug`, `canonicalId`, `headingPath`, `text`, `score` (3 decimals), `url`,
  `citation: {version, spanSha256}`. `citation.span` is present only when it differs from `text`.
  `citation.canonicalId` and `citation.headingPath` are dropped (they repeat the section's own).
- New optional `maxSections` (integer, 1 to the configured cap; default the configured cap). Out of
  range is refused with the range named.
- New optional `clusters` (array of cluster names). A section is kept when its page belongs to one
  of them or to a sub-cluster (compare with `ClusterPath`, never `startsWith`). The tool asks the
  service for a larger pool, filters, then cuts to `maxSections`. An unknown cluster is refused by
  name with a pointer to `list_clusters`. The response gains
  `scope: {clusters: [...], outOfScopeDropped: n}`. Coverage is recounted on what is returned.
- The query log keeps recording the post-gate, post-scope count and coverage.

### 2. Chunker

In `flushBlocks`, when an atomic block (fenced code, table, list within the atomic limits) is met
and the pending buffer holds text below `mergeForwardTokens`, emit one chunk: the pending text, a
blank line, the block. The chunk takes the current heading path. A pending buffer at or above the
threshold is emitted on its own first, as today. Nothing else changes.

Existing chunks change only when a page is saved or the content index is rebuilt, so production
needs a content-index rebuild and re-embed after the release that carries this.

### 3. Tool hints

- `get_page_for_agent`: "follow up with `read_pages` for the full body".
- `get_page`: says it returns metadata only and names `read_pages` for the body.
- `get_briefing` without `clusters`: the briefing text opens with one line naming up to five
  clusters its prompt-retrieved sections belong to, and says to call again with `clusters=[...]`
  or use `list_clusters`. The `clusters` parameter description says where names come from.

## Plan

| Task | Module | Owner |
|---|---|---|
| A. Chunker keeps a caption with its block (test first) | wikantik-main | subagent 1 |
| B. `assemble_bundle` compact shape, `maxSections`, `clusters` (tests first) | wikantik-knowledge | subagent 2 |
| C. Tool hints: `get_page_for_agent`, `get_page`, `get_briefing` | wikantik-knowledge | subagent 2, after B |
| D. Docs: tool instructions file, McpIntegration / RagContextBundle repo copies | docs | subagent 2 |
| E. Gate, local deploy, content-index rebuild | all | controller |
| F. Live check: controller calls the local MCP directly; blind subagents repeat the exercise | local | controller |
| G. Up to two refinement rounds from F's findings | as found | controller + subagents |

Review focus: a caption held over from the previous section; a table as the atomic block; a
section whose `citation.span` differs from `text` (live values); a cluster filter that leaves no
section; `maxSections` of 0 or above the cap.

## Refinement rounds (from live use)

Two blind agents used the first build against a local server. Bundle calls fell from 13-30k to 2-17k
characters and both passed `maxSections` on every call. What they still hit, and what was changed:

Round 1
- Sections started mid-word: the chunk overlap was cut by character count. `ChunkOverlap` now starts
  the carried tail at a line break, else a sentence end, else a word boundary.
- A short sentence after a code block opened the NEXT heading's chunk. Sub-floor text now joins the
  last chunk of its own section; a section that is only a fragment still merges forward, labelled
  with its own heading title.
- A caption after a long paragraph was still cut from its block. The last short paragraph now
  travels with the block; the rest is emitted on its own.
- `list_clusters` cost 27-46k characters. Entries are now `{name, hub, title, articleCount,
  updatedAt}`; `detail: true` restores the full hub descriptor.
- Agents fell back to whole pages. `read_pages` takes `heading` and returns one section.
- `retrieve_context` returned nothing for a query containing `/`: the BM25 stage handed the text to
  Lucene's query parser, a bare `/` opened a regex, and the parse error became an empty result.
  `Bm25Search` now escapes query syntax and logs the query on failure.
- A cluster-scoped bundle reported the unscoped confidence. Coverage on the scoped path is now
  computed from the returned sections with the service's own thresholds
  (`BundleAssemblyService.coverageFor`).

Round 2
- Overlap carried half a fenced block (a closing fence with no opening one) or repeated a whole
  block. Fenced code is no longer carried into the next chunk.
- Overlap still read as a wrong lead-in: a lone line break is the middle of a hard-wrapped sentence,
  and a table row arrived without its header. The carried tail now starts only at a paragraph break
  or a sentence end, and is dropped when it would open on a table row.
- `get_briefing` without clusters or pins returned 27k characters of loosely related sections. It
  now uses a 2000-token budget unless the caller names one.
- `list_clusters` returned 50 of 83. Lean entries now default to a page of 500 (every cluster in one
  call); `detail: true` keeps 50.

Measured on the same quick-start task: 169k characters and 13 calls on the first build, 108k and 10
calls after round 1. Not re-measured after round 2.

## Owed at release

- Production needs a content-index rebuild (re-chunk and re-embed) for the chunker changes to show.
- The MCP output shapes of `assemble_bundle` and `list_clusters` changed; record an `SA-<n>` entry in
  `SimpleAgilityDecisionLog` when the release that carries them is deployed.
- Not addressed: no HTTP API reference page; coverage says "strong" on an absent answer;
  `read_pages` `not_found` gives no near-miss slugs.
