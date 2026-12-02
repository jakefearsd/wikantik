# Blue/green releases, stages A and B — design

Status: approved by the owner (2026-12-02). Nothing here is built.

## Intent

Wikantik runs unattended most of the time. Phase 1 of scaling it is: one database, two app containers
("blue" and "green") on one host, releases without downtime, and a warm spare that takes over by itself.
Only one container is **active** (takes writes and runs scheduled work); the other is a **standby**.

The phase has five stages. This document designs A and B, which are useful alone and ship in ordinary releases.

| Stage | Delivers |
|---|---|
| **A. Safe ground** | Migrations, connections, out-of-memory behavior and open browser tabs are safe with two versions |
| **B. Survive a switch** | A restart signs nobody out and loses no audit records |
| C. Roles | Postgres lease, standby mode, refresh on promotion, readiness, request draining |
| D. Cutover | Caddy, blue/green compose, deploy scripts, jakemon |
| E. Warm spare | Failover and rollback drills |

## Decisions the owner made (2026-12-02)

1. The spare is the **previous version**, kept warm for rollback.
2. A **short write pause** at cutover is acceptable.
3. **Failover is automatic.**
4. The single active writer is guaranteed by a **Postgres lease** (see *Approaches*).
5. A single sign-on user may return silently for up to **12 hours** (B2).

Consequence of 1 and 3 together: the previous version may take over with nobody watching, so each release must
leave a schema **and data** its predecessor can use.

## Goals

1. Two containers starting together cannot run migrations against each other.
2. A migration that would break the previous release cannot ship by accident.
3. Every release is tested against its predecessor's code on a database and page folder it has written to.
4. Two app containers fit inside the Postgres connection limit.
5. A JVM that runs out of memory exits instead of limping.
6. A browser tab opened before a release recovers after it without losing unsaved text.
7. Where remember-me is enabled (it is in production), a restart signs nobody out, however they signed in. A normal
   shutdown drops no audit records.

## Non-goals

- The lease, standby mode, Caddy or blue/green deploy changes (stages C and D).
- Draining requests on shutdown (stage C). Without a proxy in front, waiting only makes the outage longer.
- Session replication or Tomcat clustering. Not needed, and not wanted.
- Surviving the loss of the host or the database. Both stay single points of failure.
- Keeping MCP sessions or an SSO sign-in that is half-way through across a restart: clients start again.

## Anti-goals

- A compatibility rule that people satisfy by habit. It must fail a build.
- A longer-lived sign-in for single sign-on users than is needed to survive a switch.

## Constraints

- Migrations are idempotent, DDL only, never edited after release; a data fix-up is not a migration.
- The same image serves docker1, the cloud overlay, staging, tests and bare metal (`deploy-local.sh`).
  Defaults must keep all of them working with a single container.
- Database access goes through `com.wikantik.jdbc.Jdbc`; tests run on `PostgresTestDb`.
- TDD: a test that fails first for each change.
- New `wikantik.*` keys are declared in `ini/wikantik.properties`; the generated references are regenerated.

## Stage A — safe ground

### A1. Migration lock and atomic recording

`bin/db/migrate.sh` takes no lock, and records a version in a separate statement after the migration commits.

- The script holds one Postgres advisory lock from before it reads `schema_migrations` until it exits. The lock
  belongs to a database session that stays open for the whole run and ends when the script ends for any reason.
- A second runner waits, then re-reads the applied set. It gives up after `MIGRATE_LOCK_TIMEOUT` seconds
  (default 300) with a clear error and a non-zero exit.
- If the lock session dies during the run, the script stops before the next migration.
- Each migration and its `schema_migrations` row commit in one transaction.

### A2. Migrating is its own step

- `docker/entrypoint.sh` gains `WIKANTIK_MIGRATIONS` = `apply` (default, today's behavior) | `check`.
- `check` never changes the schema. It exits non-zero if the image carries a migration the database lacks. It
  accepts a database that is **ahead** of the image: that is the spare's normal state.
- `entrypoint.sh migrate` applies migrations and exits without starting Tomcat. Stage D's deploy uses it.

### A3. Expand, then contract

A migration is **contracting** if it contains any of: `DROP TABLE`, `DROP COLUMN`, a dropped view, schema,
sequence, function or type, `RENAME`, a column type change, `SET NOT NULL`, a new `NOT NULL` column without a default, or a new or replaced constraint or unique index.

- A contracting migration must carry a header line `-- contract-since: X.Y.Z`: the release that first stopped
  depending on the old shape. A widened constraint also carries it, naming the first release that can read every
  newly allowed value.
- That release must already be tagged and older than the one being built. So a drop always ships at least
  one release after the code stopped using it.
- A tag is not a deployment, so `bin/deploy-release.sh` also refuses to deploy when a pending contracting
  migration's `contract-since` is newer than the version **running** on the target. It names the release to deploy
  first. The same check limits a rollback to versions that can use the current schema.
- A new test suite `bin/tests/test-migration-contract.sh` enforces it for `V100` and later (earlier files are
  already in production). The existing CI step runs it with the other `bin/tests` suites; that step's checkout must
  fetch tags, which it does not do today.
- `bin/db/migrations/README.md` states the rule, and its stale "up to V064" goes.
- **Values count too.** Code that reads a stored status, scope or kind must accept an unknown value without
  failing the page or request, *in the release before* the one that first writes it.

### A4. Previous-version check

A new `bin/compat-check.sh [--from X.Y.Z]`, run by `bin/run-tests.sh --all` (the release gate). It needs Docker and
the previous image: by default the last tag, or `--from` when production runs something older. It builds its own image
of the new code, since `run-tests.sh` builds none.

1. Start a fresh pgvector container and a page folder seeded with a few pages, including `Main` (the smoke script
   needs it, a populated changes feed and a search hit for "wiki").
2. Start the **new** build on them. Make a small set of writes (create and edit a page, upload an attachment, post a
   comment, sign in), then run the smoke checks.
3. Stop it. Start the **previous** image on the same database and pages, with a fresh work folder.
4. Run the smoke checks, read back everything step 2 wrote, and make one edit.
5. Fail on any failed step, or any ERROR log line of the previous version that is not in a checked-in allow list.

The previous image predates `WIKANTIK_MIGRATIONS`; its own `apply` run finds nothing pending. If the previous
image cannot be pulled, the check **fails**: a release must not pass by skipping it. Embeddings are off in this
check, so it needs no embedder.

### A5. Connection budget

Each app's pool may open 90 connections (`docker/entrypoint.sh`), against Postgres's default limit of 100.

- `max_connections=200` in the production compose file, next to its existing `-c` settings, and in the cloud overlay's
  bundled database, which has no `-c` settings yet. 90 per app leaves 20 for backup, exporter, migrations and reserved
  slots. A managed cloud database cannot be set this way; `CloudDeployment.md` states the requirement.
- The pool size stays as load-tested. The change takes effect with the database recreate the version pins already
  cause at the next deploy, so it adds no restart of its own.

### A6. Exit on out of memory

Add `-XX:+ExitOnOutOfMemoryError` to the image's `CATALINA_OPTS`. Docker's existing restart policy brings the app
back; from stage C on, the standby takes over.

### A7. Open tabs across a release

Two things exist today. The app shows "A new version is available" when an API response carries a new build version.
And `index.html` has a reload ladder: any of our own scripts or stylesheets failing to load reloads the page, up to
twice. The ladder is right while the app is starting. Once it is running, the same ladder also fires when a late-loaded
part fails, and reloads over whatever the user was typing. What is missing is a separate rule for a running app:

- The ladder stops acting once the app has rendered. Starting up is unchanged.
- If a **route** fails to load, the user was already leaving the page (the editor's own unsaved-changes guard has run),
  so reload once to the address they asked for. A counter in the address and a `sessionStorage` marker, both naming
  the failed file and cleared only when that file loads, prevent a loop.
- If something **inside** a page fails to load (diagrams, math, highlighting), never reload: comment and work-item forms
  have no unsaved-changes guard, so their text could be lost. Show the existing "new version" toast.
- A route that still fails to load shows a "reload" message rather than an empty page.

## Stage B — survive a switch

### What happens today

A restart ends every server session. Where `wikantik.cookieAuthentication` is on (off by default, on in production),
password sign-ins come back by themselves, because each one gets a remember-me cookie. Single sign-on users do not get
one, so they are signed out. The key keeps its default and gates both B1 and B2. The remember-me records are files
in the work folder, which blue and green cannot share. REST requests are protected by an Origin check, so a lost
session does not break them.

### B1. Remember-me records in Postgres

- New table `login_token` (migration V100): hash of the token (primary key), login name, origin (`password` |
  `sso`), created, expires. Only a SHA-256 hash is stored; the token is 122 bits of randomness already.
- Behavior otherwise stays: the same cookie, the account-lock check, logout deletes the record, deleting an account
  deletes all its records (fail closed, as today). Expiry stays 14 days from sign-in: the stored file slides today, but
  the browser's cookie does not, so the sliding never reached a user.
- Expired records are refused even if not yet deleted, and deleted by the existing hourly scrub.
- With no datasource, remember-me is off and says so once at startup. There is no file fallback.

**Existing cookies.** At the first start after the upgrade, the app imports the files in `logincookies` that have
not expired, then removes them, so nobody is signed out by this release. It is idempotent. A rollback to the
previous release means password users sign in again once; that is accepted.

### B2. Single sign-on users get a record too

- A successful SSO callback issues the same cookie, with origin `sso` and a **fixed 12-hour** life that use does
  not extend. New key `wikantik.cookieAuthentication.ssoExpiryHours` (default 12; 0 turns it off).
- The fixed life bounds how long someone removed at the identity provider could still return. It also means an SSO user
  can idle past the 60-minute session timeout and return silently within 12 hours (password users already can, for 14
  days). The owner accepted this on 2026-12-02.
- Locking the local account takes effect at the next re-authentication, and deleting it ends live sessions too. Both
  are today's behavior.
- The callback's redirect may already be sent when sign-in completes (see issue #49's note in
  `SSOCallbackServlet`), and a cookie added after that is lost. The cookie must reach the browser on every
  successful callback; a test asserts it on the real response.

### B3. Finish work on shutdown

- **Collaborative drafts:** already stored on shutdown. A test asserts that a session with an unpublished draft is
  intact in a new engine on the same database.
- **Audit:** the final drain writes at most one batch of 256 and can be cut short by its own interrupt. It must
  drain the whole queue, and the shutdown must wait for it (bounded, 10 s), before the log system stops. Compose gets
  `stop_grace_period: 30s`, because Docker's default of 10 s could cut this short.

## Approaches considered

How to make sure there is one active writer (stage C, chosen now because it shapes the phase):

| Approach | Trade-off |
|---|---|
| File lock plus a host supervisor | A frozen app cannot write after losing it, but one host only, and a supervisor that may kill containers |
| **Postgres lease — chosen by the owner** | Extends to several hosts; needs the rules below |
| External script | Least app code; nothing stops two writers |

For stage B, a full database-backed session (so the server session itself survives) was considered and left out: the
remember-me path already restores identity, and the session holds nothing else a user would miss.

### What stage C must do for the lease to be safe

Recorded here so stages A and B do not work against it; the detail is stage C's design.

- The lease is a **row** with a holder, an epoch and an expiry on the database's clock, not a session lock: a
  database restart must not drop it.
- The active app renews only after probing **itself** over HTTP, so a hung app stops renewing. No host supervisor is needed.
- The holder keeps its own deadline on the JVM's monotonic clock, shorter than the lease. Past it, it refuses writes
  and exits. A frozen app that wakes meets this check before its next write.
- Page saves check the deadline immediately before the file is put in place.
- The standby takes over only if it has seen the database reachable for a whole lease period without a renewal, so a
  database outage causes no failover.
- A second failure soon after a failover stops further switching and alerts.
- Draining starts before Tomcat's own stop: its graceful wait runs before the app hears of the shutdown, parked
  collaboration polls would use it up, and clients re-poll at once. With the default connector settings it also keeps
  accepting connections. Stage C needs a draining state the proxy can see.
- **Remaining risk, accepted with this choice:** an app frozen between its last check and the file being put
  in place can complete that one save after another app has become active. The page history must not be corrupted
  by it; stage C's design covers detection.

## Testing

| Part | Proof |
|---|---|
| A1 | Two runners at once against a real Postgres: each migration applied once; killing one releases the lock; a failed migration leaves no row |
| A2 | `check` on a database behind, level with and ahead of the image; `migrate` starts no Tomcat |
| A3 | The suite fails on a fixture for each contracting form without a header, with an untagged release, and passes the valid ones |
| A4 | The check fails when run against a deliberately incompatible fixture migration |
| A5, A6 | Rendered compose and image settings asserted in `test-container.sh` / `test-entrypoint.sh` |
| A7 | Vitest: a failed route reloads once and never loops; a failed part of a page never reloads |
| B1, B2 | Unit tests on `PostgresTestDb`; an IT that restarts the app and finds password and SSO users still signed in |
| B3 | Shutdown tests: an unpublished draft survives, 1,000 queued audit records are all stored |

## Order

A1 → A2 → A3 → A5/A6 → A7, then B1 → B2 → B3, with A4 last. A3 lands before V100 is written.

## Left to the builder

The advisory lock key; how the lock session is kept open; the allow-list format; the Java type names; the toast
wording.
