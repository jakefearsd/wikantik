#!/usr/bin/env bash
# Tests for the backup tooling: docker/backup/backup.sh manifest and metrics emission, and
# bin/backup/nas-pull.sh (dry run, and the textfile heartbeat of a full pull). No real PostgreSQL, ssh or NAS.
# Stubs on PATH: pg_dump (prints a two-line fake dump), psql (prints 0, whatever it is asked) and rsync (exits 0;
# the dry-run case reads the command line nas-pull.sh prints instead of running it). None of them reads or
# writes a database or a remote host. Usage: bin/tests/test-backup.sh   Output: `ok:` lines, then ALL BACKUP TESTS PASSED.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "$d"; done; return 0; }
trap cleanup EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# Build a sandbox with stub pg_dump/psql on PATH and fake pages + backups dirs.
# Echoes the sandbox root.
make_backup_sandbox() {
    local tmp; tmp="$(mktemp -d)"; TMPS+=("${tmp}")
    mkdir -p "${tmp}/bin" "${tmp}/pages/sub" "${tmp}/backups" "${tmp}/metrics"
    cat > "${tmp}/bin/pg_dump" <<'STUB'
#!/bin/sh
echo "-- fake dump"; echo "CREATE TABLE users (id int);"
STUB
    cat > "${tmp}/bin/psql" <<'STUB'
#!/bin/sh
echo 0
STUB
    chmod +x "${tmp}/bin/pg_dump" "${tmp}/bin/psql"
    echo "# page" > "${tmp}/pages/Main.md"
    echo "# page2" > "${tmp}/pages/sub/Other.md"
    echo "${tmp}"
}

# run_backup SANDBOX TIER — runs backup.sh with stubs + temp dirs wired in.
run_backup() {
    local sb="$1" tier="$2"
    PATH="${sb}/bin:${PATH}" \
    POSTGRES_HOST=fakehost POSTGRES_USER=fakeuser POSTGRES_DB=fakedb PGPASSWORD=x \
    BACKUP_ROOT="${sb}/backups" PAGES_DIR="${sb}/pages" \
    BACKUP_METRICS_DIR="${sb}/metrics" \
        sh docker/backup/backup.sh "${tier}"
}

test_manifest_written() {
    local sb; sb="$(make_backup_sandbox)"
    local log="${sb}/backup.log"
    run_backup "${sb}" daily >"${log}" 2>&1 || fail "backup.sh exited non-zero: $(cat "${log}")"
    local day; day="$(date +%Y-%m-%d)"
    local dir="${sb}/backups/daily/${day}"
    [[ -f "${dir}/backup-status.json" ]] || fail "backup-status.json not written"
    grep -q '"tier": "daily"' "${dir}/backup-status.json" || fail "tier missing from manifest"
    grep -q '"exit_status": 0' "${dir}/backup-status.json" || fail "exit_status missing from manifest"
    grep -q '"page_count": 2' "${dir}/backup-status.json" || fail "page_count wrong in manifest"
    [[ -f "${sb}/backups/daily/LATEST" ]] || fail "LATEST pointer not written"
    grep -q "${day}" "${sb}/backups/daily/LATEST" || fail "LATEST does not point at today"
    # Dump is gzip-compressed: db.sql.gz present, raw db.sql gone, checksums match.
    [[ -f "${dir}/db.sql.gz" ]] || fail "db.sql.gz not written (compression)"
    [[ ! -f "${dir}/db.sql" ]] || fail "uncompressed db.sql left behind"
    grep -q "db.sql.gz" "${dir}/checksums.sha256" || fail "checksums.sha256 does not list db.sql.gz"
    ok "manifest + LATEST + compressed dump written"
}

test_manifest_written

test_metrics_written() {
    local sb; sb="$(make_backup_sandbox)"
    run_backup "${sb}" weekly >/dev/null 2>&1 || fail "backup.sh exited non-zero"
    local prom="${sb}/metrics/wikantik_backup_weekly.prom"
    [[ -f "${prom}" ]] || fail "metrics .prom not written"
    grep -q 'wikantik_backup_last_success_timestamp_seconds{tier="weekly"}' "${prom}" \
        || fail "last_success metric missing"
    grep -q 'wikantik_backup_last_exit_status{tier="weekly"} 0' "${prom}" \
        || fail "exit_status metric missing/non-zero"
    grep -q 'wikantik_backup_db_bytes{tier="weekly"}' "${prom}" \
        || fail "db_bytes metric missing"
    # No leftover temp file (atomic write via mv).
    [[ -z "$(find "${sb}/metrics" -name '*.tmp' 2>/dev/null)" ]] \
        || fail "metrics temp file left behind (write not atomic)"
    ok "metrics .prom written atomically"
}

test_metrics_written

test_nas_pull_dryrun() {
    local tmp; tmp="$(mktemp -d)"; TMPS+=("${tmp}")
    cat > "${tmp}/nas-pull.env" <<EOF
DOCKER1_HOST=docker1.invalid
DOCKER1_USER=backup-reader
DOCKER1_BACKUP_DIR=/srv/backups
SSH_KEY=/tmp/nokey
NAS_DEST=${tmp}/dest
NAS_RETAIN_DAILY_DAYS=90
NAS_RETAIN_WEEKLY_DAYS=183
NAS_RETAIN_MONTHLY_DAYS=365
LOKI_URL=
PUSHGATEWAY_URL=
EOF
    mkdir -p "${tmp}/dest"
    local out
    out="$(bin/backup/nas-pull.sh --env "${tmp}/nas-pull.env" --dry-run 2>&1)" \
        || fail "nas-pull --dry-run exited non-zero: ${out}"
    grep -q "rsync" <<<"${out}" || fail "dry-run did not print rsync command"
    # rrsync-locked key: empty REMOTE_SRC_PATH => source is the bare host
    # (path relative to the locked root), shown as "host:" before the dest.
    grep -qE "backup-reader@docker1\.invalid: " <<<"${out}" \
        || fail "dry-run rsync source wrong (expected empty rrsync-relative path)"
    grep -q -- "--dry-run" <<<"${out}" || fail "dry-run flag not passed to rsync"
    ok "nas-pull dry-run prints expected rsync"
}

test_nas_pull_dryrun

# Full (non-dry-run) pull with rsync stubbed to a no-op and a valid fixture
# snapshot already in place — asserts the textfile heartbeat is written.
test_nas_pull_textfile_heartbeat() {
    local tmp; tmp="$(mktemp -d)"; TMPS+=("${tmp}")
    mkdir -p "${tmp}/bin" "${tmp}/dest/daily/2026-05-23" "${tmp}/textfile"
    ( cd "${tmp}/dest/daily/2026-05-23" \
        && echo db > db.sql && echo pg > pages.tar.gz \
        && sha256sum db.sql pages.tar.gz > checksums.sha256 )
    printf '2026-05-23\n' > "${tmp}/dest/daily/LATEST"
    cat > "${tmp}/bin/rsync" <<'STUB'
#!/bin/sh
exit 0
STUB
    chmod +x "${tmp}/bin/rsync"
    cat > "${tmp}/nas-pull.env" <<EOF
DOCKER1_HOST=docker1.invalid
DOCKER1_USER=backup-reader
DOCKER1_BACKUP_DIR=/srv/backups
SSH_KEY=
NAS_DEST=${tmp}/dest
NAS_RETAIN_DAILY_DAYS=90
NAS_RETAIN_WEEKLY_DAYS=183
NAS_RETAIN_MONTHLY_DAYS=365
TEXTFILE_DIR=${tmp}/textfile
LOKI_URL=
PUSHGATEWAY_URL=
EOF
    local out
    out="$(PATH="${tmp}/bin:${PATH}" bin/backup/nas-pull.sh --env "${tmp}/nas-pull.env" 2>&1)" \
        || fail "nas-pull (real run) exited non-zero: ${out}"
    local prom="${tmp}/textfile/wikantik_backup_offsite.prom"
    [[ -f "${prom}" ]] || fail "offsite heartbeat .prom not written"
    grep -qE "wikantik_backup_offsite_last_success_timestamp_seconds [1-9][0-9]+" "${prom}" \
        || fail "last_success timestamp not set on success"
    grep -q "wikantik_backup_offsite_last_exit_status 0" "${prom}" \
        || fail "exit_status not 0 on success"
    [[ -z "$(find "${tmp}/textfile" -name '*.tmp' 2>/dev/null)" ]] \
        || fail "heartbeat temp file left behind (write not atomic)"
    ok "nas-pull textfile heartbeat written on success"
}

test_nas_pull_textfile_heartbeat

# make_nas_sandbox -> a pull sandbox: a valid LATEST daily snapshot, one old daily snapshot (mtime 200 days ago), an
# rsync stub that exits $RSYNC_RC (default 0) and an env file. Echoes the directory.
make_nas_sandbox() {
    local tmp; tmp="$(mktemp -d)"; TMPS+=("${tmp}")
    mkdir -p "${tmp}/bin" "${tmp}/dest/daily/2026-05-23" "${tmp}/dest/daily/2025-01-01" "${tmp}/textfile"
    ( cd "${tmp}/dest/daily/2026-05-23" \
        && echo db > db.sql && sha256sum db.sql > checksums.sha256 )
    printf '2026-05-23\n' > "${tmp}/dest/daily/LATEST"
    touch -d '200 days ago' "${tmp}/dest/daily/2025-01-01"
    # shellcheck disable=SC2016  # the stub expands this when it runs
    printf '#!/bin/sh\nexit "${RSYNC_RC:-0}"\n' > "${tmp}/bin/rsync"
    chmod +x "${tmp}/bin/rsync"
    cat > "${tmp}/nas-pull.env" <<EOF
DOCKER1_HOST=docker1.invalid
DOCKER1_USER=backup-reader
DOCKER1_BACKUP_DIR=/srv/backups
NAS_DEST=${tmp}/dest
TEXTFILE_DIR=${tmp}/textfile
EOF
    echo "${tmp}"
}

# A failed rsync must stop the run before anything is pruned or reported as a success: pruning after an incomplete
# pull would delete the only older copies while the newest could not be fetched.
test_nas_pull_rsync_failure_keeps_snapshots() {
    local tmp rc=0; tmp="$(make_nas_sandbox)"
    RSYNC_RC=23 PATH="${tmp}/bin:${PATH}" bin/backup/nas-pull.sh --env "${tmp}/nas-pull.env" >/dev/null 2>&1 || rc=$?
    [[ "${rc}" == 23 ]] || fail "a failed rsync must end the run with rsync's status, got ${rc}"
    [[ -d "${tmp}/dest/daily/2025-01-01" ]] || fail "snapshots were pruned although the pull failed"
    [[ ! -e "${tmp}/textfile/wikantik_backup_offsite.prom" ]] || fail "a heartbeat was written although the pull failed"
    ok "nas-pull: a failed rsync prunes nothing and writes no heartbeat"
}
test_nas_pull_rsync_failure_keeps_snapshots

# A snapshot whose checksums do not match fails the run (exit 1) and the heartbeat says so without moving the
# last-success time; an old snapshot is still pruned and the newest is kept.
test_nas_pull_checksum_failure() {
    local tmp rc=0 prom; tmp="$(make_nas_sandbox)"
    prom="${tmp}/textfile/wikantik_backup_offsite.prom"
    printf 'wikantik_backup_offsite_last_success_timestamp_seconds 1234\n' > "${prom}"
    echo tampered > "${tmp}/dest/daily/2026-05-23/db.sql"
    PATH="${tmp}/bin:${PATH}" bin/backup/nas-pull.sh --env "${tmp}/nas-pull.env" >"${tmp}/out" 2>&1 || rc=$?
    [[ "${rc}" == 1 ]] || fail "a checksum failure must exit 1, got ${rc}: $(cat "${tmp}/out")"
    grep -q "checksum verification FAILED" "${tmp}/out" || fail "the failure was not reported: $(cat "${tmp}/out")"
    grep -q "wikantik_backup_offsite_last_exit_status 1" "${prom}" || fail "the heartbeat does not report the failure"
    grep -q "wikantik_backup_offsite_last_success_timestamp_seconds 1234$" "${prom}" \
        || fail "a failed run moved the last-success time: $(cat "${prom}")"
    [[ -d "${tmp}/dest/daily/2026-05-23" ]] || fail "the newest snapshot was removed"
    [[ ! -d "${tmp}/dest/daily/2025-01-01" ]] || fail "the snapshot older than the retention was not pruned"
    ok "nas-pull: a checksum failure exits 1, keeps the last-success time, still prunes only what is old"
}
test_nas_pull_checksum_failure

echo "ALL BACKUP TESTS PASSED"
