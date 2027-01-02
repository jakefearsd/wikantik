# Bug hunt 2026-12-10: the backlog not worked

The hunt (base 2.9.13, `92e6ead9ee`) fixed about 150 defects. This page lists what it found or reached and did **not** fix,
so the owner can pick from it. Pick by id ("do BH-A3 and BH-B1"). Each entry says where it is, what goes wrong, and the
likely fix. "Size" is a rough guess: S = under an hour, M = a few hours, L = design work.

## A. Defects found, not fixed

| Id | Where | What goes wrong | Likely fix | Size |
|---|---|---|---|---|
| BH-A1 | `providers` (`AbstractFileProvider`) | **Fixed 2026-12-11 (unreleased):** an unreadable page file is a `ProviderException`, not "page missing"; the save path reads the stored text strictly, so a save over an unreadable page fails; a failed page/properties/history rename throws and puts the page back; the start-up Lucene and reference scans skip an unreadable page with a warning. | Done. | M |
| BH-A2 | `ClusterRenameService.plan` | **Already fixed in the hunt** (384fe50743 pages through every member; 4faf78c9c9 bounds the page size; tested with page size 2). The row was stale. | None. | — |
| BH-A3 | `DefaultAttachmentManager.deleteVersion` | **Already fixed in the hunt** (a4f2388752: evicts render caches and reindexes; `DefaultAttachmentManagerCITest.deleteVersion_evictsRenderCachesAndReindexesTheNowCurrentVersion`). The row was stale. | None. | — |
| BH-A4 | `AttachmentWriteService` (session-caller path) | **Not a defect (2026-12-11):** upload and rename-target names with `/` get a clean INVALID refusal on every path. A session caller deleting/renaming an existing name with `/` gets NOT_FOUND (the lookup resolves to no page and cannot reach another page's file), by design so legacy names stay manageable; pinned by a test. Open question for the owner: unify that reason code with the agent path's INVALID? | Owner call only. | — |
| BH-A5 | `VaultLayout` (Obsidian export) | **Fixed 2026-12-11 (unreleased):** attachment zip paths are allocated against the used paths (case-insensitive, sorted, `~N` before the extension); links point at the file written. | Done. | S |
| BH-A6 | `OntologySparqlResource` | **Fixed 2026-12-11 (unreleased):** a query that parses but fails to build (`QueryException`) answers 400 "invalid SPARQL query"; any other construction failure answers a fixed 500, cause logged. | Done. | S |
| BH-A8 | `HeadingsOutlineExtractor` | **Fixed 2026-12-11 (unreleased):** fences indented 1–3 spaces are fences. | Done. | S |
| BH-A9 | `DefaultContextRetrievalService` | **Already fixed in the hunt** (f888dd0a96: filtered `totalMatched` counts only pages passing the filter; `retrieveWithAFilterMatchingNothingReportsZeroTotal`). The row was stale. | None. | — |
| BH-A10 | `ObsidianImportResource.job` | **Fixed 2026-12-11 (unreleased):** another user's job answers 404 "No such import job", identical to an unknown id; admin access unchanged. | Done. | S |
| BH-A11 | Fence scanner (`RenderedFenceScanner`) | **Partly fixed 2026-12-11 (unreleased):** tabs count to the next multiple of 4 columns, and a whitespace-only line in a list-item fence is empty source (seeded generator `RenderedFenceScannerTabTest`, 20,000 cases deep). **Still open:** a block quote inside a list item (`- > ```mermaid`, and the lazy-continuation HTML cases, which are all quote-in-list): the scanner models containers as quotes first, then list columns. Needs one ordered stack of list and quote frames through `FenceScanRun`/`ListContainers`, including the HTML-block bookkeeping. 0 corpus pages affected. | Restructure the container model. | M |
| BH-A12 | `ServerFenceResolver` / `FencePlaceholders` | **Fixed 2026-12-11 (unreleased):** the token is signed and verified over the sanitizer-canonical source (characters the sanitizer drops removed on both sides), so such fences draw; a tampered token still fails. | Done. | S |
| BH-A13 | `PageGraphSnapshotBuilder` | **Already fixed in the hunt** (a6a2dade50: edge ids are `pl-` + the full edge key). The row was stale. | None. | — |
| BH-A14 | `MentionMasking.frontmatterEnd` | **Fixed 2026-12-11 (unreleased):** delegates to `FrontmatterParser.bodyOffset`, so the mask and the parser agree exactly. | Done. | S |
| BH-A15 | `OntologyWiringHelper.boolProperty` | **Fixed 2026-12-11 (unreleased):** a value other than true/false (case-insensitive, trimmed) warns with the key and value and uses the default. | Done. | S |
| BH-A16 | `ClusterRenameService` (`rename_cluster`), `EngineImportPageSink` | **Fixed 2026-12-11 (unreleased):** a save that stored the page but failed post-save counts as saved/renamed, with a `post_save_failed` warning carrying the same generic text as REST and MCP (`SavedButPostSaveFailedException.CLIENT_WARNING`); `rename_cluster` and the REST cluster endpoint return `warnings`. Note: `rename_cluster` still echoes failure messages (e.g. "disk full") in `failures`, as before (admin-only; cf. BH-A21). | Done. | S |
| BH-A17 | `update_page` (admin MCP) | **Fixed 2026-12-11 (unreleased):** refuses a null metadata value with the `write_pages` text before saving. | Done. | S |
| BH-A18 | `McpProtocolGuardServlet` | **Fixed 2026-12-11 (unreleased):** one parse per POST. The "late error body" half is **not a defect**: the MCP SDK (2.1.0) writes and flushes every 4xx/5xx body synchronously before any async start. | Done. | S |
| BH-A19 | `DefaultContextRetrievalService` (filtered retrieval) | With a filter, the loop no longer stops at `maxPages`; it checks every lexical match to get an exact `totalMatched` (cached metadata, small cost per call). | Cap the scan, report `totalMatched` as a lower bound past the cap. | S |
| BH-A20 | MCP tool descriptions, `wikantik-mcp-instructions.txt` | **Fixed 2026-12-11 (unreleased):** the six tightened rules are stated in the tool descriptions, and in the instructions file where it already covers the tool. | Done. | S |
| BH-A21 | MCP `sparql_query` (`SparqlQueryTool.failureMessage`) | **Fixed 2026-12-11 (unreleased):** fixed text "query execution failed", cause logged. | Done. | S |
| BH-A22 | `RenameMove.moveAndRewrite` | **Not a defect (checked 2026-12-11):** the rename calls `pageRemoved` on the old page's attachments before `movePage`, but `ReferenceIndex.remove` keeps an attachment's referrer set unless it is already empty, and attachments have no outgoing references or stored attributes, so a failed move loses nothing. Pinned by `PageRenamerProviderFailureTest.aMoveThatFailsKeepsTheAttachmentReferences…` (a failed move, then a retried rename that rewrites the attachment link). | None. | — |
| BH-A23 | `HeadingsOutlineExtractor` | **Fixed 2026-12-11 (unreleased):** headings indented 1–3 spaces are outlined; 4+ stays code. | Done. | S |

## B. Decisions only the owner can make

| Id | Question | Why it is not a plain defect fix |
|---|---|---|
| BH-B1 | `AuditEntry.canonical()` joins fields with an unescaped `|`, so a `|` can move between adjacent fields without changing `row_hash`. That's a gap in the audit log's tamper evidence. | Fixing it changes every stored hash: it needs a versioned canonical form (v2 rows hash differently; v1 rows verify as before). |
| BH-B2 | The import dry-run plan is built without the caller's session. It reports "page exists" (`SKIPPED_EXISTS`) and private-cluster hub names to importers who cannot view those pages. | Building the plan with the session crosses the importer/engine boundary; it needs a design choice. |
| BH-B3 | `PageForAgentResource` answers 403 where `PageByIdResource` answers 404 for the same unviewable page: an existence oracle. | Changes an agent-facing status code (contract). |
| BH-B4 | `related:` frontmatter: the docs say it is not a Page Graph edge, but `WikiLinkScanner` makes it one. | Decide which is right; then fix the other. |
| BH-B5 | `InsertPage` plugin arguments are not rewritten when the inserted page is renamed. | They are not edges and not in the rename contract today. |
| BH-B6 | `/page-graph` freezes for about 24 s on first load (synchronous `cose-bilkent` layout over about 1,200 nodes). The legend overlap is fixed. | **Fixed 2027-01-02 (unreleased):** laid out in short slices by `d3-force` (`graph-layout.js`); with 1,823 pages the longest block went from 44 s to 0.7 s. |
| BH-B7 | Frontend mutation testing (Stryker): a new dev dependency. | New dependency. |
| BH-B8 | `rename_attachment` resets the attachment's version history; briefing size budget; MCP response-size caps. | Behaviour and limits by design today. |
| BH-B9 | Collab: `startPublish` does not re-check identity after its unlocked permission checks; `Roster.knows` honours a retired client id for up to 10 min after eviction. Both windows are narrow. | Locking change in a concurrency-sensitive area. |
| BH-B10 | UI items parked: D7 (anonymous `/admin` bounces home rather than to login), D12 (generic page titles on some routes), D13 (JSON 404 for non-SPA paths), D14 remainder (a few low-contrast elements; needs an accent-token split). | UX/polish, not defects. |

## C. Hunting not finished (stones left unturned)

| Id | What | Notes |
|---|---|---|
| BH-C1 | PIT survivors in `wikantik-main` `render` | **Done 2026-12-11:** 348/373 → 354/373 killed (94.9%); no defects; the rest classified as equivalent or not worth a test (the viewer-sensitive render caches have no real survivors). |
| BH-C2 | PIT re-measure of code changed since the November pass | **`providers` done 2026-12-11:** 630/789 (79.9%), no defects, integrity tests added; not triaged: `PageDirectoryWatcher`, `BasicAttachmentProvider`, `CachingAttachmentProvider`, and `VersioningFileProvider.checkStaleWrite` (HA lease) has no coverage. **`auth` stopped:** the run swamped the machine (load ~400) and broke the gate; finished reports kept (`auth` 886 mutants, 109 survived; `authorize` 41, 7 survived), untriaged. Rerun `auth` alone, one sub-package at a time, when nothing else is running (hours). Still open: `content`, and modules `wikantik-admin-mcp`, `wikantik-util`, `wikantik-scim`, `wikantik-knowledge`, `wikantik-jdbc`. |
| BH-C3 | P6 markdown triage read the survivor lists of about 667 survivors in bulk rather than one by one; the fence-scanner family was the only deep pass. P6b then covered the policy, resolver and renderer classes. | Low expected yield. |
| BH-C4 | PIT on the top-level `com.wikantik.*` classes (`WikiEngine`, `EngineBootstrap`, `EngineSubsystems`, about 2,800 changed lines) was never queued. | Package glob excludes them. |
| BH-C5 | Frontend mutation testing: none (see BH-B7). | |

## D. Operations and data

| Id | What |
|---|---|
| BH-D1 | **Done (2.9.14, deployed 2026-12-11):** one deeply nested page no longer breaks `/api/recent-articles` (F3); prod answers 200. |
| BH-D2 | **Done 2026-12-11, clean:** `NestingGuard.tooDeep`, the 500-marker access-rule pre-check and `MarkdownParser.tooDeep(Node)` over all 1,264 current prod pages (pulled read-only before the 2.9.14 deploy): no page trips any of them; deepest AST 10 levels; every page renders on 2.9.14 code without error on a 1 MB stack. |
| BH-D5 | Render change for existing pages: a link `[t](Page#frag)` now gets the heading-slug fragment instead of `#section-…` (intended; shared with citations). A percent-encoded fragment such as `#My%20Heading` slugs to `my20heading`, so old links written that way no longer land on the heading. |
| BH-D3 | Prod pages may already carry link text corrupted by the old rename behaviour (fixed in F5). A scan for `[X](Y)` where X is an old page name would find them. |
| BH-D4 | Local dev DB residue from the MCP probes: one snooze row with a bogus type, one test agent report (id 1), fuzz rows in `retrieval_query_log`. Test API key 2469 is revoked. |
