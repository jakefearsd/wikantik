#!/usr/bin/env bash
# Tests for bin/check-plantuml.sh's launch logic: the class jar, the AOT cache (trained on the first run and
# again when the classes or the dependency classpath are newer), the JVM flags, and the fallbacks when training
# or the jar tool fails. Runs a copy of the script in a throwaway tree with `java` and `jar` stubbed on PATH.
# The stubs imitate only what the script observes: `java` records its argv, writes the file named by
# -XX:AOTCacheOutput= (or fails when STUB_TRAIN_FAIL=1) and otherwise prints `[]` on stdout and noise on stderr;
# `jar cf` writes its target. They do not parse a class, train a real cache or run PlantUML, so the check
# itself is not exercised here. No real JVM runs.
# Usage: bin/tests/test-check-plantuml.sh   Output: one PASS:/FAIL: line per check; exits 1 if any FAILed.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
fail=0
pass() { echo "PASS: $1"; }
bad()  { echo "FAIL: $1"; fail=1; }

tree="$(mktemp -d)"; trap 'rm -rf "${tree}"' EXIT
mkdir -p "${tree}/bin" "${tree}/stubs" "${tree}/wikantik-main/target/classes/com"
cp "${HERE}/check-plantuml.sh" "${tree}/bin/"
echo 'class' > "${tree}/wikantik-main/target/classes/com/A.class"
echo '/deps/a.jar:/deps/b.jar' > "${tree}/wikantik-main/target/plantuml-check.classpath"
CALLS="${tree}/calls.log"
T="${tree}/wikantik-main/target"

# java stub: logs its argv; `-XX:AOTCacheOutput=F` writes F (or fails when STUB_TRAIN_FAIL=1);
# a check run prints a JSON report on stdout and noise on stderr.
cat > "${tree}/stubs/java" <<'EOF'
#!/usr/bin/env bash
echo "java $*" >> "${CALLS}"
for a in "$@"; do
  case "$a" in
    -XX:AOTCacheOutput=*) cat >/dev/null
                          if [ "${STUB_TRAIN_FAIL:-0}" = 1 ]; then
                            echo partial > "${a#-XX:AOTCacheOutput=}"   # a JVM that dies mid-write leaves this behind
                            echo "training boom" >&2; exit 1
                          fi
                          echo aot > "${a#-XX:AOTCacheOutput=}"; exit 0 ;;
  esac
done
cat >/dev/null
if [ "${STUB_NOCLASS:-0}" = 1 ]; then echo "java.lang.NoClassDefFoundError: com/example/Gone" >&2; exit 1; fi
echo "plantuml noise" >&2
echo '[]'
EOF
cat > "${tree}/stubs/jar" <<'EOF'
#!/usr/bin/env bash
echo "jar $*" >> "${CALLS}"
[ "$1" = cf ] && echo jarred > "$2"
EOF
chmod +x "${tree}/stubs/java" "${tree}/stubs/jar"
export PATH="${tree}/stubs:${PATH}" CALLS

check() { "${tree}/bin/check-plantuml.sh" --json - <<<'x' 2>"${tree}/err.log"; }

# 1. First run: builds the class jar, trains the AOT cache, then runs the check with it.
: > "${CALLS}"
out="$(check)"; rc=$?
[ "${rc}" = 0 ] && [ "${out}" = '[]' ] && pass "first run reports on stdout only" || bad "first run rc=${rc} out=${out}"
[ -s "${T}/plantuml-check.jar" ] && pass "builds the class jar" || bad "no class jar"
[ -s "${T}/plantuml-check.aot" ] && pass "trains the AOT cache" || bad "no AOT cache: $(cat "${CALLS}")"
last="$(tail -1 "${CALLS}")"
grep -q -- "-XX:AOTCache=${T}/plantuml-check.aot" <<<"${last}" && pass "check runs with the AOT cache" || bad "no AOTCache flag: ${last}"
grep -q -- "-cp ${T}/plantuml-check.jar:/deps/a.jar:/deps/b.jar" <<<"${last}" && pass "classpath leads with the class jar" || bad "classpath: ${last}"
grep -q -- "-XX:TieredStopAtLevel=1" <<<"${last}" && pass "short-run JIT flag" || bad "no TieredStopAtLevel: ${last}"
grep -q -- "-Xlog:all=warning:stderr" <<<"${last}" && pass "JVM log kept off stdout" || bad "JVM log may reach stdout: ${last}"
grep -q "plantuml noise" "${tree}/err.log" && pass "checker stderr passes through" || bad "stderr lost"

# 2. Warm run: nothing is rebuilt or retrained.
: > "${CALLS}"
check >/dev/null
[ "$(grep -c . "${CALLS}")" = 1 ] && pass "warm run is a single JVM launch" || bad "warm run rebuilt: $(cat "${CALLS}")"

# 3. A newer class file rebuilds the jar and retrains the cache.
sleep 1; touch "${tree}/wikantik-main/target/classes/com/A.class"
: > "${CALLS}"
check >/dev/null
grep -q '^jar cf' "${CALLS}" && pass "stale classes rebuild the jar" || bad "jar not rebuilt"
grep -q 'AOTCacheOutput' "${CALLS}" && pass "a rebuilt jar retrains the cache" || bad "cache not retrained"

# 4. A newer dependency classpath retrains the cache.
sleep 1; touch "${T}/plantuml-check.classpath"
: > "${CALLS}"
check >/dev/null
grep -q 'AOTCacheOutput' "${CALLS}" && pass "a changed classpath retrains the cache" || bad "cache not retrained on classpath change"

# 5. Training that fails never fails the check: it runs without a cache and says why on stderr.
rm -f "${T}/plantuml-check.aot"
: > "${CALLS}"
out="$(STUB_TRAIN_FAIL=1 check)"; rc=$?
[ "${rc}" = 0 ] && [ "${out}" = '[]' ] && pass "failed training still checks" || bad "failed training rc=${rc} out=${out}"
grep -q -- "-XX:AOTCache=" <<<"$(tail -1 "${CALLS}")" && bad "used a cache that was never written" || pass "runs without a cache"
grep -q "AOT cache" "${tree}/err.log" && pass "failed training is reported on stderr" || bad "silent training failure: $(cat "${tree}/err.log")"
[ -e "${T}/plantuml-check.aot" ] && bad "left a partial cache" || pass "no partial cache left behind"
if ls "${T}"/*.tmp >/dev/null 2>&1; then bad "left a temporary file: $(ls "${T}"/*.tmp)"; else pass "no temporary file left behind"; fi

# 5b. A cache that is out of date must not survive a failed retraining: it would be used with a changed classpath.
check >/dev/null   # trains a good cache
sleep 1; touch "${T}/plantuml-check.classpath"
: > "${CALLS}"
out="$(STUB_TRAIN_FAIL=1 check)"; rc=$?
if [ "${rc}" = 0 ] && [ "${out}" = '[]' ]; then pass "failed retraining still checks"; else bad "failed retraining rc=${rc} out=${out}"; fi
if grep -q -- "-XX:AOTCache=" <<<"$(tail -1 "${CALLS}")"; then bad "used a stale cache"; else pass "a stale cache is not used"; fi
if [ -e "${T}/plantuml-check.aot" ]; then bad "left the stale cache in place"; else pass "the stale cache is deleted"; fi

# 6. The jar tool fails: falls back to the classes directory, without a cache, and leaves no partial jar.
rm -f "${T}/plantuml-check.jar" "${T}/plantuml-check.aot"
printf '#!/usr/bin/env bash\necho "jar $*" >> "${CALLS}"\necho partial > "$2"; exit 1\n' > "${tree}/stubs/jar"
: > "${CALLS}"
out="$(check)"; rc=$?
[ "${rc}" = 0 ] && grep -q -- "-cp ${T}/classes:/deps/a.jar" <<<"$(tail -1 "${CALLS}")" \
  && pass "a failing jar tool falls back to the classes directory" || bad "jar fallback rc=${rc}: $(cat "${CALLS}")"
grep -q -- "-XX:AOTCache" "${CALLS}" && bad "trained or used a cache over the classes directory" || pass "no cache without a class jar"
[ -e "${T}/plantuml-check.jar" ] && bad "left a partial jar" || pass "no partial jar left behind"

# 7. A missing class at run time (a stale dependency classpath) is reported with the hint, exit 2.
rm -f "${T}/plantuml-check.aot"
rc=0; out="$(STUB_NOCLASS=1 check)" || rc=$?
if [ "${rc}" = 2 ]; then pass "a missing class exits 2"; else bad "NoClassDefFoundError rc=${rc}"; fi
if grep -q "delete .*plantuml-check.classpath" "${tree}/err.log"; then pass "the hint names the classpath file"; else bad "no classpath hint: $(cat "${tree}/err.log")"; fi

# 8. No compiled classes: exit 2 with the build hint, before anything else (Maven is never reached).
empty="$(mktemp -d)"; mkdir -p "${empty}/bin"; cp "${HERE}/check-plantuml.sh" "${empty}/bin/"
rc=0; msg="$("${empty}/bin/check-plantuml.sh" - <<<'x' 2>&1)" || rc=$?
rm -rf "${empty}"
if [ "${rc}" = 2 ] && grep -q "mvn compile -pl wikantik-main" <<<"${msg}"; then pass "missing classes exit 2 with the build hint"; else bad "missing classes rc=${rc}: ${msg}"; fi

exit "${fail}"
