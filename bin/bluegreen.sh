#!/usr/bin/env bash
#
# bin/bluegreen.sh — the blue/green topology of a Wikantik deployment host: two lease-mode app
# containers ("slots", wikantik-blue and wikantik-green) behind a Caddy proxy, or the single
# `wikantik` container. The one place that changes the topology. Runs in the compose project
# folder; bin/remote.sh ships it and calls it over ssh, and an operator may run it on the host.
# Design: docs/superpowers/specs/2026-12-04-blue-green-stage-d-design.md, section D4.
#
# Usage: bin/bluegreen.sh [--project-dir DIR] SUBCOMMAND
#
# Subcommands:
#   status [--json]   topology; per slot: container state, image version, health, role;
#                     the lease row; the proxy's state (read-only)
#   active            print the active slot's service name, or fail
#   spare             print the healthy standby beside the active slot, or fail
#   enable            single -> blue/green (downtime about 20 s: a drain plus a promotion)
#   disable           blue/green -> single (downtime about 90 s; the single container
#                     rebuilds its indexes from scratch)
#   release IMAGE     start IMAGE in the spare slot as the standby, hand over to it, and keep
#                     the old version warm as the spare
#   rollback          hand over to the spare; the vacated slot becomes a spare on the new
#                     active's image
#   reset-lease       after a database restore, with no slot running: clear the hold and mark
#                     the lease released (refused while a slot container runs)
#   clear-hold        clear the hold on the database with the statement the app's own
#                     DELETE /admin/ha/hold runs (that route needs an active slot; this does
#                     not), resetting the hold window too; refused while the single wikantik container runs
#                     beside a slot container (an interrupted enable: remove the slot first,
#                     bin/bluegreen.sh disable, never clear the hold)
#
# Options:
#   --project-dir DIR   the compose project folder (default: the folder above this script)
#   -h, --help          this help
#
# Environment (whole seconds):
#   HEALTH_TIMEOUT        a container's health after a start (default 300)
#   READY_TIMEOUT         a planned handover: the new slot answering readiness 200 (default 60)
#   LEASE_SECONDS         the app's lease period (default 30). When the held lease row shows another
#                         (expires - renewed), a WARN says so and the run uses the row's period: the
#                         row is authoritative. A wait that includes a JVM boot allows HEALTH_TIMEOUT +
#                         2 x LEASE_SECONDS; a handover allows READY_TIMEOUT + 2 x LEASE_SECONDS (a
#                         lease that was not released must expire first)
#   PROMOTE_TIMEOUT       how long a handover waits for the new slot to become active, counted from
#                         the moment it is first seen holding the lease (default 60; promotion
#                         normally takes under 10 s)
#   BLUEGREEN_LOCK_WAIT   seconds a changing run waits for the lock (default 5)
#   BLUEGREEN_POLL        seconds between polls (default 2; fractions allowed)
#   COMPOSE_PROJECT_NAME  honoured, as docker compose itself does
#
# The topology marker is the file .topology in the project folder: `bluegreen`, or absent for
# single. Every step line is also appended, timestamped, to .bluegreen.log there (over 1 MiB at
# the start of a run that changes something, it moves to .bluegreen.log.1). Compose runs
# with docker-compose.yml, docker-compose.prod.yml and docker-compose.bluegreen.yml. The lease
# row is read and written with psql inside the db container, as that container's own
# POSTGRES_USER: no credential passes through this script. A dropped caller (ssh hang-up, a
# closed pipe) does not stop a command half-way.
#
# One run at a time: enable, disable, release, rollback, reset-lease and clear-hold hold an exclusive lock on
# .bluegreen.lock in the project folder for the whole run; they wait BLUEGREEN_LOCK_WAIT seconds
# for it (long enough for a reader's brief probe) and refuse (exit 1) when another run still holds
# it. status, active and spare never hold it and never wait for it.
#
# Safety rules:
#   - a slot image must support lease mode (label com.wikantik.ha.lease-supported=true, or a
#     release version X.Y.Z at or above 2.8.17) before any slot starts;
#   - the one-writer rule: a slot answering readiness 200 beside the active one is removed at
#     once and the command fails. Every subcommand but status enforces it, active and spare
#     included: they may remove a second writer (but not while another run holds the lock:
#     then they only report it);
#   - a container that must stay down is removed, never left stopped (restart: always would bring
#     it back on a daemon restart);
#   - a lease row still held by a container this script removed is marked released, conditional
#     on that holder and epoch, so the next slot takes it as a planned handover.
# A WARN line marks a degraded but working result (exit 0); every failure exits 1 and says what
# state the deployment is in.
#
# Exit codes:
#   0   success
#   1   refused, or failed (see the last lines for what was restored)
#   2   usage error

set -euo pipefail

# The caller may vanish (an ssh session that drops). A command must still run to its end or to
# its own failure path: half a handover is worse than either.
trap '' HUP PIPE

PROG="bluegreen.sh"
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-300}"
READY_TIMEOUT="${READY_TIMEOUT:-60}"
LEASE_SECONDS="${LEASE_SECONDS:-30}"
PROMOTE_TIMEOUT="${PROMOTE_TIMEOUT:-60}"
LOCK_WAIT="${BLUEGREEN_LOCK_WAIT:-5}"
POLL="${BLUEGREEN_POLL:-2}"
BOOT_TIMEOUT=0       # set by validate_env: HEALTH_TIMEOUT + 2 x LEASE_SECONDS
TAKEOVER_TIMEOUT=0   # set by validate_env: READY_TIMEOUT + 2 x LEASE_SECONDS
LOCK_FILE=".bluegreen.lock"
LOG_MAX_BYTES=1048576
NO_REMOVE=0          # 1 in a read-only run while another run holds the lock: report, never remove

SLOTS=(wikantik-blue wikantik-green)
SUPPORT_LABEL="com.wikantik.ha.lease-supported"
VERSION_LABEL="org.opencontainers.image.version"
COMPOSE_FILES=(docker-compose.yml docker-compose.prod.yml docker-compose.bluegreen.yml)
# The same compose command as `dc`, spelled out for the by-hand recovery steps that messages tell an operator to run.
COMPOSE_HINT="docker compose -f ${COMPOSE_FILES[0]} -f ${COMPOSE_FILES[1]} -f ${COMPOSE_FILES[2]}"

# The lease row (migration V101). Clearing the hold is the app's own statement (JdbcLeaseStore
# SET_HOLD with false): the hold window resets only when the hold was set. `hold` on the right is
# the old value.
SQL_SELECT="SELECT coalesce(holder, ''), epoch, released, hold, coalesce(holder_version, ''), expires FROM ha_lease WHERE name = 'active'"
SQL_SET_HOLD="UPDATE ha_lease SET hold = true WHERE name = 'active' RETURNING hold"
SQL_CLEAR_HOLD="UPDATE ha_lease SET hold = false, last_unplanned_takeover = CASE WHEN hold THEN NULL ELSE last_unplanned_takeover END WHERE name = 'active' RETURNING hold"
# enable step 5 only: the same, and a released row's release instant (expires) and renewed are re-stamped.
# Blue has already read the row, so to it this is a release that came after its first read, a planned
# handover taken at once, never the young-version wait a reboot gets (spec D3.2); re-stamping renewed keeps
# a Postgres restart during the single-mode period from making the row look stack-restarted.
SQL_CLEAR_HOLD_HANDOVER="UPDATE ha_lease SET hold = false, last_unplanned_takeover = CASE WHEN hold THEN NULL ELSE last_unplanned_takeover END, expires = CASE WHEN released THEN now() ELSE expires END, renewed = CASE WHEN released THEN now() ELSE renewed END WHERE name = 'active' RETURNING hold"
SQL_RESET_LEASE="UPDATE ha_lease SET hold = false, released = true WHERE name = 'active' RETURNING released"

# ---------- output ----------
# Every line goes to the terminal when there is one (a write error is ignored: the caller may be
# gone) and, once the project folder is known, to .bluegreen.log with a timestamp.

LOG_FILE=""

emit() {  # emit FD LINE
    local fd="$1"; shift
    if [[ -n "${LOG_FILE}" ]]; then
        printf '%(%Y-%m-%dT%H:%M:%S%z)T %s\n' -1 "$*" >> "${LOG_FILE}" 2>/dev/null || true
    fi
    if [[ "${fd}" == 2 ]]; then
        printf '%s\n' "$*" >&2 2>/dev/null || true
    else
        printf '%s\n' "$*" 2>/dev/null || true
    fi
}
say()   { emit 1 "${PROG}: $*"; }
warn()  { emit 2 "${PROG}: WARN $*"; }
err()   { emit 2 "${PROG}: ERROR $*"; }
die()   { emit 2 "${PROG}: $*"; exit 1; }
usage() { emit 2 "${PROG}: $*"; emit 2 "${PROG}: see bin/bluegreen.sh --help"; exit 2; }
put()   { printf '%s\n' "$@" 2>/dev/null || true; }   # a result on stdout (status, active, spare)

print_help() {
    awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0" 2>/dev/null || true
}

# quiet CMD… — run CMD, showing (and logging) its output only when it fails.
quiet() {
    local out rc=0 line
    out="$("$@" 2>&1)" || rc=$?
    if (( rc != 0 )) && [[ -n "${out}" ]]; then
        while IFS= read -r line; do emit 2 "    ${line}"; done <<<"${out}"
    fi
    return "${rc}"
}

validate_env() {
    local name
    for name in HEALTH_TIMEOUT READY_TIMEOUT LEASE_SECONDS PROMOTE_TIMEOUT; do
        [[ "${!name}" =~ ^[0-9]+$ ]] || usage "${name} must be a whole number of seconds, not '${!name}'."
    done
    [[ "${POLL}" =~ ^[0-9]+(\.[0-9]+)?$ ]] || usage "BLUEGREEN_POLL must be a number of seconds, not '${POLL}'."
    [[ "${LOCK_WAIT}" =~ ^[0-9]+$ ]] || usage "BLUEGREEN_LOCK_WAIT must be a whole number of seconds, not '${LOCK_WAIT}'."
    size_waits
}

# size_waits — the allowances that depend on LEASE_SECONDS.
size_waits() {
    BOOT_TIMEOUT=$((10#${HEALTH_TIMEOUT} + 2 * 10#${LEASE_SECONDS}))
    TAKEOVER_TIMEOUT=$((10#${READY_TIMEOUT} + 2 * 10#${LEASE_SECONDS}))
}

# ---------- one run at a time ----------

# take_lock — for a run that changes something: an exclusive lock on .bluegreen.lock, held on fd 9
# until the script exits. It waits LOCK_WAIT seconds, so a reader's brief shared probe can never make
# a release fail; refuse when another run still holds it.
take_lock() {
    command -v flock >/dev/null 2>&1 || die "flock (util-linux) is required to keep two runs apart; nothing was changed."
    if ! exec 9>>"${LOCK_FILE}"; then die "cannot open ${PWD}/${LOCK_FILE}; nothing was changed."; fi
    flock -w "${LOCK_WAIT}" -x 9 || die "another bluegreen.sh run holds the lock (see .bluegreen.log); nothing was changed."
}

# lock_is_free — for a read-only run: is no other run changing things? Never holds the lock (a
# read-only run must never make a release wait or fail).
lock_is_free() {
    command -v flock >/dev/null 2>&1 || return 0
    if ! exec 8>>"${LOCK_FILE}"; then return 0; fi
    if flock -n -s 8; then
        flock -u 8 || true
        exec 8>&-
        return 0
    fi
    exec 8>&-
    return 1
}

# rotate_log — under the lock: keep one older generation of .bluegreen.log.
rotate_log() {
    local size
    [[ -f "${LOG_FILE}" ]] || return 0
    size="$(wc -c < "${LOG_FILE}" 2>/dev/null)" || return 0
    if (( size > LOG_MAX_BYTES )); then mv -f "${LOG_FILE}" "${LOG_FILE}.1" 2>/dev/null || true; fi
}

# ---------- compose, containers, images ----------

dc() { docker compose -f "${COMPOSE_FILES[0]}" -f "${COMPOSE_FILES[1]}" -f "${COMPOSE_FILES[2]}" "$@"; }

slot_tag()   { echo "wikantik:${1#wikantik-}"; }
other_slot() { if [[ "$1" == wikantik-blue ]]; then echo wikantik-green; else echo wikantik-blue; fi; }

topology() {
    local t=""
    if [[ -f .topology ]]; then t="$(tr -d '[:space:]' < .topology)"; fi
    if [[ "${t}" == bluegreen ]]; then echo bluegreen; else echo single; fi
}

# ctr_info SVC — sets C_ID, C_STATE (absent | running | exited | restarting | … | unknown) and
# C_IMAGE (image id). Never exits: when docker cannot answer, the state is `unknown` (reported once
# per container), which every caller treats as "not known to be gone, not known to be running", so
# a restore path goes on and reports what it could not do.
declare -A CTR_ERR_SEEN=()
ctr_info() {
    local out info
    C_ID=""
    C_STATE=absent
    C_IMAGE=""
    if ! out="$(dc ps -a -q "$1" 2>/dev/null)"; then
        C_STATE=unknown
        if [[ -z "${CTR_ERR_SEEN[$1]:-}" ]]; then
            CTR_ERR_SEEN[$1]=1
            err "cannot list the $1 container (docker compose ps failed); its state is unknown."
        fi
        return 0
    fi
    C_ID="${out%%$'\n'*}"
    if [[ -z "${C_ID}" ]]; then return 0; fi
    if ! info="$(docker inspect -f '{{.State.Status}} {{.Image}}' "${C_ID}" 2>/dev/null)"; then
        C_STATE=unknown
        if [[ -z "${CTR_ERR_SEEN[$1]:-}" ]]; then
            CTR_ERR_SEEN[$1]=1
            err "cannot inspect the $1 container ${C_ID}; its state is unknown."
        fi
        return 0
    fi
    C_STATE="${info%% *}"
    C_IMAGE="${info#* }"
}

# image_id REF — the image id REF names; fails when there is no such image.
image_id() { docker image inspect -f '{{.Id}}' "$1" 2>/dev/null; }

# version_of REF — the image's release version label, or empty.
version_of() {
    local v
    v="$(docker image inspect -f "{{index .Config.Labels \"${VERSION_LABEL}\"}}" "$1" 2>/dev/null)" || v=""
    if [[ "${v}" == '<no value>' ]]; then v=""; fi
    echo "${v}"
}

# lease_capable REF — may REF run as a slot? The support label, or a release X.Y.Z >= 2.8.17.
# An image without either would start in single mode: a second writer that the proxy would route
# to within seconds. Sets WHY when it may not.
lease_capable() {
    local out sup ver
    WHY=""
    out="$(docker image inspect -f "{{index .Config.Labels \"${SUPPORT_LABEL}\"}}|{{index .Config.Labels \"${VERSION_LABEL}\"}}" "$1" 2>/dev/null)" \
        || { WHY="there is no image $1"; return 1; }
    sup="${out%%|*}"
    ver="${out#*|}"
    if [[ "${ver}" == '<no value>' ]]; then ver=""; fi
    if [[ "${sup}" == true ]]; then return 0; fi
    if [[ "${ver}" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]]; then
        local a=$((10#${BASH_REMATCH[1]})) b=$((10#${BASH_REMATCH[2]})) c=$((10#${BASH_REMATCH[3]}))
        if (( a > 2 || (a == 2 && (b > 8 || (b == 8 && c >= 17))) )); then return 0; fi
        WHY="its version ${ver} is below 2.8.17, the first release with lease mode"
        return 1
    fi
    WHY="it has no ${SUPPORT_LABEL}=true label and its version '${ver:-none}' is not a release X.Y.Z"
    return 1
}

up_svc()  { quiet dc up -d --no-deps "$@"; }

# remove_svc SVC — stop (graceful: an active slot's drain runs), then remove. Fails when a container
# is left (or its state is unknown), which the caller must treat as a failure: a stopped container
# returns on a daemon restart.
remove_svc() {
    quiet dc stop "$1" || warn "stopping $1 failed; removing it anyway."
    quiet dc rm -s -f "$1" || true
    ctr_info "$1"
    if [[ "${C_STATE}" != absent ]]; then
        err "$1 could not be removed (it is ${C_STATE})."
        return 1
    fi
}

# ---------- probes ----------

# probe SVC — sets P_HEALTH and P_READY (HTTP codes; 000 when there is no answer), P_ROLE (the role in
# the readiness answer, if any) and the C_* of ctr_info. Asks from inside the container: a standby
# answers 503 on every other path, and only the proxy publishes a port.
probe() {
    local out code body
    P_HEALTH=000
    P_READY=000
    P_ROLE=""
    ctr_info "$1"
    if [[ "${C_STATE}" != running ]]; then return 0; fi
    out="$(docker exec "${C_ID}" curl -s -o /dev/null -m 5 -w '%{http_code}' http://localhost:8080/api/health 2>/dev/null)" || true
    if [[ "${out}" =~ ^[0-9]{3}$ ]]; then P_HEALTH="${out}"; fi
    out="$(docker exec "${C_ID}" curl -s -m 5 -w '\n%{http_code}' http://localhost:8080/api/health/ready 2>/dev/null)" || true
    code="${out##*$'\n'}"
    if [[ "${code}" =~ ^[0-9]{3}$ ]]; then P_READY="${code}"; fi
    if [[ "${out}" == *$'\n'* ]]; then
        body="${out%$'\n'*}"
        if [[ "${body}" =~ \"role\"[[:space:]]*:[[:space:]]*\"([a-z]+)\" ]]; then P_ROLE="${BASH_REMATCH[1]}"; fi
    fi
}

# A healthy standby: /api/health 200 and readiness 503 with role standby (after probe).
is_healthy_standby() { [[ "${P_HEALTH}" == 200 && "${P_READY}" == 503 && "${P_ROLE}" == standby ]]; }

describe_probe() {  # after probe SVC
    if [[ "${C_STATE}" != running ]]; then echo "its container is ${C_STATE}"; return; fi
    echo "health ${P_HEALTH}, readiness ${P_READY}${P_ROLE:+ (role ${P_ROLE})}"
}

check_ready()   { probe "$1"; [[ "${P_READY}" == 200 ]]; }
check_healthy() { probe "$1"; [[ "${P_HEALTH}" == 200 ]]; }

# poll_until TIMEOUT CHECK… — run CHECK until it succeeds (0) or TIMEOUT seconds have passed (1).
poll_until() {
    local timeout="$1"; shift
    local deadline=$((SECONDS + timeout))
    while true; do
        if "$@"; then return 0; fi
        if (( SECONDS >= deadline )); then return 1; fi
        sleep "${POLL}"
    done
}

# ---------- the lease row ----------

# psql_db SQL — one statement in the db container, as the container's own POSTGRES_USER.
psql_db() {
    # shellcheck disable=SC2016  # expanded inside the db container, never here
    dc exec -T db sh -c 'exec psql -X -q -v ON_ERROR_STOP=1 -At -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "$1"' psql "$1" </dev/null
}

# lease_read — sets L_HOLDER L_EPOCH L_RELEASED L_HOLD (t/f) L_VERSION L_EXPIRES; fails when unreadable.
lease_read() {
    local out
    out="$(psql_db "${SQL_SELECT}" 2>/dev/null)" || return 1
    out="${out%%$'\n'*}"
    [[ "${out}" == *'|'*'|'*'|'*'|'*'|'* ]] || return 1
    IFS='|' read -r L_HOLDER L_EPOCH L_RELEASED L_HOLD L_VERSION L_EXPIRES <<<"${out}"
}

lease_update() {  # lease_update SQL WANT — run an UPDATE … RETURNING; fails unless a row returned WANT
    local out rc=0 line
    out="$(psql_db "$1" 2>&1)" || rc=$?
    if (( rc != 0 )); then
        while IFS= read -r line; do emit 2 "    ${line}"; done <<<"${out}"
        return 1
    fi
    [[ $'\n'"${out}"$'\n' == *$'\n'"$2"$'\n'* ]]
}
set_hold()   { lease_update "${SQL_SET_HOLD}" t; }
clear_hold() { lease_update "${SQL_CLEAR_HOLD}" f; }
clear_hold_handover() { lease_update "${SQL_CLEAR_HOLD_HANDOVER}" f; }

# holds_lease_row SVC — does the lease row name SVC's slot as the holder (and not released)?
holds_lease_row() {
    lease_read && [[ "${L_RELEASED}" == f && "${L_HOLDER}" == "${1#wikantik-}-"* ]]
}

# release_gone_holder SLOT… — call only when the containers of SLOT… are gone or stopped. If the row
# is still held by one of them (its drain did not release it: the hold was set, it was still
# promoting, or its stop timed out), mark it released — conditional on the holder and epoch read
# just now, so a slot that took it meanwhile is never touched; the hold is left as it is. The next
# slot then takes it as a planned handover: no wait for expiry and no last_unplanned_takeover. A
# young slot on another version than the row's holder_version still waits one extra lease (the
# reboot rule: the release came before it first read the row). Never fails the command: without it
# the row frees itself on expiry.
release_gone_holder() {
    local s owner=""
    if ! lease_read; then
        warn "cannot read the lease row; a removed holder keeps it until it expires (up to ${LEASE_SECONDS}s)."
        return 0
    fi
    if [[ "${L_RELEASED}" != f || -z "${L_HOLDER}" ]]; then return 0; fi
    for s in "$@"; do
        if [[ "${L_HOLDER}" == "${s#wikantik-}-"* ]]; then owner="${s}"; fi
    done
    if [[ -z "${owner}" ]]; then return 0; fi
    if [[ ! "${L_HOLDER}" =~ ^[A-Za-z0-9._-]+$ || ! "${L_EPOCH}" =~ ^[0-9]+$ ]]; then
        warn "the lease row names '${L_HOLDER}' at epoch '${L_EPOCH}'; not releasing it (it frees itself on expiry)."
        return 0
    fi
    say "    releasing the lease row that ${owner}'s removed container still holds (${L_HOLDER}, epoch ${L_EPOCH})."
    if ! quiet psql_db "UPDATE ha_lease SET holder = NULL, released = true, expires = now() WHERE name = 'active' AND holder = '${L_HOLDER}' AND epoch = ${L_EPOCH} RETURNING released"; then
        warn "could not release the lease row; it frees itself when it expires (up to ${LEASE_SECONDS}s)."
    fi
    return 0
}

# check_lease_period — when the held lease row shows a period other than LEASE_SECONDS (acquire and
# renew both set expires = now() + period, renewed = now()), WARN and size this run's waits for the
# row's period: the row is authoritative. The app exposes it nowhere else without credentials.
check_lease_period() {
    local period
    period="$(psql_db "SELECT round(extract(epoch FROM expires - renewed)) FROM ha_lease WHERE name = 'active' AND NOT released AND holder IS NOT NULL" 2>/dev/null)" || return 0
    period="${period%%$'\n'*}"
    [[ "${period}" =~ ^[0-9]+$ ]] || return 0
    if (( 10#${period} != 10#${LEASE_SECONDS} )); then
        warn "the lease row shows a lease period of ${period}s, but LEASE_SECONDS is ${LEASE_SECONDS}; this run uses ${period}s (set LEASE_SECONDS=${period} to silence this)."
        LEASE_SECONDS=$((10#${period}))
        size_waits
    fi
    return 0
}

# ---------- finding the active slot ----------

# find_active — sets ACTIVE to the slot answering readiness 200, or empty. When both answer 200 (two
# writers), every one that does not hold the lease is removed at once and the command fails.
find_active() {
    ACTIVE=""
    local s ready=() keep="" removed=()
    for s in "${SLOTS[@]}"; do
        probe "${s}"
        if [[ "${P_READY}" == 200 ]]; then ready+=("${s}"); fi
    done
    if (( ${#ready[@]} == 1 )); then ACTIVE="${ready[0]}"; fi
    if (( ${#ready[@]} < 2 )); then return 0; fi
    for s in "${ready[@]}"; do
        if holds_lease_row "${s}"; then keep="${s}"; fi
    done
    if (( NO_REMOVE )); then
        die "two slots answer readiness 200 (two writers); ${keep:-no slot} holds the lease. Not removing either: another bluegreen.sh run holds the lock (see .bluegreen.log). Check: bin/bluegreen.sh status"
    fi
    for s in "${ready[@]}"; do
        if [[ "${s}" == "${keep}" ]]; then continue; fi
        err "${s} answers readiness 200 beside another slot but does not hold the lease: removing it now."
        if remove_svc "${s}"; then removed+=("${s}"); fi
    done
    die "two slots answered readiness 200 (two writers); removed ${removed[*]:-nothing}. ${keep:-No slot} holds the lease. Check: bin/bluegreen.sh status"
}

# wait_standby SVC TIMEOUT — wait for SVC to become a healthy standby. Sets WAITED:
#   standby   it is one
#   timeout   it never became one (it is left as it is)
#   rogue     it answered readiness 200 without holding the lease, beside the container that
#             writes: it has been removed already
#   active    it took the lease rightfully (the other container lost it during the wait)
wait_standby() {
    local svc="$1" deadline=$((SECONDS + $2))
    while true; do
        probe "${svc}"
        if is_healthy_standby; then WAITED=standby; return 0; fi
        if [[ "${P_READY}" == 200 ]]; then
            if holds_lease_row "${svc}"; then WAITED=active; return 0; fi
            err "${svc} answers readiness 200 but does not hold the lease (it is not a lease-mode standby): removing it now."
            if ! remove_svc "${svc}"; then
                die "${svc} answers readiness 200 beside the active container and could NOT be removed: two writers. Remove it by hand: ${COMPOSE_HINT} rm -s -f ${svc}"
            fi
            WAITED=rogue
            return 0
        fi
        if (( SECONDS >= deadline )); then WAITED=timeout; return 0; fi
        sleep "${POLL}"
    done
}

# wait_takeover SVC — wait for SVC to take the lease and answer readiness 200 after a handover.
# Two clocks: SVC must take the lease within TAKEOVER_TIMEOUT (READY_TIMEOUT + 2 x LEASE_SECONDS, so
# a lease that was not released can expire first), and once it is first seen holding the lease it has
# PROMOTE_TIMEOUT from that moment to become active. While a slot is stuck promoting the wiki has no
# active container, so that window is not stretched by the takeover allowance.
wait_takeover() {
    local svc="$1" start=${SECONDS} held_since=""
    while true; do
        probe "${svc}"
        if [[ "${P_READY}" == 200 ]]; then return 0; fi
        if holds_lease_row "${svc}"; then
            if [[ -z "${held_since}" ]]; then
                held_since=${SECONDS}
                say "    ${svc} holds the lease; giving it up to ${PROMOTE_TIMEOUT}s to become active."
            fi
            if (( SECONDS - held_since >= 10#${PROMOTE_TIMEOUT} )); then return 1; fi
        else
            held_since=""
            if (( SECONDS - start >= TAKEOVER_TIMEOUT )); then return 1; fi
        fi
        sleep "${POLL}"
    done
}

# recover_handover NEW OLD HOW SPARE_IMAGE WHY — a handover to NEW failed after OLD was stopped
# (HOW=start: release) or removed (HOW=up: rollback). NEW may hold the lease forever (stuck
# promoting), so OLD can only come back once NEW is gone:
#   1. remove NEW (and verify it is gone); 2. verify OLD is not running — otherwise start nothing;
#   3. release the row if NEW's container still holds it (conditional on holder and epoch);
#   4. bring OLD back and wait (boot budget) for it to become active;
#   5. put SPARE_IMAGE back into NEW's slot as the spare.
# Always exits 1, saying what state the deployment is in.
recover_handover() {
    local new="$1" old="$2" how="$3" spare_image="$4" why="$5" new_tag spare_note
    new_tag="$(slot_tag "${new}")"
    say "recovering: removing ${new}, then bringing ${old} back."
    if ! remove_svc "${new}"; then
        die "${why}. ${new} could NOT be removed, so ${old} was NOT started (two writers). See bin/bluegreen.sh status."
    fi
    ctr_info "${old}"
    case "${C_STATE}" in
        absent|exited|created|dead) ;;
        running)
            probe "${old}"
            if [[ "${P_READY}" == 200 ]]; then
                die "${why}. ${new} was removed; ${old} is still running and active (its stop did not finish; it is serving), so nothing was started. The spare slot ${new} is empty; see bin/bluegreen.sh status."
            fi
            die "${why}. ${new} was removed; ${old} is still running but not active ($(describe_probe)): its stop did not finish, so nothing was started and no slot is active. See bin/bluegreen.sh status." ;;
        *) die "${why}. ${new} was removed, but ${old} is ${C_STATE} (its stop did not finish), so nothing was started. The spare slot ${new} is empty; see bin/bluegreen.sh status." ;;
    esac
    # Neither container runs now: release the row if either still holds it (the new slot stuck
    # promoting, or the old one whose stop timed out), so the old one comes back by a planned handover.
    release_gone_holder "${new}" "${old}"
    if [[ "${how}" == start ]]; then
        quiet dc start "${old}" || err "could not start ${old} again."
    else
        up_svc "${old}" || err "could not create ${old} again from $(slot_tag "${old}")."
    fi
    say "waiting up to ${BOOT_TIMEOUT}s for ${old} to become active."
    if ! poll_until "${BOOT_TIMEOUT}" check_ready "${old}"; then
        local seen; seen="$(describe_probe)"
        if lease_read && [[ "${L_HOLD}" == t ]]; then
            die "${why}. ${new} was removed and ${old} started again, but the hold is set; no slot will take over until it is cleared (bin/bluegreen.sh clear-hold, after checking why it was set). The spare slot ${new} is empty."
        fi
        die "${why}. ${new} was removed and ${old} started again, but it did not become active within ${BOOT_TIMEOUT}s (${seen}): no slot is active. The spare slot ${new} is empty; see bin/bluegreen.sh status."
    fi
    say "${old} is active again; putting ${new} back on its previous image as the spare."
    spare_note="the spare slot ${new} is empty (no previous image)"
    if [[ -n "${spare_image}" ]]; then
        if [[ "$(image_id "${new_tag}" || true)" != "${spare_image}" ]]; then
            quiet docker tag "${spare_image}" "${new_tag}" || err "could not point ${new_tag} back at ${spare_image}."
        fi
        if up_svc --force-recreate "${new}"; then
            wait_standby "${new}" "${BOOT_TIMEOUT}"
            case "${WAITED}" in
                standby) spare_note="${new} is the spare again, on its previous image" ;;
                rogue)   spare_note="${new} answered readiness 200 beside ${old} and was removed: there is no spare" ;;
                active)  spare_note="${new} took the lease from ${old}; see bin/bluegreen.sh status" ;;
                *)       spare_note="${new} was recreated on its previous image but is not a healthy standby ($(describe_probe))" ;;
            esac
        else
            spare_note="${new} could not be recreated: there is no spare"
        fi
    fi
    die "${why}. Recovered: ${old} is active; ${spare_note}."
}

# ---------- enable ----------

ENABLE_IMAGE=""

# enable_undo_blue WHY — step 3 failed: the single container never stopped. The hold is cleared only
# once wikantik-blue is verified gone: cleared beside a blue still there (or of unknown state), blue
# would take the free lease and turn active beside the single container, two writers.
enable_undo_blue() {
    local ok=1
    say "removing wikantik-blue and clearing the hold; the single container keeps serving."
    if ! remove_svc wikantik-blue; then
        die "enable failed: $1. wikantik-blue could NOT be removed, so the hold stays set (cleared, wikantik-blue would take the lease beside the single wikantik container: two writers); wikantik never stopped and serves. Remove it by hand: ${COMPOSE_HINT} rm -s -f wikantik-blue; then, with no slot container left, clear the hold: bin/bluegreen.sh clear-hold"
    fi
    clear_hold || { err "could not clear the hold; clear it with: bin/bluegreen.sh clear-hold"; ok=0; }
    (( ok )) || die "enable failed: $1. Restoring was incomplete (see above); wikantik never stopped."
    die "enable failed: $1. wikantik-blue removed, hold cleared; wikantik never stopped."
}

# enable_restore_single WHY — after the single container was stopped: back to one container.
enable_restore_single() {
    local ok=1
    say "restoring the single topology: removing wikantik-blue and the proxy, starting wikantik again."
    if ! remove_svc wikantik-blue; then
        die "enable failed: $1. wikantik-blue could NOT be removed, so wikantik was NOT started again (it would be a second writer). The proxy and the hold are as they were; see bin/bluegreen.sh status."
    fi
    release_gone_holder wikantik-blue   # no slot container exists now
    remove_svc proxy || ok=0
    if [[ "$(image_id wikantik:latest || true)" != "${ENABLE_IMAGE}" ]]; then
        quiet docker tag "${ENABLE_IMAGE}" wikantik:latest || ok=0
    fi
    if (( ok )); then
        up_svc wikantik || { err "could not start wikantik."; ok=0; }
    else
        err "the proxy could not be removed, so wikantik was NOT started (both publish port 8080)."
    fi
    clear_hold || { err "could not clear the hold; clear it with: bin/bluegreen.sh clear-hold"; ok=0; }
    if (( ok )); then
        say "waiting up to ${HEALTH_TIMEOUT}s for wikantik to be healthy."
        poll_until "${HEALTH_TIMEOUT}" check_healthy wikantik || { err "wikantik is not healthy ($(describe_probe))."; ok=0; }
    fi
    (( ok )) || die "enable failed: $1. Restoring the single topology was incomplete (see above); the topology marker still says single."
    die "enable failed: $1. Back to the single topology: wikantik serves, the slots and the proxy are removed, the hold is cleared."
}

cmd_enable() {
    local s
    [[ "$(topology)" == single ]] || die "the topology is already blue/green (.topology); nothing to enable."
    for s in "${SLOTS[@]}" proxy; do
        ctr_info "${s}"
        if [[ "${C_STATE}" != absent ]]; then
            die "a ${s} container exists (${C_STATE}) although the topology is single; refusing. Remove it first: ${COMPOSE_HINT} rm -s -f ${s}"
        fi
    done
    ctr_info wikantik
    [[ "${C_STATE}" == running ]] || die "no running wikantik container (${C_STATE}); enable switches a running single topology."
    ENABLE_IMAGE="${C_IMAGE}"

    say "1/7 checking that the running wikantik image ($(version_of "${ENABLE_IMAGE}" || true)) supports lease mode."
    lease_capable "${ENABLE_IMAGE}" || die "refusing: the running wikantik image cannot run as a slot: ${WHY}. Deploy a release at or above 2.8.17 first."

    say "2/7 setting the hold, so no slot can take the lease yet."
    set_hold || die "could not set the hold (is there an ha_lease row? migration V101); nothing was changed."

    say "3/7 tagging the running image wikantik:blue and wikantik:green; starting wikantik-blue."
    quiet docker tag "${ENABLE_IMAGE}" wikantik:blue || enable_undo_blue "could not tag wikantik:blue"
    quiet docker tag "${ENABLE_IMAGE}" wikantik:green || enable_undo_blue "could not tag wikantik:green"
    up_svc wikantik-blue || enable_undo_blue "could not start wikantik-blue"
    say "    waiting up to ${BOOT_TIMEOUT}s for wikantik-blue to be a healthy standby."
    wait_standby wikantik-blue "${BOOT_TIMEOUT}"
    case "${WAITED}" in
        standby) ;;
        rogue)   enable_undo_blue "wikantik-blue answered readiness 200 beside the single container (not in lease mode); it was removed" ;;
        active)  enable_undo_blue "wikantik-blue took the lease although the hold was set" ;;
        *)       enable_undo_blue "wikantik-blue did not become a healthy standby within ${BOOT_TIMEOUT}s ($(describe_probe))" ;;
    esac

    say "4/7 stopping and removing the single wikantik container; starting the proxy."
    remove_svc wikantik || enable_restore_single "could not remove the single wikantik container"
    up_svc proxy || enable_restore_single "could not start the proxy"

    say "5/7 clearing the hold; wikantik-blue takes the lease."
    clear_hold_handover || enable_restore_single "could not clear the hold"

    say "6/7 waiting up to ${TAKEOVER_TIMEOUT}s for wikantik-blue to become active."
    wait_takeover wikantik-blue \
        || enable_restore_single "wikantik-blue did not become active ($(describe_probe))"
    # The topology is blue/green from here on, whatever happens to the spare.
    printf 'bluegreen\n' > .topology \
        || die "could not write .topology in ${PWD}, but the deployment now runs blue/green (wikantik-blue active): write the file by hand."

    say "7/7 starting wikantik-green as the spare; waiting up to ${BOOT_TIMEOUT}s for a healthy standby."
    if ! up_svc wikantik-green; then
        warn "could not start wikantik-green: the wiki runs on wikantik-blue without a spare (bin/bluegreen.sh status)."
        return 0
    fi
    wait_standby wikantik-green "${BOOT_TIMEOUT}"
    case "${WAITED}" in
        standby) say "done: blue/green; wikantik-blue is active, wikantik-green is the spare." ;;
        rogue)   die "wikantik-green answered readiness 200 beside wikantik-blue and was removed; the wiki runs on wikantik-blue without a spare." ;;
        active)  die "wikantik-green took the lease from wikantik-blue during enable; see bin/bluegreen.sh status." ;;
        *)       warn "wikantik-green is not a healthy standby ($(describe_probe)): the wiki runs on wikantik-blue without a spare (bin/bluegreen.sh status)." ;;
    esac
}

# ---------- disable ----------

DISABLE_ACTIVE=""
DISABLE_SPARE=""
DISABLE_LATEST=""
DISABLE_LATEST_MOVED=0

# disable_restore WHY — put the proxy and the old active slot back, clear the hold, fail. It never
# touches the lease row: when the spare could not be removed, the active still holds it.
disable_restore() {
    local ok=1 active="${DISABLE_ACTIVE}" spare="${DISABLE_SPARE}" spare_note
    say "restoring blue/green: removing wikantik; starting the proxy and ${active} again."
    if ! remove_svc wikantik; then
        die "disable failed: $1. wikantik could NOT be removed, so ${active} was NOT started again (two writers). The hold stays set; see bin/bluegreen.sh status."
    fi
    if (( DISABLE_LATEST_MOVED )) && [[ -n "${DISABLE_LATEST}" ]]; then
        quiet docker tag "${DISABLE_LATEST}" wikantik:latest || { err "could not point wikantik:latest back at ${DISABLE_LATEST}."; ok=0; }
    fi
    # --no-recreate: an active slot still running (its spare could not be removed) is never recreated,
    # even if its tag moved; a removed one is created again from its tag.
    up_svc --no-recreate proxy "${active}" || { err "could not start the proxy and ${active}."; ok=0; }
    clear_hold || { err "could not clear the hold; clear it with: bin/bluegreen.sh clear-hold"; ok=0; }
    if poll_until "${BOOT_TIMEOUT}" check_ready "${active}"; then
        say "${active} is active again."
    else
        err "${active} did not become active within ${BOOT_TIMEOUT}s ($(describe_probe))."
        ok=0
    fi
    ctr_info "${spare}"
    if [[ "${C_STATE}" == absent ]]; then
        spare_note="the spare ${spare} was removed (bin/bluegreen.sh release <image> brings one back)"
    else
        spare_note="the spare ${spare} still exists (${C_STATE}); a stopped one would come back on a daemon restart, see bin/bluegreen.sh status"
    fi
    (( ok )) || die "disable failed: $1. Restoring blue/green was incomplete (see above); the topology is still blue/green; ${spare_note}."
    die "disable failed: $1. Still blue/green: ${active} is active behind the proxy; ${spare_note}."
}

cmd_disable() {
    [[ "$(topology)" == bluegreen ]] || die "the topology is single (no .topology marker in ${PWD}); nothing to disable."
    find_active
    [[ -n "${ACTIVE}" ]] || die "no slot is active; disable starts the single container on the active slot's image. See bin/bluegreen.sh status."
    check_lease_period
    DISABLE_ACTIVE="${ACTIVE}"
    local active="${ACTIVE}" spare image project volume
    spare="$(other_slot "${active}")"
    DISABLE_SPARE="${spare}"
    ctr_info "${active}"
    image="${C_IMAGE}"
    [[ -n "${image}" && -n "${C_ID}" ]] || die "cannot inspect ${active}; nothing was changed."
    project="$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "${C_ID}" 2>/dev/null)" \
        || die "cannot read the compose project of ${active}; nothing was changed."
    [[ -n "${project}" && "${project}" != '<no value>' ]] || die "${active} carries no compose project label; nothing was changed."
    volume="${project}_wikantik-work"

    say "1/4 ${active} is active ($(version_of "${image}" || true)); setting the hold; removing ${spare}, then ${active}, then the proxy."
    set_hold || die "could not set the hold; nothing was changed."
    remove_svc "${spare}" || disable_restore "could not remove ${spare}"
    remove_svc "${active}" || disable_restore "could not remove ${active}"
    # Under the hold the drain does not release (HOLD_SET): both slots are gone, so release the row
    # here, or the next enable would wait for it to expire and count an unplanned failover.
    release_gone_holder "${SLOTS[@]}"
    remove_svc proxy || disable_restore "could not remove the proxy"

    say "2/4 removing the volume ${volume} (frozen since enable): the single container rebuilds its indexes."
    if docker volume inspect "${volume}" >/dev/null 2>&1; then
        quiet docker volume rm "${volume}" || disable_restore "could not remove the volume ${volume}"
    else
        say "    there is no volume ${volume}; nothing to remove."
    fi

    say "3/4 tagging ${active}'s image wikantik:latest; starting wikantik (single mode); waiting up to ${HEALTH_TIMEOUT}s for /api/health."
    DISABLE_LATEST="$(image_id wikantik:latest || true)"
    quiet docker tag "${image}" wikantik:latest || disable_restore "could not tag wikantik:latest"
    DISABLE_LATEST_MOVED=1
    up_svc wikantik || disable_restore "could not start wikantik"
    poll_until "${HEALTH_TIMEOUT}" check_healthy wikantik \
        || disable_restore "wikantik did not become healthy within ${HEALTH_TIMEOUT}s ($(describe_probe))"

    say "4/4 clearing the hold; removing .topology (the slot volumes stay)."
    local held=0
    clear_hold || held=1
    rm -f .topology
    if (( held )); then
        die "the single topology runs, but the hold could not be cleared; clear it with: bin/bluegreen.sh clear-hold"
    fi
    say "done: single topology; wikantik serves."
}

# ---------- release ----------

REL_ACTIVE=""
REL_SPARE=""
REL_OLD=""

# release_restore_spare WHY — the spare goes back to its previous image; the active never stopped.
release_restore_spare() {
    local spare="${REL_SPARE}" tag ok=1
    tag="$(slot_tag "${spare}")"
    if [[ -n "${REL_OLD}" ]]; then
        say "putting ${spare} back on its previous image."
        quiet docker tag "${REL_OLD}" "${tag}" || { err "could not point ${tag} back at ${REL_OLD}."; ok=0; }
        if (( ok )); then
            up_svc --force-recreate "${spare}" || { err "could not recreate ${spare}."; ok=0; }
        fi
    else
        say "${spare} had no previous image; removing it."
        remove_svc "${spare}" || ok=0
    fi
    (( ok )) || die "release failed: $1. ${REL_ACTIVE} never stopped and is active; restoring ${spare} was incomplete (see above)."
    die "release failed: $1. ${REL_ACTIVE} never stopped and is active; ${spare} is back on its previous image."
}

cmd_release() {
    local image="$1" active spare spare_tag
    [[ "$(topology)" == bluegreen ]] || die "the topology is single (no .topology marker in ${PWD}); release is for blue/green."
    lease_read || die "cannot read the lease row; refusing to release."
    [[ "${L_HOLD}" == f ]] || die "refusing: the hold is set (failover is blocked). Clear it first: DELETE /admin/ha/hold, or bin/bluegreen.sh clear-hold (reset-lease after a restore)."
    find_active
    [[ -n "${ACTIVE}" ]] || die "refusing: no slot is active. See bin/bluegreen.sh status."
    lease_capable "${image}" || die "refusing: ${image} cannot run as a slot: ${WHY}."
    check_lease_period
    active="${ACTIVE}"
    spare="$(other_slot "${active}")"
    spare_tag="$(slot_tag "${spare}")"
    REL_ACTIVE="${active}"
    REL_SPARE="${spare}"

    say "1/7 ${active} is active; releasing ${image} ($(version_of "${image}" || true)) into ${spare}."

    ctr_info "${spare}"
    REL_OLD="${C_IMAGE}"
    if [[ -z "${REL_OLD}" ]]; then REL_OLD="$(image_id "${spare_tag}" || true)"; fi
    say "2/7 tagging ${image} as ${spare_tag} (it was ${REL_OLD:-nothing})."
    quiet docker tag "${image}" "${spare_tag}" || die "could not tag ${spare_tag}; nothing was changed."

    say "3/7 running the migrations with the new image."
    if ! quiet dc run --rm --no-deps -T "${spare}" migrate </dev/null; then
        if [[ -n "${REL_OLD}" ]]; then
            quiet docker tag "${REL_OLD}" "${spare_tag}" \
                || die "the migrations failed, and ${spare_tag} could not be pointed back at ${REL_OLD}; ${active} is active and untouched."
        fi
        die "release failed: the migrations failed (output above). ${spare_tag} points at its previous image again; nothing else changed."
    fi

    say "4/7 recreating ${spare} on the new image; waiting up to ${BOOT_TIMEOUT}s for a healthy standby."
    up_svc --force-recreate "${spare}" || release_restore_spare "could not recreate ${spare}"
    wait_standby "${spare}" "${BOOT_TIMEOUT}"
    case "${WAITED}" in
        standby) ;;
        rogue)   release_restore_spare "${spare} answered readiness 200 beside ${active} (not in lease mode) and was removed" ;;
        active)  die "release stopped: ${spare} took the lease from ${active} while starting; see bin/bluegreen.sh status." ;;
        *)       release_restore_spare "${spare} did not become a healthy standby within ${BOOT_TIMEOUT}s ($(describe_probe))" ;;
    esac

    say "5/7 checking the hold again; stopping ${active} (its drain hands the lease over)."
    lease_read || release_restore_spare "cannot read the lease row before the handover"
    [[ "${L_HOLD}" == f ]] || release_restore_spare "the hold was set during the release"
    quiet dc stop "${active}" || warn "stopping ${active} reported an error; waiting for the handover anyway."

    say "6/7 waiting up to ${TAKEOVER_TIMEOUT}s for ${spare} to become active."
    if ! wait_takeover "${spare}"; then
        recover_handover "${spare}" "${active}" start "${REL_OLD}" \
            "release failed: ${spare} did not become active ($(describe_probe))"
    fi

    say "7/7 starting ${active} again as the spare; waiting up to ${BOOT_TIMEOUT}s for a healthy standby."
    if ! quiet dc start "${active}"; then
        warn "could not start ${active} again: ${spare} is active without a spare (bin/bluegreen.sh status)."
        return 0
    fi
    wait_standby "${active}" "${BOOT_TIMEOUT}"
    case "${WAITED}" in
        standby) say "done: ${spare} is active on ${image}; ${active} is the spare." ;;
        rogue)   die "${active} answered readiness 200 beside ${spare} and was removed; ${spare} is active without a spare." ;;
        active)  die "${active} took the lease back from ${spare}; ${active} is active. See bin/bluegreen.sh status." ;;
        *)       warn "${active} is not a healthy standby ($(describe_probe)): ${spare} is active on ${image} without a spare (bin/bluegreen.sh status)." ;;
    esac
}

# ---------- rollback ----------

cmd_rollback() {
    local active spare spare_image
    [[ "$(topology)" == bluegreen ]] || die "the topology is single (no .topology marker in ${PWD}); rollback here is for blue/green."
    lease_read || die "cannot read the lease row; refusing to roll back."
    [[ "${L_HOLD}" == f ]] || die "refusing: the hold is set (failover is blocked). Clear it first: DELETE /admin/ha/hold, or bin/bluegreen.sh clear-hold."
    find_active
    [[ -n "${ACTIVE}" ]] || die "refusing: no slot is active. See bin/bluegreen.sh status."
    check_lease_period
    active="${ACTIVE}"
    spare="$(other_slot "${active}")"
    probe "${spare}"
    is_healthy_standby || die "refusing: ${spare} is not a healthy standby ($(describe_probe)); there is nothing to roll back to."
    spare_image="${C_IMAGE}"

    say "1/3 stopping and removing ${active} ($(version_of "$(slot_tag "${active}")" || true)); ${spare} takes the lease."
    remove_svc "${active}" || die "rollback failed: ${active} could not be removed; see bin/bluegreen.sh status."

    say "2/3 waiting up to ${TAKEOVER_TIMEOUT}s for ${spare} to become active."
    if ! wait_takeover "${spare}"; then
        recover_handover "${spare}" "${active}" up "${spare_image}" \
            "rollback failed: ${spare} did not become active ($(describe_probe))"
    fi

    say "3/3 creating ${active} as the spare on ${spare}'s image; waiting up to ${BOOT_TIMEOUT}s for a healthy standby."
    if ! quiet docker tag "${spare_image}" "$(slot_tag "${active}")" || ! up_svc "${active}"; then
        warn "could not create ${active} as the spare: ${spare} is active without a spare (bin/bluegreen.sh status)."
        return 0
    fi
    wait_standby "${active}" "${BOOT_TIMEOUT}"
    case "${WAITED}" in
        standby) say "done: ${spare} is active; ${active} is the spare on the same image." ;;
        rogue)   die "${active} answered readiness 200 beside ${spare} and was removed; ${spare} is active without a spare." ;;
        active)  die "${active} took the lease from ${spare}; ${active} is active. See bin/bluegreen.sh status." ;;
        *)       warn "${active} is not a healthy standby ($(describe_probe)): ${spare} is active without a spare (bin/bluegreen.sh status)." ;;
    esac
}

# ---------- reset-lease, active, spare ----------

cmd_reset_lease() {
    local s
    # A running holder keeps renewing a row marked released (renew does not look at `released`),
    # and a standby would take it at once: two writers. Only with no slot running.
    for s in "${SLOTS[@]}"; do
        ctr_info "${s}"
        case "${C_STATE}" in
            absent|exited|created|dead) ;;
            *) die "refusing: ${s} is ${C_STATE}. reset-lease is for a restored database with no slot running (a running holder would go on writing beside the slot that takes the released row). Stop the slots first." ;;
        esac
    done
    say "resetting the lease row: hold cleared, lease released (a slot takes it as soon as one starts)."
    lease_update "${SQL_RESET_LEASE}" t || die "could not reset the lease row (is the db up, and is there an ha_lease 'active' row? migration V101)."
    say "done."
}

# cmd_clear_hold — the hold without the API (which needs an active slot). Refused while the single
# wikantik container runs beside any slot container, or when docker cannot say: after an
# interrupted enable a slot would take the freed lease and write beside the single container.
cmd_clear_hold() {
    local s single slots=()
    ctr_info wikantik
    single="${C_STATE}"
    if [[ "${single}" == unknown ]]; then
        die "refusing: cannot tell whether the single wikantik container runs (docker compose ps failed); the hold stays set."
    fi
    if [[ "${single}" != absent && "${single}" != exited && "${single}" != created && "${single}" != dead ]]; then
        for s in "${SLOTS[@]}"; do
            ctr_info "${s}"
            if [[ "${C_STATE}" != absent ]]; then slots+=("${s} (${C_STATE})"); fi
        done
    fi
    if (( ${#slots[@]} )); then
        die "refusing: the single wikantik container is ${single} beside ${slots[*]} (an interrupted enable); cleared, the hold would let a slot take the lease and write beside it. Remove the slot first: bin/bluegreen.sh disable when the topology is blue/green, otherwise ${COMPOSE_HINT} rm -s -f <slot>. Never clear the hold beside the single container."
    fi
    say "clearing the hold (and the hold window, when the hold was set): a slot may take the lease again."
    clear_hold || die "could not clear the hold (is the db up, and is there an ha_lease 'active' row? migration V101)."
    say "done."
}

cmd_active() {
    [[ "$(topology)" == bluegreen ]] || die "the topology is single: there are no slots (the container is wikantik)."
    find_active
    [[ -n "${ACTIVE}" ]] || die "no slot is active (neither wikantik-blue nor wikantik-green answers readiness 200)."
    put "${ACTIVE}"
}

cmd_spare() {
    local spare
    [[ "$(topology)" == bluegreen ]] || die "the topology is single: there are no slots."
    find_active
    [[ -n "${ACTIVE}" ]] || die "no slot is active, so there is no spare."
    spare="$(other_slot "${ACTIVE}")"
    probe "${spare}"
    is_healthy_standby || die "${spare} is not a healthy standby ($(describe_probe))."
    put "${spare}"
}

# ---------- status ----------

json_str() {  # json_str VALUE — a JSON string (every control character escaped), or null when empty
    local v="$1" out="" c i
    if [[ -z "${v}" ]]; then echo null; return; fi
    v="${v//\\/\\\\}"
    v="${v//\"/\\\"}"
    v="${v//$'\n'/\\n}"
    v="${v//$'\r'/\\r}"
    v="${v//$'\t'/\\t}"
    if [[ "${v}" == *[[:cntrl:]]* ]]; then
        for (( i = 0; i < ${#v}; i++ )); do
            c="${v:i:1}"
            if [[ "${c}" == [[:cntrl:]] ]]; then printf -v c '\\u%04x' "'${c}"; fi
            out+="${c}"
        done
        v="${out}"
    fi
    printf '"%s"\n' "${v}"
}
json_bool() { case "$1" in t) echo true ;; f) echo false ;; *) echo null ;; esac; }

cmd_status() {
    local json="$1" topo s slot state version health role two=0 nready=0 lease_ok=0 proxy_state text
    local -A S_STATE S_VERSION S_HEALTH S_ROLE
    topo="$(topology)"
    for s in "${SLOTS[@]}"; do
        slot="${s#wikantik-}"
        probe "${s}"
        state="${C_STATE}"; version=""; health=""; role=""
        if [[ -n "${C_IMAGE}" ]]; then version="$(version_of "${C_IMAGE}")"; fi
        if [[ "${state}" == running ]]; then
            if [[ "${P_HEALTH}" != 000 ]]; then health="${P_HEALTH}"; fi
            if [[ "${P_READY}" == 200 ]]; then
                role=active; nready=$((nready + 1))
            elif [[ -n "${P_ROLE}" ]]; then
                role="${P_ROLE}"
            elif [[ "${P_HEALTH}" == 000 && "${P_READY}" == 000 ]]; then
                role=down
            else
                role=unknown
            fi
        fi
        S_STATE[${slot}]="${state}"; S_VERSION[${slot}]="${version}"; S_HEALTH[${slot}]="${health}"; S_ROLE[${slot}]="${role}"
    done
    if (( nready > 1 )); then two=1; fi
    if lease_read; then lease_ok=1; fi
    ctr_info proxy
    proxy_state="${C_STATE}"

    if (( json )); then
        text="{\"topology\":$(json_str "${topo}"),\"slots\":{"
        for slot in blue green; do
            if [[ "${slot}" == green ]]; then text+=","; fi
            text+="\"${slot}\":{\"state\":$(json_str "${S_STATE[${slot}]}"),\"version\":$(json_str "${S_VERSION[${slot}]}"),\"health\":${S_HEALTH[${slot}]:-null},\"role\":$(json_str "${S_ROLE[${slot}]}")}"
        done
        text+="},\"lease\":"
        if (( lease_ok )); then
            text+="{\"holder\":$(json_str "${L_HOLDER}"),\"epoch\":${L_EPOCH:-null},\"released\":$(json_bool "${L_RELEASED}"),\"hold\":$(json_bool "${L_HOLD}"),\"holder_version\":$(json_str "${L_VERSION}"),\"expires\":$(json_str "${L_EXPIRES}")}"
        else
            text+="null"
        fi
        text+=",\"proxy\":{\"state\":$(json_str "${proxy_state}")}}"
        put "${text}"
    else
        put "topology: ${topo}"
        if [[ "${topo}" == single ]]; then
            probe wikantik
            text="wikantik: ${C_STATE}"
            if [[ -n "${C_IMAGE}" ]]; then text+=" $(version_of "${C_IMAGE}")"; fi
            if [[ "${C_STATE}" == running ]]; then text+=" health ${P_HEALTH}"; fi
            put "${text}"
        fi
        for slot in blue green; do
            printf -v text '%-15s %-10s %-10s health %-4s role %s' "wikantik-${slot}" "${S_STATE[${slot}]}" \
                "${S_VERSION[${slot}]:--}" "${S_HEALTH[${slot}]:--}" "${S_ROLE[${slot}]:--}"
            put "${text}"
        done
        if (( lease_ok )); then
            put "lease: holder ${L_HOLDER:--}  epoch ${L_EPOCH}  released ${L_RELEASED}  hold ${L_HOLD}  version ${L_VERSION:--}  expires ${L_EXPIRES}"
            if [[ "${L_HOLD}" == t ]]; then
                put "note: the hold is set: no slot takes the lease until it is cleared."
            fi
        else
            put "lease: unreadable (is the db up?)"
        fi
        put "proxy: ${proxy_state}"
        grep -qs '^WIKANTIK_TUNNEL_CONNECTOR=.' .env \
            || put "note: WIKANTIK_TUNNEL_CONNECTOR is not set in .env: any host on the private network can name its own address (WikantikOperations 1.17)."
    fi
    if (( two )); then
        err "both slots answer readiness 200 (two writers). Any other subcommand removes the one that does not hold the lease."
        return 1
    fi
}

# ---------- main ----------

main() {
    local project_dir
    project_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
    while (( $# )); do
        case "$1" in
            -h|--help) print_help; exit 0 ;;
            --project-dir)
                (( $# >= 2 )) || usage "--project-dir needs a folder."
                project_dir="$2"; shift 2 ;;
            --project-dir=*) project_dir="${1#*=}"; shift ;;
            -*) usage "unknown option: $1" ;;
            *) break ;;
        esac
    done
    (( $# )) || usage "no subcommand given."
    local cmd="$1" json=0
    shift
    case "${cmd}" in
        status)
            while (( $# )); do
                case "$1" in
                    --json) json=1 ;;
                    -h|--help) print_help; exit 0 ;;
                    *) usage "status: unexpected argument: $1" ;;
                esac
                shift
            done ;;
        active|spare|enable|disable|rollback|reset-lease|clear-hold)
            if (( $# )); then
                case "$1" in -h|--help) print_help; exit 0 ;; esac
                usage "${cmd} takes no arguments."
            fi ;;
        release)
            (( $# == 1 )) || usage "release needs exactly one IMAGE (e.g. wikantik:latest)."
            case "$1" in -h|--help) print_help; exit 0 ;; -*) usage "release: unexpected option: $1" ;; esac ;;
        *) usage "unknown subcommand: ${cmd}" ;;
    esac
    validate_env

    cd "${project_dir}" 2>/dev/null || die "cannot enter the project folder ${project_dir}."
    local f
    for f in "${COMPOSE_FILES[@]}"; do
        [[ -f "${f}" ]] || die "${f} is missing in ${PWD} (bin/remote.sh ships it)."
    done
    LOG_FILE="${PWD}/.bluegreen.log"
    case "${cmd}" in
        enable|disable|release|rollback|reset-lease|clear-hold) take_lock; rotate_log ;;
        active|spare) lock_is_free || NO_REMOVE=1 ;;
    esac

    case "${cmd}" in
        status)      cmd_status "${json}" ;;
        active)      cmd_active ;;
        spare)       cmd_spare ;;
        enable)      cmd_enable ;;
        disable)     cmd_disable ;;
        release)     cmd_release "$1" ;;
        rollback)    cmd_rollback ;;
        reset-lease) cmd_reset_lease ;;
        clear-hold)  cmd_clear_hold ;;
    esac
}

main "$@"
