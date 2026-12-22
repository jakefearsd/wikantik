#!/usr/bin/env bash
# Tests for bin/prune-releases.sh. `docker` is a stub over a flat table of image rows under $STATE (no daemon).
# The stub imitates `images` (listing by repository, and the dangling listing, which it only answers when scoped by
# the source label), `image inspect` (id by repo:tag, creation time by id), `ps -aq` + `inspect` (the images that
# containers use) and `rmi` (logs each removal; fails for refs in $STATE/refuse). It treats any forced `rmi`,
# an unscoped dangling listing and any other docker call as a test failure (exit 99). It does not model layers or the
# real `rmi` refusal of an image that a container uses.
# Each case runs the script (also piped to `bash -s`, as remote.sh does) and compares the sorted list of removals.
# The last check reads Dockerfile: every stage must carry the source label the script filters untagged builds on.
# Usage: bin/tests/test-prune-releases.sh   Output: one `ok:` line per case; the first failure exits 1.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="${REPO_ROOT}/bin/prune-releases.sh"
TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

mkdir -p "${TMP}/bin"
export STATE="${TMP}/state"
# images: "ID REPO TAG CREATED"; used: one image ID per container; labelled: untagged IDs carrying our label;
# rmi.log: every removal attempted; refuse: refs rmi must fail on.
cat > "${TMP}/bin/docker" <<'STUB'
#!/usr/bin/env bash
case "$1 ${2:-}" in
    "images "*)
        if [[ "$*" == *dangling=true* ]]; then
            [[ "$*" == *"label=org.opencontainers.image.source=https://github.com/jakefearsd/wikantik"* ]] \
                || { echo "unscoped dangling listing" >&2; exit 99; }
            cat "${STATE}/labelled"
        else
            repo="${*: -1}"
            awk -v r="${repo}" '$2 == r { print $1, $2, $3 }' "${STATE}/images"
        fi ;;
    "image inspect")
        ref="${*: -1}"
        case "$*" in
            *.Created*) awk -v i="${ref}" '$1 == i { print $4; f=1; exit } END { exit !f }' "${STATE}/images" ;;
            *) awk -v x="${ref}" '$2 ":" $3 == x { print $1; f=1; exit } END { exit !f }' "${STATE}/images" ;;
        esac ;;
    "ps -aq") [[ -e "${STATE}/ps-fails" ]] && exit 1; awk '{ print "c" NR }' "${STATE}/used" ;;
    "inspect "*) cat "${STATE}/used" ;;
    "rmi "*)
        [[ "$*" == *" -f"* || "$*" == *--force* ]] && { echo "forced removal" >&2; exit 99; }
        echo "${*: -1}" >> "${STATE}/rmi.log"
        ! grep -qxF "${*: -1}" "${STATE}/refuse" ;;
    *) echo "unexpected docker call: $*" >&2; exit 99 ;;
esac
STUB
chmod +x "${TMP}/bin/docker"
export PATH="${TMP}/bin:${PATH}"

GHCR=ghcr.io/jakefearsd/wikantik
reset() { rm -rf "${STATE}"; mkdir -p "${STATE}"; : > "${STATE}/images"; : > "${STATE}/used"
          : > "${STATE}/labelled"; : > "${STATE}/refuse"; : > "${STATE}/rmi.log"; }
img()   { echo "sha256:$1 $2 $3 2026-11-$4T00:00:00Z" >> "${STATE}/images"; }
removed() { LC_ALL=C sort "${STATE}/rmi.log" | tr '\n' ' ' | sed 's/ $//'; }
expect_removed() { [[ "$(removed)" == "$1" ]] || fail "$2: expected removed [$1], got [$(removed)]"; ok "$2"; }
five_releases() {
    img e wikantik 2.8.13 29; img e wikantik latest 29
    img d wikantik 2.8.12 27; img d wikantik rollback 27
    img c wikantik 2.8.11 26; img b wikantik 2.8.10 25; img a wikantik 2.8.9 24
    echo sha256:e > "${STATE}/used"
}

reset; five_releases; bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.10 wikantik:2.8.9" "keeps current + rollback + one more (two backups)"

reset; five_releases; bash "${SCRIPT}" --keep 1 >/dev/null
expect_removed "wikantik:2.8.10 wikantik:2.8.11 wikantik:2.8.9" "--keep 1 keeps only the rollback target"

reset; five_releases; bash "${SCRIPT}" --dry-run >/dev/null
expect_removed "" "--dry-run removes nothing"

# Piped over ssh: the remote's own bin/ is only refreshed by bootstrap.
reset; five_releases; bash -s -- --keep 2 < "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.10 wikantik:2.8.9" "works when piped to bash -s"

# After `rollback --to 2.8.9`: oldest is current and running, and must survive.
reset; img e wikantik 2.8.13 29; img e wikantik rollback 29; img d wikantik 2.8.12 27; img c wikantik 2.8.11 26
img a wikantik 2.8.9 24; img a wikantik latest 24; echo sha256:a > "${STATE}/used"
bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.11" "an old image that is current is never removed"

reset; five_releases; echo sha256:a >> "${STATE}/used"; bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.10" "an image any container uses is never removed"

# remote.sh deploy --pull leaves registry tags; the old rule never looked at them.
reset; five_releases; img b "${GHCR}" 2.8.10 25; img e "${GHCR}" 2.8.13 29; img z "${GHCR}" latest 20
bash "${SCRIPT}" --image wikantik --image "${GHCR}" >/dev/null
expect_removed "${GHCR}:2.8.10 ${GHCR}:latest wikantik:2.8.10 wikantik:2.8.9" "prunes registry tags; a stale registry :latest is not protected"

# Snapshot and base-image-labelled tags never matched X.Y.Z, so they were kept forever.
reset; five_releases; img n wikantik 2.8.0-SNAPSHOT 10; img o wikantik 26.04 09; bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.0-SNAPSHOT wikantik:2.8.10 wikantik:2.8.9 wikantik:26.04" "prunes tags that are not X.Y.Z"

# Same image under two tags is one backup, not two.
reset; five_releases; img d wikantik extra 27; bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.10 wikantik:2.8.9" "counts images, not tags"

# Blue/green slot images are in use by name; the daemon may be down, so they are protected by tag too.
reset; five_releases; img s1 wikantik blue 10; img s2 wikantik green 11; bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.10 wikantik:2.8.9" "wikantik:blue and wikantik:green are never removed"

reset; five_releases; img y postgres 18 01; img x ghcr.io/jakefearsd/pressroom 0.1.0 01; bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:2.8.10 wikantik:2.8.9" "never touches another project's images"

reset; five_releases; printf 'sha256:u1\nsha256:e\n' > "${STATE}/labelled"; bash "${SCRIPT}" >/dev/null
expect_removed "sha256:u1 wikantik:2.8.10 wikantik:2.8.9" "removes untagged Wikantik builds, but not one in use"

reset; five_releases; img b "${GHCR}" '<none>' 25; bash "${SCRIPT}" --image wikantik --image "${GHCR}" >/dev/null
expect_removed "sha256:b wikantik:2.8.10 wikantik:2.8.9" "a re-pushed registry tag (<none>) is removed by ID"

# No idea what is current => remove nothing.
reset; img b wikantik 2.8.10 25; img a wikantik 2.8.9 24
rc=0; bash "${SCRIPT}" >/dev/null 2>&1 || rc=$?
[[ ${rc} -eq 1 ]] || fail "no current image should exit 1, got ${rc}"
expect_removed "" "refuses when there is no :latest or :staging"

# Cannot list containers => cannot know what is in use => remove nothing.
reset; five_releases; : > "${STATE}/ps-fails"
rc=0; bash "${SCRIPT}" >/dev/null 2>&1 || rc=$?
[[ ${rc} -ne 0 ]] || fail "a failed container listing should not exit 0"
expect_removed "" "refuses when containers cannot be listed"

reset; img b wikantik staging 25; img a wikantik old1 20; img c wikantik old2 21; img d wikantik old3 22
bash "${SCRIPT}" >/dev/null
expect_removed "wikantik:old1" ":staging counts as the current image"

reset; five_releases; echo wikantik:2.8.10 > "${STATE}/refuse"
rc=0; out="$(bash "${SCRIPT}" 2>&1)" || rc=$?
[[ ${rc} -eq 1 ]] || fail "a refused removal should exit 1, got ${rc}"
grep -q "WARN.*wikantik:2.8.10" <<<"${out}" || fail "a refused removal was not reported: ${out}"
expect_removed "wikantik:2.8.10 wikantik:2.8.9" "a refused removal is reported and the rest continues"

for bad in x -1 ''; do
    reset; five_releases; rc=0; bash "${SCRIPT}" --keep "${bad}" >/dev/null 2>&1 || rc=$?
    [[ ${rc} -eq 2 ]] || fail "--keep '${bad}' should exit 2, got ${rc}"
done
expect_removed "" "a malformed --keep is a usage error"

reset; five_releases; rc=0; timeout 10 bash "${SCRIPT}" --bogus >/dev/null 2>&1 || rc=$?
[[ ${rc} -eq 2 ]] || fail "an unknown argument should exit 2, got ${rc}"
expect_removed "" "an unknown argument is a usage error and removes nothing"

# Untagged builds are only prunable if every stage carries the label the script filters on.
stages="$(grep -c '^FROM ' "${REPO_ROOT}/Dockerfile")"
labels="$(grep -c '^LABEL org.opencontainers.image.source="https://github.com/jakefearsd/wikantik"$' "${REPO_ROOT}/Dockerfile")"
[[ "${stages}" -eq "${labels}" ]] || fail "Dockerfile has ${stages} stages but ${labels} source labels"
ok "every Dockerfile stage carries the source label"
