#!/usr/bin/env bash
# Tests for bin/backup/verify-restore.sh: the restore drill must fail when the
# dump load hits a SQL error. Stubs docker on PATH (emulating psql's
# ON_ERROR_STOP behaviour), so no real Docker is needed.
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
            *"SELECT COUNT(*)"*) echo 5; exit 0 ;;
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

test_broken_dump_fails_the_drill
test_clean_dump_passes
