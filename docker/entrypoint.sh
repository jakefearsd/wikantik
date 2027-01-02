#!/bin/bash
#
# entrypoint.sh — container runtime bootstrap. Materialises
# wikantik-custom.properties from the surrounding env, runs DB migrations
# (idempotent via schema_migrations), optionally seeds dev users, then
# starts the wiki (wikantik-run.sh).
#
# This file is not run interactively in normal use — it's the
# Dockerfile's CMD. It is included in the image at /opt/wikantik/entrypoint.sh
# and invoked with whatever arguments the operator passes to the
# container (default: wikantik-run.sh, see the Dockerfile).
#
# Usage:
#   entrypoint.sh             # bootstrap + start the wiki in the foreground
#   entrypoint.sh --help      # show this help
#   entrypoint.sh migrate     # apply pending DB migrations, then exit (starts nothing;
#                             # exit status is migrate.sh's). Needs only POSTGRES_*. This
#                             # script is the image's ENTRYPOINT, so from outside it is:
#                             #   docker compose run --rm wikantik migrate
#                             #   docker run ... wikantik:latest migrate
#   entrypoint.sh contract-check deploy|rollback VERSION
#                             # check the schema against an app version, then exit (starts
#                             # nothing). deploy: the PENDING migrations against VERSION, the
#                             # version running; rollback: the APPLIED migrations against
#                             # VERSION, the version about to run. VERSION is X.Y.Z or
#                             # unknown. Needs only POSTGRES_*. Exit 0 = safe, 1 = refused or
#                             # could not check, 2 = bad arguments, 4 = an applied migration
#                             # at V100 or later is not in this image, so another image must
#                             # judge (in deploy: this image is older than the schema).
#   entrypoint.sh /bin/sh     # run something else instead of the wiki
#
# Environment variables:
#   POSTGRES_HOST                PG host (required)
#   POSTGRES_PORT                PG port (default 5432)
#   POSTGRES_DB                  PG database (required)
#   POSTGRES_USER                PG application user (required)
#   POSTGRES_PASSWORD            PG application password (required)
#   POSTGRES_URL_OPTIONS         PG driver options, such as sslmode=verify-full (default none)
#   WIKANTIK_BASE_URL            external base URL (default http://localhost:8080/)
#   WIKANTIK_INTERNAL_BASE_URL   address for programs on the wiki's own network, with its scheme, e.g.
#                                http://wiki.lan:8080 (default none)
#   WIKANTIK_PAGE_DIR            page tree mount (default /var/wikantik/pages)
#   WIKANTIK_WORK_DIR            scratch dir (default /var/wikantik/work)
#   WIKANTIK_ATTACHMENT_DIR      attachments dir (default /var/wikantik/pages)
#   WIKANTIK_MIGRATIONS          what start does about DB migrations (default apply; empty = apply):
#                                  apply  run pending migrations, then start (today's behaviour)
#                                  check  change nothing; start only if none are pending, else
#                                         exit non-zero telling you to run the migrate subcommand
#                                  Any other value exits 1. Use check on a second container
#                                  that must not migrate; run the migrate subcommand first.
#   WIKANTIK_DB_DIR              directory holding migrate.sh and seed-users.sql
#                                (default /opt/wikantik/db; tests point it elsewhere)
#   WIKANTIK_SEED_DEV_USERS      "true" to ensure the default admin exists
#                                (admin/admin123, must-change-on-first-login)
#                                via bin/db/seed-users.sql (dev only)
#   WIKANTIK_DENSE_BACKEND       dense retrieval backend override:
#                                  inmemory | pgvector | lucene-hnsw (default: ini bundle default = lucene-hnsw)
#   WIKANTIK_DENSE_EF_SEARCH     pgvector HNSW ef_search knob (default 100; only used when
#                                WIKANTIK_DENSE_BACKEND=pgvector). The lucene-hnsw backend's
#                                knobs (m / ef_construction / ef_search) use HnswParams defaults
#                                unless set via wikantik.search.dense.lucene.* properties.
#   WIKANTIK_LUCENE_DIRECTORY    Lucene Directory backend: nio | mmap (default: nio)
#   WIKANTIK_ANALYTICS_WEBSITE_ID
#                                reader-analytics (Umami) website id; when non-empty the
#                                entrypoint writes wikantik.analytics.website.id and
#                                .upstream. Unset/empty = reader analytics off.
#   WIKANTIK_ANALYTICS_UPSTREAM  Umami base URL the /analytics proxy relays to
#                                (e.g. http://192.168.5.52:8085; default empty)
#   WIKANTIK_ANALYTICS_READBACK_URL
#                                JDBC URL of the Umami read-only database; when non-empty the
#                                nightly read-back is configured (.readback.url/.user/.password)
#   WIKANTIK_ANALYTICS_READBACK_USER
#                                read-back DB user (default wikantik_ro)
#   WIKANTIK_ANALYTICS_READBACK_PASSWORD
#                                read-back DB password (sensitive; written only to the
#                                properties file, never printed)
#   WIKANTIK_VERSIONING_CACHE_SIZE
#                                VersioningFileProvider property cache size (default 100;
#                                set 0 for single-entry, -1 to disable; properties are
#                                tiny so a few thousand entries is cheap)
#   WIKANTIK_MAX_INFLIGHT_REQUESTS
#                                BackpressureFilter permit cap (default 390, which must
#                                stay below Tomcat maxThreads=400; 0 or negative disables
#                                backpressure entirely). Requests over the cap get HTTP
#                                503 + Retry-After:1 instead of queueing for up to 60 s.
#                                /api/health and /metrics bypass.
#                                Metric: wikantik_backpressure.rejected_total
#   WIKANTIK_COOKIE_AUTHENTICATION  "true" to enable remember-me re-auth so users
#                                stay logged in across restarts/timeouts (default false)
#   WIKANTIK_SSO_ENABLED         "true" to enable Single Sign-On (default off)
#   WIKANTIK_SSO_TYPE            oidc | saml | both (default oidc)
#   WIKANTIK_SSO_OIDC_DISCOVERY_URI  provider OIDC discovery doc URL
#   WIKANTIK_SSO_OIDC_CLIENT_ID  OAuth client id
#   WIKANTIK_SSO_OIDC_CLIENT_SECRET  OAuth client secret (sensitive)
#   WIKANTIK_SSO_OIDC_SCOPE      OAuth scope (default "openid profile email")
#   WIKANTIK_SSO_OIDC_IDP_HINT   provider a broker sends people straight to, e.g. "google" (default none)
#   WIKANTIK_SSO_IDENTITY_CLAIM  identity claim (default "sub")
#   WIKANTIK_SSO_ACCOUNT_LINK_CLAIM  broker claim that finds accounts from before the move,
#                                e.g. "google_sub" (default none)
#   WIKANTIK_SSO_AUTO_PROVISION  "true" to auto-create profiles (default true)
#   WIKANTIK_SSO_STAFF_ENABLED   "true" for a provider of their own for staff (default off), with
#                                WIKANTIK_SSO_STAFF_DISCOVERY_URI, _CLIENT_ID (default wikantik),
#                                _CLIENT_SECRET (sensitive), _SCOPE,
#                                _ACCOUNT_LINK_CLAIM (default google_sub) and
#                                _ADMINISTRATION_HOURS (default 10)
#   WIKANTIK_SERVICE_TOKENS_ISSUER  identity provider whose access tokens programs may bring to two
#                                read paths instead of a key (default: none), with
#                                WIKANTIK_SERVICE_TOKENS_KEYS_URI (where its public keys are; needed)
#                                and WIKANTIK_SERVICE_TOKENS_AUDIENCE (default api-wikantik)
#   WIKANTIK_SSO_CLAIM_LOGIN_NAME IdP claim mapped to wiki login name
#                                (default preferred_username; Google sends none,
#                                so set to "email" for Google)
#   WIKANTIK_SSO_CLAIM_FULL_NAME IdP claim mapped to display name (default "name")
#   WIKANTIK_SSO_CLAIM_EMAIL     IdP claim mapped to email (default "email")
#                                redirect_uri = WIKANTIK_BASE_URL + /sso/callback
#   WIKANTIK_UI_DESIGN_SYSTEM    "true" draws the administration screens with the Simple Agility design
#                                system (default: ini bundle default = false)
#   WIKANTIK_GENAI_MODE          GenAI ceiling control: full | none (legacy "embeddings-only" = full)
#                                (default: ini bundle default = full)
#   WIKANTIK_EMBEDDING_BATCH_SIZE
#                                texts per embedding backend round-trip (default 10).
#   WIKANTIK_EMBEDDING_TIMEOUT_MS
#                                per-request embedding timeout in ms (default 30000).
#                                Coupled to the backend's available CPU — capping the
#                                embedder's cores multiplies per-batch time and can push
#                                a previously-fine batch past this timeout.
#   WIKANTIK_EMBEDDING_COMMIT_BATCH_SIZE
#                                rows committed per transaction during an embedding
#                                backfill (default: ini bundle default = 256). Lower on
#                                hosts where a long backfill may be interrupted.
#   WIKANTIK_EMBEDDING_BASE_URL  dense-retrieval embedding service base URL override, e.g.
#                                http://embedding-sidecar:11434 (default: ini bundle default,
#                                the shared inference host — unreachable from some networks)
#   WIKANTIK_SCIM_TOKEN          SCIM bearer token (sensitive). ScimAccessFilter
#                                (wikantik-scim) reads this exclusively via
#                                System.getProperty("wikantik.scim.token") — never through
#                                wikantik-custom.properties/PropertyReader — so this script
#                                injects it as a JVM system property (-D) via CATALINA_OPTS.
#                                wikantik-run.sh splits CATALINA_OPTS into words, so the token
#                                MUST match [A-Za-z0-9+/=_-] — hex/base64 only, no spaces
#                                or shell metacharacters (generate with: openssl rand -hex 32);
#                                the script refuses to boot (exit 1) on a violating token.
#   WIKANTIK_CONNECTORS_CRYPTO_KEY  base64-encoded 32-byte AES-256 key for the connector
#                                credential store (github token / confluence api_token /
#                                gdrive client_secret+refresh_token at rest). Absent ⇒ the
#                                credential store stays disabled (current behavior).
#   PROXY_REMOTE_IP_HEADER       reverse-proxy header carrying the real client IP, trusted by
#                                Tomcat's RemoteIpValve (com.wikantik.boot.WikiContainer) to populate
#                                request.getRemoteAddr(). Default CF-Connecting-IP (docker1
#                                production sits behind Cloudflare); set to X-Forwarded-For
#                                for Caddy/nginx/ALB/GCLB. ALWAYS injected as
#                                -Dwikantik.proxy.remoteIpHeader=... via CATALINA_OPTS: without
#                                it the wiki trusts no proxy header at all. Must match
#                                [A-Za-z0-9-]+ (a valid HTTP header-name token); the script
#                                refuses to boot (exit 1) on a violating value.
#   PROXY_ADDRESS                the reverse proxy whose headers count: host names or addresses in
#                                a private range, separated by commas. Blue/green sets "proxy".
#                                Unset: every private address is believed, so a caller on the local
#                                network can name any address as its own (a WARN at start says so).
#                                Passed on as -Dwikantik.proxy.address; must match [A-Za-z0-9.:,-]+.
#   WIKANTIK_JVM_MAX_RAM_PERCENTAGE  Java heap share of the container memory limit (1-99,
#                                decimals allowed). Overrides the image default of 70 by
#                                appending -XX:MaxRAMPercentage=... to CATALINA_OPTS; set it
#                                lower when raising the memory limit for off-heap headroom.
#                                The script refuses to boot (exit 1) on a malformed value.
#   WIKANTIK_REPLICA             "true" on a replica host only: append replica.properties last, switching
#                                off the outbound features it lists (a -D system property or a same-named env
#                                var still takes precedence; see the block below). Default off; any value but
#                                true/false/empty refuses to boot. WIKANTIK_REPLICA_PROPERTIES overrides the
#                                overlay path (default /opt/wikantik/replica.properties).
#   WIKANTIK_HOME                where the application and its settings folder conf/ are (default /opt/wikantik)
#   WIKANTIK_DEV_WAR             a WAR that, when it exists, replaces the application (default /tmp/Wikantik.war,
#                                which docker-compose.dev.yml mounts)

set -euo pipefail

case "${1:-}" in
    -h|--help)
        awk '/^#!/{next} !/^#/{exit} {sub(/^# ?/,""); print}' "$0"
        exit 0
        ;;
esac

WIKANTIK_DB_DIR="${WIKANTIK_DB_DIR:-/opt/wikantik/db}"

# run_migrate [ARG...] — run migrate.sh with the POSTGRES_* settings mapped to the
# PG* / DB_* names it reads. Used by apply (no argument), check (--check) and the
# migrate subcommand. Never prints the password.
run_migrate() {
  DB_NAME="${POSTGRES_DB}" \
  DB_APP_USER="${POSTGRES_USER}" \
  PGHOST="${POSTGRES_HOST}" \
  PGPORT="${POSTGRES_PORT:-5432}" \
  PGUSER="${POSTGRES_USER}" \
  PGPASSWORD="${POSTGRES_PASSWORD}" \
    "${WIKANTIK_DB_DIR}/migrate.sh" "$@"
}

# The migrate subcommand needs no application and no rendered config.
if [ "${1:-}" = "migrate" ]; then
  if [ ! -x "${WIKANTIK_DB_DIR}/migrate.sh" ]; then
    echo "ERROR: ${WIKANTIK_DB_DIR}/migrate.sh not found or not executable; cannot migrate." >&2
    exit 1
  fi
  echo "Running database migrations..."
  rc=0
  run_migrate || rc=$?
  exit "${rc}"
fi

# The contract-check subcommand: two app versions share one database, so a migration that
# drops or tightens something must not run under a version that still needs the old shape.
# Any failure to list migrations is a failure of the check, never "nothing to check".
if [ "${1:-}" = "contract-check" ]; then
  cc_mode="${2:-}"
  cc_version="${3:-}"
  case "${cc_mode}" in
    deploy|rollback) ;;
    *)
      echo "usage: entrypoint.sh contract-check deploy|rollback VERSION" >&2
      exit 2
      ;;
  esac
  if [ -z "${cc_version}" ] || [ "$#" -gt 3 ]; then
    echo "usage: entrypoint.sh contract-check ${cc_mode} VERSION   (VERSION is X.Y.Z or unknown)" >&2
    exit 2
  fi
  for cc_script in migrate.sh contract-check.sh; do
    if [ ! -x "${WIKANTIK_DB_DIR}/${cc_script}" ]; then
      echo "ERROR: ${WIKANTIK_DB_DIR}/${cc_script} not found or not executable; cannot check the schema." >&2
      exit 1
    fi
  done
  cc_raw="$(mktemp)"
  cc_pending="$(mktemp)"
  cc_applied="$(mktemp)"
  trap 'rm -f "${cc_raw}" "${cc_pending}" "${cc_applied}"' EXIT
  # cc_list FLAG FILE: the versions migrate.sh prints, one per line. --pending prints them that
  # way; --status prefixes a heading and appends a timestamp.
  cc_list() {
    cc_rc=0
    run_migrate "$1" > "${cc_raw}" || cc_rc=$?
    if [ "${cc_rc}" -ne 0 ]; then
      echo "ERROR: migrate.sh $1 failed (exit ${cc_rc}); cannot check the schema." >&2
      exit 1
    fi
    awk '$1 ~ /^V[0-9]+__/ { print $1 }' "${cc_raw}" > "$2"
  }
  cc_against() {
    "${WIKANTIK_DB_DIR}/contract-check.sh" against "${cc_version}" "${WIKANTIK_DB_DIR}/migrations" "$1" "${cc_mode}" || exit 1
  }
  # Exit 4 when the applied set holds a V100+ migration this image lacks: it cannot judge that schema.
  cc_carries() {
    cc_rc=0
    "${WIKANTIK_DB_DIR}/contract-check.sh" carries "${WIKANTIK_DB_DIR}/migrations" "${cc_applied}" || cc_rc=$?
    case "${cc_rc}" in
      0) ;;
      4) exit 4 ;;
      *) echo "ERROR: contract-check.sh carries failed (exit ${cc_rc}); cannot check the schema." >&2; exit 1 ;;
    esac
  }
  if [ "${cc_mode}" = "deploy" ]; then
    cc_list --pending "${cc_pending}"
    cc_against "${cc_pending}"
    # V001 makes the tracker: while it is pending nothing has been applied, and --status has nothing to read.
    if ! grep -qx 'V001__schema_migrations' "${cc_pending}"; then
      cc_list --status "${cc_applied}"
      cc_carries
    fi
  else
    cc_list --status "${cc_applied}"
    cc_carries
    cc_against "${cc_applied}"
  fi
  exit 0
fi

case "${WIKANTIK_MIGRATIONS:-apply}" in
  apply|check) ;;
  *)
    echo "ERROR: WIKANTIK_MIGRATIONS='${WIKANTIK_MIGRATIONS}' is not valid; allowed values are apply and check (empty means apply)." >&2
    exit 1
    ;;
esac

# Blue/green: a slot carries both options (docker-compose.bluegreen.yml). One without the other means a mangled JAVA_OPTS,
# and that slot would run as a single wiki on the data the active slot is writing.
ha_mode=no; ha_holder=no
case " ${JAVA_OPTS:-} ${CATALINA_OPTS:-} " in *" -Dwikantik.ha.mode=lease "*) ha_mode=yes ;; esac
case " ${JAVA_OPTS:-} ${CATALINA_OPTS:-} " in *" -Dwikantik.ha.holderId="*) ha_holder=yes ;; esac
if [ "${ha_mode}" != "${ha_holder}" ]; then
  echo "ERROR: only one of -Dwikantik.ha.mode=lease and -Dwikantik.ha.holderId=<name> is in JAVA_OPTS; refusing to start." >&2
  echo "       A blue/green slot needs both, a single container neither." >&2
  exit 1
fi

WIKANTIK_HOME="${WIKANTIK_HOME:-/opt/wikantik}"
# First on the wiki's class path (wikantik-run.sh), so these files win over the ones in the application.
CONF_DIR="${WIKANTIK_HOME}/conf"
mkdir -p "${CONF_DIR}"

# --- Generate wikantik-custom.properties ---
cat > "${CONF_DIR}/wikantik-custom.properties" <<EOF
# Auto-generated by entrypoint.sh — do not edit manually

wikantik.applicationName = Wikantik
wikantik.use.external.logconfig = true
wikantik.pageProvider = VersioningFileProvider
wikantik.frontPage = Main

wikantik.baseURL = ${WIKANTIK_BASE_URL:-http://localhost:8080/}
wikantik.internal.baseURL = ${WIKANTIK_INTERNAL_BASE_URL:-}

# IndexNow verification key for ping_search_engines (Bing/Yandex). The same
# value must be served publicly at <baseURL>/<key>.txt (a static file shipped
# in the WAR). Blank disables IndexNow notifications.
wikantik.indexnow.apiKey = ${WIKANTIK_INDEXNOW_API_KEY:-}

wikantik.fileSystemProvider.pageDir = ${WIKANTIK_PAGE_DIR:-/var/wikantik/pages}
wikantik.workDir = ${WIKANTIK_WORK_DIR:-/var/wikantik/work}
wikantik.basicAttachmentProvider.storageDir = ${WIKANTIK_ATTACHMENT_DIR:-/var/wikantik/pages}

wikantik.cache.allPagesTTL = 60

# Remember-me: when true, a successful password login issues a Lax, httpOnly,
# scheme-Secure remember-me cookie so a request silently re-authenticates after
# the server session is gone (restart/redeploy/timeout) instead of logging the
# user out. Default off (conservative).
wikantik.cookieAuthentication = ${WIKANTIK_COOKIE_AUTHENTICATION:-false}

# PostgreSQL JDBC user/group database — single shared DataSource named
# jdbc/WikiDatabase. Matches the canonical bare-metal template; the app
# reads the wikantik.datasource property and binds JDBCUserDatabase + JDBCGroupDatabase
# to that one resource.
wikantik.userdatabase = com.wikantik.auth.user.JDBCUserDatabase
wikantik.groupdatabase = com.wikantik.auth.authorize.JDBCGroupDatabase
wikantik.datasource = jdbc/WikiDatabase
EOF

# Append SMTP config if host is set
if [ -n "${MAIL_SMTP_HOST:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# SMTP configuration
mail.smtp.host = ${MAIL_SMTP_HOST}
mail.smtp.port = ${MAIL_SMTP_PORT:-587}
mail.smtp.account = ${MAIL_SMTP_ACCOUNT:-}
mail.smtp.password = ${MAIL_SMTP_PASSWORD:-}
mail.smtp.starttls.enable = true
mail.from = ${MAIL_FROM:-wiki@localhost}
EOF
fi

# Optional: dense-retrieval backend override.
#   WIKANTIK_DENSE_BACKEND        — lucene-hnsw | inmemory | pgvector  (default from ini bundle: lucene-hnsw)
#   WIKANTIK_DENSE_EF_SEARCH      — pgvector HNSW recall/latency knob (default 100)
# When unset, the ini-bundle default (lucene-hnsw) wins. Setting pgvector
# requires V032 applied + content_chunk_embeddings.embedding populated
# (run bin/db/one-shots/2026-05-20-backfill-chunk-embeddings.sh first).
if [ -n "${WIKANTIK_DENSE_BACKEND:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Dense retrieval backend override (entrypoint-injected from env).
wikantik.search.dense.backend            = ${WIKANTIK_DENSE_BACKEND}
wikantik.search.dense.pgvector.ef_search = ${WIKANTIK_DENSE_EF_SEARCH:-100}
EOF
fi

# Optional: Lucene Directory backend override.
#   WIKANTIK_LUCENE_DIRECTORY    — nio | mmap  (default from ini bundle: nio)
# 'mmap' is Lucene's recommended default on 64-bit Linux; flip in .env and
# `bin/remote.sh deploy --skip-build` to restart with the new backend. Rollback
# is the inverse flip + same fast restart.
if [ -n "${WIKANTIK_LUCENE_DIRECTORY:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Lucene Directory backend override (entrypoint-injected from env).
wikantik.search.lucene.directory.kind = ${WIKANTIK_LUCENE_DIRECTORY}
EOF
fi

# Optional: reader analytics (Umami). Env vars are not otherwise mapped onto
# wikantik.* keys, so these are the only way to set them in a container.
#   WIKANTIK_ANALYTICS_WEBSITE_ID     - non-empty switches the feature on
#   WIKANTIK_ANALYTICS_UPSTREAM       - Umami base URL for the /analytics proxy
#   WIKANTIK_ANALYTICS_READBACK_URL   - non-empty configures the nightly read-back
#   WIKANTIK_ANALYTICS_READBACK_USER / _PASSWORD - read-only login (password never echoed)
if [ -n "${WIKANTIK_ANALYTICS_WEBSITE_ID:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Reader analytics (entrypoint-injected from env).
wikantik.analytics.website.id       = ${WIKANTIK_ANALYTICS_WEBSITE_ID}
wikantik.analytics.upstream         = ${WIKANTIK_ANALYTICS_UPSTREAM:-}
EOF
  if [ -n "${WIKANTIK_ANALYTICS_READBACK_URL:-}" ]; then
    cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF
wikantik.analytics.readback.url      = ${WIKANTIK_ANALYTICS_READBACK_URL}
wikantik.analytics.readback.user     = ${WIKANTIK_ANALYTICS_READBACK_USER:-wikantik_ro}
wikantik.analytics.readback.password = ${WIKANTIK_ANALYTICS_READBACK_PASSWORD:-}
EOF
  fi
fi

# Optional: VersioningFileProvider property cache size.
#   WIKANTIK_VERSIONING_CACHE_SIZE — int > 0, default 100 (per ini bundle).
# Properties files are tiny (~hundreds of bytes each), so a generous cap of a
# few thousand entries costs ~MBs of heap and is the right call for a busy
# read workload. Set to 0 to fall back to SingleEntryPropertyCache, -1 to
# disable property caching entirely.
if [ -n "${WIKANTIK_VERSIONING_CACHE_SIZE:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# VersioningFileProvider property cache size (entrypoint-injected from env).
wikantik.versioningFileProvider.cacheSize = ${WIKANTIK_VERSIONING_CACHE_SIZE}
EOF
fi

# Optional: the Simple Agility design system on every screen.
#   WIKANTIK_UI_DESIGN_SYSTEM — true | false (default: ini bundle default = false).
if [ -n "${WIKANTIK_UI_DESIGN_SYSTEM:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Design system (entrypoint-injected from env).
wikantik.ui.designSystem = ${WIKANTIK_UI_DESIGN_SYSTEM}
EOF
fi

# Optional: GenAI ceiling control (cost-control flag).
#   WIKANTIK_GENAI_MODE — full | none (legacy "embeddings-only" = full) (default: ini bundle default = full).
if [ -n "${WIKANTIK_GENAI_MODE:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# GenAI ceiling control (entrypoint-injected from env).
wikantik.genai.mode = ${WIKANTIK_GENAI_MODE}
EOF
fi

# Optional: dense-retrieval embedding service base URL override.
#   WIKANTIK_EMBEDDING_BASE_URL — e.g. http://embedding-sidecar:11434 (default: ini bundle
#   default, the shared inference host — unreachable from some networks/cloud deploys).
if [ -n "${WIKANTIK_EMBEDDING_BASE_URL:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Embedding service base URL override (entrypoint-injected from env).
wikantik.search.embedding.base-url = ${WIKANTIK_EMBEDDING_BASE_URL}
EOF
fi

# Optional: embedding batch size and per-request timeout.
#   WIKANTIK_EMBEDDING_BATCH_SIZE — texts per backend round-trip (default: ini bundle
#   default = 10). WIKANTIK_EMBEDDING_TIMEOUT_MS — per-request HTTP timeout in ms
#   (default: ini bundle default = 30000).
#
#   These two are coupled to how much CPU the embedding backend actually gets. A batch
#   must finish inside the timeout or the request fails, is treated as transient, and
#   after 3 retries the whole reconcile aborts. Constraining the backend's CPU (e.g. a
#   docker `cpus:` cap) multiplies per-batch time, so a batch/timeout pair that worked
#   unthrottled can start timing out. Lower the batch size, raise the timeout, or both.
if [ -n "${WIKANTIK_EMBEDDING_BATCH_SIZE:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Embedding batch size (entrypoint-injected from env).
wikantik.search.embedding.batch-size = ${WIKANTIK_EMBEDDING_BATCH_SIZE}
EOF
fi

if [ -n "${WIKANTIK_EMBEDDING_TIMEOUT_MS:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Embedding per-request timeout (entrypoint-injected from env).
wikantik.search.embedding.timeout-ms = ${WIKANTIK_EMBEDDING_TIMEOUT_MS}
EOF
fi

# Optional: rows committed per transaction during an embedding backfill.
#   WIKANTIK_EMBEDDING_COMMIT_BATCH_SIZE — integer > 0 (default: ini bundle default = 256).
#   Lower it on a host where a long backfill is likely to be interrupted: the value is
#   how much embedding work a crash discards. A commit is sub-millisecond next to
#   seconds-per-chunk CPU inference, so there is no throughput cost to lowering it.
if [ -n "${WIKANTIK_EMBEDDING_COMMIT_BATCH_SIZE:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Embedding backfill commit interval (entrypoint-injected from env).
wikantik.search.embedding.commit-batch-size = ${WIKANTIK_EMBEDDING_COMMIT_BATCH_SIZE}
EOF
fi

# Optional: connector credential-store encryption key.
#   WIKANTIK_CONNECTORS_CRYPTO_KEY — base64 32-byte AES-256 key. Absent ⇒ the connector
#   credential store (github token / confluence api_token / gdrive client_secret+refresh_token)
#   stays disabled — current behavior.
if [ -n "${WIKANTIK_CONNECTORS_CRYPTO_KEY:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Connector credential-store encryption key (entrypoint-injected from env).
wikantik.connectors.crypto.key = ${WIKANTIK_CONNECTORS_CRYPTO_KEY}
EOF
fi

# Optional: SCIM bearer token (sensitive).
#   WIKANTIK_SCIM_TOKEN — ScimAccessFilter (wikantik-scim) reads this exclusively via
#   System.getProperty("wikantik.scim.token") (see ScimAccessFilter.init(), which checks the
#   system property before falling back to a filter init-param) — NOT via
#   wikantik-custom.properties/PropertyReader. So it must land as a JVM system property, not
#   a properties-file entry; appended to CATALINA_OPTS, consumed by wikantik-run.sh at the final
#   exec below. Absent ⇒ all SCIM requests are denied (current behavior; ScimAccessFilter
#   logs a warning).
#   Charset guard: wikantik-run.sh word-splits/evals CATALINA_OPTS, so a token containing
#   spaces or shell metacharacters would silently truncate (or worse). Fail fast instead:
#   the token must match [A-Za-z0-9+/=_-]+ (hex/base64/base64url). Generate with:
#   openssl rand -hex 32
if [ -n "${WIKANTIK_SCIM_TOKEN:-}" ]; then
  case "${WIKANTIK_SCIM_TOKEN}" in
    *[!A-Za-z0-9+/=_-]*)
      echo "ERROR: WIKANTIK_SCIM_TOKEN contains characters outside [A-Za-z0-9+/=_-]." >&2
      echo "       wikantik-run.sh word-splits CATALINA_OPTS, so spaces or shell metacharacters" >&2
      echo "       in the token would be silently truncated or misinterpreted. Use a" >&2
      echo "       hex/base64 token only — generate one with: openssl rand -hex 32" >&2
      exit 1
      ;;
  esac
  export CATALINA_OPTS="${CATALINA_OPTS:-} -Dwikantik.scim.token=${WIKANTIK_SCIM_TOKEN}"
fi

# Reverse-proxy client-IP header (RemoteIpValve) — ALWAYS applied, unlike the
# conditional blocks above/below.
#   PROXY_REMOTE_IP_HEADER — header carrying the real client IP (default
#   CF-Connecting-IP for Cloudflare; set to X-Forwarded-For for Caddy/nginx/
#   ALB/GCLB).
# This MUST be unconditional: com.wikantik.boot.WikiContainer adds the RemoteIpValve only when the property is set, and
# without the valve request.getRemoteAddr() is the proxy's address and request.isSecure() is false.
#   Charset guard: wikantik-run.sh word-splits CATALINA_OPTS, and the value
#   becomes an HTTP header name, so it must match [A-Za-z0-9-]+ (letters,
#   digits, hyphen only) — the script refuses to boot (exit 1) otherwise.
PROXY_REMOTE_IP_HEADER_VALUE="${PROXY_REMOTE_IP_HEADER:-CF-Connecting-IP}"
case "${PROXY_REMOTE_IP_HEADER_VALUE}" in
  *[!A-Za-z0-9-]*)
    echo "ERROR: PROXY_REMOTE_IP_HEADER ('${PROXY_REMOTE_IP_HEADER_VALUE}') contains characters outside [A-Za-z0-9-]." >&2
    echo "       This value becomes an HTTP header name (RemoteIpValve remoteIpHeader)" >&2
    echo "       and wikantik-run.sh word-splits CATALINA_OPTS, so only letters," >&2
    echo "       digits, and hyphens are valid — e.g. CF-Connecting-IP or X-Forwarded-For." >&2
    exit 1
    ;;
esac
export CATALINA_OPTS="${CATALINA_OPTS:-} -Dwikantik.proxy.remoteIpHeader=${PROXY_REMOTE_IP_HEADER_VALUE}"
case "${PROXY_ADDRESS:-}" in
  *[!A-Za-z0-9.:,-]*)
    echo "ERROR: PROXY_ADDRESS ('${PROXY_ADDRESS}') may hold only host names and addresses, separated by commas without spaces." >&2
    exit 1
    ;;
esac
export CATALINA_OPTS="${CATALINA_OPTS}${PROXY_ADDRESS:+ -Dwikantik.proxy.address=${PROXY_ADDRESS}}"

# Optional: JVM heap share of the container memory limit.
#   WIKANTIK_JVM_MAX_RAM_PERCENTAGE — replaces the image default (-XX:MaxRAMPercentage=70.0 in
#   the Dockerfile's CATALINA_OPTS). Appended last, and HotSpot applies the last occurrence of a
#   -XX flag, so this wins. Lets a deployment raise its memory limit for off-heap headroom
#   (metaspace, thread stacks, cached Lucene/TDB2 index pages) without the heap absorbing most
#   of it. Absent ⇒ the image default stands.
#   Charset guard: wikantik-run.sh word-splits CATALINA_OPTS, so the value must be a plain number
#   from 1 to 99 (decimals allowed) — the script refuses to boot (exit 1) otherwise.
if [ -n "${WIKANTIK_JVM_MAX_RAM_PERCENTAGE:-}" ]; then
  if ! [[ "${WIKANTIK_JVM_MAX_RAM_PERCENTAGE}" =~ ^[1-9][0-9]?(\.[0-9]+)?$ ]]; then
    echo "ERROR: WIKANTIK_JVM_MAX_RAM_PERCENTAGE ('${WIKANTIK_JVM_MAX_RAM_PERCENTAGE}') must be a number from 1 to 99," >&2
    echo "       e.g. 50 or 62.5 — the share of the container memory limit given to the Java heap." >&2
    exit 1
  fi
  export CATALINA_OPTS="${CATALINA_OPTS:-} -XX:MaxRAMPercentage=${WIKANTIK_JVM_MAX_RAM_PERCENTAGE}"
fi

# Optional: Single Sign-On (OIDC/SAML via Spring Security).
#   WIKANTIK_SSO_ENABLED            "true" to turn SSO on (default off; block skipped when unset/false).
#   WIKANTIK_SSO_TYPE               oidc | saml | both (default oidc).
#   WIKANTIK_SSO_OIDC_DISCOVERY_URI provider OIDC discovery doc, e.g.
#                                   https://accounts.google.com/.well-known/openid-configuration
#   WIKANTIK_SSO_OIDC_CLIENT_ID     OAuth client id from the provider console.
#   WIKANTIK_SSO_OIDC_CLIENT_SECRET OAuth client secret (sensitive — keep in .env.prod, never in git).
#   WIKANTIK_SSO_OIDC_SCOPE         optional; default "openid profile email".
#   WIKANTIK_SSO_IDENTITY_CLAIM     optional; default "sub" (immutable subject). Set to
#                                   preferred_username only to deliberately trust a mutable claim.
#   WIKANTIK_SSO_OIDC_IDP_HINT      optional; for a broker (Keycloak): the provider alias to go straight to.
#   WIKANTIK_SSO_ACCOUNT_LINK_CLAIM optional; for a broker: the claim carrying the subject accounts were
#                                   linked by before (google_sub). People must not be able to edit it there.
#   WIKANTIK_SSO_AUTO_PROVISION     optional; default "true" (create a local profile on first login).
#   WIKANTIK_SSO_STAFF_*            optional; a second provider for staff, redirect_uri /sso/staff/callback.
# The OAuth redirect_uri is derived as wikantik.baseURL + /sso/callback, so
# WIKANTIK_BASE_URL must be the public https origin registered with the provider.
if [ "${WIKANTIK_SSO_ENABLED:-false}" = "true" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Single Sign-On (entrypoint-injected from env).
wikantik.sso.enabled = true
wikantik.sso.type = ${WIKANTIK_SSO_TYPE:-oidc}
wikantik.sso.oidc.discoveryUri = ${WIKANTIK_SSO_OIDC_DISCOVERY_URI:-}
wikantik.sso.oidc.clientId = ${WIKANTIK_SSO_OIDC_CLIENT_ID:-}
wikantik.sso.oidc.clientSecret = ${WIKANTIK_SSO_OIDC_CLIENT_SECRET:-}
wikantik.sso.oidc.scope = ${WIKANTIK_SSO_OIDC_SCOPE:-openid profile email}
wikantik.sso.oidc.idpHint = ${WIKANTIK_SSO_OIDC_IDP_HINT:-}
wikantik.sso.identityClaim = ${WIKANTIK_SSO_IDENTITY_CLAIM:-sub}
wikantik.sso.accountLinkClaim = ${WIKANTIK_SSO_ACCOUNT_LINK_CLAIM:-}
wikantik.sso.autoProvision = ${WIKANTIK_SSO_AUTO_PROVISION:-true}
wikantik.sso.claimMapping.loginName = ${WIKANTIK_SSO_CLAIM_LOGIN_NAME:-preferred_username}
wikantik.sso.claimMapping.fullName = ${WIKANTIK_SSO_CLAIM_FULL_NAME:-name}
wikantik.sso.claimMapping.email = ${WIKANTIK_SSO_CLAIM_EMAIL:-email}
EOF
  if [ "${WIKANTIK_SSO_STAFF_ENABLED:-false}" = "true" ]; then
    cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF
wikantik.sso.staff.enabled = true
wikantik.sso.staff.discoveryUri = ${WIKANTIK_SSO_STAFF_DISCOVERY_URI:-}
wikantik.sso.staff.clientId = ${WIKANTIK_SSO_STAFF_CLIENT_ID:-wikantik}
wikantik.sso.staff.clientSecret = ${WIKANTIK_SSO_STAFF_CLIENT_SECRET:-}
wikantik.sso.staff.scope = ${WIKANTIK_SSO_STAFF_SCOPE:-openid profile email}
wikantik.sso.staff.accountLinkClaim = ${WIKANTIK_SSO_STAFF_ACCOUNT_LINK_CLAIM:-google_sub}
wikantik.sso.staff.administrationHours = ${WIKANTIK_SSO_STAFF_ADMINISTRATION_HOURS:-10}
EOF
  fi
fi

# Optional: programs that bring an access token of the identity provider instead of an API key (SA-125).
# Without an issuer nothing is written.
if [ -n "${WIKANTIK_SERVICE_TOKENS_ISSUER:-}" ]; then
  cat >> "${CONF_DIR}/wikantik-custom.properties" <<EOF

# Access tokens of programs (entrypoint-injected from env).
wikantik.serviceTokens.issuer = ${WIKANTIK_SERVICE_TOKENS_ISSUER}
wikantik.serviceTokens.keysUri = ${WIKANTIK_SERVICE_TOKENS_KEYS_URI:-}
wikantik.serviceTokens.audience = ${WIKANTIK_SERVICE_TOKENS_AUDIENCE:-api-wikantik}
EOF
fi

# Optional: replica overlay (blue/green stage E). Must stay the LAST write to wikantik-custom.properties.
#   WIKANTIK_REPLICA             "true" appends replica.properties, which switches off every outbound feature
#                                (connectors, SSO, mail, IndexNow, analytics). A
#                                properties file keeps the last value of a key, so its values replace the ini
#                                defaults and the blocks above. They do not beat a -D system property, nor, for
#                                keys read through TextUtil, an env var named after the key (dots as
#                                underscores). bin/replica-env.sh removes such env vars from a replica's .env
#                                and refuses a -D for any key the overlay sets (or a mail.*/outbound key).
#                                Unset, empty or "false": nothing is appended (output unchanged). Any other value
#                                refuses to boot, as does a missing overlay file: a replica must never start
#                                with production's outbound settings.
#   WIKANTIK_REPLICA_PROPERTIES  the overlay file (default /opt/wikantik/replica.properties, baked into the image
#                                from docker/config/replica.properties; tests point it elsewhere)
case "${WIKANTIK_REPLICA:-false}" in
  false) ;;
  true)
    REPLICA_PROPERTIES="${WIKANTIK_REPLICA_PROPERTIES:-/opt/wikantik/replica.properties}"
    if [ ! -f "${REPLICA_PROPERTIES}" ] || [ ! -r "${REPLICA_PROPERTIES}" ]; then
      echo "ERROR: WIKANTIK_REPLICA=true but the overlay ${REPLICA_PROPERTIES} is missing or unreadable; refusing to start a replica with outbound features on." >&2
      exit 1
    fi
    { printf '\n'; cat "${REPLICA_PROPERTIES}"; } >> "${CONF_DIR}/wikantik-custom.properties"
    echo "Replica mode: appended ${REPLICA_PROPERTIES} to wikantik-custom.properties (outbound features off)."
    ;;
  *)
    echo "ERROR: WIKANTIK_REPLICA='${WIKANTIK_REPLICA}' is not valid; allowed values are true and false (empty means false)." >&2
    exit 1
    ;;
esac

# --- Database settings ---
# Exported: the wiki reads them itself (com.wikantik.boot.WikiDatabase), so it, migrate.sh and psql agree on the defaults.
export POSTGRES_HOST="${POSTGRES_HOST:-db}"
export POSTGRES_PORT="${POSTGRES_PORT:-5432}"
export POSTGRES_DB="${POSTGRES_DB:-wikantik}"
export POSTGRES_USER="${POSTGRES_USER:-wikantik}"
export POSTGRES_PASSWORD="${POSTGRES_PASSWORD:-CHANGEME}"

# --- Generate wikantik-mcp.properties ---
cat > "${CONF_DIR}/wikantik-mcp.properties" <<EOF
mcp.server.name = wikantik-mcp
mcp.server.title = Wikantik Knowledge Base
mcp.server.version = 2.0.0
mcp.instructions.file = wikantik-mcp-instructions.txt
mcp.ratelimit.global = ${MCP_RATE_LIMIT_GLOBAL:-500}
mcp.ratelimit.perClient = ${MCP_RATE_LIMIT_PER_CLIENT:-50}
EOF

# --- Dev mode: a bind-mounted WAR replaces the application ---
DEV_WAR="${WIKANTIK_DEV_WAR:-/tmp/Wikantik.war}"
if [ -f "${DEV_WAR}" ]; then
  echo "Dev mode: unpacking ${DEV_WAR}"
  rm -rf "${WIKANTIK_HOME}/app"
  mkdir -p "${WIKANTIK_HOME}/app"
  # Without the "java -jar" launcher, whose classes the wiki would serve as files.
  unzip -q -d "${WIKANTIK_HOME}/app" "${DEV_WAR}" -x 'org/springframework/boot/loader/*'
fi

# --- Apply DB migrations ---
# Idempotent: schema_migrations table tracks applied versions so re-runs
# only execute new ones. Failure exits non-zero — the wiki never starts
# against an out-of-date schema. Same script + migrations/ that the
# bare-metal install and CI both use.
if [ "${WIKANTIK_MIGRATIONS:-apply}" = "check" ]; then
  # Check only: change nothing; refuse to start against a schema that is behind.
  if [ ! -x "${WIKANTIK_DB_DIR}/migrate.sh" ]; then
    echo "ERROR: WIKANTIK_MIGRATIONS=check but ${WIKANTIK_DB_DIR}/migrate.sh is not available." >&2
    exit 1
  fi
  echo "Checking for pending database migrations..."
  rc=0
  run_migrate --check || rc=$?
  if [ "${rc}" -eq 3 ]; then
    echo "ERROR: database migrations are pending and WIKANTIK_MIGRATIONS=check. Run 'docker compose run --rm wikantik migrate' first, or start with WIKANTIK_MIGRATIONS=apply." >&2
    exit 3
  elif [ "${rc}" -ne 0 ]; then
    echo "ERROR: migration check failed (migrate.sh exit ${rc})." >&2
    exit "${rc}"
  fi
elif [ -x "${WIKANTIK_DB_DIR}/migrate.sh" ]; then
  echo "Running database migrations..."
  run_migrate
fi

# --- Optional dev-user seeding ---
# seed-users.sql ensures the default admin account exists (admin/admin123,
# flagged must-change-on-first-login; insert-if-absent only). Off by default
# (production deploys must NOT inherit known credentials); the bare-metal
# deploy script + the test stack opt in via WIKANTIK_SEED_DEV_USERS=true.
if [ "${WIKANTIK_SEED_DEV_USERS:-false}" = "true" ] && [ -f "${WIKANTIK_DB_DIR}/seed-users.sql" ]; then
  echo "Ensuring default admin account (admin/admin123, first login forces a change)..."
  PGHOST="${POSTGRES_HOST}" PGPORT="${POSTGRES_PORT}" \
  PGUSER="${POSTGRES_USER}" PGPASSWORD="${POSTGRES_PASSWORD}" \
    psql -d "${POSTGRES_DB}" -f "${WIKANTIK_DB_DIR}/seed-users.sql" -q || \
    echo "WARN: seed-users.sql failed; check ${WIKANTIK_DB_DIR}/seed-users.sql"
fi

# --- First-login guidance ---
# On a fresh database the migrations just seeded admin/admin123 with
# password_must_change=TRUE; tell the operator. Query failure (e.g. exotic
# auth setups) just suppresses the banner — never blocks startup.
ADMIN_MUST_CHANGE="$(PGHOST="${POSTGRES_HOST}" PGPORT="${POSTGRES_PORT}" \
    PGUSER="${POSTGRES_USER}" PGPASSWORD="${POSTGRES_PASSWORD}" \
    psql -d "${POSTGRES_DB}" -tAc \
    "SELECT password_must_change FROM users WHERE login_name='admin'" 2>/dev/null || true)"
if [ "${ADMIN_MUST_CHANGE}" = "t" ]; then
  echo "============================================================"
  echo " Wikantik first start: log in at ${WIKANTIK_BASE_URL:-http://localhost:8080/}"
  echo "   Username: admin"
  echo "   Password: admin123"
  echo " You will be required to choose a new password on first login."
  echo "============================================================"
fi

exec "$@"
