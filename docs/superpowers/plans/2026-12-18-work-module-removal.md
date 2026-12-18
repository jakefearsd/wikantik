# Work Module Removal Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove work management from Wikantik completely, now that it runs as the separate product WikantikWork (SA-61, live since 2026-12-18).

**Architecture:** Shared code that happens to live in work files is moved out first. Then the feature is deleted from the outside in (screens, HTTP and MCP surface, engine wiring, the two modules, credentials, settings, scripts, docs), with the build green after every task. The `work_*` tables stay in the database, untouched, until a dated follow-up migration drops them.

**Tech Stack:** Java 25, Maven, Tomcat 11, React 19 / Vite / vitest, PostgreSQL 19, bash.

**Spec:** `~/source/wikantikwork/docs/superpowers/specs/2026-12-16-wikantikwork-extraction-design.md`, section "Removing it from Wikantik", and Task 16 of `~/source/wikantikwork/docs/superpowers/plans/2026-12-16-wikantikwork.md`. Line numbers below are from commit `0a9e427ab4`; find the text, do not trust the number.

## Global Constraints

- Sole developer: work on `main`, no branches or PRs. Stage files by name, never `git add -A`. Commit messages 1-3 lines.
- The pre-commit gate is `bin/run-tests.sh --parallel 4`; the release gate is `bin/run-tests.sh --all`. No commit before the gate is green. Long Maven runs go through `bin/agent-build.sh`.
- **Owner decision 2026-12-17 ("just blow away the tables, it's no loss"): the `work_*` tables are dropped in this same release** by Task 9, which runs after Task 7 and before Task 8. Tasks 1-7 still add no migration. The fallback copy is the wiki backup `daily/2026-12-18` plus WikantikWork's own data.
- Never edit a migration that was applied in production: `V074`-`V092`, `V094`, `V095`, `V096`, `V099` stay as they are.
- Coverage floors are only ever raised and never above 0.90. If deleting code drops a module below its floor, stop and report; do not lower the floor.
- PMD ratchet: baseline entries only come out. No empty catch blocks.
- Generated references are never hand-edited: `bin/config-reference.sh --write` and `bin/api-reference.sh --write`.
- History stays: `CHANGELOG.md` entries, old migrations, and the archived designs and plans under `docs/superpowers/` are not rewritten.
- The workDir (`wikantik-work` volume, `/var/wikantik/work`, `WIKANTIK_WORK_DIR`, `wikantik.workDir`) is the Lucene/TDB scratch folder and has nothing to do with this feature. Do not touch it.
- Production wiki pages change only through the MCP tools. docker1 writes other than the release are handed to the owner as a `!` command. Other repositories (jakemon) are read-only.
- The release version string is the owner's to give. Ask for it before Task 8.

## Decisions (owner to confirm before Task 1)

1. **Tables are dropped in this release** (owner, 2026-12-17; supersedes the 30-day wait). Task 9 runs before Task 8.
2. **Old `work` API keys.** The `work` scope is removed from the code. A stored key with that scope stays in the table (the constraint is not touched) and simply matches nothing: the caller gets the same answer as for a key without the needed scope. The rows are deleted in Task 9, by a psql block the owner runs before the release.
3. **`wka_` agent tokens** are no longer recognised by the wiki. A request carrying one is treated like any unknown bearer key.
4. **pg-upgrade no longer rebases work cursors.** With the feature gone nothing reads them, so the rebase step, its preflight and the doc block it parses are removed together.
5. **Archived designs and plans** for work management under `docs/superpowers/` are kept as history. Developer, user and admin documentation of the feature is deleted.
6. **Marketing site**: the work-management page and the mentions on other pages are removed; the owner publishes it (`bin/deploy-marketing.sh` needs sudo).
7. **Audit rows** written by the work feature stay in the audit trail.

## Review Focus

1. A stored API key whose scope is `work` is presented to `/api/*`, `/tools/*`, `/wikantik-admin-mcp` or `/knowledge-mcp`: the same refusal as a key with the wrong scope, never a 500 (Task 5 test).
2. A bearer token starting with `wka_` on any endpoint: refused as an unknown key, no session created, no stack trace in the log (Task 5 test).
3. `/api/work/me`, `/work-mcp` and `/work/board` after removal: 404 from the API paths; the SPA path shows the wiki's ordinary not-found page, not a blank screen (Task 3 test and Task 1 test).
4. `bin/remote.sh pg-upgrade` against a database that still holds `work_*` tables: completes without the rebase step and without a refusal about a missing doc block (Task 6 test).
5. A deployment whose `.env` still passes `-Dwikantik.work.enabled=true`, or a restored backup with rows in `work_*` and a `work` key: the wiki boots and serves; the flag is ignored (Task 4 test).
6. The page editor's conflict view and the draft-restore banner still show their line diff after the helper moves (Task 1 tests).

---

### Task 1: Frontend: move the shared diff helper out, then delete the work screens

**Files:**
- Move: `wikantik-frontend/src/components/work/lineDiff.js` (and its test) to `src/utils/lineDiff.js`; `components/work/workTime.js` (and its test) to `src/utils/relativeTime.js`
- Create: `src/styles/diff.css` holding the three `.work-diff*` rules of `styles/work.css:116-118`, renamed `.line-diff*`
- Modify: `components/ConflictDiff.jsx:2-4,29,32`, `components/DraftRestoreBanner.jsx:3`, and the tests that assert the class names (`ConflictDiff.test`, `DraftRestoreBanner.test:28-29`, `PageEditor.test:1018,1065`)
- Delete: `components/work/` (the rest, 160 files), `api/work.js` and its test, `hooks/useWorkNavVisible.js`, `hooks/useWorkUnread.js` and their tests, `styles/work.css`
- Modify: `main.jsx:25-44,90-110` (the 20 lazy routes and the `/work` tree), `components/Sidebar.jsx:9,30,108-113`, `Sidebar.test.jsx`, `components/admin/AdminApiKeysPage.jsx:16` and test, `components/MyApiKeys.jsx:9-10` and test, `mainRoutes.test.jsx`, `queries/queriesBoundary.test.js:45-86,113`, `analytics/umami.test.js:75`, `api/client.test.js:424`, `styles/modalCentered.test.js:5`

**Interfaces:**
- Produces: `utils/lineDiff.js` and `utils/relativeTime.js` with the same exports as today; CSS classes `line-diff`, `line-diff-add`, `line-diff-del` (match the three existing suffixes exactly).

- [ ] **Step 1:** Move the two helpers and their tests, add `diff.css`, switch the two components and three tests to the new paths and class names. Run `npm run test -- ConflictDiff DraftRestoreBanner PageEditor lineDiff relativeTime`. Expected: pass.
- [ ] **Step 2:** In `mainRoutes.test.jsx` replace the work-route cases with one case: `/work/board` renders the not-found page. In `Sidebar.test.jsx` assert there is no link whose href starts with `/work`. In the two API-key tests assert the scope options do not contain `work`. Run them. Expected: FAIL.
- [ ] **Step 3:** Delete the work-only files and edit the shared files listed above.
- [ ] **Step 4:** `cd wikantik-frontend && npm run lint && npm run test && npm run build`. Expected: all pass, and `git grep -n -i "components/work\|api/work\|work\.css\|useWork" -- wikantik-frontend/src` prints nothing.
- [ ] **Step 5:** Commit `refactor(frontend): remove the work screens; line diff moves to utils`.

### Task 2: Java: cut shared code loose from work classes

**Files:**
- Modify: `wikantik-rest/src/main/java/com/wikantik/rest/AttachmentApiKeyFilter.java` (uses `WorkApiKeyFilter.INVALID_KEY_BODY`, `UNAVAILABLE_BODY`, `hasBearer()`, `deny()` and `WorkKeyRequest` at 64-120)
- Create: `wikantik-rest/src/main/java/com/wikantik/rest/ApiKeyRequests.java` holding those four members and the request wrapper under neutral names (`KeyRequest`)
- Create: `wikantik-it-tests/wikantik-it-test-rest/src/test/java/.../ItHttp.java` with the parts of `wikantik-selenide-tests/.../its/work/WorkIt.java` that `AgentReportFilingIT.java:21-60` uses (`admin()`, `account()`, `json()`, `baseUrl()`, `Caller`)
- Modify: `AgentReportFilingIT.java` to use it; `wikantik-it-test-rest/src/test/config/it-rest-cascade.properties:4-30` (drop the 8 work keys)
- Test: `AttachmentApiKeyFilterTest` (21, 169-170), `war/AttachmentApiRegistrationTest.java:57-66`

**Interfaces:**
- Produces: `ApiKeyRequests.INVALID_KEY_BODY`, `ApiKeyRequests.UNAVAILABLE_BODY`, `static boolean hasBearer(HttpServletRequest)`, `static void deny(HttpServletResponse, int, String)`, `ApiKeyRequests.KeyRequest`; the response bodies stay byte-identical. `WorkApiKeyFilter` delegates to them until Task 3 deletes it.

- [ ] **Step 1:** Add a test to `AttachmentApiKeyFilterTest` that pins the exact 401 and 503 response bodies as string literals (copied from today's constants). Run it. Expected: pass (it pins current behaviour).
- [ ] **Step 2:** Create `ApiKeyRequests`, point both filters at it, create `ItHttp`, switch `AgentReportFilingIT`, trim the cascade.
- [ ] **Step 3:** `mvn test -pl wikantik-rest -Dtest='AttachmentApiKeyFilterTest,WorkApiKeyFilterTest'` and `bin/run-tests.sh --module rest`. Expected: pass.
- [ ] **Step 4:** Commit `refactor(rest): attachment key filter no longer leans on work classes`.

### Task 3: Remove the HTTP and MCP surface

**Files:**
- Delete: in `wikantik-rest` the 42 `Work*.java` main classes, `GenericHookAdapter`, `GithubHookAdapter`, `GithubPullRequests`, `HookIntake`, `HookJson`, `HookTimes`, their 36 tests, `src/test/resources/work-hooks/`
- Delete: module `wikantik-work-mcp/` (root `pom.xml:260`, `wikantik-war/pom.xml:116-122`, `wikantik-coverage-report/pom.xml`)
- Delete: module `wikantik-it-tests/wikantik-it-test-work/` (`wikantik-it-tests/pom.xml:37,54-55`), `wikantik-selenide-tests/.../its/WorkDisabledIT.java`, `.../its/work/WorkIt.java`, `wikantik-war/src/test/.../war/WorkApiRegistrationTest.java`
- Modify: `wikantik-war/src/main/webapp/WEB-INF/web.xml`: 125-126 (`/work-mcp` in the metrics mapping), 167-190 (`WorkApiKeyFilter`), 430-431 (SPA `/work`), 508-512 (`WorkMcpInitializer` listener), 710-771 (14 servlets), 1148-1221 (mappings)
- Modify: `wikantik-rest/.../CapabilitiesResource.java:85-86,121-126` (drop `work` and `workCodeHost`), `SegmentRouteTable.java:80`, `wikantik-http/.../CsrfProtectionFilter.java:189` (the `/work-mcp` exemption), `wikantik-rest/CLAUDE.md:5-6`
- Modify tests: `CapabilitiesResourceTest`, `SegmentRouteTableTest:52-68`, `SpaRoutingFilterTest:440`, `CsrfProtectionFilterTest` (161, 536, 557, 663), `RateLimitFilterTest:351-382`, `AttachmentApiRegistrationTest:57-66`, `wikantik-extract-cli/.../CatalogueLoaderTest:207-209`
- Modify: `bin/run-tests.sh` (48, 56, 97, 120, 157, 177, 233, 446: the `work` IT module), `bin/mutation-test.sh:5`
- Create: `wikantik-war/src/test/java/com/wikantik/war/WorkRemovedTest.java`

**Interfaces:**
- Produces: `/api/capabilities` without the keys `work` and `workCodeHost`.

- [ ] **Step 1:** Write `WorkRemovedTest`: parse `web.xml`; assert no `url-pattern` equals or starts with `/api/work`, `/work-mcp` or `/work`, and no `servlet-class`, `filter-class` or `listener-class` contains `.work.` or starts with `com.wikantik.rest.Work`. In `CapabilitiesResourceTest` assert the JSON has neither key. In `CsrfProtectionFilterTest` assert a POST to `/work-mcp` without a token is refused like any other path. Run. Expected: FAIL.
- [ ] **Step 2:** Delete and edit as listed. `wikantik-rest` still depends on `wikantik-work` until Task 4 only if something left needs it; remove `wikantik-rest/pom.xml:80-85` here if the module compiles without it.
- [ ] **Step 3:** `mvn clean install -T 1C -DskipITs`. Expected: BUILD SUCCESS. `bin/run-tests.sh --parallel 4`. Expected: green, with no `work` module in the IT list.
- [ ] **Step 4:** Commit `feat!: remove the work REST API, /work-mcp and their tests`.

### Task 4: Remove the engine wiring and the `wikantik-work` module

**Files:**
- Delete: `wikantik-main/src/main/java/com/wikantik/work/runtime/` (13 files), `src/test/java/com/wikantik/work/runtime/` (14), `WikiEngineWorkDispatcherTest.java`, `WikiEngineWorkSweeperTest.java`
- Modify: `WikiEngine.java:146-148,494-500` (`workService` field and accessors), `DataSourceSubsystemsBoot.java:35,124,318-329` (three boot steps), `EngineServiceLifecycle.java:25-27,32-35,80-81,94-160`
- Modify tests: `WikiEngineDataSourceBootStepsTest` (70-71, 80-89), `auth/UserDeletionServiceTest:413-431`, `ha/StandbyBootWritesTest:161`, `runtime/boot/BootSequenceTest:125`
- Delete: module `wikantik-work/` (root `pom.xml:259`, `wikantik-main/pom.xml:130-134`, `wikantik-rest/pom.xml:80-85`, `wikantik-war/pom.xml:110-114`, `wikantik-coverage-report/pom.xml:71-72`)
- Modify: `architecture/ConfigSurfaceDriftTest.java:57` (the `wikantik.work.agentRef` entry goes in Task 5 with its constant; leave it if it still exists)

- [ ] **Step 1:** In `WikiEngineDataSourceBootStepsTest` assert the boot step names contain none starting with `work`. In `StandbyBootWritesTest` keep the property `wikantik.work.enabled=true` set and assert the engine still boots and registers no gauge whose name starts with `wikantik_work_` (Review Focus 5). Run. Expected: FAIL.
- [ ] **Step 2:** Delete the runtime package and the module, edit the three engine classes and the poms.
- [ ] **Step 3:** `mvn clean install -T 1C -DskipITs`, then `git grep -n "com\.wikantik\.work" -- '*.java' '*.xml'`. Expected: BUILD SUCCESS and no output.
- [ ] **Step 4:** `mvn clean install -Pcoverage -DskipITs` through `bin/agent-build.sh`. Expected: every floor holds. If one fails, stop and report the module and the numbers.
- [ ] **Step 5:** `bin/run-tests.sh --parallel 4`. Expected: green. Commit `feat!: remove the wikantik-work module and its engine wiring`.

### Task 5: Remove the work credentials

**Files:**
- Delete: `wikantik-main/.../auth/apikeys/AgentTokenAuth.java`, `AgentTokenAccessTest.java`, `wikantik-mcp-core/.../KeyOnlyMcpAccessFilter.java`, `KeyOnlyMcpAccessFilterTest`, `McpEndpointBootstrapperKeyOnlyTest`
- Modify: `ApiKeyService.java:133-134` (`Scope.WORK`), `AbstractApiAccessFilter.java:83,206-212,260`, `SessionRequestClassifier.java:21,57`, `wikantik-rest/.../MustChangePasswordFilter.java:74`, `RememberMeAuthFilter.java:80`, `AttachmentApiKeyFilter.java:23,96`, `SelfApiKeysResource.java:68-70`, `wikantik-mcp-core/.../McpEndpointBootstrapper.java:66-67,77,112-121,173-174,205-207` (the `keyOnly` and `agentTokens` builder options), `ConfigSurfaceDriftTest.java:57`
- Modify tests: `ApiKeyScopeTest` (79-84, 104), `AbstractApiAccessFilterTest:195-199`, `ApiKeyServiceTest:183`, `WikiSessionTest:496-502`, `WikiSessionCharacterizationTest:26,311`, `SelfApiKeysResourceTest:403-536`, `AdminApiKeysResourceTest:702`, `McpEndpointBootstrapperTest:217`, `McpCallEventTest` (116, 123, 191: other sample names), `wikantik-mcp-core McpAccessFilterTest:172,202`, `wikantik-admin-mcp McpAccessFilterTest:247`, `wikantik-tools ToolsAccessFilterTest:202`

**Interfaces:**
- Produces: `ApiKeyService.Scope` without `WORK`. Reading a stored key whose scope text is not a known scope yields a key that matches no scope (it does not throw); that is the one new behaviour and it needs its own test.

- [ ] **Step 1:** Tests first. `ApiKeyServiceTest`: with a row whose scope column is `work` (insert it with SQL through `PostgresTestDb`, the constraint allows it), `verify` returns a key for which every `Scope` check is false, and nothing throws. `AbstractApiAccessFilterTest`: a request with that key gets the wrong-scope refusal. A request with `Authorization: Bearer wka_` plus 40 characters gets the unknown-key refusal, creates no session, and logs no stack trace. `SelfApiKeysResourceTest`: asking to create a key with scope `work` is refused as an unknown scope. Run. Expected: FAIL.
- [ ] **Step 2:** Remove `AgentTokenAuth` and every call to it, the `WORK` scope, the key-only filter and the two builder options.
- [ ] **Step 3:** `mvn clean install -T 1C -DskipITs`, then `git grep -n "AgentTokenAuth\|Scope\.WORK\|wka_\|KeyOnlyMcp" -- '*.java'`. Expected: BUILD SUCCESS and no output.
- [ ] **Step 4:** `bin/run-tests.sh --parallel 4`. Expected: green. Commit `feat!: remove agent tokens and the work API-key scope`.

### Task 6: Settings, scripts and generated references

**Files:**
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties:2549-2654` (the `[Work]` section, 21 keys), `docker/config/replica.properties:5,8,22-23`, `bin/replica-env.sh:60-64,100`, `bin/tests/test-replica-env.sh:210,220,244-253`, `bin/tests/test-entrypoint.sh:484-485`
- Delete: `bin/work-deploy-gate.sh`, `bin/work-deploy-check.sh`, `bin/tests/test-work-deploy-gate.sh`
- Modify: `bin/deploy-release.sh:41-43,79-82` and `bin/remote.sh:697-707` (the `WORK_DEPLOYMENT_ID` gate)
- Modify: `bin/remote.sh` pg-upgrade: 1413-1424 (`PGU_REBASE_DOC`, `_pgu_rebase_sql`), 1502-1515 (help), 1666-1669 (preflight), 1832-1849 (the rebase step and `cursor_sql`); renumber the step lines ("8/9" and so on)
- Modify: `bin/tests/test-remote-pg-upgrade.sh` (9, 12, 470-494, 550-552)
- Modify: `docs/admin/BackupAndRecovery.md:413-471` (section 5.3 and "Work attachments")
- Regenerate: `docs/ConfigurationReference.md`, `docs/wikantik-pages/WikantikConfigurationReference.md`, `docs/wikantik-pages/WikantikHttpApiReference.md`
- Modify: `docs/api-reference/exclusions.json` (the 31 `/api/work/*` patterns), `docs/api-reference/catalogue/core.json:710-717,749-750`, `catalogue/other.json:509,560,577,659`

- [ ] **Step 1:** In `bin/tests/test-remote-pg-upgrade.sh` replace the rebase cases with one: a dry run of `pg-upgrade` prints no step that mentions cursors, and succeeds with no `work-cursor-rebase` block anywhere. Run it. Expected: FAIL.
- [ ] **Step 2:** Edit the scripts, the properties file and the two docs. Delete the three gate scripts.
- [ ] **Step 3:** `bin/config-reference.sh --write` and `bin/api-reference.sh --write`. Run `mvn test -pl wikantik-main -Dtest='ConfigSurfaceDriftTest,ConfigReferenceRegressionTest'` and the module that holds `ApiReferenceDriftTest`. Expected: pass.
- [ ] **Step 4:** `bin/tests/test-remote-pg-upgrade.sh`, `bin/tests/test-replica-env.sh`, `bin/tests/test-entrypoint.sh`; then `git grep -n "wikantik\.work\.\|WORK_DEPLOYMENT_ID\|work-deploy\|work-cursor-rebase" -- . ':!CHANGELOG.md' ':!docs/superpowers' ':!bin/db/migrations'`. Expected: tests pass and the grep prints nothing.
- [ ] **Step 5:** `bin/run-tests.sh --parallel 4`. Expected: green. Commit `chore: remove work settings, the deploy gate and the pg-upgrade cursor rebase`.

### Task 7: Documentation and the marketing site

**Files:**
- Delete: `docs/developer/work/` (13 files), `docs/user/WorkManagement.md`, `marketing/platform/work-management.html`
- Modify: `docs/admin/WikantikOperations.md:521-795` (sections 1.14-1.22; renumber later sections and fix every reference to them, in this file and in `CLAUDE.md`), `docs/admin/McpAgents.md` (15, 52-54, 70, 172-174, 279-318), `docs/admin/Security.md:539-556`, `docs/admin/ApiKeys.md` (23, 46, 62, 111, 149), `docs/developer/ProjectReference.md` (386-405, 424-426, 509-513, 532, 569), `docs/developer/Architecture.md` (31-32, 46, 89-91), `docs/developer/ScalingCharacterization.md`, `docs/admin/DockerDeployment.md:345-346`, `docs/README.md:87`, `docs/admin/SendingEmailFromTheWiki.md:116`
- Modify: root `CLAUDE.md` (142, 148, 166, 190 and the module list in "Read a module's own CLAUDE.md"), `README.md` (21, 35, 60, 88, 161), `ROADMAP.md:55-58`, `SECURITY.md:103-104`
- Modify: `marketing/platform/mcp-for-ai-agents.html`, `marketing/sitemap.xml` and the other marketing pages that mention work management
- Modify: `CHANGELOG.md`: one new entry under the release, "Removed: work management (now the separate product WikantikWork, SA-61). `/api/work/*`, `/work-mcp`, the `work` key scope, `wka_` tokens and the `wikantik.work.*` settings are gone. The `work_*` tables remain until a later release."

- [ ] **Step 1:** Make the edits. Where a doc referred readers to work management, say in one line that it moved to WikantikWork; do not describe WikantikWork here.
- [ ] **Step 2:** Run the doc checks the gate runs (`bin/run-tests.sh --parallel 4` covers the drift tests) and `git grep -n -i "work management\|/api/work\|work-mcp\|wikantik-work-mcp" -- docs README.md ROADMAP.md SECURITY.md CLAUDE.md marketing ':!docs/superpowers'`. Expected: gate green; the grep shows only the SA-61 pointer lines you wrote.
- [ ] **Step 3:** Commit `docs: work management moved to WikantikWork`.

### Task 8: Release, production pages and the end-state check

**Needs the owner:** the version string, and the marketing publish.

- [ ] **Step 1:** `bin/run-tests.sh --all`. Expected: green.
- [ ] **Step 2:** The end-state search. `git grep -n -i "wikantik\.work\|work-mcp\|wka_\|/api/work\|wikantikwork" -- . ':!CHANGELOG.md' ':!docs/superpowers' ':!bin/db/migrations'`. Expected: only the SA-61 pointer lines from Task 7 and `WorkRemovedTest`. Anything else is fixed before the release.
- [ ] **Step 3:** Ask the owner for the exact version. Remove `-Dwikantik.work.enabled=false` from `JAVA_OPTS` in `.env.prod` and `.env.replica` (untracked local files). Cut, push the tag, deploy (`bin/cut-release.sh`, `bin/deploy-release.sh`) and verify: health, `/api/capabilities` has no `work` key, `bin/smoke-wiki.sh http://docker1:8080`, and `/api/work/me` and `/work-mcp` answer 404. Release into both slots (two releases, as at the cutover) so that no slot keeps the old image's work code.
- [ ] **Step 4:** Production pages, through MCP only: push the regenerated `WikantikConfigurationReference` and `WikantikHttpApiReference` (three-way merge, keep CRLF and the hub footer). Search the live index for pages that describe work management as a wiki feature (`list_pages_by_filter`, `retrieve_context` for "work management", "work-mcp", "agent token") and correct each to one line pointing at SA-61. Run `verify_pages` on every page touched.
- [ ] **Step 5:** Hand the owner `! bin/deploy-marketing.sh`.
- [ ] **Step 6:** In `~/source/wikantikwork`: delete `work-import/`, `bin/export-from-wiki.sh` and `docs/cutover.md`, remove `work-import` from the root pom and its exception from `bin/check-decoupled.sh` and `bin/check-maven-decoupled.sh`, run `FORCE_DEPLOY_TESTS=1 bin/check.sh` (expected: "check.sh: all green"), commit `chore: remove the one-off importer`, push.
- [ ] **Step 7:** Tell the owner what jakemon may still reference: the gauges `wikantik_work_sweeper_alive` and `wikantik_work_dispatcher_alive`, the `wikantik_work_*` counters, and logger names under `com.wikantik.work`. Update the memory note `project_work_management.md`.
- [ ] **Step 8:** File the agent field report.

### Task 9: Drop the tables (same release; run after Task 7, before Task 8)

**Owner gave the go on 2026-12-17.** The CHANGELOG line from Task 7 that says the tables remain is corrected here.

**Files:**
- Create: `bin/db/migrations/V<next>__drop_work_management.sql`

- [ ] **Step 1:** (controller, at release time) Confirm the wiki backup `daily/2026-12-18` or newer exists, and hand the owner the psql block that deletes `api_keys` rows with scope `work`.
- [ ] **Step 2:** Write the migration, DDL only and idempotent: `DROP TABLE IF EXISTS` for the 33 `work_*` tables in dependency order (or `CASCADE` limited to that list), then `ALTER TABLE api_keys DROP CONSTRAINT IF EXISTS api_keys_scope_chk` and add it again without `'work'`. The data step is not in the migration: `DELETE FROM api_keys WHERE scope = 'work'` is a psql block the owner runs first (the migration's constraint fails loudly if it was skipped).
- [ ] **Step 3:** Test against `PostgresTestDb`: migrate to the level before, insert one row in `work_item`, apply, assert no table named `work_%` exists and that inserting an `api_keys` row with scope `work` is refused. Apply twice: the second run is a no-op.
- [ ] **Step 4:** `bin/run-tests.sh --parallel 4` green. Commit `feat(db): drop the work management tables`. The release itself is Task 8.

---

## Self-Review

- Spec coverage: modules (Tasks 3, 4), server wiring and capabilities (3, 4), credentials (5), screens (1), settings and generated references (6), scripts (6), docs and rules (7), data (9), the end-state search and the importer's removal in the other repository (8). `wikantik-it-test-work` is in Task 3.
- Order: each task leaves the build green. Shared code leaves the work files (Tasks 1, 2) before those files are deleted; the HTTP surface goes before the engine wiring it calls; the module goes when nothing imports it; the credentials go last because shared filters call them.
- The one new behaviour in the whole plan is "an unknown stored scope matches nothing" (Task 5). Everything else is deletion, pinned by tests that assert absence.
