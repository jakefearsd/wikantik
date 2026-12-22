#!/usr/bin/env bash
# Guards the PostgreSQL major pins: the <pgvector.image> tag in pom.xml (pgvector/pgvector:<ver>-pg<major>) drives
# every other pin, which must agree with it: the db image digest and pgdata<major> volume in docker-compose.yml,
# PostgresTestDb.java, the VERIFY_PG_IMAGE default in bin/backup/verify-restore.sh and the backup sidecar image
# (postgres:<major>.N-alpine@sha256:...) in docker-compose.prod.yml and docker-compose.cloud.yml.
# Reads files only: no stubs, no docker, no network. Run from anywhere; it changes to the repository root.
# Output: the pin found, then PASS or one FAIL line per disagreement (exit 1).
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${ROOT}" || exit 1

FAILS=0
fail() { echo "FAIL: $*"; FAILS=$((FAILS + 1)); }

T="$(sed -n 's:.*<pgvector.image>\(.*\)</pgvector.image>.*:\1:p' pom.xml | head -1)"
if ! [[ "${T}" =~ ^pgvector/pgvector:[0-9.]+-pg([0-9]+)$ ]]; then
    echo "FAIL: pom.xml: <pgvector.image> '${T}' does not match pgvector/pgvector:<ver>-pg<major>"
    exit 1
fi
M="${BASH_REMATCH[1]}"
echo "pom pin ${T} (major ${M})"

# docker-compose.yml db image: T@sha256:<64 hex>. T is compared as a fixed string (its dots are not regex).
db_block="$(awk '/^  db:/{b=1;next} b&&/^  [a-z]/{b=0} b' docker-compose.yml)"
db_image="$(awk '/^    image:/{print $2; exit}' <<< "${db_block}")"
db_digest="${db_image#"${T}"@sha256:}"
[[ "${db_image}" == "${T}@sha256:${db_digest}" && "${db_digest}" =~ ^[0-9a-f]{64}$ ]] \
    || fail "docker-compose.yml: db image '${db_image}' is not ${T}@sha256:<64 hex>"

grep -qF "\"${T}\"" wikantik-jdbc/src/test/java/com/wikantik/jdbc/testing/PostgresTestDb.java \
    || fail "PostgresTestDb.java: does not contain \"${T}\""

grep -qF "VERIFY_PG_IMAGE:-${T}}" bin/backup/verify-restore.sh \
    || fail "bin/backup/verify-restore.sh: does not contain VERIFY_PG_IMAGE:-${T}}"

for f in docker-compose.prod.yml docker-compose.cloud.yml; do
    imgs="$(awk '/^  backup:/{b=1;next} b&&/^  [a-z]/{b=0} b&&/^    image:/{print $2}' "${f}")"
    [[ -n "${imgs}" ]] || { fail "${f}: no backup image found"; continue; }
    while read -r img; do
        [[ "${img}" =~ ^postgres:${M}\.[0-9]+-alpine@sha256:[0-9a-f]{64}$ ]] \
            || fail "${f}: backup image '${img}' is not postgres:${M}.N-alpine@sha256:<64 hex>"
    done <<< "${imgs}"
done

grep -qE "^[[:space:]]+- pgdata${M}:/var/lib/postgresql\$" <<< "${db_block}" \
    || fail "docker-compose.yml: the db service does not mount pgdata${M}:/var/lib/postgresql"
grep -qE "^  pgdata${M}:" docker-compose.yml \
    || fail "docker-compose.yml: does not declare pgdata${M}: under volumes"

if (( FAILS > 0 )); then echo "${FAILS} failure(s)"; exit 1; fi
echo "PASS: all pins agree on PostgreSQL ${M}"
