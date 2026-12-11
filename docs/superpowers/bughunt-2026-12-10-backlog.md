# Bug hunt 2026-12-10: the backlog not worked

The hunt (base 2.9.13, `92e6ead9ee`) fixed about 150 defects. This page lists what it found or reached and did **not** fix,
so the owner can pick from it. Pick by id ("do BH-A3 and BH-B1"). Each entry says where it is, what goes wrong, and the
likely fix. "Size" is a rough guess: S = under an hour, M = a few hours, L = design work.

## A. Defects found, not fixed

| Id | Where | What goes wrong | Likely fix | Size |
|---|---|---|---|---|
| BH-A1 | `providers` (`AbstractFileProvider`) | **Fixed 2026-12-11 (unreleased):** an unreadable page file is a `ProviderException`, not "page missing"; the save path reads the stored text strictly, so a save over an unreadable page fails; a failed page/properties/history rename throws and puts the page back; the start-up Lucene and reference scans skip an unreadable page with a warning. | Done. | M |
| BH-A2 | `ClusterRenameService.plan` | Member query capped at 1,000 pages: a bigger cluster is renamed partially. | Page through all members. | S |
| BH-A3 | `DefaultAttachmentManager.deleteVersion` | Deleting an attachment version does not evict render caches or reindex. Partly addressed in P5; no failing input pinned for the rest. | Fire the same events as delete. | S |
| BH-A4 | `AttachmentWriteService` (session-caller path) | Name rules not applied to a `fileName` containing `/` on non-agent paths (P5 added a `/`/NUL 400 for one path). | Apply `AttachmentNameRules` on every write path. | S |
| BH-A5 | `VaultLayout.sanitize` (Obsidian export) | Two attachments whose names differ only in characters mapped to `_` collide: "duplicate zip entry", truncated download. (The same bug for page names is fixed.) | Allocate attachment basenames against a used-name set, as pages now are. | S |
| BH-A6 | `OntologySparqlResource` | A non-parse `RuntimeException` from `QueryFactory.create` is not caught and escapes the servlet (500 with container page). | Catch, log, fixed 400/500 body. | S |
| BH-A8 | `HeadingsOutlineExtractor` | Fences indented 1–3 spaces (allowed by CommonMark, common in list items) are not recognised, so a `##` line inside one becomes an outline heading. | `^ {0,3}` on the fence pattern. | S |
| BH-A9 | `DefaultContextRetrievalService` | `totalMatched` for an unknown cluster filter (E18 remainder; the filter itself now fails closed). | Report 0. | S |
| BH-A10 | `ObsidianImportResource.job` | 404 for an unknown job id, 403 for another user's job (an existence oracle; ids are random, so low impact). | 404 for both. | S |
| BH-A11 | Fence scanner (`RenderedFenceScanner`) | Still disagrees with Flexmark for: tab indentation (tabs not counted as indent), blank lines inside a list-item fence keep their whitespace, `- > ```mermaid` (quote inside a list marker), lazy-continuation HTML blocks. ~110 of 20,000 generated documents; 0 of 1,198 corpus pages. Effect: a diagram's links missed or invented in page references. | Tab expansion in `FenceLines.countSpaces`; the rest case by case against the differential harness. | M |
| BH-A12 | `ServerFenceResolver` | A fence containing U+0001, U+007F, U+0085 or a lone surrogate is shown as source instead of drawn: the sanitizer rewrites those characters, so the signed token no longer verifies. Fails closed. | Strip or escape those characters before signing. | S |
| BH-A13 | `PageGraphSnapshotBuilder` | Edge ids are 32-bit hashes (about 1% collision odds at 10k edges): two edges can share an id in the SPA graph. | 64-bit or the full key. | S |
| BH-A14 | `MentionMasking.frontmatterEnd` | Accepts `---` with trailing blanks as a frontmatter opener; the real `FrontmatterParser` does not. Harmless (masks a little extra). | Drop `[ \t]*` or document the leniency. | S |
| BH-A15 | `OntologyWiringHelper.boolProperty` | Any value other than `true` (e.g. `ture`) silently means false, no warning. | Warn on an unrecognised boolean. | S |
| BH-A16 | `ClusterRenameService` (`rename_cluster`), `EngineImportPageSink:98` | Count `SavedButPostSaveFailedException` as a failure although the page was stored; with the import's new create-only save, a retry of such a page is then refused as "already exists". The MCP save tools got this treatment in the hunt (I-4); these two did not. | Treat it as stored with a `post_save_failed` warning, as `WritePagesTool` now does. | S |
| BH-A17 | `update_page` (admin MCP) | Accepts a null metadata value; `write_pages` and REST PUT/PATCH now refuse one. | One rule everywhere (refuse). | S |
| BH-A18 | `McpProtocolGuardServlet` | Parses the request body JSON up to three times per POST (bodies up to 16 MiB); a 4xx/5xx body the SDK writes asynchronously after `finish()` is never sent (rare). | Parse once; flush late error bodies. | S |
| BH-A19 | `DefaultContextRetrievalService` (filtered retrieval) | With a filter, the loop no longer stops at `maxPages`; it checks every lexical match to get an exact `totalMatched` (cached metadata, small cost per call). | Cap the scan, report `totalMatched` as a lower bound past the cap. | S |
| BH-A20 | `wikantik-mcp-instructions.txt`, tool descriptions | Don't describe the validation the hunt tightened: `list_pages_by_filter` closed type list, `retrieve_context` unknown filters / non-array `tags`, `verify_pages` unknown check names, whitespace in names for `write_pages`/`rename_page`, `upload_attachment` plain link for non-images. | Document them. | S |
| BH-A21 | MCP `sparql_query` (`SparqlQueryTool.failureMessage`) | Still echoes execution messages; the public REST endpoint no longer does. Authenticated surface, so acceptable, but inconsistent. | Same fixed text + log. | S |
| BH-A22 | `RenameMove.moveAndRewrite` | **Not a defect (checked 2026-12-11):** the rename calls `pageRemoved` on the old page's attachments before `movePage`, but `ReferenceIndex.remove` keeps an attachment's referrer set unless it is already empty, and attachments have no outgoing references or stored attributes, so a failed move loses nothing. Pinned by `PageRenamerProviderFailureTest.aMoveThatFailsKeepsTheAttachmentReferences…` (a failed move, then a retried rename that rewrites the attachment link). | None. | — |

## B. Decisions only the owner can make

| Id | Question | Why it is not a plain defect fix |
|---|---|---|
| BH-B1 | `AuditEntry.canonical()` joins fields with an unescaped `|`, so a `|` can move between adjacent fields without changing `row_hash`. That's a gap in the audit log's tamper evidence. | Fixing it changes every stored hash: it needs a versioned canonical form (v2 rows hash differently; v1 rows verify as before). |
| BH-B2 | The import dry-run plan is built without the caller's session. It reports "page exists" (`SKIPPED_EXISTS`) and private-cluster hub names to importers who cannot view those pages. | Building the plan with the session crosses the importer/engine boundary; it needs a design choice. |
| BH-B3 | `PageForAgentResource` answers 403 where `PageByIdResource` answers 404 for the same unviewable page: an existence oracle. | Changes an agent-facing status code (contract). |
| BH-B4 | `related:` frontmatter: the docs say it is not a Page Graph edge, but `WikiLinkScanner` makes it one. | Decide which is right; then fix the other. |
| BH-B5 | `InsertPage` plugin arguments are not rewritten when the inserted page is renamed. | They are not edges and not in the rename contract today. |
| BH-B6 | `/page-graph` freezes for about 24 s on first load (synchronous `cose-bilkent` layout over about 1,200 nodes). The legend overlap is fixed. | Needs a web-worker layout or another algorithm, possibly a new dependency. |
| BH-B7 | Frontend mutation testing (Stryker): a new dev dependency. | New dependency. |
| BH-B8 | `rename_attachment` resets the attachment's version history; briefing size budget; MCP response-size caps. | Behaviour and limits by design today. |
| BH-B9 | Collab: `startPublish` does not re-check identity after its unlocked permission checks; `Roster.knows` honours a retired client id for up to 10 min after eviction. Both windows are narrow. | Locking change in a concurrency-sensitive area. |
| BH-B10 | UI items parked: D7 (anonymous `/admin` bounces home rather than to login), D12 (generic page titles on some routes), D13 (JSON 404 for non-SPA paths), D14 remainder (a few low-contrast elements; needs an accent-token split). | UX/polish, not defects. |

## C. Hunting not finished (stones left unturned)

| Id | What | Notes |
|---|---|---|
| BH-C1 | PIT survivors in `wikantik-main` `render`: 25 of 373 mutants survived (93%), not triaged. | Reports in the PIT worktree were removed at clean-up: rerun `bin/mutation-test.sh wikantik-main 'com.wikantik.render.*'`. |
| BH-C2 | PIT re-measure of code changed since the November pass: main `auth` (3,800 changed lines), `providers` (2,600), `content`; modules `wikantik-admin-mcp`, `wikantik-util`, `wikantik-scim`, `wikantik-knowledge`, `wikantik-jdbc`. | Stopped at wrap-up. `auth` is the biggest unscored risk; `providers` holds BH-A1. |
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
