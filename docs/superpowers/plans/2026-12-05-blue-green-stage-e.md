# Blue/green stage E Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or
> superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rehearse every blue/green failure mode on a docker1 replica on docker2, then release 2.9.0 and activate
blue/green on docker1.

**Architecture:** Three new or changed tool layers (replica plumbing, host probe, drill runner) plus a proxy setting,
built in parallel lanes. Then operations: stand up the replica, drill it, release, activate. Code tasks are TDD
against the existing stub harnesses in `bin/tests/`; operational tasks produce evidence files.

**Tech Stack:** bash (shellcheck-clean, `bin/tests/test-*.sh` stub suites), Docker Compose, Caddy, Postgres, the
Wikantik image (`Dockerfile`, `docker/entrypoint.sh`).

**Spec:** `docs/superpowers/specs/2026-12-05-blue-green-stage-e-design.md` (read its "Decisions after the builder
check" section: it settles the open points).

## Global Constraints

- docker1 writes other than the release and its deploy: owner-run `!` commands only. No agent ssh to docker1.
- docker2: agents may ssh and run docker, but touch only the Wikantik replica (compose project `repo` under
  `~/wikantik`). Never touch jakemon, backoffice, `radeongpuembedder` or the agent containers. No reboot or daemon
  restart of docker2 by an agent.
- Never read or print `.env`, `.env.prod`, `remote.env`, `remote-*.env`, `test.properties` or any secret. Scripts that
  transform `.env.prod` are run by the owner.
- docker1 must behave exactly as today unless the topology is switched: every new switch defaults off.
- Agents edit; the controller commits. Never `git stash`, never `git add -A`.
- The full gate (`bin/run-tests.sh --parallel 4`) is green before each commit; `bin/tests/test-*.sh` never run while
  a gate runs.
- Shell: `set -euo pipefail` style of the neighbouring scripts, shellcheck clean, `--help` text, stub tests.
- No PMD baseline entries; coverage floors ≤ 0.90; never swallow errors silently.
- The release string is `2.9.0`, confirmed by the owner before the cut.

## Review Focus

1. A replica that boots even once with production outbound settings live (mail, SSO, IndexNow, connectors, work
   webhooks, analytics) must be impossible: the replica flag must be in place before the first `up`.
2. The drill runner's `--writes` must refuse docker1 whatever alias or address the env file uses.
3. Probe and runner against a host where a command fails (ssh drop, docker down): a clear failure, never a false PASS.
4. `remote.sh` driving docker2 must never ship docker1's `.env.prod`.
5. Drills interrupted midway (Ctrl-C, ssh drop) must not leave a paused container or a set hold without saying so.

---

### Task 1: Replica plumbing (env filter, local env-file setting, replica flag, dr-restore)

**Files:**
- Create: `bin/replica-env.sh`, `docker/config/replica.properties`, `bin/tests/test-replica-env.sh`
- Modify: `bin/remote.sh` (per-host local env file), `docker/entrypoint.sh` (replica flag), `Dockerfile` (copy
  `replica.properties`), `bin/dr-restore.sh` (`--env-file`), `remote.env.example`
- Test: `bin/tests/test-remote.sh`, `bin/tests/test-entrypoint.sh`, `bin/tests/test-dr-restore.sh` if it exists (else
  the dr-restore cases go in a new `bin/tests/test-dr-restore.sh`)

**Interfaces:**
- Produces: `bin/replica-env.sh SOURCE_ENV OUT_ENV` (owner-run); env key `WIKANTIK_REPLICA=true`; remote env key
  `LOCAL_ENV_FILE` (default: today's `.env.prod`-then-`.env` choice); `dr-restore.sh --env-file FILE`.

- [ ] **Step 1: Failing tests**
  - `test-replica-env.sh`: on a fixture env (made up, in the test), the output has `WIKANTIK_REPLICA=true`; a fresh
    `POSTGRES_PASSWORD` different from the input's; every key in the script's outbound list removed or set off; other
    keys copied unchanged; the script never prints a value to stdout/stderr (assert no fixture secret appears).
  - `test-remote.sh`: with `LOCAL_ENV_FILE=fixture.env` in the remote env, `deploy` and `bootstrap` ship that file as
    the remote `.env`; without it, today's behaviour (trace fixtures unchanged).
  - `test-entrypoint.sh`: `WIKANTIK_REPLICA=true` appends `replica.properties` to the generated
    `wikantik-custom.properties` after everything else; unset or `false` leaves it byte-identical to today.
  - dr-restore: `--env-file FILE` ships FILE as the target `.env` and does not generate one; the app is not started
    before that `.env` is in place.
- [ ] **Step 2: Run them; record the red output.**
- [ ] **Step 3: Implement.** `replica.properties` holds every outbound switch found by reading
  `wikantik-main/src/main/resources/ini/wikantik.properties` (mail/SMTP, SSO, IndexNow and search-engine ping,
  connectors `wikantik.connectors.enabled=false`, work notifications and webhooks, analytics relay, any other key that
  makes the app call a non-local host), each with a comment. The embedder stays configurable by `.env`. The
  implementer's report lists every outbound key found and how it is disabled; a key that cannot be disabled is a
  stop-and-ask.
- [ ] **Step 4: All of `bin/tests/test-*.sh` touched pass; shellcheck clean.**

### Task 2: Host probe `bin/bluegreen-probe.sh`

**Files:** Create `bin/bluegreen-probe.sh`, `bin/tests/test-bluegreen-probe.sh`.

**Interfaces:** `REMOTE_ENV_FILE=… bin/bluegreen-probe.sh [--out DIR]`: read-only; prints a report and writes
`DIR/probe-<host>-<UTC timestamp>.md`; exit 0 all PASS/WARN, 1 any FAIL, 2 could not probe.

- [ ] **Step 1: Failing tests** (ssh/docker shims, as `test-remote.sh` does): each check prints PASS/WARN/FAIL with
  the observed value: Docker version; daemon `shutdown-timeout` and `live-restore`; systemd `TimeoutStopSec` for
  docker; the stack's restart policies and stop grace periods; `timedatectl` NTP-synchronized; topology marker; free
  disk/memory; boot-to-first-lease-read from the slot logs when in blue/green (else boot-to-health, WARN "single
  mode"). An ssh failure gives exit 2, never PASS. No write command ever appears in the shim log.
- [ ] **Step 2: Red.** **Step 3: Implement.** **Step 4: Green, shellcheck.**

### Task 3: Drill runner `bin/bluegreen-drill.sh`

**Files:** Create `bin/bluegreen-drill.sh`, `bin/tests/test-bluegreen-drill.sh` (reuse `bin/tests/bluegreen-stubs`
where it fits).

**Interfaces:** `REMOTE_ENV_FILE=… bin/bluegreen-drill.sh [--writes] [--disruptive] [--image IMAGE] [--out DIR]
DRILL…` where DRILL ∈ `release rollback kill pause dbrestart hold stackrestart reboot-prepare reboot-verify`; evidence
in `DIR/<host>-<UTC timestamp>/`, summary `summary.md`; exit 0 all PASS, 1 any FAIL, 2 precondition not met.

- [ ] **Step 1: Failing tests** for: the preconditions (blue/green, one active, one standby, hold clear → else exit
  2); `--writes` refused when the host resolves to docker1 (copy `bin/dr-restore.sh`'s prod guard: compare against
  `REMOTE_HOST` from `remote.env` and resolved addresses); `kill pause dbrestart stackrestart` refused without
  `--disruptive`; each drill's pass criteria from the spec table (with the proxy hold now 60 s from Task 4); an
  interrupted drill unpauses a paused container and reports a hold it set, on exit (trap); `reboot-prepare` saves the
  active slot, version and epoch, and `reboot-verify` compares after boot.
- [ ] **Step 2: Red.** **Step 3: Implement**: the reader every 0.5 s through the proxy (status, latency), the writer
  every 2 s with `--writes` (a scratch page `BlueGreenDrillScratch` saved by the drill account given by
  `DRILL_USER`/`DRILL_PASSWORD_FILE`, never on the command line), lease row and per-slot `/metrics` HA series sampled
  every 2 s; kill = SIGKILL the JVM from the host pid namespace, as `bin/e2e/bluegreen-e2e.sh` does.
- [ ] **Step 4: Green, shellcheck.**

### Task 4: Proxy hold 60 s

**Files:** Modify `docker/proxy/Caddyfile` (`lb_try_duration 60s`), the stage D spec line that states 30 s,
`docs/admin/WikantikOperations.md` §1.26, and any test or e2e assertion that pins 30 s.

- [ ] **Step 1:** grep for `30s`/`lb_try_duration`/"30 s" in tests, e2e, docs; change the pinning test first (red).
- [ ] **Step 2:** change the Caddyfile and docs; tests green.

### Task 5: Stand up the docker2 replica (operational; after Task 1)

- [ ] **Step 1:** Controller hands the owner: `! bin/replica-env.sh .env.prod .env.replica` and writes
  `remote-docker2.env` (`REMOTE_HOST=docker2`, `LOCAL_ENV_FILE=.env.replica`, docker2 dirs, embedder pointing at
  docker2's own) — the agent writes `remote-docker2.env` only from non-secret values.
- [ ] **Step 2:** Tear down the November clone (`repo` project on docker2: `down -v` after listing it), then
  `bin/dr-restore.sh docker2 --env-file .env.replica` from the latest NAS snapshot with an image built from main.
- [ ] **Step 3:** Verify: health, smoke (`bin/smoke-wiki.sh http://docker2:8080`), the generated properties contain
  the replica block (grep inside the container), no outbound connection attempts in the first 10 minutes of logs
  (mail, SSO, IndexNow, connector fetch), the embedder model matches production's, no full re-embed started.
- [ ] **Step 4:** Create the drill account (psql), switch with `REMOTE_ENV_FILE=remote-docker2.env bin/remote.sh
  topology bluegreen`, run the probe; evidence to `docs/superpowers/specs/stage-e-evidence/` (numbers only, no
  addresses).

### Task 6: Drills on the replica (after Tasks 2-5)

- [ ] **Step 1:** Build the second image (`WIKANTIK_VERSION` build arg, tag `wikantik:drill-b`, never pushed), ship
  to docker2.
- [ ] **Step 2:** Run `release rollback kill pause dbrestart hold stackrestart` with `--writes --disruptive`, twice.
- [ ] **Step 3:** `reboot-prepare`; controller asks the owner to run `! ssh -t docker2 sudo reboot`; then
  `reboot-verify`.
- [ ] **Step 4:** Check E4: worst kill takeover + 5 s < 60 s; YOUNG (5 min) ≫ boot-to-first-read. Failures → one fix
  wave (systematic-debugging, TDD), then rerun the failed drills.
- [ ] **Step 5:** Evidence summary appended to the spec appendix.

### Task 7: Release 2.9.0 and deploy docker1 in single mode

- [ ] **Step 1:** Owner confirms `2.9.0`. Full gate green; `bin/run-tests.sh --all` green (release gate).
- [ ] **Step 2:** `bin/cut-release.sh 2.9.0`, push the tag, wait for the image, `bin/deploy-release.sh 2.9.0`; verify
  health, `/api/capabilities`, `bin/smoke-wiki.sh http://docker1:8080`.
- [ ] **Step 3:** Rerun `release rollback` on the replica with the 2.9.0 image and `drill-b`.

### Task 8: Activate docker1 (owner-run) and record

- [ ] **Step 1:** Owner: `! bin/bluegreen-probe.sh` (docker1 env); controller reviews.
- [ ] **Step 2:** Owner: jakemon `! bin/deploy-central.sh` and `! bin/deploy-agent.sh docker1` (in ~/source/jakemon);
  a backup; `! bin/remote.sh topology bluegreen`.
- [ ] **Step 3:** Controller verifies: status, reads, both slots' series in Prometheus (read-only query on central),
  no HA alert firing. Owner runs `! bin/bluegreen-drill.sh rollback release hold` (docker1 env), optionally `kill
  --disruptive`.
- [ ] **Step 4:** Records: operations doc §1.26 production section; `BlueGreenReleasesDesign` stage E row; memory;
  field report.
