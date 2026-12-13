# Wikantik Project Reference

This reference is for developers working on Wikantik. It holds the configuration-surface
rules, the `bin/` script conventions, the code-health site and static-analysis notes, and the
detailed "what shipped" status of each design-doc subsystem. It is not per-turn guidance;
consult it when you touch one of those areas.

Admin runbooks (container and remote deployment, load testing, the
repository-versus-production corpus warning) live in
[WikantikOperations.md](../admin/WikantikOperations.md); cloud deployment is in
[CloudDeployment.md](../admin/CloudDeployment.md).

## Configuration

Three properties files together are the complete configuration surface, and
each is machine-checked against the code that reads it — see
`docs/superpowers/specs/2026-09-05-configuration-surface-design.md` for the
full design.

| File | Prefix(es) | Lives in | Overridden by |
|---|---|---|---|
| `wikantik-main/src/main/resources/ini/wikantik.properties` | `wikantik.*` | Bundled in the main JAR | `wikantik-custom.properties` (container lib or `WEB-INF`), cascade files (`wikantik.custom.cascade.*`), then `-D` system properties. Precedence is spelled out in the generated reference below. |
| `wikantik-admin-mcp/src/main/resources/wikantik-mcp.properties` | `mcp.*` and `wikantik.mcp.*` | Bundled in the `wikantik-admin-mcp` JAR | A same-named `wikantik-mcp.properties` dropped in `tomcat/lib/` overlays the jar-bundled copy. |
| `wikantik-tools/src/main/resources/wikantik-tools.properties` | `tools.*` (plus one shared read of `wikantik.public.baseURL`) | Bundled in the `wikantik-tools` JAR | A same-named `wikantik-tools.properties` dropped in `tomcat/lib/` overlays the jar-bundled copy. |

### Comment convention

Every key's declaration is machine-parsed, not just human-readable prose. The
comment block immediately above a key supplies its documentation; a real
entry from `ini/wikantik.properties`:

```
#  You can use this to override the default application name.  It affects
#  the HTML titles and logging, for example.  It can be different from
#  the actual web name (http://my.com/mywiki) of the application, but usually
#  it is the same.
#  Type: string
wikantik.applicationName = Wikantik
```

Required: at least one description line and a `Type:` line (one of
`boolean`, `int`, `long`, `double`, `string`, `path`, `url`, `class`, `list`,
`enum(a|b|c)`, `secret`). Optional directives: `Blank means:` (**required**
whenever the value is left blank) and `Source:` (e.g. `system-property` for a
key such as `wikantik.scim.token` that is never read from the properties
file at all — the entry is documentation only). A `# [Section Name]` marker
line groups the entries under it; a section name may repeat further down the
file and the generated doc merges same-named sections into one heading.
Commented-out `#key = value` example lines are banned — a key is either
declared live or deleted, with no exemption for a dynamic-prefix family
(below). A dynamic-prefix example that needs a placeholder segment (e.g.
`wikantik.connectors.webcrawler.<id>.seeds`) sidesteps the ban structurally,
since `<id>` isn't a character the commented-key pattern can match as part of
a property key — that is a naming convention in the file, not an allow-listed
exemption in the drift test.

### `ConfigSurfaceDriftTest` violation kinds

`ConfigSurfaceDriftTest` (wikantik-war, next to `TestSchemaSingleSourceTest`)
scans `wikantik-*/src/main/java` for `"wikantik.…"` / `"mcp.…"` / `"tools.…"`
literals and reports:

| Kind | Meaning |
|---|---|
| `MISSING` | Code reads the key; no file declares it. |
| `UNREFERENCED` | The file declares the key; nothing in code reads it. |
| `COMMENTED_OUT` | A `#key = value` line whose key text still parses as one — dynamic-prefix examples are not exempt; they avoid this by using a `<placeholder>` segment instead. |
| `DUPLICATE` | The same key is declared more than once in one file. |
| `NO_SECTION` | The entry has no `# [Section]` marker above it. |
| `NO_DESCRIPTION` | The entry has no description line. |
| `NO_TYPE` | The entry has no `Type:` line. |
| `BAD_TYPE` | The `Type:` value isn't one of the recognized types. |
| `BAD_VALUE` | The default value doesn't parse for its declared type. |
| `BLANK_NO_MEANING` | The value is blank without a `Blank means:` line. |
| `SECRET_HAS_VALUE` | `Type: secret` but the shipped value isn't blank. |
| `DEFAULT_MISMATCH` | The file's default differs from the literal code default and the key isn't in `KNOWN_DIVERGENT`. |
| `STALE_NOT_CONFIG` | A `NOT_CONFIG` allow-list entry whose literal no longer appears in source (prune it). |

New violations fail the build immediately (no baseline file exists any more —
the burn-down reached zero and it was deleted).

### Allow-lists

- **`NOT_CONFIG`** — literals that look like a config key but aren't one
  (metric names, request/session attributes, cache names, prefix constants).
  Each entry must still occur in source, or it's flagged `STALE_NOT_CONFIG`
  and must be pruned.
- **`DYNAMIC_PREFIXES`** — key families read by prefix at runtime (e.g.
  `wikantik.sso.claimMapping.`, `wikantik.connectors.`, `wikantik.tools.`).
  File entries under a registered prefix are treated as documentation
  examples, exempt from `UNREFERENCED` only — **not** from the `COMMENTED_OUT`
  ban. The examples in `ini/wikantik.properties` avoid it by writing a
  `<placeholder>` segment the commented-key pattern can't parse as a key.
- **`KNOWN_DIVERGENT`** — keys with a genuine, tested reason the file default
  and the code's literal default differ (e.g. `wikantik.search.dense.backend`
  — `lucene-hnsw` on the wired path, `inmemory` on the no-`DataSource`
  fallback, both pinned by `DenseBackendResolutionTest`). Each entry records
  the reason inline.

### Regenerating and publishing the reference docs

`GenerateConfigReferenceCli` (wikantik-extract-cli) renders
`docs/ConfigurationReference.md` and the wiki page
`docs/wikantik-pages/WikantikConfigurationReference.md` from the three files
above — never hand-edit either generated file; fix the properties file and
regenerate.

```bash
bin/config-reference.sh --write   # regenerate both docs (rebuilds the jar if stale)
bin/config-reference.sh --check   # exit 0 if committed docs match the generator, 1 if stale
```

`ConfigReferenceRegressionTest` fails the build when the committed docs are
stale. To push the regenerated wiki page to the live wiki, dry-run first,
then push for real:

```bash
bin/remote.sh --dry-run pages-push docs/wikantik-pages
bin/remote.sh pages-push docs/wikantik-pages
```

or, when the MCP tunnel is up, the `write_pages` MCP tool against the same
page.

The HTTP API reference works the same way. `docs/api-reference/catalogue/*.json` (one file per area, schema in `CatalogueLoader`) is the hand-maintained source and `docs/api-reference/exclusions.json` lists the `web.xml` patterns deliberately left out, each with a reason. `GenerateApiReferenceCli` (wikantik-extract-cli) renders the wiki page `docs/wikantik-pages/WikantikHttpApiReference.md` from them, one `###` heading `METHOD /path` per endpoint. Never hand-edit the page.

```bash
bin/api-reference.sh --write   # regenerate the page (rebuilds the jar if stale)
bin/api-reference.sh --check   # exit 0 if the committed page matches, 1 if stale, 2 if the catalogue is invalid
```

`ApiReferenceRegressionTest` fails the build when the page is stale, and `ApiReferenceDriftTest` fails when a `web.xml` `<url-pattern>` under `/api/` or `/tools/` is neither the `pattern` of a catalogue endpoint nor in `exclusions.json`, or when a catalogue or exclusion pattern no longer exists in `web.xml`. `RateLimitFactsTest` keeps the page's rate-limit numbers equal to `RateLimitFilter`'s defaults. Adding or changing an endpoint therefore means editing the catalogue (verify each parameter, field and status against the servlet and a live call) and regenerating.

## `bin/` script conventions

- Every script under `bin/` and `docker/` responds to `-h` / `--help`
  with its own header docstring. Use it.
- `bin/config-reference.sh` also builds and invokes a jar
  (`wikantik-extract-cli`, rebuilt automatically when stale) but is not part
  of the `--jar-help` family below — its only flags are `--write`/`--check`.
  `bin/config-inventory.sh` is a pure bash/grep developer aid for the
  config-surface burn-down with no jar dependency at all.
- For scripts that pass through to a Java jar (`bin/chunker-stats.sh`), the bash `--help` shows wrapper-level docs
  without triggering a build. Pass `--jar-help` to forward through and
  see the jar's full flag list.
- Credentials are read at runtime from `test.properties` (web logins) and
  `tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml` (DB password). No
  bin/ script embeds secrets.

## Maven build cache

The gate (`bin/run-tests.sh`) uses the Apache Maven Build Cache Extension (`.mvn/extensions.xml`, 1.3.0): a module whose inputs are unchanged is restored from the cache and its tests are skipped. The run report ends with `cache: N restored, M built`.

- **Gate-only.** `.mvn/maven-build-cache-config.xml` ships `<enabled>false</enabled>`; the script adds `-Dmaven.build.cache.enabled=true`. Plain `mvn`, CI and release builds never read or write the cache. `--no-cache` forces a real build, and `--all`, `--deep`, `--collab`, `--fullloop` and `--module scim-fullloop|ha|bluegreen` never use it, because command-line properties (`-Dtests.fuzz=deep`, `-Dit.collab=true`, `-DskipTests`) are not part of the cache key.
- **The key** is the module's effective pom, its whole `src/` tree (global include), its reactor and snapshot dependencies, and any extra inputs declared per module.
- **Declaring an input outside `src/`:** add `<maven.build.cache.input.N>` (any integer N) to the module's pom `<properties>`: a file or directory, relative to the module basedir (`../bin/db`; `../../` from `wikantik-it-tests` children). A missing path is silently ignored, so a typo means a silently stale cache. A test that reads a file outside its module's `src/` must add one. The IT parent pom's inputs are inherited by its children, which therefore number theirs from 10.
- **Always run:** `maven-install-plugin:install`, so `~/.m2` holds this tree's jars even for restored modules (the IT phase resolves from there).
- **Retention:** `maxBuildsCached` is 5 builds per module in `~/.m2/build-cache`. Clear everything with `rm -rf ~/.m2/build-cache`.
- **Reproducible WAR.** The frontend build version is a content hash (`wikantik-frontend/scripts/buildVersion.js`), not a timestamp, so two builds of identical sources give identical bytes; a change that leaves the WAR's bytes unchanged (tests only, docs pages only) restores the integration modules from the cache.
- **Why a miss:** each cached build's recorded inputs (every file hashed) are listed in `~/.m2/build-cache/**/<artifactId>/*/local/buildinfo.xml`; diff the newest two.

**Skipping unchanged static checks.** A green run of the full gate (unit and IT phases, no `--module`/`--fullloop`) writes `.test-suite-logs/last-green.manifest`: a sorted `sha1sum` listing of every file git knows or would add, taken at the *start* of that run (an edit made mid-run is therefore not recorded as proven). The stamp sits in the log directory because the start-of-run purge removes only named logs, never this file. While the build cache is on and a stamp exists, the next run diffs the current tree against it (`Scope: N path(s) changed since the last green gate` in the report) and skips what no changed path touches, reporting `SKIP  Static: ...`: eslint and vitest run only for a change under `wikantik-frontend/` or `docs/wikantik-pages/` (two vitest suites read the pages), PMD only for a `.java`, `pom.xml`, `build-support/` or `.mvn/` change; a change to `bin/run-tests.sh` runs all three. The migration contract and `npm audit` always run. Delete the stamp, or pass `--no-cache` (as do `--all`, `--deep` and `--collab`), to force every check. Vitest runs without `--coverage` except under `--all`; CI enforces the coverage thresholds too. Shell test: `bin/tests/test-run-tests-scope.sh`.

## Code-health site and static analysis

A published Maven site aggregating coverage (unit+IT), module coupling, PMD/CPD,
SpotBugs, tests, tech-debt, and dependency health, with per-module drill-down.

- Generate: `bin/site.sh` (full unit+IT) or `bin/site.sh --unit-only` (fast).
  Two phases (coverage build → `mvn site site:stage`), run via `bin/agent-build.sh`.
  Output: `target/staging/index.html`.
- Publish: `! bin/deploy-marketing.sh` (interactive sudo on host `cloudflare`)
  ships the marketing site **and** the code-health site in one run — they share
  a host and an nginx docroot, and both privileged copies happen inside a
  single `ssh -t`, so sudo prompts once. → https://wikantik.com/site/ .
  Excluded from indexing via `marketing/robots.txt`.
  - `--build-site` runs `bin/site.sh` first; `--marketing-only` / `--site-only`
    (or the `bin/deploy-site.sh` shim) publish one half.
  - **`--build-site` cannot finish inside an agent Bash call.** A full site build
    is 30+ minutes and agent Bash is hard-capped at ~10 minutes — no script can
    raise that cap on itself, so run it from a real terminal. If it *is* killed,
    `bin/site.sh`'s phases are detached via `bin/agent-build.sh` (setsid) and
    **keep running**. Re-running `--build-site` then refuses rather than starting
    a second concurrent Maven build over the same working tree (which would
    corrupt surefire state): poll `bin/agent-build.sh status sitecov|siteit|sitegen`,
    then publish with a plain `bin/deploy-marketing.sh` once `target/staging/`
    exists. The refusal only triggers on a genuinely live build — stale
    `.build-logs` entries report SUCCESS/KILLED, not RUNNING.
  - `SITE_WAIT_BUDGET` (default 600, raised to 1800 by `--build-site`) is a
    **poll interval, not a deadline** — `bin/site.sh` loops until the build
    actually ends. Raising it only makes the "still running" line rarer.
  - If `target/staging/` was never built, the combined run publishes marketing,
    prints a loud SKIPPED notice, and still exits 0 — a missing local build must
    not block a marketing deploy, and the `/site` already on the host is left
    intact. `--site-only` treats the same condition as a hard error, since that
    is the thing you explicitly asked for.
  - **Landmine:** the marketing half copies with `cp -r`, *not* `rsync --delete`,
    because the code-health site lives inside the same docroot at `/site`. Do
    not "improve" it to `rsync --delete` without excluding `/site`, or a
    marketing deploy will silently wipe the code-health site.
- Requires graphviz (`dot`) on the generating box for the coupling SVG (optional;
  falls back to a linked `.dot`).
- Design: `docs/superpowers/specs/2026-07-23-code-health-site-design.md`.

### Ad-hoc PMD/SpotBugs runs: go through Maven

Run `mvn pmd:pmd` / `mvn spotbugs:spotbugs` (after a build, so `target/classes`
exists). Do **not** drive the PMD CLI directly unless you also pass
`--aux-classpath` — several rules need type resolution, and without it the report
is wrong in *both* directions:

- **False positives.** `InvalidLogMessageFormat` flags all ~84 uses of the standard
  `LOG.error("x: {}", e.getMessage(), e)` idiom, because it cannot see that the
  trailing argument is a `Throwable` (which binds to the stack trace, not to a
  `{}`). Through Maven this rule reports **zero**. `CloseResource` likewise
  mistakes `org.apache.jena.rdf.model.Statement` for `java.sql.Statement`.
- **False negatives.** `CheckResultSet`, `UnusedAssignment` and several
  `CompareObjectsWithEquals` cases do not fire at all without type resolution.

A 2026-07-25 sweep hit both: a bare CLI run reported 84 phantom log-format
violations while missing findings the Maven run surfaces. Reach for the CLI only
when you need a ruleset the poms do not configure, and give it `--aux-classpath`.

## Active Design Documents — detailed status

Slim "read before touching" pointers live in `CLAUDE.md`. The detailed "what shipped" status for
each subsystem is recorded here.

### Structural Spine — [StructuralSpineDesign.md](../wikantik-pages/StructuralSpineDesign.md)

Machine-queryable structural index for the wiki (clusters, tags, canonical IDs, `/api/structure/*`,
matching MCP tools, save-time enforcement). Sub-area of the **Page Graph**
subsystem. All four phases implemented. The typed `relations:` frontmatter mechanism was removed 2026-05-02.

**`Main` is an ordinary page.** `Main` is an ordinary page: only an Admin may write it (`wikantik.systemPages.adminEditOnly`), and agents edit it with `update_page` (`wikantik.systemPages.mcpEditable`, default `About,Main`).

**Save-time enforcement is on.** `StructuralSpinePageFilter` runs in `preSave`: pages saved without `canonical_id` get one auto-assigned and injected into frontmatter. Toggle with `wikantik.structural_spine.enforcement.enabled=false` (default `true`). Operators triage lingering issues at `GET /admin/page-graph/conflicts`.

### Agent-Grade Content — [AgentGradeContentDesign.md](../wikantik-pages/AgentGradeContentDesign.md)

Agent-grade content layer (`type: runbook`, verification metadata, `/api/pages/for-agent/{id}`
token-optimised projection, scheduled retrieval-quality CI (`DefaultRetrievalQualityRunner`), worked
tool-description examples). All six phases shipped (2026-04-25).

**Page verification is in.** Frontmatter accepts `verified_at`, `verified_by`, `confidence` (authoritative | provisional | stale — usually computed; author can pin), and `audience` (`humans` | `agents` | `[humans, agents]`). The structural index rebuild reads these and writes them through to `page_verification`. Confidence is computed from `verified_at` + the `trusted_authors` registry by `ConfidenceComputer` (90-day stale window, configurable via `wikantik.verification.stale_days`). Authors stamp pages via the `mark_page_verified` MCP tool on `/wikantik-admin-mcp`; operators triage at `GET /admin/verification?confidence=stale`.

**`/for-agent` projection is in.** `GET /api/pages/for-agent/{canonical_id}` and the matching `get_page_for_agent` MCP tool on `/knowledge-mcp` return a token-budgeted projection of any page: summary, key facts, headings outline, recent changes, MCP tool hints, and verification state — without the full markdown body. Use `get_outbound_links`/`get_backlinks` on `/wikantik-admin-mcp` for Page Graph traversal. The service composes four extractors (`HeadingsOutlineExtractor`, `KeyFactsExtractor`, `RecentChangesAdapter`, `McpToolHintsResolver`) with per-field try/catch graceful degradation; failures surface on a `degraded` flag + `missing_fields` list rather than blowing the whole response. Memoised in `wikantik.forAgentCache` (1h TTL, 5K entries) by `(canonical_id, updated_at_millis)`. Response sizes flow into the `wikantik_for_agent_response_bytes` Prometheus histogram. The projection now also carries derived `agent_hints` — `prefer_tools` (ranked across the page and its cluster hub via `McpToolHintsResolver`) and `prefer_pages` (cluster hub + intra-cluster wikilink centrality, with a verified-authoritative bonus). When the projection's authored hub summary matches the generic "Index of pages on…" pattern, `HubSummarySynthesizer` overlays a Top-3 highlight at projection time and sets `summary_synthesized: true` (the page body is never modified). Both fields are computed at projection time — no author burden.

**Runbook page type is in.** Frontmatter accepting `type: runbook` plus a six-key `runbook:` block (`when_to_use`, `inputs`, `steps`, `pitfalls`, `related_tools`, `references`) — schema-validated by `FrontmatterRunbookValidator`, enforced at save time by `RunbookValidationPageFilter` (priority -1003, gated by `wikantik.runbook.enforcement.enabled`, default `true`). The `/for-agent` projection runs the same validator at read time so corpus drift is graceful — invalid runbooks land with `runbook: null` and `"runbook"` in `missing_fields` rather than poisoning the response. `references:` entries resolve to either canonical_ids (via the structural index) or page titles (via `PageManager.pageExists`); `related_tools:` entries match `/api|admin|knowledge-mcp|wikantik-admin-mcp|tools/*` or a bare snake_case tool name. `RunbookBlock` (in `wikantik-api`) carries snake_case Java field names so default Gson serialisation matches the wire form without a per-instance naming policy.

**Retrieval-quality CI is in.** `DefaultRetrievalQualityRunner` (in `wikantik-main` under `com.wikantik.knowledge.eval`) executes the curated `core-agent-queries` query set (16 questions seeded from the agent-cookbook runbooks, plus one cross-cluster query) through `BM25` and `HYBRID` (the retired `HYBRID_GRAPH` modes survive only so old `retrieval_runs` rows parse, and are skipped), computes per-query nDCG@5/@10 + Recall@20 + MRR, persists aggregates to `retrieval_runs`, and publishes `wikantik_retrieval_ndcg_at_5` / `_at_10` / `_recall_at_20` / `_mrr` gauges keyed by `{set,mode}`. Schedule activates when `wikantik.retrieval.cron.enabled=true` (default; default hour `wikantik.retrieval.cron.hour_utc=3`). Operators triage at `GET /admin/retrieval-quality?limit=N` and trigger ad-hoc runs via `POST /admin/retrieval-quality/run` with `{"query_set_id":"...","mode":"..."}`. The runner depends on narrow `Retriever` / `CanonicalIdResolver` functional seams so `RetrievalQualitySmokeTest` (the pre-merge gate) can drive it deterministically without a live search stack. Threshold tuning is deferred — `nDCG@5 >= 0.5` is the smoke gate.

**Tool-description examples are in.** Every MCP tool on `/wikantik-admin-mcp` and `/knowledge-mcp`, plus both OpenAPI tools on `/tools/*`, ships with at least one worked input/output example in its schema. On the MCP servers, examples land per-property on `inputSchema.properties.<name>` and as a top-level `examples` array on `outputSchema` (the SDK's `JsonSchema` record can't carry top-level extras; `outputSchema` is a free Map). On the OpenAPI tool server, examples use OpenAPI 3.1's `example` keyword on request/response content and on parameter objects.

### Hybrid Retrieval — [HybridRetrieval.md](../wikantik-pages/HybridRetrieval.md)

Implemented. BM25 + dense, fused with RRF, with fail-closed BM25 fallback. The Knowledge Graph-aware rerank step was **deleted in 2026-07**: a 2026-06-16 ceiling experiment measured no net ranking lift even with a Claude-quality KG, and the shipped dense-chunk bundle never invoked it at all. Evidence and verdict: `eval/kg-spike/A1-findings.md`. The `hybrid_graph` / `hybrid_graph_weighted` retrieval modes survive only as wire-compatible labels for historical `retrieval_runs` rows.

Dense backend is selectable via `wikantik.search.dense.backend = inmemory | pgvector | lucene-hnsw`.
**`lucene-hnsw` is the docker1 production default** — an in-process Lucene HNSW
ANN index (RAM `ByteBuffersDirectory`, rebuilt on boot, metadata read via
DocValues not stored fields) that replaced the brute-force `inmemory` scan
(~60% of search CPU). Knobs: `wikantik.search.dense.lucene.{m=16,ef_construction=64,ef_search=100}`.
`pgvector` (server-side HNSW on `content_chunk_embeddings.embedding`, V032)
is for split-DB topologies; `inmemory` (exact brute force) is the rollback.

**Performance & concurrency tuning** (the 2026-05-22 scaling campaign): the
per-request DB-connection tax and a chain of shared-lock hotspots — not CPU —
were the real ceiling under load. Removed via short-TTL caches (API-key verify,
user lookup) and hoisting shared JDK objects off the per-request
path (`Collator`, `TimeZone`, `SecureRandom`). The backpressure semaphore
(`WIKANTIK_MAX_INFLIGHT_REQUESTS`, default **390**) **must sit below Tomcat
`maxThreads`=400** or it can never fire. Operator reference:
[WikantikOperations.md § 1.5](../admin/WikantikOperations.md#15-performance--concurrency-tuning);
full diagnostic chain: [ScalingCharacterization.md § 14](ScalingCharacterization.md).
Diagnose concurrency stalls with thread dumps (`jcmd 1 Thread.print`) + host CPU
from Prometheus — high latency + moderate CPU means blocking, not compute.

### Cluster Declaration — [ClusterDeclarationDesign.md](../wikantik-pages/ClusterDeclarationDesign.md)

All seven phases shipped 2026-08-15 (2.4.0), recorded as
[ADR-0009](../adr/0009-cluster-taxonomy-is-frontmatter-projection-not-filesystem-hierarchy.md).
The hub page is the authoritative *declaration* of its cluster: a cluster exists iff
exactly one page carries `type: hub` plus a scalar `cluster: <path>`. No new
frontmatter fields — the pair the corpus already wrote became a declaration.
Directory-structured content storage was evaluated and **rejected**: a path in
frontmatter is data (validatable, re-projectable, multi-valued, revertable per page),
while a path in the filesystem would bind page identity, `page_slug_history`, `OLD/`,
`-att/`, URLs and wikilinks to one axis. Cluster nesting deeper than one level and any
filesystem-shaped corpus export are **permanently out of scope, not follow-ups**.

**Multi-membership is in.** `cluster:` is scalar-or-list on non-hub pages; the first
entry is **primary** and drives placement (breadcrumbs, JSON-LD
`articleSection`/`isPartOf`, sidebar, embedding prefix), so no tie-break field was
needed. Hubs stay scalar — a list-valued hub is a save-time 422 plus a
`MULTI_CLUSTER_HUB` drift conflict. `ClusterPath.memberships(raw)` in `wikantik-api`
is the single place scalar-vs-list is resolved, and `PageDescriptor.cluster()` is
re-derived from `clusters()` so the two cannot drift. Only three consumers genuinely
changed (a fourth, KG inclusion, went with the Knowledge Graph in 2026-11): projection (index under every membership, **de-dup the transitive lookup** or
a page naming both a parent and its own sub-cluster is counted twice), `rename_cluster`
(must rewrite list entries, never collapse a list to a scalar), and the ontology's
`dct:subject` (one per membership).

**Matching is segment-aware, never `startsWith`.** `ClusterPath` is the single
comparison point; a bare `startsWith` makes `machine-learning-ops` a false descendant
of `machine-learning`, silently merging two unrelated clusters. Membership is
transitive and resolved at query time, so re-parenting needs no reindex. Hub selection
ties break on lowest slug and the loser is reported (previously last-writer-wins over
unsorted `listFiles()` order, so `list_clusters` could name a different hub run to run
without ever reporting a conflict).

**Enforcement ships DARK.** The duplicate-declaration 422 in
`StructuralSpinePageFilter` is gated by
`wikantik.cluster_declaration.enforcement.enabled`, default **false**. Both corpora
verified clean in Phase 0, so the flip is safe — but enabling it against a corpus that
*does* contain duplicates makes the offending hub pages un-saveable. Check
`/admin/drift` first. Everything else is a WARNING feeding the burn-down:
`DUPLICATE_CLUSTER_DECLARATION`, `HEADLESS_CLUSTER`, `UNDECLARED_CLUSTER`,
`CLUSTERLESS_HUB`, `MULTI_CLUSTER_HUB`.

**Retired with it:** the `hubs:` frontmatter field (473 pages, 89 already
multi-membership, and absent from `FrontmatterSchema` entirely) and
`HubSyncFilter` are **deleted**; hub `hasPart` is now derived from real membership
with `related` retained only as a degraded-index fallback.

**Curation tooling.** `ClusterRenameService` behind
`POST /admin/clusters/rename?from=&to=[&confirm=true]` and the `rename_cluster` MCP
tool (registered on `/wikantik-admin-mcp`). **An unconfirmed call returns the plan — that is
success, not an error**: a bulk rewrite is exactly the operation whose blast radius a
curator should see first, and computing the plan writes nothing. A target another hub
already declares is refused (409 / MCP error naming the incumbent) *before* any write;
past that gate the sweep never aborts and reports failed pages by name. It rewrites
`cluster:` frontmatter only — no page names, `canonical_id`s or URLs move. The tool is
registered **unconditionally** (refusing at call time when the structural index is
absent) because `InstructionsRegistryDriftTest`, `McpInstructionsDriftIT` and
`McpProtocolIT.EXPECTED_TOOLS` require the advertised surface not to vary with wiring
— a new MCP tool must be added to `wikantik-mcp-instructions.txt` **and**
`McpProtocolIT.EXPECTED_TOOLS` or those three go red.

**Reader surface.** `ClusterStatus.jsx` in `PageMeta` renders four states, gated on
`page.permissions.edit` and **client-side only, never SSR** — a reader who cannot edit
sees exactly what they saw before, so the anonymous render path stays byte-identical,
SEO tuning is unconfounded, and edge caching is untouched. It reads `hub_declared`, not
the presence of `hub_slug`.

**Corpus divergence.** Phase 0b shipped `CorpusDivergenceCli` (`wikantik-extract-cli`),
which compares the repo corpus to a live wiki's `/api/structure/sitemap`. **Exit 2 =
refused because a snapshot was incomplete**; exit 1 = divergence under `--check`. First
prod run: 240 findings, 163 pages present only in prod. See the corpus warning in
[WikantikOperations.md](../admin/WikantikOperations.md#19-the-checkout-and-production-are-different-corpora)
before planning any corpus-wide change.

### Rendered Fences (Mermaid, PlantUML) — [spec](../superpowers/specs/2026-10-25-plantuml-fences-design.md)

Mermaid shipped 2.5.0 (2026-10-25) as a client-drawn fence. PlantUML is the first *server* kind, **shipped
2.5.1** (2026-10-26): `wikantik-plantuml` (shaded MIT build, Ditaa and all stdlib but C4 stripped, Smetana
layout, MIT/EPL notices in the jar, sandbox + `GRAPHVIZ_DOT` pointed nowhere + SVG scrub, bounded pool with
byte-capped cache, light/dark variants; `PlantUmlLicenseArchTest`), signed placeholders from wikantik-main resolved by
`ServerFenceResolver` at the outermost `textToHTML` (caches hold placeholders only; per-response count, byte and time
limits), `POST /api/fences/render` for editor previews, `bin/check-plantuml.sh` for the corpus, twelve
`wikantik.fences.plantuml.*` keys with kill switch `wikantik.fences.plantuml.enabled`.

### Collaborative Editing (MultiEdit) — [MultiEdit.MD](../MultiEdit.MD)

**Phases 0–3 are complete as of 2026-11-07 and gated (Phase 3 Task 14, which also ran the Phase 1 and 2 close-outs,
ruling P13); collaboration ships dark behind the default-off kill switch `wikantik.collab.enabled`. The flip waits on
the default-on checklist in MultiEdit.MD section 15** (admin-group soak with the metrics and audit reviewed, the
Cloudflare WAF/bot check, rate-limit sizing, a prod retention value, the per-group decision). Phase 3 added the
draft banner, the publish dialog with a server-rendered diff (`GET /api/collab/{page}/draft`), contributors per
published version (`page_version_contributor` by `canonical_id`; the running map in the snapshot, V067; publish claims bound to the saved version, V068; the deleted-page guard, V069) shown by display name in history,
offline-draft import, discard, Convert and publish, eight `collab.*` audit events, seven `wikantik_collab_*` meters,
draft retention, the admin drafts list and purge (`/admin/collab/drafts`, `AdminCollabResource`), `draft_active` on
the page and for-agent payloads, `loadtest/collab-load.js`, and a collab-mode Selenide pass (`bin/run-tests.sh
--collab`, in `--all`). Known residuals are listed in section 15; operator notes in WikantikOperations.md §1.11; user
guide `docs/user/CollaborativeEditing.md`. Phase 2 added presence
and remote carets, frontmatter/tag co-editing, external-writer merges, rename following and delete/recreate; see the
"Phase 2 outcome" and operator enablement notes in MultiEdit.MD section 15. `docs/MultiEdit.MD` is the design — its §0 review amendments are authoritative where they conflict with the body.
Phase 0 shipped nothing user-visible: the `ChangeSet`/`TextDiff` Java port pinned to `@codemirror/state` by a shared
corpus, collaboration ports + in-memory store + contract tests, a deterministic fuzz simulator with cross-language trace
replay, the atomic guarded page save (A2), async-capable `/api/*` filters (A7) and a dedicated `/api/collab/*`
rate-limit bucket (A8). Plans: [Phase 0](../superpowers/plans/2026-11-06-multiedit-phase0-foundations.md),
[Phase 1](../superpowers/plans/2026-11-06-multiedit-phase1-core-text.md),
[Phase 2](../superpowers/plans/2026-11-06-multiedit-phase2-presence-meta-external.md),
[Phase 3](../superpowers/plans/2026-11-07-multiedit-phase3-draft-ux-attribution.md).

### Work management — status — [design](../superpowers/specs/2026-11-15-work-management-design.md)

Phases 1 (core) and 2 (agents) are built and ship off by default (`wikantik.work.enabled=false`; the flag also gates `/work-mcp` and the claim sweeper).

- **Phase 1.** Module `wikantik-work` (schema `V074`, plus `V075` letting a comment edit replace its mention rows: `work_project`, `work_member`, `work_product`, `work_item`, `work_item_revision`, `work_event`, `work_comment`, `work_mention`, `work_link`), `WorkService` as the only door to the data, runtime wiring in `wikantik-main` (`com.wikantik.work.runtime`), REST under `/api/work/*`, and the `/work` UI (board, dates, activity, item and epic views, settings, products).
- **Phase 2.** Queues, registered agents, claims and the assignment log. Schema: `V076` (`work_queue`, `work_agent`, `work_agent_queue`, claim columns and `assignee_queue` on `work_item`, agent attribution columns, the `work` API-key scope), `V077` (`work_agent_key_history`), `V078` (`idx_work_event_log`). `WorkService.registry()` and `claims()` are the sub-facades; the key-only MCP endpoint `/work-mcp` is module `wikantik-work-mcp`; keys reach it through the `work` scope (`WorkApiKeyFilter` on `/api/work/*`, `WorkMcpActors` on `/work-mcp`; a key request has no principal and never opens a session); claims expire after `wikantik.work.claim.expiryMinutes` (default 240) via `WorkClaimSweeper` (every 60 s). UI: `/work/agents` (Admins: agents, queues, one-time key panels), claim chips and the claim panel, and the log at `/work/log` and `/work/:project/log`. Metrics `wikantik_work_claims_total{outcome}`, `wikantik_work_claims_active` and `wikantik_work_sweeper_alive` (0 = the claim sweeper failed to start or died; an ERROR is logged). (Agent identity was rebuilt in phase 3a, below.) `/work-mcp` serves one key per MCP session (`KeyOnlyMcpAccessFilter`); registry changes reach the admin audit (`WorkAudit`); a key-store outage answers 503, never 401/403. ITs in `wikantik-it-test-work`: `WorkAgentApiIT`, `WorkMcpIT`, `WorkKeySessionIT`, `WorkClaimExpiryIT`, `WorkBoardIT` (the browser flow); `WorkDisabledIT` runs in `wikantik-it-test-custom-jdbc`. Operator guide: section 1.15 of [WikantikOperations](../admin/WikantikOperations.md).
- **Phase 3a (agent identity).** Design `docs/superpowers/specs/2026-11-16-work-agent-identity-design.md`. Every agent has a **sponsor** (`work_agent.sponsor`, history in `work_agent_sponsor_history`): the person who registered or took it over. The sponsor is a ceiling looked up on every request (`WorkDirectory.person`; `WorkStanding` is the one resolver of roles and visible projects), never a source of access. Leads register agents (`AgentSponsorship`); takeover and release are `PUT`/`DELETE /api/work/agents/{id}/sponsor`. Agents authenticate with their own token (`wka_…`, hash in `work_agent_credential`; `AgentTokens`, `WorkCredentialStore`), verified by the work module through `AgentTokenAuth` (wikantik-main) from `WorkApiKeyFilter` and `KeyOnlyMcpAccessFilter`; no API key is, was or can become an agent (`V080` dropped `work_agent.api_key_id` and `work_agent_key_history`; `AgentKeyGuard` is gone). A credential request, key or token, never becomes a session (`AgentTokenAuth.isCredentialRequest`). Claims end when the sponsor's standing does: in the member or sponsor transaction (`JdbcWorkMembers`, `WorkClaimStore.setSponsorAndRelease`), else by `WorkClaimsService.sweepStanding` each sweeper cycle (`SponsorSweep`), reason `sponsor access removed`. Per-credential limit on `/api/work/*`: `wikantik.work.api.rateLimit.perKey` (default 20/s). Schema `V079`, `V080`. Tests to read first: `WorkStandingPostgresTest`, `WorkAgentRegistryPostgresTest`, `JdbcWorkClaimsSponsorPostgresTest`, `WorkSponsorStandingPostgresTest`, `WorkAgentApiIT`.
- **Small teams, part 1 (labels and type).** `V084`; plan `docs/superpowers/plans/2026-11-21-work-team-01-labels-and-type.md`.
- **Small teams, part 2 (sprints and estimates).** V085; plan `docs/superpowers/plans/2026-11-21-work-team-02-sprints-and-estimates.md`.
- **Small teams, part 3 (notifications: inbox, email, webhooks).** V086; plan `docs/superpowers/plans/2026-11-21-work-team-03-notifications.md`. The event log is the outbox; `WorkNotifyDispatcher` (thread `WorkDaemon`, `wikantik.work.notify.intervalSeconds`) fills the inbox and, when switched on, sends mail and webhooks. Facades `WorkService.features().notifications()` and `.webhooks()`; REST `/api/work/inbox*`, `/api/work/watch/{key}`, `/api/work/notify-prefs`, `/api/work/projects/{key}/webhooks`; gauges `wikantik_work_dispatcher_alive` and `wikantik_work_notifications_total{channel,outcome}`. Operator guide: section 1.17 of [WikantikOperations](../admin/WikantikOperations.md). IT: `WorkNotifyIT`.
- **Small teams, part 4 (find and saved filters).** V087 (`work_saved_filter`); plan `docs/superpowers/plans/2026-11-21-work-team-04-find-and-saved-filters.md`. `GET /api/work/items` without `project` finds across the caller's projects, `/api/work/filters` saves and shares filters, UI at `/work/find`. `find()` is on `WorkFeatures`; the visible-project set comes from `WorkStanding`. `FIND` is a reserved project key.
- **Small teams, part 7 (attachments).** V088 (`work_attachment`, `work_attachment_blob`); plan `docs/superpowers/plans/2026-11-21-work-team-07-attachments.md`. Files on items and comments, bytes in PostgreSQL, REST `/api/work/items/{key}/attachments` (multipart upload on `WorkItemResource`), `work-attachment:<id>` tokens rendered through `Context.VAR_LINK_TARGET_REWRITE`, paste and drop in the item text. `attachments()` is on `WorkFeatures`, the store on `store.notifyStores()`; `get_item` lists attachments. Limits `wikantik.work.attachments.*`. Built; `WorkAttachmentIT` covers it.
- **Small teams, part 5 (code-host integration).** V089 (`work_product_hook`, `work_codehost_identity`, `work_codehost_head`, `work_codehost_lifecycle` and code-host columns on `work_change`); plan `docs/superpowers/plans/2026-11-21-work-team-05-code-host-integration.md` (decisions P5-1 to P5-17, several revised 2026-11-22). Receive only: a signed GitHub or generic delivery to `/api/work/hooks/{product}/{github|generic}` fills in change records of items that target the product, and never moves an item. One pull request is one change; lifecycle is last-writer-wins by the host's own times, merged is terminal; unreviewed merges and disallowed direct commits are flagged for a lead to acknowledge (a late approval can clear an unacknowledged `unreviewed` flag). A wiki admin turns the hook on per product (`POST /api/work/products/{key}/hook`, secret shown once). Facade `WorkService.features().codeHost()`, stores on `store.notifyStores().codeHost()`. Keys `wikantik.work.codehost.enabled` (dark by default) and `wikantik.work.codehost.maxBodyBytes` (1 MiB); metric `wikantik_work_codehost_events_total{kind,outcome}`. Operator guide: section 1.19 of [WikantikOperations](../admin/WikantikOperations.md). Built; `WorkCodeHostIT` covers it.
- **Small teams, part 6 (flow and DORA figures).** V090 (`work_deployment.remediates_id`, three partial indexes; no table); plan `docs/superpowers/plans/2026-11-21-work-team-06-flow-and-dora-metrics.md`. Computed at read time, never stored (`WorkFlowNoStoreRuleTest`). `WorkService.features().flow()` (`WorkFlowService`); REST `GET /api/work/projects/{key}/flow` and `/dora`, and `GET /api/work/products/{key}/dora` (wiki admins) inside the existing project and product resources; a deployment request takes `remediates` (REST and `request_deployment`). UI: the project's Flow tab (`/work/<project>/flow`) and `/work/products/<key>/dora`. Lead time starts no earlier than 30 days before a change was opened. User guide: `docs/user/WorkManagement.md` section 11.
- **Small teams, part 8 (intake and the reporter role).** V091 (role CHECK accepts `reporter`, a CHECK that an agent row is only `viewer` or `member`, a partial index on reporter rows); plan `docs/superpowers/plans/2026-11-21-work-team-08-intake.md`. A person who is not a project member may hold `reporter` standing, file an item through `/work/submit` (REST `POST /api/work/intake/items`; `GET /api/work/intake/projects`, `GET /api/work/intake/items[/{key}]`, `POST /api/work/intake/items/{key}/comments`) and follow only the items they filed: the reduced view, the whole discussion, their own attachments, and notices for status changes and comments. `WorkService.features().intake()` is the only facade that answers a reporter; every other route answers them as a stranger. `ReporterEvents` is the one allow-list and reshaping, `outsideReporters` marks cards and items filed from outside (`reportedFromOutside`), `SUBMIT` is a reserved key, and `GET /api/work/me` lists `reportable` projects. `WorkIntakeIT` drives every route family as a reporter. With this part all eight parts of the small-team plan (`docs/superpowers/plans/2026-11-21-work-team-features.md`) are built.
- **Hardening pass (#157).** V092 (`work_notify_skipped`, notification retention), V094 (find and DORA indexes), V095 (blank-principal CHECK, intake index); there is no V093. V096 adds the `requested` notice reason (leads hear of a reporter's request). Poison-event skip, host-asserted push attribution, hook early refusals, reopened cycle time, DORA `excluded`, streamed downloads, reporter upload share and daily filing cap. Rules in `wikantik-work/CLAUDE.md`; operator notes in WikantikOperations sections 1.17 to 1.22.
- **Not built.** Phase 3 (changes and autonomy) and phase 4 (deployments and incidents) are designed; the policy columns exist but drive nothing yet.

Rules: `wikantik-work/CLAUDE.md` and `wikantik-work-mcp/CLAUDE.md`.

### Other subsystems

- **[PageGraphVsKnowledgeGraph.md](../wikantik-pages/PageGraphVsKnowledgeGraph.md)** — Historical explainer contrasting the Page Graph with the Knowledge Graph, which was removed 2026-11; only the Page Graph remains.
- **[RetrievalExperimentHarness.md](../wikantik-pages/RetrievalExperimentHarness.md)** — Implemented but not yet scheduled; targeted by `AgentGradeContentDesign.md` for CI integration.
- **[IndexingSupport.md](../admin/IndexingSupport.md)** — Implemented. Raw content + change feed + sitemap for RAG ingestion and SEO.
- **KG inclusion policy** — removed 2026-11 with the Knowledge Graph; `kg_include:` is now inert frontmatter.
- **Derived agent hints** — Derived `agent_hints` projection field (no author burden), hub summary overlay, `read_pages` batch MCP tool, `/admin/agent-grade-audit` weak-signal report. Implemented 2026-05-10.
- **Content Intelligence (`wikantik-insights`)** — The measured content feedback loop, and the reference implementation of the Simple Agility feedback-loop pattern. jakemon ships search-visibility facts and its five detectors' opportunities into `POST /admin/insights/ingest`; Wikantik stores them (`search_visibility_snapshot` V050, `imported_opportunity` V056, `expected_ctr_curve` V057), runs its own native opportunity rules over them, tracks what changed (`content_change_log` V052, calibration V055) and measures the effect of each change, with per-opportunity snooze/seen state (V053/V054). Read surfaces: `/admin/insights/{acquisition,backlog,ingest}` and the `list_content_opportunities` + `snooze_opportunity` admin-MCP tools — both of which report `ctrCurveSource` (`imported:<as_of>` vs `builtin`) so a shipment going quiet is visible rather than merely inferable. Kill switch `wikantik.insights.enabled`; tuning under `wikantik.insights.*`. Note the deliberate split of ownership: these are *functional inputs* to Wikantik's own behavior, so they are product tables and must not be "consolidated" into the observability plane. Design: `docs/superpowers/specs/2026-08-16-content-intelligence-design.md`. Agent-facing guidance: [docs/agents/content-feedback-loop.md](../agents/content-feedback-loop.md).
- **Connector framework + admin UI** — Seven external-source connectors (filesystem, web crawler, sitemap, RSS/Atom, Google Drive OAuth2, GitHub, Confluence) syncing into derived pages, with admin-managed configs (`connector_configs`, hot-applied registry rebuild — no restart), per-connector sync scheduling, encrypted credential storage, and a full `/admin/connectors` UI (list/detail, guided add wizard, dry-run test, provenance marking on reader surfaces). Six types are admin-creatable (`ConnectorConfigCodec.UI_TYPES`); `filesystem` is properties-defined only by design (D9) because it reads arbitrary server-local paths. `SyncOrchestrator`'s contract that `poll()` never throws is load-bearing. `wikantik.connectors.enabled` is a kill switch defaulting **true**. Design docs: `docs/superpowers/specs/2026-07-11-connector-framework-phase{1,2-runtime}-design.md`, `2026-07-11-{rss-atom-feed,sitemap,web-crawler}-connector-design.md`, `2026-07-11-connector-credential-encryption-design.md`, `2026-07-12-google-drive-connector-design.md`, `2026-07-14-github-confluence-connectors-design.md`, `2026-07-15-connector-admin-ui-design.md`. Operator/user-facing guide: [Connectors.md](../admin/Connectors.md).

## Agent-facing surface summary

| Endpoint | Module | Protocol | Tools | Auth |
|----------|--------|----------|-------|------|
| `/wikantik-admin-mcp` | wikantik-admin-mcp | MCP (Streamable HTTP) | 30 write/analytics tools: page authoring + inspection, admin-bypass reads, orphan listing, `list_retrieval_queries`, `rename_cluster`, `list_reader_engagement`, Content Intelligence `list_content_opportunities`/`snooze_opportunity`, reader comment inbox `list_comment_threads`/`respond_to_comment_thread`, Featured curation `get_featured_curation`/`set_featured_curation` | `McpAccessFilter` (`mcp_admin`) |
| `/knowledge-mcp` | wikantik-knowledge | MCP (Streamable HTTP) | 17 tools when fully wired: 16 read-only plus `file_agent_report`, the endpoint's one write (field reports, SA-22) (see the module entry); `get_page_for_agent` carries `draft_active` | `McpAccessFilter` (`mcp_read`) |
| `/tools/*` | wikantik-tools | OpenAPI 3.1 | 2 tools (`search_wiki`, `get_page`) | API key |
| `/scim/v2/*` | wikantik-scim | SCIM 2.0 | `Users` (CRUD, PATCH active, soft-delete) + `Groups` (CRUD, membership PATCH, hard delete) + discovery | `ScimAccessFilter` (bearer `wikantik.scim.token`) |
| `/work-mcp` | wikantik-work-mcp | MCP (Streamable HTTP) | 16 tools for agents working the claim loop, recording changes and requesting deployments (list: `McpAgents.md`; derive the count from `WorkMcpInitializer.assembleTools`); 404 unless `wikantik.work.enabled` | API key only, scope `work` (or `all`); ignores `mcp.access.allowUnrestricted` and CIDRs |
| `/api/work/*` | wikantik-rest | REST/JSON | Work management: projects, members, products, items, comments, links, board, events, revisions, activity (`item=` narrows it), `me`, queues, agents and their project membership, `claimable`, claim / release / hand-off, the assignment log (`/api/work/log`), labels (`projects/{key}/labels`), type and label filters, sprints (`projects/{key}/sprints`, `projects/{key}/velocity`, `sprints/*`, `items/{key}/points`, the `sprint=` filter); 404 unless `wikantik.work.enabled` and the service wired. People are display names both ways (a login reaches only an Admin; `mine`/`self` flags mark the caller); archived projects read but refuse writes with 409 `reason: archived` (stale versions: `reason: stale` + `current`); comments come with server-rendered `bodyHtml` | Session, or a `work`-scoped (or `all`) bearer key; project membership (non-members get 404, Admins see all); queues and agents are managed by Admins only; `POST`/`DELETE /api/work/products/{key}/hook` (Admins) turns a product's code-host hook on or off |
| `/api/work/hooks/{product}/{github\|generic}` | wikantik-rest | REST/JSON (inbound webhook, POST only) | Code-host deliveries (pushes, pull requests, reviews) that fill in change records; 204 accepted, 413 over `wikantik.work.codehost.maxBodyBytes`, 415 for a verified form-encoded body, 503 when work is unavailable, one identical 404 for everything else; 404 unless `wikantik.work.enabled` and `wikantik.work.codehost.enabled` | None: no session, key or Origin. HMAC-SHA256 of the body with the product's hook secret (`X-Hub-Signature-256` for `github`, `X-Wikantik-Signature` for `generic`) |
| `/api/*` | wikantik-rest | REST/JSON | 49 servlets (67 url-patterns) in `web.xml` — pages, public Featured selection `GET /api/featured`, search, mentions, previews/embeds, Obsidian import/export, fence render, ingest, collab (dark behind `wikantik.collab.enabled`); full list in ProjectReference | `RestServletBase.checkPagePermission()` (ACL + policy grants) |
| `/admin/*` | wikantik-rest | REST/JSON | 32 servlets (39 url-patterns) — embeddings, Featured curation `/admin/featured`, collab drafts, audit, ontology, drift, derived, SEO content-date backfill, cluster rename, connectors, insights; full list in ProjectReference | `AdminAuthFilter` (`AllPermission`) |
| `/wiki/{slug}?format=md\|json` | wikantik-rest | HTTP | Raw content for RAG ingestion / crawlers | Public — view ACL **enforced** (WikiPageFormatFilter gates on the caller's session; 404 hides restricted pages) |
| `/api/changes?since=…` | wikantik-rest | REST/JSON | Incremental change feed for sync pipelines | Public |
| `/api/bundle?q=…` | wikantik-rest | REST/JSON | RAG-as-a-Service **context bundle** — ranked, de-duplicated, version-pinned-cited sections (NO answer synthesis); dense-chunk source by default. Mirrors the `assemble_bundle` MCP tool | `RestServletBase` (view ACL via the candidate retrieval) |
| `/api/briefing?pins=…&clusters=…&prompt=…&format=md\|json` | wikantik-rest | REST/JSON + markdown | Session-start context briefing (members → cited → elsewhere); `briefing_log` telemetry. Mirrors `get_briefing` | `RestServletBase` (view ACL, as `/api/bundle`) |
| `/sparql`, `/id/{type}/{id}`, `/export/*.ttl\|.nt` | wikantik-rest | RDF (SPARQL/JSON-LD/Turtle/N-Triples) | Public read-only ontology: SPARQL query, per-resource dereferencing, full dumps | Public, read-only, permissive CORS — **public/restricted ACL split** (only anonymously-viewable pages are materialized, so restricted content cannot be queried) |

## Detail moved from CLAUDE.md (2026-11-10)

Full text of the module and surface entries CLAUDE.md now summarises.

- **wikantik-jdbc**: **The one way to touch the database.** `com.wikantik.jdbc.Jdbc` (final, composition) is the only data-access primitive — `query/queryOne/update/insertReturningKey/batch/forEachRow/execute/ping/withConnection/inTransaction`; `inTransaction` rolls back on *any* `Throwable` and restores the prior auto-commit state only after commit/rollback (JDBC commits an open transaction when auto-commit is re-enabled — the 2.4.19 defect class). `JdbcSupport` is the `extends` convenience over it. Depends on JDBC + `log4j-api` only, so `wikantik-insights`/`wikantik-connectors` use it without `wikantik-main`. **Enforced**: `wikantik-war` `JdbcAccessArchTest` (J-1) forbids `DataSource.getConnection`/`DriverManager.getConnection`/`Connection.{prepareStatement,createStatement,setAutoCommit,commit,rollback}` outside `com.wikantik.jdbc..` (sole carve-out: `JDBCPlugin`). Its **test-jar** ships `com.wikantik.jdbc.testing.{PostgresTestDb,@RequiresPostgres,FaultInjectingDataSource,MigrationApplier}` — `PostgresTestDb` is a per-JVM pgvector container with **all of `bin/db/migrations/` applied** (+ `postgresql-test-seed.sql` when on the classpath); there is no H2 schema anywhere (`TestSchemaSingleSourceTest` forbids hand-written `CREATE TABLE` in tests). **Adding a repository:** hold a `Jdbc`, write the migration first, test against `PostgresTestDb`; a multi-statement write gets a `FaultInjectingDataSource` rollback test. ADR-0010.
- **wikantik-ingest**: Pure document-extraction layer for **derived pages** (Phase 2) — `com.wikantik.ingest.{SourceExtractor, TikaSourceExtractor, ExtractionResult}`. Apache Tika 3.3.2 (`tika-core` + `tika-parsers-standard-package`) + flexmark-html2md (XHTML→markdown). Depends only on Tika + flexmark — isolates the heavy PDFBox/POI deps from wikantik-main (which depends on it). The wiki-coupled ingestion/reflow lives in `com.wikantik.derived.*` (wikantik-main): a page is *derived* iff its frontmatter has `derived_from` (the retained source attachment); body is machine-owned/regenerable (ADR-0004), reflow re-extracts preserving body-independent curation. Surfaces: `POST /api/ingest` (multipart, `createPages`-gated), `/admin/derived/{reflow,status}`. Config `wikantik.citations.enabled` is unrelated; ingestion is always on. Design: `docs/superpowers/specs/2026-06-14-derived-pages-design.md`.
- **wikantik-plantuml**: Server-side PlantUML drawing for ` ```plantuml ` fences — the heavy, licence-sensitive dependency isolated here, as `wikantik-ingest` isolates Tika. PlantUML MIT build, **shaded**, **Ditaa stripped** (LGPL) and the stdlib stripped to C4, Smetana layout (EPL-1.0); the shaded jar carries `META-INF/LICENSE-plantuml.txt` (MIT), `META-INF/NOTICE-plantuml.txt` (Smetana EPL statement + where its source is) and its own `META-INF/NOTICE`. `PlantUmlLicenseArchTest` (wikantik-war) guards all of it. Diagrams run sandboxed (`@startuml`, plus `@startsalt`/`@startnwdiag`; `!include` only `<C4/…>`; no images; literal `{{ }}` sub-diagrams refused only as a first line of defence — the preprocessor can still build one, so the real containment is that Graphviz never runs, nested images are scrubbed and rendering is time-bounded; `GRAPHVIZ_DOT` points at a non-existent path, so `dot` never runs; 64 KB cap) on a bounded pool, and the SVG is **scrubbed** before it leaves the module (light + dark variants). Heap is bounded by a byte-capped outcome cache and a per-response `pageMaxBytes`. `plantuml-mit` is a **test-scope** dependency of wikantik-main and wikantik-rest only (so a reactor `mvn test` below `package` works); it must never become compile scope. Config `wikantik.fences.plantuml.*` (12 keys; kill switch `wikantik.fences.plantuml.enabled`).
- **wikantik-ontology**: RDF/OWL ontology layer (Apache Jena) — the `wikantik:` T-Box (`wikantik.ttl`: `Page` + 5 content classes, SKOS concept scheme — the KG entity classes, the 21 KG predicates and the SHACL edge shapes were removed 2026-11); Postgres→RDF projectors (Page/Concept) and a TDB2-backed `OntologyModelManager` with RDFS `subClassOf` inference. Depends only on `wikantik-api` + Jena. Runtime wiring (`OntologyRebuildCoordinator`, `/admin/ontology/rebuild`, startup-if-empty) lives in `wikantik-main` (`com.wikantik.ontology.runtime`). **Event-incremental sync:** `OntologyEventListener` re-projects a page's graph (+ its concept graphs) on save/rename and removes it on a true delete (rename-vs-delete disambiguated via `canonical_id` liveness); the nightly `OntologyRebuildScheduler` is the reconciliation backstop (a full rebuild also prunes any graph it did not write). **Public read surface** (wikantik-rest, `PublicRdfServletBase`): `/sparql` (read-only SELECT/ASK/CONSTRUCT, UPDATE rejected, result cap + timeout), `/id/{page|concept}/{id}` (JSON-LD/Turtle dereferencing), `/export/{ontology.ttl,graph.nt}` (dumps) — all public + permissive-CORS, behind a **public/restricted ACL split**: `PublicProjectionFilter` + a request-free guest-session view check (`WikiSession.guestSession` + `PermissionFilter`) keep restricted pages out of the materialized dataset entirely. Config: `wikantik.ontology.enabled` (default true), `wikantik.ontology.tdb2.dir` (default `${wikantik.workDir}/ontology-tdb2`), `wikantik.ontology.rebuild.interval.hours` (default 24, 0=disabled), `wikantik.ontology.incremental.coalesce.ms` (default 500). **SEO↔ontology (Phase 6):** `SemanticHeadRenderer` re-sources the page JSON-LD schema.org `@type` from `NodeTypeMapping.schemaOrgType` (hub→CollectionPage, article→Article, runbook→HowTo, design→TechArticle, else Article — upgrade-only, never downgrades) and adds a `sameAs` to the page's `/id/page/{canonical_id}` ontology IRI; `SemanticHeadOntologyAgreementTest` asserts the rendered `@type` is among the ontology's inferred schema.org types for the page (the two faces of one model can't silently drift). It deliberately does **not** re-source the whole JSON-LD from the runtime graph (would drop SEO-only shapes — BreadcrumbList/SearchAction/hasPart — and couple a pure SSR function to TDB2). Design: `docs/superpowers/specs/2026-06-08-wiki-ontology-design.md`.
- **wikantik-connectors**: External-source connector runtime — seven connector types (filesystem, web crawler, sitemap, RSS/Atom feed, Google Drive OAuth2, GitHub, Confluence), **six of which are admin-creatable** (`ConnectorConfigCodec.UI_TYPES` = webcrawler/sitemap/feed/gdrive/github/confluence; `filesystem` is deliberately excluded — D9 — because it reads arbitrary host paths, so it stays properties-defined and `validate()` rejects it as an unknown type) syncing into derived pages via `SyncOrchestrator` (hash-dedup, tombstones, cursor-resume; `poll()` never throws is load-bearing). **Admin-managed configs (P2.4, 2026-07-15):** connector definitions live in `connector_configs` (V048), validated by `ConnectorConfigCodec`, hot-applied by `ConnectorConfigService` (wikantik-main `com.wikantik.derived`) via registry rebuild-and-swap — no restart. Per-run history in `connector_sync_run` (V049, purged on connector delete); per-connector sync intervals via a due-tick scheduler; `wikantik.connectors.enabled` is a **kill switch defaulting true**. Secrets (github `token`, confluence `api_token`, gdrive `client_secret`+`refresh_token`) live only in the encrypted `connector_credentials` store (V047). Properties-defined connectors still wire at startup (read-only in UI, one-click import to DB). Admin UI: `/admin/connectors` list + detail (Overview/Settings/Authorization/Pages tabs, gated delete) + guided AddConnectorWizard (type picker → source → authorize walkthrough → dry-run test → review). Derived pages are reader-marked: provenance banner (PageView) + ↯ badges (search results, sidebar) from `derived_connector`/`derived_source_url` frontmatter; per-connector content defaults (cluster/tags/name-prefix) apply at page creation only, never clobbering curation. Design: `docs/superpowers/specs/2026-07-15-connector-admin-ui-design.md`.
| `/api/*` | wikantik-rest | REST/JSON | 49 distinct servlets (67 url-patterns, counted from `web.xml`; the `/api/health*` and `/api/recent-articles` servlets of other modules are not counted) registered in `web.xml` (incl. `GET /api/featured?max=N` = the public Featured pages selection behind `[{FeaturedPages}]` (ETag, `Cache-Control: public, no-cache`), `GET /api/page-templates` = type-aware new-page templates, `POST /api/mentions/scan` = unlinked-mention scan for the editor rail, `GET /api/pages/{name}/preview` = link-preview card (sub-path of `PageResource`), `POST /api/import/obsidian/{plan,apply}` + `GET /api/import/obsidian/jobs/{id|current}` = Obsidian vault import (plan-hash-confirmed, async in-memory job), `createPages`-gated, `GET /api/pages/{name}/embed` = rendered `![[ ]]` embed body (sub-path of `PageResource`, view-gated), `GET /api/pages?names=` also accepts `resolve=true` (native-wikilink target resolution), `POST /api/fences/render` = server-fence (PlantUML) editor preview, authenticated, `POST /api/ingest` = derived-page document upload, `createPages`-gated, `GET /api/export` = Obsidian vault zip, `export`-gated, and `/api/collab/{page}/{join,updates,draft,publish,discard,leave}` = MultiEdit collaborative editing, authenticated, async long-poll on `GET updates`, `GET draft` = the publish dialog's server-rendered diff + contributors, dark behind `wikantik.collab.enabled`) | `RestServletBase.checkPagePermission()` (ACL + policy grants) |
| `/admin/*` | wikantik-rest | REST/JSON | 32 distinct servlets (39 url-patterns, counted from `web.xml`) registered in `web.xml` (incl. `/admin/featured`: GET/PUT the Featured curation config + current selection (audited), `/admin/embeddings/*`: dense-index status + frontmatter backfill, `/admin/collab/drafts`: the collaborative-drafts list + purge, the tamper-evident `/admin/audit*` log, `/admin/ontology/*`: rebuild + status, `/admin/drift/*`: the drift burn-down dashboard + `/admin/drift/citations` bidirectional stale-citation views, `/admin/derived/*`: derived-page reflow + staleness status, `/admin/seo/content-dates/{backfill,status}`: one-time admin-triggered backfill of the per-page content-changed date from version history (202 + background run, 409 if running, resumable unless `force=true`, 503 without a datasource), `/admin/clusters/rename`: bulk cluster-path rewrite (plan-by-default, `confirm=true` applies), `/admin/connectors/*`: full connector CRUD + import + dry-run test + sync + runs/pages, with `/admin/connector-credentials/*` secret injection and `/admin/connector-oauth/gdrive/*` consent flow, and `/admin/insights/{acquisition,backlog,ingest,readers}`: the Content Intelligence search-visibility + opportunity-backlog + reader-engagement surfaces) | `AdminAuthFilter` (`AllPermission`) |
| Docker (+ compose) | any recent | Required by the **IT phase** of `bin/run-tests.sh`: per-module pgvector containers *and* the shared CPU-ollama embedder (`docker/docker-compose.embeddings.yml`, port 11435). Also used by `bin/deploy-local.sh` for a dev embedder on 11434. **First run on a machine pulls the ~600 MB `qwen3-embedding:0.6b` model** — a multi-minute download, not a hang, cached afterwards. The model volume is **per-instance** (compose prefixes it by project: `wikantik-embed-dev_ollama-models` / `wikantik-embed-test_ollama-models`), so a cold machine pays that download once for dev and once for the test suite — deliberate, so two daemons never share one blob store. `WIKANTIK_LOCAL_EMBEDDINGS=false` opts `deploy-local.sh` out; the IT phase does not opt out. |
- **wikantik-cache-memcached**: Distributed cache adapter for Memcached. **Opt-in, not wired into the WAR** — to use it, override the `com.wikantik.cache.CachingManager` mapping in `classmappings.xml`, put this jar on the container classpath, and set `wikantik.cache.memcached.servers`. Retained deliberately for multi-node deployments; the default single-node path is EhCache (`wikantik-cache`).
- **wikantik-admin-mcp**: Admin MCP server at `/wikantik-admin-mcp` — 30 tools — page authoring/inspection plus the attachment set `upload_attachment`/`list_attachments`/`rename_attachment`/`delete_attachment` (SA-31), plus `list_agent_reports` (agent field reports, SA-22), plus `list_reader_engagement` (per-page reader analytics read-back), plus `list_retrieval_queries` (real-traffic query-log read), plus `rename_cluster` (bulk cluster-path rewrite across every member; plan-by-default, applies on `confirm=true`), plus the Content Intelligence pair `list_content_opportunities` + `snooze_opportunity` (the ranked opportunity backlog and its decline path), plus the reader comment inbox pair `list_comment_threads` + `respond_to_comment_thread` (agents reply, resolve or dismiss threads the commenter opened to agents), plus the Featured curation pair `get_featured_curation` + `set_featured_curation` (the `[{FeaturedPages}]` list's config). Reconciled 2026-11-15. See `com.wikantik.mcp.McpServerInitializer`.
- **wikantik-knowledge**: Knowledge MCP server at `/knowledge-mcp` — 17 tools when fully wired: 16 read-only plus `file_agent_report`, the endpoint's one write (field reports, SA-22) (hybrid retrieval, structural-spine navigation, 1-hop Page Graph neighbors via `get_page_neighbors`, agent-grade page projection, batched markdown reads via `read_pages`, plus **`get_ontology`** (formal T-Box), **`sparql_query`** (read-only SPARQL over the ontology), **`list_stale_citations`** (Phase 3 stale-citation curation), and **`get_briefing`** (session-start context briefing — assembled + budgeted + rendered markdown for coding-agent injection, tiered members → cited → elsewhere by Page Graph citations, ADR-0011)) plus the ontology-aware query expansion in the hybrid retriever (flag `wikantik.search.ontologyExpansion.enabled`, default off). See `com.wikantik.knowledge.mcp.KnowledgeMcpInitializer`.
- **wikantik-insights** (pom name "Wikantik Content Intelligence"): Search-visibility fact store, content-opportunity rules, and effect measurement (`com.wikantik.insights.*` — `InsightsStore`/`JdbcInsightsStore`, `OpportunityEngine`, `EffectEvaluator`, `ExpectedCtrCurve`, `Backlog`). Deliberately depends on neither `wikantik-api` nor `wikantik-main` — the rule engine is a pure function of (rows, page facts, config), unit-testable without a wiki engine; page state arrives through a `PageFacts` port implemented by an adapter in `wikantik-main`. Admin surfaces: `/admin/insights/acquisition`, `/admin/insights/backlog`, `/admin/insights/ingest`. The reference implementation of the Simple Agility feedback-loop pattern (see the Simple Agility section above).
| `/knowledge-mcp` | wikantik-knowledge | MCP (Streamable HTTP) | 17 tools when fully wired: 16 read-only plus `file_agent_report`, the endpoint's one write (field reports, SA-22): `assemble_bundle` (RAG bundle), `retrieve_context`, `get_briefing`, structural spine incl. `get_page_neighbors`, `get_page_for_agent` (carries `draft_active`: page is being co-edited or its collab draft has unpublished changes), `read_pages`, `get_ontology`/`sparql_query`, `list_stale_citations` | `McpAccessFilter` (`mcp_read`) |
| `/api/briefing?pins=…&clusters=…&prompt=…&format=md\|json` | wikantik-rest | REST/JSON + markdown | Session-start **context briefing** for coding agents — budgeted, deduped, injection-ready markdown (or structured JSON) assembled from pins/clusters/prompt, with tiered project scope (members → cited → elsewhere), a per-page section cap and unknown-argument warnings; `briefing_log` telemetry. Mirrors the `get_briefing` MCP tool | `RestServletBase` (view ACL via the candidate retrieval, same posture as `/api/bundle`) |
- **Rendered fences**: fenced blocks that render as something other than code (today ` ```mermaid ` and ` ```plantuml `; the `example` modifier keeps either as code) live in `com.wikantik.markdown.extensions.fences`, validated server-side and in the frontend against one shared fixture (`wikantik-frontend/src/utils/__fixtures__/renderedFences.json`); unsafe sources are refused and shown as source plus reason. To add a renderer, see the `RenderedFenceRenderer` Javadoc. **Two kinds:** Mermaid is a *client* kind (drawn in the browser); PlantUML is a *server* kind — render time emits a signed placeholder (`data-fence-drawing`), and `ServerFenceResolver` splices the sandboxed, scrubbed SVG in **once, at the outermost `textToHTML`**, so render caches hold placeholders only (never drawings). `POST /api/fences/render` serves editor previews; `bin/check-plantuml.sh` is the corpus checker (same contract as `check-mermaid.mjs`); `[[/wiki/Page]]` links in a diagram count as page references. Kill switch: `wikantik.fences.plantuml.enabled`.
- MCP API-key scopes are rank-based (`ApiKeyService.Scope`): `mcp_read` (rank 1, read-only, confined to `/knowledge-mcp`) and `mcp_admin` (rank 3, full admin `/wikantik-admin-mcp` surface) — `mcp_read ⊂ mcp_admin`. Split in 2.4.18 so a leaked "read-only knowledge agent" token is no longer also a content-write credential. `mcp_admin` was called `mcp` until 2.4.54: `"mcp"` stays accepted as an alias (mint requests and stored rows — V061 keeps it in the CHECK, rows are not rewritten), and every use of a legacy key is WARNed by `LegacyScopeUseLog` (key id/label/principal/IP/User-Agent, throttled hourly per key+IP) so harnesses can be found and re-keyed. Admin MCP keys stay fully privileged by decision (#62, an intermediate `mcp_content` tier, closed won't-fix). `mcp_admin`, legacy `mcp` and `all` bearer keys are also accepted on `/api/attachments/*` (`AttachmentApiKeyFilter`) with admin-MCP authority: they skip the page ACL, may upload only to existing pages, and never touch system pages; narrower scopes get 403, bad keys 401, and the attachment is attributed to the key's owner.
- Public identity is the **display name** (`users.full_name`: required, unique, rules in `ProfileNameRules`); login names (emails under Google SSO) are visible only to their owner and to admin surfaces — every other surface resolves stored logins through `PublicIdentity`, authorship is stored as the login (`AuthorKeys`), and `[{ALLOW …}]` directives are stripped for callers without `edit` and at index time through the one wikantik-main facade `com.wikantik.auth.acl.AclDirectiveText` (it removes whatever `DefaultAclManager` enforces, then runs the conservative wikantik-util `AclDirectives` pass) — never call `AclDirectives` directly for a reader-facing surface.
- SSO identity binding keys on `wikantik.sso.identityClaim` (default `sub`); set to `preferred_username` to trust a mutable claim. SSO never adopts a pre-existing non-SSO-linked local account of the same name (auto-provisioned profiles carry an `sso.subject` marker; a name collision without a matching marker fails closed). Multi-valued IdP claims are normalised to their first scalar; the SAML HTTP-POST `/sso/callback` is exempt from the CSRF synchronizer-token filter (the IdP-signed assertion is its own CSRF defense), and a successful SSO login rotates the HTTP session (fixation defense). SSO failures redirect to the `/login` SPA route with an `?error=` code surfaced by `LoginPage` — `/login` is dual-registered (web.xml + `SpaRoutingFilter.SPA_EXACT`).
- **`ini/wikantik.properties` is the complete reference.** Every `wikantik.*` key production code reads is declared there, uncommented, with its explicit default, a description and a `Type:` line (`mcp.*` keys: `wikantik-mcp.properties`; `tools.*` keys: `wikantik-tools.properties`). `ConfigSurfaceDriftTest` (wikantik-war) fails the build on a key read but not declared (MISSING), declared but not read (UNREFERENCED), commented out (COMMENTED_OUT), declared twice (DUPLICATE), missing a `# [Section]` marker (NO_SECTION), undescribed (NO_DESCRIPTION), untyped (NO_TYPE), an unrecognized `Type:` (BAD_TYPE), a value that doesn't parse for its type (BAD_VALUE), blank without `Blank means:` (BLANK_NO_MEANING), a secret with a value (SECRET_HAS_VALUE), a file default that differs from the code literal (DEFAULT_MISMATCH), or an allow-listed key no longer found in source (STALE_NOT_CONFIG). Spec: `docs/superpowers/specs/2026-09-05-configuration-surface-design.md`.
- **[StructuralSpineDesign.md](../wikantik-pages/StructuralSpineDesign.md)** — machine-queryable structural index (a **Page Graph** sub-area). Load-bearing gotchas: `Main` is an ordinary, Admin-only page (`wikantik.systemPages.adminEditOnly`), not generated; save-time `canonical_id` enforcement is **on** (`StructuralSpinePageFilter`). All four phases shipped.
- **[HybridRetrieval.md](../wikantik-pages/HybridRetrieval.md)** — BM25 + dense (RRF), fail-closed BM25 fallback; backend `wikantik.search.dense.backend = inmemory | pgvector | lucene-hnsw` (**docker1: `lucene-hnsw`**). Recall levers that worked (`eval/bundle-corpus/baseline-notes.md`, section recall@12 0.60→0.74): the `ContentChunker` heading-boundary fix (+ `wikantik.chunker.fragment_floor_tokens`=24, `overlap_tokens`=40) and contextual document embeddings (`EmbeddingTextBuilder.forDocument` prefixes `Page | Cluster | Section` + summary). **Wikantik never calls a chat model** — `wikantik.genai.mode` is `full|none` (`embeddings-only` is a legacy alias for `full`); embeddings are the only inference. **Measured dead, don't retry:** LLM listwise reranker and query decomposition (both removed 2026-11, 2.5.15), HyDE, doc2query, KG graph rerank (`eval/kg-spike/A1-findings.md`; `hybrid_graph*` survive only as wire labels). **Op gotcha:** only `pgvector` reads through to the DB (`EmbeddingIndexService.UPSERT_SQL` dual-writes the `embedding vector(1024)` column). `inmemory`/`lucene-hnsw` keep their own index: page saves update it incrementally (`upsertChunks`), but a bulk bootstrap reloads it only on **success** (`BootstrapEmbeddingIndexer` → `invokePostRun()`), so a FAILED run leaves dense stale and hybrid silently BM25-only — tell: bundle coverage `topSimilarity: -1.0`, `confidence: unknown`.
  - Compare clusters only via `ClusterPath` (segment-aware) — **never `startsWith`**. `ClusterPath.memberships(raw)` is the single scalar-vs-list resolver: non-hub pages may list several clusters (a list-valued hub is an ERROR + `MULTI_CLUSTER_HUB` drift); `PageDescriptor.cluster()` is the primary, `clusters()` all of them. Placement (breadcrumbs, embedding prefix, sidebar, sitemap) is singular, membership plural.
- **[2026-06-13-rag-as-a-service-and-knowledge-base-design.md](../superpowers/specs/2026-06-13-rag-as-a-service-and-knowledge-base-design.md)** — the wiki assembles a ranked, de-duplicated, version-pinned-**cited** context bundle, NEVER a synthesized answer (ADR-0001). Types `com.wikantik.api.bundle.*`; logic `com.wikantik.knowledge.bundle.*` (`DefaultBundleAssemblyService`, `DenseChunkSectionSource`/`RetrievalSectionSource`); surfaces `GET /api/bundle` + `assemble_bundle`. Default source is global dense chunks (`wikantik.bundle.dense.enabled`=true, `top_k`=300, `sections_per_page`=20, top-12). Wiring: `bundleAssemblyService` is derived at the `WikiEngine.patchContextRetrievalService` post-startup seam; keep `BundleServiceWiring` off the `getManager` allow-list (DecompositionArchTest R-2). ADRs `docs/adr/0001`–`0007`, glossary `CONTEXT.md`.
- **[2026-06-08-structured-page-curation-design.md](../superpowers/specs/2026-06-08-structured-page-curation-design.md)** — structured frontmatter editor (shipped 2026-06-09; its page-scoped KG curation panel was removed with the KG in 2026-11). Server-authoritative `FrontmatterSchema` drives `SchemaDrivenFrontmatterValidator` on every save path (`GET /api/frontmatter-schema`, `POST /api/frontmatter/validate`; `PUT /api/pages` → 422 errors / 200 warnings; MCP parity). **Gotcha:** field-value checks are advisory WARNINGS (only malformed YAML 422s) so corpus pages with non-kebab clusters / non-ISO dates / list-audiences still save; SnakeYAML pre-parses `date`→`Date` and `audience`→`List`, which the validator handles.
- **Database tests**: `@RequiresPostgres` + `PostgresTestDb.createDataSource()` (wikantik-jdbc test-jar) — one pgvector container per JVM with every migration applied; `PostgresTestDb.truncate(tables…)` in `@BeforeEach` for isolation (the container is shared across test classes — never `DROP`/`ALTER` shared tables). Rollback behaviour is tested with `FaultInjectingDataSource` (throws a `RuntimeException` on the n-th statement; assert no partial rows). Never hand-write `CREATE TABLE` in a test — write the migration.

### Recreating the testbot account

The account (`testbot`, role `Admin`) lives in the local PostgreSQL database alongside `admin`.
To recreate it after a database reset, run:

```bash
PASSWORD=$(grep test.user.password test.properties | cut -d= -f2)
# The wikantik-util jar alone lacks the bcrypt classes (NoClassDefFoundError) — use the deployed WAR's lib.
HASH=$(java -cp 'tomcat/tomcat-11/webapps/ROOT/WEB-INF/lib/*' \
       com.wikantik.util.CryptoUtil --hash "$PASSWORD")
PGPASSWORD="<db-password>" psql -h localhost -U wikantik -d wikantik <<SQL
INSERT INTO users (uid, email, full_name, login_name, password, wiki_name, created, modified)
VALUES ('testbot','testbot@localhost','Test Automation Bot','testbot','$HASH','TestBot',NOW(),NOW());
INSERT INTO roles (login_name, role) VALUES ('testbot', 'Admin');
-- /admin/* needs membership of the Admin GROUP (AllPermission); the roles row alone gets 403.
INSERT INTO group_members (name, member) VALUES ('Admin', 'testbot');
SQL
```

#### Testing SPARQL via Knowledge MCP
When testing the `sparql_query` or any other tool on the `/knowledge-mcp` endpoint via raw Python scripts:
1. **Initialize properly**: You MUST send `initialize`, extract the `Mcp-Session-Id` header from the response, and then send `notifications/initialized`.
2. **Include Session ID**: Every subsequent `tools/call` MUST include the `Mcp-Session-Id` header. Failure to do so will result in the request hitting the HTTP filter chain (like `SessionCookiePolicyFilter`) and returning a raw 400/500 Tomcat HTML/JSON stack trace, rather than hitting the MCP execution block.
3. **Parse SSE**: Most `tools/call` responses return `text/event-stream`. You must split by `\n`, look for `data:`, and JSON-parse the payload to read `result.content[0].text`.
4. **SPARQL Namespace**: The ontology requires the `wk:` prefix (`PREFIX wk: <https://wiki.wikantik.com/ns/wikantik#>`).
5. **JSON bindings**: Standard `SELECT` queries will return standard `sparql-results-json` where you must parse `results.bindings`.

## Detail moved from CLAUDE.md (2026-11-28)

CLAUDE.md is capped at 30 KB (rules and map only). The descriptive and historical text it dropped is here; every rule stayed in CLAUDE.md.

### Module descriptions

- **wikantik-api**: Core interfaces and contracts (manager interfaces, frontmatter, page save, retrieval/bundle types, Page Graph interfaces).
- **wikantik-main**: Main implementation — rendering, providers, auth, search, references, math parser, Obsidian vault importer (`com.wikantik.importer`: zip reader, planner, body rewriter, in-memory job registry; no schema change).
- **wikantik-jdbc** test-jar ships `PostgresTestDb` (pgvector, all migrations applied — no H2), `@RequiresPostgres`, `FaultInjectingDataSource`.
- **wikantik-http**: Servlet filters — CSRF, CORS, CSP, security headers, SPA routing, `/wiki/{slug}?format=md|json` content filter.
- **wikantik-rest**: REST/JSON API (`/api/*`) and admin panel endpoints (`/admin/*`). Includes the structured-curation surfaces: `/api/frontmatter-schema`, `/api/frontmatter/validate`, and `/admin/embeddings/*` (dense-index status + frontmatter backfill).
- **wikantik-mcp-core**: Shared MCP substrate — `McpTool`/`McpToolUtils`/`McpAudit`, endpoint bootstrap, the access filter, config. Hosts no tools since the Knowledge Graph removal (its shared `QueryNodesTool`/`SearchKnowledgeTool` were deleted). Extracted in 2.3.0 to break the `wikantik-knowledge → wikantik-admin-mcp` module cycle.
- **wikantik-admin-mcp**: 30 tools: page authoring/inspection, attachments (`upload_attachment` etc.), `list_retrieval_queries`, `list_reader_engagement`, `list_agent_reports`, `rename_cluster` (plan unless `confirm=true`), `list_content_opportunities` + `snooze_opportunity`, `list_comment_threads` + `respond_to_comment_thread`, `get_featured_curation` + `set_featured_curation`.
- **wikantik-knowledge**: 17 tools when fully wired: 16 read-only plus `file_agent_report`, the endpoint's one write (field reports, SA-22) (retrieval, structural spine, `get_page_neighbors`, `get_page_for_agent`, `read_pages`, `get_ontology`/`sparql_query`, `list_stale_citations`, `get_briefing` — ADR-0011).
- **wikantik-tools**: OpenAPI 3.1 tool server at `/tools/*` — 2 tools (`search_wiki`, `get_page`) for OpenWebUI-compatible non-MCP clients.
- **wikantik-extract-cli**: Offline CLIs (`ChunkerStatsCli`, `CorpusDivergenceCli`, `GenerateConfigReferenceCli`, …). Also hosts `IngestDocumentsCli` — the derived-pages batch ingester (an HTTP client over `POST /api/ingest`, walks a folder).
- **wikantik-agent-reports**: agent field reports (SA-22): validation, append-only store (`agent_report*`, V098), per-key-owner hourly limit. Built to be extracted; surfaces are `file_agent_report` (knowledge MCP), `list_agent_reports` (admin MCP) and `/admin/agent-reports`.
- **wikantik-work** (work management): projects, epics/stories/tasks, comments, queues, agents (each capped by a sponsor, with its own `wka_` token), claims, change records with autonomy gates, deployments, intake for people outside a project (the `reporter` role) and an append-only event log in `work_*` tables (V074, V076–V096, V099, no V093).
- **wikantik-frontend**: React SPA (Vite build) — reader, editor, admin panel, Page Graph viewer (the Knowledge Graph UI was removed 2026-11-08).
- **wikantik-it-tests**: Cargo-launched Tomcat + PostgreSQL/pgvector ITs. Default gate modules: `wikantik-it-test-rest` (REST + Selenide browser, built on the `wikantik-selenide-tests` test-jar), `-work` (work management: REST, `/work-mcp`, the `/work` UI), `-sso` (Keycloak OIDC+SAML), `-custom-jdbc` and `-custom-jdbc-editor` (the Selenide browser suite, split in two by `it/editor-suite-classes.txt`), `-dense` (the only one with embeddings on). Opt-in: `-scim-fullloop` (Authentik), `-ha` (lease mode: two Tomcat nodes started by the IT itself, `-Pha`).
- **wikantik-scim**: SCIM 2.0 at `/scim/v2/*` (rules in `wikantik-scim/CLAUDE.md`).
- **wikantik-work-mcp**: key-only endpoint `/work-mcp`. Work management reference by area: `docs/developer/work/`.
- Entry points: the admin MCP is set up in `com.wikantik.mcp.McpServerInitializer`, the knowledge MCP in `com.wikantik.knowledge.mcp.KnowledgeMcpInitializer` (ontology expansion behind `wikantik.search.ontologyExpansion.enabled`, default off). Every MCP call also writes one `mcp_tool_called` ECS event (`McpCallEvent`, SA-21); contract on the wiki page `SimpleAgilityAgentActivity`.

### Page Graph and the removed Knowledge Graph (history)

- Page Graph UI: `/page-graph`, `/admin/page-graph/*`.
- Knowledge Graph removed (2026-11): LLM-extracted entities, their curation tools, the inclusion policy, the judge and hub discovery were switched off in 2.5.12 and deleted in the following release (migration `V070` dropped the `kg_*`/`hub_*`/`chunk_entity_mentions` tables; plans `docs/superpowers/plans/2026-11-08-kg-retirement-pass.md` and `2026-11-09-kg-deletion.md`). `kg_include` frontmatter was stripped from every prod page (2026-11-09). The LLM-activity log and hub-synthesis metric leftovers were renamed (embedding activity, `wikantik_hub_summary_overlay_total`).
- "Similar pages" and agent `relatedPages` come from page-embedding centroids (`PageEmbeddingSimilarity`).
- Citation edges are version-pinned + span-hashed with graded staleness.
- `wikantik-ontology` kept by decision 2026-11-09 after the KG removal.

### Active design documents (status)

- AgentGradeContentDesign: `type: runbook`, page verification, `/api/pages/for-agent/{id}` projection, derived `agent_hints`, retrieval-quality CI. All six phases shipped 2026-04-25.
- PageGraphVsKnowledgeGraph: the Page Graph explainer and what replaced each job of the removed Knowledge Graph.
- ClusterDeclarationDesign: all 7 phases shipped (2.4.0, ADR-0009).
- HybridRetrieval levers that worked (recall@12 0.60→0.74): the `ContentChunker` heading-boundary fix and contextual embeddings (`EmbeddingTextBuilder.forDocument` prefixes `Page | Cluster | Section` + summary).
- RetrievalExperimentHarness: implemented, not yet scheduled. IndexingSupport: raw content + change feed + sitemap for RAG/SEO.
- StructuralSpineDesign: structural index (a Page Graph sub-area).
- Work management design (`docs/superpowers/specs/2026-11-15-work-management-design.md`): all four phases built, behind `wikantik.work.enabled`: 1 (core: projects, board, items, dates, activity, REST, `/work` UI), 2 (queues, agents, claims, `/work-mcp`, the assignment log), 3a (agent sponsors and agents' own credentials: `docs/superpowers/specs/2026-11-16-work-agent-identity-design.md`), 3b (change records, autonomy gates, acknowledging work closed without a person: `docs/superpowers/plans/2026-11-16-work-management-phase3b-changes-autonomy.md`) and 4 (deployments, the deploy gate, `bin/work-deploy-gate.sh`, the incident path: `docs/superpowers/plans/2026-11-16-work-management-phase4-deployments.md`).
- RAG-as-a-Service: default source is global dense chunks.

### Security model (descriptive bullets)

JAAS-based authentication and authorization. Fine-grained permissions: `view`, `comment`, `edit`, `modify`, `upload`, `rename`, `delete` (page); `createPages`, `createGroups`, `editPreferences`, `editProfile`, `login` (wiki). Database-backed policy grants (default role permissions in the `policy_grants` table, managed at `/admin/security`; always active when `wikantik.datasource` is configured, the default). Database-backed groups (`groups` + `group_members`, admin UI). Bootstrap admin override: `wikantik.admin.bootstrap` guarantees admin access during initial setup. NIST 800-63B password validation with common-password blocklist. Pluggable authentication (LDAP, database, container, SSO via pac4j).

### Environment notes

- Docker row, full: required by the IT phase of `bin/run-tests.sh` (per-module pgvector containers and the shared CPU-ollama embedder, `docker/docker-compose.embeddings.yml`, port 11435); also used by `bin/deploy-local.sh` for a dev embedder on 11434. The model volume is per-instance (`wikantik-embed-dev_ollama-models` / `wikantik-embed-test_ollama-models`), so a cold machine pays the ~600 MB download once for dev and once for tests, on purpose. `IT_EMBED_URL` here is `http://docker2.lan:11434` (an iGPU embedder kept off prod's docker1; inference.lan before 2026-11-14).
- Credentials snippet: `source <(grep -v '^#' test.properties | sed 's/^test.user.//' | sed 's/=/="/' | sed 's/$/"/')` then `curl -u "${login}:${password}" -X POST http://localhost:8080/admin/content/rebuild-indexes`.
- Unit-test fork partitioning (`wikantik.surefire.forkCount`, default `0.5C`) cut the full build from ~10:30 to ~4:00. Gate timing: ~6-8 min warm; Apache RAT shows ~1,990 files without headers.
- Generic token rules dropped from CLAUDE.md (the harness already says them): targeted reads with offset/limit, Grep/Glob before Read, don't re-read files in context, batch parallel tool calls, don't narrate or echo file contents.
- Triage labels verified 2026-08-16; `/grill-with-docs` creates `CONTEXT.md` lazily; SimpleAgilityStackHub, ObservabilityPlane, TelemetryContract, FeedbackLoopPattern and OnCallAutomation are the Simple Agility contract pages (`/metrics`, structured-log envelope + `correlation_id`, `/healthz`, escalation ladder, scoped-admin surfaces).
- The `ClusterPath` / agent-reports / rendered-fence notes: rendered fences are validated server-side and in the frontend; unsafe sources are shown as source plus reason; Mermaid draws in the browser, PlantUML emits a signed placeholder.
- Raw MCP script rules moved to [docs/agents/raw-mcp-calls.md](../agents/raw-mcp-calls.md).
- Graphviz install: `apt-get install graphviz`. Local `ROOT.xml` is the Tomcat context with PostgreSQL JNDI DataSources; `wikantik-custom.properties` holds page provider, base URL, PostgreSQL JDBC.

## Detail moved from CLAUDE.md (2026-12-10)

CLAUDE.md was trimmed toward 23 KB. Every rule, "never", "must" and silent hazard stayed there; this is the descriptive text it dropped, verbatim.

### Prerequisites

| Tool | Version | Notes |
|------|---------|-------|
| Java (JDK) | 25+ | `java -version` |
| Maven | 3.9+ (floor 3.5, `requireMavenVersion`) | `mvn -version` |
| Node.js + npm | 20.19+ (or 22.12+) | Vite 8 (Rolldown). The WAR build runs `npm install` + `vite build` |
| PostgreSQL | 15+ | Local deployment. **DB unit tests run against a real pgvector container** (`PostgresTestDb`, via Docker), migrations applied — no H2 schema. Without Docker they skip locally; CI passes `-Dtests.requireDocker=true` so an absent daemon **fails** the run |
| Docker (+ compose) | any recent | IT phase (per-module pgvector + the shared CPU-ollama embedder on 11435, or an external one via `IT_EMBED_URL` in env or `.env`; here `http://docker2.lan:11434`; no local Ollama) and `deploy-local.sh` (dev embedder on 11434; opt out `WIKANTIK_LOCAL_EMBEDDINGS=false`). First run pulls the ~600 MB `qwen3-embedding:0.6b` model: a download, not a hang. |
| Graphviz (`dot`) | any recent | Optional; only the `bin/site.sh` coupling SVG (else the raw `.dot` is linked). |

`deploy-local.sh` starts a dev embedder on 11434; opt out with `WIKANTIK_LOCAL_EMBEDDINGS=false`.

### API-key scopes

- MCP API-key scopes (`ApiKeyService.Scope`): `mcp_read` (`/knowledge-mcp` only) ⊂ `mcp_admin` (the full admin MCP). Legacy `mcp` is an alias for `mcp_admin`, WARNed by `LegacyScopeUseLog`. Admin keys stay fully privileged (#62). `mcp_admin` keys also work on `/api/attachments/*`. The `work` scope (`/api/work/*` and `/work-mcp`) matches only itself and `all`: a `work` key is useless on the other MCP endpoints and `/tools/*`, and no other scope reaches work. A `work` key acts as its owner, never an agent: work agents carry their own token (`wka_…`, verified by the work module through `AgentTokenAuth`). A credential request (key or agent token) on `/api/work/*` or `/work-mcp` carries no principal and never becomes a session (`WorkApiKeyFilter`, `AgentTokenAuth.isCredentialRequest`).

### Cluster declaration details

- **[ClusterDeclarationDesign.md](../wikantik-pages/ClusterDeclarationDesign.md)** — a cluster exists iff exactly one page has `type: hub` + scalar `cluster: <path>`; sub-clusters are `parent/child`, **one level, permanently** (limit lives only in `CLUSTER_SLUG_PATTERN`; ADR-0009). Rules:
  - Compare clusters only via `ClusterPath` — **never `startsWith`**. `ClusterPath.memberships(raw)` resolves scalar-vs-list: non-hub pages may list several clusters (`PageDescriptor.cluster()` is the primary, `clusters()` all); a list-valued hub is an ERROR.
  - The one blocking rule (duplicate declaration → 422 in `StructuralSpinePageFilter`) ships **dark**: `wikantik.cluster_declaration.enforcement.enabled=false`. Everything else is a WARNING on `/admin/drift`. `hubs:` and `HubSyncFilter` are deleted; hub `hasPart` is derived from membership.
  - `rename_cluster` / `POST /admin/clusters/rename` rewrites `cluster:` only; unconfirmed = plan, not error; refuses a target another hub declares. MCP tools register **unconditionally** — a new tool must be added to `wikantik-mcp-instructions.txt` **and** `McpProtocolIT.EXPECTED_TOOLS` (else `InstructionsRegistryDriftTest`/`McpInstructionsDriftIT`/`McpProtocolIT` fail).
  - `ClusterStatus.jsx` (PageMeta) is client-side only, gated on `page.permissions.edit`; reads `hub_declared` (Gson omits a null `hub_slug`).
  - **Corpus divergence (read before ANY corpus-wide content work):** `docs/wikantik-pages/` and the prod page store are different corpora — **prod is authoritative, the checkout is a mirror**. Plan from the live index (`list_clusters`/`list_pages_by_filter`), never the repo. Prod pages carry prod-only `**Cluster Hub:**` footers and CRLF line endings — preserve both when pushing repo text (three-way merge from the last release tag, not a blind overwrite). Measure the gap with `CorpusDivergenceCli` (exit 2 = refused, incomplete snapshot; 1 = divergence under `--check`).

### Other explanation moved

- `bin/agent-build.sh` detaches the build into its own session (it survives harness process-group kills), unsets `WIKANTIK_*` env vars in the child, and appends an `EXIT=<code>` sentinel to the log so completion is never ambiguous.
- The gate's static checks: PMD ratchet, npm audit (fails only under `--all`), eslint, vitest `--coverage`, the migration contract suite. `--all` also runs `bin/compat-check.sh`. Watch the shared embedder with `docker logs -f $(docker ps -qf name=wikantik-embed-test)`.
- `testbot` has role `Admin` in the local database; use it for browser, REST and curl checks (`curl -u testbot:<pw> -X POST http://localhost:8080/admin/content/rebuild-indexes`).
- Private clusters: `wikantik.access.privateClusters` (+ `.viewers`) makes every page in a listed cluster (or sub-cluster) Admin/viewer-group only, for all actions. The gate, `PrivateClusterGate`, sits inside `DefaultAuthorizationManager`.
- `EgressGuard` (`wikantik-connectors`) rejects non-http(s) schemes and hosts resolving to loopback, private, link-local, multicast or IPv6-ULA addresses, and re-validates on every redirect hop.
- RAG-as-a-Service: logic in `com.wikantik.knowledge.bundle.*`; surfaces `GET /api/bundle` and `assemble_bundle`. `bundleAssemblyService` is wired at the `WikiEngine.patchContextRetrievalService` seam. ADRs `docs/adr/0001`–`0007`, glossary `CONTEXT.md`.
- Wikantik, jakemon (the observability plane) and Roller are Simple Agility components; `SimpleAgilityObservabilityPlane` says what jakemon owns.
- Model-tier examples: haiku for boilerplate, a TDD unit with the test and implementation already written out, a one-line client method, a CSS append; sonnet for pattern-matching against existing code. There is no automatic classifier.
- Citation edges: code `com.wikantik.citation.*`; surfaces `/admin/drift/citations`, `list_stale_citations`, for-agent `stale_citations`.
- Rendered fences: code `com.wikantik.markdown.extensions.fences`; the `example` modifier keeps either fence as code; corpus checkers `bin/check-plantuml.sh` and `check-mermaid.mjs`.
- Config overrides: `wikantik-custom.properties` (container lib or WEB-INF), cascade files, `-D` system properties; precedence is in the generated reference.
- Fuzz: the gate runs a twentieth of the cases on the written seeds; `--all` / `--deep` (`-Dtests.fuzz=deep`) runs every case on fresh seeds.
- Local Tomcat serves `docs/wikantik-pages/`. Its config files are gitignored; templates in `wikantik-war/src/main/config/tomcat/`, applied by `deploy-local.sh`.
- `bin/redeploy.sh` runs `bin/db/migrate.sh` (idempotent, pending `V*.sql` only, as the app role from `.env`).
- `bin/deploy-marketing.sh` publishes the code-health site and the marketing site; its flags are in WikantikOperations.
- Live KG-named leftovers: `kg_content_chunks`/`content_chunk_embeddings` serve dense retrieval; `/knowledge-mcp` serves retrieval and structure tools; `com.wikantik.knowledge.*` holds chunking, bundle, briefing, agent projection, eval and the query log.
