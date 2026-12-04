# shellcheck shell=bash
# shellcheck disable=SC2034  # the SQL_* strings are used by the fake docker, which sources this file
# bin/tests/bluegreen-stubs/lib.sh — the scripted world behind the fake `docker` that
# bin/tests/test-bluegreen.sh puts on PATH. Sourced by the fake `docker` and by the test.
#
# Everything lives under $BGSTUB_STATE:
#   calls.log                 every docker invocation, raw arguments, one per line
#   events.log                what changed, in order (tag, create, recreate, start, stop, rm,
#                             migrate, sql …, volume-rm, release-lease, takeover …) — the tests
#                             assert this sequence
#   violations                anything a real deployment must never see (two writers at once,
#                             a compose call without the three files, `up` without --no-deps,
#                             unknown SQL); the tests assert it is absent
#   tags/<ref>                image id the tag points at (`:` and `/` in the ref become `_`)
#   images/<id>/labels/<key>  image labels; images/<id>/fault: how slots on this image behave
#   ctr/<svc>/{id,num,inc,state,image,fault,boot,promote}  one container per compose service
#   svcfault/<svc>            fault for every start of SVC; svcfault/<svc>.once: next start only
#   lease/<column>            the ha_lease row: holder epoch released hold holder_version expires lut,
#                             plus renewed_us (when the holder last renewed, wall clock µs) and period
#                             (the lease period the holder runs with, seconds; default 1)
#   knobs: migrate_rc, db_down, project, volume_rm_fails, sethold-on-create/<svc>,
#          sethold-on-stop/<svc> (the hold is set just before SVC's drain runs),
#          norelease-on-stop/<svc> (SVC's stop times out: no release), stop_fails/<svc> (SVC
#          cannot be stopped or removed), ps-fails-after-event (once this event is logged,
#          `compose ps` fails)
#
# The lease, as the role machines move it (tick, before and after every docker call):
#   - every start of a slot is a new JVM with a new holder id (<slot>-<incarnation, 8 hex>);
#   - a running holder renews; a holder that is gone without releasing keeps the row until it
#     expires: $BGSTUB_LEASE_US microseconds (default 1.5 s) after its last renew;
#   - a booted lease-mode slot takes a released, vacant or expired row unless the hold is set;
#     taking an unreleased row (epoch > 0) is unplanned and stamps last_unplanned_takeover;
#   - after taking it the slot is PROMOTING (readiness 503, role promoting) for
#     $BGSTUB_PROMOTE_POLLS readiness probes (default 0), then ACTIVE (readiness 200);
#   - stopping a slot runs its drain: it releases the row only when the slot is ACTIVE and the
#     hold is not set (Drain refuses NOT_ACTIVE and HOLD_SET).
#
# Faults (how a started slot behaves once booted):
#   (none)           lease mode, as above
#   unhealthy        /api/health 503, readiness 503 without a role
#   never-ready      healthy standby that never takes the lease
#   stuck-promoting  takes the lease, renews it, and stays PROMOTING forever
#   single           single mode: readiness 200 at once, never touches the lease (a writer)
# A container answers 000 (connection refused) to its first $BGSTUB_BOOT_POLLS probes.

BG_DIR="${BGSTUB_STATE:?BGSTUB_STATE is not set}"
SLOT_SERVICES=(wikantik-blue wikantik-green)

# The SQL bin/bluegreen.sh may send. Anything else is a violation: the stub pins the text.
SQL_SELECT="SELECT coalesce(holder, ''), epoch, released, hold, coalesce(holder_version, ''), expires FROM ha_lease WHERE name = 'active'"
SQL_SET_HOLD="UPDATE ha_lease SET hold = true WHERE name = 'active' RETURNING hold"
SQL_CLEAR_HOLD="UPDATE ha_lease SET hold = false, last_unplanned_takeover = CASE WHEN hold THEN NULL ELSE last_unplanned_takeover END WHERE name = 'active' RETURNING hold"
# enable step 5: clear the hold and re-stamp a released row's release instant (expires = now()) and its
# renewed (so a Postgres restart during the single-mode period does not make the row look stack-restarted),
# so blue, which has already read the row, takes it as a planned handover without the young-version wait.
SQL_CLEAR_HOLD_HANDOVER="UPDATE ha_lease SET hold = false, last_unplanned_takeover = CASE WHEN hold THEN NULL ELSE last_unplanned_takeover END, expires = CASE WHEN released THEN now() ELSE expires END, renewed = CASE WHEN released THEN now() ELSE renewed END WHERE name = 'active' RETURNING hold"
SQL_RESET_LEASE="UPDATE ha_lease SET hold = false, released = true WHERE name = 'active' RETURNING released"
# The lease period the holder runs with (expires - renewed of a held row).
SQL_LEASE_PERIOD="SELECT round(extract(epoch FROM expires - renewed)) FROM ha_lease WHERE name = 'active' AND NOT released AND holder IS NOT NULL"
# Releasing the row of a holder that is gone: conditional on the holder and epoch read just before.
SQL_RELEASE_HELD_RE="^UPDATE ha_lease SET holder = NULL, released = true, expires = now\\(\\) WHERE name = 'active' AND holder = '([a-z]+-[0-9a-f]+)' AND epoch = ([0-9]+) RETURNING released$"

# Builtins only (read, printf): the script under test calls the stub hundreds of times.
read_file() { local v=""; IFS= read -r -d '' v < "$1" || true; printf '%s' "${v}"; }
st_get() { if [[ -f "${BG_DIR}/$1" ]]; then read_file "${BG_DIR}/$1"; else printf '%s' "${2:-}"; fi; }
st_put() {
    local f="${BG_DIR}/$1"
    [[ -d "${f%/*}" ]] || mkdir -p "${f%/*}"
    printf '%s' "$2" > "${f}"
}
event() {
    echo "$*" >> "${BG_DIR}/events.log"
    if [[ -f "${BG_DIR}/ps-fails-after-event" && "$(read_file "${BG_DIR}/ps-fails-after-event")" == "$*" ]]; then
        : > "${BG_DIR}/ps_down"
    fi
}
now_us() { NOW_US="${EPOCHREALTIME//[!0-9]/}"; }
violation() { echo "$*" >> "${BG_DIR}/violations"; }

enc_ref() { local r="$1"; r="${r//:/_}"; echo "${r//\//_}"; }

# img_id REF — the image id REF names (an id itself, or a tag); fails when there is none.
img_id() {
    local ref="$1"
    if [[ "${ref}" == sha256:* && -d "${BG_DIR}/images/${ref#sha256:}" ]]; then
        echo "${ref}"; return 0
    fi
    [[ -f "${BG_DIR}/tags/$(enc_ref "${ref}")" ]] || return 1
    read_file "${BG_DIR}/tags/$(enc_ref "${ref}")"
}
img_label() { st_get "images/${1#sha256:}/labels/$2"; }
short_id()  { echo "${1#sha256:}"; }

# ---- world building (used by the test) ----
add_image() {  # add_image ID [key=value ...]   (ID without sha256:)
    local id="$1"; shift
    mkdir -p "${BG_DIR}/images/${id}/labels"
    local kv
    for kv in "$@"; do
        case "${kv}" in
            fault=*) st_put "images/${id}/fault" "${kv#fault=}" ;;
            *)       st_put "images/${id}/labels/${kv%%=*}" "${kv#*=}" ;;
        esac
    done
}
set_tag() { st_put "tags/$(enc_ref "$1")" "sha256:$2"; }
set_lease() { local kv; for kv in "$@"; do st_put "lease/${kv%%=*}" "${kv#*=}"; done; }
init_world() {
    mkdir -p "${BG_DIR}"/{tags,images,ctr,svcfault,lease,volumes}
    : > "${BG_DIR}/calls.log"; : > "${BG_DIR}/events.log"
    add_image caddy
    set_tag caddy caddy
    set_lease holder= epoch=0 released=f hold=f holder_version= expires="2026-12-04 00:00:00+00" lut= renewed_us=0 period=1
}

# ---- containers ----
ctr_exists() { [[ -f "${BG_DIR}/ctr/$1/id" ]]; }
ctr_get()    { st_get "ctr/$1/$2"; }
ctr_running() { ctr_exists "$1" && [[ "$(ctr_get "$1" state)" == running ]]; }
svc_of_cid() {
    local d
    for d in "${BG_DIR}"/ctr/*/; do
        if [[ -f "${d}id" && "$(read_file "${d}id")" == "$1" ]]; then d="${d%/}"; echo "${d##*/}"; return 0; fi
    done
    return 1
}
is_slot() { [[ "$1" == wikantik-blue || "$1" == wikantik-green ]]; }
holder_of() { printf '%s-%08x' "${1#wikantik-}" "$(ctr_get "$1" inc)"; }
holds_lease() {  # the row names this container (this JVM) and is not released: PROMOTING or ACTIVE
    ctr_running "$1" && [[ "$(st_get lease/holder)" == "$(holder_of "$1")" && "$(st_get lease/released)" == f ]]
}
is_active() { holds_lease "$1" && [[ "$(ctr_get "$1" promote)" == 0 && "$(ctr_get "$1" boot)" == 0 ]]; }
eff_fault() { ctr_get "$1" fault; }

svc_image_ref() {
    case "$1" in
        wikantik)       echo wikantik:latest ;;
        wikantik-blue)  echo wikantik:blue ;;
        wikantik-green) echo wikantik:green ;;
        proxy)          echo caddy ;;
        *)              return 1 ;;
    esac
}

start_ctr() {  # start_ctr SVC — (re)start an existing container
    local svc="$1" fault=""
    if [[ -f "${BG_DIR}/svcfault/${svc}.once" ]]; then
        fault="$(read_file "${BG_DIR}/svcfault/${svc}.once")"; rm -f "${BG_DIR}/svcfault/${svc}.once"
    elif [[ -f "${BG_DIR}/svcfault/${svc}" ]]; then
        fault="$(read_file "${BG_DIR}/svcfault/${svc}")"
    else
        fault="$(st_get "images/$(short_id "$(ctr_get "${svc}" image)")/fault")"
    fi
    local inc=$(( $(st_get next_inc 0) + 1 )); st_put next_inc "${inc}"
    st_put "ctr/${svc}/inc" "${inc}"
    st_put "ctr/${svc}/fault" "${fault}"
    st_put "ctr/${svc}/state" running
    st_put "ctr/${svc}/boot" "${BGSTUB_BOOT_POLLS:-2}"
    st_put "ctr/${svc}/promote" 0
}

stop_ctr() {  # stop_ctr SVC — SIGTERM: the drain releases the lease only for an ACTIVE slot, hold not set
    local svc="$1"
    ctr_running "${svc}" || return 0
    if [[ -f "${BG_DIR}/stop_fails/${svc}" ]]; then
        echo "Error response from daemon: cannot stop container: ${svc}: permission denied" >&2
        return 1
    fi
    if [[ -f "${BG_DIR}/sethold-on-stop/${svc}" ]]; then
        rm -f "${BG_DIR}/sethold-on-stop/${svc}"
        set_lease hold=t
    fi
    if is_slot "${svc}" && is_active "${svc}" && [[ "$(st_get lease/hold)" == f ]] \
        && [[ ! -f "${BG_DIR}/norelease-on-stop/${svc}" ]]; then
        set_lease holder= released=t
        event "release-lease ${svc}"
    fi
    st_put "ctr/${svc}/state" exited
    event "stop ${svc}"
}

create_ctr() {  # create_ctr SVC IMAGE_ID — a fresh container, started
    local svc="$1" id="$2" n
    n=$(( $(st_get next_num 0) + 1 )); st_put next_num "${n}"
    rm -rf "${BG_DIR}/ctr/${svc}"
    st_put "ctr/${svc}/id" "cid${n}"
    st_put "ctr/${svc}/num" "${n}"
    st_put "ctr/${svc}/image" "${id}"
    start_ctr "${svc}"
    if [[ -f "${BG_DIR}/sethold-on-create/${svc}" ]]; then
        rm -f "${BG_DIR}/sethold-on-create/${svc}"
        set_lease hold=t
    fi
}

# put_ctr SVC IMAGE_ID [STATE] — build a container without any event (world building); boot done.
put_ctr() {
    create_ctr "$1" "sha256:$2"
    st_put "ctr/$1/boot" 0
    st_put "ctr/$1/state" "${3:-running}"
}
# put_holder SVC — world building: SVC's container is the ACTIVE holder.
put_holder() {
    now_us
    set_lease holder="$(holder_of "$1")" released=f renewed_us="${NOW_US}"
}

# ---- the lease, as the slots' role machines would move it ----
holder_running() {
    local s h
    h="$(st_get lease/holder)"
    [[ -n "${h}" ]] || return 1
    for s in "${SLOT_SERVICES[@]}"; do
        ctr_running "${s}" && [[ "$(holder_of "${s}")" == "${h}" ]] && return 0
    done
    return 1
}
# row_free — may a standby take the row now? Released, vacant, or its holder gone and expired.
row_free() {
    [[ -z "$(st_get lease/holder)" || "$(st_get lease/released)" == t ]] && return 0
    holder_running && return 1
    now_us
    (( NOW_US - $(st_get lease/renewed_us 0) >= ${BGSTUB_LEASE_US:-1500000} ))
}
tick() {
    local s order=() h kind epoch
    h="$(st_get lease/holder)"
    if holder_running; then now_us; set_lease renewed_us="${NOW_US}"; fi   # the holder renews
    for s in "${SLOT_SERVICES[@]}"; do
        [[ "${h}" == "${s#wikantik-}-"* ]] && order=("${s}" "${order[@]}") || order+=("${s}")
    done
    for s in "${order[@]}"; do
        ctr_running "${s}" || continue
        [[ "$(ctr_get "${s}" boot)" == 0 ]] || continue
        case "$(eff_fault "${s}")" in unhealthy|single|never-ready) continue ;; esac
        holds_lease "${s}" && continue
        [[ "$(st_get lease/hold)" == f ]] || continue
        if row_free; then
            epoch="$(st_get lease/epoch 0)"
            if [[ "$(st_get lease/released)" == f && "${epoch}" -gt 0 ]]; then
                kind=unplanned; set_lease lut="2026-12-04 00:00:01+00"
            else
                kind=planned
            fi
            now_us
            set_lease holder="$(holder_of "${s}")" epoch="$(( epoch + 1 ))" released=f renewed_us="${NOW_US}" \
                holder_version="$(img_label "$(ctr_get "${s}" image)" org.opencontainers.image.version)"
            if [[ "$(eff_fault "${s}")" == stuck-promoting ]]; then
                st_put "ctr/${s}/promote" -1
            else
                st_put "ctr/${s}/promote" "${BGSTUB_PROMOTE_POLLS:-0}"
            fi
            event "takeover ${s} ${kind}"
        fi
    done
}

writers() {  # the containers that would write right now
    local s out=()
    ctr_running wikantik && out+=(wikantik)
    for s in "${SLOT_SERVICES[@]}"; do
        ctr_running "${s}" || continue
        if [[ "$(eff_fault "${s}")" == single ]] || holds_lease "${s}"; then out+=("${s}"); fi
    done
    echo "${out[*]}"
}
check_writers() {
    local w; w="$(writers)"
    # shellcheck disable=SC2206
    local arr=(${w})
    (( ${#arr[@]} <= 1 )) || violation "two writers (${w}) after: $*"
}

# stopped_containers — containers left stopped (a daemon restart would resurrect them: restart: always)
stopped_containers() {
    local d out=()
    for d in "${BG_DIR}"/ctr/*/; do
        if [[ -f "${d}state" && "$(read_file "${d}state")" != running ]]; then d="${d%/}"; out+=("${d##*/}"); fi
    done
    echo "${out[*]}"
}
