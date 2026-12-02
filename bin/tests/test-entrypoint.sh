#!/usr/bin/env bash
# Regression guard for docker/entrypoint.sh: with every optional env var unset
# (or set but empty) the container must render exactly the baseline config, so
# a new opt-in feature can never change an existing deployment's output.
#
# Runs the real entrypoint against a scratch CATALINA_HOME with `true` as the
# exec target (no Tomcat, no DB: /opt/wikantik/db/migrate.sh is absent here).
# ENTRYPOINT=<path> overrides the script under test (used to prove the guard
# goes red on a mutated copy).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
ENTRYPOINT="${ENTRYPOINT:-${REPO_ROOT}/docker/entrypoint.sh}"
fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

render() { # render <outdir> [VAR=val ...]
    local out="$1"; shift
    mkdir -p "${out}/lib" "${out}/conf" "${out}/webapps"
    env -i PATH="${PATH}" CATALINA_HOME="${out}" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" true >/dev/null 2>"${out}/stderr" \
        || fail "entrypoint exited non-zero: $(cat "${out}/stderr")"
}

# Every optional WIKANTIK_*/PROXY_* variable the script reads, minus the ones
# that carry required/base values (they appear in both renders identically).
mapfile -t OPTIONAL < <(grep -o '\${\(WIKANTIK_[A-Z0-9_]*\|PROXY_REMOTE_IP_HEADER\)[:}-]' "${ENTRYPOINT}" \
    | sed 's/^\${//; s/[:}-]$//' | sort -u)
[[ ${#OPTIONAL[@]} -gt 10 ]] || fail "found only ${#OPTIONAL[@]} optional vars; extraction broke"

EMPTY_ARGS=()
for v in "${OPTIONAL[@]}"; do EMPTY_ARGS+=("${v}="); done

render "${TMP}/unset"
render "${TMP}/empty" "${EMPTY_ARGS[@]}"

for f in lib/wikantik-custom.properties lib/wikantik-mcp.properties conf/Catalina/localhost/ROOT.xml; do
    [[ -s "${TMP}/unset/${f}" ]] || fail "baseline did not render ${f}"
    diff -u "${TMP}/unset/${f}" "${TMP}/empty/${f}" >&2 \
        || fail "${f} differs between all-unset and all-empty optional env"
done
ok "all-unset and all-empty optional env render identical ${#OPTIONAL[@]}-var output"

# Baseline must not carry any opt-in block.
PROPS="${TMP}/unset/lib/wikantik-custom.properties"
for key in 'embedding.batch-size' 'embedding.commit-batch-size' 'wikantik.sso.' \
           'wikantik.search.dense.backend' 'mail.smtp.host' 'wikantik.analytics.'; do
    if grep -qF -- "${key}" "${PROPS}"; then fail "baseline properties unexpectedly contain ${key}"; fi
done
ok "baseline properties carry no opt-in blocks"

# Tomcat pin agreement: container image, bare-metal installer and the pom's
# Cargo/IT Tomcat must all name the same patch release.
DOCKER_V="$(sed -n 's/^FROM tomcat:\([0-9.]*\)-jdk.*/\1/p' "${REPO_ROOT}/Dockerfile")"
LOCAL_V="$(sed -n 's/^TOMCAT_VERSION="\([0-9.]*\)"/\1/p' "${REPO_ROOT}/bin/deploy-local.sh")"
POM_V="$(sed -n 's#.*<tomcat.version>\(.*\)</tomcat.version>.*#\1#p' "${REPO_ROOT}/pom.xml")"
[[ -n "${DOCKER_V}" && "${DOCKER_V}" == "${LOCAL_V}" && "${LOCAL_V}" == "${POM_V}" ]] \
    || fail "Tomcat drift: Dockerfile=${DOCKER_V} deploy-local=${LOCAL_V} pom=${POM_V}"
ok "Tomcat pinned consistently at ${POM_V}"

# JDBC driver pin agreement. The WAR declares the driver `provided`, so the jar in
# Tomcat's lib/ is the one production runs; it must be the version the unit and IT
# suites resolve from the pom, or the tested driver is not the shipped driver.
POM_JDBC="$(sed -n 's#.*<postgresql-jdbc.version>\(.*\)</postgresql-jdbc.version>.*#\1#p' "${REPO_ROOT}/pom.xml")"
DOCKER_JDBC="$(sed -n 's/^ARG POSTGRES_JDBC_VERSION=\([0-9.]*\)$/\1/p' "${REPO_ROOT}/Dockerfile")"
DEV_JDBC="$(sed -n 's/^ARG POSTGRES_JDBC_VERSION=\([0-9.]*\)$/\1/p' "${REPO_ROOT}/Dockerfile.dev")"
LOCAL_JDBC="$(sed -n 's/^JDBC_VERSION="\([0-9.]*\)"$/\1/p' "${REPO_ROOT}/bin/deploy-local.sh")"
[[ -n "${POM_JDBC}" && "${DOCKER_JDBC}" == "${POM_JDBC}" && "${DEV_JDBC}" == "${POM_JDBC}" \
    && "${LOCAL_JDBC}" == "${POM_JDBC}" ]] \
    || fail "JDBC driver drift: pom=${POM_JDBC} Dockerfile=${DOCKER_JDBC} Dockerfile.dev=${DEV_JDBC} deploy-local=${LOCAL_JDBC}"
ok "PostgreSQL JDBC driver pinned consistently at ${POM_JDBC}"

# JVM heap sizing: WIKANTIK_JVM_MAX_RAM_PERCENTAGE is appended to CATALINA_OPTS
# after the image default (Dockerfile ENV CATALINA_OPTS), and HotSpot takes the
# last occurrence of a -XX flag — so the override must land last, and must leave
# the image default untouched when unset or empty.
IMAGE_OPTS="$(sed -n 's/^ENV CATALINA_OPTS="\(.*\)"$/\1/p' "${REPO_ROOT}/Dockerfile")"
[[ "${IMAGE_OPTS}" == *-XX:MaxRAMPercentage=* ]] || fail "Dockerfile CATALINA_OPTS lost its MaxRAMPercentage default"
heap_pct() { # heap_pct <outdir> [VAR=val ...] — the MaxRAMPercentage the JVM would apply
    local out="$1"; shift
    mkdir -p "${out}/lib" "${out}/conf" "${out}/webapps"
    env -i PATH="${PATH}" CATALINA_HOME="${out}" CATALINA_OPTS="${IMAGE_OPTS}" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" bash -c 'printf "%s" "${CATALINA_OPTS}" > "$1"' _ "${out}/opts" \
        >/dev/null 2>"${out}/stderr" || return 1
    grep -o -- '-XX:MaxRAMPercentage=[^ ]*' "${out}/opts" | tail -1 | cut -d= -f2
}
DEFAULT_PCT="$(heap_pct "${TMP}/heap-unset")" || fail "entrypoint failed: $(cat "${TMP}/heap-unset/stderr")"
[[ "${DEFAULT_PCT}" == "70.0" ]] || fail "unset override changed the heap percentage to '${DEFAULT_PCT}'"
EMPTY_PCT="$(heap_pct "${TMP}/heap-empty" WIKANTIK_JVM_MAX_RAM_PERCENTAGE=)" || fail "empty override failed to boot"
[[ "${EMPTY_PCT}" == "70.0" ]] || fail "empty override changed the heap percentage to '${EMPTY_PCT}'"
SET_PCT="$(heap_pct "${TMP}/heap-set" WIKANTIK_JVM_MAX_RAM_PERCENTAGE=50)" || fail "override 50 failed to boot"
[[ "${SET_PCT}" == "50" ]] || fail "WIKANTIK_JVM_MAX_RAM_PERCENTAGE=50 did not win; JVM would apply '${SET_PCT}'"
ok "WIKANTIK_JVM_MAX_RAM_PERCENTAGE overrides the image heap default and is inert when unset/empty"

i=0
for bad in abc 0 100 150 '50 -Dx=y' '5.' '.5' '50%'; do
    i=$((i + 1))
    if heap_pct "${TMP}/heap-bad-${i}" "WIKANTIK_JVM_MAX_RAM_PERCENTAGE=${bad}" >/dev/null; then
        fail "entrypoint booted with WIKANTIK_JVM_MAX_RAM_PERCENTAGE='${bad}'"
    fi
    grep -q 'WIKANTIK_JVM_MAX_RAM_PERCENTAGE' "${TMP}/heap-bad-${i}/stderr" \
        || fail "rejection of '${bad}' did not name the variable: $(cat "${TMP}/heap-bad-${i}/stderr")"
done
ok "malformed WIKANTIK_JVM_MAX_RAM_PERCENTAGE values refuse to boot"

# Connection-pool hygiene: a half-open TCP connection or hung query must not pin a pooled
# connection forever (driver connect/socket timeouts + keepalive), and validation must run
# on idle connections rather than on every borrow. Container and bare-metal templates agree.
TEMPLATE="${REPO_ROOT}/wikantik-war/src/main/config/tomcat/Wikantik-context.xml.template"
for ctx in "${TMP}/unset/conf/Catalina/localhost/ROOT.xml" "${TEMPLATE}"; do
    for want in 'connectTimeout=10' 'socketTimeout=300' 'tcpKeepAlive=true' \
                'testOnBorrow="false"' 'testWhileIdle="true"' 'timeBetweenEvictionRunsMillis="30000"'; do
        grep -qF -- "${want}" "${ctx}" || fail "${ctx} lacks ${want}"
    done
    if grep -qi 'removeAbandoned="true"' "${ctx}"; then fail "${ctx} must not enable removeAbandoned"; fi
done
ok "container and bare-metal DataSource carry driver timeouts and idle-time validation"

# Reader analytics: WIKANTIK_ANALYTICS_* map onto wikantik.analytics.* keys; website id
# gates everything, read-back URL gates the read-back keys, password is never printed.
analytics() { # analytics <name> [VAR=val ...] - sets ANALYTICS_PROPS; stdout/stderr kept in <out>
    local out="${TMP}/$1"; shift
    mkdir -p "${out}/lib" "${out}/conf" "${out}/webapps"
    env -i PATH="${PATH}" CATALINA_HOME="${out}" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" true >"${out}/stdout" 2>"${out}/stderr" \
        || fail "entrypoint failed: $(cat "${out}/stderr")"
    ANALYTICS_PROPS="${out}/lib/wikantik-custom.properties"
}
analytics an-full WIKANTIK_ANALYTICS_WEBSITE_ID=site-uuid WIKANTIK_ANALYTICS_UPSTREAM=http://u:8085 \
    WIKANTIK_ANALYTICS_READBACK_URL=jdbc:postgresql://h:8087/umami WIKANTIK_ANALYTICS_READBACK_USER=ro_user \
    WIKANTIK_ANALYTICS_READBACK_PASSWORD=s3cr3t-pw
for want in 'wikantik.analytics.website.id       = site-uuid' 'wikantik.analytics.upstream         = http://u:8085' \
            'wikantik.analytics.readback.url      = jdbc:postgresql://h:8087/umami' \
            'wikantik.analytics.readback.user     = ro_user' 'wikantik.analytics.readback.password = s3cr3t-pw'; do
    grep -qxF -- "${want}" "${ANALYTICS_PROPS}" || fail "analytics properties lack: ${want}"
done
if grep -rqF 's3cr3t-pw' "${TMP}/an-full/stdout" "${TMP}/an-full/stderr"; then fail "analytics password was printed"; fi
ok "WIKANTIK_ANALYTICS_* set -> keys present, password not printed"

analytics an-site WIKANTIK_ANALYTICS_WEBSITE_ID=site-uuid WIKANTIK_ANALYTICS_READBACK_PASSWORD=s3cr3t-pw
grep -qxF 'wikantik.analytics.website.id       = site-uuid' "${ANALYTICS_PROPS}" || fail "website id missing"
grep -qE '^wikantik.analytics.upstream +=[[:space:]]*$' "${ANALYTICS_PROPS}" || fail "upstream should default to empty"
if grep -qF 'wikantik.analytics.readback' "${ANALYTICS_PROPS}"; then fail "read-back keys written without a read-back URL"; fi
ok "read-back keys absent without WIKANTIK_ANALYTICS_READBACK_URL"

analytics an-user WIKANTIK_ANALYTICS_WEBSITE_ID=site-uuid WIKANTIK_ANALYTICS_READBACK_URL=jdbc:x
grep -qE '^wikantik.analytics.readback.user +=[[:space:]]+wikantik_ro$' "${ANALYTICS_PROPS}" || fail "read-back user should default to wikantik_ro"
ok "read-back user defaults to wikantik_ro"

analytics an-nosite WIKANTIK_ANALYTICS_READBACK_URL=jdbc:x WIKANTIK_ANALYTICS_READBACK_PASSWORD=s3cr3t-pw
if grep -qF 'wikantik.analytics.' "${ANALYTICS_PROPS}"; then fail "analytics keys written without a website id"; fi
ok "no analytics keys without WIKANTIK_ANALYTICS_WEBSITE_ID"

# Migrating as its own step: WIKANTIK_MIGRATIONS=apply|check and `entrypoint.sh migrate`.
# A stub migrate.sh in a scratch WIKANTIK_DB_DIR records its arguments and exits as told;
# the exec target writes a marker file, so "did Tomcat start" is observable.
mig() { # mig <name> <stub-exit> [VAR=val ...] [-- entrypoint args]; sets MIG_RC, MIG_DIR
    local name="$1" stub_rc="$2"; shift 2
    local vars=()
    while [[ $# -gt 0 && "$1" != "--" ]]; do vars+=("$1"); shift; done
    [[ "${1:-}" == "--" ]] && shift
    MIG_DIR="${TMP}/${name}"
    mkdir -p "${MIG_DIR}/lib" "${MIG_DIR}/conf" "${MIG_DIR}/webapps" "${MIG_DIR}/db"
    cat > "${MIG_DIR}/db/migrate.sh" <<STUB
#!/bin/bash
echo "\$*" >> "${MIG_DIR}/args"
echo "PGPASSWORD=\${PGPASSWORD:-} DB_NAME=\${DB_NAME:-}" >> "${MIG_DIR}/env"
exit ${stub_rc}
STUB
    chmod +x "${MIG_DIR}/db/migrate.sh"
    : > "${MIG_DIR}/db/seed-users.sql"
    mkdir -p "${MIG_DIR}/bin"
    printf '#!/bin/bash\necho "$*" >> "%s/psql.log"\n' "${MIG_DIR}" > "${MIG_DIR}/bin/psql"
    chmod +x "${MIG_DIR}/bin/psql"
    local target=("$@")
    [[ ${#target[@]} -gt 0 ]] || target=(touch "${MIG_DIR}/started")
    MIG_RC=0
    env -i PATH="${MIG_DIR}/bin:${PATH}" CATALINA_HOME="${MIG_DIR}" WIKANTIK_DB_DIR="${MIG_DIR}/db" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p-secret "${vars[@]}" \
        bash "${ENTRYPOINT}" "${target[@]}" >"${MIG_DIR}/stdout" 2>"${MIG_DIR}/stderr" || MIG_RC=$?
}
stub_args() { [[ -f "${MIG_DIR}/args" ]] && cat "${MIG_DIR}/args" || echo "<not called>"; }

mig mig-unset 0
[[ "${MIG_RC}" == 0 && "$(stub_args)" == "" && -f "${MIG_DIR}/started" ]] \
    || fail "unset WIKANTIK_MIGRATIONS: rc=${MIG_RC} args='$(stub_args)' started=$([[ -f ${MIG_DIR}/started ]] && echo y || echo n)"
mig mig-empty 0 WIKANTIK_MIGRATIONS=
[[ "${MIG_RC}" == 0 && "$(stub_args)" == "" && -f "${MIG_DIR}/started" ]] \
    || fail "empty WIKANTIK_MIGRATIONS: rc=${MIG_RC} args='$(stub_args)'"
mig mig-apply 0 WIKANTIK_MIGRATIONS=apply
[[ "${MIG_RC}" == 0 && "$(stub_args)" == "" && -f "${MIG_DIR}/started" ]] \
    || fail "WIKANTIK_MIGRATIONS=apply: rc=${MIG_RC} args='$(stub_args)'"
grep -q 'DB_NAME=w' "${MIG_DIR}/env" || fail "apply did not pass DB_NAME to migrate.sh"
ok "unset, empty and apply run migrate.sh with no arguments, then start"

mig mig-check-ok 0 WIKANTIK_MIGRATIONS=check
[[ "${MIG_RC}" == 0 && "$(stub_args)" == "--check" && -f "${MIG_DIR}/started" ]] \
    || fail "check with nothing pending: rc=${MIG_RC} args='$(stub_args)'"
ok "check with nothing pending runs migrate.sh --check, then starts"

mig mig-check-pending 3 WIKANTIK_MIGRATIONS=check
[[ "${MIG_RC}" != 0 && ! -f "${MIG_DIR}/started" && "$(stub_args)" == "--check" ]] \
    || fail "check with pending: rc=${MIG_RC} args='$(stub_args)' started=$([[ -f ${MIG_DIR}/started ]] && echo y || echo n)"
grep -q 'entrypoint.sh migrate' "${MIG_DIR}/stderr" && grep -q 'WIKANTIK_MIGRATIONS=apply' "${MIG_DIR}/stderr" \
    || fail "check with pending did not say what to do: $(cat "${MIG_DIR}/stderr")"
ok "check with pending migrations refuses to start and says how to proceed"

mig mig-check-error 1 WIKANTIK_MIGRATIONS=check
[[ "${MIG_RC}" != 0 && ! -f "${MIG_DIR}/started" ]] || fail "check with a failing migrate.sh started anyway (rc=${MIG_RC})"
ok "check with a failing migrate.sh refuses to start"

mig mig-check-seed 3 WIKANTIK_MIGRATIONS=check WIKANTIK_SEED_DEV_USERS=true
[[ "${MIG_RC}" != 0 && ! -f "${MIG_DIR}/started" ]] || fail "check+seed with pending started (rc=${MIG_RC})"
[[ ! -s "${MIG_DIR}/psql.log" ]] || fail "psql ran against a database that is not up to date: $(cat "${MIG_DIR}/psql.log")"
mig mig-check-seed-ok 0 WIKANTIK_MIGRATIONS=check WIKANTIK_SEED_DEV_USERS=true
[[ "${MIG_RC}" == 0 && -f "${MIG_DIR}/started" ]] || fail "check-ok+seed did not start (rc=${MIG_RC})"
grep -q -- "-f ${MIG_DIR}/db/seed-users.sql" "${MIG_DIR}/psql.log" || fail "check-ok+seed did not seed: $(cat "${MIG_DIR}/psql.log" 2>&1)"
ok "a database that is not up to date is never seeded or started"

mig mig-cmd 0 -- migrate
[[ "${MIG_RC}" == 0 && "$(stub_args)" == "" && ! -f "${MIG_DIR}/started" && ! -e "${MIG_DIR}/lib/wikantik-custom.properties" ]] \
    || fail "migrate: rc=${MIG_RC} args='$(stub_args)' started/rendered unexpectedly"
mig mig-cmd-fail 7 -- migrate
[[ "${MIG_RC}" == 7 ]] || fail "migrate did not return the stub's status (got ${MIG_RC})"
ok "entrypoint.sh migrate applies, returns migrate.sh's status, renders and starts nothing"

mig mig-bad 0 WIKANTIK_MIGRATIONS=later
[[ "${MIG_RC}" == 1 && ! -f "${MIG_DIR}/args" && ! -f "${MIG_DIR}/started" ]] \
    || fail "WIKANTIK_MIGRATIONS=later: rc=${MIG_RC}"
grep -q 'apply' "${MIG_DIR}/stderr" && grep -q 'check' "${MIG_DIR}/stderr" \
    || fail "rejection did not name the allowed values: $(cat "${MIG_DIR}/stderr")"
ok "an unknown WIKANTIK_MIGRATIONS value exits 1 naming apply and check"

# Without a migrate script: apply skips silently (existing behaviour); check and migrate were
# asked for explicitly and must fail.
run_nostub() { # run_nostub <name> [VAR=val ...] [-- args]; like mig but with no stub
    local name="$1"; shift
    local vars=()
    while [[ $# -gt 0 && "$1" != "--" ]]; do vars+=("$1"); shift; done
    [[ "${1:-}" == "--" ]] && shift
    MIG_DIR="${TMP}/${name}"
    mkdir -p "${MIG_DIR}/lib" "${MIG_DIR}/conf" "${MIG_DIR}/webapps" "${MIG_DIR}/db"
    local target=("$@")
    [[ ${#target[@]} -gt 0 ]] || target=(touch "${MIG_DIR}/started")
    MIG_RC=0
    env -i PATH="${PATH}" CATALINA_HOME="${MIG_DIR}" WIKANTIK_DB_DIR="${MIG_DIR}/db" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p-secret "${vars[@]}" \
        bash "${ENTRYPOINT}" "${target[@]}" >"${MIG_DIR}/stdout" 2>"${MIG_DIR}/stderr" || MIG_RC=$?
}
run_nostub ns-apply
[[ "${MIG_RC}" == 0 && -f "${MIG_DIR}/started" ]] || fail "apply without a migrate script should skip silently (rc=${MIG_RC})"
run_nostub ns-check WIKANTIK_MIGRATIONS=check
[[ "${MIG_RC}" != 0 && ! -f "${MIG_DIR}/started" ]] || fail "check without a migrate script should fail (rc=${MIG_RC})"
grep -q 'migrate.sh' "${MIG_DIR}/stderr" || fail "check error did not name migrate.sh: $(cat "${MIG_DIR}/stderr")"
run_nostub ns-migrate -- migrate
[[ "${MIG_RC}" != 0 ]] || fail "migrate without a migrate script should fail"
ok "a missing migrate.sh is skipped for apply and an error for check and migrate"

for d in mig-unset mig-apply mig-check-pending mig-cmd; do
    if grep -rqF 'p-secret' "${TMP}/${d}/stdout" "${TMP}/${d}/stderr"; then fail "password printed in ${d}"; fi
done
ok "no password in migration output"
