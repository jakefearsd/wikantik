#!/usr/bin/env bash
# Tests for bin/redeploy.sh. Runs a scratch copy of the script (its repository root is the scratch directory) with a
# stub JDK, ss, pgrep, sleep and Tomcat start/stop scripts, and a stub bin/db/migrate.sh; each logs to calls.log.
# No Tomcat, port or database is touched. Covers the migration step: a missing ROOT.xml stops the run before Tomcat
# is stopped, a missing migrate.sh is a warning on stderr and Tomcat still starts, and with both present migrate.sh
# runs against the database named in ROOT.xml before startup.
# Usage: bin/tests/test-redeploy.sh   Output: one `ok:` line per case; the first failure exits 1.
# shellcheck disable=SC2016  # the stubs hold $ that must not expand
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "${d:?}"; done; return 0; }
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# make_sandbox [no-root-xml] [no-migrate] -> a directory laid out like the repository.
make_sandbox() {
    local sb; sb="$(mktemp -d)"; TMPS+=("${sb}")
    mkdir -p "${sb}/bin/db" "${sb}/shim" "${sb}/jdk/bin" "${sb}/wikantik-war/target" \
             "${sb}/tomcat/tomcat-11"/{bin,webapps,logs,conf/Catalina/localhost}
    cp "${REPO_ROOT}/bin/redeploy.sh" "${sb}/bin/"
    : > "${sb}/wikantik-war/target/Wikantik.war"
    : > "${sb}/calls.log"
    printf '#!/bin/sh\necho "openjdk version \\"25.0.1\\"" >&2\n' > "${sb}/jdk/bin/java"
    printf '#!/bin/sh\necho "tomcat $(basename "$0")" >> "%s/calls.log"\n' "${sb}" > "${sb}/tomcat/tomcat-11/bin/startup.sh"
    cp "${sb}/tomcat/tomcat-11/bin/startup.sh" "${sb}/tomcat/tomcat-11/bin/shutdown.sh"
    printf '#!/bin/sh\nexit 0\n' > "${sb}/shim/ss"
    printf '#!/bin/sh\nexit 1\n' > "${sb}/shim/pgrep"
    printf '#!/bin/sh\nexit 0\n' > "${sb}/shim/sleep"
    if [[ " $* " != *" no-root-xml "* ]]; then
        printf '<Context><Resource url="jdbc:postgresql://localhost:5432/wikidb?x=1"/></Context>\n' \
            > "${sb}/tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml"
    fi
    if [[ " $* " != *" no-migrate "* ]]; then
        printf '#!/bin/sh\necho "migrate DB_NAME=$DB_NAME PGUSER=$PGUSER" >> "%s/calls.log"\n' "${sb}" > "${sb}/bin/db/migrate.sh"
    fi
    chmod +x "${sb}"/bin/*.sh "${sb}"/jdk/bin/java "${sb}"/shim/* "${sb}"/tomcat/tomcat-11/bin/*.sh
    [[ -f "${sb}/bin/db/migrate.sh" ]] && chmod +x "${sb}/bin/db/migrate.sh"
    echo "${sb}"
}
run_redeploy() { # run_redeploy SANDBOX -> sets RC; stdout in SANDBOX/out, stderr in SANDBOX/err
    local sb="$1"
    RC=0
    JAVA_HOME="${sb}/jdk" PATH="${sb}/shim:${PATH}" "${sb}/bin/redeploy.sh" >"${sb}/out" 2>"${sb}/err" || RC=$?
}

SB="$(make_sandbox no-root-xml)"
run_redeploy "${SB}"
[[ "${RC}" == 1 ]] || fail "a missing ROOT.xml must stop the run with exit 1, got ${RC}"
grep -q 'ROOT.xml not found' "${SB}/err" || fail "the error does not name ROOT.xml: $(cat "${SB}/err")"
[[ ! -s "${SB}/calls.log" ]] || fail "Tomcat was touched before the missing ROOT.xml was noticed: $(cat "${SB}/calls.log")"
[[ ! -e "${SB}/tomcat/tomcat-11/webapps/ROOT.war" ]] || fail "the WAR was swapped despite the missing ROOT.xml"
ok "a missing ROOT.xml stops the run before Tomcat is stopped"

SB="$(make_sandbox no-migrate)"
run_redeploy "${SB}"
[[ "${RC}" == 0 ]] || fail "a missing migrate.sh only warns, got rc=${RC}: $(cat "${SB}/err")"
grep -q 'WARNING.*migrate.sh not found.*NOT applied' "${SB}/err" || fail "no warning on stderr for the missing migrate.sh: $(cat "${SB}/err")"
grep -q 'tomcat startup.sh' "${SB}/calls.log" || fail "Tomcat was not started after the warning"
ok "a missing migrate.sh is a warning on stderr and Tomcat still starts"

SB="$(make_sandbox)"
run_redeploy "${SB}"
[[ "${RC}" == 0 ]] || fail "redeploy failed (rc=${RC}): $(cat "${SB}/err")"
[[ ! -s "${SB}/err" ]] || fail "unexpected stderr: $(cat "${SB}/err")"
mig="$(grep -n '^migrate ' "${SB}/calls.log" | cut -d: -f1)"; start="$(grep -n 'tomcat startup.sh' "${SB}/calls.log" | cut -d: -f1)"
[[ -n "${mig}" && -n "${start}" && "${mig}" -lt "${start}" ]] || fail "migrate.sh must run before startup: $(cat "${SB}/calls.log")"
grep -q '^migrate DB_NAME=wikidb PGUSER=wikantik$' "${SB}/calls.log" || fail "migrate.sh got the wrong database or role: $(cat "${SB}/calls.log")"
ok "migrate.sh runs against the database named in ROOT.xml, before startup"
