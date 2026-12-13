#!/bin/bash
# api-reference.sh — regenerate the wiki page docs/wikantik-pages/WikantikHttpApiReference.md
# from the hand-maintained catalogue in docs/api-reference/catalogue/*.json via
# GenerateApiReferenceCli. docs/api-reference/exclusions.json lists the web.xml
# patterns deliberately not catalogued (ApiReferenceDriftTest keeps both honest).
#
# Usage:
#   bin/api-reference.sh [--write|--check]
#
#   --write  (default): overwrite the generated page.
#   --check: report whether the committed page matches the generator; exits 0
#            when in sync, 1 when stale, 2 when the catalogue is invalid.
#            (ApiReferenceRegressionTest runs the same check from the build.)
#
# Build behaviour: rebuilds wikantik-extract-cli if the jar is missing or
# older than any Java source in the module.

set -euo pipefail

case "${1:-}" in
    -h|--help)
        awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
        exit 0
        ;;
esac

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
JAR="${ROOT_DIR}/wikantik-extract-cli/target/wikantik-extract-cli.jar"

if [[ -t 1 ]]; then
    GREEN='\033[0;32m'; YELLOW='\033[1;33m'; RED='\033[0;31m'; NC='\033[0m'
else
    GREEN=''; YELLOW=''; RED=''; NC=''
fi
info() { echo -e "${GREEN}[api-reference]${NC} $*"; }
warn() { echo -e "${YELLOW}[api-reference]${NC} $*" >&2; }
die()  { echo -e "${RED}[api-reference]${NC} $*" >&2; exit 1; }

command -v java >/dev/null 2>&1 || die "java is not on PATH"
command -v mvn  >/dev/null 2>&1 || die "mvn is not on PATH (needed if the jar must be rebuilt)"

# Build the jar if it's missing or stale.
needs_build=0
if [[ ! -f "${JAR}" ]]; then
    needs_build=1
elif find "${ROOT_DIR}/wikantik-extract-cli/src" -name '*.java' -newer "${JAR}" -print -quit | grep -q .; then
    needs_build=1
fi
if [[ ${needs_build} -eq 1 ]]; then
    info "Building wikantik-extract-cli (jar is missing or stale)…"
    (
        cd "${ROOT_DIR}"
        mvn install -pl wikantik-extract-cli -am -DskipTests -q
    ) || die "build failed — run 'mvn install -pl wikantik-extract-cli -am' for details"
fi

mode="--write"
case "${1:-}" in
    --write|"") mode="--write" ;;
    --check)    mode="--check" ;;
    *)          die "unknown flag: $1 (expected --write or --check)" ;;
esac

java -cp "${JAR}" com.wikantik.extractcli.apiref.GenerateApiReferenceCli "${ROOT_DIR}" "${mode}"
