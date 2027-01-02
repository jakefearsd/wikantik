#!/usr/bin/env bash
# Tests for bin/remote.sh (deploy, rollback, restore, status, schema check, pg handoff hints, LOCAL_ENV_FILE) in
# both topologies, and for the prod compose changes it depends on. Nothing leaves this machine.
#
# Three styles, all against a COPY of remote.sh in a scratch sandbox with a made-up remote.env
# (REMOTE_HOST=test.example.invalid; the real remote.env and .env are never read):
#   - dry-run: remote.sh --dry-run prints each ssh/rsync command instead of running it; the output is grepped.
#     For the single topology it is compared exactly with the recorded traces in bin/tests/remote-single-traces/
#     (<subcommand>.trace, the dry-run output with the sandbox path replaced by @SANDBOX@ and the lines that ship
#     the blue/green tooling removed); to change one on purpose, replace it with the new `_trace` output.
#   - stubbed run: PATH-first stubs `docker` (a tag table: save/load/tag/image/inspect/run/compose/rmi, no daemon),
#     `ssh` (runs the remote command LOCALLY with bash -c, except flock, `bash -s` pruning and the knobs
#     PROBE_FAIL/DROP_SSH/PRUNE_RC, which it answers), `rsync` (logs its argv, copies nothing), `curl` (exit
#     $CURL_RC, the health check) and a logging container.sh/bluegreen.sh in the sandbox repo. They record call
#     order in order.log; each case sets the knobs it needs (CHECK_RC, TEST_RCS, BG, NOIMAGE, ...) in its environment.
#     The stubs do not model a registry, image layers, real health or a real database.
#   - real `docker compose config` on the checked-in compose files, with an empty scratch .env (see below);
#     it renders configuration only and never starts a container.
# Usage: bin/tests/test-remote.sh   Output: `ok:` per case; the first failure exits 1. Needs docker with compose.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

# Track tmpdirs created by with_fake_env so fail()/exit paths still clean up.
WITH_FAKE_ENV_TMPS=()
_cleanup_fake_envs() {
    local d
    for d in "${WITH_FAKE_ENV_TMPS[@]+"${WITH_FAKE_ENV_TMPS[@]}"}"; do
        if [[ -n "${d}" && -d "${d}" ]]; then rm -rf "${d}"; fi
    done
    return 0
}
trap _cleanup_fake_envs EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# --- hermetic stand-in for the real docker-compose.yml's `env_file: .env` ---
#
# docker-compose.yml declares `env_file: .env` on the wikantik service.
# `.env` is gitignored and only exists on a machine that has already run
# `deploy-local.sh` once, so the real `docker compose config` checks below
# fail on a fresh clone (and in CI) with "env file ... not found". This suite
# must not depend on that, and must never go near a developer's real `.env`:
# it holds live secrets (POSTGRES_PASSWORD, etc.).
#
# `--env-file` on the CLI does NOT satisfy `env_file:` — it only feeds
# `${VAR}` substitution inside the YAML. What does work: `env_file:` (like
# every other relative path in a compose file, and like the `.env` used for
# variable substitution) resolves against the PROJECT DIRECTORY, not against
# the directory of the compose file that declares it. So pointing
# --project-directory at a scratch dir holding a throwaway empty `.env`
# satisfies it while still validating the REAL compose files in place — no
# copies, no overlay patching, nothing that could drift from what ships.
#
# The one consequence to be aware of: every relative path in the compose file
# now resolves against that scratch dir, so a declared `context: .` surfaces
# as ${COMPOSE_TMP}. The build-context assertion below relies on exactly that
# — see the comment there.
COMPOSE_TMP="$(mktemp -d)"
WITH_FAKE_ENV_TMPS+=("${COMPOSE_TMP}")
: > "${COMPOSE_TMP}/.env"

make_fake_remote_env() {
    local dir="$1"
    cat > "${dir}/remote.env" <<EOF
REMOTE_HOST=test.example.invalid
REMOTE_USER=tester
REMOTE_REPO_DIR=/tmp/repo
REMOTE_PAGES_DIR=/tmp/pages
REMOTE_BACKUP_DIR=/tmp/backups
SSH_CONTROL_DIR=/tmp/cm
EOF
}

# with_fake_env BODY_FN [ARGS...]
#
# Provisions a sandbox containing a copy of bin/remote.sh and a fake
# remote.env, then invokes BODY_FN with FAKE_ENV set to the sandbox dir.
# Tmpdir is cleaned up on RETURN (success path) and via the global EXIT
# trap (covers fail()/exit paths in BODY_FN).
with_fake_env() {
    local body_fn="$1"; shift
    local tmp; tmp="$(mktemp -d)"
    WITH_FAKE_ENV_TMPS+=("${tmp}")
    # Cleanup-on-return — survives normal exits from BODY_FN. The EXIT
    # trap catches fail()/set -e bailouts.
    # shellcheck disable=SC2064  # expand now: the RETURN trap must remove this call's directory
    trap "rm -rf '${tmp}'" RETURN
    mkdir -p "${tmp}/bin"
    cp bin/remote.sh bin/prune-releases.sh "${tmp}/bin/"
    make_fake_remote_env "${tmp}"
    FAKE_ENV="${tmp}" "${body_fn}" "$@"
}

# --- compose: prod pages must bind-mount a host path ---
test_prod_pages_bind_mount() {
    local out
    out="$(WIKANTIK_PAGES_DIR=/srv/wikantik/pages BACKUP_DIR=/srv/wikantik/backups \
           docker compose --project-directory "${COMPOSE_TMP}" \
           -f docker-compose.yml -f docker-compose.prod.yml config 2>/dev/null)" \
        || fail "docker compose config rejected prod overlay"
    echo "${out}" | grep -E '^\s+source: /srv/wikantik/pages' >/dev/null \
        || fail "prod overlay did not expand WIKANTIK_PAGES_DIR into a bind mount"
    echo "${out}" | grep -E 'wikantik-pages' >/dev/null \
        && fail "prod overlay still references the wikantik-pages named volume"
    ok "prod compose binds host pages dir"
}

test_prod_pages_bind_mount

# --- compose: the base compose must carry the wikantik build context ---
# Both `container.sh build` and `remote.sh deploy` build against the *base* compose (docker-compose.yml), so a
# base with no wikantik `build:` makes the build a silent no-op ("No services to build") that ships a stale image.
test_base_compose_has_wikantik_build() {
    local out
    # Asserting the context resolves to ${COMPOSE_TMP} is NOT a tautology: the
    # scratch dir is only the project directory, never written into the compose
    # file. A relative `context: .` in the real docker-compose.yml is the only
    # thing that can produce it, so deleting the `build:` block drops the line
    # entirely and this fails — verified against a build-block-stripped copy.
    out="$(docker compose --project-directory "${COMPOSE_TMP}" \
           -f docker-compose.yml config 2>/dev/null)" \
        || fail "docker compose config rejected the base compose"
    grep -q "context: ${COMPOSE_TMP}" <<<"${out}" \
        || fail "base docker-compose.yml has no relative wikantik build context"
    ok "base compose carries the wikantik build context"
}
test_base_compose_has_wikantik_build

# --- compose: connection budget (two apps x pool + 20 <= max_connections) ---
# Rendered with `docker compose config` only (no container). Runs against the
# scratch project directory with an empty .env; no real .env is read.
POOL_SOURCE=wikantik-war/src/main/java/com/wikantik/boot/WikiDatabase.java
POOL_MAX_TOTAL="$(sed -n 's/.*"POSTGRES_POOL_MAX_TOTAL", "\([0-9]*\)".*/\1/p' "${POOL_SOURCE}" | head -1)"
[[ -n "${POOL_MAX_TOTAL}" ]] || fail "could not read the default pool size from ${POOL_SOURCE}"
db_command() { # db_command <render> -> the db service's command, one arg per line
    echo "$1" | awk '/^  db:/{d=1;next} d&&/^  [a-z]/{d=0} d&&/^    command:/{c=1;next} c&&/^      - /{sub(/^      - /,"");print;next} c{c=0}'
}
check_budget() { # check_budget <label> <render> [file set]
    local label="$1" cmd mc
    cmd="$(db_command "$2")"
    [[ -n "${cmd}" ]] || fail "${label}: db command not found in the rendered compose (${3:-$label files}); parser expects a block-list 'command:' under the db service"
    mc="$(echo "${cmd}" | sed -n 's/^"\?max_connections=\([0-9]*\)"\?$/\1/p')"
    [[ "${mc}" == "200" ]] || fail "${label}: db max_connections is '${mc}', want 200"
    (( 2 * POOL_MAX_TOTAL + 20 <= mc )) || fail "${label}: 2 x maxTotal(${POOL_MAX_TOTAL}) + 20 exceeds max_connections ${mc}"
    printf '%s' "${cmd}"
}
test_connection_budget() {
    local prod cloud
    prod="$(WIKANTIK_PAGES_DIR=/srv/wikantik/pages BACKUP_DIR=/srv/wikantik/backups \
            docker compose --project-directory "${COMPOSE_TMP}" \
            -f docker-compose.yml -f docker-compose.prod.yml config 2>/dev/null)" \
        || fail "docker compose config rejected prod overlay"
    local pc; pc="$(check_budget prod "${prod}" "docker-compose.yml + docker-compose.prod.yml")"
    for want in shared_buffers=256MB work_mem=32MB maintenance_work_mem=128MB; do
        grep -qx "${want}" <<<"${pc}" || fail "prod db command lost ${want}"
    done
    cloud="$(WIKANTIK_IMAGE=example.invalid/wikantik:0 \
             docker compose --project-directory "${COMPOSE_TMP}" --profile bundled-db \
             -f docker-compose.yml -f docker-compose.cloud.yml config 2>/dev/null)" \
        || fail "docker compose config rejected cloud overlay"
    local cc; cc="$(check_budget cloud "${cloud}" "docker-compose.yml + docker-compose.cloud.yml, bundled-db")"
    [[ "$(echo "${cc}" | grep -c '^-c$')" == 1 ]] || fail "cloud db command should carry only max_connections, got: ${cc}"
    ok "prod and cloud bundled db allow max_connections=200 (2 x ${POOL_MAX_TOTAL} + 20 fits)"
}
test_connection_budget

test_stop_grace_period() {
    local prod cloud
    prod="$(WIKANTIK_PAGES_DIR=/srv/wikantik/pages BACKUP_DIR=/srv/wikantik/backups \
            docker compose --project-directory "${COMPOSE_TMP}" \
            -f docker-compose.yml -f docker-compose.prod.yml config 2>/dev/null)" \
        || fail "docker compose config rejected prod overlay"
    cloud="$(WIKANTIK_IMAGE=example.invalid/wikantik:0 \
             docker compose --project-directory "${COMPOSE_TMP}" --profile bundled-db \
             -f docker-compose.yml -f docker-compose.cloud.yml config 2>/dev/null)" \
        || fail "docker compose config rejected cloud overlay"
    local label render
    for label in prod cloud; do
        render="${!label}"
        echo "${render}" | awk '/^  wikantik:/{w=1;next} w&&/^  [a-z]/{w=0} w' | grep -qx '    stop_grace_period: 30s' \
            || fail "${label}: the wikantik service must set stop_grace_period: 30s (the audit drain needs up to 10 s)"
    done
    ok "prod and cloud give the wikantik service a 30 s stop grace period"
}
test_stop_grace_period

# --- remote.env.example documents all required vars ---
test_remote_env_example_complete() {
    [[ -f remote.env.example ]] || fail "remote.env.example missing"
    for var in REMOTE_HOST REMOTE_USER REMOTE_REPO_DIR REMOTE_PAGES_DIR REMOTE_BACKUP_DIR; do
        grep -q "^${var}=" remote.env.example \
            || fail "remote.env.example missing required var ${var}"
    done
    ok "remote.env.example documents required vars"
}

# --- .gitignore must ignore remote.env (not matched by .env.* glob) ---
test_gitignore_blocks_remote_env() {
    grep -qE '^/?remote\.env$' .gitignore \
        || fail ".gitignore does not block remote.env (the .env.* glob does NOT match it)"
    ok ".gitignore blocks remote.env"
}

test_remote_env_example_complete
test_gitignore_blocks_remote_env

# --- remote.sh exists, is executable, passes bash -n ---
test_remote_sh_present_and_parses() {
    [[ -x bin/remote.sh ]] || fail "bin/remote.sh missing or not executable"
    bash -n bin/remote.sh || fail "bin/remote.sh has syntax errors"
    ok "bin/remote.sh present and parses"
}

# --- --help prints the subcommand list ---
test_remote_sh_help_lists_subcommands() {
    local out
    out="$(bin/remote.sh --help 2>&1)" || fail "remote.sh --help returned non-zero"
    for sub in bootstrap deploy rollback up down restart logs shell psql migrate \
               status pages-push pages-pull backup-trigger backup-pull restore pg-upgrade pg-rollback; do
        grep -qw "${sub}" <<<"${out}" \
            || fail "--help did not mention subcommand ${sub}"
    done
    ok "--help lists all subcommands"
}

# --- missing remote.env produces a clear error (no ssh attempt) ---
_body_missing_env() {
    # with_fake_env populates remote.env; remove it to exercise the missing case.
    rm -f "${FAKE_ENV}/remote.env"
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" status 2>&1)" || exit_code=$?
    [[ "${exit_code}" -ne 0 ]] || fail "status with no remote.env returned 0; expected non-zero"
    grep -q "remote.env" <<<"${out}" \
        || fail "missing-env error did not mention remote.env: ${out}"
}
test_missing_env_clear_error() {
    with_fake_env _body_missing_env
    ok "missing remote.env yields a clear error"
}

# --- required var missing → clear error naming the var ---
_body_missing_required_var() {
    : > "${FAKE_ENV}/remote.env"     # truncate to empty
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" status 2>&1)" || exit_code=$?
    [[ "${exit_code}" -ne 0 ]] || fail "expected non-zero on empty remote.env"
    grep -q "REMOTE_HOST" <<<"${out}" \
        || fail "missing-var error did not name REMOTE_HOST: ${out}"
}
test_missing_required_var_clear_error() {
    with_fake_env _body_missing_required_var
    ok "missing REMOTE_HOST yields clear error"
}

test_remote_sh_present_and_parses
test_remote_sh_help_lists_subcommands
test_missing_env_clear_error
test_missing_required_var_clear_error

# --- dry-run for an arbitrary helper emits the ssh command without running ---
_body_helpers_emit_ssh() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run __selftest 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 0 ]] || fail "__selftest dry-run exit ${exit_code}: ${out}"
    grep -q "ControlMaster=auto" <<<"${out}" \
        || fail "_ssh did not include ControlMaster=auto: ${out}"
    grep -q "tester@test.example.invalid" <<<"${out}" \
        || fail "_ssh did not target REMOTE_USER@REMOTE_HOST: ${out}"
}
test_helpers_emit_ssh_with_controlmaster() {
    with_fake_env _body_helpers_emit_ssh
    ok "_ssh helper emits ControlMaster and target"
}
test_helpers_emit_ssh_with_controlmaster

_body_passthrough_dry_run() {
    local out
    for cmd in up down restart "logs -f" "shell" "psql -- -c \\dt" "migrate"; do
        out="$(eval "${FAKE_ENV}/bin/remote.sh --dry-run ${cmd}" 2>&1)" \
            || fail "dry-run ${cmd} non-zero"
        grep -q "container.sh -e prod" <<<"${out}" \
            || fail "dry-run ${cmd} did not invoke remote container.sh -e prod: ${out}"
    done

    # logs default service: wikantik
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run logs 2>&1)"
    grep -q "logs wikantik" <<<"${out}" \
        || fail "default logs target should be wikantik: ${out}"
}
test_passthrough_dry_run() {
    with_fake_env _body_passthrough_dry_run
    ok "pass-through subcommands invoke remote container.sh"
}
test_passthrough_dry_run

_body_bootstrap_dry_run() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run bootstrap 2>&1)" \
        || fail "bootstrap dry-run non-zero: ${out}"

    # Must check for docker on remote
    grep -q "command -v docker" <<<"${out}" \
        || fail "bootstrap did not check for remote docker: ${out}"
    # Must create the three remote dirs
    grep -q "mkdir -p" <<<"${out}" \
        || fail "bootstrap did not create remote dirs: ${out}"
    grep -q "/tmp/pages" <<<"${out}" \
        || fail "bootstrap did not reference REMOTE_PAGES_DIR: ${out}"
    grep -q "/tmp/backups" <<<"${out}" \
        || fail "bootstrap did not reference REMOTE_BACKUP_DIR: ${out}"
    # Must rsync compose files
    grep -q "docker-compose.yml" <<<"${out}" \
        || fail "bootstrap did not rsync compose files: ${out}"
    grep -q "docker-compose.prod.yml" <<<"${out}" \
        || fail "bootstrap did not rsync prod overlay: ${out}"
    # Must NOT run up -d
    if grep -q "container.sh -e prod up" <<<"${out}"; then
        fail "bootstrap must NOT run up -d (that's deploy's job): ${out}"
    fi
}
test_bootstrap_dry_run() {
    with_fake_env _body_bootstrap_dry_run
    ok "bootstrap dry-run does the right things, does not up -d"
}
test_bootstrap_dry_run

_body_deploy_dry_run_shape() {
    local out
    # --skip-build avoids running mvn / docker build in dry-run mode.
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run non-zero: ${out}"

    # Prior-image snapshot (promoted to :rollback post-load; see
    # test_deploy_rollback_guard for the same-image case).
    grep -q "docker tag wikantik:latest wikantik:__deploy_prev" <<<"${out}" \
        || fail "deploy did not snapshot the prior image: ${out}"
    # Image stream
    grep -q "docker save wikantik:latest" <<<"${out}" \
        || fail "deploy did not docker-save the image: ${out}"
    grep -q "docker load" <<<"${out}" \
        || fail "deploy did not docker-load on the remote: ${out}"
    # Remote up
    grep -q "container.sh -e prod up" <<<"${out}" \
        || fail "deploy did not up -d on remote: ${out}"
    # Lock acquisition
    grep -q "flock" <<<"${out}" \
        || fail "deploy did not acquire flock: ${out}"
    # rsync .env + compose
    grep -q "docker-compose.prod.yml" <<<"${out}" \
        || fail "deploy did not rsync prod overlay: ${out}"
    # The release's compose files always land: --update would keep a host copy whose mtime is newer
    # (e.g. one shipped from a fresh checkout), silently leaving the previous release's image pins.
    echo "${out}" | grep -F 'rsync' | grep -F 'docker-compose.prod.yml' | grep -q -- '--update' \
        && fail "deploy ships the compose files with --update: ${out}"
    return 0
}
test_deploy_dry_run_shape() {
    with_fake_env _body_deploy_dry_run_shape
    ok "deploy dry-run includes lock, tag-rollback, image stream, up, sync"
}

_body_deploy_help() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" deploy --help 2>&1)" \
        || fail "deploy --help non-zero"
    grep -q "health-timeout" <<<"${out}" \
        || fail "deploy --help does not document --health-timeout"
}
test_deploy_help() {
    with_fake_env _body_deploy_help
    ok "deploy --help documents flags"
}
test_deploy_dry_run_shape
test_deploy_help

# --- deploy without --skip-build runs the Maven + image build ---
_body_deploy_dry_run_builds() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy 2>&1)" \
        || fail "deploy dry-run (with build) non-zero: ${out}"
    grep -q "mvn clean install" <<<"${out}" \
        || fail "deploy did not run the Maven build: ${out}"
    grep -q "container.sh build" <<<"${out}" \
        || fail "deploy did not build the image via container.sh: ${out}"
}
test_deploy_dry_run_builds() {
    with_fake_env _body_deploy_dry_run_builds
    ok "deploy (no --skip-build) runs mvn + container.sh build"
}
test_deploy_dry_run_builds

_body_rollback_dry_run() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>&1)" \
        || fail "rollback dry-run non-zero: ${out}"
    grep -q "docker tag wikantik:rollback wikantik:latest" <<<"${out}" \
        || fail "rollback did not re-promote :rollback: ${out}"
    grep -q "force-recreate wikantik" <<<"${out}" \
        || fail "rollback did not force-recreate wikantik: ${out}"
    grep -q "flock" <<<"${out}" \
        || fail "rollback did not acquire deploy lock: ${out}"
}
test_rollback_dry_run() {
    with_fake_env _body_rollback_dry_run
    ok "rollback dry-run re-promotes :rollback, recreates, acquires lock"
}
test_rollback_dry_run

_body_pages_push_no_delete() {
    local out
    mkdir -p "${FAKE_ENV}/some-pages"
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run pages-push "${FAKE_ENV}/some-pages" 2>&1)" \
        || fail "pages-push dry-run non-zero: ${out}"
    grep -q "rsync" <<<"${out}" \
        || fail "pages-push did not call rsync: ${out}"
    if grep -q -- "--delete" <<<"${out}"; then
        fail "pages-push must NOT pass --delete by default: ${out}"
    fi
    grep -q ":/tmp/pages" <<<"${out}" \
        || fail "pages-push did not target REMOTE_PAGES_DIR: ${out}"
}
test_pages_push_no_delete_by_default() {
    with_fake_env _body_pages_push_no_delete
    ok "pages-push (default) does not pass --delete"
}

_body_pages_push_keeps_remote_dir_perms() {
    local out line
    mkdir -p "${FAKE_ENV}/some-pages"
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run pages-push "${FAKE_ENV}/some-pages" 2>&1)" \
        || fail "pages-push dry-run non-zero: ${out}"
    line="$(echo "${out}" | grep "rsync" | head -1)"
    line="${line//\'*\'/}"   # drop the quoted -e 'ssh -o …' string; only rsync's own flags matter
    # -a implies -p/-g/-o: rsync would copy the LOCAL dir's mode onto the remote pages dir and
    # strip its setgid bit, so files Tomcat writes afterwards come out root:root 0640 (2026-11-09).
    if grep -qE -- ' -[a-zA-Z]*[apgo][a-zA-Z]* ' <<<"${line}"; then
        fail "pages-push must not preserve perms/group/owner (-a/-p/-g/-o): ${line}"
    fi
    grep -q -- ' -rltvz ' <<<"${line}" \
        || fail "pages-push should sync with -rltvz: ${line}"
}
test_pages_push_keeps_remote_dir_perms() {
    with_fake_env _body_pages_push_keeps_remote_dir_perms
    ok "pages-push does not overwrite remote directory permissions"
}

_body_pages_push_mirror() {
    local out
    mkdir -p "${FAKE_ENV}/some-pages"
    # --mirror --yes skips the confirmation prompt in scripted use.
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run pages-push "${FAKE_ENV}/some-pages" --mirror --yes 2>&1)" \
        || fail "pages-push --mirror dry-run non-zero: ${out}"
    grep -q -- "--delete" <<<"${out}" \
        || fail "pages-push --mirror must pass --delete: ${out}"
}
test_pages_push_mirror_passes_delete() {
    with_fake_env _body_pages_push_mirror
    ok "pages-push --mirror --yes passes --delete"
}

_body_pages_pull_dry_run() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run pages-pull "${FAKE_ENV}/dest" 2>&1)" \
        || fail "pages-pull dry-run non-zero: ${out}"
    grep -q ":/tmp/pages/" <<<"${out}" \
        || fail "pages-pull did not read from REMOTE_PAGES_DIR: ${out}"
    if grep -q -- "--delete" <<<"${out}"; then
        fail "pages-pull must never pass --delete (read-only): ${out}"
    fi
}
test_pages_pull_dry_run() {
    with_fake_env _body_pages_pull_dry_run
    ok "pages-pull is read-only"
}
test_pages_push_no_delete_by_default
test_pages_push_mirror_passes_delete
test_pages_push_keeps_remote_dir_perms
test_pages_pull_dry_run

_body_backup_subcommands() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run backup-trigger 2>&1)" \
        || fail "backup-trigger dry-run non-zero: ${out}"
    grep -q "container.sh -e prod backup" <<<"${out}" \
        || fail "backup-trigger did not invoke remote backup: ${out}"
    grep -q "daily" <<<"${out}" \
        || fail "backup-trigger default tier should be daily: ${out}"

    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run backup-pull 2026-05-14 2>&1)" \
        || fail "backup-pull dry-run non-zero: ${out}"
    grep -q "/tmp/backups/" <<<"${out}" \
        || fail "backup-pull did not source REMOTE_BACKUP_DIR: ${out}"

    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run restore /backups/daily/2026-05-14 2>&1)" \
        || fail "restore dry-run non-zero: ${out}"
    grep -q "container.sh -e prod restore" <<<"${out}" \
        || fail "restore did not invoke remote restore: ${out}"
    grep -q "flock" <<<"${out}" \
        || fail "restore did not acquire deploy lock: ${out}"
}
test_backup_subcommands_dry_run() {
    with_fake_env _body_backup_subcommands
    ok "backup-trigger / backup-pull / restore dry-runs are well-formed"
}
test_backup_subcommands_dry_run

_body_status_dry_run() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run status 2>&1)" \
        || fail "status dry-run non-zero: ${out}"
    for needle in "container.sh -e prod ps" "/api/health" "df " "du " "logs --tail"; do
        grep -qF "${needle}" <<<"${out}" \
            || fail "status missing '${needle}': ${out}"
    done
}
test_status_dry_run() {
    with_fake_env _body_status_dry_run
    ok "status dry-run gathers ps + health + df + pages-size + log tail"
}
test_status_dry_run

# --- Error paths: unknown subcommand, missing or incomplete remote.env, failed steps ---

_body_unknown_subcommand() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" foobar 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] || fail "unknown subcommand should exit 2, got ${exit_code}: ${out}"
    grep -q "foobar" <<<"${out}" \
        || fail "unknown-subcommand error did not echo the bad name: ${out}"
    grep -qi "unknown subcommand" <<<"${out}" \
        || fail "unknown-subcommand error did not say 'unknown subcommand': ${out}"
}
test_unknown_subcommand_errors() {
    with_fake_env _body_unknown_subcommand
    ok "unknown subcommand exits 2 and names the offender"
}
test_unknown_subcommand_errors

_body_pages_push_missing_local_dir() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" pages-push 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] || fail "pages-push (no LOCAL_DIR) should exit 2, got ${exit_code}: ${out}"
    grep -q "missing LOCAL_DIR" <<<"${out}" \
        || fail "pages-push error did not mention 'missing LOCAL_DIR': ${out}"
}
test_pages_push_missing_local_dir() {
    with_fake_env _body_pages_push_missing_local_dir
    ok "pages-push without LOCAL_DIR exits 2 with clear error"
}
test_pages_push_missing_local_dir

_body_pages_push_not_a_directory() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" pages-push /nonexistent/path 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] || fail "pages-push (bad dir) should exit 2, got ${exit_code}: ${out}"
    grep -q "not a directory" <<<"${out}" \
        || fail "pages-push error did not mention 'not a directory': ${out}"
}
test_pages_push_not_a_directory() {
    with_fake_env _body_pages_push_not_a_directory
    ok "pages-push with non-directory exits 2 with clear error"
}
test_pages_push_not_a_directory

_body_restore_missing_path() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" restore 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] || fail "restore (no path) should exit 2, got ${exit_code}: ${out}"
    grep -q "missing REMOTE_PATH" <<<"${out}" \
        || fail "restore error did not mention 'missing REMOTE_PATH': ${out}"
}
test_restore_missing_path_errors() {
    with_fake_env _body_restore_missing_path
    ok "restore without REMOTE_PATH exits 2 with clear error"
}
test_restore_missing_path_errors

_body_deploy_health_timeout_equals() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build --health-timeout=120 2>&1)" \
        || fail "deploy --health-timeout=120 dry-run non-zero: ${out}"
    # cmd_deploy emits a "[dry-run] poll ... up to <N>s" line — assert 120 lands there.
    grep -qE "up to 120s" <<<"${out}" \
        || fail "deploy did not propagate --health-timeout=120 (no 'up to 120s' line): ${out}"
}
test_deploy_health_timeout_flag_equals() {
    with_fake_env _body_deploy_health_timeout_equals
    ok "deploy --health-timeout=120 parses (equals form)"
}
test_deploy_health_timeout_flag_equals

_body_deploy_health_timeout_space() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build --health-timeout 120 2>&1)" \
        || fail "deploy --health-timeout 120 dry-run non-zero: ${out}"
    grep -qE "up to 120s" <<<"${out}" \
        || fail "deploy did not propagate --health-timeout 120 (no 'up to 120s' line): ${out}"
}
test_deploy_health_timeout_flag_space() {
    with_fake_env _body_deploy_health_timeout_space
    ok "deploy --health-timeout 120 parses (space form)"
}
test_deploy_health_timeout_flag_space

# A health timeout that is not a whole number of seconds, or a flag without its value, is a usage error (exit 2)
# before anything runs; it used to reach the shell's arithmetic or die with an unbound variable (exit 1).
_body_deploy_health_timeout_invalid() {
    local out rc
    local -a cases=("--health-timeout=abc" "--health-timeout" "--health-timeout --skip-build")
    local args
    for args in "${cases[@]}"; do
        local -a argv=(); read -r -a argv <<< "${args}"
        rc=0; out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build "${argv[@]}" 2>&1)" || rc=$?
        [[ "${rc}" == 2 ]] || fail "deploy ${args}: expected exit 2, got ${rc}: ${out}"
        grep -q "health timeout" <<<"${out}" || fail "deploy ${args}: the error does not name the health timeout: ${out}"
    done
    rc=0; out="$(HEALTH_TIMEOUT=soon "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || rc=$?
    [[ "${rc}" == 2 ]] || fail "HEALTH_TIMEOUT=soon: expected exit 2, got ${rc}: ${out}"
}
test_deploy_health_timeout_invalid() {
    with_fake_env _body_deploy_health_timeout_invalid
    ok "deploy refuses a non-numeric or missing health timeout with exit 2"
}
test_deploy_health_timeout_invalid

# --- rollback target must survive a repeat deploy of the same image ---
#
# Re-running a deploy (retry, double-invoke, idempotent re-deploy) must not copy the just-deployed image onto
# :rollback, which would destroy the only rollback target (:rollback == :latest, nothing to roll back to).
# The prior image is parked under a temp tag and promoted to
# :rollback only once the new image's ID is known to differ.
_body_deploy_rollback_guard() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run non-zero: ${out}"

    grep -q "wikantik:__deploy_prev" <<<"${out}" \
        || fail "deploy did not park the prior image under a temp tag: ${out}"
    # The promote decision must be conditional on the IDs differing.
    grep -q 'rollback target left unchanged' <<<"${out}" \
        || fail "deploy has no same-image branch that preserves :rollback: ${out}"
    grep -q "docker tag wikantik:__deploy_prev wikantik:rollback" <<<"${out}" \
        || fail "deploy never promotes the prior image to :rollback: ${out}"
    # The old unconditional pre-load tagging must be gone.
    grep -q "docker tag wikantik:latest wikantik:rollback" <<<"${out}" \
        && fail "deploy still unconditionally tags :latest as :rollback: ${out}"
    return 0
}
test_deploy_rollback_guard() {
    with_fake_env _body_deploy_rollback_guard
    ok "deploy preserves :rollback when the same image is redeployed"
}
test_deploy_rollback_guard

# --- deploy must prove the running container is the image it just shipped ---
#
# The health poll only asserts /api/health returns 200, which passes trivially
# when the previous container is still up and compose decided not to recreate
# (exactly what happened on the 2.3.12 re-run: compose reported "Running", not
# "Recreated", and the deploy still reported success).
_body_deploy_verifies_running_image() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run non-zero: ${out}"
    grep -q "deployed image is not the running image" <<<"${out}" \
        || fail "deploy does not verify the running container matches :latest: ${out}"
    grep -q "container.sh -e prod ps -q wikantik" <<<"${out}" \
        || fail "deploy does not resolve the running container via compose: ${out}"
}
test_deploy_verifies_running_image() {
    with_fake_env _body_deploy_verifies_running_image
    ok "deploy verifies the running container is the deployed image"
}
test_deploy_verifies_running_image

# --- deploy tags each version and prunes to ROLLBACK_KEEP backups ---
#
# Version tags keep recent releases addressable for `rollback --to`. The pruning
# rules themselves are covered by test-prune-releases.sh; here: that deploy runs
# the script on the target, for both repositories, after the new image is up.
_body_deploy_prunes_old_releases() {
    local out up_line prune_line
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run non-zero: ${out}"
    grep -q "org.opencontainers.image.version" <<<"${out}" \
        || fail "deploy does not read the version label to tag the image: ${out}"
    grep -q "bash -s -- --keep 2 --image wikantik --image ghcr.io/jakefearsd/wikantik" <<<"${out}" \
        || fail "deploy does not prune the target to 2 backups: ${out}"
    up_line="$(echo "${out}" | grep -n "container.sh -e prod up -d" | head -1 | cut -d: -f1)"
    prune_line="$(echo "${out}" | grep -n "bash -s -- --keep" | head -1 | cut -d: -f1)"
    [[ "${prune_line}" -gt "${up_line}" ]] || fail "deploy prunes before the new image is up: ${out}"
    out="$(ROLLBACK_KEEP=1 "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run with ROLLBACK_KEEP non-zero: ${out}"
    grep -q "bash -s -- --keep 1 " <<<"${out}" || fail "ROLLBACK_KEEP is not honored: ${out}"
    local exit_code=0
    out="$(ROLLBACK_KEEP='1; reboot' "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] || fail "a malformed ROLLBACK_KEEP should exit 2, got ${exit_code}: ${out}"
}
test_deploy_prunes_old_releases() {
    with_fake_env _body_deploy_prunes_old_releases
    ok "deploy tags versions and prunes the target to ROLLBACK_KEEP backups"
}
test_deploy_prunes_old_releases

# --- a deploy that fails its health check removes the image it rejected ---
#
# Otherwise each failed build takes a backup slot and pushes out a good release.
# The ssh stub RUNS the remote commands, against a docker stub that resolves tags
# from a table ("REF ID"), so this covers the logic and not only the text sent.
# $1 = image ID of the running release, $2 = ID the deploy ships.
_run_failed_deploy() {
    local old_id="$1" new_id="$2" dir="${FAKE_ENV}"
    mkdir -p "${dir}/stub" "${dir}/repo/bin"
    printf 'wikantik:latest %s\nwikantik:rollback good1\nwikantik:1.0.0 %s\n' "${old_id}" "${old_id}" > "${dir}/tags"
    if [[ -n "${NOIMAGE:-}" ]]; then printf 'wikantik:rollback good1\n' > "${dir}/tags"; fi
    if [[ -f "${dir}/extra_tags" ]]; then cat "${dir}/extra_tags" >> "${dir}/tags"; fi
    echo "${old_id}" > "${dir}/running"
    : > "${dir}/rmi.log"; : > "${dir}/prune.log"; : > "${dir}/compose.log"; : > "${dir}/run.log"; : > "${dir}/container.log"
    cat > "${dir}/stub/docker" <<STUB
#!/usr/bin/env bash
T="${dir}/tags"
id() { awk -v r="\$1" '\$1 == r || \$2 == r { print \$2; f=1; exit } END { exit !f }' "\$T"; }
knob() { local kv; for kv in \$1; do [[ "\${kv%%=*}" == "\$2" ]] && { echo "\${kv#*=}"; return; }; done; echo "\$3"; } # REF=VALUE list
settag() { awk -v r="\$1" '\$1 != r' "\$T" > "\$T.n"; echo "\$1 \$2" >> "\$T.n"; mv "\$T.n" "\$T"; }
case "\$1" in
    save) echo image ;;
    load) cat >/dev/null; settag wikantik:latest "${new_id}" ;;
    tag)  echo "docker \$*" >> "${dir}/order.log"; i="\$(id "\$2")" || exit 1; settag "\$3" "\$i" ;;
    ps)   printf '%s\n' \${PS_NAMES:-} ;;
    image) i="\$(id "\${*: -1}")" || exit 1
           case "\$*" in
               *RepoTags*) awk -v i="\$i" '\$2 == i { print \$1 }' "\$T" ;;
               *revision*) knob "\${REVS:-}" "\${*: -1}" "" ;;
               *version*)  knob "\${LABELS:-}" "\${*: -1}" "\${LABEL-1.1.0}" ;;
               *)          echo "\$i" ;;
           esac ;;
    inspect) cat "${dir}/running" ;;
    run)  echo "\$*" >> "${dir}/run.log"; img="\${*: -3:1}"
          exit "\$(knob "\${TEST_RCS:-}" "\$img" "\${DOCKER_TEST_RC:-0}")" ;;
    compose) img=wikantik:latest; p=""; for a in "\$@"; do [[ "\$p" == -f && -f "\$a" && "\$a" != docker-compose* ]] && img="\$(sed -n 's/^ *image: *//p' "\$a")"; p="\$a"; done
          echo "[\$img] \$*" >> "${dir}/compose.log"
          echo "compose-run \$*" >> "${dir}/order.log"
          if [[ "\$*" == *--entrypoint* ]]; then printf '%s\n' "Applied migrations in w:" \${STATUS:-V001__a V099__b}; exit "\${STATUS_RC:-0}"; fi
          exit "\$(knob "\${CHECK_RCS:-}" "\$img" "\${CHECK_RC:-0}")" ;;
    rmi)  echo "\$2" >> "${dir}/rmi.log"; awk -v r="\$2" '\$1 != r' "\$T" > "\$T.n"; mv "\$T.n" "\$T" ;;
esac
STUB
    cat > "${dir}/stub/ssh" <<STUB
#!/usr/bin/env bash
cmd="\${*: -1}"
case "\$cmd" in
    "bash -s -- "*) echo "\$cmd" >> "${dir}/prune.log"; cat >/dev/null; exit "\${PRUNE_RC:-0}" ;;
    *flock*) exit 0 ;;
    *topology*) [[ -z "\${PROBE_FAIL:-}" ]] || exit 255 ;;
    "docker rmi wikantik:__deploy_prev"*) [[ -z "\${DROP_SSH:-}" ]] || exit 255 ;;
esac
exec bash -c "\$cmd"
STUB
    cat > "${dir}/stub/rsync" <<STUB
#!/usr/bin/env bash
echo "\$*" >> "${dir}/rsync.log"
STUB
    : > "${dir}/order.log"; : > "${dir}/rsync.log"; : > "${dir}/bluegreen.log"
    cat > "${dir}/repo/bin/container.sh" <<STUB
#!/usr/bin/env bash
echo "\$*" >> "${dir}/container.log"
echo "container \$*" >> "${dir}/order.log"
case "\$*" in
    *"up -d"*) rm -f "${dir}/nocontainer"; ref=wikantik:latest; [[ ! -e "${dir}/repo/.topology" ]] || ref=wikantik:blue
               awk -v r="\${ref}" '\$1 == r { print \$2 }' "${dir}/tags" > "${dir}/running" ;;
    *" restore "*) exit "\${RESTORE_RC:-0}" ;;
    *"ps -q"*) [[ -z "\${NOACTIVE:-}" ]] || exit 1; [[ -e "${dir}/nocontainer" ]] || echo c1 ;;
esac
STUB
    # shellcheck disable=SC2016  # the stub expands CURL_RC when it runs
    printf '#!/usr/bin/env bash\nexit "${CURL_RC:-1}"\n' > "${dir}/stub/curl"
    # BG=1: the host runs blue/green (.topology) and bin/bluegreen.sh is a logging stub (BG_RC = its exit).
    cat > "${dir}/repo/bin/bluegreen.sh" <<STUB
#!/usr/bin/env bash
echo "\$*" >> "${dir}/bluegreen.log"
echo "bluegreen \$*" >> "${dir}/order.log"
echo "\${BG_SAYS:-}"
exit "\${BG_RC:-0}"
STUB
    # What would be told to WikantikWork: one line per call, arguments between bars. It fails, which must not matter.
    cat > "${dir}/bin/report-deployment.sh" <<STUB
#!/usr/bin/env bash
{ printf '%s|' "\$@"; echo; } >> "${dir}/reports.log"
echo "\${WORK_REPORT_PRODUCT} \${WORK_REPORT_ENV_FILE} \${WORK_REPORT_STATE_DIR}" > "${dir}/reports.settings"
exit 1
STUB
    chmod +x "${dir}/bin/report-deployment.sh"; : > "${dir}/reports.log"
    rm -f "${dir}/repo/.topology"
    if [[ -n "${BG:-}" ]]; then
        printf 'bluegreen\n' > "${dir}/repo/.topology"
        # the active slot runs image act1, which is neither the shipped (new) nor the replaced (old) image
        echo act1 > "${dir}/running"; echo 'wikantik:blue act1' >> "${dir}/tags"
        if [[ -n "${UNREADABLE:-}" ]]; then chmod 000 "${dir}/repo/.topology"; fi
    fi
    chmod +x "${dir}"/stub/* "${dir}/repo/bin/container.sh" "${dir}/repo/bin/bluegreen.sh"
    sed -i "s#^SSH_CONTROL_DIR=.*#SSH_CONTROL_DIR=${dir}/cm#; s#^REMOTE_REPO_DIR=.*#REMOTE_REPO_DIR=${dir}/repo#" "${dir}/remote.env"
    # Whole seconds: with a timeout of 1 the clock can tick over before the first poll, so a run whose health check
    # answers gets room (it returns at once); one whose check fails keeps the short timeout.
    local timeout=1; [[ "${CURL_RC:-1}" != 0 ]] || timeout=30
    DEPLOY_RC=0
    # shellcheck disable=SC2086  # REMOTE_ARGS is a word list on purpose
    DEPLOY_OUT="$(PATH="${dir}/stub:${PATH}" "${dir}/bin/remote.sh" ${REMOTE_ARGS:-deploy --skip-build --health-timeout="${timeout}"} 2>&1 </dev/null)" || DEPLOY_RC=$?
}
_body_failed_deploy_drops_image() {
    _run_failed_deploy old1 new1
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "failed deploy should exit 1, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
    grep -qx 'wikantik:latest old1' "${FAKE_ENV}/tags" || fail "did not roll back to the old image: $(cat "${FAKE_ENV}/tags")"
    grep -q ' new1$' "${FAKE_ENV}/tags" && fail "the rejected image kept a tag: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:1.0.0 old1' "${FAKE_ENV}/tags" || fail "the good release lost its tag: $(cat "${FAKE_ENV}/tags")"
    grep -q -- '--keep 2' "${FAKE_ENV}/prune.log" || fail "a failed deploy does not prune"
}
_body_failed_redeploy_keeps_image() {
    _run_failed_deploy old1 old1
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "failed re-deploy should exit 1, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
    grep -qx 'wikantik:1.0.0 old1' "${FAKE_ENV}/tags" \
        || fail "re-shipping the current image and failing health deleted it: $(cat "${FAKE_ENV}/tags")"
}
_body_prune_failure_is_not_a_deploy_failure() {
    export CURL_RC=0 PRUNE_RC=1 DROP_SSH=1
    _run_failed_deploy old1 new1
    unset CURL_RC PRUNE_RC DROP_SSH
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "a failed prune failed a healthy deploy (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    grep -q 'WARN pruning old images' <<<"${DEPLOY_OUT}" || fail "a failed prune was not reported: ${DEPLOY_OUT}"
}
test_failed_deploy() {
    with_fake_env _body_failed_deploy_drops_image
    ok "a failed deploy rolls back, removes the rejected image and prunes"
    with_fake_env _body_failed_redeploy_keeps_image
    ok "a failed re-deploy of the current image does not delete it"
    with_fake_env _body_prune_failure_is_not_a_deploy_failure
    ok "a failed prune warns and does not fail a healthy deploy"
}
test_failed_deploy

# --- the backup sidecar must not leak an anonymous volume on each down/up ---
#
# postgres:18 declares VOLUME /var/lib/postgresql. The sidecar stores nothing
# there, but `down` (which must never use -v here) orphans the anonymous volume.
test_backup_sidecar_has_no_anonymous_volume() {
    local f
    for f in docker-compose.prod.yml docker-compose.cloud.yml; do
        awk '/^  backup:/{b=1;next} b&&/^  [a-z]/{b=0} b' "${f}" | grep -q -- '- backup-unused-pgdata:/var/lib/postgresql$' \
            || fail "${f}: the backup service leaves /var/lib/postgresql to an anonymous volume"
        grep -qE '^  backup-unused-pgdata:' "${f}" || fail "${f}: backup-unused-pgdata is not declared"
    done
    ok "the backup sidecar mounts a named volume over the image's VOLUME"
}
test_backup_sidecar_has_no_anonymous_volume

# --- rollback --to X.Y.Z targets a named version ---
_body_rollback_to_version() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run rollback --to 2.3.10 2>&1)" \
        || fail "rollback --to dry-run non-zero: ${out}"
    grep -q "wikantik:2.3.10" <<<"${out}" \
        || fail "rollback --to 2.3.10 did not target the version tag: ${out}"
    grep -q "force-recreate wikantik" <<<"${out}" \
        || fail "rollback --to did not force-recreate: ${out}"

    # A malformed version must be rejected before any ssh happens.
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run rollback --to 'latest; rm -rf /' 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] \
        || fail "rollback --to with a malformed version should exit 2, got ${exit_code}: ${out}"
}
test_rollback_to_version() {
    with_fake_env _body_rollback_to_version
    ok "rollback --to X.Y.Z targets a named version and validates input"
}
test_rollback_to_version

# --- deploy and rollback refuse an unsafe schema ---
#
# Same stubs as above (ssh runs the remote text locally against a docker table). Knobs, as
# environment: CHECK_RC = exit of `docker compose run ... contract-check`, DOCKER_TEST_RC =
# exit of `docker run ... test -f contract-check.sh` (1 = file absent), LABEL = the version
# label every image reports, NOCONTAINER=1 = nothing running before `up -d`, NOIMAGE=1 = no
# wikantik:latest before the deploy. Per image, as a list of REF=VALUE: CHECK_RCS, TEST_RCS,
# LABELS. STATUS / STATUS_RC = the versions `migrate.sh --status` lists and its exit.
_deploy_with() { # _deploy_with OLD NEW [VAR=val ...]
    local old="$1" new="$2"; shift 2
    local kv
    for kv in "$@"; do export "${kv?}"; done
    if [[ -n "${NOCONTAINER:-}" ]]; then : > "${FAKE_ENV}/nocontainer"; fi
    export CURL_RC="${CURL_RC:-0}"
    _run_failed_deploy "${old}" "${new}"
    for kv in "$@"; do unset "${kv%%=*}"; done
    unset CURL_RC NOCONTAINER NOIMAGE
}
_body_deploy_refused_by_schema_check() {
    _deploy_with old1 new1 CHECK_RC=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a refused deploy exited 0: ${DEPLOY_OUT}"
    grep -q 'contract-check deploy 1.1.0' "${FAKE_ENV}/compose.log" \
        || fail "the check was not run against the running version: $(cat "${FAKE_ENV}/compose.log")"
    grep -q -- 'run --rm --no-deps -T wikantik' "${FAKE_ENV}/compose.log" || fail "check is not a no-deps one-off run: $(cat "${FAKE_ENV}/compose.log")"
    if grep -q 'up -d' "${FAKE_ENV}/container.log"; then fail "a refused deploy still ran up -d"; fi
    grep -qx 'wikantik:latest old1' "${FAKE_ENV}/tags" || fail "latest was not restored: $(cat "${FAKE_ENV}/tags")"
    grep -q ' new1$' "${FAKE_ENV}/tags" && fail "the rejected image kept a tag: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:rollback good1' "${FAKE_ENV}/tags" || fail ":rollback was touched: $(cat "${FAKE_ENV}/tags")"
    grep -q 'wikantik:1.1.0' "${FAKE_ENV}/tags" && fail "a version tag was made for a refused image: $(cat "${FAKE_ENV}/tags")"
    grep -q -- '--keep 2' "${FAKE_ENV}/prune.log" || fail "a refused deploy does not prune"
}
_body_deploy_check_cannot_run() {
    _deploy_with old1 new1 DOCKER_TEST_RC=125
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a check that could not run let the deploy through: ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/compose.log" ]] || fail "compose ran after the image could not be inspected"
    grep -qx 'wikantik:latest old1' "${FAKE_ENV}/tags" || fail "latest was not restored: $(cat "${FAKE_ENV}/tags")"
    if grep -q ' new1$' "${FAKE_ENV}/tags"; then fail "the rejected image kept a tag"; fi
}
_body_deploy_refused_same_image_keeps_it() {
    _deploy_with old1 old1 CHECK_RC=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "refused re-deploy exited 0"
    grep -qx 'wikantik:1.0.0 old1' "${FAKE_ENV}/tags" || fail "a refused re-deploy of the current image deleted it: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:latest old1' "${FAKE_ENV}/tags" || fail "latest lost: $(cat "${FAKE_ENV}/tags")"
}
_body_deploy_passes_schema_check() {
    _deploy_with old1 new1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "a passing check stopped the deploy (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    grep -q 'contract-check deploy 1.1.0' "${FAKE_ENV}/compose.log" || fail "no check ran: $(cat "${FAKE_ENV}/compose.log")"
    grep -q -- '--entrypoint test wikantik:latest -f /opt/wikantik/db/contract-check.sh' "${FAKE_ENV}/run.log" \
        || fail "the image was not tested for contract-check.sh: $(cat "${FAKE_ENV}/run.log")"
    grep -q 'up -d' "${FAKE_ENV}/container.log" || fail "deploy did not go on to up -d"
}
_body_first_deploy_skips_schema_check() {
    _deploy_with old1 new1 NOCONTAINER=1 NOIMAGE=1 CHECK_RC=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "first deploy was stopped (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/compose.log" ]] || fail "first deploy ran the check: $(cat "${FAKE_ENV}/compose.log")"
    grep -q 'skipping the schema check' <<<"${DEPLOY_OUT}" || fail "the skip was not printed: ${DEPLOY_OUT}"
}
_body_stopped_container_is_not_a_first_deploy() {
    _deploy_with old1 new1 NOCONTAINER=1 CHECK_RC=1 LABELS="wikantik:__deploy_prev=2.8.13"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "an exited container was taken for a first deploy: ${DEPLOY_OUT}"
    grep -q 'contract-check deploy 2.8.13$' "${FAKE_ENV}/compose.log" || fail "not checked against the previous image's version: $(cat "${FAKE_ENV}/compose.log")"
    grep -qx 'wikantik:latest old1' "${FAKE_ENV}/tags" || fail "latest was not restored: $(cat "${FAKE_ENV}/tags")"
}
# The image being deployed lacks an applied V100+ migration: it is an older release, judged by the previous image.
PREVIMG="wikantik:__deploy_prev"
_body_deploy_of_older_release() {
    _deploy_with old1 new1 CHECK_RCS="wikantik:latest=4" LABELS="wikantik:latest=2.9.0 old1=2.10.0"
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "an older release the previous image accepts was refused: ${DEPLOY_OUT}"
    grep -q "^\[wikantik:latest\] .*contract-check deploy 2.10.0$" "${FAKE_ENV}/compose.log" || fail "pending not judged in the new image: $(cat "${FAKE_ENV}/compose.log")"
    grep -q "^\[${PREVIMG}\] .*contract-check rollback 2.9.0$" "${FAKE_ENV}/compose.log" || fail "not judged in the previous image against the new version: $(cat "${FAKE_ENV}/compose.log")"
    _deploy_with old1 new1 CHECK_RCS="wikantik:latest=4 ${PREVIMG}=1"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "an older release the previous image refuses was deployed"
    if grep -q 'up -d' "${FAKE_ENV}/container.log"; then fail "a refused older release was started"; fi
    _deploy_with old1 new1 CHECK_RCS="wikantik:latest=4 ${PREVIMG}=4"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "deployed although neither image carries the applied migrations"
    grep -q 'neither' <<<"${DEPLOY_OUT}" || fail "the refusal does not say why: ${DEPLOY_OUT}"
    _deploy_with old1 new1 CHECK_RCS="wikantik:latest=4" TEST_RCS="${PREVIMG}=1"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "deployed although the only other image has no contract-check.sh"
    if grep -q "^\[${PREVIMG}\]" "${FAKE_ENV}/compose.log"; then fail "contract-check ran in an image that lacks it"; fi
}
# ... or it predates contract-check.sh altogether.
_body_deploy_of_release_without_check() {
    _deploy_with old1 new1 TEST_RCS="wikantik:latest=1" LABELS="wikantik:latest=2.8.13"
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "a release from before the check, accepted by the previous image, was refused: ${DEPLOY_OUT}"
    grep -q "^\[${PREVIMG}\] .*contract-check rollback 2.8.13$" "${FAKE_ENV}/compose.log" || fail "not judged in the previous image: $(cat "${FAKE_ENV}/compose.log")"
    _deploy_with old1 new1 TEST_RCS="wikantik:latest=1" CHECK_RCS="${PREVIMG}=1"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a release from before the check was deployed although the previous image refuses it"
    _deploy_with old1 new1 DOCKER_TEST_RC=1 STATUS="V001__a V099__b V100__c"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "deployed with V100+ applied and no image that can judge it: ${DEPLOY_OUT}"
    _deploy_with old1 new1 DOCKER_TEST_RC=1 STATUS_RC=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "deployed although the applied migrations could not be read"
    _deploy_with old1 new1 NOCONTAINER=1 TEST_RCS="wikantik:latest=1 ${PREVIMG}=125"
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "deployed although the previous image could not be looked into"
}
_body_refused_deploy_says_files_are_there() {
    _deploy_with old1 new1 CHECK_RC=1
    if ! grep -q 'compose files and .env are already on' <<<"${DEPLOY_OUT}" || ! grep -q 'remote.sh up' <<<"${DEPLOY_OUT}"; then
        fail "a refused deploy does not say what is already on the host: ${DEPLOY_OUT}"
    fi
}
_body_unlabelled_running_version_is_unknown() {
    _deploy_with old1 new1 LABEL='<no value>'
    grep -q 'contract-check deploy unknown$' "${FAKE_ENV}/compose.log" || fail "no label did not become unknown: $(cat "${FAKE_ENV}/compose.log")"
    _deploy_with old1 new1 LABEL=
    grep -q 'contract-check deploy unknown$' "${FAKE_ENV}/compose.log" || fail "an empty label did not become unknown: $(cat "${FAKE_ENV}/compose.log")"
    _deploy_with old1 new1 'LABEL=1.2.3; reboot'
    grep -q 'contract-check deploy unknown$' "${FAKE_ENV}/compose.log" || fail "a malformed label was passed on: $(cat "${FAKE_ENV}/compose.log")"
}
_body_image_without_check_is_skipped() {
    _deploy_with old1 new1 DOCKER_TEST_RC=1 CHECK_RC=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "an image without contract-check.sh stopped the deploy: ${DEPLOY_OUT}"
    if grep -q 'contract-check' "${FAKE_ENV}/compose.log"; then fail "contract-check ran in an image that lacks it"; fi
    grep -q 'skipping the check' <<<"${DEPLOY_OUT}" || fail "the skip was not printed: ${DEPLOY_OUT}"
}
_run_rollback() { # _run_rollback [VAR=val ...] -- ARGS...; target tag wikantik:2.3.10 = old2, latest = new1
    local kv vars=()
    while [[ $# -gt 0 && "$1" != "--" ]]; do vars+=("$1"); shift; done
    shift
    for kv in "${vars[@]}"; do export "${kv?}"; done
    _run_failed_deploy new1 new1 >/dev/null 2>&1 || true   # lays down the stubs; its own deploy is not under test
    printf 'wikantik:latest new1\nwikantik:rollback old1\nwikantik:2.3.10 old2\n' > "${FAKE_ENV}/tags"
    : > "${FAKE_ENV}/compose.log"; : > "${FAKE_ENV}/run.log"; : > "${FAKE_ENV}/container.log"
    ROLLBACK_RC=0
    ROLLBACK_OUT="$(PATH="${FAKE_ENV}/stub:${PATH}" "${FAKE_ENV}/bin/remote.sh" rollback "$@" 2>&1 </dev/null)" || ROLLBACK_RC=$?
    for kv in "${vars[@]}"; do unset "${kv%%=*}"; done
}
_body_rollback_refused_retags_nothing() {
    _run_rollback CHECK_RC=1 LABEL=2.3.10 -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -ne 0 ]] || fail "a refused rollback exited 0: ${ROLLBACK_OUT}"
    grep -q 'contract-check rollback 2.3.10' "${FAKE_ENV}/compose.log" || fail "check args: $(cat "${FAKE_ENV}/compose.log")"
    grep -q -- 'wikantik:latest -f' "${FAKE_ENV}/run.log" || fail "the check did not run in the current image: $(cat "${FAKE_ENV}/run.log")"
    [[ "$(cat "${FAKE_ENV}/tags")" == $'wikantik:latest new1\nwikantik:rollback old1\nwikantik:2.3.10 old2' ]] \
        || fail "a refused rollback retagged: $(cat "${FAKE_ENV}/tags")"
    if grep -q 'up -d' "${FAKE_ENV}/container.log"; then fail "a refused rollback recreated the service"; fi
}
_body_rollback_passes_schema_check() {
    _run_rollback LABEL=2.3.10 -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -eq 0 ]] || fail "rollback with a passing check failed: ${ROLLBACK_OUT}"
    grep -q 'contract-check rollback 2.3.10' "${FAKE_ENV}/compose.log" || fail "check did not run: $(cat "${FAKE_ENV}/compose.log")"
    grep -qx 'wikantik:latest old2' "${FAKE_ENV}/tags" || fail "latest not promoted: $(cat "${FAKE_ENV}/tags")"
    grep -q 'up -d --force-recreate' "${FAKE_ENV}/container.log" || fail "service not recreated"
}
_body_rollback_unlabelled_target_is_unknown() {
    _run_rollback LABEL= --
    grep -q 'contract-check rollback unknown$' "${FAKE_ENV}/compose.log" || fail "check args: $(cat "${FAKE_ENV}/compose.log")"
}
_body_rollback_two_steps() {
    local same=$'wikantik:latest new1\nwikantik:rollback old1\nwikantik:2.3.10 old2'
    _run_rollback CHECK_RCS="wikantik:latest=4" LABEL=2.3.10 -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -eq 0 ]] || fail "refused although the target carries every applied migration: ${ROLLBACK_OUT}"
    grep -q '^\[wikantik:2.3.10\] .*contract-check rollback 2.3.10$' "${FAKE_ENV}/compose.log" || fail "not judged in the target: $(cat "${FAKE_ENV}/compose.log")"
    _run_rollback CHECK_RCS="wikantik:latest=4 wikantik:2.3.10=1" -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -ne 0 && "$(cat "${FAKE_ENV}/tags")" == "${same}" ]] || fail "a target that refuses itself was promoted"
    _run_rollback CHECK_RCS="wikantik:latest=4 wikantik:2.3.10=4" -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -ne 0 && "$(cat "${FAKE_ENV}/tags")" == "${same}" ]] || fail "rolled back although neither image carries the applied migrations"
    grep -q 'neither' <<<"${ROLLBACK_OUT}" || fail "the refusal does not say why: ${ROLLBACK_OUT}"
    _run_rollback CHECK_RCS="wikantik:latest=4" TEST_RCS="wikantik:2.3.10=1" -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -ne 0 && "$(cat "${FAKE_ENV}/tags")" == "${same}" ]] || fail "rolled back onto an image without the check on a schema ahead of both"
    # the current image has no check: the target judges; neither has one: only a schema below V100 may pass
    _run_rollback TEST_RCS="wikantik:latest=1" CHECK_RCS="wikantik:2.3.10=1" -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -ne 0 ]] || fail "the target's own refusal was not asked for"
    _run_rollback DOCKER_TEST_RC=1 STATUS="V099__b V101__c" -- --to 2.3.10
    [[ "${ROLLBACK_RC}" -ne 0 && "$(cat "${FAKE_ENV}/tags")" == "${same}" ]] || fail "rolled back with V100+ applied and no image that can judge it"
    _run_rollback DOCKER_TEST_RC=1 -- --to 2.3.10
    if [[ "${ROLLBACK_RC}" -ne 0 ]] || ! grep -q 'skipping the check' <<<"${ROLLBACK_OUT}"; then
        fail "images from before the check, nothing at V100: ${ROLLBACK_OUT}"
    fi
}
_body_schema_check_dry_run() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || fail "deploy dry-run: ${out}"
    grep -q 'contract-check deploy' <<<"${out}" || fail "deploy dry-run does not show the check: ${out}"
    grep -q -- 'run --rm --no-deps -T wikantik' <<<"${out}" || fail "deploy dry-run check is not a one-off run: ${out}"
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>&1)" || fail "rollback dry-run: ${out}"
    grep -q 'contract-check rollback' <<<"${out}" || fail "rollback dry-run does not show the check: ${out}"
    out="$("${FAKE_ENV}/bin/remote.sh" deploy --help)" # not piped: grep -q leaves early, and pipefail reports that
    grep -q 'schema check' <<<"${out}" || fail "deploy --help does not mention the schema check"
    out="$("${FAKE_ENV}/bin/remote.sh" rollback --help)" # not piped: grep -q leaves early, and pipefail reports that
    grep -q 'schema check' <<<"${out}" || fail "rollback --help does not mention the schema check"
    local cmd
    for cmd in deploy rollback; do
        out="$("${FAKE_ENV}/bin/remote.sh" "${cmd}" --help)"
        grep -q 'database must be up' <<<"${out}" || fail "${cmd} --help does not say the check needs the database"
    done
}
# A refused deploy removes only the tags the deploy added: never a slot tag, nor a tag naming an image
# a container runs (the rejected image may be the warm spare's).
_body_deploy_refused_keeps_slot_tags() {
    printf 'wikantik:green new1\n' > "${FAKE_ENV}/extra_tags"
    _deploy_with old1 new1 CHECK_RC=1 BG=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a refused deploy exited 0: ${DEPLOY_OUT}"
    grep -qx 'wikantik:green new1' "${FAKE_ENV}/tags" || fail "the refusal removed the spare slot's tag: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:blue act1' "${FAKE_ENV}/tags" || fail "the refusal touched the active slot's tag: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || grep -qx 'wikantik:latest old1' "${FAKE_ENV}/tags" \
        || fail "latest was not restored: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:green' "${FAKE_ENV}/rmi.log" && fail "rmi wikantik:green: $(cat "${FAKE_ENV}/rmi.log")"
    return 0
}
_body_deploy_refused_keeps_a_running_image() {
    # first deploy (no previous image): latest is the only tag the deploy added, but a container runs that image
    _deploy_with old1 new1 CHECK_RC=1 NOIMAGE=1 PS_NAMES=jspwiki-wikantik-1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a refused deploy exited 0: ${DEPLOY_OUT}"
    grep -qx 'wikantik:latest new1' "${FAKE_ENV}/tags" || fail "a tag naming an image a container runs was removed: $(cat "${FAKE_ENV}/tags")"
    # the same with no container on it: the tag the deploy added goes
    _deploy_with old1 new1 CHECK_RC=1 NOIMAGE=1
    grep -q ' new1$' "${FAKE_ENV}/tags" && fail "the rejected image kept the tag the deploy added: $(cat "${FAKE_ENV}/tags")"
    return 0
}
test_schema_check() {
    with_fake_env _body_deploy_refused_keeps_slot_tags
    ok "a refused deploy never removes a slot tag (the rejected image may be the spare's)"
    with_fake_env _body_deploy_refused_keeps_a_running_image
    ok "a refused deploy keeps a tag naming an image a container runs; removes only what the deploy added"
    with_fake_env _body_deploy_refused_by_schema_check
    ok "a deploy the schema check refuses stops before up -d, restores latest, removes the image, keeps :rollback and tags"
    with_fake_env _body_deploy_check_cannot_run
    ok "a check that cannot run (docker error) refuses the deploy"
    with_fake_env _body_deploy_refused_same_image_keeps_it
    ok "a refused re-deploy of the current image does not delete it"
    with_fake_env _body_deploy_passes_schema_check
    ok "a deploy whose check passes goes on"
    with_fake_env _body_first_deploy_skips_schema_check
    ok "a first deploy (nothing running) skips the check with a notice"
    with_fake_env _body_stopped_container_is_not_a_first_deploy
    ok "a stopped or removed container is checked against the previous image's version"
    with_fake_env _body_deploy_of_older_release
    ok "deploying an older release than the schema is judged by the previous image, or refused"
    with_fake_env _body_deploy_of_release_without_check
    ok "deploying a release from before the check is judged by the previous image, or refused at V100+"
    with_fake_env _body_refused_deploy_says_files_are_there
    ok "a refused deploy says the new compose files and .env are already on the host"
    with_fake_env _body_unlabelled_running_version_is_unknown
    ok "a running image without a usable version label is checked as unknown"
    with_fake_env _body_image_without_check_is_skipped
    ok "an image without contract-check.sh skips the check with a notice"
    with_fake_env _body_rollback_refused_retags_nothing
    ok "a refused rollback retags nothing and runs the check in the current image"
    with_fake_env _body_rollback_passes_schema_check
    ok "a rollback whose check passes promotes the target"
    with_fake_env _body_rollback_unlabelled_target_is_unknown
    ok "a rollback target without a label is checked as unknown"
    with_fake_env _body_rollback_two_steps
    ok "a rollback on a schema ahead of the current image is judged by the target, or refused"
    with_fake_env _body_schema_check_dry_run
    ok "dry-run prints the check commands; --help documents them"
}
test_schema_check

# --- blue/green topology (spec D5) ---
#
# 1. Single topology must not change in any observable way: the dry-run trace of each subcommand equals the one
#    recorded in bin/tests/remote-single-traces/, apart from the rsync lines that ship the blue/green tooling. @SANDBOX@ stands for the throwaway directory the script runs from.
_trace() { # _trace ARGS...  -> dry-run output, sandbox path normalised, shipping lines removed
    PATH="${FAKE_ENV}/trace-shim:${PATH}" "${FAKE_ENV}/bin/remote.sh" --dry-run "$@" 2>&1 | sed "s#${FAKE_ENV}#@SANDBOX@#g" \
        | grep -v -e 'bin/bluegreen.sh' -e 'docker-compose.bluegreen.yml' || true
}
_body_single_trace_unchanged() {
    local name args want got
    local TRACES="${REPO_ROOT}/bin/tests/remote-single-traces"
    # A dry run still asks the real docker one thing: whether wikantik:latest exists here (_prune_local).
    # The traces were recorded on a machine that had it; answer that way, so a CI runner without the
    # image gets the same trace. Any other docker call fails the trace loudly.
    mkdir -p "${FAKE_ENV}/trace-shim"
    cat > "${FAKE_ENV}/trace-shim/docker" <<'SHIM'
#!/usr/bin/env bash
if [[ "$*" == "image inspect wikantik:latest" ]]; then exit 0; fi
echo "trace-shim docker: unexpected call: $*" >&2
exit 1
SHIM
    chmod +x "${FAKE_ENV}/trace-shim/docker"
    for name in deploy deploy-pull rollback rollback-to status restore; do
        case "${name}" in
            deploy) args=(deploy --skip-build) ;;
            deploy-pull) args=(deploy --pull v1.2.3) ;;
            rollback) args=(rollback) ;;
            rollback-to) args=(rollback --to 2.3.10) ;;
            status) args=(status) ;;
            restore) args=(restore /backups/daily/2026-05-14) ;;
        esac
        want="$(cat "${TRACES}/${name}.trace")"
        got="$(_trace "${args[@]}")"
        [[ "${got}" == "${want}" ]] || fail "single-topology ${name} trace changed:
$(diff <(printf '%s\n' "${want}") <(printf '%s\n' "${got}") | head -30)"
    done
}
_body_single_ships_the_tooling() {
    local name out
    for name in "deploy --skip-build" "rollback" "rollback --to 2.3.10"; do
        # shellcheck disable=SC2086
        out="$("${FAKE_ENV}/bin/remote.sh" --dry-run ${name} 2>&1)"
        grep -F 'rsync' <<<"${out}" | grep -q 'bin/container.sh' || fail "${name}: container.sh was not shipped"
        grep -F 'rsync' <<<"${out}" | grep -q 'bin/bluegreen.sh' || fail "${name}: bluegreen.sh was not shipped"
        grep -F 'rsync' <<<"${out}" | grep -q 'docker-compose.bluegreen.yml' || fail "${name}: the overlay was not shipped"
        grep -F 'rsync' <<<"${out}" | grep -q 'docker/proxy/Caddyfile' || fail "${name}: the Caddyfile was not shipped"
    done
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run status 2>&1)"
    grep -q 'rsync' <<<"${out}" && fail "status must not ship anything"
    return 0
}
test_single_topology_unchanged() {
    with_fake_env _body_single_trace_unchanged
    ok "single topology: deploy, deploy --pull, rollback, rollback --to, status and restore dry-run traces are unchanged"
    with_fake_env _body_single_ships_the_tooling
    ok "deploy, rollback and rollback --to rsync container.sh, bluegreen.sh, the overlay and the Caddyfile"
}
test_single_topology_unchanged

# A real run (not dry): the ssh stub runs the remote text locally, so `.topology` in the fake repo dir is read for real.
_bg_run() { # _bg_run OLD NEW "remote args" [VAR=val ...]
    local old="$1" new="$2" remote_args="$3"; shift 3
    REMOTE_ARGS="${remote_args}" _deploy_with "${old}" "${new}" "$@"
}
_ord() { # _ord A B -> line numbers of the first A and B in order.log must be ordered A < B
    local a b
    a="$(grep -n -m1 -e "$1" "${FAKE_ENV}/order.log" | cut -d: -f1 || true)"; b="$(grep -n -m1 -e "$2" "${FAKE_ENV}/order.log" | cut -d: -f1 || true)"
    [[ -n "${a}" && -n "${b}" ]] || fail "order.log lacks '$1' or '$2': $(cat "${FAKE_ENV}/order.log")"
    [[ "${a}" -lt "${b}" ]] || fail "'$1' must come before '$2': $(cat "${FAKE_ENV}/order.log")"
}
_body_bg_deploy() {
    _bg_run old1 new1 "deploy --skip-build --health-timeout=30" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "blue/green deploy failed (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    grep -qx 'release wikantik:latest' "${FAKE_ENV}/bluegreen.log" || fail "no release: $(cat "${FAKE_ENV}/bluegreen.log")"
    grep -q 'contract-check deploy 1.1.0' "${FAKE_ENV}/compose.log" || fail "the schema check did not run: $(cat "${FAKE_ENV}/compose.log")"
    _ord 'compose-run' 'bluegreen release'
    grep -q 'ps -q wikantik' "${FAKE_ENV}/container.log" || fail "the schema check does not read the running container through container.sh"
    if grep -qE 'up -d|force-recreate' "${FAKE_ENV}/container.log"; then fail "blue/green deploy ran steps 7-9: $(cat "${FAKE_ENV}/container.log")"; fi
    grep -qx 'wikantik:rollback old1' "${FAKE_ENV}/tags" || fail "step 6a: rollback target not set: $(cat "${FAKE_ENV}/tags")"
    grep -qx 'wikantik:1.1.0 new1' "${FAKE_ENV}/tags" || fail "step 6a: version tag not made: $(cat "${FAKE_ENV}/tags")"
    grep -q 'verified the running container' <<<"${DEPLOY_OUT}" && fail "7a ran in blue/green"
    grep -q 'Deploy healthy' <<<"${DEPLOY_OUT}" || fail "no final health poll: ${DEPLOY_OUT}"
    grep -q -- '--keep 2' "${FAKE_ENV}/prune.log" || fail "a healthy deploy does not prune"
    grep -q 'bluegreen.sh' "${FAKE_ENV}/rsync.log" || fail "the tooling was not shipped: $(cat "${FAKE_ENV}/rsync.log")"
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "latest does not name the running image: $(cat "${FAKE_ENV}/tags")"
    _ord 'bluegreen release' 'docker tag act1 wikantik:latest'
}
_body_bg_deploy_release_fails() {
    _bg_run old1 new1 "deploy --skip-build --health-timeout=30" BG=1 BG_RC=1
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "a failed release must fail the deploy (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    if grep -qE 'up -d|force-recreate' "${FAKE_ENV}/container.log"; then fail "no auto-rollback beyond release: $(cat "${FAKE_ENV}/container.log")"; fi
    grep -q 'Deploy healthy' <<<"${DEPLOY_OUT}" && fail "reported healthy after a failed release"
    grep -qx 'wikantik:rollback old1' "${FAKE_ENV}/tags" || fail "rollback target lost: $(cat "${FAKE_ENV}/tags")"
    grep -q 'bluegreen.sh status' <<<"${DEPLOY_OUT}" || fail "the failure does not say where to look: ${DEPLOY_OUT}"
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "a failed release left latest off the running image: $(cat "${FAKE_ENV}/tags")"
    _ord 'bluegreen release' 'docker tag act1 wikantik:latest'
    [[ ! -s "${FAKE_ENV}/prune.log" ]] || fail "pruned after a failed release"
}
_body_bg_deploy_health_fails() {
    _bg_run old1 new1 "deploy --skip-build --health-timeout=1" BG=1 CURL_RC=1
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "a failed final health poll must fail the deploy (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    if grep -qE 'up -d|force-recreate' "${FAKE_ENV}/container.log"; then fail "auto-rollback ran in blue/green: $(cat "${FAKE_ENV}/container.log")"; fi
    grep -q 'did not return 200' <<<"${DEPLOY_OUT}" || fail "no health failure message: ${DEPLOY_OUT}"
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "latest does not name the running image after a failed poll: $(cat "${FAKE_ENV}/tags")"
    [[ ! -s "${FAKE_ENV}/prune.log" ]] || fail "pruned after a failed health poll"
}
_body_bg_deploy_dry_run() {
    local out
    out="$(DRY_RUN_TOPOLOGY=bluegreen "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)"
    grep -q 'bin/bluegreen.sh release wikantik:latest' <<<"${out}" || fail "dry-run: no release: ${out}"
    grep -qE 'up -d|force-recreate|verified the running' <<<"${out}" && fail "dry-run: steps 7-9 present: ${out}"
    grep -q 'poll .* every 3s' <<<"${out}" || fail "dry-run: no health poll line: ${out}"
    return 0
}
_body_bg_rollback() {
    _bg_run old1 new1 "rollback" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "blue/green rollback failed: ${DEPLOY_OUT}"
    grep -qx 'rollback' "${FAKE_ENV}/bluegreen.log" || fail "no bluegreen.sh rollback: $(cat "${FAKE_ENV}/bluegreen.log")"
    if grep -qE 'up -d|force-recreate' "${FAKE_ENV}/container.log"; then fail "blue/green rollback recreated a service"; fi
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "rollback did not retag latest to the active image: $(cat "${FAKE_ENV}/tags")"
    _ord 'bluegreen rollback' 'docker tag act1 wikantik:latest'
    grep -q 'bluegreen.sh' "${FAKE_ENV}/rsync.log" || fail "the tooling was not shipped before rolling back"
}
_body_bg_rollback_fails() {
    _bg_run old1 new1 "rollback" BG=1 BG_RC=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a failed bluegreen.sh rollback exited 0: ${DEPLOY_OUT}"
    grep -q 'Rollback complete' <<<"${DEPLOY_OUT}" && fail "claimed success: ${DEPLOY_OUT}"
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "a failed rollback left latest off the running image: $(cat "${FAKE_ENV}/tags")"
    return 0
}
_body_bg_retag_failure_only_warns() {
    _bg_run old1 new1 "rollback" BG=1 NOACTIVE=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "a retag that finds no active slot failed the rollback: ${DEPLOY_OUT}"
    grep -q 'wikantik:latest left unchanged' <<<"${DEPLOY_OUT}" || fail "no warning: ${DEPLOY_OUT}"
}
_body_bg_rollback_to() {
    _bg_run old1 new1 "rollback --to 1.0.0" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "blue/green rollback --to failed: ${DEPLOY_OUT}"
    grep -q 'contract-check rollback 1.1.0' "${FAKE_ENV}/compose.log" || fail "no rollback-mode schema check: $(cat "${FAKE_ENV}/compose.log")"
    grep -qx 'release wikantik:1.0.0' "${FAKE_ENV}/bluegreen.log" || fail "no release of the target: $(cat "${FAKE_ENV}/bluegreen.log")"
    _ord 'compose-run' 'bluegreen release wikantik:1.0.0'
    _ord 'bluegreen release wikantik:1.0.0' 'docker tag act1 wikantik:latest'
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "rollback --to left latest off the running image: $(cat "${FAKE_ENV}/tags")"
    if grep -qE 'up -d|force-recreate' "${FAKE_ENV}/container.log"; then fail "blue/green rollback --to recreated a service"; fi
}
_body_bg_rollback_to_refused() {
    _bg_run old1 new1 "rollback --to 1.0.0" BG=1 CHECK_RC=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a refused rollback exited 0"
    [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "a refused rollback still called bluegreen.sh: $(cat "${FAKE_ENV}/bluegreen.log")"
}
_body_bg_rollback_dry_run() {
    local out
    out="$(DRY_RUN_TOPOLOGY=bluegreen "${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>&1)"
    grep -q 'bin/bluegreen.sh rollback' <<<"${out}" || fail "dry-run: no rollback: ${out}"
    out="$(DRY_RUN_TOPOLOGY=bluegreen "${FAKE_ENV}/bin/remote.sh" --dry-run rollback --to 2.3.10 2>&1)"
    grep -q 'bin/bluegreen.sh release wikantik:2.3.10' <<<"${out}" || fail "dry-run: no release: ${out}"
    grep -q 'in_image wikantik:latest contract-check rollback' <<<"${out}" || fail "dry-run: no schema check: ${out}"
    return 0
}
test_bluegreen_deploy_rollback() {
    with_fake_env _body_bg_deploy
    ok "blue/green deploy: steps 1-6a, then bluegreen.sh release wikantik:latest, then the health poll; no up -d"
    with_fake_env _body_bg_deploy_release_fails
    ok "blue/green deploy: a failed release fails the deploy with no auto-rollback"
    with_fake_env _body_bg_deploy_health_fails
    ok "blue/green deploy: a failed final health poll fails without auto-rollback"
    with_fake_env _body_bg_deploy_dry_run
    ok "blue/green deploy dry-run shows release and no steps 7-9"
    with_fake_env _body_bg_rollback
    ok "blue/green rollback calls bluegreen.sh rollback"
    with_fake_env _body_bg_rollback_fails
    ok "blue/green rollback propagates a failure, and still retags latest"
    with_fake_env _body_bg_retag_failure_only_warns
    ok "a retag that finds no active slot only warns"
    with_fake_env _body_bg_rollback_to
    ok "blue/green rollback --to: rollback-mode schema check, then bluegreen.sh release wikantik:X.Y.Z"
    with_fake_env _body_bg_rollback_to_refused
    ok "blue/green rollback --to refused by the schema check never reaches bluegreen.sh"
    with_fake_env _body_bg_rollback_dry_run
    ok "blue/green rollback dry-runs"
}
test_bluegreen_deploy_rollback

# --- telling WikantikWork (SA-88) ---
NEW_SHA=1111111111111111111111111111111111111111; OLD_SHA=2222222222222222222222222222222222222222
_reports() { # _reports N - the number of reports the last run sent
    [[ "$(wc -l < "${FAKE_ENV}/reports.log")" -eq "$1" ]] || fail "want $1 report(s), got: $(cat "${FAKE_ENV}/reports.log")
${DEPLOY_OUT}"
}
_reported() { grep -qF -- "$1" "${FAKE_ENV}/reports.log" || fail "the report lacks '$1': $(cat "${FAKE_ENV}/reports.log")"; }
_body_report_deploy() {
    local labels="LABELS=wikantik:latest=2.12.1 wikantik:__deploy_prev=2.12.0" revs="REVS=wikantik:latest=${NEW_SHA} wikantik:__deploy_prev=${OLD_SHA}" topo
    for topo in "" 1; do
        _bg_run old1 new1 "deploy --skip-build --health-timeout=30" BG="${topo}" CURL_RC=0 "${labels}" "${revs}"
        [[ "${DEPLOY_RC}" -eq 0 ]] || fail "a report that failed changed the exit code (${DEPLOY_RC}): ${DEPLOY_OUT}"
        _reports 1
        _reported '--version|2.12.1|'; _reported '--outcome|verified|'; _reported '--evidence|'
        _reported "--commit|${NEW_SHA}|--since|${OLD_SHA}|"
        grep -qE -- '--started\|[0-9T:-]+Z\|--finished\|[0-9T:-]+Z\|' "${FAKE_ENV}/reports.log" || fail "times: $(cat "${FAKE_ENV}/reports.log")"
    done
    grep -qE '^wikantik-wiki .*/report-wikantik-wiki\.env .*/reports-wikantik-wiki$' "${FAKE_ENV}/reports.settings" || fail "settings: $(cat "${FAKE_ENV}/reports.settings")"
    _bg_run old1 new1 "deploy --skip-build --health-timeout=1" CURL_RC=1 "${labels}"
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "exit code of a failed deploy: ${DEPLOY_RC}"
    _reports 1; _reported '--version|2.12.1|'; _reported '--outcome|failed|'; _reported '--note|'
    grep -q -- '--commit' "${FAKE_ENV}/reports.log" && fail "commits without a known commit: $(cat "${FAKE_ENV}/reports.log")"
    return 0
}
_body_report_only_what_reached_production() {
    local how="deploy --skip-build --health-timeout=30"
    _bg_run old1 new1 "${how}" CHECK_RC=1;                                       _reports 0
    _bg_run old1 new1 "${how}" BG=1 BG_RC=1 "BG_SAYS=bluegreen.sh: 5/7 checking the hold"; _reports 0
    grep -q 'did not reach production' <<<"${DEPLOY_OUT}" || fail "it does not say why there is no report: ${DEPLOY_OUT}"
    _bg_run old1 new1 "${how}" BG=1 BG_RC=1 "BG_SAYS=bluegreen.sh: 6/7 waiting";  _reports 1; _reported '--outcome|failed|'
    _bg_run old1 new1 "${how}" BG=1 BG_RC=255 "BG_SAYS=bluegreen.sh: 6/7 waiting"; _reports 0
    grep -q 'outcome is not known' <<<"${DEPLOY_OUT}" || fail "a lost connection is not a failed deploy: ${DEPLOY_OUT}"
    "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build >/dev/null 2>&1;    _reports 0
    grep -A12 'say "5/7' "${REPO_ROOT}/bin/bluegreen.sh" | grep -A4 'dc stop' | grep -q 'say "6/7' \
        || fail "bluegreen.sh no longer says 6/7 right after it stops the active slot; remote.sh reads that line"
    : > "${FAKE_ENV}/replica.env"; echo "LOCAL_ENV_FILE=replica.env" >> "${FAKE_ENV}/remote.env"
    _bg_run old1 new1 "${how}" CURL_RC=0;                                        _reports 0
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "replica deploy: ${DEPLOY_OUT}"
}
_body_report_rollback() {
    _bg_run old1 new1 "rollback --to 1.0.0" "LABELS=wikantik:latest=2.12.1 wikantik:1.0.0=1.0.0"
    _reports 0   # the stub's label belongs to the tag, so latest did not get older
    # wikantik:latest is 2.12.1 until something is tagged onto it.
    sed -i 's@^case "$1" in$@if [[ "$*" == *version*wikantik:latest \&\& -s "'"${FAKE_ENV}"'/order.log" ]] \&\& grep -q "wikantik:latest$" "'"${FAKE_ENV}"'/order.log"; then echo "${AFTER}"; exit; fi\n&@' "${FAKE_ENV}/stub/docker"
    local after
    for after in 1.0.0 2.12.1 2.13.0; do
        : > "${FAKE_ENV}/order.log"; : > "${FAKE_ENV}/reports.log"
        printf 'wikantik:latest new1\nwikantik:1.0.0 old1\n' > "${FAKE_ENV}/tags"
        DEPLOY_OUT="$(AFTER="${after}" LABELS="wikantik:latest=2.12.1" PATH="${FAKE_ENV}/stub:${PATH}" "${FAKE_ENV}/bin/remote.sh" rollback --to 1.0.0 2>&1 </dev/null)" \
            || fail "rollback failed: ${DEPLOY_OUT}"
        if [[ "${after}" == 1.0.0 ]]; then _reports 1; _reported '--rolled-back|2.12.1|'; else _reports 0; fi
    done
}
_body_report_without_a_key() {
    _bg_run old1 new1 "deploy --skip-build --health-timeout=30" CURL_RC=0   # lays down the stubs
    cp "${REPO_ROOT}/bin/report-deployment.sh" "${FAKE_ENV}/bin/"; mkdir -p "${FAKE_ENV}/home"
    printf 'wikantik:latest old1\n' > "${FAKE_ENV}/tags"
    local rc=0 out
    out="$(env -u WORK_API_TOKEN -u WORK_API_URL -u ONCALL_CHANGE_URL -u ONCALL_CHANGE_KEY -u WORK_REPORT_ENV_FILE HOME="${FAKE_ENV}/home" CURL_RC=0 \
        PATH="${FAKE_ENV}/stub:${PATH}" "${FAKE_ENV}/bin/remote.sh" deploy --skip-build --health-timeout=30 2>&1 </dev/null)" || rc=$?
    [[ "${rc}" -eq 0 ]] || fail "without a key the deploy failed (${rc}): ${out}"
    [[ "$(grep -c 'report-deployment' <<<"${out}")" -eq 1 ]] && grep -q 'not reported: no token is set' <<<"${out}" || fail "want one line: ${out}"
    [[ -z "$(ls -A "${FAKE_ENV}/home")" ]] || fail "left something behind: $(find "${FAKE_ENV}/home")"
}
test_reports() {
    with_fake_env _body_report_deploy
    ok "a deploy that reached production is reported once, good or bad, and the report never changes its exit code"
    with_fake_env _body_report_only_what_reached_production
    ok "no report of a deploy that was refused, never reached production, was a dry run or went to a replica; none of a guess"
    with_fake_env _body_report_rollback
    ok "a rollback to an older version is reported, one to a newer or the same version is not"
    with_fake_env _body_report_without_a_key
    ok "without a key the deploy says one line and goes on"
}
test_reports

_body_topology_prints() {
    _bg_run old1 new1 "topology"
    [[ "${DEPLOY_RC}" -eq 0 && "${DEPLOY_OUT}" == "single" ]] || fail "topology (single host) printed '${DEPLOY_OUT}' rc ${DEPLOY_RC}"
    _bg_run old1 new1 "topology" BG=1
    [[ "${DEPLOY_RC}" -eq 0 && "${DEPLOY_OUT}" == "bluegreen" ]] || fail "topology (blue/green host) printed '${DEPLOY_OUT}' rc ${DEPLOY_RC}"
    [[ ! -s "${FAKE_ENV}/rsync.log" ]] || fail "printing the topology shipped files"
}
_body_topology_enable() {
    _bg_run old1 new1 "topology bluegreen"
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "topology bluegreen failed: ${DEPLOY_OUT}"
    grep -qx 'enable' "${FAKE_ENV}/bluegreen.log" || fail "no enable: $(cat "${FAKE_ENV}/bluegreen.log")"
    _ord 'bluegreen enable' 'docker tag .* wikantik:latest'
    if ! grep -q 'bluegreen.sh' "${FAKE_ENV}/rsync.log" || ! grep -q 'docker-compose.bluegreen.yml' "${FAKE_ENV}/rsync.log"; then
        fail "the tooling was not shipped: $(cat "${FAKE_ENV}/rsync.log")"
    fi
    _bg_run old1 new1 "topology bluegreen" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "enabling an enabled host must exit 0: ${DEPLOY_OUT}"
    grep -qi 'already' <<<"${DEPLOY_OUT}" || fail "no 'already' message: ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "enable ran on a blue/green host"
}
_body_topology_disable() {
    _bg_run old1 new1 "topology single" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "topology single failed: ${DEPLOY_OUT}"
    grep -qx 'disable' "${FAKE_ENV}/bluegreen.log" || fail "no disable: $(cat "${FAKE_ENV}/bluegreen.log")"
    _bg_run old1 new1 "topology single"
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "disabling a single host must exit 0: ${DEPLOY_OUT}"
    grep -qi 'already' <<<"${DEPLOY_OUT}" || fail "no 'already' message: ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "disable ran on a single host"
}
_body_topology_failure_and_usage() {
    _bg_run old1 new1 "topology bluegreen" BG_RC=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a failed enable exited 0"
    _bg_run old1 new1 "topology sideways"
    [[ "${DEPLOY_RC}" -eq 2 ]] || fail "a bad topology must exit 2, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
    _bg_run old1 new1 "topology bluegreen extra"
    [[ "${DEPLOY_RC}" -eq 2 ]] || fail "an extra argument must exit 2, got ${DEPLOY_RC}"
}
_body_topology_takes_the_lock() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run topology bluegreen 2>&1)"
    grep -q 'flock' <<<"${out}" || fail "topology change did not take the deploy lock: ${out}"
    grep -q 'bin/bluegreen.sh enable' <<<"${out}" || fail "dry-run: no enable: ${out}"
    grep -q 'bin/bluegreen.sh' <<<"$(grep rsync <<<"${out}")" || fail "dry-run: tooling not shipped: ${out}"
    out="$(DRY_RUN_TOPOLOGY=bluegreen "${FAKE_ENV}/bin/remote.sh" --dry-run topology single 2>&1)"
    grep -q 'bin/bluegreen.sh disable' <<<"${out}" || fail "dry-run: no disable: ${out}"
    out="$("${FAKE_ENV}/bin/remote.sh" topology --help 2>&1)"
    grep -q 'bluegreen' <<<"${out}" || fail "topology --help is empty: ${out}"
}
test_topology_subcommand() {
    with_fake_env _body_topology_prints
    ok "topology with no argument prints the remote topology"
    with_fake_env _body_topology_enable
    ok "topology bluegreen ships the tooling and runs enable; refuses (exit 0) when already blue/green"
    with_fake_env _body_topology_disable
    ok "topology single runs disable; refuses (exit 0) when already single"
    with_fake_env _body_topology_failure_and_usage
    ok "topology: a failing enable fails; a bad argument is a usage error"
    with_fake_env _body_topology_takes_the_lock
    ok "topology change takes the deploy lock (dry-run), --help documents it"
}
test_topology_subcommand

_body_bg_status() {
    _bg_run old1 new1 "status" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "blue/green status failed: ${DEPLOY_OUT}"
    grep -qx 'status' "${FAKE_ENV}/bluegreen.log" || fail "status did not ask bluegreen.sh: $(cat "${FAKE_ENV}/bluegreen.log")"
    _bg_run old1 new1 "status"
    [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "single status called bluegreen.sh"
}
# Review focus 4: restoring an old dump (hold=true or a stale holder) must not leave the wiki with no active container.
# The sidecar restore needs db and backup UP, so only the app containers go down (never `container.sh down`).
_body_bg_restore() {
    local R='restore /backups/daily/2026-05-14'
    _bg_run old1 new1 "${R}" BG=1
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "blue/green restore failed: ${DEPLOY_OUT}"
    grep -qx 'reset-lease' "${FAKE_ENV}/bluegreen.log" || fail "no reset-lease: $(cat "${FAKE_ENV}/bluegreen.log")"
    grep -q 'container -e prod down' "${FAKE_ENV}/order.log" && fail "restore ran down (removes db and backup): $(cat "${FAKE_ENV}/order.log")"
    grep -q -e '-f docker-compose.bluegreen.yml .*rm -s -f wikantik-blue wikantik-green$' "${FAKE_ENV}/order.log" \
        || fail "the slots were not removed: $(cat "${FAKE_ENV}/order.log")"
    _ord 'rm -s -f wikantik-blue wikantik-green$' 'container -e prod up -d --no-recreate db backup'
    _ord 'container -e prod up -d --no-recreate db backup' 'container -e prod restore'
    _ord 'container -e prod restore' 'bluegreen reset-lease'
    _ord 'bluegreen reset-lease' 'container -e prod up -d --no-recreate$'
    # wikantik:latest names the image the active slot runs once one is active (as after every blue/green path)
    _ord 'container -e prod up -d --no-recreate$' 'docker tag act1 wikantik:latest'
    grep -qx 'wikantik:latest act1' "${FAKE_ENV}/tags" || fail "restore did not retag latest to the active image: $(cat "${FAKE_ENV}/tags")"
    # single
    _bg_run old1 new1 "${R}"
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "single restore failed: ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "single restore called bluegreen.sh"
    grep -q 'container -e prod down' "${FAKE_ENV}/order.log" && fail "single restore ran down: $(cat "${FAKE_ENV}/order.log")"
    grep -q 'bluegreen.yml' "${FAKE_ENV}/order.log" && fail "single restore used the overlay"
    _ord 'rm -s -f wikantik$' 'container -e prod up -d --no-recreate db backup'
    _ord 'container -e prod up -d --no-recreate db backup' 'container -e prod restore'
    _ord 'container -e prod restore' 'container -e prod up -d$'
    grep -q 'docker tag .* wikantik:latest' "${FAKE_ENV}/order.log" && fail "single restore retagged latest: $(cat "${FAKE_ENV}/order.log")"
    # reset-lease fails: the app stays down, with a way out
    _bg_run old1 new1 "${R}" BG=1 BG_RC=1
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "restore went on although reset-lease failed (rc ${DEPLOY_RC})"
    grep -q 'lease reset failed; app containers left down; fix, then bin/container.sh -e prod up -d' <<<"${DEPLOY_OUT}" || fail "no recovery message: ${DEPLOY_OUT}"
    grep -q 'container -e prod up -d --no-recreate$' "${FAKE_ENV}/order.log" && fail "the app was started after a failed reset-lease"
    return 0
}
test_bluegreen_status_restore() {
    with_fake_env _body_bg_status
    ok "status appends bluegreen.sh status in blue/green only"
    with_fake_env _body_bg_restore
    ok "restore runs reset-lease after the restore and before up in blue/green only"
}
test_bluegreen_status_restore

_body_bg_schema_check_no_active_slot() {
    _bg_run old1 new1 "deploy --skip-build --health-timeout=30" BG=1 NOACTIVE=1
    [[ "${DEPLOY_RC}" -ne 0 ]] || fail "a deploy with no active slot went through: ${DEPLOY_OUT}"
    grep -q 'no active slot (bin/bluegreen.sh status)' <<<"${DEPLOY_OUT}" || fail "no 'no active slot' message: ${DEPLOY_OUT}"
    grep -q 'cannot list the running container' <<<"${DEPLOY_OUT}" && fail "the single-topology message was used: ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "release ran without an active slot"
}
# The main safety assertion: a host that cannot be asked about its topology is never taken for single, so none of
# deploy's steps 5-9 (nor rollback's) run against it.
_body_probe_failure_stops_everything() {
    local args
    for args in "deploy --skip-build --health-timeout=1" "rollback" "rollback --to 1.0.0" "status" "restore /backups/x"; do
        _bg_run old1 new1 "${args}" BG=1 PROBE_FAIL=1
        [[ "${DEPLOY_RC}" -eq 1 ]] || fail "'${args}': a failed topology probe must exit 1, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
        [[ ! -s "${FAKE_ENV}/container.log" ]] || fail "'${args}': ran container.sh after a failed probe: $(cat "${FAKE_ENV}/container.log")"
        [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "'${args}': ran bluegreen.sh after a failed probe"
        [[ ! -s "${FAKE_ENV}/compose.log" ]] || fail "'${args}': ran compose after a failed probe"
        grep -q 'docker tag' "${FAKE_ENV}/order.log" && fail "'${args}': retagged after a failed probe"
        [[ ! -s "${FAKE_ENV}/prune.log" ]] || fail "'${args}': pruned after a failed probe"
    done
}
_body_unreadable_marker_is_not_single() {
    [[ "$(id -u)" -ne 0 ]] || { echo "skip: root reads any file"; return 0; }
    _bg_run old1 new1 "deploy --skip-build --health-timeout=1" BG=1 UNREADABLE=1
    chmod 644 "${FAKE_ENV}/repo/.topology" 2>/dev/null || true
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "an unreadable .topology must fail, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
    [[ ! -s "${FAKE_ENV}/container.log" ]] || fail "ran container.sh with an unreadable marker: $(cat "${FAKE_ENV}/container.log")"
}
_body_slot_without_marker_is_refused() {
    local args
    for args in "deploy --skip-build --health-timeout=1" "rollback" "topology"; do
        _bg_run old1 new1 "${args}" PS_NAMES="jspwiki-wikantik-blue-1"
        [[ "${DEPLOY_RC}" -eq 1 ]] || fail "'${args}': a slot container with no blue/green marker must be refused, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
        grep -q 'wikantik-blue' <<<"${DEPLOY_OUT}" || fail "'${args}': the refusal does not name the container: ${DEPLOY_OUT}"
        [[ ! -s "${FAKE_ENV}/container.log" && ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "'${args}': ran something"
    done
    _bg_run old1 new1 "topology" PS_NAMES="jspwiki-wikantik-1 jspwiki-db-1"
    [[ "${DEPLOY_RC}" -eq 0 && "${DEPLOY_OUT}" == "single" ]] || fail "plain containers must not trip the guard: ${DEPLOY_OUT}"
}
_body_dry_run_notes_the_assumed_topology() {
    local out err
    err="$(DRY_RUN_TOPOLOGY=bluegreen "${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>&1 >/dev/null)"
    grep -q 'dry run assumes topology bluegreen' <<<"${err}" || fail "no stderr note: ${err}"
    err="$("${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>&1 >/dev/null)"
    grep -q 'assumes' <<<"${err}" && fail "a plain dry run printed a note: ${err}"
    return 0
}
_body_dry_run_shows_retag() {
    local out
    out="$(DRY_RUN_TOPOLOGY=bluegreen "${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>/dev/null)"
    grep -q 'bin/bluegreen.sh rollback' <<<"${out}" || fail "no rollback: ${out}"
    awk '/bin\/bluegreen.sh rollback/{r=1} r && /wikantik:latest/{f=1} END{exit !f}' <<<"${out}" || fail "no retag after rollback in the trace: ${out}"
}
test_bluegreen_hardening() {
    with_fake_env _body_bg_schema_check_no_active_slot
    ok "blue/green: the schema check with no active slot says so"
    with_fake_env _body_probe_failure_stops_everything
    ok "a failing topology probe exits 1 and runs nothing (deploy, rollback, status, restore)"
    with_fake_env _body_unreadable_marker_is_not_single
    ok "an unreadable .topology fails, never single"
    with_fake_env _body_slot_without_marker_is_refused
    ok "a wikantik-blue/green container with a single (or absent) marker is refused"
    with_fake_env _body_dry_run_notes_the_assumed_topology
    ok "a dry run with DRY_RUN_TOPOLOGY says so on stderr"
    with_fake_env _body_dry_run_shows_retag
    ok "the dry-run trace shows the retag after the bluegreen.sh call"
}
test_bluegreen_hardening

_body_status_with_inconsistent_marker_warns() {
    _bg_run old1 new1 "status" PS_NAMES="jspwiki-wikantik-green-1"
    [[ "${DEPLOY_RC}" -eq 0 ]] || fail "status must not refuse an inconsistent host (rc ${DEPLOY_RC}): ${DEPLOY_OUT}"
    grep -q 'WARNING: inconsistent topology' <<<"${DEPLOY_OUT}" || fail "no warning: ${DEPLOY_OUT}"
    grep -qx 'status' "${FAKE_ENV}/bluegreen.log" || fail "the blue/green view was not shown: $(cat "${FAKE_ENV}/bluegreen.log")"
    _bg_run old1 new1 "deploy --skip-build --health-timeout=1" PS_NAMES="jspwiki-wikantik-green-1"
    [[ "${DEPLOY_RC}" -eq 1 ]] || fail "deploy must still refuse (rc ${DEPLOY_RC})"
}
_body_restore_failure_hint() {
    local bg
    for bg in "" 1; do
        if [[ -n "${bg}" ]]; then _bg_run old1 new1 "restore /backups/x" BG=1 RESTORE_RC=1
        else _bg_run old1 new1 "restore /backups/x" RESTORE_RC=1; fi
        [[ "${DEPLOY_RC}" -eq 1 ]] || fail "failed restore (bg='${bg}') must exit 1, got ${DEPLOY_RC}: ${DEPLOY_OUT}"
        grep -q 'restore failed; app containers left down; fix, then bin/container.sh -e prod up -d' <<<"${DEPLOY_OUT}" || fail "no hint (bg='${bg}'): ${DEPLOY_OUT}"
        grep -q 'container -e prod up -d$' "${FAKE_ENV}/order.log" && fail "the app was started after a failed restore"
        [[ ! -s "${FAKE_ENV}/bluegreen.log" ]] || fail "reset-lease ran after a failed restore"
    done
    return 0
}
_body_restore_script_hint() {
    grep -q 'bin/container.sh -e prod up -d' "${REPO_ROOT}/docker/backup/restore.sh" || fail "restore.sh does not hint at container.sh"
    grep -q 'docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d wikantik' "${REPO_ROOT}/docker/backup/restore.sh" \
        && fail "restore.sh still prints the raw compose hint (starts a single-mode writer in blue/green)"
    return 0
}
test_round2() {
    with_fake_env _body_status_with_inconsistent_marker_warns
    ok "status warns about slot containers without a bluegreen marker and shows the blue/green view; deploy still refuses"
    with_fake_env _body_restore_failure_hint
    ok "a failed sidecar restore prints a recovery hint and exits 1 (single and blue/green)"
    with_fake_env _body_restore_script_hint
    ok "restore.sh hints at container.sh, not raw compose"
}
test_round2

# --- per-host local env file (stage E): LOCAL_ENV_FILE in the remote env picks the file shipped as the remote .env ---
# The sandbox holds made-up env files only. Without LOCAL_ENV_FILE the choice is today's (.env.prod, else .env).
_env_ship_line() { # _env_ship_line OUTPUT -> the rsync line that ships the remote .env
    grep -F 'rsync' <<<"$1" | grep -F 'tester@test.example.invalid:/tmp/repo/.env' || true
}
_make_local_envs() {
    printf 'FAKE=prod\n' > "${FAKE_ENV}/.env.prod"
    printf 'FAKE=dev\n' > "${FAKE_ENV}/.env"
    printf 'FAKE=replica\n' > "${FAKE_ENV}/fixture.env"
}
_body_local_env_file_default() {
    _make_local_envs
    local cmd out line
    for cmd in "deploy --skip-build" bootstrap; do
        # shellcheck disable=SC2086
        out="$("${FAKE_ENV}/bin/remote.sh" --dry-run ${cmd} 2>&1)" || fail "${cmd} dry-run failed: ${out}"
        line="$(_env_ship_line "${out}")"
        grep -qF -- '--chmod=F600 .env.prod tester@' <<<"${line}" || fail "${cmd}: without LOCAL_ENV_FILE .env.prod should ship: ${line}"
    done
    rm -f "${FAKE_ENV}/.env.prod"
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || fail "deploy dry-run failed: ${out}"
    grep -qF -- '--chmod=F600 .env tester@' <<<"$(_env_ship_line "${out}")" || fail "without .env.prod, .env should ship"
    return 0
}
_body_local_env_file_set() {
    _make_local_envs
    echo 'LOCAL_ENV_FILE=fixture.env' >> "${FAKE_ENV}/remote.env"
    local cmd out line
    for cmd in "deploy --skip-build" bootstrap; do
        # shellcheck disable=SC2086
        out="$("${FAKE_ENV}/bin/remote.sh" --dry-run ${cmd} 2>&1)" || fail "${cmd} dry-run failed: ${out}"
        line="$(_env_ship_line "${out}")"
        [[ "$(grep -c . <<<"${line}")" == 1 ]] || fail "${cmd}: expected one .env ship line, got: ${line}"
        grep -qF -- '--chmod=F600 fixture.env tester@' <<<"${line}" || fail "${cmd}: LOCAL_ENV_FILE was not shipped: ${line}"
        grep -qF '.env.prod' <<<"${out}" && fail "${cmd}: .env.prod appears although LOCAL_ENV_FILE is set: ${out}"
    done
    return 0
}
_body_local_env_file_missing() {
    _make_local_envs
    echo 'LOCAL_ENV_FILE=absent.env' >> "${FAKE_ENV}/remote.env"
    local out rc=0
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || rc=$?
    [[ "${rc}" == 2 ]] || fail "a LOCAL_ENV_FILE that does not exist should exit 2, got ${rc}: ${out}"
    grep -q 'absent.env' <<<"${out}" || fail "the error does not name the file: ${out}"
    grep -q 'rsync' <<<"${out}" && fail "something was shipped although LOCAL_ENV_FILE is missing: ${out}"
    return 0
}
_body_local_env_file_only_from_remote_env() {
    _make_local_envs
    local out
    out="$(LOCAL_ENV_FILE=fixture.env "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || fail "deploy failed: ${out}"
    grep -qF -- '--chmod=F600 .env.prod tester@' <<<"$(_env_ship_line "${out}")" \
        || fail "a LOCAL_ENV_FILE from the calling shell must not count, only the remote env file's: $(_env_ship_line "${out}")"
    return 0
}
test_local_env_file() {
    with_fake_env _body_local_env_file_default
    ok "without LOCAL_ENV_FILE deploy and bootstrap ship .env.prod, else .env (today's choice)"
    with_fake_env _body_local_env_file_set
    ok "LOCAL_ENV_FILE in the remote env: deploy and bootstrap ship that file as the remote .env"
    with_fake_env _body_local_env_file_missing
    ok "a LOCAL_ENV_FILE that does not exist exits 2 and ships nothing"
    with_fake_env _body_local_env_file_only_from_remote_env
    ok "LOCAL_ENV_FILE counts only from the remote env file, not the calling shell"
    grep -q '^#\? \?LOCAL_ENV_FILE=' remote.env.example || fail "remote.env.example does not document LOCAL_ENV_FILE"
    ok "remote.env.example documents LOCAL_ENV_FILE"
}
test_local_env_file
