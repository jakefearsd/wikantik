# Plain, protected Main (front page Part 1) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `Main` becomes an ordinary Markdown page that agents may edit through MCP and only Admins may change, and the offline front-page generator is retired.

**Architecture:** A new authorization rule in `AccessDecider.decide` refuses write actions on pages listed in `wikantik.systemPages.adminEditOnly` (default `Main`) to anyone without `AllPermission`. Every surface already asks the authorization manager before a save, so one rule covers editor, REST and MCP, while derived saves (a rename rewriting links in `Main`) keep working. `wikantik.systemPages.mcpEditable` defaults to `About,Main`. The generator (`GenerateMainPageCli`, pins file, tests) is deleted.

**Tech Stack:** Java 25, Maven, JUnit 5, wikantik-main auth, wikantik-rest, wikantik-admin-mcp, wikantik-extract-cli.

**Spec:** `docs/superpowers/specs/2026-12-11-front-page-plain-markdown-and-featured-design.md` (Part 1).

## Global Constraints

- New config keys are declared in `wikantik-main/src/main/resources/ini/wikantik.properties` first, with description, `Type:` line and explicit default; then `bin/config-reference.sh --write` (ConfigSurfaceDriftTest, ConfigReferenceRegressionTest).
- `wikantik.systemPages.adminEditOnly` default value: `Main`. `wikantik.systemPages.mcpEditable` default value: `About,Main`.
- Write actions guarded: `edit`, `upload`, `modify`, `rename`, `delete`. Not guarded: `view`, `comment`.
- Admins (`AllPermission`, bootstrap admin) are unaffected by the rule.
- Client-facing refusal text is fixed text; never echo exception messages.
- TDD (failing test first); no empty catch blocks; PMD ratchet `mvn -q pmd:check -Pcomplexity-gate -pl <module>` must pass.
- Commits: staged by name, 1-3 line message ending with the two trailer lines the controller gives.
- Historical docs (old plans, specs, audits, CHANGELOG entries) are not rewritten.

## Review Focus

1. A non-admin renames a page that `Main` links to: the rename must still rewrite the link inside `Main` (derived save, not a caller edit). Test in Task 1.
2. Anonymous and Authenticated view of `Main` is unchanged, and so is posting a comment thread (permission `comment`). Test in Task 1.
3. The key set to an explicit empty value turns the rule off; values are trimmed, comma-separated, case-sensitive page names. Test in Task 1.
4. The page-permissions block the SPA reads (`permissions` in `GET /api/pages/Main`) reports edit false for a non-admin, so the editor does not offer a save that will fail. Test in Task 4.
5. `Main` stays shared-cacheable: anonymous `GET /wiki/Main` still carries an `ETag` and `Cache-Control: private, no-cache` (not `no-store`). Test in Task 4.

---

### Task 1: The admin-edit-only authorization rule

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/AccessDecider.java` (rule in `decide`, after the `AllPermission` return and after `pageName` is read, before the page is loaded)
- Modify: `wikantik-main/src/main/java/com/wikantik/auth/DefaultAuthorizationManager.java` (`initialize` passes the parsed set to the decider, as `privateClusters.configure( properties )` does)
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties` (declare the key next to `wikantik.systemPages.mcpEditable`)
- Regenerate: `docs/ConfigurationReference.md` and `docs/wikantik-pages/WikantikConfigurationReference.md` via `bin/config-reference.sh --write`
- Test: the existing AccessDecider / DefaultAuthorizationManager unit test classes (find with `grep -rl "AccessDecider\|DefaultAuthorizationManager" wikantik-main/src/test`), and the page-rename test class for Review Focus 1 (find with `grep -rl "class .*PageRenamer.*Test" wikantik-main/src/test`)

**Interfaces:**
- Produces: config key `wikantik.systemPages.adminEditOnly` (comma-separated page names, default `Main`, blank = none); denial reason string `"admin-edit-only"` in `AccessDecider.Decision`.

- [ ] **Step 1: Write the failing tests**
  - `anAuthenticatedUserCannotEditAnAdminEditOnlyPage`: a non-admin session with the default policy (Authenticated may `modify,rename`), `checkPermission( session, new PagePermission( "<wiki>:Main", "edit" ) )` is false; same for `upload`, `modify`, `rename`, `delete`.
  - `anAdminCanEditAnAdminEditOnlyPage`: an Admin session (AllPermission): `edit` and `delete` on `Main` are true.
  - `viewAndCommentOnAnAdminEditOnlyPageAreUnchanged`: anonymous `view` true; Authenticated `view` and `comment` true.
  - `otherPagesAreUnaffected`: Authenticated `edit` on `SomeOtherPage` true.
  - `theListComesFromTheProperty`: `wikantik.systemPages.adminEditOnly = Main, About ` guards both (trimmed); an explicit empty value guards nothing.
  - `aDeniedWriteIsAuditedWithItsReason`: the ACCESS_DENIED event's attributes carry reason `admin-edit-only` (assert the way the existing private-cluster denial test asserts its reason).
  - `aNonAdminRenameStillRewritesTheLinkInMain` (rename test class): `Main` links to `Target`; a non-admin renames `Target` to `Target2`; `Main`'s text now links to `Target2`.

- [ ] **Step 2: Run them; the five rule tests fail (edit allowed), the rename test passes or fails for an unrelated reason (record which)**

Run: `mvn test -pl wikantik-main -Djacoco.skip=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest='<the classes>'`

- [ ] **Step 3: Implement**
  Parse the property once in `initialize` (blank-safe, trimmed, `Set.copyOf`). In `decide`, when `pageName` (strip any `wiki:` prefix the same way the private-cluster rule identifies the page) is in the set and `pagePerm` implies any of `new PagePermission( pagePerm.getWiki() + ":" + pageName, a )` for `a` in edit, upload, modify, rename, delete, return `new Decision( false, "admin-edit-only" )`. Declare the key in `wikantik.properties` (section with the other `systemPages` keys; `Type: comma-separated page names`; describe that only Admin may write these pages; `Blank means: no page is restricted`). Run `bin/config-reference.sh --write`.

- [ ] **Step 4: Run the tests and the neighbours** (the classes above, plus `ConfigSurfaceDriftTest`, `ConfigReferenceRegressionTest`, and every test class under `wikantik-main/src/test/java/com/wikantik/auth`); all pass. PMD ratchet on wikantik-main passes.

- [ ] **Step 5: Commit** `feat(auth): only Admin may write the pages in wikantik.systemPages.adminEditOnly (default Main)`

### Task 2: `Main` is MCP-editable by default; refusal hints stop recommending pages-push

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/content/DefaultSystemPageRegistry.java` (`DEFAULT_MCP_EDITABLE` becomes the set `About`, `Main`; Javadoc)
- Modify: `wikantik-api/src/main/java/com/wikantik/api/managers/SystemPageRegistry.java` (Javadoc of `PROP_MCP_EDITABLE`: default `About,Main`)
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties` (`wikantik.systemPages.mcpEditable = About,Main`, description updated), then `bin/config-reference.sh --write`
- Modify: `wikantik-admin-mcp/src/main/java/com/wikantik/mcp/tools/UpdatePageAnswers.java` (system-page hint) and `wikantik-admin-mcp/src/main/java/com/wikantik/mcp/tools/UpdatePageTool.java:188` (description text)
- Test: `DefaultSystemPageRegistry` test class, `UpdatePageToolTest` (line ~1119 asserts `pages-push`)

**Interfaces:**
- Consumes: nothing from Task 1.

- [ ] **Step 1: Write/adjust the failing tests**
  - `mainIsMcpEditableByDefault`: a registry initialised with no `mcpEditable` property: `isMcpEditable("Main")` and `isMcpEditable("About")` true, `isMcpEditable("LeftMenu")` false.
  - `UpdatePageToolTest` system-page refusal case: the hint contains `mcpEditable` and does **not** contain `pages-push`.
  - An `update_page` on `Main` with the default registry is not refused as a system page (find the existing "About is editable" case and add `Main`).
- [ ] **Step 2: Run; they fail.**
- [ ] **Step 3: Implement.** Hint text (exact): `"System pages ship with the wiki, so MCP does not edit them by default. An operator can list the page in wikantik.systemPages.mcpEditable to make it editable here."` Remove the pages-push clause from `UpdatePageTool`'s description in the same spirit.
- [ ] **Step 4: Run** the two test classes, `InstructionsRegistryDriftTest`, `ConfigSurfaceDriftTest`, `ConfigReferenceRegressionTest`; pass. PMD on wikantik-main and wikantik-admin-mcp.
- [ ] **Step 5: Commit** `feat(mcp): Main is MCP-editable by default; system-page hints no longer suggest pages-push`

### Task 3: Nobody deletes or renames a system page through REST

**Files:**
- Modify: the REST handlers for page delete and page rename (find with `grep -rn "doDelete\|rename" wikantik-rest/src/main/java/com/wikantik/rest/Page*Resource*.java wikantik-rest/src/main/java/com/wikantik/rest/*Rename*`)
- Test: their unit test classes in wikantik-rest

**Interfaces:**
- Consumes: `SystemPageRegistry.isSystemPage(String)` via `getSubsystems().core().systemPageRegistry()` (pattern: `AttachmentResource.isSystemPage`).

- [ ] **Step 1: Failing tests:** an Admin `DELETE /api/pages/Main` answers 409 with body error `"Main is a system page and cannot be deleted"`, the page still exists; an Admin rename of `Main` answers 409 `"Main is a system page and cannot be renamed"`, nothing moved; a normal page still deletes/renames.
- [ ] **Step 2: Run; they fail.**
- [ ] **Step 3: Implement** the check first in each handler, using `RestServletBase.sendError`. (MCP `delete_pages`/`rename_page` already refuse; this brings REST in line.)
- [ ] **Step 4: Run** the classes and the existing delete/rename tests; PMD on wikantik-rest.
- [ ] **Step 5: Commit** `fix(rest): system pages cannot be deleted or renamed through REST, as through MCP`

### Task 4: Integration test across surfaces

**Files:**
- Create: `wikantik-it-tests/wikantik-it-test-rest/src/test/java/com/wikantik/its/rest/AdminEditOnlyMainIT.java` (follow `UnreadablePageSaveIT` in the same package for fixtures and login; find how ITs log in a non-admin user and an admin, and how the admin MCP is called in ITs: `grep -rl "wikantik-admin-mcp\|update_page" wikantik-it-tests`; if the admin MCP is not reachable from this module, put the MCP case in the module that already calls it)

**Interfaces:**
- Consumes: Task 1 rule, Task 2 default, Task 3 refusal.

- [ ] **Step 1: Write the IT** (create `Main` first if the IT page store lacks it):
  - non-admin `PUT /api/pages/Main` → 403, text unchanged; `PATCH` → 403.
  - non-admin `GET /api/pages/Main` → `permissions` reports edit false (Review Focus 4).
  - admin `PUT /api/pages/Main` → 200.
  - admin MCP `update_page` on `Main` → updated true.
  - anonymous `GET /wiki/Main` → 200 with an `ETag` header and `Cache-Control: private, no-cache` (Review Focus 5).
  - admin `DELETE /api/pages/Main` → 409.
- [ ] **Step 2: Run** `bin/run-tests.sh --module rest` (through `bin/agent-build.sh`); pass.
- [ ] **Step 3: Commit** `test(it): Main is Admin-only to write, MCP-editable, undeletable and still cacheable`

### Task 5: Retire the generator; `Main` is a plain page in the repo

**Files:**
- Delete: `wikantik-extract-cli/src/main/java/com/wikantik/extractcli/GenerateMainPageCli.java`, `wikantik-extract-cli/src/main/java/com/wikantik/extractcli/mainpage/` (whole package), tests `MainPageRegressionTest`, `GenerateMainPageCliTest`, `mainpage/MainPagePinsContractTest`, `mainpage/MainPageDataLoaderTest`; remove the Main case from `CliMainExitCodeTest`; remove any dispatch/registration of `generate-main-page` in the CLI entry point (grep `GenerateMainPageCli` across wikantik-extract-cli) and any pom/build reference (`grep -rn "generate.main\|GenerateMainPage" --include=pom.xml .`).
- Delete: `docs/wikantik-pages/Main.pins.yaml`.
- Modify: `docs/wikantik-pages/Main.md`: remove the `<!-- AUTO-GENERATED ... -->` comment block; nothing else.
- Modify docs that describe the generated page (current-state docs only): `CLAUDE.md` (the StructuralSpineDesign bullet: replace the `Main.md` is generated sentence with "`Main` is an ordinary page: Admin-only to edit (`wikantik.systemPages.adminEditOnly`), MCP-editable"), `CONTRIBUTING.md`, `docs/developer/ProjectReference.md` (lines ~212 and ~435), `docs/developer/Architecture.md`, and the mirrored wiki pages `docs/wikantik-pages/StructuralSpineDesign.md`, `ClusterDeclarationDesign.md`, `ContinuousIntegration.md`, `About.md`, `WikantikOnDocker.md` (only the sentences about the generator / pins / pages-push for Main). Keep CRLF where a file has CRLF.

- [ ] **Step 1:** `grep -rn "GenerateMainPage\|mainpage\.\|Main.pins" --include=*.java --include=*.xml .` lists every reference; remove them.
- [ ] **Step 2:** Run `mvn test -pl wikantik-extract-cli -Djacoco.skip=true` and `mvn -q compile -pl wikantik-extract-cli`; pass. PMD on wikantik-extract-cli.
- [ ] **Step 3:** Edit the docs. Check with `grep -rln "Main.pins\|GenerateMainPage" CLAUDE.md CONTRIBUTING.md docs/developer docs/wikantik-pages` → no output.
- [ ] **Step 4: Commit** (two commits): `refactor(extract-cli): retire the front-page generator; Main is an ordinary page` and `docs: Main is an ordinary, Admin-only page, not generated`

### Task 6 (controller): gate, release, prod

- [ ] Full gate `bin/run-tests.sh --parallel 4` green; CHANGELOG `[Unreleased]` entry; push.
- [ ] Ask the owner for the exact version string; cut, push tag, wait for CI, deploy, verify (health, `/api/capabilities`, `bin/smoke-wiki.sh http://docker1:8080`).
- [ ] Prod content through the admin MCP: `Main` (drop the generated-file comment), and the five doc pages edited in Task 5 (three-way merge against prod; preserve CRLF and prod-only footers).
- [ ] Verify on prod: `update_page` on `Main` works from the admin MCP; a non-admin cannot save it.
- [ ] Decision record: new `SA-<n>` in `SimpleAgilityDecisionLog` (Main is an ordinary page, MCP-editable, Admin-only; the generator and pages-push for Main are gone; Featured will be a plugin with separately set curation), linked from `StructuralSpineDesign`.
- [ ] Field report via `file_agent_report`.
