# Front page: plain Markdown `Main`, and a Featured section with pluggable curation

Status: draft for owner approval (2026-12-11). Approach A chosen by the owner in conversation.

## Intent and why

The wiki front page (`Main` on wiki.wikantik.com) is today generated offline: an editor changes
`docs/wikantik-pages/Main.pins.yaml`, runs `GenerateMainPageCli` (a 100 MB CLI jar), and the owner rsyncs the
result onto docker1 with `bin/remote.sh pages-push`. The 2026-12-11 front-page change showed what that costs:

- **Agents cannot do it.** MCP refuses to edit system pages, so the content agent that found the problem could
  only write a spec for a human.
- **It is a different format** from every other page: a YAML pins file, not Markdown and plugins.
- **It resolves against the wrong corpus.** Pins resolve against the repo mirror, which diverges from prod
  (prod is authoritative); three of ten featured pages had to be copied in by hand.
- **The push is outside the platform.** It overwrites a file on docker1, bypassing page history, the audit log
  and save-time processing; the tool's own hint (push the whole mirror) would overwrite prod pages with stale
  repo copies.

The owner wants `Main` to be an ordinary page in the same syntax as everything else, editable by agents and
people through the normal paths, with the right protection. Parts of the page that should be chosen
automatically (first: **Featured**) are plugins whose selection is set **separately from editing the page**,
so the mechanism behind them can change over time (a stored list, then Umami engagement, later a model using
what is known about the reader) without changing the page.

## Goals

1. `Main` is plain Markdown: headings, prose, links, and plugin calls. No generator, no pins file.
2. Agents edit `Main` with `update_page`; people edit it in the editor. Every edit is versioned, audited and goes
   through the normal save pipeline (index, Page Graph, frontmatter checks).
3. Only trusted editors (Admin) can change `Main`; nobody can delete or rename it; everyone can view it.
4. A `[{FeaturedPages}]` plugin renders the Featured list. Which pages it lists comes from a **curation source**
   selected and configured outside the page (admin MCP tool / admin REST), never from the page text.
5. The first sources: a hand-curated list (stored in the database) and engagement ranking from
   `reader_engagement_daily`. The page does not change when the source changes.

## Non-goals

- Personalised (per-reader) selection now. The design must leave room for it (see "Later"), not build it.
- Changing the bundled default `Main` that a **fresh install** seeds (`wikantik-wikipages/en/.../Main.md`, the
  generic "Welcome to Wikantik" page). It stays as is; this work concerns the page in the page store.
- Other automatic sections ("recently updated" etc.). The same pattern applies later.

## Anti-goals (would make this a failure even if it works)

- The Featured list shows a page some visitor may not view, or one reader's list is served to another.
- The front page serves a stale Featured list indefinitely because a cache is keyed only on `Main`'s version.
- A bot rewrites `Main`'s text to change the list (history noise, edit collisions).
- Selection settings end up in the page text (couples editing and curation, which the owner ruled out).

## Approaches considered

- **A. Plugin, selection stored separately (chosen).** `Main` holds `[{FeaturedPages}]`; a `FeaturedSelection`
  service picks pages from the configured curation source. Editing and curation are independent; later sources
  slot in behind one interface.
- **B. Plugin, selection in its arguments** (`[{FeaturedPages source='engagement' days=28}]`). Simplest, but the
  selection lives in the page text: rejected by the owner (couples editing and curation).
- **C. A scheduled job rewrites a marked block of `Main`.** Page stays static, but a bot edits it daily: history
  noise, collisions, a list nobody decided. Rejected.

## Part 1: plain, protected `Main` (ships first, on its own)

1. **Content.** `docs/wikantik-pages/Main.md` and prod `Main` become an ordinary page: today's text without the
   `AUTO-GENERATED` comment. The Featured section stays a static Markdown list until Part 2 replaces it.
   The prod copy is changed with `update_page` (prod is authoritative), the repo mirror to match.
2. **Agents may edit it.** The shipped default of `wikantik.systemPages.mcpEditable` becomes `About,Main`
   (ini/wikantik.properties; `ConfigSurfaceDriftTest`; regenerate the configuration reference). Delete, rename
   and `mark_page_verified` still refuse it (it stays a system page: the discovery anchor).
3. **Protection.** Only Admin may edit `Main`; anyone may view it; nobody may delete or rename it. The default
   policy today lets any Authenticated user modify any page, `Main` included, through the editor or REST.
   **Mechanism (proposed, owner to confirm):** a server-side rule, not an access rule inside the page. A new key
   `wikantik.systemPages.adminEditOnly` (default `Main`) lists pages whose save requires Admin; it is enforced in
   the one save path every surface uses (editor, REST PUT/PATCH, MCP), so it cannot be removed by editing the
   page text. Why not an inline `[{ALLOW edit Admin}]`: agents with admin rights will rewrite `Main` often and
   could drop the rule by accident, and an access rule may make the page count as restricted for caching,
   sitemap or noindex logic. Tests: an Authenticated non-admin's REST PUT/PATCH and editor save are refused; an
   admin and the admin MCP succeed; anonymous view works; the page stays shared-cacheable (ETag/SSR caches).
4. **Retire the generator.** Delete `GenerateMainPageCli`, `com.wikantik.extractcli.mainpage.*`, their tests
   (`MainPageRegressionTest`, `GenerateMainPageCliTest`, `MainPagePinsContractTest`, `MainPageDataLoaderTest`,
   and the Main case in `CliMainExitCodeTest`), and `docs/wikantik-pages/Main.pins.yaml`.
5. **Docs.** Update every place that says `Main` is generated: CLAUDE.md (StructuralSpineDesign bullet),
   CONTRIBUTING.md, docs/developer/ProjectReference.md and Architecture.md, and the mirrored wiki pages
   `StructuralSpineDesign`, `ClusterDeclarationDesign`, `ContinuousIntegration`, `About` (edit prod via MCP,
   three-way-merge the mirror; prod pages carry CRLF and prod-only footers). Historical plans/specs/audits/
   CHANGELOG entries stay as written. The `update_page` system-page hint (`UpdatePageAnswers`) stops pointing at
   `pages-push` for MCP-editable pages.
6. **Getting it to prod.** Part 1 needs a release (the `mcpEditable` and `adminEditOnly` defaults ship in the
   WAR). Order: gate, ask the owner for the version string, cut, deploy, verify; then edit prod `Main` with
   `update_page` (drop the generated-file comment) and push the doc page edits; then the mirror.
7. **Decision record.** This changes how every agent in the suite edits the front page, so add an `SA-<n>` entry
   to `SimpleAgilityDecisionLog` (Decision / Why / Consequences) and link it from the normative page.

## Part 2: `[{FeaturedPages}]` and pluggable curation

### Shape

- **Plugin** `FeaturedPages` (wikantik-main, `com.wikantik.plugin`): renders a Markdown/HTML list of
  `[Title](Slug) — summary`, the same look as today's static list. Arguments only control presentation that
  belongs to the page (e.g. `max`, a heading-free list). No argument names a source or its settings.
- **`FeaturedSelection` service** (new, wikantik-main): `List<FeaturedPage> select(int max)`, where
  `FeaturedPage` is (canonicalId, slug, title, summary). It reads the active curation config and delegates to
  the configured **`CurationSource`**: `List<String> rank(CurationConfig, int limit)` returning canonical ids in
  order. The service, not the source, resolves ids to current slug/title/summary (from the live index), drops
  what is missing, and applies the visibility filter. A new source is one class plus its config shape.
- **Sources in this part:**
  - `curated`: an ordered list of canonical ids stored in the database.
  - `engagement`: ranks pages from `reader_engagement_daily` (wikantik-insights owns the table; wikantik-main
    already depends on wikantik-insights, and insights depends on neither api nor main, so no cycle). Window (days), metric and minimum-traffic floor are config. The metric should reward
    reading, not landings (e.g. visitors weighted by active time and continued clicks); the exact formula is the
    builder's call, stated in the config docs.
  - Composition: `curated` pins first, `engagement` fills the remainder (the default config).
- **Curation config storage:** one new table (migration `V<NNN>__featured_curation.sql`) holding the active
  source, its JSON settings and the curated list, with `updated_by`/`updated_at`. Admin-only.
- **Setting it:** an admin MCP tool `set_featured_curation` / `get_featured_curation` (register in
  `wikantik-mcp-instructions.txt` and `McpProtocolIT.EXPECTED_TOOLS`) and the matching `/admin` REST endpoint.
  Every change is audited.

### Rules

- **Eligibility (visibility).** A page is eligible only if an anonymous session may view it, decided by the same
  authorization check every surface uses (it covers private clusters and page access rules), and it is not a
  system page and not `status: draft`. This keeps the rendered front page identical for every viewer, so it
  stays in the shared caches and crawlable. Eligibility is evaluated when the selection is computed, and the
  cached selection is dropped on any page save, rename or delete (and on a curation change), so a page made
  private leaves the front page at once, not at the next scheduled refresh.
- **Freshness.** The rendered `Main` (SSR HTML, render caches, the SPA ETag) must change when the selection
  changes. Today those are keyed on `Main`'s version and mtime, so a list that changes underneath an unchanged
  page would be served stale. The builder chooses the mechanism (e.g. a selection fingerprint folded into the
  ETag and the render-cache key of pages embedding the plugin, or an eviction when the selection changes);
  tests must prove a curation change reaches the rendered page.
- **Stability.** Engagement ranking is recomputed on a schedule (default daily, after the Umami read-back), not
  per request.
- **Composition and limits.** Curated pages come first, in their order, then engagement fills up to `max`
  (plugin argument, default 10, capped at 25). The engagement floor applies only to the engagement fill. A
  curated list longer than `max` is truncated; fewer eligible pages than `max` gives a short list.
- **Fallbacks.** No engagement data (fresh install, Umami down, empty window): the curated list alone. Neither:
  the plugin renders nothing and logs once per selection computation.
- **Summaries** come from each page's frontmatter `summary`. A curated entry may carry an optional `title` and
  `summary` override: `{"id": "<canonical_id>", "title": "...", "summary": "..."}`.
- **Curation writes** are Admin-only: the admin MCP (admin-scoped) and an `/admin/featured` REST endpoint behind
  `AdminAuthFilter`. A curated id that does not exist is refused on write; one that exists but is not eligible
  is accepted with a warning and skipped at render. Engagement settings are bounded (window 1-90 days, floor
  >= 0). Every change is audited.
- **Initial curated list:** the ten pages from today's `Main.pins.yaml` Featured section, set after deploy with
  `set_featured_curation` (the repo's migrations are DDL only), then the static list in `Main` is replaced by
  `[{FeaturedPages}]`.
- **`GET /api/featured`** is public, read-only, returns the anonymous selection (same ordering as the plugin,
  `max` as a query parameter with the same cap), and uses the normal public-API rate limiting. No scope, no SPA
  route.

### Later (not built now; the design must not block it)

Personalised selection (per reader, from what is known about them) cannot be in the shared, principal-less
rendered HTML. The intended path: the server keeps rendering the anonymous selection (cacheable, crawlable), and
the SPA may replace the list client-side from a `GET /api/featured` that applies a viewer-aware source. Part 2
should expose `GET /api/featured` returning the anonymous selection so that later step is only a new source.

## Constraints

- TDD; DB tests on `PostgresTestDb`; new table only through a numbered idempotent migration.
- MCP tools register unconditionally and must be added to the instructions file and `EXPECTED_TOOLS`.
- New config keys declared in `ini/wikantik.properties` first (`ConfigSurfaceDriftTest`), docs regenerated.
- Reader-engagement data is a product table (functional input), consistent with the observability-plane rule.
- Prod content is changed through MCP, never by pushing files.

## Left to the builder

The ranking formula and defaults; the freshness mechanism; plugin presentation details; admin UI (an admin
screen is optional, the MCP tool and REST endpoint are required).
