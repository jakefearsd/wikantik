# Dependency Upgrade Log — 2026-03-14

Each upgrade was applied individually and tested with
`mvn clean install -T 1C -DskipITs -Dmaven.javadoc.skip=true`
(parallel build, all unit tests, skip integration tests). Full green baseline
confirmed before any changes.

> **Where the runtime versions are bumped now** (the entries below are history): only in the root `pom.xml`.
> `tomcat.version` (embedded Tomcat and its DBCP pool), `spring-boot.version` with the matching `spring.version`,
> and `postgresql-jdbc.version` (the driver). All three are packaged in the WAR, so the Dockerfiles and the `bin/`
> scripts carry no copy of them. The Spring Boot BOM is not imported; our library versions stay ours.

## Upgrades Applied (all passed)

| # | Dependency | From | To | Source |
|---|-----------|------|----|--------|
| 1 | mockito | 5.20.0 | 5.21.0 | Dependabot PR #6 |
| 2 | jakarta.xml.bind-api | 4.0.4 | 4.0.5 | Dependabot PR #9 |
| 3 | maven-jar-plugin | 3.4.2 | 3.5.0 | Dependabot PR #10 |
| 4 | maven-resources-plugin | 3.3.1 | 3.4.0 | Dependabot PR #8 |
| 5 | maven-source-plugin | 3.3.1 | 3.4.0 | Dependabot PR #7 |
| 6 | commons-text | 1.14.0 | 1.15.0 | Maven Central check |
| 7 | snakeyaml | 2.2 | 2.4 | Maven Central check |
| 8 | lucene | 10.3.2 | 10.4.0 | Maven Central check |
| 9 | tomcat (embedded) | 11.0.14 | 11.0.18 | Maven Central check |

## Upgrades Rejected

| Dependency | From | To | Reason |
|-----------|------|----|--------|
| commons-fileupload2 | 2.0.0-M4 | 2.0.0-M5 | Breaking API change: `setFileSizeMax(int)` removed in M5. Compilation failure in `AttachmentServlet.java:406`. Needs code changes. |
| log4j | 2.25.2 | 3.0.0-beta2 | Major version jump (beta), not a minor upgrade |
| slf4j | 2.0.17 | 2.1.0-alpha1 | Alpha release, not stable |

## Already Current

commons-lang3 (3.20.0), tika (3.2.3), rome (2.1.0), jaxb-runtime (4.0.6),
jacoco (0.8.14), commons-collections4 (4.5.0), selenide (7.12.1)

## Notes

- The 5 Dependabot PRs can be closed after this commit since the upgrades are included here.
- The commons-fileupload M5 upgrade would require updating `AttachmentServlet.java` to use the new API (likely `setFileSizeMax(long)` or a builder pattern). Worth doing as a separate task.
- The local Tomcat at `tomcat/tomcat-11` is a separate installation from the embedded Tomcat used in tests — it may need a manual update separately.

---

# Dependency Upgrade Sweep — 2026-08-16

Latest-stable sweep across the Maven reactor and the frontend. Verified with
`bin/run-tests.sh --parallel 4` (ALL PASSED, 6m11s), `npm test` (1551 tests,
162 files), and `npm run lint` (0 errors). `npm audit`: 0 vulnerabilities.

## Applied — Maven

| Property | From | To | Kind |
|---|---|---|---|
| `anthropic-java.version` | 2.52.0 | 2.54.0 | minor |
| `archunit.version` | 1.4.2 | 1.5.0 | minor |
| `commons-collections.version` | 4.5.0 | 4.6.0 | minor |
| `junit.version` | 6.1.2 | 6.1.3 | patch |
| `lucene.version` | 10.5.0 | 10.5.1 | patch |
| `nekohtml.version` | 3.0.3 | 3.0.4 | patch |
| `plugin.docker.version` | 0.48.1 | 0.49.0 | minor |
| `sec.jackson3.version` | 3.2.1 | 3.2.2 | patch |
| `selenium.version` | 4.46.0 | 4.47.0 | minor |

## Applied — frontend

| Package | From | To | Kind |
|---|---|---|---|
| `@testing-library/jest-dom` | 6.9.1 | 7.0.1 | **major** (devDep; only `src/setupTests.js`) |
| `@codemirror/lang-markdown` | 6.5.1 | 6.5.2 | patch |
| `@codemirror/view` | 6.43.7 | 6.43.8 | patch |
| `cytoscape` | 3.34.0 | 3.34.1 | patch |
| `eslint` | 10.8.0 | 10.8.1 | patch |
| `globals` | 17.9.0 | 17.11.0 | minor |
| `happy-dom` | 20.11.1 | 20.11.2 | patch |
| `vite` | 8.2.0 | 8.2.1 | patch |

## Held deliberately — do not "fix" these

- **katex 0.16.47 → 0.18.4 — BLOCKED by `rehype-katex`.** `rehype-katex@7.0.1`
  is the *latest* release and carries a hard dependency (not a peer) on
  `katex: ^0.16.0`. Bumping the app's katex to 0.18 would resolve **two** katex
  copies into the bundle and let the editor preview (rehype-katex → 0.16) and
  the reader (`src/utils/math.js` → 0.18) render math with different engines and
  CSS. Revisit only when rehype-katex widens its range.
- **junrar: on 7.6.1; the 8.x MAJOR stays held.** *(Updated later the same day:*
  *Dependabot replaced the 8.1.0 PR with a 7.6.**1** patch, which was taken —*
  *its changelog carries "prevent directory creation outside target directory",*
  *a path-traversal fix in a RAR parser reachable from `POST /api/ingest`.*
  *That is a patch on Tika's own 7.6 line, not the held major.)*
  The major remains refused: `sec.junrar.version` is a
  security pin of a Tika transitive (CVE-2026-41245, fixed in 7.6.0). Tika 3.3.2
  *itself* declares `junrar.version` = **7.6.0**, so the pin now matches upstream
  exactly. Forcing an untested major under Tika's RAR parser buys no security and
  risks the ingest path — same reasoning as the libthrift/Jena hold.

## Not taken — pre-release only

No stable release exists above the current pin for: log4j2 (3.0.0-beta2), tika
(4.0.0-beta-1), slf4j (2.1.0-alpha1), maven-{clean,compiler,install,jar,resources,source}
(4.0.0-beta-*), maven-site (4.0.0-M16), surefire (3.6.0-M1), and the jakarta
`*-M*` APIs. Scan with the stable-only rules file or these are recommended in error.

## Gotcha hit during this sweep

`mvn clean` **deletes `wikantik-frontend/node_modules`** (an explicit
`maven-clean-plugin` fileset in the root pom). Running `npm run lint`/`npm test`
concurrently with a Maven build therefore fails in a way that looks like a broken
upgrade — `npm run lint` silently falls back to whatever `eslint` is on `PATH`
(here a system-wide 6.4.0, which cannot read flat config). Run npm checks and
Maven builds sequentially, not in parallel.

---

# npm Supply-Chain Audit — 2026-08-16

Posture review of the frontend dependency tree, prompted by the ongoing wave of
npm registry compromises. Scope: `wikantik-frontend` (32 direct deps, **406**
lockfile entries).

## Findings — the tree itself is clean

| Check | Result |
|---|---|
| Known vulnerabilities (`npm audit`) | **0** |
| Registry signatures (`npm audit signatures`) | **382/382 verified**, 91 with provenance attestations |
| Lockfile integrity | 406/406 entries carry `integrity`; **all sha512**, none weaker |
| Package origin | 406/406 resolved from `registry.npmjs.org` — no git/http/tarball/file sources |
| Packages with install scripts | **1** — `fsevents` (dev-only, macOS-only, optional) |
| Deprecated packages | 0 |
| Typosquat scan (short/odd names) | `ajv`, `ms`, `uri-js`, `ws`, `zod` — all legitimate, high-reputation |

## Findings — the *build* was the weak point

1. **The shipped artifact was built with `npm install`, not `npm ci`.** The
   Dockerfile runs `mvn package -pl wikantik-war`, which invoked
   `npm install --no-audit --no-fund`. Every one of the 406 packages is on a
   caret range, so `npm install` re-resolves at build time: a malicious patch
   release published after the last lockfile update would be pulled silently
   into the production bundle. CI's `quality-gates.yml` already used `npm ci`,
   so the tree that was *tested* was not guaranteed to be the tree that
   *shipped*. **Fixed** — the WAR build now uses
   `npm ci --no-audit --no-fund --ignore-scripts`.
2. **`npx vite build`.** `npx` silently downloads a package from the registry
   when it cannot resolve one locally, turning a broken install into an unpinned
   fetch. **Fixed** — now `npm run build`, which only ever executes
   `node_modules/.bin`.
3. **No Dependabot coverage for npm at all.** `.github/dependabot.yml` declared
   only the `maven` ecosystem, so the 406-package tree received no automated
   vulnerability or update PRs — on the more actively attacked of the two
   registries. **Fixed** — npm ecosystem added, dev-toolchain updates grouped.
4. **No supply-chain gate on the path this repo actually uses.**
   `dependency-review.yml` is `on: [pull_request]`; it does fire (Dependabot
   opens PRs) but never sees a direct push to main, which is how this repo is
   developed. **Fixed** — `quality-gates.yml` (runs on every push to main) now
   runs `npm audit signatures`, `npm audit`, and asserts the lockfile was not
   rewritten by the install.
5. **No `.npmrc`.** Added, with `ignore-scripts=true` (blocks the install-time
   RCE vector — verified it does *not* block explicit `npm run`), an explicit
   `registry=` pin so a stray env var or user-level `~/.npmrc` cannot redirect
   resolution, and `audit-level=high`.

## Also found — the earlier Maven sweep was incomplete

The root-only (`-N`) property scan misses dependencies declared in submodules
with literal versions. A recursive scan found four: `crawler-commons` (1.4),
`jsoup` (1.23.1), and `h2` (2.4.240, in four modules). **Scan recursively, not
just `-N` at the root.**

- `crawler-commons` 1.4 → **1.6** applied (usage is limited to the robots.txt
  parser: `SimpleRobotRulesParser`, `BaseRobotRules`, `SimpleRobotRules`).

## Held — bouncycastle 1.85, do not bump the shared property

`versions-plugin` reports `bcprov-jdk18on` 1.85.2. That patch was released for
**bcprov only** — `bcpkix`, `bcjmail` and `bcutil` have no 1.85.2 (verified: 404
on Maven Central). One property, `sec.bouncycastle.version`, drives all four, so
bumping it fails the build outright (`bcjmail-jdk18on:jar:1.85.2 was not found`).
Splitting the property would mix Bouncy Castle artifact versions, which upstream
advises against. Revisit when the full 1.85.2 set ships.

## Flakes observed during verification — ROOT-CAUSED AND FIXED (`c8ac5cb218`)

The tally below is the *pre-fix* record. All three were root-caused rather than
retried; the gate then ran **3/3** against the final code. Kept as the worked
example of what these failures actually were, because in every case the naive
read ("just a flaky browser test", "bump the timeout") was wrong.

- **`SearchPluginTests`** — `TestEngine.shutdown()` deleted the work dir while a
  Lucene indexer was still writing to it (engine shutdown only *requests* that a
  `WikiBackgroundThread` stop). Visible even in passing runs as 9
  `NoSuchFileException: .../lucene/write.lock` per unit phase — now 0. Orphaned
  indexers then starved the next test under `-T 1C`.
- **`KnowledgeTabIT`** — both "panel ready" guards were ineffective:
  `shouldNot(exist)` passes *vacuously* before the panel mounts, and
  `[class*=kg-panel-]` is a **substring** match that also matches
  `kg-panel-loading`. The test proceeded while the panel was still loading.
- **`KnowledgeGraphNavDisabledIT`** — asserted a negative against a deliberately
  **fail-open** UI (`useCapabilities` defaults `knowledgeGraph: true`), so the
  link exists until `/api/capabilities` resolves. Correct condition, wrong budget.

**Browser ITs now run headless by default** — four headed Chromes contending for
one compositor, with Chrome throttling unpainted windows, is a standing flakiness
source. Verified by running the suite with `DISPLAY` unset.

**Watch the cost of a teardown fix.** Waiting for background threads initially
added ~1s per engine and **~2 minutes** to the unit phase (the test profile
defaults to `LuceneSearchProvider`, so every engine owns an indexer). Waking a
*sleeping* thread on shutdown took it from 1003ms to 27ms per engine. Measure
before accepting a correctness fix's runtime bill.

## Pre-fix tally (kept for comparison)

Six full `bin/run-tests.sh --parallel 4` runs were needed to land this work.
**Four passed, two failed — on two different tests, both timing/async, both
passing on immediate re-run.** Recorded here so the rate can be compared over
time rather than re-litigated each session.

| Run | Result | Failing test |
|---|---|---|
| 1 | PASS | — |
| 2 | FAIL | `KnowledgeTabIT.addEntitiesAndConformantRelation` (IT, parallel x4) |
| 3 | PASS | — (same module in isolation: 110 tests, 0 failures) |
| 4 | PASS | — |
| 5 | FAIL | `PluginCoverageTest$SearchPluginTests` (Phase 1 unit, `-T 1C`) |
| 6 | PASS | — |

**Flake 1 — `KnowledgeTabIT`:** `kg-add-entity-btn` still `disabled` at the 5s
Selenide timeout. The identical 4-wide gate passed both before and after, and the
module passes in isolation, so it is contention under parallel IT execution.
Same class as the known `EditIT` CodeMirror flake.

**Flake 2 — `PluginCoverageTest$SearchPluginTests`:** Lucene
`IndexNotFoundException: no segments* file found` while awaiting the search
index. This is the documented `wikantik-main` parallel-flakiness under `-T 1C`
(filesystem races, no code regression) — not related to the junrar bump it
appeared under, which is confined to Tika's RAR parser.

Neither was caused by this changeset. A ~2-in-6 intermittent failure rate on the
pre-commit gate is worth watching: if it persists, the two tests need explicit
waits rather than fixed timeouts, not a longer timeout.

Original note:

`KnowledgeTabIT.addEntitiesAndConformantRelation` failed once under
`--parallel 4` — `kg-add-entity-btn` still `disabled` at the 5s Selenide
timeout. Evidence it is an intermittent parallel-execution flake and not caused
by this changeset: the identical 4-wide gate passed both **before** the failure
(with selenium 4.47.0 already applied) and **after** it, and
`bin/run-tests.sh --module custom-jdbc` passes in isolation (110 tests, 0
failures — the same test count as the failing run, so the test did execute).
Same class as the known `EditIT` CodeMirror flake: a timing assertion that loses
its race when four IT modules contend for the box.

---

# Dependency Upgrade Sweep — 2026-09-22

Recursive reactor scan (`versions:display-{dependency,plugin,property}-updates`,
`-DprocessDependencyManagement=true`) plus `npm outdated`/`npm audit` and an
OSV.dev batch over the 15 current pins. Verified with `bin/run-tests.sh --all`.

## Applied — Maven (stable only)

| Property | From | To | Kind |
|---|---|---|---|
| `owasp-html-sanitizer.version` | 20260313.1 | 20260922.1 | **security** |
| `sec.jackson2.version` | 2.22.2 | 2.22.3 | patch |
| `sec.jackson3.version` | 3.2.2 | 3.2.3 | patch |
| `anthropic-java.version` | 2.62.0 | 2.65.0 | minor |
| `caffeine.version` | 3.2.4 | 3.3.0 | minor |
| `mcp-sdk.version` | 2.0.0 | 2.0.1 | patch |
| `selenide.version` | 7.18.1 | 7.18.2 | patch |
| `plugin.install.version` | 3.1.4 | 3.2.0 | minor (stable 3.x line, not 4.0.0-beta) |
| `plugin.cargo.version` | 1.10.28 | 1.10.29 | patch |
| `slf4j.version` | 2.0.19 | 2.0.20 | patch (revealed by the ruleset, see below) |

## Applied — frontend (all in-range)

`@codemirror/state` 6.7.4→6.7.6, `@codemirror/view` 6.43.11→6.43.13,
`eslint` 10.10.0→10.11.0, `react-router-dom` 7.18.3→7.18.4.
`npm audit`: 0 vulnerabilities across 384 packages.

## The sanitizer bump — OSV returned a false negative

The OSV.dev batch reported **all 15 pinned versions clean, including
owasp-java-html-sanitizer 20260313.1**. But 20260922.1 fixes
**GHSA-vqwm-jvq2-mfwc** ("encode CSS URL content after rewriting"), and
`GET /v1/vulns/GHSA-vqwm-jvq2-mfwc` returns `Vulnerability not found` — the
advisory is not indexed yet. Upstream shipped 20260921.1 (a large HTML-parsing
overhaul) and 20260922.1 (the security fix) one day apart.

**A same-day advisory is invisible to OSV, and therefore to CI's `osv-scan`
job.** Treat a clean OSV result as "nothing known *and indexed*", not "nothing
wrong". For a security-critical dependency like the sanitizer, read the upstream
release notes directly.

## Not taken — Tika 4.0.0 is GA, and it forces the junrar decision

The previous sweep recorded tika 4.0.0-beta-1 as pre-release only. That is now
stale: Central reports `release=4.0.0`. It is still refused here, for a reason
that is not "it's a major":

- **`tika-parent` 4.0.0 declares `junrar.version` = 8.1.0.** We pin
  `sec.junrar.version` = 7.6.1 and `.github/dependabot.yml` explicitly ignores
  junrar majors, because the RAR parser is reachable from `POST /api/ingest`.
  Taking Tika 4 therefore forces exactly the untested major this project
  deliberately deferred — it does not merely coincide with it.
- Configuration moves **XML → JSON**; `tika-batch`, `tika-dl` and `tika-fuzzing`
  are removed. Java baseline 11 → 17 (a non-issue; we build on 25).

Needs its own scoped task with an ingest-path regression pass, not a sweep slot.
The `wikantik-ingest` impact analysis has **not** been done.

## Not taken — vitest 4.1.11 → 5.0.1

`clearMocks` now **defaults to true**, so Vitest calls `vi.clearAllMocks()`
before every test. That is a silent behavioural flip across 1551 tests, and the
1→4 upgrade broke 28. Node floor (>= 22.12) is satisfied: local v24.14.1,
quality-gates pins '22'. `release.yml` pins node '20' but skips tests, so it
does not gate this. Worth doing deliberately, with the migration guide open.

## Held — unchanged and re-verified

- **katex 0.16.47**, blocked by `rehype-katex@7.0.1`'s hard `katex: ^0.16.0`.
- **junrar 7.6.1**, the 8.x major stays refused (see Tika above).
- **bouncycastle 1.85**, the 1.85.2 patch is bcprov-only; one property drives
  four artifacts.

## Fixed the process gap this sweep kept tripping over

The 2026-08-16 entry ends "Scan with the stable-only rules file or these are
recommended in error." **That file never existed** — `find` turns up only the
three PMD rulesets, and the root pom configured versions-maven-plugin with
report sets but no `rulesUri`. Now added as
`build-support/versions-stable-rules.xml` and wired in pluginManagement.

On its first run it did more than cut noise -- it revealed an update that had been
**masked**. `versions:display-*` reports only the single latest version per artifact, so
slf4j's `2.1.0-alpha1` was standing in front of the stable `2.0.20` patch, which never
appeared in any sweep. Suppressing pre-releases surfaced it. Post-ruleset the whole reactor
reports exactly three proposals -- junrar 8.1.1, tika 4.0.0 and slf4j 2.0.20 -- against
roughly ninety lines before.

Note for whoever edits it: per-artifact `<rule>` `ignoreVersions` **add to** the
global set, they cannot subtract from it. There is no way to re-enable a
qualifier for a single artifact — check that artifact by hand instead.

## Two scanning traps hit while producing this sweep

1. **`mvn -q versions:display-*` prints nothing.** The plugin writes its report
   at INFO, which `-q` suppresses, so the run exits 0 having reported no
   updates at all. It looks exactly like a clean sweep. Never pass `-q` here.
2. **Maven Central's search API (`search.maven.org/solrsearch`) returns stale
   data.** It reported tika-core's latest as 3.3.1 and selenide's as 7.9.3 while
   this repo was already on 3.3.2 and 7.18.1, and returned empty for
   `anthropic-java` and `mcp-core`. Use
   `https://repo1.maven.org/maven2/<path>/maven-metadata.xml` and read
   `<release>` instead — that is authoritative.

---

# Dependency Sweep — 2026-10-05

Patch/minor sweep. Verified with `mvn clean install -DskipITs` (SUCCESS, 6710 wikantik-main
tests), frontend `npm ci --ignore-scripts`, `npm run build`, `npx vitest run` (2813 tests),
`npx eslint .` (clean). `npm audit`: 0 vulnerabilities. OSV querybatch over 374 runtime
Maven artifacts: 0 advisories.

## Applied — Maven

| Property | From | To |
|---|---|---|
| `anthropic-java.version` | 2.65.0 | 2.68.0 (`Message` now requires `diagnostics`; test fixture updated) |
| `archunit.version` | 1.5.0 | 1.5.1 |
| `commons-lang.version` | 3.20.0 | 3.21.0 |
| `google-api-services-drive.version` | v3-rev20260901-2.0.0 | v3-rev20260916-2.0.0 |
| `google-auth-library.version` | 1.52.0 | 1.54.0 |
| `lucene.version` | 10.5.1 | 10.5.2 |
| `mockito.version` | 5.23.0 | 5.24.0 |
| `owasp-html-sanitizer.version` | 20260922.1 | 20260924.2 |
| `pac4j.version` | 6.5.8 | 6.5.9 |
| `sec.guava.version` | 33.7.1-jre | 33.7.2-jre |
| `sec.httpcore5.version` | 5.4.3 | 5.4.4 |
| `selenium.version` | 4.49.0 | 4.50.0 |
| h2 (wikantik-jdbc pom) | 2.5.250 | 2.5.252 |

## Applied — frontend

@codemirror/commands 6.10.4 -> 6.11.1, @uiw/react-codemirror 4.25.11 -> 4.25.12,
@vitejs/plugin-react 6.1.1 -> 6.1.2, eslint 10.11.0 -> 10.12.0, globals 17.12.0 -> 17.13.0,
vite 8.3.0 -> 8.3.2.

## Tomcat 11.0.22 -> 11.0.26 (separate commit)

11.0.23-11.0.26 fix further CVEs (e.g. CVE-2026-55956, default-servlet security constraints
ignored method; moderate). Docker tag `tomcat:11.0.26-jdk25-temurin` exists and the Apache
archive has `apache-tomcat-11.0.26.tar.gz`. Dockerfile, `bin/deploy-local.sh` and the pom move
together; `bin/tests/test-entrypoint.sh` confirms agreement. An existing install is detected
via `server.number` and routed through `--upgrade-tomcat`.

## Not taken

- tika 3.3.2 -> 4.1.0 and junrar 7.6.1 -> 8.1.1: majors; see the Tika note above (junrar 8 is forced).
- vitest / @vitest/coverage-v8 4.1.11 -> 5.0.3, katex 0.16.47 -> 0.19.0: majors (katex also blocked by rehype-katex).
- libthrift held at 0.23; Apache parent 39 held.

---

# Dependency Sweep — 2026-10-12

Patch/minor sweep, released as 2.4.56. Scans: `versions:display-{property,dependency,plugin}-updates`
(recursive, stable-only ruleset), `npm outdated`, `npm audit`, and an OSV.dev batch over the CI-equivalent
CycloneDX SBOM (380 Maven components incl. test scope, after removing duplicates) plus the npm lockfile (438). OSV returned **0** advisories.
The query was checked against known-bad versions first: log4j-core 2.14.1 returned 7 and vite 8.0.0 returned 5.

## Applied — Maven

| Property | From | To |
|---|---|---|
| `postgresql-jdbc.version` | 42.7.13 | 42.7.14 (**security**, see below) |
| `anthropic-java.version` | 2.68.0 | 2.71.0 |
| `caffeine.version` | 3.3.0 | 3.3.1 |
| `owasp-html-sanitizer.version` | 20260924.2 | 20261011.1 (packaging only: Java 10 shim in `META-INF/versions/10`) |
| `sec.httpclient5.version` | 5.6.4 | 5.6.5 (pool leak in `ResponseEntityProxy#cleanup`, HTTP/2 body replay) |
| `selenide.version` | 7.18.2 | 7.19.0 |
| `selenium.version` | 4.50.0 | 4.51.0 (selenide 7.19.0 is built against it) |
| `plugin.spotbugs.version` / `spotbugs-annotations.version` | 4.10.4.1 / 4.10.4 | 4.10.5.0 / 4.10.5 |
| `plugin.versions.version` | 2.22.0 | 2.23.0 |

## Applied — frontend

@codemirror/language 6.12.4 -> 6.13.1 (pulls in the new `@codemirror/streamparser` 6.0.0, published by the
CodeMirror maintainer), vite 8.3.2 -> 8.3.4 (postcss 8.5.30, nanoid 3.3.20), happy-dom 20.14.5 -> 20.14.6.
Every candidate was at least four days old. `npm audit signatures`: 415/415 verified.

## OSV missed two pgjdbc CVEs, and production was not running the driver the tests used

OSV reported 42.7.13 clean, but the 42.7.14 release notes carry **CVE-2026-107314** (a `requireAuth`
value that excludes every method, or names none, was ignored in 42.7.11-42.7.13, so any method including
cleartext `password` was accepted) and **CVE-2026-107315** (42.7.4-42.7.13 padded a short value with
leftover bytes from earlier messages on the same connection). That is the second OSV false negative after
the 2026-09-22 sanitizer case. Read upstream release notes for security-relevant dependencies.

Checking where the driver ships turned up a larger gap. `wikantik-war` declares the driver `provided`,
so the jar in Tomcat's `lib/` is the one that runs. `Dockerfile`, `Dockerfile.dev` and `bin/deploy-local.sh`
all downloaded **42.7.4** from jdbc.postgresql.org, while every unit and IT suite ran on the pom's 42.7.13. So
production ran a driver no test exercised, inside CVE-2026-107315's range, and the CycloneDX/OSV gate cannot
see it because it is not a Maven dependency of any module. Fixed:

- All three now take the version from one variable (`ARG POSTGRES_JDBC_VERSION` / `JDBC_VERSION`) and fetch
  it from Maven Central, so the jar is byte-identical to the one Maven resolves for the tests.
- `bin/tests/test-entrypoint.sh` fails unless the pom, both Dockerfiles and `deploy-local.sh` agree. It
  sits next to the existing Tomcat pin check and runs in CI's shell-tests job.
- `deploy-local.sh` used to download the driver only when none was present. Because the jar survives
  `--upgrade-tomcat`, an old driver stayed forever. It now reads the installed jar's
  `Implementation-Version` and replaces a mismatch through a temp file plus rename. The temp name does not
  end in `.jar`, because Tomcat's common loader picks up every `lib/*.jar`.

## Held — @codemirror/view stays at 6.43.13

6.43.14 fails `PageEditor.realCodeMirror.test.jsx` ("Bold right after a keystroke…") deterministically with
`Calls to EditorView.update are not allowed while an update is in progress`. Bisected, with each package
reverted alone: reverting happy-dom to 20.14.5 still fails, and reverting only view to 6.43.13 passes.
Root cause: 6.43.14 changed `DOMObserver.flush()` to call `view.update([])` on *any* observed selection
change (before, only when the DOM selection differed from the state, `sameSelPos`). happy-dom dispatches
`selectionchange` **synchronously** from `Selection.collapse()`. Browsers queue it as a task, as the spec
requires. So CodeMirror setting the DOM selection inside an update re-enters the update. This is a
test-environment fidelity problem, not a production one. None of 6.43.14's fixes reach us: iOS main-range
drawing, `scrollbar-gutter` tooltip placement, and composition over a selection in a read-only editor.
Its dist also comes from a new build toolchain (`1e4` literals) that constant-folds `attrsEq`'s
ignore-key length check to `keysA.length - (0)`. Held via a version-specific Dependabot ignore, so 6.43.15+
still surfaces. Taking it means making happy-dom's `selectionchange` asynchronous in `setupTests.js`, as
its own change.

## Not taken

- tika 3.3.2 -> 4.1.0 and junrar 7.6.1 -> 8.1.2: majors (junrar 8 is forced by Tika 4; see 2026-09-22).
- vitest / @vitest/coverage-v8 4.1.11 -> 5.0.4, happy-dom 20 -> 21, katex 0.18.11 -> 0.19.0: majors.
- `commons-lang3` 3.20.0 -> 3.21.0 shown under *pluginManagement*: a dependency the Apache parent POM adds
  to apache-rat-plugin, not ours (our `commons-lang.version` is already 3.21.0). RAT is informational only.

---

# Dependency Sweep — 2026-10-17

Minor/patch sweep. Scans: `versions:display-{property,dependency,plugin}-updates` (recursive,
stable-only ruleset; every plugin already current), `npm outdated`, `npm audit` (0), and Maven Central
`maven-metadata.xml` for the pins the versions plugin cannot see (Tomcat, pgjdbc). Verified with
`mvn clean install -DskipITs` (SUCCESS, 12293 unit tests), `bin/run-tests.sh --it --parallel 4` (ALL PASSED,
5 modules; Cargo ran `tomcat-11.0.27`), and frontend `npm run lint`, `npm run build`, `npx vitest run`
(2926 tests).

## Applied — Maven

| Property | From | To |
|---|---|---|
| `mcp-sdk.version` | 2.0.1 | 2.1.0 |
| `anthropic-java.version` | 2.71.0 | 2.73.0 (`Usage` now requires `speed`; test fixture updated) |
| `tomcat.version` (+ `Dockerfile`, `bin/deploy-local.sh`) | 11.0.26 | 11.0.27 |

**mcp-sdk 2.1.0 changes server defaults; no production code change was needed.**
`HttpServletStreamableServerTransportProvider.Builder` now defaults `keepAliveInterval` and
`sessionSweepInterval` to 30 minutes (2.0.1: no keep-alive, sessions never reclaimed, so they
accumulated until restart). A session with no request in one sweep interval and no open stream is
closed; its next request gets 404 `Session not found`, which per spec makes the client re-initialize.
That is the same thing a redeploy already does. The header validator default stays `NOOP`
(`ServerHttpHeaderValidator` replaces the deprecated `ServerTransportSecurityValidator`; we use
neither). Streamable HTTP offers 2025-03-26 / 2025-06-18 / 2025-11-25 only (2024-11-05 dropped), and a
POST whose media type is not `application/json` (parameters allowed) is refused with 415.
Client side, `httpRequestCustomizer` is deprecated (it cleared earlier customizers) in favour of
`addHttpRequestCustomizer`; the two IT call sites were migrated (`-Xlint:deprecation` is on).

**anthropic-java 2.72.0 adds OpenTelemetry tracing** and a compile dependency on
`opentelemetry-api` 1.62.0. It only emits spans when a global tracer provider is registered; nothing
here registers one (no OTel agent in the `Dockerfile` or scripts), so it is a no-op. If an OTel Java
agent is ever attached, `EntityExtractorFactory`'s client will start emitting spans and sending trace
headers to the Anthropic API unless built with `.openTelemetry(false)`.

**Tomcat 11.0.27:** bug fixes only (HTTP/2 flow-control leak and upload corruption with async IO,
chunked-body corruption after a failed write, DefaultServlet byte-range truncation, CombinedRealm
concurrency). The Docker tag `tomcat:11.0.27-jdk25-temurin`, the Apache archive tarball and the
Central zip all exist.

## Applied — frontend

react / react-dom 19.3.0 -> 19.3.1, cytoscape 3.34.3 -> 3.34.4, eslint 10.12.0 -> 10.13.0,
vitest / @vitest/coverage-v8 4.1.11 -> 4.1.12 (transitive chai 6.2.2 -> 6.3.0). The candidates were
one to three days old. `npm audit signatures`: 415/415 verified.

## Not taken

- @codemirror/view 6.43.14: still held (2026-10-12); no 6.43.15 yet.
- tika 4.1.0 / junrar 8.1.2, vitest 5.0.5, happy-dom 21.0.3, katex 0.19.0: majors.
- `commons-lang3` 3.21.0 under pluginManagement: the Apache parent's RAT dependency, not ours.

## 2026-11-14 sweep

- anthropic-java removed (no code imports it since 2.5.15). Stable bumps across the board: Lucene 10.6.0, pac4j 6.6.1, mcp-sdk 2.2.0, Jackson 2.23.0/3.3.0, Bouncy Castle 1.87, nibor autolink 0.12.0, plugins.
- **Tika 3.3.2 -> 4.2.0 and junrar 7.6.1 -> 8.1.2 (supersedes the junrar hold above).** Tika 4 declares junrar 8.1.2 itself. Code changes: `tika-parsers-standard-package` is a jar-less pom artifact (`<type>pom</type>` in management and in wikantik-ingest); `Parser.parse` takes a `TikaInputStream` (`TikaSourceExtractor` wraps the source).
- google-auth-library held at 1.57.0: 1.58.0 needs `api-common` 2.74.0, not yet on Central.
- Frontend: minor bumps, vitest 5.0.5, KaTeX 0.19.1, Mermaid 12.2.0 (versions at least two weeks old). **`@codemirror/view` stays pinned at 6.43.13:** 6.43.15 intermittently lands ArrowDown from a wrapped line one character short in a real browser (`LivePreviewKeyboardIT`, 2 of 3 collab runs failed; 0 of 3 on 6.43.13).

## 2026-11-21 sweep (main after 2.7.6, released as 2.7.7)

Stable versions only (Maven: versions-plugin with a rules file dropping alpha/beta/RC/M; frontend: versions at
least two weeks old, before 2026-11-07).

- **Maven:** Micrometer 1.17.2 -> 1.18.0, httpcore5 5.4.4 -> 5.5, Selenium 4.52.0 -> 4.53.0, Selenide 7.19.1 ->
  7.19.2, versions-maven-plugin 2.25.2, sonar-maven-plugin 5.9.0.7382. **google-auth-library 1.57.0 -> 1.58.0**:
  the hold is lifted, `api-common` 2.74.0 is on Central now.
- **Tomcat 11.0.27 -> 11.0.29** (11.0.28 was never published as a Docker tag): `Dockerfile`, `tomcat.version`
  (the IT Cargo container) and `bin/deploy-local.sh` move together. An existing local `tomcat/` stays on its
  version until `deploy-local.sh --upgrade-tomcat`.
- **Node 20 -> 24** for the Docker build stage and the release workflow, and 22 -> 24 for the CI gates: Node 20
  reached end of life in 2026-04; 24 is the active LTS and what the dev box runs every test on.
- **Frontend:** Mermaid 12.2.0 -> 12.3.0 (still exact-pinned; the default `secure` key list is unchanged, so
  `mermaidRenderer.js`'s `SECURE_KEYS` stays valid; it brings elkjs 0.12 and DOMPurify 3.4.17), Vite 8.3.6,
  Vitest / coverage-v8 5.1.0, @vitejs/plugin-react 6.2.1, globals 17.14.0, turndown 7.2.5. The built bundle still
  carries the `__WIKANTIK_BASE__` wrapper and the build-version stamp.
- **Verification:** `bin/run-tests.sh --all` green (unit, PMD, npm audit, eslint, vitest 7034, all IT modules incl.
  collab, SSO and the SCIM full-loop); OSV over the CycloneDX BOM + lockfile: 0 of 927 packages vulnerable
  (positive controls hit); the image built and booted fresh on the test overlay (all 83 migrations from empty,
  0 ERROR lines, `smoke-wiki.sh` OK); `bin/tests/test-{container,entrypoint,remote,embeddings}.sh` pass.

## Not taken (2026-11-21)

- `@codemirror/view` 6.43.15: still held at 6.43.13 (the real-browser ArrowDown regression).
- `@testing-library/jest-dom` 8.0.0 (major, two days old); cytoscape 3.35.0, eslint 10.15.0, react-router-dom
  7.18.6, vite 8.3.8, vitest 5.1.1, @vitejs/plugin-react 6.3.0: under two weeks old.
- `commons-lang3` 3.22.0 under pluginManagement: the Apache parent's RAT dependency, not ours (ours is already 3.22.0).
- libthrift (held at 0.23.0, jena-arq) and Bouncy Castle: unchanged holds.

## 2026-11-24 sweep (pre-release, 2.8.5)

Three days after the last sweep, so almost everything newer is under the 14-day supply-chain floor
(cutoff 2026-11-10). Scans: `versions:display-{dependency,plugin,property}-updates` (stable-only rules),
`npm outdated`, `npm audit` (0 vulnerabilities); release dates from Maven Central `Last-Modified` and `npm view time`.

- **Applied (Maven):** `exec-maven-plugin` 3.6.4 -> 3.7.0 (`wikantik-war/pom.xml`, released 2026-11-09).
- **Applied (frontend):** `@vitejs/plugin-react` 6.2.1 -> 6.3.0 (2026-11-09; installed alone, no runtime dep moved).
- **Verification:** `mvn clean install -T 1C -DskipITs` (full, then resumed from wikantik-http after the fix below; BUILD SUCCESS),
  `npx vitest run` 7471 passed, `npx eslint src` 0 errors, `npm run build` OK. IT gate left to the release run.
- **Unrelated fix found by the build:** `ConfigSurfaceDriftTest` failed with `DEFAULT_MISMATCH` on
  `wikantik.analytics.script.name` (ini `script.js`, servlet literal `""`). `AnalyticsProxyServlet.scriptName` now reads
  with default `script.js` (behaviour unchanged: blank still means `script.js`).

### Not taken (2026-11-24)

- Under 14 days old: jena 6.3.0 (11-17), postgresql 42.7.15 (11-23), selenium 4.54.0 (11-23), versions-maven-plugin 2.25.3 (11-22),
  vite 8.3.8 (11-11, 13.8 days), cytoscape 3.35.0 (11-10, 13.6 days), eslint 10.15.0 (11-13), vitest / coverage-v8 5.1.1 (11-18),
  eslint-plugin-testing-library 7.16.3, react-router-dom 7.18.7 and @uiw/react-codemirror 4.25.13 (published today).
  pgjdbc 42.7.15: release notes not checked for security content; OSV not consulted for it. Revisit next sweep.
- `@codemirror/view` 6.43.15: still held at 6.43.13. `@testing-library/jest-dom` 8.0.0: major.
- `commons-lang3` 3.22.0 under pluginManagement: Apache parent's RAT dependency, not ours.
- libthrift (0.23.0, jena-arq) and Bouncy Castle (1.87 shared property): unchanged holds. Jena 6.3.0 would need the libthrift check anyway.

---

# Security and Patch Sweep — 2026-12-09 (main after 2.9.7)

Rule for this sweep (owner, 2026-12-09): upgrade only for a security fix in something we ship or build with, or for a
patch release carrying defect repairs. No feature minors or majors. Frontend versions at least 2 weeks old.

Scans: `versions:display-{dependency,plugin,property}-updates` (recursive, `build-support/versions-stable-rules.xml`);
CycloneDX aggregate BOM, then OSV querybatch over 388 Maven components (positive control log4j-core 2.14.1: 8 hits;
result 0); `npm audit` and OSV over 543 lockfile entries (control vite 8.0.0: 10 hits; result 0); Trivy (container)
HIGH/CRITICAL on the runtime and compose images; jakemon's `vuln_*` series for docker1. **OSV did not yet index
pgjdbc 42.7.15's advisories or Tomcat's CVE-2026-133325**: both were found by reading release notes.

## Applied

| What | From | To | Class | Why |
|---|---|---|---|---|
| PostgreSQL JDBC (`postgresql-jdbc.version`, `Dockerfile`, `Dockerfile.dev`, `bin/deploy-local.sh`) | 42.7.14 | 42.7.15 | security | "fixes multiple security vulnerabilities", all versions through 42.7.14: JDBC-escape and dollar-quote parsing that let quoted text run as SQL (CVE-2026-134841, GHSA-4743-5rfh-f7mp), backslash handling with `standard_conforming_strings` off, `search_path` hijack in metadata queries, `ssl` silently falling back to `sslmode=prefer`, and more. Behaviour change: an `ssl` value other than true/false/empty with no `sslmode` now fails with 08001 (none of our configs set `ssl`). |
| Tomcat (`tomcat.version`, `Dockerfile` base, `bin/deploy-local.sh`) | 11.0.29 | 11.0.30 | security + patch | CVE-2026-133325 (Critical, cluster TLS-PSK on TLS 1.3 does not validate the peer; we run no Cluster, so not exposed) plus hardening: Basic/Digest `Authorization` parsing, `RequestFilterValve`, rewrite-valve loop limit, HTTP/2 cleanup, forbidden headers as trailers. Released 2026-12-08 (Central and the Docker tag); young, so watch the first deploy. |
| Backup sidecar `postgres:18.7-alpine` digest (`docker-compose.prod.yml`, `docker-compose.cloud.yml`) | `sha256:0115267a…` | `sha256:4239b4ee…` | security | Same tag rebuilt 2026-12-08: Trivy HIGH drops from 14 OS findings to 0 (busybox CVE-2026-140044, openssl CVE-2026-107494/-124709, libxml2 CVE-2026-11979 and CVE-2026-86138…-86144). The 26 `gosu` Go-stdlib findings (incl. CRIT CVE-2025-68121) are upstream's and no 18.x tag fixes them. |
| Test pgvector image (`pgvector.image`, `PostgresTestDb`, `bin/backup/verify-restore.sh`) | `pgvector/pgvector:pg18` (floating) | `pgvector/pgvector:0.8.7-pg18` | defect | The floating `pg18` tag moved to pgvector **1.0.0** on 2026-12-08 while prod runs the pinned 0.8.7: unit tests, ITs and the restore drill would have tested a different extension than production. `bin/docker-cleanup.sh` (and its test) now read the PG major from `-pg18` as well as `:pg18`. |
| `@codemirror/commands` | 6.11.1 | 6.11.2 | patch | `canUndoSelection`/`canRedoSelection` returned wrong values |
| `@codemirror/search` | 6.7.2 | 6.7.3 | patch | by-word search matched past the range end; `RegExpCursor` missed results with a filter |
| `@lezer/markdown` | 1.8.1 | 1.8.2 | patch | link refs of 999 chars, over-eager block reuse, missing quote marks, nested-list incremental reparse |
| `react-router-dom` (+ `react-router`) | 7.18.5 | 7.18.7 | patch / hardening | stricter path generation and URL validation in `href()`, `generatePath()`, links, forms, redirects; HEAD handling; bounded optional-route combinations in `matchPath` |
| `vite` (dev, builds the shipped bundle) | 8.3.6 | 8.3.8 | patch | Rolldown 1.2.18; CSS entrypoint and inline-worker fixes |
| `vitest`, `@vitest/coverage-v8` (dev) | 5.1.0 | 5.1.2 | patch | mocker, snapshot retry, coverage duplicate metrics, global-setup errors |
| `eslint-plugin-testing-library` (dev) | 7.16.2 | 7.16.3 | patch | type declaration emit with ESLint 10 |

## Deferred (next sweep)

- Lucene 10.6.1 (patch: MMapDirectory arena grouping, SpanQuery NPE, DocValues overflow) and jakarta.xml.bind-api
  4.0.6 (parser input handling, NPE): both released 2026-12-07/08, under a week old, no CVE.
- google-api-client 2.9.3 (endpoint regex fixes; low value), `@lezer/markdown` 1.8.3 and `@codemirror/lang-markdown`
  6.5.3 (under 2 weeks old; 1.8.3 fixes an exponential table regex).
- Caddy: 2.11.9 is the newest 2.11 and the pin equals the registry digest; Trivy shows 9 HIGH (7 alpine, go-jose
  CVE-2026-116587 with no fix, x/net CVE-2026-78661). Re-check for 2.11.10 or a rebuild.
- pgvector 0.8.7-pg18 (prod DB): 3 CRIT + 98 HIGH in its Debian 12 base, none with a Debian fix; 1.0.0 is a new major.

## Skipped by the rule

Feature minors: Jena 6.3.0 (also moves libthrift to 0.25.0, untested with TDB2), Tika 4.3.0 (breaking: JSON output,
XML-limit failures, multi-volume RAR), pac4j 6.7.0, mockito 5.25.0 (drops Objenesis), selenium 4.54.0/selenide
7.19.3, exec/build-helper/versions/properties plugins, eslint 10.15.0, cytoscape 3.34.5 (no notes),
@uiw/react-codemirror 4.25.13 (README only). GitHub Actions: only majors available for checkout/setup-java/setup-node.

## Verification

`bin/run-tests.sh --all`, `bin/tests/test-entrypoint.sh` (Tomcat and JDBC pins agree), `test-compose-bluegreen.sh`,
`test-backup.sh`, `test-dr-restore.sh`, `test-docker-cleanup.sh`; `npm audit` 0. Not deployed: for the owner's review.

## Jena 6.3.0 — 2026-12-10

- `jena.version` 6.2.0 -> 6.3.0 (root pom). Resolved in wikantik-ontology: jena-arq/-tdb2 6.3.0, libthrift 0.24.0 -> 0.25.0
  (transitive via jena-arq; before: jena 6.2.0 + libthrift 0.24.0).
- Correction to the earlier "libthrift held at 0.23.0" notes above: no pom pins libthrift. 0.24.0 ran with Jena 6.2.0
  (including production), and 0.25.0 now runs with Jena 6.3.0.
- Tests (reactor, no install): wikantik-ontology full unit suite (100 tests, incl. `Tdb2SmokeTest`, `SparqlQueryGuardTest`)
  and `SparqlQueryToolTest` (20, wikantik-knowledge): all green, no "forced abort" in the log. Our `org.apache.jena`
  imports (query, rdf.model, riot, tdb2, dboe Location, sparql.syntax/expr) all compile unchanged.

## pac4j 6.7.1 and @tanstack/react-query 5.108.7 — 2026-12-10

Both taken under 14 days old: the owner waived the two-week rule for stage 2 of the library pass on 2026-12-10 ("In this
case, I want to take them now, and get this work done."). Supersedes the earlier "skipped: pac4j 6.7.0" note.

- `pac4j.version` 6.6.1 -> 6.7.1 (root pom). pac4j publishes no GitHub release notes for 6.7.x; read from the commit log
  between `pac4j-parent-6.6.1` and `pac4j-parent-6.7.1`. Relevant to us: none of it changes an API we call. 6.7.0 adds a
  DPoP client (pac4j-oidc, new, unused by us), moves oauth2-oidc-sdk 11.38.2 -> 11.39 (nimbus-jose-jwt 10.10 -> 10.11),
  and bumps Jackson 2.23.0, Bouncy Castle 1.87, httpcore5 5.5 (all equal to our pins). 6.7.1 fixes a race in the
  Azure AD ID-token and logout-token validators (multi-tenant issuers; we do not use `AzureAd*`) and renews an expired
  CSRF token when token rotation is disabled (pac4j `CsrfAuthorizer`/matcher; we do not use it).
- Resolved tree: only changes are pac4j-* 6.7.1, oauth2-oidc-sdk 11.39, nimbus-jose-jwt 10.11. Jackson 2.23.0, Guava 33.8.0,
  Bouncy Castle 1.87, httpclient5 5.6.5, httpcore5(-h2) 5.5, opensaml 5.2.3 unchanged. No `sec.*` pin lowers anything;
  no pin moved. No new transitive dependency.
- Tests: wikantik-main SSO unit tests (151, `SSO*Test`/`*Saml*`/`*Oidc*`) green. The `sso` IT module and the Authentik
  `scim-fullloop` suite run in the release gate.
- `@tanstack/react-query` 5.108.7 (published 2026-12-08): new dependency of wikantik-frontend for the admin-resource
  hooks (design: library-leverage-pass stage 2).

## PostgreSQL 19.0 — 2026-12-10

PostgreSQL 19.0 was published 2026-11-19, so it passes the two-week rule. Spec: `docs/superpowers/specs/2026-12-10-postgresql-19-upgrade-evaluation.md`; procedure: WikantikOperations 1.18.

- `db` image `pgvector/pgvector:0.8.7-pg18` -> `pgvector/pgvector:0.8.7-pg19` (digest-pinned, Debian 12). pgvector is held at 0.8.7: 1.0.0 is a new major and is not taken here.
- Backup sidecar `postgres:18.7-alpine` -> `postgres:19.0-alpine` (`docker-compose.prod.yml`, `docker-compose.cloud.yml`). Test image (`pgvector.image`, `PostgresTestDb`, `bin/backup/verify-restore.sh`) -> `0.8.7-pg19`.
- A major change cannot reuse the old data volume: the volume key is now `pgdata19`, and production moves with `bin/remote.sh pg-upgrade` (dump and restore, old volume kept for rollback).

## pac4j replaced by Spring Security 7.2.1 — 2026-12-23

- `pac4j-core`, `pac4j-jakartaee`, `pac4j-oidc` and `pac4j-saml` 6.7.1 are gone. New: `spring-security-oauth2-client` and `-oauth2-jose` (compile),
  `spring-security-saml2-service-provider` (optional, as pac4j-saml was), all through `spring-security-bom` 7.2.1, the version Spring Boot 4.2.1 names.
- `nimbus-jose-jwt` 10.11 and `oauth2-oidc-sdk` 11.39 are pinned in the root pom now. pac4j brought them; Spring Security names older ones.
- OpenSAML stays at 5.2.3. It is not on Maven Central; `wikantik-main` and the sso IT module name the Shibboleth repository themselves, which
  pac4j's pom did before.

## CVE pass over libraries and containers — 2026-12-25

Scanned with Grype 0.124.0 (images), OSV.dev (386 Maven and all npm packages) and `npm audit`. OSV and npm reported **nothing**; every library
finding below came from the projects' own advisories (`gh api repos/<owner>/<repo>/security-advisories`) or release notes, days ahead of OSV. Check
those on each pass. All were taken under 14 days old because they fix published vulnerabilities.

| Library | From | To | Why | Reachable here |
|---|---|---|---|---|
| owasp-java-html-sanitizer | 20261110.1 | 20261223.1 | GHSA-3473-5gxv-83qc | yes, by an editor (`WikantikHtmlSanitizerTest`) |
| rome | 2.1.0 | 2.1.2 | GHSA-6jcg-859m-wrqf, GHSA-96wx-979f-754j, GHSA-7cmw-86c8-37jg | the first, by a feed a connector reads (`FeedParserTest`); not the critical XXE, which is in `Atom10Parser.parseEntry` |
| dd-plist (Tika) | 1.30 | 1.32.0, pinned | GHSA-2w5w-r4rc-9c47, GHSA-39xg-4gf5-2xjc | yes, by a file given to ingest: Tika goes by the bytes, not the declared type (`TikaSourceExtractorTest`) |
| tika | 4.2.0 | 4.3.0 | CVE-2026-149058 | only where Tesseract is installed; the image has none |
| jackson 2 / 3 | 2.23.0 / 3.3.0 | 2.23.1 / 3.3.1 | CVE-2026-142546, -142547, -142548, -150521 | not analysed |

Containers: the Dockerfiles run `apt-get upgrade` and drop `pebble`. The backup sidecar takes the 2026-12-17 build of `postgres:19.0-alpine`.

Open, with nothing to move to yet:
- PlantUML GHSA-qvxr-98g9-329w (`!include` past the ALLOWLIST and INTERNET profiles): fixed in 1.2026.11, but `plantuml-mit` stops at 1.2026.10. We force
  SANDBOX, which the advisory does not name.
- `caddy:2.11.9-alpine` is the newest build of the newest release. Its High findings in busybox, OpenSSL, zlib and curl are packages the static `caddy`
  binary does not use; those in the Go 1.27.3 it was built with need a new build from the project.
- `pgvector/pgvector:0.8.7-pg19` (Debian 12) is the newest build of that version, and 1.0.0 on Debian 12 scans the same. Staying on Debian 12 is
  deliberate (collation). 29 High findings have a Debian fix that only a rebuild of the image picks up.
