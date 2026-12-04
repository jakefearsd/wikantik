# Blue/green stage C (roles) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** With `wikantik.ha.mode = lease`, two app containers share one database and one page folder, at most one
of them writes, and the standby takes over by itself within about 40 s when the active one dies. With the default
`single`, behaviour is exactly today's.

**Architecture:** A one-row Postgres lease (`ha_lease`, V101) decides the active writer. A pure role state machine
(`RoleMachine`, driven by a monotonic clock, a lease store and a self-probe) renews it on the active container and
watches it on the standby. A `WriteGuard` closes every write path that is shared: connections lent from the
wrapped application `DataSource` are read-only at the server, `Jdbc` refuses write statements, and the page and
attachment providers refuse to put a file in place. The standby boots fully with the guard closed, answers `503`
to everything except health, readiness, metrics and `/admin/ha/*`, keeps current through `StandbyCatchUp`, and on
taking the lease runs `Promotion`. A planned handover (`/admin/ha/step-down`, or SIGTERM through a small Tomcat
`Server` listener jar) drains, releases the lease and exits.

**Tech Stack:** Java 25, Jakarta Servlet (Tomcat 11.0.29), Tomcat `LifecycleListener`, PostgreSQL via
`com.wikantik.jdbc.Jdbc`, Micrometer, Log4j2 `CloseableThreadContext` (ECS fields), JUnit 5 + Mockito,
`PostgresTestDb`, Cargo-style IT modules, `java.net.http.HttpClient`.

**Spec:** `docs/superpowers/specs/2026-12-03-blue-green-stage-c-design.md` (binding), with
`docs/superpowers/specs/2026-12-02-blue-green-stages-a-b-design.md` section "What stage C must do for the lease to be
safe".

## Global Constraints

- `wikantik.ha.mode = single | lease`, default `single`. In `single`: no lease, no write guard (always open, one field read), no role filter, readiness equals health, no new thread.
- Holder id `wikantik.ha.holderId`, blank means `<host name>-<8 random hex chars>` made at start (a restarted container is a new holder).
- Defaults: `wikantik.ha.lease.seconds = 30`, `wikantik.ha.lease.renewSeconds = 10`, `wikantik.ha.lease.deadlineSeconds = 20`, `wikantik.ha.standby.pollSeconds = 5`, `wikantik.ha.standby.refreshSeconds = 30`, `wikantik.ha.drain.seconds = 10`, `wikantik.ha.failover.holdMinutes = 30`. Start is refused unless `renewSeconds < deadlineSeconds < leaseSeconds`.
- One extra key this plan adds: `wikantik.ha.probeUrl`, default `http://127.0.0.1:8080/api/health` (the self-probe target; 5 s timeout).
- All lease times come from the database's `now()`; the app never compares its wall clock with the database's. Deadlines and windows use `System.nanoTime()` only (through the `MonotonicClock` seam).
- Role filter answers `503` with `Retry-After: 5`, except `/api/health`, `/api/health/ready`, `/api/health/drain`, `/metrics`, `/admin/ha/*`.
- Event names (ECS `event.action`, logger `com.wikantik.ha.events`): `ha.promoted`, `ha.deadline_passed`, `ha.lease_lost`, `ha.stepped_down`, `ha.failover_suppressed`, `ha.stale_write`. They bind jakemon (Task 17 records the SA entry).
- Lease lost exits the process with code `3` (`HaExit.LEASE_LOST`); a planned handover exits with `0`.
- Migration `bin/db/migrations/V101__ha_lease.sql`: expand-only, idempotent DDL, `:app_user` grants, the seed row by `INSERT … ON CONFLICT DO NOTHING`; `bash bin/db/contract-check.sh classify bin/db/migrations/V101__ha_lease.sql` prints nothing.
- Database code only through `Jdbc`/`JdbcSupport` (`JdbcAccessArchTest`); the guarded connection wrapper lives in `com.wikantik.jdbc.guard` (inside the allowed package). Never an empty catch block: at least `LOG.warn` with context.
- Postgres tests: `@RequiresPostgres`, `PostgresTestDb.createDataSource()`, `PostgresTestDb.truncate(…)` in `@BeforeEach`; never hand-write `CREATE TABLE`.
- Every new key declared first in `wikantik-main/src/main/resources/ini/wikantik.properties` (section `# --- High availability: lease mode (blue/green stage C) ---`, description, `Type:`, explicit default; `Blank means:` for `holderId`), then `bin/config-reference.sh --write`; `ConfigSurfaceDriftTest` and `ConfigReferenceRegressionTest` pass.
- Web components (filter, servlets, admin) reach HA state through the static `HaRuntime.current()`, never `WikiEngine#getManager` (DecompositionArchTest R-4).
- Run one module's tests with `mvn test -pl <module> -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=<Class>`. Builds that may pass 5 minutes go through `bin/agent-build.sh`. Never run `bin/run-tests.sh`; the controller runs the gate.
- Each task adds its own line under `## [Unreleased]` in `CHANGELOG.md` when it changes behaviour an operator can see.
- Commits: stage files by name (never `git add -A`); message 1–3 lines, then a blank line and exactly:
  ```
  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01F1GxdzeYFrDJCu3CQaPVPh
  ```
  Use `git commit -F - <<'EOF' … EOF`. Each task's commit step below gives the subject line only.

## Review Focus

1. **An operator signs in to `/admin/ha` on the standby.** Login fires `LastLoginEventListener`, which writes the user table. Expected: the login succeeds and the last-login write is skipped (not refused with an error to the user). Test: Task 10 `standbyLoginSucceedsWithoutLastLoginWrite`.
2. **`POST /admin/ha/step-down` while `hold` is set.** The standby would never acquire, so the wiki would go dark. Expected: `409` naming the hold, nothing drained. Test: Task 16 `stepDownRefusedWhileHoldIsSet`.
3. **A connection's read-only reset fails on return** (aborted transaction, broken socket). Expected: the next lend on the active still writes, because every lend in lease mode sets the session value explicitly. Test: Task 1 `lendSetsReadWriteEvenIfPreviousResetFailed`.
4. **The very first start in lease mode, with the connector not yet accepting.** The first self-probe fails. Expected: no exit, the guard closes at most until the next good probe, the container becomes ready. Test: Task 5 `probeFailingAtStartOnlyDelaysTheRenew`.
5. **Drain re-poll storm:** parked co-editing polls are answered and clients re-poll the draining container at once. Expected: `/api/collab/*` gets `503 Retry-After: 5` while draining, so the drain is not extended by re-parked polls. Test: Task 7 `drainingRefusesCollabAndWrites`.

---

### Task 1: The write guard in `wikantik-jdbc`

**Files:**
- Create: `wikantik-jdbc/src/main/java/com/wikantik/jdbc/guard/WriteGuard.java`, `WriteRefusedException.java`, `WriteGuards.java`, `GuardedDataSource.java`
- Modify: `wikantik-jdbc/src/main/java/com/wikantik/jdbc/Jdbc.java` (`update` ~120/127, `insertReturningKey` ~139/147, `batch` ~163, `batchReturningKeys` ~185/193, `execute` ~253/260)
- Test: `wikantik-jdbc/src/test/java/com/wikantik/jdbc/guard/GuardedDataSourceTest.java`, `WriteGuardsTest.java`

**Interfaces:**
- Produces:
  - `public interface WriteGuard { boolean isOpen(); String describe(); default void check(String what) throws WriteRefusedException; WriteGuard OPEN; }` — `check` throws when `!isOpen()` and calls `WriteGuards.countRefusal()`; `OPEN` is always open and is the single-mode guard.
  - `public final class WriteRefusedException extends SQLException` — `WriteRefusedException(String what, String guardState)`, SQLState `"25006"`, message `write refused (<what>): this container is not the active writer (<guardState>)`.
  - `public final class WriteGuards` — `static WriteGuard current()` (default `WriteGuard.OPEN`); `static AutoCloseable install(WriteGuard g)` (the closeable restores the previous guard; tests use try-with-resources); `static DataSource wrap(DataSource ds)` (returns `ds` unchanged when `current() == WriteGuard.OPEN` or `ds` is already a `GuardedDataSource`, else `new GuardedDataSource(ds, current())`); `static long refusals()`; `static void countRefusal()`.
  - `public final class GuardedDataSource implements DataSource` — `GuardedDataSource(DataSource raw, WriteGuard guard)`, `DataSource raw()`, `WriteGuard guard()`.
  - `public static Jdbc Jdbc.unguarded(DataSource ds)` — over `ds instanceof GuardedDataSource g ? g.raw() : ds`, with no statement checks.
- Behaviour pinned:
  - On every `getConnection()` the wrapper issues exactly one `SET default_transaction_read_only = on|off` matching `guard.isOpen()` at that moment; if the lent connection has autocommit off it commits right after the `SET` (a rolled-back `SET` would otherwise revert). On `close()` it issues `RESET default_transaction_read_only` only if it set `on`; a failure there is a WARN and the close still happens.
  - The lent `Connection` and the statements it creates are `java.lang.reflect.Proxy` objects whose only extra job is to call `WriteGuards.countRefusal()` when a call fails with SQLState `25006`, then rethrow.
  - `Jdbc` built over a `GuardedDataSource` calls `guard.check(<first SQL keyword>)` before `update`, `insertReturningKey`, `batch`, `batchReturningKeys` and `execute`; `query`/`queryOne`/`forEachRow` are not checked (the server refuses a write hidden in a query).

- [ ] **Step 1: Write the failing tests** (`GuardedDataSourceTest`: `@RequiresPostgres`, `PostgresTestDb.truncate("login_token")` in `@BeforeEach`; a mutable test guard `AtomicBoolean open`)
  - `closedGuardConnectionRefusesInsert`: guard closed, `new Jdbc(guarded).withConnection(c -> raw INSERT into login_token)` throws `SQLException` with SQLState `25006`.
  - `closedGuardRefusesInsertReturningThroughQuery`: `jdbc.query("INSERT INTO login_token(...) VALUES(...) RETURNING token_hash", …)` throws SQLState `25006`.
  - `closedGuardRefusesInsertReturningKeyAndBatchReturningKeys`: both throw `WriteRefusedException` before touching the server; `WriteGuards.refusals()` rose by 2.
  - `closedGuardStillReads`: `jdbc.queryOne("SELECT count(*) FROM login_token", …)` returns `0`.
  - `connectionLentAfterGuardOpensWrites`: close guard, lend and return a connection, open guard, `jdbc.update(INSERT …)` returns `1`.
  - `jdbcRefusesWriteAfterDeadlineOnConnectionLentBefore`: open guard, `jdbc.inTransaction(c -> { guard.close(); return jdbc.update(c, INSERT …); })` throws `WriteRefusedException`; table stays empty.
  - `unguardedJdbcIsNeverRefused`: guard closed, `Jdbc.unguarded(guarded).inTransaction(c -> { jdbc.execute(c, "SET TRANSACTION READ WRITE"); return update(c, INSERT …); })` returns `1`.
  - `lendSetsReadWriteEvenIfPreviousResetFailed`: wrap a `PooledTestDataSource` over `PostgresTestDb` (its idle deque hands back the last returned physical connection). Lend with the guard closed and make the reset fail by leaving the transaction aborted (`autocommit=false`, run a failing statement, then `close()`). Open the guard. The next lend writes successfully, and `physicalConnectionsOpened() == 1` proves it was the same connection.
  - `WriteGuardsTest.wrapIsIdentityInSingleMode`: with no install, `WriteGuards.wrap(ds) == ds`.
  - `WriteGuardsTest.wrapIsIdempotent` and `installRestoresPrevious`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-jdbc -Dsurefire.failIfNoSpecifiedTests=false -Dtest='GuardedDataSourceTest,WriteGuardsTest'`
Expected: compilation failure (`com.wikantik.jdbc.guard` does not exist).

- [ ] **Step 3: Implement** the four classes and the `Jdbc` checks with the signatures above. `Jdbc` keeps one `final WriteGuard guard` field (`WriteGuard.OPEN` when not guarded), so single mode costs one field read.

- [ ] **Step 4: Run the tests to verify they pass**, plus `JdbcTest,JdbcContractTest` unchanged. Same command with those classes added. Expected: PASS.

- [ ] **Step 5: Commit** the seven files. Subject: `feat(jdbc): WriteGuard, a read-only-at-the-server DataSource wrapper and Jdbc write checks`.

---

### Task 2: Every application `DataSource` lookup goes through one wrapping path

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/JndiDataSources.java` (`lookup` returns `WriteGuards.wrap(ds)`; add `public static DataSource lookupOrThrowNaming(String jndiName) throws NamingException`)
- Modify (replace their own `InitialContext` lookups with `JndiDataSources`): `WikiEngine.java:1292-1297` (`resolveConfiguredDataSource`), `WikiEngine.java:1636-1640` (bundle-eval), `auth/DefaultAuthorizationManager.java:484-486`, `auth/authorize/JDBCGroupDatabase.java:263-265`, `auth/apikeys/ApiKeyServiceHolder.java:67-69`
- Create: `wikantik-war/src/test/java/com/wikantik/architecture/JndiDataSourceArchTest.java`
- Test: `wikantik-main/src/test/java/com/wikantik/auth/JndiDataSourcesTest.java`

**Interfaces:**
- Consumes: Task 1 `WriteGuards.wrap`, `WriteGuards.install`.
- Produces: `JndiDataSources.lookupOrThrowNaming(String)` — the one `java:comp/env` DataSource lookup for application code; `lookup(…)` delegates to it.

- [ ] **Step 1: Write the failing tests**
  - `JndiDataSourcesTest.lookupIsUnwrappedInSingleMode`: bind a DataSource in `TestJNDIContext`; `lookupOrThrowNaming("jdbc/WikiDatabase")` is that instance.
  - `JndiDataSourcesTest.lookupIsGuardedWhenAGuardIsInstalled`: with `WriteGuards.install(closedGuard)`, the result is a `GuardedDataSource` whose `raw()` is the bound instance.
  - `JndiDataSourceArchTest.onlyJndiDataSourcesLooksUpDataSources` (ArchUnit, same style as `JdbcAccessArchTest`): no class in `com.wikantik..` calls `javax.naming.Context.lookup` except `JndiDataSources`, `JDBCPlugin` (existing carve-out), `com.wikantik.util.MailUtil` (mail session, not a DataSource) and `com.wikantik.observability.health.DatabaseHealthCheck` (runs only `SELECT 1`).

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=JndiDataSourcesTest` and `mvn test -pl wikantik-war -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=JndiDataSourceArchTest`
Expected: the guarded-lookup test fails; the arch test lists the five call sites.

- [ ] **Step 3: Implement**: route the five sites through `JndiDataSources`, keeping each site's existing failure handling and log text.

- [ ] **Step 4: Run the tests to verify they pass.** Same commands, plus `-Dtest='DatabasePolicyTest,JDBCGroupDatabaseUnitTest,DefaultGroupManagerUnitTest'`. Expected: PASS.

- [ ] **Step 5: Commit** the seven files. Subject: `refactor(db): one JNDI DataSource lookup path, wrapped by the write guard`.

---

### Task 3: Page and attachment files: guard checks, history never overwritten, temp names that cannot clash

**Files:**
- Modify: `wikantik-util/src/main/java/com/wikantik/util/AtomicFileWriter.java:41-42` (temp name gains a random part)
- Modify: `wikantik-main/src/main/java/com/wikantik/providers/AbstractFileProvider.java` (`putPageText` ~424-455: check before `AtomicFileWriter.write` ~445; `deleteVersion` ~670; `deletePage` ~694)
- Modify: `wikantik-main/src/main/java/com/wikantik/providers/VersioningFileProvider.java` (`putPageText` ~373-454: archive rule and checks before `copyAtomically` ~403 and `putPageProperties` ~447; `deleteVersion` ~664-710; `deletePage` ~625; `movePage` ~743-760)
- Modify: `wikantik-main/src/main/java/com/wikantik/providers/BasicAttachmentProvider.java` (`putPageProperties` ~246, `putAttachmentData` ~284, `deleteVersion` ~527, `deleteAttachment` ~565, `moveAttachmentsForPage` ~649)
- Create: `wikantik-main/src/main/java/com/wikantik/providers/ProviderWriteGuard.java`
- Test: `wikantik-util/src/test/java/com/wikantik/util/AtomicFileWriterTempNameTest.java`, `wikantik-main/src/test/java/com/wikantik/providers/VersioningFileProviderArchiveRuleTest.java`, `ProviderWriteGuardTest.java`

**Interfaces:**
- Consumes: Task 1 `WriteGuards.current()`, `WriteRefusedException`.
- Produces:
  - `final class ProviderWriteGuard { static void check(String what) throws ProviderException; }` — wraps `WriteGuards.current().check(what)`; a refusal becomes `ProviderException("write refused: …", cause)` after a WARN naming `what`.
  - `static String AtomicFileWriter.tempName(String fileName, long pid, long seq, String random)` (package-private, for the test); temp files are `.<name>.<pid>.<16 hex random, fixed per JVM from SecureRandom>.<seq>.tmp`. `TMP_SUFFIX` and the leading dot stay, so every existing filter that skips temp files keeps working.
  - Archive rule in `VersioningFileProvider.putPageText`: when `OLD/<page>/<n>.txt` exists, compare bytes with the live file. Identical: skip the copy and carry on. Different: throw `ProviderException("version <n> of <page> is already archived with different content; another writer saved this page")` with nothing written.

- [ ] **Step 1: Write the failing tests**
  - `AtomicFileWriterTempNameTest.twoWritersWithTheSamePidAndSeqGetDifferentNames`: `tempName("a.md", 1, 1, r1)` differs from `tempName("a.md", 1, 1, r2)`; both start with `.a.md.1.` and end with `.tmp`.
  - `VersioningFileProviderArchiveRuleTest` (`@TempDir` page dir, provider initialised as in `VersioningFileProviderTest`):
    - `identicalArchiveLetsTheSaveThrough`: save v1, v2; write `OLD/P/2.txt` with the live text (the crash leftover); save v3 → succeeds, `OLD/P/2.txt` unchanged, latest text is v3.
    - `differentArchiveRefusesTheSave`: as above but `OLD/P/2.txt` holds other text → `ProviderException`; live file and `page.properties` unchanged.
  - `ProviderWriteGuardTest` (guard installed with try-with-resources, a guard that closes on a hook):
    - `putPageTextRefusedWhenGuardClosesBeforeTheFileIsPutInPlace`: the guard closes inside `getCustomProperties` (subclass hook) → `ProviderException`, live file unchanged, no `OLD/` file added.
    - `versionPropertiesWriteRefused`: guard closes after `super.putPageText` → refused before `page.properties` (prove via a provider subclass hook around `putPageText`).
    - `deleteVersionRefused`, `deletePageRefused`, `movePageRefused`, `attachmentPutRefused`, `attachmentDeleteRefused`: each leaves files untouched.
    - `singleModeWritesAsToday`: no guard installed → every operation succeeds.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-util -Dsurefire.failIfNoSpecifiedTests=false -Dtest=AtomicFileWriterTempNameTest` and `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='VersioningFileProviderArchiveRuleTest,ProviderWriteGuardTest'`
Expected: compile failure / `differentArchiveRefusesTheSave` and the refusal tests fail.

- [ ] **Step 3: Implement.** Call `ProviderWriteGuard.check` immediately before each file is put in place (after all reading and validation). `VersioningFileProvider.movePage` currently declares no `ProviderException`; widen it to `throws ProviderException` (the interface already allows it; `CachingProvider.movePage` declares it).

- [ ] **Step 4: Run the tests to verify they pass**, plus `-Dtest='VersioningFileProvider*Test,BasicAttachmentProvider*Test,FileSystemProvider*Test,AtomicFileWriter*Test'`. Expected: PASS.

- [ ] **Step 5: CHANGELOG line**: a save that would overwrite an archived version with different content is refused; temp file names can no longer clash between two processes with the same process id.

- [ ] **Step 6: Commit** every file above. Subject: `fix(providers): never overwrite archived history, unique temp names, write-guard checks before files land`.

---

### Task 4: Mode, configuration and the lease (`V101`, `JdbcLeaseStore`)

**Files:**
- Create: `bin/db/migrations/V101__ha_lease.sql`
- Create: `wikantik-main/src/main/java/com/wikantik/ha/HaConfig.java`, `HaMode.java`, `TakeoverKind.java`, `LeaseRow.java`, `LeaseStore.java`, `JdbcLeaseStore.java`, `AcquireResult.java`
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties` (new section, ten keys; see Global Constraints)
- Regenerate: `docs/ConfigurationReference.md`, `docs/wikantik-pages/WikantikConfigurationReference.md` via `bin/config-reference.sh --write`
- Test: `wikantik-main/src/test/java/com/wikantik/ha/HaConfigTest.java`, `JdbcLeaseStoreTest.java`

**Interfaces:**
- Produces:
  - `public enum HaMode { SINGLE, LEASE }`; `public enum TakeoverKind { PLANNED, UNPLANNED }` (column value `name().toLowerCase(Locale.ROOT)`).
  - `public record HaConfig(HaMode mode, String holderId, Duration lease, Duration renew, Duration deadline, Duration poll, Duration refresh, Duration drain, Duration holdWindow, URI probeUrl)` with `public static HaConfig from(Properties p)` — throws `IllegalArgumentException` naming the keys when `!(renew < deadline < lease)` or the mode is unknown.
  - `public record LeaseRow(String holder, long epoch, Instant expires, Instant renewed, boolean released, String holderVersion, Instant lastTakeover, TakeoverKind takeoverKind, boolean hold, boolean expired)` — `expired` computed by the database (`expires < now()`).
  - `public sealed interface AcquireResult { record Acquired(long epoch, TakeoverKind kind) …; record Suppressed(long epoch) …; record Lost() … }`
  - `public interface LeaseStore { LeaseRow read() throws SQLException; AcquireResult acquire(String holder, long seenEpoch, String version, Duration lease, Duration holdWindow) throws SQLException; boolean renew(String holder, long epoch, Duration lease) throws SQLException; boolean release(String holder, long epoch) throws SQLException; void setHold(boolean hold) throws SQLException; }`
  - `public final class JdbcLeaseStore implements LeaseStore` — `JdbcLeaseStore(DataSource ds)`, using `Jdbc.unguarded(ds)`; every write runs in `inTransaction` whose first statement is `SET TRANSACTION READ WRITE` (immune to a read-only session default).

- [ ] **Step 1: Write the migration**

```sql
-- V101: the active-writer lease for lease mode (blue/green stage C). One row per lease name; expand-only.
CREATE TABLE IF NOT EXISTS ha_lease (
    name                    TEXT        PRIMARY KEY,
    holder                  TEXT,
    epoch                   BIGINT      NOT NULL DEFAULT 0,
    expires                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    renewed                 TIMESTAMPTZ NOT NULL DEFAULT now(),
    released                BOOLEAN     NOT NULL DEFAULT false,
    holder_version          TEXT,
    last_takeover           TIMESTAMPTZ,
    takeover_kind           TEXT        CHECK (takeover_kind IN ('planned', 'unplanned')),
    last_unplanned_takeover TIMESTAMPTZ,
    hold                    BOOLEAN     NOT NULL DEFAULT false
);
INSERT INTO ha_lease (name) VALUES ('active') ON CONFLICT DO NOTHING;
GRANT SELECT, UPDATE ON ha_lease TO :app_user;
```

`last_unplanned_takeover` is an addition to the design's columns: a planned handover overwrites `last_takeover`, and the hold window (C10) must still see the previous unplanned one. Check: `bash bin/db/contract-check.sh classify bin/db/migrations/V101__ha_lease.sql` prints nothing; applying it twice is a no-op.

- [ ] **Step 2: The lease statements** (each a single conditional statement; `?` order as written)

```sql
-- read
SELECT holder, epoch, expires, renewed, released, holder_version, last_takeover, takeover_kind, hold,
       expires < now() AS expired
  FROM ha_lease WHERE name = 'active';

-- acquire(holder, seenEpoch, version, leaseSeconds, holdMinutes): planned when released or never held (epoch 0);
-- an unplanned takeover inside the hold window sets hold instead of taking the lease (C10).
WITH cur AS (
  SELECT (NOT released AND epoch > 0) AS unplanned,
         (NOT released AND epoch > 0 AND last_unplanned_takeover IS NOT NULL
              AND last_unplanned_takeover > now() - make_interval(mins => :holdMinutes)) AS suppress
    FROM ha_lease
   WHERE name = 'active' AND epoch = :seenEpoch AND NOT hold
     AND (released OR epoch = 0 OR expires < now())
     FOR UPDATE)
UPDATE ha_lease l SET
  hold                    = cur.suppress,
  holder                  = CASE WHEN cur.suppress THEN l.holder ELSE :holder END,
  epoch                   = CASE WHEN cur.suppress THEN l.epoch ELSE l.epoch + 1 END,
  expires                 = CASE WHEN cur.suppress THEN l.expires ELSE now() + make_interval(secs => :leaseSeconds) END,
  renewed                 = CASE WHEN cur.suppress THEN l.renewed ELSE now() END,
  released                = CASE WHEN cur.suppress THEN l.released ELSE false END,
  holder_version          = CASE WHEN cur.suppress THEN l.holder_version ELSE :version END,
  last_takeover           = CASE WHEN cur.suppress THEN l.last_takeover ELSE now() END,
  takeover_kind           = CASE WHEN cur.suppress THEN l.takeover_kind
                                 WHEN cur.unplanned THEN 'unplanned' ELSE 'planned' END,
  last_unplanned_takeover = CASE WHEN NOT cur.suppress AND cur.unplanned THEN now()
                                 ELSE l.last_unplanned_takeover END
  FROM cur WHERE l.name = 'active'
RETURNING l.epoch, l.hold, l.takeover_kind;
-- no row → Lost; hold = true → Suppressed(epoch); else Acquired(epoch, kind)

-- renew(leaseSeconds, holder, epoch): succeeds expired or not
UPDATE ha_lease SET expires = now() + make_interval(secs => ?), renewed = now()
 WHERE name = 'active' AND holder = ? AND epoch = ?;

-- release(holder, epoch)
UPDATE ha_lease SET holder = NULL, released = true, expires = now()
 WHERE name = 'active' AND holder = ? AND epoch = ?;

-- setHold(hold)
UPDATE ha_lease SET hold = ? WHERE name = 'active';
```

(Named markers above are for reading; bind them positionally in `SqlBinder` order.)

- [ ] **Step 3: Write the failing tests**
  - `HaConfigTest.defaultsAreSingleModeAndTheSpecValues`: empty properties → `SINGLE`, 30 s / 10 s / 20 s / 5 s / 30 s / 10 s / 30 min, `http://127.0.0.1:8080/api/health`.
  - `HaConfigTest.blankHolderIdIsHostPlusRandom`: matches `^.+-[0-9a-f]{8}$`; two calls differ.
  - `HaConfigTest.deadlineNotBelowLeaseIsRefused` (`deadlineSeconds=30`, lease 30) and `renewNotBelowDeadlineIsRefused` (`renewSeconds=20`): `IllegalArgumentException` naming both keys.
  - `JdbcLeaseStoreTest` (`@RequiresPostgres`; `@BeforeEach` resets the row with `Jdbc.unguarded(ds).update("UPDATE ha_lease SET holder=NULL, epoch=0, released=false, hold=false, last_takeover=NULL, takeover_kind=NULL, last_unplanned_takeover=NULL, expires=now(), renewed=now() WHERE name='active'")` — the row is seeded by the migration, so no truncate):
    - `firstAcquireIsPlannedAndEpochOne`: `acquire("a", 0, "2.9.0", 30s, 30min)` → `Acquired(1, PLANNED)`; row holder `a`, `released=false`, `holder_version='2.9.0'`.
    - `acquireFailsWhileHeldAndUnexpired`: then `acquire("b", 1, …)` → `Lost`.
    - `staleEpochLoses`: `acquire("b", 0, …)` after `a` holds → `Lost`.
    - `acquireAfterExpiryIsUnplanned`: lease 1 s, wait until `read().expired()`, `acquire("b", 1, …)` → `Acquired(2, UNPLANNED)`; `last_unplanned_takeover` set.
    - `acquireAfterReleaseIsPlannedAndImmediate`: `release("a",1)` → true; `acquire("b",1,…)` → `Acquired(2, PLANNED)` with no wait.
    - `renewSucceedsAfterExpiryWithSameHolderAndEpoch` and `renewFailsAfterTakeover`.
    - `releaseByOtherHolderFails`.
    - `holdBlocksAcquire`: `setHold(true)`, `release`, `acquire` → `Lost`; row unchanged.
    - `secondUnplannedInsideWindowSetsHoldInstead`: unplanned takeover by `b` (epoch 2), expire again, `acquire("a", 2, …, holdWindow 30min)` → `Suppressed(2)`; row holder still `b`, `hold=true`.
    - `plannedHandoverDoesNotCountTowardTheWindow`: unplanned by `b` at epoch 2, window `Duration.ofSeconds(1)`, wait 1.1 s, planned handover to `a` (epoch 3), expire, `acquire("b", 3, …)` → `Acquired(4, UNPLANNED)` (only the planned one was recent).
    - `twoContendersExactlyOneWins`: two threads, `CyclicBarrier`, both `acquire(_, 0, …)` → exactly one `Acquired`, one `Lost`, epoch 1.
    - `writesSucceedOnAReadOnlySessionDefault`: `JdbcLeaseStore` over a `GuardedDataSource` with a closed guard → `acquire` still succeeds.

- [ ] **Step 4: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='HaConfigTest,JdbcLeaseStoreTest'`
Expected: compilation failure.

- [ ] **Step 5: Implement** the classes; declare the ten keys in `wikantik.properties`; run `bin/config-reference.sh --write`.

- [ ] **Step 6: Run the tests to verify they pass**, plus `mvn test -pl wikantik-war -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ConfigSurfaceDriftTest,ConfigReferenceRegressionTest'`. Expected: PASS (`HaConfig.from` reads all ten keys with the declared defaults).

- [ ] **Step 7: Commit** the migration, the seven classes, the two tests, the properties file and both regenerated references. Subject: `feat(ha): ha_lease table (V101), lease store and lease-mode configuration`.

---

### Task 5: The role state machine and the HA events

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/ha/HaRole.java`, `MonotonicClock.java`, `SelfProbe.java`, `RoleMachine.java`, `RoleListener.java`, `HaEvents.java`
- Test: `wikantik-main/src/test/java/com/wikantik/ha/RoleMachineTest.java`, `FakeLeaseStore.java`, `FakeClock.java`, `HaEventsTest.java`

**Interfaces:**
- Consumes: Task 4 `HaConfig`, `LeaseStore`, `LeaseRow`, `AcquireResult`, `TakeoverKind`.
- Produces:
  - `public enum HaRole { STANDBY, PROMOTING, ACTIVE, DRAINING, EXITING }`; `public interface MonotonicClock { long nanoTime(); MonotonicClock SYSTEM; }`; `public interface SelfProbe { boolean ok(); }`.
  - `public interface RoleListener { void acquired(long epoch, TakeoverKind kind); void leaseLost(); }`
  - `public final class RoleMachine implements WriteGuard` — `RoleMachine(HaConfig cfg, LeaseStore store, SelfProbe probe, MonotonicClock clock, RoleListener listener, String version)`; `HaRole role()`; `long epoch()`; `boolean isOpen()` (= `writable && clock.nanoTime() < deadlineNanos`); `void openForWrites()` (called by `Promotion` after its final catch-up); `void markActive()`; `void beginDrain()`; `boolean release()`; `void activeTick()`; `void standbyTick()`; `long nanosSinceRenew()`.
  - `public final class HaEvents` — static `promoted(String holder, long epoch, TakeoverKind kind, long durationNanos)`, `deadlinePassed(String holder, long epoch)`, `leaseLost(String holder, long epoch)`, `steppedDown(String holder, long epoch, String reason)`, `failoverSuppressed(String holder, long epoch, String reason)`, `staleWrite(String holder, long epoch, String page, int version, long versionEpoch)`. Logger `com.wikantik.ha.events`; fields via `CloseableThreadContext.putAll` as `McpCallEvent.emit` does: `event.action`, `ha.holder`, `ha.epoch`, plus `ha.takeover_kind` and `event.duration` (promoted), `ha.reason` (stepped_down: `step_down|sigterm`; failover_suppressed: `hold_window|hold_set`), `ha.page`, `ha.version`, `ha.version_epoch` (stale_write).

- [ ] **Step 1: Write the algorithm into the class Javadoc** (this is the part the tests do not fully determine)

```
activeTick (every renew, while PROMOTING | ACTIVE | DRAINING):
  if !probe.ok():                       checkDeadline(); return
  t0 = clock.nanoTime()
  try renewed = store.renew(holder, epoch, lease)
  catch SQLException:                   checkDeadline(); return
  if !renewed:                          role = EXITING; writable = false; HaEvents.leaseLost; listener.leaseLost(); return
  deadlineNanos = t0 + deadline; lastRenewNanos = t0; deadlineLogged = false   (guard reopens if writable)
checkDeadline: if clock.nanoTime() >= deadlineNanos and !deadlineLogged: HaEvents.deadlinePassed; deadlineLogged = true

standbyTick (every poll, while STANDBY):
  try row = store.read()  catch SQLException: windowStart = null; return
  if row.hold: if row.expired and (lastSuppressLog == null or now - lastSuppressLog >= 60 s):
                   HaEvents.failoverSuppressed(…, "hold_set"); lastSuppressLog = now
               return
  if row.released or row.epoch == 0: tryAcquire(row.epoch); return
  key = (row.epoch, row.renewed)
  if windowStart == null or key != lastKey: windowStart = now; lastKey = key
  if row.expired and now - windowStart >= lease: tryAcquire(row.epoch)
tryAcquire(seen): t0 = clock.nanoTime(); r = store.acquire(holder, seen, version, lease, holdWindow)
  Acquired → epoch = r.epoch; deadlineNanos = t0 + deadline; role = PROMOTING; listener.acquired(epoch, kind)
  Suppressed → HaEvents.failoverSuppressed(…, "hold_window")      Lost → windowStart = null
  SQLException → windowStart = null (WARN)
```

- [ ] **Step 2: Write the failing tests** (`FakeClock` advances nanos; `FakeLeaseStore` implements `LeaseStore` with its own database clock driven by the same `FakeClock`, a `failing` switch that makes every call throw `SQLException`, and the same acquire rules as the SQL in Task 4)
  - `renewsOnlyAfterAGoodProbe`: probe false → `store.renewCalls == 0`; probe true → 1.
  - `deadlinePassesBeforeTheDatabaseExpiry`: acquire at t=0, renew at 10 s, then the store fails; `isOpen()` is false at 30 s (deadline 10+20) while the fake row is not yet expired (expires 40 s).
  - `pastTheDeadlineAGoodRenewReopensTheGuard`: store fails 10–35 s, recovers; at 40 s `activeTick` renews (same epoch) and `isOpen()` is true; one `ha.deadline_passed` logged (capture with a Log4j test appender on `com.wikantik.ha.events`).
  - `exitsOnlyWhenTheLeaseIsTaken`: store failures never call `leaseLost`; a renew returning false calls it once and `role() == EXITING`, `isOpen() == false`.
  - `failedReadResetsTheWindow`: row expired; reads succeed for 25 s, one fails, then 25 s more → no acquire; 30 s of good reads after the failure → acquire.
  - `databaseOutageOf60sCausesNoSwitch`: one fake store, an active machine A and standby B ticking on their intervals over the same fake time; store fails from 0 to 60 s; after recovery tick on until 120 s → A still holds epoch 1, B never acquired, A's guard open again by ≤ 70 s.
  - `releasedLeaseIsTakenAtOnce`: row released → the next `standbyTick` acquires with `PLANNED`.
  - `neverHeldLeaseIsTakenAtOnce`: epoch 0 → acquires at first tick.
  - `holdBlocksAndLogsOncePerMinute`: hold set, row expired, 130 s of polls → 3 `ha.failover_suppressed` events, no acquire.
  - `suppressedAcquireLogsHoldWindow`: store returns `Suppressed` → one event with `ha.reason = hold_window`, role stays `STANDBY`.
  - `probeFailingAtStartOnlyDelaysTheRenew` (Review Focus 4): acquire at 0, probe false at 10 s, true at 20 s → renewed at 20 s, never `leaseLost`, `isOpen()` true after `openForWrites()` and the 20 s renew.
  - `HaEventsTest.promotedCarriesItsFields`: the captured event has `event.action=ha.promoted`, `ha.epoch`, `ha.takeover_kind=unplanned`, `event.duration`.

- [ ] **Step 3: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='RoleMachineTest,HaEventsTest'`
Expected: compilation failure.

- [ ] **Step 4: Implement** `RoleMachine` per the Javadoc algorithm and `HaEvents`.

- [ ] **Step 5: Run the tests to verify they pass.** Same command. Expected: PASS.

- [ ] **Step 6: Commit** the six classes and four test files. Subject: `feat(ha): role state machine (renew, deadline, standby window, hold) and HA events`.

---

### Task 6: `HaRuntime`: wiring lease mode into the engine

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/ha/HaRuntime.java`, `HttpSelfProbe.java`, `HaExit.java`, `PromotionTasks.java`, `Ha.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/WikiEngine.java` (`initialize` ~437: create and install right after `configureWorkingDirectoryAndProperties`; start watching after `fireEvent( WikiEngineEvent.INITIALIZED )`; `shutdown()` ~1851: `HaRuntime.current().close()` first)
- Modify: `wikantik-main/src/main/java/com/wikantik/runtime/boot/BootSequence.java` (`absorbOrRethrow` ~75)
- Test: `wikantik-main/src/test/java/com/wikantik/ha/HaRuntimeTest.java`, `wikantik-main/src/test/java/com/wikantik/runtime/boot/BootSequenceTest.java` (add cases)

**Interfaces:**
- Consumes: Tasks 1, 4, 5.
- Produces:
  - `public final class HaRuntime implements AutoCloseable` — `static HaRuntime create(Properties props, DataSourceSupplier ds)` (single mode returns a runtime whose guard is `WriteGuard.OPEN`, with no thread); `static HaRuntime current()` (never null; a single-mode runtime before install); `static AutoCloseable install(HaRuntime r)` (also installs its guard with `WriteGuards.install`); `HaConfig config()`; `HaRole role()` (`ACTIVE` in single mode); `boolean leaseMode()`; `RoleMachine machine()` (null in single mode); `WriteGuard guard()`; `PromotionTasks promotionTasks()`; `boolean activeJobsAllowed()`; `void setActiveJobsAllowed(boolean)`; `void startWatching(RoleListener promotion)`; `void close()`.
  - `public final class Ha { static boolean isActive(); static boolean mayWrite(); }`. Both are always true in single mode, and both are passed as `BooleanSupplier` method references to code outside `wikantik-main`.
    - `isActive()` = `HaRuntime.current().activeJobsAllowed()`. It turns true at Promotion's "start the active-only jobs" step and false when a drain begins. Scheduled jobs and writer queues gate on it (Task 9).
    - `mayWrite()` = `WriteGuards.current().isOpen()`. It turns true when Promotion opens the guard, which is before the deferred writes run. One-shot write paths that something else invokes gate on it (Task 10, and `DriftSweepService.triggerAsync` in Task 9). The deferred writes run during promotion, and they must not be skipped by a gate that is still false.
  - `@FunctionalInterface interface DataSourceSupplier { DataSource get() throws NamingException; }` nested in `HaRuntime`; the lease store gets `JndiDataSources.lookupOrThrowNaming(datasourceName)` unwrapped by `JdbcLeaseStore` itself.
  - `public final class HttpSelfProbe implements SelfProbe` — `HttpSelfProbe(URI url, Duration timeout)`; `GET`, true only for status 200.
  - `public final class HaExit { static final int LEASE_LOST = 3; static final int STEPPED_DOWN = 0; static void exit(int code); static void setForTests(IntConsumer) }` — `exit` starts a new non-daemon thread `wikantik-ha-exit` that calls `System.exit(code)`, so no pool thread is held while Tomcat's shutdown hook runs.
  - `public final class PromotionTasks { void register(String name, Runnable task); List<String> names(); void runAll(); }` — `runAll` runs in registration order, each in try/catch with a WARN naming the task.
  - Threads (lease mode only): one `ScheduledExecutorService` `wikantik-ha` with fixed delay `renew` for `activeTick` and `poll` for `standbyTick`, each tick dispatched by `machine.role()`; `close()` stops it within 2 s (WARN otherwise).
  - `BootSequence`: a failure whose cause chain holds a `WriteRefusedException` (or an `SQLException` with SQLState `25006`) is logged at WARN `boot step '<name>': write refused by the write guard (standby); continuing` and never aborts the rest, whatever the step's policy.

- [ ] **Step 1: Write the failing tests**
  - `HaRuntimeTest.singleModeHasNoThreadAndAnOpenGuard`: `create(empty props, …)` → `guard() == WriteGuard.OPEN`, `role() == ACTIVE`, `Ha.isActive()` true after install, and no thread named `wikantik-ha` exists after `startWatching`.
  - `HaRuntimeTest.leaseModeStartsStandbyWithTheGuardClosed` (`@RequiresPostgres`): `wikantik.ha.mode=lease`; after install, `WriteGuards.current().isOpen()` is false, `role() == STANDBY`, `Ha.isActive()` false.
  - `HaRuntimeTest.invalidTimingsRefuseStart`: `deadlineSeconds=40` → `IllegalArgumentException` from `create`.
  - `HaRuntimeTest.leaseModeWithoutADataSourceRefusesStart`: lease mode, supplier throws `NamingException` → `IllegalArgumentException("wikantik.ha.mode=lease needs the database …")` (a lease cannot exist without it; silently falling back to single would make two writers).
  - `HaRuntimeTest.leaseLostExitsWithCode3`: `HaExit.setForTests(codes::add)`; drive the listener's `leaseLost()` → `codes == [3]`.
  - `BootSequenceTest.guardRefusalNeverAbortsTheRest`: an `ABORT_REST` step throwing `new IllegalStateException(new WriteRefusedException("x","standby"))` followed by a recording step → the second step ran; one WARN logged.
  - `BootSequenceTest.otherFailuresStillAbort`: unchanged behaviour for a plain `IllegalStateException`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='HaRuntimeTest,BootSequenceTest'`
Expected: compilation failure, then `guardRefusalNeverAbortsTheRest` fails.

- [ ] **Step 3: Implement.** In `WikiEngine.initialize`, `HaRuntime.create` failing with `IllegalArgumentException` becomes a `WikiException` (start refused, as the design requires). `startWatching` is given the `Promotion` listener from Task 12; until then pass a listener that logs and calls `machine.openForWrites()` and `markActive()`, replaced in Task 12.

- [ ] **Step 4: Run the tests to verify they pass**, plus `-Dtest='WikiEngineDataSourceBootStepsTest,TestEngineSafetyTest'`. Expected: PASS.

- [ ] **Step 5: Commit** the five classes, the two engine files and the tests. Subject: `feat(ha): HaRuntime wires lease mode into start and shutdown; guard refusals never abort boot`.

---

### Task 7: The standby role filter and readiness

**Files:**
- Create: `wikantik-rest/src/main/java/com/wikantik/rest/HaRoleFilter.java`
- Modify: `wikantik-observability/src/main/java/com/wikantik/observability/HealthServlet.java` (~43-95: `/api/health/ready`)
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml` (HaRoleFilter declared and mapped `/*` **before** `RequestCorrelationFilter` ~41; `HealthServlet` mapped also to `/api/health/ready`; `InternalNetworkFilter` gains `/api/health/ready` and `/api/health/drain`)
- Test: `wikantik-rest/src/test/java/com/wikantik/rest/HaRoleFilterTest.java`, `wikantik-observability/src/test/java/com/wikantik/observability/HealthServletReadinessTest.java`

**Interfaces:**
- Consumes: Task 6 `HaRuntime.current()`, `role()`, `leaseMode()`.
- Produces:
  - `HaRoleFilter`: single mode → `chain.doFilter` after one field read. Lease mode: pass list (Global Constraints) always passes; `STANDBY`/`PROMOTING`/`EXITING` → `503`, `Retry-After: 5`, JSON `{"error":"standby","role":"<role>"}`; `DRAINING` → `503` for every method other than `GET`/`HEAD`/`OPTIONS` and for every `/api/collab/*` request, else pass. It counts in-flight requests (`static int inFlight()`), incremented before `doFilter`, decremented in `finally`, excluding the pass list.
  - Readiness: lease mode → `200 {"role":"active"}` only when `role() == ACTIVE` (set by `markActive()` at the end of promotion); else `503 {"role":"standby"|"promoting"|"draining"}` (`EXITING` reports `draining`). Single mode → exactly the `/api/health` answer.

- [ ] **Step 1: Write the failing tests**
  - `HaRoleFilterTest.singleModePassesEverything`.
  - `standbyAnswers503WithRetryAfter`: `GET /wiki/Main` → 503, header `Retry-After: 5`, chain not called.
  - `standbyPassesHealthReadyDrainMetricsAndAdminHa`: each of `/api/health`, `/api/health/ready`, `/api/health/drain`, `/metrics`, `/admin/ha`, `/admin/ha/hold` reaches the chain.
  - `standbyRefusesOtherAdmin`: `/admin/users` → 503.
  - `drainingRefusesCollabAndWrites` (Review Focus 5): `POST /api/pages/X` → 503; `GET /api/collab/s/pull` → 503; `GET /api/pages/X` passes.
  - `inFlightIsCountedAndReleasedOnException`: chain throws → `inFlight()` back to 0.
  - `HealthServletReadinessTest`: `singleModeReadyEqualsHealth`; `standbyIs503WithRole`; `promotingIs503`; `activeIs200`; `drainingIs503Draining`.
  - `web.xml` check in `HaRoleFilterTest.isTheFirstFilterMapping`: parse `wikantik-war/src/main/webapp/WEB-INF/web.xml` (relative path from the module, as other web.xml tests do) and assert the first `<filter-mapping>` names `HaRoleFilter`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-rest -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=HaRoleFilterTest` and `mvn test -pl wikantik-observability -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=HealthServletReadinessTest`
Expected: compilation failure.

- [ ] **Step 3: Implement** the filter, the readiness branch (dispatch on `request.getServletPath()`), and the `web.xml` entries.

- [ ] **Step 4: Run the tests to verify they pass.** Same commands. Expected: PASS.

- [ ] **Step 5: Commit** the five files. Subject: `feat(ha): standby role filter and /api/health/ready`.

---

### Task 8: Boot-write audit (deliverable, no production code)

**Files:**
- Create: `docs/superpowers/plans/2026-12-03-blue-green-stage-c-boot-writes.md` (the audit table)
- Create (not committed in this task; committed by Task 10): `wikantik-main/src/test/java/com/wikantik/ha/StandbyBootWritesTest.java`

**Interfaces:**
- Consumes: Tasks 1, 2, 6 (a lease-mode `TestEngine` whose guard is closed counts refusals in `WriteGuards.refusals()`).
- Produces: the audit table, one row per shared write reachable on a standby, with columns `Where (file:line)` | `Trigger (boot step / POST_SAVE_BEGIN listener / scheduler / request)` | `Writes (table or page files)` | `Ruling: active-only (Task 9) / deferred to promotion (Task 10) / skipped on standby (Task 10) / not reachable on standby (why)`.

- [ ] **Step 1: Seed the table from the stage C inventory.** Start with these known rows, verifying each `file:line`:
  - Boot: `LoginTokens.wire` import (`auth/login/LoginTokens.java` ~53) → deferred; `BootstrapEmbeddingIndexer.startIfNeeded` (`search/subsystem/SearchWiringHelper.java` ~318) → deferred; `DefaultStructuralIndexService.rebuild` → `persistCanonicalId` (`pagegraph/spine/DefaultStructuralIndexService.java:178`, thread from `PageGraphWiringHelper.java` ~121) → skipped on standby, promotion re-runs `rebuild()`; `OntologyRebuildCoordinator.rebuildIfEmpty` (`ontology/runtime/OntologyWiringHelper.java` ~126) → runs (work folder) but its completion hooks (`CitationWiringHelper` ~137 `reconcileAll`, `DriftWiringHelper` ~77 `triggerAsync`) → active-only, promotion runs them if the standby rebuilt.
  - Schedulers and queues (Task 9): embedding queue (`AsyncEmbeddingIndexListener.java:155`), connector tick (`wikantik-connectors/…/runtime/ConnectorRuntime.java:158`), `WorkDaemon` (`work/runtime/WorkDaemon.java:57`), `EffectEvaluationScheduler`, `ReaderAnalyticsScheduler`, `DefaultRetrievalQualityRunner.scheduleNightly` (~117), `BundleEvalScheduler` (~66), `OntologyRebuildScheduler` (~117, ~144), `DriftSweepService.triggerAsync` (~167), collab tick (`collab/adapter/CollabWiring.java:126`), `AuditWriterThread`, query-log and briefing-log writers, `ApiKeyService` touch (~259).
  - Listeners (Task 10): `CollabPageEventListener` (POST_SAVE_BEGIN/END), `StructuralIndexEventListener` → `applyIncrementalUpdate` persist (~374), `LastLoginEventListener` (login, not save), `PageOwnershipSaveFilter.postSave` (save pipeline only: confirm `PageOwnerService.getOwner` find-or-create writes).

- [ ] **Step 2: Find what the inventory missed.**
  - List every `BootStep` in `WikiEngine.dataSourceBootSteps` (~1013-1208) plus `initManagers`, `initAuditSubsystem` and `initExtraComponents`, and read each for a write at start.
  - List every listener on `POST_SAVE_BEGIN` registered on the `FilterManager`. `PageDirectoryWatcher.invalidateCaches` (~346) fires only to those listeners on a standby.
  - List every scheduled executor or thread in production code (`grep -rn "scheduleAtFixedRate\|scheduleWithFixedDelay\|new Thread(\|WikiBackgroundThread"`).

- [ ] **Step 3: Measure.** Write `StandbyBootWritesTest.standbyBootAttemptsNoSharedWrite` (`@RequiresPostgres`):
  - Bind `PostgresTestDb.createDataSource()` as `jdbc/WikiDatabase` in `TestJNDIContext`.
  - Build a `TestEngine` with `wikantik.ha.mode=lease` and its own temp page and work folders.
  - Pre-set the lease to held by another holder with a far expiry, so this engine stays standby.
  - Wait for the structural-index bootstrap thread and the ontology `rebuildIfEmpty` to finish.
  - Write a page file directly into the page folder, so the watcher fires `POST_SAVE_BEGIN`, and wait 5 s.
  - Assert `WriteGuards.refusals() == 0`.
  - Add a Log4j appender that collects every `WriteRefusedException` / SQLState `25006` message with its logger name.
  - Run it now: it FAILS, listing refusal sources. Every source it lists must appear in the table; add rows for any that do not.

- [ ] **Step 4: Commit** the audit document only. Subject: `docs(ha): stage C boot-write audit, each shared write classified`.

---

### Task 9: Active-only jobs and writer queues

**Files** (each a per-tick or per-submit check; no job is stopped or restarted by a role change):
- Modify: `search/embedding/AsyncEmbeddingIndexListener.java` (~155), `work/runtime/WorkDaemon.java` (loop), `insights/runtime/EffectEvaluationScheduler.java`, `insights/runtime/ReaderAnalyticsScheduler.java`, `knowledge/eval/DefaultRetrievalQualityRunner.java` (~117-135), `knowledge/eval/BundleEvalScheduler.java` (~66), `ontology/runtime/OntologyRebuildScheduler.java` (~117, ~144), `drift/DriftSweepService.java` (~167), `collab/adapter/CollabWiring.java` (~126 tick), `audit/AuditWriterThread.java`, `knowledge/querylog/QueryLogWiring.java`, `knowledge/querylog/BriefingLogWiring.java`, `auth/apikeys/ApiKeyService.java` (~259) — all under `wikantik-main/src/main/java/com/wikantik/`
- Modify: `wikantik-connectors/src/main/java/com/wikantik/connectors/runtime/ConnectorRuntime.java` (~158) and its wiring `wikantik-main/…/derived/ConnectorWiringHelper.java` (~136)
- Modify: every further row the Task 8 audit ruled "active-only"
- Test: one focused test per class, named `<Class>ActiveOnlyTest`, under the matching test package

**Interfaces:**
- Consumes: Task 6 `Ha::isActive` (`BooleanSupplier`).
- Produces: each component gains a `BooleanSupplier mayRun` collaborator. It is a constructor parameter where the class is built in one place, otherwise a package-private setter. The default is `() -> true`. Its wiring passes `Ha::isActive`, except `DriftSweepService.triggerAsync`: the sweep is triggered by others (the ontology hook, admin), so it gets `Ha::mayWrite`. `ConnectorRuntime.startDueTickScheduler(…)` gains an overload taking the `BooleanSupplier`.
- Behaviour:
  - A tick or submit with `mayRun == false` does nothing and logs at DEBUG.
  - `AuditWriterThread` does not poll its queue while `!mayRun`. Entries wait; overflow is counted by the existing dropped counter. They are written once `mayRun` turns true.
  - Query-log, briefing-log and API-key-touch writers drop the work at submit while `!mayRun`.

- [ ] **Step 1: Write the failing tests.** For each class, `<Class>ActiveOnlyTest.doesNothingWhileNotActive` and `runsWhenActive`, driving one tick (or submit) with `mayRun` false then true against the class's existing fakes or Mockito mocks, asserting the repository / service was not called, then called once. For `AuditWriterThread`: `entriesWaitWhileStandbyAndAreWrittenAfter` — queue 10 entries with `mayRun=false`, 200 ms later `InMemoryAuditRepository` holds 0; flip to true → 10 written in order.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='*ActiveOnlyTest'` and the same for `-pl wikantik-connectors`.
Expected: FAIL / compile errors.

- [ ] **Step 3: Implement** the checks and the wiring.

- [ ] **Step 4: Run the tests to verify they pass**, plus each touched class's existing test class. Expected: PASS.

- [ ] **Step 5: Commit** every file by name. Subject: `feat(ha): background jobs that write shared state run only on the active container`.

---

### Task 10: Boot one-shots and save listeners: deferred to promotion or skipped on the standby

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/login/LoginTokens.java` (import deferred when not active)
- Modify: `wikantik-main/src/main/java/com/wikantik/search/subsystem/SearchWiringHelper.java` (~318: `startIfNeeded` deferred when not active)
- Modify: `wikantik-main/src/main/java/com/wikantik/pagegraph/spine/DefaultStructuralIndexService.java` (`rebuild` ~178 and `applyIncrementalUpdate` ~374 skip `persistCanonicalId` when `!mayPersist`)
- Modify: `wikantik-main/src/main/java/com/wikantik/ontology/runtime/OntologyRebuildCoordinator.java` (~176-180: hooks run only when `Ha.mayWrite()`; otherwise record `rebuiltWhileStandby = true`)
- Modify: `wikantik-main/src/main/java/com/wikantik/collab/adapter/CollabPageEventListener.java`, `wikantik-main/src/main/java/com/wikantik/auth/LastLoginEventListener.java`
- Modify: every further row the Task 8 audit ruled "deferred" or "skipped"
- Test: `StandbyBootWritesTest.java` (from Task 8), `wikantik-main/src/test/java/com/wikantik/ha/StandbyLoginTest.java`, plus `DeferredBootWritesTest.java`

**Interfaces:**
- Consumes: Task 6 `HaRuntime.current().promotionTasks().register(name, task)`, `Ha::isActive` (deferral decision at boot), `Ha::mayWrite` (gates below).
- Produces:
  - `DefaultStructuralIndexService.setPersistAllowed(BooleanSupplier)` (default `() -> true`; wired `Ha::mayWrite`). `CollabPageEventListener` and `LastLoginEventListener` gate on `Ha::mayWrite` too.
  - Each deferred task calls the underlying operation directly (the import, `startIfNeeded`, `rebuild()`, `runCompletionHooks()`), never the wrapper that decided to defer it.
  - `boolean OntologyRebuildCoordinator.rebuiltWhileStandby()` and `void runCompletionHooks()`.
  - Registered promotion tasks, in this order (names exact): `remember-me-import`, `embedding-reconcile`, `structural-index-persist` (calls `rebuild()`), `ontology-hooks` (calls `runCompletionHooks()` only if `rebuiltWhileStandby()`).
  - In single mode nothing is registered and every path behaves as today (`Ha.isActive()` is true at boot).

- [ ] **Step 1: Write the failing tests**
  - `StandbyBootWritesTest.standbyBootAttemptsNoSharedWrite` (Task 8's test, unchanged): must now pass.
  - `StandbyBootWritesTest.aGuardRefusalDuringBootDoesNotStopStartUp`: inject a boot step that writes (test-only `BootStep` through the `dataSourceBootSteps` seam used by `WikiEngineDataSourceBootStepsTest`) → the engine finishes `initialize` and later steps' services exist.
  - `DeferredBootWritesTest.standbyRegistersTheDeferredWritesInOrder`: lease-mode standby engine → `promotionTasks().names()` equals `[remember-me-import, embedding-reconcile, structural-index-persist, ontology-hooks]` (plus any rows the audit added, in the documented order).
  - `DeferredBootWritesTest.deferredWritesRunWithTheGuardOpenBeforeJobsStart`: standby engine. Call `machine.openForWrites()` with `activeJobsAllowed` still false, then `promotionTasks().runAll()`. `page_canonical_ids` now holds the authored ids, and no `25006` was logged.
  - `DeferredBootWritesTest.singleModeRegistersNothingAndPersistsAtBoot`: `page_canonical_ids` has the authored ids after boot.
  - `StandbyLoginTest.standbyLoginSucceedsWithoutLastLoginWrite` (Review Focus 1): a standby `TestEngine` with a JDBC user database; log in `testbot` → authenticated, `users.last_login` unchanged, no `25006` logged.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='StandbyBootWritesTest,DeferredBootWritesTest,StandbyLoginTest'`
Expected: FAIL (refusals listed; no tasks registered).

- [ ] **Step 3: Implement.**

- [ ] **Step 4: Run the tests to verify they pass**, plus `-Dtest='DefaultStructuralIndexService*Test,OntologyRebuildCoordinator*Test,CollabPageEventListener*Test,LastLoginEventListener*Test,LoginTokensTest'`. Expected: PASS.

- [ ] **Step 5: Commit** every file, including `StandbyBootWritesTest.java`. Subject: `feat(ha): a standby boots with no shared write; boot-time writes are deferred to promotion`.

---

### Task 11: `StandbyCatchUp`

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/ha/StandbyCatchUp.java`, `PageListingSnapshot.java`, `ChunkTableFingerprint.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/providers/PageDirectoryWatcher.java` (`processCreatedOrModified` ~284 and `processDeleted` ~313 become package-visible `void processExternalChange(String)` / `void processExternalDelete(String)`), `CachingProvider.java` (expose `PageDirectoryWatcher externalChanges()` beside `getRealProvider()` ~663)
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/authorize/DefaultGroupManager.java` (add `public void reload() throws WikiSecurityException`)
- Modify: `wikantik-main/src/main/java/com/wikantik/ha/HaRuntime.java` (schedule `catchUp.runOnce()` every `refresh` while `STANDBY`)
- Modify: `wikantik-main/src/main/java/com/wikantik/WikiEngine.java` (build `StandbyCatchUp` after boot and hand it to `HaRuntime`; this method may call `getManager`)
- Test: `wikantik-main/src/test/java/com/wikantik/ha/StandbyCatchUpTest.java`, `PageListingSnapshotTest.java`, `ChunkTableFingerprintTest.java`, `wikantik-main/src/test/java/com/wikantik/auth/authorize/DefaultGroupManagerReloadTest.java`

**Interfaces:**
- Consumes: Task 10 `DefaultStructuralIndexService` (persist skipped while standby); existing `DatabasePolicy.refresh()` (`auth/DatabasePolicy.java:104`), `ConnectorConfigService.rebuild()` (`derived/ConnectorConfigService.java:328`), `DefaultPageGraphService.invalidateCache()` (`pagegraph/DefaultPageGraphService.java:93`), `RefreshableChunkVectorIndex.reload()`, `LuceneBm25ChunkIndex.reload()` (~199), `OntologyPageSyncQueue.saved/deleted(String)`.
- Produces:
  - `public record PageListingSnapshot(Map<String, Entry> pages)` with `record Entry(int version, long lastModified)`, `static PageListingSnapshot of(Collection<Page>)`, `Diff diff(PageListingSnapshot newer)` returning `record Diff(Set<String> changed, Set<String> added, Set<String> deleted)` with `boolean isEmpty()`.
  - `public final class ChunkTableFingerprint` — `ChunkTableFingerprint(DataSource ds)`; `Optional<String> read()` from
    `SELECT (SELECT count(*) FROM kg_content_chunks), (SELECT max(modified) FROM kg_content_chunks), (SELECT count(*) FROM content_chunk_embeddings), (SELECT max(updated) FROM content_chunk_embeddings)` joined as a string; empty on failure (WARN).
  - `public final class StandbyCatchUp` — `StandbyCatchUp(Deps deps)` (a record of the collaborators above plus `PageProvider realProvider`, `PageDirectoryWatcher watcher`); `Result runOnce()` returning `record Result(int changed, int added, int deleted, boolean chunksReloaded)`.
- Behaviour of `runOnce` (in order):
  1. Take a listing from `realProvider.getAllPages()` (the provider under `CachingProvider`, so the cache cannot hide a change) and diff it with the last listing.
  2. For each changed or added page: `watcher.processExternalChange`, then `ontologyQueue.saved(slug)`. For each deleted page: `watcher.processExternalDelete`, then `ontologyQueue.deleted(slug)`.
  3. If the diff is not empty: `structuralIndex.rebuild()`, then `pageGraph.invalidateCache()`. The for-agent cache is keyed `canonicalId:updatedAtMillis`, so the rebuild makes stale entries unreachable; no flush is needed.
  4. If the chunk fingerprint differs from the last one: `reload()` on the dense index and the BM25 chunk index.
  5. Always: `databasePolicy.refresh()`, `groupManager.reload()`, `connectorConfig.rebuild()`. Each sub-step runs in its own try/catch with a WARN, so one failing area never blocks the others.
  - The first run only records the baseline listing and fingerprint.
  - Nothing beyond step 5 runs when the diff is empty and the fingerprint is unchanged. Step 5's three reads are cheap and do not depend on pages.

- [ ] **Step 1: Write the failing tests**
  - `PageListingSnapshotTest.diffFindsChangedAddedDeleted` and `identicalListingsHaveEmptyDiff`.
  - `ChunkTableFingerprintTest` (`@RequiresPostgres`, truncate `content_chunk_embeddings, kg_content_chunks`): `changesOnInsertAndOnDelete`.
  - `DefaultGroupManagerReloadTest.reloadPicksUpAGroupAddedBehindItsBack`: add a group through a second `JDBCGroupDatabase` on the same `PostgresTestDb`; `reload()` → `getGroup(name)` found; a group deleted behind its back disappears.
  - `StandbyCatchUpTest` (a `TestEngine` in lease mode, standby, own page folder; `@RequiresPostgres`):
    - `pageChangedOutsideIsFoundEverywhereAfterOneCatchUp`: baseline run. Write `CatchUpProbe.md` with frontmatter `cluster: catchup-test` plus a hub page `CatchUpHub.md` (`type: hub`, `cluster: catchup-test`) that links to it. Run once. Then all of these hold: search finds a unique word from the body; `ReferenceManager.findReferrers("CatchUpProbe")` contains `CatchUpHub`; `pageGraph.snapshot(adminSession)` has an edge `CatchUpHub → CatchUpProbe`; `structuralIndex.listClusters()` includes `catchup-test`.
    - `deletedPageDisappears`: delete the file, run once; search, references and the structural index no longer have it.
    - `nothingRunsWhenNothingChanged`: second run with no change → `Result(0,0,0,false)`, and a spy structural index saw no `rebuild()`.
    - `chunkChangeReloadsTheIndexes`: insert one chunk row through `Jdbc.unguarded` → `chunksReloaded` true; a spy `RefreshableChunkVectorIndex` saw `reload()` once.
    - `grantsAndGroupsRefreshEveryRun`: spies saw `refresh()` and `reload()`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='StandbyCatchUpTest,PageListingSnapshotTest,ChunkTableFingerprintTest,DefaultGroupManagerReloadTest'`
Expected: compilation failure.

- [ ] **Step 3: Implement.** `DefaultGroupManager.reload()` builds a new map from `groupDatabase.groups()` and swaps it under the existing lock; it fires `GROUP_ADD`/`GROUP_REMOVE` only for real differences.

- [ ] **Step 4: Run the tests to verify they pass**, plus `-Dtest='PageDirectoryWatcher*Test,DefaultGroupManager*Test'`. Expected: PASS.

- [ ] **Step 5: Commit** every file. Subject: `feat(ha): standby catch-up for the structural index, Page Graph, chunk indexes, grants, groups and connectors`.

---

### Task 12: Promotion

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/ha/Promotion.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/WikiEngine.java` (pass `Promotion` to `startWatching`, replacing Task 6's placeholder)
- Test: `wikantik-main/src/test/java/com/wikantik/ha/PromotionTest.java`

**Interfaces:**
- Consumes: Task 5 `RoleMachine.openForWrites()`, `markActive()`, `HaEvents.promoted`; Task 6 `PromotionTasks.runAll()`, `setActiveJobsAllowed`, `HaExit`; Task 11 `StandbyCatchUp.runOnce()`.
- Produces: `public final class Promotion implements RoleListener` — `Promotion(RoleMachine machine, StandbyCatchUp catchUp, PromotionTasks tasks, HaRuntime runtime, MonotonicClock clock)`.
  - `acquired(epoch, kind)` runs on its own thread `wikantik-ha-promotion`, so the renew ticks continue during promotion. The steps, in order: `catchUp.runOnce()`, `machine.openForWrites()`, `tasks.runAll()`, `runtime.setActiveJobsAllowed(true)`, `machine.markActive()`, then `HaEvents.promoted(holder, epoch, kind, elapsedNanos)`.
  - `elapsedNanos > 10 s` additionally logs a WARN `promotion took <n> ms (target 10 s)`.
  - `leaseLost()` calls `HaExit.exit(HaExit.LEASE_LOST)`.

- [ ] **Step 1: Write the failing tests** (Mockito mocks / fakes for each collaborator, `InOrder`)
  - `stepsRunInTheDesignOrder`: `InOrder` shows `runOnce`, `openForWrites`, `runAll`, `setActiveJobsAllowed(true)`, `markActive`.
  - `guardIsClosedDuringTheFinalCatchUp`: inside the `runOnce` answer, `machine.isOpen()` is false.
  - `promotedEventCarriesEpochKindAndDuration`: captured event `ha.epoch=4`, `ha.takeover_kind=unplanned`, `event.duration > 0`.
  - `aFailingDeferredTaskDoesNotStopPromotion`: `runAll` is real with one throwing task → role ends `ACTIVE`.
  - `readinessTurns200OnlyAfterMarkActive`: `HaRuntime.current().role()` is `PROMOTING` during `runAll`, `ACTIVE` after.
  - `leaseLostExits3`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PromotionTest`
Expected: compilation failure.

- [ ] **Step 3: Implement.**

- [ ] **Step 4: Run the tests to verify they pass.** Same command. Expected: PASS.

- [ ] **Step 5: Commit** the three files. Subject: `feat(ha): promotion: final catch-up, open the guard, deferred writes, jobs, ready`.

---

### Task 13: Planned handover and the drain endpoint

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/ha/Drain.java`
- Create: `wikantik-observability/src/main/java/com/wikantik/observability/HaDrainServlet.java` (`POST /api/health/drain`)
- Modify: `wikantik-main/src/main/java/com/wikantik/collab/CollabSessionRegistry.java` (add `public void drainForHandover()`), `collab/DraftAdmin.java`/`collab/Answers.java` as needed
- Modify: `wikantik-main/src/main/java/com/wikantik/audit/AuditWriterThread.java` (reuse `shutdownAndDrain`)
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml` (servlet + mapping `/api/health/drain`)
- Test: `wikantik-main/src/test/java/com/wikantik/ha/DrainTest.java`, `wikantik-main/src/test/java/com/wikantik/collab/CollabDrainForHandoverTest.java`, `wikantik-observability/src/test/java/com/wikantik/observability/HaDrainServletTest.java`

**Interfaces:**
- Consumes: Task 5 `beginDrain()`, `release()`, `HaEvents.steppedDown`; Task 6 `HaExit`, `setActiveJobsAllowed`; Task 7 `HaRoleFilter.inFlight()`.
- Produces:
  - `public final class Drain` — `Drain(Deps deps)`. `Outcome stepDown(String reason, boolean exitAfter)`, where `reason` is `step_down` or `sigterm`, returns `enum Outcome { DRAINED, NOT_ACTIVE, HOLD_SET, ALREADY_DRAINING, SINGLE_MODE }`. It is idempotent (an `AtomicBoolean`).
  - The sequence, in order:
    1. `machine.beginDrain()` (readiness 503 `draining`; the filter refuses new writes).
    2. Wait until `HaRoleFilter.inFlight() <= ownRequests` or `drain` elapses (WARN with the count left). `ownRequests` is 1 when the drain was started by an HTTP request, else 0.
    3. `collabRegistry.drainForHandover()`.
    4. `runtime.setActiveJobsAllowed(false)`.
    5. `auditWriter.shutdownAndDrain(Duration.ofSeconds(10))`.
    6. `machine.release()`.
    7. `HaEvents.steppedDown(holder, epoch, reason)`.
    8. If `exitAfter`, `HaExit.exit(HaExit.STEPPED_DOWN)`.
  - It refuses with `HOLD_SET` before step 1 when `store.read().hold()` is true.
  - `CollabSessionRegistry.drainForHandover()` stores every live session's markers (as `close()` does) and answers every parked pull with an empty batch (`Answers.wakeAll(List.of(), completions)` per live session), so clients re-poll.
  - `HaDrainServlet`:
    - Requires header `X-Wikantik-Drain-Token` equal to `System.getProperty("wikantik.ha.drainToken")`. A missing property or a mismatch gets `403`.
    - Single mode, standby or exiting: answers `200 {"drained":false,"reason":"<outcome>"}` at once.
    - Active: runs `drain.stepDown("sigterm", false)` synchronously, because the process is already stopping. It answers `200 {"drained":true}` when done.

- [ ] **Step 1: Write the failing tests**
  - `DrainTest.stepDownSequenceInOrder`: `InOrder` over fakes: `beginDrain`, wait, `drainForHandover`, jobs off, `shutdownAndDrain`, `release`, `steppedDown` event, exit code `0`.
  - `inFlightRequestsFinishFirst`: `inFlight` reports 2 for 300 ms then 0 → `release` called after ≥ 300 ms.
  - `drainIsBoundedByDrainSeconds`: `inFlight` stuck at 3, `drain = 500 ms` → completes in < 1.5 s with a WARN naming 3.
  - `holdSetRefusesBeforeDraining`: `HOLD_SET`, `beginDrain` never called.
  - `secondCallIsAlreadyDraining`, `standbyIsNotActive`, `singleModeIsSingleMode`.
  - `releaseFailureStillExits`: `release()` returns false → WARN, exit still requested (the standby then waits out the lease).
  - `CollabDrainForHandoverTest.parkedPullIsAnsweredAndMarkersStored` (follow `CollabWiringTest.closeStoresTheDraftMarkersOfTheLiveSessions`): a parked pull's completion ran with an empty batch; the store holds the session's markers.
  - `HaDrainServletTest`: `missingTokenIs403`, `wrongTokenIs403`, `singleModeAnswersAtOnce`, `activeDrainsThenAnswers`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='DrainTest,CollabDrainForHandoverTest'` and `mvn test -pl wikantik-observability -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=HaDrainServletTest`
Expected: compilation failure.

- [ ] **Step 3: Implement.**

- [ ] **Step 4: Run the tests to verify they pass.** Same commands. Expected: PASS.

- [ ] **Step 5: Commit** every file. Subject: `feat(ha): planned handover drains, closes co-editing, releases the lease and exits`.

---

### Task 14: The Tomcat stop listener (SIGTERM drains first)

**Files:**
- Create: `wikantik-tomcat-listener/pom.xml` (packaging `jar`, `finalName` `wikantik-tomcat-listener`, one dependency `org.apache.tomcat:tomcat-catalina:${tomcat.version}` `provided`; no Wikantik dependency)
- Create: `wikantik-tomcat-listener/src/main/java/com/wikantik/tomcat/HaDrainListener.java`
- Modify: `pom.xml` (`<module>wikantik-tomcat-listener</module>` after `wikantik-util` ~238)
- Modify: `docker/config/server.xml` (add `<Listener className="com.wikantik.tomcat.HaDrainListener" drainUrl="http://127.0.0.1:8080/api/health/drain" timeoutSeconds="25" />` after the existing listeners)
- Modify: `Dockerfile` (build stage: `mvn -B clean package -pl wikantik-war,wikantik-tomcat-listener -am -DskipTests`; runtime: `COPY --from=build /src/wikantik-tomcat-listener/target/wikantik-tomcat-listener.jar ${CATALINA_HOME}/lib/`)
- Modify: `bin/tests/test-entrypoint.sh` (assert the jar and the listener line are in the image)
- Test: `wikantik-tomcat-listener/src/test/java/com/wikantik/tomcat/HaDrainListenerTest.java`

**Interfaces:**
- Consumes: Task 13 `POST /api/health/drain`, header `X-Wikantik-Drain-Token`, system property `wikantik.ha.drainToken`.
- Produces: `public final class HaDrainListener implements LifecycleListener`. Setters `setDrainUrl(String)` and `setTimeoutSeconds(int)`, with defaults `http://127.0.0.1:8080/api/health/drain` and `25`.
  - On `Lifecycle.BEFORE_INIT_EVENT`: if `wikantik.ha.drainToken` is unset, it sets it to 32 hex chars from `SecureRandom`.
  - On `Lifecycle.BEFORE_STOP_EVENT`: it POSTs with the token header and blocks until the answer or the timeout.
  - It logs through `org.apache.juli.logging.LogFactory`, and never throws: any failure is a WARN and shutdown carries on.
  - `25` keeps the drain inside compose's `stop_grace_period: 30s`.

- [ ] **Step 1: Write the failing tests** (a JDK `com.sun.net.httpserver.HttpServer` on an ephemeral port stands in for the webapp)
  - `beforeInitSetsATokenOnce`: two `BEFORE_INIT_EVENT`s → the same 32-hex token.
  - `beforeStopPostsWithTheTokenAndWaits`: the server sleeps 300 ms before answering → `lifecycleEvent` returns after ≥ 300 ms; the request carried the header.
  - `unreachableWebappNeverThrows`: closed port → returns, no exception.
  - `timeoutIsHonoured`: server never answers, `timeoutSeconds=1` → returns within 2 s.
  - `bin/tests/test-entrypoint.sh` gains `test_ha_drain_listener_in_image`: `docker run --rm --entrypoint sh <image> -c 'ls $CATALINA_HOME/lib/wikantik-tomcat-listener.jar && grep -q HaDrainListener $CATALINA_HOME/conf/server.xml'`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-tomcat-listener -Dsurefire.failIfNoSpecifiedTests=false -Dtest=HaDrainListenerTest`
Expected: build failure (module missing).

- [ ] **Step 3: Implement** the module, the server.xml line and the Dockerfile lines.

- [ ] **Step 4: Run the tests to verify they pass.** Same command → PASS. Then `bin/agent-build.sh start image -- docker build -t wikantik:stagec-test .`, `bin/agent-build.sh wait image 540` → `SUCCESS exit=0`, then `bash bin/tests/test-entrypoint.sh` → the new case passes.

- [ ] **Step 5: Commit** every file. Subject: `feat(ha): Tomcat stop listener asks the webapp to drain before Tomcat stops`.

---

### Task 15: Frozen-writer detection (`ha.epoch`, `ha.stale_write`)

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/providers/VersioningFileProvider.java` (`putPageText` ~425-447: record `<version>.ha.epoch` in lease mode; check the previous version's epoch before saving)
- Create: `wikantik-main/src/main/java/com/wikantik/ha/StaleWriteDetector.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/providers/PageDirectoryWatcher.java` (`processExternalChange` calls the detector)
- Modify: `wikantik-main/src/main/java/com/wikantik/ha/Promotion.java` (records the promotion wall time for the detector)
- Test: `wikantik-main/src/test/java/com/wikantik/ha/StaleWriteDetectorTest.java`

**Interfaces:**
- Consumes: Task 5 `RoleMachine.epoch()`, `HaEvents.staleWrite`; Task 12 `Promotion`.
- Produces: `public final class StaleWriteDetector`:
  - `static void check(String page, int version, Properties versionProps, long fileLastModified)`. It logs `ha.stale_write` when all of these hold: lease mode; this container is `ACTIVE`; `versionProps` has `<version>.ha.epoch` lower than our epoch; `fileLastModified > promotedAtMillis`.
  - Versions with no `ha.epoch` are never flagged.
  - `static void promotedAt(long epochMillis)`.
- `VersioningFileProvider.putPageText`, before archiving, calls `check` for the current latest version. After a successful save in lease mode it writes `<newVersion>.ha.epoch = <epoch>`. Single mode writes no `ha.epoch`.

- [ ] **Step 1: Write the failing tests**
  - `lowerEpochVersionOnTheWatcherPathRaisesStaleWrite`: active at epoch 5, promoted at T. A version with `ha.epoch=4` and mtime T+1 s reaches `processExternalChange` → one `ha.stale_write` with `ha.page`, `ha.version`, `ha.version_epoch=4`.
  - `lowerEpochVersionRaisesStaleWriteOnTheNextSave`: same, met by `putPageText`; the save still succeeds.
  - `versionWithNoEpochIsNotFlagged`: an operator's `pages-push` file with no epoch → no event.
  - `versionWrittenBeforePromotionIsNotFlagged`: mtime T−1 s → no event.
  - `singleModeWritesNoEpoch`: `page.properties` has no `.ha.epoch` key after a save.
  - `leaseModeRecordsTheEpoch`: `3.ha.epoch=5` after the third save at epoch 5.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=StaleWriteDetectorTest`
Expected: compilation failure.

- [ ] **Step 3: Implement.**

- [ ] **Step 4: Run the tests to verify they pass**, plus `-Dtest='VersioningFileProvider*Test,PageDirectoryWatcher*Test'`. Expected: PASS.

- [ ] **Step 5: Commit** every file. Subject: `feat(ha): each save records its lease epoch; a late save by an old writer raises ha.stale_write`.

---

### Task 16: Admin endpoints, metrics and capabilities

**Files:**
- Create: `wikantik-rest/src/main/java/com/wikantik/rest/AdminHaResource.java`
- Create: `wikantik-main/src/main/java/com/wikantik/ha/HaMetrics.java`
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml` (servlet + mapping `/admin/ha` and `/admin/ha/*`)
- Modify: `wikantik-rest/src/main/java/com/wikantik/rest/CapabilitiesResource.java` (~116-130: `result.put("ha", Map.of("mode", …, "leaseSupported", true))`)
- Test: `wikantik-rest/src/test/java/com/wikantik/rest/AdminHaResourceTest.java`, `wikantik-main/src/test/java/com/wikantik/ha/HaMetricsTest.java`, `wikantik-rest/src/test/java/com/wikantik/rest/CapabilitiesResourceTest.java` (add a case)

**Interfaces:**
- Consumes: Task 4 `LeaseStore.read/setHold`; Task 5 `RoleMachine`; Task 13 `Drain.stepDown`.
- Produces:
  - `GET /admin/ha` returns `200`:
    - Single mode: `{"mode":"single"}`.
    - Lease mode: `{"mode":"lease","role","holderId","epoch","deadlinePassed","lease":{"holder","epoch","expires","renewed","released","holderVersion","lastTakeover","takeoverKind","hold"}}`. Instants are ISO-8601; nulls are kept (`RestJson.sendJsonKeepingNulls`).
    - Lease row unreadable: `503` via `RestServletBase.sendError`.
  - `POST /admin/ha/step-down` maps `Drain.Outcome` to a status:
    - `DRAINED` → `202 {"state":"draining"}`. The drain runs on a new thread with `exitAfter=true` after the response is written.
    - `NOT_ACTIVE` → `409`.
    - `HOLD_SET` → `409` (message names the hold).
    - `ALREADY_DRAINING` → `409`.
    - `SINGLE_MODE` → `409` (`not in lease mode`).
  - `POST /admin/ha/hold` and `DELETE /admin/ha/hold`: `setHold(true|false)` → `200` with the `GET` body. It works on either container; `409` in single mode.
  - `HaMetrics.register(MeterRegistry, HaRuntime)` gauges:
    - `wikantik_ha_role` with tag `role` ∈ `standby|promoting|active|draining|exiting`: 1 for the current role, 0 otherwise.
    - `wikantik_ha_epoch`.
    - `wikantik_ha_seconds_since_renew`: NaN when this container is not the holder.
    - `wikantik_ha_refused_writes_total`: `WriteGuards.refusals()`, as a FunctionCounter.
    - Registered only in lease mode.
  - Capabilities: `"ha": {"mode": "single"|"lease", "leaseSupported": true}`.

- [ ] **Step 1: Write the failing tests**
  - `AdminHaResourceTest`:
    - `singleModeGetIsModeOnly`.
    - `leaseGetShowsTheRow`: fake store row, field by field.
    - `stepDownOnActiveIs202`.
    - `stepDownRefusedWhileHoldIsSet` (Review Focus 2): `409`, and `Drain.stepDown` saw `HOLD_SET`.
    - `stepDownOnStandbyIs409`.
    - `holdPostAndDeleteToggle`.
    - `singleModeStepDownIs409`.
    - `unreadableLeaseIs503`.
  - `HaMetricsTest.gaugesReflectTheMachine`: role standby → `wikantik_ha_role{role="standby"} = 1`; after a fake acquire → `active = 1`, `wikantik_ha_epoch = 1`.
  - `HaMetricsTest.notRegisteredInSingleMode`.
  - `CapabilitiesResourceTest.reportsHaModeAndLeaseSupport`: default → `{"mode":"single","leaseSupported":true}`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-rest -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='AdminHaResourceTest,CapabilitiesResourceTest'` and `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=HaMetricsTest`
Expected: FAIL / compilation failure.

- [ ] **Step 3: Implement** following `AdminCollabResource` for the servlet shape; register `HaMetrics` from `HaRuntime.startWatching` using `MeterRegistryHolder.get()`.

- [ ] **Step 4: Run the tests to verify they pass.** Same commands. Expected: PASS.

- [ ] **Step 5: CHANGELOG line**: `/api/capabilities` reports `ha.mode` and `ha.leaseSupported`; lease mode adds `/admin/ha`, `/api/health/ready` and HA metrics (opt-in, tested, not deployed).

- [ ] **Step 6: Commit** every file. Subject: `feat(ha): /admin/ha (status, step-down, hold), HA metrics, capabilities report lease support`.

---

### Task 17: Docs, contracts and the decision record

**Files:**
- Modify: `docs/admin/WikantikOperations.md` (new `### 1.25 Lease mode (two containers, blue/green stage C)` after 1.24)
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties` (final wording of the HA section), then `bin/config-reference.sh --write` (regenerated references)
- Modify: `CHANGELOG.md` (`## [Unreleased]`: one summary line for lease mode, if Tasks 3 and 16 did not already say it)
- Modify: `docs/superpowers/specs/2026-12-03-blue-green-stage-c-design.md` status line only (`Status: built in <version>, lease mode tested not deployed`)
- Wiki (controller, through the wikantik admin MCP tools; read each page first, three-way-safe, keep prod footers and CRLF): `SimpleAgilityDecisionLog`, `SimpleAgilityTelemetryContract`, `BlueGreenReleasesDesign`

**Interfaces:**
- Consumes: the final names from Tasks 5 and 16 (events, fields, metrics, endpoints, exit code).
- Produces:
  - Operations 1.25 covers:
    - Turning lease mode on: the keys; each container its own `wikantik.workDir`; one shared page folder and database; `restart: always` or `unless-stopped`; stage D still owns the proxy and compose.
    - The roles and what each endpoint answers; readiness versus health.
    - Step-down and hold, with curl lines.
    - Reading `GET /admin/ha`.
    - What `ha.failover_suppressed` means and how to clear a hold.
    - That exit code `3` is expected after a lost lease.
    - That the first release with stage C must not run beside an older image (`/api/capabilities` `ha.leaseSupported`).
  - `SimpleAgilityDecisionLog`: new `SA-<next free number>` (SA-37 is the latest known; read the page and take the next), titled "Wikantik HA events and metrics (blue/green stage C)". It has three parts:
    - Decision: the six `event.action` names, their fields (Task 5), the four metric names (Task 16), the `/api/health/ready` contract and `ha.leaseSupported`.
    - Why: jakemon alerts on them in stage D.
    - Consequences: renaming any of them needs a superseding entry; stage D's alert rules read them.
  - `SimpleAgilityTelemetryContract`: a section "Wikantik HA" listing the same names, linking the SA entry.
  - `BlueGreenReleasesDesign`: status updated. Stage A shipped in 2.8.14 and stage B in 2.8.16. Stage C is designed (link the spec) and built in this release, with lease mode tested but not deployed. Stages D and E are not started.

- [ ] **Step 1:** Write Operations 1.25 and the CHANGELOG line; run `bin/config-reference.sh --write`.
- [ ] **Step 2:** Verify: `mvn test -pl wikantik-war -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='ConfigSurfaceDriftTest,ConfigReferenceRegressionTest'` → PASS.
- [ ] **Step 3:** Commit the repository files. Subject: `docs(ha): operations guide for lease mode; config reference regenerated`.
- [ ] **Step 4 (controller):** Publish the three wiki edits through the admin MCP (`read_page` then `update_page`), and link the SA entry from `SimpleAgilityTelemetryContract`. Record the SA number in the final report.

---

### Task 18: Two-instance end-to-end IT (opt-in module `ha`)

**Files:**
- Create: `wikantik-it-tests/wikantik-it-test-ha/pom.xml`. Model it on `wikantik-it-test-work/pom.xml`: the reserve-it-ports execution, its own pgvector container and the WAR dependency. It also reserves two app ports, `it.ha.blue.port` and `it.ha.green.port`, and depends on `wikantik-tomcat-listener`.
- Create: `wikantik-it-tests/wikantik-it-test-ha/src/test/java/com/wikantik/its/ha/TwoNodeHarness.java`, `LeaseFailoverIT.java`
- Create: `wikantik-it-tests/wikantik-it-test-ha/src/test/config/it-ha-cascade.properties`
- Modify: `wikantik-it-tests/pom.xml` (module in an opt-in profile `ha`, like `scim-fullloop` ~156)
- Modify: `bin/run-tests.sh` (`--module ha`; listed under "Opt-in"; run by `--all`, sequentially, never folded into `--parallel`)

**Interfaces:**
- Consumes: everything above.
- Produces: `final class TwoNodeHarness implements AutoCloseable`.
  - It takes the Tomcat home that the parent pom's Cargo zip download already installs (`tomcat-${tomcat.version}.zip`, root `pom.xml` ~1258). It builds two `CATALINA_BASE` folders under `target/ha/{blue,green}`:
    - `conf/server.xml`: Task 14's file with the reserved port, the listener's `drainUrl` pointed at that port, and the shutdown port `-1`.
    - `lib/`: the listener jar and the Postgres driver.
    - `webapps/ROOT`: the exploded WAR.
    - The context: the shared IT database, the shared `target/ha/pages`, and its own `target/ha/<node>/work`.
  - Each node runs with `-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=<node> -Dwikantik.ha.probeUrl=http://127.0.0.1:<port>/api/health`.
  - The lease timings are the spec defaults; only `wikantik.ha.standby.refreshSeconds=5` is lowered, to shorten the catch-up wait.
  - Methods:
    - `void start(String node)`: `ProcessBuilder` runs `catalina.sh run` in the foreground with `CATALINA_BASE` set, logging to `target/ha/<node>.log`.
    - `void kill(String node)`: `destroyForcibly`, which is SIGKILL.
    - `void term(String node)`: `destroy`, which is SIGTERM.
    - `int awaitExit(String node, Duration)`.
    - `String activeNode()`: polls both nodes' `/api/health/ready`.
    - `HttpResponse<String> get/post(node, path)`, with admin basic auth from the IT credentials.
  - A node that exits is restarted by the test itself, standing in for compose.

- [ ] **Step 1: Write the IT** (`@TestMethodOrder(OrderAnnotation.class)`; harness started in `@BeforeAll`, blue first, green 20 s later). `@BeforeEach` calls `resetHoldWindow()`, a test-fixture write through `Jdbc.unguarded` on the IT database: `UPDATE ha_lease SET hold = false, last_unplanned_takeover = NULL WHERE name = 'active'`. App code is untouched. Each test therefore starts with a fresh hold window, and only test 6 makes two unplanned takeovers.
  1. `firstNodeBecomesActiveSecondStaysStandby`: within 60 s blue `/api/health/ready` = 200 and green = 503 `{"role":"standby"}`; green `GET /wiki/Main` = 503 with `Retry-After: 5`.
  2. `pageSavedOnActiveIsFoundOnStandbyAfterCatchUp`:
     - Save `HaProbePage` (a unique word, `cluster: ha-probe`) and a hub page `HaProbeHub` (`type: hub`, `cluster: ha-probe`, linking `HaProbePage`) on the active node via `PUT /api/pages/<name>`.
     - Wait 10 s (two catch-ups).
     - Kill the active node and wait for the other to be ready.
     - On the new active node: `GET /api/pages/HaProbePage` = 200; `GET /api/search?q=<word>` finds it; `GET /api/structure/clusters` includes `ha-probe`.
     - Restart the killed node.
  3. `killingTheActiveMakesTheStandbyReadyWithin45s`:
     - Wait until the restarted node answers 503 `standby`.
     - Kill the active node and measure until the other is ready: ≤ 45 s.
     - Its `GET /admin/ha` shows `takeoverKind: unplanned`.
     - Restart the killed node.
  4. `stepDownHandsOverInUnder15s`: `POST /admin/ha/step-down` on the active → 202. The other node is ready within 15 s. The stepped-down process exits with code 0 (`awaitExit`). Restart it; it answers 503 `standby`.
  5. `sigtermHandsOverInUnder15s`: `term(active)` → the other node is ready within 15 s; `takeoverKind: planned`. Restart.
  6. `secondUnplannedKillInsideTheHoldWindowDoesNotSwitch`:
     - Kill the active (unplanned #1); the other is ready within 45 s; restart the killed node and wait for 503 `standby`.
     - Kill the new active (unplanned #2, within 30 min).
     - After 75 s: the survivor still answers 503 `standby`, its `GET /admin/ha` shows `hold: true`, and its log contains `ha.failover_suppressed`.
     - `DELETE /admin/ha/hold` on the survivor → it becomes ready within 15 s.

- [ ] **Step 2: Run it.** `bin/agent-build.sh start ha -- bin/run-tests.sh --module ha`, then `bin/agent-build.sh wait ha 540`, repeating until it reports `SUCCESS exit=0`. Expected: 6 tests pass. Report the wall time. Expect about 5 minutes: two boots, three 45 s waits and one 75 s wait. That is why the module is opt-in.

- [ ] **Step 3: Commit** every file. Subject: `test(it): two-instance lease IT: catch-up, unplanned and planned handover, hold window (opt-in module ha)`.

---

## Spec coverage map

- Spec coverage: C1 → T4/T6; C2 → T4; C3 → T5/T6; C4 filter → T7, jobs → T9, boot audit → T8/T10, watching/hold → T5; C5 → T1/T2/T3; C6 → T11; C7 promotion → T12, handover → T13, shutdown → T14; C8 → T7/T12; C9 → T16; C10 hold → T4/T5, events → T5, metrics → T16, SA → T17; C11 archive/temp → T3, detection → T15; first-release capability → T16; end to end → T18.
