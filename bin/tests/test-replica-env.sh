#!/usr/bin/env bash
# Tests for bin/replica-env.sh: it turns a production env file into a replica's env file. Runs on a made-up
# fixture only; never reads a real .env, .env.prod or remote.env.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="${REPO_ROOT}/bin/replica-env.sh"

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT

fail() { echo "FAIL: $*" >&2; exit 1; }
ok()   { echo "ok: $*"; }

[[ -x "${SCRIPT}" ]] || fail "bin/replica-env.sh missing or not executable"

# Every value below is invented. "fixture-" marks the ones that must never be printed.
SRC="${TMP}/source.env"
cat > "${SRC}" <<'EOF'
# a made-up production env file
POSTGRES_DB=wikantik
POSTGRES_USER=wikantik
POSTGRES_PASSWORD=fixture-pg-secret-111
POSTGRES_HOST=db
WIKANTIK_BASE_URL=https://wiki.kept-host.invalid/
WIKANTIK_DENSE_BACKEND=lucene-hnsw
WIKANTIK_JVM_MAX_RAM_PERCENTAGE=60
WIKANTIK_EMBEDDING_BASE_URL=http://kept-embedder.invalid:11434
WIKANTIK_EMBEDDING_BATCH_SIZE=8
WIKANTIK_SSO_ENABLED=true
WIKANTIK_SSO_TYPE=oidc
WIKANTIK_SSO_OIDC_DISCOVERY_URI=https://fixture-idp.invalid/.well-known/openid-configuration
WIKANTIK_SSO_OIDC_CLIENT_ID=fixture-client-id-222
WIKANTIK_SSO_OIDC_CLIENT_SECRET=fixture-sso-secret-333
MAIL_SMTP_HOST=fixture-smtp.invalid
MAIL_SMTP_PORT=587
MAIL_SMTP_ACCOUNT=fixture-account
MAIL_SMTP_PASSWORD=fixture-mail-secret-444
MAIL_FROM=fixture-from@fixture-host.invalid
WIKANTIK_ANALYTICS_WEBSITE_ID=fixture-site-555
WIKANTIK_ANALYTICS_UPSTREAM=http://fixture-umami.invalid:8085
WIKANTIK_ANALYTICS_READBACK_URL=jdbc:postgresql://fixture-umami.invalid:8087/umami
WIKANTIK_ANALYTICS_READBACK_PASSWORD=fixture-ro-secret-666
WIKANTIK_INDEXNOW_API_KEY=fixture-indexnow-777
WIKANTIK_SCIM_TOKEN=fixture-scim-888
WIKANTIK_CONNECTORS_CRYPTO_KEY=fixture-crypto-999
CLOUDFLARE_TUNNEL_TOKEN=fixture-tunnel-000
SOME_FUTURE_API_TOKEN=fixture-future-aaa
#MAIL_SMTP_PASSWORD=fixture-commented-bbb
BACKUP_DIR=/home/someone/wikantik/backups
BACKUP_METRICS_DIR=/textfile
BACKUP_TEXTFILE_DIR=/var/lib/jakemon/textfile
wikantik_public_baseURL=https://public.kept-host.invalid/
IT_EMBED_URL=http://it.kept-embedder.invalid:11434
DB_HOST_BIND=172.17.0.1
WIKANTIK_REPLICA=false
export WIKANTIK_LUCENE_DIRECTORY=mmap
QUOTED_SETTING="a value with spaces"
JAVA_OPTS="-Xmx2g -XX:+UseG1GC"
wikantik_work_notify_webhooks_enabled=true
wikantik_work_notify_email_enabled=true
wikantik_connectors_enabled=true
mail_smtp_host=fixture-lower-smtp.invalid
wikantik.sso.enabled=true
EOF

# The replica's own addresses, given by the owner. Made up; they must reach the output and never be printed.
BASE="http://replica-base.example.test:8080/"
EMBED="http://replica-embed.example.test:11434"
ARGS=(--base-url "${BASE}" --embedder-url "${EMBED}")

# --- help and usage ---
# captured first: grep -q exits at the first match, and the long --help then dies of SIGPIPE under pipefail
help_out="$("${SCRIPT}" --help)"
grep -q 'replica-env.sh --base-url URL --embedder-url URL SOURCE_ENV OUT_ENV' <<<"${help_out}" || fail "--help does not show the usage"
"${SCRIPT}" --help | grep -c 'replica-textfile' >/dev/null || fail "--help does not name the scratch metrics folder"
rc=0; "${SCRIPT}" "${ARGS[@]}" "${SRC}" >/dev/null 2>&1 || rc=$?
[[ "${rc}" == 2 ]] || fail "one argument should exit 2, got ${rc}"
rc=0; "${SCRIPT}" --embedder-url "${EMBED}" "${SRC}" "${TMP}/x.env" >/dev/null 2>&1 || rc=$?
[[ "${rc}" == 2 && ! -e "${TMP}/x.env" ]] || fail "without --base-url it must exit 2 and write nothing (rc=${rc})"
rc=0; "${SCRIPT}" --base-url "${BASE}" "${SRC}" "${TMP}/x.env" >/dev/null 2>&1 || rc=$?
[[ "${rc}" == 2 && ! -e "${TMP}/x.env" ]] || fail "without --embedder-url it must exit 2 and write nothing (rc=${rc})"
for bad in 'ftp://h/' 'not a url' '' 'http://h/
INJECTED=1'; do
    rc=0; "${SCRIPT}" --base-url "${bad}" --embedder-url "${EMBED}" "${SRC}" "${TMP}/x.env" >/dev/null 2>&1 || rc=$?
    [[ "${rc}" == 2 && ! -e "${TMP}/x.env" ]] || fail "--base-url '${bad}' must be refused with exit 2 (rc=${rc})"
    rc=0; "${SCRIPT}" --base-url "${BASE}" --embedder-url "${bad}" "${SRC}" "${TMP}/x.env" >/dev/null 2>&1 || rc=$?
    [[ "${rc}" == 2 && ! -e "${TMP}/x.env" ]] || fail "--embedder-url '${bad}' must be refused with exit 2 (rc=${rc})"
done
rc=0; "${SCRIPT}" "${ARGS[@]}" "${TMP}/nope.env" "${TMP}/x.env" >/dev/null 2>&1 || rc=$?
[[ "${rc}" != 0 && ! -e "${TMP}/x.env" ]] || fail "a missing source should fail and write nothing (rc=${rc})"
rc=0; "${SCRIPT}" "${ARGS[@]}" "${SRC}" "${SRC}" >/dev/null 2>&1 || rc=$?
if [[ "${rc}" == 0 ]] || ! grep -q 'fixture-pg-secret-111' "${SRC}"; then fail "source == output must be refused and leave the source alone"; fi
ok "--help, wrong arguments, missing or malformed --base-url/--embedder-url, a missing source and source == output"

# --- the transform ---
OUT="${TMP}/replica.env"
"${SCRIPT}" "${ARGS[@]}" "${SRC}" "${OUT}" >"${TMP}/stdout" 2>"${TMP}/stderr" || fail "replica-env.sh failed: $(cat "${TMP}/stderr")"
[[ -s "${OUT}" ]] || fail "no output written"
[[ "$(stat -c %a "${OUT}")" == 600 ]] || fail "output mode is $(stat -c %a "${OUT}"), want 600"

if [[ "$(grep -c '^WIKANTIK_REPLICA=' "${OUT}")" != 1 ]] || ! grep -qx 'WIKANTIK_REPLICA=true' "${OUT}"; then
    fail "output must carry exactly one WIKANTIK_REPLICA=true: $(grep '^WIKANTIK_REPLICA' "${OUT}")"
fi
ok "WIKANTIK_REPLICA=true, once"

[[ "$(grep -c '^POSTGRES_PASSWORD=' "${OUT}")" == 1 ]] || fail "output must carry exactly one POSTGRES_PASSWORD"
pw="$(sed -n 's/^POSTGRES_PASSWORD=//p' "${OUT}")"
[[ "${pw}" =~ ^[0-9a-f]{32}$ ]] || fail "POSTGRES_PASSWORD is not a fresh 32-hex value"
[[ "${pw}" != "fixture-pg-secret-111" ]] || fail "POSTGRES_PASSWORD was copied from the source"
OUT2="${TMP}/replica2.env"
"${SCRIPT}" --embedder-url="${EMBED}" "${SRC}" --base-url="${BASE}" "${OUT2}" >/dev/null 2>&1 || fail "second run failed"
[[ "$(sed -n 's/^POSTGRES_PASSWORD=//p' "${OUT2}")" != "${pw}" ]] || fail "two runs produced the same password"
ok "a fresh POSTGRES_PASSWORD each run"

# The keys the script switches off. Kept in step with OUTBOUND_DROP in bin/replica-env.sh: removing one
# there makes this list fail.
for key in MAIL_SMTP_HOST MAIL_SMTP_PORT MAIL_SMTP_ACCOUNT MAIL_SMTP_PASSWORD MAIL_FROM \
           WIKANTIK_SSO_TYPE WIKANTIK_SSO_OIDC_DISCOVERY_URI WIKANTIK_SSO_OIDC_CLIENT_ID WIKANTIK_SSO_OIDC_CLIENT_SECRET \
           WIKANTIK_ANALYTICS_WEBSITE_ID WIKANTIK_ANALYTICS_UPSTREAM WIKANTIK_ANALYTICS_READBACK_URL \
           WIKANTIK_ANALYTICS_READBACK_PASSWORD WIKANTIK_INDEXNOW_API_KEY WIKANTIK_SCIM_TOKEN \
           WIKANTIK_CONNECTORS_CRYPTO_KEY CLOUDFLARE_TUNNEL_TOKEN SOME_FUTURE_API_TOKEN; do
    grep -Eq "^(export )?${key}=" "${OUT}" && fail "${key} was not removed"
done
if [[ "$(grep -c '^WIKANTIK_SSO_ENABLED=' "${OUT}")" != 1 ]] || ! grep -qx 'WIKANTIK_SSO_ENABLED=false' "${OUT}"; then
    fail "WIKANTIK_SSO_ENABLED must be set to false once"
fi
for key in MAIL_SMTP_HOST MAIL_SMTP_PASSWORD WIKANTIK_SSO_OIDC_CLIENT_SECRET WIKANTIK_ANALYTICS_WEBSITE_ID \
           WIKANTIK_INDEXNOW_API_KEY CLOUDFLARE_TUNNEL_TOKEN; do
    "${SCRIPT}" --list-outbound | grep -cx "${key}" >/dev/null || fail "--list-outbound does not name ${key}"
done
# Lower-case wikantik_* / mail_* keys: TextUtil reads the environment variable named after a property (dots as
# underscores) before the properties file, so such a key would beat replica.properties. All are removed.
for key in wikantik_work_notify_webhooks_enabled wikantik_work_notify_email_enabled wikantik_connectors_enabled \
           mail_smtp_host wikantik.sso.enabled; do
    grep -qF -- "${key}=" "${OUT}" && fail "lower-case property-style key ${key} was not removed"
    grep -qF -- "${key}" "${TMP}/stderr" || fail "removed key ${key} is not named on stderr"
done
ok "every outbound key and secret removed; SSO set off; lower-case wikantik_/mail_ keys removed"

if grep -q 'fixture-' "${OUT}"; then fail "a secret or outbound value reached the output: $(grep 'fixture-' "${OUT}" | sed 's/=.*/=.../')"; fi
ok "no fixture secret in the output, comments included"

for line in 'POSTGRES_DB=wikantik' 'POSTGRES_USER=wikantik' 'POSTGRES_HOST=db' \
            'WIKANTIK_DENSE_BACKEND=lucene-hnsw' 'WIKANTIK_JVM_MAX_RAM_PERCENTAGE=60' \
            'WIKANTIK_EMBEDDING_BATCH_SIZE=8' 'BACKUP_DIR=/home/someone/wikantik/backups' 'DB_HOST_BIND=172.17.0.1' \
            'export WIKANTIK_LUCENE_DIRECTORY=mmap' 'QUOTED_SETTING="a value with spaces"' \
            'JAVA_OPTS="-Xmx2g -XX:+UseG1GC"'; do
    grep -qxF -- "${line}" "${OUT}" || fail "not copied unchanged: ${line}"
done
ok "other keys copied unchanged"

# Base URL and embedder come from the options; the source's (production's) are gone, derived base-URL keys too.
once() { # once <exact line> - the key appears once, with this value
    local key="${1%%=*}"
    if [[ "$(grep -c "^${key}=" "${OUT}")" != 1 ]] || ! grep -qxF -- "$1" "${OUT}"; then
        fail "want exactly one '$1', got: $(grep "^${key}=" "${OUT}" | sed 's/=.*/=.../')"
    fi
}
once "WIKANTIK_BASE_URL=${BASE}"
once "WIKANTIK_EMBEDDING_BASE_URL=${EMBED}"
grep -q 'kept-host\|kept-embedder' "${OUT}" && fail "a production base or embedder URL reached the output"
grep -qi '^wikantik_public_baseURL=\|^IT_EMBED_URL=' "${OUT}" && fail "another base-URL or embedder key was kept"
ok "--base-url and --embedder-url set WIKANTIK_BASE_URL and WIKANTIK_EMBEDDING_BASE_URL; other base-URL and embedder keys removed"

# Backup gauges go to a scratch folder under the replica's backup dir, never to the host's jakemon textfile dir.
once "BACKUP_TEXTFILE_DIR=/home/someone/wikantik/backups/replica-textfile"
once "BACKUP_METRICS_DIR=/backups/replica-textfile"
grep -q '/var/lib/jakemon' "${OUT}" && fail "the jakemon textfile dir reached the output"
SRC2="${TMP}/source2.env"
printf 'POSTGRES_PASSWORD=fixture-x\n' > "${SRC2}"
"${SCRIPT}" "${ARGS[@]}" "${SRC2}" "${TMP}/r2.env" >/dev/null 2>&1 || fail "run without BACKUP_DIR failed"
grep -qx 'BACKUP_TEXTFILE_DIR=/srv/wikantik/backups/replica-textfile' "${TMP}/r2.env" \
    || fail "without BACKUP_DIR the scratch folder should sit under the compose default /srv/wikantik/backups"
printf "BACKUP_DIR='/q/backups'\n" > "${SRC2}"
"${SCRIPT}" "${ARGS[@]}" "${SRC2}" "${TMP}/r3.env" >/dev/null 2>&1 || fail "run with a quoted BACKUP_DIR failed"
grep -qx 'BACKUP_TEXTFILE_DIR=/q/backups/replica-textfile' "${TMP}/r3.env" || fail "a quoted BACKUP_DIR was not unquoted"
ok "BACKUP_TEXTFILE_DIR and BACKUP_METRICS_DIR point at <BACKUP_DIR>/replica-textfile"

if grep -qE 'fixture-|invalid|lucene-hnsw|someone|172\.17|spaces|replica-base|replica-embed|replica-textfile' "${TMP}/stdout" "${TMP}/stderr"; then
    fail "a value was printed: $(grep -hE 'fixture-|invalid|lucene-hnsw|someone|172\.17|spaces|replica-base|replica-embed|replica-textfile' "${TMP}/stdout" "${TMP}/stderr" | head -3)"
fi
grep -q "${pw}" "${TMP}/stdout" "${TMP}/stderr" && fail "the new password was printed"
grep -q 'MAIL_SMTP_PASSWORD' "${TMP}/stderr" || fail "the dropped keys are not named (names only)"
ok "no value printed, only key names"

# --- never overwrites ---
before="$(sha256sum "${OUT}")"
rc=0; "${SCRIPT}" "${ARGS[@]}" "${SRC}" "${OUT}" >/dev/null 2>&1 || rc=$?
[[ "${rc}" != 0 && "$(sha256sum "${OUT}")" == "${before}" ]] || fail "an existing output must be refused and left alone (rc=${rc})"
ok "an existing output file is refused"

# --- JVM options: a -D system property beats replica.properties, so a -D for a key it sets, a mail.* key, or a key
# matching the outbound patterns is refused (exit 2, nothing written, the variable and -D name given, never the
# value). Every other -D is kept unchanged and named on stderr.
jvm_case() { # jvm_case <name> <env line> - runs the script; sets JRC, JDIR
    JDIR="${TMP}/$1"; mkdir -p "${JDIR}"
    { printf 'POSTGRES_DB=wikantik\n'; printf '%s\n' "$2"; } > "${JDIR}/src.env"
    JRC=0; "${SCRIPT}" "${ARGS[@]}" "${JDIR}/src.env" "${JDIR}/out.env" >"${JDIR}/stdout" 2>"${JDIR}/stderr" || JRC=$?
}
expect_refused() { # expect_refused <name> <env line> <variable> <-D key>
    jvm_case "$1" "$2"
    [[ "${JRC}" == 2 && ! -e "${JDIR}/out.env" ]] || fail "$1: -D$4 in $3 must exit 2 and write nothing (rc=${JRC})"
    if ! grep -qF -- "$3" "${JDIR}/stderr" || ! grep -qF -- "$4" "${JDIR}/stderr"; then
        fail "$1: the refusal must name $3 and $4: $(cat "${JDIR}/stderr")"
    fi
    if grep -qE 'jvmval|Xmx2g' "${JDIR}/stdout" "${JDIR}/stderr"; then fail "$1: the refusal printed a value: $(cat "${JDIR}/stderr")"; fi
    return 0
}
expect_refused jvm-webhooks 'JAVA_OPTS="-Xmx2g -Dwikantik.work.notify.webhooks.enabled=jvmval1"' JAVA_OPTS wikantik.work.notify.webhooks.enabled
expect_refused jvm-mail-catalina "CATALINA_OPTS='-Dmail.smtp.host=jvmval2.invalid'" CATALINA_OPTS mail.smtp.host
expect_refused jvm-mail-java 'JAVA_OPTS="-Xmx2g -Dmail.smtp.host=jvmval3"' JAVA_OPTS mail.smtp.host
expect_refused jvm-mail-upper 'JAVA_OPTS="-DMAIL.from=jvmval3b"' JAVA_OPTS MAIL.from
expect_refused jvm-connectors 'export JAVA_TOOL_OPTIONS=-Dwikantik.connectors.enabled=jvmval4' JAVA_TOOL_OPTIONS wikantik.connectors.enabled
expect_refused jvm-case 'JDK_JAVA_OPTIONS="-DWikantik.sso.enabled=jvmval5"' JDK_JAVA_OPTIONS Wikantik.sso.enabled
expect_refused jvm-crawler 'JAVA_OPTS="-Dwikantik.connectors.webcrawler.x.seeds=jvmval6"' JAVA_OPTS wikantik.connectors.webcrawler.x.seeds
expect_refused jvm-secret 'JAVA_OPTS="-Dwikantik.sso.oidc.clientSecret=jvmval7"' JAVA_OPTS wikantik.sso.oidc.clientSecret
expect_refused jvm-embedder 'JAVA_OPTS="-Dwikantik.search.embedding.base-url=jvmval8"' JAVA_OPTS wikantik.search.embedding.base-url
expect_refused jvm-baseurl 'JAVA_OPTS="-Dwikantik.baseURL=jvmval9"' JAVA_OPTS wikantik.baseURL
expect_refused jvm-mixed 'JAVA_OPTS="-Dwikantik.work.enabled=jvmvalA -Dwikantik.indexnow.apiKey=jvmvalB"' JAVA_OPTS wikantik.indexnow.apiKey
# Every key replica.properties sets, read from the file itself.
mapfile -t OVERLAY_KEYS < <(sed -n -E 's/^[[:space:]]*([A-Za-z0-9_.-]+)[[:space:]]*[=:].*/\1/p' "${REPO_ROOT}/docker/config/replica.properties")
[[ ${#OVERLAY_KEYS[@]} -ge 10 ]] || fail "read only ${#OVERLAY_KEYS[@]} keys from replica.properties"
for k in "${OVERLAY_KEYS[@]}"; do
    expect_refused "jvm-overlay-${k}" "JAVA_OPTS=\"-Xmx2g -D${k}=jvmvalC\"" JAVA_OPTS "${k}"
done
# Rule (a) reads replica.properties at run time: a key added there is refused with no change to the script. A
# sandbox copy of the script beside an overlay with one extra, otherwise harmless key proves it.
jvm_case jvm-drift-real 'JAVA_OPTS="-Dwikantik.overlay.only.probe=jvmvalD"'
[[ "${JRC}" == 0 ]] || fail "wikantik.overlay.only.probe is not in the real overlay and should pass: rc=${JRC}"
DRIFT="${TMP}/drift"; mkdir -p "${DRIFT}/bin" "${DRIFT}/docker/config"
cp "${SCRIPT}" "${DRIFT}/bin/"
{ cat "${REPO_ROOT}/docker/config/replica.properties"; printf '\n# probe\nwikantik.overlay.only.probe = false\n'; } \
    > "${DRIFT}/docker/config/replica.properties"
SCRIPT_REAL="${SCRIPT}"; SCRIPT="${DRIFT}/bin/replica-env.sh"
expect_refused jvm-drift 'JAVA_OPTS="-Dwikantik.overlay.only.probe=jvmvalD"' JAVA_OPTS wikantik.overlay.only.probe
rm -f "${DRIFT}/docker/config/replica.properties"
jvm_case jvm-no-overlay 'POSTGRES_HOST=db'
[[ "${JRC}" != 0 && ! -e "${JDIR}/out.env" ]] || fail "without a readable replica.properties the script must refuse (rc=${JRC})"
SCRIPT="${SCRIPT_REAL}"
ok "a -D for a replica.properties key (all ${#OVERLAY_KEYS[@]}, read at run time), a mail.* key or an outbound-pattern key refuses: exit 2, names it, no value"

# Production's actual -D names (given by the owner, values made up) are none of those: kept unchanged.
PROD_JVM='JAVA_OPTS="-Xmx2g -Dwikantik.access.privateClusters=keepval1 -Dwikantik.collab.draft.retentionDays=keepval2 -Dwikantik.collab.enabled=keepval3 -Dwikantik.seo.gonePages=keepval4 -Dwikantik.seo.noindexClusters=keepval5 -Dwikantik.work.enabled=keepval6"'
jvm_case jvm-prod "${PROD_JVM}"
[[ "${JRC}" == 0 ]] || fail "production's JVM options must pass: rc=${JRC} $(cat "${JDIR}/stderr")"
grep -qxF -- "${PROD_JVM}" "${JDIR}/out.env" || fail "production's JAVA_OPTS line was not kept unchanged"
for k in wikantik.access.privateClusters wikantik.collab.draft.retentionDays wikantik.collab.enabled \
         wikantik.seo.gonePages wikantik.seo.noindexClusters wikantik.work.enabled; do
    grep -q "kept JVM option.*${k}" "${JDIR}/stderr" || fail "kept JVM option ${k} is not listed on stderr: $(cat "${JDIR}/stderr")"
done
if grep -qE 'keepval|Xmx2g' "${JDIR}/stdout" "${JDIR}/stderr"; then fail "a kept JVM option value was printed"; fi
jvm_case jvm-embedded 'JAVA_OPTS="-Dwikantik.work.enabled=x-Dmail.smtp.host"'
[[ "${JRC}" == 0 ]] || fail "a -D inside a value is not an option of its own: rc=${JRC} $(cat "${JDIR}/stderr")"
ok "production's six -D options and -Xmx pass, are kept unchanged and listed by name only"
