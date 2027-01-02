#!/usr/bin/env bash
# Licensed to the Apache Software Foundation (ASF) under one
# or more contributor license agreements.  See the NOTICE file
# distributed with this work for additional information
# regarding copyright ownership.  The ASF licenses this file
# to you under the Apache License, Version 2.0 (the
# "License"); you may not use this file except in compliance
# with the License.  You may obtain a copy of the License at
#
#   http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing,
# software distributed under the License is distributed on an
# "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
# KIND, either express or implied.  See the License for the
# specific language governing permissions and limitations
# under the License.
# Tests for the change-scoped static checks of bin/run-tests.sh: eslint, vitest and PMD are skipped when no file
# they read has changed since the last green gate (.test-suite-logs/last-green.manifest), and vitest runs with
# coverage only under --all. Every run happens in a THROWAWAY git repo holding a copy of the script, with mvn,
# npx, npm, docker, curl and pgrep shimmed on PATH, so nothing here touches this checkout's .test-suite-logs
# and no build, container or network is involved.
set -euo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# Pin the local-container embedder path (see test-embeddings.sh): a developer's .env must not leak in.
export IT_EMBED_URL=
fails=0
pass() { echo "  ok: $1"; }
fail() { echo "  FAIL: $1"; fails=$((fails+1)); }

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
SHIM="${WORK}/shim"; mkdir -p "$SHIM"
CALLS="${WORK}/calls"
export SHIM_CALLS="$CALLS"

# Shims record "<tool> <argv>" to $SHIM_CALLS. npx exits with $VITEST_RC for a vitest call, 0 otherwise.
printf '#!/usr/bin/env bash\nexit 1\n' > "${SHIM}/pgrep"
printf '#!/usr/bin/env bash\necho "docker $*" >> "$SHIM_CALLS"\nexit 0\n' > "${SHIM}/docker"
printf '#!/usr/bin/env bash\nprintf "%%s" "{\\"models\\":[{\\"name\\":\\"qwen3-embedding:0.6b\\"}]}"\n' > "${SHIM}/curl"
printf '#!/usr/bin/env bash\necho "npm $*" >> "$SHIM_CALLS"\nexit 0\n' > "${SHIM}/npm"
cat > "${SHIM}/mvn" <<'STUB'
#!/usr/bin/env bash
echo "mvn $*" >> "$SHIM_CALLS"
echo "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0"
exit 0
STUB
cat > "${SHIM}/npx" <<'STUB'
#!/usr/bin/env bash
echo "npx $*" >> "$SHIM_CALLS"
case "$*" in
  *vitest*) echo "Tests  3 passed (3)"; exit "${VITEST_RC:-0}" ;;
esac
exit 0
STUB
chmod +x "${SHIM}"/*

# A fake WAR under a fake HOME: the IT phase checks ~/.m2 for a WAR holding the wikantik module jars.
HOME_FX="${WORK}/home"
mkdir -p "${HOME_FX}/.m2/repository/com/wikantik/wikantik-war/1"
python3 -I - "${HOME_FX}/.m2/repository/com/wikantik/wikantik-war/1/w.war" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w") as z:
    z.writestr("WEB-INF/lib/wikantik-util-1.jar", "x")
    z.writestr("WEB-INF/lib/wikantik-main-1.jar", "x")
PY

FX=""; OUT=""; REPORTF=""; STAMP=""; rt_rc=0
# fresh_fixture: a new throwaway repo with a copy of the script under test and a few files of each kind.
fresh_fixture() {
  FX="$(mktemp -d "${WORK}/fx.XXXXXX")"
  mkdir -p "${FX}/bin/lib" "${FX}/bin/tests" "${FX}/wikantik-frontend/src" "${FX}/wikantik-main/src/main/java" \
           "${FX}/docs/wikantik-pages" "${FX}/notes"
  cp "${REPO_DIR}/bin/run-tests.sh" "${FX}/bin/"
  cp "${REPO_DIR}"/bin/lib/{embeddings.sh,gate-report.py} "${FX}/bin/lib/"
  printf '#!/usr/bin/env bash\nexit 0\n' > "${FX}/bin/tests/test-migration-contract.sh"
  printf '#!/usr/bin/env bash\nexit 0\n' > "${FX}/bin/compat-check.sh"
  mkdir -p "${FX}/bin/e2e"; printf '#!/usr/bin/env bash\nexit 0\n' > "${FX}/bin/e2e/bluegreen-e2e.sh"
  chmod +x "${FX}/bin/compat-check.sh" "${FX}/bin/e2e/bluegreen-e2e.sh" "${FX}/bin/run-tests.sh"
  echo "export const a = 1;" > "${FX}/wikantik-frontend/src/a.jsx"
  echo "class A {}" > "${FX}/wikantik-main/src/main/java/A.java"
  echo "# page" > "${FX}/docs/wikantik-pages/P.md"
  echo "readme" > "${FX}/README.md"
  echo "n" > "${FX}/notes/my notes.txt"
  printf '.test-suite-logs/\n.runs/\n' > "${FX}/.gitignore"
  git -C "$FX" init -q
  git -C "$FX" add -A
  REPORTF="${FX}/.test-suite-logs/report.txt"; STAMP="${FX}/.test-suite-logs/last-green.manifest"
}
# rt <run-tests args...>: runs the fixture's copy; sets rt_rc; OUT is the console log. Clears the call log first.
rt() {
  : > "$CALLS"
  rt_rc=0
  OUT="${FX}/out.log"
  PATH="${SHIM}:${PATH}" HOME="$HOME_FX" "${FX}/bin/run-tests.sh" "$@" > "$OUT" 2>&1 </dev/null || rt_rc=$?
}
called()     { grep -Eq -- "$1" "$CALLS"; }
in_report()  { grep -Fq -- "$1" "$REPORTF"; }
expect_called()     { if called "$2"; then pass "$1"; else fail "$1 (no call matching: $2)"; fi; }
expect_not_called() { if called "$2"; then fail "$1 (unexpected call matching: $2)"; else pass "$1"; fi; }
expect_report()     { if in_report "$2"; then pass "$1"; else fail "$1 (report lacks: $2)"; fi; }
expect_no_report()  { if in_report "$2"; then fail "$1 (report has: $2)"; else pass "$1"; fi; }
expect_rc0()        { if [ "$rt_rc" -eq 0 ]; then pass "$1"; else fail "$1 (exit ${rt_rc}; see ${OUT})"; cp "$OUT" "${WORK}/last-failed.out"; fi; }
PMD='pmd:check'; ESLINT='npx --no-install eslint'; VITEST='npx --no-install vitest'
SKIP_ESLINT='SKIP  Static: eslint — no frontend change since the last green gate'
SKIP_VITEST='SKIP  Static: vitest — no frontend change since the last green gate'
SKIP_PMD='SKIP  Static: PMD complexity ratchet — no Java or pom change since the last green gate'
# stamped_fixture: a fixture that has had one green full run, so a stamp exists.
stamped_fixture() { fresh_fixture; rt; [ -f "$STAMP" ] || { echo "setup: first run wrote no stamp (rc=${rt_rc}; see ${OUT})"; cp "$OUT" "${WORK}/setup-failed.out"; return 0; }; }
expect_all_skipped() {
  expect_not_called "$1: no PMD"    "$PMD"
  expect_not_called "$1: no eslint" "$ESLINT"
  expect_not_called "$1: no vitest" "$VITEST"
  expect_report "$1: eslint SKIP line" "$SKIP_ESLINT"
  expect_report "$1: vitest SKIP line" "$SKIP_VITEST"
  expect_report "$1: PMD SKIP line"    "$SKIP_PMD"
  expect_called "$1: npm audit still runs" 'npm audit'
}

echo "test-run-tests-scope: $REPO_DIR/bin/run-tests.sh"

echo "case 1: first run, no stamp"
fresh_fixture; rt
expect_rc0 "case 1: exit 0"
expect_called "case 1: PMD invoked"    "$PMD"
expect_called "case 1: eslint invoked" "$ESLINT"
expect_called "case 1: vitest invoked" "$VITEST"
expect_not_called "case 1: vitest without --coverage" 'vitest.*--coverage'
expect_report "case 1: label is 'Static: vitest'" 'PASS  Static: vitest (Tests  3 passed'
expect_no_report "case 1: no Scope line without a stamp" 'Scope:'
if [ -f "$STAMP" ]; then pass "case 1: stamp written"; else fail "case 1: no stamp at ${STAMP}"; fi
if [ -f "$STAMP" ] && grep -q '  README.md$' "$STAMP" && grep -q '  notes/my notes.txt$' "$STAMP"; then pass "case 1: stamp lists files in sha1sum format"; else fail "case 1: stamp lacks expected lines"; fi
if ls -A "${FX}/.test-suite-logs" | grep -q 'manifest-start'; then fail "case 1: temp stamp file left behind"; else pass "case 1: no temp stamp left behind"; fi

echo "case 2: second run, nothing changed"
rt
expect_rc0 "case 2: exit 0"
expect_all_skipped "case 2"
expect_report "case 2: Scope: 0" 'Scope: 0 path(s) changed since the last green gate'

echo "case 3: README.md only"
stamped_fixture; echo more >> "${FX}/README.md"; rt
expect_rc0 "case 3: exit 0"
expect_all_skipped "case 3"
expect_report "case 3: Scope: 1" 'Scope: 1 path(s) changed since the last green gate'

echo "case 4: a .java file"
stamped_fixture; echo "// x" >> "${FX}/wikantik-main/src/main/java/A.java"; rt
expect_rc0 "case 4: exit 0"
expect_called "case 4: PMD invoked" "$PMD"
expect_not_called "case 4: no eslint" "$ESLINT"
expect_not_called "case 4: no vitest" "$VITEST"
expect_report "case 4: eslint SKIP line" "$SKIP_ESLINT"
expect_report "case 4: vitest SKIP line" "$SKIP_VITEST"
expect_no_report "case 4: no PMD SKIP line" "$SKIP_PMD"
echo "case 4b: a pom.xml (new, untracked)"
stamped_fixture; echo "<project/>" > "${FX}/wikantik-main/pom.xml"; rt
expect_called "case 4b: PMD invoked" "$PMD"
expect_not_called "case 4b: no eslint" "$ESLINT"

echo "case 5: a frontend file"
stamped_fixture; echo "// x" >> "${FX}/wikantik-frontend/src/a.jsx"; rt
expect_rc0 "case 5: exit 0"
expect_called "case 5: eslint invoked" "$ESLINT"
expect_called "case 5: vitest invoked" "$VITEST"
expect_not_called "case 5: no PMD" "$PMD"
expect_report "case 5: PMD SKIP line" "$SKIP_PMD"

echo "case 6: a docs page"
stamped_fixture; echo "more" >> "${FX}/docs/wikantik-pages/P.md"; rt
expect_rc0 "case 6: exit 0"
expect_called "case 6: eslint invoked" "$ESLINT"
expect_called "case 6: vitest invoked" "$VITEST"
expect_not_called "case 6: no PMD" "$PMD"

echo "case 7: a new untracked frontend file / a deleted tracked frontend file"
stamped_fixture; echo "x" > "${FX}/wikantik-frontend/src/new.jsx"; rt
expect_rc0 "case 7a: exit 0"
expect_called "case 7a: eslint invoked" "$ESLINT"
expect_called "case 7a: vitest invoked" "$VITEST"
expect_report "case 7a: Scope: 1" 'Scope: 1 path(s)'
stamped_fixture; rm "${FX}/wikantik-frontend/src/a.jsx"; rt
expect_rc0 "case 7b: exit 0 (a deleted, still-indexed file is not an error)"
expect_called "case 7b: eslint invoked" "$ESLINT"
expect_called "case 7b: vitest invoked" "$VITEST"
expect_report "case 7b: Scope: 1" 'Scope: 1 path(s)'

echo "case 8: a file whose name contains a space"
stamped_fixture; echo more >> "${FX}/notes/my notes.txt"; rt
expect_rc0 "case 8a: exit 0"
expect_report "case 8a: one path, not two" 'Scope: 1 path(s)'
expect_all_skipped "case 8a"
stamped_fixture; echo "x" > "${FX}/wikantik-frontend/src/b c.jsx"; rt
expect_rc0 "case 8b: exit 0"
expect_report "case 8b: one path" 'Scope: 1 path(s)'
expect_called "case 8b: eslint invoked" "$ESLINT"

echo "case 9: --no-cache with a stamp and nothing changed"
stamped_fixture; rt --no-cache
expect_rc0 "case 9: exit 0"
expect_called "case 9: PMD invoked"    "$PMD"
expect_called "case 9: eslint invoked" "$ESLINT"
expect_called "case 9: vitest invoked" "$VITEST"
expect_no_report "case 9: no Scope line" 'Scope:'
expect_no_report "case 9: no SKIP line" 'SKIP  Static:'
expect_not_called "case 9: maven ran without the build cache" 'maven.build.cache.enabled'

echo "case 10: --all runs vitest with coverage"
# --all also starts its Docker lanes and opt-in Maven suites; they are shimmed (stub compat/blue-green scripts,
# shimmed mvn/docker), so the run completes. Its exit code is not asserted: the fixture has no full-loop/ha module
# directories, which fail the run by design. Only the static section is under test here.
stamped_fixture; rt --all
expect_called "case 10: vitest invoked WITH --coverage" 'vitest run --coverage'
expect_called "case 10: eslint invoked" "$ESLINT"
expect_called "case 10: PMD invoked" "$PMD"
expect_report "case 10: label is 'Static: vitest --coverage'" 'PASS  Static: vitest --coverage'
expect_no_report "case 10: no Scope line" 'Scope:'

echo "case 11: a failed run writes no stamp"
stamped_fixture; cp "$STAMP" "${WORK}/stamp.before"
echo "// x" >> "${FX}/wikantik-frontend/src/a.jsx"
VITEST_RC=1 rt
if [ "$rt_rc" -ne 0 ]; then pass "case 11: failing vitest fails the run"; else fail "case 11: run passed despite a failing vitest"; fi
expect_report "case 11: FAIL line" 'FAIL  Static: vitest'
if cmp -s "$STAMP" "${WORK}/stamp.before"; then pass "case 11: stamp unchanged"; else fail "case 11: stamp advanced after a failed run"; fi
rt
expect_rc0 "case 11: the next run is green"
expect_called "case 11: eslint runs again" "$ESLINT"
expect_called "case 11: vitest runs again" "$VITEST"
if cmp -s "$STAMP" "${WORK}/stamp.before"; then fail "case 11: stamp did not advance after the green run"; else pass "case 11: stamp advanced after the green run"; fi

echo "case 12: --unit does not advance the stamp"
stamped_fixture; cp "$STAMP" "${WORK}/stamp.before"
echo more >> "${FX}/README.md"; rt --unit
expect_rc0 "case 12: --unit exit 0"
if cmp -s "$STAMP" "${WORK}/stamp.before"; then pass "case 12: stamp unchanged by --unit"; else fail "case 12: --unit advanced the stamp"; fi
rt
expect_rc0 "case 12: following full run exit 0"
expect_report "case 12: the following full run still sees the change" 'Scope: 1 path(s)'

echo "case 13: the manifest is taken before Maven (a file edited mid-run is not recorded as proven)"
stamped_fixture
cat > "${SHIM}/mvn" <<'STUB'
#!/usr/bin/env bash
echo "mvn $*" >> "$SHIM_CALLS"
[ -n "${EDIT_DURING_RUN:-}" ] && echo "edited mid-run" >> "$EDIT_DURING_RUN"
echo "Tests run: 1, Failures: 0, Errors: 0, Skipped: 0"
exit 0
STUB
EDIT_DURING_RUN="${FX}/README.md" rt
expect_rc0 "case 13: exit 0"
rt
expect_report "case 13: the mid-run edit shows as changed next time" 'Scope: 1 path(s)'

echo
if [ "$fails" -ne 0 ]; then echo "test-run-tests-scope: ${fails} failure(s)"; exit 1; fi
echo "test-run-tests-scope: all passed"
