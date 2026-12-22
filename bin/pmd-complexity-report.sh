#!/usr/bin/env bash
#
# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements. Licensed under the Apache License,
# Version 2.0 (the "License"); you may not use this file except in
# compliance with the License. You may obtain a copy of the License at
# http://www.apache.org/licenses/LICENSE-2.0
#
# Fresh, UNSUPPRESSED PMD complexity report.
#
# The CI ratchet (`mvn pmd:check -Pcomplexity-gate`) hides every violation listed in
# build-support/pmd-complexity-baseline.properties, so its report shows only NEW debt.
# This script runs the same ruleset with an empty baseline and prints every finding,
# worst first, plus the baseline entries that no longer trip (safe to delete: entries
# only ever come out).
#
# Usage:
#   bin/pmd-complexity-report.sh                 # whole default reactor (needs `mvn install -DskipTests` once)
#   bin/pmd-complexity-report.sh wikantik-scim   # one or more modules (-pl list)
#
# Output (stdout): one `<rule> <file>:<line> <message>` line per finding, grouped by rule and worst
# score first, then `N violations`; with no module arguments, also the stale baseline entries.
# Reads each module's target/pmd.xml; modules without one are skipped silently. Changes no tracked
# file (the empty baseline is a temp file, removed on exit). Exit status: Maven's, else Python's.
#
set -euo pipefail
cd "$(dirname "$0")/.."

empty="$(mktemp)"
trap 'rm -f "$empty"' EXIT

pl=()
if [[ $# -gt 0 ]]; then
  pl=(-pl "$(IFS=,; echo "$*")")
fi

mvn -q -B pmd:pmd -Pcomplexity-gate "${pl[@]}" -Dpmd.complexity.baseline="$empty" >/dev/null

python3 - "$@" <<'EOF'
import glob, re, sys
import xml.etree.ElementTree as ET

ns = {'p': 'http://pmd.sourceforge.net/report/2.0.0'}
mods = sys.argv[1:] or [p.split('/')[0] for p in glob.glob('*/target/pmd.xml')]
rows, flagged = [], {}
for mod in mods:
    try:
        root = ET.parse(f'{mod}/target/pmd.xml').getroot()
    except FileNotFoundError:
        continue
    for fe in root.findall('p:file', ns):
        path = fe.get('name').split('/java/')[-1]
        for v in fe.findall('p:violation', ns):
            cls = f"{v.get('package')}.{v.get('class')}" if v.get('class') else path
            flagged.setdefault(cls, set()).add(v.get('rule'))
            m = re.search(r'of ([\d,]+)', v.text or '')
            score = int(m.group(1).replace(',', '')) if m else 0
            rows.append((v.get('rule'), score, path, int(v.get('beginline')), ' '.join(v.text.split())))

rows.sort(key=lambda r: (r[0], -r[1]))
for rule, score, path, line, text in rows:
    print(f'{rule:22} {path}:{line}  {text[:140]}')
print(f'\n{len(rows)} violations')

stale = []
for line in open('build-support/pmd-complexity-baseline.properties'):
    line = line.strip()
    if not line or line.startswith('#'):
        continue
    cls, rules = line.split('=', 1)
    gone = {r.strip() for r in rules.split(',')} - flagged.get(cls, set())
    if gone:
        stale.append(f'  {cls}: {",".join(sorted(gone))}')
if stale and not sys.argv[1:]:
    print('\nBaseline rules no longer tripped (delete them; modules outside the default reactor are not scanned):')
    print('\n'.join(stale))
EOF
