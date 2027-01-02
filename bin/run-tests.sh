#!/usr/bin/env bash
# Wikantik full test-suite runner.
#
# Runs the suite the ONLY way that is correct and fast here:
#   Phase 1 (unit): one parallel reactor build that compiles every module, runs
#     all unit tests, and INSTALLS the artifacts (incl. the WAR) to ~/.m2.
#   Static checks:  right after Phase 1 (whenever it runs) — the PMD complexity
#     ratchet (`pmd:check -Pcomplexity-gate`, ~10s, fails the run like CI does)
#     and `npm audit` in wikantik-frontend (audit-level from its .npmrc). An
#     advisory can appear with no code change, so npm audit only WARNS on a normal
#     run and FAILS under --all (the release run). PMD runs after Phase 1, not
#     before, because it resolves sibling modules from the freshly installed jars.
#     The migration contract suite (bin/tests/test-migration-contract.sh, seconds)
#     fails the run: a released migration can no longer be judged or edited.
#     Then the frontend's eslint and vitest suite (~30s, both fail the run): Maven
#     runs neither, so this is the only LOCAL gate that does (CI's Quality Gates run
#     them too). The vitest coverage ratchet (vite.config.js thresholds) runs only
#     under --all and in CI; the default gate runs vitest without --coverage.
#   Phase 2 (IT):   each integration-test module in turn — SEQUENTIALLY by
#     default. Each runs with `-pl <module>` and NO `-am`, so the ~6000 unit
#     tests are NOT re-run during the IT phase (they already passed and are
#     installed). This is dramatically faster than a single
#     `mvn clean install -Pintegration-tests` reactor, and it fits within
#     wall-clock limits because each phase/module is a bounded build.
#     Pass --parallel N to instead run all IT modules in one -T N reactor:
#     each module now reserves its own free ports + uniquely-named pgvector
#     container, so they no longer collide.
#
# Build cache: the gate runs with the Apache Maven Build Cache Extension switched on
#   (-Dmaven.build.cache.enabled=true; .mvn/maven-build-cache-config.xml ships it disabled), so a module whose
#   inputs are unchanged is restored from ~/.m2/build-cache and its tests are skipped. --no-cache forces a real
#   build; --all, --deep, --collab, --fullloop and --module scim-fullloop|ha|bluegreen never use it.
#
# Change scoping: eslint, vitest and PMD read only part of the tree, so they are skipped when nothing they
#   read changed since the last GREEN gate. A green run of the full gate (unit + IT phases, no --module) stamps
#   ${LOG_DIR}/last-green.manifest, a sha1 manifest of every file git knows or would add, taken at the START of
#   that run. The next run diffs the current manifest against it: eslint/vitest run on a change under
#   wikantik-frontend/ or docs/wikantik-pages/, PMD on a .java/pom.xml/build-support/.mvn change; either runs on
#   a change to this script. The stamp is only read when the build cache is on, so --no-cache, --all, --deep and
#   --collab run every check. Delete the stamp to force them. The migration contract and npm audit always run.
#
# Why a script: the full reactor cannot complete in one long-lived call in some
# environments (it gets killed mid-build). Splitting into bounded steps with an
# aggregated summary makes a full run reliable, scriptable, and CI/remote-friendly.
#
# Usage:
#   bin/run-tests.sh                 # DEFAULT GATE: unit phase + deterministic IT modules
#                                    #   (rest, sso, custom-jdbc, custom-jdbc-editor, dense) — the pre-commit run
#   bin/run-tests.sh --all           # EVERYTHING: default gate + the opt-in, heavy
#                                    #   Authentik SCIM full-loop (scim-fullloop), the
#                                    #   lease-mode two-node IT (ha), the blue/green
#                                    #   end-to-end (bluegreen) + the
#                                    #   previous-version check (bin/compat-check.sh)
#   bin/run-tests.sh --unit          # unit phase only (Phase 1)
#   bin/run-tests.sh --it            # default-gate IT phase only (assumes a prior --unit)
#   bin/run-tests.sh --module rest   # IT phase for one module: rest|sso|custom-jdbc|custom-jdbc-editor|dense|scim-fullloop|ha
#   bin/run-tests.sh --module bluegreen  # ONLY the blue/green end-to-end (bin/e2e/bluegreen-e2e.sh)
#   bin/run-tests.sh --fullloop      # ONLY the opt-in Authentik full-loop
#   bin/run-tests.sh --it --parallel 3   # opt-in: default IT modules in one -T 3 reactor
#                                        # (-p 3 short form; or IT_PARALLELISM=3 env — flag wins)
#   bin/run-tests.sh --no-cache      # any mode, with the Maven build cache off (a full, real build) and every
#                                    #   static check run, whatever changed since the last green gate
#   bin/run-tests.sh --help
#
# Run report (SA-141): every run writes .runs/<UTC start>/gate.json, which lists EVERY part of the gate with passed,
#   failed or not_run and why, and beside it gate.log: the summary and the phases' own logs. bin/lib/gate-report.py
#   writes both and holds the list of parts: a new phase needs its name there and a `gate` call here. GATE_RUNS_DIR
#   puts the run folders elsewhere, e.g. to keep them when the checkout is a worktree that is removed afterwards.
#
# Exit code: 0 only if every phase/module that ran reached BUILD SUCCESS with no
# test failures; 1 otherwise; 2 for a bad argument or an unknown --module; 3 when another
# run holds the checkout's lock (.test-suite-logs/.run.lock); 130/143 after INT/TERM while the
# embedder is up. A per-run summary is written to
# .test-suite-logs/report.txt (WIKANTIK_TEST_SUITE_LOG_DIR overrides the directory)
# and printed at the end.
set -uo pipefail   # NOT -e: we want to run every module and aggregate, not bail early.

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_DIR"
GATE_ARGS=("$@")

# Export ONLY the MAIL_* block from .env, so MailUtilSmtpKeepAliveTest performs its
# real send during Phase 1 and the Brevo SMTP key is not deactivated for disuse.
# Deliberately NOT `set -a; . .env`: that would also export WIKANTIK_* (which the
# suite requires unset — bin/agent-build.sh strips them on purpose), ANTHROPIC_API_KEY
# (silently enables a paid opt-in test), and the Postgres/MCP secrets into every child
# process. A value already in the environment wins, so a caller can override one
# without editing .env.
if [ -r "${REPO_DIR}/.env" ]; then
  while IFS='=' read -r _k _v; do
    case "$_k" in
      MAIL_SMTP_HOST|MAIL_SMTP_PORT|MAIL_SMTP_ACCOUNT|MAIL_SMTP_PASSWORD|MAIL_FROM)
        [ -n "${!_k:-}" ] || export "$_k=$_v" ;;
    esac
  done < "${REPO_DIR}/.env"
  unset _k _v
fi

usage() {
  cat <<'EOF'
Usage: bin/run-tests.sh [MODE] [OPTIONS]

There are two "everything" levels:
  * the no-arg run is the DEFAULT GATE  — unit + the deterministic IT modules
    (rest, sso, custom-jdbc, custom-jdbc-editor, dense). This is what you run before committing.
  * --all is EVERYTHING               — the default gate PLUS the opt-in, heavy
    Authentik SCIM full-loop (scim-fullloop), the lease-mode two-node IT (ha) and
    the blue/green end-to-end (bluegreen). Use it for a complete run.

MODES (default, no args: the default gate = unit, then default-gate IT modules)
  --all                  EVERYTHING: unit + default-gate IT modules + scim-fullloop + ha
                         + bluegreen (bin/e2e/bluegreen-e2e.sh)
                         + bin/compat-check.sh (the previous release must still run on the
                         database and pages this build leaves; needs Docker and ghcr.io,
                         reported as "Compat: previous version"; its exit 1 and exit 2
                         (could not run) both fail the run)
                         After Phase 1 it builds ONE image from Phase 1's WAR ("Gate image")
                         that compat and bluegreen both test. The opt-in suites run in two
                         lanes: Maven (scim-fullloop, collab pass, ha) beside Docker
                         (compat, bluegreen; output in .test-suite-logs/lane-docker.log)
                         (and npm audit findings FAIL the run instead of warning;
                         seeded generator tests run every case on fresh seeds;
                         the IT phase runs --parallel 3 unless --parallel/IT_PARALLELISM is given)
  --deep                 Seeded generator tests run every case on fresh seeds
                         (-Dtests.fuzz=deep; the gate runs a twentieth on fixed seeds)
  --unit                 Unit reactor only (Phase 1)
  --it                   Default-gate IT modules only (assumes --unit ran)
  --module <name>        One IT module: rest|sso|custom-jdbc|custom-jdbc-editor|dense|scim-fullloop|ha,
                         or bluegreen: the blue/green end-to-end alone (bin/e2e/bluegreen-e2e.sh:
                         the real bin/bluegreen.sh against real containers, compose project
                         wikantik-bge2e on port 18090, image wikantik:latest from
                         bin/container.sh build; ~2-3 min; no Maven)
  --fullloop             ONLY the opt-in Authentik SCIM full-loop (-Pscim-fullloop)
  --no-cache             Build everything for real: no Maven build cache (see OPTIONS)
  --collab               Run the IT modules with collaborative editing ON (server
                         wikantik.collab.enabled=true, browser suite in collab mode).
                         --all additionally runs a collab-mode pass of both custom-jdbc modules.
  --list                 Show modules and their gate, then exit

STATIC CHECKS (after the unit phase, whenever it runs)
  PMD complexity ratchet  fails the run on any violation not in the baseline
  migration contract      bin/tests/test-migration-contract.sh; fails the run
  npm audit               warns on a normal run; fails under --all
  eslint                  frontend lint (as CI's Quality Gates); fails the run
  vitest                  frontend unit suite; fails the run. Coverage thresholds are
                          checked only under --all (vitest --coverage) and in CI
  eslint, vitest and PMD are SKIPPED (reported as SKIP) when no file they read changed
  since the last green full gate (stamp: .test-suite-logs/last-green.manifest); --no-cache,
  --all, --deep and --collab run them all, and so does deleting the stamp.

OPTIONS
  --parallel N, -p N     Run default-gate IT modules in one -T N reactor
  --output MODE, -o MODE Build output routing: file (default) | console | both
  --no-cache             The gate uses the Maven build cache: an unchanged module is restored and its
                         tests are skipped. --no-cache forces a full run; --all, --deep, --collab,
                         --fullloop and --module scim-fullloop|ha|bluegreen never use the cache
                         (nor the skipping of unchanged static checks)
  --help, -h             This help

ENVIRONMENT
  UNIT_PARALLELISM=3     Unit-phase -T value (modules built at once)
  UNIT_FORKS=4           Test JVMs per forking module in the unit phase
  UNIT_FORK_CPUS=2       Processors each forked test JVM is told it has (0 = all)
  VITEST_WORKERS=8       vitest worker cap
  GATE_NICE=10           Niceness of the whole run (0 = normal priority)
  GATE_RUNS_DIR=.runs    Where each run's folder with gate.json and gate.log goes
  IT_PARALLELISM=1       Fallback for --parallel (flag wins)

EXAMPLES
  bin/run-tests.sh                      # default gate (unit + rest,sso,custom-jdbc,custom-jdbc-editor,dense) — pre-commit
  bin/run-tests.sh --all                # EVERYTHING incl. the heavy Authentik full-loop
  bin/run-tests.sh --all -o both        # everything, streaming build output to console + log
  bin/run-tests.sh --unit               # fast unit-only pass
  bin/run-tests.sh --module rest        # REST + SCIM IT only
  bin/run-tests.sh --it --parallel 3    # default IT modules, 3-way
  bin/run-tests.sh --module sso -o both # Keycloak SSO IT, output to log AND console
  bin/run-tests.sh --module custom-jdbc --collab   # Selenide editor suite, collaborative editing ON
  bin/run-tests.sh --fullloop           # ONLY the opt-in Authentik full-loop (heavy)
  bin/run-tests.sh --module ha          # ONLY the opt-in lease-mode two-node IT (~5 min)
  bin/run-tests.sh --module bluegreen   # ONLY the blue/green end-to-end (~2-3 min; needs wikantik:latest)

EXIT: 0 only if every phase/module that ran reached BUILD SUCCESS.
EOF
}

list_modules() {
  echo "Run EVERYTHING with: bin/run-tests.sh --all   (default gate + opt-in below)"
  echo
  echo "Default gate (run by --it / no args):"
  echo "  custom-jdbc         wikantik-it-tests/wikantik-it-test-custom-jdbc        (Selenide browser suite, all but the editor group)"
  echo "  custom-jdbc-editor  wikantik-it-tests/wikantik-it-test-custom-jdbc-editor (Selenide browser suite, editor group: it/editor-suite-classes.txt)"
  echo "  rest                wikantik-it-tests/wikantik-it-test-rest               (REST API + SCIM)"
  echo "  sso                 wikantik-it-tests/wikantik-it-test-sso                (Keycloak OIDC + SAML, type=both)"
  echo "  dense               wikantik-it-tests/wikantik-it-test-dense              (dense retrieval + context bundle)"
  echo
  echo "Opt-in (run by --all, sequentially; alone via --fullloop / --module scim-fullloop / --module ha / --module bluegreen):"
  echo "  scim-fullloop  wikantik-it-tests/wikantik-it-test-scim-fullloop (Authentik SCIM full-loop)"
  echo "  ha             wikantik-it-tests/wikantik-it-test-ha            (lease mode: two nodes, failover)"
  echo "  bluegreen      bin/e2e/bluegreen-e2e.sh                         (blue/green end to end: real bluegreen.sh, Docker)"
}

# Logs/report live OUTSIDE any target/ dir — `mvn clean` wipes target/ at the
# start of the build, which would unlink an in-progress log. This dir is gitignored.
#
# WIKANTIK_TEST_SUITE_LOG_DIR redirects it, and exists for exactly one caller:
# bin/tests/test-embeddings.sh drives this script with docker/curl/mvn shimmed on
# PATH to test its *dispatch* logic. Without the redirect each such run truncates a
# real run's it-<module>.log and report.txt (run_step redirects into $log
# unconditionally, shimmed mvn or not) and takes .run.lock — so a shell-unit run
# during a real gate would either destroy that gate's evidence or bail at the lock
# with exit 3, which reads as a legitimate test result. Never set this by hand.
LOG_DIR="${WIKANTIK_TEST_SUITE_LOG_DIR:-${REPO_DIR}/.test-suite-logs}"
REPORT="${LOG_DIR}/report.txt"
mkdir -p "$LOG_DIR"

# ---- The run report, gate.json (see the header) ----------------------------------------------------------
# A report that cannot be written says so and never changes the result of the run.
RUNS_DIR="${GATE_RUNS_DIR:-${REPO_DIR}/.runs}"
[ -n "${WIKANTIK_TEST_SUITE_LOG_DIR:-}" ] && RUNS_DIR="${GATE_RUNS_DIR:-${LOG_DIR}/runs}"
GATE_RUN_DIR=""
GATE_STOP_REASON=""
gate() {
  [ -n "$GATE_RUN_DIR" ] || return 0
  python3 "${REPO_DIR}/bin/lib/gate-report.py" "$GATE_RUN_DIR" "$@" \
    || echo "WARN  gate.json is not right: bin/lib/gate-report.py $1 $2 failed" | tee -a "$REPORT" >&2
}
gate_begin() {
  local name n=1
  name="$(date -u +%Y%m%dT%H%M%SZ)"; GATE_RUN_DIR="${RUNS_DIR}/${name}"
  mkdir -p "$RUNS_DIR"
  while ! mkdir "$GATE_RUN_DIR" 2>/dev/null; do
    n=$((n+1)); GATE_RUN_DIR="${RUNS_DIR}/${name}-${n}"
    [ "$n" -lt 20 ] || { echo "WARN  no gate.json: cannot make a folder in ${RUNS_DIR}" >&2; GATE_RUN_DIR=""; return 0; }
  done
  gate begin "${GATE_ARGS[@]}"
}
# gate_end OUTCOME, once: a run that ends without having got to its end was stopped.
gate_end() {
  [ -n "$GATE_RUN_DIR" ] || return 0
  gate finish "$1" --reason "$GATE_STOP_REASON" --log-dir "$LOG_DIR" --report "$REPORT"
  GATE_RUN_DIR=""
}
EMBED_UP=0
on_exit() {
  [ "$EMBED_UP" = 1 ] && embed_stop
  gate_end stopped
}

# Refuse to run concurrently with another instance on the same checkout. Parallel
# Maven builds on one working tree clobber each other's surefire temp/classpath,
# which surfaces as `ForkStarter IOException: No value present` + a cascade of
# NoClassDefFound for classes that are actually present and compiled. One at a time.
exec 9>"${LOG_DIR}/.run.lock"
if command -v flock >/dev/null 2>&1 && ! flock -n 9; then
  echo "ERROR: another bin/run-tests.sh is already running on this checkout (lock: ${LOG_DIR}/.run.lock)." >&2
  echo "       Wait for it to finish — concurrent Maven builds corrupt each other. Refusing to run." >&2
  # Recorded too, but not with the other run's logs, which are in LOG_DIR now
  GATE_STOP_REASON="not started: another run held this checkout"; gate_begin; LOG_DIR="$GATE_RUN_DIR" REPORT="" gate_end stopped
  exit 3
fi

# Purge the previous run's logs now that we hold the lock. Nothing else prunes
# this directory, and the IT log names differ between a full sequential run
# (it-<maven-module>.log, from the module path's basename) and a --module run
# (it-<short-alias>.log) — so both sets accumulate and a months-old log from the
# other spelling sits next to a fresh one, indistinguishable except by mtime.
# A reader looking for "the last run" then reports a result that never happened.
rm -f "${LOG_DIR}"/phase1-unit.log "${LOG_DIR}"/it-*.log "$REPORT" "${LOG_DIR}"/.manifest-start.*

# Short --module name of the dense IT module (wikantik-it-tests/wikantik-it-test-dense).
# Single source of truth: used to build its IT_MODULES entry below AND to gate the
# shared embedder further down — only a dense run, or the full IT phase, needs it started.
DENSE_MODULE="dense"

# IT modules, longest first (custom-jdbc and custom-jdbc-editor run the two halves of the Selenide
# browser suite via the shared wikantik-selenide-tests jar; the split is it/editor-suite-classes.txt).
# Mirrors the <modules> order in wikantik-it-tests/pom.xml.
IT_MODULES=(
  "wikantik-it-tests/wikantik-it-test-custom-jdbc"
  "wikantik-it-tests/wikantik-it-test-custom-jdbc-editor"
  "wikantik-it-tests/wikantik-it-test-rest"
  "wikantik-it-tests/wikantik-it-test-sso"
  "wikantik-it-tests/wikantik-it-test-${DENSE_MODULE}"
)

# Shared CPU embedder for the IT phase. One instance serves every module for the
# whole run, so the model loads once regardless of --parallel N. This manages its
# own container rather than reusing whatever happens to be listening: depending on
# ambient machine state is what made PreviewClickHoldsStillIT hang for 120s.
EMBED_PORT=11435
# IT_EMBED_URL names an EXTERNAL embedder (e.g. http://inference.lan:11434) to use instead of the
# local container: when set, this script never starts, stops or sweeps the container and only waits
# for the model at that URL. It is read from the environment or, failing that, from the repo's
# gitignored .env (one IT_EMBED_URL= line), so a machine without a local Ollama can set it once.
# (Not WIKANTIK_-prefixed: bin/agent-build.sh strips those from the child environment.)
if [[ -z "${IT_EMBED_URL+set}" && -f "${REPO_DIR}/.env" ]]; then  # set-but-empty = use the container
  IT_EMBED_URL="$(grep -E '^IT_EMBED_URL=' "${REPO_DIR}/.env" | tail -1 | cut -d= -f2- | tr -d "\"'" )"
fi
IT_EMBED_URL="${IT_EMBED_URL:-}"; IT_EMBED_URL="${IT_EMBED_URL%/}"   # unset (no .env either) = use the container
EMBED_URL="${IT_EMBED_URL:-http://localhost:${EMBED_PORT}}"
# Handed to the IT reactor so the dense module's wikantik-custom.properties (resource
# filtering) and DenseBundleIT's readiness probe (failsafe system property) both derive
# their endpoint from THIS value. The module pom carries 11435 as a fallback for a direct
# maven invocation; whenever the suite runs, this is the number that wins.
EMBED_MVN_OPT="-Dit.embed.url=${EMBED_URL}"
EMBED_MODEL_TAG="qwen3-embedding:0.6b"
EMBED_PROJECT="wikantik-embed-test"
EMBED_COMPOSE="${REPO_DIR}/docker/docker-compose.embeddings.yml"

# embeddings_model_ready() lives in bin/lib/embeddings.sh (shared with
# deploy-local.sh) so both callers use the same readiness gate: a bare
# `curl .../api/tags` HTTP-200 check reports ready while the model pull is still
# running in the background (Ollama answers 200 with an empty model list mid-pull).
# Sourcing has no side effects beyond defining functions/constants.
# shellcheck disable=SC1091
source "${REPO_DIR}/bin/lib/embeddings.sh"

# Readiness budget. A warm machine (model already in the ollama-models volume)
# is ready in seconds; the long pole is a COLD machine, where the first run
# downloads ~600 MB before /api/tags ever lists the tag. A household broadband link
# (~20 Mbit) can lose a shorter race, and losing it fails the whole gate for a reason
# that is not a test failure, hence 900s. It costs nothing on a warm machine, which
# exits the loop on the first iteration; only a genuinely-stuck pull ever pays it.
EMBED_READY_TRIES=450     # x 2s sleep = 900s
EMBED_READY_SLEEP=2

embed_start() {
  if [[ -n "${IT_EMBED_URL}" ]]; then
    echo ">>> Using the external embedder ${EMBED_URL} (IT_EMBED_URL); no local container"
    embeddings_model_ready "${EMBED_URL}" "${EMBED_MODEL_TAG}" && { echo "    embedder ready"; return 0; }
    echo "    WARNING: ${EMBED_URL} does not serve ${EMBED_MODEL_TAG}."
    return 1
  fi
  echo ">>> Starting shared embedder on ${EMBED_URL}"
  COMPOSE_PROJECT_NAME="${EMBED_PROJECT}" WIKANTIK_EMBEDDING_PORT="${EMBED_PORT}" \
    WIKANTIK_EMBEDDING_MODEL_TAG="${EMBED_MODEL_TAG}" \
    docker compose -f "${EMBED_COMPOSE}" up -d >/dev/null 2>&1 || return 1
  echo "    waiting for ${EMBED_MODEL_TAG} (first run on this machine downloads ~600 MB)"
  for _ in $(seq 1 "${EMBED_READY_TRIES}"); do
    embeddings_model_ready "${EMBED_URL}" "${EMBED_MODEL_TAG}" && { echo "    embedder ready"; return 0; }
    sleep "${EMBED_READY_SLEEP}"
  done
  echo "    WARNING: embedder not ready after $(( EMBED_READY_TRIES * EMBED_READY_SLEEP ))s."
  echo "             The first run pulls ~600 MB into the ollama-models volume; on a slow"
  echo "             link that can outlast this budget. Check progress with:"
  echo "                 docker logs -f \$(docker ps -qf name=${EMBED_PROJECT})"
  echo "             then re-run — the volume persists, so the second run starts warm."
  return 1
}

# STOP, never `down`. `docker compose down` removes the container, and removing
# the last container that references a named volume leaves that volume DANGLING
# — which is exactly what `docker volume prune` (and `docker system prune
# --volumes`) collects. The volume here is ollama-models, holding the ~600 MB
# qwen3-embedding tag, so an ordinary host cleanup between runs would silently
# cost a full re-download on the next IT phase — and that re-download presents
# as a multi-minute hang at "waiting for qwen3-embedding:0.6b", which reads like
# a broken suite rather than a cache miss.
#
# A *stopped* container still counts as using its volume, so prune skips it.
# Restarting is also cheaper than recreating: `up -d` starts the existing
# container, and the entrypoint's `ollama pull` is idempotent against the cached
# blob store. `restart: unless-stopped` does not fight this — an explicit stop
# is remembered across daemon restarts.
#
# To actually remove the container + network (the volume still survives; only a
# `-v` would take it):
#   docker compose -p wikantik-embed-test -f docker/docker-compose.embeddings.yml down
embed_stop() {
  [[ -n "${IT_EMBED_URL}" ]] && return 0
  COMPOSE_PROJECT_NAME="${EMBED_PROJECT}" WIKANTIK_EMBEDDING_PORT="${EMBED_PORT}" \
    WIKANTIK_EMBEDDING_MODEL_TAG="${EMBED_MODEL_TAG}" \
    docker compose -f "${EMBED_COMPOSE}" stop >/dev/null 2>&1 || true
}

# Sweep a leftover embedder container from a PREVIOUSLY KILLED run before
# starting a fresh one. Every IT module's own pom runs a pg-cleanup-stale sweep
# at `initialize` for its pgvector container, but nothing else covers the shared
# embedder: a run cancelled hard enough to skip embed_stop (SIGKILL, or a crash
# before the INT/TERM traps below were installed) leaves a `wikantik-embed-test`
# container running, bound to port 11435. `docker compose … stop` is idempotent
# (exits 0 with nothing to stop), so `|| true` is purely defensive; this must
# never fail the script.
#
# Deliberately the SAME invocation as embed_stop, and `stop` rather than `down`,
# for the same reason: `down` REMOVES the container, and removing the last
# container referencing a named volume leaves that volume DANGLING, which is what
# `docker volume prune` collects (here, the ~600 MB wikantik-embed-test_ollama-models
# cache). Stopping releases port 11435 just the same while keeping the volume
# referenced, and the following `up -d` restarts the existing container.
embed_preclean() {
  [[ -n "${IT_EMBED_URL}" ]] && return 0
  echo ">>> Sweeping any stale embedder container from a previous run"
  COMPOSE_PROJECT_NAME="${EMBED_PROJECT}" WIKANTIK_EMBEDDING_PORT="${EMBED_PORT}" \
    WIKANTIK_EMBEDDING_MODEL_TAG="${EMBED_MODEL_TAG}" \
    docker compose -f "${EMBED_COMPOSE}" stop >/dev/null 2>&1 || true
}

# Explicit INT/TERM handling for the embedder container. `set -uo pipefail`
# (deliberately NOT -e, see top of file) installs no signal handling on its
# own, and a bare `trap embed_stop EXIT` is not sufficient on its own: when
# this script is not the terminal's own foreground job (backgrounded with
# `&`, launched by a supervisor, cancelled via `kill $PID`) bash's default
# disposition for SIGINT specifically on an asynchronous command is SIG_IGN —
# the cancellation is silently swallowed, the run continues to completion as
# if nothing happened, and the container leaks until something eventually
# sends SIGKILL. Trapping INT and TERM explicitly, running teardown, clearing
# the traps, and re-raising the signal to ourselves restores the conventional
# 128+signo exit status (130 / 143) instead of either swallowing the signal
# or reporting some other code. `trap - INT TERM EXIT` before re-raising is
# what stops the EXIT trap from firing a second, redundant embed_stop on the
# way down.
handle_embed_signal() {
  local sig="$1"
  trap - INT TERM EXIT
  embed_stop
  gate_end stopped
  kill -s "$sig" "$$"
}

RUN_UNIT=1
RUN_IT=1
RUN_ALL=0        # --all given (sets the IT phase to --parallel 3 unless told otherwise)
RUN_FULLLOOP=0
RUN_HA=0         # --all: the opt-in lease-mode two-node IT (-Pha), lane A (Maven), never in --parallel
RUN_BLUEGREEN=0  # --all: the blue/green end-to-end (bin/e2e/bluegreen-e2e.sh), lane B (Docker), gate image
COLLAB=0         # --collab: IT modules run with collaborative editing on
RUN_COMPAT=0     # --all: bin/compat-check.sh (previous-version check), lane B (Docker), gate image
STRICT_AUDIT=0   # --all: npm audit findings fail the run instead of warning
FUZZ_MVN=()      # --all/--deep: -Dtests.fuzz=deep (see com.wikantik.testing.Fuzz)
CACHE_MVN=(-Dmaven.build.cache.enabled=true)  # Maven build cache (.mvn/); emptied after the arg loop when it must not apply
NO_CACHE=0       # --no-cache
ONE_MODULE=""

# Unit-phase build parallelism. Override with UNIT_PARALLELISM=1 (serial) when debugging a test
# ordering problem.
#
# Width is capped, not per-core: -T 1C with the POM's forkCount of 0.5C put 16 module threads and 8 test JVMs per
# forking module on a 16-core workstation at once and made it unusable. The unit phase now runs 3 modules at a time
# and gives each forking module (wikantik-main, wikantik-rest) UNIT_FORKS test JVMs. Raise both on a machine that is
# doing nothing else: UNIT_PARALLELISM=1C UNIT_FORKS=0.5C restores the old width.
UNIT_PARALLELISM="${UNIT_PARALLELISM:-3}"
UNIT_FORKS="${UNIT_FORKS:-4}"
# Each forked test JVM is told it has this many processors, so its GC and its core-sized thread pools stay small
# (a JVM that sees 16 cores starts 13 GC threads and 16-wide pools of its own). 0 leaves the JVM's own count.
UNIT_FORK_CPUS="${UNIT_FORK_CPUS:-2}"
# vitest worker cap (its default is one worker per core).
VITEST_WORKERS="${VITEST_WORKERS:-8}"
# The whole run is niced so the desktop stays responsive; GATE_NICE=0 turns it off.
GATE_NICE="${GATE_NICE:-10}"
[ "$GATE_NICE" != 0 ] && { renice -n "$GATE_NICE" -p $$ >/dev/null 2>&1 || true; }
FORK_CPU_MVN=()
[ "$UNIT_FORK_CPUS" != 0 ] && FORK_CPU_MVN=("-DargLine=-XX:ActiveProcessorCount=${UNIT_FORK_CPUS}")

# IT-phase parallelism (opt-in). Default 1 = the safe sequential per-module loop
# (one module at a time). Set via --parallel N (preferred) or the IT_PARALLELISM
# env var as a fallback default; an explicit --parallel flag wins. N>1 runs a
# SINGLE `mvn install -Pintegration-tests -T N` reactor over all IT modules at
# once; each module reserves its own free ports + uniquely-named pgvector
# container (build-helper reserve-network-port), so they do not collide.
#
# Every IT invocation below runs `clean install`, never a bare `install`. An IT
# module builds by OVERLAYING wikantik-war, and the war plugin will happily reuse
# an exploded overlay left in target/ from a previous build instead of rebuilding
# it. The module then deploys a WAR whose jars are older than the code under test:
# the context fails at startup (e.g. a NoSuchFieldError from an outdated class), every
# request gets Tomcat's HTML 404, and the suite fails later with a timeout that names
# none of that. A stale overlay can just as easily produce a false PASS against code
# that is no longer in the tree, which is the worse outcome.
IT_PARALLELISM_SOURCE="default"
[ -n "${IT_PARALLELISM:-}" ] && IT_PARALLELISM_SOURCE="env"
IT_PARALLELISM="${IT_PARALLELISM:-1}"
# --all runs the IT phase as the canonical gate does (--parallel 3) unless --parallel or IT_PARALLELISM says otherwise.
ALL_IT_PARALLELISM=3

# Build-output routing: file (log only, default) | console (stdout/err only) | both (tee).
OUTPUT_MODE="${OUTPUT_MODE:-file}"

# Parse args as a shift-loop so flags (--parallel) can combine with mode tokens
# (--it / --unit / --module). A single positional `case` could only express one.
while [ $# -gt 0 ]; do
  case "$1" in
    --help|-h) usage; exit 0 ;;
    --list)    list_modules; exit 0 ;;
    --all)     RUN_ALL=1; RUN_UNIT=1; RUN_IT=1; RUN_FULLLOOP=1; RUN_HA=1; RUN_BLUEGREEN=1; RUN_COMPAT=1; STRICT_AUDIT=1; FUZZ_MVN=(-Dtests.fuzz=deep) ;;
    --deep)    FUZZ_MVN=(-Dtests.fuzz=deep) ;;
    --collab)  COLLAB=1 ;;
    --no-cache) NO_CACHE=1 ;;
    --fullloop) RUN_UNIT=0; RUN_IT=0; ONE_MODULE="scim-fullloop" ;;
    --unit)    RUN_IT=0 ;;
    --it)      RUN_UNIT=0 ;;
    --module)  RUN_UNIT=0; RUN_IT=0; ONE_MODULE="${2:-}"; shift
               [ -n "$ONE_MODULE" ] || { echo "--module needs a name (rest|sso|custom-jdbc|custom-jdbc-editor|dense|scim-fullloop|ha|bluegreen)" >&2; exit 2; } ;;
    --parallel|-p)
               IT_PARALLELISM="${2:-}"; IT_PARALLELISM_SOURCE="flag"; shift
               case "$IT_PARALLELISM" in
                 ''|*[!0-9]*) echo "--parallel needs a positive integer (e.g. --parallel 4)" >&2; exit 2 ;;
               esac
               [ "$IT_PARALLELISM" -ge 1 ] || { echo "--parallel needs a positive integer (e.g. --parallel 4)" >&2; exit 2; } ;;
    --output|-o)
               OUTPUT_MODE="${2:-}"; shift
               case "$OUTPUT_MODE" in
                 file|console|both) ;;
                 *) echo "--output needs one of: file | console | both" >&2; exit 2 ;;
               esac ;;
    "" ) ;;
    *) echo "unknown argument: $1 (try --help)" >&2; exit 2 ;;
  esac
  shift
done
trap on_exit EXIT
gate_begin   # only now: --help, --list and a bad argument are no runs

if [ "${RUN_ALL:-0}" = 1 ] && [ "$IT_PARALLELISM_SOURCE" = "default" ]; then
  IT_PARALLELISM="$ALL_IT_PARALLELISM"
fi

# The build cache key covers a module's pom, src/ tree, declared extra inputs and reactor dependencies, but NOT
# command-line properties. These runs pass settings there that change what is tested (-Dtests.fuzz=deep,
# -Dit.collab=..., extra profiles), so a restored module could skip tests that should run under them, and a
# release gate must be a real build anyway. Decided here, after the loop, so flag order does not matter.
if [ "$NO_CACHE" = 1 ] || [ "${#FUZZ_MVN[@]}" -gt 0 ] || [ "$COLLAB" = 1 ] || [ "$RUN_FULLLOOP" = 1 ] \
   || [ "$ONE_MODULE" = "scim-fullloop" ] || [ "$ONE_MODULE" = "ha" ] || [ "$ONE_MODULE" = "bluegreen" ]; then
  CACHE_MVN=()
fi

# Collaborative-editing server flags + the browser-suite switch (read as -Dit.collab by CollabMode).
COLLAB_FLAGS="-Dwikantik.collab.enabled=true -Dwikantik.collab.poll.timeoutSeconds=4"
COLLAB_MVN=()
[ "$COLLAB" = 1 ] && COLLAB_MVN=( "-Dit.collab.jvmargs=${COLLAB_FLAGS}" "-Dit.collab=true" )

# Kill only OUR stray maven/surefire/integration-test JVMs — never the dev wiki or app.jar,
# and never a build that belongs to a DIFFERENT checkout.
#
# A blanket `pkill -f` on the markers below would be wrong: `plexus.classworlds`
# is Maven's launcher class, so it is on the command line of every mvn on the
# machine, and run_step calls this before every phase and every module, so it
# would SIGKILL unrelated builds (another repo's, another checkout of this one,
# or a concurrent build in this tree).
#
# The markers select candidates, but a candidate is only killed when its
# own command line also names THIS checkout. All three carry that evidence:
# maven has -Dmaven.multiModuleProjectDirectory=$REPO_DIR, a surefire booter
# has the module's target path, a wiki under test has -Dwikantik.it.run=<module>/target/...
# Read with `ps -o args=` rather than /proc/<pid>/cmdline — macOS has no /proc.
# A false negative (leaving a genuine stray alive) is cheap; a false positive
# destroys someone else's build, so the check fails closed.
clean_zombies() {
  local pid args
  for pid in $( pgrep -f "surefire.*booter|plexus.classworlds|wikantik[.]it[.]run=" 2>/dev/null ); do
    [ "$pid" = "$$" ] && continue
    args="$( ps -o args= -p "$pid" 2>/dev/null )" || continue
    case "$args" in
      *"$REPO_DIR"*)
        echo "    killing stale JVM $pid from a previous run of this checkout"
        kill -9 "$pid" 2>/dev/null || true
        ;;
    esac
  done
  rm -rf wikantik-main/target/test-classes 2>/dev/null || true
}

# Reclaim what a PREVIOUS crashed run leaked, every time, so the machine stays
# clean without anyone remembering to do it. Each IT module's pom sweeps its own
# stale container at `initialize`, but only for the module about to run — a
# container or anonymous volume orphaned by a module that is not in THIS
# invocation would otherwise sit there forever. bin/docker-cleanup.sh is the
# repo-wide sweep; it is allowlisted to this checkout's own resources and can
# never reach another project's data (see its header).
#
# Placed before the embedder block on purpose: the sweep tears down the
# wikantik-embed-test compose project, so running it afterwards would kill the
# embedder this run just started.
#
# Never fatal. A cleanup problem — no docker, an unreachable daemon, a resource
# that refuses to go — must not turn a green test run red, so failures are
# reported and stepped over.
sweep_leaked_docker() {
  local sweeper="${REPO_DIR}/bin/docker-cleanup.sh"
  [ -x "$sweeper" ] || return 0
  command -v docker >/dev/null 2>&1 || return 0
  echo ">>> Sweeping leaked Docker resources from previous runs"
  "$sweeper" --apply 2>&1 | sed 's/^/    /' || echo "    (sweep reported a problem — continuing; run bin/docker-cleanup.sh by hand to see why)"
}
sweep_leaked_docker

: > "$REPORT"
overall_rc=0
run_start_epoch="$(date +%s)"

# ---- Change scoping (see the header): which static checks can be skipped ----------------------------------
# tree_manifest prints "<sha1>  <path>" (sha1sum format), sorted, for every file git knows or would add, from the
# repo root (this script cd'd there). Nothing is written to git: the index and object store are untouched. A file
# that is listed but gone from disk (deleted, not yet staged) is left out, which is how a deletion shows in a diff.
tree_manifest() {
  git ls-files -c -o --exclude-standard -z 2>/dev/null \
    | while IFS= read -r -d '' f; do [ -e "$f" ] && printf '%s\0' "$f"; done \
    | xargs -0 -r sha1sum 2>/dev/null \
    | LC_ALL=C sort
}

# Taken BEFORE any Maven step, so a file edited while the gate runs is not recorded as proven by this run.
# The stamp lives in LOG_DIR: the purge above removes only named logs, never this file, so it survives the next run.
GREEN_STAMP="${LOG_DIR}/last-green.manifest"
MANIFEST_START=""
SCOPING=0
CHANGED_PATHS=""
if [ "$RUN_UNIT" = 1 ]; then
  MANIFEST_START="$(mktemp "${LOG_DIR}/.manifest-start.XXXXXX")"
  tree_manifest > "$MANIFEST_START" || true
  # Scoping needs the build cache on (cache-less runs are the "run everything" ones) and a stamp to diff against.
  if [ "${#CACHE_MVN[@]}" -gt 0 ] && [ -s "$GREEN_STAMP" ]; then
    SCOPING=1
    # comm -3 keeps the lines unique to one side: an added, removed or modified file. A modified file appears
    # twice (old and new hash), hence sort -u after the hash column is stripped. Read line by line, never word-split.
    CHANGED_PATHS="$(comm -3 "$GREEN_STAMP" "$MANIFEST_START" | sed -e 's/^[[:space:]]*//' -e 's/^[0-9a-f]\{40\}  //' | LC_ALL=C sort -u)"
  fi
fi

# changed_matches <extended-regex>: 0 when a changed path matches, or when scoping is inactive (run the check).
changed_matches() {
  [ "$SCOPING" = 1 ] || return 0
  grep -Eq -- "$1" <<< "$CHANGED_PATHS"
}

outcome_of() { [ "$1" -eq 0 ] && echo passed || echo failed; }

# Format a duration (seconds) as "Xm YYs".
fmt_dur() { printf '%dm %02ds' $(( $1 / 60 )) $(( $1 % 60 )); }

# Run one maven step, tee to a log, record PASS/FAIL + elapsed + the
# test counts. $1=label  $2=logfile  rest=mvn args. STEP_PARTS names the parts of gate.json it is: NAME, or
# NAME=MODULE,... for IT modules (STEP_NOTE: a remark for each of them).
run_step() {
  local label="$1"; shift
  local log="$1"; shift
  echo ">>> ${label}"
  clean_zombies
  local t0 dur; t0="$(date +%s)"
  local rc took counts
  case "$OUTPUT_MODE" in
    file)
      mvn "$@" > "$log" 2>&1
      rc=$?
      ;;
    console)
      mvn "$@" 2>&1
      rc=$?
      ;;
    both)
      mvn "$@" 2>&1 | tee "$log"
      rc=${PIPESTATUS[0]}
      ;;
  esac
  last_step_rc="$rc"
  took=$(( $(date +%s) - t0 )); dur="$(fmt_dur "$took")"
  # Counted from the test reports of every module: Maven's last "Tests run" line is one module's only
  counts="$(gate step "${STEP_PARTS}" --log "$log" --since "$t0" --rc "$rc" --seconds "$took" --note "${STEP_NOTE:-}")"
  if [ "$rc" -eq 0 ]; then
    local summary="$counts"
    # Build-cache note: modules restored from the cache ran no tests this time; "built" ran for real.
    local restored built cache_note=""
    restored="$(grep -c 'Found cached build, restoring' "$log" 2>/dev/null)"
    built="$(grep -c 'Local build was not found by checksum' "$log" 2>/dev/null)"
    if [ "${restored:-0}" -gt 0 ] || [ "${built:-0}" -gt 0 ]; then
      cache_note="   cache: ${restored:-0} restored, ${built:-0} built"
    fi
    echo "PASS  ${label}  [${dur}]   ${summary}${cache_note}" | tee -a "$REPORT"
  else
    overall_rc=1
    local fails
    fails="$(grep -E 'Tests run:.*(Failures: [1-9]|Errors: [1-9])|BUILD FAILURE' "$log" 2>/dev/null | head -5)"
    echo "FAIL  ${label}  [${dur}]   ${counts}" | tee -a "$REPORT"
    [ -n "$fails" ] && echo "${fails}" | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${log})" | tee -a "$REPORT"
  fi
}

# The blue/green end-to-end (bin/e2e/bluegreen-e2e.sh): not a Maven module, so not run_step. Reported like
# the compat check; its own evidence (step timings, read logs) is in target/bluegreen-e2e-logs/.
run_bluegreen_e2e() {
  echo ">>> E2E: blue/green (bin/e2e/bluegreen-e2e.sh)"
  local log="${LOG_DIR}/e2e-bluegreen.log" t0 rc=0 dur
  t0="$(date +%s)"
  local img_env=()
  [ -n "${GATE_IMAGE:-}" ] && img_env=("BGE2E_IMAGE=${GATE_IMAGE}")
  case "$OUTPUT_MODE" in
    console) env "${img_env[@]}" bin/e2e/bluegreen-e2e.sh 2>&1 </dev/null || rc=$? ;;
    both)    env "${img_env[@]}" bin/e2e/bluegreen-e2e.sh 2>&1 </dev/null | tee "$log"; rc=${PIPESTATUS[0]} ;;
    *)       env "${img_env[@]}" bin/e2e/bluegreen-e2e.sh > "$log" 2>&1 </dev/null || rc=$? ;;
  esac
  local took=$(( $(date +%s) - t0 )); dur="$(fmt_dur "$took")"
  gate part bluegreen "$(outcome_of "$rc")" --seconds "$took"
  if [ "$rc" -eq 0 ]; then
    echo "PASS  E2E: blue/green  [${dur}]" | tee -a "$REPORT"
  else
    overall_rc=1
    echo "FAIL  E2E: blue/green (exit ${rc})  [${dur}]" | tee -a "$REPORT"
    [ -f "$log" ] && grep -E '^(FAIL|  - )|RESULT' "$log" | tail -12 | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${log}; evidence: target/bluegreen-e2e-logs/)" | tee -a "$REPORT"
  fi
}

start_ts="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
echo "Wikantik test suite — started ${start_ts}" | tee -a "$REPORT"
if [ "$SCOPING" = 1 ]; then
  echo "Scope: $(grep -c . <<< "$CHANGED_PATHS") path(s) changed since the last green gate" | tee -a "$REPORT"
fi

# 0 when the unit phase was skipped (--it): that flag's contract is "assumes --unit
# ran", so the caller is asserting the artifacts are already installed.
unit_phase_rc=0

if [ "$RUN_UNIT" = 1 ]; then
  # Parallel unit reactor: compile all, run unit tests, install artifacts (incl. WAR).
  STEP_PARTS="unit=." run_step "Phase 1: unit reactor (-T ${UNIT_PARALLELISM}, ${UNIT_FORKS} test JVMs per forking module, -DskipITs)" "${LOG_DIR}/phase1-unit.log" \
    clean install -T "${UNIT_PARALLELISM}" "-Dwikantik.surefire.forkCount=${UNIT_FORKS}" "${FORK_CPU_MVN[@]}" -DskipITs -Dtests.requireDocker=true "${FUZZ_MVN[@]}" "${CACHE_MVN[@]}"
  unit_phase_rc="$last_step_rc"
fi

# Static checks: CI runs both of these on every push, so a run that skips them
# can pass here and still turn Quality Gates red. They follow Phase 1 because the
# PMD goal resolves sibling modules from ~/.m2, which only holds this tree's
# jars once Phase 1 has installed them; after a failed Phase 1 it would be
# checking against the previous build's, so it is skipped then.
if [ "$RUN_UNIT" = 1 ] && [ "$unit_phase_rc" -eq 0 ]; then
  if changed_matches '(\.java$|(^|/)pom\.xml$|^build-support/|^\.mvn/|^bin/run-tests\.sh$)'; then
    STEP_PARTS=pmd run_step "Static: PMD complexity ratchet" "${LOG_DIR}/static-pmd.log" \
      -B -fae pmd:check -Pcomplexity-gate
    if [ "$last_step_rc" -ne 0 ]; then
      grep 'PMD Failure' "${LOG_DIR}/static-pmd.log" | sed 's/^\[WARNING\] /        /' | tee -a "$REPORT"
    fi
  else
    gate part pmd not_run --reason "no Java or pom change since the last run of the whole gate that passed"
    echo "SKIP  Static: PMD complexity ratchet — no Java or pom change since the last green gate" | tee -a "$REPORT"
  fi

  # "Expand, then contract": a tag is cut from this tree, and the rule can no longer be applied to it afterwards.
  echo ">>> Static: migration contract"
  contract_log="${LOG_DIR}/static-migration-contract.log"
  t0="$(date +%s)"
  if bash bin/tests/test-migration-contract.sh > "$contract_log" 2>&1 </dev/null; then
    gate part migration-contract passed --seconds $(( $(date +%s) - t0 ))
    echo "PASS  Static: migration contract" | tee -a "$REPORT"
  else
    overall_rc=1
    gate part migration-contract failed --seconds $(( $(date +%s) - t0 ))
    echo "FAIL  Static: migration contract" | tee -a "$REPORT"
    tail -5 "$contract_log" | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${contract_log})" | tee -a "$REPORT"
  fi

  echo ">>> Static: npm audit (wikantik-frontend)"
  audit_log="${LOG_DIR}/static-npm-audit.log"
  t0="$(date +%s)"
  audit_rc=0; audit_args=()
  [ "$STRICT_AUDIT" = 1 ] && audit_args=(--strict)
  ( cd wikantik-frontend && npm audit ) > "$audit_log" 2>&1 || audit_rc=$?
  gate audit "${audit_args[@]}" --log "$audit_log" --rc "$audit_rc" --seconds $(( $(date +%s) - t0 ))
  if [ "$audit_rc" -eq 0 ]; then
    echo "PASS  Static: npm audit" | tee -a "$REPORT"
  elif [ "$STRICT_AUDIT" = 1 ]; then
    overall_rc=1
    echo "FAIL  Static: npm audit (--all fails on advisories; CI's Quality Gates will too)" | tee -a "$REPORT"
    grep -B1 '^Severity:' "$audit_log" | grep -v '^--$' | head -20 | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${audit_log})" | tee -a "$REPORT"
  else
    echo "WARN  Static: npm audit — advisories found; CI's Quality Gates will fail until they are fixed" | tee -a "$REPORT"
    grep -B1 '^Severity:' "$audit_log" | grep -v '^--$' | head -20 | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${audit_log})" | tee -a "$REPORT"
  fi

  # The frontend lint and unit suite — what CI's Quality Gates run. Maven never runs either, so without these
  # steps this local gate passed with a red frontend. Two vitest suites read docs/wikantik-pages/, hence that path.
  # The coverage ratchet (vite.config.js thresholds) is the release gate's: --all runs it, as does CI.
  if changed_matches '^(wikantik-frontend/|docs/wikantik-pages/|bin/run-tests\.sh$)'; then
    echo ">>> Static: eslint (wikantik-frontend)"
    eslint_log="${LOG_DIR}/static-eslint.log"; t0="$(date +%s)"
    # --cache re-lints only files whose content (not mtime: a checkout touches files) or config changed; the cache
    # lives in node_modules, so a fresh install starts clean.
    if ( cd wikantik-frontend && npx --no-install eslint . --cache --cache-strategy content \
           --cache-location node_modules/.cache/eslint/ ) > "$eslint_log" 2>&1; then
      gate part eslint passed --seconds $(( $(date +%s) - t0 ))
      echo "PASS  Static: eslint" | tee -a "$REPORT"
    else
      overall_rc=1
      gate part eslint failed --seconds $(( $(date +%s) - t0 ))
      echo "FAIL  Static: eslint" | tee -a "$REPORT"
      grep -E 'error' "$eslint_log" | head -20 | sed 's/^/        /' | tee -a "$REPORT"
      echo "        (log: ${eslint_log})" | tee -a "$REPORT"
    fi

    vitest_log="${LOG_DIR}/static-vitest.log"
    vitest_label="vitest"; vitest_args=()
    if [ "$STRICT_AUDIT" = 1 ]; then vitest_label="vitest --coverage"; vitest_args=(--coverage); fi
    echo ">>> Static: ${vitest_label} (wikantik-frontend)"
    t0="$(date +%s)"; vitest_rc=0
    ( cd wikantik-frontend && npx --no-install vitest run "${vitest_args[@]}" "--maxWorkers=${VITEST_WORKERS}" ) > "$vitest_log" 2>&1 || vitest_rc=$?
    gate vitest "${vitest_args[@]}" --log "$vitest_log" --rc "$vitest_rc" --seconds $(( $(date +%s) - t0 ))
    if [ "$vitest_rc" -eq 0 ]; then
      echo "PASS  Static: ${vitest_label} ($(grep -Eo 'Tests +[0-9]+ passed' "$vitest_log" | tail -1))" | tee -a "$REPORT"
    else
      overall_rc=1
      echo "FAIL  Static: ${vitest_label}" | tee -a "$REPORT"
      grep -E 'FAIL|ERROR: Coverage|×' "$vitest_log" | head -20 | sed 's/^/        /' | tee -a "$REPORT"
      echo "        (log: ${vitest_log})" | tee -a "$REPORT"
    fi
  else
    gate part eslint,vitest not_run --reason "no frontend change since the last run of the whole gate that passed"
    echo "SKIP  Static: eslint — no frontend change since the last green gate" | tee -a "$REPORT"
    echo "SKIP  Static: vitest — no frontend change since the last green gate" | tee -a "$REPORT"
  fi
fi

# The parts that follow are skipped after a failed Phase 1, whichever of them this run has.
if [ "$unit_phase_rc" -ne 0 ]; then
  gate part pmd,migration-contract,npm-audit,eslint,vitest,vitest-coverage,gate-image,it-custom-jdbc,it-custom-jdbc-editor,it-rest,it-sso,it-dense,it-scim-fullloop,it-custom-jdbc-collab,it-custom-jdbc-editor-collab,it-ha,compat,bluegreen \
    not_run --reason "the unit phase failed, so this tree's artifacts were not installed"
fi

# Phase 1 starts with `clean` and ends with `install`. If it fails, THIS tree's
# artifacts were never installed — but the previous build's still sit in ~/.m2, so
# the IT modules (which resolve deps from there, deliberately without -am) happily
# run against stale jars and report PASS/FAIL for code that is not what you just
# changed. That is worse than no result at all: it sends you chasing IT failures
# that are really Phase-1 fallout, or hands you a green IT phase for code that
# never compiled. Skip instead.
if [ "$RUN_IT" = 1 ] && [ "$unit_phase_rc" -ne 0 ]; then
  {
    echo "SKIP  IT phase — Phase 1 failed, so this tree's artifacts were never installed."
    echo "        The IT modules resolve from ~/.m2 and would silently test the PREVIOUS"
    echo "        build's jars. Fix the unit failures and re-run."
    echo "        To run the ITs against artifacts you have installed yourself:"
    echo "            mvn clean install -DskipTests -T 1C && bin/run-tests.sh --it --parallel ${IT_PARALLELISM}"
  } | tee -a "$REPORT"
  RUN_IT=0
fi

# A packaged WAR that silently drops a wikantik module jar (e.g. a stray
# <scope>test</scope> on an otherwise-transitive compile dependency in
# wikantik-war/pom.xml, which demotes it out of the WAR via nearest-wins
# mediation) deploys fine at build time but 404s on every request once Tomcat
# can't resolve its classes — a whole IT phase of failures for one packaging
# bug. Catch it here, once, before spending that phase on it.
if [ "$RUN_IT" = 1 ]; then
  war_file="$(find "$HOME/.m2/repository/com/wikantik/wikantik-war" -name '*.war' -printf '%T@ %p\n' 2>/dev/null | sort -n | tail -1 | cut -d' ' -f2-)"
  # Listed once into a variable, not piped straight into `grep -q`: with
  # pipefail, `grep -q` exiting on its first match sends unzip a SIGPIPE, and
  # pipefail then reports the *pipeline* as failed even though the match was
  # found — a false "missing jar" on every green run.
  war_listing="$( [ -n "$war_file" ] && unzip -l "$war_file" 2>/dev/null )"
  if [ -z "$war_file" ] || ! grep -q 'WEB-INF/lib/wikantik-util-[^/]*\.jar' <<< "$war_listing" \
      || ! grep -q 'WEB-INF/lib/wikantik-main-[^/]*\.jar' <<< "$war_listing"; then
    {
      echo "SKIP  IT phase — WAR is missing a wikantik module jar — check dependency scopes in wikantik-war/pom.xml"
      echo "        Checked: ${war_file:-<no WAR found under ~/.m2/repository/com/wikantik/wikantik-war>}"
    } | tee -a "$REPORT"
    gate part it-custom-jdbc,it-custom-jdbc-editor,it-rest,it-sso,it-dense not_run --reason "the WAR is missing a wikantik module jar"
    overall_rc=1   # a run that could not do its IT phase has not passed
    RUN_IT=0
  fi
fi

# --all: build ONE image of this checkout for the Docker suites (compat, blue/green) from the WAR Phase 1 just
# built and tested: the Dockerfile's runtime stage plus that WAR (docker/Dockerfile.prebuilt-war), not a second
# Maven build inside Docker, so both suites test the code that just passed Phase 1 rather than whatever
# wikantik:latest happens to be. Tags are per checkout and overwritten by the next run (the base is kept as
# the layer cache). No image (Phase 1 failed, or the build failed): compat builds from source and blue/green
# uses wikantik:latest, warning when it is stale.
GATE_IMAGE=""
build_gate_image() {
  local id base img log ctx t0 rc=0 dur
  id="$(printf '%s' "$REPO_DIR" | cksum | cut -d' ' -f1)"
  base="wikantik:gate-base-${id}"; img="wikantik:gate-${id}"
  log="${LOG_DIR}/gate-image.log"
  local war="${REPO_DIR}/wikantik-war/target/Wikantik.war"
  echo ">>> Gate image ${img} (Phase 1's WAR on the runtime stage; for compat and blue/green)"
  t0="$(date +%s)"
  ctx="$(mktemp -d)"
  (
    [ -f "$war" ] || { echo "missing ${war}"; exit 1; }
    # chmod: files the image's own build stage would make 644/755, whatever this checkout's umask is
    sh "${REPO_DIR}/docker/unpack-war.sh" "$war" "${ctx}/war" && chmod -R u=rwX,go=rX "$ctx" \
      && docker build --rm --force-rm --target runtime -t "$base" "$REPO_DIR" \
      && docker build --rm --force-rm -f "${REPO_DIR}/docker/Dockerfile.prebuilt-war" --build-arg BASE="$base" -t "$img" "${ctx}/war"
  ) > "$log" 2>&1 || rc=$?
  rm -rf "$ctx"
  local took=$(( $(date +%s) - t0 )); dur="$(fmt_dur "$took")"
  gate part gate-image "$(outcome_of "$rc")" --seconds "$took"
  if [ "$rc" -eq 0 ]; then
    GATE_IMAGE="$img"
    echo "PASS  Gate image  [${dur}]   ${img}" | tee -a "$REPORT"
  else
    overall_rc=1
    echo "FAIL  Gate image  [${dur}]   (compat builds from source; blue/green uses wikantik:latest)" | tee -a "$REPORT"
    tail -5 "$log" | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${log})" | tee -a "$REPORT"
  fi
}
if { [ "$RUN_COMPAT" = 1 ] || [ "$RUN_BLUEGREEN" = 1 ]; } && [ "$RUN_UNIT" = 1 ] && [ "$unit_phase_rc" -eq 0 ]; then
  build_gate_image
fi

# Only start the shared embedder for a run that actually needs it: the full
# IT phase, or a single-module run of the dense module specifically. Other
# --module runs (rest, sso, custom-jdbc, scim-fullloop, ha)
# have nothing to do with embeddings — starting it for e.g. --fullloop would
# add up to the full embed_start readiness budget (EMBED_READY_TRIES x
# EMBED_READY_SLEEP, above) of dead wait for no reason.
if [ "$RUN_IT" = 1 ] || [ "$ONE_MODULE" = "$DENSE_MODULE" ]; then
  embed_preclean         # sweep a leftover container from a previously killed run
  embed_start || true   # the dense module fails loudly on its own if this did not work
  EMBED_UP=1              # on_exit stops it
  trap 'handle_embed_signal INT'  INT
  trap 'handle_embed_signal TERM' TERM
fi

# it_parts MODULE_PATH...: the STEP_PARTS of these IT modules. With --collab the browser suites are the collab parts.
it_parts() {
  local m short out=""
  for m in "$@"; do
    short="${m##*wikantik-it-test-}"
    case "${COLLAB}:${short}" in 1:custom-jdbc*) out+=",it-${short}-collab=${m}" ;; *) out+=",it-${short}=${m}" ;; esac
  done
  echo "${out#,}"
}
STEP_NOTE=""
[ "$COLLAB" = 1 ] && STEP_NOTE="with collaborative editing on (--collab)"

if [ "$RUN_IT" = 1 ]; then
  if [ "$IT_PARALLELISM" -gt 1 ] 2>/dev/null; then
    # Single parallel reactor over all IT modules. Each module reserves its own
    # ports + container name, so -T N cannot collide. -fae so every module runs
    # even if one fails. -pl <all four>, NO -am (deps already installed by
    # Phase 1), so the ~6000 unit tests are not re-run.
    it_pl="$(IFS=,; echo "${IT_MODULES[*]}")"
    STEP_PARTS="$(it_parts "${IT_MODULES[@]}")" run_step "IT (parallel x${IT_PARALLELISM})" "${LOG_DIR}/it-parallel.log" \
      clean install -Pintegration-tests -fae -T "${IT_PARALLELISM}" "${EMBED_MVN_OPT}" "${COLLAB_MVN[@]}" "${CACHE_MVN[@]}" -pl "$it_pl"
  else
    for mod in "${IT_MODULES[@]}"; do
      # -pl <module> WITHOUT -am: deps resolve from the Phase-1 install, so unit
      # tests are not re-run. Sequential (default). -fae within the module.
      STEP_PARTS="$(it_parts "$mod")" run_step "IT: ${mod}" "${LOG_DIR}/it-$(basename "$mod").log" \
        clean install -Pintegration-tests -fae "${EMBED_MVN_OPT}" "${COLLAB_MVN[@]}" "${CACHE_MVN[@]}" -pl "$mod"
    done
  fi
elif [ "$ONE_MODULE" = "bluegreen" ]; then
  run_bluegreen_e2e
elif [ -n "$ONE_MODULE" ]; then
  mod="wikantik-it-tests/wikantik-it-test-${ONE_MODULE}"
  [ -d "$mod" ] || { echo "no such IT module: $mod" >&2; exit 2; }
  if [ "$ONE_MODULE" = "scim-fullloop" ]; then
    STEP_PARTS="$(it_parts "$mod")" run_step "IT: ${mod} (full-loop)" "${LOG_DIR}/it-${ONE_MODULE}.log" \
      clean install -Pintegration-tests,scim-fullloop -fae -pl "$mod"
  elif [ "$ONE_MODULE" = "ha" ]; then
    STEP_PARTS="$(it_parts "$mod")" run_step "IT: ${mod} (lease mode)" "${LOG_DIR}/it-${ONE_MODULE}.log" \
      clean install -Pintegration-tests,ha -fae -pl "$mod"
  else
    STEP_PARTS="$(it_parts "$mod")" run_step "IT: ${mod}" "${LOG_DIR}/it-${ONE_MODULE}.log" \
      clean install -Pintegration-tests -fae "${EMBED_MVN_OPT}" "${COLLAB_MVN[@]}" "${CACHE_MVN[@]}" -pl "$mod"
  fi
fi

# ---- --all: the opt-in suites, in two lanes ------------------------------------------------------------
# Lane A (Maven, one after another: two Maven runs on one checkout corrupt each other, and run_step's zombie
# sweep kills this checkout's Maven JVMs): the Authentik full-loop, the collab pass of the browser suite, then
# the lease-mode HA module LAST, so its real lease waits overlap lane B as little as possible.
# Lane B (Docker scripts, no Maven): compat, then the blue/green end-to-end. Each Docker suite owns its names
# and ports (compat: run-unique suffixes and random ports; blue/green: project wikantik-bge2e on 18090).
# Lane B runs in the background with its output in ${LOG_DIR}/lane-docker.log; both lanes write the report.

run_fullloop() {
  # The heavy multi-container Authentik stack, never folded into --parallel. --fullloop alone runs ONLY
  # this, via ONE_MODULE above.
  local fl_mod="wikantik-it-tests/wikantik-it-test-scim-fullloop"
  if [ -d "$fl_mod" ]; then
    STEP_PARTS="$(it_parts "$fl_mod")" run_step "IT: ${fl_mod} (full-loop)" "${LOG_DIR}/it-scim-fullloop.log" \
      clean install -Pintegration-tests,scim-fullloop -fae -pl "$fl_mod"
  else
    echo "no such IT module: $fl_mod" >&2; overall_rc=1
  fi
}

run_collab_pass() {
  # One extra collab-mode pass of the browser suite (R9), unless the whole run is already --collab. The suite is
  # two modules (the editor group and the rest). They run in ONE -T 2 reactor, as they do in the parallel IT phase:
  # each reserves its own ports and database container, and one Maven process is what this checkout allows.
  local cj_pl="wikantik-it-tests/wikantik-it-test-custom-jdbc,wikantik-it-tests/wikantik-it-test-custom-jdbc-editor"
  STEP_PARTS="$(COLLAB=1 it_parts ${cj_pl//,/ })" run_step "IT: custom-jdbc + custom-jdbc-editor (collab, parallel x2)" "${LOG_DIR}/it-custom-jdbc-collab.log" \
    clean install -Pintegration-tests -fae -T 2 "${EMBED_MVN_OPT}" "-Dit.collab.jvmargs=${COLLAB_FLAGS}" "-Dit.collab=true" -pl "$cj_pl"
}

run_ha() {
  # Starts and kills its own two wikis and waits out real lease expiries (~5 min). --module ha alone runs
  # ONLY this, via ONE_MODULE above.
  local ha_mod="wikantik-it-tests/wikantik-it-test-ha"
  if [ -d "$ha_mod" ]; then
    STEP_PARTS="$(it_parts "$ha_mod")" run_step "IT: ${ha_mod} (lease mode)" "${LOG_DIR}/it-ha.log" \
      clean install -Pintegration-tests,ha -fae -pl "$ha_mod"
  else
    echo "no such IT module: $ha_mod" >&2; overall_rc=1
  fi
}

# The previous release must still run on what this build leaves in the database and the page folder (A4).
# Exit 2 (could not run: no image, no Docker, build failed) is a failure: a release must not pass by skipping it.
run_compat() {
  echo ">>> Compat: previous version (bin/compat-check.sh)"
  local compat_log="${LOG_DIR}/compat-check.log" compat_t0 compat_rc=0 compat_dur compat_why img_env=()
  [ -n "${GATE_IMAGE:-}" ] && img_env=("COMPAT_NEW_IMAGE=${GATE_IMAGE}")
  compat_t0="$(date +%s)"
  case "$OUTPUT_MODE" in
    console) env "${img_env[@]}" bin/compat-check.sh 2>&1 || compat_rc=$? ;;
    both)    env "${img_env[@]}" bin/compat-check.sh 2>&1 | tee "$compat_log"; compat_rc=${PIPESTATUS[0]} ;;
    *)       env "${img_env[@]}" bin/compat-check.sh > "$compat_log" 2>&1 || compat_rc=$? ;;
  esac
  local took=$(( $(date +%s) - compat_t0 )); compat_dur="$(fmt_dur "$took")"
  if [ "$compat_rc" -eq 2 ]; then gate part compat failed --seconds "$took" --reason "it could not run (bin/compat-check.sh exit 2)"
  else gate part compat "$(outcome_of "$compat_rc")" --seconds "$took"; fi
  if [ "$compat_rc" -eq 0 ]; then
    echo "PASS  Compat: previous version  [${compat_dur}]" | tee -a "$REPORT"
  else
    overall_rc=1
    if [ "$compat_rc" -eq 2 ]; then compat_why="could not run"; else compat_why="incompatible"; fi
    echo "FAIL  Compat: previous version (${compat_why}, exit ${compat_rc})  [${compat_dur}]" | tee -a "$REPORT"
    [ -f "$compat_log" ] && tail -5 "$compat_log" | sed 's/^/        /' | tee -a "$REPORT"
    echo "        (log: ${compat_log})" | tee -a "$REPORT"
  fi
}

lane_maven() {
  [ "$RUN_FULLLOOP" = 1 ] && run_fullloop
  [ "$RUN_FULLLOOP" = 1 ] && [ "$COLLAB" = 0 ] && run_collab_pass
  [ "$RUN_HA" = 1 ] && run_ha
  return 0
}
lane_docker() {
  [ "$RUN_COMPAT" = 1 ] && run_compat
  [ "$RUN_BLUEGREEN" = 1 ] && run_bluegreen_e2e
  return 0
}

lane_a_work=0; lane_b_work=0
{ [ "$RUN_FULLLOOP" = 1 ] || [ "$RUN_HA" = 1 ]; } && lane_a_work=1
{ [ "$RUN_COMPAT" = 1 ] || [ "$RUN_BLUEGREEN" = 1 ]; } && lane_b_work=1
# Same reason as the IT phase's skip above: after a failed Phase 1 the Maven suites resolve the PREVIOUS
# build's jars from ~/.m2 and the Docker suites would test a tree that did not pass its own unit tests.
if [ "$RUN_UNIT" = 1 ] && [ "$unit_phase_rc" -ne 0 ] && { [ "$lane_a_work" = 1 ] || [ "$lane_b_work" = 1 ]; }; then
  echo "SKIP  opt-in suites (full-loop, collab pass, ha, compat, blue/green) — Phase 1 failed." | tee -a "$REPORT"
  lane_a_work=0; lane_b_work=0
fi
if [ "$lane_a_work" = 1 ] && [ "$lane_b_work" = 1 ]; then
  lane_b_log="${LOG_DIR}/lane-docker.log"
  echo ">>> Lane B (compat, blue/green) runs alongside lane A; its output: ${lane_b_log}"
  ( overall_rc=0; lane_docker; exit "$overall_rc" ) > "$lane_b_log" 2>&1 </dev/null &
  lane_b_pid=$!
  lane_maven
  wait "$lane_b_pid" || overall_rc=1
else
  [ "$lane_a_work" = 1 ] && lane_maven
  [ "$lane_b_work" = 1 ] && lane_docker
fi

# Stamp a fully green run of the whole gate: unit AND IT phases ran here (RUN_IT is 0 again when the IT phase was
# skipped for a failed Phase 1 or a bad WAR), and no --module/--fullloop narrowed it. The manifest recorded is the
# one taken at the start. Written to a temp file and moved, so a killed run never leaves a half-written stamp.
if [ "$overall_rc" = 0 ] && [ "$RUN_UNIT" = 1 ] && [ "$RUN_IT" = 1 ] && [ -z "$ONE_MODULE" ] \
   && [ -s "${MANIFEST_START:-}" ]; then
  mv -f "$MANIFEST_START" "$GREEN_STAMP"
fi
[ -n "$MANIFEST_START" ] && rm -f "$MANIFEST_START"

total_dur="$(fmt_dur $(( $(date +%s) - run_start_epoch )) )"
echo "Wikantik test suite — finished $(date -u +%Y-%m-%dT%H:%M:%SZ) (started ${start_ts})" | tee -a "$REPORT"
echo "Total runtime: ${total_dur}" | tee -a "$REPORT"
echo "---------- SUMMARY ----------"
cat "$REPORT"
[ "$overall_rc" = 0 ] && echo "RESULT: ALL PASSED" || echo "RESULT: FAILURES (see above)"
echo "TOTAL RUNTIME: ${total_dur}"
run_dir="$GATE_RUN_DIR"
gate_end "$(outcome_of "$overall_rc")"
[ -n "$run_dir" ] && echo "RUN REPORT: ${run_dir}/gate.json"
exit "$overall_rc"
