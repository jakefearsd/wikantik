#!/usr/bin/env bash
# Tests for bin/docker-cleanup.sh — the dry-run-by-default sweeper for Docker
# resources THIS repo's test suite leaks: stale per-module IT
# postgres/keycloak/authentik containers (when a module's build dies before
# Maven's post-integration-test `pg-stop` teardown runs), a leftover shared
# IT embedder compose stack, what a killed compat-check, verify-restore or
# blue/green end-to-end left, and the empty volumes of our in-memory databases.
#
# Style: PATH-shimmed `docker` (same discipline as test-container.sh /
# test-backup.sh) — no real container, compose stack, or volume is ever
# started or removed. The stub answers docker with fixture files the test
# controls; every assertion is against the recorded argv the script issued.
# Usage: bin/tests/test-docker-cleanup.sh   Output: one `ok:` line per case, then "all passed"; exit 1 on any FAIL.
# (No `set -e`: a failing case is counted and the run goes on to the next one.)
set -uo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "${REPO_ROOT}" || exit 1

SCRIPT="${REPO_ROOT}/bin/docker-cleanup.sh"

FAILURES=0
fail() { echo "FAIL: $*" >&2; FAILURES=$((FAILURES + 1)); }
ok()   { echo "ok: $*"; }

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

# The real pgvector major version, read the same way the script itself must
# read it — keeps the fixtures correct if the pinned image tag ever changes.
PGVECTOR_MAJOR="$(grep -oE '<pgvector\.image>[^<]+</pgvector\.image>' pom.xml \
    | sed -E 's#.*[:-]pg([0-9]+)</pgvector\.image>#\1#')"
[[ -n "${PGVECTOR_MAJOR}" ]] || fail "test setup: could not read pgvector major version from pom.xml"
# What a volume of one of our databases holds: PGDATA is on tmpfs, so only the empty mount point.
OUR_VOLUME="./${PGVECTOR_MAJOR} ./${PGVECTOR_MAJOR}/docker"

# A real IT module artifactId (must exist on disk) and the container names
# its pom actually declares, so the allowlist assertions are grounded in the
# real repo rather than an invented name.
REAL_MODULE="wikantik-it-test-rest"
[[ -d "wikantik-it-tests/${REAL_MODULE}" ]] || fail "test setup: wikantik-it-tests/${REAL_MODULE} missing"
ALLOWED_PG="wikantik-pg-${REAL_MODULE}"

SSO_MODULE="wikantik-it-test-sso"
ALLOWED_KC="wikantik-kc-${SSO_MODULE}"

SCIM_MODULE="wikantik-it-test-scim-fullloop"
ALLOWED_AUTHENTIK="wikantik-authentik-redis-${SCIM_MODULE}"

# ---------------------------------------------------------------------------
# Stub docker: records every invocation, answers read commands from fixture
# files the test populates, never actually touches anything.
# ---------------------------------------------------------------------------
STUB="${TMP}/stub"
mkdir -p "${STUB}"
CALLS="${TMP}/docker.calls"
CONTAINERS_FILE="${TMP}/containers.out"   # `docker ps -a --format {{.Names}}`
VOLUMES_FILE="${TMP}/volumes.out"         # `docker volume ls -f dangling=true -f label=...`
NAMED_VOLUMES_FILE="${TMP}/named.out"     # `docker volume ls` without the dangling filter
NETWORKS_FILE="${TMP}/networks.out"       # `docker network ls`
IMAGES_FILE="${TMP}/images.out"           # `docker image ls`
BGE2E_FILE="${TMP}/bge2e.out"             # anything listed by the compose label of wikantik-bge2e
EMBED_PS_FILE="${TMP}/embed_ps.out"       # `docker compose -p wikantik-embed-test ... ps ...`
LISTING_DIR="${TMP}/listing"              # LISTING_DIR/<vol>: the first paths inside that volume
export XDG_RUNTIME_DIR="${TMP}/run"       # where the blue/green end-to-end keeps its lock
mkdir -p "${XDG_RUNTIME_DIR}"
export BGE2E_WORK="${TMP}/bge2e-work"     # its scratch folder (target/bluegreen-e2e in real life)

reset_fixtures() {
    : > "${CALLS}"
    : > "${CONTAINERS_FILE}"
    : > "${VOLUMES_FILE}"
    : > "${EMBED_PS_FILE}"
    : > "${NAMED_VOLUMES_FILE}"
    : > "${NETWORKS_FILE}"
    : > "${IMAGES_FILE}"
    : > "${BGE2E_FILE}"
    rm -rf "${LISTING_DIR}"
    mkdir -p "${LISTING_DIR}"
    rm -f "${TMP}/docker.info.rc"
}
reset_fixtures

cat > "${STUB}/docker" <<STUBEOF
#!/usr/bin/env bash
echo "\$*" >> "${CALLS}"
if [[ "\$*" == *"label=com.docker.compose.project=wikantik-bge2e"* ]]; then
  cat "${BGE2E_FILE}" 2>/dev/null
  exit 0
fi
case "\$1" in
  info)
    exit "\$(cat "${TMP}/docker.info.rc" 2>/dev/null || echo 0)"
    ;;
  ps)
    cat "${CONTAINERS_FILE}" 2>/dev/null
    exit 0
    ;;
  volume)
    case "\$2" in
      ls)
        if [[ "\$*" == *"dangling=true"* ]]; then
          cat "${VOLUMES_FILE}" 2>/dev/null
        else
          cat "${NAMED_VOLUMES_FILE}" 2>/dev/null
        fi
        ;;
      rm) : ;;
    esac
    exit 0
    ;;
  compose)
    if [[ "\$*" == *" down"* ]]; then
      exit 0
    fi
    if [[ "\$*" == *" ps"* ]]; then
      cat "${EMBED_PS_FILE}" 2>/dev/null
    fi
    exit 0
    ;;
  run)
    for a in "\$@"; do
      case "\$a" in
        *:/w) chmod -R u+w "\${a%:/w}"; rm -rf "\${a%:/w}"/* ;;
        *:/vol/*:ro)
          vol="\${a%%:*}"
          echo "\${vol} \$(cat "${LISTING_DIR}/\${vol}" 2>/dev/null)"
          ;;
      esac
    done
    exit 0
    ;;
  rm) exit 0 ;;
  network)
    [[ "\$2" == ls ]] && cat "${NETWORKS_FILE}" 2>/dev/null
    exit 0
    ;;
  image)
    [[ "\$2" == ls ]] && cat "${IMAGES_FILE}" 2>/dev/null
    exit 0
    ;;
  *) exit 0 ;;
esac
STUBEOF
chmod +x "${STUB}/docker"

run_cleanup() {
    PATH="${STUB}:${PATH}" "${SCRIPT}" "$@"
}

add_anon_volume() { # add_anon_volume NAME PATHS_INSIDE
    echo "$1" >> "${VOLUMES_FILE}"
    printf '%s' "${2:-}" > "${LISTING_DIR}/$1"
}

# ===========================================================================
# 1. Dry-run is the default: no destructive docker command, exit 0.
# ===========================================================================
test_dry_run_is_default_and_nondestructive() {
    reset_fixtures
    echo "${ALLOWED_PG}" > "${CONTAINERS_FILE}"
    add_anon_volume "deadbeef1111" "${OUR_VOLUME}"

    local out rc=0
    out="$(run_cleanup)" || rc=$?
    [[ "${rc}" -eq 0 ]] || { fail "dry-run (no args) exited ${rc}"; return; }

    grep -qE '(^| )rm( |$)' "${CALLS}" && { fail "dry-run issued a docker rm"; return; }
    grep -q "volume rm" "${CALLS}" && { fail "dry-run issued a docker volume rm"; return; }
    grep -q " down" "${CALLS}" && { fail "dry-run issued a docker compose down"; return; }
    grep -q -- "--apply" <<<"${out}" || fail "dry-run output doesn't mention --apply"
    grep -q "${ALLOWED_PG}" <<<"${out}" || fail "dry-run output doesn't name the stale container it found"
    ok "dry-run (default, no --apply) issues no destructive docker command"
}
test_dry_run_is_default_and_nondestructive

# ===========================================================================
# 2. --apply removes only allowlisted names — a decoy container present in
#    `docker ps -a` output must never be touched.
# ===========================================================================
test_apply_removes_only_allowlisted_names() {
    reset_fixtures
    printf '%s\n%s\n' "${ALLOWED_PG}" "roller-postgres-1" > "${CONTAINERS_FILE}"

    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }

    grep -q "rm -f -v ${ALLOWED_PG}" "${CALLS}" \
        || { fail "--apply never removed the allowlisted container ${ALLOWED_PG}"; return; }
    grep -q "roller-postgres-1" "${CALLS}" \
        && { fail "--apply touched roller-postgres-1 (not an allowlisted name)"; return; }
    ok "--apply removes only the allowlisted container name, ignoring a decoy in the same ps -a listing"
}
test_apply_removes_only_allowlisted_names

# ===========================================================================
# 3. A resource belonging to another project is never selected, even if it
#    somehow appeared in the raw docker output the script reads.
# ===========================================================================
test_other_project_resources_never_selected() {
    reset_fixtures
    printf '%s\n%s\n' "pressroom-app-1" "roller-postgres-1" > "${CONTAINERS_FILE}"
    # Named volume from another project's stack, holding something, so even if it
    # slipped past docker's real anonymous/dangling filters this is the script's second line of defense.
    add_anon_volume "pressroom_pgdata" "./${PGVECTOR_MAJOR} ./${PGVECTOR_MAJOR}/docker ./${PGVECTOR_MAJOR}/docker/PG_VERSION"

    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }

    grep -q "pressroom-app-1" "${CALLS}" && { fail "touched pressroom-app-1"; return; }
    grep -q "roller-postgres-1" "${CALLS}" && { fail "touched roller-postgres-1"; return; }
    grep -q "volume rm pressroom_pgdata" "${CALLS}" \
        && { fail "removed the named volume pressroom_pgdata"; return; }

    # Load-bearing: the actual safety mechanism is the real docker-side
    # filter flags the script passes to `volume ls` — assert they're there.
    grep -q "volume ls -f dangling=true -f label=com.docker.volume.anonymous" "${CALLS}" \
        || fail "docker volume ls was not called with the dangling+anonymous-label filter"
    ok "another project's container/named-volume is never selected (name allowlist + real docker filter flags)"
}
test_other_project_resources_never_selected

# ===========================================================================
# 4. The embedder's cached-model volume and the dev embedder are untouchable.
# ===========================================================================
test_ollama_models_and_dev_embedder_untouched() {
    reset_fixtures
    echo "container-id-123" > "${EMBED_PS_FILE}"
    # Even if a compose-managed named volume somehow appeared here, it must
    # never be removed by the anonymous-volume sweep (it is not empty).
    echo "wikantik-embed-test_ollama-models" >> "${VOLUMES_FILE}"

    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }

    grep -q "volume rm wikantik-embed-test_ollama-models" "${CALLS}" \
        && { fail "removed the ollama-models volume"; return; }

    # The sweep STOPS the leftover embedder; it must never `down` it. `down`
    # removes the container, and removing the last container referencing
    # wikantik-embed-test_ollama-models leaves that ~600 MB cache dangling for
    # `docker volume prune` — the exact cost this sweep exists to avoid.
    local stop_call
    stop_call="$(grep " stop" "${CALLS}" || true)"
    [[ -n "${stop_call}" ]] || { fail "expected embedder compose stop was never called"; return; }
    grep -q " down" "${CALLS}" \
        && { fail "the sweep 'down'ed the embedder — that orphans the cached-model volume"; return; }
    grep -q -- "-v" <<<"${stop_call}" \
        && { fail "compose stop was called WITH -v (would delete the cached model volume): ${stop_call}"; return; }
    grep -q "wikantik-embed-test" <<<"${stop_call}" \
        || { fail "compose stop did not target project wikantik-embed-test: ${stop_call}"; return; }

    grep -q "wikantik-embed-dev" "${CALLS}" \
        && { fail "the script talked to wikantik-embed-dev (the developer's own running embedder)"; return; }
    # Checked against executable lines only — the header comment legitimately
    # names wikantik-embed-dev to document that it is deliberately never
    # referenced; what must never happen is the string reaching an actual
    # command.
    grep -v '^[[:space:]]*#' "${SCRIPT}" | grep -q "wikantik-embed-dev" \
        && { fail "bin/docker-cleanup.sh references wikantik-embed-dev outside a comment"; return; }

    ok "ollama-models volume and the dev embedder (wikantik-embed-dev) are never touched; down runs without -v"
}
test_ollama_models_and_dev_embedder_untouched

# ===========================================================================
# 5. The Keycloak and Authentik sidecar names come from each module's own pom.
# ===========================================================================
test_kc_and_authentik_sidecars_are_per_module() {
    reset_fixtures
    # ALLOWED_KC / ALLOWED_AUTHENTIK are real per-module sidecar container
    # names (sso's Keycloak, scim-fullloop's Authentik redis) — present them
    # alongside a decoy that LOOKS like a kc sidecar but for a module whose
    # pom never declares one (rest has no Keycloak sidecar).
    local decoy_kc="wikantik-kc-${REAL_MODULE}"
    printf '%s\n%s\n%s\n' "${ALLOWED_KC}" "${ALLOWED_AUTHENTIK}" "${decoy_kc}" > "${CONTAINERS_FILE}"

    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }

    grep -q "rm -f -v ${ALLOWED_KC}" "${CALLS}" \
        || { fail "did not remove the real Keycloak sidecar ${ALLOWED_KC} (sso module declares it)"; return; }
    grep -q "rm -f -v ${ALLOWED_AUTHENTIK}" "${CALLS}" \
        || { fail "did not remove the real Authentik sidecar ${ALLOWED_AUTHENTIK} (scim-fullloop declares it)"; return; }
    grep -q "rm -f -v ${decoy_kc}" "${CALLS}" \
        && { fail "removed ${decoy_kc} — ${REAL_MODULE}'s pom does not declare a wikantik-kc sidecar, so this name must never be a candidate"; return; }
    ok "kc/authentik sidecar container names are derived per-module from each module's own pom, not assumed for every module"
}
test_kc_and_authentik_sidecars_are_per_module

# ===========================================================================
# 5b. Only the volume our own databases leave is removed: their data is in
#     memory, so it holds nothing but the empty mount point. A volume with a
#     database in it belongs to another project (Wikantik On-Call's end-to-end
#     runs the same PostgreSQL major), and an empty one tells nobody's name.
# ===========================================================================
test_only_our_empty_database_volume_is_removed() {
    reset_fixtures
    add_anon_volume "ouremptyvol" "${OUR_VOLUME}"
    add_anon_volume "otherdatabase" "${OUR_VOLUME} ./${PGVECTOR_MAJOR}/docker/PG_VERSION"
    add_anon_volume "oldlayoutdatabase" "./PG_VERSION ./base ./global"
    add_anon_volume "emptyvol" ""

    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }

    grep -q "volume rm ouremptyvol" "${CALLS}" || { fail "did not remove the empty volume of one of our databases"; return; }
    local v
    for v in otherdatabase oldlayoutdatabase emptyvol; do
        grep -q "volume rm ${v}" "${CALLS}" && { fail "removed ${v}, which is not ours"; return; }
    done
    ok "an anonymous volume is removed only when it holds just our databases' empty mount point"
}
test_only_our_empty_database_volume_is_removed

# ===========================================================================
# 5c. What a killed compat-check or verify-restore left is removed; a run that
#     is still alive keeps its containers.
# ===========================================================================
test_killed_per_run_resources_are_removed() {
    reset_fixtures
    local dead live dsfx lsfx
    bash -c 'exit 0' & dead=$!; wait "${dead}"
    # a live process whose command line names the script, as a real run's does
    bash -c 'sleep 30; :' bin/compat-check.sh & live=$!
    dsfx="$(printf '%05x%04x' "${dead}" 4660)"; lsfx="$(printf '%05x%04x' "${live}" 4660)"
    printf '%s\n' "wikantik-compat-db-${dsfx}" "wikantik-compat-new-${lsfx}" "wikantik-verify-restore-${dead}" \
        "wikantik-compat-notes" "other-wikantik-compat-db-${dsfx}" > "${CONTAINERS_FILE}"
    printf '%s\n' "wikantik-compat-pgdata-${dsfx}" "wikantik-compat-pages-${lsfx}" > "${NAMED_VOLUMES_FILE}"
    printf '%s\n' "wikantik-compat-net-${dsfx}" "wikantik-compat-net-${lsfx}" > "${NETWORKS_FILE}"
    printf '%s\n' "wikantik:compat-new-${dsfx}" "wikantik:compat-build-${lsfx}" "wikantik:latest" > "${IMAGES_FILE}"

    run_cleanup --apply >/dev/null || fail "--apply exited non-zero"
    kill "${live}" 2>/dev/null; wait "${live}" 2>/dev/null

    local want
    for want in "rm -f -v wikantik-compat-db-${dsfx}" "rm -f -v wikantik-verify-restore-${dead}" \
        "volume rm wikantik-compat-pgdata-${dsfx}" "network rm wikantik-compat-net-${dsfx}" "rmi wikantik:compat-new-${dsfx}"; do
        grep -qxF "${want}" "${CALLS}" || { fail "a killed run's leftover stayed: ${want}"; return; }
    done
    grep -qE "rm .*${lsfx}|rmi .*${lsfx}" "${CALLS}" && { fail "removed something of a run that is still alive"; return; }
    grep -qE "(rm|rmi) .*(wikantik-compat-notes|other-wikantik|wikantik:latest)" "${CALLS}" \
        && { fail "removed a name that is not a run's own"; return; }
    ok "a killed compat-check's and verify-restore's leftovers are removed; a live run's are not"
}
test_killed_per_run_resources_are_removed

# ===========================================================================
# 5d. The blue/green end-to-end's compose project: removed after a killed run,
#     left alone while a run holds its lock.
# ===========================================================================
test_killed_bluegreen_e2e_is_removed() {
    local lock="${XDG_RUNTIME_DIR}/wikantik-bge2e.lock"
    reset_fixtures; echo "bge2e-container" > "${BGE2E_FILE}"
    ( exec 7>>"${lock}"; flock -n 7; run_cleanup --apply 7>&- >/dev/null )
    grep -q "wikantik-bge2e down" "${CALLS}" && { fail "tore down a blue/green run that holds its lock"; return; }

    reset_fixtures; echo "bge2e-container" > "${BGE2E_FILE}"
    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }
    grep -q "compose -p wikantik-bge2e down -v --remove-orphans" "${CALLS}" \
        || { fail "a killed blue/green run's containers stayed"; return; }

    reset_fixtures
    run_cleanup --apply >/dev/null
    grep -q "wikantik-bge2e down" "${CALLS}" && { fail "tore down a project that has nothing left"; return; }

    # Its app wrote files the developer cannot delete, and mvn clean stops at them. A read-only folder stands in.
    reset_fixtures
    mkdir -p "${BGE2E_WORK}/pages/OLD"; touch "${BGE2E_WORK}/pages/OLD/x"; chmod 500 "${BGE2E_WORK}/pages/OLD"
    ( exec 7>>"${lock}"; flock -n 7; run_cleanup --apply 7>&- >/dev/null )
    [[ -d "${BGE2E_WORK}/pages/OLD" ]] || { fail "removed the scratch folder of a running blue/green end-to-end"; return; }
    run_cleanup >/dev/null
    [[ -d "${BGE2E_WORK}/pages/OLD" ]] || { fail "dry-run removed the scratch folder"; return; }
    run_cleanup --apply >/dev/null
    [[ ! -e "${BGE2E_WORK}" ]] || { fail "a killed blue/green run's scratch folder stayed"; chmod -R u+w "${BGE2E_WORK}"; return; }
    ok "a killed blue/green end-to-end is torn down with its volumes and scratch folder; a running one is not touched"
}
test_killed_bluegreen_e2e_is_removed

# ===========================================================================
# 6. Absent resources are tolerated — nothing to clean is not a failure.
# ===========================================================================
test_absent_resources_tolerated() {
    reset_fixtures
    local rc=0
    run_cleanup --apply >/dev/null 2>"${TMP}/stderr.log" || rc=$?
    [[ "${rc}" -eq 0 ]] || { fail "--apply with nothing to clean exited ${rc}: $(cat "${TMP}/stderr.log")"; return; }
    [[ -s "${CALLS}" ]] || { fail "docker was never even queried (expected discovery calls)"; return; }
    grep -qE '(^| )rm( |$)|volume rm|compose.* down' "${CALLS}" \
        && { fail "issued a destructive call despite nothing existing to clean"; return; }
    ok "absent resources are tolerated: exit 0, no destructive call, no crash"
}
test_absent_resources_tolerated

# ===========================================================================
# 7. --prune-images is opt-in; default run never prunes images.
# ===========================================================================
test_prune_images_is_opt_in() {
    reset_fixtures
    run_cleanup --apply >/dev/null || { fail "--apply exited non-zero"; return; }
    grep -q "image prune" "${CALLS}" && { fail "pruned images without --prune-images"; return; }

    reset_fixtures
    run_cleanup --apply --prune-images >/dev/null || { fail "--apply --prune-images exited non-zero"; return; }
    grep -q "image prune" "${CALLS}" || fail "--prune-images did not call docker image prune"
    ok "--prune-images is opt-in: absent by default, invoked only when passed"
}
test_prune_images_is_opt_in

# ===========================================================================
# 8. docker unreachable is tolerated, not a crash.
# ===========================================================================
test_docker_unreachable_tolerated() {
    reset_fixtures
    echo 1 > "${TMP}/docker.info.rc"
    local rc=0
    run_cleanup >/dev/null 2>&1 || rc=$?
    [[ "${rc}" -eq 0 ]] || fail "unreachable docker daemon caused a non-zero exit (${rc}) instead of a graceful no-op"
    ok "an unreachable docker daemon is tolerated (graceful no-op, exit 0)"
}
test_docker_unreachable_tolerated

# ===========================================================================
# 9. --help / usage error behaviour.
# ===========================================================================
test_help_and_usage_error() {
    local out rc=0
    out="$(run_cleanup --help)" || rc=$?
    [[ "${rc}" -eq 0 ]] || fail "--help exited ${rc}"
    grep -q -- "--apply" <<<"${out}" || fail "--help output doesn't document --apply"

    rc=0
    run_cleanup --bogus-flag >/dev/null 2>&1 || rc=$?
    [[ "${rc}" -eq 2 ]] || fail "an unknown flag exited ${rc}, expected 2 (usage error)"
    ok "--help documents --apply; an unknown flag exits 2"
}
test_help_and_usage_error

# ===========================================================================
# 10. Never a blanket prune anywhere in the source.
# ===========================================================================
test_no_blanket_prune_in_source() {
    # Checked against executable lines only — the header comment legitimately
    # names these commands to document that the script never calls them.
    local code_only
    code_only="$(grep -v '^[[:space:]]*#' "${SCRIPT}")"
    grep -qE 'docker (volume prune|system prune)' <<<"${code_only}" \
        && fail "bin/docker-cleanup.sh calls a blanket docker prune"
    grep -qE 'docker container prune' <<<"${code_only}" \
        && fail "bin/docker-cleanup.sh calls docker container prune"
    ok "no blanket docker prune anywhere in the script's executable code"
}
test_no_blanket_prune_in_source

if [[ "${FAILURES}" -ne 0 ]]; then
    echo "test-docker-cleanup: ${FAILURES} failure(s)"
    exit 1
fi
echo "test-docker-cleanup: all passed"
