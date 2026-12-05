#!/usr/bin/env bash
#
# replica-env.sh — write a replica's env file from a production env file. A replica (the docker2 copy of
# docker1 used to rehearse blue/green) must never reach what production reaches: no mail, no SSO provider,
# no analytics relay, no search-engine pings, no connector or tunnel credentials. Run by the owner, who may
# read the production file; the script never prints a value.
#
# Usage:
#   replica-env.sh --base-url URL --embedder-url URL SOURCE_ENV OUT_ENV
#       e.g. bin/replica-env.sh --base-url http://docker2:8080/ --embedder-url http://docker2:11434 \
#                .env.prod .env.replica
#   replica-env.sh --list-outbound       print the keys and key patterns it removes, one per line
#   replica-env.sh -h | --help
#
#   --base-url URL       required: the replica's own address (http or https), written as WIKANTIK_BASE_URL.
#                        Every other base-URL key in SOURCE_ENV (any name containing BASEURL or BASE_URL, e.g.
#                        a property-style wikantik_public_baseURL) is removed, so it derives from this one.
#   --embedder-url URL   required: the replica host's embedder (http or https), written as
#                        WIKANTIK_EMBEDDING_BASE_URL (what docker/entrypoint.sh maps to
#                        wikantik.search.embedding.base-url). Every other embedder URL key (any name containing
#                        EMBED and URL, e.g. IT_EMBED_URL) is removed. The model settings are kept.
#   Both accept --opt=URL as well. A URL with whitespace, or one that is not http(s)://..., exits 2.
#
# What OUT_ENV holds:
#   - every KEY=VALUE line of SOURCE_ENV copied unchanged (dense backend, JVM sizing, embedding model and
#     batch settings, paths), except:
#   - POSTGRES_PASSWORD   replaced by a fresh random value (the replica's database gets its own password);
#   - WIKANTIK_BASE_URL, WIKANTIK_EMBEDDING_BASE_URL   from the options above;
#   - BACKUP_TEXTFILE_DIR = <BACKUP_DIR>/replica-textfile, BACKUP_METRICS_DIR = /backups/replica-textfile:
#                         the backup sidecar's gauges go to a scratch folder inside the replica's backup dir
#                         (the host and container views of one folder; the sidecar creates it), never to the
#                         host's jakemon textfile collector. <BACKUP_DIR> is SOURCE_ENV's BACKUP_DIR, else the
#                         compose default /srv/wikantik/backups;
#   - the outbound keys   removed: mail (MAIL_*), SSO (WIKANTIK_SSO_*), reader analytics
#                         (WIKANTIK_ANALYTICS_*), IndexNow, the SCIM token, the connector crypto key, the
#                         Cloudflare tunnel token, and any other key whose name says it is a secret
#                         (PASSWORD, SECRET, TOKEN, API_KEY, APIKEY, CRYPTO_KEY, PRIVATE_KEY);
#   - every lower-case property-style key (wikantik_*, wikantik.*, mail_*, mail.*) removed: the app reads a
#                         property from the environment variable named after it (dots as underscores) BEFORE the
#                         properties file, so such a key would beat replica.properties. Removed whatever its
#                         value; the names are listed on stderr so a harmless tuning key can be re-added by hand;
#   - WIKANTIK_SSO_ENABLED=false and WIKANTIK_REPLICA=true, written once each at the end with the values above. WIKANTIK_REPLICA makes
#     the container's entrypoint append replica.properties, which switches the outbound features off in the
#     app itself (connectors, work notify mail and webhooks, SSO, mail, IndexNow, analytics), even where
#     the restored database has them configured.
#   Comment and blank lines are dropped (a commented-out secret is still a secret).
#
# Kept but named on stderr for review, since they may point at a production host: every other kept key whose
# name ends in _URL, _URI, _HOST or _DOMAIN.
#
# OUT_ENV is written with mode 600 and never overwritten: delete it first to regenerate (a new password
# no longer matches a replica database that was initialised with the old one).
#
# JVM options (JAVA_OPTS, CATALINA_OPTS, JAVA_TOOL_OPTIONS, JDK_JAVA_OPTIONS): a JVM system property beats
# replica.properties, so each -D<key> in them is checked (key compared case-insensitively):
#   refused (exit 2, nothing written; the variable and the -D key are named, never a value) when the key
#     (a) is one docker/config/replica.properties sets (read from that file at run time, so the two never drift),
#     (b) starts with mail., or
#     (c) matches this script's outbound patterns: in property form wikantik.sso.*, wikantik.analytics.*,
#         wikantik.indexnow.*, wikantik.connectors.*, wikantik.cache.memcached.*, wikantik.work.notify.email.*,
#         wikantik.work.notify.webhooks.*, wikantik.admin.notification.*; or, with dots and dashes read as
#         underscores, a name from --list-outbound, a secret-looking name, an embedder URL (EMBED...URL) or a
#         base URL (BASE_URL / BASEURL).
#   kept unchanged otherwise (e.g. wikantik.work.enabled, wikantik.collab.*, wikantik.seo.*, -Xmx...), each
#     -D name listed on stderr as "kept JVM option". Editing JVM options silently would be worse than refusing.
#
# Exit codes: 0 written; 1 refused (missing source, existing output, source == output); 2 usage error or
# refused JVM options.
set -euo pipefail

usage() { awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"; }
die() { echo "replica-env: $*" >&2; exit 1; }

# Keys removed by name. Kept in step with bin/tests/test-replica-env.sh.
OUTBOUND_DROP=(
    MAIL_SMTP_HOST MAIL_SMTP_PORT MAIL_SMTP_ACCOUNT MAIL_SMTP_PASSWORD MAIL_FROM
    WIKANTIK_SSO_TYPE WIKANTIK_SSO_OIDC_DISCOVERY_URI WIKANTIK_SSO_OIDC_CLIENT_ID WIKANTIK_SSO_OIDC_CLIENT_SECRET
    WIKANTIK_SSO_OIDC_SCOPE WIKANTIK_SSO_IDENTITY_CLAIM WIKANTIK_SSO_AUTO_PROVISION
    WIKANTIK_SSO_CLAIM_LOGIN_NAME WIKANTIK_SSO_CLAIM_FULL_NAME WIKANTIK_SSO_CLAIM_EMAIL
    WIKANTIK_ANALYTICS_WEBSITE_ID WIKANTIK_ANALYTICS_UPSTREAM WIKANTIK_ANALYTICS_READBACK_URL
    WIKANTIK_ANALYTICS_READBACK_USER WIKANTIK_ANALYTICS_READBACK_PASSWORD
    WIKANTIK_INDEXNOW_API_KEY WIKANTIK_SCIM_TOKEN WIKANTIK_CONNECTORS_CRYPTO_KEY CLOUDFLARE_TUNNEL_TOKEN
)
# Keys removed by prefix (new mail, SSO or analytics settings are outbound too).
OUTBOUND_PREFIXES=(MAIL_ WIKANTIK_SSO_ WIKANTIK_ANALYTICS_)
# Names that say "secret" (case ignored). POSTGRES_PASSWORD is regenerated instead.
SECRET_PATTERN='(PASSWORD|SECRET|TOKEN|API_KEY|APIKEY|CRYPTO_KEY|PRIVATE_KEY)'
# Written by this script; any copy in the source is dropped.
WRITTEN_KEYS=(POSTGRES_PASSWORD WIKANTIK_SSO_ENABLED WIKANTIK_REPLICA WIKANTIK_BASE_URL WIKANTIK_EMBEDDING_BASE_URL
              BACKUP_TEXTFILE_DIR BACKUP_METRICS_DIR)
# Replaced by the options: any other key naming an embedder URL or a base URL (case ignored).
EMBEDDER_URL_PATTERN='EMBED.*URL'
BASE_URL_PATTERN='BASE_?URL'
# Lower-case property-style keys (case-sensitive: the app looks up exactly "wikantik_..." / "mail_...").
PROPERTY_STYLE_PATTERN='^(wikantik|mail)[._]'
# JVM option variables: a -D system property in any of them beats replica.properties.
JVM_OPTION_KEYS=(JAVA_OPTS CATALINA_OPTS JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS)
# Property-form outbound areas a -D key may not touch (compared lower-case). mail. is rule (b).
OUTBOUND_PROPERTY_PREFIXES=(mail. wikantik.sso. wikantik.analytics. wikantik.indexnow. wikantik.connectors.
                            wikantik.cache.memcached. wikantik.work.notify.email. wikantik.work.notify.webhooks.
                            wikantik.admin.notification.)
# The overlay the entrypoint appends; its keys are refused as -D options (rule a).
OVERLAY_PROPERTIES="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/docker/config/replica.properties"
SCRATCH_METRICS=replica-textfile
DEFAULT_BACKUP_DIR=/srv/wikantik/backups

is_dropped() { # is_dropped KEY -> 0 when KEY is outbound or a secret
    local key="$1" k p
    for k in "${OUTBOUND_DROP[@]}"; do [[ "${key}" == "${k}" ]] && return 0; done
    for p in "${OUTBOUND_PREFIXES[@]}"; do [[ "${key}" == "${p}"* ]] && return 0; done
    [[ "${key^^}" =~ ${SECRET_PATTERN} ]] && return 0
    [[ "${key}" =~ ${PROPERTY_STYLE_PATTERN} ]] && return 0
    return 1
}
jvm_key_refused() { # jvm_key_refused KEY -> 0 when a -DKEY system property would override the replica's settings
    local key="$1" lc="${1,,}" k p norm
    for k in "${OVERLAY_KEYS[@]}"; do [[ "${lc}" == "${k,,}" ]] && return 0; done
    for p in "${OUTBOUND_PROPERTY_PREFIXES[@]}"; do [[ "${lc}" == "${p}"* ]] && return 0; done
    norm="${key^^}"; norm="${norm//./_}"; norm="${norm//-/_}"
    is_dropped "${norm}" && return 0
    [[ "${norm}" =~ ${EMBEDDER_URL_PATTERN} || "${norm}" =~ ${BASE_URL_PATTERN} ]] && return 0
    return 1
}
is_written() { local k; for k in "${WRITTEN_KEYS[@]}"; do [[ "$1" == "${k}" ]] && return 0; done; return 1; }

case "${1:-}" in
    -h|--help) usage; exit 0 ;;
    --list-outbound)
        printf '%s\n' "${OUTBOUND_DROP[@]}"
        for p in "${OUTBOUND_PREFIXES[@]}"; do printf '%s*\n' "${p}"; done
        printf '*%s* (any key whose name matches, case ignored)\n' "${SECRET_PATTERN}"
        printf '%s (lower-case property-style keys)\n' 'wikantik_* wikantik.* mail_* mail.*'
        exit 0
        ;;
esac
usage_error() { echo "replica-env.sh: $*" >&2; echo "usage: replica-env.sh --base-url URL --embedder-url URL SOURCE_ENV OUT_ENV   (see --help)" >&2; exit 2; }
BASE_URL=""; EMBEDDER_URL=""; have_base=0; have_embedder=0
positional=()
while [[ $# -gt 0 ]]; do
    case "$1" in
        --base-url)       [[ $# -ge 2 ]] || usage_error "--base-url needs a URL"; BASE_URL="$2"; have_base=1; shift 2 ;;
        --base-url=*)     BASE_URL="${1#*=}"; have_base=1; shift ;;
        --embedder-url)   [[ $# -ge 2 ]] || usage_error "--embedder-url needs a URL"; EMBEDDER_URL="$2"; have_embedder=1; shift 2 ;;
        --embedder-url=*) EMBEDDER_URL="${1#*=}"; have_embedder=1; shift ;;
        --) shift; positional+=("$@"); break ;;
        -*) usage_error "unknown option $1" ;;
        *) positional+=("$1"); shift ;;
    esac
done
[[ ${#positional[@]} -eq 2 ]] || usage_error "expected SOURCE_ENV and OUT_ENV"
(( have_base )) || usage_error "--base-url is required"
(( have_embedder )) || usage_error "--embedder-url is required"
# The URLs are written into an env file: one line, http(s), no whitespace. Never echoed.
URL_RE='^https?://[^[:space:]]+$'
[[ "${BASE_URL}" =~ ${URL_RE} && "${BASE_URL}" != *$'\n'* ]] || usage_error "--base-url must be an http(s) URL without whitespace"
[[ "${EMBEDDER_URL}" =~ ${URL_RE} && "${EMBEDDER_URL}" != *$'\n'* ]] || usage_error "--embedder-url must be an http(s) URL without whitespace"
SRC="${positional[0]}"; OUT="${positional[1]}"
[[ -f "${SRC}" && -r "${SRC}" ]] || die "source ${SRC} is not a readable file"
[[ -e "${OUT}" ]] && die "${OUT} already exists; delete it first to regenerate (the database password changes)"
OUT_DIR="$(dirname -- "${OUT}")"
[[ -d "${OUT_DIR}" ]] || die "directory ${OUT_DIR} does not exist"

[[ -f "${OVERLAY_PROPERTIES}" && -r "${OVERLAY_PROPERTIES}" ]] || die "cannot read ${OVERLAY_PROPERTIES}"
mapfile -t OVERLAY_KEYS < <(sed -n -E 's/^[[:space:]]*([A-Za-z0-9_.-]+)[[:space:]]*[=:].*/\1/p' "${OVERLAY_PROPERTIES}")
(( ${#OVERLAY_KEYS[@]} > 0 )) || die "no keys found in ${OVERLAY_PROPERTIES}"

new_password() { od -An -tx1 -N16 /dev/urandom | tr -d ' \n'; }

KEY_RE='^[[:space:]]*(export[[:space:]]+)?([A-Za-z_][A-Za-z0-9_.]*)='
old_pw=""
backup_dir=""
dropped=()
replaced=()
jvm_refused=()
jvm_kept=()
review=()
body=()
lineno=0
while IFS= read -r line || [[ -n "${line}" ]]; do
    lineno=$((lineno + 1))
    [[ "${line}" =~ ^[[:space:]]*(#.*)?$ ]] && continue
    if [[ ! "${line}" =~ ${KEY_RE} ]]; then
        echo "replica-env: skipped line ${lineno}: not KEY=VALUE (not copied)" >&2
        continue
    fi
    key="${BASH_REMATCH[2]}"
    if [[ "${key}" == POSTGRES_PASSWORD ]]; then
        old_pw="${line#*=}"
        continue
    fi
    for k in "${JVM_OPTION_KEYS[@]}"; do
        [[ "${key}" == "${k}" ]] || continue
        while IFS= read -r dkey; do
            [[ -n "${dkey}" ]] || continue
            if jvm_key_refused "${dkey}"; then jvm_refused+=("${key}: -D${dkey}"); else jvm_kept+=("${key}: -D${dkey}"); fi
        done < <(tr -d "\"'" <<<"${line#*=}" | tr '[:space:]' '\n' | sed -n 's/^-D\([^=]\{1,\}\).*/\1/p')
    done
    if [[ "${key}" == BACKUP_DIR ]]; then
        backup_dir="${line#*=}"
        backup_dir="${backup_dir#[\"\']}"; backup_dir="${backup_dir%[\"\']}"
    fi
    is_written "${key}" && continue
    if [[ "${key^^}" =~ ${EMBEDDER_URL_PATTERN} || "${key^^}" =~ ${BASE_URL_PATTERN} ]]; then
        replaced+=("${key}")
        continue
    fi
    if is_dropped "${key}"; then
        dropped+=("${key}")
        continue
    fi
    [[ "${key}" =~ (_URL|_URI|_HOST|_DOMAIN)$ ]] && review+=("${key}")
    body+=("${line}")
done < "${SRC}"

if (( ${#jvm_refused[@]} > 0 )); then
    echo "replica-env: refused JVM option(s) in ${SRC}:" >&2
    printf '             %s\n' "${jvm_refused[@]}" | sort -u >&2
    echo "             Each sets a key replica.properties sets, a mail.* key, or an outbound key, and a JVM system" >&2
    echo "             property beats replica.properties. Remove them from a copy of the source and run again." >&2
    echo "             Nothing written." >&2
    exit 2
fi
for k in "${jvm_kept[@]+"${jvm_kept[@]}"}"; do echo "replica-env: kept JVM option ${k}" >&2; done

pw="$(new_password)"
while [[ -z "${pw}" || "${pw}" == "${old_pw}" ]]; do pw="$(new_password)"; done

umask 077
tmp="$(mktemp "${OUT_DIR}/.replica-env.XXXXXX")"
trap 'rm -f "${tmp}"' EXIT
{
    echo "# Written by bin/replica-env.sh from $(basename -- "${SRC}") on $(date -u +%Y-%m-%dT%H:%MZ). Replica only: never ship to docker1."
    printf '%s\n' "${body[@]+"${body[@]}"}"
    echo "POSTGRES_PASSWORD=${pw}"
    echo "WIKANTIK_BASE_URL=${BASE_URL}"
    echo "WIKANTIK_EMBEDDING_BASE_URL=${EMBEDDER_URL}"
    echo "BACKUP_TEXTFILE_DIR=${backup_dir:-${DEFAULT_BACKUP_DIR}}/${SCRATCH_METRICS}"
    echo "BACKUP_METRICS_DIR=/backups/${SCRATCH_METRICS}"
    echo "WIKANTIK_SSO_ENABLED=false"
    echo "WIKANTIK_REPLICA=true"
} > "${tmp}"
chmod 600 "${tmp}"
# A second writer racing us must not be overwritten either.
[[ -e "${OUT}" ]] && die "${OUT} appeared while writing; not overwritten"
mv -- "${tmp}" "${OUT}"
trap - EXIT

if (( ${#dropped[@]} > 0 )); then
    echo "replica-env: removed (outbound or secret): $(printf '%s\n' "${dropped[@]}" | sort -u | paste -sd' ')" >&2
fi
if (( ${#replaced[@]} > 0 )); then
    echo "replica-env: removed (replaced by --base-url/--embedder-url): $(printf '%s\n' "${replaced[@]}" | sort -u | paste -sd' ')" >&2
fi
echo "replica-env: POSTGRES_PASSWORD regenerated; WIKANTIK_BASE_URL, WIKANTIK_EMBEDDING_BASE_URL, BACKUP_TEXTFILE_DIR," \
     "BACKUP_METRICS_DIR, WIKANTIK_SSO_ENABLED=false and WIKANTIK_REPLICA=true written" >&2
if (( ${#review[@]} > 0 )); then
    echo "replica-env: kept, check they name no production host: $(printf '%s\n' "${review[@]}" | sort -u | paste -sd' ')" >&2
fi
echo "replica-env: wrote ${OUT} (mode 600)"
