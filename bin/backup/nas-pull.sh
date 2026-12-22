#!/usr/bin/env bash
#
# nas-pull.sh — pull Wikantik backups from docker1 onto the NAS, verify
# checksums, prune to NAS retention, and emit an off-box heartbeat.
#
# Runs on the DXP4800 Plus (typically inside a tiny scheduled container with
# rsync + openssh-client + curl). Pull model: the NAS reaches into docker1
# using a read-only SSH key. docker1 holds no NAS credentials.
#
# Usage:
#   nas-pull.sh [--env FILE] [--dry-run]
#     --env FILE   config file to source (default: ./nas-pull.env)
#     --dry-run    print the rsync command that would run and exit; nothing is pulled,
#                  pruned or reported
#   nas-pull.sh --help
#
# Config (see nas-pull.env.example): DOCKER1_HOST, DOCKER1_USER,
# DOCKER1_BACKUP_DIR (required, but only checked for being set), SSH_KEY,
# REMOTE_SRC_PATH, NAS_DEST, NAS_RETAIN_{DAILY,WEEKLY,MONTHLY}_DAYS,
# TEXTFILE_DIR, LOKI_URL, PUSHGATEWAY_URL.
#
# Steps: rsync the backup tree into NAS_DEST; check checksums.sha256 of the
# newest snapshot (LATEST) in each tier; delete snapshot directories older than
# the tier's retention (by mtime); publish the heartbeat (textfile, then Loki or
# Pushgateway, each optional). A failed heartbeat push only warns.
# Exit: 0 pulled and verified; 1 env file missing or a checksum failed (the
# heartbeat is still written, reporting the failure); 2 unknown argument;
# otherwise the failing command's status (rsync error, unset required variable).
set -euo pipefail

case "${1:-}" in
    -h|--help)
        awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
        exit 0
        ;;
esac

ENV_FILE="./nas-pull.env"
DRY_RUN=0
while [ $# -gt 0 ]; do
    case "$1" in
        --env) ENV_FILE="$2"; shift 2 ;;
        --dry-run) DRY_RUN=1; shift ;;
        *) echo "Unknown arg: $1" >&2; exit 2 ;;
    esac
done

[ -f "${ENV_FILE}" ] || { echo "ERROR: env file not found: ${ENV_FILE}" >&2; exit 1; }
# shellcheck disable=SC1090
. "${ENV_FILE}"

: "${DOCKER1_HOST:?set DOCKER1_HOST}"
: "${DOCKER1_USER:?set DOCKER1_USER}"
: "${DOCKER1_BACKUP_DIR:?set DOCKER1_BACKUP_DIR}"
: "${NAS_DEST:?set NAS_DEST}"
SSH_KEY="${SSH_KEY:-}"

# The pull key is rrsync-locked to DOCKER1_BACKUP_DIR on docker1, which treats
# the requested path as relative to that root — so an empty REMOTE_SRC_PATH
# pulls the whole locked dir. (Sending the absolute DOCKER1_BACKUP_DIR would be
# re-appended to the root and fail.) For a non-rrsync full-shell account, set
# REMOTE_SRC_PATH to the absolute backup path.
SRC="${DOCKER1_USER}@${DOCKER1_HOST}:${REMOTE_SRC_PATH:-}"
SSH_CMD="ssh -o BatchMode=yes -o StrictHostKeyChecking=accept-new"
[ -n "${SSH_KEY}" ] && SSH_CMD="${SSH_CMD} -i ${SSH_KEY}"

# -rlptD (not -a): preserve recursion, symlinks, perms, times, and devices but
# NOT owner/group. Some NAS rsync builds cannot setuid root on receive, so -o/-g
# would error per-file and fail the whole transfer (exit 23); the off-box copy
# does not need docker1's uids/gids anyway.
RSYNC_OPTS=(-rlptD --partial --human-readable -e "${SSH_CMD}")

if [ "${DRY_RUN}" -eq 1 ]; then
    echo "DRY RUN — would execute:"
    echo "rsync ${RSYNC_OPTS[*]} --dry-run ${SRC} ${NAS_DEST}/"
    exit 0
fi

echo "[$(date)] Pulling backups: ${SRC} -> ${NAS_DEST}/"
mkdir -p "${NAS_DEST}"
rsync "${RSYNC_OPTS[@]}" "${SRC}" "${NAS_DEST}/"

# --- Verify checksums of the newest snapshot in each tier ---
VERIFY_FAIL=0
for tier in daily weekly monthly; do
    latest_file="${NAS_DEST}/${tier}/LATEST"
    [ -f "${latest_file}" ] || continue
    snap="${NAS_DEST}/${tier}/$(cat "${latest_file}")"
    if [ -f "${snap}/checksums.sha256" ]; then
        if ( cd "${snap}" && sha256sum -c checksums.sha256 >/dev/null 2>&1 ); then
            echo "  ${tier}: checksum OK ($(basename "${snap}"))"
        else
            echo "  ERROR: ${tier} checksum verification FAILED for ${snap}" >&2
            VERIFY_FAIL=1
        fi
    fi
done

# --- Prune to NAS retention ---
# prune_tier <tier> <days>: remove snapshot directories of NAS_DEST/<tier> not modified for more than <days> days.
prune_tier() {
    local tier="$1" days="$2" pruned
    [ -d "${NAS_DEST}/${tier}" ] || return 0
    pruned=$(find "${NAS_DEST}/${tier}" -mindepth 1 -maxdepth 1 -type d -mtime "+${days}" 2>/dev/null | wc -l)
    find "${NAS_DEST}/${tier}" -mindepth 1 -maxdepth 1 -type d -mtime "+${days}" -exec rm -rf {} + 2>/dev/null || true
    echo "  pruned ${pruned} ${tier} snapshot(s) older than ${days}d"
}
prune_tier daily   "${NAS_RETAIN_DAILY_DAYS:-90}"
prune_tier weekly  "${NAS_RETAIN_WEEKLY_DAYS:-183}"
prune_tier monthly "${NAS_RETAIN_MONTHLY_DAYS:-365}"

# --- Off-box heartbeat ---
NOW_EPOCH="$(date +%s)"
STATUS_NUM=0; [ "${VERIFY_FAIL}" -eq 1 ] && STATUS_NUM=1
STATUS="success"; [ "${VERIFY_FAIL}" -eq 1 ] && STATUS="checksum_failed"

# Primary: a Prometheus textfile for the NAS's local jakemon Alloy agent to
# scrape (mirrors how docker1's backup sidecar publishes its gauges).
if [ -n "${TEXTFILE_DIR:-}" ]; then
    if mkdir -p "${TEXTFILE_DIR}" 2>/dev/null && [ -w "${TEXTFILE_DIR}" ]; then
        PROM="${TEXTFILE_DIR}/wikantik_backup_offsite.prom"
        # Preserve the last *successful* timestamp across a failed run so the
        # freshness alert (time() - last_success) keeps climbing on failure.
        if [ "${VERIFY_FAIL}" -eq 0 ]; then
            SUCCESS_TS="${NOW_EPOCH}"
        else
            SUCCESS_TS="$(awk '/^wikantik_backup_offsite_last_success_timestamp_seconds /{print $2}' "${PROM}" 2>/dev/null)"
            SUCCESS_TS="${SUCCESS_TS:-0}"
        fi
        TMP="${PROM}.tmp"
        {
            echo "# HELP wikantik_backup_offsite_last_success_timestamp_seconds Unix time of last verified off-box pull."
            echo "# TYPE wikantik_backup_offsite_last_success_timestamp_seconds gauge"
            echo "wikantik_backup_offsite_last_success_timestamp_seconds ${SUCCESS_TS}"
            echo "# HELP wikantik_backup_offsite_last_run_timestamp_seconds Unix time of last off-box pull attempt."
            echo "# TYPE wikantik_backup_offsite_last_run_timestamp_seconds gauge"
            echo "wikantik_backup_offsite_last_run_timestamp_seconds ${NOW_EPOCH}"
            echo "# HELP wikantik_backup_offsite_last_exit_status Exit status of last off-box pull (0=success)."
            echo "# TYPE wikantik_backup_offsite_last_exit_status gauge"
            echo "wikantik_backup_offsite_last_exit_status ${STATUS_NUM}"
        } > "${TMP}"
        mv -f "${TMP}" "${PROM}"
        echo "  heartbeat written to ${PROM} (${STATUS})"
    else
        echo "  WARN: TEXTFILE_DIR=${TEXTFILE_DIR} not writable — skipping textfile heartbeat"
    fi
fi

# Optional remote push (Loki preferred over Pushgateway if both set).
if [ -n "${LOKI_URL:-}" ]; then
    NOW_NS="${NOW_EPOCH}000000000"
    curl -sf -X POST "${LOKI_URL}" -H 'Content-Type: application/json' \
        --data-binary "{\"streams\":[{\"stream\":{\"job\":\"wikantik_backup_offsite\",\"status\":\"${STATUS}\"},\"values\":[[\"${NOW_NS}\",\"offsite pull ${STATUS} dest=${NAS_DEST}\"]]}]}" \
        >/dev/null 2>&1 && echo "  heartbeat pushed to Loki (${STATUS})" \
        || echo "  WARN: Loki heartbeat push failed"
elif [ -n "${PUSHGATEWAY_URL:-}" ]; then
    printf 'wikantik_backup_offsite_last_success_timestamp_seconds %s\n' "${NOW_EPOCH}" \
        | curl -sf --data-binary @- "${PUSHGATEWAY_URL}/metrics/job/wikantik_backup_offsite" \
        >/dev/null 2>&1 && echo "  heartbeat pushed to Pushgateway" \
        || echo "  WARN: Pushgateway heartbeat push failed"
fi

[ "${VERIFY_FAIL}" -eq 1 ] && { echo "[$(date)] off-box pull completed WITH checksum failures" >&2; exit 1; }
echo "[$(date)] off-box pull complete."
