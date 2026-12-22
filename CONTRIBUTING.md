# Contributing to Wikantik

Wikantik is in active development and welcomes contributions: bug reports,
documentation improvements, code and design feedback. This file is the short
version. For details, see [`docs/developer/Building.md`](docs/developer/Building.md)
(build and local deploy), [`docs/developer/Testing.md`](docs/developer/Testing.md)
(unit and integration tests, the pre-commit gate) and
[`docs/developer/Architecture.md`](docs/developer/Architecture.md) (module map and
dependency rules). [`CLAUDE.md`](CLAUDE.md) holds the working rules for AI coding agents.

## Ways to contribute

- **Report a bug.** Open an issue using the bug template. Please include
  the version (commit SHA or release tag), the OS + Java + PostgreSQL
  versions, the failing command, and the full error / stack trace.
- **Suggest a feature.** Open a feature-request issue describing the
  problem you're trying to solve and how you'd want it solved. Concrete
  use cases beat abstract design.
- **Improve docs.** Anything under `docs/` is fair game, including the
  `wikantik-pages/` subset — a mirror of the production wiki corpus
  (not a live copy of it; the two diverge over time). PRs that fix
  factual drift between the docs and the running code are especially
  welcome.
- **Submit code.** See the development workflow below.

## Reporting security vulnerabilities

Please **do not** open a public issue. See [`SECURITY.md`](SECURITY.md)
for the disclosure process.

## Development workflow

### Prerequisites

- Java 25+, Maven 3.9+ (recommended; the build enforces a floor of 3.5),
  Node 20.19+ (or 22.12+), PostgreSQL 15+ with pgvector 0.5+, and Docker.
  Docker is optional for building, but the database tests and the whole
  integration-test phase need it.

[`docs/developer/Building.md`](docs/developer/Building.md#check-the-prerequisites)
lists the tool versions, and [`docs/admin/PostgreSQL.md`](docs/admin/PostgreSQL.md)
shows how to install PostgreSQL and pgvector.

### Setting up

```bash
git clone https://github.com/jakefearsd/wikantik.git
cd wikantik
cp .env.example .env     # set POSTGRES_PASSWORD to the DB_APP_PASSWORD you use below
sudo -u postgres DB_NAME=wikantik DB_APP_USER=wikantik \
    DB_APP_PASSWORD='<password>' bin/db/install-fresh.sh --no-migrate-role
mvn clean install -DskipTests -T 1C
bin/deploy-local.sh      # configures and starts Tomcat 11 under tomcat/
# http://localhost:8080/  -  admin / admin123; you must choose a new password
```

If `.env` is missing, `bin/deploy-local.sh` creates it from the template and
stops so you can set `POSTGRES_PASSWORD`. By default it also starts a local
embedding container through Docker; set `WIKANTIK_LOCAL_EMBEDDINGS=false` in
`.env` to skip that and work with BM25 search only. After the first run,
`mvn clean install -DskipTests -T 1C` followed by `bin/redeploy.sh` is the fast
loop. The full guide is
[`docs/admin/GettingStartedGuide.md`](docs/admin/GettingStartedGuide.md) (Path B), and
[`docs/admin/PostgreSQL.md`](docs/admin/PostgreSQL.md) covers the database. For a
container-based loop see `bin/container.sh --help`.

### Tests

The full test guide is [`docs/developer/Testing.md`](docs/developer/Testing.md).

```bash
# Unit tests (parallel, fast)
mvn clean install -T 1C -DskipITs

# Single test class (name its module, or Maven searches every module)
mvn test -pl wikantik-main -Dtest=MarkdownRendererTest

# Single test method
mvn test -pl wikantik-main -Dtest=MarkdownRendererTest#testMarkupSimpleMarkdown

# Canonical pre-commit gate: unit phase, static checks, 3-wide parallel IT phase
bin/run-tests.sh --parallel 3

# Sequential IT fallback (e.g. when diagnosing a suspected cross-module issue)
bin/run-tests.sh
```

Integration tests stand up an ephemeral PostgreSQL+pgvector container per
module via `fabric8:docker-maven-plugin`. Parallel IT execution is
supported *only* through `bin/run-tests.sh --parallel N`: its single
reactor gives every IT module a build-helper-reserved free port set and a
uniquely-named pgvector container so they can't collide. Don't bolt `-T`
onto a raw `mvn clean install -Pintegration-tests` invocation yourself, and
keep N at 3 or below, because wider runs make a workstation unusable. The
dense-retrieval IT module needs an embedding model; `bin/run-tests.sh` starts a
local CPU container for it, or uses the Ollama server named by `IT_EMBED_URL`
(environment or `.env`).

### Code conventions

- **Tests first.** Add a failing test that pins the bug or new behaviour
  before the fix/feature. The test must fail without your change and
  pass with it.
- **Never swallow exceptions** with empty catch blocks — always at least
  `LOG.warn()` with context.
- **Migrations are versioned and idempotent.** Every commit that
  changes the schema adds the next `bin/db/migrations/V<NNN>__<desc>.sql`
  with `CREATE TABLE IF NOT EXISTS`, `ADD COLUMN IF NOT EXISTS`, etc.
  Data backfills go in `bin/db/one-shots/` (not in `Vxxx`).
  See [`bin/db/migrations/README.md`](bin/db/migrations/README.md).
- **`bin/` scripts have `--help`.** When adding or modifying a script,
  keep its top-of-file docstring accurate — it's what `--help` prints.
- **Don't commit generated files.** `target/` is gitignored; `tomcat/` is
  local-only.

### Pull requests

1. Branch from `main`.
2. Squash commits into a logical set; each commit message should
   explain *why* the change matters, not just what.
3. Run the gate before opening: `bin/run-tests.sh --parallel 3`.
4. Open the PR. Use the template; link any related issues.
5. Wait for CI to go green. Reviewers will look at the diff and comment.

### Architecture orientation

If you're touching a new area:

- The module map and dependency rules are in
  [`docs/developer/Architecture.md`](docs/developer/Architecture.md).
- The Page Graph is the only graph: its edges are real wikilinks. The
  LLM-extracted Knowledge Graph was removed; do not reintroduce it.
  [`docs/wikantik-pages/PageGraphVsKnowledgeGraph.md`](docs/wikantik-pages/PageGraphVsKnowledgeGraph.md)
  explains the history.
- [`docs/developer/ProjectReference.md`](docs/developer/ProjectReference.md) tracks
  the status of each design. The older review in
  [`docs/archive/ArchitectureCritique.md`](docs/archive/ArchitectureCritique.md) is
  historical.
  (The `wikantik-main` decomposition design spec was retired once the work
  landed. The rules it established are enforced mechanically by
  `DecompositionArchTest` in `wikantik-main`, notably
  R-2 (the service-locator pattern is frozen, so no *new* `WikiEngine#getManager`
  callers), R-4 (`getManager` is banned outside the approved wiring classes),
  and R-5 (`WikiEngine` must not re-accrete late-bound service state, so no new
  `mgr_*` fields or `register*` setters; register via
  `engine.setManager(Type.class, impl)` from the owning `*WiringHelper`
  instead, per [ADR-0008](docs/adr/0008-late-bound-service-registration.md)).
  **That test's ArchUnit freeze store mutates even on a failing
  run**, so if you break it, restore the store from git before retrying.)

## Code of Conduct

By participating, you agree to abide by the
[Contributor Covenant](CODE_OF_CONDUCT.md).

## License

By contributing, you agree that your contributions will be licensed
under the Apache License 2.0 (see [`LICENSE`](LICENSE)). If the project
license changes, contributors will be notified before merging further
changes.
