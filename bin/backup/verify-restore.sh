#!/usr/bin/env bash
#
# verify-restore.sh — prove a backup snapshot is restorable.
#
# Checks the snapshot's checksums, spins up a throwaway PostgreSQL (pgvector)
# container, loads db.sql.gz (or a legacy db.sql) from it, asserts the users,
# kg_content_chunks and page_canonical_ids tables exist and users is non-empty,
# extracts pages.tar.gz to a temp dir and checks the page count against
# backup-status.json, then removes the container (with its anonymous volume) and
# the temp dir. Touches no real database or page tree.
#
# Usage:
#   verify-restore.sh /path/to/backups/daily/2026-05-23   # explicit snapshot
#   verify-restore.sh /path/to/backups/daily              # uses LATEST
#   verify-restore.sh --help
#
# Environment: VERIFY_PG_IMAGE  image for the throwaway database (default pgvector/pgvector:0.8.7-pg19);
#              keep it at the major version the dump was taken from.
#
# Exit status: 0 if the snapshot restores and verifies; non-zero otherwise
# (1 for a failed check, with the reason on stdout; a missing argument exits 1 too).
#
# Requires: docker, and a snapshot dir containing db.sql.gz (or db.sql), pages.tar.gz,
# checksums.sha256, and (optionally) backup-status.json.
set -euo pipefail

case "${1:-}" in
    -h|--help)
        awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
        exit 0
        ;;
esac

ARG="${1:?Usage: verify-restore.sh /path/to/snapshot-or-tier-dir}"
PG_IMAGE="${VERIFY_PG_IMAGE:-pgvector/pgvector:0.8.7-pg19}"
CONTAINER="wikantik-verify-restore-$$"
WORKDIR="$(mktemp -d)"

cleanup() {
    # -v is load-bearing: the pgvector image declares VOLUME /var/lib/postgresql/data,
    # so Docker auto-creates an anonymous volume per container. Without -v the volume
    # outlives the container, carries no reapable label, and accumulates forever.
    docker rm -f -v "${CONTAINER}" >/dev/null 2>&1 || true
    rm -rf "${WORKDIR}" || true
}
trap cleanup EXIT

# Resolve snapshot: if ARG has a LATEST file, follow it; else treat ARG as the snapshot.
if [ -f "${ARG}/LATEST" ]; then
    SNAP="${ARG}/$(cat "${ARG}/LATEST")"
else
    SNAP="${ARG}"
fi

# Accept the compressed dump (current) or a legacy uncompressed db.sql.
if [ -f "${SNAP}/db.sql.gz" ]; then
    DB_DUMP="db.sql.gz"
elif [ -f "${SNAP}/db.sql" ]; then
    DB_DUMP="db.sql"
else
    echo "ERROR: ${SNAP}/db.sql[.gz] not found"; exit 1
fi
for f in pages.tar.gz checksums.sha256; do
    [ -f "${SNAP}/${f}" ] || { echo "ERROR: ${SNAP}/${f} not found"; exit 1; }
done
echo "Verifying snapshot: ${SNAP} (dump: ${DB_DUMP})"

echo "Step 1/4: checksum verification"
( cd "${SNAP}" && sha256sum -c checksums.sha256 ) || { echo "ERROR: checksum mismatch"; exit 1; }

echo "Step 2/4: starting throwaway ${PG_IMAGE}"
docker run -d --name "${CONTAINER}" \
    -e POSTGRES_PASSWORD=verify -e POSTGRES_DB=wikantik_verify -e POSTGRES_USER=verify \
    "${PG_IMAGE}" >/dev/null
# Wait for readiness.
for _ in $(seq 1 30); do
    if docker exec "${CONTAINER}" pg_isready -U verify -d wikantik_verify >/dev/null 2>&1; then
        break
    fi
    sleep 2
done
docker exec "${CONTAINER}" pg_isready -U verify -d wikantik_verify >/dev/null 2>&1 \
    || { echo "ERROR: ephemeral PG never became ready"; exit 1; }

echo "Step 3/4: loading ${DB_DUMP} + asserting core tables"
docker exec "${CONTAINER}" psql -U verify -d wikantik_verify -v ON_ERROR_STOP=1 \
    -c "CREATE EXTENSION IF NOT EXISTS vector;" -c "CREATE EXTENSION IF NOT EXISTS pgcrypto;" \
    >/dev/null 2>&1 || true
if [ "${DB_DUMP}" = "db.sql.gz" ]; then
    DUMP_CMD=(gunzip -c "${SNAP}/db.sql.gz")
else
    DUMP_CMD=(cat "${SNAP}/db.sql")
fi
if ! "${DUMP_CMD[@]}" | docker exec -i "${CONTAINER}" psql -U verify -d wikantik_verify -q -v ON_ERROR_STOP=1 \
        > "${WORKDIR}/load.log" 2>&1; then
    echo "ERROR: ${DB_DUMP} failed to load — last lines:"; tail -20 "${WORKDIR}/load.log"; exit 1
fi
for tbl in users kg_content_chunks page_canonical_ids; do
    CNT=$(docker exec "${CONTAINER}" psql -U verify -d wikantik_verify -t -A \
        -c "SELECT COUNT(*) FROM ${tbl};" 2>/dev/null || echo "MISSING")
    [ "${CNT}" = "MISSING" ] && { echo "ERROR: table ${tbl} missing after restore"; exit 1; }
    # users must be non-empty — a well-formed but empty dump must not pass the drill.
    if [ "${tbl}" = "users" ] && [ "${CNT}" -eq 0 ]; then
        echo "ERROR: users table restored with 0 rows — dump is empty/incomplete"; exit 1
    fi
    echo "    ${tbl}: ${CNT} row(s)"
done

echo "Step 4/4: extracting pages + checking count"
mkdir -p "${WORKDIR}/pages"
tar -xzf "${SNAP}/pages.tar.gz" -C "${WORKDIR}/pages"
ACTUAL_PAGES=$(find "${WORKDIR}/pages" -name '*.md' | wc -l | tr -d ' ')
echo "    extracted ${ACTUAL_PAGES} .md file(s)"
if [ -f "${SNAP}/backup-status.json" ]; then
    EXPECTED=$(grep -o '"page_count": *[0-9]*' "${SNAP}/backup-status.json" | grep -o '[0-9]*')
    if [ -n "${EXPECTED}" ] && [ "${ACTUAL_PAGES}" != "${EXPECTED}" ]; then
        echo "ERROR: page count ${ACTUAL_PAGES} != manifest ${EXPECTED}"; exit 1
    fi
    echo "    matches manifest page_count=${EXPECTED}"
fi

echo ""
echo "RESTORE VERIFICATION PASSED for ${SNAP}"
