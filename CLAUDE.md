# CLAUDE.md

Rules and map only, kept near 23 KB (hard cap 30 KB): this file loads into every session. Status, history and how-it-works go to docs/developer/ProjectReference.md.

<!-- SIMPLE-AGILITY-AGENT-HEADER-START -->
## Simple Agility Architectural Context
This repository is part of the **Simple Agility** small-business ecosystem:
- **Architecture Hub:** Refer to `SimpleAgilityStackHub` on Wikantik (`https://wiki.wikantik.com/SimpleAgilityStackHub`).
- **Architectural Decisions:** Consult `SimpleAgilityDecisionLog` before changing cross-repo APIs, logging, or telemetry.
- **Active Initiatives & Coordination:** Check `SimpleAgilityAgentCoordination` before starting multi-repo work.
- **Session start:** a UserPromptSubmit hook (`clients/claude-code/briefing-hook.sh`) injects the prod `wikantik-development` briefing once per session. Call `get_briefing(clusters=["wikantik-development"], prompt=…)` on the knowledge MCP yourself only when that block is missing or the task needs another cluster (SA-13).
- **Role Boundary:** Optimize local product logic, but never break cross-product contracts or telemetry conventions.
- **Record decisions:** when a change binds another repository (an API or event shape, a published port, a login or grant another product uses, a schema or view another product reads, a log or label name), add a new `SA-<n>` entry to `SimpleAgilityDecisionLog` (Decision, Why, Consequences) in the same piece of work, and link it from the normative page. Supersede, never rewrite.
- **Field report:** at the end of substantive work, file one field report with `file_agent_report` on the Wikantik knowledge MCP (skill `agent-field-report`, canonical text on `SimpleAgilityAgentFieldReportSkill`; `SA-22`).
<!-- SIMPLE-AGILITY-AGENT-HEADER-END -->

Contracts with **jakemon** (`~/source/jakemon`, the observability plane) live on the wiki: `SimpleAgilityObservabilityPlane` (the "do not build this in your backend" list), `SimpleAgilityTelemetryContract`, `SimpleAgilityFeedbackLoopPattern`, `SimpleAgilityOnCallAutomation`. Read **`SimpleAgilityRoadmap`** before going looking for a capability: contracts state intent, the roadmap states what is built.
- Read the plane page before adding any metrics/log/event store, poller, alerting, or SLO computation — those belong to jakemon. Apply its **"rule that decides where data lives"** first: telemetry emitted for *observation* goes to the plane, but data that is a *functional input* to Wikantik's behavior stays a product table — `retrieval_query_log`, `briefing_log`, `content_change_log`, `search_visibility_snapshot` and `/admin/audit` are correct as they are and must not be "consolidated" into Loki. Content Intelligence (`wikantik-insights`) is the reference implementation of the loop pattern.
- Conformance is machine-checked: `bin/simple-agility-conformance.sh --base-url http://localhost:8080 --prefix wikantik`

The preferred development approach is test-driven development: put a test in place to demonstrate a
defect before repairing it, so we know the test actually detects the issue.

- Sole developer on this repo — work directly on main, no feature branches or PRs.
- Never swallow exceptions with empty catch blocks — always log at least a `LOG.warn()` with context and message.
- Don't use plan mode for trivial tasks (git add, single commands) — just do them directly.

## Superpowers skills — when they apply

This section sets the skills' *trigger boundary* and **overrides** the "even a 1% chance → you MUST invoke a skill before any response" rule in `using-superpowers` (its own priority order puts this file first).

**Invoke the matching skill for substantive work:**
- New feature, behavior change, or new component → `brainstorming` first; then `writing-plans` if it's multi-step.
- Implementing any feature or bugfix → `test-driven-development` (a test that fails first, per the TDD note above).
- Any bug, test failure, or unexpected behavior → `systematic-debugging` before proposing a fix.
- Finishing substantive work → `verification-before-completion`, and `requesting-code-review` before declaring it done.

**Skip the ceremony — just do the task — for:** git operations (add/commit/push), a single-file edit
with a clear spec, grep/glob/read lookups, answering questions about existing code, config/doc tweaks,
and anything finishable in 1–2 tool calls. Don't invoke a skill, don't open plan mode.

**When a task crosses the line** (a "quick edit" that turns out to need design, or a one-liner that
uncovers a bug), escalate to the matching skill the moment it stops being mechanical.

## Prerequisites

JDK 25+, Maven 3.9+, Node 20.19+ (or 22.12+), PostgreSQL 15+, Docker with compose; the table with notes is in [ProjectReference](docs/developer/ProjectReference.md#prerequisites). Hazards:
- DB unit tests run against a real pgvector container (`PostgresTestDb`), never H2: without Docker they **skip** locally, while CI passes `-Dtests.requireDocker=true` so an absent daemon **fails** the run.
- No local Ollama: the IT embedder comes from `IT_EMBED_URL` (env or `.env`; here `http://docker2.lan:11434`). A first run pulls the ~600 MB `qwen3-embedding:0.6b` model: a download, not a hang.

## Development Commands

### Build Commands
```bash
mvn clean install                 # standard build (tests + Apache RAT check)
mvn clean install -DskipTests     # faster; not for final checks
mvn clean install -T 1C -DskipITs # parallel; unit tests only
```

Use -DskipTests, never -Dmaven.test.skip: the latter skips the test-jars wikantik-tools and the ITs depend on.

Pass `-Dwikantik.surefire.forkCount=1` (default `0.5C`) to force a sequential unit run when debugging cross-test interaction.

### Long builds — subagent protocol

Any Maven invocation that can exceed ~5 minutes (full unit build, IT reactor) MUST be
run through `bin/agent-build.sh` — never as a bare foreground call (agent Bash calls
are killed at ~10 minutes) and never via bare `nohup mvn -q … &` (with `-q` a finished
build's log is indistinguishable from a crashed one):

```bash
bin/agent-build.sh start unit -- mvn clean install -DskipITs
bin/agent-build.sh status unit     # instant, one line: RUNNING | SUCCESS exit=0 | FAILED exit=N (+ log tail) | KILLED
bin/agent-build.sh wait unit 540   # bounded block ≤540s; exit 0=success 1=failed 2=still running
bin/agent-build.sh tail unit 30    # inspect the log
```

Poll with `status` or a bounded `wait` until it terminates. **Never end your turn to "wait for a notification"** — detached builds are not harness-tracked; nothing resumes an idle agent. Keep polling until you can report SUCCESS or FAILED.

### Manual Testing Credentials

Admin `testbot`; credentials in `test.properties` (gitignored; `test.user.login`, `test.user.password`). Recreate after a database reset: [ProjectReference](docs/developer/ProjectReference.md#recreating-the-testbot-account).

### Testing Commands and Integration Test Parallelism
```bash
bin/run-tests.sh --parallel 3          # CANONICAL pre-commit gate: unit phase, CI static checks, 3-wide parallel IT phase. Width is capped on purpose (4-wide and per-core forks made the workstation unusable): do not raise it unasked
bin/run-tests.sh --all                 # RELEASE gate: adds the opt-in suites, IT phase at --parallel 3; npm audit becomes fatal (~16 min)
bin/run-tests.sh                       # fallback: sequential IT phase (e.g. diagnosing a cross-module issue)
bin/run-tests.sh --module dense        # dense IT module alone
mvn clean install -T 1C -DskipITs      # unit tests only; parallel is fine here
```

The gate REQUIRES DOCKER. npm audit fails the gate only under `--all`.
The gate uses the Maven build cache (unchanged modules are restored, their tests skipped); `--no-cache` forces a full run and `--all` never uses it. eslint, vitest and PMD are skipped when their files are unchanged since the last green gate; vitest coverage runs only under `--all` and in CI. A test that reads a file outside its module's `src/` must declare it as `maven.build.cache.input.N` in that module's pom ([ProjectReference](docs/developer/ProjectReference.md#maven-build-cache)).

Parallel IT execution is supported ONLY through `bin/run-tests.sh --parallel N` (per-module free ports and pgvector containers). Do NOT bolt `-T` onto a raw `mvn clean install -Pintegration-tests`. Concurrent Maven builds on one working tree corrupt each other's surefire state (run-tests.sh locks per checkout). The Authentik scim-fullloop suite always runs sequentially, never folded into `--parallel`.

The shared embedder (one container on 11435, used only by `wikantik-it-test-dense`) is NOT per-module: a bare `mvn -pl …` failsafe run of that module skips its setup and fails at `@BeforeAll` — start it by hand or use `bin/run-tests.sh --module dense`.

### Local Deployment

The local wiki (Spring Boot, embedded Tomcat) runs from `run/` (gitignored, created by `bin/deploy-local.sh`): settings in `run/conf/`, logs in `run/logs/`, database settings in `.env`. `bin/local-app.sh start|stop|restart|status` controls it.

First-time setup on a fresh clone, and running migrations by hand (e.g. against production): `local-setup` skill.

#### Adding a schema change

**Every commit that changes the database schema MUST also add a numbered migration** `bin/db/migrations/V<NNN>__description.sql`: idempotent DDL (`IF NOT EXISTS`, `ON CONFLICT DO NOTHING`), the `:app_user` psql variable for grants, a verified no-op on re-apply (convention: `bin/db/migrations/README.md`). Never edit a migration after it has been applied in production — fix mistakes with a follow-up migration.

#### Routine redeploy (after first-time setup)

```bash
mvn clean install -DskipTests -T 1C
bin/redeploy.sh    # stop + install WAR + migrate + start
```

`bin/redeploy.sh` runs the pending migrations but does **not** create settings files or seed dev users: that is `bin/deploy-local.sh`. After editing `run/conf/`, `bin/local-app.sh restart`.

### Code Quality
- Apache RAT (`mvn apache-rat:check`) is informational only, red everywhere: a red run is not a regression to chase.
- PMD ratchet `mvn pmd:check -Pcomplexity-gate` fails on any NEW design-rule violation not in `build-support/pmd-complexity-baseline.properties` (entries only ever come out); `bin/pmd-complexity-report.sh [module…]` lists findings.
- JaCoCo line-coverage floors (`mvn clean install -Pcoverage -DskipITs`) are pinned per pom, only ever raised, capped at 0.90.

Code-health site `bin/site.sh`; publishing it is `bin/deploy-marketing.sh`, which prompts for sudo, so hand it to the user as a `!` command ([ProjectReference](docs/developer/ProjectReference.md#code-health-site-and-static-analysis)).

Line coverage above 90% is a goal for this team: imperfect, but the one we pursue.

> Runbooks: [WikantikOperations](docs/admin/WikantikOperations.md). **Releases:** on request, cut (`bin/cut-release.sh`), push the tag, deploy (`bin/deploy-release.sh`) and verify
> (health, `/api/capabilities`, `bin/smoke-wiki.sh http://docker1:8080`). Other docker1 writes, timers/cron: hand the user a `!` command.

## Architecture Overview

### Page Graph (and the removed Knowledge Graph)

- **Page Graph is the only graph.** Edges are real page-to-page wikilinks parsed from page bodies, nothing else. Co-resident: `canonical_id` (rename-stable id) and `cluster:` (hub membership). Code `com.wikantik.pagegraph.*`, `com.wikantik.api.pagegraph`.
- **Knowledge Graph — REMOVED.** Do not reintroduce it without new evidence; don't write `kg_include` frontmatter. Renaming the KG-named leftovers is **deferred by decision**; don't start it unasked. Still live despite the names: `kg_content_chunks`/`content_chunk_embeddings`, the `wikantik-knowledge` module and `/knowledge-mcp`, `com.wikantik.knowledge.*`.
- **Citation edges** (inline `cite://` claims, parsed at save into `citations`) are the derived third edge type.
- Naming: the bare word "graph" is a code smell. Always say "Page Graph" (or `pagegraph` in identifiers).

### Module Structure

What each module is and holds: [ProjectReference](docs/developer/ProjectReference.md#module-descriptions). Read a module's own CLAUDE.md before editing it (scim, ingest, plantuml, ontology, connectors, insights, agent-reports). Rules that bind from here:

- **wikantik-jdbc is the one way to touch the database.** `com.wikantik.jdbc.Jdbc` is the only data-access primitive (`JdbcSupport` is the `extends` convenience); `inTransaction` rolls back on any `Throwable`. Enforced by `JdbcAccessArchTest` (J-1; sole carve-out `JDBCPlugin`). **Adding a repository:** hold a `Jdbc`, write the migration first, test against `PostgresTestDb`; a multi-statement write gets a rollback test. ADR-0010.
- `wikantik-cache-memcached` is **not wired into the WAR**: it is opt-in only.
- `plantuml-mit` is **test-scope** in wikantik-main/-rest only and must never become compile scope.
- `SyncOrchestrator.poll()` (connectors) never throws — load-bearing. SCIM Groups never grant Admin.
- `wikantik-agent-reports` and `wikantik-insights` depend on neither `wikantik-api` nor `wikantik-main`.
- `wikantik-ontology` is kept by decision.
- **No `web.xml`** (ADR-0012). An endpoint is a `@RestController` (extend `RestServletBase`) with its URLs in the class's `@RequestMapping` and one annotated `doGet`/`doPost`/… per method (ADR-0014). Register it in `com.wikantik.boot.WikiControllers`, a filter in `WikiFilters` (filter order = call order; sign-in, access, response-header and CSRF filters go into every chain of `SecurityConfig` they cover, ADR-0015), **and** either in `wikantik-war/src/main/surface/container-surface.json` (`ContainerSurfaceTest`). JSON is written with `RestJson`; there are no message converters. **Services are Spring beans** (ADR-0013), registered with `engine.setManager( Type.class, impl )`; managers are listed in `ManagerBeans`, in creation order. Only the five classes named in `BeanFactoryArchTest` may use a `BeanFactory` or `ApplicationContext`, and Spring never closes a service.
- A new **admin MCP** tool must be added to `wikantik-mcp-instructions.txt` **and** `McpProtocolIT.EXPECTED_TOOLS` (else `InstructionsRegistryDriftTest`/`McpInstructionsDriftIT`/`McpProtocolIT` fail).

Every agent-facing surface (endpoint, module, protocol, auth): [ProjectReference](docs/developer/ProjectReference.md#agent-facing-surface-summary).

### Rendering Pipeline

- **Rendered fences** (` ```mermaid `, ` ```plantuml `): server and client validate against one fixture (`wikantik-frontend/src/utils/__fixtures__/renderedFences.json`). PlantUML is server-drawn: `ServerFenceResolver` splices the drawing **once, at the outermost `textToHTML`**, so render caches never hold drawings. New renderer: `RenderedFenceRenderer` Javadoc.

### Security Model

- Page-level ACLs are inline `[{ALLOW view Admin}]` in page content. All `/api/*` endpoints check ACLs via `RestServletBase.checkPagePermission()`. `/admin/*` is protected by `AdminAuthFilter` (requires `AllPermission`).
- **Private clusters** (`wikantik.access.privateClusters`, + `.viewers`): one gate, `PrivateClusterGate`; a page ACL can only narrow further; the admin MCP bypasses it by design, and an `mcp_agent` (or wider) key reads them on `/knowledge-mcp` and `/api/briefing`. Settings need a restart plus `POST /admin/ontology/rebuild` (WikantikOperations 1.12).
- `JDBCPlugin` (page-authored SQL against the wiki datasource) ships **disabled by default** behind `wikantik.plugin.jdbc.enabled` (checked before even the admin gate) — enable it only if you accept that a high-privilege DB role executes editor-supplied SQL.
- Connector fetches pass `EgressGuard` (SSRF policy, re-checked on every redirect hop); `wikantik.connectors.egress.allowPrivate=true` opts a deliberate internal crawl back in.
- Render caches skip viewer-dependent output — a render that consults the caller's session/ACLs (e.g. ACL-aware `InsertPage`, `$username`) must flag itself via `Context.VAR_VIEWER_SENSITIVE`, which excludes it from the principal-less document/HTML caches.
- `ObjectInputFilter` whitelists on all `ObjectInputStream` usage.
- API-key scopes: `ApiKeyService.Scope`, full map in [ProjectReference](docs/developer/ProjectReference.md#api-key-scopes); a stored scope this build does not know reads as `UNKNOWN` and matches nothing.
- Public identity is the **display name** (`users.full_name`, unique, `ProfileNameRules`). Login names show only to their owner and admin surfaces — resolve them through `PublicIdentity`; authorship is stored as the login (`AuthorKeys`). Strip `[{ALLOW …}]` for reader surfaces only via `com.wikantik.auth.acl.AclDirectiveText` — never call `AclDirectives` directly.
- SSO uses Spring Security behind the wiki's own `SsoClient`/`SsoAssertion` (ADR-0015); the addresses registered at the providers are pinned by `SsoRegisteredAddressTest`. It (`SsoAccounts`) binds on issuer + `wikantik.sso.identityClaim` (default `sub`; table `sso_identity`), or once on `wikantik.sso.accountLinkClaim` behind a broker, and never adopts a non-SSO local account of the same name (fails closed without the `sso.subject` marker). The SAML `/sso/callback` is CSRF-exempt by design; login rotates the session; failures redirect to `/login?error=` (dual-registered SPA route).

### Important Configuration

- **`ini/wikantik.properties` is the complete reference.** Every `wikantik.*` key the code reads is declared there, uncommented, with its explicit default, a description and a `Type:` line (`mcp.*` → `wikantik-mcp.properties`, `tools.*` → `wikantik-tools.properties`). `ConfigSurfaceDriftTest` fails the build on any drift — the violation kinds are in [ProjectReference](docs/developer/ProjectReference.md#configsurfacedrifttest-violation-kinds).
- **Adding a key:** declare it in the file first (section, description, `Type:`, explicit default), then read it in code with the same default. If the default is derived, leave the value blank, add `Blank means:`, and make the reader `isBlank()`-safe.
- **Docs are generated:** `bin/config-reference.sh --write` regenerates `docs/ConfigurationReference.md` and the wiki page `WikantikConfigurationReference`; `ConfigReferenceRegressionTest` fails when they are stale. Never hand-edit them.
- **HTTP API reference is generated:** `bin/api-reference.sh --write` renders wiki page `WikantikHttpApiReference` from `docs/api-reference/catalogue/*.json`; a new or changed `/api/` or `/tools/` URL pattern needs a catalogue entry (or a reason in `exclusions.json`) or `ApiReferenceDriftTest` fails. Never hand-edit the page.
- Security policy: `policy_grants` table (database-backed) or `WEB-INF/wikantik.policy` (file-based fallback). Schema: `bin/db/migrations/V*.sql` only.

### Active Design Documents

Read the linked design doc before touching its subsystem. Status: [ProjectReference](docs/developer/ProjectReference.md#active-design-documents--detailed-status).

- **[StructuralSpineDesign.md](docs/wikantik-pages/StructuralSpineDesign.md)** — `Main` is an ordinary page: Admin-only to edit (`wikantik.systemPages.adminEditOnly`), MCP-editable. Save-time `canonical_id` enforcement is on (`StructuralSpinePageFilter`).
- **[AgentGradeContentDesign.md](docs/wikantik-pages/AgentGradeContentDesign.md)**, **[PageGraphVsKnowledgeGraph.md](docs/wikantik-pages/PageGraphVsKnowledgeGraph.md)**.
- **[HybridRetrieval.md](docs/wikantik-pages/HybridRetrieval.md)** — BM25 + dense (RRF), fail-closed to BM25; backend `wikantik.search.dense.backend = inmemory | pgvector | lucene-hnsw` (**docker1: `lucene-hnsw`**). **Wikantik never calls a chat model** — `wikantik.genai.mode` is `full|none` (`embeddings-only` is a legacy alias for `full`). **Measured dead, don't retry:** LLM reranker and query decomposition (removed 2.5.15), HyDE, doc2query, KG graph rerank. **Op gotcha:** `inmemory`/`lucene-hnsw` reload after a bulk re-embed only if the run **succeeds**; a failed run leaves hybrid silently BM25-only — tell: bundle `topSimilarity: -1.0`, `confidence: unknown`.
- **[ClusterDeclarationDesign.md](docs/wikantik-pages/ClusterDeclarationDesign.md)** — a cluster exists iff exactly one page has `type: hub` + scalar `cluster: <path>`; sub-clusters are `parent/child`, **one level, permanently** (the limit lives only in `CLUSTER_SLUG_PATTERN`; ADR-0009). Details (memberships, rename, drift, UI): [ProjectReference](docs/developer/ProjectReference.md#cluster-declaration-details). Rules:
  - Compare clusters only via `ClusterPath` — **never `startsWith`**. A list-valued hub is an ERROR.
  - The one blocking rule (duplicate declaration → 422) ships **dark**: `wikantik.cluster_declaration.enforcement.enabled=false`. Everything else is a WARNING on `/admin/drift`.
  - **Corpus divergence (read before ANY corpus-wide content work):** `docs/wikantik-pages/` and the prod page store are different corpora — **prod is authoritative, the checkout is a mirror**. Plan from the live index (`list_clusters`/`list_pages_by_filter`), never the repo. Prod pages carry prod-only `**Cluster Hub:**` footers and CRLF line endings — preserve both when pushing repo text (three-way merge from the last release tag, not a blind overwrite). Measure the gap with `CorpusDivergenceCli`.
- **[RetrievalExperimentHarness.md](docs/wikantik-pages/RetrievalExperimentHarness.md)**, **[IndexingSupport.md](docs/admin/IndexingSupport.md)**.
- **[RAG-as-a-Service design](docs/superpowers/specs/2026-06-13-rag-as-a-service-and-knowledge-base-design.md)** — assemble a ranked, de-duplicated, version-pinned-**cited** context bundle, NEVER a synthesized answer (ADR-0001). Keep `BundleServiceWiring` off the `getManager` allow-list (DecompositionArchTest R-2).
- **[Structured page curation](docs/superpowers/specs/2026-06-08-structured-page-curation-design.md)** — the server-authoritative `FrontmatterSchema` validates every save path (REST + MCP). **Gotcha:** field-value checks are WARNINGS (only malformed YAML returns 422), so legacy corpus pages still save; SnakeYAML pre-parses `date`/`audience`.

### Testing Approach

- **Database tests**: `@RequiresPostgres` + `PostgresTestDb.createDataSource()`; call `PostgresTestDb.truncate(…)` in `@BeforeEach` (the container is shared — never `DROP`/`ALTER`). Test rollbacks with `FaultInjectingDataSource`. Never hand-write `CREATE TABLE`; write the migration.
- **Seeded generator (fuzz) tests**: take counts and seeds from `com.wikantik.testing.Fuzz` (`Fuzz.cases(n)`, `Fuzz.seed(written)`, `Fuzz.reproduce()` in the failure message). The gate runs a twentieth of the cases; the full count belongs to `--all` / `--deep`.

## Token Efficiency Rules

- **Search once, record the answer**; don't grep again.
- **Reserve Agent/Explore for open-ended investigation** (4+ queries), not "find where X is imported."
- `mvn compile -pl <module> -q` to compile-check one changed module; `mvn test -pl <module> -Dtest=ClassName` for the one relevant test class.
- **One full build at the end** (`mvn clean install -T 1C -DskipITs`), not after every edit.
- **Stage specific files by name.** Never use `git add -A` — it picks up untracked junk.
- **Keep commit messages to 1-3 lines.** Don't recap completed work.

### Subagents

You have standing permission to use subagents: don't ask first. Each one re-reads the context it needs and you then read its report, so delegate when the payoff clearly exceeds that cost.

- **Delegate** large, independent pieces of work: plan tasks (or groups of them) that share no files and are each big enough to repay the start-up reading, and wide multi-file investigations. Run independent ones in parallel.
- **Work directly** on anything you can finish in a handful of tool calls (a few reads or edits, a search, a simple check), and on tasks that depend on each other. Use one subagent rather than several when one can do the job.
- **Don't duplicate work:** if you delegate research, don't also run the searches.
- **Default to the cheapest capable model per subtask** (pass the `Agent`/`Task` `model` param — don't ask first; omitting it inherits the expensive session model, the wrong default):
  - **haiku** — mechanical single-file tasks with a complete spec; **sonnet** — multi-file integration, debugging, spec/quality reviews; **opus** — architecture, planning, the final cross-cutting review only.
  - When genuinely unsure, step up one tier rather than risk a cheap model botching integration work.

### Raw MCP calls from scripts
Handshake, SSE parsing, 429 detection and SPARQL prefix rules: [docs/agents/raw-mcp-calls.md](docs/agents/raw-mcp-calls.md).

### Formatting LaTeX Math
The inline (`$x$`, no inner spaces) and block (`$$` on its own, blank lines around it) rules live in the `wiki-content` skill — load it before writing formulas into a page.

## Agent skills

- **Issue tracker:** GitHub issues, `github.com/jakefearsd/wikantik`, via `gh` (`docs/agents/issue-tracker.md`).
- **Triage labels:** **only `wontfix` exists on the repo** — applying `needs-triage`, `needs-info`, `ready-for-agent` or `ready-for-human` fails (`docs/agents/triage-labels.md`).
- **Domain docs:** `CONTEXT.md` + `docs/adr/` at the repo root (`docs/agents/domain.md`).
