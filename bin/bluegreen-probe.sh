#!/usr/bin/env bash
#
# bin/bluegreen-probe.sh — read-only readiness probe of a Wikantik host over ssh.
#
# Usage: REMOTE_ENV_FILE=remote-x.env bin/bluegreen-probe.sh [--out DIR]
#
# Checks (each prints PASS, WARN or FAIL with the observed value):
#   Docker version; daemon.json shutdown-timeout and live-restore; systemd TimeoutStopSec of
#   docker; restart policy and stop grace period of the Wikantik containers; NTP
#   synchronisation; topology marker (.topology); free disk and available memory;
#   boot-to-first-lease-read from the slot logs (blue/green; the time between Tomcat's start
#   line and the first HA lease log line), or boot-to-health under a WARN "single mode".
#
# Verdict thresholds: FAIL for a restart policy other than always/unless-stopped, NTP not
# synchronised, under 5 GB free disk or under 1000 MB available memory; WARN for a daemon
# shutdown-timeout or container stop grace under 30 s, live-restore off, under 20 GB disk,
# under 2000 MB memory, or boot-to-first-lease-read over 120 s or unmeasurable.
#
# Nothing is written on the host: every remote command only reads. The report is printed and
# also written to DIR/probe-<host>-<UTC timestamp>.md (DIR defaults to the current folder).
#
# Configuration: REMOTE_ENV_FILE (default remote.env) as for bin/remote.sh; REMOTE_HOST,
# REMOTE_USER and REMOTE_REPO_DIR are used, and SSH_KEY / SSH_CONTROL_DIR when set.
#
# Exit codes:
#   0   every check PASS or WARN
#   1   at least one FAIL
#   2   could not probe (env file missing or incomplete, ssh failed)

set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${REPO_ROOT}"

print_help() { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; }

OUT_DIR="."
while (( $# )); do
    case "$1" in
        -h|--help) print_help; exit 0 ;;
        --out)
            if (( $# < 2 )); then echo "bluegreen-probe: --out needs a folder." >&2; exit 2; fi
            OUT_DIR="$2"; shift 2 ;;
        *) echo "bluegreen-probe: unknown argument: $1 (see --help)" >&2; exit 2 ;;
    esac
done

ENV_FILE="${REMOTE_ENV_FILE:-remote.env}"
if [[ ! -f "${ENV_FILE}" ]]; then
    echo "bluegreen-probe: ${ENV_FILE} not found in $(pwd)." >&2
    exit 2
fi
source_path="${ENV_FILE}"
case "${source_path}" in /*|*/*) ;; *) source_path="./${source_path}" ;; esac
set -a
# shellcheck source=/dev/null
. "${source_path}"
set +a
for v in REMOTE_HOST REMOTE_USER REMOTE_REPO_DIR; do
    if [[ -z "${!v:-}" ]]; then echo "bluegreen-probe: ${v} unset in ${ENV_FILE}." >&2; exit 2; fi
done
: "${SSH_CONTROL_DIR:=${HOME}/.ssh/cm}"

SSH_OPTS=(-o ControlMaster=auto -o "ControlPath=${SSH_CONTROL_DIR}/%C" -o ControlPersist=10m
          -o StrictHostKeyChecking=accept-new -o BatchMode=yes)
if [[ -n "${SSH_KEY:-}" ]]; then SSH_OPTS+=(-i "${SSH_KEY}"); fi

# rssh CMD — runs one read-only command on the host; sets RSSH_OUT and RSSH_RC (the remote status).
# ssh's own failure (255) ends the probe with exit 2.
RSSH_OUT=""; RSSH_RC=0
rssh() {
    RSSH_RC=0
    # shellcheck disable=SC2029  # the command is built on the client on purpose
    RSSH_OUT="$(ssh "${SSH_OPTS[@]}" "${REMOTE_USER}@${REMOTE_HOST}" "$1" 2>/dev/null)" || RSSH_RC=$?
    if (( RSSH_RC == 255 )); then
        echo "bluegreen-probe: ssh to ${REMOTE_USER}@${REMOTE_HOST} failed; nothing was probed." >&2
        exit 2
    fi
    return 0
}
# dssh CMD — like rssh for a docker command: a docker failure is "could not probe" (exit 2), never a verdict.
dssh() {
    rssh "$1"
    if (( RSSH_RC != 0 )); then
        echo "bluegreen-probe: docker did not answer on ${REMOTE_HOST} (status ${RSSH_RC}): ${1}" >&2
        exit 2
    fi
}

mkdir -p "${SSH_CONTROL_DIR}" && chmod 700 "${SSH_CONTROL_DIR}"
rssh true

LINES=()
NFAIL=0
# check LEVEL NAME VALUE
check() {
    local line
    line="$(printf '%-4s  %-28s %s' "$1" "$2" "$3")"
    LINES+=("${line}")
    if [[ "$1" == FAIL ]]; then NFAIL=$((NFAIL + 1)); fi
}

# 1 Docker version
dssh "docker version --format '{{.Server.Version}}' 2>/dev/null"
if [[ -n "${RSSH_OUT}" ]]; then check PASS "Docker version" "${RSSH_OUT}"; else check FAIL "Docker version" "empty answer"; fi

# 2 daemon.json
rssh "cat /etc/docker/daemon.json 2>/dev/null || echo '{}'"
daemon="${RSSH_OUT}"
st="$(grep -oE '"shutdown-timeout"[[:space:]]*:[[:space:]]*[0-9]+' <<<"${daemon}" | grep -oE '[0-9]+$' || true)"
if [[ -z "${st}" ]]; then
    check WARN "daemon shutdown-timeout" "not set (docker default 15 s)"
elif (( st >= 30 )); then
    check PASS "daemon shutdown-timeout" "${st} s"
else
    check WARN "daemon shutdown-timeout" "${st} s (under 30 s)"
fi
lr="$(grep -oE '"live-restore"[[:space:]]*:[[:space:]]*(true|false)' <<<"${daemon}" | grep -oE '(true|false)$' || true)"
if [[ "${lr}" == true ]]; then
    check PASS "daemon live-restore" "true"
else
    check WARN "daemon live-restore" "${lr:-not set}"
fi

# 3 systemd TimeoutStopSec for docker
rssh "systemctl show docker -p TimeoutStopUSec --value 2>/dev/null"
if [[ -n "${RSSH_OUT}" ]]; then check PASS "docker TimeoutStopSec" "${RSSH_OUT}"; else check WARN "docker TimeoutStopSec" "unreadable"; fi

# 4 topology (needed to know which containers to look at)
rssh "cat '${REMOTE_REPO_DIR}/.topology' 2>/dev/null || true"
topo="single"
if [[ "$(tr -d '[:space:]' <<<"${RSSH_OUT}")" == bluegreen ]]; then topo="bluegreen"; fi
check PASS "topology marker" "${topo}"

# 5 the stack's containers (compose labels: names are compose-generated, e.g. <project>-wikantik-blue-1),
# then restart policies and stop grace periods
dssh "docker ps -a --filter 'label=com.docker.compose.project.working_dir=${REMOTE_REPO_DIR}' --format '{{.Names}} {{.Label \"com.docker.compose.service\"}} {{.Label \"com.docker.compose.oneoff\"}}' 2>/dev/null"
declare -A SVC_OF=() NAME_OF=()
names=""
# Only the app services count (not db, proxy, backup, nor one-off `compose run` containers).
while read -r cname svc oneoff; do
    [[ -n "${cname:-}" && -n "${svc:-}" ]] || continue
    case "${svc}" in wikantik|wikantik-blue|wikantik-green) ;; *) continue ;; esac
    if [[ "${oneoff,,}" == true ]]; then continue; fi
    SVC_OF[${cname}]="${svc}"; NAME_OF[${svc}]="${cname}"; names+=" ${cname}"
done <<<"${RSSH_OUT}"
policies=""; graces=""; badpol=0; badgrace=0
if [[ -n "${names}" ]]; then
    dssh "docker inspect${names} --format '{{.Name}} {{.HostConfig.RestartPolicy.Name}} {{.Config.StopTimeout}}' 2>/dev/null"
    while read -r cname pol grace; do
        [[ -n "${cname:-}" ]] || continue
        cname="${cname#/}"
        label="${SVC_OF[${cname}]:-${cname}}"
        policies+="${label}=${pol} "
        graces+="${label}=${grace} "
        case "${pol}" in always|unless-stopped) ;; *) badpol=1 ;; esac
        if [[ ! "${grace}" =~ ^[0-9]+$ ]] || (( grace < 30 )); then badgrace=1; fi
    done <<<"${RSSH_OUT}"
fi
if [[ -z "${policies}" ]]; then
    check WARN "restart policies" "no containers of this compose project (${REMOTE_REPO_DIR}) found"
    check WARN "stop grace periods" "no containers of this compose project found"
else
    if (( badpol )); then check FAIL "restart policies" "${policies% } (want always or unless-stopped)"; else check PASS "restart policies" "${policies% }"; fi
    if (( badgrace )); then check WARN "stop grace periods" "${graces% } (docker inspect StopTimeout; want 30 s or more)"; else check PASS "stop grace periods" "${graces% }"; fi
fi

# 6 NTP
rssh "timedatectl show -p NTPSynchronized --value 2>/dev/null"
if [[ "${RSSH_OUT}" == yes ]]; then check PASS "NTP synchronized" "yes"
elif [[ "${RSSH_OUT}" == no ]]; then check FAIL "NTP synchronized" "no"
else check WARN "NTP synchronized" "unreadable (timedatectl gave '${RSSH_OUT}')"; fi

# 7 free disk, available memory
rssh "df -Pk '${REMOTE_REPO_DIR}' 2>/dev/null | awk 'NR==2{print \$4}'"
kb="${RSSH_OUT}"
if [[ "${kb}" =~ ^[0-9]+$ ]]; then
    gb=$((kb / 1024 / 1024))
    if (( gb < 5 )); then lvl=FAIL; elif (( gb < 20 )); then lvl=WARN; else lvl=PASS; fi
    check "${lvl}" "free disk" "${gb} GB free under ${REMOTE_REPO_DIR}"
else
    check WARN "free disk" "unreadable"
fi
rssh "free -m 2>/dev/null | awk '/^Mem:/{print \$7}'"
mb="${RSSH_OUT}"
if [[ "${mb}" =~ ^[0-9]+$ ]]; then
    if (( mb < 1000 )); then lvl=FAIL; elif (( mb < 2000 )); then lvl=WARN; else lvl=PASS; fi
    check "${lvl}" "available memory" "${mb} MB"
else
    check WARN "available memory" "unreadable"
fi

# 8 boot-to-first-lease-read (blue/green) or boot-to-health (single). Only the active slot's
# acquisition is measured: a standby logs no lease line until it takes the lease.
epoch_of() { date -u -d "$1" +%s.%N 2>/dev/null || true; }
# slot_logs SERVICE — the start and lease lines of the resolved container; exit 2 if docker fails.
slot_logs() {
    local c="${NAME_OF[$1]:-}"
    RSSH_OUT=""
    if [[ -z "${c}" ]]; then return 0; fi
    dssh "o=\$(docker logs --timestamps ${c} 2>&1) || exit 9; printf '%s\n' \"\${o}\" | grep -E 'Starting Servlet engine|Starting WikantikApplication|Started WikantikApplication in|Acquired the lease at epoch|Promoting at epoch|Server startup in' || true"
}
if [[ "${topo}" == bluegreen ]]; then
    figures=""; best=""
    for svc in wikantik-blue wikantik-green; do
        slot_logs "${svc}"
        s_ts=""; l_ts=""
        while read -r ts rest; do
            [[ -n "${ts:-}" ]] || continue
            # The first text is that of 2.9.26 and older.
            if [[ "${rest}" == *"Starting Servlet engine"* || "${rest}" == *"Starting WikantikApplication"* ]]; then s_ts="${ts}"; l_ts=""
            elif [[ -n "${s_ts}" && -z "${l_ts}" && "${rest}" =~ (lease\ at\ epoch|Promoting\ at\ epoch) ]]; then l_ts="${ts}"; fi
        done <<<"${RSSH_OUT}"
        secs=""
        if [[ -n "${s_ts}" && -n "${l_ts}" ]]; then
            s_e="$(epoch_of "${s_ts}")"; l_e="$(epoch_of "${l_ts}")"
            if [[ -n "${s_e}" && -n "${l_e}" ]]; then
                secs="$(awk -v a="${s_e}" -v b="${l_e}" 'BEGIN{d=b-a; if (d>=0) printf "%.1f", d}')"
            fi
        fi
        if [[ -z "${secs}" ]]; then
            figures+="${svc}=unmeasured "
        else
            figures+="${svc}=${secs}s "
            if [[ -z "${best}" ]] || awk -v a="${secs}" -v b="${best}" 'BEGIN{exit !(a>b)}'; then best="${secs}"; fi
        fi
    done
    note="only the active slot's acquisition is measured"
    if [[ -z "${best}" ]]; then
        check WARN "boot-to-first-lease-read" "${figures% } (no start and lease line pair; ${note})"
    elif awk -v a="${best}" 'BEGIN{exit !(a>120)}'; then
        check WARN "boot-to-first-lease-read" "${figures% } (over 120 s; ${note})"
    else
        check PASS "boot-to-first-lease-read" "${figures% } (${note})"
    fi
else
    slot_logs wikantik
    startup="$(grep -m1 -oE 'Server startup in \[?[0-9]+\]? milliseconds|Started WikantikApplication in [0-9.]+ seconds' <<<"${RSSH_OUT}" || true)"
    check WARN "boot-to-first-lease-read" "single mode: boot-to-health only; the log reports '${startup:-unmeasured}'"
fi

# report
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "${OUT_DIR}"
REPORT="${OUT_DIR}/probe-${REMOTE_HOST}-${STAMP}.md"
{
    echo "# Blue/green host probe: ${REMOTE_HOST}"
    echo
    echo "Taken ${STAMP} (UTC), read-only."
    echo
    echo '```'
    printf '%s\n' "${LINES[@]}"
    echo '```'
} > "${REPORT}"
printf '%s\n' "${LINES[@]}"
echo "report: ${REPORT}"

if (( NFAIL > 0 )); then exit 1; fi
exit 0
