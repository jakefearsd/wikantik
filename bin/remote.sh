#!/usr/bin/env bash
#
# bin/remote.sh — ssh-driven admin tool for a remote Wikantik deployment.
# Wraps bin/container.sh on the remote host plus adds image transfer
# (docker save | ssh), rsync-based content sync, ControlMaster, and a
# deploy lock. See docs/superpowers/specs/2026-05-14-remote-container-admin-design.md.
#
# Subcommands:
#   bootstrap                       first-time remote setup (no up -d)
#   deploy   [--skip-build] [--health-timeout=N] [--pull TAG]
#                                   build, push image, up -d, health-poll, auto-rollback.
#                                   --pull TAG skips the local build AND the docker
#                                   save|ssh load transfer; the remote pulls
#                                   ghcr.io/jakefearsd/wikantik:TAG directly instead
#                                   (for a target with its own registry access, e.g.
#                                   a cloud VM — see REMOTE_ENV_FILE below).
#   rollback [--to X.Y.Z]           re-promote :rollback (or a version tag) to :latest
#   topology [single|bluegreen]     print the host's topology, or switch it (bluegreen.sh)
#   up | down | restart             pass-through to remote container.sh -e prod
#   report   ARGS...                tell WikantikWork of a deployment by hand, or --resend what it was not told
#   status                          health + container ps + disk free + pages size
#   logs     [-f] [SERVICE]         tail logs
#   shell    [SERVICE]              interactive shell in a remote container
#   psql     -- ARGS...             psql pass-through
#   migrate  [--status]             ad-hoc migration run
#   pages-push LOCAL_DIR [--mirror] rsync local pages → remote
#   pages-pull LOCAL_DIR            rsync remote pages → local
#   backup-trigger [TIER]           invoke prod backup sidecar
#   backup-pull   [DATE]            rsync a backup snapshot back to the dev box
#   restore       REMOTE_PATH       sidecar restore + restart
#   pg-upgrade                      move the db to the PostgreSQL major in docker-compose.yml (dump/restore, new volume)
#   pg-rollback   REF               return to the old PostgreSQL volume kept by pg-upgrade
#
# Blue/green: a host whose REMOTE_REPO_DIR/.topology says `bluegreen` is driven through
# bin/bluegreen.sh (shipped by deploy, rollback and topology): deploy releases the new
# image into the spare slot, rollback hands over to the spare, restore resets the lease,
# status adds the slot table. A single-topology host behaves exactly as before.
#
# Global flags:
#   --dry-run       print commands instead of running them
#   -h | --help     this help (or, after a subcommand, that subcommand's help)
#
# Configuration: remote.env at the repo root. Copy from remote.env.example.
# Override the file with REMOTE_ENV_FILE=path/to/other.env to drive a second
# target (e.g. a cloud VM) without touching the docker1 remote.env, e.g.:
#   REMOTE_ENV_FILE=remote-aws.env bin/remote.sh deploy --pull 2.4.0
# LOCAL_ENV_FILE in that file names the local env file deploy and bootstrap ship
# as the remote .env (default: .env.prod if present, else .env), so a replica
# host gets its own file (bin/replica-env.sh), never docker1's.
#
# Environment (from the env file, or the calling shell where the file leaves it unset):
#   REMOTE_HOST, REMOTE_USER, REMOTE_REPO_DIR, REMOTE_PAGES_DIR, REMOTE_BACKUP_DIR  required
#   SSH_KEY, SSH_CONTROL_DIR (default ~/.ssh/cm)   ssh identity; ControlMaster socket folder
#   HEALTH_URL (default http://REMOTE_HOST:8080/api/health), HEALTH_TIMEOUT (default 90, seconds)
#   WIKANTIK_IMAGE (default ghcr.io/jakefearsd/wikantik)   registry image for deploy --pull
#   ROLLBACK_KEEP (default 2)   backup images deploy keeps besides the current one
#   RESTORE_ACTIVE_WAIT (default 420, seconds)   blue/green restore: wait for an active slot
#   DRY_RUN_TOPOLOGY   topology a --dry-run assumes instead of asking the host (default single)
#
# Acts on REMOTE_HOST over ssh (and, for deploy, on the local Docker daemon and Maven build).
# A deploy that reached production, and a rollback to an older version, are reported to WikantikWork as the command
# ends (SA-88), with bin/report-deployment.sh, a copy of WikantikWork's. Without a key that is one line and nothing
# else; it never changes the exit code. Only the host in remote.env is production: a run with REMOTE_ENV_FILE or a
# LOCAL_ENV_FILE (a replica) reports nothing. `report ARGS` runs the sender with this wiki's settings: `report --resend`.
#
# State-changing subcommands (deploy, rollback, restore, topology, pg-upgrade, pg-rollback)
# take a deploy lock on the host first, so two runs cannot interleave.
#
# Exit codes:
#   0   success
#   1   subcommand error (build failed, deploy failed, health timeout, …)
#   2   usage error, or a refusal before any change (unknown subcommand, missing required env,
#       lock held, a pg-upgrade or pg-rollback preflight refusal)

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}"

print_main_help() {
    awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
}

# ---------- Environment loading ----------

REQUIRED_VARS=(REMOTE_HOST REMOTE_USER REMOTE_REPO_DIR REMOTE_PAGES_DIR REMOTE_BACKUP_DIR)

# ENV_FILE — which remote.env-shaped file to load. REMOTE_ENV_FILE overrides
# the default so a second target (e.g. a cloud VM) can be driven with
# REMOTE_ENV_FILE=remote-aws.env bin/remote.sh ... without touching docker1's
# remote.env. Default unchanged: "remote.env".
ENV_FILE="${REMOTE_ENV_FILE:-remote.env}"

load_env() {
    if [[ ! -f "${ENV_FILE}" ]]; then
        echo "remote.sh: ${ENV_FILE} not found in $(pwd)." >&2
        echo "           copy remote.env.example to ${ENV_FILE} and edit it." >&2
        exit 2
    fi
    set -a
    # Force cwd-relative sourcing (not a PATH search) even when ENV_FILE is a
    # bare filename with no slash — `.`/source treats a slash-free argument as
    # a PATH lookup, same reason the original hardcoded path used "./remote.env".
    local source_path="${ENV_FILE}"
    case "${source_path}" in
        /*|*/*) ;;                       # absolute, or already has a directory component
        *) source_path="./${source_path}" ;;
    esac
    # LOCAL_ENV_FILE counts only when the remote env file sets it: one exported in the calling shell for
    # another host must never pick the file shipped to this one.
    unset LOCAL_ENV_FILE
    # shellcheck source=/dev/null
    . "${source_path}"
    set +a

    local missing=() v
    for v in "${REQUIRED_VARS[@]}"; do
        if [[ -z "${!v:-}" ]]; then
            missing+=("${v}")
        fi
    done
    if (( ${#missing[@]} > 0 )); then
        echo "remote.sh: required vars unset in ${ENV_FILE}: ${missing[*]}" >&2
        exit 2
    fi

    if [[ -n "${LOCAL_ENV_FILE:-}" && ! -f "${LOCAL_ENV_FILE}" ]]; then
        echo "remote.sh: LOCAL_ENV_FILE '${LOCAL_ENV_FILE}' (set in ${ENV_FILE}) is not a file in $(pwd)." >&2
        echo "           Create it (a replica: bin/replica-env.sh --base-url URL --embedder-url URL .env.prod ${LOCAL_ENV_FILE}) or remove the setting." >&2
        exit 2
    fi

    : "${SSH_CONTROL_DIR:=${HOME}/.ssh/cm}"
    : "${HEALTH_URL:=http://${REMOTE_HOST}:8080/api/health}"
    : "${HEALTH_TIMEOUT:=90}"
    : "${RESTORE_ACTIVE_WAIT:=420}"
    # Registry image prefix for `deploy --pull TAG` (remote-side docker pull).
    # Default matches bin/deploy-release.sh's WIKANTIK_IMAGE convention.
    : "${WIKANTIK_IMAGE:=ghcr.io/jakefearsd/wikantik}"
    # How many backup images deploy keeps besides the current one, :rollback
    # included. bin/prune-releases.sh removes every other Wikantik image.
    : "${ROLLBACK_KEEP:=2}"
    if [[ ! "${ROLLBACK_KEEP}" =~ ^[0-9]+$ ]]; then   # interpolated into an ssh command
        echo "remote.sh: ROLLBACK_KEEP '${ROLLBACK_KEEP}' is not a number." >&2
        exit 2
    fi
    # How long a blue/green restore waits for a slot to become active before retagging wikantik:latest.
    if [[ ! "${RESTORE_ACTIVE_WAIT}" =~ ^[0-9]+$ ]]; then   # interpolated into an ssh command
        echo "remote.sh: RESTORE_ACTIVE_WAIT '${RESTORE_ACTIVE_WAIT}' is not a number." >&2
        exit 2
    fi
}

# Temp tag holding the pre-deploy image until the deploy ends. Never promoted
# to :rollback until the new image's ID is known to differ — see cmd_deploy.
PREV_TAG="wikantik:__deploy_prev"

# ---------- Argument parsing (global flags) ----------

DRY_RUN=0

# Help with no args: print usage and exit before loading env, so users
# without a remote.env can still read --help.
if [[ $# -eq 0 || "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    print_main_help
    exit 0
fi

# Strip global flags
ARGS=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        --dry-run) DRY_RUN=1; shift ;;
        *) ARGS+=("$1"); shift ;;
    esac
done
set -- "${ARGS[@]}"

if [[ $# -eq 0 ]]; then
    print_main_help
    exit 0
fi

SUBCOMMAND="$1"; shift

# Per-subcommand --help is wired up inside each cmd_* function. We load
# env up-front because every real subcommand needs it; --help paths
# above already exited.
load_env

# ---------- Internal helpers ----------

# _ssh ARGS...      — run a command on the remote with ControlMaster
# _ssh -t ARGS...   — same, with a tty (for interactive shell/psql)
#
# _ssh_opts — canonical ssh option list used by _ssh.
# Mirror any change here in the inline ssh string built by _rsync below
# (rsync -e takes a string, not an argv array, so the two lists can't
# share a representation).
_ssh_opts() {
    local opts=(
        -o "ControlMaster=auto"
        -o "ControlPath=${SSH_CONTROL_DIR}/%C"
        -o "ControlPersist=10m"
        -o "StrictHostKeyChecking=accept-new"
    )
    if [[ -n "${SSH_KEY:-}" ]]; then
        opts+=(-i "${SSH_KEY}")
    fi
    printf '%s\0' "${opts[@]}"
}

_ssh() {
    mkdir -p "${SSH_CONTROL_DIR}" && chmod 700 "${SSH_CONTROL_DIR}"
    local opts=()
    local opt
    while IFS= read -r -d '' opt; do opts+=("${opt}"); done < <(_ssh_opts)
    _run ssh "${opts[@]}" "${REMOTE_USER}@${REMOTE_HOST}" "$@"
}

# _rsync ARGS...    — rsync with ControlMaster-aware ssh
_rsync() {
    mkdir -p "${SSH_CONTROL_DIR}" && chmod 700 "${SSH_CONTROL_DIR}"
    # Inline ssh string — keep in sync with _ssh_opts above. rsync -e
    # requires a string, not an argv array, so we can't reuse _ssh_opts.
    local ssh_inline="ssh -o ControlMaster=auto -o ControlPath=${SSH_CONTROL_DIR}/%C -o ControlPersist=10m -o StrictHostKeyChecking=accept-new"
    if [[ -n "${SSH_KEY:-}" ]]; then
        ssh_inline+=" -i ${SSH_KEY}"
    fi
    _run rsync -e "${ssh_inline}" "$@"
}

# _run CMD ARGS...  — execute (or, under --dry-run, print) the command.
# Dry-run output is informational, not re-executable shell: args containing
# spaces are wrapped in single quotes so the printed form stays human-readable
# (and so grep tests can match literal substrings like "container.sh -e prod").
_run() {
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        printf '[dry-run]'
        local arg
        for arg in "$@"; do
            if [[ "${arg}" == *[[:space:]\'\"\\]* ]]; then
                # Wrap in single quotes; escape embedded single quotes.
                printf " '%s'" "${arg//\'/\'\\\'\'}"
            else
                printf ' %s' "${arg}"
            fi
        done
        printf '\n'
        return 0
    fi
    "$@"
}

# _local_env_file — the local file shipped to the remote as .env. LOCAL_ENV_FILE
# from the remote env file wins (a replica host ships its own file, never
# docker1's; load_env has checked that it exists). Otherwise a prod-only
# .env.prod wins over .env, so prod deploys never require overwriting the dev
# .env with prod values. Echoes nothing if no file applies.
_local_env_file() {
    if [[ -n "${LOCAL_ENV_FILE:-}" ]]; then printf '%s\n' "${LOCAL_ENV_FILE}"
    elif [[ -f .env.prod ]]; then printf '%s\n' .env.prod
    elif [[ -f .env ]]; then printf '%s\n' .env
    fi
}

# _acquire_deploy_lock — non-blocking probe of the deploy lock. Fails with
# exit 2 if another deploy/rollback/restore is in progress. Used by all
# three state-mutating top-level subcommands.
#
# Caveat: the probe holds the lock only for the duration of this single
# ssh call. Subsequent ssh calls inside the same subcommand do not re-
# acquire. This is sufficient for the common "two terminals at once"
# case the spec calls out; it does not protect against finer races,
# which are acceptable in a sole-developer environment.
_acquire_deploy_lock() {
    local lockfile="${REMOTE_REPO_DIR}/.deploy.lock"
    local lockfile_q
    lockfile_q="$(printf '%q' "${lockfile}")"
    if ! _ssh "mkdir -p $(printf '%q' "${REMOTE_REPO_DIR}") && flock --nonblock --conflict-exit-code 75 ${lockfile_q} -c 'true'"; then
        echo "remote.sh: deploy lock held on ${REMOTE_HOST} (${lockfile})." >&2
        echo "           Wait for the running operation, or remove the lockfile" >&2
        echo "           if you are certain no deploy/rollback/restore is in progress." >&2
        exit 2
    fi
}

# _subcommand_help ARG  — uniform per-subcommand --help dispatch.
#
# Usage at the top of each cmd_* function:
#
#     _subcommand_help "$1" <<EOF || return 0
#     ...usage text...
#     EOF
#
# When ARG is -h or --help, prints the heredoc on stdout and returns 1 so
# the caller's `|| return 0` short-circuits the rest of the function.
# Otherwise reads-and-discards stdin and returns 0, letting the caller
# continue.
_subcommand_help() {
    local help_text
    help_text="$(cat)"
    case "${1:-}" in
        -h|--help)
            printf '%s\n' "${help_text}"
            return 1 ;;
    esac
    return 0
}

# Selftest subcommand — visible only via dry-run; greps in tests.
cmd_selftest() {
    _ssh true
}

# ---------- Pass-through subcommands ----------

_remote_container() {
    # All pass-through subcommands run bin/container.sh -e prod on the remote.
    # Quote each argument so spaces and special chars survive the ssh hop.
    local quoted=""
    local a
    for a in "$@"; do
        quoted+=" $(printf '%q' "${a}")"
    done
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod${quoted}"
}

cmd_up()      { _remote_container up "$@"; }
cmd_down()    { _remote_container down "$@"; }
cmd_restart() { _remote_container restart "$@"; }
cmd_logs() {
    if [[ $# -eq 0 ]]; then
        _remote_container logs wikantik
    else
        # Detect whether the user passed -f / --follow. If so and they did not
        # pass a service, append wikantik so default behavior matches container.sh.
        local has_service=0
        local a
        for a in "$@"; do
            case "${a}" in
                -*) ;;
                *) has_service=1 ;;
            esac
        done
        if [[ "${has_service}" -eq 0 ]]; then
            _remote_container logs "$@" wikantik
        else
            _remote_container logs "$@"
        fi
    fi
}
cmd_shell() {
    local svc="${1:-wikantik}"
    _remote_container shell "${svc}"
}
cmd_psql() {
    _remote_container psql "$@"
}
cmd_migrate() {
    _remote_container migrate "$@"
}

# _validate_pull_tag TAG — enforce the Docker tag grammar before TAG is
# interpolated into the remote ssh command string. Anchored full-string
# match, so whitespace/newlines and shell metacharacters are rejected
# outright (an embedded newline would make printf %q emit $'...' bashisms
# that a non-bash remote login shell mishandles). Same precedent as
# bin/deploy-release.sh's VERSION regex check.
_validate_pull_tag() {
    if [[ ! "$1" =~ ^[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$ ]]; then
        echo "deploy --pull: invalid tag ${1@Q} — must match the Docker tag grammar" >&2
        echo "               [A-Za-z0-9_][A-Za-z0-9._-]{0,127} (no whitespace, newlines," >&2
        echo "               or shell metacharacters)." >&2
        exit 2
    fi
}

# _prune_remote / _prune_local — drop old Wikantik images from the target and from
# this machine. The script is piped over ssh because the target's own bin/ is only
# refreshed by bootstrap. A prune that fails warns and never fails the deploy: the
# new release is already serving, and the next deploy prunes again.
_prune_remote() {
    _ssh "docker rmi ${PREV_TAG} >/dev/null 2>&1 || true" \
        || echo "remote.sh: WARN could not reach ${REMOTE_HOST} to drop ${PREV_TAG}." >&2
    _ssh "bash -s -- --keep ${ROLLBACK_KEEP} --image wikantik --image $(printf '%q' "${WIKANTIK_IMAGE}")" \
        < "${REPO_ROOT}/bin/prune-releases.sh" \
        || echo "remote.sh: WARN pruning old images on ${REMOTE_HOST} failed; see above." >&2
}

_prune_local() {
    # A --pull deploy needs no image here, and maybe no Docker.
    docker image inspect wikantik:latest >/dev/null 2>&1 || return 0
    _run bash "${REPO_ROOT}/bin/prune-releases.sh" --keep "${ROLLBACK_KEEP}" --image wikantik --image "${WIKANTIK_IMAGE}" \
        || echo "remote.sh: WARN pruning old images on this machine failed; see above." >&2
}

# ---------- blue/green topology ----------

# _remote_topology — prints "bluegreen" when the remote REMOTE_REPO_DIR/.topology says so, else
# "single". Callers use `x="$(_remote_topology)" || exit 1`: a host that cannot be asked is an
# error, never taken for single. Under --dry-run nothing is sent: DRY_RUN_TOPOLOGY (default
# single) stands in, so a dry run of a single host prints exactly what it always did.
_remote_topology() {
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        if [[ -n "${DRY_RUN_TOPOLOGY:-}" ]]; then
            echo "remote.sh: dry run assumes topology ${DRY_RUN_TOPOLOGY} (DRY_RUN_TOPOLOGY); nothing was asked of ${REMOTE_HOST}." >&2
        fi
        printf '%s\n' "${DRY_RUN_TOPOLOGY:-single}"
        return 0
    fi
    # One ssh call: the marker (an unreadable one fails the call), then one "slot:" line per
    # wikantik-blue / wikantik-green container, whatever its state.
    local out marker slots
    if ! out="$(_ssh "f=$(printf '%q' "${REMOTE_REPO_DIR}/.topology")
if [ -e \"\${f}\" ]; then cat \"\${f}\" || exit 3; fi
echo
docker ps -a --format '{{.Names}}' 2>/dev/null | grep -E '(^|[-_])wikantik-(blue|green)([-_][0-9]+)?\$' | sed 's/^/slot:/' || true")"; then
        echo "remote.sh: could not read the topology of ${REMOTE_HOST} (ssh failed, or .topology is unreadable); refusing to guess." >&2
        return 1
    fi
    marker="$(printf '%s\n' "${out}" | grep -v '^slot:' | tr -d '[:space:]')"
    slots="$(printf '%s\n' "${out}" | grep '^slot:' | tr '\n' ' ' || true)"
    if [[ "${marker}" == "bluegreen" ]]; then
        echo bluegreen
        return 0
    fi
    if [[ -n "${slots}" && "${1:-}" == "lenient" ]]; then
        # status only: show the blue/green view of an inconsistent host instead of refusing.
        echo "remote.sh: WARNING: inconsistent topology on ${REMOTE_HOST}: .topology says '${marker:-single}' but slot containers exist (${slots//slot:/}); showing the blue/green view." >&2
        echo "WARNING: inconsistent topology: .topology says '${marker:-single}', slot containers exist (${slots//slot:/})"
        echo bluegreen
        return 0
    fi
    if [[ -n "${slots}" ]]; then
        echo "remote.sh: ${REMOTE_HOST} has slot containers (${slots//slot:/}) but its .topology does not say bluegreen; refusing. An enable may have failed to write the marker: check 'bin/bluegreen.sh status' on the host." >&2
        return 1
    fi
    echo single
}

# _ship_bluegreen_tooling — every deploy, rollback and topology change ships the blue/green
# tooling, so the remote copy is never stale. Same relative paths on the host; scripts executable.
_ship_bluegreen_tooling() {
    _rsync -avzR --chmod=F755 bin/container.sh bin/bluegreen.sh \
        "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/"
    _rsync -avzR --chmod=F644 docker-compose.bluegreen.yml docker/proxy/Caddyfile \
        "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/"
}

# _remote_bluegreen ARGS... — run bin/bluegreen.sh on the host, in the project folder.
_remote_bluegreen() {
    local quoted="" a
    for a in "$@"; do quoted+=" $(printf '%q' "${a}")"; done
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/bluegreen.sh${quoted}"
}

# _retag_latest_to_active [WAIT] — wikantik:latest must name the image that runs. After any bluegreen.sh
# call, point it at the active container's image (host-side; the host has no jq). WAIT (seconds,
# default 0: one look) is how long to wait for a slot to become active, for callers that have just
# started the slots. A failure here only warns: the command keeps its own exit code.
_retag_latest_to_active() {
    local wait="${1:-0}"
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") || exit 1
end=\$(( \$(date +%s) + ${wait} ))
while :; do
    cid=\$(bin/container.sh -e prod ps -q wikantik 2>/dev/null) || cid=
    [ -z \"\${cid}\" ] || break
    [ \"\$(date +%s)\" -lt \"\${end}\" ] || { echo 'remote.sh: no active slot; wikantik:latest left unchanged' >&2; exit 0; }
    sleep 5
done
docker tag \"\$(docker inspect -f '{{.Image}}' \"\${cid}\")\" wikantik:latest" \
        || echo "remote.sh: WARN could not retag wikantik:latest to the active image on ${REMOTE_HOST}." >&2
}

# _remote_bluegreen_retag ARGS... — bluegreen.sh, then the retag, success or failure; returns
# bluegreen.sh's exit code.
_remote_bluegreen_retag() {
    local rc=0
    _remote_bluegreen "$@" || rc=$?
    _retag_latest_to_active
    return "${rc}"
}

# ---------- telling WikantikWork (SA-88) ----------
# What an image says it is, before a command changes which image runs.
REPORT_STARTED=""; REPORT_VERSION=""; REPORT_COMMIT=""; REPORT_SINCE=""; REPORT_LEFT=""
REPORT_UNSURE=0   # 1 while production may or may not have changed

_utc() { date -u +%Y-%m-%dT%H:%M:%SZ; }

# _report ARGS... — the sender, with a key and a folder of this wiki's own: every product has its own key, and one
# workstation deploys several. Never fails.
_report() {
    WORK_REPORT_PRODUCT=wikantik-wiki \
    WORK_REPORT_ENV_FILE="${WORK_REPORT_ENV_FILE:-${HOME}/.config/wikantikwork/report-wikantik-wiki.env}" \
    WORK_REPORT_STATE_DIR="${WORK_REPORT_STATE_DIR:-${HOME}/.local/state/wikantikwork/reports-wikantik-wiki}" \
        timeout 60 bin/report-deployment.sh "$@" </dev/null || true
}

_reports_here() { [[ "${DRY_RUN}" -eq 0 && "${ENV_FILE}" == "remote.env" && -z "${LOCAL_ENV_FILE:-}" ]]; }

# _image_says REF — "VERSION COMMIT" from the image's labels on the host, - for what it does not say.
_image_says() {
    local said
    said="$(_ssh "v=\$(docker image inspect -f '{{index .Config.Labels \"org.opencontainers.image.version\"}}' $1 2>/dev/null || true)
r=\$(docker image inspect -f '{{index .Config.Labels \"org.opencontainers.image.revision\"}}' $1 2>/dev/null || true)
echo \"\${v:--} \${r:--}\"" </dev/null)" || said=""
    [[ "${said}" =~ ^[A-Za-z0-9._+-]+\ ([0-9a-f]{40}|-)$ ]] || said="- -"
    echo "${said}"
}

# _report_from_here STARTED — from now on the deploy changes production: report it when the command ends, however it ends.
_report_from_here() {
    _reports_here || return 0
    REPORT_STARTED="$1"
    read -r REPORT_VERSION REPORT_COMMIT <<<"$(_image_says wikantik:latest)"
    read -r _ REPORT_SINCE <<<"$(_image_says "${PREV_TAG}")"
    trap _report_deploy EXIT
}

_report_deploy() {
    local rc=$?
    trap - EXIT
    local args=(--version "${REPORT_VERSION}" --started "${REPORT_STARTED}" --finished "$(_utc)")
    if [[ "${REPORT_COMMIT}" != "-" ]]; then args+=(--commit "${REPORT_COMMIT}"); fi
    if [[ "${REPORT_COMMIT}" != "-" && "${REPORT_SINCE}" != "-" ]]; then args+=(--since "${REPORT_SINCE}"); fi
    if [[ "${REPORT_VERSION}" == "-" ]]; then
        echo "remote.sh: not reported to WikantikWork: the image does not say its version."
    elif [[ "${REPORT_UNSURE}" -eq 1 || "${rc}" -ge 128 ]]; then   # 255: ssh lost the host; 130, 143: stopped here
        echo "remote.sh: not reported to WikantikWork: the outcome is not known. Once it is: bin/remote.sh report --help"
    elif [[ "${rc}" -eq 0 ]]; then
        _report "${args[@]}" --outcome verified --evidence "The new image runs and /api/health answered 200 (bin/remote.sh deploy)."
    else
        _report "${args[@]}" --outcome failed --note "bin/remote.sh deploy failed after it had begun to change production (exit ${rc})."
    fi
    exit "${rc}"
}

# _report_rollback_from_here — remember what runs now; a rollback that ends on an older version is reported.
_report_rollback_from_here() {
    _reports_here || return 0
    read -r REPORT_LEFT _ <<<"$(_image_says wikantik:latest)"
    trap _report_rollback EXIT
}

_report_rollback() {
    local rc=$? now
    trap - EXIT
    if [[ "${rc}" -eq 0 && "${REPORT_LEFT}" != "-" ]]; then
        read -r now _ <<<"$(_image_says wikantik:latest)"
        if [[ "${now}" != "-" && "${now}" != "${REPORT_LEFT}" \
                && "$(printf '%s\n' "${now}" "${REPORT_LEFT}" | sort -V | head -n1)" == "${now}" ]]; then
            _report --rolled-back "${REPORT_LEFT}" --at "$(_utc)"
        fi
    fi
    exit "${rc}"
}

# ---------- schema check (expand, then contract) ----------
# Two app versions share one database, so a migration that drops or tightens something
# must not run under a version that still needs the old shape. The check runs INSIDE an
# image (it carries the migrations and contract-check.sh) as a one-off compose container:
# `run` publishes no port (only --service-ports does), `--no-deps` leaves the database
# container alone, the prod files name no container_name, and an image that is already
# local is neither pulled nor built. The database must be up.
#
# The applied migrations can only be judged by an image that carries the file of every
# applied one at V100 or later; `contract-check` exits 4 in any other image. Then the other
# image at hand is asked (deploy: the previous one; rollback: the target). Neither: refused.
SCHEMA_CHECK_SCRIPT="/opt/wikantik/db/contract-check.sh"
VERSION_LABEL="org.opencontainers.image.version"

# _schema_check_prelude — shell functions (POSIX sh) for the remote text below. Exit 0: safe,
# or nothing here can need the check. Anything else: refused, or could not be checked.
_schema_check_prelude() {
    printf 'cd %q || exit 1\n' "${REMOTE_REPO_DIR}"
    cat <<EOF
say() { echo "remote.sh: \$*"; }
die() { echo "remote.sh: \$*" >&2; exit 1; }
ov=\$(mktemp) || exit 1
trap 'rm -f "\${ov}"' EXIT
has_image() { docker image inspect "\$1" >/dev/null 2>&1; }
# version_of IMAGE: its version label; anything that is not X.Y.Z is unknown.
version_of() {
    v=\$(docker image inspect -f '{{index .Config.Labels "${VERSION_LABEL}"}}' "\$1" 2>/dev/null) || v=
    printf '%s' "\${v}" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+\$' || v=unknown
    printf '%s\n' "\${v}"
}
# has_check IMAGE: does it carry the check?
has_check() {
    hrc=0
    docker run --rm --pull=never --entrypoint test "\$1" -f ${SCHEMA_CHECK_SCRIPT} || hrc=\$?
    case "\${hrc}" in
        0) return 0 ;;
        1) return 1 ;;
        *) die "could not look inside \$1 (docker exit \${hrc}); the schema check cannot run." ;;
    esac
}
# in_image IMAGE ARGS: a one-off container of the wikantik service on IMAGE; sets rc.
in_image() {
    printf 'services:\n  wikantik:\n    image: %s\n' "\$1" > "\${ov}" || exit 1
    shift
    rc=0
    docker compose -f docker-compose.yml -f docker-compose.prod.yml -f "\${ov}" run --rm --no-deps -T wikantik "\$@" </dev/null || rc=\$?
}
# judge_elsewhere IMAGE VERSION WHY: wikantik:latest cannot judge the applied migrations (WHY is
# ahead: it lacks one of them; nocheck: it predates the check). Ask IMAGE whether VERSION can run.
judge_elsewhere() {
    if has_image "\$1" && has_check "\$1"; then
        say "wikantik:latest cannot judge this schema; asking \$1 (version \$2)."
        in_image "\$1" contract-check rollback "\$2"
        [ "\${rc}" -ne 4 ] || die "neither wikantik:latest nor \$1 carries every applied migration at V100 or later, so neither can judge this schema; deploy a release that does."
        exit "\${rc}"
    fi
    [ "\$3" = nocheck ] || die "an applied migration at V100 or later is not in wikantik:latest, and \$1 has no ${SCHEMA_CHECK_SCRIPT} to judge it."
    printf 'services:\n  wikantik:\n    image: %s\n' wikantik:latest > "\${ov}" || exit 1
    applied=\$(docker compose -f docker-compose.yml -f docker-compose.prod.yml -f "\${ov}" run --rm --no-deps -T --entrypoint /bin/sh wikantik -c 'DB_NAME="\$POSTGRES_DB" DB_APP_USER="\$POSTGRES_USER" PGHOST="\$POSTGRES_HOST" PGPORT="\${POSTGRES_PORT:-5432}" PGUSER="\$POSTGRES_USER" PGPASSWORD="\$POSTGRES_PASSWORD" /opt/wikantik/db/migrate.sh --status' </dev/null) \
        || die "cannot read the applied migrations; the schema check cannot run."
    if printf '%s\n' "\${applied}" | awk '/^V[0-9]+__/ { if (substr(\$1, 2) + 0 >= 100) found = 1 } END { exit !found }'; then
        die "migrations at V100 or later are applied, and neither wikantik:latest nor \$1 has ${SCHEMA_CHECK_SCRIPT} to judge them."
    fi
    say "neither wikantik:latest nor \$1 has ${SCHEMA_CHECK_SCRIPT} (images from before the schema check), and no migration at V100 or later is applied; skipping the check."
    exit 0
}
EOF
}

# _schema_check_deploy_script — checks the PENDING migrations against the version running now
# (the label of the running container's image; with nothing running, of the image this deploy
# replaces), and the APPLIED ones against the version being deployed when it is an older
# release. Nothing running and no previous image (first deploy): skipped.
_schema_check_deploy_script() {
    local no_list="cannot list the running container; the schema check cannot run."
    if [[ "${1:-single}" == "bluegreen" ]]; then
        no_list="no active slot (bin/bluegreen.sh status); the schema check cannot run."
    fi
    _schema_check_prelude
    cat <<EOF
cid=\$(bin/container.sh -e prod ps -q wikantik) || die '${no_list}'
if [ -n "\${cid}" ]; then
    img=\$(docker inspect -f '{{.Image}}' "\${cid}") || die 'cannot inspect the running container; the schema check cannot run.'
elif has_image ${PREV_TAG}; then
    say 'no running wikantik container; checking against the image this deploy replaces.'
    img=${PREV_TAG}
else
    say 'no running wikantik container and no previous image (first deploy); skipping the schema check.'
    exit 0
fi
why=nocheck
if has_check wikantik:latest; then
    ver=\$(version_of "\${img}")
    say "schema check (deploy, version \${ver})."
    in_image wikantik:latest contract-check deploy "\${ver}"
    [ "\${rc}" -eq 4 ] || exit "\${rc}"
    why=ahead
fi
judge_elsewhere ${PREV_TAG} "\$(version_of wikantik:latest)" "\${why}"
EOF
}

# _schema_check_rollback_script TARGET — checks the APPLIED migrations against the version of
# the image TARGET about to run: in the current wikantik:latest, or in TARGET itself when the
# current image does not carry them all.
_schema_check_rollback_script() {
    local target_q
    target_q="$(printf '%q' "$1")"
    _schema_check_prelude
    cat <<EOF
ver=\$(version_of ${target_q})
why=nocheck
if has_check wikantik:latest; then
    say "schema check (rollback, version \${ver})."
    in_image wikantik:latest contract-check rollback "\${ver}"
    [ "\${rc}" -eq 4 ] || exit "\${rc}"
    why=ahead
fi
judge_elsewhere ${target_q} "\${ver}" "\${why}"
EOF
}

cmd_deploy() {
    local skip_build=0
    local health_timeout="${HEALTH_TIMEOUT}"
    local pull_tag=""

    _subcommand_help "${1:-}" <<EOF || return 0
deploy — build locally, push image over ssh, up -d on remote, health-poll, auto-rollback on failure.

Usage: bin/remote.sh [--dry-run] deploy [--skip-build] [--health-timeout=N] [--pull TAG]

Options:
  --skip-build           skip mvn + docker compose build (use existing wikantik:latest)
  --health-timeout=N     seconds to wait for /api/health (default: ${HEALTH_TIMEOUT}, from ${ENV_FILE})
  --pull TAG             skip the local build AND the docker save|ssh load transfer;
                         instead the REMOTE runs
                         'docker pull ${WIKANTIK_IMAGE}:TAG && docker tag ... wikantik:latest'
                         directly. For a target with its own registry access (e.g. a
                         cloud VM reached via REMOTE_ENV_FILE=remote-aws.env). Implies
                         --skip-build; TAG is required and must match the Docker tag
                         grammar [A-Za-z0-9_][A-Za-z0-9._-]{0,127} (both validated
                         before any remote contact).

Flow (default / --skip-build):
  1. mvn clean install -T 1C -DskipITs   (unless --skip-build)
  2. docker compose build wikantik
  3. flock --nonblock on the remote
  4. rsync compose + .env to REMOTE_REPO_DIR
  5. snapshot remote wikantik:latest under a temp tag  (silent on first deploy)
  6. docker save | ssh 'docker load'
 6s. schema check, in the new image: refuse if a pending migration needs a
     version newer than the one running. An older release than the schema is
     judged by the image it replaces, like a rollback. The database must be up;
     a check that cannot run refuses. A refusal restores the previous
     wikantik:latest, removes the new image, prunes and exits 1 (nothing below
     happens; the files of step 4 stay on the host). Skipped on a first deploy,
     and when no image at hand has the check and nothing at V100 or later is
     applied. No override flag; manual recovery is in WikantikOperations.md.
 6a. promote the snapshot to :rollback ONLY if the new image differs, then tag
     wikantik:<version> from the image label
  7. container.sh -e prod up -d
 7a. verify the running container's image == wikantik:latest (fails a no-op deploy)
  8. poll HEALTH_URL every 3s up to --health-timeout
  9. on failure: re-promote :rollback, remove the rejected image, print last 50
     wikantik log lines, exit 1
 10. either way: prune old Wikantik images on the target, and after a healthy
     deploy here too, to the current one plus ROLLBACK_KEEP (${ROLLBACK_KEEP}) backups
     (bin/prune-releases.sh)

Blue/green host (REMOTE_REPO_DIR/.topology says bluegreen): steps 1-6a are the
same (step 4 also ships bin/container.sh, bin/bluegreen.sh, the overlay and the
Caddyfile, on every deploy); steps 7-9 become
  7. bin/bluegreen.sh release wikantik:latest   (spare slot, handover, old version kept warm)
  8. poll HEALTH_URL (through the proxy)
and there is no auto-rollback beyond what release did itself: the active slot never
changed unless the handover completed. Roll back with 'rollback'.

Flow (--pull TAG) — steps 1+2+6 above are replaced by a single remote pull+tag:
  3. flock --nonblock on the remote
  4. rsync compose + .env to REMOTE_REPO_DIR
  5. snapshot remote wikantik:latest under a temp tag  (silent on first deploy)
  6. remote: docker pull ${WIKANTIK_IMAGE}:TAG && docker tag ${WIKANTIK_IMAGE}:TAG wikantik:latest
 6s. schema check, in the new image: refuse if a pending migration needs a
     version newer than the one running. An older release than the schema is
     judged by the image it replaces, like a rollback. The database must be up;
     a check that cannot run refuses. A refusal restores the previous
     wikantik:latest, removes the new image, prunes and exits 1 (nothing below
     happens; the files of step 4 stay on the host). Skipped on a first deploy,
     and when no image at hand has the check and nothing at V100 or later is
     applied. No override flag; manual recovery is in WikantikOperations.md.
 6a. promote the snapshot to :rollback ONLY if the new image differs, then tag
     wikantik:<version> from the image label
  7. container.sh -e prod up -d
 7a. verify the running container's image == wikantik:latest (fails a no-op deploy)
  8. poll HEALTH_URL every 3s up to --health-timeout
  9. on failure: re-promote :rollback, remove the rejected image, print last 50
     wikantik log lines, exit 1
 10. either way: prune old Wikantik images on the target, and after a healthy
     deploy here too, to the current one plus ROLLBACK_KEEP (${ROLLBACK_KEEP}) backups
     (bin/prune-releases.sh)

Why 5/6a are split: tagging :rollback before the load made a repeat deploy of
the same image overwrite the only rollback target with the image you would need
to roll back *from*. IDs are compared remote-side because docker save|load
recomputes the image ID across differing storage backends.
EOF

    while [[ $# -gt 0 ]]; do
        case "$1" in
            --skip-build) skip_build=1; shift ;;
            --health-timeout=*) health_timeout="${1#*=}"; shift ;;
            --health-timeout)   health_timeout="${2:-}"; shift $(( $# > 1 ? 2 : 1 )) ;;
            --pull=*)
                pull_tag="${1#*=}"
                if [[ -z "${pull_tag}" ]]; then
                    echo "deploy --pull: missing <tag> argument." >&2
                    exit 2
                fi
                _validate_pull_tag "${pull_tag}"
                shift ;;
            --pull)
                if [[ -z "${2:-}" || "${2}" == -* ]]; then
                    echo "deploy --pull: missing <tag> argument." >&2
                    exit 2
                fi
                pull_tag="$2"
                _validate_pull_tag "${pull_tag}"
                shift 2 ;;
            *) echo "deploy: unknown flag: $1" >&2; exit 2 ;;
        esac
    done
    if ! [[ "${health_timeout}" =~ ^[0-9]+$ ]]; then
        echo "deploy: health timeout '${health_timeout}' (--health-timeout or HEALTH_TIMEOUT) is not a whole number of seconds." >&2
        exit 2
    fi

    # ---------- 1+2: local build ----------
    if [[ -n "${pull_tag}" ]]; then
        skip_build=1
        echo "remote.sh: --pull ${pull_tag} set; skipping local build — ${REMOTE_HOST} will pull ${WIKANTIK_IMAGE}:${pull_tag} directly."
    fi
    if [[ "${skip_build}" -eq 0 ]]; then
        _run mvn clean install -T 1C -DskipITs
        # Build the image through the container.sh facade so there is a
        # single source of truth for the compose invocation. The wikantik
        # build context lives in the base docker-compose.yml.
        _run bin/container.sh build wikantik
    elif [[ -z "${pull_tag}" ]]; then
        echo "remote.sh: --skip-build set; reusing wikantik:latest from local docker daemon."
    fi

    # ---------- 3: acquire lock ----------
    _acquire_deploy_lock
    local started
    started="$(_utc)"

    # ---------- 4: rsync compose + .env ----------
    # No --update: the release's compose files must land even when the host's copy has a newer mtime
    # (one shipped from a fresh checkout, e.g. by dr-restore), or the previous release's image pins stay.
    _rsync -avz --chmod=F644 \
        docker-compose.yml docker-compose.prod.yml \
        "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/"
    local env_src
    env_src="$(_local_env_file)"
    if [[ -n "${env_src}" ]]; then
        _rsync -avz --chmod=F600 "${env_src}" "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/.env"
    fi
    _ship_bluegreen_tooling
    local topology
    topology="$(_remote_topology)" || exit 1

    # ---------- 5: snapshot the prior image (silent on first deploy) ----------
    # NOT :rollback yet. Tagging :rollback here unconditionally meant a repeat
    # deploy of the same image copied the just-deployed image onto :rollback,
    # destroying the only rollback target — the image you would need to roll
    # back *from*. Park it under a temp tag; step 6a promotes it only if the
    # newly-loaded image actually differs.
    _ssh "docker tag wikantik:latest ${PREV_TAG} 2>/dev/null || true"

    # ---------- 6: get the new image onto the remote ----------
    if [[ -n "${pull_tag}" ]]; then
        # --pull TAG: the remote already has registry access, so pull directly
        # instead of streaming the image over ssh. Retag to wikantik:latest so
        # every step downstream (up -d, rollback re-promote) is unchanged.
        local remote_image="${WIKANTIK_IMAGE}:${pull_tag}"
        _ssh "docker pull $(printf '%q' "${remote_image}") && docker tag $(printf '%q' "${remote_image}") wikantik:latest"
    elif [[ "${DRY_RUN}" -eq 1 ]]; then
        # No gzip — 1–10 Gb LAN, CPU > wire-time at compress=1. Reachable
        # in dry-run by composing the commands and routing through _run.
        echo "[dry-run] docker save wikantik:latest | ssh ... 'docker load'"
        # Emit a faux load line for tests/grep:
        echo "[dry-run] (remote) docker load"
    else
        local ssh_inline="ssh -o ControlMaster=auto -o ControlPath=${SSH_CONTROL_DIR}/%C -o ControlPersist=10m -o StrictHostKeyChecking=accept-new"
        if [[ -n "${SSH_KEY:-}" ]]; then ssh_inline+=" -i ${SSH_KEY}"; fi
        docker save wikantik:latest | ${ssh_inline} "${REMOTE_USER}@${REMOTE_HOST}" 'docker load'
    fi

    # ---------- 6s: refuse a schema the running version cannot survive ----------
    # After the load, so the check runs in the image about to be deployed, and before 6a, so
    # a refusal leaves :rollback and the version tags untouched. A check that cannot run is a
    # refusal too. There is no override. (The automatic rollback in step 9 is not checked: it
    # returns to the version that was running, which this check already covered.)
    if ! _ssh "$(_schema_check_deploy_script "${topology}")"; then
        echo "remote.sh: the schema check refused this deploy (or could not run); restoring the previous image." >&2
        # Only the tags this deploy added go: wikantik:latest when there was no previous image to
        # point it back at, and the pulled registry tag. Never a slot tag (wikantik:blue,
        # wikantik:green: the rejected image may be the warm spare's), and nothing at all while a
        # container runs the rejected image. Once untagged, the prune below drops it.
        local added=""
        if [[ -n "${pull_tag}" ]]; then added="$(printf '%q' "${WIKANTIK_IMAGE}:${pull_tag}")"; fi
        _ssh "prev=\$(docker image inspect -f '{{.Id}}' ${PREV_TAG} 2>/dev/null || true)
failed=\$(docker image inspect -f '{{.Id}}' wikantik:latest 2>/dev/null || true)
added=${added}
if [ -n \"\${prev}\" ]; then
    docker tag ${PREV_TAG} wikantik:latest
else
    added=\"wikantik:latest \${added}\"
fi
if [ -n \"\${failed}\" ] && [ \"\${prev}\" != \"\${failed}\" ]; then
    if [ -n \"\$(docker ps -aq --filter ancestor=\"\${failed}\" 2>/dev/null)\" ]; then
        echo \"remote.sh: a container runs the rejected image (\${failed}); keeping its tags.\"
    else
        echo \"remote.sh: removing the tags this deploy added to the rejected image (\${failed}).\"
        for ref in \${added}; do
            case \"\${ref}\" in wikantik:blue|wikantik:green) continue ;; esac
            [ \"\$(docker image inspect -f '{{.Id}}' \"\${ref}\" 2>/dev/null)\" = \"\${failed}\" ] || continue
            docker rmi \"\${ref}\" >/dev/null || echo \"remote.sh: WARN could not remove \${ref}\" >&2
        done
    fi
fi" || echo "remote.sh: WARN restoring the previous image failed on ${REMOTE_HOST}." >&2
        echo "remote.sh: the new compose files and .env are already on ${REMOTE_HOST}: 'remote.sh up' would apply them to the old image." >&2
        _prune_remote
        exit 1
    fi

    # ---------- 6a: decide the rollback target, tag the version ----------
    # Compares image IDs on the remote, after the load. Comparing local-vs-remote
    # IDs would be wrong: `docker save | docker load` recomputes the ID when the
    # two daemons use different storage backends, so an identical image can
    # arrive with a different ID.
    _ssh "set -e
prev=\$(docker image inspect -f '{{.Id}}' ${PREV_TAG} 2>/dev/null || true)
new=\$(docker image inspect -f '{{.Id}}' wikantik:latest 2>/dev/null || true)
if [ -z \"\${new}\" ]; then
    echo 'remote.sh: no wikantik:latest on the remote after load.' >&2; exit 1
fi
if [ -z \"\${prev}\" ]; then
    echo 'remote.sh: first deploy — no prior image, rollback target not set.'
elif [ \"\${prev}\" = \"\${new}\" ]; then
    echo 'remote.sh: same image redeployed; rollback target left unchanged.'
else
    docker tag ${PREV_TAG} wikantik:rollback
    echo \"remote.sh: rollback target set to the prior image (\${prev}).\"
fi
ver=\$(docker image inspect -f '{{index .Config.Labels \"org.opencontainers.image.version\"}}' wikantik:latest 2>/dev/null || true)
if [ -n \"\${ver}\" ]; then
    docker tag wikantik:latest \"wikantik:\${ver}\"
    echo \"remote.sh: tagged wikantik:\${ver}.\"
fi"

    if [[ "${topology}" == "bluegreen" ]]; then
        # ---------- 7 (blue/green): release into the spare slot, hand over ----------
        # bluegreen.sh owns the sequence and undoes what it can; nothing here rolls back after it.
        # wikantik:latest is pointed at the running image afterwards, whatever happened.
        local said release_rc=0
        said="$(mktemp)"
        REPORT_UNSURE=1
        _report_from_here "${started}"
        _remote_bluegreen_retag release wikantik:latest | tee -- "${said}" || release_rc=$?
        if [[ "${release_rc}" -ne 255 ]]; then   # 255: ssh lost the host, which may have gone on
            REPORT_UNSURE=0
            # Step 6/7 follows the stop of the active slot. Before it nothing that readers use has changed.
            if [[ "${release_rc}" -ne 0 ]] && ! grep -q '6/7' "${said}"; then
                trap - EXIT
                if _reports_here; then echo "remote.sh: not reported to WikantikWork: this deploy did not reach production."; fi
            fi
        fi
        rm -f -- "${said}"
        if [[ "${release_rc}" -ne 0 ]]; then
            echo "remote.sh: bluegreen.sh release failed on ${REMOTE_HOST}. No automatic rollback: see its output above for which slot is active; inspect with 'bin/remote.sh status' (bin/bluegreen.sh status on the host). wikantik:latest now names the running image." >&2
            exit 1
        fi
    else
    # ---------- 7: up -d via remote container.sh ----------
    _report_from_here "${started}"
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod up -d"

    # ---------- 7a: prove the running container IS the image we just shipped ----------
    # The health poll below only proves *something* healthy is listening — it
    # passes trivially when compose decides not to recreate and the previous
    # container stays up. That is how a no-op deploy reported success.
    _ssh "set -e
cid=\$(cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod ps -q wikantik)
if [ -z \"\${cid}\" ]; then
    echo 'remote.sh: no running wikantik container after up -d.' >&2; exit 1
fi
running=\$(docker inspect -f '{{.Image}}' \"\${cid}\")
want=\$(docker image inspect -f '{{.Id}}' wikantik:latest)
if [ \"\${running}\" != \"\${want}\" ]; then
    echo \"remote.sh: deployed image is not the running image (running \${running}, expected \${want}) — the container was not recreated.\" >&2
    exit 1
fi
echo 'remote.sh: verified the running container is the deployed image.'"
    fi

    # ---------- 8: health poll ----------
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        echo "[dry-run] poll ${HEALTH_URL} every 3s up to ${health_timeout}s"
        _prune_remote
        _prune_local
        return 0
    fi
    local deadline=$(( $(date +%s) + health_timeout ))
    while (( $(date +%s) < deadline )); do
        if curl -sfo /dev/null --max-time 5 "${HEALTH_URL}"; then
            echo "Deploy healthy: ${HEALTH_URL} returned 200."
            _prune_remote
            _prune_local
            return 0
        fi
        sleep 3
    done

    if [[ "${topology}" == "bluegreen" ]]; then
        echo "remote.sh: ${HEALTH_URL} did not return 200 within ${health_timeout}s after the release. No automatic rollback in the blue/green topology: check 'bin/remote.sh status', then 'bin/remote.sh rollback' hands over to the warm spare." >&2
        exit 1
    fi

    # ---------- 9: failure → auto-rollback ----------
    echo "remote.sh: ${HEALTH_URL} did not return 200 within ${health_timeout}s; rolling back." >&2
    # The rejected image goes too, or failed builds would fill the backup slots
    # and push out good releases. Not when this deploy re-shipped the image that
    # was already current: that one served before, so it stays a backup.
    _ssh "prev=\$(docker image inspect -f '{{.Id}}' ${PREV_TAG} 2>/dev/null || true)
failed=\$(docker image inspect -f '{{.Id}}' wikantik:latest 2>/dev/null || true)
if docker image inspect wikantik:rollback >/dev/null 2>&1 \
        && docker tag wikantik:rollback wikantik:latest \
        && cd $(printf '%q' "${REMOTE_REPO_DIR}") \
        && bin/container.sh -e prod up -d --force-recreate wikantik; then
    if [ -n \"\${prev}\" ] && [ -n \"\${failed}\" ] && [ \"\${prev}\" != \"\${failed}\" ]; then
        echo \"remote.sh: removing the rejected image (\${failed}).\"
        for ref in \$(docker image inspect -f '{{range .RepoTags}}{{println .}}{{end}}' \"\${failed}\"); do
            docker rmi \"\${ref}\" >/dev/null || echo \"remote.sh: WARN could not remove \${ref}\" >&2
        done
    fi
else
    echo 'no :rollback image present — manual recovery required.' >&2
fi" || echo "remote.sh: WARN the rollback command failed on ${REMOTE_HOST}." >&2
    _prune_remote
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod logs --tail=50 wikantik" >&2 || true
    exit 1
}

cmd_rollback() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
rollback — re-promote a prior image to wikantik:latest, force-recreate the service,
after a schema check.

Usage: bin/remote.sh [--dry-run] rollback [--to X.Y.Z]

Without --to, re-promotes wikantik:rollback (the image displaced by the last
deploy that actually changed the running image). With --to, re-promotes the
named wikantik:X.Y.Z version tag — deploy keeps ROLLBACK_KEEP (default 2) backup
images, :rollback included, so you can step back further than one release and
can see what you are choosing.

Refuses (exit 1, nothing retagged) when a migration already applied needs a newer
version than the target image's: the check runs in the current image, or in the
target when the current image lacks an applied migration (V100 or later); neither
can judge means refuse. The database must be up; a check that cannot run refuses.
There is no override; manual recovery is in docs/admin/WikantikOperations.md.

Fails if the requested image does not exist on the remote, listing the version
tags that ARE available. If none are, recovery is manual: re-deploy a known-good
build or restore from backup. Acquires the same deploy lock as `deploy` and
`restore`.

Blue/green host: without --to, runs bin/bluegreen.sh rollback (hands over to the warm
spare, which is the previous version). With --to, the same schema check runs, then
bin/bluegreen.sh release wikantik:X.Y.Z. Ships the blue/green tooling first, like deploy.
EOF

    local target="wikantik:rollback" to_version=""
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --to=*) to_version="${1#*=}"; shift ;;
            --to)
                if [[ -z "${2:-}" || "${2}" == -* ]]; then
                    echo "rollback --to: missing <X.Y.Z> argument." >&2
                    exit 2
                fi
                to_version="$2"; shift 2 ;;
            *) echo "rollback: unknown flag: $1" >&2; exit 2 ;;
        esac
    done
    if [[ -n "${to_version}" ]]; then
        # Validate before it reaches a remote shell — this string is interpolated
        # into an ssh command.
        if [[ ! "${to_version}" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
            echo "rollback --to: '${to_version}' is not a X.Y.Z version." >&2
            exit 2
        fi
        target="wikantik:${to_version}"
    fi

    _acquire_deploy_lock
    _report_rollback_from_here
    _ship_bluegreen_tooling
    local topology
    topology="$(_remote_topology)" || exit 1
    if [[ "${topology}" == "bluegreen" && -z "${to_version}" ]]; then
        if ! _remote_bluegreen_retag rollback; then
            echo "remote.sh: bluegreen.sh rollback failed on ${REMOTE_HOST}; see its output above." >&2
            exit 1
        fi
        echo "Rollback complete on ${REMOTE_HOST} (blue/green: handed over to the spare slot)."
        return 0
    fi
    _ssh "if ! docker image inspect $(printf '%q' "${target}") >/dev/null 2>&1; then
    echo 'no ${target} image on ${REMOTE_HOST} — nothing to roll back to.' >&2
    echo 'available wikantik tags:' >&2
    docker images --format '  {{.Repository}}:{{.Tag}}' wikantik >&2 || true
    exit 1
fi"
    # Refuse a rollback onto a version that cannot work on the schema already applied. The check
    # runs in the CURRENT image, or in the target when the current one does not carry every
    # applied migration. Before any retag, :rollback included.
    if ! _ssh "$(_schema_check_rollback_script "${target}")"; then
        echo "remote.sh: the schema check refused this rollback (or could not run); nothing was retagged." >&2
        exit 1
    fi
    if [[ "${topology}" == "bluegreen" ]]; then
        if ! _remote_bluegreen_retag release "${target}"; then
            echo "remote.sh: bluegreen.sh release ${target} failed on ${REMOTE_HOST}; see its output above." >&2
            exit 1
        fi
        echo "Rollback complete on ${REMOTE_HOST} (blue/green: released ${target})."
        return 0
    fi
    # Preserve a way back out of the rollback itself: the image being replaced
    # becomes the new :rollback, unless we are re-promoting :rollback already.
    if [[ -n "${to_version}" ]]; then
        _ssh "docker tag wikantik:latest wikantik:rollback 2>/dev/null || true"
    fi
    _ssh "docker tag $(printf '%q' "${target}") wikantik:latest"
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod up -d --force-recreate wikantik"
    echo "Rollback complete on ${REMOTE_HOST} (promoted ${target})."
}

cmd_bootstrap() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
bootstrap — first-time remote setup. Idempotent; safe to re-run.

Usage: bin/remote.sh bootstrap [--dry-run]

Steps:
  1. Verify `docker` + `docker compose` exist AND the daemon is reachable
     by REMOTE_USER on REMOTE_HOST.
  2. Create REMOTE_REPO_DIR, REMOTE_PAGES_DIR, REMOTE_BACKUP_DIR on the remote.
  3. Create local SSH_CONTROL_DIR (mode 0700) if absent.
  4. rsync docker-compose.yml + docker-compose.prod.yml + docker/ + bin/ and
     the local env file (LOCAL_ENV_FILE from the remote env file if set, else .env.prod
     if present, else .env) to REMOTE_REPO_DIR as .env.

Does NOT:
  - Install docker (distro-specific; if step 1 fails the script tells you what to install).
  - Run `up -d` — that happens on the first `deploy` invocation, which is when the
    wikantik image first lands on the remote.
EOF

    # Local: ensure the ControlMaster dir exists with 0700 (the _ssh helper also
    # does this, but doing it up-front keeps bootstrap self-contained).
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        mkdir -p "${SSH_CONTROL_DIR}" && chmod 700 "${SSH_CONTROL_DIR}"
    else
        echo "[dry-run] mkdir -p ${SSH_CONTROL_DIR} && chmod 700 ${SSH_CONTROL_DIR}"
    fi

    # 1. Verify docker on remote
    _ssh "command -v docker >/dev/null 2>&1 || { echo 'docker not found on ${REMOTE_HOST} — install docker + docker compose, then re-run bootstrap.' >&2; exit 2; }"
    _ssh "docker compose version >/dev/null 2>&1 || { echo 'docker compose plugin not found on ${REMOTE_HOST} — install it, then re-run bootstrap.' >&2; exit 2; }"
    # Daemon reachability — not just the binary. A user who can run the docker
    # CLI but is not in the 'docker' group passes the checks above yet fails
    # every real command later with a docker.sock permission error.
    _ssh "docker info >/dev/null 2>&1 || { echo 'cannot reach the Docker daemon on ${REMOTE_HOST} as ${REMOTE_USER} — add the user to the docker group:  sudo usermod -aG docker ${REMOTE_USER}  (then start a fresh login session), and re-run bootstrap.' >&2; exit 2; }"

    # 2. Create remote directories
    _ssh "mkdir -p $(printf '%q' "${REMOTE_REPO_DIR}") $(printf '%q' "${REMOTE_PAGES_DIR}") $(printf '%q' "${REMOTE_BACKUP_DIR}")"

    # 3. rsync compose stack + bin + docker/ + .env (if present)
    local files=(docker-compose.yml docker-compose.prod.yml)
    # bin/ and docker/ contain helper scripts the remote container.sh invokes
    _rsync -avz --chmod=F644 \
        "${files[@]}" \
        "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/"
    _rsync -avz --update --chmod=F755 \
        --include='*/' --include='*.sh' --include='*.sql' --exclude='*' \
        bin/ "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/bin/"
    _rsync -avz --update \
        docker/ "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/docker/"

    local env_src
    env_src="$(_local_env_file)"
    if [[ -n "${env_src}" ]]; then
        _rsync -avz --chmod=F600 "${env_src}" "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_REPO_DIR}/.env"
        echo "remote.sh: shipped ${env_src} as ${REMOTE_HOST}:${REMOTE_REPO_DIR}/.env"
    else
        echo "remote.sh: warning — no local .env.prod or .env; remote will not start without one." >&2
        echo "           Create .env.prod locally (copy from .env.example) and re-run bootstrap." >&2
    fi

    echo "Bootstrap complete on ${REMOTE_HOST}."
    echo "Next: bin/remote.sh deploy"
}

cmd_pages_push() {
    local local_dir=""
    local mirror=0
    local assume_yes=0
    _subcommand_help "${1:-}" <<'EOF' || return 0
pages-push — rsync a local pages directory to REMOTE_PAGES_DIR.

Usage:
  bin/remote.sh [--dry-run] pages-push LOCAL_DIR
  bin/remote.sh [--dry-run] pages-push LOCAL_DIR --mirror [--yes]

Default: no --delete. Files present on the remote but missing locally survive.
--mirror: opts in to rsync --delete. By default, prompts for confirmation
          showing the files that would be deleted; --yes skips the prompt.
EOF
    while [[ $# -gt 0 ]]; do
        case "$1" in
            --mirror) mirror=1; shift ;;
            --yes)    assume_yes=1; shift ;;
            -*) echo "pages-push: unknown flag: $1" >&2; exit 2 ;;
            *) if [[ -z "${local_dir}" ]]; then local_dir="$1"; shift
               else echo "pages-push: unexpected arg: $1" >&2; exit 2
               fi ;;
        esac
    done
    [[ -n "${local_dir}" ]] || { echo "pages-push: missing LOCAL_DIR" >&2; exit 2; }
    [[ -d "${local_dir}" ]] || { echo "pages-push: not a directory: ${local_dir}" >&2; exit 2; }

    # -rltvz, not -a: -a's -p/-g/-o copy the LOCAL dir's mode onto the remote pages dir, which strips
    # its setgid bit, and files Tomcat writes afterwards come out root:root 0640 (runbook §1.2).
    local rsync_args=(-rltvz --update)
    if [[ "${mirror}" -eq 1 ]]; then
        if [[ "${assume_yes}" -ne 1 && "${DRY_RUN}" -ne 1 ]]; then
            echo "pages-push --mirror would --delete files on ${REMOTE_HOST}:${REMOTE_PAGES_DIR}."
            echo "Preview of deletions:"
            local preview_log
            preview_log="$(mktemp)"
            if ! _rsync -rltvzn --delete "${local_dir%/}/" \
                    "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_PAGES_DIR}/" \
                    > "${preview_log}" 2>&1; then
                echo "pages-push: preview rsync failed; aborting --mirror." >&2
                sed 's/^/  /' "${preview_log}" >&2
                rm -f "${preview_log}"
                exit 1
            fi
            if ! grep -E '^deleting ' "${preview_log}"; then
                echo "  (none — remote is already a subset of local)"
            fi
            rm -f "${preview_log}"
            read -r -p "Proceed? [y/N] " yn
            [[ "${yn}" =~ ^[Yy]$ ]] || { echo "Aborted."; return 0; }
        fi
        rsync_args+=(--delete)
    fi

    _rsync "${rsync_args[@]}" "${local_dir%/}/" \
        "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_PAGES_DIR}/"
}

cmd_pages_pull() {
    local local_dir=""
    _subcommand_help "${1:-}" <<'EOF' || return 0
pages-pull — rsync REMOTE_PAGES_DIR to a local directory. Read-only (never deletes locally).

Usage: bin/remote.sh [--dry-run] pages-pull LOCAL_DIR
EOF
    local_dir="${1:-}"
    [[ -n "${local_dir}" ]] || { echo "pages-pull: missing LOCAL_DIR" >&2; exit 2; }
    mkdir -p "${local_dir}"
    _rsync -avz --update \
        "${REMOTE_USER}@${REMOTE_HOST}:${REMOTE_PAGES_DIR}/" \
        "${local_dir%/}/"
}

cmd_backup_trigger() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
backup-trigger — invoke the prod backup sidecar.

Usage: bin/remote.sh [--dry-run] backup-trigger [TIER]
  TIER: daily | weekly | monthly  (default: daily)
EOF
    local tier="${1:-daily}"
    _remote_container backup "${tier}"
}

cmd_backup_pull() {
    local date_arg=""
    _subcommand_help "${1:-}" <<'EOF' || return 0
backup-pull — rsync a backup snapshot from REMOTE_BACKUP_DIR back to the dev box.

Usage: bin/remote.sh [--dry-run] backup-pull [DATE]
  DATE: YYYY-MM-DD subdir under REMOTE_BACKUP_DIR/daily/  (default: latest dated snapshot)

The snapshot is rsynced into ./backups/<DATE>/ locally.
EOF
    date_arg="${1:-}"

    # If no DATE given, discover the lexically-greatest dated subdir on the remote.
    # ls + grep + sort + tail keeps the heuristic simple and dependency-free; YYYY-MM-DD
    # sorts lexically iff dates are well-formed, which the sidecar's backup.sh produces.
    if [[ -z "${date_arg}" ]]; then
        if [[ "${DRY_RUN}" -eq 1 ]]; then
            date_arg="<latest>"
            echo "[dry-run] (would discover latest dated snapshot on remote)"
        else
            date_arg="$(_ssh "ls -1 $(printf '%q' "${REMOTE_BACKUP_DIR}/daily") 2>/dev/null | grep -E '^[0-9]{4}-[0-9]{2}-[0-9]{2}\$' | sort | tail -1")"
            if [[ -z "${date_arg}" ]]; then
                echo "backup-pull: no dated snapshots found under ${REMOTE_BACKUP_DIR}/daily on ${REMOTE_HOST}." >&2
                exit 1
            fi
            echo "backup-pull: using latest snapshot ${date_arg}"
        fi
    fi

    local remote_src="${REMOTE_BACKUP_DIR}/daily/${date_arg}/"
    mkdir -p "backups/${date_arg}"
    _rsync -avz --update \
        "${REMOTE_USER}@${REMOTE_HOST}:${remote_src}" \
        "backups/${date_arg}/"
}

cmd_status() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
status — one-screen summary of the remote deployment.

Usage: bin/remote.sh status

Prints:
  - docker compose ps                                    (container state)
  - HEALTH_URL → curl status                             (app health)
  - df -h on the REMOTE_PAGES_DIR partition              (disk free)
  - du -sh REMOTE_PAGES_DIR REMOTE_BACKUP_DIR            (data size)
  - last 10 wikantik log lines                           (recent activity)
  - blue/green host: bin/bluegreen.sh status             (slots, lease, proxy)
EOF

    local topology
    topology="$(_remote_topology lenient)" || exit 1
    if [[ "${topology}" == WARNING* ]]; then
        echo "${topology%%$'\n'*}"
        topology=bluegreen
    fi
    echo "=== ${REMOTE_HOST} — container state ==="
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod ps"

    echo
    echo "=== health (${HEALTH_URL}) ==="
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        printf '%s\n' "[dry-run] curl -sfo /dev/null -w 'HTTP %{http_code}\\n' ${HEALTH_URL}"
    else
        curl -sfo /dev/null -w 'HTTP %{http_code}\n' --max-time 5 "${HEALTH_URL}" \
            || echo "(no response)"
    fi

    echo
    echo "=== disk + data size ==="
    _ssh "df -h $(printf '%q' "${REMOTE_PAGES_DIR}") || df -h /"
    _ssh "du -sh $(printf '%q' "${REMOTE_PAGES_DIR}") $(printf '%q' "${REMOTE_BACKUP_DIR}") 2>/dev/null || true"

    echo
    echo "=== last 10 wikantik log lines ==="
    if [[ "${topology}" == "bluegreen" ]]; then
        # No active slot is exactly when the slot table below is wanted: do not stop here.
        _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod logs --tail=10 wikantik" \
            || echo "(no log: no active slot, or the logs could not be read)"
        echo
        echo "=== blue/green ==="
        _remote_bluegreen status
    else
        _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && bin/container.sh -e prod logs --tail=10 wikantik"
    fi
}

# _start_apps_after_restore TOPOLOGY — start the app containers again once a restore has loaded
# the database (restore, pg-upgrade). Blue/green: reset the lease first so a slot takes the
# restored row at once, start the slots, wait for one to become active and retag wikantik:latest.
# Exits 1 (apps left down) when the lease reset fails.
_start_apps_after_restore() {
    local topology="$1"
    if [[ "${topology}" == "bluegreen" ]]; then
        if ! _remote_bluegreen reset-lease; then
            echo "remote.sh: lease reset failed; app containers left down; fix, then bin/container.sh -e prod up -d" >&2
            exit 1
        fi
        _remote_container up -d --no-recreate
        # wikantik:latest names the active slot's image, as after every blue/green path. The slots
        # have just booted: wait for one to become active (boot plus the lease's version preference).
        _retag_latest_to_active "${RESTORE_ACTIVE_WAIT}"
    else
        _remote_container up -d
    fi
}

cmd_restore() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
restore — invoke the prod backup sidecar's restore.sh with a remote backup path.

Usage: bin/remote.sh [--dry-run] restore REMOTE_PATH
  REMOTE_PATH: e.g. /backups/daily/2026-05-14  (path inside the backup sidecar)

Only the app containers (wikantik; wikantik-blue and wikantik-green) are removed for the
restore; db and backup are kept running (started if needed), because the sidecar restore
needs them. The app is started again afterwards.
Acquires the same deploy lock as `deploy` and `rollback`.

Blue/green host: bin/bluegreen.sh reset-lease runs after the restore and before up, so a
slot takes the restored lease row at once (an old dump can carry hold=true or a stale holder).
EOF
    local path="${1:-}"
    [[ -n "${path}" ]] || { echo "restore: missing REMOTE_PATH" >&2; exit 2; }
    _acquire_deploy_lock
    local topology
    topology="$(_remote_topology)" || exit 1
    # Only the app containers go down: the sidecar restore needs db and backup running, and
    # reset-lease needs db. (`container.sh down` would remove all of them.)
    local compose_files="-f docker-compose.yml -f docker-compose.prod.yml" apps="wikantik"
    if [[ "${topology}" == "bluegreen" ]]; then
        compose_files="${compose_files} -f docker-compose.bluegreen.yml"
        apps="wikantik-blue wikantik-green"
    fi
    _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && docker compose ${compose_files} rm -s -f ${apps}"
    _remote_container up -d --no-recreate db backup
    if ! _remote_container restore "${path}"; then
        echo "remote.sh: restore failed; app containers left down; fix, then bin/container.sh -e prod up -d" >&2
        exit 1
    fi
    _start_apps_after_restore "${topology}"
}

cmd_topology() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
topology — print or change the deployment host's topology.

Usage: bin/remote.sh [--dry-run] topology [single|bluegreen]

No argument: prints the topology ("single", or "bluegreen" when REMOTE_REPO_DIR/.topology
says so). With one: takes the deploy lock, ships bin/container.sh, bin/bluegreen.sh,
docker-compose.bluegreen.yml and docker/proxy/Caddyfile, then runs
bin/bluegreen.sh enable (single -> bluegreen, about 20 s of downtime) or disable
(bluegreen -> single, about 90 s). A host already in the requested topology is left
alone (exit 0, with a message).
EOF
    if [[ $# -gt 1 ]]; then
        echo "topology: expected at most one argument (single | bluegreen), got: $*" >&2
        exit 2
    fi
    local want="${1:-}" current
    case "${want}" in
        ""|single|bluegreen) ;;
        *) echo "topology: '${want}' is not single or bluegreen." >&2; exit 2 ;;
    esac
    if [[ -z "${want}" ]]; then
        _remote_topology || exit 1
        return 0
    fi
    _acquire_deploy_lock
    _ship_bluegreen_tooling
    current="$(_remote_topology)" || exit 1
    if [[ "${current}" == "${want}" ]]; then
        echo "remote.sh: ${REMOTE_HOST} is already in the ${want} topology; nothing to do."
        return 0
    fi
    if [[ "${want}" == "bluegreen" ]]; then
        _remote_bluegreen_retag enable || { echo "remote.sh: bluegreen.sh enable failed on ${REMOTE_HOST}; see its output above." >&2; exit 1; }
    else
        _remote_bluegreen disable || { echo "remote.sh: bluegreen.sh disable failed on ${REMOTE_HOST}; see its output above." >&2; exit 1; }
    fi
    echo "Topology of ${REMOTE_HOST} is now ${want}."
}

# ---------- pg-upgrade ----------

# _pgu_capture CMD — run CMD on the remote and print its stdout (stdin passes through). Under
# --dry-run the would-be command goes to stderr and nothing is printed, so a captured value is empty.
_pgu_capture() {
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        _ssh "$@" >&2
        return 0
    fi
    _ssh "$@"
}

# _pgu_psql — SQL on stdin, run in the db container as its own POSTGRES_USER; unaligned, tuples only.
_pgu_psql() {
    _pgu_capture "${PGU_DC} exec -T db sh -c 'psql -U \"\$POSTGRES_USER\" -d \"\$POSTGRES_DB\" -At -v ON_ERROR_STOP=1'"
}

# _pgu_counts — exact row count of every ordinary and partitioned table in public, "table count" lines
# sorted by name. A partitioned parent counts its partitions' rows too; the same before and after.
_pgu_counts() {
    _pgu_psql <<'SQL' | LC_ALL=C sort
select c.relname || ' ' || (xpath('/row/n/text()', query_to_xml(format('select count(*) as n from %I.%I', n.nspname, c.relname), false, true, '')))[1]::text
from pg_class c join pg_namespace n on n.oid = c.relnamespace
where n.nspname = 'public' and c.relkind in ('r', 'p')
order by c.relname;
SQL
}

# _pgu_save FILE — stdin to FILE on the HOST, in ${REMOTE_REPO_DIR}/.pg-upgrade (mode 700), file mode 600, owned by
# the ssh user. Never under BACKUP_DIR: that is pulled off-box, and the globals file holds password hashes.
_pgu_save() {
    local dir; dir="$(printf '%q' "${PGU_ART_DIR}")"
    _ssh "umask 077 && mkdir -p ${dir} && chmod 700 ${dir} && cat > $(printf '%q' "$1") && chmod 600 $(printf '%q' "$1")"
}

# _pgu_roles — the role facts that must survive the move: one line per role not named pg_*
# (name, rolcanlogin, rolsuper) and the memberships of those roles (role names), sorted.
_pgu_roles() {
    _pgu_psql <<'SQL' | LC_ALL=C sort
select 'role ' || rolname || ' login=' || rolcanlogin || ' super=' || rolsuper from pg_roles where rolname !~ '^pg_'
union all
select 'member ' || r.rolname || ' of ' || g.rolname
from pg_auth_members m join pg_roles r on r.oid = m.member join pg_roles g on g.oid = m.roleid
where r.rolname !~ '^pg_';
SQL
}

# _pgu_setup TOPOLOGY — sets PGU_COMPOSE, PGU_DC and PGU_APPS for the host's topology (the compose files
# its running stack was started with, and the app services to stop and start).
_pgu_setup() {
    local compose_files="-f docker-compose.yml -f docker-compose.prod.yml"
    PGU_APPS="wikantik"
    if [[ "$1" == "bluegreen" ]]; then
        compose_files="${compose_files} -f docker-compose.bluegreen.yml"
        PGU_APPS="wikantik-blue wikantik-green"
    fi
    PGU_COMPOSE="docker compose ${compose_files}"
    PGU_DC="cd $(printf '%q' "${REMOTE_REPO_DIR}") && ${PGU_COMPOSE}"
}

# _pgu_wait_db_healthy — the db container reports healthy within 120 s (fails otherwise).
_pgu_wait_db_healthy() {
    _ssh "${PGU_DC} ps -q db | { read -r cid; i=0; while [ \$i -lt 24 ]; do [ \"\$(docker inspect -f '{{.State.Health.Status}}' \"\$cid\")\" = healthy ] && exit 0; i=\$((i+1)); sleep 5; done; exit 1; }"
}

# _pgu_wait_db_tcp — the db accepts TCP connections from the backup sidecar within 60 s (fails otherwise).
# The healthcheck's socket pg_isready also passes during the image entrypoint's socket-only init server.
_pgu_wait_db_tcp() {
    _ssh "${PGU_DC} exec -T backup sh -c 'i=0; while [ \$i -lt 12 ]; do pg_isready -q -h db -U \"\$POSTGRES_USER\" && exit 0; i=\$((i+1)); sleep 5; done; exit 1'"
}

# _pgu_refuse_single WHO TOPOLOGY — exit 2 unless TOPOLOGY is bluegreen. On a single-topology host a plain
# `up -d` (container.sh, remote.sh deploy) recreates db on the new, empty volume, so neither command runs there.
_pgu_refuse_single() {
    [[ "$2" == "bluegreen" ]] && return 0
    {
        echo "$1: REFUSED: blue/green hosts only; ${REMOTE_HOST} is in the $2 topology. Nothing was changed."
        echo "    The manual route for a single-topology host is docs/admin/WikantikOperations.md section 1.18."
        [[ "${DRY_RUN}" -eq 1 ]] && echo "    A dry run assumes single: set DRY_RUN_TOPOLOGY=bluegreen to print the blue/green plan."
    } >&2
    exit 2
}

# _pgu_server_major — print the running db server's major version; fails when unreadable.
# Under --dry-run it prints nothing (the would-be query goes to stderr).
_pgu_server_major() {
    local num
    num="$(_pgu_psql <<<"show server_version_num;" | tr -d '[:space:]')" || return 1
    [[ "${DRY_RUN}" -eq 1 ]] && return 0
    [[ "${num}" =~ ^[0-9]+$ ]] || return 1
    echo $(( num / 10000 ))
}

# _pgu_after_swap_failure WHAT — the new server is in place but not proven: apps stay down. The one way on is
# pg-rollback, then the re-upgrade procedure (WikantikOperations section 1.18).
_pgu_after_swap_failure() {
    {
        echo "pg-upgrade: FAILED after the switch: $1"
        echo "  The app containers are LEFT DOWN. The old data is untouched on volume ${PGU_OLD_VOLUME}."
        echo "  Recover (docs/admin/WikantikOperations.md section 1.18, \"After a failure past the switch\"):"
        echo "    1. bin/remote.sh pg-rollback <REF>"
        echo "       REF: the release or git ref whose docker-compose.yml names ${PGU_OLD_IMAGE} and the old volume."
        echo "    2. Inspect or dump the new volume ${PGU_NEW_VOLUME}, then remove it on the host: docker volume rm ${PGU_NEW_VOLUME}"
        echo "       (no app has written to it: it holds only the unverified restore)."
        echo "    3. On the host, put the new compose file back: mv docker-compose.yml.pg-upgrade docker-compose.yml"
        echo "       (or redeploy the release: first remove docker-compose.yml.pg-upgrade on the host, or the cp guard keeps"
        echo "       the stale file and a later rollback restores it), after fixing the cause."
        echo "    4. bin/remote.sh pg-upgrade"
        echo "  State file ${REMOTE_REPO_DIR}/.pg-upgrade-state: old_image, old_volume, new_volume, snapshot (${PGU_SNAPSHOT})."
    } >&2
    exit 1
}

# _pgu_after_verify_failure WHAT — step 8 verified the new database, but starting the apps failed.
_pgu_after_verify_failure() {
    {
        echo "pg-upgrade: FAILED after the database was verified: $1"
        echo "  The database on ${PGU_NEW_VOLUME} is restored and VERIFIED (counts, roles, indexes, vector). No rollback is needed."
        echo "  The app containers are DOWN. Start them on the host, in ${REMOTE_REPO_DIR}:"
        echo "      bin/bluegreen.sh reset-lease && bin/container.sh -e prod up -d --no-recreate"
        echo "  then retag wikantik:latest to the active slot's image, as pg-upgrade step 9 does:"
        echo "      docker tag \"\$(docker inspect -f '{{.Image}}' \"\$(bin/container.sh -e prod ps -q wikantik)\")\" wikantik:latest"
        if [[ "${PGU_VERIFIED_RECORDED}" -eq 1 ]]; then
            echo "  The state file records verified=; re-running bin/remote.sh pg-upgrade now reports \"already on\" and starts nothing."
        else
            echo "  verified= could NOT be recorded in ${REMOTE_REPO_DIR}/.pg-upgrade-state: append a line verified=<UTC time> by hand,"
            echo "  or a re-run of pg-upgrade refuses."
        fi
    } >&2
    exit 1
}

cmd_pg_upgrade() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
pg-upgrade — move the prod database to the PostgreSQL major named by docker-compose.yml.

Usage: bin/remote.sh [--dry-run] pg-upgrade

A dump and restore onto a NEW data volume (the compose `db` volume); the old volume is left
untouched as the rollback (see pg-rollback). Blue/green hosts only (a single-topology host is
refused, exit 2; its manual route is docs/admin/WikantikOperations.md section 1.18). Run it from a
checkout whose compose files and bin/container.sh are already on the host, inside tmux or screen:
it runs from this workstation. Steps (each prints "pg-upgrade N/9: ..."):
  1 preflight (changes nothing; exit 2 on refusal): server major vs target (equal and the state file
    shows a verified upgrade onto the running volume: "already on PostgreSQL M", exit 0; target
    older: refuse); the target volume must not exist, or be empty (directories only) and attached
    to no container; free space on the docker root at least 3 x the database size; the target db
    and sidecar images present (pulled if missing)
  2 deploy lock   3 backup sidecar moved to the target image   4 app containers stopped
  5 daily backup, checksums verified, copied inside the sidecar to
    /backups/pg-upgrade-snapshot/<UTC stamp>/ and verified again (a failure starts the apps
    again, exit 1)
  6 exact row counts of every public table, saved before
  7 new db server on the new volume (healthy, then accepting TCP from the sidecar)
  8 restore of the copy, counts compared, no invalid index, vector installed (any failure: apps
    left down, the recovery printed, exit 1); then the state file gets verified=
  9 apps started; the state file gets finished=

Artifacts (before/after counts, role facts, the globals file with password hashes) go to
REMOTE_REPO_DIR/.pg-upgrade/ on the host (mode 700, files 600), never under BACKUP_DIR, which is
pulled off-box. The snapshot copy holds no secrets and is an ordinary backup directory.
State file REMOTE_REPO_DIR/.pg-upgrade-state: old_image, old_volume, new_volume, snapshot,
verified, finished (pg-rollback appends rolled_back).
Downtime is the dump and restore time, minutes for a database of a few GB.
EOF
    if [[ $# -gt 0 ]]; then echo "pg-upgrade: takes no arguments, got: $*" >&2; exit 2; fi
    local topology
    topology="$(_remote_topology)" || exit 1
    _pgu_refuse_single pg-upgrade "${topology}"
    _pgu_setup "${topology}"
    local apps="${PGU_APPS}"
    PGU_ART_DIR="${REMOTE_REPO_DIR}/.pg-upgrade"
    PGU_VERIFIED_RECORDED=0

    # ---- 1/9 preflight: changes nothing ----
    echo "pg-upgrade 1/9: preflight (nothing is changed)"
    local cfg image volkey project new_volume target_major="" run_num="" run_major="" old_image="" old_volume=""
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        echo "pg-upgrade: dry run: preflight queries are not sent; the plan below uses placeholders." >&2
        new_volume="<new volume>"; PGU_OLD_VOLUME="<old volume>"; PGU_OLD_IMAGE="<old image>"; PGU_NEW_VOLUME="${new_volume}"
    else
        command -v jq >/dev/null || { echo "pg-upgrade: jq is needed locally to read the compose config." >&2; exit 2; }
        cfg="$(_ssh "${PGU_DC} config --format json")" \
            || { echo "pg-upgrade: could not read the compose config on ${REMOTE_HOST}." >&2; exit 1; }
        image="$(jq -r '.services.db.image // empty' <<<"${cfg}")"
        volkey="$(jq -r '.services.db.volumes[]? | select(.target == "/var/lib/postgresql") | .source' <<<"${cfg}")"
        project="$(jq -r '.name // empty' <<<"${cfg}")"
        if [[ -z "${image}" || -z "${volkey}" ]]; then
            echo "pg-upgrade: the compose db service has no image, or no volume at /var/lib/postgresql." >&2; exit 2
        fi
        new_volume="$(jq -r --arg k "${volkey}" '.volumes[$k].name // empty' <<<"${cfg}")"
        [[ -n "${new_volume}" ]] || new_volume="${project}_${volkey}"
        PGU_NEW_VOLUME="${new_volume}"
        local sidecar_image
        sidecar_image="$(jq -r '.services.backup.image // empty' <<<"${cfg}")"
        [[ -n "${sidecar_image}" ]] || { echo "pg-upgrade: the compose backup service has no image. Nothing was changed." >&2; exit 2; }
        if [[ "${image}" =~ -pg([0-9]+) ]]; then target_major="${BASH_REMATCH[1]}"
        elif [[ "${image}" =~ postgres:([0-9]+) ]]; then target_major="${BASH_REMATCH[1]}"; fi
        [[ -n "${target_major}" ]] || { echo "pg-upgrade: cannot read a PostgreSQL major from the db image '${image}'." >&2; exit 2; }
        run_num="$(_pgu_psql <<<"show server_version_num;" | tr -d '[:space:]')" \
            || { echo "pg-upgrade: could not ask the running server for its version." >&2; exit 1; }
        [[ "${run_num}" =~ ^[0-9]+$ ]] || { echo "pg-upgrade: unreadable server_version_num '${run_num}'." >&2; exit 1; }
        run_major=$(( run_num / 10000 ))
        local info
        info="$(_ssh "${PGU_DC} ps -q db | xargs docker inspect -f '{{.Config.Image}}{{\"\\n\"}}{{range .Mounts}}{{if eq .Destination \"/var/lib/postgresql\"}}{{.Name}}{{end}}{{end}}'")" \
            || { echo "pg-upgrade: could not inspect the running db container." >&2; exit 1; }
        old_image="$(sed -n 1p <<<"${info}")"; old_volume="$(sed -n 2p <<<"${info}")"
        if [[ -z "${old_image}" || -z "${old_volume}" ]]; then
            echo "pg-upgrade: could not find the running db's image and data volume (got '${info}'). Nothing was changed." >&2; exit 2
        fi
        PGU_OLD_VOLUME="${old_volume}"; PGU_OLD_IMAGE="${old_image}"
        if (( run_major == target_major )); then
            # The version alone proves nothing: a db recreated on an empty new volume also reports the
            # target major. A noop needs the state file to say this volume was filled by a finished
            # pg-upgrade, or (no state file, after the old volume's cleanup) no other pgdata volume left.
            local st others
            st="$(_ssh "cat $(printf '%q' "${REMOTE_REPO_DIR}/.pg-upgrade-state") 2>/dev/null || true")" \
                || { echo "pg-upgrade: could not read the state file on ${REMOTE_HOST}." >&2; exit 1; }
            others="$(_ssh "docker volume ls -q | grep -E '^${project}_pgdata' || true")" \
                || { echo "pg-upgrade: could not list volumes on ${REMOTE_HOST}." >&2; exit 1; }
            others="$(grep -vxF "${old_volume}" <<<"${others}" | grep -v '^$' | tr '\n' ' ' || true)"
            if [[ -n "${st}" ]]; then
                # The latest verified= or finished= line, not followed by a later rolled_back=, onto this volume.
                local last_ok last_rb st_new
                last_ok="$({ grep -nE '^(verified|finished)=' <<<"${st}" || true; } | tail -n1 | cut -d: -f1)"
                last_rb="$({ grep -n '^rolled_back=' <<<"${st}" || true; } | tail -n1 | cut -d: -f1)"
                st_new="$(sed -n 's/^new_volume=//p' <<<"${st}" | tail -n1)"
                if [[ -n "${last_ok}" ]] && (( last_ok > ${last_rb:-0} )) && [[ "${st_new}" == "${old_volume}" ]]; then
                    echo "pg-upgrade: already on PostgreSQL ${run_major} (target image ${image}; volume ${old_volume} filled by a verified pg-upgrade); nothing to do, and it starts nothing."
                    return 0
                fi
                local last_line
                last_line="$(tail -n1 <<<"${st}")"
                if [[ "${last_line}" == rolled_back=* && "${st_new}" != "${old_volume}" ]] \
                    && [[ "$(sed -n 's/^old_volume=//p' <<<"${st}" | tail -n1)" == "${old_volume}" ]]; then
                    echo "pg-upgrade: the last pg-upgrade was rolled back and the database runs on ${old_volume}; nothing to do."
                    return 0
                fi
                local why="does not show a verified upgrade onto the running volume ${old_volume}"
                [[ -n "${last_rb}" && -n "${last_ok}" ]] && (( last_rb > last_ok )) && why="shows rolled_back= after the last verified upgrade"
                echo "pg-upgrade: REFUSED: the server is already PostgreSQL ${run_major}, but ${REMOTE_REPO_DIR}/.pg-upgrade-state ${why}. Nothing was changed." >&2
                echo "            Other pgdata volumes: ${others:-none}. The running volume may not hold the live data: run bin/remote.sh pg-rollback <REF>," >&2
                echo "            then the re-upgrade procedure in docs/admin/WikantikOperations.md section 1.18 (\"After a failure past the switch\")." >&2
                exit 2
            fi
            if [[ -z "${others}" ]]; then
                echo "pg-upgrade: already on PostgreSQL ${run_major} (target image ${image}); nothing to do."
                return 0
            fi
            echo "pg-upgrade: REFUSED: the server is already PostgreSQL ${run_major} but there is no state file, and the running volume is ${old_volume} while other pgdata volume(s) exist: ${others}. They probably hold the data and this one may be empty. Nothing was changed." >&2
            echo "            Check the data, then bin/remote.sh pg-rollback <REF> (to the old volume) and the re-upgrade procedure in" >&2
            echo "            docs/admin/WikantikOperations.md section 1.18 (\"After a failure past the switch\")." >&2
            exit 2
        fi
        if (( target_major < run_major )); then
            echo "pg-upgrade: REFUSED: the running server is PostgreSQL ${run_major} but docker-compose.yml targets ${target_major} (older). Nothing was changed." >&2
            exit 2
        fi
        local exists
        exists="$(_ssh "docker volume inspect $(printf '%q' "${new_volume}") >/dev/null 2>&1 && echo yes || echo no")" \
            || { echo "pg-upgrade: could not ask docker about volume ${new_volume}." >&2; exit 1; }
        if [[ "$(tr -d '[:space:]' <<<"${exists}")" == "yes" ]]; then
            # Compose creates every volume of the model at any run or up, --no-deps included, so the release
            # deploy leaves an empty target volume. Accepted only when no container uses it and it holds
            # nothing but directories (looked at read-only, from a throwaway container of the old image).
            local users found
            users="$(_ssh "docker ps -aq --filter volume=$(printf '%q' "${new_volume}")")" \
                || { echo "pg-upgrade: could not ask docker which containers use volume ${new_volume}." >&2; exit 1; }
            users="$(tr '\n' ' ' <<<"${users}" | sed 's/ *$//')"
            if [[ -n "${users}" ]]; then
                echo "pg-upgrade: REFUSED: the target volume ${new_volume} already exists and container(s) ${users} use it (the running db uses ${old_volume}). Nothing was changed." >&2
                echo "            A leftover from an earlier attempt: remove it by hand (docker volume rm ${new_volume}) only after checking it holds nothing you need." >&2
                exit 2
            fi
            found="$(_ssh "docker run --rm --network none -v $(printf '%q' "${new_volume}:/v:ro") $(printf '%q' "${old_image}") sh -c 'find /v -mindepth 1 ! -type d -print -quit'")" \
                || { echo "pg-upgrade: could not look inside volume ${new_volume}." >&2; exit 1; }
            if [[ -n "${found}" ]]; then
                echo "pg-upgrade: REFUSED: the target volume ${new_volume} already exists and holds files (first: ${found}) (the running db uses ${old_volume}). Nothing was changed." >&2
                echo "            A leftover from an earlier attempt: remove it by hand (docker volume rm ${new_volume}) only after checking it holds nothing you need." >&2
                exit 2
            fi
            echo "pg-upgrade: the target volume ${new_volume} exists but is empty and attached to no container (compose creates it at any run of the new model); accepting it."
        fi
        local size avail
        size="$(_pgu_psql <<<"select pg_database_size(current_database());" | tr -d '[:space:]')" \
            || { echo "pg-upgrade: could not read the database size." >&2; exit 1; }
        avail="$(_ssh "df --output=avail -B1 \"\$(docker info -f '{{.DockerRootDir}}')\" | tail -n1" | tr -d '[:space:]')" \
            || { echo "pg-upgrade: could not read free space on ${REMOTE_HOST}." >&2; exit 1; }
        if [[ ! "${size}" =~ ^[0-9]+$ || ! "${avail}" =~ ^[0-9]+$ ]]; then
            echo "pg-upgrade: unreadable size '${size}' or free space '${avail}'. Nothing was changed." >&2; exit 2
        fi
        if (( avail < 3 * size )); then
            echo "pg-upgrade: REFUSED: ${avail} bytes free on the docker root, need 3 x the database size (${size}). Nothing was changed." >&2
            exit 2
        fi
        local img
        for img in "${image}" "${sidecar_image}"; do
            if ! _ssh "docker image inspect $(printf '%q' "${img}") >/dev/null 2>&1 || docker pull -q $(printf '%q' "${img}")" >&2; then
                echo "pg-upgrade: REFUSED: the image ${img} is not on ${REMOTE_HOST} and could not be pulled. Nothing was changed." >&2
                exit 2
            fi
        done
        echo "pg-upgrade: PostgreSQL ${run_major} -> ${target_major}; ${old_volume} (kept) -> ${new_volume}; ${size} bytes to move."
    fi

    # ---- 2/9 deploy lock ----
    echo "pg-upgrade 2/9: taking the deploy lock"
    _acquire_deploy_lock

    # ---- 3/9 backup sidecar on the target image ----
    echo "pg-upgrade 3/9: moving the backup sidecar to the target image"
    # Blue/green refuses --force-recreate: remove the container, then up creates it from the new image.
    _ssh "${PGU_DC} ps -aq backup | xargs -r docker rm -f" \
        || { echo "pg-upgrade: could not remove the backup sidecar; nothing else was changed." >&2; exit 1; }
    _remote_container up -d --no-deps backup \
        || { echo "pg-upgrade: could not start the backup sidecar; nothing else was changed. Fix, then bin/container.sh -e prod up -d backup." >&2; exit 1; }
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        _ssh "${PGU_DC} exec -T backup pg_dump --version"
    else
        local dumpv dump_major
        dumpv="$(_ssh "${PGU_DC} exec -T backup pg_dump --version")" \
            || { echo "pg-upgrade: could not run pg_dump in the sidecar; nothing else was changed." >&2; exit 1; }
        dump_major="$(sed -E 's/^[^0-9]*([0-9]+).*/\1/' <<<"${dumpv}" | head -n1)"
        if [[ "${dump_major}" != "${target_major}" ]]; then
            echo "pg-upgrade: the sidecar's pg_dump is '${dumpv}', not major ${target_major}; nothing else was changed." >&2
            exit 1
        fi
    fi

    # ---- 4/9 stop the apps ----
    echo "pg-upgrade 4/9: stopping the app containers"
    if ! _ssh "${PGU_DC} rm -s -f ${apps}"; then
        echo "pg-upgrade: could not stop the apps; trying to start them again." >&2
        _start_apps_after_restore "${topology}"
        exit 1
    fi

    # ---- 5/9 backup ----
    echo "pg-upgrade 5/9: taking a fresh daily backup (replaces today's UTC-dated daily snapshot) and copying it aside"
    local backup_date="<date>" snap
    snap="/backups/pg-upgrade-snapshot/$(date -u +%Y%m%dT%H%M%SZ)"
    if ! _remote_container backup daily; then
        echo "pg-upgrade: the backup failed; nothing was changed. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"
        exit 1
    fi
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        _ssh "${PGU_DC} exec -T backup sh -c 'cat /backups/daily/LATEST'"
        _ssh "${PGU_DC} exec -T backup sh -c 'cd /backups/daily/${backup_date} && sha256sum -c checksums.sha256'"
    else
        backup_date="$(_ssh "${PGU_DC} exec -T backup sh -c 'cat /backups/daily/LATEST'" | tr -d '[:space:]')" || backup_date=""
        if [[ ! "${backup_date}" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]]; then
            echo "pg-upgrade: /backups/daily/LATEST is unreadable ('${backup_date}'); nothing was changed. Starting the apps again." >&2
            _start_apps_after_restore "${topology}"; exit 1
        fi
        if ! _ssh "${PGU_DC} exec -T backup sh -c 'cd /backups/daily/${backup_date} && sha256sum -c checksums.sha256'"; then
            echo "pg-upgrade: the checksums of /backups/daily/${backup_date} do not verify; nothing was changed. Starting the apps again." >&2
            _start_apps_after_restore "${topology}"; exit 1
        fi
    fi
    # A cron run of the sidecar rewrites /backups/daily/<date>; the restore reads a private copy instead.
    if ! _ssh "${PGU_DC} exec -T backup sh -c 'mkdir -p /backups/pg-upgrade-snapshot && test ! -e ${snap} && cp -a /backups/daily/${backup_date} ${snap} && cd ${snap} && sha256sum -c checksums.sha256'"; then
        echo "pg-upgrade: copying /backups/daily/${backup_date} to ${snap} (or verifying the copy) failed; the database was not changed. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"; exit 1
    fi
    PGU_SNAPSHOT="${snap}"

    # ---- 6/9 counts before ----
    echo "pg-upgrade 6/9: counting every table in the old server"
    local before after
    if ! before="$(_pgu_counts)"; then
        echo "pg-upgrade: counting failed; nothing was changed. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"; exit 1
    fi
    if [[ "${DRY_RUN}" -eq 0 && -z "${before}" ]]; then
        echo "pg-upgrade: the old server reports no tables in public; refusing to continue. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"; exit 1
    fi
    printf '%s\n' "${before}" | _pgu_save "${PGU_ART_DIR}/${backup_date}-before.txt" \
        || { echo "pg-upgrade: could not save the counts; nothing was changed. Starting the apps again." >&2
             _start_apps_after_restore "${topology}"; exit 1; }

    # Global objects (roles) are not in the pg_dump the restore loads: carry them across, minus the
    # bootstrap role the new cluster already has. The globals file holds password hashes: mode 600.
    local globals roles_before roles_after
    if ! globals="$(_pgu_capture "${PGU_DC} exec -T db sh -c 'pg_dumpall -U \"\$POSTGRES_USER\" --globals-only | grep -vxF \"CREATE ROLE \$POSTGRES_USER;\"'")"; then
        echo "pg-upgrade: pg_dumpall --globals-only failed; nothing was changed. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"; exit 1
    fi
    if [[ "${DRY_RUN}" -eq 0 && -z "${globals}" ]]; then
        echo "pg-upgrade: pg_dumpall --globals-only returned nothing; nothing was changed. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"; exit 1
    fi
    printf '%s\n' "${globals}" | _pgu_save "${PGU_ART_DIR}/${backup_date}-globals.sql" \
        || { echo "pg-upgrade: could not save the globals; nothing was changed. Starting the apps again." >&2
             _start_apps_after_restore "${topology}"; exit 1; }
    if ! roles_before="$(_pgu_roles)"; then
        echo "pg-upgrade: reading the roles failed; nothing was changed. Starting the apps again." >&2
        _start_apps_after_restore "${topology}"; exit 1
    fi
    printf '%s\n' "${roles_before}" | _pgu_save "${PGU_ART_DIR}/${backup_date}-roles.txt" \
        || { echo "pg-upgrade: could not save the role facts; nothing was changed. Starting the apps again." >&2
             _start_apps_after_restore "${topology}"; exit 1; }

    # ---- 7/9 the new server ----
    echo "pg-upgrade 7/9: starting the new server on ${new_volume}"
    local state="${REMOTE_REPO_DIR}/.pg-upgrade-state"
    printf 'old_image=%s\nold_volume=%s\nnew_volume=%s\nsnapshot=%s\n' \
        "${PGU_OLD_IMAGE}" "${PGU_OLD_VOLUME}" "${new_volume}" "${PGU_SNAPSHOT}" \
        | _ssh "cat > $(printf '%q' "${state}")" \
        || { echo "pg-upgrade: could not write ${state}; nothing was changed. Starting the apps again." >&2
             _start_apps_after_restore "${topology}"; exit 1; }
    if ! _ssh "${PGU_DC} rm -s -f db" || ! _remote_container up -d --no-deps db; then
        _pgu_after_swap_failure "the new db container did not start"
    fi
    if ! _pgu_wait_db_healthy; then
        _pgu_after_swap_failure "the new db was not healthy within 120 s"
    fi
    if ! _pgu_wait_db_tcp; then
        _pgu_after_swap_failure "the new db did not accept TCP connections from the backup sidecar within 60 s"
    fi

    if [[ "${DRY_RUN}" -eq 0 ]]; then
        local new_num
        new_num="$(_pgu_psql <<<"show server_version_num;" | tr -d '[:space:]')" || new_num=""
        if [[ ! "${new_num}" =~ ^[0-9]+$ ]] || (( new_num / 10000 != target_major )); then
            _pgu_after_swap_failure "the new server reports version '${new_num}', not major ${target_major}"
        fi
    else
        _pgu_psql <<<"show server_version_num;"
    fi

    echo "pg-upgrade 7/9: applying the global roles to the new server"
    local gfile="${PGU_ART_DIR}/${backup_date}-globals.sql"
    if ! _ssh "cd $(printf '%q' "${REMOTE_REPO_DIR}") && test -s $(printf '%q' "${gfile}") && cat $(printf '%q' "${gfile}") | ${PGU_COMPOSE} exec -T db sh -c 'psql -U \"\$POSTGRES_USER\" -d \"\$POSTGRES_DB\" -v ON_ERROR_STOP=1 -q'"; then
        _pgu_after_swap_failure "applying ${gfile} (global roles) to the new server failed"
    fi

    # ---- 8/9 restore and verify ----
    echo "pg-upgrade 8/9: restoring ${PGU_SNAPSHOT} and verifying"
    _remote_container restore "${PGU_SNAPSHOT}" || _pgu_after_swap_failure "the restore failed"
    echo "pg-upgrade: ignore restore.sh's \"next step\" above; pg-upgrade starts the apps itself after the checks."
    after="$(_pgu_counts)" || _pgu_after_swap_failure "counting the restored tables failed"
    printf '%s\n' "${after}" | _pgu_save "${PGU_ART_DIR}/${backup_date}-after.txt" \
        || _pgu_after_swap_failure "could not save the after-counts"
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        if ! diff <(printf '%s\n' "${before}") <(printf '%s\n' "${after}") >&2; then
            _pgu_after_swap_failure "row counts differ before and after (diff above, < before, > after)"
        fi
        roles_after="$(_pgu_roles)" || _pgu_after_swap_failure "reading the roles of the new server failed"
        if ! diff <(printf '%s\n' "${roles_before}") <(printf '%s\n' "${roles_after}") >&2; then
            _pgu_after_swap_failure "role facts differ before and after (diff above, < before, > after)"
        fi
        local invalid vec
        invalid="$(_pgu_psql <<<"select count(*) from pg_index where not indisvalid;" | tr -d '[:space:]')" || invalid=""
        [[ "${invalid}" == "0" ]] || _pgu_after_swap_failure "invalid indexes after the restore: '${invalid}'"
        vec="$(_pgu_psql <<<"select count(*) from pg_extension where extname = 'vector';" | tr -d '[:space:]')" || vec=""
        [[ "${vec}" == "1" ]] || _pgu_after_swap_failure "the vector extension is not installed after the restore"
    else
        _pgu_roles
        _pgu_psql <<<"select count(*) from pg_index where not indisvalid;"
        _pgu_psql <<<"select count(*) from pg_extension where extname = 'vector';"
    fi

    # The database is proven: record it before anything can fail starting the apps.
    if printf 'verified=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" | _ssh "cat >> $(printf '%q' "${state}")"; then
        PGU_VERIFIED_RECORDED=1
    else
        echo "pg-upgrade: WARN could not append verified= to ${state}; the database is verified all the same." >&2
    fi

    # ---- 9/9 apps (blue/green: the lease is reset first, so a slot takes the restored row at once) ----
    echo "pg-upgrade 9/9: starting the app containers"
    _remote_bluegreen reset-lease || _pgu_after_verify_failure "the lease reset failed"
    _remote_container up -d --no-recreate || _pgu_after_verify_failure "starting the app containers failed"
    _retag_latest_to_active "${RESTORE_ACTIVE_WAIT}"
    if ! printf 'finished=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" | _ssh "cat >> $(printf '%q' "${state}")"; then
        if [[ "${PGU_VERIFIED_RECORDED}" -eq 1 ]]; then
            echo "pg-upgrade: WARN could not append finished= to ${state} (verified= is there, so a re-run is still a no-op)." >&2
        else
            echo "pg-upgrade: WARN could not append verified= or finished= to ${state}: append verified=<UTC time> by hand, or a re-run refuses." >&2
        fi
    fi
    echo "pg-upgrade: done. The old data is kept on volume ${PGU_OLD_VOLUME} (image ${PGU_OLD_IMAGE}) for rollback; state in ${state}."
}

# _pgr_db_major — read a compose file on stdin, print the PostgreSQL major of its db service image
# (the -pgNN tag suffix, or postgres:NN); prints nothing when there is none.
_pgr_db_major() {
    local image
    image="$(awk '/^  db:[[:space:]]*$/ {in_db=1; next} in_db && /^  [A-Za-z0-9_-]+:/ {in_db=0} in_db && /^[[:space:]]+image:/ {print $2; exit}')"
    if [[ "${image}" =~ -pg([0-9]+) ]]; then echo "${BASH_REMATCH[1]}"
    elif [[ "${image}" =~ postgres:([0-9]+) ]]; then echo "${BASH_REMATCH[1]}"; fi
}

# _pgr_db_volkey — read a compose file on stdin, print the volume key mounted at /var/lib/postgresql
# by its db service (short syntax `key:/var/lib/postgresql`); prints nothing when there is none.
_pgr_db_volkey() {
    awk '/^  db:[[:space:]]*$/ {in_db=1; next} in_db && /^  [A-Za-z0-9_-]+:/ {in_db=0}
         in_db && /^[[:space:]]+-[[:space:]]*[A-Za-z0-9_.-]+:\/var\/lib\/postgresql/ {
             v=$0; sub(/^[[:space:]]+-[[:space:]]*/, "", v); sub(/:.*/, "", v); print v; exit }'
}

cmd_pg_rollback() {
    _subcommand_help "${1:-}" <<'EOF' || return 0
pg-rollback — put the prod database back on the volume and image it ran on before pg-upgrade.

Usage: bin/remote.sh [--dry-run] pg-rollback REF
  REF: a git ref in the LOCAL checkout (for example v2.9.11) whose docker-compose.yml names the
       previous PostgreSQL major. Only that file is shipped; docker-compose.prod.yml stays.

Blue/green hosts only (a single-topology host is refused, exit 2).
Preflight (changes nothing; exit 2 on refusal): REF's db image major must be lower than this
checkout's; REMOTE_REPO_DIR/.pg-upgrade-state must exist and its old_volume must exist on the host.
Then: deploy lock; app containers and db removed; the host's docker-compose.yml saved as
docker-compose.yml.pg-upgrade (unless that file already exists, as on a re-run) and replaced by
REF's; the old db started (healthy, accepting TCP from the sidecar, server major and mount
checked); lease reset and apps started; rolled_back=<UTC time> appended to the state file. After a
failure, fix the cause and re-run pg-rollback REF.

Writes made since the cutover are NOT in the old volume. The new volume is left in place.
Revert the pin commit before the next deploy, or the next deploy ships the new compose again.
EOF
    local ref="${1:-}"
    [[ -n "${ref}" ]] || { echo "pg-rollback: missing REF (a git ref whose docker-compose.yml names the previous PostgreSQL major)" >&2; exit 2; }
    if [[ $# -gt 1 ]]; then echo "pg-rollback: expected one REF, got: $*" >&2; exit 2; fi

    # ---- preflight: changes nothing ----
    local ref_compose cur_major ref_major
    ref_compose="$(git show "${ref}:docker-compose.yml" 2>/dev/null)" \
        || { echo "pg-rollback: git show ${ref}:docker-compose.yml failed; REF must be a ref of this checkout with a docker-compose.yml. Nothing was changed." >&2; exit 2; }
    cur_major="$(_pgr_db_major < docker-compose.yml)"
    ref_major="$(_pgr_db_major <<<"${ref_compose}")"
    if [[ -z "${cur_major}" || -z "${ref_major}" ]]; then
        echo "pg-rollback: cannot read the db image major (current '${cur_major}', ${ref} '${ref_major}'). Nothing was changed." >&2; exit 2
    fi
    if (( ref_major >= cur_major )); then
        echo "pg-rollback: REFUSED: ${ref} names PostgreSQL ${ref_major}, which is not older than this checkout's ${cur_major}. Nothing was changed." >&2; exit 2
    fi
    local topology
    topology="$(_remote_topology)" || exit 1
    _pgu_refuse_single pg-rollback "${topology}"
    local state="${REMOTE_REPO_DIR}/.pg-upgrade-state" old_volume="<old volume>" new_volume="<new volume>"
    if [[ "${DRY_RUN}" -eq 1 ]]; then
        echo "pg-rollback: dry run: preflight queries are not sent; the plan below uses placeholders." >&2
    else
        local st exists
        st="$(_ssh "cat $(printf '%q' "${state}") 2>/dev/null || true")" \
            || { echo "pg-rollback: could not read the state file on ${REMOTE_HOST}." >&2; exit 1; }
        old_volume="$(sed -n 's/^old_volume=//p' <<<"${st}" | tail -n1)"
        new_volume="$(sed -n 's/^new_volume=//p' <<<"${st}" | tail -n1)"
        if [[ -z "${old_volume}" ]]; then
            echo "pg-rollback: REFUSED: ${state} is missing or has no old_volume (pg-upgrade writes it). Nothing was changed." >&2; exit 2
        fi
        # What the rollback starts comes from REF's compose file: tie it to what pg-upgrade recorded.
        # The compose project name is not asked of the host: it is the part of new_volume before the
        # checkout's own db volume key (new_volume = <project>_<key>), so expected = <project>_<REF key>.
        local old_image old_major cur_key ref_key project
        old_image="$(sed -n 's/^old_image=//p' <<<"${st}" | tail -n1)"
        old_major="$(printf 'services:\n  db:\n    image: %s\n' "${old_image}" | _pgr_db_major)"
        if [[ "${old_major}" != "${ref_major}" ]]; then
            echo "pg-rollback: REFUSED: ${ref} names PostgreSQL ${ref_major}, but the state file's old_image '${old_image}' is major '${old_major}'. Use a REF that ran ${old_image}. Nothing was changed." >&2; exit 2
        fi
        cur_key="$(_pgr_db_volkey < docker-compose.yml)"
        ref_key="$(_pgr_db_volkey <<<"${ref_compose}")"
        if [[ -z "${cur_key}" || -z "${ref_key}" || "${new_volume}" != *"_${cur_key}" ]]; then
            echo "pg-rollback: REFUSED: cannot derive the compose project from new_volume '${new_volume}' and db volume key '${cur_key}' (${ref}: '${ref_key}'). Nothing was changed." >&2; exit 2
        fi
        project="${new_volume%"_${cur_key}"}"
        if [[ "${project}_${ref_key}" != "${old_volume}" ]]; then
            echo "pg-rollback: REFUSED: ${ref}'s db volume would be '${project}_${ref_key}', not the recorded old volume '${old_volume}' (compose would start an empty database). Nothing was changed." >&2; exit 2
        fi
        exists="$(_ssh "docker volume inspect $(printf '%q' "${old_volume}") >/dev/null 2>&1 && echo yes || echo no")" \
            || { echo "pg-rollback: REFUSED: could not confirm volume ${old_volume} exists on ${REMOTE_HOST}. Nothing was changed." >&2; exit 2; }
        if [[ "$(tr -d '[:space:]' <<<"${exists}")" != "yes" ]]; then
            echo "pg-rollback: REFUSED: the old volume ${old_volume} does not exist on ${REMOTE_HOST}. Nothing was changed." >&2; exit 2
        fi
    fi
    echo "pg-rollback: PostgreSQL ${cur_major} -> ${ref_major} on volume ${old_volume}, compose file from ${ref}."

    _acquire_deploy_lock
    _pgu_setup "${topology}"
    local repo; repo="$(printf '%q' "${REMOTE_REPO_DIR}")"
    local rerun="Fix the cause, then re-run bin/remote.sh pg-rollback ${ref}."

    echo "pg-rollback: stopping the app containers and the db"
    if ! _ssh "${PGU_DC} rm -s -f ${PGU_APPS}" || ! _ssh "${PGU_DC} rm -s -f db"; then
        echo "pg-rollback: could not stop the apps and db; nothing else was changed. Start them again: bin/container.sh -e prod up -d" >&2; exit 1
    fi
    echo "pg-rollback: shipping ${ref}'s docker-compose.yml (the current one is kept as docker-compose.yml.pg-upgrade)"
    if ! printf '%s\n' "${ref_compose}" \
        | _ssh "cd ${repo} && { [ -e docker-compose.yml.pg-upgrade ] || cp -p docker-compose.yml docker-compose.yml.pg-upgrade; } && cat > docker-compose.yml.new && mv docker-compose.yml.new docker-compose.yml"; then
        echo "pg-rollback: could not ship the compose file; apps and db are DOWN, the host's docker-compose.yml is unchanged. Fix, then rerun pg-rollback ${ref}." >&2; exit 1
    fi
    echo "pg-rollback: starting the old db"
    if ! _remote_container up -d --no-deps db; then
        echo "pg-rollback: the old db did not start; apps are DOWN. ${rerun}" >&2; exit 1
    fi
    if ! _pgu_wait_db_healthy; then
        echo "pg-rollback: the old db was not healthy within 120 s; apps are DOWN. ${rerun}" >&2; exit 1
    fi
    if ! _pgu_wait_db_tcp; then
        echo "pg-rollback: the old db did not accept TCP connections from the backup sidecar within 60 s; apps are DOWN. ${rerun}" >&2; exit 1
    fi
    local run_major
    run_major="$(_pgu_server_major)" || { echo "pg-rollback: could not read the old server's version; apps are DOWN. ${rerun}" >&2; exit 1; }
    if [[ "${DRY_RUN}" -eq 0 && "${run_major}" != "${ref_major}" ]]; then
        echo "pg-rollback: the server reports major '${run_major}', expected ${ref_major}; apps are DOWN." >&2; exit 1
    fi
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        local info mounted
        info="$(_ssh "${PGU_DC} ps -q db | xargs docker inspect -f '{{range .Mounts}}{{if eq .Destination \"/var/lib/postgresql\"}}{{.Name}}{{end}}{{end}}'")" \
            || { echo "pg-rollback: could not inspect the db container's mounts; apps are DOWN." >&2; exit 1; }
        mounted="$(tr -d '[:space:]' <<<"${info}")"
        if [[ "${mounted}" != "${old_volume}" ]]; then
            echo "pg-rollback: the db mounts volume '${mounted}' at /var/lib/postgresql, expected '${old_volume}'; apps are DOWN (not started on a wrong database)." >&2; exit 1
        fi
    fi
    echo "pg-rollback: starting the app containers"
    _start_apps_after_restore "${topology}"
    printf 'rolled_back=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" | _ssh "cat >> $(printf '%q' "${state}")" \
        || echo "pg-rollback: WARN could not append rolled_back= to ${state}." >&2
    {
        echo "pg-rollback: done. The database is back on PostgreSQL ${ref_major} (volume ${old_volume})."
        echo "  WARNING: writes made since the cutover are not in this database."
        echo "  WARNING: revert the pin commit before the next deploy, or the next deploy ships the new compose again."
        echo "  The new volume ${new_volume} is left in place. It holds every write made since the cutover: dump it before"
        echo "  removing it (docker volume rm ${new_volume}); removing it discards those writes for good."
        echo "  To upgrade again: docs/admin/WikantikOperations.md section 1.18, \"After a failure past the switch\"."
        echo "  If you redeploy instead of upgrading again, first remove docker-compose.yml.pg-upgrade on the host: the cp guard"
        echo "  keeps a stale copy and a later rollback would restore it."
    }
}

# ---------- Subcommand dispatch ----------

case "${SUBCOMMAND}" in
    __selftest) cmd_selftest "$@" ;;
    up)         cmd_up "$@" ;;
    down)       cmd_down "$@" ;;
    restart)    cmd_restart "$@" ;;
    logs)       cmd_logs "$@" ;;
    shell)      cmd_shell "$@" ;;
    psql)       cmd_psql "$@" ;;
    migrate)    cmd_migrate "$@" ;;
    bootstrap)  cmd_bootstrap "$@" ;;
    deploy)     cmd_deploy "$@" ;;
    rollback)   cmd_rollback "$@" ;;
    status)     cmd_status "$@" ;;
    report)     _report "$@" ;;
    pages-push) cmd_pages_push "$@" ;;
    pages-pull) cmd_pages_pull "$@" ;;
    backup-trigger) cmd_backup_trigger "$@" ;;
    backup-pull)    cmd_backup_pull "$@" ;;
    restore)        cmd_restore "$@" ;;
    pg-upgrade)     cmd_pg_upgrade "$@" ;;
    pg-rollback)    cmd_pg_rollback "$@" ;;
    topology)       cmd_topology "$@" ;;
    *) echo "remote.sh: unknown subcommand: ${SUBCOMMAND}" >&2
       echo "           run: bin/remote.sh --help" >&2
       exit 2 ;;
esac
