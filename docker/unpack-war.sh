#!/bin/sh
#
# unpack-war.sh - unpack Wikantik.war for the container image: OUT/libs (the third-party libraries, which rarely
# change) and OUT/app (the rest), copied over each other into one folder as two image layers.
#
# Usage: unpack-war.sh WAR OUT     Called by the Dockerfile and by bin/run-tests.sh. OUT is created, and must not exist.
#
# Leaves out org/springframework/boot/loader (the "java -jar" launcher): the wiki would serve its classes as files.
set -eu
[ $# -eq 2 ] || { sed -n '3,8s/^# \{0,1\}//p' "$0" >&2; exit 2; }
WAR="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
[ ! -e "$2" ] || { echo "unpack-war.sh: $2 already exists" >&2; exit 2; }
mkdir -p "$2/app" "$2/libs/WEB-INF/lib"
cd "$2/app"
jar xf "${WAR}"
rm -r org/springframework/boot/loader
rmdir org/springframework/boot org/springframework org
for jar in WEB-INF/lib/*.jar; do
    case "${jar}" in
        WEB-INF/lib/wikantik-*) ;;
        *) mv "${jar}" ../libs/WEB-INF/lib/ ;;
    esac
done
