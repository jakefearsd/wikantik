#!/usr/bin/env bash
# Smoke tests for bin/remote.sh and the prod compose change.
# Pure dry-run + grep style — no real ssh, no real docker.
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
# Regression guard. The build context used to live only in
# docker-compose.prod.yml; both `container.sh build` and `remote.sh deploy`
# build against the *base* compose, so a base with no wikantik `build:` makes
# the build a silent no-op ("No services to build") that ships a stale image.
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
    echo "${out}" | grep -q "context: ${COMPOSE_TMP}" \
        || fail "base docker-compose.yml has no relative wikantik build context"
    ok "base compose carries the wikantik build context"
}
test_base_compose_has_wikantik_build

# --- compose: connection budget (two apps x pool + 20 <= max_connections) ---
# Rendered with `docker compose config` only (no container). Runs against the
# scratch project directory with an empty .env; no real .env is read.
POOL_MAX_TOTAL="$(sed -n 's/^ *maxTotal="\([0-9]*\)".*/\1/p' docker/entrypoint.sh | head -1)"
[[ -n "${POOL_MAX_TOTAL}" ]] || fail "could not read maxTotal from docker/entrypoint.sh"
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
        echo "${pc}" | grep -qx "${want}" || fail "prod db command lost ${want}"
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
               status pages-push pages-pull backup-trigger backup-pull restore; do
        echo "${out}" | grep -qw "${sub}" \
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
    echo "${out}" | grep -q "remote.env" \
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
    echo "${out}" | grep -q "REMOTE_HOST" \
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
    echo "${out}" | grep -q "ControlMaster=auto" \
        || fail "_ssh did not include ControlMaster=auto: ${out}"
    echo "${out}" | grep -q "tester@test.example.invalid" \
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
        echo "${out}" | grep -q "container.sh -e prod" \
            || fail "dry-run ${cmd} did not invoke remote container.sh -e prod: ${out}"
    done

    # logs default service: wikantik
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run logs 2>&1)"
    echo "${out}" | grep -q "logs wikantik" \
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
    echo "${out}" | grep -q "command -v docker" \
        || fail "bootstrap did not check for remote docker: ${out}"
    # Must create the three remote dirs
    echo "${out}" | grep -q "mkdir -p" \
        || fail "bootstrap did not create remote dirs: ${out}"
    echo "${out}" | grep -q "/tmp/pages" \
        || fail "bootstrap did not reference REMOTE_PAGES_DIR: ${out}"
    echo "${out}" | grep -q "/tmp/backups" \
        || fail "bootstrap did not reference REMOTE_BACKUP_DIR: ${out}"
    # Must rsync compose files
    echo "${out}" | grep -q "docker-compose.yml" \
        || fail "bootstrap did not rsync compose files: ${out}"
    echo "${out}" | grep -q "docker-compose.prod.yml" \
        || fail "bootstrap did not rsync prod overlay: ${out}"
    # Must NOT run up -d
    if echo "${out}" | grep -q "container.sh -e prod up"; then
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
    echo "${out}" | grep -q "docker tag wikantik:latest wikantik:__deploy_prev" \
        || fail "deploy did not snapshot the prior image: ${out}"
    # Image stream
    echo "${out}" | grep -q "docker save wikantik:latest" \
        || fail "deploy did not docker-save the image: ${out}"
    echo "${out}" | grep -q "docker load" \
        || fail "deploy did not docker-load on the remote: ${out}"
    # Remote up
    echo "${out}" | grep -q "container.sh -e prod up" \
        || fail "deploy did not up -d on remote: ${out}"
    # Lock acquisition
    echo "${out}" | grep -q "flock" \
        || fail "deploy did not acquire flock: ${out}"
    # rsync .env + compose
    echo "${out}" | grep -q "docker-compose.prod.yml" \
        || fail "deploy did not rsync prod overlay: ${out}"
}
test_deploy_dry_run_shape() {
    with_fake_env _body_deploy_dry_run_shape
    ok "deploy dry-run includes lock, tag-rollback, image stream, up, sync"
}

_body_deploy_help() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" deploy --help 2>&1)" \
        || fail "deploy --help non-zero"
    echo "${out}" | grep -q "health-timeout" \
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
    echo "${out}" | grep -q "mvn clean install" \
        || fail "deploy did not run the Maven build: ${out}"
    echo "${out}" | grep -q "container.sh build" \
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
    echo "${out}" | grep -q "docker tag wikantik:rollback wikantik:latest" \
        || fail "rollback did not re-promote :rollback: ${out}"
    echo "${out}" | grep -q "force-recreate wikantik" \
        || fail "rollback did not force-recreate wikantik: ${out}"
    echo "${out}" | grep -q "flock" \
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
    echo "${out}" | grep -q "rsync" \
        || fail "pages-push did not call rsync: ${out}"
    if echo "${out}" | grep -q -- "--delete"; then
        fail "pages-push must NOT pass --delete by default: ${out}"
    fi
    echo "${out}" | grep -q ":/tmp/pages" \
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
    if echo "${line}" | grep -qE -- ' -[a-zA-Z]*[apgo][a-zA-Z]* '; then
        fail "pages-push must not preserve perms/group/owner (-a/-p/-g/-o): ${line}"
    fi
    echo "${line}" | grep -q -- ' -rltvz ' \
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
    echo "${out}" | grep -q -- "--delete" \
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
    echo "${out}" | grep -q ":/tmp/pages/" \
        || fail "pages-pull did not read from REMOTE_PAGES_DIR: ${out}"
    if echo "${out}" | grep -q -- "--delete"; then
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
    echo "${out}" | grep -q "container.sh -e prod backup" \
        || fail "backup-trigger did not invoke remote backup: ${out}"
    echo "${out}" | grep -q "daily" \
        || fail "backup-trigger default tier should be daily: ${out}"

    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run backup-pull 2026-05-14 2>&1)" \
        || fail "backup-pull dry-run non-zero: ${out}"
    echo "${out}" | grep -q "/tmp/backups/" \
        || fail "backup-pull did not source REMOTE_BACKUP_DIR: ${out}"

    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run restore /backups/daily/2026-05-14 2>&1)" \
        || fail "restore dry-run non-zero: ${out}"
    echo "${out}" | grep -q "container.sh -e prod restore" \
        || fail "restore did not invoke remote restore: ${out}"
    echo "${out}" | grep -q "flock" \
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
        echo "${out}" | grep -qF "${needle}" \
            || fail "status missing '${needle}': ${out}"
    done
}
test_status_dry_run() {
    with_fake_env _body_status_dry_run
    ok "status dry-run gathers ps + health + df + pages-size + log tail"
}
test_status_dry_run

# --- Error-path tests (Phase 6, Task C) ---

_body_unknown_subcommand() {
    local out exit_code=0
    out="$("${FAKE_ENV}/bin/remote.sh" foobar 2>&1)" || exit_code=$?
    [[ "${exit_code}" -eq 2 ]] || fail "unknown subcommand should exit 2, got ${exit_code}: ${out}"
    echo "${out}" | grep -q "foobar" \
        || fail "unknown-subcommand error did not echo the bad name: ${out}"
    echo "${out}" | grep -qi "unknown subcommand" \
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
    echo "${out}" | grep -q "missing LOCAL_DIR" \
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
    echo "${out}" | grep -q "not a directory" \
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
    echo "${out}" | grep -q "missing REMOTE_PATH" \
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
    echo "${out}" | grep -qE "up to 120s" \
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
    echo "${out}" | grep -qE "up to 120s" \
        || fail "deploy did not propagate --health-timeout 120 (no 'up to 120s' line): ${out}"
}
test_deploy_health_timeout_flag_space() {
    with_fake_env _body_deploy_health_timeout_space
    ok "deploy --health-timeout 120 parses (space form)"
}
test_deploy_health_timeout_flag_space

# --- rollback target must survive a repeat deploy of the same image ---
#
# Regression guard for the 2.3.12 deploy: step 5 used to run an unconditional
# `docker tag wikantik:latest wikantik:rollback` *before* loading the new image.
# Re-running a deploy (retry, double-invoke, idempotent re-deploy) therefore
# copied the just-deployed image onto :rollback, destroying the only rollback
# target — prod ended up with :rollback == :latest == 2.3.12 and nothing to
# roll back to. The prior image is now parked under a temp tag and promoted to
# :rollback only once the new image's ID is known to differ.
_body_deploy_rollback_guard() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run non-zero: ${out}"

    echo "${out}" | grep -q "wikantik:__deploy_prev" \
        || fail "deploy did not park the prior image under a temp tag: ${out}"
    # The promote decision must be conditional on the IDs differing.
    echo "${out}" | grep -q 'rollback target left unchanged' \
        || fail "deploy has no same-image branch that preserves :rollback: ${out}"
    echo "${out}" | grep -q "docker tag wikantik:__deploy_prev wikantik:rollback" \
        || fail "deploy never promotes the prior image to :rollback: ${out}"
    # The old unconditional pre-load tagging must be gone.
    echo "${out}" | grep -q "docker tag wikantik:latest wikantik:rollback" \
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
    echo "${out}" | grep -q "deployed image is not the running image" \
        || fail "deploy does not verify the running container matches :latest: ${out}"
    echo "${out}" | grep -q "container.sh -e prod ps -q wikantik" \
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
    echo "${out}" | grep -q "org.opencontainers.image.version" \
        || fail "deploy does not read the version label to tag the image: ${out}"
    echo "${out}" | grep -q "bash -s -- --keep 2 --image wikantik --image ghcr.io/jakefearsd/wikantik" \
        || fail "deploy does not prune the target to 2 backups: ${out}"
    up_line="$(echo "${out}" | grep -n "container.sh -e prod up -d" | head -1 | cut -d: -f1)"
    prune_line="$(echo "${out}" | grep -n "bash -s -- --keep" | head -1 | cut -d: -f1)"
    [[ "${prune_line}" -gt "${up_line}" ]] || fail "deploy prunes before the new image is up: ${out}"
    out="$(ROLLBACK_KEEP=1 "${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" \
        || fail "deploy dry-run with ROLLBACK_KEEP non-zero: ${out}"
    echo "${out}" | grep -q "bash -s -- --keep 1 " || fail "ROLLBACK_KEEP is not honored: ${out}"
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
    tag)  i="\$(id "\$2")" || exit 1; settag "\$3" "\$i" ;;
    image) i="\$(id "\${*: -1}")" || exit 1
           case "\$*" in
               *RepoTags*) awk -v i="\$i" '\$2 == i { print \$1 }' "\$T" ;;
               *version*)  knob "\${LABELS:-}" "\${*: -1}" "\${LABEL-1.1.0}" ;;
               *)          echo "\$i" ;;
           esac ;;
    inspect) cat "${dir}/running" ;;
    run)  echo "\$*" >> "${dir}/run.log"; img="\${*: -3:1}"
          exit "\$(knob "\${TEST_RCS:-}" "\$img" "\${DOCKER_TEST_RC:-0}")" ;;
    compose) img=wikantik:latest; p=""; for a in "\$@"; do [[ "\$p" == -f && -f "\$a" && "\$a" != docker-compose* ]] && img="\$(sed -n 's/^ *image: *//p' "\$a")"; p="\$a"; done
          echo "[\$img] \$*" >> "${dir}/compose.log"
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
    "docker rmi wikantik:__deploy_prev"*) [[ -z "\${DROP_SSH:-}" ]] || exit 255 ;;
esac
exec bash -c "\$cmd"
STUB
    printf '#!/usr/bin/env bash\nexit 0\n' > "${dir}/stub/rsync"
    cat > "${dir}/repo/bin/container.sh" <<STUB
#!/usr/bin/env bash
echo "\$*" >> "${dir}/container.log"
case "\$*" in
    *"up -d"*) rm -f "${dir}/nocontainer"; awk '\$1 == "wikantik:latest" { print \$2 }' "${dir}/tags" > "${dir}/running" ;;
    *"ps -q"*) [[ -e "${dir}/nocontainer" ]] || echo c1 ;;
esac
STUB
    printf '#!/usr/bin/env bash\nexit "${CURL_RC:-1}"\n' > "${dir}/stub/curl"
    chmod +x "${dir}"/stub/* "${dir}/repo/bin/container.sh"
    sed -i "s#^SSH_CONTROL_DIR=.*#SSH_CONTROL_DIR=${dir}/cm#; s#^REMOTE_REPO_DIR=.*#REMOTE_REPO_DIR=${dir}/repo#" "${dir}/remote.env"
    # Whole seconds: with a timeout of 1 the clock can tick over before the first poll, so a run whose health check
    # answers gets room (it returns at once); one whose check fails keeps the short timeout.
    local timeout=1; [[ "${CURL_RC:-1}" != 0 ]] || timeout=30
    DEPLOY_RC=0
    DEPLOY_OUT="$(PATH="${dir}/stub:${PATH}" "${dir}/bin/remote.sh" deploy --skip-build --health-timeout="${timeout}" 2>&1 </dev/null)" || DEPLOY_RC=$?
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
    echo "${out}" | grep -q "wikantik:2.3.10" \
        || fail "rollback --to 2.3.10 did not target the version tag: ${out}"
    echo "${out}" | grep -q "force-recreate wikantik" \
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
    grep -q 'compose files and .env are already on' <<<"${DEPLOY_OUT}" && grep -q 'remote.sh up' <<<"${DEPLOY_OUT}" \
        || fail "a refused deploy does not say what is already on the host: ${DEPLOY_OUT}"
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
    [[ "${ROLLBACK_RC}" -eq 0 ]] && grep -q 'skipping the check' <<<"${ROLLBACK_OUT}" || fail "images from before the check, nothing at V100: ${ROLLBACK_OUT}"
}
_body_schema_check_dry_run() {
    local out
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run deploy --skip-build 2>&1)" || fail "deploy dry-run: ${out}"
    echo "${out}" | grep -q 'contract-check deploy' || fail "deploy dry-run does not show the check: ${out}"
    echo "${out}" | grep -q -- 'run --rm --no-deps -T wikantik' || fail "deploy dry-run check is not a one-off run: ${out}"
    out="$("${FAKE_ENV}/bin/remote.sh" --dry-run rollback 2>&1)" || fail "rollback dry-run: ${out}"
    echo "${out}" | grep -q 'contract-check rollback' || fail "rollback dry-run does not show the check: ${out}"
    "${FAKE_ENV}/bin/remote.sh" deploy --help | grep -q 'schema check' || fail "deploy --help does not mention the schema check"
    "${FAKE_ENV}/bin/remote.sh" rollback --help | grep -q 'schema check' || fail "rollback --help does not mention the schema check"
    local cmd
    for cmd in deploy rollback; do
        "${FAKE_ENV}/bin/remote.sh" "${cmd}" --help | grep -q 'database must be up' || fail "${cmd} --help does not say the check needs the database"
    done
}
test_schema_check() {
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
