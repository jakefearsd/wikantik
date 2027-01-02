#!/usr/bin/env python3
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
"""Writes the run report of bin/run-tests.sh: RUN_DIR/gate.json and, beside it, gate.log (SA-141; the fields are on the
wiki page SimpleAgilityWorkControlSurface, "Gate run report"). bin/run-tests.sh is the only caller.

gate.json lists EVERY part of the gate on every run. It exists from the start, as a stopped run in which nothing ran, and
is rewritten after each part, so a run that is killed leaves a true report too. It states what happened and draws no
conclusion: whether a run is good enough is for its reader.
"""
import argparse
import datetime
import fcntl
import hashlib
import json
import os
import pathlib
import re
import shlex
import socket
import subprocess
import sys
import xml.etree.ElementTree as ET

PRODUCT = "wikantik-wiki"
WITH_UNIT = "runs after the unit phase, so not with --it, --module or --fullloop"
IT = "not with --unit, --fullloop or --module of another suite"
# Every part the gate has, in the order of its report, and when it does not run. A new phase needs its line here.
PARTS = {
    "unit": "not with --it, --module or --fullloop",
    "pmd": WITH_UNIT,
    "migration-contract": WITH_UNIT,
    "npm-audit": WITH_UNIT,
    "eslint": WITH_UNIT,
    "vitest": WITH_UNIT,
    "vitest-coverage": "the coverage floors are checked only with --all",
    "gate-image": "only with --all",
    "it-custom-jdbc": IT,
    "it-custom-jdbc-editor": IT,
    "it-rest": IT,
    "it-sso": IT,
    "it-dense": IT,
    "it-scim-fullloop": "only with --all, --fullloop or --module scim-fullloop",
    "it-custom-jdbc-collab": "only with --all or --collab",
    "it-custom-jdbc-editor-collab": "only with --all or --collab",
    "it-ha": "only with --all or --module ha",
    "compat": "only with --all",
    "bluegreen": "only with --all or --module bluegreen",
}
STOPPED_BEFORE = "the run was stopped before this part was done"
# Variables that change what runs, or how wide. Named with their value in `command` when the caller set them ...
SHOWN = ("UNIT_PARALLELISM", "UNIT_FORKS", "UNIT_FORK_CPUS", "VITEST_WORKERS", "IT_PARALLELISM", "OUTPUT_MODE", "GATE_NICE",
         "IT_EMBED_URL", "MAVEN_ARGS", "MAVEN_OPTS")
# ... and these only as set: a key switches a test on, and its value is nobody's business here.
ONLY_SET = ("ANTHROPIC_API_KEY",)
MOST_FILES = 500
MOST_LOG_BYTES = 1_000_000   # of one phase's log; the end of it is kept


def now():
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def git(*args):
    """git's output, or None when it refuses (no commit yet, an unknown commit)."""
    run = subprocess.run(["git", "-c", "core.quotePath=false", *args], capture_output=True, text=True)
    return run.stdout if run.returncode == 0 else None


def head():
    return (git("rev-parse", "--verify", "-q", "HEAD") or "").strip() or None


def has_changes():
    return git("status", "--porcelain") != ""


class Report:
    """gate.json, read and replaced under a lock: the two lanes of --all write at the same time."""

    def __init__(self, run_dir):
        self.path = pathlib.Path(run_dir, "gate.json")

    def __enter__(self):
        self.lock = open(self.path.with_name(".lock"), "w")
        fcntl.flock(self.lock, fcntl.LOCK_EX)
        self.data = json.loads(self.path.read_text()) if self.path.exists() else None
        return self

    def __exit__(self, kind, value, trace):
        if kind is None:
            self.data["endedAt"] = now()
            new = self.path.with_name("gate.json.new")
            new.write_text(json.dumps(self.data, indent=2, ensure_ascii=False) + "\n")
            new.replace(self.path)
        self.lock.close()

    def part(self, name, outcome, seconds=None, tests=None, failures=None, skipped=None, reason=None):
        if outcome == "not_run" and not reason:
            raise ValueError(f"{name}: a part that did not run needs a reason")
        found = [p for p in self.data["parts"] if p["name"] == name]
        if not found:
            raise ValueError(f"{name} is not in PARTS of bin/lib/gate-report.py")
        found[0].update(outcome=outcome, seconds=seconds, tests=tests, failures=failures, skipped=skipped, reason=reason)


def last_full_run(run_dir, commit):
    """The newest earlier run in which every part ran and passed, on a commit that is all of what it tested."""
    runs = []
    for path in run_dir.parent.glob("*/gate.json"):
        if path.parent == run_dir:
            continue
        try:
            run = json.loads(path.read_text())
            if run["outcome"] == "passed" and not run["dirty"] and run["commit"] \
                    and all(p["outcome"] == "passed" for p in run["parts"]) and {p["name"] for p in run["parts"]} == set(PARTS):
                runs.append((run["startedAt"], run["commit"]))
        except (OSError, ValueError, KeyError, TypeError) as e:
            print(f"gate-report: {path} passed over: {e}", file=sys.stderr)
    for _, base in sorted(runs, reverse=True):
        if commit and git("cat-file", "-e", base + "^{commit}") is not None:
            return base
    return None


def changed_since(run_dir, commit):
    base = last_full_run(run_dir, commit)
    if base is None:
        return None
    files = set((git("diff", "--name-only", "--no-renames", "-z", base) or "").split("\0"))
    files |= set((git("ls-files", "-o", "--exclude-standard", "-z") or "").split("\0"))
    files = sorted(files - {""})
    return {"commit": base, "files": files[:MOST_FILES], "truncated": len(files) > MOST_FILES}


def begin(run_dir, words):
    variables = [f"{k}={shlex.quote(os.environ[k])}" for k in SHOWN if os.environ.get(k)]
    variables += [f"{k}=(set)" for k in ONLY_SET if os.environ.get(k)]
    commit, started = head(), now()
    with Report(run_dir) as r:
        r.data = {
            "product": PRODUCT, "commit": commit, "dirty": has_changes(),
            "command": " ".join([*variables, "bin/run-tests.sh", *map(shlex.quote, words)]),
            "startedAt": started, "endedAt": started, "machine": socket.gethostname(), "outcome": "stopped",
            "parts": [{"name": n, "outcome": "not_run", "tests": None, "failures": None, "skipped": None, "seconds": None,
                       "reason": STOPPED_BEFORE} for n in PARTS],
            "changedSince": changed_since(run_dir, commit), "log": None,
        }


def text(path):
    return pathlib.Path(path).read_text(errors="replace") if path and os.path.exists(path) else ""


def unit_counts(since):
    """(tests, failures, skipped) over the unit-test reports written since then, of every module; None without any."""
    total, seen = [0, 0, 0], False
    for root, dirs, files in os.walk("."):
        dirs[:] = [d for d in dirs if d not in ("node_modules", "src", ".git", ".runs", "classes", "test-classes")]
        if not root.endswith("target/surefire-reports"):
            continue
        for name in files:
            path = os.path.join(root, name)
            if name.startswith("TEST-") and name.endswith(".xml") and os.path.getmtime(path) >= since:
                suite = next(ET.iterparse(path, events=("start",)))[1].attrib
                total[0] += int(suite["tests"])
                total[1] += int(suite["failures"]) + int(suite["errors"])
                total[2] += int(suite["skipped"])
                seen = True
    return total if seen else None


def module_counts(module, since):
    path = pathlib.Path(module, "target/failsafe-reports/failsafe-summary.xml")
    if not path.exists() or path.stat().st_mtime < since:
        return None
    n = {e.tag: int(e.text) for e in ET.parse(path).getroot() if e.tag in ("completed", "errors", "failures", "skipped")}
    return [n["completed"], n["failures"] + n["errors"], n["skipped"]]


def reactor_line(module, log):
    """(SUCCESS, FAILURE or SKIPPED, seconds) of the module in the reactor summary; (None, None) when it has no line."""
    project = ET.parse(pathlib.Path(module, "pom.xml")).getroot()
    child = lambda tag: next((e.text.strip() for e in project if e.tag.rsplit("}", 1)[-1] == tag), None)
    line = re.search(rf"^\[INFO\] {re.escape(child('name') or child('artifactId'))} \.+ (SUCCESS|FAILURE|SKIPPED)(?: \[ *([^\]]+)\])?",
                     log, re.M)
    if not line:
        return None, None
    took = re.match(r"(?:(\d+):)?(\d+):(\d+) (?:h|min)|([\d.]+) s", line[2] or "")
    if not took:
        return line[1], None
    if took[4]:
        return line[1], round(float(took[4]))
    a, b, c = int(took[1] or 0), int(took[2]), int(took[3])
    return line[1], (a * 3600 + b * 60 + c) if line[2].endswith("min") or took[1] else b * 3600 + c * 60


def counted(counts):
    return dict(zip(("tests", "failures", "skipped"), counts or (None, None, None)))


def step(r, args):
    """One Maven call. Each of args.parts is NAME, NAME=MODULE_PATH, or unit=. ; prints the count for the summary line."""
    ok, log, shown = args.rc == 0, text(args.log), []
    for spec in args.parts.split(","):
        name, _, module = spec.partition("=")
        outcome, seconds, counts, reason = "passed" if ok else "failed", args.seconds, None, args.note or None
        if name == "unit":
            counts = unit_counts(args.since)
            restored = len(re.findall("Found cached build, restoring", log))
            if restored:
                reason = f"{restored} unchanged modules were restored from the build cache; their tests did not run"
        elif module:
            counts = module_counts(module, args.since)
            line, took = reactor_line(module, log)
            seconds = took if took is not None else seconds
            if line:
                outcome = {"SUCCESS": "passed", "FAILURE": "failed", "SKIPPED": "not_run"}[line]
            if outcome == "not_run":
                reason = "Maven skipped it after another module had failed"
            elif outcome == "failed" and not line and args.parts.count("=") > 1:
                reason = "the Maven call failed, and its log does not say how this module ended"
        if outcome == "passed" and module and not counts:
            outcome, reason = "not_run", "no test ran: restored from the build cache, as nothing it reads had changed"
        r.part(name, outcome, seconds=None if outcome == "not_run" else seconds, reason=reason, **counted(counts))
        shown.append((name.removeprefix("it-"), counts))
    if len(shown) > 1:
        print("Tests run: " + ", ".join(f"{n} {c[0]}" if c else f"{n} none" for n, c in shown))
    elif shown[0][1]:
        t, f, s = shown[0][1]
        print(f"Tests run: {t}, Failures: {f}, Skipped: {s}")


def vitest(r, args):
    """vitest and the coverage floors are one command and two parts."""
    log = re.sub(r"\x1b\[[0-9;]*m", "", text(args.log))
    line = (re.findall(r"^ *Tests +(.+)$", log, re.M) or [""])[-1]
    n = {word: int(count) for count, word in re.findall(r"(\d+) (passed|failed|skipped|todo)", line)}
    counts = [sum(n.values()), n.get("failed", 0), n.get("skipped", 0) + n.get("todo", 0)] if n else None
    floor = args.coverage and "ERROR: Coverage" in log
    only_floor = args.rc != 0 and floor and not n.get("failed") and not re.search(r"^ *Test Files .*failed", log, re.M)
    passed = args.rc == 0 or only_floor
    r.part("vitest", "passed" if passed else "failed", seconds=args.seconds, **counted(counts))
    if not args.coverage:
        r.part("vitest-coverage", "not_run", reason=PARTS["vitest-coverage"])
    elif passed:
        r.part("vitest-coverage", "failed" if floor else "passed", seconds=args.seconds)
    else:
        r.part("vitest-coverage", "not_run", reason="vitest failed, so the coverage was not worked out")


def audit(r, args):
    """npm audit: findings fail the part under --all only; a run that passed holds no failed part."""
    found = re.search(r"^\d+ .*vulnerabilit(?:y|ies).*$", text(args.log), re.M)
    if args.rc == 0:
        r.part("npm-audit", "passed", seconds=args.seconds, reason=found[0] if found else None)
    elif args.strict:
        r.part("npm-audit", "failed", seconds=args.seconds, reason=found[0] if found else "npm audit gave no result")
    elif found:
        r.part("npm-audit", "passed", seconds=args.seconds, reason=f"{found[0]}; warn only outside --all")
    else:
        r.part("npm-audit", "not_run", reason="npm audit gave no result, which only warns outside --all")


def write_log(run_dir, log_dir, report):
    """gate.log: the summary, then what each phase of this run wrote itself, the end of it when it is long."""
    with open(run_dir / "gate.log", "wb") as out:
        out.write(text(report).encode())
        for path in sorted(pathlib.Path(log_dir).glob("*.log"), key=lambda p: p.stat().st_mtime):
            if path.stat().st_mtime < pathlib.Path(run_dir, ".begun").stat().st_mtime:
                continue   # a log of an earlier run
            whole = path.read_bytes()
            cut = f" (its last {MOST_LOG_BYTES} of {len(whole)} bytes)" if len(whole) > MOST_LOG_BYTES else ""
            out.write(f"\n===== {path.name}{cut} =====\n".encode() + whole[-MOST_LOG_BYTES:])
    whole = (run_dir / "gate.log").read_bytes()
    return {"sha256": hashlib.sha256(whole).hexdigest(), "bytes": len(whole)}


def finish(run_dir, r, args):
    r.data["outcome"] = args.outcome
    for p in r.data["parts"]:
        if p["reason"] == STOPPED_BEFORE and args.outcome != "stopped":
            p["reason"] = PARTS[p["name"]]
        elif p["reason"] == STOPPED_BEFORE and args.reason:
            p["reason"] = args.reason
    # What was tested is the commit only if nothing moved meanwhile
    r.data["dirty"] = r.data["dirty"] or has_changes() or head() != r.data["commit"]
    r.data["log"] = write_log(run_dir, args.log_dir, args.report)


def main():
    if sys.argv[2:3] == ["begin"]:   # what follows is the gate's own command line, options and all
        begin(pathlib.Path(sys.argv[1]), sys.argv[3:])
        pathlib.Path(sys.argv[1], ".begun").touch()
        return
    top = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    top.add_argument("run_dir", type=pathlib.Path)
    does = top.add_subparsers(dest="does", required=True)
    p = does.add_parser("part"); p.add_argument("name"); p.add_argument("outcome", choices=("passed", "failed", "not_run"))
    p.add_argument("--seconds", type=int); p.add_argument("--reason")
    p = does.add_parser("step"); p.add_argument("parts"); p.add_argument("--log"); p.add_argument("--note")
    p.add_argument("--since", type=int, required=True); p.add_argument("--rc", type=int, required=True); p.add_argument("--seconds", type=int)
    p = does.add_parser("vitest"); p.add_argument("--log"); p.add_argument("--rc", type=int, required=True)
    p.add_argument("--seconds", type=int); p.add_argument("--coverage", action="store_true")
    p = does.add_parser("audit"); p.add_argument("--log"); p.add_argument("--rc", type=int, required=True)
    p.add_argument("--seconds", type=int); p.add_argument("--strict", action="store_true")
    p = does.add_parser("finish"); p.add_argument("outcome", choices=("passed", "failed", "stopped")); p.add_argument("--reason")
    p.add_argument("--log-dir", required=True); p.add_argument("--report")
    args = top.parse_args()
    with Report(args.run_dir) as r:
        if args.does == "part":
            for name in args.name.split(","):
                r.part(name, args.outcome, seconds=args.seconds, reason=args.reason)
        elif args.does == "step":
            step(r, args)
        elif args.does == "vitest":
            vitest(r, args)
        elif args.does == "audit":
            audit(r, args)
        else:
            finish(args.run_dir, r, args)


if __name__ == "__main__":
    main()
