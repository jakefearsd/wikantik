#!/usr/bin/env bash
#
# prune-releases.sh — delete old Wikantik images from this host's Docker daemon.
#
# bin/remote.sh runs it after every deploy, on the target (piped over ssh, so the
# target never runs a stale copy) and on the machine that shipped the image. The
# CI deploy workflows run it too. Safe to run by hand.
#
# Kept:
#   - the current image: wikantik:latest (or wikantik:staging)
#   - KEEP backups (default 2): wikantik:rollback, then the newest other images
#   - blue/green slot images: wikantik:blue and wikantik:green (never a backup slot)
#   - every image that any container uses, running or stopped
# Removed: every other image of the named repositories, whatever its tag looks
# like, plus untagged builds that carry Wikantik's source label.
#
# Images are counted by ID, so one image under several tags is one backup. Nothing
# is ever removed by force, other repositories are never looked at, and there is
# no blanket `docker image prune`: the production host runs other products.
#
# Usage: bin/prune-releases.sh [--keep N] [--image REPO]... [--dry-run]
#   --image REPO   repository to prune (default: wikantik). Repeatable. Only the
#                  first one's :latest, :staging and :rollback are protected.
#
# Exit codes: 0 done · 1 refused, or something could not be removed · 2 usage error
set -euo pipefail

SOURCE_LABEL="org.opencontainers.image.source=https://github.com/jakefearsd/wikantik"
KEEP=2
DRY_RUN=0
IMAGES=()

while [[ $# -gt 0 ]]; do
    case "$1" in
        --keep)    KEEP="${2:-}"; shift 2 || { echo "prune-releases.sh: --keep needs a number." >&2; exit 2; } ;;
        --image)   [[ -n "${2:-}" ]] || { echo "prune-releases.sh: --image needs a repository." >&2; exit 2; }
                   IMAGES+=("$2"); shift 2 ;;
        --dry-run) DRY_RUN=1; shift ;;
        -h|--help) awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; exit 0 ;;
        *) echo "prune-releases.sh: unknown argument: $1" >&2; exit 2 ;;
    esac
done
[[ "${KEEP}" =~ ^[0-9]+$ ]] || { echo "prune-releases.sh: --keep '${KEEP}' is not a number." >&2; exit 2; }
(( ${#IMAGES[@]} )) || IMAGES=(wikantik)
PRIMARY="${IMAGES[0]}"

image_id() { docker image inspect -f '{{.Id}}' "$1" 2>/dev/null || true; }

declare -A keep=()

current=0
for tag in latest staging; do
    id="$(image_id "${PRIMARY}:${tag}")"
    if [[ -n "${id}" ]]; then keep["${id}"]=1; current=1; fi
done
if [[ ${current} -eq 0 ]]; then
    echo "prune-releases.sh: no ${PRIMARY}:latest or ${PRIMARY}:staging here; refusing to guess what is current." >&2
    exit 1
fi

# Blue/green slot images are referenced by tag from the compose overlay; keep them
# even when no container uses them yet (a deploy tags the image before starting the slot).
for tag in blue green; do
    id="$(image_id "${PRIMARY}:${tag}")"
    if [[ -n "${id}" ]]; then keep["${id}"]=1; fi
done

backups=0
id="$(image_id "${PRIMARY}:rollback")"
if [[ -n "${id}" && -z "${keep[${id}]:-}" ]]; then keep["${id}"]=1; backups=1; fi

# Images in use never go, and never take a backup slot. Plain assignments, so that
# set -e stops here, before any removal, if the daemon cannot list containers.
containers="$(docker ps -aq)"
if [[ -n "${containers}" ]]; then
    # shellcheck disable=SC2086  # word splitting wanted: one ID per container
    used="$(docker inspect -f '{{.Image}}' ${containers})"
    while read -r id; do keep["${id}"]=1; done <<<"${used}"
fi

# "ID REPO TAG", one line per tag.
refs=""
for repo in "${IMAGES[@]}"; do
    refs+="$(docker images --no-trunc --format '{{.ID}} {{.Repository}} {{.Tag}}' "${repo}")"$'\n'
done

# Fill the remaining backup slots, newest build first. Build time rather than
# version order: it also ranks snapshots and images with no X.Y.Z tag.
by_age="$(while read -r id _ tag; do
    [[ -n "${id}" && "${tag}" != "<none>" ]] || continue
    printf '%s %s\n' "$(docker image inspect -f '{{.Created}}' "${id}")" "${id}"
done <<<"${refs}" | LC_ALL=C sort -ru)"
while read -r _ id; do
    [[ -n "${id}" && -z "${keep[${id}]:-}" ]] || continue
    (( backups < KEEP )) || break
    keep["${id}"]=1
    backups=$((backups + 1))
done <<<"${by_age}"

removed=0 failed=0
remove() {
    if [[ ${DRY_RUN} -eq 1 ]]; then echo "[dry-run] docker rmi $1"; return; fi
    if docker rmi "$1" >/dev/null; then
        removed=$((removed + 1))
    else
        echo "prune-releases.sh: WARN could not remove $1" >&2
        failed=1
    fi
}

while read -r id repo tag; do
    [[ -n "${id}" && -z "${keep[${id}]:-}" ]] || continue
    if [[ "${tag}" == "<none>" ]]; then remove "${id}"; else remove "${repo}:${tag}"; fi
done <<<"${refs}"

untagged="$(docker images -q --no-trunc --filter dangling=true --filter "label=${SOURCE_LABEL}" | sort -u)"
while read -r id; do
    [[ -n "${id}" && -z "${keep[${id}]:-}" ]] || continue
    remove "${id}"
done <<<"${untagged}"

echo "prune-releases.sh: kept the current image and ${backups} backup(s); removed ${removed} old image reference(s)."
exit "${failed}"
