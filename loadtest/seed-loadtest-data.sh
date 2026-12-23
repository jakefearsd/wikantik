#!/usr/bin/env bash
# seed-loadtest-data.sh — idempotently provision a Wikantik target for load testing.
#
# What it does:
#   1. Creates a 'testbot' admin user (if absent) using the password from
#      test.properties, hashed with CryptoUtil's {SHA-256} SSHA scheme.
#   2. Inserts an API key into api_keys with scope 'all' (good for both
#      MCP and tools endpoints) using test.api.key from test.properties.
#      The DB stores only the SHA-256 hex hash of the plaintext token.
#      Both inserts are ON CONFLICT DO NOTHING so re-runs are safe.
#   3. Prints the loadtest.env values to copy/paste.
#
# Usage:
#   loadtest/seed-loadtest-data.sh [options]
#
# Options:
#   -h, --help            Show this help and exit.
#   --db-host HOST        PostgreSQL host (default: $PGHOST or localhost).
#   --db-port PORT        PostgreSQL port (default: $PGPORT or 5432).
#   --db-name NAME        Database name    (default: $POSTGRES_DB or wikantik).
#   --db-user USER        PostgreSQL user  (default: $POSTGRES_USER or wikantik).
#   --db-password PASS    PostgreSQL password (default: $POSTGRES_PASSWORD from .env).
#   --props FILE          Path to test.properties (default: repo-root test.properties).
#   --env-file FILE       Path to .env for DB defaults (default: repo-root .env).
#   --docker-project NAME Run psql via 'docker compose -p NAME exec db psql' instead
#                         of connecting directly (use when the DB port is not published
#                         to the host, e.g. the local dev compose stack).
#
# Environment variables (override flag defaults):
#   PGHOST, PGPORT, POSTGRES_DB, POSTGRES_USER, POSTGRES_PASSWORD
#
# Example (local dev container, DB not published — most common):
#   loadtest/seed-loadtest-data.sh --docker-project jspwiki
#
# Example (direct host/port connection):
#   loadtest/seed-loadtest-data.sh --db-host 10.0.0.5 --db-port 15432
#
# Secrets note: this script READS passwords from test.properties and .env.
# It does NOT embed them. Never run with --db-password on a shared terminal.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

# ── defaults ────────────────────────────────────────────────────────────────
DB_HOST="${PGHOST:-localhost}"
DB_PORT="${PGPORT:-5432}"
DB_NAME="${POSTGRES_DB:-wikantik}"
DB_USER="${POSTGRES_USER:-wikantik}"
DB_PASSWORD="${POSTGRES_PASSWORD:-}"
PROPS_FILE="${REPO_ROOT}/test.properties"
ENV_FILE="${REPO_ROOT}/.env"
DOCKER_PROJECT=""

# ── argument parsing ─────────────────────────────────────────────────────────
while [[ $# -gt 0 ]]; do
    case "$1" in
        -h|--help)
            grep '^#' "${BASH_SOURCE[0]}" | grep -v '^#!/' | sed 's/^# \{0,1\}//'
            exit 0
            ;;
        --db-host)        DB_HOST="$2";        shift 2 ;;
        --db-port)        DB_PORT="$2";        shift 2 ;;
        --db-name)        DB_NAME="$2";        shift 2 ;;
        --db-user)        DB_USER="$2";        shift 2 ;;
        --db-password)    DB_PASSWORD="$2";    shift 2 ;;
        --props)          PROPS_FILE="$2";     shift 2 ;;
        --env-file)       ENV_FILE="$2";       shift 2 ;;
        --docker-project) DOCKER_PROJECT="$2"; shift 2 ;;
        *) echo "Unknown option: $1" >&2; exit 1 ;;
    esac
done

# ── load .env for DB credentials if not already set ──────────────────────────
# One variable of .env, read by sourcing it in a subshell so that nothing else of it gets out.
_env_value() {
    local file="${ENV_FILE}"
    [[ "${file}" == */* ]] || file="./${file}"
    # shellcheck disable=SC1090
    ( set +eu; unset "$1"; . "${file}" >/dev/null 2>&1; printf '%s' "${!1:-}" )
}

if [[ -f "${ENV_FILE}" ]]; then
    if [[ -z "${DB_PASSWORD}" ]]; then
        DB_PASSWORD="$(_env_value POSTGRES_PASSWORD)"
    fi
    if [[ "${DB_USER}" == "wikantik" ]]; then
        _u="$(_env_value POSTGRES_USER)"
        DB_USER="${_u:-${DB_USER}}"
    fi
    if [[ "${DB_NAME}" == "wikantik" ]]; then
        _n="$(_env_value POSTGRES_DB)"
        DB_NAME="${_n:-${DB_NAME}}"
    fi
fi

# When using docker-project mode the password is not needed for the psql call
# (it runs inside the container as the DB user). For direct connections it is
# required.
if [[ -z "${DOCKER_PROJECT}" && -z "${DB_PASSWORD}" ]]; then
    echo "ERROR: DB password not set. Supply --db-password, set POSTGRES_PASSWORD, --docker-project, or ensure .env has POSTGRES_PASSWORD." >&2
    exit 1
fi

# ── read test credentials ────────────────────────────────────────────────────
if [[ ! -f "${PROPS_FILE}" ]]; then
    echo "ERROR: test.properties not found at ${PROPS_FILE}" >&2
    echo "Create it with: test.user.login=testbot  test.user.password=<pw>  test.api.key=<key>" >&2
    exit 1
fi

# `|| true`: an absent key is not an error — every caller below has a
# default. Without it, grep's exit 1 trips `set -euo pipefail` and the
# script dies silently at the first optional key it does not find.
_prop() { grep "^$1=" "${PROPS_FILE}" | head -1 | cut -d= -f2- || true; }

TESTBOT_LOGIN="$(_prop test.user.login)"
TESTBOT_PASS="$(_prop test.user.password)"
TESTBOT_EMAIL="$(_prop test.user.email)"
TESTBOT_FULLNAME="$(_prop test.user.fullName)"
API_KEY_PLAIN="$(_prop test.api.key)"

: "${TESTBOT_LOGIN:=testbot}"
: "${TESTBOT_PASS:?test.user.password not set in ${PROPS_FILE}}"
: "${TESTBOT_EMAIL:=testbot@localhost}"
: "${TESTBOT_FULLNAME:=Test Automation Bot}"
: "${API_KEY_PLAIN:?test.api.key not set in ${PROPS_FILE}}"

# ── locate wikantik-util jar (for CryptoUtil) ────────────────────────────────
UTIL_JAR=$(find "${REPO_ROOT}/wikantik-util/target" -name "wikantik-util-*.jar" \
             ! -name "*sources*" ! -name "*javadoc*" 2>/dev/null | head -1)
if [[ -z "${UTIL_JAR}" ]]; then
    echo "ERROR: wikantik-util jar not found under wikantik-util/target." >&2
    echo "Build it first: mvn package -pl wikantik-util -am -DskipTests -q" >&2
    exit 1
fi

# ── classpath for CryptoUtil ─────────────────────────────────────────────────
# CryptoUtil's static init needs bcrypt (and its `bytes` dependency) on the
# classpath — the util jar alone throws NoClassDefFoundError. Prefer the jars
# from the built WAR (guaranteed version-consistent with UTIL_JAR); fall back
# to the local Maven repo for a util-only build.
UTIL_CP="${UTIL_JAR}"
_war_lib="${REPO_ROOT}/run/Wikantik.war.unpacked/WEB-INF/lib"
[[ -d "${_war_lib}" ]] || _war_lib="${REPO_ROOT}/wikantik-war/target/Wikantik/WEB-INF/lib"
for _dep in bcrypt bytes; do
    _jar=""
    if [[ -d "${_war_lib}" ]]; then
        _jar=$(find "${_war_lib}" -name "${_dep}-*.jar" 2>/dev/null | head -1)
    fi
    if [[ -z "${_jar}" ]]; then
        _jar=$(find "${HOME}/.m2/repository/at/favre/lib/${_dep}" -name "${_dep}-*.jar" \
                 ! -name "*sources*" ! -name "*javadoc*" 2>/dev/null | head -1)
    fi
    if [[ -z "${_jar}" ]]; then
        echo "ERROR: could not locate the '${_dep}' jar CryptoUtil needs." >&2
        echo "       Build the WAR (mvn install -DskipTests) or run: mvn -q dependency:go-offline" >&2
        exit 1
    fi
    UTIL_CP="${UTIL_CP}:${_jar}"
done

# ── hash the testbot password via CryptoUtil {SHA-256} ───────────────────────
echo "Hashing testbot password..."
# Do NOT silence stderr here: a classpath/JVM failure must be visible, not
# reported as the misleading "returned empty hash".
if ! PW_HASH=$(java -cp "${UTIL_CP}" com.wikantik.util.CryptoUtil --hash "${TESTBOT_PASS}"); then
    echo "ERROR: CryptoUtil invocation failed (see the Java error above)." >&2
    exit 1
fi
if [[ -z "${PW_HASH}" ]]; then
    echo "ERROR: CryptoUtil returned empty hash." >&2
    exit 1
fi

# ── compute SHA-256 of the API key (same algo as ApiKeyService.sha256Hex) ────
# The DB stores hex(sha256(plaintext_token)).  Both MCP and tools use scope
# 'all' so a single row covers both endpoints.
echo "Computing SHA-256 of API key..."
API_KEY_HASH=$(python3 -c "
import hashlib, sys
print(hashlib.sha256('${API_KEY_PLAIN}'.encode('utf-8')).hexdigest())
" 2>/dev/null)
if [[ -z "${API_KEY_HASH}" ]]; then
    # fall back to openssl if python3 unavailable
    API_KEY_HASH=$(printf '%s' "${API_KEY_PLAIN}" | openssl dgst -sha256 | awk '{print $2}')
fi

# ── psql helper ──────────────────────────────────────────────────────────────
# Routes to docker compose exec when --docker-project is set (DB port not
# published), otherwise connects directly via PGPASSWORD.
_psql() {
    if [[ -n "${DOCKER_PROJECT}" ]]; then
        docker compose -p "${DOCKER_PROJECT}" exec -T db \
            psql -U "${DB_USER}" -d "${DB_NAME}" "$@"
    else
        PGPASSWORD="${DB_PASSWORD}" psql -h "${DB_HOST}" -p "${DB_PORT}" \
            -U "${DB_USER}" -d "${DB_NAME}" --no-password "$@"
    fi
}

echo ""
echo "=== Seeding target: ${DB_USER}@${DB_HOST}:${DB_PORT}/${DB_NAME} ==="

# ── 1. Upsert testbot user ────────────────────────────────────────────────────
echo ""
echo "--- Step 1: testbot user ---"
_psql <<SQL
INSERT INTO users (uid, email, full_name, login_name, password, wiki_name, created, modified)
VALUES (
    '${TESTBOT_LOGIN}',
    '${TESTBOT_EMAIL}',
    '${TESTBOT_FULLNAME}',
    '${TESTBOT_LOGIN}',
    '${PW_HASH}',
    'TestBot',
    NOW(),
    NOW()
)
ON CONFLICT (login_name) DO UPDATE
    SET password = EXCLUDED.password,
        modified = NOW();
SQL

_psql <<SQL
INSERT INTO roles (login_name, role)
VALUES ('${TESTBOT_LOGIN}', 'Admin')
ON CONFLICT DO NOTHING;
SQL

# The `roles` row above is NOT what grants admin at runtime: DefaultGroupManager
# resolves role principals from the database-backed `groups`/`group_members`
# tables, so a user with only a `roles` row authenticates fine but comes back
# with roles [All, Authenticated] and gets 403 on every /admin/* endpoint.
# Ensure the Admin group exists and testbot is a member.
_psql <<SQL
INSERT INTO groups (name, created, modified)
VALUES ('Admin', NOW(), NOW())
ON CONFLICT (name) DO NOTHING;
INSERT INTO group_members (name, member)
VALUES ('Admin', '${TESTBOT_LOGIN}')
ON CONFLICT DO NOTHING;
SQL

TESTBOT_STATUS=$(_psql -t -c "SELECT login_name FROM users WHERE login_name='${TESTBOT_LOGIN}'" | tr -d '[:space:]')
TESTBOT_IN_ADMIN=$(_psql -t -c "SELECT member FROM group_members WHERE name='Admin' AND member='${TESTBOT_LOGIN}'" | tr -d '[:space:]')
if [[ "${TESTBOT_STATUS}" == "${TESTBOT_LOGIN}" && "${TESTBOT_IN_ADMIN}" == "${TESTBOT_LOGIN}" ]]; then
    echo "  [OK] testbot user exists and is a member of the Admin group."
    echo "       NOTE: group membership is read at engine startup — restart the"
    echo "       app if testbot was added to Admin while it was running."
else
    echo "  [WARN] Could not confirm testbot user + Admin group membership after insert." >&2
fi

# ── 2. Upsert MCP/tools API key ───────────────────────────────────────────────
echo ""
echo "--- Step 2: API key (scope=all, principal=${TESTBOT_LOGIN}) ---"
_psql <<SQL
INSERT INTO api_keys (key_hash, principal_login, label, scope, created_at, created_by)
VALUES (
    '${API_KEY_HASH}',
    '${TESTBOT_LOGIN}',
    'loadtest-all-key',
    'all',
    NOW(),
    'seed-loadtest-data.sh'
)
ON CONFLICT (key_hash) DO NOTHING;
SQL

KEY_STATUS=$(_psql -t -c "SELECT id FROM api_keys WHERE key_hash='${API_KEY_HASH}' AND revoked_at IS NULL" | tr -d '[:space:]')
if [[ -n "${KEY_STATUS}" ]]; then
    echo "  [OK] API key seeded (id=${KEY_STATUS}, scope=all, principal=${TESTBOT_LOGIN})."
else
    echo "  [WARN] API key row not found after insert — it may already exist (revoked?)." >&2
fi

# ── 3. Print loadtest.env values ──────────────────────────────────────────────
echo ""
echo "================================================================="
echo "  Seeding complete. Add these values to loadtest/loadtest.env:"
echo "================================================================="
echo ""
echo "  BASE_URL=http://localhost:18080"
echo "  LOADTEST_ADMIN_USER=${TESTBOT_LOGIN}"
echo "  LOADTEST_ADMIN_PASS=${TESTBOT_PASS}"
echo "  LOADTEST_MCP_KEY=${API_KEY_PLAIN}"
echo "  LOADTEST_TOOLS_KEY=${API_KEY_PLAIN}"
echo ""
echo "================================================================="
echo ""
echo "Tip: run a quick smoke-check with:"
echo "  curl -s -o /dev/null -w '%{http_code}' \\"
echo "    -H 'Authorization: Bearer ${API_KEY_PLAIN}' \\"
echo "    http://localhost:18080/wikantik-admin-mcp"
