#!/usr/bin/env bash
# Regression guard for docker/entrypoint.sh: with every optional env var unset
# (or set but empty) the container must render exactly the baseline config, so
# a new opt-in feature can never change an existing deployment's output.
#
# Runs the real entrypoint against a scratch WIKANTIK_HOME with `true` as the
# exec target (no wiki, no DB: /opt/wikantik/db/migrate.sh is absent here).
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
    mkdir -p "${out}"
    env -i PATH="${PATH}" WIKANTIK_HOME="${out}" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" true >/dev/null 2>"${out}/stderr" \
        || fail "entrypoint exited non-zero: $(cat "${out}/stderr")"
}

# Every optional WIKANTIK_*/PROXY_* variable the script reads, minus the ones
# that carry required/base values (they appear in both renders identically) and WIKANTIK_HOME, the scratch folder.
# shellcheck disable=SC2016  # the pattern matches a literal ${VAR in the script
mapfile -t OPTIONAL < <(grep -o '\${\(WIKANTIK_[A-Z0-9_]*\|PROXY_REMOTE_IP_HEADER\)[:}-]' "${ENTRYPOINT}" \
    | sed 's/^\${//; s/[:}-]$//' | grep -vx WIKANTIK_HOME | sort -u)
[[ ${#OPTIONAL[@]} -gt 10 ]] || fail "found only ${#OPTIONAL[@]} optional vars; extraction broke"

EMPTY_ARGS=()
for v in "${OPTIONAL[@]}"; do EMPTY_ARGS+=("${v}="); done

render "${TMP}/unset"
render "${TMP}/empty" "${EMPTY_ARGS[@]}"

for f in conf/wikantik-custom.properties conf/wikantik-mcp.properties; do
    [[ -s "${TMP}/unset/${f}" ]] || fail "baseline did not render ${f}"
    diff -u "${TMP}/unset/${f}" "${TMP}/empty/${f}" >&2 \
        || fail "${f} differs between all-unset and all-empty optional env"
done
ok "all-unset and all-empty optional env render identical ${#OPTIONAL[@]}-var output"

# The wiki reads the database settings from the environment (com.wikantik.boot.WikiDatabase): the start script must hand
# them on unchanged, whatever they contain, with the same defaults as the migration step uses.
started_env() { # started_env <name> [VAR=val ...] - the POSTGRES_* the started command sees, in <name>/env
    local out="${TMP}/$1"; shift
    mkdir -p "${out}"
    env -i PATH="${PATH}" WIKANTIK_HOME="${out}" "$@" bash "${ENTRYPOINT}" python3 -I -c '
import os, sys
open(sys.argv[1], "w").writelines("%s=%s\n" % kv for kv in sorted(os.environ.items()) if kv[0].startswith("POSTGRES_"))' \
        "${out}/env" >/dev/null 2>"${out}/stderr" || fail "entrypoint failed: $(cat "${out}/stderr")"
}
# shellcheck disable=SC2016  # the value must arrive as it is
SPECIAL='a&b<c>"d$e\f ${g}'
started_env special POSTGRES_HOST=h POSTGRES_USER="${SPECIAL}" POSTGRES_PASSWORD="${SPECIAL}"
grep -qxF "POSTGRES_USER=${SPECIAL}" "${TMP}/special/env" || fail "user changed: $(cat "${TMP}/special/env")"
grep -qxF "POSTGRES_PASSWORD=${SPECIAL}" "${TMP}/special/env" || fail "password changed"
started_env defaults POSTGRES_HOST= POSTGRES_USER=
[[ "$(cat "${TMP}/defaults/env")" == $'POSTGRES_DB=wikantik\nPOSTGRES_HOST=db\nPOSTGRES_PASSWORD=CHANGEME\nPOSTGRES_PORT=5432\nPOSTGRES_USER=wikantik' ]] \
    || fail "defaults: $(cat "${TMP}/defaults/env")"
ok "database settings reach the wiki unchanged; unset and empty ones get the defaults"

# Every option an operator gives must arrive on the java command line, through the image's own command.
mkdir -p "${TMP}/cmd/app/WEB-INF/lib" "${TMP}/cmd/jdk/bin"
printf '#!/bin/bash\nprintf "%%s\\n" "$@" > "%s/args"\n' "${TMP}/cmd" > "${TMP}/cmd/jdk/bin/java"
chmod +x "${TMP}/cmd/jdk/bin/java"
CMD_LINE="$(sed -n 's/^CMD \[\(.*\)\]$/\1/p' "${REPO_ROOT}/Dockerfile" | tr -d '",')"
[[ "${CMD_LINE}" == "/opt/wikantik/wikantik-run.sh /opt/wikantik/app /opt/wikantik/conf" ]] || fail "unexpected image command: ${CMD_LINE}"
run_cmd() { # run_cmd [VAR=val ...] - the image's command, on scratch folders and a stub java; exit code in CMD_RC
    rm -f "${TMP}/cmd/args"; CMD_RC=0
    env -i PATH="${PATH}" JAVA_HOME="${TMP}/cmd/jdk" WIKANTIK_HOME="${TMP}/cmd" POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" "${REPO_ROOT}/bin/wikantik-run.sh" "${TMP}/cmd/app" "${TMP}/cmd/conf" \
        >/dev/null 2>"${TMP}/cmd/stderr" || CMD_RC=$?
}
run_cmd 'JAVA_OPTS=-Dwikantik.access.privateClusters=a,b -Dwikantik.seo.x="two words" -Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=blue' \
    CATALINA_OPTS=-XX:MaxRAMPercentage=70.0 WIKANTIK_SCIM_TOKEN=tok WIKANTIK_JVM_MAX_RAM_PERCENTAGE=50 PROXY_REMOTE_IP_HEADER=X-Real
[[ ${CMD_RC} == 0 ]] || fail "start failed: $(cat "${TMP}/cmd/stderr")"
for want in -Dwikantik.access.privateClusters=a,b '-Dwikantik.seo.x=two words' -Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=blue \
            -XX:MaxRAMPercentage=70.0 -XX:MaxRAMPercentage=50 -Dwikantik.scim.token=tok -Dwikantik.proxy.remoteIpHeader=X-Real; do
    grep -qxF -- "${want}" "${TMP}/cmd/args" || fail "lost on the way to java: ${want}"
done
run_cmd; grep -qxF -- '-Dwikantik.proxy.remoteIpHeader=CF-Connecting-IP' "${TMP}/cmd/args" || fail "no proxy header by default"
grep -q 'wikantik.proxy.address' "${TMP}/cmd/args" && fail "a proxy is named although PROXY_ADDRESS is unset"
run_cmd PROXY_ADDRESS=proxy,192.0.2.5; grep -qxF -- '-Dwikantik.proxy.address=proxy,192.0.2.5' "${TMP}/cmd/args" || fail "PROXY_ADDRESS did not arrive"
run_cmd 'PROXY_ADDRESS=a -Dx=y'; [[ ${CMD_RC} == 1 ]] || fail "a PROXY_ADDRESS with a space must refuse to start"
ok "every JAVA_OPTS and CATALINA_OPTS option arrives at java"

# A blue/green slot that lost half its options would start as a single wiki beside the active one.
for half in -Dwikantik.ha.mode=lease -Dwikantik.ha.holderId=blue '-Dwikantik.ha.mode=single -Dwikantik.ha.holderId=blue'; do
    run_cmd "JAVA_OPTS=${half}"
    [[ ${CMD_RC} == 1 && ! -e "${TMP}/cmd/args" ]] || fail "started with only '${half}' (exit ${CMD_RC})"
    grep -q 'wikantik.ha.holderId' "${TMP}/cmd/stderr" || fail "the refusal of '${half}' does not say why: $(cat "${TMP}/cmd/stderr")"
done
ok "only one of wikantik.ha.mode=lease and wikantik.ha.holderId refuses to start"

# Development: a WAR mounted at /tmp/Wikantik.war (WIKANTIK_DEV_WAR here) replaces the application.
mkdir -p "${TMP}/dev/app/old" "${TMP}/devwar/WEB-INF/lib"; touch "${TMP}/devwar/WEB-INF/lib/a.jar"
( cd "${TMP}/devwar" && python3 -m zipfile -c "${TMP}/dev.war" WEB-INF/ )
render "${TMP}/dev" WIKANTIK_DEV_WAR="${TMP}/dev.war"
[[ -f "${TMP}/dev/app/WEB-INF/lib/a.jar" && ! -e "${TMP}/dev/app/old" ]] || fail "the mounted WAR was not unpacked in place"
ok "a mounted WAR replaces the application"

# Baseline must not carry any opt-in block.
PROPS="${TMP}/unset/conf/wikantik-custom.properties"
for key in 'embedding.batch-size' 'embedding.commit-batch-size' 'wikantik.sso.' \
           'wikantik.search.dense.backend' 'mail.smtp.host' 'wikantik.analytics.'; do
    if grep -qF -- "${key}" "${PROPS}"; then fail "baseline properties unexpectedly contain ${key}"; fi
done
ok "baseline properties carry no opt-in blocks"

# Tomcat and the PostgreSQL driver come inside the WAR (PackagedLibrariesTest checks their versions): an image that
# brought its own would run something the tests did not.
for f in Dockerfile Dockerfile.dev; do
    if grep -vE '^[[:space:]]*#' "${REPO_ROOT}/${f}" | grep -qiE 'tomcat|postgresql-[0-9$]|repo1.maven'; then fail "${f} brings its own Tomcat or driver"; fi
    grep -q '^FROM eclipse-temurin:25-jdk' "${REPO_ROOT}/${f}" || fail "${f} is not based on eclipse-temurin:25-jdk"
    # The base image is rebuilt less often than Ubuntu publishes fixes, so the build applies them itself.
    grep -qE '^RUN apt-get update && apt-get upgrade -y' "${REPO_ROOT}/${f}" || fail "${f} does not apply Ubuntu's security updates"
    grep -q 'rm -f /usr/bin/pebble' "${REPO_ROOT}/${f}" || fail "${f} keeps pebble, a Go program of the Ubuntu base that nothing here runs"
done
ok "neither image brings its own Tomcat or PostgreSQL driver"

# JVM heap sizing: WIKANTIK_JVM_MAX_RAM_PERCENTAGE is appended to CATALINA_OPTS
# after the image default (Dockerfile ENV CATALINA_OPTS), and HotSpot takes the
# last occurrence of a -XX flag — so the override must land last, and must leave
# the image default untouched when unset or empty.
IMAGE_OPTS="$(sed -n 's/^ENV CATALINA_OPTS="\(.*\)"$/\1/p' "${REPO_ROOT}/Dockerfile")"
[[ "${IMAGE_OPTS}" == *-XX:MaxRAMPercentage=* ]] || fail "Dockerfile CATALINA_OPTS lost its MaxRAMPercentage default"
# Out of memory must end the process so the restart policy replaces it (A6).
[[ "${IMAGE_OPTS}" == *-XX:+ExitOnOutOfMemoryError* ]] || fail "Dockerfile CATALINA_OPTS lacks -XX:+ExitOnOutOfMemoryError"
DEV_OPTS="$(sed -n 's/^ENV CATALINA_OPTS="\(.*\)"$/\1/p' "${REPO_ROOT}/Dockerfile.dev")"
[[ "${DEV_OPTS}" == *-XX:+ExitOnOutOfMemoryError* ]] || fail "Dockerfile.dev CATALINA_OPTS lacks -XX:+ExitOnOutOfMemoryError"
ok "image CATALINA_OPTS carries -XX:+ExitOnOutOfMemoryError"
heap_pct() { # heap_pct <outdir> [VAR=val ...] — the MaxRAMPercentage the JVM would apply
    local out="$1"; shift
    mkdir -p "${out}"
    # shellcheck disable=SC2016  # the inner bash expands ${CATALINA_OPTS}, not this one
    env -i PATH="${PATH}" WIKANTIK_HOME="${out}" CATALINA_OPTS="${IMAGE_OPTS}" \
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

# Reader analytics: WIKANTIK_ANALYTICS_* map onto wikantik.analytics.* keys; website id
# gates everything, read-back URL gates the read-back keys, password is never printed.
analytics() { # analytics <name> [VAR=val ...] - sets ANALYTICS_PROPS; stdout/stderr kept in <out>
    local out="${TMP}/$1"; shift
    mkdir -p "${out}"
    env -i PATH="${PATH}" WIKANTIK_HOME="${out}" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" true >"${out}/stdout" 2>"${out}/stderr" \
        || fail "entrypoint failed: $(cat "${out}/stderr")"
    ANALYTICS_PROPS="${out}/conf/wikantik-custom.properties"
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
# the exec target writes a marker file, so "did the wiki start" is observable.
mig() { # mig <name> <stub-exit> [VAR=val ...] [-- entrypoint args]; sets MIG_RC, MIG_DIR
    local name="$1" stub_rc="$2"; shift 2
    local vars=()
    while [[ $# -gt 0 && "$1" != "--" ]]; do vars+=("$1"); shift; done
    [[ "${1:-}" == "--" ]] && shift
    MIG_DIR="${TMP}/${name}"
    mkdir -p "${MIG_DIR}" "${MIG_DIR}/db"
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
    env -i PATH="${MIG_DIR}/bin:${PATH}" WIKANTIK_HOME="${MIG_DIR}" WIKANTIK_DB_DIR="${MIG_DIR}/db" \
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
if ! grep -q 'docker compose run --rm wikantik migrate' "${MIG_DIR}/stderr" || grep -q 'entrypoint.sh migrate' "${MIG_DIR}/stderr" \
    || ! grep -q 'WIKANTIK_MIGRATIONS=apply' "${MIG_DIR}/stderr"; then
    fail "check with pending did not say what to do: $(cat "${MIG_DIR}/stderr")"
fi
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
[[ "${MIG_RC}" == 0 && "$(stub_args)" == "" && ! -f "${MIG_DIR}/started" && ! -e "${MIG_DIR}/conf/wikantik-custom.properties" ]] \
    || fail "migrate: rc=${MIG_RC} args='$(stub_args)' started/rendered unexpectedly"
mig mig-cmd-fail 7 -- migrate
[[ "${MIG_RC}" == 7 ]] || fail "migrate did not return the stub's status (got ${MIG_RC})"
ok "entrypoint.sh migrate applies, returns migrate.sh's status, renders and starts nothing"

mig mig-bad 0 WIKANTIK_MIGRATIONS=later
[[ "${MIG_RC}" == 1 && ! -f "${MIG_DIR}/args" && ! -f "${MIG_DIR}/started" ]] \
    || fail "WIKANTIK_MIGRATIONS=later: rc=${MIG_RC}"
if ! grep -q 'apply' "${MIG_DIR}/stderr" || ! grep -q 'check' "${MIG_DIR}/stderr"; then
    fail "rejection did not name the allowed values: $(cat "${MIG_DIR}/stderr")"
fi
ok "an unknown WIKANTIK_MIGRATIONS value exits 1 naming apply and check"

# Without a migrate script: apply skips silently (existing behaviour); check and migrate were
# asked for explicitly and must fail.
run_nostub() { # run_nostub <name> [VAR=val ...] [-- args]; like mig but with no stub
    local name="$1"; shift
    local vars=()
    while [[ $# -gt 0 && "$1" != "--" ]]; do vars+=("$1"); shift; done
    [[ "${1:-}" == "--" ]] && shift
    MIG_DIR="${TMP}/${name}"
    mkdir -p "${MIG_DIR}" "${MIG_DIR}/db"
    local target=("$@")
    [[ ${#target[@]} -gt 0 ]] || target=(touch "${MIG_DIR}/started")
    MIG_RC=0
    env -i PATH="${PATH}" WIKANTIK_HOME="${MIG_DIR}" WIKANTIK_DB_DIR="${MIG_DIR}/db" \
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

# `entrypoint.sh contract-check deploy|rollback VERSION`: does the schema fit the version
# running (deploy: pending migrations) or about to run (rollback: applied migrations)?
# Stubs for migrate.sh and contract-check.sh in a scratch WIKANTIK_DB_DIR record what
# they were asked and answer as told. <contract-rc> is the exit of `against`; CARRIES_RC that
# of `carries`; STATUS_RC that of `migrate.sh --status`; PENDING what --pending prints.
cc() { # cc <name> <migrate-rc> <contract-rc> [-- entrypoint args]; sets MIG_RC, MIG_DIR
    local name="$1" mrc="$2" crc="$3"; shift 3
    [[ "${1:-}" == "--" ]] && shift
    MIG_DIR="${TMP}/${name}"
    mkdir -p "${MIG_DIR}" "${MIG_DIR}/db/migrations"
    cat > "${MIG_DIR}/db/migrate.sh" <<STUB
#!/bin/bash
echo "\$*" >> "${MIG_DIR}/args"
echo "PGPASSWORD=\${PGPASSWORD:-} DB_NAME=\${DB_NAME:-}" >> "${MIG_DIR}/env"
case "\$1" in
  --pending) printf '${PENDING:-V101__a\nV102__b}\n' ;;
  --status)  printf 'Applied migrations in w:\nV001__x  2026-01-01\nV002__y  2026-01-02\n'; [[ ${mrc} != 0 ]] || exit ${STATUS_RC:-0} ;;
esac
exit ${mrc}
STUB
    cat > "${MIG_DIR}/db/contract-check.sh" <<STUB
#!/bin/bash
if [[ "\$1" == carries ]]; then
    echo "\$*" >> "${MIG_DIR}/carries-args"; cat "\$3" > "${MIG_DIR}/carries-list"
    exit ${CARRIES_RC:-0}
fi
echo "\$*" >> "${MIG_DIR}/cc-args"
cat "\$4" > "${MIG_DIR}/cc-list"
exit ${crc}
STUB
    chmod +x "${MIG_DIR}/db/migrate.sh" "${MIG_DIR}/db/contract-check.sh"
    MIG_RC=0
    env -i PATH="${PATH}" WIKANTIK_HOME="${MIG_DIR}" WIKANTIK_DB_DIR="${MIG_DIR}/db" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p-secret \
        bash "${ENTRYPOINT}" "$@" >"${MIG_DIR}/stdout" 2>"${MIG_DIR}/stderr" || MIG_RC=$?
}
cc_not_started() { [[ ! -e "${MIG_DIR}/started" && ! -e "${MIG_DIR}/conf/wikantik-custom.properties" ]]; }

cc cc-deploy 0 0 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 0 ]] || fail "contract-check deploy ok: rc=${MIG_RC}: $(cat "${MIG_DIR}/stderr")"
[[ "$(cat "${MIG_DIR}/args")" == $'--pending\n--status' ]] || fail "deploy asked migrate.sh '$(cat "${MIG_DIR}/args")', not --pending then --status"
read -r cc_a cc_v cc_d _ cc_m < "${MIG_DIR}/cc-args"
[[ "${cc_a} ${cc_v} ${cc_d} ${cc_m}" == "against 2.8.0 ${MIG_DIR}/db/migrations deploy" ]] || fail "contract-check.sh got: $(cat "${MIG_DIR}/cc-args")"
[[ "$(cat "${MIG_DIR}/cc-list")" == $'V101__a\nV102__b' ]] || fail "deploy list was: $(cat "${MIG_DIR}/cc-list")"
grep -q "^carries ${MIG_DIR}/db/migrations " "${MIG_DIR}/carries-args" || fail "deploy did not ask about the applied set: $(cat "${MIG_DIR}/carries-args")"
[[ "$(cat "${MIG_DIR}/carries-list")" == $'V001__x\nV002__y' ]] || fail "deploy's applied list was: $(cat "${MIG_DIR}/carries-list")"
cc_not_started || fail "contract-check rendered config or started"
ok "contract-check deploy lists the pending migrations, checks them against the running version, starts nothing"

cc cc-deploy-refused 0 1 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 1 ]] || fail "refusal not passed on: rc=${MIG_RC}"
cc cc-deploy-unknown 0 1 -- contract-check deploy unknown
if [[ "${MIG_RC}" != 1 ]] || ! grep -q '^against unknown ' "${MIG_DIR}/cc-args"; then fail "unknown version: rc=${MIG_RC} args=$(cat "${MIG_DIR}/cc-args")"; fi
ok "contract-check returns contract-check.sh's refusal, for a version or unknown"

# An applied migration at V100 or later that this image lacks has its own exit code: another image must judge.
CARRIES_RC=4 cc cc-deploy-ahead 0 0 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 4 ]] || fail "deploy on a database ahead of the image: rc=${MIG_RC}, want 4"
CARRIES_RC=4 cc cc-deploy-ahead-refused 0 1 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 1 ]] || fail "a refused pending migration comes first: rc=${MIG_RC}, want 1"
CARRIES_RC=4 cc cc-rollback-ahead 0 0 -- contract-check rollback 2.7.0
[[ "${MIG_RC}" == 4 && ! -e "${MIG_DIR}/cc-args" ]] || fail "rollback on a database ahead of the image: rc=${MIG_RC}, want 4 and no verdict"
CARRIES_RC=2 cc cc-carries-broken 0 0 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 1 ]] || fail "a carries that fails is not exit 4 and not a pass: rc=${MIG_RC}"
STATUS_RC=1 cc cc-deploy-status-fails 0 0 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 1 ]] || fail "an applied set that cannot be read must fail the deploy check: rc=${MIG_RC}"
STATUS_RC=1 PENDING='V001__schema_migrations\nV002__y' cc cc-deploy-empty-db 0 0 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" == 0 && "$(cat "${MIG_DIR}/args")" == "--pending" ]] || fail "a database without a tracker has nothing applied: rc=${MIG_RC}"
ok "contract-check exits 4 when an applied V100+ migration is not in the image"

cc cc-rollback 0 0 -- contract-check rollback 2.7.0
[[ "${MIG_RC}" == 0 && "$(cat "${MIG_DIR}/args")" == "--status" ]] || fail "rollback: rc=${MIG_RC} migrate args=$(cat "${MIG_DIR}/args")"
grep -q '^against 2.7.0 .* rollback$' "${MIG_DIR}/cc-args" || fail "rollback contract-check args: $(cat "${MIG_DIR}/cc-args")"
[[ "$(cat "${MIG_DIR}/cc-list")" == $'V001__x\nV002__y' ]] || fail "rollback list was: $(cat "${MIG_DIR}/cc-list")"
cc cc-rollback-refused 0 1 -- contract-check rollback 2.7.0
[[ "${MIG_RC}" == 1 ]] || fail "rollback refusal not passed on: rc=${MIG_RC}"
ok "contract-check rollback lists the applied versions (not the --status header) and checks them against the target"

cc cc-migrate-fails 1 0 -- contract-check deploy 2.8.0
[[ "${MIG_RC}" != 0 && ! -e "${MIG_DIR}/cc-args" ]] || fail "a failing migrate.sh was read as nothing to check (rc=${MIG_RC})"
cc cc-migrate-fails-rb 1 0 -- contract-check rollback 2.8.0
[[ "${MIG_RC}" != 0 && ! -e "${MIG_DIR}/cc-args" ]] || fail "a failing migrate.sh --status was read as nothing to check (rc=${MIG_RC})"
ok "contract-check fails when migrate.sh fails, and never asks contract-check.sh"

cc cc-noargs 0 0 -- contract-check
[[ "${MIG_RC}" == 2 && -s "${MIG_DIR}/stderr" ]] || fail "no mode: rc=${MIG_RC}"
cc cc-badmode 0 0 -- contract-check sideways 2.8.0
[[ "${MIG_RC}" == 2 && -s "${MIG_DIR}/stderr" ]] || fail "unknown mode: rc=${MIG_RC}"
cc cc-nover 0 0 -- contract-check deploy
[[ "${MIG_RC}" == 2 && -s "${MIG_DIR}/stderr" && ! -e "${MIG_DIR}/args" ]] || fail "no version: rc=${MIG_RC}"
ok "contract-check with a missing or unknown argument exits 2 with a message"

run_nostub cc-nostub -- contract-check deploy 2.8.0
[[ "${MIG_RC}" != 0 ]] || fail "contract-check without scripts should fail"
ok "contract-check without the scripts is an error"

for d in cc-deploy cc-deploy-refused cc-rollback cc-migrate-fails; do
    if grep -rqF 'p-secret' "${TMP}/${d}/stdout" "${TMP}/${d}/stderr"; then fail "password printed in ${d}"; fi
done
ok "no password in contract-check output"

for d in mig-unset mig-apply mig-check-pending mig-cmd; do
    if grep -rqF 'p-secret' "${TMP}/${d}/stdout" "${TMP}/${d}/stderr"; then fail "password printed in ${d}"; fi
done
ok "no password in migration output"

# With WIKANTIK_TEST_IMAGE naming a built image: it holds the application, and none of the "java -jar" launcher.
if [[ -n "${WIKANTIK_TEST_IMAGE:-}" ]]; then
    docker run --rm --entrypoint sh "${WIKANTIK_TEST_IMAGE}" -c \
        'test -d /opt/wikantik/app/WEB-INF/lib && test -f /opt/wikantik/conf/log4j2.xml && ! test -e /opt/wikantik/app/org' \
        || fail "image ${WIKANTIK_TEST_IMAGE} lacks the application or serves the launcher classes"
    ok "image ${WIKANTIK_TEST_IMAGE} carries the application"
fi

# A local build must say what it is: without its own version label the image inherits the base image's
# org.opencontainers.image.version (Ubuntu's "26.04"), which bin/bluegreen.sh shows as the slot
# version. The release workflow's --label overrides it with the release X.Y.Z.
grep -qE '^ARG WIKANTIK_VERSION=dev$' "${REPO_ROOT}/Dockerfile" \
    || fail "Dockerfile lacks ARG WIKANTIK_VERSION=dev"
# shellcheck disable=SC2016  # a literal ${WIKANTIK_VERSION} in the Dockerfile
grep -qF 'LABEL org.opencontainers.image.version="${WIKANTIK_VERSION}"' "${REPO_ROOT}/Dockerfile" \
    || fail "Dockerfile lacks LABEL org.opencontainers.image.version=\"\${WIKANTIK_VERSION}\""
grep -qE '^[[:space:]]+org\.opencontainers\.image\.version=\$\{\{ steps\.version\.outputs\.version \}\}' \
    "${REPO_ROOT}/.github/workflows/release.yml" \
    || fail "the release workflow no longer sets org.opencontainers.image.version as a build label"
ok "local builds carry their own version label (dev); releases override it"

# Replica overlay (blue/green stage E): WIKANTIK_REPLICA=true appends the image's replica.properties to
# wikantik-custom.properties, after everything else, so its outbound switches win (a properties file keeps the last
# value of a key). Unset, empty or false leaves the output byte-identical. The repo copy stands in for the image's.
REPLICA_PROPS="${REPO_ROOT}/docker/config/replica.properties"
[[ -s "${REPLICA_PROPS}" ]] || fail "docker/config/replica.properties missing or empty"
rep() { # rep <name> [VAR=val ...] - render with the repo's replica.properties; sets REP_RC, REP_DIR
    REP_DIR="${TMP}/$1"; shift
    mkdir -p "${REP_DIR}"
    REP_RC=0
    env -i PATH="${PATH}" WIKANTIK_HOME="${REP_DIR}" WIKANTIK_REPLICA_PROPERTIES="${REPLICA_PROPS}" \
        POSTGRES_HOST=db POSTGRES_DB=w POSTGRES_USER=u POSTGRES_PASSWORD=p "$@" \
        bash "${ENTRYPOINT}" touch "${REP_DIR}/started" >"${REP_DIR}/stdout" 2>"${REP_DIR}/stderr" || REP_RC=$?
}
last_value() { # last_value <file> <key> - the value a properties loader keeps (last occurrence, trimmed)
    awk -v k="$2" '{ line=$0; sub(/^[ \t]+/, "", line); if (line ~ /^[#!]/) next
                     split(line, kv, /[ \t]*[=:][ \t]*/); if (kv[1] != k) next
                     v=line; sub(/^[^=:]*[=:][ \t]*/, "", v); sub(/[ \t]+$/, "", v); last=v; found=1 }
                   END { if (found) print last; else print "<absent>" }' "$1"
}
REP_OPTS=(WIKANTIK_SSO_ENABLED=true WIKANTIK_SSO_OIDC_CLIENT_SECRET=sso-x MAIL_SMTP_HOST=smtp.example.invalid
          MAIL_SMTP_ACCOUNT=acct MAIL_SMTP_PASSWORD=mail-x WIKANTIK_ANALYTICS_WEBSITE_ID=site
          WIKANTIK_ANALYTICS_UPSTREAM=http://umami.example.invalid WIKANTIK_ANALYTICS_READBACK_URL=jdbc:x
          WIKANTIK_INDEXNOW_API_KEY=ink WIKANTIK_CONNECTORS_CRYPTO_KEY=ck WIKANTIK_DENSE_BACKEND=lucene-hnsw)
CUSTOM=conf/wikantik-custom.properties

rep rep-unset
cmp -s "${TMP}/unset/${CUSTOM}" "${REP_DIR}/${CUSTOM}" || fail "unset WIKANTIK_REPLICA changed the baseline render"
rep rep-false WIKANTIK_REPLICA=false
cmp -s "${TMP}/unset/${CUSTOM}" "${REP_DIR}/${CUSTOM}" || fail "WIKANTIK_REPLICA=false changed the baseline render"
rep rep-off "${REP_OPTS[@]}"
rep rep-off-false "${REP_OPTS[@]}" WIKANTIK_REPLICA=false
cmp -s "${TMP}/rep-off/${CUSTOM}" "${REP_DIR}/${CUSTOM}" || fail "WIKANTIK_REPLICA=false changed a render with options set"
cmp -s "${TMP}/unset/conf/wikantik-mcp.properties" "${TMP}/rep-false/conf/wikantik-mcp.properties" || fail "WIKANTIK_REPLICA=false changed conf/wikantik-mcp.properties"
ok "WIKANTIK_REPLICA unset, empty or false leaves the rendered files byte-identical"

STAFF_OPTS=(WIKANTIK_SSO_STAFF_DISCOVERY_URI=https://auth.example.invalid/realms/internal/.well-known/openid-configuration
            WIKANTIK_SSO_STAFF_CLIENT_SECRET=staff-x)
rep staff-off "${REP_OPTS[@]}" "${STAFF_OPTS[@]}"
cmp -s "${TMP}/rep-off/${CUSTOM}" "${REP_DIR}/${CUSTOM}" || fail "staff settings without WIKANTIK_SSO_STAFF_ENABLED changed the render"
rep staff-no-sso "${STAFF_OPTS[@]}" WIKANTIK_SSO_STAFF_ENABLED=true
cmp -s "${TMP}/unset/${CUSTOM}" "${REP_DIR}/${CUSTOM}" || fail "a staff provider without WIKANTIK_SSO_ENABLED changed the render"
rep staff-on "${REP_OPTS[@]}" "${STAFF_OPTS[@]}" WIKANTIK_SSO_STAFF_ENABLED=true
for want in enabled=true clientId=wikantik administrationHours=10 accountLinkClaim=google_sub clientSecret=staff-x "scope=openid profile email" "discoveryUri=${STAFF_OPTS[0]#*=}"; do
    [[ "$(last_value "${REP_DIR}/${CUSTOM}" "wikantik.sso.staff.${want%%=*}")" == "${want#*=}" ]] || fail "staff: ${want} not rendered"
done
[[ "$(last_value "${REP_DIR}/${CUSTOM}" wikantik.sso.oidc.clientSecret)" == sso-x ]] || fail "the readers' secret changed"
if grep -q staff-x "${REP_DIR}/stdout" "${REP_DIR}/stderr"; then fail "the staff secret was printed"; fi
ok "WIKANTIK_SSO_STAFF_* adds the staff provider only with both switches on, beside the readers' settings"

TOKEN_ISSUER=https://auth.example.invalid/realms/internal
rep tokens-half WIKANTIK_SERVICE_TOKENS_KEYS_URI=http://keys.example.invalid/certs WIKANTIK_SERVICE_TOKENS_AUDIENCE=x
cmp -s "${TMP}/unset/${CUSTOM}" "${REP_DIR}/${CUSTOM}" || fail "programs' token settings without an issuer changed the render"
rep tokens-on WIKANTIK_SERVICE_TOKENS_ISSUER="${TOKEN_ISSUER}" WIKANTIK_SERVICE_TOKENS_KEYS_URI=http://keys.example.invalid/certs
for want in "issuer=${TOKEN_ISSUER}" keysUri=http://keys.example.invalid/certs audience=api-wikantik; do
    [[ "$(last_value "${REP_DIR}/${CUSTOM}" "wikantik.serviceTokens.${want%%=*}")" == "${want#*=}" ]] || fail "programs' tokens: ${want} not rendered"
done
ok "WIKANTIK_SERVICE_TOKENS_* takes effect only with an issuer"

rep rep-on "${REP_OPTS[@]}" WIKANTIK_REPLICA=true
[[ "${REP_RC}" == 0 && -f "${REP_DIR}/started" ]] || fail "WIKANTIK_REPLICA=true did not start: rc=${REP_RC} $(cat "${REP_DIR}/stderr")"
cmp -s <(cat "${TMP}/rep-off/${CUSTOM}"; printf '\n'; cat "${REPLICA_PROPS}") "${REP_DIR}/${CUSTOM}" \
    || fail "WIKANTIK_REPLICA=true must append replica.properties (after a blank line) to the otherwise unchanged render, last:
$(diff <(cat "${TMP}/rep-off/${CUSTOM}"; printf '\n'; cat "${REPLICA_PROPS}") "${REP_DIR}/${CUSTOM}" | head -20)"
cmp -s "${TMP}/rep-off/conf/wikantik-mcp.properties" "${REP_DIR}/conf/wikantik-mcp.properties" || fail "WIKANTIK_REPLICA=true changed conf/wikantik-mcp.properties"
grep -qi 'replica' "${REP_DIR}/stdout" || fail "replica mode is not announced on stdout"
ok "WIKANTIK_REPLICA=true appends replica.properties after everything else and changes nothing else"

ON="${REP_DIR}/${CUSTOM}"
check_off() { # check_off <key> <want>
    local got; got="$(last_value "${ON}" "$1")"
    [[ "${got}" == "$2" ]] || fail "replica: $1 resolves to '${got}', want '$2'"
}
check_off wikantik.connectors.enabled false
check_off wikantik.sso.enabled false
check_off wikantik.indexnow.apiKey ''
check_off mail.smtp.host 127.0.0.1
check_off mail.smtp.account ''
check_off mail.smtp.password ''
check_off wikantik.admin.notification.email ''
check_off wikantik.analytics.website.id ''
check_off wikantik.analytics.upstream ''
check_off wikantik.analytics.readback.url ''
check_off wikantik.analytics.readback.password ''
check_off wikantik.cache.memcached.servers ''
[[ "$(last_value "${ON}" wikantik.search.dense.backend)" == lucene-hnsw ]] || fail "replica overlay must not touch the dense backend"
if grep -qE '^[[:space:]]*wikantik\.search\.embedding\.' "${REPLICA_PROPS}"; then fail "replica.properties must leave the embedder to .env"; fi
ok "with the overlay every outbound switch resolves off; the embedder and dense backend stay with .env"

# Every key in replica.properties carries a comment in its block saying what it stops.
awk '/^[[:space:]]*$/ { c=0; next } /^[[:space:]]*#/ { c=1; next } !c { print "uncommented: " $0; bad=1 } END { exit bad }' \
    "${REPLICA_PROPS}" >&2 || fail "every key in replica.properties needs a comment above it"
ok "every replica.properties key is commented"

rep rep-bad WIKANTIK_REPLICA=yes
[[ "${REP_RC}" == 1 && ! -f "${REP_DIR}/started" ]] || fail "WIKANTIK_REPLICA=yes should refuse to boot (rc=${REP_RC})"
grep -q 'WIKANTIK_REPLICA' "${REP_DIR}/stderr" || fail "the refusal does not name WIKANTIK_REPLICA: $(cat "${REP_DIR}/stderr")"
rep rep-nofile WIKANTIK_REPLICA=true WIKANTIK_REPLICA_PROPERTIES="${TMP}/no-such.properties"
[[ "${REP_RC}" == 1 && ! -f "${REP_DIR}/started" ]] || fail "WIKANTIK_REPLICA=true without the overlay file must not boot (rc=${REP_RC})"
grep -q 'no-such.properties' "${REP_DIR}/stderr" || fail "the refusal does not name the missing file: $(cat "${REP_DIR}/stderr")"
ok "an unknown WIKANTIK_REPLICA value or a missing overlay file refuses to boot"

# shellcheck disable=SC2016  # the pattern matches a literal ${WIKANTIK_REPLICA_PROPERTIES:- in the script
IMAGE_PATH="$(sed -n 's/.*\${WIKANTIK_REPLICA_PROPERTIES:-\([^}]*\)}.*/\1/p' "${ENTRYPOINT}" | head -1)"
[[ -n "${IMAGE_PATH}" ]] || fail "entrypoint names no default path for replica.properties"
grep -qE "^COPY docker/config/replica\.properties ${IMAGE_PATH}\$" "${REPO_ROOT}/Dockerfile" \
    || fail "Dockerfile does not copy docker/config/replica.properties to ${IMAGE_PATH}"
ok "the Dockerfile puts replica.properties where the entrypoint looks (${IMAGE_PATH})"
