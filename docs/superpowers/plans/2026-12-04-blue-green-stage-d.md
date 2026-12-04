# Blue/green stage D (cutover) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship the opt-in two-container topology (proxy, blue/green compose overlay, release/rollback/topology scripts, monitoring) dark, with production left on one container.

**Architecture:** A Caddy proxy routes to whichever slot answers `/api/health/ready` 200. `bin/bluegreen.sh` runs on the deployment host and owns every topology change; `bin/remote.sh` and `bin/container.sh` dispatch to it when the host's `.topology` file says `bluegreen`. Small app changes close stage C gaps (hung active, reboot race, restarted-slot catch-up, two metrics, audit, drain wait, tools filter order). jakemon gets a per-container scrape and HA alert rules.

**Tech Stack:** Java 25 / JUnit 5 (wikantik-main, -rest, -observability, -tools), bash + docker compose, Caddy 2, Grafana Alloy, Prometheus rules + promtool.

**Spec:** `docs/superpowers/specs/2026-12-04-blue-green-stage-d-design.md` (read it; it is the authority). Earlier: `docs/superpowers/specs/2026-12-03-blue-green-stage-c-design.md`.

## Global Constraints

- Single topology must not change in any observable way: same compose services, containers, ports, script output (`deploy`, `rollback`, `status`, `logs`). Single-mode app behaviour unchanged (all new app behaviour is lease mode only).
- Never two writers. Any container that must stay down is removed (`docker compose rm -s -f <svc>`), never left stopped (`restart: always` resurrects stopped containers on a daemon restart).
- Lease support: label `com.wikantik.ha.lease-supported=true`, or `org.opencontainers.image.version` a release `X.Y.Z` ≥ `2.8.17`. Anything else is refused before a slot starts.
- A healthy standby = `/api/health` 200 AND `/api/health/ready` 503 whose JSON `role` is `standby`.
- Slot names `wikantik-blue` / `wikantik-green`; image tags `wikantik:blue` / `wikantik:green`; proxy service `proxy`; marker file `.topology` (content `bluegreen`; absent = single).
- Slot lease settings via `JAVA_OPTS: "-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=<blue|green>"` (never `CATALINA_OPTS`, which the image sets).
- TDD: every behaviour change starts with a test that fails for the right reason.
- Never swallow exceptions: log at least `LOG.warn` with context.
- No new PMD baseline entries; coverage floors never above 0.90.
- Database access only through `com.wikantik.jdbc.Jdbc` (no new SQL in this stage except `bin/bluegreen.sh`'s psql calls).
- `bin/tests/test-*.sh` suites never start a container (CI runs them with `docker compose config` only); real containers only in `bin/e2e/`.
- Implementers do NOT commit (parallel lanes share one working tree); the controller commits after review. Stage files by name only.
- Never read `.env`, `.env.prod`, `test.properties`; never print secrets.

## Review Focus

1. A daemon restart (host reboot) in the middle of or after any `bluegreen.sh` command must not resurrect a container that would write without the lease or steal port 8080 — `test-bluegreen.sh` asserts every "stays down" container is removed (Task 5).
2. A `deploy` in single topology after this change must run exactly the commands it ran before — `test-remote.sh` diffs the dry-run command trace for single topology against today's (Task 6).
3. An operator running `bin/container.sh -e prod up -d` in blue/green after editing `.env` must not recreate both slots at once — `test-container.sh` asserts `--no-recreate` (Task 6).
4. A restore of an old database dump in blue/green (row with `hold=true` or a stale holder) must not leave the wiki without an active container — `test-remote.sh` asserts `reset-lease` runs between restore and `up` (Task 6).
5. A slot restarted after minutes down must not serve stale search for pages changed or deleted meanwhile — the two-node IT case in Task 2.

---

### Task 1: Role machine — hung active, reboot preference, hold and promotion metrics (spec D3.1–D3.3)

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/ha/RoleMachine.java`, `wikantik-main/src/main/java/com/wikantik/ha/HaMetrics.java`
- Test: `wikantik-main/src/test/java/com/wikantik/ha/RoleMachineTest.java`, `wikantik-main/src/test/java/com/wikantik/ha/HaMetricsTest.java` (use the existing `FakeClock`, `FakeLeaseStore`)

**Interfaces:**
- Produces on `RoleMachine`: `public boolean lastSeenHold()`; `public long promotions( TakeoverKind kind )`; package constant `static final Duration YOUNG = Duration.ofMinutes( 5 )`.
- Produces metric names in `HaMetrics`: `HOLD = "wikantik_ha_hold"` (gauge, `lastSeenHold() ? 1 : 0`), `PROMOTIONS = "wikantik_ha_promotions_total"` (FunctionCounter per `kind` tag `planned`/`unplanned` from `TakeoverKind.column()`, reading `promotions(kind)`). Registered only in lease mode, like the existing four.

- [ ] **Step 1: Write failing tests in `RoleMachineTest`:**
  - `hungActivePastDeadlineFindsLeaseTakenAndExits`: active; probe fails; advance past deadline; store row now names another holder (or a higher epoch) → after `activeTick()` role is `EXITING`, listener `leaseLost()` called once, `HaEvents.leaseLost` emitted.
  - `hungActiveStillHoldingDoesNothing`: same but row unchanged → role stays ACTIVE, no listener call.
  - `hungActiveReadFailureDoesNothing`: `read()` throws `SQLException` → role unchanged, no exit.
  - `failedProbeBeforeDeadlineDoesNotReadTheRow`: probe fails before deadline → `FakeLeaseStore` read count unchanged.
  - `youngStandbyWithDifferentVersionWaitsOneMoreLease`: machine constructed now (version `2.8.18`), row expired with `holderVersion` `2.8.17`, window filled (one lease period) → no acquire; after a second lease period → acquires.
  - `youngStandbySameVersionTakesAtOnce`, `oldStandbyDifferentVersionTakesAtOnce` (clock advanced past `YOUNG` before the row expires), `missingHolderVersionTakesAtOnce`, `releasedRowIsTakenAtOnceEvenWhenYoungAndDifferent`.
  - `lastSeenHoldFollowsStandbyReads` (hold true then false across polls), `promotionsCountByKind`.
  - In `HaMetricsTest`: both new meters exist in lease mode with the right values; none in single mode.
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest='RoleMachineTest,HaMetricsTest' -q` — new tests FAIL (missing methods / wrong behaviour).
- [ ] **Step 3: Implement.** Hung check: in `activeTick`, on a failed probe call `checkDeadline()` and then, only if the deadline has passed, `store.read()`; if `!holder.equals(row.holder()) || row.epoch() != epoch` → `loseLease( held )`; `SQLException` → `LOG.warn` and return. Record `startedNanos = clock.nanoTime()` in the constructor. In `standbyTick`, set `lastSeenHold = row.hold()` after every successful read. In the expired-window path (not the released/epoch-0 path), when `clock.nanoTime() - startedNanos < YOUNG` and `row.holderVersion() != null && !row.holderVersion().equals( version )`, require the window to have held still for two lease periods instead of one. Count promotions in `tryAcquire`'s `Acquired` branch (an `EnumMap`/two `AtomicLong`s). Update the class Javadoc pseudo-code to match.
- [ ] **Step 4: Run** the same command — PASS; then `mvn test -pl wikantik-main -Dtest='com.wikantik.ha.*Test' -q` — PASS.

### Task 2: Restarted slot catches up from a saved page listing (spec D3.7)

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/ha/PageListingSnapshot.java`, `StandbyCatchUp.java`, the code that builds `StandbyCatchUp` (`StandbyCatchUp.of`, `CachingProvider.bootListing()` wiring), `Drain.java` and the engine-shutdown path that retires the runtime (save on clean stop).
- Test: `PageListingSnapshotTest.java`, `StandbyCatchUpTest.java`, `StandbyBootListingTest.java`; IT `wikantik-it-tests/wikantik-it-test-ha/src/test/java/com/wikantik/its/ha/LeaseFailoverIT.java` (+ `TwoNodeHarness` if a helper is needed).

**Interfaces:**
- Produces on `PageListingSnapshot`: `public void save( Path file ) throws IOException` (atomic write: temp file + move, JSON via the Gson the module already uses) and `public static Optional< PageListingSnapshot > load( Path file )` (missing → empty; unreadable/corrupt → `LOG.warn`, empty).
- File location: `<wikantik.workDir>/ha/page-listing.json` — one static helper `PageListingSnapshot.savedFile( Path workDir )`.
- Consumes from Task 1: nothing.

- [ ] **Step 1: Write failing tests:**
  - `PageListingSnapshotTest.saveThenLoadRoundTrips`, `loadMissingIsEmpty`, `loadCorruptIsEmptyAndWarns`.
  - `StandbyCatchUpTest.firstRunDiffsAgainstSavedListing`: saved listing has A(v1), B(v1), C(v1); store now has A(v2), B(v1), D(v1) → first run re-processes A (changed), D (added), and deletes C, through the same collaborators an ordinary run uses (including the ontology queue).
  - `StandbyCatchUpTest.successfulPagePassSavesTheListing`, `failedPagePassSavesNothing`.
  - `DrainTest.cleanStepDownSavesTheListingAfterWritesStop` and a test that single mode neither reads nor writes the file (wherever the save/load is wired).
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest='PageListingSnapshotTest,StandbyCatchUpTest,StandbyBootListingTest,DrainTest' -q` — FAIL.
- [ ] **Step 3: Implement** per spec D3.7: lease mode only; baseline = saved listing if present else the boot listing; save after each catch-up whose page pass succeeded (the newer snapshot it diffed to) and on a clean shutdown/step-down of an active container after writes stopped. A crash simply leaves an older file.
- [ ] **Step 4: Run** the Step 2 command — PASS.
- [ ] **Step 5: Add the IT case** `aRestartedStandbyCatchesUpOnPagesChangedWhileItWasDown` in `LeaseFailoverIT`: both nodes up; stop the standby (SIGTERM, wait for exit); on the active, save a new version of page P with a unique word and delete page Q; start the standby again; step the active down (so the restarted node promotes); search on it finds P by the new word and does not list Q.
- [ ] **Step 6: Run** `bin/run-tests.sh --module ha` — the new case and the six existing ones PASS.

### Task 3: Admin audit, drain wait, tools filter order (spec D3.4–D3.6)

**Files:**
- Modify: `wikantik-rest/src/main/java/com/wikantik/rest/AdminHaResource.java`; `wikantik-main/src/main/java/com/wikantik/ha/Drain.java`; `wikantik-observability/src/main/java/com/wikantik/observability/HaDrainServlet.java`; `wikantik-tools/src/main/java/com/wikantik/tools/ToolsServerInitializer.java`
- Test: the `AdminHaResource` test class (find it under `wikantik-rest/src/test`), `DrainTest`, `HaDrainServletTest` (create if absent), `ToolsServerInitializerTest`

**Interfaces:**
- Produces on `Drain`: `public boolean awaitFinished( Duration max ) throws InterruptedException` (true when the drain in progress finished within `max`; true at once when none started).
- Audit event types (strings): `ha.step_down`, `ha.hold_set`, `ha.hold_cleared`; target type `ha`, target id `lease`; label carries the outcome (e.g. `drained`, `hold_set`, `not_active`).

- [ ] **Step 1: Write failing tests:** each `/admin/ha` action records exactly one admin audit entry with its outcome (the refused ones too); `HaDrainServlet` with a drain in progress (`ALREADY_DRAINING`) answers only after `awaitFinished` returns, and answers with `"drained":false,"reason":"timeout"` after the bound (inject a short bound in the test; production bound `Duration.ofSeconds( 20 )`); `ToolsServerInitializerTest` asserts the filter mapping is registered with `isMatchAfter=true`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-main,wikantik-observability,wikantik-rest,wikantik-tools -am -Dtest='DrainTest,HaDrainServletTest,AdminHa*Test,ToolsServerInitializerTest' -Dsurefire.failIfNoSpecifiedTests=false -q` — FAIL.
- [ ] **Step 3: Implement** using `RestAuditSupport.recordAdminAudit( engine, eventType, actorLogin, "ha", "lease", label )`; `Drain` keeps a `CountDownLatch` released when `stepDown` finishes (every exit path); the servlet waits on it; the tools filter registers with `true` like `McpEndpointBootstrapper`.
- [ ] **Step 4: Run** the Step 2 command — PASS. Then `bin/run-tests.sh --module rest` is NOT required here; the final gate runs `ToolsServerAccessIT`.

### Task 4: Image label, compose overlay, proxy config, compose drift test (spec D1, D2, D3.8)

**Files:**
- Modify: `Dockerfile` (add `LABEL com.wikantik.ha.lease-supported="true"`), `bin/prune-releases.sh` (never remove images tagged `wikantik:blue` or `wikantik:green`)
- Create: `docker-compose.bluegreen.yml`, `docker/proxy/Caddyfile`, `bin/tests/test-compose-bluegreen.sh`
- Test: `bin/tests/test-compose-bluegreen.sh`, `bin/tests/test-prune-releases.sh`

**Interfaces:**
- Produces: services `proxy`, `wikantik-blue`, `wikantik-green`; `wikantik` gets `profiles: ["single"]` in the overlay; volumes `wikantik-{work,logs,profiling}-{blue,green}`; proxy image `caddy:<current 2.x>-alpine@sha256:<digest>` (resolve with `docker pull` + `docker inspect --format '{{index .RepoDigests 0}}'`, pin both like the db image, with a comment on how to update).
- Caddyfile content exactly as spec D2 (global `admin off`, `auto_https off`, `servers { trusted_proxies static private_ranges }`; `:8080` → `reverse_proxy wikantik-blue:8080 wikantik-green:8080` with `lb_policy first`, `health_uri /api/health/ready`, `health_interval 2s`, `health_timeout 2s`, `health_status 200`, `lb_try_duration 30s`, `lb_try_interval 250ms`, `flush_interval -1`).

- [ ] **Step 1: Write `test-compose-bluegreen.sh`** (pattern: `bin/tests/test-remote.sh`'s hermetic `--project-directory` scratch `.env`; `docker compose config --format json` + `jq`): (a) each slot's resolved service equals prod `wikantik`'s after deleting the allowed keys (`image`, `build`, `ports`, `expose`, `profiles`, `volumes` entries for work/logs/profiling, `environment.JAVA_OPTS`, `environment.WIKANTIK_MIGRATIONS`); (b) slot `JAVA_OPTS` exactly `-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=blue` / `green`; (c) only `proxy` publishes a host port, `8080` by default and `${WIKANTIK_HOST_PORT}` when set; (d) `wikantik` has `profiles: [single]` with the overlay, and base+prod alone has no `proxy`/slots and `wikantik` publishes 8080; (e) the proxy image is pinned by digest; (f) the `Dockerfile` carries the lease label; (g) the Caddyfile contains each directive above. `test-prune-releases.sh` gains: images tagged `wikantik:blue`/`wikantik:green` survive pruning.
- [ ] **Step 2: Run** `bash bin/tests/test-compose-bluegreen.sh; bash bin/tests/test-prune-releases.sh` — FAIL.
- [ ] **Step 3: Write** the overlay, Caddyfile, label and prune change.
- [ ] **Step 4: Run** both suites — PASS; and `bash bin/tests/test-remote.sh; bash bin/tests/test-container.sh` — still PASS.

### Task 5: `bin/bluegreen.sh` (spec D4)

**Files:**
- Create: `bin/bluegreen.sh`, `bin/tests/test-bluegreen.sh`, stub helpers under `bin/tests/bluegreen-stubs/` (a fake `docker` on `PATH` that logs every call to a file and answers from a scripted state directory: container states, readiness code/role per slot, lease row columns, image labels)

**Interfaces:**
- Consumes from Task 4: service, tag, volume names; the overlay file name.
- Produces CLI: `bin/bluegreen.sh [--project-dir DIR] status [--json] | active | spare | enable | disable | release IMAGE | rollback | reset-lease`. Env: `HEALTH_TIMEOUT` (default 300), `READY_TIMEOUT` (default 60), `COMPOSE_PROJECT_NAME` honoured (compose's own). Exit 0 / 1 / 2. Compose files: `-f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml` from the project dir. Lease SQL through `docker compose exec -T db psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At` (variables from the project `.env`, never echoed). `status --json` keys: `topology`, `slots.{blue,green}.{state,version,health,role}`, `lease.{holder,epoch,released,hold,holder_version,expires}`, `proxy.state`.

- [ ] **Step 1: Write `test-bluegreen.sh`** cases (each asserts the ordered docker call log and the exit code):
  - `enable` happy path: hold set → tag running image as blue+green → up blue → wait healthy standby → stop+rm `wikantik` → up proxy → clear hold (`hold=false`, `last_unplanned_takeover=NULL` when it was set) → blue ready → up green → `.topology` written.
  - `enable` refusals/failures: running image without lease support → nothing started; blue never healthy → blue removed, hold cleared, `wikantik` untouched; blue never ready → blue+proxy removed, `wikantik` recreated, hold cleared.
  - `disable`: hold → rm spare → stop+rm active → rm proxy → `docker volume rm <project>_wikantik-work` → tag active image `wikantik:latest` → up `wikantik` → health → hold cleared → `.topology` removed; failure path restores proxy + old active.
  - `release`: refusals (hold set; no active; image without lease support); happy path order per spec D4 steps 1–7; spare never healthy → tag restored, spare recreated with old image, active never stopped; new slot never ready → old active started again, exit 1 naming the active slot; old active fails to come back as standby → exit 0 with a WARN line.
  - `rollback`: refusals (hold; spare not a healthy standby); happy path: stop+rm active → spare ready → retag removed slot to the new active's image → up it → standby.
  - A slot answering ready 200 beside the active → removed, exit 1.
  - `reset-lease` SQL; `active`/`spare` output; `status --json` shape.
  - Lease-support check: label true accepted; version `2.8.17` and `2.9.0` accepted; `2.8.16`, `26.04`, missing, `2.8.18-SNAPSHOT` without the label refused.
- [ ] **Step 2: Run** `bash bin/tests/test-bluegreen.sh` — FAIL (script missing).
- [ ] **Step 3: Implement `bin/bluegreen.sh`** (`set -euo pipefail`, `--help` from the header comment like `bin/remote.sh`, one line per step, a WARN never hides a failure).
- [ ] **Step 4: Run** `bash bin/tests/test-bluegreen.sh` — PASS; `shellcheck bin/bluegreen.sh` if installed — clean.

### Task 6: `remote.sh` / `container.sh` dispatch (spec D5)

**Files:**
- Modify: `bin/remote.sh`, `bin/container.sh`
- Test: `bin/tests/test-remote.sh`, `bin/tests/test-container.sh`

**Interfaces:**
- Consumes from Task 5: the `bluegreen.sh` CLI.
- Produces: `remote.sh topology [single|bluegreen]`; deploy/rollback/status/restore dispatch; rsync of `bin/container.sh bin/bluegreen.sh docker-compose.bluegreen.yml docker/proxy/Caddyfile` on deploy, rollback and topology; `container.sh -e prod` reading `.topology`.

- [ ] **Step 1: Write failing tests:** single topology: the dry-run trace of `deploy`, `rollback`, `status` is unchanged except the added rsync lines (capture today's trace first and assert against it); blue/green (fake remote `.topology`): deploy calls `bin/bluegreen.sh release wikantik:latest` after step 6a and skips steps 7–9; rollback → `bluegreen.sh rollback`, `rollback --to X.Y.Z` → schema check (rollback mode) then `bluegreen.sh release wikantik:X.Y.Z`; `topology` with no argument prints, with an argument takes the lock and runs enable/disable; `restore` runs `bluegreen.sh reset-lease` before `up`; the schema check reads the active slot's container. `container.sh`: with `.topology` = bluegreen, compose gets the overlay; `logs wikantik` → active slot; no active slot → exit 1 naming both slots; `up -d` → `up -d --no-recreate`.
- [ ] **Step 2: Run** `bash bin/tests/test-remote.sh; bash bin/tests/test-container.sh` — FAIL.
- [ ] **Step 3: Implement.** Keep single-topology code paths byte-identical where possible (branch early on the topology).
- [ ] **Step 4: Run** both suites and every `bin/tests/test-*.sh` — PASS.

### Task 7: End-to-end script and test-runner wiring (spec D8 "End to end")

**Files:**
- Create: `bin/e2e/bluegreen-e2e.sh`, `bin/e2e/bluegreen-e2e.overlay.yml` (e2e-only: no published db port (`ports: !reset []`), backup service profile-gated off, lower memory limits, `WIKANTIK_GENAI_MODE: none`)
- Modify: `bin/run-tests.sh` (`--module bluegreen` runs it alone; `--all` runs it after the ha module, sequentially; help text)

**Interfaces:**
- Consumes: `bin/bluegreen.sh` (with `--project-dir` pointing at a scratch dir holding copies/symlinks of the compose files, a scratch `.env` from `.env.example` with generated passwords, scratch pages/backups dirs), the local image `wikantik:latest` (built by `bin/container.sh build`; the script fails with that hint when missing), project name `wikantik-bge2e`, host port 18090.

- [ ] **Step 1: Write the script** to run, asserting each step and tearing everything down (`down -v`, scratch dir removed) on exit, success or not: single up → healthy → `enable` → active blue + standby green → `release wikantik:e2e-next` (same image, new tag) while a background loop GETs `/api/health` and one wiki page through the proxy every 200 ms and counts non-200s (must be 0) → `rollback` → `docker kill` the active slot → the other is active within 90 s and the killed one returns as standby → `docker restart` both slots → exactly one active within 120 s → a request with `CF-Connecting-IP: 203.0.113.7` and `X-Forwarded-Proto: https` is logged by Tomcat's access log with client `203.0.113.7`, and a response shows the request was seen as secure (pick an observable: e.g. a `Secure` cookie or an `https` URL the app builds; document which) → `disable` → single serves and no `proxy`/slot container exists.
- [ ] **Step 2: Run** `bin/container.sh build && bin/run-tests.sh --module bluegreen` — PASS (report the timing and the read-failure count).

### Task 8: jakemon — per-container scrape, HA alerts, runbook (spec D6) — repository `/home/jakefear/source/jakemon`

**Files (jakemon):**
- Modify: `hosts/docker1/apps.alloy` (replace the static `host.docker.internal:8080` wikantik target with `discovery.docker` + `discovery.relabel` filtering compose project `repo` and service `wikantik|wikantik-blue|wikantik-green`, port 8080; labels per spec D6)
- Create: `central/prometheus/rules/wiki_ha.yml`, `central/prometheus/rules/tests/wiki_ha_test.yml`, `docs/runbooks/IncidentWikiHa.md`
- Follow jakemon's `CLAUDE.md` (read it first) and its `bin/validate.sh`.

- [ ] **Step 1: Write the promtool tests** for each alert in spec D6, firing and not firing (including: no `wikantik_ha_*` series at all → nothing fires).
- [ ] **Step 2: Run** jakemon's rule test command (see its `CLAUDE.md`/`bin/validate.sh`) — FAIL.
- [ ] **Step 3: Write** the rules, the runbook (one section per alert: what it means, first checks, `bin/bluegreen.sh status`, how to clear the hold), and the Alloy change.
- [ ] **Step 4: Run** the rule tests and `bin/validate.sh` — PASS. Do not deploy; the controller commits in the jakemon repo.

### Task 9: Documentation (spec D7, repository files only)

**Files:**
- Modify: `docs/admin/WikantikOperations.md` (new section after §1.25: the blue/green topology — what it is, opt-in/out with `remote.sh topology`, release, rollback, status, the hold, the alerts, what a daemon restart does, the stale-volume note on `disable`; cross-link from §1.25), `docs/admin/DockerDeployment.md` (pointer), `CHANGELOG.md` (`Unreleased` lines), `docs/superpowers/specs/2026-12-03-blue-green-stage-c-design.md` (no change) — and the stage D spec's status line ("built on main (unreleased); not activated").
- [ ] **Step 1:** Write the docs from the code as built (read the scripts' `--help`), not from the spec alone.
- [ ] **Step 2:** `bash bin/tests/test-check-md-links.sh` — PASS.
