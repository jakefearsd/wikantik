#!/usr/bin/env bash
# Tests for bin/bluegreen-drill.sh (blue/green stage E, spec E3): the drill runner.
#
# Style: the "host" is this machine. A fake `ssh` (bin/tests/bluegreen-drill-stubs/ssh) runs the
# runner's remote scripts here in bash, with a fake `docker` first on PATH: the drill stub answers the
# runner's own calls (pause, the host-pid kill, events, stop/kill/start, the lease SELECT, /metrics)
# and hands everything else to bin/tests/bluegreen-stubs/docker, whose scripted world (slots, the
# ha_lease row, the role machines) the real bin/bluegreen.sh drives in the scratch project folder, as
# in test-bluegreen.sh. A fake `curl` is the proxy (it holds a request while no slot is active), and
# fake `getent`, `hostname` and `uptime` answer the docker1 guard and the reboot check. Timings are
# scaled down through the runner's DRILL_* settings. No real ssh, docker or network is ever used.
#
# Usage: bin/tests/test-bluegreen-drill.sh [REGEX]   (only the cases whose names match)
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
STUBS="${REPO_ROOT}/bin/tests/bluegreen-stubs"
DSTUBS="${REPO_ROOT}/bin/tests/bluegreen-drill-stubs"
SCRIPT="${DRILL_SCRIPT:-${REPO_ROOT}/bin/bluegreen-drill.sh}"   # override: run the suite against a mutant
PASSWORD='s3cr3t "drill" pw\x'

TMP="$(mktemp -d)"
trap 'if [[ -n "${DRILL_TEST_KEEP:-}" ]]; then echo "kept ${TMP}" >&2; else rm -rf "${TMP}"; fi' EXIT

PASSED=0
FAILED=()

fail() { echo "FAIL: ${CASE}: $*" >&2; exit 1; }

# ---------- per-case world ----------

setup() {
    CDIR="${TMP}/${CASE}"
    export BGSTUB_STATE="${CDIR}/state"
    PROJ="${CDIR}/proj"
    OUTD="${CDIR}/out"
    mkdir -p "${BGSTUB_STATE}" "${PROJ}/bin" "${PROJ}/docker/proxy" "${OUTD}"
    : > "${PROJ}/docker-compose.yml"; : > "${PROJ}/docker-compose.prod.yml"; : > "${PROJ}/docker-compose.bluegreen.yml"
    ln -s "${REPO_ROOT}/bin/bluegreen.sh" "${PROJ}/bin/bluegreen.sh"
    printf ':8080 {\n\treverse_proxy wikantik-blue:8080 wikantik-green:8080 {\n\t\tlb_try_duration 60s\n\t}\n}\n' \
        > "${PROJ}/docker/proxy/Caddyfile"
    # shellcheck source=bin/tests/bluegreen-stubs/lib.sh
    . "${STUBS}/lib.sh"
    init_world
    ENVF="${CDIR}/remote-test.env"
    PRODENV="${CDIR}/remote.env"
    write_env docker2
    echo "REMOTE_HOST=docker1" > "${PRODENV}"
    printf '%s\n' "docker1 192.168.7.10" "docker1.lan 192.168.7.10" "docker2 192.168.7.20" "docker2.lan 192.168.7.20" \
        > "${BGSTUB_STATE}/hosts"
    PWF="${CDIR}/drill-password"
    ( umask 077; printf '%s\n' "${PASSWORD}" > "${PWF}" )
    local auth="drill:${PASSWORD//\\/\\\\}"
    st_put expected_auth "${auth//\"/\\\"}"
    st_put boot_time "2026-01-01 00:00:00"
}

write_env() {  # write_env REMOTE_HOST
    cat > "${ENVF}" <<EOF
REMOTE_HOST=$1
REMOTE_USER=jake
REMOTE_REPO_DIR=${PROJ}
REMOTE_PAGES_DIR=/srv/pages
REMOTE_BACKUP_DIR=/srv/backups
SSH_CONTROL_DIR=${CDIR}/cm
EOF
}

# blue/green: blue active on v2 (2.8.18), green the warm spare on v1 (2.8.17), the proxy and the db up;
# wikantik:drill-next is v3 (2.9.0), the second image a release drill hands over to.
bg_world() {
    add_image v1 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.8.17
    add_image v2 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.8.18
    add_image v3 com.wikantik.ha.lease-supported=true org.opencontainers.image.version=2.9.0
    set_tag wikantik:blue v2
    set_tag wikantik:green v1
    set_tag wikantik:drill-next v3
    put_ctr wikantik-blue v2
    put_ctr wikantik-green v1
    put_ctr proxy caddy
    put_ctr db caddy
    put_holder wikantik-blue
    set_lease epoch=3 holder_version=2.8.18 period=1
    echo bluegreen > "${PROJ}/.topology"
}

# run_drill ARGS… — sets RC, OUT (stdout+stderr) and RUN (the run's evidence folder, if one was made).
# Reads every 0.5 s (the runner's default) and host samples every 1 s: every stub call takes one lock, and
# reads at 0.2 s with samples at 0.5 s queued more calls than the lock serves, so samples fell seconds
# behind and takeover limits failed on a loaded machine. Writes stay at 0.5 s for the write-pause limits.
# DL: the lease seconds the runner assumes; SLACK: its takeover slack.
run_drill() {
    local outarg=(--out "${OUTD}")
    if [[ -n "${NO_OUT:-}" ]]; then outarg=(); fi
    set +e
    mkdir -p "${CDIR}/tmp"
    OUT="$(cd "${CDIR}" && PATH="${DSTUBS}:${PATH}" REMOTE_ENV_FILE="${ENVF}" DRILL_PROD_ENV_FILE="${PRODENV}" TMPDIR="${CDIR}/tmp" \
        DRILL_USER="${DUSER-drill}" DRILL_PASSWORD_FILE="${DPWF-${PWF}}" \
        DRILL_LEASE_SECONDS="${DL:-3}" DRILL_RENEW_SECONDS=1 DRILL_POLL_SECONDS="${DP:-1}" DRILL_TAKEOVER_SLACK="${SLACK:-4}" \
        DRILL_PROXY_HOLD_SECONDS=3 DRILL_HOLD_MINUTES=30 DRILL_RECOVER_TIMEOUT="${RECOVER:-25}" DRILL_HANDOVER_TIMEOUT=25 \
        DRILL_STACK_TIMEOUT=30 DRILL_REBOOT_TIMEOUT=30 DRILL_DB_RECOVER_SECONDS="${DBR:-5}" \
        DRILL_READ_INTERVAL=0.5 DRILL_WRITE_INTERVAL=0.5 DRILL_SAMPLE_INTERVAL=1 DRILL_SETTLE_SECONDS=1 \
        DRILL_SSH_TIMEOUT=60 DRILL_BASE_URL="${BASE_URL:-}" DRILL_READER_STALL_SECONDS="${STALL:-}" \
        HEALTH_TIMEOUT=3 READY_TIMEOUT=3 LEASE_SECONDS=1 PROMOTE_TIMEOUT=3 BLUEGREEN_LOCK_WAIT=3 \
        BLUEGREEN_POLL=0.1 BGSTUB_LEASE_US=1500000 BGSTUB_PROMOTE_POLLS=0 DRILLSTUB_PROXY_HOLD=3 \
        "${SCRIPT}" "${outarg[@]}" "$@" 2>&1)"
    RC=$?
    set -e
    RUN="$(find "${OUTD}" -mindepth 1 -maxdepth 1 -type d -name '*-*T*Z' 2>/dev/null | sort | tail -1)"
}

# ---------- assertions ----------

expect_rc()   { [[ "${RC}" == "$1" ]] || fail "exit ${RC}, want $1; output:
${OUT}"; }
expect_out()  { grep -Eq -- "$1" <<<"${OUT}" || fail "output lacks /$1/:
${OUT}"; }
summary()     { [[ -n "${RUN}" && -f "${RUN}/summary.md" ]] || fail "no summary.md (run folder '${RUN}'); output:
${OUT}"; cat "${RUN}/summary.md"; }
expect_summary() { summary | grep -Eq -- "$1" || fail "summary.md lacks /$1/:
$(summary)
--- output
${OUT}"; }
expect_result() {  # expect_result DRILL RESULT — the drill's row in the summary table
    summary | grep -Eq -- "^\| $1 +\| $2 " || fail "summary.md has no row '| $1 | $2':
$(summary)
--- output
${OUT}"
}
expect_event()    { grep -Eq -- "$1" "${BGSTUB_STATE}/events.log" || fail "no event /$1/:
$(cat "${BGSTUB_STATE}/events.log")
--- output
${OUT}"; }
expect_no_event() { ! grep -Eq -- "$1" "${BGSTUB_STATE}/events.log" || fail "unexpected event /$1/:
$(cat "${BGSTUB_STATE}/events.log")"; }
expect_no_ssh()   { [[ ! -s "${BGSTUB_STATE}/ssh-calls.log" ]] || fail "the host was contacted:
$(cat "${BGSTUB_STATE}/ssh-calls.log")"; }
expect_active()   { is_active "$1" || fail "$1 is not active (holder '$(st_get lease/holder)'); output:
${OUT}"; }
expect_image()    { [[ "$(ctr_get "$1" image)" == "sha256:$2" ]] || fail "$1 runs $(ctr_get "$1" image), want $2"; }
# the password never leaves its file: not in any argv, output, log or evidence file
expect_no_password() {
    local hits
    hits="$(grep -rlF -- 'drill" pw' "${CDIR}" 2>/dev/null | grep -vxF -e "${PWF}" -e "${BGSTUB_STATE}/expected_auth" || true)"
    [[ -z "${hits}" ]] || fail "the drill password shows in: ${hits}"
    ! grep -qF -- 'drill" pw' <<<"${OUT}" || fail "the drill password shows in the output"
}

# the writer's session folder (mktemp -d under TMPDIR, which the cases point at the case folder) is gone
expect_no_session_left() {
    ! compgen -G "${CDIR}/tmp/bluegreen-drill-session.*" >/dev/null || fail "a writer session folder was left: $(ls -d "${CDIR}"/tmp/bluegreen-drill-session.*)"
}

run_case() {
    CASE="$1"
    set +e
    ( set -e; setup; "${CASE}" )
    local rc=$?
    set -e
    if (( rc == 0 )); then
        PASSED=$((PASSED + 1)); echo "ok: ${CASE}"
    else
        FAILED+=("${CASE}")
    fi
}

# ======================= usage and refusals =======================

t_help() {
    run_drill --help
    expect_rc 0
    for w in 'bin/bluegreen-drill.sh' 'REMOTE_ENV_FILE' '--writes' '--disruptive' '--image' '--out' \
             'release' 'rollback' 'kill' 'pause' 'dbrestart' 'hold' 'stackrestart' 'reboot-prepare' 'reboot-verify' \
             'DRILL_USER' 'DRILL_PASSWORD_FILE' 'summary.md' 'Exit codes' '\.local/state/wikantik-bluegreen-drill' 'DRILL_POLL_SECONDS \(1\)' 'DRILL_WRITE_PAUSE_MAX \(12\)'; do
        expect_out "${w}"
    done
}

t_usage_errors() {
    bg_world
    run_drill; expect_rc 2
    run_drill bogus; expect_rc 2
    run_drill --image; expect_rc 2
    run_drill --bogus rollback; expect_rc 2
    run_drill --out; expect_rc 2
    expect_no_ssh
}

t_disruptive_refused_without_flag() {
    bg_world
    local d
    for d in kill pause dbrestart stackrestart; do
        run_drill "${d}"
        expect_rc 2
        expect_out "--disruptive"
    done
    run_drill rollback kill
    expect_rc 2
    expect_no_ssh
    [[ ! -s "${BGSTUB_STATE}/events.log" ]] || fail "something changed: $(cat "${BGSTUB_STATE}/events.log")"
}

t_release_needs_image() {
    bg_world
    run_drill release
    expect_rc 2
    expect_out '--image'
    expect_no_ssh
}

# ======================= --writes never against docker1 =======================

t_writes_refused_same_name() {
    bg_world
    write_env docker1
    run_drill --writes rollback
    expect_rc 2
    expect_out 'docker1'
    expect_no_ssh
}

t_writes_refused_alias_with_docker1_address() {
    bg_world
    write_env prodbox
    echo "prodbox 192.168.7.10" >> "${BGSTUB_STATE}/hosts"
    run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_refused_ip_literal() {
    bg_world
    write_env 192.168.7.10
    run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_refused_ssh_alias() {
    bg_world
    write_env p1
    echo "p1 docker1.lan" > "${BGSTUB_STATE}/ssh-aliases"
    run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_refused_short_name() {
    bg_world
    write_env DOCKER1.lan
    : > "${BGSTUB_STATE}/hosts"   # nothing resolves: the name alone must refuse
    run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_refused_without_prod_env_file() {
    bg_world
    rm -f "${PRODENV}"
    write_env docker1.lan
    run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_refused_unresolvable() {
    bg_world
    write_env nowhere
    run_drill --writes rollback
    expect_rc 2
    expect_out 'resolve'
    expect_no_ssh
}

t_writes_refused_base_url_on_docker1() {
    bg_world
    BASE_URL="http://docker1.lan:8080" run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_refused_host_says_docker1() {
    bg_world
    echo docker1 > "${BGSTUB_STATE}/hostname"
    run_drill --writes rollback
    expect_rc 2
    expect_out 'docker1'
    expect_no_event 'stop|rm|create|recreate|sql'
    expect_no_session_left
}

t_writes_refused_by_repo_remote_env_despite_override() {
    bg_world
    # a copy of the runner in a repo whose remote.env names docker1 as "prodalias" (its own address)
    mkdir -p "${CDIR}/fakerepo/bin"
    cp "${SCRIPT}" "${CDIR}/fakerepo/bin/bluegreen-drill.sh"
    echo "REMOTE_HOST=prodalias" > "${CDIR}/fakerepo/remote.env"
    echo "prodalias 192.168.7.99" >> "${BGSTUB_STATE}/hosts"
    write_env prodalias
    SCRIPT="${CDIR}/fakerepo/bin/bluegreen-drill.sh" run_drill --writes rollback
    expect_rc 2
    expect_out 'prodalias'
    expect_no_ssh
}

t_writes_refused_when_host_name_empty() {
    bg_world
    : > "${BGSTUB_STATE}/hostname"
    run_drill --writes rollback
    expect_rc 2
    expect_out 'name'
    expect_no_event 'stop|rm|create|recreate|sql'
    expect_no_session_left
}

t_writes_refused_ip_literal_normalised() {
    bg_world
    write_env 192.168.007.010
    echo "192.168.007.010 192.168.7.10" >> "${BGSTUB_STATE}/hosts"
    run_drill --writes rollback
    expect_rc 2
    expect_no_ssh
}

t_writes_need_the_account() {
    bg_world
    DUSER="" run_drill --writes rollback
    expect_rc 2
    expect_out 'DRILL_USER'
    DPWF="${CDIR}/missing" run_drill --writes rollback
    expect_rc 2
    expect_out 'DRILL_PASSWORD_FILE'
    expect_no_ssh
}

t_no_writes_allowed_against_docker1() {
    bg_world
    write_env docker1
    run_drill reboot-prepare
    expect_rc 0
    expect_result reboot-prepare PASS
}

# ======================= preconditions =======================

t_pre_single_topology() {
    bg_world
    rm -f "${PROJ}/.topology"
    run_drill rollback
    expect_rc 2
    expect_result rollback PRECONDITION
    expect_summary 'topology'
    expect_no_event 'stop|rm|create|recreate'
}

t_pre_no_healthy_standby() {
    bg_world
    st_put ctr/wikantik-green/fault unhealthy
    run_drill rollback
    expect_rc 2
    expect_result rollback PRECONDITION
    expect_summary 'not a healthy standby'
}

t_pre_hold_set() {
    bg_world
    set_lease hold=t
    run_drill rollback
    expect_rc 2
    expect_result rollback PRECONDITION
    expect_summary 'the hold is set'
}

t_pre_host_unreachable() {
    bg_world
    : > "${BGSTUB_STATE}/ssh_fail"
    run_drill rollback
    expect_rc 2
    expect_out 'cannot|unreach'
}

t_pre_stops_later_drills() {
    bg_world
    set_lease hold=t
    run_drill rollback reboot-prepare
    expect_rc 2
    expect_result rollback PRECONDITION
    expect_result reboot-prepare 'NOT RUN'
}

# ======================= the drills =======================

t_release_pass() {
    bg_world
    run_drill --writes --image wikantik:drill-next release
    expect_rc 0
    expect_result release PASS
    expect_active wikantik-green
    expect_image wikantik-green v3
    expect_image wikantik-blue v2
    [[ "${RUN##*/}" =~ ^docker2-[0-9]{8}T[0-9]{6}Z$ ]] || fail "run folder ${RUN##*/} is not <host>-<UTC timestamp>"
    local f
    for f in summary.md run.log reads-release.log writes-release.log samples-release.log metrics-release.log bluegreen-release.log; do
        [[ -s "${RUN}/${f}" ]] || fail "evidence ${f} is missing or empty"
    done
    [[ -s "${BGSTUB_STATE}/writes" ]] || fail "no write reached the proxy"
    expect_summary 'write pause'
    expect_summary 'Result: PASS'
    expect_no_password
    ! grep -rqF 'stub-db-secret' "${OUTD}" || fail "a container environment secret reached the evidence"
}

t_release_fails_on_a_failed_read() {
    bg_world
    st_put fail_reads 2
    run_drill --image wikantik:drill-next release
    expect_rc 1
    expect_result release FAIL
    expect_summary 'reads through the proxy failed'
    expect_summary 'Result: FAIL'
}

t_rollback_pass() {
    bg_world
    run_drill rollback
    expect_rc 0
    expect_result rollback PASS
    expect_active wikantik-green
    expect_image wikantik-blue v1
}

t_default_out_is_the_xdg_state_folder() {
    bg_world
    mkdir -p "${CDIR}/home"
    HOME="${CDIR}/home" XDG_STATE_HOME="" NO_OUT=1 run_drill reboot-prepare
    expect_rc 0
    [[ -s "${CDIR}/home/.local/state/wikantik-bluegreen-drill/docker2-reboot.state" ]] \
        || fail "no state under ~/.local/state/wikantik-bluegreen-drill: $(find "${CDIR}/home" -type f)"
    HOME="${CDIR}/home" XDG_STATE_HOME="${CDIR}/xdg" NO_OUT=1 run_drill reboot-prepare
    expect_rc 0
    [[ -s "${CDIR}/xdg/wikantik-bluegreen-drill/docker2-reboot.state" ]] || fail "XDG_STATE_HOME not honoured"
    ! find "${REPO_ROOT}/target/bluegreen-drill" -name 'docker2-reboot.state' -newer "${PWF}" 2>/dev/null | grep -c . >/dev/null \
        || fail "state went under target/"
}

t_pause_ssh_drop_still_unpauses() {
    bg_world
    echo '^pause wikantik-blue$' > "${BGSTUB_STATE}/ssh_drop_after"   # docker pause ran; the answer is lost
    run_drill --disruptive pause
    expect_rc 1
    expect_result pause FAIL
    expect_event '^unpause wikantik-blue$'
    [[ "$(ctr_get wikantik-blue state)" == running ]] || fail "blue is $(ctr_get wikantik-blue state)"
}

t_stackrestart_fails_when_nothing_restarts() {
    bg_world
    : > "${BGSTUB_STATE}/plain_refuse"
    run_drill --disruptive stackrestart
    expect_rc 1
    expect_result stackrestart FAIL
    expect_summary 'did not restart'
}

t_stackrestart_leaves_exited_containers_alone() {
    bg_world
    put_ctr backup caddy exited
    run_drill --disruptive stackrestart
    expect_rc 0
    expect_result stackrestart PASS
    [[ "$(ctr_get backup state)" == exited ]] || fail "the exited backup container was started ($(ctr_get backup state))"
}

t_reader_stall_fails() {
    bg_world
    st_put curl_sleep 8
    STALL=1 run_drill rollback
    expect_rc 1
    expect_result rollback FAIL
    expect_summary 'reader stalled'
}

t_writer_keeps_one_session() {
    bg_world
    run_drill --writes --image wikantik:drill-next release
    expect_rc 0
    local jars
    jars="$(grep -- '-X PUT' "${BGSTUB_STATE}/curl-calls.log" | sed -n 's/.* -b \([^ ]*\) .*/\1/p' | sort -u)"
    [[ -n "${jars}" && "$(wc -l <<<"${jars}")" == 1 ]] || fail "want one cookie jar on every write; got '${jars}'"
    [[ "$(grep -c -- '-X PUT' "${BGSTUB_STATE}/curl-calls.log")" == "$(grep -- '-X PUT' "${BGSTUB_STATE}/curl-calls.log" | grep -cF -- "-c ${jars}")" ]] \
        || fail "not every write keeps the session (-c)"
    [[ "${jars}" == "${CDIR}/tmp/"* && "${jars}" != "${OUTD}"* ]] || fail "the cookie jar ${jars} is not in TMPDIR, or is in the evidence folder"
    [[ ! -e "${jars%/*}" ]] || fail "the cookie jar folder ${jars%/*} is left behind"
    expect_no_password
}

t_writer_falls_back_without_session() {
    bg_world
    : > "${BGSTUB_STATE}/jar_401"
    run_drill --writes --image wikantik:drill-next release
    expect_rc 0
    expect_result release PASS
    [[ -s "${BGSTUB_STATE}/writes" ]] || fail "no write succeeded"
    expect_summary 'without the session'
    tail -1 "${BGSTUB_STATE}/curl-calls.log" | grep -q -- ' -b ' && grep -q -- '-X PUT' <(tail -1 "${BGSTUB_STATE}/curl-calls.log") \
        && fail "writes still send the cookie jar after a 401"
    return 0
}

t_kill_pass() {
    bg_world
    run_drill --disruptive kill
    expect_rc 0
    expect_result kill PASS
    expect_event '^kill-jvm wikantik-blue$'
    expect_active wikantik-green
    [[ "$(st_get ctr/wikantik-blue/restarts 0)" -ge 1 ]] || fail "blue was not restarted"
    expect_summary 'takeover'
}

t_kill_fails_when_takeover_too_slow() {
    bg_world
    DL=0 DP=0 SLACK=0 run_drill --disruptive kill
    expect_rc 1
    expect_result kill FAIL
    expect_summary 'not within lease \+ poll'
}

t_kill_fails_on_two_writers() {
    bg_world
    st_put svcfault/wikantik-blue.once single   # the killed slot comes back as a single-mode writer
    RECOVER=5 run_drill --disruptive kill
    expect_rc 1
    expect_result kill FAIL
    expect_summary 'two slots answered readiness 200 at once'
}

t_kill_resets_an_armed_window_first() {
    bg_world
    set_lease lut="2026-12-04 00:00:01+00" lut_age=120
    run_drill --disruptive kill
    expect_rc 0
    expect_result kill PASS
    local ev
    ev="$(grep -E '^(sql set-hold|sql clear-hold|kill-jvm)' "${BGSTUB_STATE}/events.log" | tr '\n' ',')"
    [[ "${ev}" == "sql set-hold,sql clear-hold,kill-jvm wikantik-blue,"* ]] || fail "want set-hold, clear-hold, then the kill; got ${ev}"
    expect_summary 'hold window was armed'
}

t_pause_pass() {
    bg_world
    run_drill --disruptive pause
    expect_rc 0
    expect_result pause PASS
    expect_event '^pause wikantik-blue$'
    expect_event '^unpause wikantik-blue$'
    expect_event '^exit3 wikantik-blue$'
    expect_active wikantik-green
    expect_summary 'exited with exit code 3'
}

# no live `docker events` stream (or history) is left behind by this case's run
expect_no_event_stream_left() {
    local p env
    for p in $(pgrep -f 'bluegreen-drill-stubs/docker events' || true); do
        env="$(tr '\0' '\n' < "/proc/${p}/environ" 2>/dev/null || true)"
        if grep -qxF "BGSTUB_STATE=${BGSTUB_STATE}" <<<"${env}"; then
            fail "a docker events stream (pid ${p}) outlived the run"
        fi
    done
}

t_pause_fails_when_exit_code_not_observed() {
    bg_world
    : > "${BGSTUB_STATE}/unpause_no_exit"   # no die at all: neither the stream nor the history sees one
    run_drill --disruptive pause
    expect_rc 1
    expect_result pause FAIL
    expect_summary 'exit code not observed'
    expect_no_event_stream_left
}

t_pause_fails_on_a_wrong_exit_code() {
    bg_world
    st_put unpause_exit_code 1
    run_drill --disruptive pause
    expect_rc 1
    expect_result pause FAIL
    expect_summary 'did not exit with exit code 3'
}

t_pause_exit_code_from_the_live_stream() {
    bg_world
    : > "${BGSTUB_STATE}/dies_stream_only"   # the daemon's event history has rolled over
    run_drill --disruptive pause
    expect_rc 0
    expect_result pause PASS
    expect_event '^events-stream '
    expect_summary 'live docker events stream\): 3'
    expect_summary 'exited with exit code 3'
    expect_no_event_stream_left
}

t_pause_exit_code_falls_back_to_history() {
    bg_world
    : > "${BGSTUB_STATE}/events_stream_fail"
    run_drill --disruptive pause
    expect_rc 0
    expect_result pause PASS
    expect_summary 'history, the live stream saw none\): 3'
}

t_release_write_pause_11s_passes() {
    bg_world
    st_put put_stall 11
    run_drill --writes --image wikantik:drill-next release
    expect_rc 0
    expect_result release PASS
    expect_summary 'write pause 1[12]\.[0-9] s'
}

t_release_write_pause_12_5s_fails() {
    bg_world
    st_put put_stall 12.5
    run_drill --writes --image wikantik:drill-next release
    expect_rc 1
    expect_result release FAIL
    expect_summary 'must be <= 12 s'
}

t_dbrestart_pass() {
    bg_world
    run_drill --disruptive dbrestart
    expect_rc 0
    expect_result dbrestart PASS
    expect_event '^restart db$'
    expect_active wikantik-blue
    [[ "$(st_get lease/epoch)" == 3 ]] || fail "the epoch moved: $(st_get lease/epoch)"
}

t_dbrestart_fails_on_failover() {
    bg_world
    : > "${BGSTUB_STATE}/failover_on_dbrestart"
    run_drill --disruptive dbrestart
    expect_rc 1
    expect_result dbrestart FAIL
    expect_summary 'dbrestart: failover: '
}

t_hold_gentle_pass() {
    bg_world
    run_drill hold
    expect_rc 0
    expect_result hold PASS
    expect_event '^sql set-hold$'
    expect_event '^sql clear-hold$'
    expect_no_event 'kill'
    expect_active wikantik-blue
    [[ "$(st_get lease/hold)" == f ]] || fail "the hold is still set"
}

t_hold_with_kill_pass() {
    bg_world
    run_drill --disruptive hold
    expect_rc 0
    expect_result hold PASS
    local ev
    ev="$(grep -E '^(sql set-hold|sql clear-hold|kill-jvm)' "${BGSTUB_STATE}/events.log" | tr '\n' ',')"
    [[ "${ev}" == "sql set-hold,kill-jvm wikantik-blue,sql clear-hold," ]] || fail "want set-hold, kill, clear-hold; got ${ev}"
    [[ "$(st_get lease/hold)" == f ]] || fail "the hold is still set"
}

# the standby takes a still row at once after clear-hold (HA task 10): the limit is poll + 20 s of the clear
t_hold_takeover_8s_after_clear_passes() {
    bg_world
    st_put takeover_after_clear 8
    run_drill --disruptive hold
    expect_rc 0
    expect_result hold PASS
    expect_summary 'after clear-hold \(limit poll 1 \+ 20 = 21 s\)'
}

t_hold_takeover_poll_plus_21s_after_clear_fails() {
    bg_world
    st_put takeover_after_clear 22
    run_drill --disruptive hold
    expect_rc 1
    expect_result hold FAIL
    expect_summary 'after clear-hold \(limit poll 1 \+ 20 = 21 s\)'
    expect_summary 'not within poll \+ 20 s \(21 s\)'
}

t_hold_fails_on_takeover_while_held() {
    bg_world
    : > "${BGSTUB_STATE}/set_hold_noop"
    run_drill --disruptive hold
    expect_rc 1
    expect_result hold FAIL
    expect_summary 'a takeover while held'
}

t_hold_fails_when_the_host_cannot_be_read() {
    bg_world
    echo '^kill-jvm' > "${BGSTUB_STATE}/ssh_fail_after"
    echo 4 > "${BGSTUB_STATE}/ssh_fail_count"
    run_drill --disruptive hold
    expect_rc 1
    expect_result hold FAIL
    expect_summary 'could not be read'
}

t_hold_fails_when_docker_goes_down() {
    bg_world
    st_put ps-fails-after-event "kill-jvm wikantik-blue"   # from the kill on, docker compose ps fails
    RECOVER=3 run_drill --disruptive hold
    expect_rc 1
    expect_result hold FAIL
    expect_summary 'could not be read'
    ! summary | grep -c 'Result: PASS' >/dev/null || fail "a host whose docker is down passed"
}

t_stackrestart_pass() {
    bg_world
    set_lease lut="2026-12-01 00:00:00+00" lut_age=7200
    run_drill --disruptive stackrestart
    expect_rc 0
    expect_result stackrestart PASS
    [[ "$(grep -c '^kill wikantik-blue$' "${BGSTUB_STATE}/events.log")" == 2 ]] || fail "want two hard kill-all cycles"
    expect_event '^stop db$'
    expect_active wikantik-blue
    [[ "$(st_get lease/lut)" == "2026-12-01 00:00:00+00" ]] || fail "last_unplanned_takeover changed: $(st_get lease/lut)"
}

t_stackrestart_fails_when_window_stamped() {
    bg_world
    set_lease lut="2026-12-01 00:00:00+00" lut_age=7200
    : > "${BGSTUB_STATE}/stamp_on_stackrestart"
    run_drill --disruptive stackrestart
    expect_rc 1
    expect_result stackrestart FAIL
    expect_summary 'last_unplanned_takeover changed'
}

# a host reboot as the world sees it: every container killed, then started; the boot clock moves
fake_reboot() {
    local c
    date -d '+5 seconds' '+%Y-%m-%d %H:%M:%S' > "${BGSTUB_STATE}/boot_time"
    for c in $(PATH="${DSTUBS}:${PATH}" docker ps -a -q --no-trunc --filter label=com.docker.compose.project=repo); do
        PATH="${DSTUBS}:${PATH}" docker kill "${c}" >/dev/null
    done
    for c in $(PATH="${DSTUBS}:${PATH}" docker ps -a -q --no-trunc --filter label=com.docker.compose.project=repo); do
        PATH="${DSTUBS}:${PATH}" docker start "${c}" >/dev/null
    done
}

t_reboot_prepare_then_verify() {
    bg_world
    run_drill reboot-prepare
    expect_rc 0
    expect_result reboot-prepare PASS
    [[ -s "${OUTD}/docker2-reboot.state" ]] || fail "no reboot state saved"
    grep -q '^active=wikantik-blue$' "${OUTD}/docker2-reboot.state" || fail "state lacks the active slot: $(cat "${OUTD}/docker2-reboot.state")"
    grep -q '^holder_version=2.8.18$' "${OUTD}/docker2-reboot.state" || fail "state lacks the version"
    grep -q '^epoch=3$' "${OUTD}/docker2-reboot.state" || fail "state lacks the epoch"
    run_drill reboot-verify
    expect_rc 2
    expect_out 'not rebooted'
    fake_reboot
    run_drill reboot-verify
    expect_rc 0
    expect_result reboot-verify PASS
    expect_summary 'from boot'
    expect_active wikantik-blue
}

t_reboot_verify_fails_on_another_version() {
    bg_world
    run_drill reboot-prepare
    expect_rc 0
    set_lease holder_version=2.8.17   # the world now prefers green's version at boot
    fake_reboot
    run_drill reboot-verify
    expect_rc 1
    expect_result reboot-verify FAIL
    expect_summary 'not the last active version 2.8.18'
}

t_reboot_verify_without_state() {
    bg_world
    run_drill reboot-verify
    expect_rc 2
    expect_out 'reboot-prepare'
}

t_params_from_the_host() {
    bg_world
    st_put java_opts "-Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=x -Dwikantik.ha.standby.pollSeconds=7 -Dwikantik.ha.failover.holdMinutes=45"
    set +e
    OUT="$(cd "${CDIR}" && PATH="${DSTUBS}:${PATH}" REMOTE_ENV_FILE="${ENVF}" DRILL_PROD_ENV_FILE="${PRODENV}" \
        DRILL_SAMPLE_INTERVAL=0.5 "${SCRIPT}" --out "${OUTD}" reboot-prepare 2>&1)"
    RC=$?
    set -e
    RUN="$(find "${OUTD}" -mindepth 1 -maxdepth 1 -type d -name '*-*T*Z' | sort | tail -1)"
    expect_rc 0
    expect_summary 'lease 1 s \(lease row\)'
    expect_summary 'poll 7 s \(host JAVA_OPTS\)'
    expect_summary 'hold window 45 min \(host JAVA_OPTS\)'
    expect_summary 'renew 10 s \(default\)'
    expect_summary 'proxy hold 60 s \(host Caddyfile\)'
    ! grep -rqF 'stub-db-secret' "${OUTD}" || fail "a container environment secret reached the evidence"
}

t_poll_defaults_to_one_second() {
    bg_world
    set +e
    OUT="$(cd "${CDIR}" && PATH="${DSTUBS}:${PATH}" REMOTE_ENV_FILE="${ENVF}" DRILL_PROD_ENV_FILE="${PRODENV}" \
        DRILL_SAMPLE_INTERVAL=0.5 "${SCRIPT}" --out "${OUTD}" reboot-prepare 2>&1)"
    RC=$?
    set -e
    RUN="$(find "${OUTD}" -mindepth 1 -maxdepth 1 -type d -name '*-*T*Z' | sort | tail -1)"
    expect_rc 0
    expect_summary 'poll 1 s \(default\)'
}

# ======================= interrupted drills =======================

# start_bg ARGS… — the runner in the background; sets BGPID. wait_event RE — up to 30 s.
start_bg() {
    ( cd "${CDIR}" && PATH="${DSTUBS}:${PATH}" REMOTE_ENV_FILE="${ENVF}" DRILL_PROD_ENV_FILE="${PRODENV}" \
        DRILL_LEASE_SECONDS=8 DRILL_RENEW_SECONDS=1 DRILL_POLL_SECONDS=1 DRILL_TAKEOVER_SLACK=4 \
        DRILL_PROXY_HOLD_SECONDS=3 DRILL_RECOVER_TIMEOUT=25 DRILL_READ_INTERVAL=0.5 DRILL_SAMPLE_INTERVAL=1 \
        DRILL_SETTLE_SECONDS=1 BLUEGREEN_POLL=0.1 BGSTUB_LEASE_US=1500000 DRILLSTUB_PROXY_HOLD=3 \
        HEALTH_TIMEOUT=3 READY_TIMEOUT=3 LEASE_SECONDS=1 \
        exec "${SCRIPT}" --out "${OUTD}" "$@" > "${CDIR}/bg.out" 2>&1 ) &
    BGPID=$!
}
wait_event() {
    local i
    for (( i = 0; i < 300; i++ )); do
        grep -Eq -- "$1" "${BGSTUB_STATE}/events.log" 2>/dev/null && return 0
        sleep 0.1
    done
    fail "no event /$1/ within 30 s: $(cat "${CDIR}/bg.out")"
}
stop_bg() {
    kill -TERM "${BGPID}" 2>/dev/null || true
    set +e; wait "${BGPID}"; RC=$?; set -e
    OUT="$(cat "${CDIR}/bg.out")"
    RUN="$(find "${OUTD}" -mindepth 1 -maxdepth 1 -type d -name '*-*T*Z' | sort | tail -1)"
}

t_interrupted_pause_unpauses() {
    bg_world
    start_bg --disruptive pause
    wait_event '^pause wikantik-blue$'
    sleep 0.5
    stop_bg
    [[ "${RC}" != 0 ]] || fail "an interrupted run exited 0"
    expect_event '^unpause wikantik-blue$'
    [[ "$(ctr_get wikantik-blue state)" == running ]] || fail "blue is $(ctr_get wikantik-blue state), not running"
    expect_out 'unpaus'
    expect_summary 'interrupted'
    expect_no_event_stream_left
}

t_interrupted_hold_is_reported() {
    bg_world
    start_bg hold
    wait_event '^sql set-hold$'
    sleep 0.5
    stop_bg
    [[ "${RC}" != 0 ]] || fail "an interrupted run exited 0"
    expect_out 'hold.*(still )?set'
    expect_out 'clear-hold'
    expect_summary 'clear-hold'
}

t_interrupt_during_the_pause_call_unpauses() {
    bg_world
    st_put pause_sleep 3   # the interrupt lands while the pause call is still out
    start_bg --disruptive pause
    wait_event '^pause wikantik-blue$'
    stop_bg
    [[ "${RC}" != 0 ]] || fail "an interrupted run exited 0"
    expect_event '^unpause wikantik-blue$'
    [[ "$(ctr_get wikantik-blue state)" == running ]] || fail "blue is $(ctr_get wikantik-blue state), not running"
    expect_no_event_stream_left
}

t_interrupt_is_prompt_with_a_stuck_reader() {
    bg_world
    start_bg hold
    wait_event '^sql set-hold$'
    st_put curl_sleep 40
    sleep 1.5
    local t0="${SECONDS}"
    stop_bg
    (( SECONDS - t0 < 15 )) || fail "the interrupted run took $(( SECONDS - t0 )) s to exit"
    expect_out 'clear-hold'
}

# ======================= run =======================

for f in "${STUBS}/docker" "${DSTUBS}/docker" "${DSTUBS}/ssh" "${DSTUBS}/curl" "${DSTUBS}/getent"; do
    [[ -x "${f}" ]] || { echo "test-bluegreen-drill.sh: ${f} is not executable" >&2; exit 1; }
done
command -v flock >/dev/null || { echo "test-bluegreen-drill.sh: flock is required" >&2; exit 1; }

for t in $(declare -F | awk '{print $3}' | grep '^t_'); do
    if [[ -n "${1:-}" && ! "${t}" =~ $1 ]]; then continue; fi
    run_case "${t}"
done

echo
echo "test-bluegreen-drill.sh: ${PASSED} passed, ${#FAILED[@]} failed"
if (( ${#FAILED[@]} )); then
    printf '  failed: %s\n' "${FAILED[@]}" >&2
    exit 1
fi
