#!/bin/bash
# Back up the wikantik-data Docker volume to ./wikantik-backup.tar.gz in the current directory.
#
# Usage: bin/bkupcmd.sh [-h|--help]
#
# Runs a throwaway busybox container that tars /var/wikantik (the volume's mount point)
# into the current directory, overwriting any existing wikantik-backup.tar.gz. The volume
# is read, not changed. Needs a local docker daemon; the exit status is docker's.
case "${1:-}" in -h|--help)
  sed -n '2,8p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
esac
docker run --rm --mount source=wikantik-data,target=/var/wikantik -v "$(pwd)":/backup busybox tar -czvf /backup/wikantik-backup.tar.gz /var/wikantik
