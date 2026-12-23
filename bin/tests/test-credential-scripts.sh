#!/usr/bin/env bash
# Tests that helper scripts pass a value from a file or the command line on as data, never as code:
# trigger-rebuild-indexes.sh (login JSON), run-experiment-local.sh (shell variables), apply-privacy-policy.sh (sed
# replacement) and mcp_call.sh (JSON-RPC body); and that the scripts which need the local database or the wiki's
# files take them from .env, run/ and wikantik-war/target (the two one-shots and loadtest/seed-loadtest-data.sh). Each runs as a scratch copy inside a scratch repository root with
# stub curl, ssh and child scripts that record what they were given; nothing goes over the network. Every
# credential and address in here is made up; the real test.properties, .env and remote.env are never read.
# The tricky values hold = " \ $ ` | & / and, for the shell cases, a command substitution that would create a marker file.
# Usage: bin/tests/test-credential-scripts.sh   Output: one `ok:` line per case; the first failure exits 1.
# shellcheck disable=SC2016  # the stubs and expected values hold $ that must not expand
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "${d:?}"; done; return 0; }
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

new_root() { local d; d="$(mktemp -d)"; TMPS+=("${d}"); mkdir -p "${d}/bin" "${d}/shim"; echo "${d}"; }
# A made-up password holding every character that has a meaning to JSON, sed or the shell.
# shellcheck disable=SC2016
TRICKY='pa=ss"w\o$HOME`id`|&/$(touch MARKER)#x'

# --- 64: trigger-rebuild-indexes.sh sends the full password, as valid JSON ---
R="$(new_root)"
cp "${REPO_ROOT}/bin/trigger-rebuild-indexes.sh" "${R}/bin/"
printf 'test.user.login=fake"user\ntest.user.password=%s\n' "${TRICKY}" > "${R}/test.properties"
cat > "${R}/shim/curl" <<STUB
#!/bin/bash
while [ \$# -gt 0 ]; do
  case "\$1" in -d) printf '%s' "\$2" > "${R}/login.json"; shift ;; -o) out="\$2"; shift ;; -w) shift ;; esac
  shift
done
[ -n "\${out:-}" ] && : > "\${out}"
printf 200
STUB
chmod +x "${R}/shim/curl" "${R}/bin/trigger-rebuild-indexes.sh"
PATH="${R}/shim:${PATH}" "${R}/bin/trigger-rebuild-indexes.sh" status >/dev/null 2>&1 || true
[[ -s "${R}/login.json" ]] || fail "trigger-rebuild-indexes.sh sent no login body"
got="$(python3 -I -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["username"]+"\n"+d["password"], end="")' "${R}/login.json" 2>&1)" \
    || fail "the login body is not valid JSON: $(cat "${R}/login.json")"
[[ "${got}" == $'fake"user\n'"${TRICKY}" ]] || fail "the login body does not carry the credentials unchanged: ${got}"
ok "trigger-rebuild-indexes.sh sends the whole password, JSON-escaped"

# --- 65: run-experiment-local.sh hands the credentials on as data, never runs them ---
# .env holds the database password, single-quoted so that sourcing it gives the text back.
env_line() { printf "%s='%s'\n" "$1" "${2//\'/\'\\\'\'}"; }
R="$(new_root)"
cp "${REPO_ROOT}/bin/run-experiment-local.sh" "${R}/bin/"
pw="${TRICKY//MARKER/${R}/pwned}"
dbpw="db'${pw}"
{ env_line POSTGRES_PASSWORD "${dbpw}"; echo 'UNRELATED_SETTING=leak'; } > "${R}/.env"
printf '# a comment\ntest.user.login=tb\ntest.user.password=%s\n' "${pw}" > "${R}/test.properties"
printf '#!/bin/bash\nprintf "%%s" "$WIKI_PASSWORD" > "%s/seen-password"\nprintf "%%s" "$WIKI_USER" > "%s/seen-user"\nprintf "%%s" "$DB_PASSWORD" > "%s/seen-db"\nprintf "%%s" "${UNRELATED_SETTING:-}" > "%s/seen-other"\n' "${R}" "${R}" "${R}" "${R}" > "${R}/bin/run-embedding-experiment.sh"
chmod +x "${R}/bin/"*.sh
rc=0; env -u UNRELATED_SETTING "${R}/bin/run-experiment-local.sh" >"${R}/out" 2>&1 || rc=$?
[[ ! -e "${R}/pwned" ]] || fail "the password was run as shell code (marker file created)"
[[ "${rc}" == 0 ]] || fail "run-experiment-local.sh failed (rc=${rc}): $(cat "${R}/out")"
[[ "$(cat "${R}/seen-password")" == "${pw}" ]] || fail "the child got a different password: $(cat "${R}/seen-password")"
[[ "$(cat "${R}/seen-user")" == "tb" ]] || fail "the child got a different user"
[[ "$(cat "${R}/seen-db")" == "${dbpw}" ]] || fail "the child got a different DB password than .env holds"
[[ -z "$(cat "${R}/seen-other")" ]] || fail "another variable of .env reached the child"
! grep -qF "${dbpw}" "${R}/out" || fail "the DB password was printed"
ok "run-experiment-local.sh passes the credentials on unchanged and runs nothing"

# --- 68: the one-shots take the password from .env; reconcile reads the console log of run/ ---
for name in null_out_empty_user_attributes reconcile_page_canonical_ids; do
    R="$(new_root)"
    mkdir -p "${R}/bin/db/one-shots" "${R}/run/logs"
    cp "${REPO_ROOT}/bin/db/one-shots/${name}.sh" "${R}/bin/db/one-shots/"
    env_line POSTGRES_PASSWORD "${TRICKY//MARKER/${R}/pwned}" > "${R}/.env"
    printf "WARN x WHERE canonical_id='01ARZ3NDEKTSV4RRFFQ69G5FAV' AND current_slug='StalePage' x\n" > "${R}/run/logs/wikantik.out"
    printf '#!/bin/bash\nprintf "%%s" "$PGPASSWORD" > "%s/seen-db"\n' "${R}" > "${R}/shim/psql"
    chmod +x "${R}/shim/psql"
    rc=0; env -u PGPASSWORD PATH="${R}/shim:${PATH}" bash "${R}/bin/db/one-shots/${name}.sh" >"${R}/out" 2>&1 </dev/null || rc=$?
    [[ "${rc}" == 0 ]] || fail "${name}.sh failed (rc=${rc}): $(cat "${R}/out")"
    [[ ! -e "${R}/pwned" ]] || fail "${name}.sh ran the password as shell code"
    [[ "$(cat "${R}/seen-db" 2>/dev/null)" == "${TRICKY//MARKER/${R}/pwned}" ]] || fail "${name}.sh did not give psql the password of .env"
    ! grep -qF 'pa=ss' "${R}/out" || fail "${name}.sh printed the password"
    [[ "${name}" != reconcile_page_canonical_ids ]] || grep -qF 'current_slug=StalePage' "${R}/out" \
        || fail "reconcile did not read run/logs/wikantik.out by default: $(cat "${R}/out")"
    ok "${name}.sh takes the password from .env"
done

# --- 69: seed-loadtest-data.sh takes the password from .env and the libraries from the WAR ---
for lib in run/Wikantik.war.unpacked/WEB-INF/lib wikantik-war/target/Wikantik/WEB-INF/lib; do
    R="$(new_root)"
    mkdir -p "${R}/loadtest" "${R}/wikantik-util/target" "${R}/${lib}"
    cp "${REPO_ROOT}/loadtest/seed-loadtest-data.sh" "${R}/loadtest/"
    touch "${R}/wikantik-util/target/wikantik-util-1.jar" "${R}/${lib}/bcrypt-1.jar" "${R}/${lib}/bytes-1.jar"
    env_line POSTGRES_PASSWORD "${TRICKY//MARKER/${R}/pwned}" > "${R}/.env"
    printf 'test.user.password=tp\ntest.api.key=k\n' > "${R}/test.properties"
    printf '#!/bin/bash\nprintf "%%s" "$2" > "%s/classpath"\necho HASH\n' "${R}" > "${R}/shim/java"
    printf '#!/bin/bash\nprintf "%%s" "$PGPASSWORD" > "%s/seen-db"\ncat >/dev/null\n' "${R}" > "${R}/shim/psql"
    chmod +x "${R}/shim/"*
    rc=0; env -u POSTGRES_PASSWORD -u POSTGRES_USER -u POSTGRES_DB HOME="${R}" PATH="${R}/shim:${PATH}" \
        bash "${R}/loadtest/seed-loadtest-data.sh" >"${R}/out" 2>&1 </dev/null || rc=$?
    [[ "${rc}" == 0 ]] || fail "seed-loadtest-data.sh failed with libraries in ${lib} (rc=${rc}): $(cat "${R}/out")"
    [[ ! -e "${R}/pwned" ]] || fail "seed-loadtest-data.sh ran the password as shell code"
    [[ "$(cat "${R}/seen-db")" == "${TRICKY//MARKER/${R}/pwned}" ]] || fail "seed-loadtest-data.sh changed the password of .env"
    [[ "$(cat "${R}/classpath")" == *"${R}/${lib}/bcrypt-1.jar"*"${R}/${lib}/bytes-1.jar"* ]] \
        || fail "seed-loadtest-data.sh did not use the libraries in ${lib}: $(cat "${R}/classpath")"
    ok "seed-loadtest-data.sh: password from .env, libraries from ${lib}"
done

# --- 66: apply-privacy-policy.sh writes the contact address as text ---
R="$(new_root)"
mkdir -p "${R}/docs/wikantik-pages" "${R}/tmp"
cp "${REPO_ROOT}/bin/apply-privacy-policy.sh" "${R}/bin/"
printf -- '---\ndate: 2026-01-01\n---\nBody (mailto:old@example.invalid)\n' > "${R}/docs/wikantik-pages/PrivacyPolicy.md"
printf -- '---\ndate: 2026-02-02\n---\nWrite to {{CONTACT_EMAIL}} please.\n' > "${R}/draft.md"
printf 'REMOTE_USER=u\nREMOTE_HOST=prod.invalid\nREMOTE_PAGES_DIR=/pages\n' > "${R}/remote.env"
printf '#!/bin/sh\necho "old text"\n' > "${R}/shim/ssh"
printf '#!/bin/bash\nwhile [[ "$1" == --* ]]; do shift; done\ncp "$2/PrivacyPolicy.md" "%s/pushed.md"\n' "${R}" > "${R}/bin/remote.sh"
chmod +x "${R}/shim/ssh" "${R}/bin/"*.sh
addr='a&b\c/d|e@example.invalid'
rc=0; PATH="${R}/shim:${PATH}" TMPDIR="${R}/tmp" "${R}/bin/apply-privacy-policy.sh" --dry-run --yes "${R}/draft.md" "${addr}" >"${R}/out" 2>&1 || rc=$?
[[ "${rc}" == 0 ]] || fail "apply-privacy-policy.sh failed (rc=${rc}): $(cat "${R}/out")"
grep -qF "Write to ${addr} please." "${R}/pushed.md" || fail "the address was altered by sed: $(cat "${R}/pushed.md")"
ok "apply-privacy-policy.sh writes an address with & \\ / | unchanged"

# --- 67: mcp_call.sh builds a valid JSON-RPC body from a tool name with a quote in it ---
R="$(new_root)"
cp "${REPO_ROOT}/bin/mcp_call.sh" "${R}/bin/"
printf '#!/bin/bash\nwhile [ $# -gt 0 ]; do [ "$1" = -d ] && printf "%%s" "$2" > "%s/body.json"; shift; done\n' "${R}" > "${R}/shim/curl"
chmod +x "${R}/shim/curl"
PATH="${R}/shim:${PATH}" "${R}/bin/mcp_call.sh" sess 'to"ol\x' '{"a":1}' 7 >/dev/null
got="$(python3 -I -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["params"]["name"], d["params"]["arguments"]["a"], d["id"])' "${R}/body.json" 2>&1)" \
    || fail "the request body is not valid JSON: $(cat "${R}/body.json")"
[[ "${got}" == 'to"ol\x 1 7' ]] || fail "the request body carries other values: ${got}"
ok "mcp_call.sh escapes the tool name in the JSON-RPC body"
