#!/usr/bin/env bash
# Tests for bin/deploy-local.sh. Runs a scratch copy of the script (its repository root is the scratch directory) with
# npm, java, curl, unzip, psql, docker, sleep and the Tomcat start/stop scripts replaced by stubs that log each call to
# calls.log; bin/db/migrate.sh is a stub too. Nothing is downloaded, no database or Tomcat is touched, and the .env
# is made up. psql fails on request (PSQL_FAIL=1) with a message on stderr.
# Covers: every argument is read (--help after --upgrade-tomcat, an unknown option refused), a database password
# with | & \ $ reaches the rendered ROOT.xml unchanged, and a failing seed shows psql's own error.
# Usage: bin/tests/test-deploy-local.sh   Output: one `ok:` line per case; the first failure exits 1.
# shellcheck disable=SC2016  # the stubs and the expected values hold $ that must not expand
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "${d:?}"; done; return 0; }
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# make_sandbox -> a directory laid out like the repository: bin/deploy-local.sh and its libraries, the Tomcat config
# templates, a WAR, a Tomcat with a JDBC jar the stub unzip reports at the pinned version, a made-up .env.
make_sandbox() {
    local sb jv; sb="$(mktemp -d)"; TMPS+=("${sb}")
    jv="$(sed -n 's/^JDBC_VERSION="\(.*\)"/\1/p' "${REPO_ROOT}/bin/deploy-local.sh")"
    mkdir -p "${sb}/bin/db" "${sb}/bin/lib" "${sb}/shim" "${sb}/jdk/bin" "${sb}/wikantik-war/target" \
             "${sb}/wikantik-war/src/main/config" "${sb}/tomcat/tomcat-11"/{bin,lib,webapps,logs,conf}
    cp "${REPO_ROOT}/bin/deploy-local.sh" "${sb}/bin/"
    cp "${REPO_ROOT}/bin/lib/embeddings.sh" "${sb}/bin/lib/"
    cp -r "${REPO_ROOT}/wikantik-war/src/main/config/tomcat" "${sb}/wikantik-war/src/main/config/"
    echo "select 1;" > "${sb}/bin/db/seed-users.sql"
    : > "${sb}/wikantik-war/target/Wikantik.war"
    : > "${sb}/tomcat/tomcat-11/lib/postgresql.jar"
    printf "POSTGRES_PASSWORD='%s'\nWIKANTIK_LOCAL_EMBEDDINGS=false\n" "${PW:-s3cret}" > "${sb}/.env"
    : > "${sb}/calls.log"
    printf '#!/bin/sh\necho "migrate DB_NAME=$DB_NAME PGUSER=$PGUSER" >> "%s/calls.log"\n' "${sb}" > "${sb}/bin/db/migrate.sh"
    printf '#!/bin/sh\necho "java 25"\necho "openjdk version \\"25.0.1\\"" >&2\n' > "${sb}/jdk/bin/java"
    local c
    for c in npm curl docker sleep; do printf '#!/bin/sh\necho "%s $*" >> "%s/calls.log"\n' "${c}" "${sb}" > "${sb}/shim/${c}"; done
    printf '#!/bin/sh\necho "Implementation-Version: %s"\n' "${jv}" > "${sb}/shim/unzip"
    printf '#!/bin/sh\necho "psql $*" >> "%s/calls.log"\nif [ -n "${PSQL_FAIL:-}" ]; then echo "psql: error: FATAL: password authentication failed for user x" >&2; exit 2; fi\n' "${sb}" > "${sb}/shim/psql"
    printf '#!/bin/sh\necho "tomcat $(basename "$0")" >> "%s/calls.log"\n' "${sb}" > "${sb}/tomcat/tomcat-11/bin/startup.sh"
    cp "${sb}/tomcat/tomcat-11/bin/startup.sh" "${sb}/tomcat/tomcat-11/bin/shutdown.sh"
    chmod +x "${sb}"/bin/*.sh "${sb}"/bin/db/*.sh "${sb}"/shim/* "${sb}"/jdk/bin/java "${sb}"/tomcat/tomcat-11/bin/*.sh
    echo "${sb}"
}
run_deploy() { # run_deploy SANDBOX ARGS... -> sets RC; stdout and stderr in SANDBOX/out
    local sb="$1"; shift
    RC=0
    JAVA_HOME="${sb}/jdk" PATH="${sb}/shim:${PATH}" "${sb}/bin/deploy-local.sh" "$@" >"${sb}/out" 2>&1 || RC=$?
}

# --- every argument is read: help wins wherever it stands, an unknown option is refused before anything is touched ---
SB="$(make_sandbox)"
run_deploy "${SB}" --upgrade-tomcat --help
[[ "${RC}" == 0 ]] || fail "--help after --upgrade-tomcat: rc=${RC}"
grep -q 'Usage:' "${SB}/out" || fail "--help after --upgrade-tomcat did not print the usage: $(head -5 "${SB}/out")"
[[ ! -s "${SB}/calls.log" ]] || fail "--help after --upgrade-tomcat still ran a deploy: $(cat "${SB}/calls.log")"
SB="$(make_sandbox)"
run_deploy "${SB}" --upgrade-tomcatt
[[ "${RC}" == 1 ]] || fail "an unknown option must exit 1, got ${RC}"
grep -q "unknown option '--upgrade-tomcatt'" "${SB}/out" || fail "the refusal does not name the option: $(cat "${SB}/out")"
[[ ! -s "${SB}/calls.log" ]] || fail "an unknown option still ran a deploy: $(cat "${SB}/calls.log")"
ok "all arguments are read; an unknown option is refused before any step"

# --- a database password with | & \ $ reaches ROOT.xml as the same password ---
PW='p|a&b\c$d'; SB="$(make_sandbox)"; unset PW
run_deploy "${SB}"
[[ "${RC}" == 0 ]] || fail "deploy with a plain stubbed environment failed (rc=${RC}): $(tail -5 "${SB}/out")"
ctx="${SB}/tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml"
# In an XML attribute the & is written &amp;, which the XML parser turns back into the password.
grep -qF 'password="p|a&amp;b\c$d"' "${ctx}" || fail "the password did not reach ROOT.xml intact: $(grep -n 'password=' "${ctx}")"
ok "a password with | & \\ \$ is written to ROOT.xml as data"

# --- a seed that cannot be applied shows what psql said ---
SB="$(make_sandbox)"
PSQL_FAIL=1 run_deploy "${SB}"
[[ "${RC}" == 0 ]] || fail "a failed seed only warns (rc=${RC})"
grep -q 'Could not seed user accounts' "${SB}/out" || fail "no seed warning: $(cat "${SB}/out")"
grep -q 'password authentication failed' "${SB}/out" || fail "psql's error was hidden: $(cat "${SB}/out")"
ok "a failed seed reports psql's own error"
