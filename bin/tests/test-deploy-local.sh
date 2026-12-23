#!/usr/bin/env bash
# Tests for bin/deploy-local.sh. Runs a scratch copy of the script (its repository root is the scratch directory) with
# npm, java, psql, docker and bin/local-app.sh replaced by stubs that log each call to calls.log (bin/local-app.sh has
# its own test). No database or wiki is touched, and the .env is made up. psql fails on request (PSQL_FAIL=1).
# Usage: bin/tests/test-deploy-local.sh   Output: one `ok:` line per case; the first failure exits 1.
# shellcheck disable=SC2016  # the stubs and the expected values hold $ that must not expand
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "${d:?}"; done; return 0; }
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# make_sandbox -> SB, a directory laid out like the repository: the script, its libraries, the templates, a WAR, an .env.
make_sandbox() {
    SB="$(mktemp -d)"; TMPS+=("${SB}")
    mkdir -p "${SB}/bin/db" "${SB}/bin/lib" "${SB}/shim" "${SB}/jdk/bin" "${SB}/wikantik-war/target" \
             "${SB}/wikantik-war/src/main/config" "${SB}/docs/wikantik-pages"
    cp "${REPO_ROOT}/bin/deploy-local.sh" "${SB}/bin/"
    cp "${REPO_ROOT}/bin/lib/embeddings.sh" "${SB}/bin/lib/"
    cp -r "${REPO_ROOT}/wikantik-war/src/main/config/local" "${SB}/wikantik-war/src/main/config/"
    echo "select 1;" > "${SB}/bin/db/seed-users.sql"
    : > "${SB}/wikantik-war/target/Wikantik.war"
    printf "POSTGRES_PASSWORD='s3cret'\nWIKANTIK_LOCAL_EMBEDDINGS=false\n" > "${SB}/.env"
    : > "${SB}/calls.log"
    printf '#!/bin/sh\necho "app $*" >> "%s/calls.log"\n[ "$1" != "${APP_FAIL:-}" ]\n' "${SB}" > "${SB}/bin/local-app.sh"
    printf '#!/bin/sh\necho "openjdk version \\"25.0.1\\"" >&2\n' > "${SB}/jdk/bin/java"
    local c
    for c in npm docker; do printf '#!/bin/sh\necho "%s $*" >> "%s/calls.log"\n' "${c}" "${SB}" > "${SB}/shim/${c}"; done
    printf '#!/bin/sh\necho "psql $*" >> "%s/calls.log"\nif [ -n "${PSQL_FAIL:-}" ]; then echo "psql: error: FATAL: password authentication failed for user x" >&2; exit 2; fi\n' "${SB}" > "${SB}/shim/psql"
    chmod +x "${SB}"/bin/*.sh "${SB}"/shim/* "${SB}"/jdk/bin/java
}
run_deploy() { # run_deploy ARGS... -> sets RC; stdout and stderr in SB/out
    RC=0
    env -u POSTGRES_PASSWORD JAVA_HOME="${SB}/jdk" PATH="${SB}/shim:${PATH}" "${SB}/bin/deploy-local.sh" "$@" >"${SB}/out" 2>&1 || RC=$?
}
app_calls() { grep '^app' "${SB}/calls.log" | cut -d' ' -f2 | tr '\n' ' '; }

make_sandbox; run_deploy --help
[[ ${RC} == 0 ]] && grep -q 'Usage:' "${SB}/out" || fail "--help: ${RC}"
for bad in --upgrade-tomcatt --upgrade-tomcat; do
    run_deploy "${bad}"
    [[ ${RC} == 1 ]] && grep -q -- "${bad}" "${SB}/out" || fail "${bad}: ${RC} $(cat "${SB}/out")"
done
grep -q 'inside the WAR' "${SB}/out" || fail "--upgrade-tomcat does not say why it is gone"
[[ ! -s "${SB}/calls.log" && ! -e "${SB}/run" ]] || fail "a refused option still did something: $(cat "${SB}/calls.log")"
ok "an unknown option and the removed --upgrade-tomcat are refused before any step"

make_sandbox; printf 'POSTGRES_PASSWORD=CHANGEME\nWIKANTIK_LOCAL_EMBEDDINGS=false\n' > "${SB}/.env"; run_deploy
[[ ${RC} == 1 && -z "$(app_calls)" ]] || fail "CHANGEME: ${RC} $(app_calls)"
ok "the placeholder password is refused"

make_sandbox; run_deploy
[[ ${RC} == 0 ]] || fail "fresh deploy: ${RC} $(tail -5 "${SB}/out")"
[[ "$(app_calls)" == "stop install-war migrate start " ]] || fail "order: $(app_calls)"
P="${SB}/run/conf/wikantik-custom.properties"
grep -q "pageDir *= ${SB}/docs/wikantik-pages$" "${P}" || fail "page folder: $(grep pageDir "${P}")"
grep -q "workDir *= ${SB}/run/data/workdir$" "${P}" || fail "work folder: $(grep workDir "${P}")"
if grep -rq '@@' <(grep -v '^#' "${P}") || grep -rqi 'catalina.base' "${SB}/run/conf"; then fail "unfilled or Tomcat placeholders in run/conf"; fi
[[ -f "${SB}/run/conf/wikantik-mcp.properties" && -f "${SB}/run/conf/log4j2.xml" ]] || fail "settings files missing"
echo "# mine" >> "${P}"; run_deploy; [[ ${RC} == 0 ]] && grep -q '^# mine' "${P}" || fail "my settings were overwritten"
ok "a fresh deploy writes run/conf, then stops, installs, migrates and starts; settings are never overwritten"

# An install from before, made in a checkout that has been renamed since.
make_sandbox; L="${SB}/tomcat/tomcat-11/lib"; mkdir -p "${L}" "${SB}/tomcat/tomcat-11/conf/Catalina/localhost" "${SB}/tomcat/old-work/lucene"
cat > "${L}/wikantik-custom.properties" <<'P'
wikantik.fileSystemProvider.pageDir = /gone/oldname/docs/wikantik-pages
wikantik.workDir = /gone/oldname/tomcat/old-work
mail.smtp.password = a|b&c\d
P
chmod 600 "${L}/wikantik-custom.properties"
echo 'mcp.ratelimit.global = 7' > "${L}/wikantik-mcp.properties"
echo '<a dir="${sys:catalina.base}/logs/wikantik"/>' > "${L}/log4j2.xml"
echo 'url="jdbc:postgresql://localhost:5432/other"' > "${SB}/tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml"
echo segment > "${SB}/tomcat/old-work/lucene/seg"
before="$(cd "${SB}/tomcat" && find . -type f -exec cksum {} + | sort)"
run_deploy
[[ ${RC} == 0 ]] || fail "moving over: ${RC} $(tail -5 "${SB}/out")"
P="${SB}/run/conf/wikantik-custom.properties"
grep -qxF "wikantik.fileSystemProvider.pageDir = ${SB}/docs/wikantik-pages" "${P}" || fail "page folder: $(grep pageDir "${P}")"
grep -qxF "wikantik.workDir = ${SB}/run/data/workdir" "${P}" || fail "work folder: $(grep workDir "${P}")"
grep -qxF 'mail.smtp.password = a|b&c\d' "${P}" || fail "another setting changed"
[[ "$(stat -c %a "${P}" 2>/dev/null || stat -f %Lp "${P}")" == 600 ]] || fail "the copy is readable by others"
grep -q 'global = 7' "${SB}/run/conf/wikantik-mcp.properties" || fail "MCP settings not copied"
grep -qxF '<a dir="${sys:server.tomcat.basedir}/logs"/>' "${SB}/run/conf/log4j2.xml" || fail "log folder: $(cat "${SB}/run/conf/log4j2.xml")"
[[ "$(cat "${SB}/run/data/workdir/lucene/seg")" == segment ]] || fail "the search index was not copied"
[[ "$(cd "${SB}/tomcat" && find . -type f -exec cksum {} + | sort)" == "${before}" ]] || fail "tomcat/ was changed"
for said in '/gone/oldname no longer exists' 'used another database' 'Copied .*wikantik-custom.properties' 'Copied the search index'; do
    grep -q "${said}" "${SB}/out" || fail "not printed: ${said}: $(cat "${SB}/out")"
done
if grep -qF 'a|b&c' "${SB}/out"; then fail "a password was printed"; fi
echo changed > "${SB}/run/data/workdir/lucene/seg"; run_deploy
[[ "$(cat "${SB}/run/data/workdir/lucene/seg")" == changed ]] || fail "the second run copied the old index again"
ok "settings and index move over from the old Tomcat once, with corrected paths, and tomcat/ stays as it was"

# A first run that ended between the settings and the index, or in the middle of the index.
rm -rf "${SB:?}/run/data"; mkdir -p "${SB}/run/data/workdir.copying/lucene"; echo half > "${SB}/run/data/workdir.copying/lucene/other"
run_deploy
[[ ${RC} == 0 && "$(ls "${SB}/run/data/workdir/lucene")" == seg && ! -e "${SB}/run/data/workdir.copying" ]] \
    || fail "an interrupted copy was not repeated: ${RC} $(ls -R "${SB}/run/data")"
ok "an interrupted copy of the index is done again, whole"

make_sandbox; PSQL_FAIL=1 run_deploy
[[ ${RC} == 0 ]] && grep -q 'Could not seed user accounts' "${SB}/out" && grep -q 'password authentication failed' "${SB}/out" \
    || fail "a failed seed: ${RC} $(cat "${SB}/out")"
ok "a failed seed reports psql's own error"

make_sandbox; APP_FAIL=migrate run_deploy
[[ ${RC} == 0 && "$(app_calls)" == "stop install-war migrate start " ]] || fail "failed migrations: ${RC} $(app_calls)"
make_sandbox; APP_FAIL=start run_deploy; [[ ${RC} == 1 ]] || fail "a failed start: ${RC}"
ok "failed migrations warn; a wiki that does not start is an error"
