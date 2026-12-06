#!/usr/bin/env bash
# Tests for bin/compat-check.sh. `docker` and `curl` are stubs on PATH: no container
# starts, no network is reached, no database is touched. The stubs keep a tiny fake
# wiki (pages, one attachment, comments) so the script's writes can be read back.
#
# Stub switches (environment of the run): STUB_PULL_FAIL, STUB_BUILD_FAIL, STUB_NO_DOCKER,
# STUB_NEW_DIES, STUB_CORRUPT=page|attachment|comment, STUB_SMOKE_FAIL_OLD, STUB_OLD_LOG,
# STUB_NEW_LOG, STUB_LOGS_FAIL, STUB_HANG.
# Needs jq (the stub decodes the JSON the script sends). Run with </dev/null.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

[[ -f "${REPO_ROOT}/bin/compat-check.sh" ]] || fail "missing: bin/compat-check.sh"
command -v jq >/dev/null || fail "this test needs jq"

# ---- scratch repository: the script finds its repository from its own location ----
mk_repo() {   # mk_repo DIR [tag...]
    local r="$1"; shift
    mkdir -p "${r}/bin" "${r}/docker/db"
    cp "${REPO_ROOT}/bin/compat-check.sh" "${r}/bin/"
    cp "${REPO_ROOT}/bin/smoke-wiki.sh" "${r}/bin/"
    cp "${REPO_ROOT}/bin/compat-check.allow" "${r}/bin/" 2>/dev/null || : > "${r}/bin/compat-check.allow"
    cp "${REPO_ROOT}/docker-compose.yml" "${r}/"
    cp "${REPO_ROOT}/docker/db/001-init.sql" "${r}/docker/db/"
    echo "FROM scratch" > "${r}/Dockerfile"
    git -C "${r}" init -q
    git -C "${r}" config user.name t; git -C "${r}" config user.email t@example.invalid
    git -C "${r}" config commit.gpgsign false; git -C "${r}" config tag.gpgsign false
    git -C "${r}" add -A; git -C "${r}" commit -q -m init
    local t; for t in "$@"; do git -C "${r}" tag "${t}"; done
}
mk_repo "${TMP}/repo" v2.8.13 v2.9.0 v2.10.0 v3.0.0-rc1 vfoo
# HEAD moved on from those and is itself already tagged (a gate re-run after the tag was cut).
git -C "${TMP}/repo" commit -q --allow-empty -m next; git -C "${TMP}/repo" tag v2.11.0
mk_repo "${TMP}/onlyhead" v2.8.13
mk_repo "${TMP}/notag"
SCRIPT="${TMP}/repo/bin/compat-check.sh"
chmod +x "${SCRIPT}" "${TMP}/notag/bin/compat-check.sh" "${TMP}/onlyhead/bin/compat-check.sh" 2>/dev/null || true

# ---- stubs --------------------------------------------------------------------------
mkdir -p "${TMP}/stubs"
export STATE="${TMP}/state"

# A tiny legacy-builder image table: id -> parent, tags. `docker build` adds layers, `docker rmi`
# removes a tag, and an untagged image without children goes away together with its untagged parents.
cat > "${TMP}/stubs/imgdb" <<'PY'
#!/usr/bin/env python3
import json, os, sys
f = os.path.join(os.environ["STATE"], "images.json")
db = json.load(open(f)) if os.path.exists(f) else {}
def save(): json.dump(db, open(f, "w"))
def find(ref):
    if ref in db: return ref
    for i, v in db.items():
        if ref in v["tags"]: return i
    return None
def children(i): return [c for c, v in db.items() if v["parent"] == i]
def drop(i):
    while i and i in db and not db[i]["tags"] and not children(i):
        p = db[i]["parent"]; del db[i]; i = p
cmd = sys.argv[1]
if cmd == "seed":
    db.update({"b0b0b0b0b001": {"parent": "", "tags": ["base:1"]},
               "cac4ecac4e01": {"parent": "b0b0b0b0b001", "tags": []},
               "7a99ed7a9901": {"parent": "b0b0b0b0b001", "tags": ["other:tag"]}}); save()
elif cmd == "new":                      # new PARENT [TAG] -> prints the new id
    n = int(open(f + ".n").read()) if os.path.exists(f + ".n") else 1
    open(f + ".n", "w").write(str(n + 1)); i = "%012x" % (0xabc000000000 + n)
    db[i] = {"parent": sys.argv[2], "tags": sys.argv[3:4]}; save(); print(i)
elif cmd == "inspect":
    i = find(sys.argv[2]); 
    if i is None: sys.exit(1)
    print(len(db[i]["tags"]))
elif cmd == "rmi":
    ref = sys.argv[2]; i = find(ref)
    if i is None: sys.exit(1)
    if ref in db[i]["tags"]: db[i]["tags"].remove(ref)
    elif len(db[i]["tags"]) > 1 or children(i): sys.exit(1)   # several tags, or children: refused
    else: db[i]["tags"] = []                                  # one tag: `docker rmi ID` deletes it too
    drop(i); save()
elif cmd == "left":                     # ids and tags that were not there at the start
    for i in ("b0b0b0b0b001", "cac4ecac4e01", "7a99ed7a9901"):
        if i not in db: print("MISSING", i)
    for i, v in sorted(db.items()):
        if i not in ("b0b0b0b0b001", "cac4ecac4e01", "7a99ed7a9901") or v["tags"] not in (["base:1"], [], ["other:tag"]): print(i, v["tags"])
PY
chmod +x "${TMP}/stubs/imgdb"

cat > "${TMP}/stubs/docker" <<'STUB'
#!/usr/bin/env bash
echo "docker $*" >> "${STATE}/calls"
cmd="${1:-}"; shift || true
name_of() { local p=""; for a in "$@"; do [[ "$p" == "--name" ]] && { echo "$a"; return; }; p="$a"; done; }
case "${cmd}" in
    info) [[ -n "${STUB_NO_DOCKER:-}" ]] && exit 1; exit 0 ;;
    pull) [[ -n "${STUB_PULL_HANG:-}" && "$*" == *ghcr.io* ]] && sleep 5
          [[ -n "${STUB_PULL_FAIL:-}" && "$*" == *ghcr.io* ]] && { echo "pull access denied" >&2; exit 1; }; exit 0 ;;
    image) [[ "${1:-}" == inspect && "${2:-}" == -f ]] && { imgdb inspect "${4}"; exit $?; }; exit 0 ;;
    build)
        tag=""; p=""; forcerm=""; for a in "$@"; do [[ "$p" == "-t" ]] && tag="$a"; [[ "$a" == --force-rm ]] && forcerm=1; p="$a"; done
        [[ -n "${STUB_BUILD_FAIL:-}" ]] && { echo "build exploded" >&2; exit 1; }
        # the legacy builder's output: a FROM step, a cached step, one new layer that is running, the rest
        a="$(imgdb new b0b0b0b0b001)"
        c="c0$(printf '%010x' $((RANDOM * 32768 + RANDOM)))"; echo "${c}" >> "${STATE}/leftover_containers"
        echo "${c} sha256:b0b0b0b0b001$(printf '0%.0s' $(seq 1 52))" >> "${STATE}/container_image"
        printf 'Step 1/5 : FROM base\n ---> b0b0b0b0b001\nStep 2/5 : RUN cached\n ---> Using cache\n ---> cac4ecac4e01\n'
        printf 'Step 3/5 : RUN one\n ---> Running in %s\n ---> %s\n' "${c}" "${a}"
        printf 'Step 4/5 : RUN tagged-by-someone-else\n ---> 7a99ed7a9901\n'
        if [[ -n "${STUB_BUILD_FOREIGN:-}" ]]; then   # a step's own output that looks like a build container line
            echo "c0ffffffffff sha256:ffffffffffff$(printf '0%.0s' $(seq 1 52))" >> "${STATE}/container_image"
            echo "c0ffffffffff" > "${STATE}/foreign_containers"
            printf ' ---> Running in c0ffffffffff\n'
        fi
        if [[ -n "${STUB_BUILD_MIDFAIL:-}" ]]; then echo "step 5 failed" >&2; [[ -n "${forcerm}" ]] && sed -i "/^${c}$/d" "${STATE}/leftover_containers"; exit 1; fi
        if [[ -n "${STUB_BUILD_HANG:-}" ]]; then : > "${STATE}/hanging-build"; sleep 30; exit 1; fi
        sed -i "/^${c}$/d" "${STATE}/leftover_containers"
        b="$(imgdb new "${a}" "${tag}")"
        printf 'Step 5/5 : LABEL x\n ---> Running in c00000000000\n ---> %s\nSuccessfully built %s\nSuccessfully tagged %s\n' "${b}" "${b}" "${tag}"
        exit 0 ;;
    rmi)   [[ "$*" == *" -f"* || "$*" == "-f "* || "$*" == *--force* ]] && { echo "forced rmi" >&2; exit 99; }
           for n in "$@"; do [[ "$n" == -* ]] || imgdb rmi "${n}" || exit 1; done ;;
    network|volume)
        sub="${1:-}"; shift || true
        case "${sub}" in
            create) echo "${cmd} $1" >> "${STATE}/created"; echo "$1" ;;
            rm)     for n in "$@"; do [[ "$n" == -* ]] || echo "${cmd} ${n}" >> "${STATE}/removed"; done ;;
            *) echo "unexpected ${cmd} ${sub}" >&2; exit 99 ;;
        esac ;;
    create) echo "container $(name_of "$@")" >> "${STATE}/created"; echo "seed-id" ;;
    cp) exit 0 ;;
    run)
        n="$(name_of "$@")"; echo "container ${n}" >> "${STATE}/created"
        # created, then failed to start: the container exists and must still be cleaned up
        case "${n}:${STUB_RUN_FAIL:-}" in *-db-*:db|*-new-*:new|*-old-*:old) echo "cannot start" >&2; exit 1 ;; esac
        case "$*" in
            *pgvector*)         echo "up:db" >> "${STATE}/order" ;;
            *wikantik:compat-new*|*wikantik:gate-*) echo "up:new" >> "${STATE}/order" ;;
            *ghcr.io*)          echo "up:old" >> "${STATE}/order"; echo old > "${STATE}/phase" ;;
        esac
        echo "container-id" ;;
    port)  echo "127.0.0.1:40123" ;;
    exec)  exit 0 ;;
    inspect)
        if [[ "$*" == *"{{.Image}}"* ]]; then
            awk -v c="${*: -1}" '$1 == c { print $2; f=1 } END { exit !f }' "${STATE}/container_image" 2>/dev/null; exit $?
        elif [[ "$*" == *"-new-"* && -n "${STUB_NEW_DIES:-}" ]]; then echo false
        elif [[ "$*" == *"-new-"* && -f "${STATE}/stopped" && -z "${STUB_NOSTOP:-}" ]]; then echo false
        elif [[ "$*" == *"-old-"* && -n "${STUB_OLD_DIES:-}" ]]; then echo false
        else echo true; fi ;;
    logs)
        case "$*" in
            *"-old-"*) [[ -n "${STUB_LOGS_FAIL:-}" ]] && { echo "logs driver error" >&2; exit 1; }
                [[ -n "${STUB_OLD_LOG:-}" ]] && cat "${STUB_OLD_LOG}" || true ;;
            *"-new-"*) [[ -n "${STUB_NEW_LOG:-}" ]] && cat "${STUB_NEW_LOG}" || true ;;
            *) echo "database system is ready to accept connections" ;;
        esac ;;
    stop)  for n in "$@"; do [[ "$n" == -* || "$n" =~ ^[0-9]+$ ]] && continue
                [[ "$n" == *"-new-"* ]] && { echo "stop:new" >> "${STATE}/order"; : > "${STATE}/stopped"; }; done ;;
    rm)    for n in "$@"; do [[ "$n" == -* ]] && continue
                if [[ "${n}" =~ ^c0[0-9a-f]{10}$ ]]; then sed -i "/^${n}$/d" "${STATE}/leftover_containers" "${STATE}/foreign_containers" 2>/dev/null || true; else echo "container ${n}" >> "${STATE}/removed"; fi; done ;;
    *) echo "unexpected docker call: ${cmd} $*" >&2; exit 99 ;;
esac
STUB

cat > "${TMP}/stubs/curl" <<'STUB'
#!/usr/bin/env bash
method=GET; url=""; out=""; wcode=""; data=""; jar=""; form=""; usejar=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        -X) method="$2"; shift 2 ;;
        -o) out="$2"; shift 2 ;;
        -w) wcode=1; shift 2 ;;
        -d|--data|--data-binary) data="$2"; shift 2 ;;
        -F) [[ "$2" == file=@* ]] && form="$2"; method=POST; shift 2 ;;
        -c) jar="$2"; shift 2 ;;
        -b) usejar="$2"; shift 2 ;;
        -H|--max-time|-m) shift 2 ;;
        http*) url="$1"; shift ;;
        *) shift ;;
    esac
done
[[ "${data}" == "@-" ]] && data="$(cat)"
[[ -z "${data}" && "${method}" != GET ]] && data="$(cat 2>/dev/null </dev/null || true)"
path="${url#http://127.0.0.1:40123}"; path="${path#http://localhost:40123}"
p="${path%%\?*}"
echo "curl:${method}:${p}" >> "${STATE}/order"
echo "curl ${method} ${path}" >> "${STATE}/calls"
phase=new; [[ -f "${STATE}/phase" ]] && phase=old
code=200; body=""; skip=""
S="${STATE}/store"; mkdir -p "${S}"
corrupt() { [[ "${phase}" == old && "${STUB_CORRUPT:-}" == "$1" ]]; }
case "${method} ${p}" in
    "GET /api/health")
        [[ "${phase}" == old && -n "${STUB_OLD_UNHEALTHY:-}" ]] && { code=503; }
        if [[ -n "${STUB_HANG:-}" ]]; then : > "${STATE}/hanging"; sleep 5; fi
        [[ "${code}" == 200 ]] && body='{"status":"UP"}' ;;
    "GET /wiki/Main")        body='# Main' ;;
    "GET /api/changes")      body='[{"slug":"Main"}]' ;;
    "GET /api/search")
        if [[ "${phase}" == old && -n "${STUB_SMOKE_FAIL_OLD:-}" ]]; then code=500; else body='{"results":[{"name":"WikiOverview"}]}'; fi ;;
    "POST /api/auth/login")
        [[ "${phase}" == new && -n "${STUB_SIGN_FAIL_NEW:-}" ]] && { code=401; break_login=1; }
        pw="$(jq -r .password <<<"${data}")"
        if [[ -n "${break_login:-}" ]]; then body='{"error":true}'
        elif [[ -f "${STATE}/pwchanged" ]]; then
            [[ "${pw}" == "$(cat "${STATE}/pwchanged")" ]] || code=401
            body='{"success":true,"mustChangePassword":false}'
        else
            body='{"success":true,"mustChangePassword":true}'
        fi
        [[ -n "${jar}" ]] && echo "session" > "${jar}" ;;
    "PUT /api/auth/profile")
        jq -r .newPassword <<<"${data}" > "${STATE}/pwchanged"; body='{"success":true}' ;;
    "PUT /api/pages/"*)
        jq -r .content <<<"${data}" > "${S}/page.${p##*/}"; body='{"success":true}' ;;
    "GET /wiki/CompatNote")
        if corrupt page; then body="something else entirely"; else body="$(cat "${S}/page.CompatNote" 2>/dev/null || true)"; fi ;;
    "POST /api/attachments/"*)
        f="${form#file=@}"; f="${f%%;*}"; cp "${f}" "${S}/attachment"; body='{"success":true}' ;;
    "GET /api/attachments/"*)
        skip=1
        if corrupt attachment; then head -c 16 /dev/zero > "${out:-/dev/stdout}"
        else cp "${S}/attachment" "${out:-/dev/stdout}"; fi ;;
    "POST /api/comment-threads")
        jq -r .text <<<"${data}" > "${S}/comment"; body='{"id":"t1"}' ;;
    "GET /api/comment-threads")
        if corrupt comment; then body='[{"comments":[{"body":"not it"}]}]'
        else body="[{\"comments\":[{\"body\":\"$(cat "${S}/comment" 2>/dev/null || true)\"}]}]"; fi ;;
    *) body="" ;;
esac
if [[ -n "${wcode}" ]]; then
    if [[ -n "${out}" ]]; then [[ -n "${skip}" ]] || printf '%s' "${body}" > "${out}"; printf '%s' "${code}"
    else printf '%s\n%s' "${body}" "${code}"; fi
else
    [[ "${code}" -ge 400 ]] && exit 22
    if [[ -n "${out}" ]]; then printf '%s' "${body}" > "${out}"; elif [[ -n "${body}" ]]; then printf '%s\n' "${body}"; fi
fi
exit 0
STUB
chmod +x "${TMP}/stubs/docker" "${TMP}/stubs/curl"
export PATH="${TMP}/stubs:${PATH}"

# ---- helpers ------------------------------------------------------------------------
RC=0
run() {   # run [env VAR=val ...] -- args...   (env assignments before --)
    rm -rf "${STATE}"; mkdir -p "${STATE}"
    : > "${STATE}/calls"; : > "${STATE}/order"; : > "${STATE}/created"; : > "${STATE}/removed"; : > "${STATE}/leftover_containers"
    imgdb seed
    local envs=() a
    while [[ $# -gt 0 && "$1" != -- ]]; do envs+=("$1"); shift; done
    shift
    RC=0
    env COMPAT_HEALTH_TIMEOUT=4 COMPAT_POLL_INTERVAL=1 "${envs[@]}" "${SCRIPT}" "$@" \
        > "${STATE}/out" 2>&1 </dev/null || RC=$?
}
expect_rc() { [[ "${RC}" == "$1" ]] || { cat "${STATE}/out" >&2; fail "$2: exit ${RC}, expected $1"; }; }
in_order() {   # in_order PATTERN... : each pattern (ERE) appears, in this order, in the order log
    printf '%s\n' "$@" > "${STATE}/patterns"
    awk 'NR==FNR { pat[++cnt]=$0; next } { if (k<cnt && $0 ~ pat[k+1]) k++ } END { exit !(k==cnt) }' \
        "${STATE}/patterns" "${STATE}/order"
}
no_call() { ! grep -qE "$1" "${STATE}/calls"; }

# ---- 1. usage -------------------------------------------------------------------------
"${SCRIPT}" --help </dev/null > "${TMP}/help" 2>&1 || fail "--help must exit 0"
grep -q "Usage:" "${TMP}/help" || fail "--help prints no usage"
ok "--help exits 0 with usage"
rc=0; "${SCRIPT}" --bogus </dev/null >/dev/null 2>&1 || rc=$?
[[ "${rc}" == 2 ]] || fail "unknown argument exits ${rc}, expected 2"
rc=0; "${SCRIPT}" --from 2.8 </dev/null >/dev/null 2>&1 || rc=$?
[[ "${rc}" == 2 ]] || fail "malformed --from exits ${rc}, expected 2"
ok "bad arguments exit 2"

# ---- 2. no tag, no --from ----------------------------------------------------------------
SCRIPT="${TMP}/notag/bin/compat-check.sh"; run --
expect_rc 2 "no v* tag and no --from"
no_call "^docker (pull|build|run)" || fail "no tag: docker must not be used"
SCRIPT="${TMP}/onlyhead/bin/compat-check.sh"; run --
expect_rc 2 "the only v* tag points at HEAD"
no_call "^docker (pull|build|run)" || fail "only tag at HEAD: docker must not be used"
SCRIPT="${TMP}/repo/bin/compat-check.sh"
ok "no v* tag (or none but HEAD's own) and no --from exits 2 before touching docker"

# ---- 3. the previous image is pulled, always; a failed pull is exit 2 -------------------------
run --
expect_rc 0 "happy path (default tag)"
grep -q "^docker pull ghcr.io/jakefearsd/wikantik:2.10.0$" "${STATE}/calls" || fail "default --from must be the highest vX.Y.Z tag not at HEAD (2.10.0)"
ok "default previous version is the highest vX.Y.Z tag that does not point at HEAD"
run -- --from 2.8.13
expect_rc 0 "happy path (--from)"
grep -q "^docker pull ghcr.io/jakefearsd/wikantik:2.8.13$" "${STATE}/calls" || fail "--from not honoured"
ok "--from names the previous image"

run STUB_PULL_FAIL=1 -- --from 2.8.13
expect_rc 2 "pull failure"
no_call "^docker (run|build|create)" || fail "pull failure: nothing may start or build"
ok "an image that cannot be pulled exits 2, even when docker has it locally"

# ---- 4. phases in order -----------------------------------------------------------------------
run -- --from 2.8.13
expect_rc 0 "phase order run"
in_order '^up:db$' '^up:new$' \
         '^curl:PUT:/api/pages/CompatNote$' '^curl:POST:/api/attachments/CompatNote$' '^curl:POST:/api/comment-threads$' \
         '^curl:GET:/api/search$' '^stop:new$' '^up:old$' '^curl:GET:/api/search$' \
         '^curl:GET:/wiki/CompatNote$' '^curl:GET:/api/attachments/CompatNote/compat.bin$' '^curl:GET:/api/comment-threads$' \
         '^curl:PUT:/api/pages/CompatNote$' \
    || { cat "${STATE}/order" >&2; fail "phases out of order"; }
ok "phases run in order: new up, writes, smoke, stop, previous up, smoke, read-back, edit"
grep -q "^curl:POST:/api/auth/login$" "${STATE}/order" || fail "the check never signs in"
grep -q "^curl:PUT:/api/auth/profile$" "${STATE}/order" || fail "the forced password change is skipped"
ok "signs in and changes the forced password"

# ---- 5. read-back ------------------------------------------------------------------------------
for what in page attachment comment; do
    run STUB_CORRUPT="${what}" -- --from 2.8.13
    expect_rc 1 "read-back ${what}"
    grep -qi "${what}" "${STATE}/out" || fail "read-back ${what}: the report must name it"
done
ok "a failed read-back of page, attachment or comment exits 1 and says which"
run STUB_SMOKE_FAIL_OLD=1 -- --from 2.8.13
expect_rc 1 "smoke on previous"
ok "a failing smoke of the previous version exits 1"

# ---- 6. ERROR lines of the previous version ----------------------------------------------------
cat > "${TMP}/old-error.log" <<'LOG'
{"@timestamp":"2026-12-02T10:00:00.000Z","log.level":"INFO","message":"all well"}
{"@timestamp":"2026-12-02T10:00:01.000Z","log.level":"ERROR","message":"column users.shiny does not exist","log.logger":"com.wikantik.x"}
LOG
run STUB_OLD_LOG="${TMP}/old-error.log" -- --from 2.8.13
expect_rc 1 "disallowed ERROR"
grep -q "column users.shiny does not exist" "${STATE}/out" || fail "the disallowed ERROR line must be printed"
ok "an ERROR line not in the allow file prints and exits 1"

printf '%s\n' '# a reason' 'users\.shiny does not exist' > "${TMP}/repo/bin/compat-check.allow"
run STUB_OLD_LOG="${TMP}/old-error.log" -- --from 2.8.13
expect_rc 0 "allowed ERROR"
ok "an ERROR line matching the allow file does not fail"
printf '%s\n' '# a reason' 'unrelated pattern' '' '   ' '# another' > "${TMP}/repo/bin/compat-check.allow"
run STUB_OLD_LOG="${TMP}/old-error.log" -- --from 2.8.13
expect_rc 1 "comment and blank lines in the allow file match nothing"
: > "${TMP}/repo/bin/compat-check.allow"

run STUB_LOGS_FAIL=1 -- --from 2.8.13
expect_rc 2 "docker logs of the previous version fails"
grep -q "^COULD NOT RUN: .*log" "${STATE}/out" || fail "a failed docker logs must be named"
ok "a log of the previous version that cannot be read exits 2, not zero ERRORs"

run STUB_NEW_LOG="${TMP}/old-error.log" -- --from 2.8.13
expect_rc 0 "ERROR in the new version's log"
ok "ERROR lines of the new version are not judged"

# ---- 7. could not run --------------------------------------------------------------------------
run STUB_BUILD_FAIL=1 -- --from 2.8.13
expect_rc 2 "image build fails"
no_call "^docker run" || fail "build failure: nothing may start"
ok "a failed image build exits 2"
run STUB_NO_DOCKER=1 -- --from 2.8.13
expect_rc 2 "docker missing"
ok "docker unavailable exits 2"
run STUB_NEW_DIES=1 -- --from 2.8.13
expect_rc 2 "new build does not start"
grep -q "^curl:\(PUT\|POST\):/api/\(pages\|attachments\|comment-threads\)" "${STATE}/order" && fail "a write happened although the new build never came up"
grep -q "^up:old$" "${STATE}/order" && fail "the previous image must not start after a failed new start"
ok "a new build that never starts exits 2 before any write"

# ---- 7b. a ready-made new image (bin/run-tests.sh --all builds it once from the installed WAR) --------
run COMPAT_NEW_IMAGE=wikantik:gate-test -- --from 2.8.13
expect_rc 0 "a given new image"
no_call "^docker build" || fail "COMPAT_NEW_IMAGE: the script must not build"
grep -qE "^docker run .*wikantik:gate-test" "${STATE}/calls" || fail "COMPAT_NEW_IMAGE: the given image was not started"
grep -qE "^docker rmi .*wikantik:gate-test" "${STATE}/calls" && fail "COMPAT_NEW_IMAGE: the given image belongs to the caller and must not be removed"
in_order '^up:new$' '^up:old$' || fail "COMPAT_NEW_IMAGE: the new image must start before the previous one"
ok "COMPAT_NEW_IMAGE: the given image is used as the new build, never built and never removed"

# ---- 8. cleanup ----------------------------------------------------------------------------------
check_cleanup() {
    sort -u "${STATE}/created" > "${STATE}/created.u"; sort -u "${STATE}/removed" > "${STATE}/removed.u"
    [[ -s "${STATE}/created.u" || "${2:-}" == nothing-else ]] || fail "$1: nothing created?"
    diff -u "${STATE}/created.u" "${STATE}/removed.u" >&2 || fail "$1: removed set differs from created set"
    no_call "^docker (system|container prune|volume prune|network prune|image prune|compose)" || fail "$1: blanket cleanup used"
    grep -qE "^docker (volume|network) rm (.* )?(-f|--force)( |$)" "${STATE}/calls" && fail "$1: forced rm on volume/network" || true
    [[ -z "$(imgdb left)" ]] || { imgdb left >&2; fail "$1: images created by the run are left"; }
    [[ ! -s "${STATE}/leftover_containers" ]] || { cat "${STATE}/leftover_containers" >&2; fail "$1: build containers are left"; }
    grep -qE "^docker rmi (-f|--force)|^docker image prune" "${STATE}/calls" && fail "$1: forced image removal" || true
    grep -E "^(container|volume|network) " "${STATE}/created.u" | grep -vqE "wikantik-compat-|wikantik:compat-new-" && fail "$1: created a name without the compat prefix" || true
}
run -- --from 2.8.13; expect_rc 0 "cleanup, success"; check_cleanup success
run STUB_CORRUPT=page -- --from 2.8.13; expect_rc 1 "cleanup, failure"; check_cleanup failure
run STUB_NEW_DIES=1 -- --from 2.8.13; expect_rc 2 "cleanup, could not run"; check_cleanup "could not run"
for who in db new old; do
    run STUB_RUN_FAIL=${who} -- --from 2.8.13; expect_rc 2 "docker run of ${who} fails"; check_cleanup "run ${who} fails"
done
ok "a container that was created but failed to start is still removed"
run -- --from 2.8.13
grep -qE "^docker build .*-t wikantik:compat-new-[0-9a-f]+ " "${STATE}/calls" || fail "the image tag carries no run-unique suffix"
grep -qE "^docker build .*--target build .*-t wikantik:compat-build-[0-9a-f]+ " "${STATE}/calls" || fail "the build stage is not built under its own run-unique tag"
grep -E "^docker build" "${STATE}/calls" | grep -qv -- "--force-rm" && fail "docker build without --force-rm"
check_cleanup "images after success"
run STUB_BUILD_MIDFAIL=1 -- --from 2.8.13; expect_rc 2 "build fails midway"; check_cleanup "images after a failed build" nothing-else
rc=0
( rm -rf "${STATE}"; mkdir -p "${STATE}"; : > "${STATE}/calls"; : > "${STATE}/order"; : > "${STATE}/created"; : > "${STATE}/removed"; : > "${STATE}/leftover_containers"; imgdb seed
  COMPAT_HEALTH_TIMEOUT=30 COMPAT_POLL_INTERVAL=1 STUB_BUILD_HANG=1 setsid "${SCRIPT}" --from 2.8.13 > "${STATE}/out" 2>&1 </dev/null &
  pid=$!
  for _ in $(seq 1 100); do [[ -f "${STATE}/hanging-build" ]] && break; sleep 0.1; done
  [[ -f "${STATE}/hanging-build" ]] || { echo "script never reached the build" >&2; exit 1; }
  kill -TERM -- "-${pid}" 2>/dev/null || true
  wait "${pid}" 2>/dev/null || true ) || fail "build interrupt test could not run"
check_cleanup "images after an interrupted build" nothing-else
ok "stage and final image carry run-unique tags; success, a failed build and an interrupted build leave no image or build container"
ok "the trap removes exactly what the run created, on every exit"
# every name carries a suffix that differs between runs
run -- --from 2.8.13; cp "${STATE}/created" "${TMP}/c1"
run -- --from 2.8.13
! diff -q <(grep -v '^$' "${TMP}/c1" | sort) <(sort "${STATE}/created") >/dev/null || fail "two runs used identical names"
ok "names are unique per run"

( rm -rf "${STATE}"; mkdir -p "${STATE}"; : > "${STATE}/calls"; : > "${STATE}/order"; : > "${STATE}/created"; : > "${STATE}/removed"; : > "${STATE}/leftover_containers"; imgdb seed
  COMPAT_HEALTH_TIMEOUT=30 COMPAT_POLL_INTERVAL=1 STUB_HANG=1 setsid "${SCRIPT}" --from 2.8.13 > "${STATE}/out" 2>&1 </dev/null &
  pid=$!
  for _ in $(seq 1 100); do [[ -f "${STATE}/hanging" ]] && break; sleep 0.1; done
  [[ -f "${STATE}/hanging" ]] || { echo "script never reached the health wait" >&2; exit 1; }
  kill -TERM -- "-${pid}" 2>/dev/null || true
  wait "${pid}" 2>/dev/null || true ) || fail "signal test could not run"
check_cleanup "SIGTERM"
ok "an interrupted run still removes what it created"

# ---- 8b. the new build must be really stopped; the previous version failing -------------------------
run STUB_NOSTOP=1 -- --from 2.8.13
expect_rc 2 "new build still running"
grep -q "^up:old$" "${STATE}/order" && fail "the previous image started while the new build still ran"
ok "a new build that does not stop exits 2 and the previous image never starts"
run STUB_OLD_DIES=1 -- --from 2.8.13
expect_rc 1 "previous version stops at start"
grep -qE "^INCOMPATIBLE: .*previous version 2\.8\.13" "${STATE}/out" || fail "the INCOMPATIBLE line must name the previous version"
ok "a previous version that stops at start exits 1"
run STUB_OLD_UNHEALTHY=1 -- --from 2.8.13
expect_rc 1 "previous version never healthy"
grep -qE "^INCOMPATIBLE: .*previous version 2\.8\.13" "${STATE}/out" || fail "the INCOMPATIBLE line must name the previous version"
ok "a previous version that never reports UP exits 1"
run STUB_CORRUPT=page -- --from 2.8.13
expect_rc 1 "read-back names the version"
grep -qE "^INCOMPATIBLE: .*previous version 2\.8\.13" "${STATE}/out" || fail "the INCOMPATIBLE line must name the previous version"
run STUB_SIGN_FAIL_NEW=1 -- --from 2.8.13
expect_rc 1 "new-phase failure names the new build"
grep -qE "^INCOMPATIBLE: .* on the new build" "${STATE}/out" || fail "a new-phase failure must say the new build failed"
run STUB_PULL_HANG=1 COMPAT_PULL_TIMEOUT=1 -- --from 2.8.13
expect_rc 2 "pull hangs"
ok "a pull that hangs is cut off and exits 2"

# a line in a build's output that names a container the build did not make is left alone
run STUB_BUILD_FOREIGN=1 -- --from 2.8.13
expect_rc 0 "foreign container line"
grep -qx "c0ffffffffff" "${STATE}/foreign_containers" || fail "a container whose image is not in the build log was removed"
grep -q "rm -f -v c0ffffffffff" "${STATE}/calls" && fail "removal of a foreign container was attempted"
check_cleanup "foreign container"
ok "a build-log line naming a container whose image is not in the log is not removed"

# Ctrl-C / kill aimed at the script alone (not its process group) must end a running build promptly.
cat > "${TMP}/sigtest.py" <<'PY'
import os, signal, subprocess, sys, time
sig, script, state = getattr(signal, sys.argv[1]), sys.argv[2], sys.argv[3]
env = dict(os.environ, STUB_BUILD_HANG="1", COMPAT_HEALTH_TIMEOUT="30", COMPAT_POLL_INTERVAL="1")
def reset(): signal.signal(signal.SIGINT, signal.SIG_DFL)      # a background job starts with SIGINT ignored
p = subprocess.Popen([script, "--from", "2.8.13"], env=env, preexec_fn=reset, stdin=subprocess.DEVNULL,
                     stdout=open(os.path.join(state, "out"), "w"), stderr=subprocess.STDOUT)
for _ in range(100):
    if os.path.exists(os.path.join(state, "hanging-build")): break
    time.sleep(0.1)
else:
    p.kill(); sys.exit("script never reached the build")
t0 = time.time(); os.kill(p.pid, sig)                           # the script's own pid only
try: p.wait(timeout=10)
except subprocess.TimeoutExpired: p.kill(); sys.exit("did not exit within 10 s of the signal")
print("exited %d in %.1fs" % (p.returncode, time.time() - t0))
PY
for sg in SIGINT SIGTERM; do
    rm -rf "${STATE}"; mkdir -p "${STATE}"; : > "${STATE}/calls"; : > "${STATE}/order"; : > "${STATE}/created"; : > "${STATE}/removed"; : > "${STATE}/leftover_containers"; imgdb seed
    python3 "${TMP}/sigtest.py" "${sg}" "${SCRIPT}" "${STATE}" || { cat "${STATE}/out" >&2; fail "${sg} to the script's pid alone did not end the build promptly"; }
    check_cleanup "${sg} to the script only" nothing-else
done
ok "SIGINT and SIGTERM sent to the script's pid only end a running build within 10 s and leave nothing"

# ---- 8c. the allow file is validated before anything runs ----------------------------------------------
allow_case() {   # allow_case DESCRIPTION EXPECTED_RC LINE...
    local what="$1" want="$2"; shift 2
    printf '%s\n' "$@" > "${TMP}/repo/bin/compat-check.allow"
    run STUB_OLD_LOG="${TMP}/old-error.log" -- --from 2.8.13
    expect_rc "${want}" "${what}"
    if [[ "${want}" == 2 ]]; then
        no_call "^docker (pull|build|run)" || fail "${what}: nothing may be pulled, built or started"
    fi
}
allow_case "invalid regex" 2 '# why' 'a('
grep -qF 'a(' "${STATE}/out" || fail "the invalid entry must be named"
allow_case "empty-matching regex" 2 '# why' 'a|'
grep -qF 'a|' "${STATE}/out" || fail "the empty-matching entry must be named"
allow_case "entry without a comment" 2 'users\.shiny does not exist'
allow_case "entry after a blank line" 2 '# why' '' 'users\.shiny does not exist'
allow_case "valid entry" 0 '# why' 'users\.shiny does not exist'
: > "${TMP}/repo/bin/compat-check.allow"
ok "an invalid, empty-matching or uncommented allow entry exits 2 before anything runs"

# ---- 9. --keep ---------------------------------------------------------------------------------------
run -- --from 2.8.13 --keep
expect_rc 0 "--keep"
# the page-seeding helper container is removed as soon as it has copied the pages; nothing else may go
grep -v "^container wikantik-compat-seed-" "${STATE}/removed" && fail "--keep removed something besides the seeding helper"
while read -r kind n; do
    [[ "${n}" == wikantik-compat-seed-* ]] && continue
    grep -qF "${n}" "${STATE}/out" || fail "--keep did not print ${kind} ${n}"
done < <(sort -u "${STATE}/created")
grep -q "docker rmi wikantik:compat-new-[0-9a-f]* wikantik:compat-build-[0-9a-f]*\|docker rmi wikantik:compat-build-[0-9a-f]* wikantik:compat-new-[0-9a-f]*" "${STATE}/out" || fail "--keep must print the removal command for both image tags"
ok "--keep removes nothing and prints every name"

# ---- 10. no password in the output ----------------------------------------------------------------------
run -- --from 2.8.13
expect_rc 0 "password run"
pw="$(cat "${STATE}/pwchanged")"
[[ ${#pw} -ge 12 ]] || fail "the throwaway password is too short (${#pw})"
grep -qF "${pw}" "${STATE}/out" && fail "the password was printed"
grep -qF "${pw}" "${STATE}/calls" && fail "the password is on a command line"
ok "no password in the output or on a command line"

echo "ALL PASSED"
