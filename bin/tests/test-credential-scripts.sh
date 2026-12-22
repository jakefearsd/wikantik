#!/usr/bin/env bash
# Tests that four helper scripts pass a value from a file or the command line on as data, never as code:
# trigger-rebuild-indexes.sh (login JSON), run-experiment-local.sh (shell variables), apply-privacy-policy.sh (sed
# replacement) and mcp_call.sh (JSON-RPC body). Each runs as a scratch copy inside a scratch repository root with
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
R="$(new_root)"
mkdir -p "${R}/tomcat/tomcat-11/conf/Catalina/localhost"
cp "${REPO_ROOT}/bin/run-experiment-local.sh" "${R}/bin/"
printf '<Resource password="d&amp;b&quot;"/>\n' > "${R}/tomcat/tomcat-11/conf/Catalina/localhost/ROOT.xml"
pw="${TRICKY//MARKER/${R}/pwned}"
printf '# a comment\ntest.user.login=tb\ntest.user.password=%s\n' "${pw}" > "${R}/test.properties"
printf '#!/bin/bash\nprintf "%%s" "$WIKI_PASSWORD" > "%s/seen-password"\nprintf "%%s" "$WIKI_USER" > "%s/seen-user"\nprintf "%%s" "$DB_PASSWORD" > "%s/seen-db"\n' "${R}" "${R}" "${R}" > "${R}/bin/run-embedding-experiment.sh"
chmod +x "${R}/bin/"*.sh
rc=0; "${R}/bin/run-experiment-local.sh" >"${R}/out" 2>&1 || rc=$?
[[ ! -e "${R}/pwned" ]] || fail "the password was run as shell code (marker file created)"
[[ "${rc}" == 0 ]] || fail "run-experiment-local.sh failed (rc=${rc}): $(cat "${R}/out")"
[[ "$(cat "${R}/seen-password")" == "${pw}" ]] || fail "the child got a different password: $(cat "${R}/seen-password")"
[[ "$(cat "${R}/seen-user")" == "tb" ]] || fail "the child got a different user"
[[ "$(cat "${R}/seen-db")" == 'd&b"' ]] || fail "the DB password was not read back from its XML form: $(cat "${R}/seen-db")"
ok "run-experiment-local.sh passes the credentials on unchanged and runs nothing"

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
