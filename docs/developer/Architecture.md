# Wikantik Architecture

This page is for developers who need a map of the code before changing it: which module owns what, which way dependencies point, how the core objects fit together, and where the three graph-like subsystems differ. It is the one place that states module and servlet counts. Module counts are derived from the root `pom.xml`, servlet and filter counts from `wikantik-war/src/main/surface/container-surface.json`.

## Read the module map

The root `pom.xml` declares 26 modules in its default `<modules>` list. A 27th, `wikantik-coverage-report`, is added only under the `coverage` profile. `wikantik-frontend` is not a Maven module: `wikantik-war` builds it with npm (see [Building.md](Building.md)).

| Module | What it holds |
|--------|---------------|
| `wikantik-bom` | Bill of materials pinning shared dependency versions |
| `wikantik-util` | Utility classes with no wiki dependencies |
| `wikantik-event` | The event system used for decoupled communication |
| `wikantik-jdbc` | The one data-access primitive (`com.wikantik.jdbc.Jdbc`) and the test-jar with `PostgresTestDb` |
| `wikantik-api` | Manager interfaces, frontmatter, page save and Page Graph contracts |
| `wikantik-cache` | EhCache-based caching layer |
| `wikantik-cache-memcached` | Opt-in Memcached adapter, not wired into the WAR |
| `wikantik-http` | Servlet filters: CSRF, CSP, cross-origin and other security headers, session-cookie policy |
| `wikantik-ingest` | Document extraction (Tika, HTML to Markdown) for derived pages, isolated from `wikantik-main` |
| `wikantik-plantuml` | Server-side PlantUML rendering for ` ```plantuml ` fences (shaded MIT build, sandboxed) |
| `wikantik-connectors` | External-source connector runtime (filesystem, web crawler, sitemap, feed, Google Drive, GitHub, Confluence) |
| `wikantik-insights` | Content Intelligence: search-visibility facts, opportunity rules, effect measurement |
| `wikantik-agent-reports` | Append-only store of agent field reports, written by `file_agent_report` and read by `list_agent_reports` |
| `wikantik-ontology` | RDF/OWL ontology layer on Apache Jena: T-Box, projectors, TDB2 store |
| `wikantik-main` | The engine: rendering, providers, auth, search, references, import and export, runtime wiring |
| `wikantik-mcp-core` | Shared MCP substrate: tool base classes, access filter, endpoint bootstrap |
| `wikantik-admin-mcp` | Admin MCP server at `/wikantik-admin-mcp` (`McpServerInitializer`) |
| `wikantik-knowledge` | Knowledge MCP server at `/knowledge-mcp` (`KnowledgeMcpInitializer`) |
| `wikantik-tools` | OpenAPI tool server at `/tools/*` |
| `wikantik-scim` | SCIM 2.0 provisioning at `/scim/v2/*` |
| `wikantik-observability` | Health checks, Prometheus metrics, request correlation |
| `wikantik-rest` | REST API (`/api/*`) and admin endpoints (`/admin/*`), plus `SpaRoutingFilter` |
| `wikantik-extract-cli` | Standalone command-line tools: corpus divergence, ACL audit, chunker stats, `Main.md` and config-reference generators, derived-page ingest |
| `wikantik-war` | The application: the Spring Boot main class and every servlet and filter registration (`com.wikantik.boot`), the executable WAR with the React build; hosts the container-surface, ArchUnit and config-drift tests |
| `wikantik-wikipages` | Default wiki pages shipped with a fresh install |
| `wikantik-it-tests` | Integration tests (see [Testing.md](Testing.md)) |

Tool counts for the MCP servers are owned by the admin MCP documentation, not here.

## Follow the dependency rules

These come from each module's `pom.xml`; break them and the build, or an architecture test, fails.

- `wikantik-insights` depends only on `wikantik-jdbc`. It depends on neither `wikantik-api` nor `wikantik-main`, so the rule engine is a pure function of rows, page facts and config. Page state reaches it through a `PageFacts` port that an adapter in `wikantik-main` implements.
- `wikantik-jdbc` depends on no other Wikantik module. It is the only way to touch the database: `JdbcAccessArchTest` in `wikantik-war` forbids `DataSource.getConnection`, `DriverManager.getConnection` and the `Connection` statement and transaction methods outside `com.wikantik.jdbc..`. The one carve-out is `JDBCPlugin`. See [ADR-0010](../adr/0010-one-data-access-primitive.md).
- `wikantik-ontology` depends only on `wikantik-api` plus Jena. Its runtime wiring (`OntologyRebuildCoordinator`) lives in `wikantik-main` under `com.wikantik.ontology.runtime`.
- `wikantik-mcp-core` holds what the MCP servers share, so `wikantik-knowledge` depends on `wikantik-mcp-core` and not on `wikantik-admin-mcp`. That broke a module cycle.
- `wikantik-ingest` depends on no Wikantik module, which keeps the PDFBox and POI dependencies out of `wikantik-main`.
- `wikantik-main` is not allowed to grow new `WikiEngine#getManager` callers or service fields on `WikiEngine`, which `DecompositionArchTest` enforces. In all modules only `EngineServiceRegistry` and the four start-up and MVC classes named in `BeanFactoryArchTest` (`wikantik-war`) may use Spring's `BeanFactory` or `ApplicationContext`; register services with `engine.setManager(Type.class, impl)` from the owning `*WiringHelper` ([ADR-0008](../adr/0008-late-bound-service-registration.md)). The test's ArchUnit freeze store changes even when the test fails, so restore it from git before you retry.

## Know how the wiki starts

Wikantik is one Spring Boot application with an embedded Tomcat, packaged as `Wikantik.war`. It does not run in a separately installed servlet container. Spring Boot starts and configures the server ([ADR-0012](../adr/0012-spring-boot-runtime.md)), and Spring MVC calls the endpoints ([ADR-0014](../adr/0014-rest-on-spring-mvc.md)). `WikiBootstrapServletContextListener` loads the settings, and the first listener that asks for the engine starts it.

The engine creates its own services, in a fixed order, and registers each as a Spring bean ([ADR-0013](../adr/0013-services-are-spring-beans.md)). `ManagerBeans` lists the managers in that order; `DataSourceSubsystemsBoot` lists the steps that need the database. A bean that Spring creates later can take `Engine`, `PageManager` and the like in its constructor. `getManager` answers `null` for a service that does not exist yet and never creates one. `EngineServiceLifecycle` closes the services; Spring does not.

Everything about the container is in `com.wikantik.boot` in `wikantik-war`:

| Class or file | What it holds |
|---------------|---------------|
| `WikantikApplication` | The main class |
| `WikiControllers` | Every controller. Each is created at its first request, with the engine as constructor argument |
| `SpringMvcConfig` | The dispatcher servlets that lead to the controllers, one for each set of container limits: uploads up to 50 MB, up to 200 MB, long polls, and all others |
| `WikiServlets`, `WikiFilters` | The sign-in servlets and the JSON error page; every filter. The order of the calls in `WikiFilters` is the order of the chain |
| `SecurityConfig` | The Spring Security chains for sign-in and access, response headers and CSRF. `WikiFilters` puts them at three places ([ADR-0015](../adr/0015-spring-security.md)) |
| `WikiContainer` | Listeners, error pages, session cookie, UTF-8, `Cache-Control: private`, client-address valve, JNDI |
| `WikiDatabase` | The connection pool, bound as `jdbc/WikiDatabase` from the `POSTGRES_*` environment variables |
| `DrainOnStop` | On SIGTERM, hands the lease over before the server stops (blue/green) |
| `src/main/resources/application.properties` | Port, threads, timeouts, access log, session settings |

To add an endpoint:

1. Write a class that extends `RestServletBase`, with `@RestController` and its URLs in `@RequestMapping` on the class. `/api/things/**` stands for the container's `/api/things/*`; path variables are not supported, so read the rest of the path from `getPathInfo()`.
2. Give it one method `doGet`, `doPost`, … per HTTP method, with `@GetMapping`, `@PostMapping`, … and the parameters `( HttpServletRequest, HttpServletResponse )`. It writes its answer itself, with `RestJson`.
3. Register it in `WikiControllers`. If it takes uploads or answers asynchronously, name it in `SpringMvcConfig` too.
4. Add it to `wikantik-war/src/main/surface/container-surface.json`.

A filter is registered in `WikiFilters` (a check of access goes into every chain of `SecurityConfig` it covers) and added to the same file. `ContainerSurfaceTest` compares the file with the running server, and fails for a controller that nobody registered. There is no `web.xml`. A new SPA route also goes into `SpaRoutes.SPA_PREFIXES` or `SPA_EXACT` (see [FrontendArchitecture.md](FrontendArchitecture.md)). The MCP and tool servers add their own access filters from their listeners.

`bin/wikantik-run.sh APP CONF_DIR` starts the application in the container image, on a workstation and in the integration tests; its header documents the arguments.

## Know the core components

- `WikiEngine` (`com.wikantik.WikiEngine`) is the central orchestrator and one instance per web application.
- `WikiContext` is the request-scoped object: current page, session, request state.
- `WikiSession` holds authentication state and principals and integrates with JAAS.
- Managers: each subsystem has an interface (in `wikantik-api`) and a default implementation, for example `PageManager`, `AttachmentManager`, `PluginManager`, `FilterManager`, `SearchManager`, `RenderingManager`.
- Providers abstract storage (`PageProvider`, `AttachmentProvider`, `SearchProvider`).
- Events (`wikantik-event`) let components react to page changes and user actions without direct references.
- Commands model UI actions; `CommandResolver` maps URLs to commands.

## Follow the rendering pipeline

1. `MarkdownParser` (`com.wikantik.parser.markdown`) converts Markdown to a Flexmark AST.
2. Page filters run before and after rendering.
3. Plugins insert dynamic content through `[{Plugin}]` syntax.
4. `MarkdownRenderer` (`com.wikantik.render.markdown`) produces HTML.

Render caches skip viewer-dependent output: a render that consults the caller's session sets `Context.VAR_VIEWER_SENSITIVE` and stays out of the shared caches.

## Keep the edge types apart

| Subsystem | Nodes and edges | Code | Surfaces |
|-----------|-----------------|------|----------|
| Page Graph | Pages; edges are real wikilinks parsed from page bodies. `canonical_id` and `cluster:` live beside it | `com.wikantik.pagegraph.*`, `com.wikantik.api.pagegraph` | `/page-graph`, `/admin/page-graph/*` |
| Citation edges | Derived: `cite://` claims in a source page grounded in a target section, parsed at save into the `citations` table | `com.wikantik.citation.*` | `/admin/drift/citations`, `list_stale_citations` |

Do not use the bare word "graph" in identifiers; say Page Graph or `pagegraph`. The Knowledge Graph (LLM-extracted entities) was removed in 2026-11; [PageGraphVsKnowledgeGraph](../wikantik-pages/PageGraphVsKnowledgeGraph.md) is the historical explainer.

## Count the HTTP surface

Counted from `container-surface.json`:

| Prefix | url-patterns | Distinct controllers |
|--------|--------------|--------------------------|
| `/api/*` | 41 | 38 |
| `/admin/*` | 39 | 32 |

The inventory holds 85 servlets and controllers with 99 url-patterns, 29 filters and 6 listeners in total; `ContainerSurfaceTest` asserts these totals. Recount with a script when you change it; do not edit these numbers without recounting.

## Find the design decisions

- ADRs live in `docs/adr/`; see [the ADR index](../adr/README.md). `CONTEXT.md` at the repository root is the domain glossary.
- [StructuralSpineDesign](../wikantik-pages/StructuralSpineDesign.md) describes the machine-queryable structural index. `Main` is an ordinary page; only an Admin may write it (`wikantik.systemPages.adminEditOnly`).
- [ADR-0009](../adr/0009-cluster-taxonomy-is-frontmatter-projection-not-filesystem-hierarchy.md) records that a cluster is a frontmatter projection, not a directory tree.
- Schema changes need a numbered migration under `bin/db/migrations/` (`V<NNN>__description.sql`, idempotent, DDL only); see `bin/db/migrations/README.md`.
- Configuration keys are declared in `wikantik-main/src/main/resources/ini/wikantik.properties`, and `ConfigSurfaceDriftTest` in `wikantik-war` fails the build on drift.
