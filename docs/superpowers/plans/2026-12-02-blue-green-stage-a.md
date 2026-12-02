# Blue/Green Stage A (Safe Ground) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make it safe for two app versions to share one database: locked migrations, rules and checks against breaking the previous version, room for two connection pools, exit on out of memory, and browser tabs that survive a release.

**Architecture:**
- **Migrations:** `migrate.sh` holds a Postgres advisory lock through a co-process `psql`. `entrypoint.sh` gains subcommands that run before Tomcat.
- **Compatibility:** one classifier script, `bin/db/contract-check.sh`, serves the build check, the deploy check and the rollback check. A separate script runs the previous image on the new version's data.
- **Frontend:** the boot-time reload ladder stops at first render; a route error boundary takes over.

**Tech Stack:** bash, psql, Docker Compose, JUnit 5 + Testcontainers (`PostgresTestDb`), React 19 + Vitest.

**Spec:** `docs/superpowers/specs/2026-12-02-blue-green-stages-a-b-design.md` (stage A only)

## Global Constraints

- Defaults keep every existing deployment (docker1, cloud overlay, staging, test, bare metal) working with one container.
- `WIKANTIK_MIGRATIONS` = `apply` (default) | `check`. `MIGRATE_LOCK_TIMEOUT` default `300` seconds.
- `max_connections=200`; the pool stays `maxTotal="90"`. JVM flag: `-XX:+ExitOnOutOfMemoryError`.
- Contract rule: header line `-- contract-since: X.Y.Z`, enforced for `V100` and later.
- `bin/tests/test-*.sh` start no container and reach no database. Run them with `</dev/null`.
- Every script has a `--help` and a usage header like its neighbors. Nothing prints a password.
- TDD: each test is seen failing first. A line in `CHANGELOG.md` `[Unreleased]` per task that changes behavior.
- Final gate: `bin/run-tests.sh --parallel 4` through `bin/agent-build.sh`, plus all `bin/tests` suites.
- Commits and pushes need the owner's word; a task ends with its files staged by name, never `git add -A`.

## Review Focus

1. The database restarts while a migration run is waiting for the lock: the run fails with a clear error, never hangs. (Task 1)
2. `MIGRATE_LOCK_TIMEOUT` is empty or not a number: refused before connecting. (Task 1)
3. The running container has no version label (a `--local` build): the deploy check refuses only if a pending migration is contracting. (Task 4)
4. `DROP TABLE` inside a comment or a string is not a contracting statement; `drop  table` in lower case across two lines is. (Task 3)
5. Browser storage is blocked: the route reload still cannot loop. (Task 6)

---

### Task 1: Locked, atomic migrations

**Files:**
- Modify: `bin/db/migrate.sh`
- Test: create `wikantik-jdbc/src/test/java/com/wikantik/jdbc/MigrateScriptPostgresTest.java`
- Modify: `bin/db/migrations/README.md` (lock paragraph; remove "currently up to V064")

**Interfaces:**
- Produces: `migrate.sh --check` (exit 0 when nothing is pending, 3 when something is; changes nothing) and `migrate.sh --pending` (pending versions, one per line). Lock key: `hashtext('wikantik.migrate')`, via `pg_advisory_lock`.
- Produces: `PostgresTestDb.execInContainer(String...)` (package-visible is not enough: make it `public static`, returning Testcontainers' `ExecResult`) and `PostgresTestDb.copyToContainer(Path host, String containerPath)`.

The test copies `bin/db` into the shared Postgres container and runs `migrate.sh` there with that container's own `bash` and `psql`, against a database it creates and drops (`migrate_script_test`). It never touches the shared schema. It is annotated `@RequiresPostgres`.

- [ ] **Step 1: Write the failing tests**, over a two-file fixture directory (`V001__schema_migrations.sql` copied from the repository, `V002__slow.sql` = `SELECT pg_sleep(3); CREATE TABLE IF NOT EXISTS slow_once(id int); INSERT INTO slow_once VALUES (1);`):
  - `twoRunnersApplyEachMigrationOnce`: start two runs at once; both exit 0; `SELECT count(*) FROM slow_once` is 1.
  - `aSecondRunnerGivesUpAfterTheTimeout`: hold `pg_advisory_lock(hashtext('wikantik.migrate'))` on a JDBC connection; run with `MIGRATE_LOCK_TIMEOUT=2`; exit is non-zero within 15 s and stderr contains `could not get the migration lock within 2 s`.
  - `aKilledRunnerReleasesTheLock`: start a run, kill its process during `pg_sleep`, then a new run exits 0.
  - `losingTheLockSessionWhileWaitingFails`: hold the lock, start a run, `pg_terminate_backend` the waiting session; exit is non-zero within 15 s.
  - `losingTheLockSessionBetweenMigrationsStops`: during `V002`, terminate the session that holds the lock; exit is non-zero and a following `V003__after.sql` is not applied.
  - `aFailedMigrationLeavesNoRowAndNoChange`: `V003__bad.sql` creates a table, then errors; neither the table nor a `schema_migrations` row exists.
  - `theVersionRowCommitsWithTheMigration`: `V003__row.sql` with a trigger on `schema_migrations` that raises an exception; the migration's own table must not exist.
  - `checkAndPendingChangeNothing`: `--check` exits 3 with `V002` pending and 0 after applying; `--pending` prints exactly `V002__slow`; on a database carrying an extra applied `V999__future`, `--check` exits 0.
  - `aBadTimeoutIsRefused`: `MIGRATE_LOCK_TIMEOUT=abc` and `MIGRATE_LOCK_TIMEOUT=` both exit 2 and name the variable.
- [ ] **Step 2: Run and see them fail**: `mvn test -pl wikantik-jdbc -Dtest=MigrateScriptPostgresTest`. Expected: failures (no lock, unknown arguments).
- [ ] **Step 3: Implement.** A `coproc` `psql` runs `SET lock_timeout`, then `SELECT pg_advisory_lock(...)`, then echoes a marker the script reads with `read -t`. Before each migration the script sends `SELECT 1` and reads the answer with a 5 s limit; no answer stops the run. The applied set is read **after** the lock is held. A migration and its row run as one `psql --single-transaction -f FILE -c "INSERT INTO schema_migrations …"`. `--status`, `--check` and `--pending` take no lock.
- [ ] **Step 4: Run and see them pass**, plus `bash bin/tests/test-create-migrate-user.sh </dev/null`.
- [ ] **Step 5: README and CHANGELOG; stage.**

### Task 2: Migrating as its own step

**Files:**
- Modify: `docker/entrypoint.sh`, `docs/admin/DockerDeployment.md` (environment table)
- Test: modify `bin/tests/test-entrypoint.sh`

**Interfaces:**
- Consumes: `migrate.sh --check` (Task 1).
- Produces: `entrypoint.sh migrate` (applies, exits, starts nothing); `WIKANTIK_MIGRATIONS=apply|check`; `entrypoint.sh contract-check ARGS…` (runs `contract-check.sh`, Task 3). The migrate path is overridable for tests with `WIKANTIK_DB_DIR` (default `/opt/wikantik/db`).

- [ ] **Step 1: Write the failing tests** with a stub `migrate.sh` in a scratch `WIKANTIK_DB_DIR` that records its arguments and exits as told:
  - unset and empty `WIKANTIK_MIGRATIONS`: stub called with no arguments, then the exec target runs;
  - `check`, stub exits 0: called with `--check`, exec target runs;
  - `check`, stub exits 3: entrypoint exits non-zero, exec target does **not** run;
  - `migrate`: stub called with no arguments, exit status is the stub's, exec target does not run;
  - `WIKANTIK_MIGRATIONS=later`: exits 1 naming the allowed values, stub not called.
- [ ] **Step 2: Run and see them fail**: `bash bin/tests/test-entrypoint.sh </dev/null`.
- [ ] **Step 3: Implement.** The variable is a new optional one, so the existing "unset equals empty" render check must still pass.
- [ ] **Step 4: Run and see them pass.**
- [ ] **Step 5: Docs, CHANGELOG, stage.**

### Task 3: The contract classifier and build check

**Files:**
- Create: `bin/db/contract-check.sh`, `bin/tests/test-migration-contract.sh`
- Modify: `bin/db/migrations/README.md`, `.github/workflows/quality-gates.yml` (`shell-tests` checkout: `fetch-depth: 0` so tags exist)

**Interfaces:**
- Produces:
  - `contract-check.sh classify FILE [--new-tables FILE]`: prints one line `KIND<TAB>statement` per contracting statement; exit 0 whether or not there are any.
  - `contract-check.sh since FILE`: prints the header's version, or nothing.
  - `contract-check.sh verify DIR`: the build rule over `V100` and later; exit 1 listing each violation.
  - `contract-check.sh against VERSION DIR VERSIONS_FILE`: for each migration named in `VERSIONS_FILE`, exit 1 if it is contracting and its `since` is newer than `VERSION`; prints the release to deploy first.
- Kinds: `DROP_TABLE`, `DROP_COLUMN`, `RENAME`, `TYPE_CHANGE`, `SET_NOT_NULL`, `NOT_NULL_NO_DEFAULT`, `CONSTRAINT`, `UNIQUE_INDEX`.
- Comments, dollar-quoted bodies' string literals and quoted strings are removed before matching; matching ignores case and line breaks. `CONSTRAINT` and `UNIQUE_INDEX` do not apply to a table created in the same file or in a migration absent from the latest `vX.Y.Z` tag (`--new-tables` lists those tables).

- [ ] **Step 1: Write the failing suite** with inline fixtures in a scratch git repository holding tags `v2.8.13` and `v2.9.0` and project version `2.9.1-SNAPSHOT`:
  - each of the eight kinds without a header fails `verify` and names the file and the kind;
  - each with `-- contract-since: 2.9.0` passes;
  - `-- contract-since: 2.9.1` (untagged) and `2.10.0` fail with `is not a released version`;
  - `V099` with `DROP TABLE` and no header passes (before the rule);
  - not contracting: `CREATE TABLE` with inline constraints, `ADD COLUMN … NOT NULL DEFAULT 0`, `DROP NOT NULL`, a plain `CREATE INDEX`, `DROP TABLE` in a `--` comment, in `/* */` and inside a string literal;
  - contracting: `drop` newline `table` in lower case;
  - `against 2.8.13` with a pending drop `since 2.9.0` exits 1 and prints `deploy 2.9.0 first`; `against 2.9.0` exits 0; versions compare numerically (`2.10.0` is newer than `2.9.0`);
  - finally, `verify bin/db/migrations` on the real repository passes.
- [ ] **Step 2: Run and see it fail**: `bash bin/tests/test-migration-contract.sh </dev/null`.
- [ ] **Step 3: Implement.** If the repository has no `v*` tags, `verify` fails with `no release tags; fetch tags first` (a shallow checkout must not pass).
- [ ] **Step 4: Run and see it pass.**
- [ ] **Step 5: README section "Expand, then contract", including the rule that a release must be able to read a new stored value before the release that writes it; stage.**

### Task 4: Deploy and rollback refuse an unsafe schema

**Files:**
- Modify: `bin/remote.sh` (`cmd_deploy` before step 7, `cmd_rollback` before the retag), `docs/admin/WikantikOperations.md`
- Test: modify `bin/tests/test-remote.sh`

**Interfaces:**
- Consumes: `entrypoint.sh contract-check` (Task 2), `contract-check.sh against`, `migrate.sh --pending` and `--status`.
- Produces: `entrypoint.sh contract-check deploy VERSION` (checks **pending** migrations against the running version) and `contract-check rollback VERSION` (checks **applied** migrations against the target).

`remote.sh` runs them on the target as `docker compose … run --rm --no-deps -T wikantik contract-check …`, with the image about to be deployed (for a rollback: the image being replaced, because it carries the newer migrations).

- [ ] **Step 1: Write the failing tests**, in the suite's stub style:
  - a deploy whose check exits 1 stops before `up -d`, restores `wikantik:latest` to the previous image, removes the rejected image, exits non-zero;
  - a deploy whose check exits 0 goes on;
  - a first deploy (no running container) skips the check;
  - a running container with no version label calls `contract-check deploy unknown`, which exits 1 only if a pending migration is contracting;
  - a rollback whose check exits 1 retags nothing;
  - an image older than this feature has no `contract-check`: the rollback check runs in the **current** image, so it is never asked of one.
- [ ] **Step 2: Run and see them fail**: `bash bin/tests/test-remote.sh </dev/null`.
- [ ] **Step 3: Implement.** No override flag.
- [ ] **Step 4: Run and see them pass.**
- [ ] **Step 5: Docs, CHANGELOG, stage.**

### Task 5: Connection budget and out-of-memory exit

**Files:**
- Modify: `docker-compose.prod.yml`, `docker-compose.cloud.yml`, `Dockerfile`, `docs/admin/CloudDeployment.md`, `docs/admin/WikantikOperations.md` (the pool table's "100, default")
- Test: modify `bin/tests/test-remote.sh` (rendered compose), `bin/tests/test-entrypoint.sh` (image settings)

- [ ] **Step 1: Write the failing tests**: the rendered prod and cloud configs (`bundled-db` profile) start Postgres with `max_connections=200`, and prod keeps `shared_buffers=256MB`, `work_mem=32MB`, `maintenance_work_mem=128MB`; twice the entrypoint's `maxTotal` plus 20 is at most that `max_connections`; the Dockerfile's `CATALINA_OPTS` contains `-XX:+ExitOnOutOfMemoryError`.
- [ ] **Step 2: Run and see them fail.**
- [ ] **Step 3: Implement.** The cloud `db` gets a `command` with only `max_connections`. `CloudDeployment.md` says a managed database must allow 200.
- [ ] **Step 4: Run and see them pass**, then start a container from a built image with `-Xmx64m` and a class that exhausts the heap: the process exits with status 3.
- [ ] **Step 5: CHANGELOG, stage.**

### Task 6: Open tabs across a release

**Files:**
- Create: `wikantik-frontend/src/components/RouteErrorBoundary.jsx`, `wikantik-frontend/src/components/RouteErrorBoundary.test.jsx`
- Modify: `wikantik-frontend/index.html`, `wikantik-frontend/src/main.jsx`, `wikantik-frontend/src/App.jsx`
- Test: modify `wikantik-frontend/src/App.test.jsx`; add `wikantik-frontend/src/indexHtmlLadder.test.js` (runs the inline script taken from `index.html`)

**Interfaces:**
- Produces: `window.__wikantikBooted` (set `true` in an effect after the first render); `RouteErrorBoundary` with prop `reload = (url) => window.location.replace(url)`, wrapped around the `Suspense` in `main.jsx`; marker key `__wikantik_route_reload` holding the address, cleared when a route renders.
- A chunk failure is recognized by `vite:preloadError` **or** an error message matching `/dynamically imported module|Importing a module script failed|error loading dynamically imported module|Unable to preload CSS/i`. Any other render error shows the message and never reloads.

- [ ] **Step 1: Write the failing tests**
  - ladder: a failing own-origin `SCRIPT` before boot reloads as today; after `__wikantikBooted` it does nothing; a failing third-party asset does nothing in either case;
  - boundary: a chunk failure reloads once, to `pathname + search + hash` of the address asked for; a second failure at the same address shows `This page could not be loaded. A new version of the wiki may be available.` with a `Reload` button and does not reload; with `sessionStorage` throwing, it reloads at most once (the count also travels in the address as `_r`, as the ladder does); a non-chunk error never reloads;
  - app: a `vite:preloadError` from a part of a page (not a route) shows the existing "A new version is available." toast, does not reload, and a typed comment draft is still in the form;
  - boot: `_r` and `_cb` are both removed from the address bar after a successful render.
- [ ] **Step 2: Run and see them fail**: `cd wikantik-frontend && npx vitest run src/components/RouteErrorBoundary.test.jsx src/App.test.jsx src/indexHtmlLadder.test.js`.
- [ ] **Step 3: Implement.** A route's own failure reaches the boundary as a thrown error; a page part's failure does not, which is how the two are told apart. The toast wording is unchanged.
- [ ] **Step 4: Run and see them pass**, then `npm run test:coverage` and `npx eslint src`.
- [ ] **Step 5: Browser check.** Build, deploy locally, open a page, delete one lazy chunk from `webapps/ROOT/assets`, navigate to its route: one reload, then the message. Type in a comment form, delete the Mermaid chunk, open a preview that needs it: toast, text intact. CHANGELOG, stage.

### Task 7: Previous-version check

**Files:**
- Create: `bin/compat-check.sh`, `bin/compat-check.allow`, `bin/tests/test-compat-check.sh`
- Modify: `bin/run-tests.sh` (`--all` only), `docs/admin/WikantikOperations.md` (release section)

**Interfaces:**
- Produces: `compat-check.sh [--from X.Y.Z] [--keep]`; exit 0 compatible, 1 incompatible, 2 could not run. Default `--from` is the highest `vX.Y.Z` tag. Images: `wikantik:compat-new` (built here) and `ghcr.io/jakefearsd/wikantik:X.Y.Z`.

It uses its own Docker network, uniquely named containers and volumes, and an EXIT trap that removes exactly those. Ports are chosen by Docker. `WIKANTIK_SEED_DEV_USERS=true`, and `wikantik.genai.mode` off through the image's existing environment variable. `bin/compat-check.allow` holds one extended regular expression per line for ERROR lines of the previous version that are accepted, each preceded by a comment saying why. It starts empty.

- [ ] **Step 1: Write the failing suite** with stub `docker` and `curl`: an image that cannot be pulled exits 2 (never 0); the phases run in order (new up, writes, smoke, stop, previous up, smoke, read-back, edit); a failed read-back exits 1; an ERROR line not in the allow file exits 1, one in it does not; the trap removes only names it created; no `v*` tag and no `--from` exits 2.
- [ ] **Step 2: Run and see it fail**: `bash bin/tests/test-compat-check.sh </dev/null`.
- [ ] **Step 3: Implement.** Seeded pages: `Main`, one page containing "wiki", one with a wikilink. Writes go through REST as the seeded admin (change the forced password first): create and edit a page, upload an attachment, post a comment, sign in. Read-back compares the page text, the attachment bytes and the comment body.
- [ ] **Step 4: Wire into `run-tests.sh --all`**: after the IT phases, reported as its own line; exit 2 counts as a failure.
- [ ] **Step 5: Run it for real** against the last tag. Expected: exit 0. Any ERROR line it finds is fixed or put in the allow file with its reason.
- [ ] **Step 6: Prove it can fail**: on a scratch copy add a migration that drops `users.full_name`, run it, expect exit 1, discard the copy.
- [ ] **Step 7: Docs, CHANGELOG, stage.**

### Task 8: Whole-stage verification

- [ ] **Step 1:** all `bin/tests/test-*.sh` suites pass (each with `</dev/null`).
- [ ] **Step 2:** `bin/agent-build.sh start gate -- bin/run-tests.sh --parallel 4` ends in `RESULT: ALL PASSED`.
- [ ] **Step 3:** build the image and start it with the test stack: migrations apply, health is UP, `WIKANTIK_MIGRATIONS=check` also starts.
- [ ] **Step 4:** a fresh reviewer (opus) reads the whole diff against the spec's stage A.
- [ ] **Step 5:** update the wiki page `BlueGreenReleasesDesign` with what was built.

Order: 1 → 2 → 3 → 4 → 5 → 7 (they share `test-entrypoint.sh`, `test-remote.sh` and the operations guide). Task 6 shares only `CHANGELOG.md` with them and can run alongside.
