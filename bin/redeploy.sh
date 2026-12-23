#!/usr/bin/env bash
#
# bin/redeploy.sh - fast routine redeploy of the wiki on this workstation: edit code, build, see it running.
#
# Stops the wiki and waits for it, installs wikantik-war/target/Wikantik.war, applies pending database migrations and
# starts it again (bin/local-app.sh does each step). A failed migration leaves the wiki stopped.
#
# It does not build: a typo at the build step should not leave the wiki stopped. Build first with
#   mvn clean install -DskipTests -T 1C
# For first-time setup, or to seed users, run bin/deploy-local.sh.
#
# Usage: bin/redeploy.sh [-h|--help]
#
# Acts on: this machine only (folder run/, port 8080, the database named in .env). Environment: see bin/local-app.sh.
# Exit codes: 0 success, 1 any precondition, stop, migration or start failure.
set -euo pipefail

case "${1:-}" in
    -h|--help) awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; exit 0 ;;
esac

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP="${ROOT}/bin/local-app.sh"

# Before anything is stopped.
if [[ ! -f "${ROOT}/run/conf/wikantik-custom.properties" ]]; then
    echo "ERROR: ${ROOT}/run/conf/wikantik-custom.properties not found. Run bin/deploy-local.sh for first-time setup." >&2
    exit 1
fi
if [[ ! -f "${ROOT}/wikantik-war/target/Wikantik.war" ]]; then
    echo "ERROR: ${ROOT}/wikantik-war/target/Wikantik.war not found. Run: mvn clean install -DskipTests -T 1C" >&2
    exit 1
fi

"${APP}" stop
"${APP}" install-war
"${APP}" migrate
"${APP}" start
