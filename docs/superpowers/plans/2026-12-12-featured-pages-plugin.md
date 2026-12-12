# Featured Pages Plugin Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `Main` lists its Featured pages with `[{FeaturedPages}]`, chosen by a curation source that admins set through MCP or `/admin/featured`, never through the page text.

**Architecture:** A `FeaturedSelection` service (wikantik-main, `com.wikantik.featured`) reads one stored curation config, asks the configured `CurationSource` for ranked canonical ids, then resolves them through the structural index, filters them to what an anonymous visitor may view, and caches the result. The cache is dropped on any page save, rename or delete and on a curation change. The plugin, `GET /api/featured`, the admin REST endpoint and the two MCP tools are thin callers. Freshness: plugin pages are already kept out of the render caches (`PluginContent` flags every plugin run viewer-sensitive), so only the SPA ETag needs the selection's fingerprint.

**Tech Stack:** Java 25, `com.wikantik.jdbc.Jdbc`, PostgreSQL (`PostgresTestDb`), JUnit 5 + Mockito, MCP Java SDK (`McpSchema`), Selenide/REST ITs.

**Spec:** `docs/superpowers/specs/2026-12-11-front-page-plain-markdown-and-featured-design.md`, section "Part 2". Read it before your task.

## Global Constraints

- TDD: a failing test first, then the code. No empty catch blocks: at least `LOG.warn` with context.
- Database access only through `com.wikantik.jdbc.Jdbc`. New table only through migration `bin/db/migrations/V103__featured_curation.sql` (idempotent DDL, `:app_user` grant, no data rows).
- New config keys are declared in `wikantik-main/src/main/resources/ini/wikantik.properties` first (description, `Type:`, explicit default), then `bin/config-reference.sh --write`.
- MCP tools register unconditionally (a null service refuses at call time) and appear in `wikantik-admin-mcp/src/main/resources/wikantik-mcp-instructions.txt` and `McpProtocolIT.EXPECTED_TOOLS`.
- No new `WikiEngine#getManager` callers outside `*WiringHelper`/`*SubsystemBridge` classes (`DecompositionArchTest`). Register the service with `engine.setManager(FeaturedSelection.class, …)` from `FeaturedWiringHelper`.
- `max`: default **10**, capped at **25**, for the plugin and `GET /api/featured` alike. A value that is missing, not a number or below 1 means the default.
- Engagement settings bounds: `days` **1-90** (default **28**), `minVisitors` **>= 0** (default **3**), `metric` one of `reading` (default) or `visitors`.
- Source names: `curated`, `engagement`, `curated_then_engagement` (the default when no config is stored).
- Eligible = the page exists, an anonymous (guest) session may view it, it is not a system page, and its frontmatter `status` is not `draft`.
- Prod content changes through MCP only. Agents never touch production; the controller does the release and the prod steps.
- Commit messages: 1-3 lines, ending with the session's `Co-Authored-By` and `Claude-Session` lines. Stage files by name.

## Review Focus

1. **A curated page made private after it was curated** must leave the front page on the next render, with no restart and no curation change. Tests: Task 3 (eligibility re-evaluated after `invalidate()`), Task 4 (a save fires `invalidate()`), Task 8 IT (an ACL added to a curated page removes it from `/api/featured`).
2. **A title or summary containing Markdown syntax** (`]`, `|`, `*`, a `[{` plugin opener, `<script>`) must render as literal text, not break the list or inject markup. Test: Task 5.
3. **A curation change while `Main` is unchanged** must change the anonymous ETag of `/wiki/Main`, so a browser revalidating with the old ETag gets 200, not 304. Tests: Task 5 (`SpaCacheHeaders`), Task 8 IT.
4. **The engagement source with no data or a database error** (fresh install, Umami off) gives the curated list alone, and never an exception into the page render. Test: Task 3.
5. **The same page curated twice, or curated and also ranked by engagement,** appears once, at its curated position. Test: Task 3.

---

### Task 1: Curation config model, migration and store

**Files:**
- Create: `bin/db/migrations/V103__featured_curation.sql`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/CuratedEntry.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/EngagementSettings.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/CurationConfig.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/FeaturedCurationStore.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/JdbcFeaturedCurationStore.java`
- Test: `wikantik-main/src/test/java/com/wikantik/featured/CurationConfigTest.java`
- Test: `wikantik-main/src/test/java/com/wikantik/featured/JdbcFeaturedCurationStoreTest.java`

**Interfaces:**
- Produces:
  - `record CuratedEntry(String id, String title, String summary)`: `id` is a canonical id, required and non-blank; `title` and `summary` are nullable overrides.
  - `record EngagementSettings(int days, String metric, int minVisitors)` with `static EngagementSettings defaults()` returning (28, "reading", 3), and a compact constructor that throws `IllegalArgumentException` outside the bounds in Global Constraints. The message names the field, e.g. `"days must be 1-90"`.
  - `record CurationConfig(String source, List<CuratedEntry> curated, EngagementSettings engagement, String updatedBy, Instant updatedAt)` with `static CurationConfig defaults()` returning (`curated_then_engagement`, empty list, `EngagementSettings.defaults()`, null, null), and `static final Set<String> SOURCES = Set.of("curated","engagement","curated_then_engagement")`. The compact constructor refuses an unknown source and copies the list immutably.
  - `interface FeaturedCurationStore { CurationConfig load(); void save(CurationConfig config); }`. `load()` returns `CurationConfig.defaults()` when no row exists.
  - `final class JdbcFeaturedCurationStore implements FeaturedCurationStore`, with constructor `(Jdbc jdbc)`. JSON goes through Gson.

- [ ] **Step 1: Write the failing tests**

`CurationConfigTest`:
- `defaultsAreCuratedThenEngagementWithAnEmptyList`: `CurationConfig.defaults().source()` is `"curated_then_engagement"`, `curated()` is empty, and `engagement()` equals `new EngagementSettings(28,"reading",3)`.
- `engagementBoundsAreEnforced`: `assertThrows(IllegalArgumentException.class, () -> new EngagementSettings(0,"reading",3))`, the same for `91`, for `minVisitors -1`, and for metric `"clicks"`. `new EngagementSettings(90,"visitors",0)` succeeds.
- `anUnknownSourceIsRefused`: `new CurationConfig("random", List.of(), EngagementSettings.defaults(), null, null)` throws `IllegalArgumentException`.

`JdbcFeaturedCurationStoreTest` (`@RequiresPostgres`; `PostgresTestDb.truncate("featured_curation")` in `@BeforeEach`):
- `loadWithNoRowGivesDefaults`: `assertEquals(CurationConfig.defaults(), store.load())`.
- `saveThenLoadRoundTripsEveryField`: save a config with source `curated`, entries `[CuratedEntry("01ABC", "T", "S"), CuratedEntry("01DEF", null, null)]`, engagement (7,"visitors",0), updatedBy `"janne"` and updatedAt `Instant.parse("2026-12-12T10:00:00Z")`. `load()` equals it, list order included.
- `aSecondSaveReplacesTheFirst`: save twice; `load()` returns the second config, and `SELECT count(*) FROM featured_curation` is 1.

- [ ] **Step 2: Run them; expect compile failure or FAIL**

Run: `mvn -q test -pl wikantik-main -Dtest='CurationConfigTest,JdbcFeaturedCurationStoreTest' -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 3: Write the migration**

Table `featured_curation`:
- `id TEXT PRIMARY KEY CHECK (id = 'front')`
- `source TEXT NOT NULL`
- `curated JSONB NOT NULL DEFAULT '[]'`
- `engagement JSONB NOT NULL DEFAULT '{}'`
- `updated_by TEXT`
- `updated_at TIMESTAMPTZ NOT NULL DEFAULT now()`

Then `GRANT SELECT, INSERT, UPDATE ON featured_curation TO :app_user;`. The header comment states "V103: the Featured curation config (one row, id 'front'). Idempotent, DDL only." No `INSERT`.

- [ ] **Step 4: Implement the records and the store**

`save` is an upsert, `INSERT … ON CONFLICT (id) DO UPDATE`. Wrap a `SQLException` in `IllegalStateException` with context, following `JdbcReaderRollupStore`. Store the JSON with `?::jsonb`.

- [ ] **Step 5: Run the tests; expect PASS. Re-apply the migration twice through `PostgresTestDb` (it applies on container start) and check that it is a no-op.**

- [ ] **Step 6: Commit** `feat(featured): curation config, V103 table and its store`

---

### Task 2: Engagement ranking query (wikantik-insights)

**Files:**
- Create: `wikantik-insights/src/main/java/com/wikantik/insights/readers/EngagementRanking.java`
- Test: `wikantik-insights/src/test/java/com/wikantik/insights/readers/EngagementRankingTest.java`

**Interfaces:**
- Produces: `public final class EngagementRanking`, constructor `(Jdbc jdbc, Clock clock)`, with method `public List<String> rank(String siteHost, int days, String metric, int minVisitors, int limit)`. It returns canonical ids, best first. `metric` is `"reading"` or `"visitors"`. wikantik-insights must not depend on wikantik-api or wikantik-main.

The window is `day > today(clock) - days` and `day <= today`. Exclude the site row (`canonical_id = ''`). Keep only ids with `SUM(visitors) >= minVisitors`. Ties break by `canonical_id` ascending. The formula is fixed here; document it in the Javadoc:
- `visitors`: score = `SUM(visitors)`.
- `reading`: score = `SUM(visitors) * (1 + LEAST(active, 300) / 60.0) * (1 + actions / GREATEST(SUM(views), 1))`.
  - `active` = the views-weighted mean of `active_median_s`, with NULL as 0.
  - `actions` = `SUM(exits_scroll75 + wikilink_clicks + code_copies + toc_clicks + diagram_interacts)`.
  - This rewards reading time and continued clicks over landings.

- [ ] **Step 1: Write the failing tests** (`@RequiresPostgres`, `PostgresTestDb.truncate("reader_engagement_daily")`, a fixed `Clock` on 2026-12-12, rows inserted with plain SQL):
  - `readingRanksALongReadAboveABounce`: A has 20 visitors, 20 views, 240 s active and 15 actions. B has 30 visitors, 30 views, 5 s active and 0 actions. `rank(host,28,"reading",3,10)` returns `["A","B"]`, and `rank(host,28,"visitors",3,10)` returns `["B","A"]`.
  - `theFloorAndTheWindowApply`: C has 2 visitors (below a floor of 3) and is absent. D has rows only 40 days ago and is absent with `days=28`. The site row `''` is never returned.
  - `anotherSiteHostIsIgnored` and `limitTruncates`.
- [ ] **Step 2: Run; expect FAIL.** `mvn -q test -pl wikantik-insights -Dtest=EngagementRankingTest -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] **Step 3: Implement it as one SQL statement with `GROUP BY canonical_id`. Choose the `ORDER BY` expression with a Java switch on `metric` (never by concatenating caller text); an unknown metric throws `IllegalArgumentException`.**
- [ ] **Step 4: Run; expect PASS.**
- [ ] **Step 5: Commit** `feat(insights): engagement ranking for Featured (reading-weighted or visitors)`

---

### Task 3: Sources and the `FeaturedSelection` service

**Files:**
- Create in `wikantik-main/src/main/java/com/wikantik/featured/`: `FeaturedPage.java`, `CurationSource.java`, `CuratedSource.java`, `EngagementSource.java`, `CuratedThenEngagementSource.java`, `PageCatalog.java`, `FeaturedSelection.java`
- Test: `wikantik-main/src/test/java/com/wikantik/featured/FeaturedSelectionTest.java`, `EngagementSourceTest.java`

**Interfaces:**
- Consumes: Task 1 `CurationConfig`, `CuratedEntry`, `FeaturedCurationStore`. Task 2 `EngagementRanking.rank(...)`.
- Produces:
  - `record FeaturedPage(String canonicalId, String slug, String title, String summary)`.
  - `interface CurationSource { String name(); List<String> rank(CurationConfig config, int limit); }`.
  - `CuratedSource`: name `curated`; returns the curated ids in order.
  - `EngagementSource`: name `engagement`. Its constructor is `(RankingFn fn, String siteHost)`, where `@FunctionalInterface interface RankingFn { List<String> rank(String siteHost, int days, String metric, int minVisitors, int limit); }` and `EngagementRanking::rank` fits it. It holds the last ranking (top 100) and the settings it was computed with.
    - `rank()` returns the cached list, computing it once on first use.
    - `void refresh(EngagementSettings s)` recomputes.
    - A thrown exception is logged at WARN and leaves an empty list.
    - `rank()` never hits the database per call except on that first use, or when the settings differ from the cached settings.
  - `CuratedThenEngagementSource(CuratedSource, EngagementSource)`: name `curated_then_engagement`. It returns the curated ids, then the engagement ids not already present.
  - `interface PageCatalog`:
    - `Optional<FeaturedPage> resolve(String canonicalId)`: the current slug, title and summary from the live-values structural index, or empty.
    - `boolean eligible(String slug)`: the eligibility rule in Global Constraints.
    - `Optional<String> canonicalIdOf(String slug)`: the canonical id of a page by its current slug, or empty.
  - `final class FeaturedSelection`, constructor `(FeaturedCurationStore store, PageCatalog catalog, Map<String, CurationSource> sources, Consumer<AuditEntry> audit)`. Methods:
    - `List<FeaturedPage> select(int max)` clamps `max` to 1-25.
    - `String fingerprint()`: 8 hex chars of the SHA-256 of the cached 25-entry selection (ids, slugs, titles, summaries); `"0"` when it is empty.
    - `void invalidate()`.
    - `CurationConfig config()`.
    - `void refreshEngagement()`.
    - `Optional<String> canonicalIdOf(String slug)`: delegates to the catalog. REST and MCP use it to turn `{"slug":…}` entries into ids, so neither repeats the lookup.
    - Task 4 adds `update(...)`.
    - Constant `static final int MAX_CAP = 25` and `static final int DEFAULT_MAX = 10`.

Behaviour:
- `select` computes once at `MAX_CAP` and caches it until `invalidate()`; `select(n)` returns the first `n`.
- To compute: `sources.get(config.source()).rank(config, 100)`, then drop duplicates (first position wins), then `resolve`, then `eligible`.
- A curated entry's non-blank `title`/`summary` replace the resolved ones.
- When the result is empty, log once per computation at INFO, e.g. `"Featured: no eligible pages (source=…)"`, and return an empty list.

- [ ] **Step 1: Write the failing tests** (fakes for the store and catalog, real sources, a stub `RankingFn`):
  - `curatedComeFirstThenEngagementFills`: curated [A, B], engagement [C, A, D]; `select(10)` gives slugs [A, B, C, D].
  - `curatedLongerThanMaxIsTruncated`: 12 curated, `select(10)` has size 10; `select(0)` and `select(-3)` give 1 entry; `select(99)` gives at most 25.
  - `overridesReplaceTitleAndSummary`: entry (A, "Custom", null) gives title "Custom" and the page's own summary.
  - `ineligibleAndMissingPagesAreSkipped`: catalog `eligible("B")` is false and `resolve("X")` is empty; neither appears.
  - `aPageMadeIneligibleLeavesAfterInvalidate`: first select contains A; flip `eligible("A")` to false; without `invalidate()` A is still there (cached), and after `invalidate()` it is gone.
  - `engagementFailureFallsBackToCurated`: `RankingFn` throws `IllegalStateException`; `select(10)` returns the curated pages and does not throw.
  - `nothingAtAllGivesAnEmptyList`: no curated pages and an empty ranking give `List.of()`, and `fingerprint()` is `"0"`.
  - `fingerprintChangesWithTheSelection`: the fingerprint before and after changing the curated list in the fake store (then `invalidate()`) differs; it is the same for two identical computations.
  - `EngagementSourceTest.rankIsComputedOnceUntilRefresh`: count `RankingFn` calls; two `rank()` calls give 1 call, `refresh(...)` gives 2, and changed settings in the config give a recomputation.
- [ ] **Step 2: Run; expect FAIL.** `mvn -q test -pl wikantik-main -Dtest='FeaturedSelectionTest,EngagementSourceTest' -Dsurefire.failIfNoSpecifiedTests=false`
- [ ] **Step 3: Implement.** The cache is a `volatile List<FeaturedPage>`, with null meaning stale. Computation is synchronized so concurrent renders compute once.
- [ ] **Step 4: Run; expect PASS.**
- [ ] **Step 5: Commit** `feat(featured): FeaturedSelection with curated, engagement and composed sources`

---

### Task 4: Curation updates, engine wiring and invalidation

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/featured/FeaturedSelection.java` (add `update`)
- Create: `wikantik-main/src/main/java/com/wikantik/featured/CurationUpdate.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/EnginePageCatalog.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/FeaturedWiringHelper.java`
- Create: `wikantik-main/src/main/java/com/wikantik/featured/FeaturedEngagementScheduler.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/DataSourceSubsystemsBoot.java` (one `BootStep.continueOnFailure("featured", …)` after the structural index exists; keep the returned holder in a field)
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties` (key below)
- Test: `wikantik-main/src/test/java/com/wikantik/featured/FeaturedSelectionUpdateTest.java`, `EnginePageCatalogTest.java`, `FeaturedInvalidationListenerTest.java`

**Interfaces:**
- Produces:
  - `record CurationUpdate(String source, List<CuratedEntry> curated, EngagementSettings engagement)`. A null field means "keep the current value"; a non-null `curated` replaces the whole list.
  - `record UpdateResult(CurationConfig config, List<String> warnings)`, nested in `FeaturedSelection`.
  - `UpdateResult update(CurationUpdate u, String actor, String channel)`:
    - It throws `IllegalArgumentException` naming every curated id that `catalog.resolve` cannot find (`"unknown canonical id(s): X, Y"`), and on bad bounds or an unknown source.
    - An id that resolves but is not eligible is kept, with the warning `"<slug> (<id>) is not eligible (not anonymously viewable, a system page, or a draft) and will be skipped"`.
    - It saves the config with `updatedBy = actor` and `updatedAt = now`, calls `refreshEngagement()` when the engagement settings changed, then `invalidate()`.
    - It records an `AuditEntry`: category `ADMIN`, eventType `featured.curation.update`, actorType `user`, actorId `actor`, targetType `featured_curation`, targetId `front`, outcome `SUCCESS`. `detail` is JSON with `source`, `curatedCount` and `channel` only.
  - `final class EnginePageCatalog implements PageCatalog`, constructor `(Engine engine, StructuralIndexService liveIndex)`. Eligibility:
    - `PermissionFilter(engine).canAccessQuietly(Wiki.session().guest(engine), slug, "view")`
    - and `!systemPageRegistry.isSystemPage(slug)`
    - and the page exists
    - and its frontmatter `status` (from `FrontmatterParser.parse(pureText).metadata().get("status")`) is not `draft`, case-insensitively.
  - `final class FeaturedWiringHelper`:
    - `static Wired wire(Engine engine, Properties props, DataSource ds, StructuralIndexService rawIndex, PageManager pm, FilterManager fm, PageRenamer renamer)`. It returns null when `ds` is null.
    - `record Wired(FeaturedSelection selection, PageLifecycleListener listener, FeaturedEngagementScheduler scheduler)`.
    - `static FeaturedSelection serviceOf(Engine engine)`, null-safe; it reads `engine.getManager(FeaturedSelection.class)`, which is allowed in a `*WiringHelper`.
    - The audit sink is `entry -> { if (audit != null) audit.record(entry); }`, where `audit` comes from `engine instanceof WikiEngine we ? we.getAuditService() : null`.
    - `wire` builds `EngagementRanking` with the datasource and `AnalyticsSettings.siteHostOf(props)`, and decorates the index with `LiveValuesStructuralIndexService.decorate(rawIndex, engine)`. It registers a `PageLifecycleListener` (label `featured`) whose `onSaved`, `onDeleted` and `onRenamed` call `selection.invalidate()`, through `listenTo(pm, fm, renamer)`. It starts the scheduler and calls `engine.setManager(FeaturedSelection.class, selection)`.
  - Ruling: the ranking refreshes on its own timer instead of hooking the Umami read-back. The read-back has no completion hook (`InsightsWiring` owns it), and a daily refresh that lags the read-back by up to a day meets the spec's "recomputed on a schedule, not per request". If wrong, it costs one extra seam later.
  - `FeaturedEngagementScheduler implements AutoCloseable`: a single daemon thread named `wikantik-featured-engagement`. It runs `selection.refreshEngagement()` then `selection.invalidate()` every `wikantik.featured.engagement.refreshHours` hours, the first run 10 minutes after start. `tick()` catches Throwable and logs WARN. It runs on every blue/green slot (no `Ha::isActive` gate), so a spare that becomes active already has a ranking. The boot code stops it at shutdown, like `ReaderAnalyticsScheduler`.
- Config key, declared before use:
  ```
  # Hours between recomputations of the engagement ranking behind [{FeaturedPages}].
  # Type: int
  wikantik.featured.engagement.refreshHours = 24
  ```

- [ ] **Step 1: Write the failing tests:**
  - `FeaturedSelectionUpdateTest`:
    - `anUnknownIdIsRefusedAndNothingIsSaved`
    - `anIneligibleIdIsAcceptedWithAWarning`
    - `nullFieldsKeepTheCurrentValues`: update only `source`; curated and engagement are unchanged.
    - `anUpdateIsAuditedWithMetadataOnly`: capture the `Consumer<AuditEntry>`; eventType `featured.curation.update`, actorId `janne`, and the detail contains `"curatedCount":2` and no titles.
    - `anUpdateInvalidatesTheCachedSelection`
  - `EnginePageCatalogTest` (`TestEngine`):
    - A page with `[{ALLOW view Admin}]` is not eligible.
    - A page with frontmatter `status: draft` is not eligible.
    - `About` (a system page) is not eligible.
    - A missing page is not eligible.
    - A plain page is eligible.
  - `FeaturedInvalidationListenerTest` (`TestEngine` and a counting `FeaturedSelection` subclass, or a spy):
    - `engine.saveText("P", …)` invalidates.
    - Deleting P invalidates.
    - Renaming through the `PageRenamer` invalidates.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.** Then run `ConfigSurfaceDriftTest` and `DecompositionArchTest`, and `bin/config-reference.sh --write`.
- [ ] **Step 4: Run all `com.wikantik.featured.*` tests plus `ConfigSurfaceDriftTest`, `ConfigReferenceRegressionTest` and `DecompositionArchTest`; expect PASS.**
- [ ] **Step 5: Commit** `feat(featured): curation updates with audit, engine wiring, invalidation on page changes`. Include the regenerated `docs/ConfigurationReference.md` and `docs/wikantik-pages/WikantikConfigurationReference.md`.

---

### Task 5: `[{FeaturedPages}]` plugin and the ETag fingerprint

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/plugin/FeaturedPages.java`
- Modify: `wikantik-rest/src/main/java/com/wikantik/rest/SpaCacheHeaders.java`
- Test: `wikantik-main/src/test/java/com/wikantik/plugin/FeaturedPagesTest.java`
- Test: `wikantik-rest/src/test/java/com/wikantik/rest/SpaCacheHeadersFingerprintTest.java` (add cases)

**Interfaces:**
- Consumes: `FeaturedWiringHelper.serviceOf(engine)`, `FeaturedSelection.select(int)`, `fingerprint()`, `DEFAULT_MAX`.
- Produces:
  - Plugin `FeaturedPages implements Plugin`. It is found by name in `com.wikantik.plugin`, so it needs no XML entry. Its one argument is `max` (Global Constraints rules).
  - Output is HTML: `<ul class="featured-pages">` with one `<li>` per page, containing `<a class="wikipage" href="URL">Title</a>`, then ` — summary` when the summary is non-blank.
    - The URL comes from `context.getURL(ContextEnum.PAGE_VIEW.getRequestContext(), slug)`.
    - Title and summary pass through `TextUtil.escapeHtml`, so they show as literal text.
  - With no service or an empty selection it returns `""`.
  - Ruling: it builds HTML rather than Markdown so that page titles cannot inject Markdown or plugin syntax (Review Focus 2). It keeps the link class the static list rendered with.
  - `SpaCacheHeaders`: when the page's raw text contains `[{FeaturedPages`, append `"-f" + selection.fingerprint()` to the shell fingerprint passed to `etagFor`. A null service appends nothing.

- [ ] **Step 1: Write the failing tests:**
  - `FeaturedPagesTest`: build a `FeaturedSelection` over fakes and register it with `engine.setManager(FeaturedSelection.class, …)` on a `TestEngine`.
    - `rendersTheSelectionAsALinkedList`: two pages give two `<li>`, the hrefs end with the slugs, and the summary follows ` — `.
    - `maxArgumentIsHonouredAndCapped`: `max=1` gives 1 item; `max=500` gives at most 25 items; `max=abc` gives 10.
    - `titlesAndSummariesAreEscaped`: title `"<script>x</script> [a](b) [{Bad}]"` appears escaped (`&lt;script&gt;`), and no `<script>` element exists in the output.
    - `noServiceOrEmptySelectionRendersNothing`: returns `""`.
  - `SpaCacheHeadersFingerprintTest`:
    - `featuredPagesFoldsTheSelectionFingerprintIntoTheEtag`: same page version and mtime, two different selection fingerprints, two different ETags.
    - `aPageWithoutThePluginIsUnaffected`: changing the fingerprint does not change the ETag.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run both test classes plus `PluginCoverageTest`; expect PASS.**
- [ ] **Step 5: Commit** `feat(featured): [{FeaturedPages}] plugin; the SPA ETag follows the selection`

---

### Task 6: `GET /api/featured` and `/admin/featured`

**Files:**
- Create: `wikantik-rest/src/main/java/com/wikantik/rest/FeaturedResource.java`
- Create: `wikantik-rest/src/main/java/com/wikantik/rest/AdminFeaturedResource.java`
- Create: `wikantik-rest/src/main/java/com/wikantik/rest/FeaturedJson.java` (package-private; the shared request and response mapping)
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml` (a servlet and a mapping for each: `/api/featured` and `/admin/featured`)
- Test: `wikantik-rest/src/test/java/com/wikantik/rest/FeaturedResourceTest.java`, `AdminFeaturedResourceTest.java`

**Interfaces:**
- Consumes: `FeaturedWiringHelper.serviceOf`, `FeaturedSelection.select`, `config()`, `update(CurationUpdate, actor, "rest")`, `fingerprint()`.
- Produces:
  - **`GET /api/featured?max=N`** (public; `RestServletBase`):
    - Body: `{"pages":[{"canonicalId","slug","title","summary"}], "count": n}`, with `max` per Global Constraints.
    - It sets `ETag: W/"f-<fingerprint>"` and answers 304 on a matching `If-None-Match`.
    - With no service it answers 200 `{"pages":[],"count":0}`. The endpoint is public and read-only, and an empty list is the true answer.
  - **`GET /admin/featured`**: `{"config": {source, curated:[{id,title,summary}], engagement:{days,metric,minVisitors}, updatedBy, updatedAt}, "selection": [ …as above, at most 25 ]}`.
  - **`PUT /admin/featured`**:
    - It takes a JSON body with optional `source`, `curated` and `engagement`, using the null-means-keep rule. Each `curated` item is `{"id":…}` or `{"slug":…}`; a slug resolves to its canonical id through the structural index, and an unknown slug is refused like an unknown id. Both may carry `title` and `summary`.
    - On success it answers 200 with `{"config":…, "warnings":[…], "selection":[…]}`.
    - On a validation error it answers 400 `{"error": message}`. With no service it answers 503.
    - Actor: `RestAuditSupport.currentLogin(req)`. `isCrossOriginAllowed()` returns false.
  - Authorization is left to `AdminAuthFilter` (area `featured`, which nobody holds, so AllPermission is required). Do not add a second check.

- [ ] **Step 1: Write the failing tests** (Mockito request/response, following `AdminAgentReportsResourceTest`):
  - `FeaturedResourceTest`:
    - `returnsTheSelectionCappedAtTwentyFive`
    - `defaultMaxIsTen`
    - `matchingIfNoneMatchGives304`
    - `noServiceGivesAnEmptyList`
  - `AdminFeaturedResourceTest`:
    - `getReturnsConfigAndSelection`
    - `putBySlugStoresTheCanonicalId`
    - `putWithAnUnknownIdGives400AndSavesNothing`
    - `putReturnsWarningsForIneligiblePages`
    - `putPassesTheCallerAsActor`: the stub service sees actor `janne` and channel `rest`.
    - `badEngagementBoundsGive400`
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement it and register it in web.xml next to `AdminAgentReportsResource` and `CapabilitiesResource`.**
- [ ] **Step 4: Run; expect PASS.**
- [ ] **Step 5: Commit** `feat(featured): public GET /api/featured and admin GET/PUT /admin/featured`

---

### Task 7: MCP tools `get_featured_curation` and `set_featured_curation`

**Files:**
- Create: `wikantik-admin-mcp/src/main/java/com/wikantik/mcp/tools/GetFeaturedCurationTool.java` (follow `ListReaderEngagementTool`)
- Create: `wikantik-admin-mcp/src/main/java/com/wikantik/mcp/tools/SetFeaturedCurationTool.java` (follow `SnoozeOpportunityTool`, extending `DefaultAuthorTool`)
- Modify: `wikantik-admin-mcp/src/main/java/com/wikantik/mcp/McpToolRegistry.java` (get in `readOnlyList`, set in `authorConfigurableList`, service via `FeaturedWiringHelper.serviceOf(engine)` behind a `Supplier`, because it is wired after the registry may be built)
- Modify: `wikantik-admin-mcp/src/main/resources/wikantik-mcp-instructions.txt` (two entries under `== Tool usage guide ==`, in the existing format)
- Modify: `wikantik-it-tests/wikantik-selenide-tests/src/main/java/com/wikantik/its/mcp/McpProtocolIT.java` (`EXPECTED_TOOLS` += both names)
- Test: `wikantik-admin-mcp/src/test/java/com/wikantik/mcp/tools/GetFeaturedCurationToolTest.java`, `SetFeaturedCurationToolTest.java`

**Interfaces:**
- Consumes: the same service methods as Task 6. Reuse no REST class: the MCP module maps its own arguments.
- Produces:
  - **`get_featured_curation`**: read-only, no arguments. Output is the same shape as `GET /admin/featured`.
  - **`set_featured_curation`**: arguments `source` (enum of the three names), `curated` (an array of objects with `id` or `slug`, optional `title` and `summary`), and `engagement` (an object with `days`, `metric`, `minVisitors`). All are optional, with null-means-keep.
    - Output: `{config, warnings, selection}`.
    - It calls `update(…, getDefaultAuthor(), "mcp")`, then `McpAudit.logWrite("set_featured_curation", "updated", "featured_curation", getDefaultAuthor())`.
    - Validation errors give `McpToolUtils.errorResult(…)` with the service's message.
  - A null service gives `errorResult("Featured curation is not available (no database)", …)`.
  - The description says the list renders through `[{FeaturedPages}]` on `Main`, and that curating does not edit any page.

- [ ] **Step 1: Write the failing tests:** each tool against a stub service.
  - `get` returns the config and selection.
  - `set` with a slug entry stores the canonical id.
  - An unknown id gives `isError` and the message.
  - `set` passes the default author as actor and `"mcp"` as channel.
  - A null service gives `isError`.
- [ ] **Step 2: Run them plus `InstructionsRegistryDriftTest` and `ToolInputExamplesTest`; expect FAIL.**
- [ ] **Step 3: Implement it, register it, and write the instructions entries.**
- [ ] **Step 4: Run all `wikantik-admin-mcp` tests; expect PASS.**
- [ ] **Step 5: Commit** `feat(mcp): get_featured_curation and set_featured_curation`

---

### Task 8: Integration test, docs and CHANGELOG

**Files:**
- Create: `wikantik-it-tests/wikantik-it-test-rest/src/test/java/com/wikantik/its/rest/FeaturedPagesIT.java` (follow `AdminEditOnlyMainIT` for the fixture users janne/Admin and Alice/Authenticated, and its HTTP helpers)
- Modify: `docs/wikantik-pages/TextFormattingRules.md` (one short `[{FeaturedPages}]` entry beside the other listing plugins)
- Modify: `docs/wikantik-pages/StructuralSpineDesign.md` (one sentence in the retirement note: the Featured list comes from `[{FeaturedPages}]`, curated with `set_featured_curation`)
- Modify: `CHANGELOG.md` (an `[Unreleased]` entry)

- [ ] **Step 1: Write the IT** (the IT stack has a database, so the service is wired):
  - `aCuratedListReachesApiFeaturedAndThePage`:
    1. janne PUTs `/admin/featured` with `source: curated` and two seeded pages by slug.
    2. `GET /api/featured` lists exactly those two, in order.
    3. A page whose text is `[{FeaturedPages}]` renders both links (`GET /api/pages/<P>?render=true`, `contentHtml`).
  - `aCurationChangeChangesTheAnonymousEtagOfThePluginPage`: GET `/wiki/<P>` and take its ETag; reorder the curated list; the same GET with `If-None-Match: <old>` answers 200 with a new ETag.
  - `aCuratedPageMadePrivateLeavesTheList`: janne adds `[{ALLOW view Admin}]` to one curated page; `GET /api/featured` no longer lists it.
  - `nonAdminCannotCurate`: Alice's PUT `/admin/featured` answers 403.
  - `mcpSetAndGetRoundTrip`: admin MCP `set_featured_curation` then `get_featured_curation` returns the stored list.
- [ ] **Step 2: Run it alone.** `bin/run-tests.sh --module rest` is too broad. Use the module's failsafe run with `-Dit.test=FeaturedPagesIT`, per the IT module's README. Expect PASS against the implemented code. If anything fails, fix the cause in the owning task's code; do not weaken the IT.
- [ ] **Step 3: Write the docs and CHANGELOG entries.**
- [ ] **Step 4: Commit** `test(it): Featured curation reaches the API and the page, follows privacy, refuses non-admins; docs`

---

### Task 9 (controller): gate, review, release, production

Not for a subagent.
1. Run `bin/run-tests.sh --parallel 4` until green; nothing else heavy may run at the same time.
2. Final whole-change review (opus); fix wave; re-gate.
3. Push. Ask the owner for the exact version string, then cut, tag, wait for CI, `bin/deploy-release.sh`, and smoke.
4. In production, through admin MCP:
   - `set_featured_curation` with `source: curated_then_engagement` and the ten pages in today's `Main` "Featured Technical Deep Dives" list, each by slug with its current hand-written title and summary as overrides, so the look is unchanged.
   - Check `GET /api/featured` (LAN).
   - `update_page` on `Main` to replace the ten static lines with `[{FeaturedPages}]`.
   - Verify the anonymous render and the ETag.
5. Mirror `Main` into `docs/wikantik-pages/Main.md`, commit, and push. File the field report.
