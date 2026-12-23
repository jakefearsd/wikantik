#!/usr/bin/env bash
#
# wikantik-run.sh - start the wiki in the foreground. The container image, bin/redeploy.sh, the
# integration tests and self-hosters all start it through this script.
#
# Usage:
#   wikantik-run.sh APP CONF_DIR [JAVA_OPTION...]
#   wikantik-run.sh --help
#
#   APP          the unpacked WAR, or Wikantik.war itself, which is unpacked to APP.unpacked first
#   CONF_DIR     your settings: wikantik-custom.properties, wikantik-mcp.properties, log4j2.xml. This
#                folder comes before the application on the class path, which "java -jar" cannot do.
#   JAVA_OPTION  goes to java after everything below, so it wins over the same option given there
#
# Environment:
#   JAVA_OPTS, CATALINA_OPTS   more java options, in this order; quotes in them are honoured
#   JAVA_HOME                  which Java (25 or newer); default: java on the PATH
#   UMASK                      permissions for new files; default 0027
#   POSTGRES_HOST, _PORT, _DB, _USER, _PASSWORD   the database (db, 5432, wikantik, wikantik, none)
#
# Files: writes logs/ and work/ beside CONF_DIR, and whatever your settings name. Changes nothing
# else, does not touch the database schema (that is bin/db/migrate.sh), and does not go to the
# background: the shell becomes the java process, so a SIGTERM reaches the wiki and it hands over
# cleanly.
#
# Exit codes: 2 for wrong arguments or a missing folder, else java's own (1 when the wiki did not
# start, for example because the port is taken).
set -euo pipefail

usage() { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; }
die() { echo "wikantik-run.sh: $*" >&2; exit 2; }

case "${1:-}" in -h|--help) usage; exit 0 ;; esac
[[ $# -ge 2 ]] || { usage >&2; exit 2; }
APP="$1"; CONF="$2"; shift 2

if [[ -f "${APP}" ]]; then
    command -v unzip >/dev/null || die "unzip is needed to unpack ${APP}"
    UNPACKED="${APP}.unpacked"
    # By content: a WAR's file date is the same in every build.
    SUM="$(sha256sum "${APP}" | cut -d' ' -f1)"
    if [[ "$(cat "${UNPACKED}/WEB-INF/.war-sha256" 2>/dev/null || true)" != "${SUM}" ]]; then
        rm -rf "${UNPACKED}" "${UNPACKED}.tmp"
        mkdir -p "${UNPACKED}.tmp"
        # Without the "java -jar" launcher, whose classes the wiki would serve as files.
        unzip -q "${APP}" -x 'org/springframework/boot/loader/*' -d "${UNPACKED}.tmp" || die "cannot unpack ${APP}"
        echo "${SUM}" > "${UNPACKED}.tmp/WEB-INF/.war-sha256"
        mv "${UNPACKED}.tmp" "${UNPACKED}"
    fi
    APP="${UNPACKED}"
fi
[[ -d "${APP}/WEB-INF/lib" ]] || die "${APP} is not an unpacked Wikantik WAR (no WEB-INF/lib)"
[[ -d "${CONF}" ]] || die "no settings folder ${CONF}"
APP="$(cd "${APP}" && pwd)"
CONF="$(cd "${CONF}" && pwd)"

if [[ -n "${JAVA_HOME:-}" ]]; then JAVA="${JAVA_HOME}/bin/java"; else JAVA=java; fi
command -v "${JAVA}" >/dev/null || die "no Java: ${JAVA}"

# As Tomcat's catalina.sh read them: the variables are shell words, quotes included.
set -f
eval "OPTIONS=( ${JAVA_OPTS:-} ${CATALINA_OPTS:-} )"
set +f
# Vector search needs this module.
[[ "${OPTIONS[*]-} $*" == *jdk.incubator.vector* ]] || OPTIONS+=( --add-modules=jdk.incubator.vector )

umask "${UMASK:-0027}"
exec "${JAVA}" \
    --add-opens=java.base/java.lang=ALL-UNNAMED \
    --add-opens=java.base/java.lang.reflect=ALL-UNNAMED \
    --add-opens=java.base/java.io=ALL-UNNAMED \
    --add-opens=java.base/java.util=ALL-UNNAMED \
    --add-opens=java.base/java.util.concurrent=ALL-UNNAMED \
    --add-opens=java.rmi/sun.rmi.transport=ALL-UNNAMED \
    --enable-native-access=ALL-UNNAMED \
    "-Dserver.tomcat.basedir=$(dirname "${CONF}")" \
    "${OPTIONS[@]}" "$@" \
    -cp "${CONF}:${APP}/WEB-INF/classes:${APP}/WEB-INF/lib/*" \
    com.wikantik.boot.WikantikApplication
