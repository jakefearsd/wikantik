#!/bin/bash
#
# run-experiment-local.sh — thin wrapper that invokes
# bin/run-embedding-experiment.sh with credentials sourced from the
# operator's local config:
#   - DB password from tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml
#   - testbot login / password from test.properties
#
# Usage:
#   bin/run-experiment-local.sh                   # full run
#   SKIP_INDEX=1 bin/run-experiment-local.sh      # re-score existing embeddings
#   MODELS=bge-m3 bin/run-experiment-local.sh     # single-model run
#   bin/run-experiment-local.sh --help            # show this help
#
# All flags after the script name are forwarded to
# bin/run-embedding-experiment.sh, which this script exec's (its exit status is ours).
# Exits 1 when test.properties, the Tomcat context file or the DB password is missing.
# Exports DB_PASSWORD, WIKI_USER and WIKI_PASSWORD for the child only; writes no files.

set -euo pipefail

case "${1:-}" in
    -h|--help)
        awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
        exit 0
        ;;
esac

cd "$(dirname "$0")/.."

if [[ ! -f test.properties ]]; then
    echo "test.properties missing — cannot source testbot credentials" >&2
    exit 1
fi

CONTEXT_XML="tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml"
if [[ ! -f "${CONTEXT_XML}" ]]; then
    echo "${CONTEXT_XML} missing — first-time deploy required (run bin/deploy-local.sh)" >&2
    exit 1
fi

DB_PASSWORD=$(grep -oE 'password="[^"]+"' "${CONTEXT_XML}" | head -1 \
              | sed -E 's/password="([^"]+)"/\1/' \
              | sed -e 's/&quot;/"/g' -e 's/&lt;/</g' -e 's/&gt;/>/g' -e 's/&amp;/\&/g')
if [[ -z "${DB_PASSWORD}" ]]; then
    echo "Could not extract DB password from ${CONTEXT_XML}" >&2
    exit 1
fi

# test.properties holds test.user.login / test.user.password. A value is read as data: everything after the
# first "=" (a password may hold more of them), never sourced, so $, backticks and quotes stay text.
prop() { sed -n "s/^$1=//p" test.properties | tail -1 | tr -d '\r'; }
login="$(prop test\\.user\\.login)"
password="$(prop test\\.user\\.password)"

export DB_PASSWORD
export WIKI_USER="${login}"
export WIKI_PASSWORD="${password}"

exec bin/run-embedding-experiment.sh "$@"
