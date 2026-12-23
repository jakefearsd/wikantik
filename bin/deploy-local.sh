#!/bin/bash
#
# deploy-local.sh - set up and start the wiki on this workstation, with PostgreSQL
#
# Prerequisites:
#   1. Run 'mvn clean install' (or 'mvn clean install -DskipTests' — not
#      -Dmaven.test.skip, which omits wikantik-main's test-jar and breaks the
#      full-reactor build) first
#   2. PostgreSQL running with 'wikantik' database created (use bin/db/install-fresh.sh)
#   3. Set POSTGRES_PASSWORD in .env (first run copies .env.example to .env, then
#      exits until the CHANGEME placeholder is replaced)
#
# Usage:
#   bin/deploy-local.sh            # set up what is missing, install the WAR, migrate, seed, start
#   bin/deploy-local.sh --help     # Show this help
#   (An unknown option stops the script, exit 1. After the first time, bin/redeploy.sh is quicker.)
#
# Acts on: this machine only (folder run/ under the repo, local Docker for the
# embedder, the PostgreSQL named in .env). Not for a remote host.
#
# What it changes, in order: sources .env; may start the embeddings container (compose
# project wikantik-embed-dev); creates run/ and the settings files in run/conf that are
# missing (existing ones are never overwritten); stops the wiki, installs the WAR, runs
# bin/db/migrate.sh, seeds the dev admin account, starts the wiki (bin/local-app.sh).
# A failure after the stop leaves the wiki down.
#
# Coming from a version that installed its own Tomcat: the first run copies your settings and the search index out of
# tomcat/tomcat-11 and prints each copy. It changes nothing in tomcat/ except stopping that Tomcat; delete the folder
# when you no longer need it.
#
# Environment (usually from .env): POSTGRES_HOST/PORT/DB/USER (defaults localhost, 5432,
# wikantik, wikantik), POSTGRES_PASSWORD (required, not CHANGEME), JAVA_HOME (JDK 25+),
# WIKANTIK_LOCAL_EMBEDDINGS (default true), WIKANTIK_EMBEDDING_BASE_URL (default
# http://localhost:11434), WIKANTIK_EMBEDDING_MODEL_TAG (default qwen3-embedding:0.6b).
#
# Exit codes: 0 deployed (a failed migration or seed only warns) · 1 an unknown option, a prerequisite
# failed, POSTGRES_PASSWORD is not set, or the wiki did not start; any other failure aborts under set -e.
#

set -e

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
RUN_DIR="${PROJECT_ROOT}/run"
OLD_TOMCAT="${PROJECT_ROOT}/tomcat/tomcat-11"
WAR_SOURCE="${PROJECT_ROOT}/wikantik-war/target/Wikantik.war"
CONFIG_DIR="${PROJECT_ROOT}/wikantik-war/src/main/config/local"
SEED_SQL="${SCRIPT_DIR}/db/seed-users.sql"
PROPS_DEST="${RUN_DIR}/conf/wikantik-custom.properties"
MCP_PROPS_DEST="${RUN_DIR}/conf/wikantik-mcp.properties"
LOG4J2_DEST="${RUN_DIR}/conf/log4j2.xml"

# Colors for output
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m' # No Color

print_status() {
    echo -e "${GREEN}[OK]${NC} $1"
}

print_warning() {
    echo -e "${YELLOW}[WARNING]${NC} $1"
}

print_error() {
    echo -e "${RED}[ERROR]${NC} $1"
}

show_help() {
    awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
    exit 0
}

for arg in "$@"; do
    [[ "${arg}" == "--help" || "${arg}" == "-h" ]] && show_help
done
for arg in "$@"; do
    case "${arg}" in
        --upgrade-tomcat) print_error "--upgrade-tomcat is gone: Tomcat now comes inside the WAR"; exit 1 ;;
        *) print_error "unknown option '${arg}' (see --help)"; exit 1 ;;
    esac
done

echo "==========================================="
echo "Wikantik Local Deployment Script"
echo "==========================================="
echo ""

# Check npm prerequisite (needed for React frontend build)
if ! command -v npm &>/dev/null; then
    print_error "npm not found. Node.js (v18+) and npm are required to build the React frontend."
    echo "  Install from https://nodejs.org/ or via your package manager."
    exit 1
fi
print_status "npm found: $(npm --version)"

# Check if WAR exists
if [[ ! -f "${WAR_SOURCE}" ]]; then
    print_error "WAR file not found: ${WAR_SOURCE}"
    echo "  Please run 'mvn clean install' first"
    exit 1
fi
print_status "WAR file found: ${WAR_SOURCE}"

# --- .env: gitignored, copied from .env.example on first install. The container reads the same file. ---
ENV_FILE="${PROJECT_ROOT}/.env"
if [[ ! -f "${ENV_FILE}" && -f "${PROJECT_ROOT}/.env.example" ]]; then
    print_warning "${ENV_FILE} missing — copying from .env.example. Edit POSTGRES_PASSWORD before re-running."
    cp "${PROJECT_ROOT}/.env.example" "${ENV_FILE}"
fi
if [[ -f "${ENV_FILE}" ]]; then
    set -a
    # shellcheck disable=SC1090
    source "${ENV_FILE}"
    set +a
    print_status "Sourced ${ENV_FILE}"
fi

# --- Local embeddings container ---------------------------------------------
# embeddings_model_ready() / repair_embedding_base_url() live in
# bin/lib/embeddings.sh so bin/tests/test-embeddings.sh can exercise them
# directly (stubbed curl, temp files) without executing this whole script.
# shellcheck disable=SC1091
source "${SCRIPT_DIR}/lib/embeddings.sh"

: "${WIKANTIK_LOCAL_EMBEDDINGS:=true}"
: "${WIKANTIK_EMBEDDING_BASE_URL:=http://localhost:11434}"
: "${WIKANTIK_EMBEDDING_MODEL_TAG:=qwen3-embedding:0.6b}"

# Host/port split and the is-this-machine test live in bin/lib/embeddings.sh so
# bin/tests/test-embeddings.sh can exercise them against real URLs.
read -r EMBEDDING_HOST EMBEDDING_PORT <<< "$(embedding_url_split "${WIKANTIK_EMBEDDING_BASE_URL}")"
if embedding_host_is_local "${EMBEDDING_HOST}"; then
    EMBEDDING_IS_LOCAL=true
else
    EMBEDDING_IS_LOCAL=false
fi

if [[ "${WIKANTIK_LOCAL_EMBEDDINGS}" == "true" ]]; then
    if [[ "${EMBEDDING_IS_LOCAL}" != "true" ]]; then
        print_status "WIKANTIK_EMBEDDING_BASE_URL names ${EMBEDDING_HOST}, not this machine — using it as-is, not starting a container"
    elif ! [[ "${EMBEDDING_PORT}" =~ ^[0-9]+$ ]]; then
        # Don't abort the deploy over a malformed URL — the wiki is the point
        # of this script. Say exactly what is wrong and carry on; the wiki degrades
        # to BM25, the same as any other embedder-unavailable case.
        print_warning "Cannot parse a port out of WIKANTIK_EMBEDDING_BASE_URL='${WIKANTIK_EMBEDDING_BASE_URL}' (got '${EMBEDDING_PORT}')."
        echo "         Skipping the embeddings container; expected form is http://host:port."
    elif ! embeddings_model_ready "${WIKANTIK_EMBEDDING_BASE_URL}" "${WIKANTIK_EMBEDDING_MODEL_TAG}"; then
        print_status "Starting local embeddings container on port ${EMBEDDING_PORT}"
        COMPOSE_PROJECT_NAME=wikantik-embed-dev \
        WIKANTIK_EMBEDDING_PORT="${EMBEDDING_PORT}" \
        WIKANTIK_EMBEDDING_MODEL_TAG="${WIKANTIK_EMBEDDING_MODEL_TAG}" \
            docker compose -f "${PROJECT_ROOT}/docker/docker-compose.embeddings.yml" up -d
        # First run pulls ~600 MB; that is a download, not a hang.
        print_status "Waiting for the embedder (first run downloads the model)"
        for _ in $(seq 1 180); do
            embeddings_model_ready "${WIKANTIK_EMBEDDING_BASE_URL}" "${WIKANTIK_EMBEDDING_MODEL_TAG}" && break
            sleep 2
        done
    fi
    if embeddings_model_ready "${WIKANTIK_EMBEDDING_BASE_URL}" "${WIKANTIK_EMBEDDING_MODEL_TAG}"; then
        print_status "Embeddings available at ${WIKANTIK_EMBEDDING_BASE_URL}"
    else
        print_warning "Embedder at ${WIKANTIK_EMBEDDING_BASE_URL} is not serving ${WIKANTIK_EMBEDDING_MODEL_TAG}; the wiki will fall back to BM25."
        if [[ "${EMBEDDING_IS_LOCAL}" == "true" ]]; then
            echo "         A first run downloads ~600 MB; re-run this script once the pull finishes."
        fi
    fi
else
    print_status "WIKANTIK_LOCAL_EMBEDDINGS=false — skipping the embeddings container"
fi

export POSTGRES_HOST="${POSTGRES_HOST:-localhost}" POSTGRES_PORT="${POSTGRES_PORT:-5432}"
export POSTGRES_DB="${POSTGRES_DB:-wikantik}" POSTGRES_USER="${POSTGRES_USER:-wikantik}"

# CHANGEME is the .env.example placeholder. If we still see it after
# sourcing, the operator hasn't picked a real password yet — surface that
# loudly rather than silently starting a wiki with a known
# default credential.
if [[ -z "${POSTGRES_PASSWORD:-}" || "${POSTGRES_PASSWORD}" == "CHANGEME" ]]; then
    print_error "POSTGRES_PASSWORD is unset or still the .env.example placeholder."
    echo "         Edit ${ENV_FILE} and set POSTGRES_PASSWORD to your real DB password,"
    echo "         then re-run this script. (The same .env is read by the container path.)"
    exit 1
fi

# sed_escape VALUE -> VALUE as the replacement text of an s|||g command (backslash, & and the | delimiter escaped).
sed_escape() { printf '%s' "$1" | sed -e 's/[\\&|]/\\&/g'; }
# prop FILE KEY -> the value of KEY in a properties file (the last one, as Java reads it).
prop() { awk -v k="$2" '{ line=$0; sub(/^[ \t]+/, "", line); i=match(line, /[ \t]*[=:]/)
                           if (i > 0 && substr(line, 1, i-1) == k) { sub(/^[^=:]*[=:][ \t]*/, "", line); v=line } } END { print v }' "$1"; }

mkdir -p "${RUN_DIR}/conf" "${RUN_DIR}/logs" "${RUN_DIR}/data"

# old_work_dir -> where the old install kept its index, also when the checkout has been renamed since; empty if nowhere.
old_work_dir() {
    local f="${OLD_TOMCAT}/lib/wikantik-custom.properties" work pages
    [[ -f "${f}" ]] || return 0
    work="$(prop "${f}" wikantik.workDir)"
    pages="$(prop "${f}" wikantik.fileSystemProvider.pageDir)"
    [[ -d "${work}" ]] || work="${PROJECT_ROOT}${work#"${pages%/docs/wikantik-pages}"}"
    if [[ -d "${work}" && "${work}" != "${PROJECT_ROOT}" ]]; then echo "${work}"; fi
}

# copy_old_settings: the settings of the Tomcat install that older versions of this script made, once.
copy_old_settings() {
    # Written under another name until complete: the finished file is what says that this has been done.
    local old="${OLD_TOMCAT}/lib" new="${PROPS_DEST}.new" pages old_root f
    f="${old}/wikantik-custom.properties"
    cp -p "${f}" "${new}"
    print_status "Copied ${f} to ${RUN_DIR}/conf"
    # The checkout may have been renamed or moved since: its old path would open an empty wiki.
    pages="$(prop "${new}" wikantik.fileSystemProvider.pageDir)"
    old_root="${pages%/docs/wikantik-pages}"
    if [[ -n "${pages}" && ! -d "${pages}" && "${old_root}" != "${pages}" ]]; then
        sed -i.bak "s|$(sed_escape "${old_root}")/|$(sed_escape "${PROJECT_ROOT}")/|g" "${new}" && rm -f "${new}.bak"
        print_warning "${old_root} no longer exists; the copied settings now name ${PROJECT_ROOT}"
    elif [[ -n "${pages}" && ! -d "${pages}" ]]; then
        print_warning "the page folder ${pages} does not exist; check wikantik.fileSystemProvider.pageDir in ${PROPS_DEST}"
    fi
    sed -i.bak -E "s|^([[:space:]]*wikantik\.workDir[[:space:]]*[=:]).*|\1 $(sed_escape "${RUN_DIR}/data/workdir")|" "${new}" && rm -f "${new}.bak"
    for f in wikantik-mcp.properties log4j2.xml; do
        [[ -f "${old}/${f}" && ! -f "${RUN_DIR}/conf/${f}" ]] || continue
        cp -p "${old}/${f}" "${RUN_DIR}/conf/${f}"
        # Tomcat's own property for its folder; the wiki's log files go to run/logs now.
        # shellcheck disable=SC2016  # Log4j expands these, not the shell
        sed -i.bak 's|${sys:catalina.base}/logs/wikantik|${sys:server.tomcat.basedir}/logs|g' "${RUN_DIR}/conf/${f}" && rm -f "${RUN_DIR}/conf/${f}.bak"
        print_status "Copied ${old}/${f} to ${RUN_DIR}/conf"
    done
    if [[ -f "${OLD_TOMCAT}/conf/Catalina/localhost/ROOT.xml" ]] \
            && ! grep -qF "//${POSTGRES_HOST}:${POSTGRES_PORT}/${POSTGRES_DB}\"" "${OLD_TOMCAT}/conf/Catalina/localhost/ROOT.xml"; then
        print_warning "the old Tomcat used another database than .env names (${POSTGRES_HOST}:${POSTGRES_PORT}/${POSTGRES_DB}); .env is what counts now"
    fi
    mv "${new}" "${PROPS_DEST}"
}
if [[ ! -f "${PROPS_DEST}" && -f "${OLD_TOMCAT}/lib/wikantik-custom.properties" ]]; then
    copy_old_settings
fi

# Copy properties template if destination doesn't exist (substituting
# @@REPO_ROOT@@ and @@EMBEDDING_BASE_URL@@ tokens). The base-url token is
# only rendered live when WIKANTIK_LOCAL_EMBEDDINGS=true; opting out leaves
# the line commented out (falls back to the ini-bundle default) so the
# rendered file matches .env.example's documented "leave the base URL
# untouched" behaviour instead of baking in a URL nothing is serving.
if [[ ! -f "${PROPS_DEST}" ]]; then
    if [[ "${WIKANTIK_LOCAL_EMBEDDINGS}" == "true" ]]; then
        sed -e "s|@@REPO_ROOT@@|$(sed_escape "${PROJECT_ROOT}")|g" \
            -e "s|@@EMBEDDING_BASE_URL@@|$(sed_escape "${WIKANTIK_EMBEDDING_BASE_URL}")|g" \
            "${CONFIG_DIR}/wikantik-custom.properties.template" \
            > "${PROPS_DEST}"
    else
        sed -e "s|@@REPO_ROOT@@|$(sed_escape "${PROJECT_ROOT}")|g" \
            -e "/@@EMBEDDING_BASE_URL@@/s/^/#/" \
            -e "s|@@EMBEDDING_BASE_URL@@|(unset — WIKANTIK_LOCAL_EMBEDDINGS=false; falls back to the ini-bundle default)|" \
            "${CONFIG_DIR}/wikantik-custom.properties.template" \
            > "${PROPS_DEST}"
    fi
    print_status "Created ${PROPS_DEST} (paths substituted for ${SCRIPT_DIR})"
else
    print_status "Properties file already exists (not overwritten)"
    # An existing install predates the embedding setting and is never rewritten
    # wholesale, so a missing/stale value would otherwise persist silently.
    # repair_embedding_base_url (bin/lib/embeddings.sh) appends when the key is
    # absent, and otherwise only warns, never overwriting a value the operator
    # may have set on purpose.
    if [[ "${WIKANTIK_LOCAL_EMBEDDINGS}" == "true" ]]; then
        repair_embedding_base_url "${PROPS_DEST}" "${WIKANTIK_EMBEDDING_BASE_URL}" "${WIKANTIK_EMBEDDING_MODEL_TAG}"
    fi
fi

# Log settings: files in run/logs, readable console output.
if [[ ! -f "${LOG4J2_DEST}" ]]; then
    cp "${CONFIG_DIR}/log4j2.xml.template" "${LOG4J2_DEST}"
    print_status "Created ${LOG4J2_DEST}"
else
    print_status "Log4j2 config already exists (not overwritten)"
fi

# MCP settings: override the defaults from wikantik-mcp.jar, mainly rate limits tuned low for interactive testing.
if [[ ! -f "${MCP_PROPS_DEST}" ]]; then
    cp "${CONFIG_DIR}/wikantik-mcp.properties.template" "${MCP_PROPS_DEST}"
    print_status "Created ${MCP_PROPS_DEST}"
else
    print_status "MCP properties file already exists (not overwritten)"
fi

echo ""
"${SCRIPT_DIR}/local-app.sh" stop
if [[ ! -d "${RUN_DIR}/data/workdir" ]]; then
    # After the stop, so the index files are complete; under another name until the copy is.
    rm -rf "${RUN_DIR}/data/workdir.copying"
    mkdir "${RUN_DIR}/data/workdir.copying"
    old_work="$(old_work_dir)"
    if [[ -n "${old_work}" && -d "${old_work}" ]]; then
        cp -a "${old_work}/." "${RUN_DIR}/data/workdir.copying/"
        print_status "Copied the search index and ontology store from ${old_work} to ${RUN_DIR}/data/workdir"
    fi
    mv "${RUN_DIR}/data/workdir.copying" "${RUN_DIR}/data/workdir"
fi
"${SCRIPT_DIR}/local-app.sh" install-war
echo ""
"${SCRIPT_DIR}/local-app.sh" migrate \
    || print_warning "Could not run database migrations automatically. Run manually: bin/local-app.sh migrate"

# Seed dev user accounts (idempotent upsert — safe to run every deploy).
# Uses the credentials sourced from .env above, so a fresh clone with a
# correctly-populated .env has zero hand-tuning. Falls back to peer-auth
# (psql -d) and postgres-superuser (psql -U postgres) for setups that
# don't keep the password in env.
echo ""
echo "Seeding user accounts..."
# psql's errors go to a file instead of away, so a failing seed shows why when every attempt has failed.
SEED_ERR="$(mktemp)"
trap 'rm -f "${SEED_ERR}"' EXIT
if PGPASSWORD="${POSTGRES_PASSWORD}" psql \
       -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" \
       -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" \
       -f "${SEED_SQL}" -q 2>>"${SEED_ERR}"; then
    print_status "Admin account ensured in ${POSTGRES_DB} (admin/admin123 — first login requires choosing a new password)"
elif psql -d "${POSTGRES_DB}" -f "${SEED_SQL}" -q 2>>"${SEED_ERR}"; then
    print_status "User accounts seeded via peer-auth in ${POSTGRES_DB}"
elif psql -U postgres -d "${POSTGRES_DB}" -f "${SEED_SQL}" -q 2>>"${SEED_ERR}"; then
    print_status "User accounts seeded as postgres in ${POSTGRES_DB}"
else
    print_warning "Could not seed user accounts automatically."
    sed 's/^/         psql: /' "${SEED_ERR}" | sort -u | head -5
    echo "         Run manually: PGPASSWORD=\"\${POSTGRES_PASSWORD}\" \\"
    echo "             psql -h \${POSTGRES_HOST} -U \${POSTGRES_USER} -d ${POSTGRES_DB} -f ${SEED_SQL}"
fi

# Optional local-only accounts (personal logins, testbot). Gitignored; absent
# on fresh clones — that's fine.
LOCAL_SEED_SQL="${SCRIPT_DIR}/db/seed-users.local.sql"
: > "${SEED_ERR}"
if [[ -f "${LOCAL_SEED_SQL}" ]]; then
    if PGPASSWORD="${POSTGRES_PASSWORD}" psql \
           -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" \
           -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" \
           -f "${LOCAL_SEED_SQL}" -q 2>>"${SEED_ERR}" \
       || psql -d "${POSTGRES_DB}" -f "${LOCAL_SEED_SQL}" -q 2>>"${SEED_ERR}" \
       || psql -U postgres -d "${POSTGRES_DB}" -f "${LOCAL_SEED_SQL}" -q 2>>"${SEED_ERR}"; then
        print_status "Local user accounts seeded from seed-users.local.sql"
    else
        print_warning "seed-users.local.sql present but could not be applied — run it manually."
        sed 's/^/         psql: /' "${SEED_ERR}" | sort -u | head -5
    fi
fi

echo ""
"${SCRIPT_DIR}/local-app.sh" start

# First-login guidance: tell the operator exactly what to expect. The flag
# query degrades gracefully (empty = unknown, e.g. password auth refused).
ADMIN_MUST_CHANGE="$(PGPASSWORD="${POSTGRES_PASSWORD}" psql \
    -h "${POSTGRES_HOST}" -p "${POSTGRES_PORT}" \
    -U "${POSTGRES_USER}" -d "${POSTGRES_DB}" -tAc \
    "SELECT password_must_change FROM users WHERE login_name='admin'" 2>/dev/null || true)"
echo ""
echo "==========================================="
echo " Wikantik runs at http://localhost:${WIKANTIK_LOCAL_PORT:-8080}/"
if [[ "${ADMIN_MUST_CHANGE// /}" == "t" ]]; then
    echo ""
    echo "   First login:  admin / admin123"
    echo "   You will be required to choose a new password on first login."
elif [[ "${ADMIN_MUST_CHANGE// /}" == "f" ]]; then
    echo ""
    echo "   Admin password already set — log in with your chosen password."
fi
echo "==========================================="
