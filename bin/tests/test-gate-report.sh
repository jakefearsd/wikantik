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
# Tests for the run report of bin/run-tests.sh (SA-141): every run writes .runs/<name>/gate.json and gate.log, with every
# part the gate has, run or not. Like test-run-tests-scope.sh, each run happens in a THROWAWAY git repo holding a copy of
# the script, with mvn, npx, npm, docker, curl and pgrep shimmed: no build, container or network.
set -euo pipefail
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
export IT_EMBED_URL=
unset GATE_RUNS_DIR MAVEN_ARGS UNIT_FORKS || true
fails=0
pass() { echo "  ok: $1"; }
fail() { echo "  FAIL: $1"; fails=$((fails+1)); }
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
SHIM="${WORK}/shim"; mkdir -p "$SHIM"
printf '#!/usr/bin/env bash\nexit 1\n' > "${SHIM}/pgrep"
printf '#!/usr/bin/env bash\nexit 0\n' > "${SHIM}/docker"
printf '#!/usr/bin/env bash\nprintf "%%s" "{\\"models\\":[{\\"name\\":\\"qwen3-embedding:0.6b\\"}]}"\n' > "${SHIM}/curl"
printf '#!/usr/bin/env bash\necho "${AUDIT_LINE:-found 0 vulnerabilities}"; exit "${AUDIT_RC:-0}"\n' > "${SHIM}/npm"
cat > "${SHIM}/npx" <<'STUB'
#!/usr/bin/env bash
case "$*" in
  *vitest*) echo "      Tests  ${VITEST_LINE:-7 passed | 1 skipped (8)}"; [ -n "${COVERAGE_LOW:-}" ] && echo "ERROR: Coverage for lines (1%) does not meet global threshold"; exit "${VITEST_RC:-0}" ;;
esac
exit 0
STUB
# The mvn shim does what the real one leaves behind: test reports under target/, and the reactor summary in its output.
# FAIL_MODULE names a module that fails; RESTORED one that comes from the build cache (success, no report);
# KILL_IN sends TERM to run-tests.sh (the shim's parent) when that module is built.
cat > "${SHIM}/mvn" <<'STUB'
#!/usr/bin/env python3
import os, pathlib, signal, sys
args = sys.argv[1:]
counts = {"custom-jdbc": 108, "custom-jdbc-editor": 65, "rest": 474, "sso": 17, "dense": 3, "scim-fullloop": 1, "ha": 22}
failing, restored, rc = os.environ.get("FAIL_MODULE"), os.environ.get("RESTORED"), 0
if "pmd:check" in args:
    sys.exit(0)
if "-pl" not in args:
    if os.environ.get("KILL_IN") == "unit":
        os.kill(os.getppid(), getattr(signal, os.environ["KILL_WITH"])); sys.exit(143)
    for mod, n, skipped in (("wikantik-util", 4, 0), ("wikantik-main", 30, 2)):
        d = pathlib.Path(mod, "target/surefire-reports"); d.mkdir(parents=True, exist_ok=True)
        bad = 1 if failing == "unit" and mod == "wikantik-main" else 0
        (d / "TEST-a.xml").write_text(f'<testsuite name="a" tests="{n}" errors="0" skipped="{skipped}" failures="{bad}"/>')
    print("[INFO] Tests run: 30, Failures: 0, Errors: 0, Skipped: 2")
    sys.exit(1 if failing == "unit" else 0)
print("[INFO] Reactor Summary for x:")
lines = []
for path in args[args.index("-pl") + 1].split(","):
    name = path.rsplit("wikantik-it-test-", 1)[1]
    if os.environ.get("KILL_IN") == name:
        os.kill(os.getppid(), signal.SIGTERM); sys.exit(143)
    bad = failing == name
    if restored != name:
        d = pathlib.Path(path, "target/failsafe-reports"); d.mkdir(parents=True, exist_ok=True)
        (d / "failsafe-summary.xml").write_text(f"<failsafe-summary><completed>{counts[name]}</completed><errors>0</errors>"
            f"<failures>{int(bad)}</failures><skipped>0</skipped></failsafe-summary>")
        print(f"[INFO] Tests run: {counts[name]}, Failures: {int(bad)}, Errors: 0, Skipped: 0")
    shown = "Wikantik IT :: dense retrieval" if name == "dense" else f"wikantik-it-test-{name}"
    print(f"[INFO] {shown} {'.' * 20} {'FAILURE' if bad else 'SUCCESS'} [01:12 min]")
    rc = rc or int(bad)
sys.exit(rc)
STUB
chmod +x "${SHIM}"/*
HOME_FX="${WORK}/home"; WAR_DIR="${HOME_FX}/.m2/repository/com/wikantik/wikantik-war/1"; mkdir -p "$WAR_DIR"
war() { # war JAR...: the packaged WAR holds these module jars
  python3 -I - "${WAR_DIR}/w.war" "$@" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w") as z:
    for jar in sys.argv[2:]: z.writestr(f"WEB-INF/lib/{jar}-1.jar", "x")
PY
}
war wikantik-util wikantik-main

FX=""; rc=0
fixture() {
  FX="$(mktemp -d "${WORK}/fx.XXXXXX")"
  mkdir -p "${FX}"/{bin/lib,bin/tests,bin/e2e,docker,wikantik-frontend,wikantik-war/target}
  cp "${REPO_DIR}/bin/run-tests.sh" "${FX}/bin/"; cp "${REPO_DIR}"/bin/lib/{embeddings.sh,gate-report.py} "${FX}/bin/lib/"
  local f m
  for f in bin/tests/test-migration-contract.sh bin/compat-check.sh bin/e2e/bluegreen-e2e.sh docker/unpack-war.sh; do
    printf '#!/usr/bin/env bash\n[ "$1" ] && mkdir -p "$2"\nexit 0\n' > "${FX}/$f"; chmod +x "${FX}/$f"
  done
  for m in custom-jdbc custom-jdbc-editor rest sso dense scim-fullloop ha; do
    mkdir -p "${FX}/wikantik-it-tests/wikantik-it-test-$m"
    printf '<project xmlns="http://maven.apache.org/POM/4.0.0"><artifactId>wikantik-it-test-%s</artifactId>%s</project>\n' "$m" \
      "$([ "$m" = dense ] && echo '<name>Wikantik IT :: dense retrieval</name>')" > "${FX}/wikantik-it-tests/wikantik-it-test-$m/pom.xml"
  done
  printf '.test-suite-logs/\n.runs/\ntarget/\n' > "${FX}/.gitignore"; : > "${FX}/wikantik-war/target/Wikantik.war"; echo a > "${FX}/a.txt"
  git -C "$FX" init -q; commit first
}
commit() { git -C "$FX" add -A; git -C "$FX" -c user.name=t -c user.email=t@example.com commit -q -m "$1"; }
rt() { # rt ARGS...: one run of the fixture's gate; the newest run folder is $RUN
  rc=0; (cd "$FX" && PATH="${SHIM}:${PATH}" HOME="$HOME_FX" bin/run-tests.sh "$@") > "${WORK}/out.log" 2>&1 </dev/null || rc=$?
  RUN="$(ls -1dt "${FX}"/.runs/*/ 2>/dev/null | head -1 || true)"
}
# expect LABEL EXPR: EXPR is Python over g (gate.json) and p (its parts by name)
expect() {
  local why
  if why="$(python3 -I - "${RUN:-/nonexistent/}gate.json" "$2" 2>&1 <<'PY'
import json, sys
g = json.load(open(sys.argv[1])); p = {x["name"]: x for x in g["parts"]}
v = eval(sys.argv[2])
if not v: sys.exit(f"{ {k: w for k, w in g.items() if k != 'parts'} }\n" + "\n".join(map(str, g["parts"])))
PY
)"; then pass "$1"; else fail "$1: $2
$(tail -24 <<< "$why")"; fi
}
ALL='unit pmd migration-contract npm-audit eslint vitest vitest-coverage gate-image it-custom-jdbc it-custom-jdbc-editor it-rest it-sso it-dense it-scim-fullloop it-custom-jdbc-collab it-custom-jdbc-editor-collab it-ha compat bluegreen'
every="[x['name'] for x in g['parts']] == '${ALL}'.split()"
reasons="all(x.get('reason') for x in g['parts'] if x['outcome'] == 'not_run')"

echo "a full run"
fixture; UNIT_FORKS=2 rt --all
if [ "$rc" = 0 ]; then pass "exits 0"; else fail "exit $rc: $(tail -5 "${WORK}/out.log")"; fi
expect "every part, in order, all passed" "$every and all(x['outcome'] == 'passed' for x in g['parts'])"
expect "exactly the contract's fields" "set(g) == {'product','commit','dirty','command','startedAt','endedAt','machine','outcome','parts','changedSince','log'}"
expect "each part's fields" "all(set(x) == {'name','outcome','tests','failures','skipped','seconds','reason'} for x in g['parts'])"
expect "product, head, clean, passed" "g['product'] == 'wikantik-wiki' and g['commit'] == '$(git -C "$FX" rev-parse HEAD)' and g['dirty'] is False and g['outcome'] == 'passed' and g['machine']"
expect "the command with the variable that changes it" "g['command'] == 'UNIT_FORKS=2 bin/run-tests.sh --all'"
expect "UTC times" "g['startedAt'].endswith('Z') and g['startedAt'] <= g['endedAt']"
expect "each parallel module has its own count" "[p['it-' + m]['tests'] for m in ('custom-jdbc','custom-jdbc-editor','rest','sso','dense')] == [108, 65, 474, 17, 3]"
expect "the collab pass keeps its own counts" "[p[m]['tests'] for m in ('it-custom-jdbc-collab','it-custom-jdbc-editor-collab')] == [108, 65]"
expect "a module's own time" "p['it-rest']['seconds'] == 72"
expect "the unit phase counts every module" "(p['unit']['tests'], p['unit']['failures'], p['unit']['skipped']) == (34, 0, 2)"
expect "vitest's counts" "(p['vitest']['tests'], p['vitest']['skipped']) == (8, 1)"
expect "no earlier full run to compare with" "g['changedSince'] is None"
expect "the log's hash and size" "(lambda b: g['log'] == {'sha256': __import__('hashlib').sha256(b).hexdigest(), 'bytes': len(b)})(open('${RUN}gate.log','rb').read())"
if grep -q 'custom-jdbc 108, custom-jdbc-editor 65, rest 474, sso 17, dense 3' "${RUN}gate.log"; then pass "the summary line shows every module's count"; else fail "summary line: $(grep 'IT (par' "${RUN}gate.log" || true)"; fi
if grep -q 'Reactor Summary' "${RUN}gate.log"; then pass "the log holds the phases' own output"; else fail "gate.log lacks the phases' output"; fi
if [ ! -s "${RUN}gate.json" ] || grep -qiw green "${RUN}gate.json"; then fail "gate.json says green"; else pass "gate.json never says green"; fi
[ -z "$(git -C "$FX" status --porcelain)" ] && pass "the run leaves the tree clean" || fail "the run left: $(git -C "$FX" status --porcelain)"

echo "the next run, with a change"
first="$(git -C "$FX" rev-parse HEAD)"; echo b > "${FX}/b.txt"; commit second; echo c >> "${FX}/a.txt"; sleep 1; rt --unit
expect "changed files against the last full run" "g['changedSince'] == {'commit': '$first', 'files': ['a.txt', 'b.txt'], 'truncated': False}"
expect "uncommitted changes make it dirty" "g['dirty'] is True"
expect "--unit: every part is listed, each missing one with a reason" "$every and $reasons and p['unit']['outcome'] == 'passed' and p['it-rest']['outcome'] == p['compat']['outcome'] == p['vitest-coverage']['outcome'] == 'not_run'"
git -C "$FX" checkout -q a.txt; echo u > "${FX}/new.txt"; sleep 1; rt --unit
expect "an untracked file makes it dirty and is listed" "g['dirty'] is True and 'new.txt' in g['changedSince']['files']"; rm "${FX}/new.txt"

echo "failures"
fixture; FAIL_MODULE=rest rt --parallel 3
expect "only the failed module fails" "g['outcome'] == 'failed' and p['it-rest']['outcome'] == 'failed' and p['it-rest']['failures'] == 1 and p['it-sso']['outcome'] == p['it-dense']['outcome'] == 'passed'"
sleep 1; FAIL_MODULE=unit rt --all
expect "after a failed unit phase nothing else ran, and it says why" "$every and p['unit']['outcome'] == 'failed' and p['unit']['failures'] == 1 and all(x['outcome'] == 'not_run' and 'unit' in x['reason'] for x in g['parts'][1:])"
sleep 1; VITEST_RC=1 VITEST_LINE='1 failed | 7 passed (8)' rt --all
expect "failed vitest: its count, and coverage not run" "p['vitest']['outcome'] == 'failed' and p['vitest']['failures'] == 1 and p['vitest-coverage']['outcome'] == 'not_run' and $reasons"
sleep 1; VITEST_RC=1 COVERAGE_LOW=1 rt --all
expect "only the coverage floor failed" "p['vitest']['outcome'] == 'passed' and p['vitest-coverage']['outcome'] == 'failed' and g['outcome'] == 'failed'"
sleep 1; AUDIT_RC=1 AUDIT_LINE='3 vulnerabilities (1 moderate, 2 high)' rt --unit
expect "advisories that only warn: passed, and the reason counts them" "p['npm-audit']['outcome'] == 'passed' and p['npm-audit']['reason'] == '3 vulnerabilities (1 moderate, 2 high); warn only outside --all' and g['outcome'] == 'passed'"
sleep 1; AUDIT_RC=1 AUDIT_LINE='npm error audit endpoint returned an error' rt --unit
expect "an audit without an answer checked nothing" "p['npm-audit']['outcome'] == 'not_run' and $reasons and g['outcome'] == 'passed'"
sleep 1; AUDIT_RC=1 AUDIT_LINE='1 high severity vulnerability' rt --all
expect "advisories fail the part and the run under --all" "p['npm-audit']['outcome'] == g['outcome'] == 'failed' and p['npm-audit']['reason'] == '1 high severity vulnerability'"

echo "what did not run is not called passed"
sleep 1; RESTORED=sso rt --parallel 3
expect "a module restored from the build cache" "p['it-sso']['outcome'] == 'not_run' and 'cache' in p['it-sso']['reason'] and p['it-rest']['outcome'] == 'passed'"
sleep 1; rt --module rest
expect "--module: one part ran" "$every and $reasons and [x['name'] for x in g['parts'] if x['outcome'] != 'not_run'] == ['it-rest']"
sleep 1; rt --module bluegreen
expect "--module bluegreen" "[x['name'] for x in g['parts'] if x['outcome'] != 'not_run'] == ['bluegreen']"
sleep 1; rt --it --collab
expect "--collab is the collab parts, not the ordinary ones" "p['it-custom-jdbc-collab']['tests'] == 108 and p['it-custom-jdbc']['outcome'] == 'not_run' and p['it-rest']['outcome'] == 'passed' and 'collab' in p['it-rest']['reason']"
war wikantik-util; sleep 1; rt
expect "a WAR without a module jar: no IT ran, and the run failed" "g['outcome'] == 'failed' and p['it-rest']['outcome'] == 'not_run' and 'WAR' in p['it-rest']['reason']"
[ "$rc" = 1 ] && pass "and it exits 1" || fail "a run that skipped its IT phase exits $rc"
war wikantik-util wikantik-main

echo "a stopped run"
fixture; KILL_IN=sso rt --it
expect "stopped; what ran stays, the rest did not run" "$every and $reasons and g['outcome'] == 'stopped' and p['it-rest']['outcome'] == 'passed' and p['it-sso']['outcome'] == p['it-dense']['outcome'] == 'not_run'"
for s in SIGTERM SIGKILL; do
  sleep 1; KILL_IN=unit KILL_WITH=$s rt --all
  expect "$s in the unit phase: stopped, nothing ran" "$every and $reasons and g['outcome'] == 'stopped' and all(x['outcome'] == 'not_run' for x in g['parts'])"
done
mkdir -p "${FX}/.test-suite-logs"; exec 8>"${FX}/.test-suite-logs/.run.lock"; flock -n 8; sleep 1; rt --all; exec 8>&-
[ "$rc" = 3 ] && pass "a second run on the checkout exits 3" || fail "exit $rc with the lock held"
expect "and is recorded as stopped" "$every and g['outcome'] == 'stopped' and all(x['outcome'] == 'not_run' for x in g['parts'])"
before="$(ls "${FX}/.runs" 2>/dev/null | wc -l || true)"; rt --help; rt --nonsense
[ "$(ls "${FX}/.runs" 2>/dev/null | wc -l || true)" = "$before" ] && pass "--help and a bad argument are no runs" || fail "--help or a bad argument wrote a run"

echo "another folder"
GATE_RUNS_DIR="${WORK}/kept" rt --unit
[ -s "$(ls -d "${WORK}"/kept/*/ 2>/dev/null | head -1 || true)gate.json" ] && pass "GATE_RUNS_DIR is used" || fail "GATE_RUNS_DIR is ignored"

echo
if [ "$fails" -ne 0 ]; then echo "test-gate-report: ${fails} failure(s)"; exit 1; fi
echo "test-gate-report: all passed"
