#!/usr/bin/env bash
# Tests for bin/container.sh — the test env / smoke-test compose invocation.
#
# docker-compose.test.yml is an OVERLAY (deltas only: alt DB port, dev-user
# seed). It is not runnable standalone: it must ride on the base compose,
# be namespaced with -p wikantik-test so `down -v` can't touch dev/prod
# volumes, and set WIKANTIK_HOST_PORT=18080 so the stack stays clear of a
# bare-metal Tomcat on 8080. These tests pin all three requirements onto
# `container.sh smoke-test` and `container.sh -e test`.
#
# Style: PATH-shimmed `docker`/`curl` (like test-backup.sh) — no containers
# are started. The two compose `config` checks use the real docker CLI but
# never bring anything up.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}"

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

# --- hermetic stand-in for the real docker-compose.yml's `env_file: .env` ---
#
# docker-compose.yml declares `env_file: .env` on the wikantik service.
# `.env` is gitignored and only exists on a machine that has already run
# `deploy-local.sh` once, so the real `docker compose config` checks below
# fail on a fresh clone (and in CI) with "env file ... not found". This suite
# must not depend on that, and must never go near a developer's real `.env`:
# it holds live secrets (POSTGRES_PASSWORD, etc.).
#
# `--env-file` on the CLI does NOT satisfy `env_file:` — it only feeds
# `${VAR}` substitution inside the YAML. What does work: `env_file:` (like
# every other relative path in a compose file, and like the `.env` used for
# variable substitution) resolves against the PROJECT DIRECTORY, not against
# the directory of the compose file that declares it. So pointing
# --project-directory at a scratch dir holding a throwaway empty `.env`
# satisfies it while still validating the REAL compose files in place — no
# copies, no overlay patching, nothing that could drift from what ships.
#
# The one consequence to be aware of: every relative path in the compose file
# now resolves against that scratch dir, so a declared `context: .` surfaces
# as ${COMPOSE_TMP}. The build-context assertion below relies on exactly that
# — see the comment there.
COMPOSE_TMP="$(mktemp -d)"
: > "${COMPOSE_TMP}/.env"

# --- shim: record every docker/curl call (args + WIKANTIK_HOST_PORT), succeed ---
mkdir -p "${TMP}/shim"
cat > "${TMP}/shim/docker" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${TMP}/docker.calls"
echo "\${WIKANTIK_HOST_PORT:-UNSET}" >> "${TMP}/docker.env"
exit 0
EOF
cat > "${TMP}/shim/curl" <<EOF
#!/usr/bin/env bash
echo "\$*" >> "${TMP}/curl.calls"
exit 0
EOF
chmod +x "${TMP}/shim/docker" "${TMP}/shim/curl"

# run_shimmed [ENV_VAR=VAL ...] -- ARGS...  → runs bin/container.sh with the
# shims first on PATH, recording into fresh call logs.
run_shimmed() {
    rm -f "${TMP}/docker.calls" "${TMP}/docker.env" "${TMP}/curl.calls"
    local envs=()
    while [[ "$1" != "--" ]]; do envs+=("$1"); shift; done
    shift
    env "${envs[@]+"${envs[@]}"}" PATH="${TMP}/shim:${PATH}" bin/container.sh "$@"
}

# --- smoke-test must run base + overlay, namespaced, on port 18080 ---
test_smoke_test_invocation() {
    run_shimmed -- smoke-test >/dev/null || fail "smoke-test returned non-zero under shims"

    local up_call
    up_call="$(grep -E '(^| )up( |$)' "${TMP}/docker.calls")" \
        || fail "smoke-test never invoked docker compose up"
    echo "${up_call}" | grep -q -- "-f docker-compose.yml" \
        || fail "smoke-test up is missing the BASE compose file (overlay is not standalone)"
    echo "${up_call}" | grep -q -- "-f docker-compose.test.yml" \
        || fail "smoke-test up is missing the test overlay"
    echo "${up_call}" | grep -q -- "-p wikantik-test" \
        || fail "smoke-test up is missing -p wikantik-test (down -v could hit dev/prod volumes)"

    grep -q "^18080$" "${TMP}/docker.env" \
        || fail "smoke-test did not export WIKANTIK_HOST_PORT=18080 (collides with bare-metal Tomcat on 8080)"
    grep -q "localhost:18080/api/health" "${TMP}/curl.calls" \
        || fail "smoke-test did not poll health on port 18080"

    local down_call
    down_call="$(grep -E '(^| )down( |$)' "${TMP}/docker.calls")" \
        || fail "smoke-test never tore the stack down"
    echo "${down_call}" | grep -q -- "-f docker-compose.yml" \
        || fail "smoke-test down is missing the base compose file"
    echo "${down_call}" | grep -q -- "-p wikantik-test" \
        || fail "smoke-test down is missing -p wikantik-test"
    ok "smoke-test runs base + overlay under -p wikantik-test on 18080"
}
test_smoke_test_invocation

# --- an operator-chosen WIKANTIK_HOST_PORT must win over the 18080 default ---
test_smoke_test_respects_port_override() {
    run_shimmed WIKANTIK_HOST_PORT=12345 -- smoke-test >/dev/null \
        || fail "smoke-test returned non-zero under shims (port override)"
    grep -q "localhost:12345/api/health" "${TMP}/curl.calls" \
        || fail "smoke-test ignored an explicit WIKANTIK_HOST_PORT override"
    ok "smoke-test respects an explicit WIKANTIK_HOST_PORT"
}
test_smoke_test_respects_port_override

# --- -e test must select base + overlay + project, same as smoke-test ---
test_env_test_invocation() {
    run_shimmed -- -e test ps >/dev/null || fail "-e test ps returned non-zero under shims"
    local call
    call="$(cat "${TMP}/docker.calls")"
    echo "${call}" | grep -q -- "-f docker-compose.yml" \
        || fail "-e test is missing the base compose file"
    echo "${call}" | grep -q -- "-f docker-compose.test.yml" \
        || fail "-e test is missing the test overlay"
    echo "${call}" | grep -q -- "-p wikantik-test" \
        || fail "-e test is missing -p wikantik-test"
    ok "-e test selects base + overlay under -p wikantik-test"
}
test_env_test_invocation

# --- real compose: the combined test stack must resolve to the alt ports ---
test_combined_config_resolves_alt_ports() {
    local out
    out="$(WIKANTIK_HOST_PORT=18080 docker compose -p wikantik-test \
           --project-directory "${COMPOSE_TMP}" \
           -f docker-compose.yml -f docker-compose.test.yml config 2>/dev/null)" \
        || fail "combined base + test overlay was rejected by docker compose config"
    echo "${out}" | grep -q 'published: "18080"' \
        || fail "combined config does not publish wikantik on 18080"
    echo "${out}" | grep -q 'published: "15432"' \
        || fail "combined config does not publish db on 15432"
    echo "${out}" | grep -q 'published: "8080"' \
        && fail "combined config still publishes something on 8080 (bare-metal Tomcat collision)"
    ok "combined test stack publishes 18080/15432 only"
}
test_combined_config_resolves_alt_ports

# --- real compose: the overlay alone must stay invalid (guards the premise) ---
test_overlay_is_not_standalone() {
    docker compose -f docker-compose.test.yml config >/dev/null 2>&1 \
        && fail "docker-compose.test.yml validates standalone — if that is now intended, update container.sh and this suite together"
    ok "test overlay is (still) not standalone"
}
test_overlay_is_not_standalone

# --- blue/green topology: `-e prod` reads .topology (spec D5) ---
#
# container.sh finds .topology in its own repo root, so each case gets a sandbox copy of the script with a
# stub bin/bluegreen.sh ("active" prints $BG_ACTIVE, or fails like the real one) and the marker file.
bg_sandbox() { # bg_sandbox [TOPOLOGY]  -> sets SB
    SB="$(mktemp -d "${TMP}/sb.XXXXXX")"
    mkdir -p "${SB}/bin"
    cp bin/container.sh "${SB}/bin/container.sh"
    cat > "${SB}/bin/bluegreen.sh" <<'STUB'
#!/usr/bin/env bash
echo "bluegreen $*" >> "${BG_LOG}"
case "$1" in
    active) if [[ -n "${BG_ACTIVE:-}" ]]; then echo "${BG_ACTIVE}"; else echo "no active slot" >&2; exit 1; fi ;;
    *) exit 0 ;;
esac
STUB
    chmod +x "${SB}/bin/bluegreen.sh" "${SB}/bin/container.sh"
    if [[ -n "${1:-}" ]]; then printf '%s\n' "$1" > "${SB}/.topology"; fi
}
# bg_run [ENV=VAL ...] -- ARGS...  -> BG_RC, BG_OUT (stdout+stderr); docker calls in ${TMP}/docker.calls
bg_run() {
    rm -f "${TMP}/docker.calls" "${TMP}/docker.env" "${TMP}/bg.log"
    local envs=()
    while [[ "$1" != "--" ]]; do envs+=("$1"); shift; done
    shift
    BG_RC=0
    BG_OUT="$(env BG_LOG="${TMP}/bg.log" "${envs[@]+"${envs[@]}"}" PATH="${TMP}/shim:${PATH}" "${SB}/bin/container.sh" "$@" 2>&1)" || BG_RC=$?
}
docker_calls() { cat "${TMP}/docker.calls" 2>/dev/null || true; }

test_bluegreen_overlay() {
    bg_sandbox bluegreen
    bg_run -- -e prod ps
    [[ "${BG_RC}" -eq 0 ]] || fail "-e prod ps failed in blue/green: ${BG_OUT}"
    [[ "$(docker_calls)" == "compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml ps" ]] \
        || fail "blue/green compose files wrong: $(docker_calls)"
    bg_run -- -e prod psql -- -c 'select 1'
    docker_calls | grep -q -- '-f docker-compose.bluegreen.yml exec db psql' || fail "psql lost the overlay: $(docker_calls)"
    bg_sandbox single
    bg_run -- -e prod ps
    [[ "$(docker_calls)" == "compose -f docker-compose.yml -f docker-compose.prod.yml ps" ]] || fail "single marker added the overlay: $(docker_calls)"
    bg_sandbox
    bg_run -- -e prod ps
    [[ "$(docker_calls)" == "compose -f docker-compose.yml -f docker-compose.prod.yml ps" ]] || fail "absent marker added the overlay: $(docker_calls)"
    bg_sandbox bluegreen
    bg_run -- -e dev ps
    docker_calls | grep -q bluegreen && fail "-e dev read the prod topology: $(docker_calls)"
    ok "-e prod adds the blue/green overlay only when .topology says bluegreen"
}
test_bluegreen_overlay

test_bluegreen_service_is_active_slot() {
    bg_sandbox bluegreen
    local c exp
    # command line -> the service the compose call must end with
    while IFS='|' read -r c exp; do
        # shellcheck disable=SC2086
        bg_run BG_ACTIVE=wikantik-green -- -e prod ${c}
        [[ "${BG_RC}" -eq 0 ]] || fail "'${c}' failed: ${BG_OUT}"
        docker_calls | grep -qF -- "${exp}" || fail "'${c}': want '${exp}' in: $(docker_calls)"
        docker_calls | grep -qE '(^| )wikantik( |$)' && fail "'${c}' still names the single service: $(docker_calls)"
    done <<'CASES'
logs wikantik|logs wikantik-green
logs|logs wikantik-green
logs --tail=10 wikantik|logs --tail=10 wikantik-green
ps -q wikantik|ps -q wikantik-green
shell|exec wikantik-green /bin/bash
shell wikantik|exec wikantik-green /bin/bash
restart|restart wikantik-green
restart wikantik|restart wikantik-green
migrate --status|exec wikantik-green /opt/wikantik/db/migrate.sh --status
CASES
    bg_run BG_ACTIVE=wikantik-green -- -e prod restart db
    docker_calls | grep -qF 'restart db' || fail "restart db was rewritten: $(docker_calls)"
    bg_run BG_ACTIVE=wikantik-blue -- -e prod logs wikantik
    docker_calls | grep -qF 'logs wikantik-blue' || fail "the blue slot was not followed: $(docker_calls)"
    bg_run -- -e prod ps
    [[ "${BG_RC}" -eq 0 ]] || fail "a plain ps needs no active slot: ${BG_OUT}"
    [[ ! -e "${TMP}/bg.log" ]] || fail "a plain ps asked for the active slot"
    # Single topology: the service name is untouched and bluegreen.sh is never asked.
    bg_sandbox single
    bg_run BG_ACTIVE=wikantik-green -- -e prod logs wikantik
    docker_calls | grep -qF 'logs wikantik' || fail "single logs changed: $(docker_calls)"
    docker_calls | grep -q 'wikantik-green' && fail "single topology resolved a slot: $(docker_calls)"
    [[ ! -e "${TMP}/bg.log" ]] || fail "single topology called bluegreen.sh"
    ok "blue/green: the service wikantik means the active slot for logs, shell, restart, migrate and ps"
}
test_bluegreen_service_is_active_slot

test_bluegreen_no_active_slot() {
    bg_sandbox bluegreen
    local c
    for c in "logs wikantik" "shell" "restart" "migrate" "ps -q wikantik"; do
        # shellcheck disable=SC2086
        bg_run -- -e prod ${c}
        [[ "${BG_RC}" -eq 1 ]] || fail "'${c}' with no active slot exited ${BG_RC}, want 1: ${BG_OUT}"
        grep -q 'wikantik-blue' <<<"${BG_OUT}" && grep -q 'wikantik-green' <<<"${BG_OUT}" \
            || fail "'${c}': the error must name both slots: ${BG_OUT}"
        [[ -z "$(docker_calls)" ]] || fail "'${c}' ran docker anyway: $(docker_calls)"
    done
    ok "blue/green: no active slot fails with exit 1 naming wikantik-blue and wikantik-green"
}
test_bluegreen_no_active_slot

# An operator's `up -d` after editing .env must never recreate a running slot: both slots recreated at once is an outage.
test_bluegreen_up_never_recreates() {
    bg_sandbox bluegreen
    bg_run -- -e prod up -d
    [[ "$(docker_calls)" == "compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml up -d --no-recreate" ]] \
        || fail "blue/green up -d must add --no-recreate: $(docker_calls)"
    bg_run -- -e prod up -d proxy
    docker_calls | grep -qF 'up -d proxy --no-recreate' || fail "other args were not kept: $(docker_calls)"
    bg_run -- -e prod up -d --no-recreate
    [[ "$(docker_calls)" == *"up -d --no-recreate" && "$(docker_calls)" != *"--no-recreate --no-recreate"* ]] || fail "--no-recreate duplicated: $(docker_calls)"
    bg_run -- -e prod up -d --force-recreate
    [[ "${BG_RC}" -eq 2 ]] || fail "up --force-recreate must be refused in blue/green (rc ${BG_RC}): ${BG_OUT}"
    [[ -z "$(docker_calls)" ]] || fail "--force-recreate reached docker: $(docker_calls)"
    bg_run -- -e prod down
    [[ "$(docker_calls)" == "compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml down" ]] \
        || fail "down must stay a plain down with the overlay: $(docker_calls)"
    bg_sandbox single
    bg_run -- -e prod up -d
    [[ "$(docker_calls)" == "compose -f docker-compose.yml -f docker-compose.prod.yml up -d" ]] || fail "single up -d changed: $(docker_calls)"
    bg_run -- -e prod up -d --force-recreate wikantik
    docker_calls | grep -qF 'up -d --force-recreate wikantik' || fail "single --force-recreate changed: $(docker_calls)"
    ok "blue/green up -d is up -d --no-recreate; --force-recreate is refused; single is unchanged"
}
test_bluegreen_up_never_recreates

test_bluegreen_up_refuses_bare_wikantik() {
    bg_sandbox bluegreen
    local c
    for c in "up -d wikantik" "up wikantik" "up -d db wikantik"; do
        # shellcheck disable=SC2086
        bg_run -- -e prod ${c}
        [[ "${BG_RC}" -eq 2 ]] || fail "'${c}' must be refused (rc ${BG_RC}): ${BG_OUT}"
        grep -q 'wikantik-blue' <<<"${BG_OUT}" && grep -q 'wikantik-green' <<<"${BG_OUT}" && grep -q 'bin/bluegreen.sh' <<<"${BG_OUT}" \
            || fail "'${c}': the message must name the slots and bin/bluegreen.sh: ${BG_OUT}"
        [[ -z "$(docker_calls)" ]] || fail "'${c}' reached docker: $(docker_calls)"
    done
    bg_run -- -e prod up -d db backup
    docker_calls | grep -qF 'up -d db backup --no-recreate' || fail "other services must still start: $(docker_calls)"
    bg_sandbox single
    bg_run -- -e prod up -d wikantik
    docker_calls | grep -qF 'up -d wikantik' || fail "single up -d wikantik changed: $(docker_calls)"
    ok "blue/green up refuses a bare wikantik (a single-mode writer beside the slots); single unchanged"
}
test_bluegreen_up_refuses_bare_wikantik

test_bluegreen_marker_and_errors() {
    if [[ "$(id -u)" -ne 0 ]]; then
        bg_sandbox bluegreen
        chmod 000 "${SB}/.topology"
        bg_run -- -e prod ps
        chmod 644 "${SB}/.topology"
        [[ "${BG_RC}" -eq 1 ]] || fail "an unreadable .topology must fail with 1, got ${BG_RC}: ${BG_OUT}"
        [[ -z "$(docker_calls)" ]] || fail "docker ran with an unreadable marker: $(docker_calls)"
    fi
    bg_sandbox bluegreen
    bg_run -- -e prod logs wikantik
    grep -q 'no active slot' <<<"${BG_OUT}" && grep -q 'bluegreen.sh' <<<"${BG_OUT}" || fail "bluegreen.sh's own error is hidden: ${BG_OUT}"
    ok "an unreadable .topology fails; bluegreen.sh's stderr is shown"
}
test_bluegreen_marker_and_errors

echo "ALL PASSED"
