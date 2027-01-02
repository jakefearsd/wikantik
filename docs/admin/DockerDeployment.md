# Wikantik Deployment with Docker

This guide is for operators who deploy Wikantik as a Docker Compose stack, locally
or on a remote host (the single-host path: build or pull the image, ship it over ssh, keep pages in a host bind mount).
It covers the production topology and release pipeline, configuration through `.env`,
data persistence, first deploys and release upgrades, rollback, backups, disaster
recovery, security posture, and initialising the database from a dump.

> For an install **without Docker**, see
> [GettingStartedGuide.md](GettingStartedGuide.md#path-b--without-docker); for a
> development checkout, [PostgreSQL.md](PostgreSQL.md).
> For a **cloud VM** (AWS/GCP, GHCR image pull, Terraform, pull-based
> updates, cost-bounded GenAI tiers), see
> [CloudDeployment.md](CloudDeployment.md) instead — it reuses this same
> compose stack and container image, layered with
> `docker-compose.cloud.yml`.

The repository ships the real deployment artifacts; this guide explains how
to drive them. Do not hand-write compose files.

- `docker-compose.yml` + `docker-compose.{dev,prod,test}.yml` — the stack
  (`docker-compose.cloud.yml` is the cloud overlay — see CloudDeployment.md)
- `docker/entrypoint.sh` — renders container config from env vars at start
- `bin/container.sh` — local `docker compose` wrapper
- `bin/remote.sh` — ssh-driven remote deploy/admin
- `bin/cut-release.sh`, `bin/deploy-release.sh` — release/upgrade wrappers

**Base images:** the runtime is `eclipse-temurin:25-jdk` (a JDK, so that
`docker exec ... jcmd 1 ...` works); the build stage is
`maven:3.9-eclipse-temurin-25`. The server is the embedded Tomcat inside the WAR,
versioned in the root `pom.xml`.

Paths inside the container:

| Path | Holds |
|------|-------|
| `/opt/wikantik/app` | the unpacked WAR |
| `/opt/wikantik/conf` | `log4j2.xml`, and the two properties files the entrypoint writes |
| `/opt/wikantik/logs/access.<date>.log` | HTTP access log, 14 days, not on a volume |
| `/opt/wikantik/wikantik-run.sh` | the start script (the image's command is `wikantik-run.sh app conf`) |
| `/opt/wikantik/db` | `migrate.sh` and the migrations |
| `/var/wikantik/{pages,work,logs}` | pages, work files, application logs |

## Topology and release pipeline

```
┌─────────────┐  cut-release.sh   ┌──────────────┐  deploy-release.sh  ┌────────────────────┐
│  Dev box    │ ───(git tag)────> │   GitHub      │ ──(docker save| ──> │  Production host   │
│             │                   │  Actions      │     ssh load)       │  (Docker)          │
│ build+test  │ <───image pull──── │  release.yml  │                     │  runs the stack    │
└─────────────┘   ghcr.io/...      └──────────────┘                     └────────────────────┘
```

There is no CI deploy and no self-hosted runner. The developer box cuts a release
(`release.yml` builds and publishes it to GHCR) and then drives the production host over
ssh with `bin/remote.sh` and `bin/deploy-release.sh`. The production host only runs
containers. The CI side is described in [CI.md](../developer/CI.md).

### Services

The production host runs `docker-compose.yml` plus `docker-compose.prod.yml` (compose
project name `repo` when deployed with `bin/remote.sh`):

| Service | Image | Role |
|---------|-------|------|
| `db` | `pgvector/pgvector`, PostgreSQL 19 (pgvector 0.8.7), pinned by digest in `docker-compose.yml` | PostgreSQL + pgvector: users, groups, policy grants, embeddings, page metadata, `schema_migrations` |
| `wikantik` | `wikantik:latest` (the released image) | JDK 25, the wiki application (embedded Tomcat 11) |
| `backup` | `postgres:19.x-alpine`, pinned by digest | Scheduled `pg_dump` and page-tree tarball |

The production stack bundles no embedder. In the reference deployment, embeddings come from
an Ollama container of their own on a GPU host (`nvidiagpuembedder`, on `inference.lan:11435`);
`.env.prod` sets `WIKANTIK_EMBEDDING_BASE_URL=http://inference.lan:11435`. Do not share an Ollama
that also serves chat models: loading one there held a search for 49 s, against a 2 s limit. The
stand-by is the embedder on `docker2.lan:11434`. For an embedder on the wiki's own host, the prod
overlay maps `host.docker.internal` to the host. Any other embedder that serves
the same model works too; after switching, force a full re-embed
(`POST /admin/content/reindex-embeddings`), because vectors from different hardware are close
but not identical. If the embedding endpoint is unreachable the query embedder fails closed
to BM25 (see §4).

Monitoring is external: a Grafana Alloy agent on the host scrapes `/metrics` and
ships logs to a central Prometheus, Loki and Grafana stack. There is no in-repo
observability stack.

On every start, `docker/entrypoint.sh` writes `wikantik-custom.properties` and
`wikantik-mcp.properties` from `.env`, runs `migrate.sh` (idempotent), then starts
the wiki. The wiki reads the database settings from the `POSTGRES_*` variables.

On `docker stop` the wiki hands over before it stops (up to 25 s), so the compose
files set `stop_grace_period: 30s`. The container refuses to start when
`JAVA_OPTS` holds only one of `-Dwikantik.ha.mode=lease` and
`-Dwikantik.ha.holderId`; see
[WikantikOperations §1.16](WikantikOperations.md#116-lease-mode-two-containers-bluegreen-stage-c).

### Release and deploy steps

1. `bin/cut-release.sh X.Y.Z` bumps the version, updates the CHANGELOG, tags and pushes.
2. The `v*.*.*` tag triggers `release.yml`, which builds and publishes
   `ghcr.io/jakefearsd/wikantik:X.Y.Z` and creates a GitHub Release.
3. `bin/deploy-release.sh X.Y.Z` pulls that image and runs
   `bin/remote.sh deploy --skip-build`: it tags the running image `:rollback`, runs
   `docker save | ssh 'docker load'`, rsyncs the compose files and `.env`, runs `up -d`,
   and polls `/api/health`.

The entrypoint applies new schema migrations on start, so a routine upgrade needs no
manual database step. The first deploy is the exception; see
[Remote host: first deploy](#remote-host--first-deploy).

### Roll back

- **Automatic:** if the post-deploy `/api/health` poll fails, `bin/remote.sh deploy`
  re-promotes the `:rollback` image and recreates the container. Every deploy re-tags
  the outgoing image `wikantik:rollback` before swapping.
- **Manual:** `bin/remote.sh rollback` re-promotes `:rollback` at any time;
  `bin/remote.sh rollback --to X.Y.Z` picks a kept version.

### Old images

Every deploy ends by running `bin/prune-releases.sh` on the target, and after a healthy
deploy on the machine that shipped it (so a developer machine loses old `wikantik` tags
too; the registry still has every release). It keeps the current image, `ROLLBACK_KEEP` backups
(default 2, `:rollback` included; set it in `remote.env`) and any image a container uses,
and removes every other Wikantik image. It never touches another product's images. A
deploy that fails its health check removes the image it rejected, so failed builds cannot
push out good backups. A failed prune prints a warning and does not fail the deploy.

### Recover from a lost host

To rebuild on a fresh host, install Docker, run `bin/remote.sh bootstrap`, transfer the
image, restore the database from the most recent `pg_dump` and the page tree from the
backup tarball (see [Initialise the database from an existing dump](#6-initialising-the-database-from-an-existing-dump)),
and `up -d`. The Lucene index rebuilds itself on first start. `bin/dr-restore.sh <host>`
automates the whole sequence; see [BackupAndRecovery.md](BackupAndRecovery.md).

### Security posture

- **PostgreSQL is published on the docker0 bridge only.** The prod overlay maps
  `${DB_HOST_BIND:-172.17.0.1}:5432:5432`, so the jakemon postgres-exporter can reach it
  through `host.docker.internal:5432` and the port is not LAN-exposed unless you
  override `DB_HOST_BIND`.
- **`/api/health` and `/metrics`** are restricted to loopback and RFC 1918 clients by
  `InternalNetworkFilter`; see [WikantikOperations.md](WikantikOperations.md#14-health-metrics-and-request-correlation).
- **MCP and tools endpoints** require a bearer token that resolves to a database-backed
  key (minted at `/admin/apikeys`) or a source IP inside a configured CIDR allow-list,
  and fail closed (503) otherwise. There is no environment-variable key list; see
  [ApiKeys.md](ApiKeys.md).
- **Secrets** live only in `.env` / `.env.prod` (gitignored). Back the env file up
  separately from the repository.
- **Client IP resolution is parameterised.** The server's `RemoteIpValve`
  trusts the header named by `PROXY_REMOTE_IP_HEADER` (default `CF-Connecting-IP`; use
  `X-Forwarded-For` behind Caddy, nginx, ALB or GCLB), and from `PROXY_ADDRESS` only when
  that is set; set it, or any host on the private network can name its own address. It feeds `RateLimitFilter` and
  audit logging. See the variable table in section 1.

### Cloud topology

This guide describes the single-host topology (`docker-compose.prod.yml`, host bind mounts,
the docker0-bridge database port). The Terraform-driven single-VM topology for AWS and GCP
swaps the local build for a GHCR image pull, adds Caddy or cloudflared ingress and an
optional CPU embedding sidecar as compose profiles, and updates through a pull-based
`wikantik-update` script. See [CloudDeployment.md](CloudDeployment.md).

### Verify a deployment

```bash
bin/remote.sh status                                  # health, ps, disk
curl -fsS http://HOST:8080/api/health | jq            # engine + database + searchIndex
```

The container healthcheck polls `http://localhost:8080/api/health`. A deploy is healthy
when that returns HTTP 200: `status` is `UP`, or `DEGRADED` when one check is impaired (`DOWN` is 503).

## Application Endpoints

| Path | Description |
|------|-------------|
| `/` | React SPA (reader, editor, search) |
| `/page-graph` | Page Graph viewer (wikilink edges) |
| `/admin/` | Admin panel (user, content, and security management) |
| `/api/` | REST API (pages, attachments, search, history) |
| `/wiki/{slug}?format=md\|json` | Raw content for crawlers and RAG ingestion |
| `/api/changes?since=…` | Incremental change feed for sync pipelines |
| `/wikantik-admin-mcp` | Admin MCP server (writes, analytics, verification stamping, cluster renames, content-opportunity backlog) |
| `/knowledge-mcp` | Knowledge MCP server (hybrid retrieval, structural spine, agent projection, context bundles and briefings) |
| `/tools/*` | OpenAPI 3.1 tool server (OpenWebUI-compatible) |
| `/api/health` | Application health checks (loopback and private networks only) |
| `/metrics` | Prometheus-compatible metrics (IP-restricted via `InternalNetworkFilter`) |

**Authorizing an MCP/tools client:** the two MCP endpoints and `/tools/*` share a
fail-closed access filter (`McpAccessFilter` / `ToolsAccessFilter`) — there is no
environment variable that authorizes a client. Log into the deployed container as
an admin and mint a DB-backed key at `/admin/apikeys` with scope `mcp_admin`, `mcp_agent`,
`mcp_read`, `tools`, or `all` (see [ApiKeys.md](ApiKeys.md)); alternatively configure
`mcp.access.allowedCidrs` / `tools.access.allowedCidrs` in
`wikantik-mcp.properties` / `wikantik-tools.properties`, or set
`*.access.allowUnrestricted=true` for trusted local development only. Full detail:
[McpIntegration.md](../wikantik-pages/McpIntegration.md).

## 1. Configuration — the `.env` file

The stack reads its configuration from a single `.env` file in the deployment
directory; Docker Compose loads it both for variable substitution and as the
`wikantik` service's `env_file`. The container `entrypoint.sh` renders
`wikantik-custom.properties` and `wikantik-mcp.properties` from
these variables **on every start** — so configuration changes mean editing
`.env` and redeploying, never editing files inside a running container.

Copy `.env.example` and fill it in. Key variables:

| Variable | Purpose |
|---|---|
| `POSTGRES_DB` / `POSTGRES_USER` / `POSTGRES_PASSWORD` | Container Postgres credentials. `POSTGRES_PASSWORD` must not be left at `CHANGEME`. |
| `WIKANTIK_BASE_URL` | External base URL — sitemap, canonical links, IndexNow. |
| `WIKANTIK_PAGES_DIR` | **Host** path bind-mounted as the page tree (prod overlay). |
| `BACKUP_DIR` / `BACKUP_RETENTION_DAYS` | Host backup path + retention for the sidecar. |
| `MAIL_SMTP_*` / `MAIL_FROM` | SMTP; leave `MAIL_SMTP_HOST` empty to disable email. |
| `WIKANTIK_HOST_PORT` | Published host port (default `8080`). |
| `POSTGRES_URL_OPTIONS` | Database driver options such as `sslmode=verify-full`; see [PostgreSQL.md](PostgreSQL.md). |
| `POSTGRES_POOL_MAX_TOTAL` / `POSTGRES_POOL_MAX_IDLE` | Database connection pool (defaults `90` / `30`); see [PostgreSQL.md](PostgreSQL.md#connection-pool). |
| `JAVA_OPTS` | Extra Java options and `-D` properties. |

### Performance / search-backend tuning (optional)

All have safe defaults. Most are baked into `ini/wikantik.properties` and the
container `entrypoint.sh` injects them into `wikantik-custom.properties` on
start; one (`WIKANTIK_MAX_INFLIGHT_REQUESTS`) is read directly from the
environment by a servlet filter. Either way, set them in `.env` only when you
want to override. All are runtime-configurable without an image rebuild —
flip in `.env`, then `bin/remote.sh deploy --skip-build` for a ~30 s restart.

Defaults below are copied from `docs/ConfigurationReference.md`; that page is authoritative.

| Variable | Default | Maps to | Purpose |
|---|---|---|---|
| `WIKANTIK_DENSE_BACKEND` | `lucene-hnsw` | `wikantik.search.dense.backend` | `lucene-hnsw`, `inmemory`, or `pgvector`. `lucene-hnsw` (the default since 2.3.1) is in-process Lucene HNSW ANN — it replaced the O(N) brute-force scan that was ~60 % of search CPU on the reference host; `inmemory` is the exact brute-force scan (with Vector API SIMD), fine for dev/small corpora and the rollback; `pgvector` keeps the index server-side and becomes the win when you split the DB to its own host. See [ScalingCharacterization.md](../developer/ScalingCharacterization.md) for the dense-backend trade-offs. |
| `WIKANTIK_DENSE_EF_SEARCH` | `100` | `wikantik.search.dense.pgvector.ef_search` | Only used when `WIKANTIK_DENSE_BACKEND=pgvector`. HNSW recall/latency knob; higher = better recall, more CPU. |
| `WIKANTIK_LUCENE_DIRECTORY` | `nio` | `wikantik.search.lucene.directory.kind` | Lucene index backend: `nio` (NIOFSDirectory — read syscall + buffer copy) or `mmap` (MMapDirectory — page-cache-served, but pays the JVM's per-access MemorySession overhead under high concurrency). On hardware where the OS page cache already serves Lucene reads, `nio` wins; on disk-bound deploys, `mmap` is Lucene's recommended default. |
| `WIKANTIK_ANALYTICS_WEBSITE_ID`, `WIKANTIK_ANALYTICS_UPSTREAM` | unset (off) | `wikantik.analytics.website.id`, `wikantik.analytics.upstream` | Reader analytics (Umami). A non-empty website id switches it on; the upstream is the Umami base URL the `/analytics` proxy relays to. See [WikantikOperations](WikantikOperations.md) section 1.15. |
| `WIKANTIK_ANALYTICS_READBACK_URL`, `_USER`, `_PASSWORD` | unset; user `wikantik_ro` | `wikantik.analytics.readback.url` / `.user` / `.password` | Nightly read-back DB login. Only applied when the website id and the read-back URL are both set; the password is never printed. |
| `WIKANTIK_VERSIONING_CACHE_SIZE` | `100` | `wikantik.versioningFileProvider.cacheSize` | Page-properties cache size in `VersioningFileProvider`. Default `100` was small relative to a 12K-page corpus (load testing showed 56 % hit rate). Set to `5000` for a typical wiki (~5 MB heap cost, 99 %+ hit rate). `0` = single-entry, `-1` = disabled. |
| `WIKANTIK_MAX_INFLIGHT_REQUESTS` | `390` | `BackpressureFilter` (read directly from env, not a property) | **Graceful-degradation backpressure cap.** Maximum concurrent in-flight HTTP requests; anything over the cap gets an immediate `503 Service Unavailable` + `Retry-After: 1` instead of queueing in the server's accept queue for up to 60 s. Default `390` — must stay below `server.tomcat.threads.max` (400) or the cap can never fire. Set to `0` or negative to disable (pass-through). `/api/health` and `/metrics` bypass the cap entirely and are never rejected — a 503 there would make jakemon think the container is down. Deterministic by construction (rejection driven solely by the local in-flight counter — no latency window, no false alarms). See the [verification overload test](#fail-fast-backpressure) below and the metrics it exposes. |
| `WIKANTIK_RATELIMIT_DEFAULT_PERCLIENT` | `25` | `RateLimitFilter` (read directly from env) | **Public-surface per-IP rate limit — default tier** (requests/second per client IP) for `/api/*`, `/id/*`, `/export/*`. Distinct from backpressure: this sheds by *rate*, backpressure by *concurrency*. Over the limit → `429` + `Retry-After: 1`. Client IP is resolved via `RemoteIpValve` (`CF-Connecting-IP`). Setting both per-client limits ≤ 0 disables the filter. |
| `WIKANTIK_RATELIMIT_EXPENSIVE_PERCLIENT` | `3` | `RateLimitFilter` (read directly from env) | Per-IP rate limit (req/s) for the **expensive tier** — the compute-heavy paths in `WIKANTIK_RATELIMIT_EXPENSIVE_PATHS`. |
| `WIKANTIK_RATELIMIT_EXPENSIVE_GLOBAL` | `10` | `RateLimitFilter` (read directly from env) | Single-host **global** cap (req/s across all clients) for the expensive tier, so one client can't monopolise retrieval/ontology CPU. |
| `WIKANTIK_RATELIMIT_EXPENSIVE_PATHS` | `/api/bundle,/api/search,/sparql` | `RateLimitFilter` (read directly from env) | CSV path prefixes routed to the expensive tier. |
| `WIKANTIK_RATELIMIT_EXEMPT_CIDRS` | *(empty)* | `RateLimitFilter` (read directly from env) | CSV IPv4 CIDRs exempt from all rate limits. Loopback is always exempt and `/api/health` is never limited. |
| `WIKANTIK_COOKIE_AUTHENTICATION` | `false` | `wikantik.cookieAuthentication` | Enable remember-me re-auth: a successful login issues a `Lax`, `httpOnly`, scheme-`Secure` cookie so sessions survive restarts/timeouts without logging the user out. Default `false` (conservative). |
| `WIKANTIK_SSO_ENABLED` | `false` | `wikantik.sso.enabled` | Enable Single Sign-On. Set `true` to activate the SSO block below. |
| `WIKANTIK_SSO_TYPE` | `oidc` | `wikantik.sso.type` | `oidc` \| `saml` \| `both` |
| `WIKANTIK_SSO_OIDC_DISCOVERY_URI` | *(blank)* | `wikantik.sso.oidc.discoveryUri` | Provider OIDC discovery URL, e.g. `https://accounts.google.com/.well-known/openid-configuration`. |
| `WIKANTIK_SSO_OIDC_CLIENT_ID` | *(blank)* | `wikantik.sso.oidc.clientId` | OAuth client id from the provider console. |
| `WIKANTIK_SSO_OIDC_CLIENT_SECRET` | *(blank)* | `wikantik.sso.oidc.clientSecret` | OAuth client secret — keep in `.env.prod`, never in git. |
| `WIKANTIK_SSO_OIDC_SCOPE` | `openid profile email` | `wikantik.sso.oidc.scope` | OAuth scope string. |
| `WIKANTIK_SSO_IDENTITY_CLAIM` | `sub` | `wikantik.sso.identityClaim` | IdP claim used as the stable identity key. Set to `preferred_username` only to deliberately trust a mutable claim. |
| `WIKANTIK_SSO_OIDC_IDP_HINT` | *(blank)* | `wikantik.sso.oidc.idpHint` | Behind a broker such as Keycloak: the alias of the provider to send people straight to, e.g. `google`. |
| `WIKANTIK_SSO_ACCOUNT_LINK_CLAIM` | *(blank)* | `wikantik.sso.accountLinkClaim` | Behind a broker: the claim that finds accounts made before the move, e.g. `google_sub`. See [SingleSignOn](SingleSignOn.md). |
| `WIKANTIK_SSO_AUTO_PROVISION` | `true` | `wikantik.sso.autoProvision` | Auto-create a local profile on first SSO login. |
| `WIKANTIK_SSO_CLAIM_LOGIN_NAME` | `preferred_username` | `wikantik.sso.claimMapping.loginName` | IdP claim mapped to the wiki login name. Google sends no `preferred_username` — set to `email` for Google OIDC. |
| `WIKANTIK_SSO_CLAIM_FULL_NAME` | `name` | `wikantik.sso.claimMapping.fullName` | IdP claim mapped to the display name. |
| `WIKANTIK_SSO_CLAIM_EMAIL` | `email` | `wikantik.sso.claimMapping.email` | IdP claim mapped to email. |
| `WIKANTIK_UI_DESIGN_SYSTEM` | `false` | `wikantik.ui.designSystem` | `true` draws the whole wiki with the Simple Agility design system. See [WikantikOperations](WikantikOperations.md) §1.19. |
| `WIKANTIK_GENAI_MODE` | `full` | `wikantik.genai.mode` | GenAI ceiling: `full` \| `none`. Never turns a feature on — only forces an already-enabled feature off. See [CostTiers.md](CostTiers.md) and [CloudDeployment.md](CloudDeployment.md). |
| `WIKANTIK_EMBEDDING_BASE_URL` | `http://localhost:11434` | `wikantik.search.embedding.base-url` | Dense-retrieval embedding service base URL override, e.g. `http://ollama-embed:11434` for the cloud overlay's sidecar. Unset, the shipped default `localhost` applies, which inside the container is the container itself — set this to a name that resolves from the container. Production sets it in `.env` to the on-host embedder, `http://host.docker.internal:11434` (the prod overlay maps that name to the host); the prod overlay bundles no embedder. If the endpoint is unreachable the wiki fails closed to BM25. Whatever you point it at must serve the model named by `wikantik.search.embedding.model` — the dense index is fixed at that model's dimension. |
| `WIKANTIK_EMBEDDING_BATCH_SIZE` | `10` | `wikantik.search.embedding.batch-size` | Texts per embedding backend round-trip. **Coupled to `WIKANTIK_EMBEDDING_TIMEOUT_MS` and to the backend's available CPU:** a batch must complete inside the timeout, or the request fails, is treated as transient, and after 3 retries the entire reconcile aborts. Capping the embedder's CPU (a docker `cpus:` limit) multiplies per-batch time — a 32/30000 pair can time out on a CPU-bound embedder (the default `10` fits the 30 s timeout on a CPU-only embedder such as the cloud overlay's sidecar). Lower this, raise the timeout, or both. |
| `WIKANTIK_EMBEDDING_TIMEOUT_MS` | `30000` | `wikantik.search.embedding.timeout-ms` | Per-request embedding HTTP timeout in ms. See the coupling note on `WIKANTIK_EMBEDDING_BATCH_SIZE`. On a 2-CPU-capped CPU-only embedder, `8` / `120000` is a working pair. |
| `WIKANTIK_EMBEDDING_COMMIT_BATCH_SIZE` | `256` | `wikantik.search.embedding.commit-batch-size` | Rows committed per transaction during an embedding backfill. A full backfill is hours of CPU inference; this bounds how much of it an interruption discards. Lower it (e.g. `64`) on a host where long runs get interrupted — a commit is sub-millisecond next to seconds-per-chunk inference, so there is no throughput cost. Must be > 0; the app refuses to start on a non-positive value. |
| `WIKANTIK_SCIM_TOKEN` | *(none — SCIM denies all requests)* | JVM system property `wikantik.scim.token` (not `wikantik-custom.properties`) | SCIM bearer token, sensitive. Injected via `CATALINA_OPTS -D`, not the properties file, because `ScimAccessFilter` reads it exclusively as a system property. Must match `[A-Za-z0-9+/=_-]+` (hex/base64 only) — the entrypoint refuses to boot on a violating value (`wikantik-run.sh` word-splits `CATALINA_OPTS`, so spaces/shell metacharacters would silently corrupt it). Generate with `openssl rand -hex 32`. |
| `WIKANTIK_CONNECTORS_CRYPTO_KEY` | *(blank — credential store stays disabled)* | `wikantik.connectors.crypto.key` | Base64-encoded 32-byte AES-256 key for the connector credential store (GitHub token / Confluence API token / Google Drive client secret+refresh token at rest). |
| `PROXY_REMOTE_IP_HEADER` | `CF-Connecting-IP` | JVM system property `wikantik.proxy.remoteIpHeader` (turns on `RemoteIpValve`) | Reverse-proxy header carrying the real client IP. The entrypoint always sets the property; without it the wiki believes no proxy header. Set to `X-Forwarded-For` for Caddy/nginx/ALB/GCLB (e.g. the cloud overlay's `caddy` ingress profile); leave at the default for Cloudflare-fronted deployments (the reference deployment, or the cloud overlay's `cloudflared` profile). Must match `[A-Za-z0-9-]+` — the entrypoint refuses to boot on a violating value. |
| `PROXY_ADDRESS` | (blank) | JVM system property `wikantik.proxy.address` | The reverse proxy whose headers count: host names or addresses in a private range, separated by commas without spaces. Names are looked up again when the proxy moves. Blank: every private address is believed, and the wiki logs a WARN at start. The blue/green overlay sets `proxy`. Must match `[A-Za-z0-9.:,-]+`; the entrypoint refuses to boot on a violating value. |
| `WIKANTIK_TUNNEL_CONNECTOR` | `private_ranges` | `docker/proxy/Caddyfile` (blue/green only) | The address of the Cloudflare tunnel connector as the proxy sees it, or several separated by spaces. Only it may say which reader a request is from and by which scheme it came. See [WikantikOperations](WikantikOperations.md) §1.17 before setting it. |
| `WIKANTIK_JVM_MAX_RAM_PERCENTAGE` | *(none — the image default of 70 stands)* | JVM flag `-XX:MaxRAMPercentage`, appended to `CATALINA_OPTS` | The Java heap's share of the container memory limit, from 1 to 99 (decimals allowed). Appended after the image's own `-XX:MaxRAMPercentage=70.0`, and the JVM applies the last one. Lower it when you raise the memory limit for off-heap headroom (metaspace, thread stacks, cached Lucene/TDB2 index pages); otherwise the heap takes 70% of the increase. The reference production host runs 3G at `50`, set in `docker-compose.prod.yml`. The entrypoint refuses to boot on a malformed value. |
| `WIKANTIK_INDEXNOW_API_KEY` | *(blank — IndexNow disabled)* | `wikantik.indexnow.apiKey` | IndexNow verification key for `ping_search_engines` (Bing/Yandex). The same value must be served publicly at `<baseURL>/<key>.txt`. |
| `MCP_USERS` | `curator` | *(env only — for compose healthcheck context)* | Informational; records which user accounts are expected MCP callers. |
| `MCP_RATE_LIMIT_GLOBAL` | `500` | `mcp.ratelimit.global` | Global requests-per-**second** cap across all MCP clients (1-second sliding window in `SlidingWindowRateLimiter`). |
| `MCP_RATE_LIMIT_PER_CLIENT` | `50` | `mcp.ratelimit.perClient` | Per-client requests-per-**second** cap (same 1-second sliding window). Raised 5x from 10 on 2026-08-08 to unthrottle agent authoring sessions. |
| `DB_HOST_BIND` | `172.17.0.1` | `docker-compose.prod.yml` port binding | Host interface PostgreSQL is published on (prod overlay only) — the docker0 bridge gateway by default, keeping the DB off the LAN. Set to `0.0.0.0` only to expose LAN-wide. |
| `DB_EXPORTER_PASSWORD` | *(none)* | passed to V031 via `migrate.sh` as `:exporter_password` | Password for the `wikantik_exporter` monitoring role created by migration V031. Required in prod to let the jakemon postgres-exporter authenticate. |
| `WIKANTIK_MIGRATIONS` | `apply` | entrypoint only | `apply` (also when empty) runs pending migrations before the wiki starts. `check` changes nothing and refuses to start, exit non-zero, if any are pending. Run `docker compose run --rm wikantik migrate` (or `docker run … wikantik:latest migrate`; the image's entrypoint already is `/entrypoint.sh`) to apply them as a separate step; it starts nothing and exits with `migrate.sh`'s status. |
| `WIKANTIK_SEED_DEV_USERS` | `false` | entrypoint only | Set `true` to ensure the default admin (admin/admin123, must-change-on-first-login) exists on start (via `bin/db/seed-users.sql`). Fresh databases get the same flagged admin from migrations V002+V039 regardless. **Never set in production.** |
| `WIKANTIK_SERVICE_TOKENS_ISSUER`, `_KEYS_URI`, `_AUDIENCE` | *(none)*, *(none)*, `api-wikantik` | entrypoint only | The identity provider whose access tokens programs may bring to two read paths instead of an API key; off without an issuer. See [ApiKeys.md](ApiKeys.md#programs-that-bring-an-access-token-instead-of-a-key). |

#### Base URL — five properties, two env vars

`WIKANTIK_BASE_URL` (→ `wikantik.baseURL`) and `WIKANTIK_INTERNAL_BASE_URL`
(→ `wikantik.internal.baseURL`) are the only base-URL properties the
entrypoint sets from the environment (`docker/entrypoint.sh`). Three sibling
properties feed *different* subsystems and have **no** env var — a
reverse-proxy deploy that sets only `WIKANTIK_BASE_URL` can still advertise
the wrong origin from the Atom feed and the `/tools/*` OpenAPI spec.

| Property | Feeds | Env var |
|---|---|---|
| `wikantik.baseURL` | SSO callback URL, connector OAuth `redirect_uri`, admin-mcp | `WIKANTIK_BASE_URL` |
| `wikantik.internal.baseURL` | The address given to programs: the new-key dialog and the `/tools/*` OpenAPI server URL | `WIKANTIK_INTERNAL_BASE_URL` |
| `wikantik.sitemap.baseURL` | `/sitemap.xml` entry URLs | *(none)* |
| `wikantik.feed.baseURL` | `/feed.xml` Atom entry links | *(none)* |
| `wikantik.public.baseURL` | tool-response citation links, and the `/tools/*` OpenAPI server URL when no inside address is set | *(none)* |

Left unset, the last three each fall back to deriving the origin from the
current request — fine for a single simple public hostname, but silently
wrong behind SSL-terminating or path-rewriting proxies (the documented
symptom for the sitemap: URLs come out `http://` instead of `https://`). Set
the four public ones explicitly, via a `wikantik-custom.properties` override (§1), for
any deployment more complex than "one public hostname, no path rewriting."

#### Cross-origin requests (CORS)

`wikantik.cors.allowedOrigins` — comma-separated allow-list of browser
`Origin` values permitted to make cross-origin state-changing/API requests
(`CsrfProtectionFilter`, `RestServletBase.setCorsHeaders`). A request whose
`Origin` matches the list gets the CORS headers echoed back;
`Access-Control-Allow-Credentials` is **never** set, so the session cookie
stays same-origin regardless of this setting. Not wired to an env var — set
it via a `wikantik-custom.properties` override. Empty (the default) allows no
cross-origin callers.

#### Fail-fast backpressure

When a burst pushes concurrency past `WIKANTIK_MAX_INFLIGHT_REQUESTS`, the
`BackpressureFilter` sheds the excess as fast 503s rather than letting requests
pile up in the queue. This keeps the admitted requests responsive and keeps
`/api/health` answering throughout, because `/api/health` and `/metrics` bypass the cap.

It publishes three Prometheus metrics:

| Metric | Type | Meaning |
|---|---|---|
| `wikantik_backpressure_rejected_total` | counter | Requests 503'd by the cap. Watch the rate to see how often you're hitting capacity. A non-zero-and-climbing rate under normal load means the cap is too low (or the host needs more capacity). |
| `wikantik_backpressure_inflight` | gauge | Requests currently holding a permit. Pins near `permits_max` under saturation. |
| `wikantik_backpressure_permits_max` | gauge | The configured cap, for dashboard context. |

To exercise it deliberately, set a low cap and overload:

```bash
# Temporarily set a low cap so the overload bites at a modest VU count.
sed -i 's/^WIKANTIK_MAX_INFLIGHT_REQUESTS=.*/WIKANTIK_MAX_INFLIGHT_REQUESTS=100/' .env.prod
bin/remote.sh deploy --skip-build

# Overload it; watch the rejection counter climb while /api/health stays 200.
bin/loadtest.sh smoke --duration 3m --vus 650
curl -s http://<host>:8080/metrics | grep wikantik_backpressure

# Restore the production cap.
sed -i 's/^WIKANTIK_MAX_INFLIGHT_REQUESTS=.*/WIKANTIK_MAX_INFLIGHT_REQUESTS=390/' .env.prod
bin/remote.sh deploy --skip-build
```

For a remote deploy driven by `bin/remote.sh`, keep the production values in a
gitignored **`.env.prod`** at the repo root — `remote.sh` ships it to the
remote as `.env`, preferring it over the dev `.env` so a prod deploy never
disturbs local-dev config.

Hybrid-retrieval backends (Ollama endpoint, model tags) are
left unset by default — they fall back to the baked-in defaults in
`ini/wikantik.properties` (`ollama` backend at `localhost:11434`, which inside a
container is the container itself) unless overridden via `WIKANTIK_EMBEDDING_BASE_URL`
(§1) or a
`wikantik-custom.properties` override. The container needs network reach to whichever
endpoint is in effect, only if hybrid retrieval is in use. Production sets
`WIKANTIK_EMBEDDING_BASE_URL` in `.env.prod` to the embedder on the GPU host
(`http://inference.lan:11435`); the prod overlay bundles no embedding sidecar (§4).

## 2. Data persistence

State lives in several places, with deliberately different storage:

- **PostgreSQL** (users, groups, policy grants, API keys,
  page metadata, history) — the `db` service, in the named volume
  `<project>_pgdata`.
- **Pages + attachments** — bind-mounted from the host (`WIKANTIK_PAGES_DIR`)
  under the prod overlay, so `rsync` is the source of truth for the page tree
  independent of container lifecycle. Mounted at `/var/wikantik/pages`.
- **Work + logs** — named volumes (`wikantik-work`, `wikantik-logs`);
  regeneratable, not backed up. `wikantik-work` holds the Lucene index (rebuilt at
  startup) and the ontology TDB2 store; see
  [WikantikOperations.md](WikantikOperations.md#12-containerized-deployment-recommended-for-production)
  for the TDB2 growth note.
- **Embedding model cache** — none in the prod stack: the model lives with the external
  embedder. (The cloud overlay's optional `embeddings` profile keeps it in the
  `ollama-models` volume.)
- **JFR profiling recordings** — named volume `wikantik-profiling` (prod
  overlay only), mounted at `/var/wikantik/profiling`. JFR recordings started
  via `POST /admin/profiling/jfr/start` land here; download them with
  `GET /admin/profiling/jfr/recordings/{id}`. Non-critical and not backed up.

Both the DB volume and the page bind-mount **survive container replacement**,
which is what makes a release upgrade a plain image swap (§3).

> **PostgreSQL 18+ data directory.** The `db` service uses
> `pgvector/pgvector:0.8.7-pg19`. Since pg18 the official Postgres Docker images
> store the cluster under a version-specific subdirectory and expect the data
> volume mounted at `/var/lib/postgresql` — **not** the older
> `/var/lib/postgresql/data`. Mounting the old path makes the image refuse to
> start. If you bump the Postgres major version, re-check this mount path and
> the backup sidecar image (`pg_dump` must be ≥ the server version). Keep the
> container's Postgres major version in step with your local dev Postgres:
> `pg_dump` restores forward across versions, not backward.

## 3. Deploying

### Local / single-host

`bin/container.sh` wraps `docker compose` over the four compose files:

```bash
bin/container.sh -e prod up -d      # base + docker-compose.prod.yml
bin/container.sh logs -f
bin/container.sh -e prod down
```

Environments (passed via `-e`):

| Env | Compose files | What it adds |
|-----|--------------|--------------|
| `dev` (default) | base + `docker-compose.dev.yml` | DB on host port 15432; JDWP debug port 5005; uses `Dockerfile.dev` for hot-swap (bind-mounts `wikantik-war/target/Wikantik.war` into the container); pages mounted from `docs/wikantik-pages/` |
| `prod` | base + `docker-compose.prod.yml` | Backup sidecar; host bind-mount for pages (`WIKANTIK_PAGES_DIR`); resource limits (wikantik 3G with a 50% heap via `WIKANTIK_JVM_MAX_RAM_PERCENTAGE`, db 2G); `wikantik-profiling` volume; DB published on `${DB_HOST_BIND:-172.17.0.1}:5432` for jakemon; `start_period 90s` healthcheck |
| `test` | base + `docker-compose.test.yml`, project `wikantik-test` | Alt ports (wikantik on 18080 via `WIKANTIK_HOST_PORT`, DB on 15432); own namespaced containers + volumes so `down -v` never touches dev/prod state; used by `smoke-test` subcommand |
| `base` | base only | No overlays — useful for debugging compose variable substitution in isolation |

The base compose healthcheck `start_period` is **60 s**; the prod overlay raises it to **90 s** to accommodate migration time on a cold start.

### Running migrations without a restart

`bin/container.sh migrate` runs `migrate.sh` inside the live `wikantik` container without restarting the wiki — useful when a new `V*.sql` is added during a long-running deployment:

```bash
bin/container.sh -e prod migrate            # apply pending migrations
bin/container.sh -e prod migrate --status   # list applied versions without applying
```

The entrypoint also runs migrations automatically on every container start, so a routine redeploy doesn't need a manual migration step.

### Remote host — first deploy

`bin/remote.sh` drives a remote Docker host over ssh. Configuration:
`remote.env` (ssh user/host + remote paths — copy from `remote.env.example`)
and a gitignored `.env.prod` (container config, §1).

The deploying OS user on the remote **must be in the `docker` group** —
`sudo usermod -aG docker <user>`, then a fresh login. `bin/remote.sh
bootstrap` verifies both that Docker is installed and that the daemon is
reachable, and tells you this fix if not.

> **Restoring from a backup snapshot (DR / clone)?** If this fresh host is
> being stood up *from a backup* rather than seeded empty, use
> `bin/dr-restore.sh <host>` instead of the manual steps below — it automates
> image + snapshot transfer, the DB restore, and a smoke test. See
> [BackupAndRecovery.md §5.1](BackupAndRecovery.md). The manual sequence here is
> for a from-scratch first deploy.

The first deploy initialises state, so it is a manual sequence — *not*
`remote.sh deploy`, which does a full `up -d` that would migrate an empty
schema:

```bash
# 1. Verify Docker + create remote dirs + ship compose/scripts/.env
bin/remote.sh bootstrap

# 2. Transfer the released image (user chose SSH transfer over a GHCR pull)
docker pull ghcr.io/jakefearsd/wikantik:X.Y.Z
docker tag  ghcr.io/jakefearsd/wikantik:X.Y.Z wikantik:latest
docker save wikantik:latest | ssh REMOTE_HOST 'docker load'

# 3. Start ONLY the database
bin/remote.sh up -d db

# 4. Initialise the DB from a dump — see §6

# 5. Push the page tree
bin/remote.sh pages-push docs/wikantik-pages

# 6. Start the app + backup sidecar (entrypoint migrates the restored schema)
bin/remote.sh up -d

# 7. Verify
curl http://REMOTE_HOST:8080/api/health
```

### Remote host — routine release upgrades

Once a host is running, every later upgrade is an image swap: the DB volume
and the page bind-mount persist, and the entrypoint applies any pending
schema migrations on start. Two wrappers capture the happy path as one
`bash` run each:

```bash
# Cut the release (run a green build first — the script does not build).
# Pushing the tag triggers .github/workflows/release.yml, which builds and
# publishes ghcr.io/jakefearsd/wikantik:X.Y.Z + creates the GitHub Release.
bin/cut-release.sh X.Y.Z

# Once release.yml is green, deploy it: pull the image, then
# bin/remote.sh deploy --skip-build  (tag :rollback → save|load → up -d →
# health-poll → auto-rollback on failure).
bin/deploy-release.sh X.Y.Z
```

On a host in the **blue/green topology** (opt-in: a host stays single until you run `bin/remote.sh topology bluegreen`) the same commands drive two lease-mode slots behind a Caddy proxy: `deploy` releases into the spare slot and hands over, and `rollback` hands back to the spare. The overlay is `docker-compose.bluegreen.yml`, and `bin/bluegreen.sh` owns the topology. See [WikantikOperations §1.17](WikantikOperations.md#117-bluegreen-topology-stages-d-and-e).

`bin/remote.sh rollback` re-promotes the previous image at any time. The one
case that is **not** a plain image swap is a Postgres major-version change
(e.g. pg18→pg19): it needs a dump and restore onto a new volume, which
`bin/remote.sh pg-upgrade` does. See [WikantikOperations §1.18](WikantikOperations.md#118-major-postgresql-upgrade).

### Reporting deployments to WikantikWork

`bin/remote.sh deploy` (and so `bin/deploy-release.sh`) ends by telling WikantikWork what it did: the version, the start and
end, `verified` or `failed`, and the commits since the version that ran before. `bin/remote.sh rollback` tells it when an
older version came back. Without a key the command says `report-deployment: not reported: no token is set` and goes on.
Reporting never changes the exit code.

- **Not reported:** a deploy that was refused, or stopped before the active slot was touched; a dry run; a host other than the
  one in `remote.env` (`REMOTE_ENV_FILE`, or a replica's `LOCAL_ENV_FILE`). When ssh loses the host the outcome is not known,
  and the command says so instead of guessing.
- **Set it up once.** In WikantikWork a lead of the product's team opens Delivery, then `wikantik-wiki`, and presses "Create deploy
  agent"; the key is shown once. Put it in a file of its own on the workstation that deploys, because every product has its
  own key. Never put the key in a repository, an argument or a log.

  ```bash
  install -d -m 700 ~/.config/wikantikwork
  install -m 600 /dev/null ~/.config/wikantikwork/report-wikantik-wiki.env
  "${EDITOR:-nano}" ~/.config/wikantikwork/report-wikantik-wiki.env   # WORK_API_URL=https://… and WORK_API_TOKEN=…
  ```

  The key goes to an `https` address, or to an `http` one only inside a private network: a private IP address, a name without a
  dot, or a name ending in `.lan`, `.internal`, `.local` or `.home.arpa`. To another address nothing is sent, and the deploy's
  last line names the setting. The same holds for `ONCALL_CHANGE_URL`.

- **By hand:** `bin/remote.sh report --help` lists the options, and `bin/remote.sh report --resend` sends what could not be
  sent (kept in `~/.local/state/wikantikwork/reports-wikantik-wiki`; the next deploy sends it too). Use this command, not
  `bin/report-deployment.sh` itself, which looks for its key elsewhere.

`bin/report-deployment.sh` is a copy of WikantikWork's: keep it as it is and replace it whole.

### Backups

The prod overlay runs a `postgres:19-alpine` backup sidecar: scheduled
`pg_dump` + `pages.tar.gz` into `${BACKUP_DIR}`, tiered retention (daily /
weekly / monthly; 30-day daily default). The procedure is encoded in
`docker/backup/backup.sh` + `docker/backup/restore.sh`.

```bash
bin/remote.sh backup-trigger [daily|weekly|monthly]   # ad-hoc backup
bin/remote.sh backup-pull [DATE]                      # fetch a snapshot locally
bin/remote.sh restore REMOTE_PATH                     # sidecar restore + restart
```

> **Full backup & recovery guide** — topology diagram, 3-2-1 model, NAS off-box pull setup,
> restore procedure, quarterly restore drill, and jakemon alert expressions:
> **[docs/admin/BackupAndRecovery.md](BackupAndRecovery.md)**

### Monitoring

Monitoring is handled by an external stack: a Grafana Alloy agent on each host pushes metrics and logs to a central Prometheus, Loki and Grafana. The wikantik container exposes `/metrics`, which the agent scrapes. (The reference deployment uses the Simple Agility **jakemon** stack.) There is no in-repo observability stack.

## 4. External services

The base compose stack bundles PostgreSQL + pgvector; the **prod overlay**
(`docker-compose.prod.yml`) adds only the backup sidecar. Everything else is external,
including embeddings: the prod overlay has no embedding sidecar.

| Service | Status | Endpoint |
|---|---|---|
| **PostgreSQL + pgvector** | Bundled (`db` service) | `db:5432` (internal) |
| **Ollama — embeddings** | External: an Ollama container on a GPU host in the reference deployment (its own compose project; not bundled, no `depends_on`, so the wiki fails closed to BM25 if it is unreachable) | Set `WIKANTIK_EMBEDDING_BASE_URL` in `.env` to a name that resolves from the container: `http://host.docker.internal:11434` for an Ollama on the Docker host, or another embedder such as `http://<embedder-host>:11434`. The `ini/wikantik.properties` default `http://localhost:11434` is the container itself. The embedder must serve the model named by `wikantik.search.embedding.model` |
| **TLS terminator / reverse proxy** | External, optional | `RemoteIpValve` reads the client IP from `PROXY_REMOTE_IP_HEADER` (default `CF-Connecting-IP`; set to `X-Forwarded-For` for Caddy/nginx/ALB/GCLB — see the env-var table in §1) |

The baked-in default for `wikantik.search.embedding.backend` is `ollama` (the only value), so the container must
reach an Ollama endpoint for hybrid retrieval. Without one, search falls back to BM25. To switch embeddings off
deliberately, set `WIKANTIK_GENAI_MODE=none` in `.env` (see [CostTiers.md](CostTiers.md)).

## 5. Coexisting bare-metal and container stacks

The two install paths can run side by side on one machine. The base
`docker-compose.yml` reads `WIKANTIK_HOST_PORT` (default `8080`), and
`docker-compose.test.yml` publishes on `18080:8080` + `15432:5432`:

```bash
WIKANTIK_HOST_PORT=18080 docker compose \
    -f docker-compose.yml -f docker-compose.test.yml \
    -p wikantik-test up -d --build
```

`-p wikantik-test` namespaces all volumes (`wikantik-test_pgdata`, …) so
prod / dev state is untouched. Tear down with `… -p wikantik-test down -v`.

`bin/container.sh -e test up -d` and `bin/container.sh smoke-test` are
equivalent shorthand — both run base + test overlay under `-p wikantik-test`
with `WIKANTIK_HOST_PORT` defaulting to `18080`.

## 6. Initialising the database from an existing dump

Used by the first remote deploy (§3 step 4), and for migrating a bare-metal
install into a container.

1. **Dump the source DB.** Match the DB name/user from the source
   `.env` or environment file:
   ```bash
   PGPASSWORD=… pg_dump -h SRC_HOST -U SRC_USER -d SRC_DB \
       --no-owner --no-privileges -f /tmp/wikantik-dump.sql
   ```
   Use a `pg_dump` whose version is ≥ the source server. The container DB
   must be the **same Postgres major version** as the source (restores go
   forward, not backward).
2. **Start only the `db` container** so the app never connects to a
   half-initialised schema: `bin/remote.sh up -d db` (or
   `bin/container.sh -e prod up -d db` locally). Wait for it to report
   healthy.
3. **Clear the public schema.** On first init `docker/db/001-init.sql` creates only
   the `vector` extension (schema comes from migrations, which have not run because
   only `db` is up); drop the schema so the restore starts clean. The dump recreates
   the extension:
   ```bash
   docker exec -i <db-container> psql -U $POSTGRES_USER -d $POSTGRES_DB \
     -v ON_ERROR_STOP=1 -c \
     "DROP SCHEMA public CASCADE; CREATE SCHEMA public;
      GRANT ALL ON SCHEMA public TO $POSTGRES_USER;
      GRANT ALL ON SCHEMA public TO public;"
   ```
4. **Restore the dump:**
   ```bash
   cat /tmp/wikantik-dump.sql | docker exec -i <db-container> \
     psql -U $POSTGRES_USER -d $POSTGRES_DB -v ON_ERROR_STOP=1 -q
   ```
   The dump recreates the `vector` extension, all tables, data, and the
   populated `schema_migrations` table.
5. **Push the pages** (`bin/remote.sh pages-push docs/wikantik-pages`) and
   **start the app** (`bin/remote.sh up -d`). The entrypoint's `migrate.sh`
   sees `schema_migrations` already populated and applies only genuinely new
   migrations.
6. **Verify:** `curl http://HOST:8080/api/health` → `status: UP`; log in;
   query a known page.

The reverse (container → bare-metal) is a sidecar backup
(`bin/remote.sh backup-trigger`) restored with standard `psql` + `tar`
against the bare-metal install.
