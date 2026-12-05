#!/usr/bin/env bash
# Tests for bin/dr-restore.sh. Runs a sandbox copy of the script with ssh, rsync, docker, curl, openssl and sleep
# replaced by stubs that record each call in order; nothing leaves this machine. Env files are made up.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

TMPS=()
cleanup() { local d; for d in "${TMPS[@]+"${TMPS[@]}"}"; do [[ -d "$d" ]] && rm -rf "$d"; done; return 0; }
trap cleanup EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

# make_sandbox -> echoes a directory holding bin/dr-restore.sh, a stub bin/smoke-wiki.sh and stub commands in shim/.
# Every stub appends one line to calls.log. ssh with a "cat > PATH" command records "ssh-write PATH" and keeps
# what it was sent under written/.
make_sandbox() {
    local sb; sb="$(mktemp -d)"; TMPS+=("${sb}")
    mkdir -p "${sb}/bin" "${sb}/shim" "${sb}/written"
    cp "${REPO_ROOT}/bin/dr-restore.sh" "${sb}/bin/"
    printf '#!/bin/sh\necho "smoke $*" >> "%s/calls.log"\n' "${sb}" > "${sb}/bin/smoke-wiki.sh"
    cat > "${sb}/shim/ssh" <<STUB
#!/bin/bash
cmd="\${*: -1}"
case "\${cmd}" in
  'echo \$HOME') echo "ssh \${cmd}" >> "${sb}/calls.log"; echo /home/t ;;
  *'cat > '*) p="\${cmd##*cat > }"; echo "ssh-write \${p}" >> "${sb}/calls.log"
              cat > "${sb}/written/\$(echo "\${p}" | tr / _)" ;;
  *'ps db'*) echo "ssh \${cmd}" >> "${sb}/calls.log"; echo healthy ;;
  *'test -f'*) echo "ssh \${cmd}" >> "${sb}/calls.log"; exit 1 ;;
  *) echo "ssh \${cmd}" >> "${sb}/calls.log" ;;
esac
STUB
    local c
    for c in rsync docker curl openssl sleep; do
        printf '#!/bin/sh\necho "%s $*" >> "%s/calls.log"\n' "${c}" "${sb}" > "${sb}/shim/${c}"
    done
    # openssl must still produce a password when the script generates one.
    printf '#!/bin/sh\necho "openssl $*" >> "%s/calls.log"\necho 0123456789abcdef0123456789abcdef\n' "${sb}" > "${sb}/shim/openssl"
    chmod +x "${sb}/bin/"*.sh "${sb}/shim/"*
    : > "${sb}/calls.log"
    echo "${sb}"
}
run_dr() { # run_dr SANDBOX ARGS... -> sets RC; output in SANDBOX/out
    local sb="$1"; shift
    RC=0
    PATH="${sb}/shim:${PATH}" "${sb}/bin/dr-restore.sh" "$@" >"${sb}/out" 2>&1 || RC=$?
}
line_of() { grep -nF -- "$2" "$1" | head -1 | cut -d: -f1; }

# --- help ---
"${REPO_ROOT}/bin/dr-restore.sh" --help | grep -c -- '--env-file FILE' >/dev/null || fail "--help does not document --env-file FILE"
ok "--help documents --env-file"

# --- without --env-file: today's behaviour, a generated .env written before anything starts ---
SB="$(make_sandbox)"
run_dr "${SB}" replica.invalid --snapshot-path /snap/2026-12-01
[[ "${RC}" == 0 ]] || fail "dr-restore without --env-file failed: $(cat "${SB}/out")"
env_at="$(line_of "${SB}/calls.log" 'ssh-write /home/t/wikantik/repo/.env')"
up_at="$(line_of "${SB}/calls.log" 'up -d')"
[[ -n "${env_at}" && -n "${up_at}" && "${env_at}" -lt "${up_at}" ]] || fail "the generated .env must be written before the first up -d: $(cat "${SB}/calls.log")"
grep -q '^openssl rand' "${SB}/calls.log" || fail "without --env-file a password is generated"
grep -q '^POSTGRES_PASSWORD=0123456789abcdef' "${SB}/written/_home_t_wikantik_repo_.env" || fail "the generated .env lacks the password"
ok "without --env-file a fresh .env is generated and written before anything starts"

# --- with --env-file: that file is the target .env, shipped before anything starts; none is generated ---
SB="$(make_sandbox)"
cat > "${SB}/fixture.env" <<'EOF'
POSTGRES_PASSWORD=fixture-pg-secret-123
WIKANTIK_REPLICA=true
WIKANTIK_PAGES_DIR=/srv/fx/pages
BACKUP_DIR=/srv/fx/backups
EOF
run_dr "${SB}" replica.invalid --snapshot-path /snap/2026-12-01 --env-file "${SB}/fixture.env"
[[ "${RC}" == 0 ]] || fail "dr-restore --env-file failed: $(cat "${SB}/out")"
ship="$(grep -n '^rsync ' "${SB}/calls.log" | grep -F -- "${SB}/fixture.env replica.invalid:/home/t/wikantik/repo/.env" || true)"
[[ -n "${ship}" ]] || fail "--env-file was not shipped as the target .env: $(cat "${SB}/calls.log")"
grep -qF -- '--chmod=F600' <<<"${ship}" || fail "the shipped .env must be mode 600: ${ship}"
grep -q 'ssh-write /home/t/wikantik/repo/.env' "${SB}/calls.log" && fail "a .env was generated although --env-file was given"
grep -q '^openssl' "${SB}/calls.log" && fail "a password was generated although --env-file was given"
ship_at="${ship%%:*}"
up_at="$(line_of "${SB}/calls.log" 'up -d')"
[[ -n "${up_at}" && "${ship_at}" -lt "${up_at}" ]] || fail "the .env must be in place before the first up -d: $(cat "${SB}/calls.log")"
grep -q 'fixture-pg-secret-123' "${SB}/out" && fail "a value from the env file was printed"
ok "--env-file ships FILE as the target .env (mode 600) before anything starts, and generates none"

# The target directories follow the env file's WIKANTIK_PAGES_DIR and BACKUP_DIR, so the compose mounts and the
# snapshot location agree.
grep -q '^ssh mkdir -p .*/srv/fx/pages .*/srv/fx/backups' "${SB}/calls.log" \
    || fail "the target dirs do not follow the env file: $(grep 'mkdir' "${SB}/calls.log")"
grep -q 'ssh-write /srv/fx/backups/daily/LATEST' "${SB}/calls.log" \
    || fail "the snapshot did not land under the env file's BACKUP_DIR: $(cat "${SB}/calls.log")"
ok "with --env-file the pages and backup dirs on the target come from that file"

# --- a missing --env-file is refused before anything is touched ---
SB="$(make_sandbox)"
run_dr "${SB}" replica.invalid --env-file "${SB}/absent.env"
[[ "${RC}" != 0 && ! -s "${SB}/calls.log" ]] || fail "a missing --env-file should fail before any call (rc=${RC}): $(cat "${SB}/calls.log")"
grep -q 'absent.env' "${SB}/out" || fail "the error does not name the file: $(cat "${SB}/out")"
ok "a missing --env-file is refused before any remote call"

# --- dry run shows the plan ---
SB="$(make_sandbox)"
printf 'POSTGRES_PASSWORD=fixture-pg-secret-123\nWIKANTIK_REPLICA=true\n' > "${SB}/fixture.env"
run_dr "${SB}" replica.invalid --dry-run --env-file "${SB}/fixture.env"
[[ "${RC}" == 0 ]] || fail "dry run failed: $(cat "${SB}/out")"
grep -qF "${SB}/fixture.env" "${SB}/out" || fail "the dry-run plan does not show the env file being shipped"
grep -q 'POSTGRES_PASSWORD=<generated>' "${SB}/out" && fail "the dry-run plan still generates a .env"
[[ ! -s "${SB}/calls.log" ]] || fail "dry run made calls: $(cat "${SB}/calls.log")"
ok "dry run with --env-file shows the file being shipped and makes no call"

# --- an env file that is not a replica's (no WIKANTIK_REPLICA=true) is refused unless --force ---
for content in 'POSTGRES_PASSWORD=fixture-pg-secret-123' $'WIKANTIK_REPLICA=false\nPOSTGRES_PASSWORD=x' $'#WIKANTIK_REPLICA=true\nPOSTGRES_PASSWORD=x'; do
    SB="$(make_sandbox)"
    printf '%s\n' "${content}" > "${SB}/prod-like.env"
    run_dr "${SB}" replica.invalid --snapshot-path /snap/2026-12-01 --env-file "${SB}/prod-like.env"
    [[ "${RC}" == 2 && ! -s "${SB}/calls.log" ]] || fail "an env file without WIKANTIK_REPLICA=true must exit 2 before any call (rc=${RC}): $(cat "${SB}/calls.log")"
    grep -q 'WIKANTIK_REPLICA=true' "${SB}/out" || fail "the refusal does not say what is missing: $(cat "${SB}/out")"
    grep -q 'fixture-pg-secret-123' "${SB}/out" && fail "the refusal printed a value"
done
SB="$(make_sandbox)"
printf 'POSTGRES_PASSWORD=fixture-pg-secret-123\n' > "${SB}/prod-like.env"
run_dr "${SB}" replica.invalid --snapshot-path /snap/2026-12-01 --env-file "${SB}/prod-like.env" --force
[[ "${RC}" == 0 ]] || fail "--force should accept an env file without WIKANTIK_REPLICA=true: $(cat "${SB}/out")"
grep -q "^rsync .*${SB}/prod-like.env replica.invalid:/home/t/wikantik/repo/.env" "${SB}/calls.log" || fail "--force did not ship the file"
SB="$(make_sandbox)"
printf 'export WIKANTIK_REPLICA="true"\n' > "${SB}/quoted.env"
run_dr "${SB}" replica.invalid --dry-run --env-file "${SB}/quoted.env"
[[ "${RC}" == 0 ]] || fail "export WIKANTIK_REPLICA=\"true\" should count as a replica file: $(cat "${SB}/out")"
ok "--env-file without WIKANTIK_REPLICA=true exits 2 before any call unless --force"
