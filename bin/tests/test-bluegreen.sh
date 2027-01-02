#!/usr/bin/env bash
# Tests for bin/bluegreen.sh (blue/green stage D, spec D4).
#
# Style: a fake `docker` (bin/tests/bluegreen-stubs/docker) first on PATH. It logs every call and
# answers from a scripted world in a scratch state directory: containers per compose service, image
# tags and labels, each slot's health and readiness, and the ha_lease row. Between calls it moves
# the lease as the slots' role machines would (a released or vacant lease is taken by a booted
# lease-mode slot unless the hold is set; stopping the active slot releases it unless the hold is
# set). Each case asserts the exit code and the exact ordered list of changes (events.log), and
# every case ends with two invariants: no container is left stopped (restart: always would
# resurrect it on a daemon restart) and the stub saw no violation (two writers at once, a compose
# call without the three files, `up` without --no-deps, SQL it does not know).
#
# No container is ever started: the real docker is never on the path the script sees.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
STUBS="${REPO_ROOT}/bin/tests/bluegreen-stubs"
SCRIPT="${BLUEGREEN_SCRIPT:-${REPO_ROOT}/bin/bluegreen.sh}"   # override: run the suite against a mutant

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

PASSED=0
FAILED=()

fail() { echo "FAIL: ${CASE}: $*" >&2; exit 1; }

# ---------- per-case world ----------

setup() {
    export BGSTUB_STATE="${TMP}/${CASE}/state"
    PROJ="${TMP}/${CASE}/proj"
    mkdir -p "${BGSTUB_STATE}" "${PROJ}"
    : > "${PROJ}/docker-compose.yml"; : > "${PROJ}/docker-compose.prod.yml"; : > "${PROJ}/docker-compose.bluegreen.yml"
    # shellcheck source=bin/tests/bluegreen-stubs/lib.sh
    . "${STUBS}/lib.sh"
    init_world
}

# single topology: one `wikantik` container on a lease-capable release image
single_world() {
    add_image v2 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.8.18
    set_tag wikantik:latest v2
    put_ctr wikantik v2
    st_put volumes/repo_wikantik-work 1
    set_lease lut="2026-12-01 00:00:00+00"
}

# blue/green: blue active on v2 (2.8.18), green the warm spare on v1 (2.8.17, a release that
# predates the support label), the proxy up; wikantik:latest is v3 (2.9.0), about to be released.
bg_world() {
    add_image v1 org.opencontainers.image.version=2.8.17
    add_image v2 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.8.18
    add_image v3 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.9.0
    set_tag wikantik:blue v2
    set_tag wikantik:green v1
    set_tag wikantik:latest v3
    put_ctr wikantik-blue v2
    put_ctr wikantik-green v1
    put_ctr proxy caddy
    put_holder wikantik-blue
    set_lease epoch=3 holder_version=2.8.18
    st_put volumes/repo_wikantik-work 1
    echo bluegreen > "${PROJ}/.topology"
}

# run_bg ARGS… — sets RC and OUT (stdout+stderr). HT/RT/LS: the script's health, ready and lease
# seconds (boot waits are HT + 2×LS, takeover waits RT + 2×LS); PT: PROMOTE_TIMEOUT, the extra time a
# promoting holder gets; LEASE_US: how long the stub keeps the
# row of a holder that left without releasing; PROMOTE: readiness probes a new holder spends PROMOTING.
run_bg() {
    set +e
    OUT="$(PATH="${STUBS}:${PATH}" HEALTH_TIMEOUT="${HT:-2}" READY_TIMEOUT="${RT:-2}" LEASE_SECONDS="${LS:-1}" \
        PROMOTE_TIMEOUT="${PT:-2}" BLUEGREEN_LOCK_WAIT="${LW:-1}" \
        BLUEGREEN_POLL=0.1 BGSTUB_LEASE_US="${LEASE_US:-1500000}" BGSTUB_PROMOTE_POLLS="${PROMOTE:-0}" \
        "${SCRIPT}" --project-dir "${PROJ}" "$@" 2>&1)"
    RC=$?
    set -e
}

# ---------- assertions ----------

expect_rc() { [[ "${RC}" == "$1" ]] || fail "exit ${RC}, want $1; output:
${OUT}"; }
expect_out() { grep -Eq -- "$1" <<<"${OUT}" || fail "output lacks /$1/:
${OUT}"; }
expect_events() {
    local want got
    want="$(cat)"
    got="$(cat "${BGSTUB_STATE}/events.log")"
    [[ "${got}" == "${want}" ]] || fail "events differ
--- want
${want}
--- got
${got}
--- output
${OUT}"
}
expect_no_events() { [[ ! -s "${BGSTUB_STATE}/events.log" ]] || fail "expected no change, got:
$(cat "${BGSTUB_STATE}/events.log")
--- output
${OUT}"; }
expect_running() { local s; for s; do ctr_running "${s}" || fail "${s} is not running"; done; }
expect_absent()  { local s; for s; do ! ctr_exists "${s}" || fail "${s} exists ($(ctr_get "${s}" state))"; done; }
expect_holder()  { holds_lease "$1" || fail "$1 does not hold the lease (holder '$(st_get lease/holder)')"; }
expect_topology() {
    if [[ "$1" == single ]]; then
        [[ ! -e "${PROJ}/.topology" ]] || fail ".topology exists ($(cat "${PROJ}/.topology"))"
    else
        [[ "$(cat "${PROJ}/.topology" 2>/dev/null)" == "$1" ]] || fail ".topology is not $1"
    fi
}
allow_violations() { : > "${BGSTUB_STATE}/allow_violations"; }

invariants() {
    local stopped; stopped="$(stopped_containers)"
    [[ -z "${stopped}" ]] || fail "left stopped (a daemon restart would resurrect them): ${stopped}"
    if [[ ! -f "${BGSTUB_STATE}/allow_violations" && -s "${BGSTUB_STATE}/violations" ]]; then
        fail "stub violations:
$(cat "${BGSTUB_STATE}/violations")"
    fi
    # every compose call named the three files, in order
    if grep '^compose' "${BGSTUB_STATE}/calls.log" \
        | grep -v -q -- '^compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml '; then
        fail "a compose call without the three compose files"
    fi
}

run_case() {
    CASE="$1"
    set +e
    ( set -e; setup; "${CASE}"; invariants )
    local rc=$?
    set -e
    if (( rc == 0 )); then
        PASSED=$((PASSED + 1)); echo "ok: ${CASE}"
    else
        FAILED+=("${CASE}")
    fi
}

# ======================= usage =======================

t_help() {
    run_bg --help
    expect_rc 0
    expect_out 'bin/bluegreen.sh'
    expect_out 'release IMAGE'
    expect_out 'clear-hold'
    expect_out 'HEALTH_TIMEOUT'
    expect_out 'LEASE_SECONDS'
    expect_out 'PROMOTE_TIMEOUT'
    expect_out 'BLUEGREEN_LOCK_WAIT'
    expect_out '\.bluegreen\.lock'
    expect_out 'one-writer rule'
    expect_out '\.bluegreen\.log'
}

t_usage_errors() {
    run_bg; expect_rc 2
    run_bg bogus; expect_rc 2
    run_bg release; expect_rc 2
    run_bg release a b; expect_rc 2
    run_bg status --bogus; expect_rc 2
    run_bg enable extra; expect_rc 2
    expect_no_events
}

t_env_validation() {
    single_world
    HT=abc run_bg status; expect_rc 2; expect_out 'HEALTH_TIMEOUT'
    RT=-1 run_bg status; expect_rc 2; expect_out 'READY_TIMEOUT'
    LS=1.5 run_bg status; expect_rc 2; expect_out 'LEASE_SECONDS'
    PT=1m run_bg status; expect_rc 2; expect_out 'PROMOTE_TIMEOUT'
    LW=x run_bg status; expect_rc 2; expect_out 'BLUEGREEN_LOCK_WAIT'
    set +e
    OUT="$(PATH="${STUBS}:${PATH}" BLUEGREEN_POLL=x "${SCRIPT}" --project-dir "${PROJ}" status 2>&1)"; RC=$?
    set -e
    expect_rc 2; expect_out 'BLUEGREEN_POLL'
    expect_no_events
}

# ======================= enable =======================

t_enable_happy_path() {
    single_world
    run_bg enable
    expect_rc 0
    expect_events <<'EOF'
sql set-hold
tag v2 wikantik:blue
tag v2 wikantik:green
create wikantik-blue v2
stop wikantik
rm wikantik
create proxy caddy
sql clear-hold handover
takeover wikantik-blue planned
create wikantik-green v2
EOF
    expect_topology bluegreen
    expect_holder wikantik-blue
    expect_running wikantik-blue wikantik-green proxy
    expect_absent wikantik
    [[ "$(st_get lease/hold)" == f ]] || fail "hold left set"
    [[ -z "$(st_get lease/lut)" ]] || fail "clearing a set hold must reset last_unplanned_takeover"
}

t_enable_refuses_image_without_lease_support() {
    add_image v0 org.opencontainers.image.version=2.8.16
    set_tag wikantik:latest v0
    put_ctr wikantik v0
    run_bg enable
    expect_rc 1
    expect_out 'lease'
    expect_no_events
    expect_running wikantik
    expect_topology single
}

t_enable_refuses_when_already_bluegreen() {
    bg_world
    run_bg enable
    expect_rc 1
    expect_no_events
}

t_enable_refuses_without_running_single() {
    single_world
    rm -rf "${BGSTUB_STATE}/ctr/wikantik"
    run_bg enable
    expect_rc 1
    expect_no_events
}

t_enable_blue_never_healthy() {
    single_world
    st_put svcfault/wikantik-blue unhealthy
    run_bg enable
    expect_rc 1
    expect_events <<'EOF'
sql set-hold
tag v2 wikantik:blue
tag v2 wikantik:green
create wikantik-blue v2
stop wikantik-blue
rm wikantik-blue
sql clear-hold
EOF
    expect_running wikantik
    expect_absent wikantik-blue wikantik-green proxy
    expect_topology single
    [[ "$(st_get lease/hold)" == f ]] || fail "hold left set"
}

t_enable_blue_never_ready() {
    single_world
    st_put svcfault/wikantik-blue never-ready
    run_bg enable
    expect_rc 1
    expect_events <<'EOF'
sql set-hold
tag v2 wikantik:blue
tag v2 wikantik:green
create wikantik-blue v2
stop wikantik
rm wikantik
create proxy caddy
sql clear-hold handover
stop wikantik-blue
rm wikantik-blue
stop proxy
rm proxy
create wikantik v2
sql clear-hold
EOF
    expect_running wikantik
    expect_absent wikantik-blue wikantik-green proxy
    expect_topology single
}

t_enable_blue_stuck_promoting_releases_lease() {
    single_world
    st_put svcfault/wikantik-blue stuck-promoting
    run_bg enable
    expect_rc 1
    expect_events <<'EOF'
sql set-hold
tag v2 wikantik:blue
tag v2 wikantik:green
create wikantik-blue v2
stop wikantik
rm wikantik
create proxy caddy
sql clear-hold handover
takeover wikantik-blue planned
stop wikantik-blue
rm wikantik-blue
sql release-held wikantik-blue
stop proxy
rm proxy
create wikantik v2
sql clear-hold
EOF
    [[ "$(st_get lease/released)" == t && -z "$(st_get lease/holder)" ]] || fail "dead holder left in the row"
    expect_running wikantik
    expect_topology single
}

t_enable_undo_keeps_hold_when_blue_cannot_be_removed() {
    # step 3 failed and wikantik-blue cannot be removed: clearing the hold would let it take the
    # free lease and turn active beside the still-running single container (two writers)
    single_world
    st_put svcfault/wikantik-blue unhealthy
    st_put stop_fails/wikantik-blue 1
    run_bg enable
    expect_rc 1
    expect_events <<'EOF'
sql set-hold
tag v2 wikantik:blue
tag v2 wikantik:green
create wikantik-blue v2
EOF
    [[ "$(st_get lease/hold)" == t ]] || fail "the hold was cleared although wikantik-blue is still there"
    expect_out 'wikantik-blue could NOT be removed'
    expect_out 'hold stays set'
    expect_out 'rm -s -f wikantik-blue'
    expect_running wikantik
    expect_topology single
    rm -rf "${BGSTUB_STATE}/ctr/wikantik-blue"   # the operator's manual step (the invariants check the rest)
}

t_enable_undo_keeps_hold_when_blue_state_unknown() {
    single_world
    st_put svcfault/wikantik-blue unhealthy
    st_put ps-fails-after-event "create wikantik-blue v2"   # the daemon stops answering `ps`
    run_bg enable
    expect_rc 1
    [[ "$(st_get lease/hold)" == t ]] || fail "the hold was cleared although wikantik-blue's state is unknown"
    if grep -q 'sql clear-hold' "${BGSTUB_STATE}/events.log"; then fail "clear-hold ran"; fi
    expect_out 'wikantik-blue could NOT be removed'
    expect_running wikantik
    # the stub removed it or not, the script cannot know; take it away so the invariants judge only the script
    rm -rf "${BGSTUB_STATE}/ctr/wikantik-blue"
}

t_enable_restore_reports_ps_failure() {
    single_world
    st_put svcfault/wikantik-blue never-ready
    st_put ps-fails-after-event "create proxy caddy"   # the daemon stops answering `ps` mid-enable
    run_bg enable
    expect_rc 1
    expect_out 'cannot list the wikantik-blue container'
    expect_out 'NOT started'
    [[ "$(grep -c 'cannot list the wikantik-blue container' <<<"${OUT}")" -le 2 ]] \
        || fail "the ps failure is reported once per container, not once per poll"
}

t_enable_blue_ready_beside_single_is_removed() {
    single_world
    st_put svcfault/wikantik-blue single   # a slot that came up in single mode: a second writer
    allow_violations
    # removed AT ONCE: a long health timeout must not be waited out
    local t0=${SECONDS}
    HT=60 run_bg enable
    (( SECONDS - t0 < 20 )) || fail "the rogue slot was not removed at once ($(( SECONDS - t0 ))s)"
    expect_rc 1
    expect_out 'answers readiness 200'
    expect_events <<'EOF'
sql set-hold
tag v2 wikantik:blue
tag v2 wikantik:green
create wikantik-blue v2
stop wikantik-blue
rm wikantik-blue
sql clear-hold
EOF
    expect_running wikantik
    expect_absent wikantik-blue
    [[ "$(writers)" == wikantik ]] || fail "writers now: $(writers)"
}

# ======================= disable =======================

t_disable_happy_path() {
    bg_world
    st_put project myproj
    st_put volumes/myproj_wikantik-work 1
    run_bg disable
    expect_rc 0
    expect_events <<'EOF'
sql set-hold
stop wikantik-green
rm wikantik-green
stop wikantik-blue
rm wikantik-blue
sql release-held wikantik-blue
stop proxy
rm proxy
volume-rm myproj_wikantik-work
tag v2 wikantik:latest
create wikantik v2
sql clear-hold
EOF
    expect_running wikantik
    expect_absent wikantik-blue wikantik-green proxy
    expect_topology single
    [[ "$(st_get lease/hold)" == f ]] || fail "hold left set"
    # the drain refused under the hold (HOLD_SET); disable released the dead holder's row itself
    [[ "$(st_get lease/released)" == t && -z "$(st_get lease/holder)" ]] || fail "lease not released"
}

t_disable_single_never_healthy_restores() {
    bg_world
    st_put svcfault/wikantik unhealthy
    run_bg disable
    expect_rc 1
    expect_events <<'EOF'
sql set-hold
stop wikantik-green
rm wikantik-green
stop wikantik-blue
rm wikantik-blue
sql release-held wikantik-blue
stop proxy
rm proxy
volume-rm repo_wikantik-work
tag v2 wikantik:latest
create wikantik v2
stop wikantik
rm wikantik
tag v3 wikantik:latest
create proxy caddy
create wikantik-blue v2
sql clear-hold
takeover wikantik-blue planned
EOF
    [[ -z "$(st_get lease/lut)" ]] || fail "the restore must not count as an unplanned failover"
    expect_absent wikantik
    expect_running proxy wikantik-blue
    expect_holder wikantik-blue
    expect_topology bluegreen
    expect_out 'wikantik-blue'
}

t_disable_spare_not_removable_keeps_lease() {
    bg_world
    st_put stop_fails/wikantik-green 1
    run_bg disable
    expect_rc 1
    # the active still holds the lease: it must not be released, and nothing is started
    expect_events <<'EOF'
sql set-hold
sql clear-hold
EOF
    expect_holder wikantik-blue
    expect_running wikantik-blue wikantik-green proxy
    expect_out 'wikantik-green .*running'
    expect_topology bluegreen
}

t_disable_restore_never_recreates_the_running_active() {
    # the spare cannot be removed, so the restore runs with the active still serving; its tag has
    # moved meanwhile (as a release in progress elsewhere would): `up` must not recreate it
    bg_world
    set_tag wikantik:blue v3
    st_put stop_fails/wikantik-green 1
    run_bg disable
    expect_rc 1
    expect_events <<'EOF'
sql set-hold
sql clear-hold
EOF
    expect_holder wikantik-blue
    [[ "$(ctr_get wikantik-blue image)" == sha256:v2 ]] || fail "the active slot was recreated"
    grep -q -- 'up -d --no-deps --no-recreate proxy wikantik-blue' "${BGSTUB_STATE}/calls.log" \
        || fail "the restore's up lacks --no-recreate: $(grep ' up ' "${BGSTUB_STATE}/calls.log")"
}

t_disable_refuses_in_single() {
    single_world
    run_bg disable
    expect_rc 1
    expect_no_events
}

# ======================= release =======================

t_release_happy_path() {
    bg_world
    run_bg release wikantik:latest
    expect_rc 0
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
release-lease wikantik-blue
stop wikantik-blue
takeover wikantik-green planned
start wikantik-blue
EOF
    expect_holder wikantik-green
    expect_running wikantik-blue wikantik-green proxy
    [[ "$(ctr_get wikantik-blue image)" == sha256:v2 ]] || fail "the old active must keep its own container"
    ! grep -q WARN <<<"${OUT}" || fail "unexpected WARN: ${OUT}"
}

t_release_refuses_hold() {
    bg_world
    set_lease hold=t
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'hold'
    expect_no_events
}

t_release_refuses_no_active() {
    bg_world
    set_lease holder= released=t
    st_put ctr/wikantik-blue/fault never-ready
    st_put ctr/wikantik-green/fault never-ready
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'no slot is active'
    expect_no_events
}

t_release_refuses_image_without_lease_support() {
    bg_world
    add_image v0 org.opencontainers.image.version=2.8.16
    set_tag wikantik:old v0
    run_bg release wikantik:old
    expect_rc 1
    expect_out 'lease'
    expect_no_events
}

t_release_refuses_missing_image() {
    bg_world
    run_bg release wikantik:nope
    expect_rc 1
    expect_no_events
}

t_release_refuses_in_single() {
    single_world
    run_bg release wikantik:latest
    expect_rc 1
    expect_no_events
}

t_release_migration_fails() {
    bg_world
    st_put migrate_rc 1
    run_bg release wikantik:latest
    expect_rc 1
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
tag v1 wikantik:green
EOF
    expect_holder wikantik-blue
    [[ "$(ctr_get wikantik-green image)" == sha256:v1 ]] || fail "spare changed"
}

t_release_spare_never_healthy() {
    bg_world
    st_put svcfault/wikantik-green.once unhealthy
    run_bg release wikantik:latest
    expect_rc 1
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
tag v1 wikantik:green
stop wikantik-green
recreate wikantik-green v1
EOF
    expect_holder wikantik-blue
    [[ "$(ctr_get wikantik-green image)" == sha256:v1 ]] || fail "spare not back on its old image"
}

t_release_hold_set_before_handover() {
    bg_world
    st_put sethold-on-create/wikantik-green 1   # someone sets the hold while the spare starts
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'hold'
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
tag v1 wikantik:green
stop wikantik-green
recreate wikantik-green v1
EOF
    expect_holder wikantik-blue
}

t_release_new_slot_never_ready() {
    bg_world
    st_put svcfault/wikantik-green.once never-ready
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'wikantik-blue is active'
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
release-lease wikantik-blue
stop wikantik-blue
stop wikantik-green
rm wikantik-green
start wikantik-blue
takeover wikantik-blue planned
tag v1 wikantik:green
create wikantik-green v1
EOF
    expect_holder wikantik-blue
    expect_running wikantik-blue wikantik-green
    [[ "$(ctr_get wikantik-green image)" == sha256:v1 ]] || fail "spare not back on its old image"
}

t_release_new_slot_stuck_promoting() {
    bg_world
    st_put svcfault/wikantik-green.once stuck-promoting
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'wikantik-blue is active'
    # the stuck slot holds the lease forever: it is removed and its row released (conditionally)
    # BEFORE the old active starts, which then takes it as a planned handover
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
release-lease wikantik-blue
stop wikantik-blue
takeover wikantik-green planned
stop wikantik-green
rm wikantik-green
sql release-held wikantik-green
start wikantik-blue
takeover wikantik-blue planned
tag v1 wikantik:green
create wikantik-green v1
EOF
    expect_holder wikantik-blue
    [[ -z "$(st_get lease/lut)" ]] || fail "recovery must not stamp last_unplanned_takeover"
    [[ "$(ctr_get wikantik-green image)" == sha256:v1 ]] || fail "spare not back on its old image"
}

t_release_old_active_not_stopped() {
    bg_world
    st_put stop_fails/wikantik-blue 1
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'wikantik-blue is still running and active'
    # never two writers: with the old active still running, nothing is started
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
stop wikantik-green
rm wikantik-green
EOF
    expect_holder wikantik-blue
    expect_absent wikantik-green
}

t_release_stuck_promotion_is_capped() {
    bg_world
    st_put svcfault/wikantik-green.once stuck-promoting
    # a boot allowance of 62 s must not become the promotion allowance: PROMOTE_TIMEOUT (1 s) caps it
    local t0=${SECONDS}
    HT=60 PT=1 run_bg release wikantik:latest
    (( SECONDS - t0 < 30 )) || fail "a stuck promotion was waited on for $(( SECONDS - t0 ))s"
    expect_rc 1
    expect_out 'wikantik-blue is active'
    expect_holder wikantik-blue
}

t_promotion_clock_starts_at_takeover() {
    bg_world
    st_put svcfault/wikantik-green.once stuck-promoting
    # green takes the released lease within a second and sticks; with a 32 s handover allowance, the
    # 1 s promotion window must run from that moment, not from the end of the handover allowance
    local t0=${SECONDS}
    RT=30 PT=1 run_bg release wikantik:latest
    (( SECONDS - t0 < 20 )) || fail "gave up on the stuck promotion only after $(( SECONDS - t0 ))s"
    expect_rc 1
    expect_out 'wikantik-blue is active'
}

t_recover_releases_old_active_row() {
    bg_world
    st_put norelease-on-stop/wikantik-blue 1          # its stop timed out: the row still names it
    st_put svcfault/wikantik-green.once never-ready
    run_bg release wikantik:latest
    expect_rc 1
    # the old active's own dead row is released too, so its comeback is a planned takeover
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
stop wikantik-blue
stop wikantik-green
rm wikantik-green
sql release-held wikantik-blue
start wikantik-blue
takeover wikantik-blue planned
tag v1 wikantik:green
create wikantik-green v1
EOF
    [[ -z "$(st_get lease/lut)" ]] || fail "the comeback must not count as an unplanned failover"
}

t_lease_period_mismatch_warns() {
    bg_world
    st_put lease/period 30   # the app runs a 30 s lease; the script was told 1 s
    run_bg release wikantik:latest
    expect_rc 0
    expect_out 'WARN .*lease period .*30'
    # the row is authoritative: this run's waits are sized for 30 s (boot: HT 2 + 2 x 30)
    expect_out 'waiting up to 62s for a healthy standby'
}

t_release_hold_set_at_stop() {
    bg_world
    st_put sethold-on-stop/wikantik-blue 1   # the hold lands just before the drain: HOLD_SET, no release
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'the hold is set; no slot will take over until it is cleared'
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
stop wikantik-blue
stop wikantik-green
rm wikantik-green
sql release-held wikantik-blue
start wikantik-blue
EOF
    # blue's drain refused (HOLD_SET), so its dead row is released for it: once the hold is cleared,
    # its comeback is a planned takeover
    expect_running wikantik-blue
    expect_absent wikantik-green
    [[ "$(st_get lease/released)" == t ]] || fail "blue's dead row was not released"
}

t_release_unreleased_stop_waits_for_expiry() {
    bg_world
    st_put norelease-on-stop/wikantik-blue 1   # the stop timed out: the row expires, no release
    # The row must agree with LS=4: the script sizes its waits from the row's period (check_lease_period),
    # and the stub's default 1 s row would shrink the allowance below to 2 s (a CI flake).
    st_put lease/period 4
    # READY_TIMEOUT 0: only the 2 x LEASE_SECONDS allowance (8 s; at least 7 s of wall time, as
    # SECONDS ticks on whole seconds) covers the stub's 1.5 s wall-clock expiry. The margin is wide on
    # purpose: each poll spawns stub processes, and a loaded machine stretched a 3 s allowance past it.
    RT=0 LS=4 run_bg release wikantik:latest
    expect_rc 0
    expect_out 'waiting up to 8s for wikantik-green to become active'
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
stop wikantik-blue
takeover wikantik-green unplanned
start wikantik-blue
EOF
    expect_holder wikantik-green
}

t_release_slow_promotion_is_waited_for() {
    bg_world
    # promotion outlasts READY_TIMEOUT + 2 x LEASE_SECONDS (2 s) but not that plus PROMOTE_TIMEOUT (14 s)
    RT=0 PT=12 PROMOTE=25 run_bg release wikantik:latest
    expect_rc 0
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
release-lease wikantik-blue
stop wikantik-blue
takeover wikantik-green planned
start wikantik-blue
EOF
    expect_holder wikantik-green
}

t_release_old_active_not_back_is_warning() {
    bg_world
    st_put svcfault/wikantik-blue.once unhealthy
    run_bg release wikantik:latest
    expect_rc 0
    expect_out 'WARN'
    expect_events <<'EOF'
tag v3 wikantik:green
migrate wikantik-green v3
stop wikantik-green
recreate wikantik-green v3
release-lease wikantik-blue
stop wikantik-blue
takeover wikantik-green planned
start wikantik-blue
EOF
    expect_holder wikantik-green
}

t_release_new_slot_ready_beside_active_is_removed() {
    bg_world
    add_image v4 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.9.1 fault=single
    set_tag wikantik:rogue v4
    allow_violations
    local t0=${SECONDS}
    HT=60 run_bg release wikantik:rogue
    (( SECONDS - t0 < 20 )) || fail "the rogue slot was not removed at once ($(( SECONDS - t0 ))s)"
    expect_rc 1
    expect_out 'answers readiness 200'
    expect_events <<'EOF'
tag v4 wikantik:green
migrate wikantik-green v4
stop wikantik-green
recreate wikantik-green v4
stop wikantik-green
rm wikantik-green
tag v1 wikantik:green
create wikantik-green v1
EOF
    expect_holder wikantik-blue
    [[ "$(writers)" == wikantik-blue ]] || fail "writers now: $(writers)"
    grep -q 'two writers (wikantik-blue wikantik-green)' "${BGSTUB_STATE}/violations" || fail "expected the rogue window"
}

# Lease support (spec D4): the label, or a release X.Y.Z at or above 2.8.17; nothing else.
lease_case() {  # lease_case LABELS… -- accept|refuse
    bg_world
    local labels=() want
    while [[ "$1" != -- ]]; do labels+=("$1"); shift; done
    want="$2"
    add_image vx "${labels[@]+"${labels[@]}"}"
    set_tag wikantik:x vx
    run_bg release wikantik:x
    if [[ "${want}" == accept ]]; then
        expect_rc 0
        [[ "$(head -n1 "${BGSTUB_STATE}/events.log")" == "tag vx wikantik:green" ]] || fail "not accepted: ${OUT}"
    else
        expect_rc 1
        expect_out 'lease'
        expect_no_events
    fi
}
t_lease_support_label_true()      { lease_case com.wikantik.ha.lease-supported=true -- accept; }
t_lease_support_label_with_snapshot() { lease_case com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.8.18-SNAPSHOT -- accept; }
t_lease_support_2_8_17()          { lease_case org.opencontainers.image.version=2.8.17 -- accept; }
t_lease_support_2_9_0()           { lease_case org.opencontainers.image.version=2.9.0 -- accept; }
t_lease_support_10_0_0()          { lease_case org.opencontainers.image.version=10.0.0 -- accept; }
t_lease_refused_2_8_16()          { lease_case org.opencontainers.image.version=2.8.16 -- refuse; }
t_lease_refused_2_7_99()          { lease_case org.opencontainers.image.version=2.7.99 -- refuse; }
t_lease_refused_calver()          { lease_case org.opencontainers.image.version=26.04 -- refuse; }
t_lease_refused_missing()         { lease_case -- refuse; }
t_lease_refused_snapshot()        { lease_case org.opencontainers.image.version=2.8.18-SNAPSHOT -- refuse; }
t_lease_refused_label_false()     { lease_case com.wikantik.ha.lease-supported=false org.opencontainers.image.version=2.8.16 -- refuse; }

# ======================= rollback =======================

t_rollback_happy_path() {
    bg_world
    run_bg rollback
    expect_rc 0
    expect_events <<'EOF'
release-lease wikantik-blue
stop wikantik-blue
takeover wikantik-green planned
rm wikantik-blue
tag v1 wikantik:blue
create wikantik-blue v1
EOF
    expect_holder wikantik-green
    expect_running wikantik-blue wikantik-green proxy
    [[ "$(ctr_get wikantik-blue image)" == sha256:v1 ]] || fail "vacated slot must run the new active's image"
}

t_rollback_refuses_hold() {
    bg_world
    set_lease hold=t
    run_bg rollback
    expect_rc 1
    expect_out 'hold'
    expect_no_events
}

t_rollback_refuses_unhealthy_spare() {
    bg_world
    st_put ctr/wikantik-green/fault unhealthy
    run_bg rollback
    expect_rc 1
    expect_out 'standby'
    expect_no_events
}

t_rollback_refuses_missing_spare() {
    bg_world
    rm -rf "${BGSTUB_STATE}/ctr/wikantik-green"
    run_bg rollback
    expect_rc 1
    expect_no_events
}

t_rollback_spare_never_takes_over() {
    bg_world
    # healthy standby at the check, but it never takes the lease
    st_put ctr/wikantik-green/fault never-ready
    run_bg rollback
    expect_rc 1
    expect_events <<'EOF'
release-lease wikantik-blue
stop wikantik-blue
rm wikantik-blue
stop wikantik-green
rm wikantik-green
create wikantik-blue v2
takeover wikantik-blue planned
create wikantik-green v1
EOF
    expect_holder wikantik-blue
    expect_running wikantik-blue wikantik-green
    expect_out 'wikantik-blue is active'
}

t_rollback_spare_stuck_promoting() {
    bg_world
    st_put ctr/wikantik-green/fault stuck-promoting
    run_bg rollback
    expect_rc 1
    expect_events <<'EOF'
release-lease wikantik-blue
stop wikantik-blue
takeover wikantik-green planned
rm wikantik-blue
stop wikantik-green
rm wikantik-green
sql release-held wikantik-green
create wikantik-blue v2
takeover wikantik-blue planned
create wikantik-green v1
EOF
    expect_holder wikantik-blue
    [[ -z "$(st_get lease/lut)" ]] || fail "recovery must not stamp last_unplanned_takeover"
    expect_out 'wikantik-blue is active'
}

# ======================= two writers =======================

t_two_ready_slots_non_holder_removed() {
    bg_world
    st_put ctr/wikantik-green/fault single   # green answers ready 200 beside the active blue
    allow_violations
    run_bg release wikantik:latest
    expect_rc 1
    expect_out 'removed wikantik-green'
    expect_events <<'EOF'
stop wikantik-green
rm wikantik-green
EOF
    expect_holder wikantik-blue
    expect_absent wikantik-green
}

t_active_removes_ready_non_holder() {
    bg_world
    st_put ctr/wikantik-green/fault single
    allow_violations
    run_bg active
    expect_rc 1
    expect_events <<'EOF'
stop wikantik-green
rm wikantik-green
EOF
}

# ======================= queries =======================

t_reset_lease() {
    # as remote.sh restore runs it: after the restore, before `up` (no slot running)
    bg_world
    rm -rf "${BGSTUB_STATE}/ctr/wikantik-blue" "${BGSTUB_STATE}/ctr/wikantik-green"
    set_lease hold=t
    run_bg reset-lease
    expect_rc 0
    expect_events <<'EOF'
sql reset-lease
EOF
    [[ "$(st_get lease/hold)" == f && "$(st_get lease/released)" == t ]] || fail "row not reset"
}

t_reset_lease_refuses_running_slot() {
    bg_world
    run_bg reset-lease
    expect_rc 1
    expect_out 'running'
    expect_no_events
    expect_holder wikantik-blue
}

t_clear_hold_bluegreen() {
    bg_world
    set_lease hold=t lut="2026-12-04 00:00:01+00"
    run_bg clear-hold
    expect_rc 0
    expect_events <<'EOF'
sql clear-hold
EOF
    [[ "$(st_get lease/hold)" == f ]] || fail "hold left set"
    [[ -z "$(st_get lease/lut)" ]] || fail "clearing a set hold must reset last_unplanned_takeover, as the app does"
    expect_holder wikantik-blue
}

t_clear_hold_single_without_slots() {
    single_world
    set_lease hold=t
    run_bg clear-hold
    expect_rc 0
    expect_events <<'EOF'
sql clear-hold
EOF
    [[ "$(st_get lease/hold)" == f ]] || fail "hold left set"
}

t_clear_hold_refuses_single_beside_a_slot() {
    # an interrupted enable: the single container still runs and a slot container exists. Cleared,
    # the hold would let the slot take the lease and write beside the single container.
    local state
    for state in running exited; do
        rm -rf "${BGSTUB_STATE}/ctr" && mkdir -p "${BGSTUB_STATE}/ctr"
        : > "${BGSTUB_STATE}/events.log"
        single_world
        put_ctr wikantik-green v2 "${state}"
        set_lease hold=t
        run_bg clear-hold
        expect_rc 1
        expect_out 'refusing'
        expect_out 'wikantik-green'
        expect_out 'bin/bluegreen.sh disable'
        expect_no_events
        [[ "$(st_get lease/hold)" == t ]] || fail "the hold was cleared beside the single container (${state} slot)"
    done
    rm -rf "${BGSTUB_STATE}/ctr/wikantik-green"
}

t_clear_hold_refuses_when_state_unknown() {
    single_world
    set_lease hold=t
    : > "${BGSTUB_STATE}/ps_down"
    run_bg clear-hold
    expect_rc 1
    expect_out 'refusing'
    expect_no_events
    [[ "$(st_get lease/hold)" == t ]] || fail "the hold was cleared with the containers' state unknown"
}

t_active_and_spare() {
    bg_world
    run_bg active
    expect_rc 0
    [[ "${OUT}" == wikantik-blue ]] || fail "active printed '${OUT}'"
    run_bg spare
    expect_rc 0
    [[ "${OUT}" == wikantik-green ]] || fail "spare printed '${OUT}'"
    expect_no_events
}

t_active_fails_without_active() {
    bg_world
    set_lease holder= released=t
    st_put ctr/wikantik-blue/fault never-ready
    st_put ctr/wikantik-green/fault never-ready
    run_bg active
    expect_rc 1
    run_bg spare
    expect_rc 1
    expect_no_events
}

t_spare_fails_without_healthy_spare() {
    bg_world
    st_put ctr/wikantik-green/fault unhealthy
    run_bg spare
    expect_rc 1
}

t_active_fails_in_single() {
    single_world
    run_bg active
    expect_rc 1
    expect_out 'single'
}

t_status_json_bluegreen() {
    bg_world
    run_bg status --json
    expect_rc 0
    expect_no_events
    jq -e '
        .topology == "bluegreen"
        and .slots.blue.state == "running" and .slots.blue.version == "2.8.18"
        and .slots.blue.health == 200 and .slots.blue.role == "active"
        and .slots.green.state == "running" and .slots.green.version == "2.8.17"
        and .slots.green.health == 200 and .slots.green.role == "standby"
        and (.lease.holder | startswith("blue-")) and .lease.epoch == 3
        and .lease.released == false and .lease.hold == false
        and .lease.holder_version == "2.8.18" and (.lease.expires | type) == "string"
        and .proxy.state == "running"
        and (keys == ["lease","proxy","slots","topology"])
        and (.slots | keys) == ["blue","green"]
        and (.slots.blue | keys) == ["health","role","state","version"]
        and (.lease | keys) == ["epoch","expires","hold","holder","holder_version","released"]
    ' <<<"${OUT}" >/dev/null || fail "unexpected status --json: ${OUT}"
}

t_status_json_single() {
    single_world
    run_bg status --json
    expect_rc 0
    jq -e '
        .topology == "single"
        and .slots.blue.state == "absent" and .slots.blue.role == null and .slots.blue.health == null
        and .slots.blue.version == null
        and .proxy.state == "absent" and .lease.hold == false and .lease.holder == null
    ' <<<"${OUT}" >/dev/null || fail "unexpected status --json: ${OUT}"
}

t_status_human() {
    bg_world
    run_bg status
    expect_rc 0
    expect_out '^topology: bluegreen'
    expect_out 'wikantik-blue .*running.*2\.8\.18.*active'
    expect_out 'wikantik-green .*standby'
    expect_out 'lease: .*holder blue-'
    expect_out '^proxy: running'
    expect_out '^note: WIKANTIK_TUNNEL_CONNECTOR is not set'
    expect_no_events
}

t_status_human_with_the_tunnel_connector_named() {
    bg_world
    echo 'WIKANTIK_TUNNEL_CONNECTOR=192.0.2.50' >> "${PROJ}/.env"
    run_bg status
    expect_rc 0
    expect_out '^proxy: running'
    if grep -q 'WIKANTIK_TUNNEL_CONNECTOR' <<<"${OUT}"; then fail "a note about a setting that is there: ${OUT}"; fi
}

# ======================= lock =======================

hold_lock() {  # the test plays "another bluegreen.sh run": fd 8 holds the lock until the case ends
    exec 8>>"${PROJ}/.bluegreen.lock"
    flock -n 8 || fail "could not take the lock for the test"
}

t_lock_refuses_every_mutating_subcommand() {
    bg_world
    hold_lock
    local c
    for c in enable disable "release wikantik:latest" rollback reset-lease clear-hold; do
        # shellcheck disable=SC2086
        run_bg ${c}
        expect_rc 1
        expect_out 'another bluegreen.sh run holds the lock \(see \.bluegreen\.log\)'
    done
    expect_no_events
    expect_holder wikantik-blue
}

t_lock_readers_never_block_nor_remove() {
    bg_world
    hold_lock
    run_bg status
    expect_rc 0
    run_bg active
    expect_rc 0
    [[ "${OUT}" == wikantik-blue ]] || fail "active printed '${OUT}'"
    # a second writer seen while another run holds the lock: reported, not removed
    st_put ctr/wikantik-green/fault single
    allow_violations
    run_bg active
    expect_rc 1
    expect_out 'Not removing either: another bluegreen.sh run holds the lock'
    expect_no_events
    expect_running wikantik-green
    st_put ctr/wikantik-green/fault ""   # the world's own rogue; end the case with one writer
}

t_reader_probe_does_not_fail_release() {
    bg_world
    # a reader (active/spare) holds its brief shared probe while the release starts
    ( flock -s 7; sleep 1.5 ) 7>>"${PROJ}/.bluegreen.lock" &
    local pid=$!
    sleep 0.3
    LW=5 run_bg release wikantik:latest
    wait "${pid}" || true
    expect_rc 0
    expect_holder wikantik-green
}

t_concurrent_runs_second_refused() {
    bg_world
    local f="${TMP}/${CASE}/first.out" rc1
    # a slow release (promotion takes a few seconds) …
    PATH="${STUBS}:${PATH}" HEALTH_TIMEOUT=2 READY_TIMEOUT=0 LEASE_SECONDS=1 PROMOTE_TIMEOUT=12 BLUEGREEN_POLL=0.1 \
        BGSTUB_PROMOTE_POLLS=25 "${SCRIPT}" --project-dir "${PROJ}" release wikantik:latest >"${f}" 2>&1 &
    local pid=$!
    sleep 1
    # … and an operator's rollback while it runs
    run_bg rollback
    expect_rc 1
    expect_out 'another bluegreen.sh run holds the lock'
    set +e; wait "${pid}"; rc1=$?; set -e
    [[ "${rc1}" == 0 ]] || fail "the first run failed: $(cat "${f}")"
    expect_holder wikantik-green
    ! grep -q 'rm wikantik-blue' "${BGSTUB_STATE}/events.log" || fail "the refused rollback touched a slot"
}

t_log_rotation() {
    bg_world
    rm -rf "${BGSTUB_STATE}/ctr/wikantik-blue" "${BGSTUB_STATE}/ctr/wikantik-green"
    head -c 1048577 /dev/zero | tr '\0' 'x' > "${PROJ}/.bluegreen.log"
    run_bg reset-lease
    expect_rc 0
    [[ "$(wc -c < "${PROJ}/.bluegreen.log.1")" -eq 1048577 ]] || fail "the old log was not kept as .bluegreen.log.1"
    [[ "$(wc -c < "${PROJ}/.bluegreen.log")" -lt 4096 ]] || fail ".bluegreen.log was not started afresh"
    grep -q 'resetting the lease row' "${PROJ}/.bluegreen.log" || fail "the new log lacks this run"
}

# ======================= output =======================

t_closed_output_and_log() {
    single_world
    # the caller is gone (ssh dropped): stdout and stderr closed; the command must still finish
    set +e
    PATH="${STUBS}:${PATH}" HEALTH_TIMEOUT=2 READY_TIMEOUT=2 LEASE_SECONDS=1 BLUEGREEN_POLL=0.1 \
        "${SCRIPT}" --project-dir "${PROJ}" enable >&- 2>&-
    RC=$?; OUT=""
    set -e
    expect_rc 0
    grep -q '^create wikantik-green v2$' "${BGSTUB_STATE}/events.log" || fail "enable did not finish"
    grep -Eq '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}[^ ]* bluegreen.sh: 7/7 ' "${PROJ}/.bluegreen.log" \
        || fail ".bluegreen.log lacks timestamped step lines: $(cat "${PROJ}/.bluegreen.log" 2>/dev/null)"
}

t_broken_pipe_and_hangup() {
    bg_world
    set +e
    PATH="${STUBS}:${PATH}" HEALTH_TIMEOUT=2 READY_TIMEOUT=2 LEASE_SECONDS=1 BLUEGREEN_POLL=0.1 \
        "${SCRIPT}" --project-dir "${PROJ}" release wikantik:latest 2>&1 | head -n1 >/dev/null
    RC=${PIPESTATUS[0]}; OUT=""
    set -e
    expect_rc 0
    grep -q '^start wikantik-blue$' "${BGSTUB_STATE}/events.log" || fail "release did not finish after the pipe closed"

    : > "${BGSTUB_STATE}/events.log"
    PATH="${STUBS}:${PATH}" HEALTH_TIMEOUT=2 READY_TIMEOUT=2 LEASE_SECONDS=1 BLUEGREEN_POLL=0.1 \
        "${SCRIPT}" --project-dir "${PROJ}" rollback >/dev/null 2>&1 &
    local pid=$!
    sleep 0.5
    kill -HUP "${pid}" 2>/dev/null || true
    set +e; wait "${pid}"; RC=$?; set -e
    expect_rc 0
    grep -q '^create wikantik-green v2$' "${BGSTUB_STATE}/events.log" || fail "rollback did not finish after SIGHUP"
}

t_status_json_control_chars() {
    bg_world
    add_image v2 "org.opencontainers.image.version=2.8.18$(printf '\t')x$(printf '\001')"
    run_bg status --json
    expect_rc 0
    jq -e '.slots.blue.version == "2.8.18\tx\u0001"' <<<"${OUT}" >/dev/null || fail "bad JSON: ${OUT}"
}

# ======================= run =======================

command -v jq >/dev/null || { echo "test-bluegreen.sh: jq is required" >&2; exit 1; }
[[ -x "${STUBS}/docker" ]] || { echo "test-bluegreen.sh: ${STUBS}/docker is not executable" >&2; exit 1; }

# Optional argument: a regex; only the cases whose names match run.
for t in $(declare -F | awk '{print $3}' | grep '^t_'); do
    if [[ -n "${1:-}" && ! "${t}" =~ $1 ]]; then continue; fi
    run_case "${t}"
done

echo
echo "test-bluegreen.sh: ${PASSED} passed, ${#FAILED[@]} failed"
if (( ${#FAILED[@]} )); then
    printf '  failed: %s\n' "${FAILED[@]}" >&2
    exit 1
fi
