# Spring Boot migration, stage 1: run on Boot — design

Status: **approved by the owner on 2026-12-23**, including decision 1. Nothing is built yet. Checked once by an independent
reader against the code; its five findings are worked in. A throwaway prototype was built and measured
first; its results are in "What the prototype showed". Its code is not the starting point for the build.

## Intent

Bring Wikantik onto the stack Pressroom runs on (Spring Boot 4.2, embedded Tomcat, one executable WAR), so the Simple
Agility Java products share one way to build, configure, start and operate. The whole migration has four stages:

1. **Run on Boot (this document).** Same servlets, filters, URLs and settings. Only the thing that starts them changes.
2. Spring creates and connects the wiki's services, replacing the service registry.
3. The REST servlets become Spring MVC controllers, in batches.
4. Sign-in moves to Spring Security, after the Keycloak switch. Wiki page permissions stay.

Each stage ships as a normal release and can be the last one for a while. Each later stage gets its own design.

## Goals

1. A reader, an API client, an MCP agent, a SCIM client and an operator cannot tell the release apart from the one before
   it, except where "Decisions for the owner" says so.
2. The release installs through `bin/deploy-release.sh` into the spare slot, with the Tomcat version warm beside it, and
   `bin/remote.sh rollback` goes back to Tomcat. No schema change.
3. One way to run the wiki: the image, the workstation and the integration tests all start the same application.
4. A servlet, filter, mapping or container setting that goes missing fails a unit test, not production.

## Non-goals

- No Spring beans for wiki services, no Spring MVC, no Spring Security, no actuator. Those are stages 2 to 4.
- No URL, header, setting, port, volume or log-format changes.
- No change to `com.wikantik.jdbc` or `TestEngine`. Existing tests keep their assertions; the nine that read `web.xml`
  (five in `wikantik-war`, three in `wikantik-rest`, one in `wikantik-extract-cli`) read the surface inventory instead.

## What the prototype showed

The 2.9.26 WAR's unchanged classes ran inside Boot 4.2.1 with embedded Tomcat 11.0.30, the version used today.

| Check | Result |
|---|---|
| REST integration suite, unchanged, 444 tests | all pass, unpacked and as an executable WAR (two tests needed a rerun because of how the prototype's page folder was laid out) |
| 197 requests compared with today's WAR on Tomcat under the production `server.xml`: status, headers, body | no real difference once the items below were fixed |
| Planned handover between two lease-mode nodes (SIGTERM to the active one) | spare active after 2.6 s; drain answered in 2.2 s (suite's bound: 15 s) |
| Hard kill of the active node | spare active after 14.6 s, with a 15 s lease |
| Time to healthy, measured once each on the workstation | 3.2 s unpacked, 5.3 s as a nested WAR, 5.4 s on Tomcat |

**Boot ignores `web.xml`, `web-fragment.xml` and Tomcat's own `conf/` files.** A plain port therefore lost these, and
**the 444 integration tests passed without the first two**:

| Lost | Effect | Provided today by |
|---|---|---|
| CSRF filter | cross-site form posts accepted | `wikantik-http/.../META-INF/web-fragment.xml` |
| Real client address | `/metrics` and `/api/health` answered 200 to an outside address (today 403); links used `http` | `RemoteIpValve` in `docker/config/server.xml` |
| Three startup listeners | both MCP servers and the tool server did not start | `<listener>` in `web.xml`: the servlet spec lets only declared listeners add servlets |
| `Cache-Control: private` on most answers | a shared cache could keep them | the `security-constraint` in `web.xml` |
| UTF-8 as the default encoding | `/tools` and `/scim` answered in ISO-8859-1 | Tomcat's `conf/web.xml` |
| JNDI | no database | off by default in embedded Tomcat |

Also learned:

- **The wiki itself reads `web.xml`.** `WebContainerAuthorizer`, the default authorizer, parses it at startup and refuses to
  start without it. The prototype did not show this, because its web root still had the file; the design review found it.

- Boot's version list changes our libraries (Jackson 3 from 3.3.0 to 3.1.9, Jackson 2 annotations and date support to 2.21).
- `jakarta.servlet-api` must not be packaged: embedded Tomcat has its own copy of those classes.
- Settings files work unchanged when their folder comes before the WAR on the class path.

## Approaches considered

- **A. Executable application, registrations in Java (chosen).** What Pressroom does. `web.xml` goes away; servlets and
  filters are registered in one Java class. Tomcat becomes a library. One way to run everywhere.
- **B. Boot inside the existing Tomcat image.** The smallest change: keep `web.xml`, `server.xml`, Cargo and every script,
  and start a Spring context next to the engine. It would let stages 2 to 4 proceed, but leaves two container setups to
  understand across the products, which is the thing this migration is meant to end.
- **C. Read `web.xml` at startup, as the prototype did.** Quick, and nothing to transcribe, but it keeps a file that looks
  like it configures the container and does not. That is how the CSRF filter was lost.

The owner asked for "similar to how Pressroom is built"; that is A.

## Design

### Application

- `wikantik-war` becomes the application module, new package `com.wikantik.boot`:
  - `WikantikApplication`: the main class. Auto-configuration is limited to what the embedded server needs.
  - `WikiServlets` and `WikiFilters`: every servlet and filter, transcribed from `web.xml` and the fragment. Filters are
    **one ordered list**; its order is the chain's order, with `CsrfProtectionFilter` last, where Tomcat puts a
    fragment's filter today. Each of today's 28 declared filters has exactly one mapping, so a list expresses it fully.
    The access filters the MCP and tool servers add themselves at startup still run after all of them, as today.
  - `WikiContainer`: listeners (declared on the Tomcat context, not added from code), error pages, session cookie
    (HTTP-only, SameSite=Lax, cookie tracking only, 60 minutes), UTF-8 defaults, the constraint that yields
    `Cache-Control: private`, the client-address valve, the access log, the error-report valve (no version, no stack
    trace), the connector limits from `server.xml` (400 threads, queue of 200, 20 s timeout), and JNDI
    `jdbc/WikiDatabase` with today's pool settings.
  - `DrainOnStop`: replaces `HaDrainListener`. Stops before everything else, while the connector still answers; same
    endpoint, token and 25 s limit; a failure is a WARN and the stop continues.
- `web.xml`, `web-fragment.xml`, the module `wikantik-tomcat-listener`, `docker/config/server.xml` and
  `docker/config/catalina.properties` are deleted. The engine still starts from `WikiBootstrapServletContextListener`.
- `WebContainerAuthorizer` treats a missing `web.xml` as "the container manages no roles and no sign-in", which is what it
  concludes from today's file. Container-managed sign-in, which needs an edited `web.xml`, is no longer possible
  (part of decision 1).
- The parent pom keeps deciding library versions. Boot's list only supplies Boot's and Spring's own.

### Settings

- `wikantik-custom.properties`, `wikantik-mcp.properties`, `log4j2.xml` and the cascade files keep their names, contents
  and precedence. Their folder moves from Tomcat's `lib/` to `/opt/wikantik/conf` in the image and `run/conf/` (gitignored)
  on the workstation. `deploy-local.sh` copies the existing local files over once and says so.
- **`JAVA_OPTS` and `CATALINA_OPTS` keep working**, although the second name no longer means anything. Production's private
  clusters and each slot's lease options arrive through `JAVA_OPTS`; ignoring it would open private pages and start two
  writers. The entrypoint also refuses to start if a slot is configured but no lease option reaches the command line.
- The access log keeps its name, format and 14 days, and stays inside the container as today; only its folder changes, to
  `/opt/wikantik/logs`. It is not put on a volume, because it holds client addresses. Its one reader is the blue/green e2e
  script. jakemon reads the proxy's log, which does not change.
- Database credentials come from the same `POSTGRES_*` variables. They are no longer written to a file.

### Image

- Base `eclipse-temurin:25-jre`, as Pressroom, plus the packages the entrypoint uses. The application is unpacked in the
  image rather than run as one nested file: it starts faster, and Docker reuses the library layer between releases.
- Unchanged: port 8080, volumes, paths under `/var/wikantik`, health check, `migrate` and `contract-check` commands, stop
  period, lease label, log format on stdout. No compose file changes, so both slots and `rollback` work across the change.
- The profiling endpoint needs flight recording from the runtime image; the build checks that it is there.

### Workstation and tests

- `bin/deploy-local.sh` and `bin/redeploy.sh` keep their names and options but run the application as a process with a pid
  file. `--upgrade-tomcat` goes away. The old `tomcat/` folder is left alone; the owner deletes it.
- One start script does the starting on the workstation and for self-hosters: it puts the settings folder ahead of the WAR
  on the class path, which plain `java -jar` cannot do.
- Integration tests start the application instead of Cargo. The per-module ports, database, context path and settings stay,
  so the test classes do not change. `TwoNodeHarness` starts two applications.

### Guards

1. **Surface inventory.** Before `web.xml` is deleted, a test writes what the descriptors make Tomcat register (servlets,
   mappings, filters in order, async flags, upload limits, init parameters, listeners, error pages, session settings) to a
   checked-in file. From then on a unit test starts the container without the wiki engine and compares. An intended change edits the
   file in the same commit. What the MCP and tool servers register from code needs
   the engine, so it is outside this test: that code does not change, the inventory proves its listeners are declared, and
   guard 2 checks the result.
2. **New integration tests** for what the suite missed: a cross-site form post is refused; an outside client address gets
   403 from `/metrics` and `/api/health`; `Cache-Control: private`; UTF-8 on `/tools` and `/scim`; each MCP endpoint and
   the tool server refuses a wrong key. They are written against
   today's Tomcat first and must pass there.
3. **Old against new.** A script sends about 200 requests to the previous release's image and the new one and reports every
   difference in status, headers and body. It runs once by hand before the release, and stays for stages 2 to 4.

## Delivery

Guards 1 and 2 land on main first, against Tomcat. Then the application, then tests, image and scripts, then the deletions.
Main must not be released between the application landing and the image change; everything else is releasable at any point.
The release gate is `bin/run-tests.sh --all`, including the two-slot, SCIM and version-compatibility suites, plus guard 3.

A new decision record (ADR-0012) replaces the "no DI framework" sentence of ADR-0008; the rest of ADR-0008 holds until
stage 2. A `SimpleAgilityDecisionLog` entry records that Wikantik joins the shared Boot stack. Install, operations and
configuration pages are updated in the same release.

## Risks

| Risk | Answer |
|---|---|
| Something in the container setup is missed | guards 1 to 3 |
| Different behaviour under load | the load test against both images before the release; the spare stays on Tomcat for the first days |
| A host reboot promotes the spare | the spare is the previous release and serves normally; both use the same schema |
| Self-hosters running their own Tomcat | decision 1 |

## Decisions for the owner

1. **Drop support for putting the WAR into your own Tomcat.** The GitHub release offers `Wikantik.war`, and the Getting
   Started guide has a "bare-metal Tomcat" path. Recommended: path B becomes the same WAR plus the start script, with the
   `POSTGRES_*` variables for the database and `bin/db/migrate.sh` run by hand as today. To upgrade, a self-hoster copies
   the two properties files out of Tomcat's `lib/` and moves the database settings from the context XML to the variables.
   The release notes say so. Keeping both ways means keeping `web.xml`, and with it approach B's double setup.
2. **Release number.** Asked when the release is cut. Because of decision 1 a new minor or major version fits better than a
   patch.

## Left to the builder

Class layout inside `com.wikantik.boot`, how the integration tests start and stop the process, the form of the inventory
file, and the exact list of auto-configurations.
