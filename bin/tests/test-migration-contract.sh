#!/usr/bin/env bash
# Tests for bin/db/contract-check.sh ("expand, then contract"). Offline: builds
# a scratch git repository (tags v2.8.13 and v2.9.0, project 2.9.1-SNAPSHOT)
# and feeds it fixture migrations. Starts no container, reaches no database. The last case runs the check on the
# real bin/db/migrations, and one reads bin/run-tests.sh to see that the gate runs this suite.
# Usage: bin/tests/test-migration-contract.sh   Output: one `ok:` line per case; the first failure exits 1.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CHECK="${REPO_ROOT}/bin/db/contract-check.sh"

SCRATCH="$(mktemp -d)"
trap 'rm -rf "${SCRATCH}"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

[[ -x "${CHECK}" ]] || fail "missing or not executable: ${CHECK}"

# ---- scratch repository -----------------------------------------------------
R="${SCRATCH}/repo"
MIG="${R}/bin/db/migrations"
mkdir -p "${MIG}"
git -C "${R}" init -q
git -C "${R}" config user.name "Contract Test"
git -C "${R}" config user.email "contract-test@example.invalid"
git -C "${R}" config commit.gpgsign false
git -C "${R}" config tag.gpgsign false
cat > "${R}/pom.xml" <<'POM'
<project>
  <modelVersion>4.0.0</modelVersion>
  <parent><groupId>g</groupId><artifactId>p</artifactId><version>39</version></parent>
  <artifactId>wikantik-builder</artifactId>
  <version>2.9.1-SNAPSHOT</version>
</project>
POM
echo "CREATE TABLE IF NOT EXISTS old_table (id int);" > "${MIG}/V001__old.sql"
git -C "${R}" add -A
git -C "${R}" commit -q -m one
git -C "${R}" tag v2.8.13
git -C "${R}" commit -q --allow-empty -m two
git -C "${R}" tag v2.9.0

# verify_case NAME CONTENT -> sets RC and OUT (file V100__t.sql, removed after)
verify_case() {
    printf '%s\n' "$2" > "${MIG}/V100__t.sql"
    set +e; OUT="$("${CHECK}" verify "${MIG}" 2>&1)"; RC=$?; set -e
    rm -f "${MIG}/V100__t.sql"
}
expect_fail() { # name content needle...
    local name="$1" content="$2"; shift 2
    verify_case "${name}" "${content}"
    [[ ${RC} -eq 1 ]] || fail "${name}: expected exit 1, got ${RC}: ${OUT}"
    local n; for n in "$@"; do [[ "${OUT}" == *"${n}"* ]] || fail "${name}: output lacks '${n}': ${OUT}"; done
    ok "${name} fails"
}
expect_pass() {
    verify_case "$1" "$2"
    [[ ${RC} -eq 0 ]] || fail "$1: expected exit 0, got ${RC}: ${OUT}"
    ok "$1 passes"
}

# ---- the eight kinds --------------------------------------------------------
declare -A SQL=(
  [DROP_TABLE]="DROP TABLE old_table;"
  [DROP_COLUMN]="ALTER TABLE old_table DROP COLUMN x;"
  [RENAME]="ALTER TABLE old_table RENAME COLUMN a TO b;"
  [TYPE_CHANGE]="ALTER TABLE old_table ALTER COLUMN a TYPE bigint;"
  [SET_NOT_NULL]="ALTER TABLE old_table ALTER COLUMN a SET NOT NULL;"
  [NOT_NULL_NO_DEFAULT]="ALTER TABLE old_table ADD COLUMN a int NOT NULL;"
  [CONSTRAINT]="ALTER TABLE old_table ADD CONSTRAINT c CHECK (a > 0);"
  [UNIQUE_INDEX]="CREATE UNIQUE INDEX u ON old_table (a);"
)
for kind in "${!SQL[@]}"; do
    expect_fail "${kind} without header" "${SQL[$kind]}" "V100__t.sql" "${kind}"
    expect_pass "${kind} with header" "-- contract-since: 2.9.0
${SQL[$kind]}"
done

# ---- header validity --------------------------------------------------------
expect_fail "untagged since" "-- contract-since: 2.9.1
DROP TABLE old_table;" "is not a released version"
expect_fail "future since" "-- contract-since: 2.10.0
DROP TABLE old_table;" "is not a released version"
expect_fail "malformed since" "-- contract-since: soon
DROP TABLE old_table;" "malformed"
expect_pass "header on a non-contracting migration" "-- contract-since: 2.9.0
CREATE INDEX i ON old_table (a);"

# V099 is before the rule
printf 'DROP TABLE old_table;\n' > "${MIG}/V099__old_drop.sql"
set +e; OUT="$("${CHECK}" verify "${MIG}" 2>&1)"; RC=$?; set -e
rm -f "${MIG}/V099__old_drop.sql"
[[ ${RC} -eq 0 ]] || fail "V099 drop should pass: ${OUT}"
ok "V099 DROP TABLE without header passes"

# ---- not contracting --------------------------------------------------------
expect_pass "CREATE TABLE with inline constraints" "CREATE TABLE IF NOT EXISTS nt (
  id bigint PRIMARY KEY, a int NOT NULL, b text UNIQUE, c int CHECK (c > 0), d int REFERENCES old_table(id));"
expect_pass "ADD COLUMN NOT NULL DEFAULT" "ALTER TABLE old_table ADD COLUMN IF NOT EXISTS z int NOT NULL DEFAULT 0;"
expect_pass "DROP NOT NULL" "ALTER TABLE old_table ALTER COLUMN a DROP NOT NULL;"
expect_pass "plain CREATE INDEX" "CREATE INDEX IF NOT EXISTS i ON old_table (a);"
expect_pass "DROP DEFAULT and DROP CONSTRAINT" "ALTER TABLE old_table ALTER COLUMN a DROP DEFAULT, DROP CONSTRAINT IF EXISTS c;"
expect_pass "ADD COLUMN with inline REFERENCES and no default" "ALTER TABLE old_table ADD COLUMN IF NOT EXISTS r int REFERENCES old_table(id);"
expect_pass "DROP TABLE in a -- comment" "-- DROP TABLE old_table;
SELECT 1;"
expect_pass "DROP TABLE in a block comment" "/* DROP TABLE old_table; /* nested */ still */ SELECT 1;"
expect_pass "DROP TABLE in a string" "INSERT INTO old_table VALUES ('DROP TABLE old_table; it''s');"
expect_pass "constraint on a table created in the same file" "CREATE TABLE IF NOT EXISTS fresh (id int);
ALTER TABLE fresh ADD CONSTRAINT c CHECK (id > 0);
CREATE UNIQUE INDEX IF NOT EXISTS fu ON fresh (id);"

# ---- contracting ------------------------------------------------------------
expect_fail "drop newline table, lower case" "drop
   table
old_table;" "DROP_TABLE"
expect_fail "DROP inside a DO block" "DO \$\$ BEGIN IF true THEN DROP TABLE old_table; END IF; END \$\$;" "DROP_TABLE"
expect_fail "multi-action ALTER" "ALTER TABLE old_table ADD COLUMN k int, DROP COLUMN j;" "DROP_COLUMN"
expect_fail "ADD COLUMN UNIQUE with default" "ALTER TABLE old_table ADD COLUMN k int DEFAULT 1 UNIQUE;" "CONSTRAINT"
expect_fail "constraint on an old table from a later file" "ALTER TABLE old_table ADD UNIQUE (a);" "CONSTRAINT"

# a table created by an untagged migration is new for a constraint in another
printf 'CREATE TABLE IF NOT EXISTS brand_new (id int);\n' > "${MIG}/V100__a.sql"
printf 'ALTER TABLE brand_new ADD FOREIGN KEY (id) REFERENCES old_table(id);\n' > "${MIG}/V101__b.sql"
set +e; OUT="$("${CHECK}" verify "${MIG}" 2>&1)"; RC=$?; set -e
rm -f "${MIG}/V100__a.sql" "${MIG}/V101__b.sql"
[[ ${RC} -eq 0 ]] || fail "constraint on an untagged table should pass: ${OUT}"
ok "constraint on a table created after the latest tag passes"

# ---- classify and since -----------------------------------------------------
printf 'DROP TABLE a;\nALTER TABLE b DROP COLUMN c;\n' > "${SCRATCH}/c.sql"
OUT="$("${CHECK}" classify "${SCRATCH}/c.sql")"
[[ "$(printf '%s\n' "${OUT}" | cut -f1 | paste -sd,)" == "DROP_TABLE,DROP_COLUMN" ]] || fail "classify output: ${OUT}"
printf '%s\n' "${OUT}" | head -n1 | grep -q $'^DROP_TABLE\tDROP TABLE a' || fail "classify line shape: ${OUT}"
printf 'SELECT 1;\n' > "${SCRATCH}/n.sql"
[[ -z "$("${CHECK}" classify "${SCRATCH}/n.sql")" ]] || fail "classify prints for a clean file"
"${CHECK}" classify "${SCRATCH}/n.sql" >/dev/null || fail "classify exits non-zero on a clean file"
ok "classify prints KIND<TAB>statement and exits 0"
printf -- '-- contract-since:  2.9.0 \nSELECT 1;\n' > "${SCRATCH}/s.sql"
[[ "$("${CHECK}" since "${SCRATCH}/s.sql")" == "2.9.0" ]] || fail "since value"
[[ -z "$("${CHECK}" since "${SCRATCH}/n.sql")" ]] || fail "since prints for no header"
ok "since prints the header version or nothing"

# ---- against ----------------------------------------------------------------
AG="${SCRATCH}/ag"; mkdir -p "${AG}"
printf -- '-- contract-since: 2.9.0\nDROP TABLE x;\n' > "${AG}/V100__drop.sql"
printf -- '-- contract-since: 2.10.0\nDROP TABLE y;\n' > "${AG}/V101__later.sql"
printf 'SELECT 1;\n' > "${AG}/V102__plain.sql"
printf 'V102__plain\nV999__missing\n' > "${AG}/only-plain"
printf 'V100__drop\n' > "${AG}/only-drop"
printf 'V101__later\n' > "${AG}/only-later"
set +e
OUT="$("${CHECK}" against 2.8.13 "${AG}" "${AG}/only-drop" 2>&1)"; RC=$?
set -e
[[ ${RC} -eq 1 && "${OUT}" == *"deploy 2.9.0 first"* ]] || fail "against 2.8.13: rc=${RC} ${OUT}"
"${CHECK}" against 2.9.0 "${AG}" "${AG}/only-drop" || fail "against 2.9.0 should pass"
set +e; "${CHECK}" against 2.9.0 "${AG}" "${AG}/only-later" >/dev/null 2>&1; RC=$?; set -e
[[ ${RC} -eq 1 ]] || fail "2.10.0 must be newer than 2.9.0 (numeric compare)"
"${CHECK}" against 2.10.0 "${AG}" "${AG}/only-later" || fail "against 2.10.0 should pass"
"${CHECK}" against unknown "${AG}" "${AG}/only-plain" || fail "unknown with no header should pass"
set +e; "${CHECK}" against unknown "${AG}" "${AG}/only-drop" >/dev/null 2>&1; RC=$?; set -e
[[ ${RC} -eq 1 ]] || fail "unknown with a header must fail"
ok "against compares numerically, ignores unlisted and headerless"

# ---- verify refuses without release tags ------------------------------------
N="${SCRATCH}/notags"; mkdir -p "${N}/bin/db/migrations"
git -C "${N}" init -q
cp "${R}/pom.xml" "${N}/pom.xml"
git -C "${N}" add pom.xml
git -C "${N}" -c user.name=t -c user.email=t@example.invalid -c commit.gpgsign=false commit -q -m x
set +e; OUT="$("${CHECK}" verify "${N}/bin/db/migrations" 2>&1)"; RC=$?; set -e
[[ ${RC} -eq 1 && "${OUT}" == *"no release tags; fetch tags first"* ]] || fail "no tags: rc=${RC} ${OUT}"
ok "verify fails without release tags"

# ---- fix round 1 ------------------------------------------------------------
# a running version that is not X.Y.Z is treated like "unknown"
for v in 2.9.0rc1 2.9.0-SNAPSHOT v2.8.13; do
    set +e; OUT="$("${CHECK}" against "$v" "${AG}" "${AG}/only-drop" 2>&1)"; RC=$?; set -e
    [[ ${RC} -eq 1 ]] || fail "against $v with a header must exit 1, got ${RC}: ${OUT}"
    "${CHECK}" against "$v" "${AG}" "${AG}/only-plain" || fail "against $v with no header must pass"
done
ok "against treats a malformed running version like unknown"

for obj in "DROP VIEW v;" "DROP MATERIALIZED VIEW IF EXISTS v;" "DROP SCHEMA s CASCADE;" "DROP SEQUENCE s;" \
           "DROP FUNCTION f(int);" "DROP TYPE t;"; do
    expect_fail "${obj}" "${obj}" "DROP_OBJECT"
    expect_pass "${obj} with header" "-- contract-since: 2.9.0
${obj}"
done
expect_fail "ADD EXCLUDE" "ALTER TABLE old_table ADD EXCLUDE USING gist (a WITH =);" "CONSTRAINT"
expect_fail "ADD CONSTRAINT EXCLUDE" "ALTER TABLE old_table ADD CONSTRAINT x EXCLUDE USING gist (a WITH =);" "CONSTRAINT"
expect_pass "DROP INDEX and DROP TRIGGER stay free" "DROP INDEX IF EXISTS i;
DROP TRIGGER IF EXISTS tr ON old_table;"

expect_fail "apostrophe in a quoted identifier" "ALTER TABLE old_table ADD COLUMN \"it's\" int; DROP TABLE x;" "DROP_TABLE"
expect_fail "backslash-escaped quote in an E string" "INSERT INTO old_table VALUES (E'it\\'s'); DROP TABLE x;" "DROP_TABLE"
expect_pass "plain string ending in a backslash" "INSERT INTO old_table VALUES ('a\\');"
for bad in "SELECT 'open;" "SELECT \"open;" "/* open" "DO \$\$ BEGIN"; do
    expect_fail "unterminated: ${bad}" "${bad}" "unterminated"
done
printf "SELECT 'open;\n" > "${SCRATCH}/u.sql"
set +e; "${CHECK}" classify "${SCRATCH}/u.sql" >/dev/null 2>&1; RC=$?; set -e
[[ ${RC} -eq 2 ]] || fail "classify on an unterminated string must exit 2, got ${RC}"
ok "classify exits 2 on unterminated input"

# ---- final review ------------------------------------------------------------
expect_fail "ADD COLUMN NOT NULL DEFAULT NULL" "ALTER TABLE old_table ADD COLUMN z int NOT NULL DEFAULT NULL;" "NOT_NULL_NO_DEFAULT"
expect_fail "ADD COLUMN DEFAULT NULL::type NOT NULL" "ALTER TABLE old_table ADD COLUMN z text DEFAULT NULL::text NOT NULL;" "NOT_NULL_NO_DEFAULT"
for t in serial bigserial smallserial serial4; do
    expect_pass "ADD COLUMN ${t} NOT NULL" "ALTER TABLE old_table ADD COLUMN z ${t} NOT NULL;"
done

# carries: exit 4 when an applied V100+ migration is not in the directory
printf 'V001__gone\nV099__gone\nV100__drop\n' > "${AG}/applied-here"
"${CHECK}" carries "${AG}" "${AG}/applied-here" || fail "carries: a missing file below V100 must not matter"
printf 'V100__drop\nV150__newer\nV1000__newest\n' > "${AG}/applied-ahead"
set +e; OUT="$("${CHECK}" carries "${AG}" "${AG}/applied-ahead" 2>&1)"; RC=$?; set -e
[[ ${RC} -eq 4 && "${OUT}" == *V150__newer* && "${OUT}" == *V1000__newest* && "${OUT}" != *V100__drop* ]] || fail "carries ahead: rc=${RC} ${OUT}"
: > "${AG}/applied-none"
"${CHECK}" carries "${AG}" "${AG}/applied-none" || fail "carries: nothing applied is carried"
set +e; "${CHECK}" carries "${AG}" "${AG}/no-such-list" >/dev/null 2>&1; RC=$?; set -e
[[ ${RC} -eq 2 ]] || fail "carries without a list must exit 2, got ${RC}"
ok "carries exits 4 for an applied V100+ migration the directory lacks, and only then"

# a rollback refusal is worded for a rollback
set +e; OUT="$("${CHECK}" against 2.8.13 "${AG}" "${AG}/only-drop" rollback 2>&1)"; RC=$?; set -e
[[ ${RC} -eq 1 && "${OUT}" == *"V100__drop is applied and needs 2.9.0 or newer: 2.8.13 cannot run on this schema"* ]] || fail "rollback wording: rc=${RC} ${OUT}"
[[ "${OUT}" != *"deploy 2.9.0 first"* && "${OUT}" != *"is running"* ]] || fail "rollback wording is the deploy's: ${OUT}"
set +e; OUT="$("${CHECK}" against unknown "${AG}" "${AG}/only-drop" rollback 2>&1)"; RC=$?; set -e
[[ ${RC} -eq 1 && "${OUT}" == *"the version to run is unknown"* ]] || fail "rollback wording, unknown: rc=${RC} ${OUT}"
set +e; "${CHECK}" against 2.8.13 "${AG}" "${AG}/only-drop" sideways >/dev/null 2>&1; RC=$?; set -e
[[ ${RC} -eq 2 ]] || fail "against with a bad mode must exit 2, got ${RC}"
ok "against ... rollback words its refusal for a rollback"

# a migration already in the latest tag is released: it is not judged again
REL="${SCRATCH}/rel"; RM="${REL}/bin/db/migrations"
cp -r "${R}" "${REL}"
printf 'CREATE TABLE IF NOT EXISTS t100 (id int);\n' > "${RM}/V100__create.sql"
printf 'CREATE UNIQUE INDEX IF NOT EXISTS u100 ON t100 (id);\n' > "${RM}/V101__index.sql"
"${CHECK}" verify "${RM}" || fail "V101 tightening the untagged V100 table must pass"
git -C "${REL}" add -A; git -C "${REL}" commit -q -m three; git -C "${REL}" tag v2.9.1
sed -i 's/2.9.1-SNAPSHOT/2.9.2-SNAPSHOT/' "${REL}/pom.xml"
"${CHECK}" verify "${RM}" || fail "the same files must still pass once they are released"
printf 'CREATE UNIQUE INDEX IF NOT EXISTS u102 ON t100 (id);\n' > "${RM}/V102__tighten.sql"
set +e; OUT="$("${CHECK}" verify "${RM}" 2>&1)"; RC=$?; set -e
[[ ${RC} -eq 1 && "${OUT}" == *V102__tighten.sql* && "${OUT}" == *UNIQUE_INDEX* && "${OUT}" != *V101__* ]] || fail "V102 on a released table: rc=${RC} ${OUT}"
ok "verify skips released migrations and still judges a new one that tightens a released table"

# the local gate runs this suite too, before a tag exists for CI to judge
grep -qE '^ *if bash bin/tests/test-migration-contract\.sh ' "${REPO_ROOT}/bin/run-tests.sh" || fail "bin/run-tests.sh does not run this suite"
ok "bin/run-tests.sh runs this suite"

# ---- the real migrations ----------------------------------------------------
"${CHECK}" verify "${REPO_ROOT}/bin/db/migrations" || fail "verify on the real repository"
ok "verify passes on bin/db/migrations"

echo "All migration contract tests passed"
