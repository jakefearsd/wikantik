#!/usr/bin/env bash
# Tests bin/wikantik-run.sh with a stub java that records its arguments. Starts no wiki.
# Usage: bin/tests/test-wikantik-run.sh   Exit 0 when every check passes.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RUN="${ROOT}/bin/wikantik-run.sh"
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT
mkdir -p "${TMP}/jdk/bin" "${TMP}/run dir/conf" "${TMP}/app/WEB-INF/lib" "${TMP}/app/WEB-INF/classes"
cat > "${TMP}/jdk/bin/java" <<'S'
#!/usr/bin/env bash
printf '%s\n' "$@" > "${ARGS_FILE}"
umask > "${ARGS_FILE}.umask"
echo "$$" > "${ARGS_FILE}.pid"
exit "${STUB_EXIT:-0}"
S
chmod +x "${TMP}/jdk/bin/java"
ARGS="${TMP}/args"

run() { # run [VAR=value ...] -- [arguments of wikantik-run.sh]
    local vars=()
    while [[ "$1" != -- ]]; do vars+=("$1"); shift; done; shift
    rm -f "${ARGS}"
    env -i PATH="${PATH}" JAVA_HOME="${TMP}/jdk" ARGS_FILE="${ARGS}" "${vars[@]}" "${RUN}" "$@"
}
line() { grep -nxF -- "$1" "${ARGS}" | head -1 | cut -d: -f1 || true; }
has()  { [[ -n "$(line "$1")" ]] || fail "no argument '$1' in: $(tr '\n' '|' < "${ARGS}")"; }
before() { has "$1"; has "$2"; [[ "$(line "$1")" -lt "$(line "$2")" ]] || fail "'$1' must come before '$2'"; }

run -- "${TMP}/app" "${TMP}/run dir/conf"
has "${TMP}/run dir/conf:${TMP}/app/WEB-INF/classes:${TMP}/app/WEB-INF/lib/*"
has "-Dserver.tomcat.basedir=${TMP}/run dir"
has "--add-modules=jdk.incubator.vector"
[[ "$(tail -1 "${ARGS}")" == com.wikantik.boot.WikantikApplication ]] || fail "the main class is not last"
[[ "$(cat "${ARGS}.umask")" == 0027 ]] || fail "umask is $(cat "${ARGS}.umask")"
ok "settings folder first on the class path, logs beside it, umask 0027"

run 'JAVA_OPTS=-Da=1 -Dlist="one two" -Dstar=*' "CATALINA_OPTS=-Db='x y' -XX:MaxRAMPercentage=70.0" \
    -- "${TMP}/app" "${TMP}/run dir/conf" -Dlast=1
has "-Dlist=one two"; has "-Db=x y"; has "-Dstar=*"
before -Da=1 "-Db=x y"
before -XX:MaxRAMPercentage=70.0 -Dlast=1
before -Dlast=1 com.wikantik.boot.WikantikApplication
ok "JAVA_OPTS, then CATALINA_OPTS, then arguments, quotes honoured"

run "CATALINA_OPTS=--add-modules=jdk.incubator.vector,jdk.jfr" -- "${TMP}/app" "${TMP}/run dir/conf"
[[ "$(grep -c -- --add-modules "${ARGS}")" == 1 ]] || fail "--add-modules given twice"
ok "the vector module is added only when missing"

run UMASK=0077 -- "${TMP}/app" "${TMP}/run dir/conf"
[[ "$(cat "${ARGS}.umask")" == 0077 ]] || fail "UMASK ignored"
ok "UMASK"

env -i PATH="${PATH}" JAVA_HOME="${TMP}/jdk" ARGS_FILE="${ARGS}" "${RUN}" "${TMP}/app" "${TMP}/run dir/conf" &
SHELL_PID=$!; wait "${SHELL_PID}"
[[ "$(cat "${ARGS}.pid")" == "${SHELL_PID}" ]] || fail "java is a child of the script, so it would miss a SIGTERM"
ok "the script becomes the java process"

rc=0; run STUB_EXIT=1 -- "${TMP}/app" "${TMP}/run dir/conf" || rc=$?
[[ ${rc} == 1 ]] || fail "exit code ${rc} instead of java's 1"
ok "java's exit code"

mkdir -p "${TMP}/app/org/springframework/boot/loader"; touch "${TMP}/app/org/springframework/boot/loader/A.class"
war() { ( cd "${TMP}/app" && python3 -m zipfile -c "${TMP}/Wikantik.war" WEB-INF/ org/ ); touch -d 2020-01-01 "${TMP}/Wikantik.war"; }
war
run -- "${TMP}/Wikantik.war" "${TMP}/run dir/conf"
has "${TMP}/run dir/conf:${TMP}/Wikantik.war.unpacked/WEB-INF/classes:${TMP}/Wikantik.war.unpacked/WEB-INF/lib/*"
touch "${TMP}/Wikantik.war.unpacked/kept"
run -- "${TMP}/Wikantik.war" "${TMP}/run dir/conf"
[[ -e "${TMP}/Wikantik.war.unpacked/kept" ]] || fail "an up-to-date copy was unpacked again"
echo new > "${TMP}/app/WEB-INF/classes/new"; war
run -- "${TMP}/Wikantik.war" "${TMP}/run dir/conf"
[[ -e "${TMP}/Wikantik.war.unpacked/WEB-INF/classes/new" && ! -e "${TMP}/Wikantik.war.unpacked/kept" ]] \
    || fail "a new WAR with an old file date was not unpacked"
[[ ! -e "${TMP}/Wikantik.war.unpacked/org/springframework/boot/loader/A.class" ]] || fail "the launcher classes would be served"
[[ -z "$(find "${TMP}/Wikantik.war.unpacked" -maxdepth 1 -name ".*" ! -name "*.unpacked")" ]] || fail "the wiki would serve the script's own file"
ok "a WAR file is unpacked once, and again when its content changes"

for args in "" "${TMP}/app" "${TMP}/nosuch ${TMP}/app" "${TMP}/app ${TMP}/nosuch" "${TMP}/jdk ${TMP}/app"; do
    rc=0
    # shellcheck disable=SC2086  # each case is a list of arguments
    run -- ${args} >/dev/null 2>&1 || rc=$?
    [[ ${rc} == 2 && ! -e "${ARGS}" ]] || fail "arguments '${args}': exit ${rc}"
done
run -- --help | grep -q '^Usage:' || fail "--help"
ok "wrong arguments exit 2 without starting java; --help"
echo "All wikantik-run.sh tests passed."
