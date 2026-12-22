#!/usr/bin/env bash
# Tests for bin/backup/verify-restore.sh: the restore drill must fail on a SQL error while loading the dump, a
# checksum mismatch, a missing core table, an empty users table and a page count that differs from the manifest,
# and must pass on a clean snapshot. Stubs docker on PATH, so no real Docker is needed. The stub answers run/rm,
# a pg_isready probe and `SELECT COUNT(*)` (5 rows; STUB_USERS_ROWS sets users' count, STUB_MISSING_TABLE names a
# table whose query fails), and imitates psql loading a dump from stdin: a line `BROKEN STATEMENT;` prints an
# error and exits 3 only when the command line carried ON_ERROR_STOP=1, as real psql does. It does not parse SQL
# or keep database state.
# Usage: bin/tests/test-verify-restore.sh   Output: one `ok:` line per case; the first failure exits 1.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "$d"; done; return 0; }
trap cleanup EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# make_sandbox DUMP_TEXT — echoes a sandbox root holding a stub docker and a
# snapshot (snap/) whose db.sql is DUMP_TEXT.
make_sandbox() {
    local dump="$1" tmp; tmp="$(mktemp -d)"; TMPS+=("${tmp}")
    mkdir -p "${tmp}/bin" "${tmp}/snap" "${tmp}/pagesrc"
    cat > "${tmp}/bin/docker" <<'STUB'
#!/bin/bash
# Emulates the docker calls verify-restore.sh makes.
case "$1" in
    run|rm) exit 0 ;;
    exec)
        args="$*"
        case "${args}" in
            *pg_isready*) exit 0 ;;
            *"SELECT COUNT(*)"*)
                # A table named in STUB_MISSING_TABLE does not exist (psql fails); STUB_USERS_ROWS sets users' count.
                case "${args}" in *"FROM ${STUB_MISSING_TABLE:-none};"*) exit 1 ;; esac
                case "${args}" in *"FROM users;"*) echo "${STUB_USERS_ROWS:-5}"; exit 0 ;; esac
                echo 5; exit 0 ;;
            *"exec -i"*)
                input="$(cat)"
                if grep -qx 'BROKEN STATEMENT;' <<<"${input}"; then
                    echo "ERROR:  syntax error at or near \"BROKEN\""
                    # Real psql only aborts (exit 3) under ON_ERROR_STOP.
                    case "${args}" in *ON_ERROR_STOP=1*) exit 3 ;; esac
                fi
                exit 0 ;;
            *) exit 0 ;;
        esac ;;
esac
exit 0
STUB
    chmod +x "${tmp}/bin/docker"
    printf '%s\n' "${dump}" > "${tmp}/snap/db.sql"
    echo "# page" > "${tmp}/pagesrc/Main.md"
    tar -czf "${tmp}/snap/pages.tar.gz" -C "${tmp}/pagesrc" Main.md
    ( cd "${tmp}/snap" && sha256sum db.sql pages.tar.gz > checksums.sha256 )
    echo '{"page_count": 1}' > "${tmp}/snap/backup-status.json"
    echo "${tmp}"
}

# run_drill SANDBOX — prints combined output; sets DRILL_RC.
run_drill() {
    local sb="$1"
    DRILL_RC=0
    DRILL_OUT="$(PATH="${sb}/bin:${PATH}" bash bin/backup/verify-restore.sh "${sb}/snap" 2>&1)" || DRILL_RC=$?
}

test_broken_dump_fails_the_drill() {
    local sb; sb="$(make_sandbox $'CREATE TABLE users (id int);\nBROKEN STATEMENT;')"
    run_drill "${sb}"
    [[ "${DRILL_RC}" -ne 0 ]] || fail "broken_dump_fails_the_drill: drill passed despite a SQL error"
    grep -q 'failed to load' <<<"${DRILL_OUT}" || fail "broken_dump_fails_the_drill: no 'failed to load' in output: ${DRILL_OUT}"
    ok "broken_dump_fails_the_drill"
}

test_clean_dump_passes() {
    local sb; sb="$(make_sandbox 'CREATE TABLE users (id int);')"
    run_drill "${sb}"
    [[ "${DRILL_RC}" -eq 0 ]] || fail "clean_dump_passes: exit ${DRILL_RC}: ${DRILL_OUT}"
    grep -q 'RESTORE VERIFICATION PASSED' <<<"${DRILL_OUT}" || fail "clean_dump_passes: no PASSED line: ${DRILL_OUT}"
    ok "clean_dump_passes"
}

# expect_drill_fails SANDBOX CASE TEXT — the drill must exit non-zero and say TEXT.
expect_drill_fails() {
    run_drill "$1"
    [[ "${DRILL_RC}" -ne 0 ]] || fail "$2: drill passed: ${DRILL_OUT}"
    grep -q -- "$3" <<<"${DRILL_OUT}" || fail "$2: no '$3' in output: ${DRILL_OUT}"
    ok "$2"
}

test_checksum_mismatch_fails_the_drill() {
    local sb; sb="$(make_sandbox 'CREATE TABLE users (id int);')"
    echo '-- tampered' >> "${sb}/snap/db.sql"
    expect_drill_fails "${sb}" "checksum_mismatch_fails_the_drill" 'checksum mismatch'
}

test_missing_table_fails_the_drill() {
    local sb; sb="$(make_sandbox 'CREATE TABLE users (id int);')"
    STUB_MISSING_TABLE=page_canonical_ids expect_drill_fails "${sb}" "missing_table_fails_the_drill" 'table page_canonical_ids missing'
}

test_empty_users_table_fails_the_drill() {
    local sb; sb="$(make_sandbox 'CREATE TABLE users (id int);')"
    STUB_USERS_ROWS=0 expect_drill_fails "${sb}" "empty_users_table_fails_the_drill" 'users table restored with 0 rows'
}

test_page_count_mismatch_fails_the_drill() {
    local sb; sb="$(make_sandbox 'CREATE TABLE users (id int);')"
    echo '{"page_count": 2}' > "${sb}/snap/backup-status.json"
    expect_drill_fails "${sb}" "page_count_mismatch_fails_the_drill" 'page count 1 != manifest 2'
}

test_broken_dump_fails_the_drill
test_clean_dump_passes
test_checksum_mismatch_fails_the_drill
test_missing_table_fails_the_drill
test_empty_users_table_fails_the_drill
test_page_count_mismatch_fails_the_drill
