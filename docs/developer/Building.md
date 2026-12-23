# Building Wikantik

This page is for developers who build Wikantik from source. It covers the tool versions you need, the Maven build variants, long-build handling for agents and scripts, the frontend build, and the local deploy loop. For the test commands see [Testing.md](Testing.md).

## Check the prerequisites

| Tool | Version | Source |
|------|---------|--------|
| Java (JDK) | 25 | `jdk.version` in the root `pom.xml`; the `Dockerfile` builds on `maven:3.9-eclipse-temurin-25` |
| Maven | 3.9+ recommended; the enforcer floor is 3.5 (`maven.version` in the root `pom.xml`) | `mvn -version` |
| Node.js + npm | 20.19+ (or 22.12+) for Vite 8; CI, releases and the Docker build stage use Node 24 (active LTS) | `.github/workflows/` |
| PostgreSQL + pgvector | 15+ for local deployment; tests and `docker-compose.yml` use the `pgvector/pgvector:0.8.7-pg19` image | `PostgresTestDb`, `docker-compose.yml` |
| Docker | any recent version; needed for database-backed unit tests, the IT phase and the embedder | see [Testing.md](Testing.md) |
| Spring Boot, embedded Tomcat | 4.2.1 and 11.0.30, both inside the WAR; Maven downloads them, nothing to install | `spring-boot.version`, `spring.version`, `tomcat.version` in the root `pom.xml` |

## Build the project

Run these from the repository root.

```bash
# Standard build: compiles, runs the unit tests, installs artifacts
mvn clean install

# Skip running tests but still compile them and build the test-jars
mvn clean install -DskipTests

# Unit tests only, parallel build (do not use -T for integration tests)
mvn clean install -T 1C -DskipITs
```

The root pom's `defaultGoal` is `verify apache-rat:check`, so a bare `mvn` runs `verify` without an implicit `clean`.

### Use -DskipTests, not -Dmaven.test.skip

Use `-DskipTests`. `-Dmaven.test.skip` also skips building `wikantik-main`'s test-jar, which `wikantik-tools`, `wikantik-admin-mcp`, `wikantik-knowledge` and the IT modules depend on. A full-reactor build then fails with "could not resolve ...:jar:tests", most often right after a version bump when no test-jar is cached in `~/.m2`.

### Control unit-test forking

Unit tests in `wikantik-main` and `wikantik-rest` run across forked JVMs. `wikantik.surefire.forkCount` defaults to `0.5C` in the root pom. Force a sequential run when you suspect a cross-test interaction:

```bash
mvn test -Dwikantik.surefire.forkCount=1
```

### Run a single test

Name the module with `-pl`. Without it Maven runs the filter in every module, and the first module that has no matching test fails the build.

```bash
mvn test -pl wikantik-main -Dtest=MarkdownRendererTest
mvn test -pl wikantik-main -Dtest=MarkdownRendererTest#testMarkupSimpleMarkdown
mvn test -pl wikantik-main -Dtest=MarkdownRendererTest -q   # quiet output
```

## Run long builds through agent-build.sh

Any Maven run that can exceed about five minutes (the full unit build, the IT reactor) goes through `bin/agent-build.sh`. A bare foreground call is killed at the agent tool's roughly ten-minute cap, and a bare `nohup mvn -q ... &` leaves a log where success and a crash look the same.

```bash
bin/agent-build.sh start unit -- mvn clean install -DskipITs
bin/agent-build.sh status unit      # RUNNING | SUCCESS | FAILED | KILLED
bin/agent-build.sh wait unit 540    # bounded block; exit 0 = success, 1 = failed/killed, 2 = still running
bin/agent-build.sh tail unit 30     # last 30 log lines
```

The script detaches the build into its own session, writes `.build-logs/<name>.log`, appends an `EXIT=<code>` sentinel, and unsets `WIKANTIK_*` environment variables in the child (the test suite requires them unset). Poll `status` or `wait` until the build ends; nothing resumes an idle agent.

## Build the frontend

The WAR build builds the React SPA for you: `wikantik-war/pom.xml` runs `npm ci --no-audit --no-fund --ignore-scripts` and then `npm run build` in `wikantik-frontend` through `exec-maven-plugin`, and bundles `dist/` into the WAR. To work on the SPA alone:

```bash
cd wikantik-frontend
npm ci
npm run dev        # Vite dev server on http://localhost:5173/, proxying /api, /attach, /admin to localhost:8080
npm run build
npm run lint
npm run test:coverage
```

See [FrontendArchitecture.md](FrontendArchitecture.md) for the SPA layout.

## Deploy and iterate locally

The local wiki runs from the gitignored `run/` folder of the checkout:

| Path | What it holds |
|------|---------------|
| `run/conf/` | `wikantik-custom.properties`, `wikantik-mcp.properties`, `log4j2.xml`. This folder comes first on the class path |
| `run/data/` | Search index and ontology store |
| `run/Wikantik.war` | The installed WAR, unpacked beside it on start |
| `run/logs/` | `wikantik.out` (console; the previous run's is `wikantik.out.old`), `wikantik.log`, `security.log`, `access.<date>.log` |

Database settings come from `.env` (`POSTGRES_*`). The database setup is in [PostgreSQL](../admin/PostgreSQL.md).

For the first deploy, `bin/deploy-local.sh` creates the missing settings files from the templates in `wikantik-war/src/main/config/local/` (it never overwrites one), installs the WAR, runs `bin/db/migrate.sh`, seeds the admin account and starts the wiki on http://localhost:8080/. If `.env` is missing it copies `.env.example` and exits so you can set `POSTGRES_PASSWORD`. A checkout that still has a `tomcat/tomcat-11` folder gets its settings and search index copied from there on the first run.

```bash
mvn clean install -DskipTests -T 1C
bin/deploy-local.sh
```

For the routine loop after that, `bin/redeploy.sh` stops the wiki, installs the new WAR, applies pending migrations and starts it.

```bash
mvn clean install -DskipTests -T 1C
bin/redeploy.sh
```

`bin/local-app.sh start|stop|restart|status|install-war|migrate` does the single steps. After editing a file in `run/conf/`, run `bin/local-app.sh restart`.

To debug, start with the JDWP agent and attach your IDE to port 5005:

```bash
JAVA_OPTS='-agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=localhost:5005' bin/local-app.sh restart
```

## Run other build tools

```bash
mvn clean install -Pcoverage -DskipITs     # JaCoCo report plus the per-module line-coverage floor check
mvn pmd:check -Pcomplexity-gate            # complexity ratchet (see CodeQuality.md)
mvn javadoc:javadoc                        # Javadocs
bin/site.sh                                # code-health site into target/staging/index.html
```

`mvn apache-rat:check` is informational only; a red result is not a regression to chase.
