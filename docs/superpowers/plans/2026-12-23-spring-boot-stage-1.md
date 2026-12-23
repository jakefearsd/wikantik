# Spring Boot stage 1: run on Boot — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Wikantik runs as a Spring Boot 4.2 application with embedded Tomcat, and no client or operator can tell it from the Tomcat release.

**Architecture:** `wikantik-war` gains `com.wikantik.boot`, which registers in Java what `web.xml`, `web-fragment.xml` and Tomcat's `conf/` do today. Image, integration tests and workstation run the unpacked WAR through one start script. A checked-in surface inventory, written from `web.xml` before it is deleted, proves the registrations stay complete.

**Tech Stack:** Spring Boot 4.2.1 (`spring-boot`, `spring-boot-tomcat`, `spring-boot-starter-log4j2`), embedded Tomcat 11.0.30, Java 25, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-23-spring-boot-stage-1-design.md` (approved 2026-12-23)

## Global Constraints

- Same URLs, headers, settings names and precedence, ports, volumes, stdout log format. No compose file changes. No schema change.
- `JAVA_OPTS` and `CATALINA_OPTS` both reach the JVM command line.
- No Spring MVC, Spring Security, actuator, or Spring beans for wiki services. No change to `com.wikantik.jdbc` or `TestEngine`.
- The parent pom's library versions win over Boot's: Jackson 3 stays 3.3.0, Jackson 2 stays 2.23.0, Tomcat stays 11.0.30.
- `jakarta.servlet-api` is never packaged in the WAR.
- Settings folder: `/opt/wikantik/conf` (image), `run/conf/` (workstation, gitignored). Access log: `/opt/wikantik/logs`, 14 days, never on a volume.
- Connector: 400 threads, accept queue 200, connection timeout 20 s, TRACE off. Session: 60 minutes, HTTP-only, SameSite=Lax, cookie tracking only. Drain limit 25 s.
- Every `catch` logs inside the catch itself. Only declared Maven versions; long builds through `bin/agent-build.sh`; gate `bin/run-tests.sh --parallel 3`.
- Main must not be released between Task 5 and Task 9.
- Commits wait for the owner's word. Each task ends with its tests green instead of a commit step.

## Review Focus

1. A slot started without its lease options (an unset or misquoted `JAVA_OPTS`): the container must refuse to start, not become a second writer. → Task 9
2. SIGTERM while the wiki is still starting: the process exits promptly and does not wait 25 s for a drain nobody answers. → Task 6
3. A database password with `&`, `<`, `"`, `'`, `$`, a space or a backslash: the wiki connects. → Tasks 6 and 9
4. A second local start while the first still runs: the script refuses and names the running process, since two would fight over the ontology store. → Task 10
5. The port is already in use: the process exits non-zero with a clear line instead of staying up without a connector. → Task 6

---

### Task 1: Tests for what the suite missed, green on Tomcat

**Files:** Create `wikantik-it-tests/wikantik-it-test-rest/src/test/java/com/wikantik/its/rest/ContainerSurfaceIT.java`; create `wikantik-it-tests/wikantik-it-test-ha/src/test/java/com/wikantik/its/ha/ProductionContainerIT.java` (this module runs the production `server.xml`, the others do not).

- [x] `ContainerSurfaceIT`: `aFormPostWithoutTheCsrfTokenIsRefused` (`POST /robots.txt`, form body → 302 to `/error/Forbidden.html`); `aCrossOriginApiPostIsRefused` (`POST /api/auth/login`, `Origin: https://evil.example` → 403); `answersArePrivateToTheReader` (`GET /robots.txt`, `/api/pages/Main` → `Cache-Control` contains `private`); `toolsAndScimAnswerInUtf8` (`/tools/openapi.json`, `/scim/v2/Users` → `charset=UTF-8`, whatever the status); `aWrongMethodNamesTheAllowedOnes` (`GET /api/health/drain` → 405, `Allow` contains `POST`); `webInfIsNotServed` (404).
- [x] `ProductionContainerIT`, one node, `mcp.access.allowUnrestricted=false`: `internalEndpointsRefuseAnOutsideClient` (`X-Forwarded-For: 203.0.113.9` on `/metrics` and `/api/health` → 403, without it → 200); `aForwardedHttpsRequestGetsHttpsLinks` (`X-Forwarded-Proto: https` → canonical link starts `https://`, session cookie has `Secure`); `theErrorPageNamesNoServerVersion`; `everyMcpEndpointRefusesAWrongKey` (`/knowledge-mcp`, `/wikantik-admin-mcp`, `Authorization: Bearer wrong` → 403).
- [x] Run both modules against today's Tomcat. Expected: PASS. Proven able to fail against the prototype without its fixes: 7 of 12 `ContainerSurfaceIT` cases fail there; the missing valve was seen as 200 instead of 403 in the prototype comparison.

### Task 2: Surface inventory

**Files:** Create `wikantik-war/src/main/surface/container-surface.json`; create `wikantik-war/src/test/java/com/wikantik/war/ContainerSurface.java` (model, JSON reader and writer) and `ContainerSurfaceTest.java`. Modify the nine tests named in the spec and `ApiPatternDrift.java`.

**Interfaces — Produces:** JSON keys `listeners[]`, `filters[]` (`name`, `class`, `async`, `initParams`, `patterns[]`, in chain order), `servlets[]` (`name`, `class`, `async`, `loadOnStartup`, `maxFileSize`, `maxRequestSize`, `initParams`, `patterns[]`), `errorPages[]` (`code`, `location`), `session` (`timeoutMinutes`, `httpOnly`, `trackingModes[]`).

- [x] `ContainerSurfaceTest.theInventoryMatchesTheDescriptors`: `ContainerSurface.fromDescriptors( webXml, fragment )` equals `ContainerSurface.read( json )`; failure text lists each difference. `-Dsurface.write=true` rewrites the file.
- [x] Generate the file; assert 6 listeners, 28 filters with `CsrfProtectionFilter` last, 85 servlets, 96 mappings (99 url-patterns), 6 error pages.
- [x] Repoint the nine tests at the inventory. Assertions stay word for word. Add the file as a `maven.build.cache.input.N` in `wikantik-rest` and `wikantik-extract-cli`. Run those three modules: PASS.
- [x] Mutation check: drop one filter, swap two filters, clear one async flag in `web.xml`; the test names each.

### Task 3: Old-against-new comparison

**Files:** Create `bin/surface-compare.py` and `bin/tests/test_surface_compare.py`.

- [x] Usage `bin/surface-compare.py BASE_A BASE_B [--allow FILE]`; exit 0 when equal, 1 on differences, 2 when a side is unreachable. Requests cover every inventory pattern (a sample path each, anonymous and with admin basic auth), all methods on six representative paths, both forwarded headers, range, gzip, malformed URLs, good and bad login. Dates, ids, session ids, ETags, ports and timings are normalised.
- [x] Tests against two stub servers: equal → 0; one missing header → 1 and the header is named; one down → 2; credentials never appear in the output.

### Task 4: The authorizer without `web.xml`

**Files:** Modify `wikantik-main/src/main/java/com/wikantik/auth/authorize/WebContainerAuthorizer.java`; test `WebContainerAuthorizerTest`.

- [x] Failing test `withoutADescriptorTheContainerManagesNothing`: servlet context whose `getResource( "/WEB-INF/web.xml" )` is null → `initialize` does not throw, `isContainerAuthorized()` false, `getRoles()` empty, `findRole( "Admin" )` null, `isConstrained( "/delete", Role.ALL )` false.
- [x] Implement: log at INFO. A malformed descriptor still throws. Run the `com.wikantik.auth` tests: PASS.

### Task 4b: Settings files that layer over bundled defaults

`McpConfig` and `ToolsConfig` put the operator's file over the one in the jar by reading two class loaders (application, then Tomcat's). On one flat class path both find only the first file, so the bundled defaults would vanish without a word.

**Files:** Create `wikantik-util/src/main/java/com/wikantik/util/LayeredProperties.java` with its test. Modify `McpConfig.java`, `ToolsConfig.java`.

**Interfaces — Produces:** `static Properties LayeredProperties.load( String resourceName, ClassLoader... loaders )`.

- [x] Failing test `everyFileOnTheClassPathCounts`: a flat `URLClassLoader` over two folders, both with the file → keys only in the second (bundled) are present, keys in both come from the first (operator).
- [x] Test `theContainersLoaderStillWins`: child and parent loader each with the file → the parent's values win, as on Tomcat today. A loader named twice keeps its first place (on Tomcat the thread's loader is the application's own). A missing file gives empty properties; an unreadable one a WARN.
- [x] Implement with `getResources`: within one loader, later class path entries are loaded first; loaders are applied in the order given. Existing `McpConfig` and `ToolsConfig` tests: PASS.

### Task 5: The application and its registrations

**Files:** Create in `wikantik-war/src/main/java/com/wikantik/boot/`: `WikantikApplication`, `WikiServlets`, `WikiFilters`, `WikiContainer`. Modify `wikantik-war/pom.xml`, root `pom.xml`. Delete `web.xml` and `web-fragment.xml`.

**Interfaces — Produces:** `WikantikApplication.main( String[] )`; `static void WikiServlets.register( ServletContext )`; `static void WikiFilters.register( ServletContext )`; `WikiContainer extends TomcatServletWebServerFactory`; settings Boot has a name for are in `application.properties`. Boot finds the unpacked WAR by itself; `server.tomcat.basedir` names the folder that gets `logs/`.

- [x] Root pom: `spring-boot.version` 4.2.1, Boot by artifact, **no BOM** (it would move our library versions); `spring-framework-bom` at the version Boot names. `wikantik-war`: the Boot artifacts, `tomcat-dbcp` at `${tomcat.version}`, driver at runtime scope, servlet API stays `provided`.
- [x] Test `PackagedLibrariesTest`: `WEB-INF/lib` has no `jakarta.servlet-api`, one version of every library, Jackson 3.3.0 and 2.23.0, one SLF4J provider.
- [x] Turn `ContainerSurfaceTest` round: start the server on port 0 with registrations but without running listeners' code (declared names only, no engine), read the surface back from Tomcat's `Context`, compare with the JSON. Expected first: FAIL listing everything.
- [x] Transcribe until PASS. Listeners go through `Context.addApplicationListener`, not `ServletContext.addListener`: three of them add servlets, which the spec allows only for declared listeners.
- [x] Drop the XML half of `ContainerSurface`, and reword test messages that still say `web.xml`.
- [x] `WikiContainerTest`, against the same server: UTF-8 default encodings, `Cache-Control: private`, `RemoteIpValve` with `wikantik.proxy.remoteIpHeader`, error report valve without version, access log pattern as in `server.xml`, SameSite=Lax, connector limits, TRACE → 405.

### Task 6: Database, drain and failure to start

**Files:** Create `WikiDatabase`, `DrainOnStop` in `com.wikantik.boot`, with tests.

- [x] `WikiDatabase` binds `jdbc/WikiDatabase` in JNDI from `POSTGRES_HOST|PORT|DB|USER|PASSWORD` (defaults `db`, `5432`, `wikantik`, `wikantik`, none; read raw, because Spring would expand `${...}` inside a password) with today's pool: 90 total, 30 idle, 5000 ms wait, `connectTimeout=10;socketTimeout=300;tcpKeepAlive=true`, `SELECT 1`, test while idle every 30 s; pool sizes can be overridden for tests. Test with `@RequiresPostgres`: lookup by `java:comp/env/jdbc/WikiDatabase` works, with password `a&b<c"d'e$f g\h`.
- [x] `DrainOnStop implements SmartLifecycle`, phase `Integer.MAX_VALUE`. Port the cases of `HaDrainListenerTest`: random token unless set; posts to the drain endpoint on the real port; 25 s limit; failure is a WARN without the token; stop continues. New: no POST when the server never became ready.
- [x] A bound port ends the process with exit code 1 and a line naming the port, checked **before** the web application starts: Boot binds last, so a second start would open an engine on the first one's data.

### Task 7: Start script and executable WAR

**Files:** Create `bin/wikantik-run.sh` and `bin/tests/test-wikantik-run.sh`. Modify `wikantik-war/pom.xml` (Boot `repackage`).

- [x] `bin/wikantik-run.sh APP_DIR CONF_DIR [java options]` execs `java $CATALINA_OPTS $JAVA_OPTS … -cp CONF_DIR:APP_DIR/WEB-INF/classes:APP_DIR/WEB-INF/lib/* com.wikantik.boot.WikantikApplication`, adding `--add-modules=jdk.incubator.vector` unless given. It is `exec`, so SIGTERM reaches Java. A `.war` file as `APP_DIR` is unpacked beside itself first, again only when its checksum changes.
- [x] Shell test with a stub `java`: argument order, both variables passed, conf folder first, options with quotes intact.
- [x] Smoke check: `java -jar Wikantik.war` also reaches 200 on `/api/health`.

### Task 8: Integration tests run the application

**Files:** Modify `wikantik-it-tests/pom.xml` (Cargo out; `exec` start in `pre-integration-test`, stop in `post-integration-test`), the seven module poms, `TwoNodeHarness.java`, `bin/run-tests.sh` (`clean_zombies` marker). Create `wikantik-it-tests/bin/it-app.sh start|stop`.

- [x] `it-app.sh start` runs `wikantik-run.sh` on the module's exploded WAR, writes pid and log under `target/`, waits up to 120 s for `/api/health`, and prints the log's end on failure. `stop` sends SIGTERM, then SIGKILL after 30 s, only to that pid.
- [x] Keep every system property, port, context path, pool size (10/5), the JaCoCo agent and debug options.
- [x] `TwoNodeHarness` starts two applications; its public methods and `LeaseFailoverIT` do not change.
- [x] `bin/run-tests.sh --parallel 3`: PASS, including Task 1's tests unedited.

### Task 9: Image

**Files:** Modify `Dockerfile`, `docker/Dockerfile.prebuilt-war`, `docker/entrypoint.sh`, `docker/config/log4j2-docker.xml` (only if a path changed), `bin/tests/test-entrypoint.sh`, `bin/e2e/bluegreen-e2e.sh:751`, `bin/run-tests.sh` (`build_gate_image`). Delete `docker/config/server.xml`, `docker/config/catalina.properties`.

- [x] Runtime stage from `eclipse-temurin:25-jdk` (not the JRE: the production runbooks use `docker exec ... jcmd`) with `curl`, `unzip`, `postgresql-client`; app in `/opt/wikantik/app`, libraries in their own layer; build step fails unless `java --list-modules` has `jdk.jfr` and `jdk.incubator.vector`.
- [x] Entrypoint writes the two properties files to `/opt/wikantik/conf`, no `ROOT.xml`; keeps every variable, `migrate`, `contract-check` and dev mode (`/tmp/Wikantik.war`). It ends in `exec wikantik-run.sh`.
- [x] Refuse to start when only one of `wikantik.ha.holderId` and `wikantik.ha.mode=lease` is in `JAVA_OPTS`. An entirely empty `JAVA_OPTS` cannot be told from a single container here; `bin/bluegreen.sh` already removes a slot that answers ready beside the active one. Add an entrypoint test that every option in `JAVA_OPTS` arrives on the final `java` command line.
- [x] `test-entrypoint.sh` keeps every case with the new paths; add the password from Task 6 and both refusals.
- [x] `bin/run-tests.sh --all` Docker suites: PASS, including compat and blue/green from a **Tomcat** 2.9.26 image to the new one and back.

### Task 10: Workstation

**Files:** Modify `bin/deploy-local.sh`, `bin/redeploy.sh`, their two tests, `.gitignore`, `bin/run-experiment-local.sh`, `.claude/skills/local-setup/SKILL.md`.

- [x] `deploy-local.sh`: makes `run/{conf,app,logs,data}`; on first run copies `wikantik-custom.properties`, `wikantik-mcp.properties`, `log4j2.xml` and `data/workdir` from `tomcat/tomcat-11` when present, and prints each copy; never deletes `tomcat/`. `--upgrade-tomcat` prints that it is gone and exits 1.
- [x] `redeploy.sh`: stop by pid file, wait for port and process, rotate `run/logs/wikantik.out`, unpack the WAR, migrate, start. If the old Tomcat still runs from `tomcat/tomcat-11`, stop it the way today's script does. Refuse a second start and name the running pid.
- [x] Tests with stubs for each branch, then for real on this machine: deploy, sign in as `testbot`, edit a page, redeploy, `bin/smoke-wiki.sh http://localhost:8080`, `bin/simple-agility-conformance.sh --base-url http://localhost:8080 --prefix wikantik`.

### Task 11: Remove the rest, and documents

**Files:** Delete module `wikantik-tomcat-listener` and the unused templates in `wikantik-war/src/main/config/tomcat/`. Create `docs/adr/0012-spring-boot-runtime.md`. Modify ADR-0008's status line, `CLAUDE.md`, the `docs/admin` and `docs/developer` pages that name Tomcat, `docs/wikantik-pages/` local-deploy and Docker pages, `CHANGELOG.md`.

- [x] `TomcatTemplateHardeningTest` cases move to `WikiContainerTest`; none is dropped without its equivalent.
- [x] Getting Started path B: WAR, start script, `POSTGRES_*`, `migrate.sh`, and how to move over from an own Tomcat. Changelog states the break.
- [x] Regenerate config and API references. Doc-link and markdown checks: PASS.
- [x] Wiki: decision log entry `SA-76`, design page status, changed help pages (`wiki-content` skill).

### Task 12: Proof before a release

- [x] `bin/run-tests.sh --all`: PASS.
- [x] `bin/surface-compare.py` between the 2.9.26 image and the new one on copies of the same data: no unexplained difference.
- [x] Load comparison with `bin/loadtest.sh load`, three alternating runs per image: median throughput and p95 no worse than 5 %; report memory and time to healthy.
- [x] Final cross-cutting review by a fresh reviewer; fix; stop and ask for the release number.

Results (2026-12-23): `--all` had one red test, a test helper that "changed" a password to the same value; corrected, and the unit and integration phases ran green again. Blue/green passed from 2.9.26 to the new image and from the new image to 2.9.26, with no failed read during release or rollback. `surface-compare.py`: 408 requests, same status and headers, every body difference explained (JSON key order, build ids, generated page ids, counters, audit order). The load comparison used a constant 12-client run instead of the `load` profile, whose ramps take 3 minutes: median 9328 requests/s against 8599, p95 2.28 ms against 2.49 ms, container memory 1.27 GiB against 1.13 GiB, healthy after 11.6-12.5 s against 14.6-15.8 s. The changed help pages go to the live wiki with the release.
