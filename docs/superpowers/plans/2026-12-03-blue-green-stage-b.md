# Blue/green stage B (survive a switch) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A restart or a blue/green switch no longer signs anyone out and loses no audit entries or drafts.

**Architecture:** Remember-me records move from files in `<workDir>/logincookies` to a Postgres table `login_token`,
reached through one engine-registered `LoginTokenStore`; existing files are imported once at startup. A successful
single sign-on callback issues the same cookie with a fixed 12-hour life, with the redirect held back until the
cookie is on the response. The audit writer drains its whole queue on shutdown (bounded 10 s), and compose gives the
container 30 s to stop.

**Tech Stack:** Java 25, Jakarta Servlet (Tomcat 11), JAAS login modules, pac4j (SSO), PostgreSQL via
`com.wikantik.jdbc.Jdbc`/`JdbcSupport`, JUnit 5 + Mockito, `PostgresTestDb`, Selenide (SSO ITs), Docker Compose.

**Spec:** `docs/superpowers/specs/2026-12-02-blue-green-stages-a-b-design.md`, section "Stage B — survive a switch".

## Global Constraints

- Cookie name stays `WikantikUID` (the legacy `JSPWikiUID` is still read and cleared); attributes stay HttpOnly, `Path=/`, `Secure` from `request.isSecure()`, `SameSite=Lax`.
- `wikantik.cookieAuthentication` keeps its default `false` and still gates both B1 and B2.
- Password records: expiry 14 days from sign-in (`wikantik.cookieAuthentication.expiry`, default 14), never extended by use.
- SSO records: fixed life from new key `wikantik.cookieAuthentication.ssoExpiryHours`, `Type: int`, default `12`; `0` turns SSO remember-me off.
- Only the SHA-256 hash (lowercase hex) of a token is stored. Tokens stay `UUID.randomUUID().toString()`.
- Expired records are refused even if not yet deleted.
- No datasource: remember-me is off, said once at startup at INFO. No file fallback.
- Database code goes through `Jdbc`/`JdbcSupport` only (`JdbcAccessArchTest`). Never an empty catch block: at least `LOG.warn` with context.
- Migration `bin/db/migrations/V100__login_token.sql`: idempotent DDL, grants via `:app_user`, no data backfill. It is expanding only, so it needs no `-- contract-since:` header; `bash bin/db/contract-check.sh classify bin/db/migrations/V100__login_token.sql` must print nothing.
- A new config key is declared in `wikantik-main/src/main/resources/ini/wikantik.properties` first (description, `Type:`, explicit default); then `bin/config-reference.sh --write` regenerates `docs/ConfigurationReference.md` and `docs/wikantik-pages/WikantikConfigurationReference.md` (never hand-edit them).
- Postgres tests: `@RequiresPostgres`, `PostgresTestDb.createDataSource()`, `PostgresTestDb.truncate("login_token")` in `@BeforeEach`.
- Each task adds its own line under `## [Unreleased]` in `CHANGELOG.md`.
- Run one module's tests with `mvn test -pl <module> -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=<Class>` (upstream SNAPSHOT jars are not installed). Never run `bin/run-tests.sh`; the controller runs the gate.

## Review Focus

1. **The database is unreachable when a remembered reader arrives.** Expected: no sign-in, a WARN, the request continues as anonymous; never a 500. Test: Task 3 `loginFailsClosedWhenTheStoreThrows`.
2. **Blue and green both start and import the same leftover files, or the import runs twice.** Expected: no error, one record per token. Test: Task 2 `importIsIdempotent`.
3. **The SSO callback fails after pac4j has written its redirect.** Expected: the reader lands on `/login?error=sso_callback_failed` with no remember-me cookie. Test: Task 4 `failedCallbackIssuesNoCookie`.
4. **Deleting an account while the token delete fails.** Expected: the account is not deleted (fail closed, as today). Test: Task 3 `deletionAbortsWhenTokenRevokeFails`.
5. **The audit repository is still failing when shutdown begins.** Expected: shutdown still returns within the 10 s bound, and the entries it could not write are counted in one ERROR. Test: Task 5 `shutdownIsBoundedWhenTheRepositoryHangs`.

---

### Task 1: `login_token` table and `LoginTokenStore`

**Files:**
- Create: `bin/db/migrations/V100__login_token.sql`
- Create: `wikantik-main/src/main/java/com/wikantik/auth/login/LoginTokenStore.java`
- Test: `wikantik-main/src/test/java/com/wikantik/auth/login/LoginTokenStoreTest.java`

**Interfaces:**
- Produces:
  - `public final class LoginTokenStore extends JdbcSupport` with `public LoginTokenStore(DataSource ds)`.
  - `public enum Origin { PASSWORD, SSO }`, nested; its column value is `name().toLowerCase(Locale.ROOT)`.
  - `public void issue(String token, String loginName, Origin origin, Instant expires) throws SQLException`
  - `public Optional<String> ownerOf(String token, Instant now) throws SQLException` returns empty when the record is absent or `expires <= now`.
  - `public void delete(String token) throws SQLException`
  - `public int deleteFor(String loginName) throws SQLException` matches the login name exactly, as `LoginCookieFiles.revokeFor` does today.
  - `public int scrubExpired(Instant now) throws SQLException`
  - `public boolean insertIfAbsent(String token, String loginName, Origin origin, Instant expires) throws SQLException` uses `ON CONFLICT DO NOTHING`. Task 2's import uses it.
  - `static String hash(String token)` returns lowercase hex SHA-256 of the UTF-8 bytes.

- [ ] **Step 1: Write the migration**

```sql
-- V100: remember-me records, shared by every app container on this database (blue/green stage B1).
CREATE TABLE IF NOT EXISTS login_token (
    token_hash  CHAR(64)    PRIMARY KEY,
    login_name  TEXT        NOT NULL,
    origin      TEXT        NOT NULL CHECK (origin IN ('password', 'sso')),
    created     TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires     TIMESTAMPTZ NOT NULL
);
CREATE INDEX IF NOT EXISTS login_token_login_name ON login_token (login_name);
CREATE INDEX IF NOT EXISTS login_token_expires ON login_token (expires);
GRANT SELECT, INSERT, DELETE ON login_token TO :app_user;
```

Check: `bash bin/db/contract-check.sh classify bin/db/migrations/V100__login_token.sql` prints nothing and exits 0.

- [ ] **Step 2: Write the failing tests** (`@RequiresPostgres`; `PostgresTestDb.truncate("login_token")` in `@BeforeEach`; fixed `Instant now`)
  - `issuedTokenResolvesToItsOwner`: issue `("t1","alice",PASSWORD, now+14d)`, then `ownerOf("t1", now)` is `Optional.of("alice")`.
  - `expiredRecordIsRefusedBeforeScrub`: expires at `now-1s`, so `ownerOf` is empty.
  - `recordExpiringExactlyNowIsRefused`: `expires == now`, so empty.
  - `onlyTheHashIsStored`: read `token_hash` with a raw `Jdbc` query; it equals `LoginTokenStore.hash("t1")`, is 64 chars, and no column holds `"t1"`.
  - `deleteRemovesOneToken` and `deleteForRemovesEveryTokenOfThatLoginOnly`: alice has 2, bob has 1; `deleteFor("alice")` returns 2 and bob's remains.
  - `scrubExpiredDeletesOnlyExpired`: returns the count of expired rows only.
  - `insertIfAbsentDoesNotOverwrite`: a second call with another owner returns false, and the owner is unchanged.
  - `originIsStoredLowercase`: SSO stores `'sso'`.

- [ ] **Step 3: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest=LoginTokenStoreTest`
Expected: compilation failure (`LoginTokenStore` does not exist).

- [ ] **Step 4: Implement `LoginTokenStore`** with the signatures above, following `TrustedAuthorsDao` (`com.wikantik.pagegraph.spine`) for style. Use `MessageDigest.getInstance("SHA-256")` and `HexFormat.of().formatHex`.

- [ ] **Step 5: Run the tests to verify they pass.** Same command. Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add bin/db/migrations/V100__login_token.sql wikantik-main/src/main/java/com/wikantik/auth/login/LoginTokenStore.java wikantik-main/src/test/java/com/wikantik/auth/login/LoginTokenStoreTest.java
git commit -m "feat(auth): login_token table and LoginTokenStore for remember-me records"
```

---

### Task 2: Wire the store at startup and import the old cookie files

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/auth/login/LoginTokens.java`
- Create: `wikantik-main/src/main/java/com/wikantik/auth/login/LoginCookieFileImport.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/WikiEngine.java` adds a `BootStep.continueOnFailure("login-tokens", …)` next to the `"collaboration"` step (~line 1099).
- Test: `wikantik-main/src/test/java/com/wikantik/auth/login/LoginCookieFileImportTest.java`, `LoginTokensTest.java`

**Interfaces:**
- Consumes: Task 1's `LoginTokenStore`, `insertIfAbsent`, `Origin.PASSWORD`.
- Produces:
  - `public static Optional<LoginTokenStore> LoginTokens.wire(WikiEngine engine, Properties props, DataSource ds)`.
    - With `ds == null`: logs at INFO, once, `remember-me is off: no database is configured`, and returns empty.
    - Otherwise: builds the store, registers it with `engine.setManager(LoginTokenStore.class, store)`, runs the import on `<workDir>/logincookies`, and returns the store.
  - `public static LoginTokenStore LoginTokens.store(Engine engine)` returns the registered store, or null when not wired or when `engine` is not a `WikiEngine`. Shape it like `CollabEngineAccess.registry`.
  - `static int LoginCookieFileImport.run(LoginTokenStore store, File dir, int expiryDays, Instant now)` returns the number of records inserted.

- [ ] **Step 1: Write the failing tests** (`@RequiresPostgres` for the import, using a `@TempDir` as `dir`)
  - `importsUnexpiredFilesAsPasswordRecords`: file `uid-a` holds `alice` with mtime `now-1d` and `expiryDays=14`. Expect a record for `uid-a` with `expires = mtime + 14d`, and the file removed.
  - `expiredFilesAreNotImportedButAreRemoved`: mtime `now-15d`, so no record and the file deleted.
  - `importIsIdempotent`: run twice on a fresh copy of the same file. The second run inserts 0, throws nothing, and leaves one row.
  - `unreadableFileIsLeftAndWarned`: a directory named like a token, or an empty file, is skipped with a WARN, and the others still import.
  - `missingDirectoryImportsNothing`: returns 0.
  - `emptyDirectoryIsRemovedAfterImport`.
  - `LoginTokensTest.noDataSourceMeansNoStore`: `wire(engine, props, null)` is empty and `store(engine)` is null.
  - `LoginTokensTest.wiredStoreIsReachableFromTheEngine`: use a `TestEngine` plus `PostgresTestDb`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='LoginCookieFileImportTest,LoginTokensTest'`
Expected: compilation failure.

- [ ] **Step 3: Implement `LoginTokens` and `LoginCookieFileImport`.**
  - The import reads each file's owner as `LoginCookieFiles.readOwner` does: UTF-8, trimmed.
  - It inserts with `insertIfAbsent` and deletes the file only after the insert returns.
  - It removes the directory when it ends up empty.
  - A failed insert stops the import with a WARN and leaves the remaining files for the next start.
  - `workDir` comes from `CoreSubsystemBridge.fromLegacyEngine(engine)`, the same way `CookieAuthenticationLoginModule.getCookieFile` finds it today.
  - Expiry days come from `wikantik.cookieAuthentication.expiry`, default 14.

- [ ] **Step 4: Add the boot step** in `WikiEngine`, with the same shape and WARN-and-continue handler as `"collaboration"`: `com.wikantik.auth.login.LoginTokens.wire(this, env.props(), env.dataSource())`.

- [ ] **Step 5: Run the tests to verify they pass.** Same command. Expected: PASS.

- [ ] **Step 6: Commit** the five files by name. Message: `feat(auth): wire LoginTokenStore at startup and import leftover cookie files once`.

---

### Task 3: Remember-me reads and writes the store

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/login/CookieAuthenticationLoginModule.java`
- Delete: `wikantik-main/src/main/java/com/wikantik/auth/login/LoginCookieFiles.java`. Move `readOwner` into `LoginCookieFileImport` first.
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/UserDeletionService.java` (`revokeRememberMeCookies`, ~line 163)
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties`, the `wikantik.cookieAuthentication*` comments (~lines 1075-1102). They now say records live in the database (table `login_token`), not in `$wikantik.workDir/logincookies`.
- Modify: `docs/admin/Security.md`: its `logincookies` passage now names the table.
- Modify (port to the store; the file cases go): `CookieAuthenticationLoginModuleCITest.java`, `CookieAuthenticationLoginModuleCookieSecurityTest.java`, `wikantik-main/src/test/java/com/wikantik/WikiSessionTest.java` (lines ~163-215), `UserDeletionServiceTest.java`
- Create: `wikantik-it-tests/wikantik-it-test-rest/src/test/java/com/wikantik/its/rest/RememberMeIT.java`
- Modify: `CHANGELOG.md`

**Interfaces:**
- Consumes: Task 2's `LoginTokens.store(engine)`; Task 1's `issue`, `ownerOf`, `delete`, `deleteFor`, `scrubExpired`.
- Produces:
  - `static boolean CookieAuthenticationLoginModule.issue(Engine engine, HttpServletResponse response, String username, boolean secure, LoginTokenStore.Origin origin, Duration life)`.
    - Generates the UUID token, writes the record (`expires = now + life`), and adds the cookie with `Max-Age = life` in seconds.
    - Returns false with no cookie when the store is absent or the write throws (WARN).
  - The existing public `setLoginCookie(engine, response, username[, secure])` signatures stay. They call `issue(…, PASSWORD, Duration.ofDays(expiryDays))`.

- [ ] **Step 1: Write the failing tests**
  - Unit, in `CookieAuthenticationLoginModuleCITest`, against a `TestEngine` with a `PostgresTestDb` store set via `engine.setManager(LoginTokenStore.class, …)`:
    - `issuedCookieSignsIn`
    - `expiredRecordDoesNotSignIn`
    - `useDoesNotExtendTheRecord`: log in twice; the `expires` column is unchanged.
    - `lockedAccountIsRefused` (kept)
    - `clearDeletesTheRecord`
    - `noStoreMeansNoCookieAndNoSignIn`
    - `loginFailsClosedWhenTheStoreThrows`: the store sits over a `FaultInjectingDataSource` that fails the next statement. `login()` returns false or throws `FailedLoginException`, a WARN is logged, and nothing propagates as a runtime exception.
  - Keep the cookie-attribute tests in `CookieAuthenticationLoginModuleCookieSecurityTest`. Drop the path-traversal, unreadable-file and cookie-dir tests; they test the removed file store.
  - `UserDeletionServiceTest`:
    - `deletionRevokesEveryTokenOfTheUser`
    - `deletionAbortsWhenTokenRevokeFails`: `deleteFor` throws, so `WikiSecurityException` is raised and the user still exists.
    - `deletionWithNoStoreSucceeds`
  - `RememberMeIT`, over Java `HttpClient`, following `WorkKeySessionIT.genuineRememberMeCookie`; `it-rest-cascade.properties` already sets `wikantik.cookieAuthentication = true`:
    - `rememberedCookieAloneSignsIn`: log in as the IT admin, take `WikantikUID`, then call `GET /api/auth/user` with only that cookie (no `JSESSIONID`). The reply shows authenticated as that user.
    - `cookieNoLongerSignsInAfterLogout`.

- [ ] **Step 2: Run the unit tests to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='CookieAuthenticationLoginModule*Test,WikiSessionTest,UserDeletionServiceTest'`
Expected: FAIL. `useDoesNotExtendTheRecord` and the store tests fail, or the build fails on missing symbols.

- [ ] **Step 3: Implement.**
  - `login()`: look up `ownerOf(token, Instant.now())` instead of the file. Remove `setLastModified`. Keep the account-lock block unchanged. A `SQLException` gets a WARN plus `FailedLoginException`.
  - `issue`: call `scrubExpired(now)` at most once an hour per store instance. Keep the guard in the store, not in a static.
  - `clearLoginCookie`: delete the record (WARN on failure), then clear the cookies as now.
  - `UserDeletionService.revokeRememberMeCookies`: `LoginTokens.store(engine)`; null means nothing to revoke; otherwise `deleteFor` and wrap `SQLException` as today's `WikiSecurityException("… account not deleted")`.

- [ ] **Step 4: Run the unit tests to verify they pass.** Same command. Expected: PASS. Then `mvn compile -pl wikantik-rest -am -q` passes, since `AuthResource` callers are unchanged.

- [ ] **Step 5: Update** the properties comments, `Security.md`, and a CHANGELOG line: remember-me records live in the database, so a restart or a second container keeps readers signed in, and old cookie files are imported once. Then run `bin/config-reference.sh --write`.

- [ ] **Step 6: Commit** every file above by name. Message: `feat(auth): remember-me records live in Postgres; a restart keeps readers signed in`.

---

### Task 4: Single sign-on users get a 12-hour remember-me cookie

**Files:**
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties`. Add `wikantik.cookieAuthentication.ssoExpiryHours = 12` after `.expiry`, with `Type: int`; `0` turns it off. Fix the line saying SSO users are unaffected.
- Create: `wikantik-main/src/main/java/com/wikantik/auth/sso/HeldRedirectResponse.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/sso/SSOCallbackServlet.java` (`service()`, lines ~65-111; issue #49 Javadoc ~140-176)
- Test: `wikantik-main/src/test/java/com/wikantik/auth/sso/SSOCallbackServletTest.java`, `HeldRedirectResponseTest.java`
- Modify: `wikantik-it-tests/wikantik-it-test-sso/src/main/resources/wikantik-custom.properties` adds `wikantik.cookieAuthentication = true`. Modify `SSOLoginIT.java`.
- Modify: `docs/admin/Security.md` (SSO and remember-me), `CHANGELOG.md`

**Interfaces:**
- Consumes: Task 3's `CookieAuthenticationLoginModule.issue(engine, response, username, secure, Origin.SSO, Duration.ofHours(h))`.
- Produces:
  - `final class HeldRedirectResponse extends HttpServletResponseWrapper`.
    - It holds `sendRedirect`, `setStatus` to 3xx, and the `Location` header without passing them on. All other calls pass through.
    - `void release() throws IOException` replays them on the wrapped response.
    - `boolean holdsRedirect()`.
    - Before writing it, read what pac4j's `JEEHttpActionAdapter` actually calls for a `FoundAction`/`SeeOtherAction` (pac4j-jakartaee jar sources). Hold exactly those calls, and say which in the report.

- [ ] **Step 1: Write the failing tests**
  - `HeldRedirectResponseTest`:
    - `redirectIsHeldUntilRelease`: on a Mockito `HttpServletResponse`, `sendRedirect` is not called before `release()` and is called once after it.
    - `otherHeadersPassThrough`.
  - `SSOCallbackServletTest`, with the existing `newCallbackLogic()` seam. The fake callback logic calls `sendRedirect` on the response it receives.
    - `successfulCallbackIssuesCookieBeforeTheRedirect`: `InOrder` shows `addCookie` named `WikantikUID` with max age `12*3600`, then `sendRedirect`. A record of origin `sso` with `expires = now + 12h` exists.
    - `zeroHoursIssuesNoCookie`: `ssoExpiryHours = 0`.
    - `cookieAuthenticationOffIssuesNoCookie`.
    - `failedCallbackIssuesNoCookie`: login throws; the redirect is to `/login?error=sso_callback_failed` and there is no `addCookie`.
    - `anonymousAfterCallbackIssuesNoCookie`.
  - `SSOLoginIT.ssoSignInSetsRememberMeCookie`: after the Keycloak sign-in, `WebDriverRunner.getWebDriver().manage().getCookieNamed("WikantikUID")` is non-null. Its expiry is 11.5–12.5 hours from now.

- [ ] **Step 2: Run the unit tests to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='SSOCallbackServletTest,HeldRedirectResponseTest'`
Expected: FAIL / compile error.

- [ ] **Step 3: Implement.**
  - In `service()`, pass a `HeldRedirectResponse` to `callbackLogic.perform`, then complete login with `login(request)`.
  - If the session is authenticated, `wikantik.cookieAuthentication` is on and the hours are > 0, issue the cookie on the real response, then `release()`.
  - On an exception, discard the held redirect and send the error redirect as today.
  - Read the login name as `AuthResource` does: `Wiki.session().find(engine, request).getLoginPrincipal().getName()`.
  - Update the issue #49 Javadoc: the redirect is now held, so the session cookie from the second rotation also reaches the browser. Remove `logIfStillAnonymous`'s committed-response branch only if the held redirect makes it unreachable. Say which you did in the report.

- [ ] **Step 4: Run the unit tests to verify they pass.** Same command. Expected: PASS. Then run `bin/config-reference.sh --write`.

- [ ] **Step 5: Docs and CHANGELOG.** SSO users stay signed in across a restart and an idle session for up to 12 hours, a fixed life that use does not extend; set the hours to 0 to turn it off. The `SSOLoginIT` change is checked by the controller's gate.

- [ ] **Step 6: Commit** every file by name. Message: `feat(sso): a sign-on issues a fixed 12-hour remember-me cookie, with the redirect held until it is set`.

---

### Task 5: Shutdown finishes its work

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/audit/AuditWriterThread.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/WikiEngine.java` (`shutdown()`, ~line 1849)
- Test: `wikantik-main/src/test/java/com/wikantik/audit/AuditWriterThreadShutdownTest.java`
- Create: `wikantik-main/src/test/java/com/wikantik/collab/adapter/CollabDraftRestartTest.java`
- Modify: `docker-compose.yml` adds `stop_grace_period: 30s` on the `wikantik` service, next to `restart:`. Modify `bin/tests/test-remote.sh`.
- Modify: `CHANGELOG.md`

**Interfaces:**
- Produces: `public boolean AuditWriterThread.shutdownAndDrain(Duration bound)`.
  - It stops polling without interrupting a write in progress.
  - It drains the whole queue in batches of `MAX_BATCH`, with retries working because the interrupt flag is cleared.
  - It waits for the thread up to `bound`, and returns true if everything queued was written.
  - On timeout it logs one ERROR with the number of entries left, and returns false.
  - `shutdownWriter()` stays for existing callers.

- [ ] **Step 1: Write the failing tests**
  - `AuditWriterThreadShutdownTest`, using `InMemoryAuditRepository` and the package-private constructor with a small backoff:
    - `drainWritesEveryQueuedEntry`: queue 1,000 entries (more than three batches) and call `shutdownAndDrain(10s)`. It returns true and all 1,000 are written in order.
    - `drainRetriesAfterAnInterrupt`: interrupt the writer and make the repository fail once during the drain; the entry is still written.
    - `shutdownIsBoundedWhenTheRepositoryHangs`: the repository blocks on a latch. `shutdownAndDrain(Duration.ofMillis(500))` returns false within 2 s.
  - `CollabDraftRestartTest` (`@RequiresPostgres`; `JdbcCollabStore` over `PostgresTestDb`; truncate the collab tables `JdbcCollabStoreContractTest` truncates).
    - `unpublishedDraftSurvivesAnEngineRestart`: wire collaboration on engine A, open a session on a page, make an unpublished edit, then shut engine A down.
    - Build engine B on the same datasource. `CollabEngineAccess.registry(engineB).draftActive(page)` is true and the draft text equals the edit.
    - Follow `CollabWiringTest.closeStoresTheDraftMarkersOfTheLiveSessions`. This is a characterization test, and the spec says this behavior exists already. If it passes first time, say so in the report; that is expected.
  - `bin/tests/test-remote.sh` gets `test_stop_grace_period`. Render `docker-compose.yml` + `docker-compose.prod.yml`, and base + `docker-compose.cloud.yml`, the way `test_connection_budget` does. The `wikantik` service shows `stop_grace_period: 30s` in both.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn test -pl wikantik-main -am -Dsurefire.failIfNoSpecifiedTests=false -Dtest='AuditWriterThreadShutdownTest,CollabDraftRestartTest'` and `bash bin/tests/test-remote.sh`.
Expected: the audit tests fail (no `shutdownAndDrain`), and `test_stop_grace_period` fails.

- [ ] **Step 3: Implement** `shutdownAndDrain`. Call it from `WikiEngine.shutdown()` in place of `shutdownWriter()` with `Duration.ofSeconds(10)`, still as the last step before `unregisterListenersFor`. Add the compose line.

- [ ] **Step 4: Run the tests to verify they pass.** Same commands. Expected: PASS.

- [ ] **Step 5: CHANGELOG line**: on shutdown the audit log writes every queued entry (up to 10 s), and compose allows 30 s to stop.

- [ ] **Step 6: Commit** every file by name. Message: `feat(shutdown): audit drains its whole queue, compose allows 30 s, drafts proven to survive a restart`.
