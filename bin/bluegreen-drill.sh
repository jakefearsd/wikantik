#!/usr/bin/env bash
#
# bin/bluegreen-drill.sh — failure drills against a real blue/green host, with the evidence recorded
# (blue/green stage E, spec E3: docs/superpowers/specs/2026-12-05-blue-green-stage-e-design.md).
# Runs on the workstation and drives the host over ssh as bin/remote.sh does: the host env file is
# REMOTE_ENV_FILE (default remote.env; REMOTE_HOST, REMOTE_USER, REMOTE_REPO_DIR, and optionally
# SSH_KEY, SSH_CONTROL_DIR, HEALTH_URL), and bin/bluegreen.sh runs in REMOTE_REPO_DIR on the host.
#
# Usage: REMOTE_ENV_FILE=remote-docker2.env bin/bluegreen-drill.sh [--writes] [--disruptive]
#            [--image IMAGE] [--out DIR] DRILL…
#
# Drills, run in the order given. Each first checks its preconditions: topology bluegreen, exactly one
# active slot, the other a healthy standby, the lease row readable and the hold clear (else exit 2 and
# the drills after it are not run).
#   release         bluegreen.sh release IMAGE (needs --image). PASS: no failed read; write pause
#                   <= 12 s (with --writes); the spare active on IMAGE; the old active the warm spare
#                   on its old image
#   rollback        bluegreen.sh rollback. PASS: no failed read; write pause <= 12 s; the spare active
#                   on its image; the vacated slot a healthy standby on that image
#   kill            SIGKILL the active slot's JVM from the host pid namespace (the pid re-checked in the
#                   killing container, as bin/e2e/bluegreen-e2e.sh does). PASS: the spare active within
#                   lease + poll + 10 s; no failed read (the proxy holds a request up to its
#                   lb_try_duration, 60 s); Docker restarts the killed slot, back as the standby
#   pause           docker pause the active for 2 x lease, then unpause. PASS: the spare takes over
#                   after a lease (between lease - renew and lease + poll + 10 s after the pause); the
#                   unpaused slot exits with code 3 and is back as the standby; never two writers
#   dbrestart       docker compose restart db. PASS: no failover (same holder, same epoch); reads
#                   recover within 30 s of the database answering
#   hold            set the hold (bluegreen.sh's own SQL_SET_HOLD, in the db container), clear it with
#                   bluegreen.sh clear-hold. Without --disruptive: the active keeps the lease for a lease
#                   period, no failed read. With --disruptive: SIGKILL the active, wait 2 x lease, clear.
#                   PASS: no takeover while held; a takeover within poll + 20 s of the clear (a row still
#                   through the hold is taken at the standby's next poll; 20 s of promotion headroom)
#   stackrestart    stop-all/start-all, then kill-all/start-all twice, on every container of the host's
#                   compose project at once. PASS each time: the last active version back (the lease
#                   row's holder_version), hold false, the page served, last_unplanned_takeover unchanged
#   reboot-prepare  save the active slot, its version and the lease epoch in DIR/<host>-reboot.state;
#                   then the owner reboots the host
#   reboot-verify   after the reboot (the host's boot time must be later than the saved state): wait for
#                   an active slot and a standby. PASS: the last active version back,
#                   last_unplanned_takeover unchanged; the time from boot recorded
# kill, pause, dbrestart and stackrestart run only with --disruptive. Before kill and pause, an armed
# failover hold window (an unplanned takeover less than the hold window ago, which would suppress the
# drill's takeover) is reset with the operator's method, set the hold then clear-hold; the summary says so.
#
# Options:
#   --writes        also run the writer: the scratch page BlueGreenDrillScratch saved every 2 s by the
#                   drill account (DRILL_USER, its password the first line of DRILL_PASSWORD_FILE; read
#                   by the writer, never passed as an argument, never printed). Refused when the host,
#                   the base URL or the host's own name is docker1's: by name (REMOTE_HOST of the
#                   repo's remote.env, docker1, wiki.wikantik.com), by ssh alias and by address
#   --disruptive    allow kill, pause, dbrestart and stackrestart (and the kill in hold)
#   --image IMAGE   the image the release drill hands over to (an image on the host)
#   --out DIR       evidence folder (default $XDG_STATE_HOME/wikantik-bluegreen-drill, else
#                   ~/.local/state/wikantik-bluegreen-drill: outside the build tree, so `mvn clean` keeps
#                   the reboot state and the evidence); each run writes
#                   DIR/<host>-<UTC timestamp>/ with summary.md, run.log and per drill reads-, writes-,
#                   samples-, metrics- and bluegreen-<drill>.log
#   -h, --help      this text
#
# Measurements while a drill runs: a reader through the proxy every 0.5 s (GET DRILL_READ_PATH; status,
# latency), the writer with --writes, and a sampler every 2 s over ssh: each slot's container state,
# pid, restart count, image and version, health and readiness (from inside the container), its
# /metrics wikantik_ha_* series, and the lease row (holder, epoch, released, hold, holder_version,
# expires, last_unplanned_takeover).
#
# Environment:
#   REMOTE_ENV_FILE           the host env file (default remote.env, docker1's)
#   DRILL_USER, DRILL_PASSWORD_FILE   the drill account, for --writes
#   DRILL_BASE_URL            the proxy (default: HEALTH_URL without /api/health, else
#                             http://REMOTE_HOST:8080)
#   DRILL_READ_PATH           what the reader GETs (default /api/pages/Main)
#   Parameters, each read from the host when unset and recorded with where it came from:
#   DRILL_LEASE_SECONDS (the lease row's expires - renewed, else 30), DRILL_RENEW_SECONDS (10),
#   DRILL_POLL_SECONDS (1), DRILL_HOLD_MINUTES (30) (the last three from the slot's JAVA_OPTS
#   -Dwikantik.ha.* when set there), DRILL_PROXY_HOLD_SECONDS (the host Caddyfile's lb_try_duration,
#   else 60). Limits: DRILL_TAKEOVER_SLACK (10), DRILL_WRITE_PAUSE_MAX (12) (a planned drain keeps writes open for a
#   2 s readiness grace, so the proxy holds a write about 1.5 s longer; measured 8.4-10.3 s), DRILL_DB_RECOVER_SECONDS
#   (30), DRILL_HANDOVER_TIMEOUT (300), DRILL_RECOVER_TIMEOUT (300), DRILL_STACK_TIMEOUT (300),
#   DRILL_REBOOT_TIMEOUT (900), DRILL_SSH_TIMEOUT (60), DRILL_SETTLE_SECONDS (3),
#   DRILL_READER_STALL_SECONDS (20: a drill FAILs "reader stalled" when two reads start more than the proxy
#   hold + this apart, or the last read started more than this before the drill's end); cadence:
#   DRILL_READ_INTERVAL (0.5), DRILL_WRITE_INTERVAL (2), DRILL_SAMPLE_INTERVAL (2).
#   DRILL_PROD_ENV_FILE       another file naming a docker1 REMOTE_HOST; it adds to the repo's remote.env,
#                             which is always read when it exists
#
# On any exit (Ctrl-C included) the runner stops its loops, unpauses a container it paused, says so
# loudly if a hold it set may still be set (with the command that clears it), and writes summary.md.
#
# Exit codes: 0 every drill PASS; 1 a drill FAILed (or the run was interrupted); 2 a precondition was
# not met, a refusal (--writes against docker1, a disruptive drill without --disruptive), or a usage
# error.
set -euo pipefail

PROG="bluegreen-drill"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ALL_DRILLS=(release rollback kill pause dbrestart hold stackrestart reboot-prepare reboot-verify)
DISRUPTIVE_DRILLS=(kill pause dbrestart stackrestart)
SCRATCH_PAGE="BlueGreenDrillScratch"
SLOTS=(blue green)
BUILTIN_PROD_HOSTS=(docker1 wiki.wikantik.com)

# The lease row (migration V101). SQL_SET_HOLD is bin/bluegreen.sh's statement, verbatim.
SQL_SET_HOLD="UPDATE ha_lease SET hold = true WHERE name = 'active' RETURNING hold"
SQL_DRILL_LEASE="SELECT coalesce(holder, ''), epoch, released, hold, coalesce(holder_version, ''), expires, coalesce(last_unplanned_takeover::text, ''), coalesce(round(extract(epoch FROM now() - last_unplanned_takeover))::text, ''), CASE WHEN released OR holder IS NULL THEN '' ELSE round(extract(epoch FROM expires - renewed))::text END FROM ha_lease WHERE name = 'active'"

print_help() { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; }
usage_err()  { echo "${PROG}: $*" >&2; echo "${PROG}: see bin/bluegreen-drill.sh --help" >&2; exit 2; }
refuse()     { echo "${PROG}: refusing: $*" >&2; exit 2; }

# ---------- arguments ----------

WRITES=0
DISRUPTIVE=0
IMAGE=""
OUT_DIR=""
DRILLS=()
while (( $# )); do
    case "$1" in
        -h|--help) print_help; exit 0 ;;
        --writes) WRITES=1; shift ;;
        --disruptive) DISRUPTIVE=1; shift ;;
        --image) (( $# >= 2 )) || usage_err "--image needs an image."; IMAGE="$2"; shift 2 ;;
        --image=*) IMAGE="${1#*=}"; shift ;;
        --out) (( $# >= 2 )) || usage_err "--out needs a folder."; OUT_DIR="$2"; shift 2 ;;
        --out=*) OUT_DIR="${1#*=}"; shift ;;
        -*) usage_err "unknown option: $1" ;;
        *)
            ok=0
            for d in "${ALL_DRILLS[@]}"; do if [[ "$1" == "${d}" ]]; then ok=1; fi; done
            (( ok )) || usage_err "unknown drill: $1 (one of: ${ALL_DRILLS[*]})"
            DRILLS+=("$1"); shift ;;
    esac
done
(( ${#DRILLS[@]} )) || usage_err "no drill given (one or more of: ${ALL_DRILLS[*]})."
if [[ -n "${OUT_DIR}" && "${OUT_DIR}" != /* ]]; then OUT_DIR="${PWD}/${OUT_DIR}"; fi
: "${OUT_DIR:=${XDG_STATE_HOME:-${HOME}/.local/state}/wikantik-bluegreen-drill}"

wants() { local d; for d in "${DRILLS[@]}"; do if [[ "${d}" == "$1" ]]; then return 0; fi; done; return 1; }
if (( ! DISRUPTIVE )); then
    for d in "${DISRUPTIVE_DRILLS[@]}"; do
        if wants "${d}"; then refuse "${d} is a disruptive drill; it runs only with --disruptive."; fi
    done
fi
if wants release; then
    [[ -n "${IMAGE}" ]] || refuse "the release drill needs --image IMAGE (a second lease-capable image on the host)."
fi
if [[ -n "${IMAGE}" && ! "${IMAGE}" =~ ^[A-Za-z0-9][A-Za-z0-9._/:@-]*$ ]]; then usage_err "--image '${IMAGE}' is not an image reference."; fi

# ---------- settings ----------

int_setting() {  # int_setting NAME DEFAULT — an integer from the environment, else the default
    local v="${!1:-$2}"
    [[ "${v}" =~ ^[0-9]+$ ]] || usage_err "$1 '${v}' is not a whole number of seconds."
    printf '%s' "${v}"
}
ms_setting() {  # ms_setting NAME DEFAULT — seconds (fractions allowed) as milliseconds
    local v="${!1:-$2}" whole frac
    [[ "${v}" =~ ^([0-9]+)(\.([0-9]{1,3}))?$ ]] || usage_err "$1 '${v}' is not a number of seconds."
    whole="${BASH_REMATCH[1]}"; frac="${BASH_REMATCH[3]}000"
    printf '%s' "$(( 10#${whole} * 1000 + 10#${frac:0:3} ))"
}
TAKEOVER_SLACK="$(int_setting DRILL_TAKEOVER_SLACK 10)"
WRITE_PAUSE_MAX="$(int_setting DRILL_WRITE_PAUSE_MAX 12)"
DB_RECOVER="$(int_setting DRILL_DB_RECOVER_SECONDS 30)"
HANDOVER_TIMEOUT="$(int_setting DRILL_HANDOVER_TIMEOUT 300)"
RECOVER_TIMEOUT="$(int_setting DRILL_RECOVER_TIMEOUT 300)"
STACK_TIMEOUT="$(int_setting DRILL_STACK_TIMEOUT 300)"
REBOOT_TIMEOUT="$(int_setting DRILL_REBOOT_TIMEOUT 900)"
SSH_TIMEOUT="$(int_setting DRILL_SSH_TIMEOUT 60)"
SETTLE="$(int_setting DRILL_SETTLE_SECONDS 3)"
READER_STALL="$(int_setting DRILL_READER_STALL_SECONDS 20)"
READ_IV_MS="$(ms_setting DRILL_READ_INTERVAL 0.5)"
WRITE_IV_MS="$(ms_setting DRILL_WRITE_INTERVAL 2)"
SAMPLE_IV_MS="$(ms_setting DRILL_SAMPLE_INTERVAL 2)"
READ_PATH="${DRILL_READ_PATH:-/api/pages/Main}"
[[ "${READ_PATH}" == /* ]] || usage_err "DRILL_READ_PATH must start with /."
for v in DRILL_LEASE_SECONDS DRILL_RENEW_SECONDS DRILL_POLL_SECONDS DRILL_HOLD_MINUTES DRILL_PROXY_HOLD_SECONDS; do
    if [[ -n "${!v:-}" ]]; then int_setting "${v}" 0 >/dev/null; fi
done

# ---------- the host env file ----------

cd "${REPO_ROOT}"
ENV_FILE="${REMOTE_ENV_FILE:-remote.env}"
[[ -f "${ENV_FILE}" ]] || refuse "the host env file ${ENV_FILE} does not exist (set REMOTE_ENV_FILE; see remote.env.example)."
# Sourced in a subshell (as remote.sh sources it, cwd-relative) and only the keys the runner needs are
# taken, so nothing else in the file reaches this script's variables.
env_src="${ENV_FILE}"
case "${env_src}" in /*|*/*) ;; *) env_src="./${env_src}" ;; esac
mapfile -d '' -t ENV_VALS < <(
    set -a
    # shellcheck source=/dev/null
    . "${env_src}" >/dev/null 2>&1
    printf '%s\0' "${REMOTE_HOST:-}" "${REMOTE_USER:-}" "${REMOTE_REPO_DIR:-}" "${SSH_KEY:-}" \
        "${SSH_CONTROL_DIR:-}" "${HEALTH_URL:-}"
)
(( ${#ENV_VALS[@]} == 6 )) || refuse "could not read ${ENV_FILE}."
R_HOST="${ENV_VALS[0]}"; R_USER="${ENV_VALS[1]}"; R_REPO="${ENV_VALS[2]}"
R_SSH_KEY="${ENV_VALS[3]}"; R_CM_DIR="${ENV_VALS[4]:-${HOME}/.ssh/cm}"; R_HEALTH_URL="${ENV_VALS[5]}"
[[ -n "${R_HOST}" ]] || refuse "${ENV_FILE} does not set REMOTE_HOST."
[[ -n "${R_USER}" ]] || refuse "${ENV_FILE} does not set REMOTE_USER."
[[ -n "${R_REPO}" ]] || refuse "${ENV_FILE} does not set REMOTE_REPO_DIR."
[[ "${R_HOST}" =~ ^[A-Za-z0-9._:-]+$ ]] || refuse "REMOTE_HOST '${R_HOST}' is not a host name or address."
[[ "${R_USER}" =~ ^[A-Za-z0-9._-]+$ ]] || refuse "REMOTE_USER '${R_USER}' is not a user name."
HOST_TAG="${R_HOST//[^A-Za-z0-9._-]/_}"
if [[ -n "${DRILL_BASE_URL:-}" ]]; then BASE_URL="${DRILL_BASE_URL%/}"
elif [[ -n "${R_HEALTH_URL}" ]]; then BASE_URL="${R_HEALTH_URL%/api/health}"; BASE_URL="${BASE_URL%/}"
else BASE_URL="http://${R_HOST}:8080"
fi
[[ "${BASE_URL}" =~ ^https?://[^/]+ ]] || refuse "the base URL '${BASE_URL}' is not an http(s) URL."
BASE_HOST="${BASE_URL#*://}"; BASE_HOST="${BASE_HOST%%/*}"; BASE_HOST="${BASE_HOST##*@}"
if [[ "${BASE_HOST}" == \[*\]* ]]; then BASE_HOST="${BASE_HOST#[}"; BASE_HOST="${BASE_HOST%%]*}"; else BASE_HOST="${BASE_HOST%%:*}"; fi

SSH_OPTS=(-o ControlMaster=auto -o "ControlPath=${R_CM_DIR}/%C" -o ControlPersist=10m
          -o StrictHostKeyChecking=accept-new -o BatchMode=yes -o ConnectTimeout=10
          -o ServerAliveInterval=5 -o ServerAliveCountMax=3)
if [[ -n "${R_SSH_KEY}" ]]; then SSH_OPTS+=(-i "${R_SSH_KEY}"); fi
SSH_DEST="${R_USER}@${R_HOST}"

# ---------- the docker1 guard (for --writes) ----------
# The pattern of bin/dr-restore.sh's prod-host guard, widened: the target names are REMOTE_HOST, what
# ssh makes of it (an alias's HostName) and the base URL's host; docker1's are the REMOTE_HOST of the
# repo's remote.env and the built-in names. Refused when a name matches (a dotless name matches the
# first label of a dotted one), when an address is shared, or when the target resolves to nothing.

lc() { printf '%s' "${1,,}"; }
is_ip() { [[ "$1" =~ ^[0-9]+(\.[0-9]+){3}$ || "$1" == *:* ]]; }
names_match() {
    local a b
    a="$(lc "${1%.}")"; b="$(lc "${2%.}")"
    [[ -n "${a}" && -n "${b}" ]] || return 1
    [[ "${a}" == "${b}" ]] && return 0
    if is_ip "${a}" || is_ip "${b}"; then return 1; fi
    if [[ "${a}" != *.* && "${b}" == "${a}".* ]]; then return 0; fi
    if [[ "${b}" != *.* && "${a}" == "${b}".* ]]; then return 0; fi
    return 1
}
addrs_of() {  # addrs_of NAME — its addresses, one per line, as the resolver writes them (a literal too:
    # 192.168.007.010 or ::ffff:a.b.c.d come back normalised); an address the resolver refuses answers itself
    local out
    out="$(getent ahosts "$1" 2>/dev/null | awk '{print $1}' | sort -u || true)"
    if [[ -z "${out}" ]] && is_ip "$1"; then out="$1"; fi
    if [[ -n "${out}" ]]; then printf '%s\n' "${out}"; fi
}
ssh_hostname_of() { ssh -G "$1" 2>/dev/null | awk '$1 == "hostname" {print $2; exit}' || true; }

# prod_env_files — the files naming docker1: the repo's remote.env always (when it exists), and
# DRILL_PROD_ENV_FILE as well when set (it only adds names, never replaces the repo's).
prod_env_files() {
    if [[ -f "${REPO_ROOT}/remote.env" ]]; then printf '%s\n' "${REPO_ROOT}/remote.env"; fi
    if [[ -n "${DRILL_PROD_ENV_FILE:-}" && -f "${DRILL_PROD_ENV_FILE}" ]]; then printf '%s\n' "${DRILL_PROD_ENV_FILE}"; fi
}
prod_names() {
    local f h
    # Only the REMOTE_HOST line is read (as bin/dr-restore.sh does); nothing else of docker1's file.
    while IFS= read -r f; do
        h="$(grep -E '^[[:space:]]*(export[[:space:]]+)?REMOTE_HOST=' "${f}" | tail -1 | cut -d= -f2- | tr -d "[:space:]\"'" || true)"
        if [[ -n "${h}" ]]; then printf '%s\n' "${h}"; fi
    done < <(prod_env_files)
    printf '%s\n' "${BUILTIN_PROD_HOSTS[@]}"
}

writes_guard() {
    local t p alias_h target_names=() prods=() t_addrs="" p_addrs="" a
    target_names=("${R_HOST}" "${BASE_HOST}")
    alias_h="$(ssh_hostname_of "${R_HOST}")"
    if [[ -n "${alias_h}" ]]; then target_names+=("${alias_h}"); fi
    mapfile -t prods < <(prod_names)
    for t in "${target_names[@]}"; do
        for p in "${prods[@]}"; do
            if names_match "${t}" "${p}"; then
                refuse "--writes against ${t}, which is docker1 (${p}): the writer saves pages; it never runs against production."
            fi
        done
    done
    while IFS= read -r p; do
        if [[ "$(realpath "${ENV_FILE}")" == "$(realpath "${p}")" ]]; then refuse "--writes with ${ENV_FILE}, docker1's env file."; fi
    done < <(prod_env_files)
    for t in "${R_HOST}" "${alias_h}"; do
        if [[ -n "${t}" ]]; then t_addrs+="$(addrs_of "${t}")"$'\n'; fi
    done
    [[ -n "${t_addrs//[[:space:]]/}" ]] \
        || refuse "--writes: cannot resolve ${R_HOST} to an address, so it cannot be shown not to be docker1."
    t_addrs+="$(addrs_of "${BASE_HOST}")"$'\n'
    for p in "${prods[@]}"; do p_addrs+="$(addrs_of "${p}")"$'\n'; done
    while IFS= read -r a; do
        if [[ -n "${a}" ]] && grep -qxF -- "${a}" <<<"${p_addrs}"; then
            refuse "--writes against ${R_HOST} (base URL host ${BASE_HOST}): address ${a} is docker1's."
        fi
    done <<<"${t_addrs}"
    [[ -n "${DRILL_USER:-}" ]] || refuse "--writes needs the drill account: set DRILL_USER (and DRILL_PASSWORD_FILE)."
    [[ "${DRILL_USER}" =~ ^[A-Za-z0-9._@-]+$ ]] || refuse "DRILL_USER '${DRILL_USER}' is not a login name."
    [[ -n "${DRILL_PASSWORD_FILE:-}" && -r "${DRILL_PASSWORD_FILE}" && -s "${DRILL_PASSWORD_FILE}" ]] \
        || refuse "--writes needs DRILL_PASSWORD_FILE: a readable file whose first line is the drill account's password."
}
if (( WRITES )); then writes_guard; fi

# ---------- output and timing ----------

RUN_DIR=""
T0_MS=$(( ${EPOCHREALTIME/[.,]/} / 1000 ))
stamp() { NOW_MS=$(( ${EPOCHREALTIME/[.,]/} / 1000 )); }
secs()  { local ms="$1"; if (( ms < 0 )); then ms=0; fi; printf '%d.%d' $(( ms / 1000 )) $(( ms % 1000 / 100 )); }
say() {
    local line
    stamp
    printf -v line '[%7ss] %s' "$(secs $(( NOW_MS - T0_MS )))" "$*"
    printf '%s\n' "${line}"
    if [[ -n "${RUN_DIR}" ]]; then printf '%s\n' "${line}" >> "${RUN_DIR}/run.log"; fi
}
sleep_rest() {  # sleep_rest START_MS INTERVAL_MS — sleep what is left of the interval
    local left
    stamp
    left=$(( $1 + $2 - NOW_MS ))
    if (( left > 0 )); then sleep "$(printf '%d.%03d' $(( left / 1000 )) $(( left % 1000 )))"; fi
}
errlog() { if [[ -n "${RUN_DIR}" ]]; then printf '%s\n' "${RUN_DIR}/remote-stderr.log"; else printf '/dev/stderr\n'; fi; }

# ---------- the host, over ssh ----------
# Each remote script is a function body run as `main </dev/null` by `bash -s` on the host: bash reads
# the whole function before running it, so no command in it can eat the rest of the script from stdin.
# Values reach it as %q-quoted assignments, never through the remote login shell.

# shellcheck disable=SC2016  # every $ below is the host's
R_PRELUDE='
dc() { docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml "$@"; }
psql_db() { dc exec -T db sh -c '"'"'exec psql -X -q -v ON_ERROR_STOP=1 -At -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"'"'"' psql "$1" </dev/null; }
slot_cid() { local o; o="$(dc ps -a -q "$1" 2>/dev/null)" || return 1; echo "$o" | head -1; }
running_cid() { dc ps -q "$1" 2>/dev/null | head -1; }
full_id() { case "$1" in ""|*[!0-9a-f]*) return 1 ;; esac; [ "${#1}" -eq 64 ]; }
project_name() {
    local c p
    c="$(slot_cid db)"; [ -n "$c" ] || return 1
    p="$(docker inspect -f '"'"'{{index .Config.Labels "com.docker.compose.project"}}'"'"' "$c" 2>/dev/null)" || return 1
    [ -n "$p" ] && [ "$p" != "<no value>" ] || return 1
    printf "%s\n" "$p"
}'

# shellcheck disable=SC2016
R_SAMPLE='
echo "now=$(date +%s)"
t=single
if [ -f .topology ] && [ "$(tr -d "[:space:]" < .topology)" = bluegreen ]; then t=bluegreen; fi
echo "topology=$t"
err=0
for s in blue green; do
    # docker that cannot answer makes the whole sample unreadable (no end=1), never "absent"
    if ! cid="$(slot_cid "wikantik-$s")"; then echo "$s.state=unknown"; err=1; continue; fi
    echo "$s.cid=$cid"
    if [ -z "$cid" ]; then echo "$s.state=absent"; continue; fi
    if ! info="$(docker inspect -f "{{.State.Status}}|{{.State.Pid}}|{{.RestartCount}}|{{.Image}}|{{.State.StartedAt}}" "$cid" 2>/dev/null)"; then
        echo "$s.state=unknown"; err=1; continue
    fi
    IFS="|" read -r st pid rc img started <<<"$info"
    echo "$s.state=$st"; echo "$s.pid=$pid"; echo "$s.restarts=$rc"; echo "$s.image=$img"; echo "$s.started=$started"
    v="$(docker image inspect -f "{{index .Config.Labels \"org.opencontainers.image.version\"}}" "$img" 2>/dev/null)" || v=""
    if [ "$v" = "<no value>" ]; then v=""; fi
    echo "$s.version=$v"
    if [ "$st" != running ]; then continue; fi
    h="$(docker exec "$cid" curl -s -o /dev/null -m 3 -w "%{http_code}" http://localhost:8080/api/health 2>/dev/null)" || true
    r="$(docker exec "$cid" curl -s -m 3 -w "\n%{http_code}" http://localhost:8080/api/health/ready 2>/dev/null)" || true
    code="${r##*$'"'"'\n'"'"'}"
    case "$h" in [0-9][0-9][0-9]) ;; *) h=000 ;; esac
    case "$code" in [0-9][0-9][0-9]) ;; *) code=000 ;; esac
    role=""
    if [[ "$r" =~ \"role\"[[:space:]]*:[[:space:]]*\"([a-z]+)\" ]]; then role="${BASH_REMATCH[1]}"; fi
    echo "$s.health=$h"; echo "$s.ready=$code"; echo "$s.role=$role"
    m="$(docker exec "$cid" curl -s -m 3 http://localhost:8080/metrics 2>/dev/null | grep "^wikantik_ha_" | tr "\n" ";")" || true
    echo "$s.metrics=$m"
done
if l="$(psql_db "$SQL_DRILL_LEASE" 2>/dev/null)"; then echo "lease=${l%%$'"'"'\n'"'"'*}"; else echo "lease="; fi
if [ "$err" = 0 ]; then echo "end=1"; fi'

# shellcheck disable=SC2016
R_PARAMS='
for s in wikantik-blue wikantik-green; do
    cid="$(running_cid "$s")"
    if [ -z "$cid" ]; then continue; fi
    opts="$(docker inspect -f "{{range .Config.Env}}{{println .}}{{end}}" "$cid" 2>/dev/null | sed -n "s/^JAVA_OPTS=//p" | head -1)"
    read -r -a words <<<"$opts"
    for o in "${words[@]}"; do
        case "$o" in
            -Dwikantik.ha.*=*)
                k="${o%%=*}"; v="${o#*=}"
                case "$v" in ""|*[!0-9]*) ;; *) echo "opt.${k#-Dwikantik.ha.}=$v" ;; esac ;;
        esac
    done
    break
done
echo "proxy_try=$(sed -n "s/^[[:space:]]*lb_try_duration[[:space:]][[:space:]]*\([^[:space:]]*\).*/\1/p" docker/proxy/Caddyfile 2>/dev/null | head -1)"
echo "hostname=$(hostname 2>/dev/null)"
echo "end=1"'

# shellcheck disable=SC2016
R_KILL='
cid="$(running_cid "$SLOT")"
full_id "$cid" || { echo "kill: $SLOT has no running container with a full id (got \"$cid\")" >&2; exit 4; }
rp="$(docker inspect -f "{{.State.Running}} {{.State.Pid}}" "$cid" 2>/dev/null)" || exit 4
pid="${rp#* }"
case "$rp" in "true "*) ;; *) echo "kill: $SLOT is not running ($rp)" >&2; exit 4 ;; esac
case "$pid" in ""|*[!0-9]*|0|1) echo "kill: no usable pid for $SLOT ($pid)" >&2; exit 4 ;; esac
pc="$(running_cid proxy)"
img="$(docker inspect -f "{{.Image}}" "$pc" 2>/dev/null)" || img=""
[ -n "$img" ] || { echo "kill: no proxy image to run the kill with" >&2; exit 4; }
echo "cid=$cid"; echo "pid=$pid"; echo "now=$(date +%s)"
# The pid is checked in the killing container to still belong to the slot (its cgroup names the id).
docker run --rm --pid=host --network none --entrypoint sh "$img" \
    -c '"'"'case "$1" in *[!0-9a-f]*|"") exit 4 ;; esac; [ "${#1}" -eq 64 ] || exit 4
        case "$2" in *[!0-9]*|""|0|1) exit 4 ;; esac
        grep -qF "$1" "/proc/$2/cgroup" || exit 3; kill -9 "$2"'"'"' sh "$cid" "$pid" >/dev/null 2>&1'

# shellcheck disable=SC2016
R_PAUSE='
cid="$(running_cid "$SLOT")"
full_id "$cid" || { echo "pause: $SLOT has no running container with a full id" >&2; exit 4; }
echo "cid=$cid"; echo "now=$(date +%s)"
docker pause "$cid" >/dev/null'

# Unpause by slot: whatever the pause call said (or never said), the slot's container is looked up and
# unpaused when Docker reports it paused.
# shellcheck disable=SC2016
R_UNPAUSE_SLOT='
cid="$(slot_cid "$SLOT")" || { echo "cannot list $SLOT" >&2; exit 1; }
if [ -z "$cid" ]; then echo "result=absent"; exit 0; fi
p="$(docker inspect -f "{{.State.Paused}}" "$cid" 2>/dev/null)" || { echo "cannot inspect $cid" >&2; exit 1; }
if [ "$p" = true ]; then docker unpause "$cid" >/dev/null || exit 1; echo "result=unpaused cid=$cid"; else echo "result=not-paused cid=$cid"; fi'

# The die events of SLOT's container, live, for DUR seconds at most (the remote side is bounded on its own:
# killing the local ssh need not reach a `docker events` that has nothing to write). Started before the
# pause: the daemon's event history is short, and a busy host rolls a die out of it within seconds.
# shellcheck disable=SC2016
R_DIE_STREAM='
cid="$(running_cid "$SLOT")"; full_id "$cid" || { echo "no running container for $SLOT" >&2; exit 4; }
echo "cid=$cid"
exec timeout "$DUR" docker events --filter event=die --filter "container=$cid" --format "die {{.Actor.Attributes.exitCode}}"'
# The fallback: the same events from the daemon's history, after the fact.
# shellcheck disable=SC2016
R_EVENTS='docker events --since "$SINCE" --until "$(date +%s)" --filter "container=$CID" --filter event=die --format "{{.Actor.Attributes.exitCode}}"'

# shellcheck disable=SC2016
R_IMAGE='docker image inspect -f "{{.Id}}|{{index .Config.Labels \"org.opencontainers.image.version\"}}" "$IMAGE"'

# shellcheck disable=SC2016
R_BLUEGREEN='if [ -n "$BG_ARG" ]; then exec bin/bluegreen.sh "$BG_CMD" "$BG_ARG"; else exec bin/bluegreen.sh "$BG_CMD"; fi'

# shellcheck disable=SC2016
R_SET_HOLD='out="$(psql_db "$SQL_SET_HOLD")" || exit 1; [ "${out%%$'"'"'\n'"'"'*}" = t ]'

# shellcheck disable=SC2016
R_LEASE='psql_db "$SQL_DRILL_LEASE"'

R_DB_RESTART='dc restart db'

# One docker call for the project's running containers: the CLI stops and kills them in parallel (a host
# shutdown as Docker sees it; a container already exited is left alone, so docker kill has nothing to refuse).
# VERB=start starts exactly the ids the stop/kill named (IDS), one after the other, waiting for none to boot.
# shellcheck disable=SC2016
R_ALL='
p="$(project_name)" || { echo "no compose project found (no db container?)" >&2; exit 4; }
if [ "$VERB" = start ]; then cids="$IDS"; else cids="$(docker ps -q --no-trunc --filter "label=com.docker.compose.project=$p" | tr "\n" " ")"; fi
[ -n "${cids// /}" ] || { echo "no running container in project $p" >&2; exit 4; }
rc=0
docker "$VERB" $cids >/dev/null 2>&1 || rc=$?
echo "ids=$cids"
echo "project=$p containers=$(echo $cids | wc -w) rc=$rc"'

# Of the cycle's containers (IDS), start again any that exited or never started.
# shellcheck disable=SC2016
R_START_EXITED='
for c in $IDS; do
    st="$(docker inspect -f "{{.State.Status}}" "$c" 2>/dev/null)" || continue
    case "$st" in
        exited|created) if docker start "$c" >/dev/null 2>&1; then echo "started ${c:0:12} (was $st)"; else echo "start failed ${c:0:12}"; fi ;;
    esac
done'

# shellcheck disable=SC2016
R_BOOT='echo "boot=$(date -d "$(uptime -s)" +%s)"; echo "now=$(date +%s)"'

remote_script() {  # remote_script BODY [NAME=VALUE…]
    local body="$1" kv
    shift
    printf 'set -u\n'
    printf 'REPO=%q\nSQL_DRILL_LEASE=%q\nSQL_SET_HOLD=%q\n' "${R_REPO}" "${SQL_DRILL_LEASE}" "${SQL_SET_HOLD}"
    for kv in "$@"; do printf '%s=%q\n' "${kv%%=*}" "${kv#*=}"; done
    printf '%s\n' "${R_PRELUDE}"
    # shellcheck disable=SC2016
    printf 'main() {\ncd "$REPO" 2>/dev/null || { echo "cannot enter $REPO" >&2; exit 97; }\n%s\n}\nmain </dev/null\n' "${body}"
}
rsh() {  # rsh TIMEOUT BODY [NAME=VALUE…] — run BODY on the host; its stdout is ours, its stderr the run's log
    local t="$1" script
    shift
    script="$(remote_script "$@")"
    timeout -k 10 "${t}" ssh "${SSH_OPTS[@]}" "${SSH_DEST}" bash -s <<<"${script}" 2>>"$(errlog)"
}

# ---------- sampling ----------

declare -A S=()
S_OK=0; S_MS=0; ACTIVE=""; STANDBY=""; NREADY=0; SLOTS_DESC=""
L_OK=0; L_HOLDER=""; L_EPOCH=""; L_RELEASED=""; L_HOLD=""; L_VERSION=""; L_EXPIRES=""; L_LUT=""; L_LUT_AGE=""; L_PERIOD=""
SAMPLES_LOG=""; METRICS_LOG=""; SAMPLE_SRC="fg"
TWO_WRITERS=0

sk() { printf '%s' "${1#wikantik-}"; }
other_slot() { if [[ "$1" == wikantik-blue ]]; then printf 'wikantik-green'; else printf 'wikantik-blue'; fi; }

sample_host() {  # one ssh call; sets S[…], S_OK, ACTIVE, STANDBY, NREADY, SLOTS_DESC and L_*
    local out="" rc=0 line s h r role
    S=()
    out="$(rsh "${SSH_TIMEOUT}" "${R_SAMPLE}")" || rc=$?
    stamp; S_MS="${NOW_MS}"
    while IFS= read -r line; do
        if [[ "${line}" == *=* ]]; then S["${line%%=*}"]="${line#*=}"; fi
    done <<<"${out}"
    S_OK=0
    if (( rc == 0 )) && [[ "${S[end]:-}" == 1 ]]; then S_OK=1; fi
    ACTIVE=""; STANDBY=""; NREADY=0; SLOTS_DESC=""
    for s in "${SLOTS[@]}"; do
        h="${S[${s}.health]:-000}"; r="${S[${s}.ready]:-000}"; role="${S[${s}.role]:-}"
        SLOTS_DESC+="wikantik-${s}=${S[${s}.state]:-?}/h${h}/r${r}${role:+/${role}} "
        if (( ! S_OK )); then continue; fi
        if [[ "${r}" == 200 ]]; then ACTIVE="wikantik-${s}"; NREADY=$(( NREADY + 1 )); fi
        if [[ "${h}" == 200 && "${r}" == 503 && "${role}" == standby ]]; then STANDBY="wikantik-${s}"; fi
    done
    if (( ! S_OK )); then SLOTS_DESC="(host state unreadable: ssh exit ${rc})"; fi
    L_OK=0; L_HOLDER=""; L_EPOCH=""; L_RELEASED=""; L_HOLD=""; L_VERSION=""; L_EXPIRES=""; L_LUT=""; L_LUT_AGE=""; L_PERIOD=""
    if (( S_OK )) && [[ "${S[lease]:-}" == *'|'*'|'*'|'*'|'*'|'*'|'*'|'*'|'* ]]; then
        IFS='|' read -r L_HOLDER L_EPOCH L_RELEASED L_HOLD L_VERSION L_EXPIRES L_LUT L_LUT_AGE L_PERIOD <<<"${S[lease]}"
        : "${L_RELEASED}" "${L_EXPIRES}"   # read for the evidence line; no check uses them
        L_OK=1
    fi
    if (( NREADY > 1 )); then TWO_WRITERS=1; fi
    if [[ -n "${SAMPLES_LOG}" ]]; then
        printf '%s src=%s ok=%s topo=%s nready=%s active=%s standby=%s %s| lease=%s\n' "${S_MS}" "${SAMPLE_SRC}" "${S_OK}" \
            "${S[topology]:-?}" "${NREADY}" "${ACTIVE:--}" "${STANDBY:--}" "$(slot_details)" "${S[lease]:-}" >> "${SAMPLES_LOG}"
    fi
    if [[ -n "${METRICS_LOG}" ]] && (( S_OK )); then
        for s in "${SLOTS[@]}"; do
            if [[ -n "${S[${s}.metrics]:-}" ]]; then printf '%s wikantik-%s %s\n' "${S_MS}" "${s}" "${S[${s}.metrics]}" >> "${METRICS_LOG}"; fi
        done
    fi
    return 0
}
slot_details() {
    local s out=""
    for s in "${SLOTS[@]}"; do
        out+="${s}=${S[${s}.state]:-?}/h${S[${s}.health]:-000}/r${S[${s}.ready]:-000}/${S[${s}.role]:--}/pid${S[${s}.pid]:--}/restarts${S[${s}.restarts]:--}/${S[${s}.version]:--} "
    done
    printf '%s' "${out}"
}

# roles WANT_ACTIVE WANT_STANDBY — after sample_host: exactly one active and it is WANT_ACTIVE (or any),
# and the other a healthy standby (WANT_STANDBY, or "other"; "-" skips it).
roles() {
    (( S_OK && NREADY == 1 )) || return 1
    [[ "$1" == any || "${ACTIVE}" == "$1" ]] || return 1
    [[ "$2" == - ]] && return 0
    [[ -n "${STANDBY}" && "${STANDBY}" != "${ACTIVE}" ]] || return 1
    [[ "$2" == other || "${STANDBY}" == "$2" ]]
}
# steady — one active, the other a standby, the hold clear, the page served through the proxy
steady() { roles any other && (( L_OK )) && [[ "${L_HOLD}" == f ]] && [[ "$(http_code "${READ_PATH}")" == 200 ]]; }

# wait_until TIMEOUT CHECK… — sample until CHECK passes (0) or TIMEOUT seconds pass (1); sets WAIT_AT (the
# time of the sample that passed).
wait_until() {
    local timeout_ms=$(( $1 * 1000 )) start
    shift
    stamp; start="${NOW_MS}"
    while true; do
        sample_host
        if "$@"; then WAIT_AT="${S_MS}"; return 0; fi
        stamp
        if (( NOW_MS - start >= timeout_ms )); then return 1; fi
        sleep_rest "${S_MS}" 500
    done
}

http_code() {  # http_code PATH — one GET through the proxy
    local out
    out="$(curl -s -o /dev/null -m "$(( PROXY_HOLD + 15 ))" -w '%{http_code} %{time_total}' "${BASE_URL}$1" 2>/dev/null)" || true
    out="${out%% *}"
    if [[ "${out}" =~ ^[0-9]{3}$ ]]; then printf '%s' "${out}"; else printf '000'; fi
}

# ---------- the measurement loops ----------

LOOP_PIDS=()
LOOP_STOP=""
STREAM_PIDS=()   # live remote streams (docker events): killed, never waited for
CUR_DRILL=""

reader_loop() {  # reader_loop LOG — GET the page every READ interval; "start_ms code seconds"
    local log="$1" out code t
    trap '' HUP
    while [[ ! -f "${LOOP_STOP}" ]]; do
        stamp; local t0="${NOW_MS}"
        out="$(curl -s -o /dev/null -m "$(( PROXY_HOLD + 15 ))" -w '%{http_code} %{time_total}' "${BASE_URL}${READ_PATH}" 2>/dev/null)" || true
        code="${out%% *}"; t="${out#* }"
        if [[ ! "${code}" =~ ^[0-9]{3}$ ]]; then code=000; fi
        if [[ ! "${t}" =~ ^[0-9]+(\.[0-9]+)?$ ]]; then t=0; fi
        printf '%s %s %s\n' "${t0}" "${code}" "${t}" >> "${log}"
        sleep_rest "${t0}" "${READ_IV_MS}"
    done
}

json_text() { local v="$1"; v="${v//\\/\\\\}"; v="${v//\"/\\\"}"; printf '%s' "${v//$'\n'/\\n}"; }
curl_cfg()  { local v="$1"; v="${v//\\/\\\\}"; printf '%s' "${v//\"/\\\"}"; }

# A cookie jar in COOKIE_DIR (mktemp -d, outside the evidence, removed on exit). It normally stays empty: a
# Basic-authenticated request without a session cookie gets no session, so every write logs in afresh (one
# login.ok audit row per write). Should the server refuse a write that does carry a session (401), that write
# is sent again without it and the writer goes on without the jar (marker no-session).
COOKIE_DIR=""
write_once() {  # write_once BODY PW USE_JAR — one PUT; prints "code seconds"
    local jar=()
    if (( $3 )); then jar=(-b "${COOKIE_DIR}/cookies" -c "${COOKIE_DIR}/cookies"); fi
    printf 'user = "%s:%s"\n' "$(curl_cfg "${DRILL_USER}")" "$(curl_cfg "$2")" \
        | curl -s -o /dev/null -m "$(( PROXY_HOLD + 15 ))" -w '%{http_code} %{time_total}' -K - "${jar[@]}" -X PUT \
            -H 'Content-Type: application/json' --data-binary "@$1" "${BASE_URL}/api/pages/${SCRATCH_PAGE}" 2>/dev/null || true
}
writer_loop() {  # writer_loop LOG — save the scratch page every WRITE interval as the drill account
    local log="$1" body="${RUN_DIR}/.write-body.json" n=0 out code t pw="" use_jar=1
    trap '' HUP
    IFS= read -r pw < "${DRILL_PASSWORD_FILE}" || true
    pw="${pw%$'\r'}"
    if [[ -f "${COOKIE_DIR}/no-session" ]]; then use_jar=0; fi
    while [[ ! -f "${LOOP_STOP}" ]]; do
        n=$(( n + 1 ))
        stamp; local t0="${NOW_MS}"
        printf '{"content":"%s","changeNote":"blue/green drill %s write %d"}' \
            "$(json_text "Blue/green drill scratch page, saved by bin/bluegreen-drill.sh.

Drill ${CUR_DRILL}, write ${n} at $(date -u +%Y-%m-%dT%H:%M:%SZ).")" "${CUR_DRILL}" "${n}" > "${body}"
        # The credential goes to curl on stdin (-K -), never on its command line.
        out="$(write_once "${body}" "${pw}" "${use_jar}")"
        if (( use_jar )) && [[ "${out%% *}" == 401 ]]; then
            use_jar=0; : > "${COOKIE_DIR}/no-session"; rm -f "${COOKIE_DIR}/cookies"
            out="$(write_once "${body}" "${pw}" 0)"
        fi
        code="${out%% *}"; t="${out#* }"
        if [[ ! "${code}" =~ ^[0-9]{3}$ ]]; then code=000; fi
        if [[ ! "${t}" =~ ^[0-9]+(\.[0-9]+)?$ ]]; then t=0; fi
        printf '%s %s %s\n' "${t0}" "${code}" "${t}" >> "${log}"
        sleep_rest "${t0}" "${WRITE_IV_MS}"
    done
}

sampler_loop() {
    trap '' HUP
    SAMPLE_SRC="bg"
    while [[ ! -f "${LOOP_STOP}" ]]; do
        stamp; local t0="${NOW_MS}"
        sample_host
        sleep_rest "${t0}" "${SAMPLE_IV_MS}"
    done
}

M_T0=0
measure_start() {  # measure_start DRILL — the reader, the writer (--writes) and the sampler
    local d="$1"
    CUR_DRILL="${d}"
    SAMPLES_LOG="${RUN_DIR}/samples-${d}.log"; METRICS_LOG="${RUN_DIR}/metrics-${d}.log"
    : > "${RUN_DIR}/reads-${d}.log"; : > "${SAMPLES_LOG}"; : > "${METRICS_LOG}"
    LOOP_STOP="${RUN_DIR}/.stop-${d}"; rm -f "${LOOP_STOP}"
    TWO_WRITERS=0
    stamp; M_T0="${NOW_MS}"
    reader_loop "${RUN_DIR}/reads-${d}.log" & LOOP_PIDS+=($!)
    if (( WRITES )); then
        : > "${RUN_DIR}/writes-${d}.log"
        writer_loop "${RUN_DIR}/writes-${d}.log" & LOOP_PIDS+=($!)
    fi
    sampler_loop & LOOP_PIDS+=($!)
    say "measuring: reads every ${READ_IV_MS} ms through ${BASE_URL}${READ_PATH}$( (( WRITES )) && printf ', writes every %s ms to %s' "${WRITE_IV_MS}" "${SCRATCH_PAGE}"), host samples every ${SAMPLE_IV_MS} ms"
}
# shellcheck disable=SC2317  # called from the EXIT trap
kill_tree() {  # kill_tree PID — PID and everything under it (a curl held by the proxy, an ssh)
    local c
    for c in $(pgrep -P "$1" 2>/dev/null); do kill_tree "${c}"; done
    kill -TERM "$1" 2>/dev/null || true
}
# stream_start LOG BODY [NAME=VALUE…] — BODY on the host in the background, its output to LOG
stream_start() {
    local log="$1"
    shift
    ( trap '' HUP; rsh "$(( STREAM_SECONDS + 30 ))" "$@" "DUR=${STREAM_SECONDS}" > "${log}" ) &
    STREAM_PIDS+=($!)
}
# shellcheck disable=SC2317  # called from the EXIT trap
streams_stop() {
    local p
    for p in "${STREAM_PIDS[@]}"; do kill_tree "${p}"; done
    for p in "${STREAM_PIDS[@]}"; do wait "${p}" 2>/dev/null || true; done
    STREAM_PIDS=()
}
# shellcheck disable=SC2317  # called from the EXIT trap
loops_kill() {  # on the way out: no waiting for a request the proxy may hold for a minute
    local p
    streams_stop
    for p in "${LOOP_PIDS[@]}"; do kill_tree "${p}"; done
    for p in "${LOOP_PIDS[@]}"; do wait "${p}" 2>/dev/null || true; done
    LOOP_PIDS=()
    if [[ -n "${LOOP_STOP}" ]]; then rm -f "${LOOP_STOP}"; fi
}
loops_stop() {
    local p
    if [[ -n "${LOOP_STOP}" ]]; then : > "${LOOP_STOP}"; fi
    for p in "${LOOP_PIDS[@]}"; do wait "${p}" 2>/dev/null || true; done
    LOOP_PIDS=()
    if [[ -n "${LOOP_STOP}" ]]; then rm -f "${LOOP_STOP}"; fi
}

# analyze_reads FILE — R_TOTAL R_FAILED R_MAX R_CODES R_LAST_FAIL R_OK_AFTER (ms; empty when none), R_GAP (the
# longest time between two reads starting, ms) and R_LAST_START (ms)
analyze_reads() {
    local out
    out="$(awk '
        { n++; c[$2]++; if ($3 + 0 > m) m = $3 + 0
          if (prev != "" && $1 - prev > gap) gap = $1 - prev
          prev = $1; if ($1 > ls) ls = $1
          if ($2 != 200) { f++; lf = $1; oka = "" } else if (lf != "" && oka == "") { oka = $1 } }
        END { codes = ""; for (k in c) codes = codes (codes == "" ? "" : " ") k ":" c[k]
              printf "%d|%d|%.2f|%s|%s|%s|%d|%d\n", n, f, m, codes, lf, oka, gap, ls }' "$1")"
    IFS='|' read -r R_TOTAL R_FAILED R_MAX R_CODES R_LAST_FAIL R_OK_AFTER R_GAP R_LAST_START <<<"${out}"
}
# analyze_writes FILE — W_TOTAL W_FAILED W_MAX W_PAUSE (seconds) W_UNRECOVERED (0/1). The write pause runs
# from the start of the first write that failed or took over a second to the end of the next one that
# succeeded.
analyze_writes() {
    local out
    out="$(awk '
        { n++; ok = ($2 ~ /^2/); lat = $3 + 0; end = $1 + lat * 1000; last = end
          if (lat > m) m = lat
          if (!ok) f++
          if ((!ok || lat > 1) && ps < 0) ps = $1
          if (ok && ps >= 0) { p = end - ps; if (p > mp) mp = p; ps = -1 } }
        BEGIN { ps = -1 }
        END { u = 0; if (ps >= 0) { u = 1; p = last - ps; if (p > mp) mp = p }
              printf "%d|%d|%.2f|%.1f|%d\n", n, f, m, mp / 1000, u }' "$1")"
    IFS='|' read -r W_TOTAL W_FAILED W_MAX W_PAUSE W_UNRECOVERED <<<"${out}"
}
# analyze_samples FROM_MS — SM_TOTAL SM_FAILED SM_MAXREADY over the samples from FROM_MS on
analyze_samples() {
    local out
    out="$(awk -v from="$1" '
        $1 >= from { n++; if ($3 != "ok=1") f++; split($5, a, "="); if (a[2] + 0 > mr) mr = a[2] + 0 }
        END { printf "%d|%d|%d\n", n, f, mr }' "${SAMPLES_LOG}")"
    IFS='|' read -r SM_TOTAL SM_FAILED SM_MAXREADY <<<"${out}"
}

D_ASSERT_READS=0; D_ASSERT_WRITES=0; D_STRICT_SAMPLES=0; D_STRICT_FROM=0
measure_stop() {  # measure_stop — stop the loops, record what they saw, apply the checks every drill shares
    local d="${CUR_DRILL}" stop_ms
    streams_stop
    sleep "${SETTLE}"
    stamp; stop_ms="${NOW_MS}"
    loops_stop
    analyze_reads "${RUN_DIR}/reads-${d}.log"
    detail "reads: ${R_TOTAL} through the proxy, ${R_FAILED} failed, longest ${R_MAX} s, status codes ${R_CODES:-none}"
    # A reader stuck in one request proves nothing about the drill: liveness is a check of its own.
    if (( R_TOTAL > 0 )); then
        if (( R_GAP > (PROXY_HOLD + READER_STALL) * 1000 )); then
            check_fail "reader stalled: $(secs "${R_GAP}") s between two reads (limit proxy hold ${PROXY_HOLD} + ${READER_STALL} s; reads-${d}.log)"
        elif (( stop_ms - R_LAST_START > READER_STALL * 1000 )); then
            check_fail "reader stalled: the last read started $(secs $(( stop_ms - R_LAST_START ))) s before the end of the drill (limit ${READER_STALL} s; reads-${d}.log)"
        fi
    fi
    if (( D_ASSERT_READS )) && (( R_FAILED > 0 )); then
        check_fail "${R_FAILED} of ${R_TOTAL} reads through the proxy failed (must be 0; reads-${d}.log)"
    fi
    if (( R_TOTAL == 0 )); then check_fail "the reader made no request (reads-${d}.log)"; fi
    if (( WRITES )); then
        analyze_writes "${RUN_DIR}/writes-${d}.log"
        detail "writes: ${W_TOTAL} saves of ${SCRATCH_PAGE}, ${W_FAILED} failed, longest ${W_MAX} s, write pause ${W_PAUSE} s$( (( W_UNRECOVERED )) && printf ' (still not writing at the end)')"
        if [[ -f "${COOKIE_DIR}/no-session" ]]; then
            detail "the server refused a write that carried the kept session (401): the writer went on without the session, with Basic credentials on each write"
        fi
        if (( D_ASSERT_WRITES )); then
            if (( W_TOTAL == 0 )); then check_fail "the writer made no request (writes-${d}.log)"; fi
            if (( W_UNRECOVERED )); then check_fail "writes had not recovered at the end of the drill (writes-${d}.log)"; fi
            if awk -v p="${W_PAUSE}" -v m="${WRITE_PAUSE_MAX}" 'BEGIN { exit !(p > m) }'; then
                check_fail "the write pause was ${W_PAUSE} s (must be <= ${WRITE_PAUSE_MAX} s; writes-${d}.log)"
            fi
        fi
    else
        detail "writes: not measured (no --writes)"
    fi
    analyze_samples "${M_T0}"
    detail "host samples: ${SM_TOTAL}, ${SM_FAILED} unreadable, most slots answering readiness 200 at once: ${SM_MAXREADY}"
    if (( TWO_WRITERS || SM_MAXREADY > 1 )); then
        check_fail "two slots answered readiness 200 at once (two writers; samples-${d}.log)"
    fi
    if (( D_STRICT_SAMPLES )); then
        analyze_samples "${D_STRICT_FROM}"
        if (( SM_FAILED > 0 )); then
            check_fail "${SM_FAILED} of ${SM_TOTAL} host samples since the action could not be read: two writers cannot be ruled out"
        fi
    fi
    SAMPLES_LOG=""; METRICS_LOG=""
}

# ---------- results ----------

D_NAMES=(); D_RESULTS=(); D_SECS=(); D_NOTES=(); D_DETAILS=()
FAILURES=()
DRILL=""; D_FAILS=(); D_LINES=(); D_T0=0; D_NOTE=""
INTERRUPTED=0
PAUSED_CID=""; PAUSED_SLOT=""
HOLD_SET=0

detail()     { D_LINES+=("- $*"); say "  $*"; }
check_fail() { D_FAILS+=("$*"); FAILURES+=("${DRILL}: $*"); say "FAIL ${DRILL}: $*"; }
record() {  # record RESULT NOTE
    stamp
    D_NAMES+=("${DRILL}"); D_RESULTS+=("$1"); D_SECS+=("$(secs $(( NOW_MS - D_T0 )))"); D_NOTES+=("$2")
    local text="" l
    for l in "${D_LINES[@]}"; do text+="${l}"$'\n'; done
    D_DETAILS+=("${text}")
    say "=== ${DRILL}: $1 ${2:+(${2})}"
    DRILL=""
}

# ---------- host actions ----------

# bg_run SUBCMD [ARG] — bluegreen.sh on the host; its output kept in bluegreen-<drill>.log; sets BG_RC.
bg_run() {
    local log="${RUN_DIR}/bluegreen-${CUR_DRILL:-run}.log"
    say "\$ bluegreen.sh $*"
    BG_RC=0
    rsh 1800 "${R_BLUEGREEN}" "BG_CMD=$1" "BG_ARG=${2:-}" >> "${log}" 2>&1 || BG_RC=$?
    tail -n 5 "${log}" | sed 's/^/    /'
    say "bluegreen.sh $1 exited ${BG_RC}"
}

set_hold() {
    HOLD_SET=1
    say "setting the hold (bluegreen.sh's SQL_SET_HOLD in the db container)"
    rsh "${SSH_TIMEOUT}" "${R_SET_HOLD}" >/dev/null
}
clear_hold() {
    bg_run clear-hold
    if (( BG_RC == 0 )); then HOLD_SET=0; return 0; fi
    return 1
}

# kill_jvm SLOT — SIGKILL SLOT's JVM from the host pid namespace; sets KILL_RC (0 killed; 3 the pid was
# no longer the slot's; 4 refused, nothing killed; other: could not run).
kill_jvm() {
    local out
    KILL_RC=0
    out="$(rsh "${SSH_TIMEOUT}" "${R_KILL}" "SLOT=$1")" || KILL_RC=$?
    say "kill $1: $(tr '\n' ' ' <<<"${out}")exit ${KILL_RC}"
}
kill_failed_why() {
    case "${KILL_RC}" in
        3) printf 'the pid no longer belonged to %s; nothing was killed' "$1" ;;
        4) printf 'the kill was refused (no running container with a full id, or no usable pid); nothing was killed' ;;
        *) printf 'could not SIGKILL %s'"'"'s JVM (exit %s; remote-stderr.log)' "$1" "${KILL_RC}" ;;
    esac
}

# disarm_window — an unplanned takeover within the hold window would be suppressed (spec D3): reset it
# the way an operator does (set the hold, then clear-hold, which also restarts the window).
disarm_window() {
    if [[ -z "${L_LUT}" || ! "${L_LUT_AGE}" =~ ^[0-9]+$ ]] || (( L_LUT_AGE >= HOLD_MIN * 60 )); then return 0; fi
    detail "the failover hold window was armed (last unplanned takeover ${L_LUT}, ${L_LUT_AGE} s ago; window ${HOLD_MIN} min): reset first with the operator's method (set the hold, then bluegreen.sh clear-hold)"
    set_hold || { PRE_WHY="could not set the hold to reset the armed failover window"; return 1; }
    clear_hold || { PRE_WHY="could not clear-hold to reset the armed failover window (the hold may still be set)"; return 1; }
    return 0
}

# ---------- preconditions ----------

PRE_WHY=""
REL_IMG_ID=""; REL_IMG_VER=""
precondition() {  # precondition DRILL — 0 when the host is ready for DRILL; else sets PRE_WHY
    local d="$1" out
    PRE_WHY=""
    if [[ "${d}" == reboot-verify ]]; then pre_reboot_verify; return; fi
    sample_host
    if (( ! S_OK )); then PRE_WHY="cannot read the host's state (ssh or docker failed; remote-stderr.log)"; return 1; fi
    if [[ "${S[topology]}" != bluegreen ]]; then PRE_WHY="the topology is ${S[topology]}, not bluegreen"; return 1; fi
    if (( NREADY != 1 )); then PRE_WHY="want exactly one active slot; ${NREADY} answer readiness 200 (${SLOTS_DESC})"; return 1; fi
    if [[ -z "${STANDBY}" || "${STANDBY}" == "${ACTIVE}" ]]; then
        PRE_WHY="$(other_slot "${ACTIVE}") is not a healthy standby (${SLOTS_DESC})"; return 1
    fi
    if (( ! L_OK )); then PRE_WHY="the lease row is unreadable (is the db up?)"; return 1; fi
    if [[ "${L_HOLD}" != f ]]; then PRE_WHY="the hold is set (clear it with bluegreen.sh clear-hold first)"; return 1; fi
    say "precondition: ${ACTIVE} active, ${STANDBY} standby, hold clear; lease holder ${L_HOLDER} epoch ${L_EPOCH} version ${L_VERSION:--}"
    case "${d}" in
        release)
            out="$(rsh "${SSH_TIMEOUT}" "${R_IMAGE}" "IMAGE=${IMAGE}")" || { PRE_WHY="there is no image ${IMAGE} on the host"; return 1; }
            out="${out%%$'\n'*}"
            [[ "${out}" == sha256:*'|'* ]] || { PRE_WHY="cannot read the image ${IMAGE} on the host ('${out}')"; return 1; }
            REL_IMG_ID="${out%%|*}"; REL_IMG_VER="${out#*|}"
            if [[ "${REL_IMG_VER}" == '<no value>' ]]; then REL_IMG_VER=""; fi ;;
        kill|pause)
            disarm_window || return 1
            sample_host
            roles "${ACTIVE:-any}" other || { PRE_WHY="after resetting the window: ${SLOTS_DESC}"; return 1; } ;;
    esac
    return 0
}

# ---------- the drills ----------

ver_of() { printf '%s' "${S[$(sk "$1").version]:-}"; }
img_of() { printf '%s' "${S[$(sk "$1").image]:-}"; }

drill_handover() {  # drill_handover release|rollback
    local kind="$1" a="${ACTIVE}" b="${STANDBY}" a_img b_img want_b want_a t0
    a_img="$(img_of "${a}")"; b_img="$(img_of "${b}")"
    if [[ "${kind}" == release ]]; then want_b="${REL_IMG_ID}"; want_a="${a_img}"; else want_b="${b_img}"; want_a="${b_img}"; fi
    detail "before: ${a} active on $(ver_of "${a}") (${a_img}), ${b} standby on $(ver_of "${b}") (${b_img})"
    measure_start "${kind}"
    D_ASSERT_READS=1; D_ASSERT_WRITES=1
    stamp; t0="${NOW_MS}"
    if [[ "${kind}" == release ]]; then bg_run release "${IMAGE}"; else bg_run rollback; fi
    stamp
    detail "bluegreen.sh ${kind} exited ${BG_RC} after $(secs $(( NOW_MS - t0 ))) s"
    if (( BG_RC != 0 )); then check_fail "bluegreen.sh ${kind} exited ${BG_RC} (bluegreen-${kind}.log)"; fi
    if wait_until "${HANDOVER_TIMEOUT}" roles "${b}" "${a}"; then
        detail "after: ${b} active on $(ver_of "${b}") ($(img_of "${b}")), ${a} standby on $(ver_of "${a}") ($(img_of "${a}"))"
        if [[ "$(img_of "${b}")" != "${want_b}" ]]; then
            check_fail "${b} runs $(img_of "${b}"), want ${want_b}$( [[ "${kind}" == release ]] && printf ' (%s, %s)' "${IMAGE}" "${REL_IMG_VER:-no version}")"
        fi
        if [[ "$(img_of "${a}")" != "${want_a}" ]]; then
            check_fail "${a}, the spare now, runs $(img_of "${a}"), want ${want_a}"
        fi
        D_NOTE="${b} active on $(ver_of "${b}")"
    else
        check_fail "want ${b} active and ${a} a healthy standby within ${HANDOVER_TIMEOUT} s; saw ${SLOTS_DESC}"
    fi
    measure_stop
}
drill_release()  { drill_handover release; }
drill_rollback() { drill_handover rollback; }

drill_kill() {
    local a="${ACTIVE}" b="${STANDBY}" r0 r1 bound t0 tk
    bound=$(( LEASE + POLL + TAKEOVER_SLACK ))
    r0="${S[$(sk "${a}").restarts]:-0}"
    measure_start kill
    D_ASSERT_READS=1
    stamp; t0="${NOW_MS}"
    kill_jvm "${a}"
    if (( KILL_RC != 0 )); then check_fail "$(kill_failed_why "${a}")"; measure_stop; return; fi
    if wait_until $(( bound + 60 )) roles "${b}" -; then
        tk=$(( WAIT_AT - t0 ))
        detail "takeover: ${b} active $(secs "${tk}") s after the kill (limit lease ${LEASE} + poll ${POLL} + ${TAKEOVER_SLACK} = ${bound} s)"
        if (( tk > bound * 1000 )); then check_fail "${b} became active $(secs "${tk}") s after the kill, not within lease + poll + ${TAKEOVER_SLACK} = ${bound} s"; fi
        if (( tk + 5000 > PROXY_HOLD * 1000 )); then
            detail "WARN (spec E4): takeover $(secs "${tk}") s + 5 s is over the proxy hold ${PROXY_HOLD} s: raise lb_try_duration"
        else
            detail "spec E4: takeover $(secs "${tk}") s + 5 s is within the proxy hold ${PROXY_HOLD} s"
        fi
        D_NOTE="takeover $(secs "${tk}") s"
    else
        check_fail "${b} did not become active within $(( bound + 60 )) s of the kill (${SLOTS_DESC})"
    fi
    if wait_until "${RECOVER_TIMEOUT}" roles "${b}" "${a}"; then
        detail "${a} back as the standby $(secs $(( WAIT_AT - t0 ))) s after the kill"
    else
        check_fail "${a} did not come back as a healthy standby within ${RECOVER_TIMEOUT} s (${SLOTS_DESC})"
    fi
    r1="${S[$(sk "${a}").restarts]:-}"
    if [[ ! "${r1}" =~ ^[0-9]+$ ]] || (( r1 <= r0 )); then check_fail "Docker did not restart ${a} (restart count ${r0} -> ${r1:-unknown})"; fi
    measure_stop
}

drill_pause() {
    local a="${ACTIVE}" b="${STANDBY}" out cid host_t0 t0 tk="" bound lower r0 codes elapsed src i
    local dies="${RUN_DIR}/die-events-pause.log"
    bound=$(( LEASE + POLL + TAKEOVER_SLACK )); lower=$(( LEASE - RENEW - 1 )); if (( lower < 0 )); then lower=0; fi
    r0="${S[$(sk "${a}").restarts]:-0}"
    measure_start pause
    # The exit code evidence: a live die stream on the slot's container, open before the pause.
    STREAM_SECONDS=$(( 2 * LEASE + bound + RECOVER_TIMEOUT + 90 ))
    stream_start "${dies}" "${R_DIE_STREAM}" "SLOT=${a}"
    for (( i = 0; i < 50; i++ )); do
        if grep -c '^cid=' "${dies}" >/dev/null 2>&1; then break; fi
        sleep 0.2
    done
    if ! grep -c '^cid=' "${dies}" >/dev/null 2>&1; then detail "WARN the live docker events stream on ${a} had not started within 10 s (remote-stderr.log)"; fi
    sleep 1   # the stream subscribes after it names the container
    stamp; D_STRICT_SAMPLES=1; D_STRICT_FROM="${NOW_MS}"
    # Set before the call: an ssh drop after `docker pause` ran, or an interrupt during the call, must
    # still unpause the slot (by slot, not by an id the lost answer would have carried).
    PAUSED_SLOT="${a}"; PAUSED_CID=""
    if ! out="$(rsh "${SSH_TIMEOUT}" "${R_PAUSE}" "SLOT=${a}")"; then
        check_fail "the pause call for ${a} failed (remote-stderr.log)"
        unpause_now || check_fail "$(still_paused_msg)"
        measure_stop; return
    fi
    stamp; t0="${NOW_MS}"
    cid="$(sed -n 's/^cid=//p' <<<"${out}")"; host_t0="$(sed -n 's/^now=//p' <<<"${out}")"
    PAUSED_CID="${cid}"
    say "paused ${a} (${cid:0:12}) for $(( 2 * LEASE )) s"
    while true; do
        stamp
        if (( NOW_MS - t0 >= 2 * LEASE * 1000 )); then break; fi
        sample_host
        if [[ -z "${tk}" ]] && roles "${b}" -; then tk=$(( S_MS - t0 )); say "${b} active $(secs "${tk}") s after the pause"; fi
        sleep_rest "${S_MS}" 500
    done
    unpause_now || check_fail "$(still_paused_msg)"
    if [[ -z "${tk}" ]]; then
        stamp; elapsed=$(( (NOW_MS - t0) / 1000 ))
        if wait_until $(( bound > elapsed ? bound - elapsed + 30 : 30 )) roles "${b}" -; then tk=$(( WAIT_AT - t0 )); fi
    fi
    if [[ -n "${tk}" ]]; then
        detail "takeover: ${b} active $(secs "${tk}") s after the pause (want between lease - renew - 1 = ${lower} s and lease + poll + ${TAKEOVER_SLACK} = ${bound} s)"
        if (( tk > bound * 1000 )); then check_fail "${b} took over $(secs "${tk}") s after the pause, not within ${bound} s"; fi
        if (( tk < lower * 1000 )); then check_fail "${b} took over $(secs "${tk}") s after the pause, before the lease could have expired (${lower} s)"; fi
        D_NOTE="takeover $(secs "${tk}") s"
    else
        check_fail "${b} never became active after the pause (${SLOTS_DESC})"
    fi
    if wait_until "${RECOVER_TIMEOUT}" roles "${b}" "${a}"; then
        detail "${a} back as the standby $(secs $(( WAIT_AT - t0 ))) s after the pause"
    else
        check_fail "${a} did not come back as a healthy standby within ${RECOVER_TIMEOUT} s (${SLOTS_DESC})"
    fi
    streams_stop
    codes="$(sed -n 's/^die //p' "${dies}" 2>/dev/null | tr '\n' ' ')"; codes="${codes% }"
    src="live docker events stream"
    if [[ -z "${codes}" && "${host_t0}" =~ ^[0-9]+$ ]]; then
        # Fallback: the daemon's history (short on a busy host: an empty answer proves nothing).
        codes="$(rsh "${SSH_TIMEOUT}" "${R_EVENTS}" "CID=${cid}" "SINCE=$(( host_t0 - 1 ))" | tr '\n' ' ')" || codes=""
        codes="${codes% }"
        src="docker events history, the live stream saw none"
    fi
    if [[ -z "${codes}" ]]; then
        check_fail "exit code not observed: no die event of ${a} on the live docker events stream (die-events-pause.log) nor in the daemon's history since the pause"
    else
        detail "exit codes of ${a} since the pause (${src}): ${codes}"
        if [[ " ${codes} " != *" 3 "* ]]; then check_fail "${a} did not exit with exit code 3 after the unpause (die exit codes: ${codes})"
        else detail "the unpaused ${a} exited with exit code 3"; fi
    fi
    measure_stop
}

unpause_now() {  # unpause PAUSED_SLOT if Docker says it is paused; 1 when that could not be done
    local out
    [[ -n "${PAUSED_SLOT}" ]] || return 0
    if out="$(rsh "${SSH_TIMEOUT}" "${R_UNPAUSE_SLOT}" "SLOT=${PAUSED_SLOT}")"; then
        say "unpause ${PAUSED_SLOT}: $(tr '\n' ' ' <<<"${out}")"
        PAUSED_CID=""; PAUSED_SLOT=""
        return 0
    fi
    return 1
}
still_paused_msg() {
    local c="${PAUSED_CID:-\$(docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml ps -q ${PAUSED_SLOT})}"
    printf '%s may still be PAUSED on %s; unpause it: ssh %s '"'"'cd %s && docker unpause %s'"'"'' \
        "${PAUSED_SLOT}" "${R_HOST}" "${SSH_DEST}" "${R_REPO}" "${c}"
}

drill_dbrestart() {
    local a="${ACTIVE}" h0="${L_HOLDER}" e0="${L_EPOCH}" t0 tdb="" rc=0 out moved rec
    measure_start dbrestart
    stamp; t0="${NOW_MS}"
    say "restarting the db container"
    rsh 300 "${R_DB_RESTART}" >/dev/null || rc=$?
    if (( rc != 0 )); then check_fail "docker compose restart db exited ${rc} (remote-stderr.log)"; fi
    while true; do
        stamp
        if (( NOW_MS - t0 > 180000 )); then break; fi
        out="$(rsh "${SSH_TIMEOUT}" "${R_LEASE}" 2>/dev/null)" || out=""
        if [[ "${out}" == *'|'*'|'*'|'*'|'*'|'*'|'*'|'*'|'* ]]; then stamp; tdb="${NOW_MS}"; break; fi
        sleep 0.5
    done
    if [[ -z "${tdb}" ]]; then
        check_fail "the database did not answer within 180 s of the restart"
    else
        detail "the database answered $(secs $(( tdb - t0 ))) s after the restart began"
    fi
    if wait_until 120 roles "${a}" -; then
        detail "${a} active again; lease holder ${L_HOLDER} epoch ${L_EPOCH}"
        if [[ "${L_OK}" != 1 || "${L_HOLDER}" != "${h0}" || "${L_EPOCH}" != "${e0}" ]]; then
            check_fail "failover: the lease went from holder ${h0} epoch ${e0} to holder ${L_HOLDER:-?} epoch ${L_EPOCH:-?}"
        fi
    else
        check_fail "${a} is not the active slot within 120 s of the restart (failover? ${SLOTS_DESC})"
    fi
    moved="$(awk -v from="${t0}" -v h="${h0}" -v e="${e0}" '
        $1 >= from && $3 == "ok=1" { i = index($0, "| lease="); l = substr($0, i + 8)
          if (l != "") { split(l, f, "|"); if (f[1] != h || f[2] != e) { print f[1] " epoch " f[2]; exit } } }' "${SAMPLES_LOG}")"
    if [[ -n "${moved}" ]]; then check_fail "failover: a sample saw the lease with holder ${moved} (was ${h0} epoch ${e0})"; fi
    D_NOTE="same holder and epoch"
    measure_stop
    if [[ -n "${tdb}" ]]; then
        if [[ -z "${R_LAST_FAIL}" ]]; then
            detail "reads: none failed"
        elif [[ -z "${R_OK_AFTER}" ]]; then
            check_fail "reads had not recovered at the end of the drill (last failure $(secs $(( R_LAST_FAIL - t0 ))) s after the restart)"
        else
            rec=$(( R_OK_AFTER - tdb ))
            detail "reads recovered $(secs "${rec}") s after the database answered (limit ${DB_RECOVER} s)"
            if (( rec > DB_RECOVER * 1000 )); then check_fail "reads recovered $(secs "${rec}") s after the database answered, not within ${DB_RECOVER} s"; fi
        fi
    fi
}

drill_hold() {
    local a="${ACTIVE}" e0="${L_EPOCH}" h0="${L_HOLDER}" t0 tk tc seen="" moved="" unread=0 bad=0 bound
    measure_start hold
    if ! set_hold; then check_fail "could not set the hold (remote-stderr.log)"; clear_hold || true; measure_stop; return; fi
    if (( DISRUPTIVE )); then
        kill_jvm "${a}"
        if (( KILL_RC != 0 )); then
            check_fail "$(kill_failed_why "${a}")"
            clear_hold || check_fail "clear-hold exited ${BG_RC}: the hold is still set"
            measure_stop; return
        fi
        stamp; t0="${NOW_MS}"; D_STRICT_SAMPLES=1; D_STRICT_FROM="${NOW_MS}"
        say "holding for $(( 2 * LEASE )) s with ${a} killed: no slot may take the lease"
        while true; do
            stamp
            if (( NOW_MS - t0 >= 2 * LEASE * 1000 )); then break; fi
            sample_host
            if (( ! S_OK )); then unread=$(( unread + 1 ))
            else
                if (( NREADY > 0 )) && [[ -z "${seen}" ]]; then seen="${ACTIVE} at $(secs $(( S_MS - t0 ))) s"; fi
                if (( L_OK )) && [[ "${L_EPOCH}" != "${e0}" && -z "${moved}" ]]; then moved="${L_EPOCH}"; fi
            fi
            sleep_rest "${S_MS}" 500
        done
        stamp; tc="${NOW_MS}"
        clear_hold || check_fail "bluegreen.sh clear-hold exited ${BG_RC}: the hold is still set"
        if [[ -n "${seen}" ]]; then check_fail "a takeover while held: ${seen} after the kill"; fi
        if [[ -n "${moved}" ]]; then check_fail "the lease epoch moved while held (${e0} -> ${moved})"; fi
        if (( unread > 0 )); then check_fail "${unread} host samples during the hold could not be read: a takeover while held cannot be ruled out"; fi
        if (( HOLD_SET == 0 )); then
            # A row that stayed still through the hold is taken at the standby's next poll after the clear:
            # one poll plus promotion headroom (HOLD_CLEAR_SLACK).
            bound=$(( POLL + HOLD_CLEAR_SLACK ))
            if wait_until $(( bound + 30 )) roles any -; then
                tk=$(( WAIT_AT - tc ))
                detail "takeover: ${ACTIVE} active $(secs "${tk}") s after clear-hold (limit poll ${POLL} + ${HOLD_CLEAR_SLACK} = ${bound} s)"
                if (( tk > bound * 1000 )); then check_fail "the takeover came $(secs "${tk}") s after clear-hold, not within poll + ${HOLD_CLEAR_SLACK} s (${bound} s)"; fi
                D_NOTE="takeover $(secs "${tk}") s after the clear"
            else
                check_fail "no slot became active within $(( bound + 30 )) s of clear-hold (${SLOTS_DESC})"
            fi
            if ! wait_until "${RECOVER_TIMEOUT}" roles any other; then
                check_fail "no healthy standby beside the active within ${RECOVER_TIMEOUT} s (${SLOTS_DESC})"
            fi
        fi
    else
        D_ASSERT_READS=1
        stamp; t0="${NOW_MS}"
        say "holding for ${LEASE} s: ${a} keeps the lease"
        while true; do
            stamp
            if (( NOW_MS - t0 >= LEASE * 1000 )); then break; fi
            sample_host
            if ! roles "${a}" - || (( ! L_OK )) || [[ "${L_HOLD}" != t || "${L_EPOCH}" != "${e0}" || "${L_HOLDER}" != "${h0}" ]]; then
                bad=$(( bad + 1 ))
                say "while held: ${SLOTS_DESC} lease hold ${L_HOLD:-?} holder ${L_HOLDER:-?} epoch ${L_EPOCH:-?}"
            fi
            sleep_rest "${S_MS}" 500
        done
        if (( bad > 0 )); then check_fail "${bad} samples while held did not show ${a} active with the hold set and the lease unchanged (holder ${h0} epoch ${e0})"; fi
        clear_hold || check_fail "bluegreen.sh clear-hold exited ${BG_RC}: the hold is still set"
        sample_host
        if roles "${a}" - && (( L_OK )) && [[ "${L_HOLD}" == f && "${L_EPOCH}" == "${e0}" ]]; then
            detail "after clear-hold: ${a} active, hold clear, epoch ${e0}"
        else
            check_fail "after clear-hold: want ${a} active, the hold clear and epoch ${e0}; saw ${SLOTS_DESC} hold ${L_HOLD:-?} epoch ${L_EPOCH:-?}"
        fi
        D_NOTE="set and cleared; ${a} kept the lease"
    fi
    measure_stop
}

drill_stackrestart() {
    local a="${ACTIVE}" hv0="${L_VERSION}" v0 lut0="${L_LUT}" cycle verb label n=0 out t0 last times=() cv started ok ids sl
    local -A st0=()
    v0="$(ver_of "${a}")"
    detail "before: ${a} active (lease holder_version ${hv0:--}, image version ${v0:--}); last_unplanned_takeover ${lut0:-none}"
    measure_start stackrestart
    for cycle in "stop:clean stop-all, start-all" "kill:hard kill-all, start-all" "kill:second hard kill-all, start-all"; do
        n=$(( n + 1 )); verb="${cycle%%:*}"; label="cycle ${n} (${cycle#*:})"
        # Each slot's StartedAt before the cycle: after it, a slot that did not start again is a FAIL (a stop or
        # kill Docker refused would otherwise look like a fast, perfect restart).
        sample_host
        for sl in "${SLOTS[@]}"; do st0[${sl}]="${S[${sl}.started]:-}"; done
        say "${label}: docker ${verb} on every running container of the project at once"
        out="$(rsh 600 "${R_ALL}" "VERB=${verb}")" || { check_fail "${label}: docker ${verb} of the project failed (${out}; remote-stderr.log)"; break; }
        say "  $(tr '\n' ' ' <<<"${out}")"
        ids="$(sed -n 's/^ids=//p' <<<"${out}")"
        if [[ ! "${ids}" =~ ^[0-9a-f\ ]+$ ]]; then check_fail "${label}: no container ids came back from docker ${verb} ('${ids}')"; break; fi
        if [[ "${out}" != *" rc=0"* ]]; then detail "${label}: WARN docker ${verb} reported an error (rc in: $(tr '\n' ' ' <<<"${out}"))"; fi
        stamp; t0="${NOW_MS}"
        out="$(rsh 600 "${R_ALL}" "VERB=start" "IDS=${ids}")" || check_fail "${label}: docker start of the project failed (${out})"
        say "  $(tr '\n' ' ' <<<"${out}")"
        last=0; ok=0
        while true; do
            stamp
            if (( NOW_MS - last >= 4000 )); then
                last="${NOW_MS}"
                started="$(rsh "${SSH_TIMEOUT}" "${R_START_EXITED}" "IDS=${ids}" 2>/dev/null | tr '\n' ';')" || started=""
                if [[ -n "${started}" ]]; then say "  ${label}: ${started}"; fi
            fi
            sample_host
            if steady; then ok=1; break; fi
            if (( S_MS - t0 >= STACK_TIMEOUT * 1000 )); then break; fi
            sleep_rest "${S_MS}" 500
        done
        if (( ! ok )); then
            times+=("FAIL")
            check_fail "${label}: no steady state (one active, one standby, hold clear, page served) within ${STACK_TIMEOUT} s: ${SLOTS_DESC} hold ${L_HOLD:-?}"
            continue
        fi
        times+=("$(secs $(( S_MS - t0 ))) s")
        for sl in "${SLOTS[@]}"; do
            if [[ -z "${st0[${sl}]}" || "${S[${sl}.started]:-}" == "${st0[${sl}]}" ]]; then
                check_fail "${label}: wikantik-${sl} did not restart (StartedAt ${st0[${sl}]:-unknown} before, ${S[${sl}.started]:-unknown} after)"
            fi
        done
        cv="${L_VERSION}"
        detail "${label}: ${ACTIVE} active (holder_version ${cv:--}, image $(ver_of "${ACTIVE}")), ${STANDBY} standby, $(secs $(( S_MS - t0 ))) s after start-all; last_unplanned_takeover ${L_LUT:-none}"
        if [[ -n "${hv0}" && "${cv}" != "${hv0}" ]]; then
            check_fail "${label}: the active version is ${cv:-?}, not the last active version ${hv0}"
        elif [[ -z "${hv0}" && "$(ver_of "${ACTIVE}")" != "${v0}" ]]; then
            check_fail "${label}: the active image version is $(ver_of "${ACTIVE}"), not ${v0}"
        fi
        if [[ "${L_LUT}" != "${lut0}" ]]; then
            check_fail "${label}: last_unplanned_takeover changed (${lut0:-none} -> ${L_LUT:-none}): a stack restart must not stamp the hold window"
        fi
    done
    D_NOTE="cycles ${times[*]}"
    measure_stop
}

state_file() { printf '%s/%s-reboot.state' "${OUT_DIR}" "${HOST_TAG}"; }

drill_reboot_prepare() {
    local f
    f="$(state_file)"
    {
        echo "host=${R_HOST}"
        echo "saved_at=${S[now]:-}"
        echo "active=${ACTIVE}"
        echo "image=$(img_of "${ACTIVE}")"
        echo "version=$(ver_of "${ACTIVE}")"
        echo "holder_version=${L_VERSION}"
        echo "epoch=${L_EPOCH}"
        echo "lut=${L_LUT}"
    } > "${f}.tmp" && mv -f "${f}.tmp" "${f}"
    cp -f "${f}" "${RUN_DIR}/"
    detail "saved ${f}: ${ACTIVE} active, version $(ver_of "${ACTIVE}") (holder_version ${L_VERSION:--}), epoch ${L_EPOCH}, last_unplanned_takeover ${L_LUT:-none}, host clock ${S[now]:-?}"
    detail "next: reboot ${R_HOST}, then run: REMOTE_ENV_FILE=${ENV_FILE} bin/bluegreen-drill.sh --out ${OUT_DIR} reboot-verify"
    D_NOTE="state saved"
}

declare -A RB=()
pre_reboot_verify() {
    local f line out boot
    f="$(state_file)"
    if [[ ! -s "${f}" ]]; then PRE_WHY="no saved state ${f}: run reboot-prepare before the reboot"; return 1; fi
    RB=()
    while IFS= read -r line; do
        if [[ "${line}" == *=* ]]; then RB["${line%%=*}"]="${line#*=}"; fi
    done < "${f}"
    if [[ "${RB[host]:-}" != "${R_HOST}" ]]; then PRE_WHY="${f} was saved for ${RB[host]:-?}, not ${R_HOST}"; return 1; fi
    out="$(rsh "${SSH_TIMEOUT}" "${R_BOOT}")" || { PRE_WHY="cannot read the host's boot time (ssh failed; remote-stderr.log)"; return 1; }
    boot="$(sed -n 's/^boot=//p' <<<"${out}")"
    [[ "${boot}" =~ ^[0-9]+$ ]] || { PRE_WHY="cannot read the host's boot time ('${out}')"; return 1; }
    if [[ ! "${RB[saved_at]:-}" =~ ^[0-9]+$ ]] || (( boot <= RB[saved_at] )); then
        PRE_WHY="the host has not rebooted since reboot-prepare (booted at ${boot}, state saved at ${RB[saved_at]:-?}, host clock)"
        return 1
    fi
    RB[boot]="${boot}"
    cp -f "${f}" "${RUN_DIR}/"
    return 0
}

drill_reboot_verify() {
    local boot="${RB[boot]}" from cv
    detail "saved: ${RB[active]} active, version ${RB[version]:--} (holder_version ${RB[holder_version]:--}), epoch ${RB[epoch]}, last_unplanned_takeover ${RB[lut]:-none}"
    measure_start reboot-verify
    if wait_until "${REBOOT_TIMEOUT}" steady; then
        from=$(( ${S[now]:-0} - boot ))
        cv="${L_VERSION}"
        detail "steady ${from} s from boot (host clock): ${ACTIVE} active (holder_version ${cv:--}, image $(ver_of "${ACTIVE}")), ${STANDBY} standby, epoch ${L_EPOCH}, last_unplanned_takeover ${L_LUT:-none}"
        if [[ -n "${RB[holder_version]:-}" && "${cv}" != "${RB[holder_version]}" ]]; then
            check_fail "the active version is ${cv:-?}, not the last active version ${RB[holder_version]}"
        elif [[ -z "${RB[holder_version]:-}" && "$(ver_of "${ACTIVE}")" != "${RB[version]:-}" ]]; then
            check_fail "the active image version is $(ver_of "${ACTIVE}"), not the last active version ${RB[version]:-?}"
        fi
        if [[ "${L_LUT}" != "${RB[lut]:-}" ]]; then
            check_fail "last_unplanned_takeover changed (${RB[lut]:-none} -> ${L_LUT:-none}): a reboot must not stamp the hold window"
        fi
        if [[ "${ACTIVE}" != "${RB[active]}" ]]; then detail "note: the active slot is ${ACTIVE} (was ${RB[active]})"; fi
        D_NOTE="steady ${from} s from boot"
    else
        check_fail "no steady state (one active, one standby, hold clear, page served) within ${REBOOT_TIMEOUT} s: ${SLOTS_DESC}"
    fi
    measure_stop
}

# ---------- the summary and the way out ----------

# shellcheck disable=SC2317  # called from the EXIT trap
write_summary() {
    local f="${RUN_DIR}/summary.md" result=PASS i any_pre=0
    [[ -n "${RUN_DIR}" && -d "${RUN_DIR}" ]] || return 0
    for i in "${!D_RESULTS[@]}"; do
        case "${D_RESULTS[$i]}" in
            FAIL|INTERRUPTED) result=FAIL ;;
            PRECONDITION) any_pre=1 ;;
        esac
    done
    if (( INTERRUPTED )); then result=FAIL; fi
    if [[ "${result}" == PASS ]] && (( any_pre )); then result=PRECONDITION; fi
    {
        echo "# Blue/green drills on ${R_HOST}"
        echo
        echo "- Host: ${R_HOST} (env file ${ENV_FILE}), proxy ${BASE_URL}"
        echo "- Started: $(date -u -d "@$(( T0_MS / 1000 ))" +%Y-%m-%dT%H:%M:%SZ), ended $(date -u +%Y-%m-%dT%H:%M:%SZ)"
        echo "- Options: $( (( WRITES )) && printf -- '--writes ')$( (( DISRUPTIVE )) && printf -- '--disruptive ')${IMAGE:+--image ${IMAGE} }drills: ${DRILLS[*]}"
        echo "- Parameters: lease ${LEASE} s (${LEASE_SRC}), renew ${RENEW} s (${RENEW_SRC}), poll ${POLL} s (${POLL_SRC}), hold window ${HOLD_MIN} min (${HOLD_MIN_SRC}), proxy hold ${PROXY_HOLD} s (${PROXY_HOLD_SRC}); takeover slack ${TAKEOVER_SLACK} s, write pause limit ${WRITE_PAUSE_MAX} s, db recovery limit ${DB_RECOVER} s"
        if (( INTERRUPTED )); then echo "- The run was interrupted."; fi
        echo "- Result: ${result}"
        echo
        echo "| Drill | Result | Seconds | Notes |"
        echo "|---|---|---|---|"
        for i in "${!D_NAMES[@]}"; do
            printf '| %s | %s | %s | %s |\n' "${D_NAMES[$i]}" "${D_RESULTS[$i]}" "${D_SECS[$i]}" "${D_NOTES[$i]//|/\\|}"
        done
        if (( ${#FAILURES[@]} )); then
            echo
            echo "## Failures"
            echo
            printf -- '- %s\n' "${FAILURES[@]}"
        fi
        if (( ${#EXIT_NOTES[@]} )); then
            echo
            echo "## On exit"
            echo
            printf -- '- %s\n' "${EXIT_NOTES[@]}"
        fi
        for i in "${!D_NAMES[@]}"; do
            if [[ -n "${D_DETAILS[$i]}" ]]; then
                echo
                echo "## ${D_NAMES[$i]}"
                echo
                printf '%s' "${D_DETAILS[$i]}"
            fi
        done
        echo
        echo "Evidence: run.log, and per drill reads-, writes-, samples-, metrics- and bluegreen-<drill>.log in this folder."
    } > "${f}"
    SUMMARY_RESULT="${result}"
}

EXIT_NOTES=()
SUMMARY_RESULT=""
# shellcheck disable=SC2317  # called from the EXIT trap
finish() {
    local rc=$? i
    trap - EXIT
    trap '' INT TERM HUP
    set +e
    # The host first (a frozen slot, a hold), then the loops, then the record.
    if [[ -n "${PAUSED_SLOT}" ]]; then
        local slot="${PAUSED_SLOT}"
        if unpause_now; then
            EXIT_NOTES+=("unpaused ${slot}, which this run had paused")
        else
            say "WARNING: $(still_paused_msg)"
            EXIT_NOTES+=("$(still_paused_msg)")
        fi
    fi
    if (( HOLD_SET )); then
        local now_hold="may still be"
        if out="$(rsh "${SSH_TIMEOUT}" "${R_LEASE}" 2>/dev/null)"; then
            IFS='|' read -r _ _ _ now_hold _ <<<"${out}"
            case "${now_hold}" in t) now_hold="is still" ;; f) now_hold="is no longer" ;; *) now_hold="may still be" ;; esac
        fi
        say "WARNING: the hold this run set ${now_hold} set on ${R_HOST}: no slot takes the lease until it is cleared. Clear it with: ssh ${SSH_DEST} 'cd ${R_REPO} && bin/bluegreen.sh clear-hold'"
        EXIT_NOTES+=("the hold this run set ${now_hold} set; clear it with: ssh ${SSH_DEST} 'cd ${R_REPO} && bin/bluegreen.sh clear-hold'")
    fi
    loops_kill
    if [[ -n "${COOKIE_DIR}" ]]; then rm -rf "${COOKIE_DIR}"; fi
    if [[ -n "${DRILL}" ]]; then
        if (( ${#D_FAILS[@]} == 0 )); then D_FAILS+=("interrupted"); fi
        record INTERRUPTED "the drill did not finish"
    fi
    write_summary
    if [[ -n "${RUN_DIR}" ]]; then
        echo
        echo "---------- ${PROG} summary ----------"
        for i in "${!D_NAMES[@]}"; do printf '%-13s %-15s %7ss  %s\n' "${D_RESULTS[$i]}" "${D_NAMES[$i]}" "${D_SECS[$i]}" "${D_NOTES[$i]}"; done
        if (( ${#FAILURES[@]} )); then printf '  - %s\n' "${FAILURES[@]}"; fi
        echo "RESULT: ${SUMMARY_RESULT:-FAIL}  (evidence: ${RUN_DIR})"
    fi
    case "${SUMMARY_RESULT}" in
        PASS) (( rc == 0 )) && exit 0; exit 1 ;;
        PRECONDITION) exit 2 ;;
        FAIL) exit 1 ;;
    esac
    exit "$(( rc == 0 ? 1 : rc ))"
}

# ---------- run ----------

mkdir -p "${OUT_DIR}" || refuse "cannot create ${OUT_DIR}."
while true; do
    RUN_DIR="${OUT_DIR}/${HOST_TAG}-$(date -u +%Y%m%dT%H%M%SZ)"
    if mkdir "${RUN_DIR}" 2>/dev/null; then break; fi
    sleep 0.3
done
mkdir -p "${R_CM_DIR}" && chmod 700 "${R_CM_DIR}"
if (( WRITES )); then
    COOKIE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/bluegreen-drill-session.XXXXXX")" || refuse "cannot create a folder for the writer's session."
    chmod 700 "${COOKIE_DIR}"
fi
LEASE=0; RENEW=0; POLL=0; HOLD_MIN=0; PROXY_HOLD=60
STREAM_SECONDS=60   # how long a live remote stream may run (set per drill)
HOLD_CLEAR_SLACK=20   # hold drill: the takeover after clear-hold within poll + this
LEASE_SRC=unknown; RENEW_SRC=unknown; POLL_SRC=unknown; HOLD_MIN_SRC=unknown; PROXY_HOLD_SRC=unknown
trap finish EXIT
trap 'INTERRUPTED=1; say "interrupted"; exit 1' INT TERM HUP

say "${PROG}: ${R_HOST} (env file ${ENV_FILE}), drills: ${DRILLS[*]}; evidence ${RUN_DIR}"

# Parameters: the environment wins, then what the host says, then the defaults; each recorded with its source.
declare -A P=()
p_out=""
if ! p_out="$(rsh "${SSH_TIMEOUT}" "${R_PARAMS}")" || [[ "${p_out}" != *end=1* ]]; then
    say "cannot reach ${R_HOST} over ssh, or cannot read its project folder ${R_REPO} (remote-stderr.log)"
    DRILL="${DRILLS[0]}"; D_T0="${T0_MS}"; D_LINES=()
    record PRECONDITION "cannot reach the host"
    for d in "${DRILLS[@]:1}"; do DRILL="${d}"; D_T0="${T0_MS}"; D_LINES=(); record "NOT RUN" ""; done
    exit 2
fi
while IFS= read -r line; do
    if [[ "${line}" == *=* ]]; then P["${line%%=*}"]="${line#*=}"; fi
done <<<"${p_out}"
if (( WRITES )); then
    hn="$(lc "${P[hostname]:-}")"; hn="${hn%%.*}"
    if [[ -z "${hn}" ]]; then
        say "refusing: --writes: ${R_HOST} gave no host name, so it cannot be shown not to be docker1."
        echo "${PROG}: refusing: --writes: the host gave no host name." >&2
        trap - EXIT
        rm -rf "${RUN_DIR}" "${COOKIE_DIR}"
        exit 2
    fi
    for p in $(prod_names); do
        if ! is_ip "${p}" && [[ "${hn}" == "$(lc "${p%%.*}")" ]]; then
            say "refusing: --writes: ${R_HOST} calls itself ${P[hostname]}, which is docker1 (${p})."
            echo "${PROG}: refusing: --writes: the host calls itself ${P[hostname]} (docker1)." >&2
            trap - EXIT
            rm -rf "${RUN_DIR}" "${COOKIE_DIR}"
            exit 2
        fi
    done
fi
proxy_secs() {  # Caddy duration (1m30s, 60s, 2m) -> seconds, or empty
    if [[ "$1" =~ ^(([0-9]+)h)?(([0-9]+)m)?(([0-9]+)s)?$ && -n "$1" ]]; then
        printf '%s' $(( 10#${BASH_REMATCH[2]:-0} * 3600 + 10#${BASH_REMATCH[4]:-0} * 60 + 10#${BASH_REMATCH[6]:-0} ))
    elif [[ "$1" =~ ^[0-9]+$ ]]; then printf '%s' "$1"
    fi
}
sample_host
param() {  # param VAR ENVNAME HOSTVALUE HOSTSRC DEFAULT
    if [[ -n "${!2:-}" ]]; then printf -v "$1" '%s' "${!2}"; printf -v "$1_SRC" '%s' "$2"
    elif [[ "$3" =~ ^[0-9]+$ ]] && (( $3 > 0 )); then printf -v "$1" '%s' "$3"; printf -v "$1_SRC" '%s' "$4"
    else printf -v "$1" '%s' "$5"; printf -v "$1_SRC" 'default'
    fi
}
lease_host="${L_PERIOD:-}"; lease_src="lease row"
if [[ ! "${lease_host}" =~ ^[0-9]+$ ]] || (( lease_host == 0 )); then lease_host="${P[opt.lease.seconds]:-}"; lease_src="host JAVA_OPTS"; fi
param LEASE DRILL_LEASE_SECONDS "${lease_host}" "${lease_src}" 30
param RENEW DRILL_RENEW_SECONDS "${P[opt.lease.renewSeconds]:-}" "host JAVA_OPTS" 10
param POLL DRILL_POLL_SECONDS "${P[opt.standby.pollSeconds]:-}" "host JAVA_OPTS" 1   # wikantik.ha.standby.pollSeconds default
param HOLD_MIN DRILL_HOLD_MINUTES "${P[opt.failover.holdMinutes]:-}" "host JAVA_OPTS" 30
param PROXY_HOLD DRILL_PROXY_HOLD_SECONDS "$(proxy_secs "${P[proxy_try]:-}")" "host Caddyfile" 60
say "parameters: lease ${LEASE} s (${LEASE_SRC}), renew ${RENEW} s (${RENEW_SRC}), poll ${POLL} s (${POLL_SRC}), hold window ${HOLD_MIN} min (${HOLD_MIN_SRC}), proxy hold ${PROXY_HOLD} s (${PROXY_HOLD_SRC})"

STOPPED=0
for d in "${DRILLS[@]}"; do
    DRILL="${d}"; D_FAILS=(); D_LINES=(); D_NOTE=""; D_ASSERT_READS=0; D_ASSERT_WRITES=0; D_STRICT_SAMPLES=0; CUR_DRILL=""
    stamp; D_T0="${NOW_MS}"
    if (( STOPPED )); then record "NOT RUN" "an earlier precondition was not met"; continue; fi
    say "=== ${d}"
    if ! precondition "${d}"; then
        say "precondition not met: ${PRE_WHY}"
        D_LINES+=("- precondition not met: ${PRE_WHY}")
        record PRECONDITION "${PRE_WHY}"
        STOPPED=1
        continue
    fi
    case "${d}" in
        release)        drill_release ;;
        rollback)       drill_rollback ;;
        kill)           drill_kill ;;
        pause)          drill_pause ;;
        dbrestart)      drill_dbrestart ;;
        hold)           drill_hold ;;
        stackrestart)   drill_stackrestart ;;
        reboot-prepare) drill_reboot_prepare ;;
        reboot-verify)  drill_reboot_verify ;;
    esac
    if (( ${#D_FAILS[@]} )); then record FAIL "${D_NOTE}"; else record PASS "${D_NOTE}"; fi
done
exit 0
