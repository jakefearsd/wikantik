# Wikantik Operations Handbook

This handbook is for administrators who run Wikantik. It covers deployment (container, remote and bare metal), tuning, the health and metrics endpoints, backups, the operator scripts under `bin/` (including remote deployment and load testing), and embeddings administration.

---

## 1. System Configuration & Deployment

Wikantik supports two primary deployment strategies: a bare-metal Tomcat 11 installation and a fully containerized Docker architecture. 

### 1.1 Configuration

Configuration is documented in full elsewhere — this handbook does not
duplicate it. For the container `.env` file, every `WIKANTIK_*`/container env
var, and how each maps to a `wikantik.*` property, see
[DockerDeployment.md](DockerDeployment.md). For the complete, generated
reference of every `wikantik.*` property with its default and type, see
[ConfigurationReference.md](../ConfigurationReference.md).

### 1.2 Containerized Deployment (Recommended for Production)
The production Docker stack (`docker-compose.yml` plus `docker-compose.prod.yml`) and its persistent state are described once, in [DockerDeployment.md](DockerDeployment.md#services) (services) and [DockerDeployment.md](DockerDeployment.md#2-data-persistence) (volumes and bind mounts). Operator notes that are not in that guide:

- `wikantik-work` also holds the ontology TDB2 store (`${wikantik.workDir}/ontology-tdb2`), which grows unboundedly: copy-on-write B+Trees never shrink on their own, so the nightly rebuild plus per-save incremental sync only ever add (measured about 1.35 GB/day in production; it once reached 94.6 GB before being cleared). A weekly compaction pass (`wikantik.ontology.compaction.interval.hours`, default 168) reclaims space without a full rebuild. The directory is always safe to delete: `OntologyWiringHelper` calls `coordinator.rebuildIfEmpty()` on every startup, so a missing or empty store rebuilds on the next boot.

**Rollback:** `bin/remote.sh deploy` rolls back automatically when the post-deploy health poll fails, and `bin/remote.sh rollback` does it by hand; see [DockerDeployment.md](DockerDeployment.md#roll-back). There is no live CI deploy pipeline: the developer box drives all production changes (the legacy `ci-cd.yml` and `staging-deploy.yml` workflows are manual-dispatch only and dormant, with no self-hosted runner registered; see [CI.md](../developer/CI.md)).

### 1.2.1 Pull-based updates (cloud VM targets)

docker1's `bin/remote.sh deploy` streams the image over ssh
(`docker save | ssh docker load`) — a LAN-bandwidth assumption. A cloud VM
(AWS/GCP — see [CloudDeployment.md](CloudDeployment.md)) has its own GHCR
registry access instead, so two pull-based paths exist:

- **From the dev box, over ssh** — `bin/remote.sh deploy --pull TAG`
  rsyncs the compose files + `.env` to the remote as usual, then has the
  remote run `docker pull ghcr.io/jakefearsd/wikantik:TAG` + retag to
  `wikantik:latest` instead of the save/load transfer. Everything else
  (deploy lock, health-poll, auto-rollback on failure) is identical to a
  normal `deploy`. Point it at a second target without touching docker1's
  `remote.env` via the `REMOTE_ENV_FILE` override:
  ```bash
  REMOTE_ENV_FILE=remote-aws.env bin/remote.sh deploy --pull 2.3.8
  ```
- **On the VM itself, no ssh round-trip** — `wikantik-update` (installed by
  cloud-init at `/usr/local/bin/wikantik-update`, source
  `deploy/bin/wikantik-update.sh`, config at `/etc/wikantik-update.conf`):
  ```bash
  ssh ubuntu@<vm-ip>
  sudo wikantik-update 2.3.8
  ```
  Flow: a non-blocking `flock` on `${WIKANTIK_REPO_DIR}/.update.lock` (a
  concurrent invocation — e.g. a cron-driven update racing a human one —
  fails fast with exit 2) → `docker login` if `GHCR_USER`/`GHCR_TOKEN` are
  configured → `docker pull` the target image → tag the currently-running
  image `wikantik:rollback` → back up `.env` to `.env.bak` (manual-recovery
  convenience only) and rewrite `WIKANTIK_IMAGE` → `docker compose up -d` →
  poll `HEALTH_URL` (default `http://localhost:8080/api/health`) every 3s up
  to `HEALTH_TIMEOUT` (default 180s). On failure, it restores the previous
  `WIKANTIK_IMAGE` value (captured in memory, not from `.env.bak`),
  force-recreates just the `wikantik` service, and prints the last 50
  `wikantik` log lines before exiting 1. `--dry-run` prints every step
  without touching Docker or the filesystem.

Both paths implement the same retag-then-swap-then-health-poll-then-
auto-rollback discipline as a normal `deploy`; pick `remote.sh --pull` to
drive a cloud VM from your existing docker1 workflow, or `wikantik-update`
to run the upgrade directly on the box (e.g. from a cron job or a CI
runner with only registry access, no ssh key to the dev box).

### 1.3 Bare-Metal Deployment
Deploying to a bare-metal server runs Wikantik as the ROOT context of a local
Tomcat 11 instance against a local PostgreSQL. It is the path for development,
manual testing, and single-host installs (production runs the container — §1.2).
The full step-by-step guide is
[PostgreSQL.md](PostgreSQL.md); the essentials:

1. **Database** — `sudo -u postgres bin/db/install-fresh.sh` creates the database,
   the `wikantik` app role, and applies every migration. **Set `DB_MIGRATE_PASSWORD`**
   so it also runs `bin/db/create-migrate-user.sh`, which provisions the dedicated
   `migrate` role with the privileges migrations need (`CREATEROLE` + `pg_monitor`
   for V031, plus ownership of the schema). Skipping this leaves migrations to fail
   later as an under-privileged role; see [DatabaseMigrations.md](DatabaseMigrations.md).
2. **Build** — `mvn clean install -DskipTests -T 1C`.
3. **Deploy** — `bin/deploy-local.sh` downloads Tomcat and the PostgreSQL JDBC driver
   (42.7.15, from Maven Central) on the first run, materialises config from the
   templates, deploys the WAR, runs migrations, starts Tomcat.
4. **Iterate** — `bin/redeploy.sh` is the fast path (swap WAR + restart only).

**Config is write-once.** `deploy-local.sh` materialises each templated config
file (`ROOT.xml`, `wikantik-custom.properties`, `wikantik-mcp.properties`, `log4j2.xml`,
`setenv.sh`, `conf/server.xml`, `conf/context.xml`) on first deploy and **does not overwrite it afterward** (the
server/context guards overwrite only while the file is still stock). So changes to
the git-tracked templates — including the perf knobs in §1.5 — **do not reach an
existing install automatically.** Apply them by hand to the deployed file, or
delete the deployed file and re-run `deploy-local.sh` to re-render it. This is
deliberate (it protects the DB password in `ROOT.xml`), but it means a long-lived
bare-metal box can silently drift from the tuned defaults.

### 1.4 Health, metrics and request correlation

The `wikantik-observability` module ships three runtime capabilities in every
environment. Monitoring itself (scraping, dashboards, alerting) belongs to the external
**jakemon** stack: a Grafana Alloy agent on each host pushes metrics and logs to the
central Prometheus, Loki and Grafana on host `docker2`. There is no in-repo
observability stack.

**Health: `GET /api/health`.** `HealthServlet` runs the registered checks and returns
JSON with an overall `status` and a `checks` map: `EngineHealthCheck` (engine
initialised), `DatabaseHealthCheck` (the JNDI DataSource is reachable) and
`SearchIndexHealthCheck` (the Lucene index is available). The overall status is `UP`,
`DEGRADED` or `DOWN`; the HTTP status is 200 for `UP` and `DEGRADED` and 503 for `DOWN`
(or when no checks are registered because the engine has not started).

```bash
curl http://localhost:8080/api/health | jq
```

**Metrics: `GET /metrics`.** `MetricsServlet` serves Prometheus text format. Both
`/api/health` and `/metrics` sit behind `InternalNetworkFilter`, which allows only
loopback (`127.0.0.0/8`, `::1`) and the RFC 1918 ranges (`10.0.0.0/8`, `172.16.0.0/12`,
`192.168.0.0/16`); any other client gets 403 with `{"error":"Forbidden"}`. The check uses
`request.getRemoteAddr()`, which in the container is the real client address after
`RemoteIpValve` has applied `PROXY_REMOTE_IP_HEADER`. The backpressure filter exempts both
paths and the rate limiter exempts `/api/health`, so monitoring never sees a false outage.

```bash
curl http://localhost:8080/metrics | grep '^wikantik_'
```

**Latency histograms.** `http_server_requests_seconds` (tags `method`, `uri`, `status`) and
`wikantik_mcp_tool_duration_seconds` (tags `server`, `tool`, `outcome`; one series per MCP tool,
since the request timer sees one route per MCP endpoint) both publish fixed buckets at 10 ms, 25 ms,
50 ms, 100 ms, 250 ms, 500 ms, 1 s, 2.5 s, 5 s and 10 s (`LatencyBuckets.slo()`), so percentiles come
from Prometheus, for example
`histogram_quantile(0.95, sum by (le, uri) (rate(http_server_requests_seconds_bucket{service_instance="wiki-prod"}[5m])))`.
`uri` is a template (`/wiki/{page}`, `/api/pages/{id}`); a path no template matches is tagged
`NOT_FOUND` when it answers 404, and after 100 distinct such paths further ones are tagged `OTHER`, so
scanner traffic cannot mint series.

**Request correlation: `trace.id`.** `RequestCorrelationFilter` puts ECS keys into the Log4j2
`ThreadContext`, so every log line for the request carries them: `trace.id` (from an inbound W3C
`traceparent`, else `X-Correlation-Id`, else 32 freshly minted hex characters; returned as the
`X-Correlation-Id` response header), `transaction.id` (an incoming `X-Request-Id` or a generated UUID;
returned as `X-Request-Id`), `http.request.method`, `url.path`, `client.ip` and `user_agent.original`.
Calls to Umami carry `traceparent` and `X-Correlation-Id` onward. In the container, the console
appender (`docker/config/log4j2-docker.xml`) writes ECS JSON with `service.name=wikantik`, which is
what the jakemon agent collects. Find one request's lines in Loki with
`{service_instance="wiki-prod"} | json | trace_id="<id>"`.

**Reader events** (logger `com.wikantik.events.reader`, shapes fixed by SA-41): `search_performed`
(`search.query`, `search.results`, `search.surface` = `spa` or `api`; submitted searches only, not
search-as-you-type) and `page_not_found` (`wiki.page`, `url.path`, `http.request.referrer`; a page that
does not exist, not one the reader may not see).

The cross-product telemetry contract (metric prefix, ECS log fields, `trace.id`) is documented on the
live wiki page `SimpleAgilityTelemetryContract`; check a running instance against it with:

```bash
bin/simple-agility-conformance.sh --base-url http://localhost:8080 --prefix wikantik
```

Logging configuration is covered in [LoggingConfig.md](LoggingConfig.md).

### 1.5 Performance & concurrency tuning

The reference target is the 16-core / 32 GB docker1 host. These are the knobs
that matter for throughput and overload behavior, with the reasoning behind each
value.

**Where each knob lives, per deployment path.** In the **container**, most are
environment variables consumed by `docker/entrypoint.sh` (which writes them into
the generated `ROOT.xml`), and the Tomcat connector lives in
`docker/config/server.xml`. On **bare-metal**, the same values come from the
git-tracked templates in `wikantik-war/src/main/config/tomcat/` that
`bin/deploy-local.sh` materialises: the connector in `Tomcat-server.xml.template`
(`conf/server.xml`), the DBCP pool in `Wikantik-context.xml.template` (`ROOT.xml`),
the backpressure cap documented in `setenv.sh.template` (`bin/setenv.sh`), and the
dense-retrieval/HNSW knobs in `wikantik-custom-postgresql.properties.template`.
**Caveat:** these templated files are write-once — `deploy-local.sh` will not
overwrite a config that already exists, so template changes do **not** reach an
existing bare-metal install. Apply them to the deployed file by hand, or delete it
and re-run `deploy-local.sh`. (Full bare-metal guide:
[PostgreSQL.md](PostgreSQL.md).)

**Dense retrieval**

| Setting | Value | Why |
|---|---|---|
| `WIKANTIK_DENSE_BACKEND` (`wikantik.search.dense.backend`) | `lucene-hnsw` | In-process Lucene HNSW ANN; replaced the brute-force scan that was ~60 % of search CPU. Alternatives: `inmemory` (exact brute force, the rollback), `pgvector` (server-side, for split-DB topologies). |
| `wikantik.search.dense.lucene.m` / `.ef_construction` / `.ef_search` | 16 / 64 / 100 | HNSW graph degree, build beam width, query candidate pool. Match the pgvector index; held parity within 0.02 nDCG@5 of brute force. |

Rollback is a one-line flip to `inmemory` (rebuilds from the same `bytea` column);
the index is held in RAM and rebuilt on boot from `content_chunk_embeddings`.

**Admission control & concurrency**

| Setting | Value | Why |
|---|---|---|
| `WIKANTIK_MAX_INFLIGHT_REQUESTS` (backpressure semaphore) | **390** | **Must be below Tomcat `maxThreads`** — the `BackpressureFilter` holds permits on worker threads, so a cap ≥ `maxThreads` can never fire (the old default of 700 was inert). 390 sheds `503 + Retry-After` when ~390 of 400 threads are busy, reserving a few to fast-serve the rejections. `0`/negative disables the filter. |
| Tomcat `maxThreads` (`server.xml`) | 400 | Capped deliberately — bumping to 600 oversubscribed this CPU-bound 16-core host (context-switch overhead beat the gain). |
| Tomcat `acceptCount` | 200 | Connection queue behind the worker pool. |

`/api/health` and `/metrics` bypass the semaphore so monitoring never sees a
false outage; `wikantik_backpressure_rejected_total` counts the shed.

**Public-surface rate limiting** (`RateLimitFilter`, `wikantik-observability`)

A two-tier per-IP sliding-window limiter (algorithm in `wikantik-http`'s
`SlidingWindowRateLimiter`) fronts the public HTTP surface, protecting the
single-host box from compute-amplification abuse. It is distinct from
backpressure: backpressure sheds by *concurrency* (in-flight threads); this sheds
by *rate* (requests/second per client IP). The client IP is the real caller —
Tomcat's `RemoteIpValve` resolves `CF-Connecting-IP` behind Cloudflare. Default-on;
it disables itself only when **all three** limits (default per-client, expensive
per-client and expensive global) are set ≤ 0.

| Setting (env var) | Default | Applies to | Why |
|---|---|---|---|
| `WIKANTIK_RATELIMIT_DEFAULT_PERCLIENT` | **25** req/s | `/api/*`, `/id/*`, `/export/*` (default tier) | Generous per-client ceiling; no global cap (the backpressure semaphore bounds the aggregate). |
| `WIKANTIK_RATELIMIT_EXPENSIVE_PERCLIENT` | **3** req/s | the expensive paths below | Tighter per-client ceiling for compute-heavy work (dense retrieval, SPARQL materialization). |
| `WIKANTIK_RATELIMIT_EXPENSIVE_GLOBAL` | **10** req/s | the expensive paths below | Single-host **global** cap across all clients — one abuser can't monopolise the retrieval/ontology CPU. |
| `WIKANTIK_RATELIMIT_EXPENSIVE_PATHS` | `/api/bundle,/api/search,/sparql` | — | CSV path prefixes routed to the expensive tier. |
| `WIKANTIK_RATELIMIT_EXEMPT_CIDRS` | *(empty)* | — | CSV IPv4 CIDRs exempt from all limits. Loopback is **always** exempt, and the exact path `/api/health` is never limited. |

On a limit hit the filter returns `429` + `Retry-After: 1`, emits a `SecurityLog`
line, and increments `wikantik_ratelimit_rejected_total{tier="default"|"expensive"}`.
The filter is ordered **after** `RequestMetricsFilter`, so rejected requests are
still counted in the request metrics.

**Database connection pool** (DBCP, in the generated `ROOT.xml`)

| Setting | Value | Why |
|---|---|---|
| `maxTotal` | 90 | Each app container may open 90, and the compose files start Postgres with `max_connections=200` so two app containers (blue/green) plus 20 spare slots for backup, exporter and migrations fit; a bare-metal or managed Postgres must allow the same (the default of 100 suits one app only). Was the throughput ceiling until per-request DB hits were cached; **PgBouncer** is the lever to grow past this. |
| `maxWaitMillis` | 5000 (5 s) | How long a request waits for a connection before failing. Cut from 10 s once the pool stopped being the bottleneck — a long wait now signals real trouble, so fail fast and free the thread. |
| `maxIdle` | 30 | Idle connections kept warm. Same value in both the container (`docker/entrypoint.sh`) and the bare-metal template (`Wikantik-context.xml.template`) — there is no dev/prod split. |

**Per-request caches** (short-TTL Caffeine; each removed a DB connection from the
hot path that caused pool exhaustion under load)

| Cache | TTL | Why |
|---|---|---|
| API-key verify (`ApiKeyService`) | 60 s | Removed 2 DB connections per authenticated MCP/tools request; `revoke()` evicts immediately so revocation stays instant. |
| User lookup (`JDBCUserDatabase.findByLoginName`) | 60 s | Removes the per-request basic-auth DB read; evicted on save/rename/delete. |

**Diagnosing concurrency stalls.** If latency climbs while CPU stays moderate,
threads are blocking on a shared resource, not computing. Capture worker-thread
state under load and look at what they wait on:

```bash
# 5 dumps a few seconds apart while a load test runs
for i in 1 2 3 4 5; do
  docker exec repo-wikantik-1 jcmd 1 Thread.print > dump_$i.txt; sleep 6
done
# count workers parked acquiring a DB connection (pool exhaustion)
grep -c 'GenericObjectPool.borrowObject' dump_3.txt
# the most-contended monitor (lock hotspot)
grep -oE 'waiting to lock <0x[0-9a-f]+>' dump_3.txt | sort | uniq -c | sort -rn | head
```

Cross-reference host CPU from jakemon's Prometheus
(`100*(1-avg(rate(node_cpu_seconds_total{instance="docker1",mode="idle"}[2m])))`).
The full diagnostic chain and methodology live in
[ScalingCharacterization.md](../developer/ScalingCharacterization.md) and
[LoadTesting.md](../developer/LoadTesting.md).

### 1.6 API write-path limits

`PageResource` (`PUT`/`POST /api/pages`) enforces two operator-tunable limits,
both set via a `wikantik-custom.properties` override — neither has a
container env var:

| Property | Default | Behavior |
|---|---|---|
| `wikantik.api.maxPageBytes` | `262144` (256 KiB) | Maximum UTF-8 byte size of a page body. A larger body is rejected before it reaches the storage layer with **413 Payload Too Large**, naming the actual size, the limit, and the property to raise it. |
| `wikantik.api.write.requireExpectedVersion` | `false` | Opt-in optimistic-concurrency guard. When `true`, a `PUT` that omits `expectedVersion` in its JSON body is rejected with **400 Bad Request** instead of silently overwriting a concurrent edit. Off by default for backward compatibility with clients that don't send it. |

### 1.7 System-page registry

`SystemPageRegistry` decides which page names count as system/template pages
(menu fragments, help pages, CSS theme pages) — write-protected from the MCP
`update_page` tool by default. Two
properties extend the defaults without a code change:

| Property | Default | Behavior |
|---|---|---|
| `wikantik.systemPages.extraPatterns` | *(empty)* | Comma-separated regexes; page names matching any of them are additionally treated as system pages, on top of the built-in set. |
| `wikantik.systemPages.mcpEditable` | `About` | Comma-separated **exact** page names that stay editable via the MCP `update_page` tool despite being system pages. An explicit empty value locks every system page against MCP writes, including `About`. Destructive operations (delete, rename) stay blocked for all system pages regardless of this setting. |

This is the mechanism behind letting MCP edit `About` (CHANGELOG 2.3.5): to
open a second page to MCP curation, add its exact name to
`wikantik.systemPages.mcpEditable`, e.g.
`wikantik.systemPages.mcpEditable = About,Welcome`.

### 1.8 Cluster taxonomy — declaration & enforcement

A cluster exists iff exactly one page declares it: `type: hub` plus a scalar
`cluster: <path>` in frontmatter. Non-hub pages may belong to one or more
clusters (`cluster:` is scalar-or-list there); the first entry is the primary
and drives breadcrumbs, JSON-LD placement, and sidebar location.

- **Duplicate-declaration enforcement ships dark.**
  `wikantik.cluster_declaration.enforcement.enabled` (`wikantik-custom.properties`
  override, in `StructuralSpinePageFilter`) defaults to **`false`**. While off,
  two hub pages can both declare the same `cluster:` path and both saves
  succeed — the conflict only shows up as a WARNING on `/admin/drift`. Turning
  it on makes a duplicate declaration a save-time **422**, so confirm
  `/admin/drift` reports zero duplicate declarations before flipping it —
  otherwise every hub page sharing that duplicate becomes un-saveable until
  one of them is renamed off the path.
- **Bulk rename:** `POST /admin/clusters/rename?from=<path>&to=<path>[&confirm=true]`
  (`AdminClusterResource`) rewrites the `cluster:` frontmatter of every member
  page. Omitting `confirm=true` (or passing `confirm=false`) returns the
  rewrite **plan** without applying it — that's the expected response, not an
  error. A `to` path another hub already declares is refused with `409`
  before any write. The same operation is available as the `rename_cluster`
  tool on `/wikantik-admin-mcp`.

### 1.9 The checkout and production are different corpora

`docs/wikantik-pages/` in the repository and the production page store are different
corpora, not two copies of one. Production holds pages the repository lacks.
`bin/remote.sh pages-push` writes the repository tree onto the remote but does not
reconcile the two, and `pages-pull` alone cannot: it only lists what the remote
holds today. (Before 2026-11-09 it also failed `Permission denied` on container-owned
pages and silently returned a partial corpus; the page-directory permissions under
"Gotchas from the first docker1 deploy" fix that.)

Production is authoritative for content; the checkout is a mirror. Derive corpus-wide
plans from the live index (the `list_clusters` and `list_pages_by_filter` tools on
`/knowledge-mcp`), never from the repository, and measure the gap with
`CorpusDivergenceCli` (in `wikantik-extract-cli`), which compares the repository corpus
with a live wiki's `/api/structure/sitemap`. It exits 2 when it refuses because the
snapshot it was given was incomplete, and 1 when divergence is found under `--check`.

### 1.9.1 Auditing access-rule readings (`AclShapeAuditCli`)

`AclShapeAuditCli` (`wikantik-extract-cli`, #104) reads every page's access rules with the one reader
(`AccessRules.read`) and prints, per page, the reading (`Rules` or `Locked` with reasons), the ACL each of the two
replaced readers enforced (old text scan, old render path), the new ACL and a `changed` flag, then a summary listing the
locked, changed and ESCAPED pages. ESCAPED (`\[{ALLOW ...}]`) is the one shape the new reader reads more openly than the
old text scan, so read that list. Exit `0` clean, `1` a page is locked, `2` a page could not be fetched (named in the
report) or the list could not be read, `64` bad usage.

```bash
CP="wikantik-extract-cli/target/classes:$(cat classpath.txt)"      # or the extract-cli jar with dependencies
# a local directory of *.md files
java -cp "$CP" com.wikantik.extractcli.AclShapeAuditCli --dir docs/wikantik-pages [--format text|json]
# a live wiki (an administrator; at most ~20 requests/s). Credentials come from the environment, never the command line:
export WIKANTIK_AUDIT_TOKEN=...                                    # bearer API key, or:
export WIKANTIK_AUDIT_USER=... WIKANTIK_AUDIT_PASSWORD=...         # HTTP Basic
java -cp "$CP" com.wikantik.extractcli.AclShapeAuditCli --url https://wiki.wikantik.com --format json
```

**Prefer `--dir` on a byte-exact copy of the corpus.** `--url` cannot see the raw file: the API returns the frontmatter
as parsed fields, which the tool re-dumps as YAML, so quoting and line layout differ and a directive inside a
frontmatter value can be invented or hidden. `--url` is also refused when it embeds `user:password@`, or is plain
`http://` to anything but localhost/127.0.0.1 (credentials would travel in the clear); an empty or nonexistent `--dir`
is `REFUSED` (exit 2) rather than a clean empty audit.

`--url` reads `GET /api/pages` then `GET /api/pages/{name}`, which returns the frontmatter as parsed fields, so the text is
rebuilt from them; a page the server itself locks is reported locked with the server's reasons. Findings and decisions
are recorded in `docs/superpowers/specs/2026-11-01-acl-shape-audit.md`.

---

### 1.10 Releasing a deleted account's login

Hard-deleting an account records its login in the `deleted_logins` table. Old content by that login shows as
"former member", and the login cannot be registered again (self-registration, admin create, SCIM create, SSO
first sign-in and rename all refuse it; matching ignores case), so a new account cannot inherit the old one's edits
and comments. Accounts deleted before this table existed (V065) have no tombstone.

To deliberately reuse a name, delete its row as the migrate/superuser role (the application role is granted only
`SELECT, INSERT` on the table):

```bash
psql -h localhost -U postgres -d wikantik -c "DELETE FROM deleted_logins WHERE login_name = 'alice';"
```

The identity cache holds the tombstone set for up to 60 seconds, so the released name may keep showing "former member"
until it refreshes (or the app restarts). Once released, the name's old content attributes to its next holder.

### 1.11 Collaborative editing (MultiEdit)

Real-time multi-user editing (design: `docs/MultiEdit.MD`, user guide: `docs/user/CollaborativeEditing.md`) ships
**dark**: `wikantik.collab.enabled` defaults to `false`. Do not turn it on for everyone until the default-on checklist
in MultiEdit.MD section 15 is ticked. To pilot it, enable it on one instance (`-Dwikantik.collab.enabled=true` or
`wikantik-custom.properties`) and restart. Turning it off again refuses new joins (503); editors already in a draft
can still publish or discard it.

**Drafts and retention.** Each page has at most one shared draft (`collab_session` and its `collab_update`,
`collab_meta_op` and `collab_snapshot` rows). A draft with unpublished changes is kept until someone publishes or
discards it, or until retention removes it. `wikantik.collab.draft.retentionDays` (default `0` = keep forever) runs at
most hourly and removes every stored draft nobody has edited for longer than that, unless people are in it. Retention
and purge never publish. Choose a value before the default flips; drafts are small, but they hold unpublished text.

**Listing and purging drafts (admin).** `GET /admin/collab/drafts` lists every stored draft, oldest edit first (session id,
page, status, creator login and display name, created and last-edit times, whether it is live, its participant count,
and whether a publish is pending). `DELETE /admin/collab/drafts/{id}`
removes one: every participant is evicted with reason `purged` and sees "An administrator removed this shared draft, including its unpublished changes"; the
answer is 204, 404 `unknown`, 423 `publish-in-progress`, or 503 `store` (the draft is kept). The delete is
CSRF-checked like every admin write. There is no admin UI for this yet (Phase 4).

```bash
source <(grep -v '^#' test.properties | sed 's/^test.user.//' | sed 's/=/="/' | sed 's/$/"/')
curl -s -u "${login}:${password}" http://localhost:8080/admin/collab/drafts | jq .
```

**Audit entries** (`/admin/audit`, target type `page`, the page name as target id, the session id in `detail`):

| Event | Category | Actor | When |
|-------|----------|-------|------|
| `collab.session.open` | CONTENT | the creator | a page's draft is created |
| `collab.join` | CONTENT | the joiner | a participant joins (detail: `participantId`) |
| `collab.publish` | CONTENT | the publisher | a publish writes a version (detail lists the contributors' author keys) |
| `collab.discard` | CONTENT | the discarder | the draft is reset to the published page |
| `collab.evict` | CONTENT | the evicted author | a participant is removed (detail: `reason`, e.g. lost edit permission) |
| `collab.purge` | ADMIN | the administrator | `DELETE /admin/collab/drafts/{id}` |
| `collab.expire` | ADMIN | system | retention removed a draft |
| `collab.orphaned` | CONTENT | system | a publish left unpublished changes and no participant with `edit`; the draft waits in the drafts list for someone with `edit` or an admin purge |

**Metrics** (`/metrics`; every labelled series is registered at 0 up front):

| Meter | Meaning |
|-------|---------|
| `wikantik_collab_push_total{result=accepted\|rebase\|rejected}` | pushes; a high `rebase` share means heavy contention, `rejected` should stay near 0 |
| `wikantik_collab_push_latency_seconds` | push latency, with a percentile histogram (alert on p95) |
| `wikantik_collab_publish_total{result=published\|unchanged\|conflict\|refused\|failed\|store}` | publishes |
| `wikantik_collab_external_merges_total` | REST/MCP/rename/watcher writes merged into a live draft |
| `wikantik_collab_resync_total` | 410 resyncs (a client fell behind the in-memory ring and reloaded) |
| `wikantik_collab_sessions_active`, `wikantik_collab_participants_active` | gauges |

**Rate limits.** `/api/collab/*` has its own per-IP bucket, `WIKANTIK_RATELIMIT_SESSION_PERCLIENT` (default 100
requests/s), on top of the per-participant `wikantik.collab.pushesPerSecond` (default 20). Several editors behind one
NAT share the per-IP bucket; size it from the load figure below. Check the Cloudflare bot and WAF rate rules for
`/api/collab/*` before enabling in prod: a typing editor sends about one push a second and holds one long-poll open.

**Load scenario.** `loadtest/collab-load.js` (k6, see `loadtest/README.md`) drives N editors over M pages against a
**local** collab-enabled deployment, never prod. First measured figure (2026-11-07; local Tomcat, single node, 15
editors and 5 listeners over 5 pages for 2 minutes): no failed or throttled pushes, client push latency p95 6.3 ms,
publish p95 44 ms, about 1.3 requests/s per editor from the script. A real editor also holds a long-poll, so budget about
2 requests/s per active editor: the default per-IP bucket of 100/s covers about 50 active editors behind one address.
One account holds at most 4 seats in a session, which bounds the script's editors per page.

### 1.12 Private clusters

A private cluster hides every page in it from everyone except administrators and the groups you name. Use it for
content that must stay out of search engines and agent retrieval, such as host pages and incident runbooks.

Settings (`wikantik-custom.properties`; both ship blank, so a fresh install is unaffected):

```properties
wikantik.access.privateClusters = home-lab-infrastructure, remote-host-management
wikantik.access.privateClusters.viewers =
```

`privateClusters` lists cluster paths. `privateClusters.viewers` lists groups allowed in addition to Admin.

- A page is private when any of its `cluster:` memberships is a listed cluster or a sub-cluster of one. The cluster's
  hub page is private too. The cluster comes from the page's stored frontmatter, so a new page is private from its
  first save.
- Every page action (view, edit, comment, rename, delete, upload) needs Admin or a viewer group. The rule sits in
  `DefaultAuthorizationManager` (gate class `com.wikantik.auth.PrivateClusterGate`), so it applies on every surface.
- A page's own `[{ALLOW ...}]` rules can only narrow access further. They cannot re-open a private page.
- Public pages that link to a private page keep the link. Readers outside the viewer set get a 404 on it.

**After changing either setting:** restart Tomcat (the lists are read at startup), then rebuild the ontology so pages
that became private leave the public SPARQL/export store:

```bash
source <(grep -v '^#' test.properties | sed 's/^test.user.//' | sed 's/=/="/' | sed 's/$/"/')
curl -s -u "${login}:${password}" -X POST http://localhost:8080/admin/ontology/rebuild
curl -s -u "${login}:${password}" http://localhost:8080/admin/ontology/status | jq .
```

**Consequences.**

- The admin MCP (`/wikantik-admin-mcp`) bypasses page permissions, so writers such as jakemon's runbook publisher keep
  working, and an admin can still read the pages there.
- The knowledge MCP and every public surface hide private pages from callers who are not viewers: pages, `?format=`,
  search, sitemap and news sitemap, feeds, `/api/changes`, the Page Graph, structure, ontology/SPARQL, bundle and
  briefing.
- Page history and diff follow the cluster of the **latest** version. A page moved out of a private cluster exposes
  its older versions.

**Verify as anonymous** (no credentials; replace the host and page names):

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://wiki.wikantik.com/wiki/<PrivatePage>          # expect 404
curl -s -o /dev/null -w '%{http_code}\n' 'https://wiki.wikantik.com/wiki/<PrivatePage>?format=md'  # expect 404
curl -s https://wiki.wikantik.com/sitemap.xml | grep -c 'Incident'                                   # expect 0 (use a name from your private clusters)
```

### 1.13 Content dates backfill

The sitemap `<lastmod>`, the news sitemap window and JSON-LD `dateModified` use a **content-changed date**, stored in
`page_content_dates` (migration `V072`), not the save time. A save advances it only when the body changes
substantially: the word-level difference (added plus removed words) reaches `min(minPercent of the old word count,
minWords)`, or the page gains a heading. Small edits accumulate against the last baseline. Frontmatter-only edits
never count. Feeds, ETags and `/api/changes` keep the real save time. Rule: `com.wikantik.seo.ContentChangeRule`.

Settings: `wikantik.seo.contentChange.minPercent` (default `5`) and `wikantik.seo.contentChange.minWords`
(default `100`).

The table starts empty. Until a page has a row, its date falls back to its save time. After the first deploy that
carries `V072`, run the backfill once; it replays each page's version history oldest to newest with the same rule:

```bash
source <(grep -v '^#' test.properties | sed 's/^test.user.//' | sed 's/=/="/' | sed 's/$/"/')
curl -s -u "${login}:${password}" -X POST 'http://localhost:8080/admin/seo/content-dates/backfill?force=false'
curl -s -u "${login}:${password}" http://localhost:8080/admin/seo/content-dates/status | jq .
```

`POST` answers 202 and runs in the background; a second `POST` during a run answers 409. Status reports `state`
(`idle`, `running`, `done`, `failed`), `total`, `done`, `failed` and `startedAt`. Without `force`, pages that already
have a date are skipped, so an interrupted run can be started again. `force=true` recomputes every page.

**Verify:** `https://wiki.wikantik.com/sitemap.xml` should show varied `<lastmod>` dates instead of a few shared ones.

### 1.14 Enabling work management

Work management (projects, a board, epics/stories/tasks, comments and history, at `/work`) is off by default.

The user-facing walkthrough (first product, project, board, change, deployment, agent) is [WorkManagement.md](../user/WorkManagement.md); the Work home links to it.

1. Set `wikantik.work.enabled=true` in `wikantik-custom.properties` and restart. `/api/capabilities` then reports `"work": true`.
2. Migration `V074__work_management_core.sql` is applied by `bin/db/migrate.sh` like any other (`bin/redeploy.sh` runs it).
3. An Admin creates the first product at `/work/products` and the first project at `/work` ("New project"), then adds members under the project's Settings tab. Only members and Admins see a project; everyone else gets "Not found".

**Before deploying the release that carries the small-team work features (V084 to V095, no V093),** run the checks in [section 1.22](#122-before-deploying-the-work-management-release): reserved project keys, agent roles, the `work_event` rewrite, open transactions, and what is on or off once deployed. Migration `V084` (item type and labels) is applied by `bin/db/migrate.sh` as usual.

To turn it off, set the property back to `false` (or remove it) and restart: `/api/work/*` returns 404 and the navigation entry disappears. The data is kept, and returns when the flag is turned back on.

### 1.15 Agents and work queues

An agent is a registered identity (a coding agent, for instance) that takes work from a queue, claims it, and hands it on. Only an Admin creates queues and registers agents, and only an Admin sees logins and key ids. This needs work management on (section 1.14); migrations `V076`, `V077` and `V078` are applied by `bin/db/migrate.sh` (`bin/redeploy.sh` runs it).

**Create a queue.** Open `/work/agents` (Admin only; "Agents & queues" on the Work home) and choose "New queue": a key, a name and an optional description. The key must match `^[a-z][a-z0-9-]{1,29}$`: it starts with a lower-case letter, then letters, digits and hyphens, 2 to 30 characters in all (`2fa` and `-ops` are refused, `ops-2` is fine). Items are put in a queue from the item form or the item page's Assignee control ("Queue · name"); a queue is one assignment target, so an item is for a person or a queue, never both. Work in a queue is `ready` or `review` until an agent claims it: an unclaimed item in a queue cannot be `in_progress` (a move, edit or hand-off that would make it so is refused with "Work in a queue is ready or in review until an agent claims it."; the board's In progress column and the hand-off form do not offer it).

**Edit or retire a queue.** On `/work/agents`, "Edit" changes a queue's name and description (its key never changes) and "Retire" ends it. A retired queue is no longer offered when assigning an item or registering an agent, but nothing already in it is touched: items stay in the queue, stay claimable by the agents that already serve it, and keep their history. To stop agents taking that work, move the items or remove the queue from the agent.

**Register an agent and copy its token.** A lead of any project, or a wiki administrator, registers agents. On `/work/agents` choose "Register agent": a name (for example `codex@docker2`; it must match `^[a-z0-9][a-z0-9._-]{0,39}(@[a-z0-9][a-z0-9.-]{0,39})?$`, so lower case, up to 40 characters before an optional `@host` of up to 40 more), optional vendor and runtime, and the queues it serves. **Whoever registers the agent is its sponsor**: the person who stands behind what it does. The page then shows the agent's token **once**; copy it into the agent's environment before choosing "Done", because only its hash is stored and the page forgets it. The token starts with `wka_`, is not an API key, and works on `/api/work/*` and `/work-mcp` and nowhere else. Treat it as a secret. To get another, use "Rotate key": the old token stops working on the very next request, the new one is shown once, and claims the agent holds are untouched. "Retire" ends an agent for good: its token is revoked and every claim it holds is released with the reason `agent retired`. Rotating and retiring are for the agent's sponsor or an administrator, and each asks first.

**The sponsor is a ceiling, never a source.** An agent has only what it was given (membership of a project, a role there, queues), and it can never do or see more than its sponsor could at that moment. This is looked up on every request, not copied: if the sponsor is demoted to viewer in a project the agent is read-only there; if the sponsor is removed from the project the agent gets the same 404 as a stranger, though its member row stays; when the sponsor's standing comes back the agent works again with nothing re-entered. A sponsor who is a wiki administrator limits nothing. An agent with no sponsor, or whose sponsor's account no longer exists, is suspended everywhere: its token still verifies, and it is no actor (REST 401 `Invalid API key`; on `/work-mcp` every tool answers "This agent has no sponsor or was retired, so it can do nothing. A wiki admin or a project lead must take it over."). The Agents page shows "Suspended: no sponsor" or "Suspended: its sponsor no longer has an account", and a project's member list shows "No effect: …" beside an agent row that currently does nothing. If the user directory cannot be read, agent requests answer 503 ("Service temporarily unavailable"; on `/work-mcp`, "Work is unavailable right now.") and nothing changes: retry.

**Edit an agent.** "Edit" on `/work/agents` changes an agent's name (renaming is allowed and is audited as `renamed from <old>`), vendor, runtime and the queues it serves. It is for the agent's sponsor while they lead a project, or an administrator. The REST update (`PATCH /api/work/agents/{id}`) is partial: a field you leave out is unchanged. Taking a queue away from an agent does not touch claims it already holds; it only stops new work from that queue being offered. Queues themselves are created, renamed and retired by administrators only.

**Changing an agent's sponsor.** Nobody can make another person a sponsor; the person taking over does it themselves. A sponsor hands an agent on with "Release sponsorship" (`DELETE /api/work/agents/{id}/sponsor`): the agent is suspended and every claim it holds is released. Then a lead of a project the agent is in, or an administrator, chooses "Take over" (`PUT /api/work/agents/{id}/sponsor`). An administrator may take over any agent at any time; a lead may only take over an agent with no sponsor (released, or the sponsor's account is gone), otherwise the answer is 403 "This agent has a sponsor. Ask them to release it, or ask a wiki administrator." After a takeover the agent keeps its token and its member rows, and has access only where its new sponsor does; claims outside the new sponsor's reach are released in the same step. Every sponsor an agent has had is kept (`work_agent_sponsor_history`), so a past action can be tied to who stood behind the agent then. **If a sponsor's account is deleted** nothing needs doing at that moment: the agent is suspended by the next request and its claims are ended by the claim sweeper within a minute (reason `sponsor access removed`); have a lead or an administrator take it over.

**Upgrading from 2.5.23 with registered agents.** Migration `V080` drops the link between agents and API keys. Before upgrading a deployment that has phase 2 agents, retire them or revoke their keys: afterwards a key that was an agent's is an ordinary personal `work` key that acts as its owner. After the upgrade each surviving agent has no sponsor and no token: an administrator takes it over and rotates it to issue a `wka_` token. Rolling back to 2.5.23 after `V080` has run leaves that version's agent registry broken (it reads the dropped column): its Agents page and agent registration fail until you roll forward again. Projects, boards and items are unaffected.

**Admit the agent to a project.** An agent sees and does nothing in a project until it is a member: under the project's Settings tab, add the agent as `viewer` (reads) or `member` (reads and claims, comments, edits and hands off). An agent is never a `lead`, never an administrator, and gains no access from its sponsor or any group: the sponsor only limits it. Changing an agent member to `viewer` or removing it releases every claim it holds in that project (reason `access removed`) and the items return to their queue. Removing a **person**, or making them a viewer, also releases the claims of the agents they sponsor in that project when they are left with less than `member` standing there (reason `sponsor access removed`); the members list says so. Archiving the project releases every claim in it the same way, in the archive's own transaction (reason `project archived`, recorded as the archiver's action); the holder's next call on the item is refused as archived, and the archive confirmation says so. An agent may not move an item out of `draft`: a person moves a draft to Ready.

**When an item is claimable.** An agent can claim an item when it is a member of the item's project, serves the item's queue, and the item is `ready` or `review`, unclaimed and not blocked by an open item. The board shows such items as "Available to agents". A claim moves a `ready` item to In progress (a `review` item stays in review) and shows the agent and the time on the card ("name · until 14:05") and on the item page. The agent finishes by handing the item to a queue or a person with a note (hand-off), or releases it. Every ending of a claim is in the log: a release, a hand-off, a move or reassignment by someone else, losing access, retirement, an archive, or an expiry.

**Claim expiry and the sweep.** A claim lasts `wikantik.work.claim.expiryMinutes` minutes (default 240, allowed 1 to 10080; an invalid value is logged and replaced by 240). The agent renews by claiming the item again, which restarts the clock. A background pass (`WorkClaimSweeper`, every 60 seconds) returns lapsed claims to their queue and logs a `claim_expired` event. To change the lifetime, set `wikantik.work.claim.expiryMinutes` in `wikantik-custom.properties` and restart; the value is read at startup. The generated reference lists the key ([ConfigurationReference.md](../ConfigurationReference.md)).

**Reading the log.** `/work/log` ("Assignments and claims") lists, newest first, every assignment, hand-off, status change, claim, renewal, release, expiry and membership change in the projects you can see; `/work/<PROJECT>/log` (the project's "Assignments and claims" tab) shows one project. Each line names who did it (agents wear an "agent" badge) and ends with the time. How to read them:

- *assigned this to Queue · name* / *assigned this to person*: an item was put in a queue or given to a person.
- *claimed this (ready → in progress) · until 14:05*: an agent took it. *renewed its claim*: the same agent claimed it again; runs of renewals fold into one line unless you choose "Show every renewal".
- *handed this to name: in progress → review*: a hand-off, with the hand-off note under it.
- *released name's claim*: a deliberate release, with the person's note. *moved this item, ending name's claim*, *reassigned this item, ending …*, *removed name's access to this project, ending its claim*, *retired name, ending its claim* and *archived this project, ending name's claim* are consequences of someone else's action, not releases.
- *claim by name expired*: nobody renewed it; the item went back to its queue. An expiry is a system event (the row names the agent whose claim lapsed), so it is listed whatever the "Who" filter: under People, Agents and All alike.

Items waiting on a person show on the Work home under "Waiting on you", with who handed them over and the note.

**Autonomy levels.** Every item has an effective level that decides what an agent may do to it without a person. People are never restricted by it.

| Level | An agent may |
|---|---|
| `supervised` | Work the item and review changes. A person approves it as ready, merges and closes. |
| `delegated` (the default) | Also merge a change it reviewed and approved, and close the item. A person approves work as ready. |
| `autonomous` | Also approve work as ready (move it out of draft or refining). Each item an agent closes waits for a person to acknowledge it. |

The level is the item's own "Autonomy" field, else its story's or epic's, else the project's default (Settings tab); the product's ceiling (Products page, Admin only, default `delegated`) then caps it and never raises it. The item page states the effective level under the Policy fields. A member may make an item stricter; making it looser, and setting "Allow direct" or "Done means", takes a project lead; an agent sets none of them. A change of level applies to the next request: lowering an epic to `supervised` refuses an agent's next merge or close under it.

Two rules hold at every level and cannot be configured: an agent never reviews or merges a change it opened or put a commit on, and an item cannot be done while one of its changes is open or in review. Moving an item under another epic or to another product where agents may do more is a loosening too and takes a lead; a member may name a stricter level but not the one the item already inherits.

**Changes.** A change is a branch of work on an item, against the product the item targets (an item with no product has none). The item page's "Changes" panel lists them and lets a member open one, ask for a review, approve or send it back, record the merge, or abandon it; agents do the same over `/work-mcp` (`open_change`, `update_change`, `review_change`, `merge_change`) or `/api/work/changes/*`. Wikantik records what it is told; it does not talk to the code host and cannot stop a `git push`, so match the level with branch protection there.

- An approval is for the commit the change was at. A new commit clears it; an agent may merge only while its approval stands on the current commit, and the merge may produce a squash or merge commit.
- An agent merges only when its own approval stands on the current commit. A person may merge any change; the record says whether it was merged after review, without review, or directly.
- "Record a merged change" opens and merges in one step, for work that went straight to the base branch. An agent may do this only where a lead set "Allow direct" on the item or its epic, and never at `supervised`.
- A reviewing agent must hold the item: the author hands it to the reviewer queue with status `review`, the reviewer claims it, reviews, merges and closes (at `delegated`), or hands it to a person (at `supervised`).

**Done without you.** An item an agent closes at the `autonomous` level is flagged. It shows on the Work home and the project board under "Done without you" for the project's leads and for administrators, and on the item page, until a member of the project chooses "Acknowledge" (`POST /api/work/items/{key}/acknowledge`; an agent cannot). Reopening the item clears the flag. To let agents work an epic end to end, a lead sets the epic's Autonomy to `autonomous` and an administrator raises the product's ceiling to `autonomous`; without both, the ceiling holds the level at `delegated`.

**Metric.** `wikantik_work_gates_total{gate,outcome}` counts each gate an agent meets (`approve`, `close`, `review`, `merge`, `direct`, `deploy`; `allowed` or `refused`). It carries no project, product or item label.

### 1.16 Deployments, the deploy gate and the incident path

A deployment is one product version going to an environment (`production` unless named), carrying the items it ships. It lives on `/work/deployments` (linked from the Work home), `/api/work/deployments/*` and three `/work-mcp` tools (`request_deployment`, `get_deployment`, `update_deployment`).

**States.** `requested`, `approved`, `running`, then `verified` or `failed`; a verified or failed one can be marked `rolled_back`. One that is not running yet can be `rejected`: whoever requested it withdraws it, or someone who could approve it turns it down, and rejecting an approved one takes the approval back. It only moves forward: retry a failed or rejected deployment as a new one. Marking it verified needs the health and smoke-test output as evidence, which is stored and shown as plain text.

**Who may do what.**

| Step | Who |
|---|---|
| Request | A member (person or agent) of every project the deployment carries an item from. Every item must target the product and be `ready` or later (not a draft, not in refining, not cancelled). |
| Reject or withdraw | Whoever requested it, or anyone who may approve it; only before it is running. |
| Approve, product gate `human` (the default) | A wiki administrator, or a person who is lead of every carried project. Never an agent. |
| Approve, product gate `agent` | Also any member of every carried project, including the agent that requested it. |
| Mark running, verified, failed, rolled back | A member of every carried project, or an administrator. |

The gate is set per product on the Products page (Admin). Autonomy never opens it: under a `human` gate an agent can only request, inside an `autonomous` epic too. Deployments waiting for your approval are listed on the Work home.

**What a viewer sees.** A deployment belongs to a product, not a project, so it is seen through the items it carries. Someone who belongs to one carried project sees the deployment with that project's items only, and no count of the rest; someone who belongs to none gets the same "not found" as for a deployment that does not exist. A partial viewer can still tell that the deployment carries something they cannot see (they are told they may not approve or run it), and notes and evidence are free text written by the people running it.

**Done means in production.** A lead can set an epic's "Done means" to "In production". Its stories and tasks then cannot be closed, by anyone, until a deployment to `production` that carried them is verified (and not rolled back since), and was verified after the item's last merged change; the refusal is `awaiting_deployment`. A verified deployment to any other environment ships nothing. Moving such an item out of the epic (to another epic, or to none) takes a project lead, like any other loosening, and an agent can never do it. Other epics close at merged, as before. Either way an item page shows "Shipped in" with the verified deployments that carried it, and its history gains "shipped this in …".

**The deploy-script check.** `bin/work-deploy-gate.sh <deployment-id> <version>` asks `GET /api/work/deployments/{id}/gate?version=` and exits `0` only for a clear yes: the deployment exists, the credential can see it, it is for that version and for the environment being deployed to, and it is approved or already running. It exits `1` when the answer is no and `2` when it could not ask (a missing variable, a timeout, a status other than 200, an answer it cannot read). It prints one line and never the token.

- `WORK_API_URL`: the wiki's base URL. `WORK_API_TOKEN`: a `work` API key or a work agent's token whose owner or agent can see the deployment. `WORK_GATE_TIMEOUT`: seconds to wait, default 10. `WORK_DEPLOYMENT_ENVIRONMENT`: where this deploy goes, default `production`; a deployment requested for another environment is refused.
- The check is opt-in. Set `WORK_DEPLOYMENT_ID` and `bin/deploy-release.sh X.Y.Z` asks before it pulls anything and stops on anything but a yes. `bin/remote.sh deploy` always asks too, about the version it is actually about to ship (`bin/work-deploy-check.sh`): the tag with `--pull`, the image's own version label with `--skip-build`, the version in `pom.xml` for a local build. If it cannot tell the version it refuses, and if you also set `WORK_DEPLOYMENT_VERSION` and it is not the version being shipped it refuses. An image built locally carries no release label, so it cannot pass with `--skip-build`. With `WORK_DEPLOYMENT_ID` unset both scripts behave exactly as before, so an outage of work management never blocks a deploy that did not ask for the check.

**The incident path.** This is the one fully autonomous path, and it exists only where someone sets it up:

1. An administrator sets the product's autonomy ceiling to `autonomous` and, if agents are to release without a person, its deploy gate to `agent`.
2. A lead creates a standing epic (for example "Production incidents") with Autonomy `autonomous` and Done means "In production".
3. An on-call agent, admitted to the project, files a story under that epic (`create_item` with `parentKey`), approves it as ready, claims it, opens a change and hands it to a reviewer agent; the reviewer approves and merges; either requests a deployment carrying the story; it is approved (by the agent where the gate allows, else by a person), run and verified with evidence; the story is then closed.
4. Every story closed this way waits under "Done without you" until a person acknowledges it.

Nothing in Wikantik receives an alert: wiring a jakemon alert to an on-call agent belongs to the agent runtime, which is not built. This path is what that agent will use.

**Metric.** `wikantik_work_deployments_total{state}` counts deployments by the state they reached. No product label.

**Security log and metrics.** Grep the `SecurityLog` (where it is written is set in [LoggingConfig.md](LoggingConfig.md)) for:

- `MCP_WRITE tool=... action=... target=... author=...`: a write made through `/work-mcp` (claim, create, comment, update, hand-off, release), authored by the agent's name.
- `MCP_WORK_REFUSED tool=... item=... agent=... kind=...`: a write refused; `kind` is `needs_key`, `not_found`, `denied`, `validation`, or a conflict reason such as `stale` or `not_claimable`. A burst from one agent means it is misbehaving or misconfigured.
- `Work API access denied: invalid key, ip=...` and `Work API access denied: key id=... scope=... does not cover work, ip=...`: a bad key or a key of the wrong scope on `/api/work/*`.

Metrics on `/metrics` (instance-wide, no project, item or agent labels): `wikantik_work_claims_total{outcome}` with outcomes `claimed`, `renewed`, `refused`, `released` and `expired`, and the gauge `wikantik_work_claims_active`, plus the gauge `wikantik_work_sweeper_alive` (1 while the claim sweeper thread runs, 0 when it failed to start or has died; it is absent when work is off). A 0 means no claim will expire until the next restart: the log carries one ERROR ("work claim sweeper stopped — claims will not expire until restart", or "work claim sweeper failed to start" at startup); alert on it and restart (a normal shutdown does not set it). `released` counts every ending that is not an expiry, including the ones a move or a retirement causes, so it matches the log. The sweeper does two things each minute: it expires lapsed claims, and it ends claims whose holder's sponsor lost standing through a change work management was not told about (a wiki group, the administrator role, a deleted account), with the reason `sponsor access removed`. If the user directory does not answer during that second step, those claims are left as they are and one WARN is logged per outage.

**Admin audit trail.** Registry changes are written to the admin audit (`/admin/audit`, category Admin, outcome Success): `work.queue.create`, `work.queue.update`, `work.queue.retire`, `work.agent.register`, `work.agent.update` (detail `renamed from <old>` on a rename), `work.agent.rotate_key`, `work.agent.retire`, `work.agent.takeover` and `work.agent.sponsor_released`. The actor is the person who did it; the target is the queue key or agent name; the entry never holds a token. A failed audit write is logged and never undoes the change.

**Troubleshooting.**

- An agent gets 403 `{"error":"Access denied"}` on `/work-mcp` (401 `{"error":"Invalid API key"}` on `/api/work/*`): its token is unknown, malformed or revoked (rotated away, or the agent was retired). The filter refuses it before any tool runs. A token that **verifies** but has no actor behind it, because the agent has no sponsor or its sponsor's account is gone, gets REST 401 and, on `/work-mcp`, the tool answer "This agent has no sponsor or was retired, so it can do nothing. A wiki admin or a project lead must take it over." Check the agent's status on `/work/agents`; rotate to issue a fresh token, or take the agent over. A personal API key of another scope gets 403 "Key not authorized for work" on `/api/work/*`. `/work-mcp` ignores `mcp.access.allowUnrestricted` and the CIDR list on purpose.
- 429 `{"error":"Rate limit exceeded"}` with `Retry-After: 1`: one credential (an agent token or a personal `work` key) made more than `wikantik.work.api.rateLimit.perKey` requests in a second on `/api/work/*` (default 20; 0 turns it off). `/work-mcp` has its own per-credential limit (`mcp.ratelimit.perClient`).
- A database or user-directory outage answers **503** ("Service temporarily unavailable" on `/api/work/*`; "Work is unavailable right now." from a tool) rather than 401/403, and the failure is never cached: the agent should retry, and the same token works as soon as the service is back. A 401 or 403 therefore always means the credential or the agent behind it is refused.
- "This MCP session belongs to another API key" (403) on `/work-mcp`: one session serves one credential (an agent's token, or a personal key). The first to use a session id keeps it; a client that swaps credentials must open a new session (`initialize` again). The binding is dropped after 2 hours idle or on `DELETE`.
- `not_claimable: ...`: the message says why: another agent holds it (and until when), it is not ready or in review, it is blocked, or it is not in a queue the agent serves. Add the queue to the agent (Edit on `/work/agents`) or fix the item.
- Agents do not see an item at all (`Not found.`): the agent is not a member of the project, or its sponsor is not (the member list then shows "No effect: its sponsor is not a member of this project" beside the agent).
- A claim is stuck (the agent died and the expiry is hours away): any project member who can edit items (a `member` or `lead`; a `viewer` cannot) opens the item and chooses "Release claim"; the item goes back to its queue. An agent can release only its own claim.
- "A person moves a draft forward.": an agent tried to move a draft to another status. A person moves it to Ready. (An agent that tries to cancel a draft gets "A person cancels or moves a draft.") Agents create items as `draft` and a person moves them forward. (A person's own new task or story starts at `ready`.)
- "Work in a queue is ready or in review until an agent claims it." (400, field `status`): something tried to make an unclaimed queued item `in_progress`. Claim it, or hand it to a person.
- A hand-off or edit is refused as `stale`: the item changed; the agent re-reads it and retries.

**Running the integration tests after a change.** The IT modules resolve the WAR from `~/.m2`, not from `target/`. After changing code, run `mvn install -DskipTests` before `bin/run-tests.sh --module <m>`, or the suite runs the old WAR and fails in confusing ways. (`bin/run-tests.sh --parallel 4` builds first.)

### 1.17 Work notifications: email and webhooks

Work notifications fill each person's inbox (`/work/inbox`) from the event log, once every `wikantik.work.notify.intervalSeconds` (default 60). The inbox is on whenever work management is. Email and webhooks are separate switches, both off by default. Only the new assignee hears of an assignment, watchers hear of hand-offs, a mention beats a watch, and nobody hears of their own action. The first run starts from the newest existing event, so enabling notifications never notifies history.

**Before deploying V086 and V087,** run the checks in [section 1.22](#122-before-deploying-the-work-management-release) (the reserved keys `INBOX` and `FIND`, and the one-time rewrite of `work_event` that V086 makes to add the `tx` column). V087 adds one table (`work_saved_filter`) and is plain DDL applied by `bin/db/migrate.sh`.

**Keys** (all in `wikantik-custom.properties`; defaults and detail in the generated configuration reference):

| Key | Default | Meaning |
|---|---|---|
| `wikantik.work.notify.intervalSeconds` | `60` | Seconds between dispatcher runs (1 to 3600). |
| `wikantik.work.notify.retentionDays` | `180` | Days a notification is kept, read or not; the dispatcher deletes older ones (and old `work_notify_skipped` rows) in bounded batches, about daily. `0` keeps them for ever; never less than 3 days in effect (the e-mail window is 48 h); outside 0 to 36500 is logged and replaced by 180. |
| `wikantik.work.notify.baseUrl` | blank | Absolute base URL for links; blank falls back to `wikantik.baseURL`. Email stays off (with a WARN) when both are blank. |
| `wikantik.work.notify.email.enabled` | `false` | Mail notifications through the wiki's existing mail settings. |
| `wikantik.work.notify.email.detail` | `summary` | `summary` sends key, title, who did what and a link; `full` adds comment text (cut at 500 characters) to mail. |
| `wikantik.work.notify.email.intervalMinutes` | `5` | Minutes between email runs. |
| `wikantik.work.notify.email.dailyHour` | `8` | Hour (server time zone) after which a daily digest is sent. |
| `wikantik.work.notify.webhooks.enabled` | `false` | Whether leads may add webhooks and whether they are delivered. |

**Email.** Configure mail first ([SendingEmailFromTheWiki](SendingEmailFromTheWiki.md)), set `wikantik.work.notify.baseUrl` or `wikantik.baseURL`, then set `wikantik.work.notify.email.enabled=true`. Each person chooses each, daily or off in their inbox preferences; agents are never mailed. Only notices from the last 48 hours are mailed, so turning it on sends no history. Delivery is at least once: a crash between sending and recording can repeat one message. `summary` is the default because the relay is outside the wiki's control.

**Webhooks.** Set `wikantik.work.notify.webhooks.enabled=true`. A webhook address must be https and passes the egress guard on save, at every delivery and at every redirect hop: addresses that resolve to loopback, private, link-local, multicast or unique-local ranges are refused unless `-Dwikantik.connectors.egress.allowPrivate=true` is set (which also opens connectors to private addresses). The host is resolved once by the check and again at connect, the same posture as connector fetches. A webhook that fails for 24 hours is switched off and its lead is told in the inbox. A webhook pauses while its owner is not a lead of the project. When a webhook resumes (flag back on, re-enabled, owner a lead again, taken over) it starts from the newest event and sends no backlog.

**Run notifications on one node.** With more than one node, each would send each event.

**Monitoring.** `wikantik_work_dispatcher_alive` is 1 while the dispatcher thread runs; 0 means notifications have stopped (the cause is in the log at ERROR). `wikantik_work_notifications_total{channel,outcome}` counts inbox, email and webhook outcomes. `wikantik_work_notify_skipped_total` (no labels) counts events the dispatcher gave up on: **when it moves, read `work_notify_skipped`** (`SELECT event_id, error_class, error_message, skipped_at FROM work_notify_skipped ORDER BY skipped_at DESC;`, and the ERROR log line with the event id and type). The event itself is fine in `work_event`; fix the cause (a bug or unexpected data) in a release, since a skipped event is never re-notified. Alert on any increase.

**A bad event is skipped, not retried for ever.** A batch that fails is retried one event per transaction; an event that still fails with a non-transient error (not a connection, timeout, pool or database-unavailable error, which are always retried) is recorded in `work_notify_skipped`, logged at ERROR and counted, and the cursor moves past it. Webhooks keep their own cursors. A repeating `Work notification … step failed; the next cycle will try again` WARN still means a transient fault (database or pool), not a skipped event. **Retention.** Notifications and skipped records older than `wikantik.work.notify.retentionDays` are deleted as above; work records and history never are.

**A transaction left open delays dispatch.** The dispatcher only reads events older than the oldest open transaction anywhere in the database (`tx < pg_snapshot_xmin(pg_current_snapshot())`), so a long-running or `idle in transaction` session pauses notifications until it ends. Nothing is lost. Find it: `SELECT pid, state, xact_start, query FROM pg_stat_activity WHERE state = 'idle in transaction' ORDER BY xact_start;`.

**After a restore.** A restore into the same PostgreSQL cluster (what `restore.sh` does on the instance's own database) needs nothing. A restore into a **new** cluster (`bin/dr-restore.sh` onto a fresh host, a cloud move, a dump-and-restore upgrade) stops all notifications silently until the restored transaction ids are rebased: follow [BackupAndRecovery section 5.3](BackupAndRecovery.md#53-work-notifications-after-a-restore-into-a-new-cluster) before starting the app. (An earlier version of this page reset the cursors to the newest restored event; that does not work for a new cluster.)

### 1.18 Work attachments

Items and comments take file attachments (`/api/work/items/{key}/attachments`; the upload is `multipart/form-data`, the file in the part `file`). Schema V088 (`work_attachment`, `work_attachment_blob`); apply it with `bin/db/migrate.sh` as usual.

| Key | Default | Meaning |
|---|---|---|
| `wikantik.work.attachments.maxBytes` | `10485760` | Largest single file, in bytes (1 to 104857600; outside that range is logged and replaced by the default). Larger uploads get 413. |
| `wikantik.work.attachments.maxItemBytes` | `52428800` | Largest total of live attachments on one item; a value below the file limit is raised to it (logged). Over it is 413. |
| `wikantik.work.attachments.reporterItemBytes` | `10485760` | Most a person who only reports may upload to one of their own requests, **counting files they later removed** (no room back). Over it is 413 `reason: reporter_full`. Below 1 is replaced by the default, above `maxItemBytes` by `maxItemBytes` (logged). |

- **The bytes live in PostgreSQL**, so they are in every database backup and the database grows with attachments. `SELECT pg_size_pretty(pg_total_relation_size('work_attachment_blob'));` shows their size.
- **Removal deletes the bytes** (the metadata row and the activity stay), but the disk space comes back through autovacuum (the data is TOAST storage), not at once.
- **Memory and temp space.** An upload holds up to the per-file limit in JVM heap (a few copies while it is read and stored), and the container spools a multipart request to Tomcat's temp directory up to the 100 MB `<multipart-config>` ceiling on `WorkItemResource` in `web.xml`, so keep `maxBytes` well below it. A download is streamed from the database in 256 KiB pieces, so its heap use does not grow with the file. The upload is bounded by `maxBytes` and the per-credential rate limit.
- **Serving.** Only PNG, JPEG, GIF and WebP are shown inline; everything else is forced to download. See [Security](Security.md#work-attachments).
- **No total cap.** The limits are per file and per item (and a reporter's own share of an item): there is no cap per person or for the whole wiki, and outside reporters (section 1.21) can attach up to their share to every item they file, up to the daily filing cap. Granting `reporter` to a broad group therefore also grants database (and backup) space; removing the reporter row stops it.

### 1.19 Work code-host hook

Lets a product's code host (GitHub, or anything that can post the generic format) tell the wiki about pushes, pull requests and approvals, so change records fill themselves in. Receive only: the wiki never calls the code host and holds no token for it. Schema V089 (`work_product_hook`, `work_codehost_*`, columns on `work_change`); apply it with `bin/db/migrate.sh` as usual.

| Key | Default | Meaning |
|---|---|---|
| `wikantik.work.codehost.enabled` | `false` | Master switch for the inbound endpoint. Off, `/api/work/hooks/*` answers the same 404 as an unknown hook. `/api/capabilities` reports `workCodeHost` (work and this flag). |
| `wikantik.work.codehost.maxBodyBytes` | `1048576` | Largest body accepted (clamped to at least 1024), checked before the signature (a declared oversize is refused without reading). A larger delivery is 413. |

**Turn it on.** 1. Set `wikantik.work.enabled` and `wikantik.work.codehost.enabled` to `true` and restart. 2. As a **wiki admin**, open `/work/products`, choose **Turn on** next to the product's code-host line (or `POST /api/work/products/{key}/hook`). The dialog (or the response) gives the **URL** and the **secret** once: copy both now, they are not shown again. Only a wiki admin can do this; a project lead cannot. 3. In GitHub, add a webhook to the repository: **Payload URL** `https://<wiki host>/api/work/hooks/<product key>/github`, **Content type `application/json`** (a form-encoded hook shows red at GitHub with 415), **Secret** the secret, and under individual events choose **Pushes**, **Pull requests** and **Pull request reviews**. GitHub sends a `ping` straight away: the wiki answers 204 and the product's line shows it as the last delivery. If the product has a repository URL (`repoUrl`) it should end in `owner/name`: a delivery for another repository is ignored (a product with none accepts any). Items need to target the product, and the item key goes in the branch name, pull request title or commit message.

**Rotate and turn off.** **New secret** (or `POST` again) issues a new secret and the old one stops working at once; update the hook at GitHub. **Turn off** (`DELETE`) refuses every delivery with the identical 404 until it is turned on again. Both are audited (`work.product.hook.*`) and appear in the product's history, without the secret.

**Read the signals.** One INFO line per delivery from `com.wikantik.rest.WorkHookResource`: `work codehost delivery product=<key> format=<f> event=<e> delivery=<id> outcome=<accepted|rejected|ignored> applied=<n> duplicate=<n> ignored=<n>`; never a body, signature or secret. Refusals before the signature verifies are logged at DEBUG only. The counter `wikantik_work_codehost_events_total{kind,outcome}` (outcome `rejected`, kind `delivery`, counts refused deliveries) and `wikantik_work_codehost_rejected_total{reason}` (`too_large`, `no_signature`, `signature`, `form_encoded`, `unparseable`, `untimed`; no product label; an unknown product, no hook and a wrong signature are all `signature`) say why. A rising `signature` rate is probing or a wrong secret; `form_encoded`, `unparseable` and `untimed` come only from a holder of the secret and mean a broken integration (those keep their WARN/INFO lines). Status codes at the code host: **204** accepted (also a ping, an event that does nothing, and a body that is not an event object); **404** the signature, secret, URL or switch is wrong (deliberately never more specific); **413** the body is over `maxBodyBytes` (a very large push can be: raise the key, the body is held in memory before it is checked); **415** a verified delivery was form-encoded (set the content type to JSON); **503** work or the database was unavailable (redeliver from GitHub's Recent Deliveries: re-applying a delivery changes nothing).

**Attribution.** A push is attributed to the pusher the host asserts (GitHub's `sender.login`, or `actor` in the generic format), never to a commit's author or address; a generic sender must send `actor` on a push. Pushes recorded before this release keep their old attribution.

**Per-IP rate limit and the reverse proxy (known limit).** The hook is covered by `RateLimitFilter` on `/api/*`, keyed on the client address Tomcat's `RemoteIpValve` derives from the header named by `wikantik.proxy.remoteIpHeader` (default `CF-Connecting-IP`). In `docker/config/server.xml` the valve leaves `internalProxies` at Tomcat's default, which trusts **any private-range peer**: a host on the LAN or a docker network can set that header to any value, and `127.0.0.1` makes the request look loopback, which `RateLimitFilter` exempts entirely. So the limit holds only for callers arriving through the trusted proxy, and the proxy must overwrite, not pass through, a client-supplied `CF-Connecting-IP` / `X-Forwarded-For`. Restricting `internalProxies` to the proxy's address is an open follow-up, not done.

**The generic format** (`/api/work/hooks/<product>/generic`, header `X-Wikantik-Signature: sha256=<hex HMAC-SHA256 of the exact body>`) takes one event object or an array of up to 100. Fields: `kind` (`push`, `review_opened`, `review_reopened`, `review_ready`, `review_updated`, `review_approved`, `review_merged`, `review_closed`), `branch`, `at` (**required**, ISO-8601 with an offset: a delivery holding any event without a usable `at` is rejected whole, because arrival time is never used as event time), and as the kind needs: `repo` (`owner/name`), `defaultBranch`, `baseBranch`, `before`, `after`, `mergedSha`, `actor` (a username string or `{username,name,email}`), `commits` (`[{sha, message, at, distinct, author}]`) and `review` (`{number, url, title, headSha, draft, author}`).

```bash
SECRET=...    # the one shown when the hook was turned on
BODY='{"kind":"push","repo":"acme/app","branch":"main","after":"<40 hex>","at":"2026-01-10T10:00:00Z","commits":[{"sha":"<40 hex>","message":"PLAT-12 fix","author":{"name":"Ana","email":"ana@example.com"}}]}'
SIG=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" -hex | sed 's/^.* //')
curl -sS -o /dev/null -w '%{http_code}\n' -X POST "https://wiki.example.com/api/work/hooks/plat/generic" \
  -H 'Content-Type: application/json' -H "X-Wikantik-Signature: sha256=$SIG" --data-binary "$BODY"
```

**What it does and does not do.** The route is unauthenticated by design, protected by the signature and the per-IP rate limit (see [Security](Security.md#work-code-host-hook)). A delivery fills in or updates change records of items that target that product: one pull request is one change; lifecycle follows the code host's own timestamps; a merge is terminal; it **never changes an item's status, assignee or sprint**. People are matched by profile email (noreply addresses never), outside authors are named as they appear on the host. A merge nobody else approved, or a direct commit where direct commits are not allowed, is flagged for a lead to acknowledge (user guide: [WorkManagement](../user/WorkManagement.md)); a late approval can clear an unacknowledged flag.

**Known limits.** Number reuse (the same pull request number on one item after a merge) is not revived. A dismissed review is not seen. A force-push back to an older commit is ignored (the commit keeps its first report time). A commit first pushed to a branch with no item key is never counted as direct. Each head report prunes a change to its 200 most recent reports and approvals plus the current head and the host's newest head report; an approval prunes nothing. More than 200 later-stamped reports or approvals arriving before a commit becomes the head can drop that commit's approval (its redelivery then logs a second review event). At most 200 lifecycle events are kept per change; past that nothing more is logged and a close that loses the register moves nothing. Order guarantees exclude the item's own status (a closed item ignores events that would open a change), a push stamped after a merge arriving before it, and a close or reopen stamped after a merge arriving before it. A flag raised before a late approval clears stays in the history; the leads' "merged outside policy" notices disappear from the inbox, the unread count and email as soon as the flag is cleared, superseded or acknowledged by any lead (nothing is deleted). Deliveries of one product are applied one at a time.

**Not yet tried against GitHub.** The hook has never received real GitHub traffic: every payload in the tests is a hand-built fixture, signed by the test. GitHub sends push and pull-request events in no guaranteed order, and **does not resend a failed delivery by itself**: a 503 during a database blip is lost until an admin presses Redeliver in the repository's Recent Deliveries. Whether the production proxy passes GitHub's requests through the body limit, the rate limit and the Origin check unchanged is also untested. Try it on a staging wiki with a scratch repository before relying on it.

### 1.20 Work flow and delivery figures

Nothing to configure and nothing to do beforehand: the figures on a project's Flow tab and a product's delivery page are computed from the work tables on each request; no table, cache or Prometheus series carries them (`WorkFlowNoStoreRuleTest` keeps it so). A status move counts the same whichever way it happened (a status change, a hand-off, an agent's claim), so work an agent claims and hands off as done is in throughput, cycle and lead time. Migration V090 adds `work_deployment.remediates_id` and three partial indexes (`idx_work_event_moves`, `idx_work_deployment_verified`, `idx_work_change_merged`) and is applied by `bin/db/migrate.sh` as usual. Migration V094 adds the find index `idx_work_item_find_updated` and two partial deployment indexes (`CREATE INDEX IF NOT EXISTS`, plain, not concurrent: a brief write lock on `work_item` and `work_deployment`). Only the default find sort (recently updated) is indexed; other sorts still sort the matching rows. Figures are as of the moment of the request. How to read each figure: [WorkManagement](../user/WorkManagement.md) section 11.

### 1.21 Work intake and the reporter role: checks before deploying

Intake (the `reporter` role and `/work/submit`) needs no setting. Migration V091 is applied by `bin/db/migrate.sh` as usual, but **fails and rolls back whole** if an agent holds a project role other than `viewer` or `member`, and the project key `SUBMIT` is now reserved: both checks are in [section 1.22](#122-before-deploying-the-work-management-release). Re-applying V091 after a repair re-validates its two constraints and changes nothing else.

Migration V095 (see 1.22) adds a CHECK that a member principal is not blank. A reporter may file `wikantik.work.intake.maxPerDay` requests (default 20; `0` = no cap; a negative value is logged and replaced by 20) in a rolling 24 hours across the whole wiki; the next is refused 429 `intake_limit`. A lead gives a person or a group the `reporter` role in the project's Settings. See [Security](Security.md#work-intake-reporters) for what a reporter reaches, and [Work management](../user/WorkManagement.md) for the lead's and the reporter's view.

### 1.22 Before deploying the work-management release

The small-team work features (migrations V084 to V092 and V094 to V095; there is no V093: types and labels, sprints, notifications, find, attachments, the code-host hook, flow figures, intake) reach production in one deploy. The owner runs these against the production database with `psql` before deploying; agents do not use production credentials.

0. **Hardening migrations (V092, V094, V095).** All are idempotent DDL applied by `bin/db/migrate.sh`. V092 adds `work_notify_skipped` and an index on `work_notification`; V094 builds three indexes (brief locks on `work_item`/`work_deployment`); V095 adds a CHECK that `work_member.principal` is not blank, validated only when no blank row exists. This should return no row, otherwise the constraint stays `NOT VALID` with a NOTICE (new rows are still bound) until you repair the rows and re-run:

   ```sql
   SELECT 1 FROM work_member WHERE principal ~ '^\s*$';
   ```

   New keys, all with working defaults: `wikantik.work.notify.retentionDays` (180), `wikantik.work.attachments.reporterItemBytes` (10 MiB) and `wikantik.work.intake.maxPerDay` (20). Regenerate nothing by hand; the configuration reference is generated.

1. **No project uses a newly reserved key.** `DEPLOYMENTS`, `INBOX`, `FIND` and `SUBMIT` are now pages under `/work/` (and the router ignores case). This must return no row; rename any project it finds first:

   ```sql
   SELECT key FROM work_project WHERE upper(key) IN ('DEPLOYMENTS','INBOX','FIND','SUBMIT');
   ```

2. **No agent holds a role above `member`.** Otherwise migration V091 fails: it **rolls back whole** (each migration is one transaction), `bin/db/migrate.sh` stops with exit 1 and records nothing for it, and the release then runs without V091 (intake does not work) until the rows are repaired and the migration is run again. V084 to V090 stay applied. This must return no row:

   ```sql
   SELECT project_id, principal, role FROM work_member WHERE principal_kind='agent' AND role NOT IN ('viewer','member');
   ```

   Repair, then deploy: `UPDATE work_member SET role='member' WHERE principal_kind='agent' AND role='lead';` (the agents keep working as members; a person leads the project).

3. **Size the `work_event` rewrite.** V086 adds `work_event.tx` with a default computed per row, which rewrites the whole table once under an exclusive lock: work reads and writes wait until it finishes. Check the size first and deploy when work writes can pause:

   ```sql
   SELECT pg_size_pretty(pg_total_relation_size('work_event')), count(*) FROM work_event;
   ```

4. **No long idle-in-transaction sessions.** They block the V086 rewrite and, afterwards, pause notification dispatch (it only reads events older than the oldest open transaction). This should return nothing old:

   ```sql
   SELECT pid, state, xact_start FROM pg_stat_activity WHERE state = 'idle in transaction' ORDER BY xact_start;
   ```

5. **Know what the deploy switches on.** With `wikantik.work.enabled=true` (already the case where work is in use), the release turns on at once, with no further setting: the `work-notify-dispatcher` thread (inbox dispatch every `wikantik.work.notify.intervalSeconds`, default 60; its first run starts from the newest event, so history is never notified), attachments for every member, agent and reporter (`wikantik.work.attachments.maxBytes` 10 MiB per file and `.maxItemBytes` 50 MiB per item, stored in the database; no total cap, section 1.18), intake (a lead may grant `reporter`), the flow and delivery figures, and sprints, find and saved filters. These stay **off** until you switch them on, each in `wikantik-custom.properties` with a restart:
   - email: `wikantik.work.notify.email.enabled=true`, after mail and `wikantik.work.notify.baseUrl` (or `wikantik.baseURL`) are set (section 1.17);
   - webhooks: `wikantik.work.notify.webhooks.enabled=true` (section 1.17);
   - the code-host hook: `wikantik.work.codehost.enabled=true`, then a wiki admin turns the hook on per product (section 1.19).

   Keep all three off on the first deploy. Afterwards, watch `wikantik_work_dispatcher_alive` and check that `/work/inbox` fills.

Known limits to accept before switching things on: outside reporters are capped per day (`maxPerDay`) and per item share but their attachments count against no wiki-wide total (section 1.21, [Security](Security.md#work-intake-reporters)); the hook's per-IP limit can be bypassed from a private network until `internalProxies` is restricted (section 1.19); the code-host hook has never received real GitHub traffic (section 1.19); and **no new screen of these features (sprint board and burndown, inbox, find and saved filters, attachments, flow and delivery charts, the hook dialog, the submit form and the reported view) has yet been looked at in a browser by a person** (the browser tests cover sprints only).

### 1.23 Search under load: query-embedding concurrency

Hybrid search embeds each query before the dense half runs. The number of query embeddings in flight at once is
capped. A search that would go over the cap falls back to BM25 at once (counted as `shed`) instead of queueing
behind a busy embedder until it times out. Shedding never opens the circuit breaker; a down embedder does, and then
every search is BM25-only until the breaker's probe succeeds.

By default the cap is learned (`wikantik.search.hybrid.embedder.concurrency.mode = adaptive`). Per level of
concurrency it measures the embedder's throughput and settles where one more parallel call stops buying
`concurrency.min-gain` (default 10%) more. So it follows the hardware, `OLLAMA_NUM_PARALLEL` and the load from a
background re-embed without a load test. It only raises the limit while calls are being shed, and halves it on a
timeout. Bounds are `concurrency.initial` (4), `.min` (1) and `.max` (32). For an embedder you have measured, set
`concurrency.mode = fixed` and `max-in-flight` to its parallelism.

Watch it in `/metrics`:

| Metric | What it tells you |
|---|---|
| `wikantik_search_hybrid_embedder_concurrency_limit` | The current cap |
| `wikantik_search_hybrid_embedder_concurrency_in_flight` | Query embeddings running now |
| `wikantik_search_hybrid_embedder_calls_total{result="shed"}` | Searches that fell back to BM25 because the cap was reached |
| `wikantik_search_hybrid_embedder_circuit_state` | Whether the breaker is open (embedder down, BM25 only) |

A steady shed rate means the embedder is the bottleneck: give it more parallelism or a faster device, not a higher
cap.

### 1.24 Reader analytics (Umami)

Reader analytics is off unless it is configured. With a blank `wikantik.analytics.website.id` there is no tracker tag, the proxy answers 404, and no read-back runs.

What it does:

- The wiki loads the Umami tracker same-origin at `/analytics/script.js`. Beacons go to `/analytics/api/send`, which `AnalyticsProxyServlet` relays to the back-office suite's Umami on docker2 (`http://192.168.5.52:8085`). Readers' browsers never contact the suite directly.
- A nightly read-back (thread `wikantik-reader-readback`) reads four suite views over a read-only login, `wikantik_ro`, on `192.168.5.52:8087`, into `reader_engagement_daily` and `reader_acquisition_daily` (V097). The first run is 5 minutes after start, then every `wikantik.analytics.readback.hours` (default 24).
- Results appear in the reader panel at `/admin/insights`, at `GET /admin/insights/readers`, and through the admin MCP tool `list_reader_engagement`.

**Web Vitals.** The tracker tag carries `data-auto-pageview="false" data-exclude-search="true" data-exclude-hash="true" data-performance="true" data-before-send="__wikantikUmamiBeforeSend"`, and no `data-auto-track="false"`.

- **Why auto-track stays on:** Umami starts its Web Vitals collector only from its auto-track setup. Up to 2.9.8 the tag turned auto-track off, so no vitals were ever sent.
- **What each setting does:**
  - With auto-pageview off, the SPA still sends every pageview itself.
  - Excluding search and hash keeps a `/search` query out of the tracker's own URL.
  - It also stops the campaign-parameter cleanup and table-of-contents jumps from counting as navigations.
- **The hook** (`beforeSend` in `wikantik-frontend/src/analytics/umami.js`) drops a `performance` send whose page is not a reader route.
- **Each page view sends one performance beacon** with `lcp`, `inp`, `cls`, `fcp` and `ttfb`. Only the page a visit lands on has LCP, FCP and TTFB; later in-app pages report CLS and INP.
- **The admin panel and `list_reader_engagement`** show a sample-weighted mean of daily p75 values, plus `vitals_samples` (V102): the performance beacons carrying any vital, so an upper bound for any one metric. True percentiles and the per-page drilldown are on jakemon's Grafana dashboard "Site — wiki.wikantik.com", Web Vitals section.

**One-time website registration.** Log in as the `wikantik` Umami account. Its password is in `docker2:~/backoffice/secrets/umami-accounts`; read it into a shell variable and never print it:

```bash
UMAMI_PW=...   # read from docker2:~/backoffice/secrets/umami-accounts, not echoed
TOKEN=$(curl -s -X POST http://192.168.5.52:8085/api/auth/login \
  -H 'Content-Type: application/json' \
  -d "$(jq -n --arg p "$UMAMI_PW" '{username:"wikantik", password:$p}')" | jq -r .token)

WEBSITE_ID=$(uuidgen)   # generate once and keep it: this is WIKANTIK_ANALYTICS_WEBSITE_ID
curl -s -X POST http://192.168.5.52:8085/api/websites \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "$(jq -n --arg id "$WEBSITE_ID" '{id:$id, name:"wiki.wikantik.com", domain:"wiki.wikantik.com"}')"
```

Umami honours a supplied `id`, so the UUID chosen here is the one the wiki uses.

**Prod switch-on.** The container entrypoint maps these environment variables onto the `wikantik.analytics.*` keys (no other env var reaches them). Put them in `.env.prod`, which `bin/remote.sh` / `bin/deploy-release.sh` rsync to docker1:

```
WIKANTIK_ANALYTICS_WEBSITE_ID=<uuid from registration>
WIKANTIK_ANALYTICS_UPSTREAM=http://192.168.5.52:8085
WIKANTIK_ANALYTICS_READBACK_URL=jdbc:postgresql://192.168.5.52:8087/umami
WIKANTIK_ANALYTICS_READBACK_USER=wikantik_ro
WIKANTIK_ANALYTICS_READBACK_PASSWORD=<docker2:~/backoffice/secrets/wikantik-ro>
```

`WIKANTIK_ANALYTICS_WEBSITE_ID` switches the feature on (and writes the upstream); the three `READBACK_*` variables are applied only when `WIKANTIK_ANALYTICS_READBACK_URL` is non-empty. The user defaults to `wikantik_ro`; the password is never printed. Then recreate the container: a deploy does that, either `bin/deploy-release.sh X.Y.Z` or, for an env-only change, `bin/remote.sh deploy --skip-build` (section 1.2).

**Verify:**

- A wiki page view appears in Umami's `wiki.wikantik.com` website.
- Leaving a page fires `page-exit` with `active_s`, `max_scroll_pct`, `interacted` (true once a trusted pointer, key, touch or wheel input happened on that view) and `words` (the rendered page's word count).
- Web Vitals: in a reader browser (not signed in), open a page, then move to another page or hide the tab. A POST to `/analytics/api/send` with `"type":"performance"` and an `lcp` value goes out for the first page. The next nightly read-back fills `lcp_p75_ms` and `vitals_samples` in `reader_engagement_daily`.
- The first trusted pointer, key, touch or wheel input on a view fires one `engaged` event, `{trigger: "pointer"|"key"|"touch"|"wheel"}`. Scroll and time never send it. jakemon counts any custom event except `page-exit` as a sign of a person.
- A browser that has signed in sends nothing: it sets `localStorage['umami.disabled']`, which the tracker honours, and keeps it after sign-out. To test as a reader, use a private window, or tick "Count my visits from this browser" in preferences.
- A `?utm_source=test` parameter disappears from the address bar after load.
- The CSP header is unchanged: `curl -sI http://docker1:8080/wiki/Main | grep -i content-security`.
- After about 5 minutes, `bin/remote.sh psql -- -c "select max(day), count(*) from reader_engagement_daily"` returns rows.
- `wikantik_reader_readback_runs_total{outcome="ok"}` increments on `/metrics`.

**Troubleshooting:**

- Read-back failing: look for WARN lines from `ReaderAnalyticsReadback`. Rows already stored are kept. On the docker2 side, check that `WIKANTIK_RO_CIDR=192.168.5.51/32` is set in `~/backoffice/.env`; `pg_hba` rejects every other source.
- Proxy `503`: the in-flight cap (16) is full.
- Proxy `504`: Umami is slow to answer.
- Proxy `400`: the beacon is for a different website id than `WIKANTIK_ANALYTICS_WEBSITE_ID`.

### 1.25 Lease mode (two containers, blue/green stage C)

Lease mode runs two app containers on one database and one page folder. A row in the `ha_lease` table (V101) picks the one **active** container, which takes all traffic, does every write and runs every background job. The other is a **standby**: it starts fully, keeps itself current, answers every request except the pass list below with `503`, and takes over by itself when the lease lapses. The default, `wikantik.ha.mode = single`, has no lease, no write guard and no role filter, and behaves as before. Stage D owns the proxy and the two-container compose file (see §1.26); stage C is only the machinery inside the app. Design: `docs/superpowers/specs/2026-12-03-blue-green-stage-c-design.md`.

**Turning it on.** Set on both containers (in `wikantik-custom.properties`, or the matching `wikantik_ha_*` environment override):

```
wikantik.ha.mode = lease
```

The other keys have defaults and are listed in the generated reference under High availability: `wikantik.ha.holderId` (a prefix: every start adds a dash and 8 random hex characters, so two containers given the same value are still different holders; blank: the host name), `lease.seconds` 30, `lease.renewSeconds` 10, `lease.deadlineSeconds` 20 (start is refused unless renew < deadline < seconds), `standby.pollSeconds` 1 (5 before stage E; one single-row read a second, and the takeover windows are measured in time, not polls), `standby.refreshSeconds` 30, `drain.seconds` 10, `drain.readinessGraceMillis` 2000 (since stage E: how long a planned handover keeps serving writes after its readiness turns 503, counted inside `drain.seconds`; 0 turns it off), `failover.holdMinutes` 30 and `probeUrl` (the active container probes it before each renewal, 5 s timeout). In single mode none of these is read, so a bad value cannot refuse a single-mode start.

Requirements:

- One shared database and one shared page folder. Each container needs **its own** `wikantik.workDir`: the Lucene index and the ontology store lock out a second process. Both are rebuildable from the pages and the database.
- Run the containers with `restart: always` or `unless-stopped`, and a stop grace period of at least 30 s (the drain listener waits up to 25 s). This holds in **single mode too**: the image always installs the listener, and at `docker stop` it may spend up to 25 s on the drain POST when the webapp is slow to answer; with Docker's default 10 s the process is killed mid-shutdown. `docker-compose.yml` sets `stop_grace_period: 30s`; keep it if you write your own compose file.
- On a **fresh shared volume start the active container first.** Two containers creating the folders at once can fail the loser's first start; a restart fixes it.
- The first release containing stage C must not run beside an older image: an older container does not know the lease and would write while the other is active. Check `GET /api/capabilities`: `ha.leaseSupported` must be `true` on both before either is put in lease mode (`ha.mode` shows the current mode).
- The container image (`Dockerfile`) installs the stop listener `HaDrainListener` in `server.xml`. The dev image (`Dockerfile.dev`) strips it and runs single mode.

**Roles and what answers.**

| Role | Meaning | Requests |
|---|---|---|
| `standby` | Waiting; write guard closed | `503`, `Retry-After: 5`, body `{"error":"standby","role":"standby"}` |
| `promoting` | Won the lease; final catch-up and start-up of the active-only jobs | same `503`, role `promoting` |
| `active` | Holds the lease; write guard open | normal |
| `draining` | Handing over | reads are served; writes and every `/api/collab/*` request get the `503` |
| `exiting` | Leaving (after a drain, or a lost lease) until Tomcat stops | reads are served, as when draining; writes and every `/api/collab/*` request get the `503`, role `exiting` |

Always answered, whatever the role: `/api/health`, `/api/health/ready`, `/api/health/drain`, `/metrics`, `/admin/ha` and `/admin/ha/*`.

**A save refused after it passed the role filter.** A request that passed `HaRoleFilter` while ACTIVE and then hit the closed write guard (the JVM was frozen past its lease deadline) answers `503`, `Retry-After: 5`, `{"error":"not-active-writer","role":"..."}`, never `500`, for any `WriteRefusedException` in the failure's cause chain (page save, patch, rename, delete and attachment writes, and any exception that escapes a servlet), so clients and the proxy retry it; the container logs it at WARN.

**Readiness versus health.** `/api/health` is liveness: it answers the same on both containers and says nothing about the role. `/api/health/ready` is `200` only on the active container, and not once a planned handover has withdrawn it (its readiness grace, since stage E); every other role answers `503`. Its body is `{"role":"active|standby|promoting|draining"}`; `draining` includes the readiness grace. Readiness does not follow the lease deadline: an active container fenced by a database outage stays ready and keeps serving reads while its write guard refuses writes. A proxy sends traffic to whichever container is ready. In single mode ready answers as health.

**Reading `GET /admin/ha`** (administrator; answered by either container):

```bash
curl -s -u admin:… http://<host>:8080/admin/ha
```

`{"mode":"single"}` in single mode. In lease mode: `role`, `holderId` and `epoch` (this container's view; the epoch counts takeovers), `deadlinePassed` (true while this active container has stopped writing because no renewal succeeded within `lease.deadlineSeconds`), and `lease`: the row itself with `holder`, `epoch`, `expires`, `renewed`, `released`, `holderVersion`, `lastTakeover`, `takeoverKind` (`planned` or `unplanned`) and `hold` (true while a hold is set). Times are ISO-8601; unset values are `null`. It answers `503` when the lease row cannot be read.

**Step-down and hold.**

```bash
curl -s -X POST   -u admin:… http://<host>:8080/admin/ha/step-down   # planned handover
curl -s -X POST   -u admin:… http://<host>:8080/admin/ha/hold        # set a hold
curl -s -X DELETE -u admin:… http://<host>:8080/admin/ha/hold        # clear it
```

- Step-down, sent to the active container: `202 {"state":"draining"}`, then its readiness turns `503` while it still serves reads and writes for `drain.readinessGraceMillis` (2 s; it must cover the proxy's `health_fails` × `health_interval` plus `health_timeout`, so the proxy stops routing to it, so no write it still sends is refused; ended early if the lease is lost), then it stops taking writes, waits for the writes in flight (the grace and this wait together up to `drain.seconds`; reads keep being served and are not awaited), stores co-editing drafts, answers parked co-editing polls, stops the active-only jobs, writes the audit queue, releases the lease and exits with code 0. The standby takes over at once. If the release is not recorded (another container took the lease meanwhile, or the database did not answer), it is handled as a lost lease: the container logs `ha.lease_lost` (no `ha.stepped_down`) and exits with code 3. A SIGTERM drain in that case also logs `ha.lease_lost` and then stops as usual. `409` with a reason code when it would be refused: `single_mode`, `not_ready` (the handover is not wired yet; retry), `not_active`, `hold_set` (a hold is set, or the lease row cannot be read) or `already_draining`.
- Hold: set or cleared on either container (`POST` sets, `DELETE` clears; both answer `200` with the status body, `409` in single mode, `503` on a database error). A hold stops any takeover, and step-down is refused while it is set (`409`).
- The same handover runs on SIGTERM: `HaDrainListener` (Tomcat stop listener, before the connector stops) POSTs `/api/health/drain` on `127.0.0.1:8080` with header `X-Wikantik-Drain-Token` and waits up to 25 s. The token is a secret the listener generates per JVM at start unless you set it with `-Dwikantik.ha.drainToken=…`; the endpoint answers `403` when no token is set, and is reachable only from the internal network. **Leave it unset and use the generated token.** A token you set with `-D` is printed in `catalina.out` (and `docker logs`) at every start, because Tomcat's `VersionLoggerListener` logs each command-line argument; anyone who can read those logs can then drain the active container. A standby or single container answers `{"drained":false,"reason":…}` at once and just stops.
- **A shutdown during promotion does no handover.** The container keeps the lease until it expires; the standby then waits out the expiry (up to `lease.seconds`).
- **`docker stop` of the active container while a hold is set does no handover either.** The drain is refused (`hold_set`), so the container stops still holding the lease, and the standby will not take over while the hold is set: the wiki is down until you clear the hold (`DELETE /admin/ha/hold`) and the standby takes over once the lease has expired and the row has held still for a lease period. Time under the hold counts: when the container stopped more than a lease before the clear, the takeover comes within a poll of it. Clear the hold before you stop or restart the active container.

**Failover and `ha.failover_suppressed`.** A standby takes over when the lease is released (immediate) or has expired (after up to `lease.seconds`). The active container closes its own write guard after `lease.deadlineSeconds` without a successful renewal, before the lease can be taken, so two writers never overlap. `ha.stale_write` is advisory and never fails a save: the active container logs it when it finds a page version written after its own promotion under a lower epoch (a late write by a former active container that was frozen, not stopped). Investigate that former container.

**A save cut off between the page text and its version record.** The write guard is checked before each file a save puts in place, so a container whose guard closed in the middle of a save (its deadline passed, or the engine shut down) can leave the new text in the live page file with no version recorded for it. On disk, for a page whose latest recorded version is *n* (the highest `n.author` in `OLD/<Page>/page.properties`): `OLD/<Page>/<n>.txt` exists (the archive of version *n*, normally written only by the next save) and `<Page>.md` holds text that is not version *n*. The next save of that page on the active container is then refused with "version *n* of *Page* is already archived with different content; another writer saved this page", and the page cannot be edited until an operator repairs it (readers meanwhile see the cut-off text). In the shared page folder (file names are the page names as they appear on disk; the live file is `<Page>.md`, or `<Page>.txt` for an older page):

```bash
cd "$WIKANTIK_PAGES_DIR"
cp '<Page>.md' /tmp/'<Page>.unrecorded.md'      # keep the cut-off text, in case it should be saved again
cp 'OLD/<Page>/<n>.txt' '<Page>.md'             # put the recorded version n back as the live text
```

Copying onto the existing file keeps its owner and mode. The live text and the archive then match, so the next save goes through as version *n*+1; the page watcher picks up the restored file within seconds. If the cut-off text should be kept, save it again through the editor. Do not delete `OLD/<Page>/<n>.txt`: the next save would then archive the unrecorded text as version *n*, under version *n*'s author and date.

After an *unplanned* takeover, a second unplanned takeover within `failover.holdMinutes` of the first is not made, so a flapping pair does not trade writers. When a standby would make it, the database **sets the hold on the lease row** instead and the standby logs `ha.failover_suppressed` (reason `hold_window`). Nothing clears that hold by itself. From then on every standby returns early on the hold (it logs `hold_set`, about once a minute) and takes nothing over, **including when the holder is dead**. If the holder is dead no container is active: `/api/health/ready` answers 503 everywhere and, because a standby answers every request except the pass list with 503, the wiki is down for reads and writes until an operator acts. An active holder that is alive keeps renewing and is unaffected.

To recover, find out why the failovers happened and fix it, then `DELETE /admin/ha/hold`. Clearing works at once: it also resets the hold window (`last_unplanned_takeover`), so the standby takes over on its next poll once the lease has expired, and the next unplanned failover is allowed again. "Its next poll" holds only for a standby that has been running since it saw the suppression: it has already watched the expired lease for a full lease period. A standby started or restarted since then first watches the expired lease for one full `lease.seconds` (30 s) of successful polls, then takes over. Setting a hold leaves the window alone, and so does a `DELETE` when no hold is set.

**Exit code 3 is expected.** An active container that finds another container holding the lease logs `ha.lease_lost` and exits with code 3 (`0` is a planned step-down). The supervisor (`restart: always` or `unless-stopped`) starts it again, and it comes back as the standby. Do not alert on a single exit 3; alert on repeats.

**Events** (ECS log events on logger `com.wikantik.ha.events`, field `event.action`; each carries `ha.holder` and `ha.epoch`):

| `event.action` | Level | Extra fields |
|---|---|---|
| `ha.promoted` | INFO | `ha.takeover_kind` (`planned`/`unplanned`), `event.duration` (ns) |
| `ha.deadline_passed` | WARN | none |
| `ha.lease_lost` | WARN | none |
| `ha.stepped_down` | INFO | `ha.reason` (`step_down`/`sigterm`) |
| `ha.failover_suppressed` | WARN | `ha.reason` (`hold_window`/`hold_set`) |
| `ha.stale_write` | WARN | `ha.page`, `ha.version`, `ha.version_epoch` |

**Metrics** on `/metrics` (lease mode only; single mode registers none): `wikantik_ha_role{role}` (1 for the current role: `standby`, `promoting`, `active`, `draining`, `exiting`), `wikantik_ha_epoch`, `wikantik_ha_seconds_since_renew` (NaN when this container does not hold the lease) and `wikantik_ha_refused_writes_total` (shared writes the write guard refused).

**Standby catch-up.** Every `standby.refreshSeconds` the standby re-indexes the pages the active container changed, reloads the chunk indexes when the shared chunk tables change, and re-reads grants and groups and the connector settings. Writes the standby would otherwise make at start (remember-me import, embedding reconcile, canonical ids, the follow-up of an ontology rebuild) wait for promotion, as do the active-only jobs. A job on a long timer (nightly jobs, compaction) may wait up to one configured interval after promotion before it first runs.

### 1.26 Blue/green topology (stages D and E)

Stage D turns lease mode (§1.25) into a deployment topology. **Production stays in single mode until stage E;** nothing in this section is switched on by a release, and a host whose `.topology` file is absent behaves exactly as before. Design: `docs/superpowers/specs/2026-12-04-blue-green-stage-d-design.md`.

**What it is.** Two app containers, the *slots* `wikantik-blue` and `wikantik-green`, both in lease mode on the one database and the one page folder, behind a Caddy `proxy` container that publishes port 8080. The proxy sends each request to the slot whose `/api/health/ready` answers 200 (the active one; checked every 500 ms since stage E, was 2 s) and holds requests for up to 60 s while no slot is ready. A check waits up to 1 s and a slot leaves rotation only after two failed checks in a row, so one slow reply never takes the active out; a slot comes back only after two passing checks in a row (at least 0.5 s; `health_passes 2`, since stage E), so an active that was frozen and resumes is not routed to before its overdue renew has run and exited it; a draining slot's 503 takes it out within about a second, and the new active is in at its first 200. The slots run the images tagged `wikantik:blue` and `wikantik:green`, each with its own work, log and profiling volumes, and with `WIKANTIK_MIGRATIONS=check`: a slot never migrates the database on start. Migrations are a release step. The overlay is `docker-compose.bluegreen.yml`, used on top of `docker-compose.yml` and `docker-compose.prod.yml`; the proxy configuration is `docker/proxy/Caddyfile`. The single `wikantik` service is not started while the overlay is in use.

**Access log.** The proxy writes one JSON line per request (except `/api/health*`), whichever slot answered, as logger `http.log.access.wiki` (shape fixed by SA-41 W1) to its stdout, which jakemon collects, and to `/var/log/caddy/access.log` on the `wikantik-proxy-logs` volume, so it outlives slot recreation (each slot's Tomcat access log lives in its container layer and is lost at every release). The health checker logs only warnings and errors. Each line carries the reader's address (`request.client_ip`, from `CF-Connecting-IP`), method, URI with query string, status, `duration` in seconds, size, user agent and `upstream` (`wikantik-blue:8080` or `wikantik-green:8080`); Caddy redacts Cookie, Set-Cookie, Authorization and Proxy-Authorization. Rolled at 100 MiB, gzipped, kept 30 days. Tail it on the host with `docker exec $(docker ps -qf name=proxy) tail -F /var/log/caddy/access.log`, or `| jq -c '{ts,status,upstream,uri:.request.uri}'` for a short form. Caddy runs with `admin off`, so a Caddyfile change takes effect only when the proxy container is recreated (`docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml up -d proxy`, about a second without a front door; requests in flight fail).

`bin/bluegreen.sh` owns the topology and runs on the deployment host, in the compose project folder. `bin/remote.sh` ships it and calls it over ssh, so you rarely run it by hand. `bin/container.sh -e prod` reads the same `.topology` file: the service name `wikantik` given to `logs`, `shell`, `restart`, `migrate` or `ps` then means the active slot, `up` becomes `up --no-recreate`, and `down` stops everything. `up wikantik` and `up --force-recreate` are refused (exit 2): the first would start a single-mode writer beside the slots; use `bin/bluegreen.sh` (`release IMAGE`) instead.

**Production's `JAVA_OPTS` is kept.** Each slot's `JAVA_OPTS` is the project `.env`'s `JAVA_OPTS` (private clusters, noindex, gone pages, collab and work flags) followed by the slot's lease options, so a flag set in `.env` behaves the same in single and blue/green mode. With no `JAVA_OPTS` in `.env` the slot gets the lease options alone. Compose reads it from the `.env` beside `docker-compose.yml`, so run compose from the project folder (as `bin/bluegreen.sh` does).

**Switching.**

```bash
bin/remote.sh topology              # print "single" or "bluegreen"
bin/remote.sh topology bluegreen    # single -> blue/green
bin/remote.sh topology single       # blue/green -> single
```

`topology bluegreen` takes the deploy lock, ships the scripts, the overlay and the Caddyfile, and runs `bluegreen.sh enable`. It refuses unless the running image supports lease mode (label `com.wikantik.ha.lease-supported=true`, or a release version 2.8.17 or later). Downtime is about 20 s: the drain of the single container and the promotion of blue. Green then starts as the standby; if it does not come up, the wiki runs without a spare and `status` says so (a warning, exit 0). If blue does not take over, the script puts the single container back and fails.

`topology single` runs `bluegreen.sh disable`. Downtime is about 90 s: both slots and the proxy are removed, the `wikantik-work` volume (frozen since `enable`) is removed so the single container rebuilds its indexes from scratch instead of serving a stale search, and the active slot's image is retagged `wikantik:latest` and started in single mode. The slot volumes stay. A host already in the requested topology is left alone (exit 0).

**Release.** On a blue/green host `bin/remote.sh deploy` (and `bin/deploy-release.sh`, which calls it) hands the image to `bluegreen.sh release IMAGE`:

1. refuse when a hold is set, no slot is active, or the image is not lease-capable;
2. run the migrations with the new image (`run --rm --no-deps` on the spare);
3. recreate the spare slot on the new image and wait until it is a healthy standby;
4. stop the active slot: its drain listener hands the lease over, and the new slot promotes;
5. start the old slot again as the spare, so the previous version stays warm.

On a blue/green host `bin/remote.sh deploy` does **not** roll back by itself, unlike single mode: after a failed release or a failed health check it retags `wikantik:latest` to the running image and tells you to run `bin/remote.sh status`, then `bin/remote.sh rollback`. The old active container never stops until the new version is a healthy standby. If the new slot does not take over, the script removes it, starts the old one again and fails, saying what state the deployment is in. Write downtime is the handover (a few seconds; a draining slot answers writes with `503` and `Retry-After`).

**Rollback.**

```bash
bin/remote.sh rollback            # hand over to the spare (the previous version)
bin/remote.sh rollback --to X.Y.Z # release version X.Y.Z, as a release does
```

`rollback` runs `bluegreen.sh rollback`: the spare must be a healthy standby; the active slot is stopped and removed, the spare takes over, and the vacated slot is recreated as the spare **on the new active's image**. The version rolled back from is not kept warm, so it can never become active by a failover. `--to` first runs the schema check and refuses, retagging nothing, a target that cannot run on the applied schema; otherwise it runs a release of that version.

**`status`.** `bin/remote.sh status` adds the slot table on a blue/green host. On the host:

```bash
bin/bluegreen.sh status          # topology; per slot: state, image version, health, role; the lease row; the proxy
bin/bluegreen.sh status --json   # the same, for scripts
bin/bluegreen.sh active          # the active slot's service name, or exit 1
bin/bluegreen.sh spare           # the healthy standby's service name, or exit 1
bin/bluegreen.sh clear-hold      # clear the hold without the API (see "The hold" below)
```

`status` is read-only and never waits for the lock. `active` and `spare` enforce the one-writer rule: a slot answering readiness 200 beside the active one is removed at once (unless another run holds the lock, when they only report it).

**The hold.** The lease row's `hold` flag blocks every automatic takeover and makes `release` and `rollback` refuse. It is set by `enable` and `disable` while they work, and by the failover rule in §1.25 (`ha.failover_suppressed`). A script that died leaves it set. `status` shows it; the jakemon alert is `WikiHaHoldSet`. Find out why, then clear it:

```bash
curl -s -X DELETE -u admin:… http://<host>:8080/admin/ha/hold   # audited
```

That call goes through the proxy, which reaches only a slot answering ready 200, so **it needs an active slot**. When none is active (for example a hold left by a failed `enable` or `disable`, whose undo also fails and leaves the hold set), clear it on the host, in the project folder:

```bash
bin/bluegreen.sh clear-hold
```

It runs the app's own statement (the hold is cleared and, when it was set, the hold window `last_unplanned_takeover` is reset, exactly as `DELETE /admin/ha/hold` does), takes the run lock, and **refuses while the single `wikantik` container runs beside a slot container** (or when Docker cannot say). That is an interrupted `enable`: cleared, the hold would let the slot take the lease and write beside the single container. In that case remove the slot first, never clear the hold: `bin/bluegreen.sh disable` when the topology is blue/green, otherwise remove the slot container (`docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml rm -s -f wikantik-blue`), then `clear-hold`. Do not clear the hold with raw SQL: an `UPDATE ha_lease SET hold = false` skips both the hold-window reset and that check. Prefer the API when a slot is active. The step-down and hold calls of §1.25 work through the proxy; `/admin/ha` actions are now recorded in the admin audit with their outcome.

**`reset-lease` and restore.** After a database restore the lease row may carry a stale holder or `hold = true`. `bin/bluegreen.sh reset-lease` clears the hold and marks the lease released, so a slot takes it at once (a slot that started within the last five minutes on a different version than the row last recorded waits one extra lease period first: the reboot rule). It is **refused while either slot container exists and runs**, because a running holder would keep renewing and write beside the slot that took the released row. `bin/remote.sh restore REMOTE_PATH` does all of this on a blue/green host: it removes only the app containers (`wikantik-blue`, `wikantik-green`; `db` and `backup` are kept, the sidecar restore needs them), runs the sidecar restore, runs `reset-lease`, starts both slots again, and once a slot is active (it waits up to `RESTORE_ACTIVE_WAIT`, default 420 s, from `remote.env`) points `wikantik:latest` at that slot's image. If a step fails the app containers are left down, and the message says so.

**Restoring a dump older than V101.** A dump taken before the HA lease migration (V101) has no `ha_lease` table, and the slots run with `WIKANTIK_MIGRATIONS=check`, so they will not create it. `reset-lease` then fails, and `restore` stops with the app containers down. Run the migrations first, on the host in the project folder, with a slot's image and no slot running (this is the command `release` uses; it needs the `wikantik:blue` tag, which exists after `enable`):

```bash
docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.bluegreen.yml \
  run --rm --no-deps -T wikantik-blue migrate </dev/null
bin/bluegreen.sh reset-lease
bin/container.sh -e prod up -d
```

`bin/remote.sh migrate [--status]` and `bin/container.sh migrate` exec into a *running* container and cannot be used while the slots are down; the by-hand route is described in the `local-setup` skill (`bin/db/migrate.sh`). The slot image must be one that carries the migrations you need (2.8.17 or later for V101). This path has not been exercised end to end.

**Host files** (in the project folder on the deployment host):

| File | Meaning |
|---|---|
| `.topology` | `bluegreen`; absent means single. Written by `enable` as soon as blue is active, removed by `disable`. |
| `.bluegreen.log` | Every step line of every run, timestamped. Over 1 MiB at the start of a changing run it moves to `.bluegreen.log.1` (one generation). |
| `.bluegreen.lock` | Exclusive lock held by `enable`, `disable`, `release`, `rollback`, `reset-lease` and `clear-hold` for the whole run. A second run waits `BLUEGREEN_LOCK_WAIT` seconds, then refuses (exit 1). |

A dropped ssh session does not stop a command half-way: the script ignores `SIGHUP` and `SIGPIPE`. Read `.bluegreen.log` for what happened.

**`bluegreen.sh` environment** (whole seconds):

| Variable | Default | Meaning |
|---|---|---|
| `HEALTH_TIMEOUT` | 300 | A container's health after a start |
| `READY_TIMEOUT` | 60 | A planned handover: the new slot answering readiness 200 |
| `LEASE_SECONDS` | 30 | The app's lease period; when the lease row shows another, a WARN is printed and the row's period is used. A wait that includes a JVM boot allows `HEALTH_TIMEOUT + 2 x LEASE_SECONDS`; a handover allows `READY_TIMEOUT + 2 x LEASE_SECONDS` |
| `PROMOTE_TIMEOUT` | 60 | How long a handover waits for the new slot to become active once it is seen holding the lease |
| `BLUEGREEN_LOCK_WAIT` | 5 | Seconds a changing run waits for the lock |
| `BLUEGREEN_POLL` | 2 | Seconds between polls (fractions allowed) |
| `COMPOSE_PROJECT_NAME` | | Honoured, as `docker compose` does |

`--project-dir DIR` names the compose project folder (default: the folder above the script). Exit codes: 0 success, 1 refused or failed, 2 usage.

**What the app does in this topology.** A hung active container exits (code 3) once the standby has taken its lease. After a host reboot both slots race for the lease. On a crash or power loss the lease expires; on a clean reboot the active container's SIGTERM drain releases it, and a container that is stopping never takes the lease, so the dying standby cannot grab it on the way down. A slot that has run under 5 minutes and whose version differs from the lease row's `holder_version` defers only when the host restarted: when Postgres restarted since the holder last renewed, or the lease went free (expired or released) before that slot first read it. It then waits one extra lease period, so the version that was last active wins; if that version never comes back, the other takes over one lease period later. A spare that was running when the active crashed does not defer, whatever its age: it takes over after the normal lease period. A planned handover is not slowed: its release always comes after the new slot has started. A standby that was taking the lease when its own SIGTERM arrived (its acquire in flight, or already promoting on the row the active had just released) never becomes active: it closes its write guard, lets the promotion step in progress finish, then hands the lease back with the row's previous `holder_version`, so the reboot still prefers the version that was last active; its drain answer says `handed_back`. If the step outlasts the drain's 20 s wait, the lease is left to expire instead. A promotion abandoned this way is not counted in `wikantik_ha_promotions_total`. What a reboot looks like: after a **clean reboot** the last active version returns at once when its release landed; when the release lost the race against Postgres stopping, it returns as after a hard reboot. After a **hard reboot** (power cut, `reboot -f`) the last active version returns about one lease period after that slot's first lease read, and the other version waits one more. That shows as one unplanned failover (`WikiHaFailover` may fire once). Because the lease row was last renewed before Postgres started, the takeover is never suppressed and never arms the 30-minute window (`wikantik.ha.failover.holdMinutes`), so repeated reboots do not leave the wiki without an active container. When both slots run the same image (after a rollback, for instance), either slot may win after a reboot. This exemption needs Postgres on the same host as the slots: **a deployment whose Postgres runs on another host gets no reboot exemption**, so a reboot of the app host counts as one unplanned failover and arms the window. The test compares wall-clock times on the database host across the reboot: a host whose clock comes up behind before NTP syncs (a dead RTC battery, a VM restored from a snapshot) may also lose the exemption. A crash while both slots run on a live database is still suppressed inside the window as before. A set hold still blocks every takeover, a reboot included: clear it with `bin/bluegreen.sh clear-hold`. A restarted slot saves the page listing its indexes reflect (`ha/page-listing.json` in its work folder) and catches up on pages changed or deleted while it was down. Containers that must stay down are removed, never stopped, because `restart: always` would bring a stopped one back on a daemon restart. A container removed while still holding the lease has its lease row marked released, so the next slot takes it as a planned handover and `WikiHaFailover` stays quiet. A departing (EXITING) container still serves reads until it exits, while readiness keeps the proxy away; an old active that was paused and then resumed may therefore serve reads that are minutes stale until it exits.

**Alerts (jakemon)** The rules are in the jakemon repository (`central/prometheus/rules/wiki_ha.yml`, `wiki.yml`) and the runbook is its `docs/runbooks/IncidentWikiHa.md`. The new metrics are `wikantik_ha_hold` (1 while this container's last read of the lease row showed the hold; the active container reads it only occasionally, so an active alone reports 0) and `wikantik_ha_promotions_total{kind="planned|unplanned"}`. First action for each, after `bin/remote.sh status` or `bin/bluegreen.sh status`:

| Alert | Fires when | First action |
|---|---|---|
| `WikiHaNoActive` | no container has `role="active"` for 2 m | Read the lease row: released or expired is taken within a poll; a set hold is the reason otherwise; with no active slot the hold cannot be cleared through the API: run `bin/bluegreen.sh clear-hold` on the host (never beside a running single `wikantik` container: remove the slot first); a slot stuck `promoting` or `draining` is restarted; after a restore run `reset-lease` |
| `WikiHaTwoActive` | more than one `role="active"` for 1 m | Compare the epochs in `status`; remove the container with the older epoch (`docker compose … rm -s -f <slot>`; a stopped one returns on a daemon restart), never the one the lease row names |
| `WikiHaNoSpare` | no `role="standby"` for 15 m while a slot series exists | Start or fix the other slot; re-run the release, or `topology single` to leave |
| `WikiHaFailover` | an unplanned promotion in the last 15 m | Find why the old active crashed, hung or lost its lease; check the hold before the next release |
| `WikiHaHoldSet` | `wikantik_ha_hold == 1` for 2 m | `status` shows the hold. `enable` and `disable` set it while they work (a `release` refuses while it is set), so check `.bluegreen.log` for a run in progress; otherwise find why it was set and clear it: `DELETE /admin/ha/hold` with an active slot, else `bin/bluegreen.sh clear-hold` on the host (refused beside a running single `wikantik` container: remove the slot first) |
| `WikiHaRenewLate` | the active container has not renewed for over 20 s, for 1 m | Check database latency and JVM pauses; `POST /admin/ha/step-down` if it persists |
| `WikiAppNotScraped` | no `wikantik` target of `wiki-prod` scraped for 5 m | The app is stopped or gone from Docker discovery: `docker ps`, `status`; start it with `bin/container.sh -e prod up -d` |

**Leaving blue/green.** `bin/remote.sh topology single`. The alerts above stop with it (a single container exposes no `wikantik_ha_*` series).

**Checking a host: `bin/bluegreen-probe.sh`** (stage E). Read-only. `REMOTE_ENV_FILE=remote.env bin/bluegreen-probe.sh [--out DIR]` prints and saves a PASS/WARN/FAIL line for each fact the design depends on: the Docker version, the daemon's `shutdown-timeout` and `live-restore`, systemd's `TimeoutStopSec` for docker, the slots' restart policies and stop grace, NTP sync, the topology marker, free disk and memory, and the time from a slot's start to its first lease read (single mode: boot to health). Exit 0 all PASS/WARN, 1 any FAIL, 2 could not probe (ssh or docker did not answer). Run it before switching a host and after.

**Drills: `bin/bluegreen-drill.sh`** (stage E). `REMOTE_ENV_FILE=… bin/bluegreen-drill.sh [--writes] [--disruptive] [--image IMAGE] [--out DIR] DRILL…` with DRILL among `release rollback kill pause dbrestart hold stackrestart reboot-prepare reboot-verify` (see `--help` for each one's pass rule). It measures reads through the proxy every 0.5 s, optional writes (`--writes`: the scratch page `BlueGreenDrillScratch`, saved every 2 s by `DRILL_USER` with the password in `DRILL_PASSWORD_FILE`), the lease row and each slot's metrics, and writes an evidence folder (default `~/.local/state/wikantik-bluegreen-drill/`) with `summary.md`. `--writes` is refused against production; `kill`, `pause`, `dbrestart` and `stackrestart` need `--disruptive`. On production run only the gentle set: `rollback release hold` (release with `--image` the image already active, or the previous one). A drill that is interrupted unpauses what it paused and reports a hold it set.

**Rehearsing on a replica.** The disruptive drills and a real reboot belong on a replica of production, never on production:
1. On the workstation, the owner writes the replica's env from production's: `bin/replica-env.sh --base-url http://REPLICA:8080/ --embedder-url http://EMBEDDER:11434 .env.prod .env.replica`. It removes mail, SSO, analytics, IndexNow and other outbound keys, gives the replica a fresh database password and sets `WIKANTIK_REPLICA=true`; a JVM option in `JAVA_OPTS` that would override a replica switch makes it refuse. It never prints a value.
2. A host env file for the replica (e.g. `remote-docker2.env`, gitignored) with `LOCAL_ENV_FILE=.env.replica`, so `bin/remote.sh` never ships production's `.env` there.
3. `bin/dr-restore.sh REPLICA --env-file .env.replica` restores the latest snapshot with that env in place before anything starts (it refuses a file without `WIKANTIK_REPLICA=true`). With the flag the entrypoint appends `replica.properties`, which switches off mail, SSO, IndexNow, connectors, work notifications and webhooks, analytics and memcached from the first boot.
4. `REMOTE_ENV_FILE=remote-docker2.env bin/remote.sh topology bluegreen`, then the probe and the drills (a local non-admin drill account created with psql for `--writes`).

**Measured on the stage E replica** (production data, 1,235 pages, 25,254 chunks): a planned release or rollback pauses writes about 8 s (reads are held by the proxy, none failed); a killed active is replaced in 27-37 s, inside the proxy's 60 s hold; a frozen active is replaced after about 27-30 s and exits with code 3 on resume; a database restart causes no failover; a takeover follows `clear-hold` within about 4 s; three whole-stack restarts (one clean, two hard) and a real host reboot brought back the version that was last active each time, without arming the failover window; a slot reaches its first lease read about 21 s after it starts. A write in flight to a killed JVM fails (it cannot be retried safely); everything else is held, not failed. Evidence: `docs/superpowers/specs/stage-e-evidence/`.

**First activation on a host.** In order: run the probe; deploy the release in single mode and verify (`bin/deploy-release.sh X.Y.Z`, health, `/api/capabilities`, `bin/smoke-wiki.sh`); deploy the jakemon rules and agent (they add the slot scrape and the HA alerts); take a backup; `bin/remote.sh topology bluegreen`; check `bin/remote.sh status`, reads through the proxy and both slots' `wikantik_ha_*` series in Prometheus; then the gentle drills. Way back at any point: `bin/remote.sh topology single`.

**The first release under blue/green** is the routine one: `bin/deploy-release.sh X.Y.Z` on a blue/green host releases into the spare slot and keeps the previous version warm as the spare; `bin/remote.sh rollback` hands back to it.

### 1.27 Major PostgreSQL upgrade

A PostgreSQL **major** change (for example 18 to 19) is not an image swap: the data directory format differs, so the server will not open the old volume. `bin/remote.sh pg-upgrade` does a dump and restore onto a **new** data volume and leaves the old volume untouched as the rollback. A minor release of the same major (19.0 to 19.1) *is* a plain image swap through the normal deploy. Design and evidence: `docs/superpowers/specs/2026-12-10-postgresql-19-upgrade-evaluation.md`.

**When it applies.** The release you are deploying pins a `pgvector/pgvector` image (`docker-compose.yml`, `db` service) whose PostgreSQL major is higher than the one the host's database runs. The data volume key changes with the major (`pgdata19` for 19), which is why the new volume starts empty.

**Blue/green hosts only.** `pg-upgrade` and `pg-rollback` refuse a single-topology host (exit 2, before anything else on the host). There a plain `up -d` (`bin/container.sh -e prod up -d`, and step 7 of `bin/remote.sh deploy`) recreates `db` on the new, empty volume as soon as the new compose file is on the host. The manual route for a single-topology host holding data: switch it to blue/green (`bin/remote.sh topology bluegreen`, §1.26) **before** deploying the release that carries the new pins, then follow this section. Between deploying such a release and the cutover, run no plain `up -d` on a single-topology host.

**Sequence.**
1. Release the version that carries the new pins (`bin/cut-release.sh`, push the tag) and run the full gate.
2. **Rehearse on a replica** (the procedure in §1.26 "Rehearsing on a replica"): restore the latest production snapshot to the replica on the *old* major, then run `bin/remote.sh pg-upgrade` there and read the counts. Record the timings below.
3. Cut over production with `REMOTE_ENV_FILE=… bin/remote.sh pg-upgrade`, from a checkout whose compose files and `bin/container.sh` are already on the host (ship them with the release deploy first). Run it **inside `tmux` or `screen`**: it orchestrates from your workstation over ssh, and a dropped session in steps 4 to 9 leaves the apps down mid-cutover. `--dry-run` prints what would run; it assumes the single topology, which is refused, so pass `DRY_RUN_TOPOLOGY=bluegreen` to see the blue/green plan (the same for `pg-rollback`).

**Expected downtime.** Rehearsed on the docker2 replica on 2026-12-10 from the previous night's production backup (654 MB data volume, 265 MB compressed dump, 155 MB of pages; Compose 5.8.1). `pg-upgrade` took 2 min 05 s wall time (1 min 57 s on the second run), and the apps were unreachable for about 1 min 51 s. **Plan a 5-minute window on docker1** (Compose 2.40.3). `pg-rollback` took 49 s wall time, the apps down for about 30 s. The apps are down from step 4 to step 9 below; the dump, restore and verification are the bulk of it.

**Rehearsal results (docker2, 2026-12-10).**
- Both same-major refusals and the accept-empty-volume path were exercised: the release deploy created an empty `repo_pgdata19`, and `pg-upgrade` accepted it. The fix handles both a missing and an empty target volume.
- A second upgrade after a rollback (remove the new volume, move `docker-compose.yml.pg-upgrade` back) succeeded. A planted `wikantik_exporter` role kept its `LOGIN`, its identical password hash and its `pg_monitor` membership.
- A dump that `pg_dump` 19 took of the PostgreSQL 18 server, after the rollback, restored into PostgreSQL 18 cleanly.
- `pg-rollback` is database-only: page files saved after the cutover stay in the page tree, and the app re-registers them at start.

**Pre-cutover checklist.**
- After `bin/deploy-release.sh`, check that the host's compose file names the `-pg19` image before running `pg-upgrade`: `ssh docker1 'grep -n "image: pgvector" ~/wikantik/repo/docker-compose.yml'`. `pg-upgrade` at the same major is a no-op that exits 0, so a stale file looks like success. The rehearsal hit this; it was fixed in commit 02860bd (the deploy no longer ships the compose files with `rsync --update`, so a newer host copy cannot keep the previous release's pins).
- Run `pg-upgrade` inside `tmux` (or `screen`) if you are not already in one.
- Rollback is database-only: page files saved after the cutover stay in the page tree (see above), so check them afterwards.

**Choose the time.** The backup sidecar's crontab runs in **UTC**: daily at 02:00, weekly at 03:00 on Sunday, monthly at 04:00 on the 1st. The pull host fetches `BACKUP_DIR` at 05:00 its own local time (`ON_CALENDAR`, [BackupAndRecovery §2.2](BackupAndRecovery.md#22-pull-host--nas-pullsh)). Keep the cutover clear of the sidecar's runs: one during steps 7 and 8 would dump the half-restored new database over that tier's snapshot of the day. The restore itself cannot be changed by a cron run, because it reads a private copy (step 5).

**What `pg-upgrade` does** (each step prints `pg-upgrade N/9: ...`):
1. **Preflight**, which changes nothing. It refuses with exit 2 on a single-topology host, when the target major is older than the running server, when free space on the docker root is under 3 x the database size, when the target `db` or sidecar image is missing and cannot be pulled (it pulls a missing one), or when the state is ambiguous (same major but the state file and volumes do not agree on what ran). The target volume may already exist: compose creates every volume of the model at any `run` or `up`, `--no-deps` included, so the release deploy (its schema check and `bluegreen.sh release`) creates an empty one. It is accepted, and the output says so, only when no container uses it and it holds nothing but directories (looked at read-only from a throwaway container of the old image); otherwise the preflight refuses. When the server is already on the target major and the state file's last line is `rolled_back=` while the running volume equals its `old_volume`, it prints "the last pg-upgrade was rolled back and the database runs on <old_volume>; nothing to do." and exits 0, starting nothing. When the server is already on the target major and the state file's latest `verified=` or `finished=` line names the running volume as `new_volume` and is not followed by a `rolled_back=` line, it prints "already on PostgreSQL M" and exits 0, starting nothing: a verified upgrade is a no-op. Without a state file, the no-op also needs no other pgdata volume left (after the cleanup below).
2. The deploy lock is probed. It is a probe, not a held lock: **run nothing else against the host during the cutover** (no deploy, backup, topology change or drill).
3. The backup sidecar is recreated on the new image (`postgres:19.0-alpine`), so `pg_dump` is at least the new server's version.
4. The app containers are stopped. Downtime starts here.
5. `backup daily` runs and its checksums are verified. This **replaces today's daily snapshot** (the UTC date) with a post-stop one; the pull host's copy of that date is overwritten too at its next pull, so the earlier same-day snapshot is then gone everywhere (the previous days and the weekly and monthly tiers are untouched). The snapshot is then copied inside the sidecar (`cp -a`) to `/backups/pg-upgrade-snapshot/<UTC stamp>/` (on the host `${BACKUP_DIR}/pg-upgrade-snapshot/`) and its checksums verified again. Step 8 restores from that copy, the state file's `snapshot=` names it, and so does every hint. It is an ordinary backup directory with no secrets. A failure here starts the apps again and exits 1.
6. Exact row counts of every public table, and the global roles (`pg_dumpall --globals-only`), are saved before the switch. They live **on the host** under `${REMOTE_REPO_DIR}/.pg-upgrade/` (directory mode 700, files 600), never in `BACKUP_DIR`, which is pulled off-box: the globals file holds role password hashes.
7. The state file `${REMOTE_REPO_DIR}/.pg-upgrade-state` is written (`old_image`, `old_volume`, `new_volume`, `snapshot`), and `db` starts on the new image and the new volume. It must report healthy within 120 s and then accept TCP connections from the sidecar within 60 s (`pg_isready -h db`): the image entrypoint's first-boot init server listens on the socket only and passes the healthcheck.
8. The roles are applied, the snapshot copy is restored (`restore.sh` prints a "Next step: start the wikantik container" line, which is wrong on blue/green: `pg-upgrade` prints that it is to be ignored, because it starts the apps itself), and four things are checked: per-table counts equal the saved ones, the roles match, no index is invalid, and the `vector` extension is installed. `restore.sh` also clears the page tree and extracts the snapshot's `pages.tar.gz`, the same pages, since the apps stopped before the snapshot. When all four pass, the work-notification cursors are rebased: the restored transaction ids come from the old cluster, so without it the inbox, email and webhooks stop silently ([BackupAndRecovery §5.3](BackupAndRecovery.md#53-work-notifications-after-a-restore-into-a-new-cluster)). `pg-upgrade` reads the SQL block from that section at preflight (a missing or doubled block refuses, exit 2), runs it in one transaction as the database owner, and checks that no event or cursor is left out of order; a failure there is a failure past the switch. Then `verified=<UTC time>` is appended to the state file.
9. The lease is reset, the apps start, and the state file gets `finished=`.

**A failure in step 9** (the lease reset or the start of the apps) leaves a **verified** database and the apps down; the output says so. Start them on the host, in the repo directory: `bin/bluegreen.sh reset-lease && bin/container.sh -e prod up -d --no-recreate`, then retag `wikantik:latest` to the active slot's image, as step 9 does: `docker tag "$(docker inspect -f '{{.Image}}' "$(bin/container.sh -e prod ps -q wikantik)")" wikantik:latest`. Do not roll back. Re-running `pg-upgrade` now reports "already on PostgreSQL M" and starts nothing.

**After a failure past the switch** (steps 7 and 8) the apps are left **down** and the output prints this recovery. Nothing is retried automatically, and a plain re-run of `pg-upgrade` refuses (the server already reports the new major without a verified state). The same recovery answers an ambiguous-state refusal from the preflight. Read the log, then:
1. Roll back: `bin/remote.sh pg-rollback REF` (below).
2. Inspect, or copy aside, the new volume, then remove it: `docker volume rm <new_volume>`. After a failure in steps 7 and 8 no app wrote to it. After a rollback from a good cutover it holds **every write made since the cutover**, and removing it discards them for good: copy it first, for example `docker run --rm --network none -v <new_volume>:/v:ro -v "$PWD/.pg-upgrade":/out <new db image> tar -C /v -czf /out/<new_volume>.tgz .` from the repo directory (the copy holds role password hashes: keep it in `.pg-upgrade/`, never in `BACKUP_DIR`).
3. On the host, put the new compose file back: `mv docker-compose.yml.pg-upgrade docker-compose.yml` (or redeploy the release: **first remove `docker-compose.yml.pg-upgrade` on the host**, or the rollback's `cp` guard keeps that stale file and a later rollback restores it).
4. Fix the cause and re-run `bin/remote.sh pg-upgrade`.

**Rollback: `bin/remote.sh pg-rollback REF`.** REF is a git ref in the local checkout whose `docker-compose.yml` names the *previous* major, for example the previous release tag (`v2.9.11`). Only that one file is shipped; `docker-compose.prod.yml` stays. Preflight (exit 2 on refusal): a blue/green host, REF's db major lower than this checkout's and equal to the state file's `old_image` major, REF's volume equal to the recorded `old_volume`, the state file present and its `old_volume` still on the host. Then: the apps and `db` are removed, the host's `docker-compose.yml` is saved as `docker-compose.yml.pg-upgrade` (only when that file does not exist yet, so a re-run keeps the new-major file) and replaced by REF's, the old `db` starts on the old image and volume (healthy, accepting TCP from the sidecar, major and mount checked), the lease is reset, the apps start, and `rolled_back=<UTC time>` is appended to the state file. After any failure the output says: fix the cause, then re-run `pg-rollback REF` (not a bare `up -d`, which skips the lease reset). **Writes made since the cutover are lost**: the old volume has none of them. The new volume is left in place; copy it before removing it (step 2 above). No cursor rebase is needed: the rollback returns to the original cluster, whose transaction ids the cursors came from. `pg-rollback` does **not** touch the page tree: pages saved since the cutover stay on disk while the old database has no record of those saves, so check them. **Revert the pin commit before the next deploy**, or that deploy ships the new compose file again. If you redeploy rather than upgrade again, first remove `docker-compose.yml.pg-upgrade` on the host, or its stale copy is restored by a later rollback.

**Replica notes (docker2).**
- `bin/dr-restore.sh` leaves a stale `.topology` and `.bluegreen.log` from an earlier blue/green replica in place, so `remote.sh topology bluegreen` says "nothing to do" while the single stack runs. Move both aside before restoring.
- `bin/replica-env.sh` copies production's `BACKUP_DIR` (`/data/wikantik/backups`) verbatim. On docker2, set `BACKUP_DIR` and `BACKUP_TEXTFILE_DIR` to `~/wikantik/backups` afterwards.

**Cleanup, no sooner than 7 days after a good cutover.** Remove the old volume (`docker volume rm`, the name is `old_volume` in the state file), `${REMOTE_REPO_DIR}/.pg-upgrade/` (it holds role password hashes), `${REMOTE_REPO_DIR}/.pg-upgrade-state`, `${REMOTE_REPO_DIR}/docker-compose.yml.pg-upgrade`, and the snapshot copy `${BACKUP_DIR}/pg-upgrade-snapshot/` (the tier pruning of `backup.sh` and `nas-pull.sh` never removes it; remove the pulled copy under `NAS_DEST` on the pull host as well). These are writes on docker1: hand the user a `!` command. After the volume is gone there is no rollback short of a snapshot restore (`bin/dr-restore.sh`).

**pgvector is separate.** The extension version is the image's `0.8.7` and a PostgreSQL major upgrade restores the extension as the dump recorded it. After a pgvector image bump (minor or major) run `ALTER EXTENSION vector UPDATE;` in the database, then re-check search, as a deliberate step in its own release; pgvector 1.0.0 is a new major and is held back (`docs/developer/dependency-upgrade-log.md`).

## 2. Backup & Disaster Recovery

See **[BackupAndRecovery.md](BackupAndRecovery.md)** for the complete guide: the 3-2-1 topology
(live data → docker1 tiered snapshots → off-box NAS archive), the trust model (NAS pulls, docker1
holds no NAS credentials), the full restore procedure, the `bin/backup/verify-restore.sh` restore
drill, and the exact jakemon alert expressions to configure.

---

## 3. Administrative Scripts (`bin/`)

The `bin/` directory contains operational scripts to manage the Wikantik lifecycle.

### `bin/container.sh`
The primary wrapper around `docker compose` for the container stack.
- `build`, `up -d`, `down`: Standard stack orchestration.
- `backup [TIER]`: Triggers an ad-hoc backup inside the prod sidecar.
- `restore PATH`: Restores DB and content from a snapshot path.
- `psql`: Opens an interactive PostgreSQL shell in the DB container.
- `smoke-test`: Spins up the test stack (base + `docker-compose.test.yml` overlay, project `wikantik-test`, port 18080) to verify health checks before tear down.
- `migrate [--status]`: Runs `bin/db/migrate.sh` inside the live `wikantik` container.

Environments are `dev` (default), `prod`, `test` and `base`; each subcommand accepts `--help`.

```bash
bin/container.sh build                          # build the image
bin/container.sh up -d                          # start the dev stack
bin/container.sh logs -f                        # tail wikantik
bin/container.sh psql -- -c '\dt'               # list DB tables
bin/container.sh -e prod up -d                  # production stack with backup sidecar
bin/container.sh smoke-test                     # ephemeral up/health/down on test ports
```

### `bin/deploy-local.sh`
Handles bare-metal Tomcat deployments.
- Renders `context.xml` and properties templates using `.env`.
- `--upgrade-tomcat`: Performs an in-place upgrade, preserving managed configs and data directories safely.

### Remote container deployment over ssh

`bin/remote.sh` is the single entry point for deploying and administering Wikantik on a
remote host. It wraps `bin/container.sh` on the remote and adds image transfer
(`docker save | ssh 'docker load'`), page rsync and a deploy lock. Configuration lives in
`remote.env` at the repository root (copy from `remote.env.example`; gitignored); the
production container config is a gitignored `.env.prod`, which `remote.sh` ships to the
remote as `.env` in preference to the dev `.env`. Every state-changing subcommand accepts
`--dry-run`.

```bash
bin/remote.sh --help                          # subcommand list
bin/remote.sh bootstrap                       # first-time remote setup
bin/remote.sh deploy                          # local build, ssh push, up -d, health-poll
bin/remote.sh status                          # container ps + health + disk
bin/remote.sh pages-push docs/wikantik-pages  # rsync pages to remote (no --delete by default)
bin/remote.sh rollback                        # re-promote the :rollback image
```

**Cut and deploy a release.** Two wrappers capture the routine sequence:

```bash
bin/cut-release.sh X.Y.Z       # version bump, CHANGELOG, tag, push; the tag triggers release.yml
bin/deploy-release.sh X.Y.Z    # pull the published image, then bin/remote.sh deploy --skip-build
```

`cut-release.sh` does not build, so run a green `bin/run-tests.sh --all` first. That is the
complete gate (unit plus all default IT modules plus the opt-in Authentik SCIM full-loop
plus the previous-version check below),
and a release is that full-loop's checkpoint. When `release.yml` is green,
`deploy-release.sh` swaps the image and prunes old ones to the current release plus two
backups ([DockerDeployment.md](DockerDeployment.md#old-images)). The database volume and the page bind mount persist
across the swap and the entrypoint applies pending migrations, so an upgrade is an image
swap. The first deploy is the exception: see [DockerDeployment.md](DockerDeployment.md).
Production page content lives at `${WIKANTIK_PAGES_DIR}` on the remote as a bind mount, so
`deploy` never carries content; see [section 1.9](#19-the-checkout-and-production-are-different-corpora).
For cloud VM targets see [CloudDeployment.md](CloudDeployment.md).

**Previous-version check.** A rollback, and the minutes of a deploy, put the old release on the database and
pages the new one has written, so `bin/run-tests.sh --all` ends with `bin/compat-check.sh` (reported as
"Compat: previous version"). It builds the image `wikantik:compat-new-<suffix>` from the checkout, starts it on a fresh
pgvector container and three seeded pages, writes through REST as the seeded admin (changes the forced password,
creates and edits a page, uploads an attachment, posts a comment, signs in) and smokes it with `bin/smoke-wiki.sh`.
It then stops it and starts `ghcr.io/jakefearsd/wikantik:X.Y.Z` on the same database and pages with a fresh work
folder, smokes that, reads back the page text, the attachment bytes and the comment body, makes one more edit, and
reads the previous version's log. Exit 0: compatible. Exit 1: incompatible (a failed step or read-back, a previous
version that does not start, or an ERROR line not accepted by `bin/compat-check.allow`). Exit 2: could not run
(no tag, the previous image cannot be pulled, no Docker, the build failed, the new build did not start, the previous
version's log cannot be read); the release
gate counts 2 as a failure, because a release must not pass by skipping it.

```bash
bin/compat-check.sh                    # previous = the highest vX.Y.Z tag that does not point at HEAD
bin/compat-check.sh --from 2.8.13      # production still runs something older than the last tag
bin/compat-check.sh --keep             # keep containers, volumes and logs; prints their names and the removal commands
```

It takes about ten minutes (image build from scratch, two app starts). Embeddings are off (`WIKANTIK_GENAI_MODE=none`); the
passwords are made fresh in each run and never printed. Every container, volume and the network it creates carries a
run-unique suffix, and an exit trap removes exactly those, also after Ctrl-C. That includes the two images it builds (`wikantik:compat-build-<suffix>`, the build stage, and `wikantik:compat-new-<suffix>`) with their layers, and the layers and containers of a failed or interrupted build, found from the build's own log (never a cached or tagged image, never forced, never a prune). No layer cache is kept, so every run builds from scratch. What stays: the pulled previous image, and the base images (maven, tomcat, pgvector) if they were missing. `bin/compat-check.allow` lists
accepted previous-version ERROR lines, one extended regular expression per line, each under a comment saying why;
it starts empty. A line is added only with a reason you can defend, never to make a red run green.

**Gotchas from the first docker1 deploy:**

- **Page files written by the app are `root`-owned and mode `0640`.** The container runs
  Tomcat as root and `catalina.sh` sets `umask 0027`, so every page the wiki saves (editor,
  MCP, renames) becomes unreadable to the deploying user, which breaks `pages-pull` and any
  `grep` over the page store. The fix keeps the files private to that user: make the
  directory tree group-owned by the deploying user and setgid, so new files inherit the group
  and come out `root:<user> 0640`. Run it once per host, and again if the pages directory is
  ever recreated:

  ```bash
  P="${WIKANTIK_PAGES_DIR}"   # e.g. /home/<user>/wikantik/pages
  sudo chgrp -R <user> "$P" && sudo chmod -R g+rX "$P" && sudo find "$P" -type d -exec chmod g+s {} +
  ```

  Applied to docker1 on 2026-11-09. Setting `UMASK=0022` in the image would also work but
  makes the pages readable by every account on the host.

- The `db` service runs `pgvector/pgvector:0.8.7-pg19`. The pg18+ image stores data under a
  version-specific subdirectory and needs the volume at `/var/lib/postgresql`; mounting the
  old `/var/lib/postgresql/data` makes the image refuse to start. Re-check the mount path
  when you bump the major version (a major bump on a host with data is §1.27), and keep the container's major version level with your
  local one: `pg_dump` restores forward across versions, not backward.
- The deploying OS user must be in the `docker` group on the target.
  `bin/remote.sh bootstrap` checks the binaries and daemon reachability (`docker info`) and
  prints the fix (`sudo usermod -aG docker <user>`, then a fresh login) if either fails.
- Initialising the database from a dump is a manual sequence, not something
  `remote.sh deploy` does (it runs a full `up -d`, and the entrypoint would migrate an empty
  schema). To stand up a fresh host from a backup, use `bin/dr-restore.sh <host>`, which
  automates image and snapshot transfer, the database restore and a smoke test; see
  [BackupAndRecovery.md](BackupAndRecovery.md).

### Load testing: `bin/loadtest.sh`

`bin/loadtest.sh <smoke|load|stress>` runs the k6 harness in `loadtest/` against the
instrumented endpoints. Install [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/)
and copy `loadtest/loadtest.env.example` to `loadtest/loadtest.env` first.

| Option | Effect |
|--------|--------|
| `--verify` | Scrape `/metrics` before and after, and fail if a target dashboard panel did not move. `/metrics` is internal-only, so run it from inside the network or pass `--metrics-url http://localhost:8080/metrics`. |
| `--writes` | Add the authenticated create/edit/delete and login cycle (`--write-vus N` sets its concurrency). |
| `--admin`, `--admin-vus N` | Add the administrative-actions scenario over `/admin/*` (needs admin credentials). |
| `--duration D`, `--vus N` | Override run length and peak VUs (load and stress profiles). |
| `--dry-run` | Print the k6 command without running it. |

When `K6_PROMETHEUS_RW_SERVER_URL` is set in `loadtest.env`, k6 remote-writes its own
metrics into jakemon's Prometheus so offered load and host response share a timeline. A
fresh stack has no `testbot` user or API key, so seed them once with
`loadtest/seed-loadtest-data.sh` (see `loadtest/README.md`). Methodology is in
[LoadTesting.md](../developer/LoadTesting.md).


### `bin/remote.sh` — remote admin subcommands

The full table of subcommands (run `bin/remote.sh --help` or `bin/remote.sh <cmd> --help` for details):

| Subcommand | Purpose |
|------------|---------|
| `bootstrap` | First-time remote setup: verify Docker, create remote dirs, rsync compose + scripts + `.env`. |
| `deploy [--skip-build] [--health-timeout=N] [--pull TAG]` | Build locally, push image over ssh, `up -d` on remote, health-poll `/api/health`, auto-rollback on failure. First it runs the schema check in the new image (`entrypoint.sh contract-check deploy`): a pending contracting migration newer than the running version refuses the deploy, restores the previous image and exits 1; there is no override (see *When the schema check refuses* below). An older release than the schema is judged by the image it replaces. `--pull TAG` skips the local build **and** the `docker save \| ssh docker load` transfer — the remote runs `docker pull` + retag directly instead, for a target with its own registry access (e.g. a cloud VM). Implies `--skip-build`. |
| `rollback` | Re-promote `wikantik:rollback` → `wikantik:latest`, force-recreate the service. Refuses, retagging nothing, when an applied migration needs a newer version than the target image's (`contract-check rollback`, run in the current image, or in the target when the current image lacks an applied migration at V100 or later; neither can judge: refused). |
| `up` / `down` / `restart` | Pass-through to `container.sh -e prod` on the remote. |
| `status` | One-screen summary: `ps`, `/api/health` status, disk free, pages + backup size, last 10 log lines. |
| `logs [-f] [SERVICE]` | Tail logs (defaults to `wikantik`). |
| `shell [SERVICE]` | Interactive shell in a remote container (default `wikantik`). |
| `psql [-- ARGS]` | `psql` pass-through in the `db` container. |
| `migrate [--status]` | Ad-hoc migration run (or list applied versions). |
| `pages-push LOCAL_DIR [--mirror]` | rsync local pages → remote. `--mirror` opts in to `--delete` (with confirmation). |
| `pages-pull LOCAL_DIR` | rsync remote pages → local (read-only, never deletes locally). |
| `backup-trigger [TIER]` | Invoke the prod backup sidecar (default: `daily`). |
| `backup-pull [DATE]` | rsync a backup snapshot from the remote to the dev box. |
| `restore REMOTE_PATH` | Sidecar restore + service restart (acquires deploy lock). |

Global flags: `--dry-run` (print commands instead of running), `-h` / `--help`.

**When the schema check refuses.** `deploy` and `rollback` ask the database which migrations are applied or
pending, so the database must be up; a check that cannot run refuses, and there is no override flag.

- "deploy X.Y.Z first" (deploy): deploy that release, then this one.
- "is applied and needs X.Y.Z or newer" (rollback): pick a target at X.Y.Z or newer.
- "neither ... carries every applied migration": both images at hand are older than the schema. Deploy a release
  that carries the applied migrations.
- A refused deploy has already put the new compose files and `.env` on the host. `bin/remote.sh up` would start the
  old image with them; deploy a release that passes, or ship the old files again first.
- The check cannot run (database down, Docker error): fix that first. If the app must come up before that, decide
  by hand that the version fits the schema, and on the host, in `REMOTE_REPO_DIR`:

  ```bash
  docker images wikantik                                        # what is there
  docker pull ghcr.io/jakefearsd/wikantik:X.Y.Z                 # only if X.Y.Z is not (a refused deploy removes its image)
  docker tag ghcr.io/jakefearsd/wikantik:X.Y.Z wikantik:X.Y.Z   # only after a pull
  docker tag wikantik:X.Y.Z wikantik:latest
  bin/container.sh -e prod up -d --force-recreate wikantik
  ```

The version the check compares with is the image's `org.opencontainers.image.version` label, which only the release
workflow sets. An image built any other way (`container.sh build`, `remote.sh deploy` without `--pull`) carries no
version label of ours: it inherits the Ubuntu base image's (for example `26.04`), which is not X.Y.Z and counts as
unknown. An unknown version is refused as soon as a migration with a `contract-since` header is involved.

> **Load testing and load characterization:** see **[docs/developer/LoadTesting.md](../developer/LoadTesting.md)** and `bin/loadtest.sh`.
> **Backup & recovery:** see **[docs/admin/BackupAndRecovery.md](BackupAndRecovery.md)** for the full 3-2-1 topology, restore procedure, and quarterly drill.

---

## 4. Maintenance & operator scripts

The `bin/` directory contains a number of operational tools beyond the main deploy scripts. Most are safe to run repeatedly (they either dry-run by default or prompt before destructive steps). None are called from Maven or CI — they are operator-only tools.

| Script | Purpose | Safety |
|--------|---------|--------|
| `bin/chunker-stats.sh` | Inspect chunk-size distribution for the page corpus without touching the database. Pure in-memory re-chunk. | Read-only. |
| `bin/run-embedding-experiment.sh` | End-to-end driver for the retrieval experimentation harness: index with multiple models, score BM25/dense/hybrid, compare. Requires `kg_content_chunks` populated. | Writes to experiment tables only. |
| `bin/run-experiment-local.sh` | Thin wrapper around `run-embedding-experiment.sh` that sources credentials from `ROOT.xml` and `test.properties`. | Same as above. |
| `bin/smoke-wiki.sh [BASE_URL]` | Functional smoke test: health UP, a page renders, changes feed populated, search returns a hit. Called by `bin/dr-restore.sh` on DR completion. Exit 0 = all checks passed. | Read-only. |
| `bin/curl-probe.sh <duration> <prefix>` | External real-user latency probe: samples three endpoints once per second, logs `(timestamp, endpoint, HTTP code, latency)` to `<prefix>.log`. | Read-only. |
| `bin/trigger-rebuild-indexes.sh [status]` | Kick off the async Lucene + `kg_content_chunks` rebuild via the admin API. Prerequisite for `run-embedding-experiment.sh`. | Triggers a rebuild; idempotent (409 if already running). |
| `bin/deploy-marketing.sh [--dry-run] [--marketing-only] [--site-only] [--build-site]` | Publish the static marketing site (`marketing/`) and, if it has been built by `bin/site.sh`, the generated code-health site (under `/site`) to the nginx docroot on the `cloudflare` host. `bin/deploy-site.sh` is a thin shim for `--site-only`. Prompts for the sudo password interactively. | Requires manual confirmation for the privileged copy step; `--dry-run` changes nothing. |
| `bin/db/audit-retention.sh [--status\|--dry-run]` | Enforce `audit_log` retention: pre-create upcoming monthly partitions; archive-then-drop partitions older than `AUDIT_RETENTION_MONTHS` (default 84 = 7 years). | `--dry-run` touches nothing. The drop phase requires `AUDIT_ARCHIVE_DIR` to be set. |
| `bin/db/audit-retention-install-timer.sh` | Install and enable the `wikantik-audit-retention.timer` systemd timer (monthly). | Idempotent; prompts for sudo. |
| `bin/db/one-shots/` | Environment-specific one-off data fixups. Each file is a standalone script or SQL file intended to be run once per environment (not migrations). Current scripts: `2026-05-20-backfill-chunk-embeddings.sh` (backfill `content_chunk_embeddings`), `reconcile_page_canonical_ids.sh` (reconcile `page_canonical_ids`), `backfill-agent-default-owner.sql`, `null_out_empty_user_attributes.sh` (null out `users.attributes` where it is the empty string), `dedupe_display_names.sh` (make display names unique and presentable and give accounts with no stored uid one; reports stored uids that cannot appear in a mention token and display names equal to another account's login, count only; dry run by default, `--apply` to commit; `PSQL_COMMAND='bin/remote.sh psql --'` runs it against the production container). | Review individually before running; most are idempotent but data-modifying. |
| `bin/tests/test-dedupe-display-names.sh` | Offline guard for `bin/db/one-shots/dedupe_display_names.sh`: a stub `psql` proves the dry run rolls back, `--apply` commits, the apply setting is switched on before the SQL, and the report selects no login or email column. | Read-only test harness. |
| `bin/tests/test-audit-retention.sh` | Pure-filesystem unit tests for `audit-retention.sh` using stubbed `psql`/`pg_dump`/`pg_restore`. No real PostgreSQL required. | Read-only test harness. |
| `bin/tests/test-backup.sh` | Tests for `backup.sh` and `nas-pull.sh` manifest + metrics emission. Stubbed `pg_dump`/`psql`/`rsync`/`curl` — no real PG or ssh. | Read-only test harness. |
| `bin/tests/test-remote.sh` | Tests for `bin/remote.sh`: `--dry-run` smoke checks with a fake `remote.env`, plus failed-deploy and prune-failure runs against stubbed ssh and docker. No real ssh or docker. | Read-only test harness. |
| `bin/tests/test-prune-releases.sh` | Tests for `bin/prune-releases.sh` (which images are kept and removed) against a stub `docker`. | Read-only test harness. |
| `bin/tests/test-container.sh` | Tests for `bin/container.sh`'s test-env / smoke-test compose invocation (base + overlay, `-p wikantik-test`, port 18080) using stubbed `docker`/`curl`; two real `docker compose config` checks, nothing started. | Read-only test harness. |

**`WIKANTIK_SEED_DEV_USERS` and `-e base`**
- Setting `WIKANTIK_SEED_DEV_USERS=true` in `.env` causes the entrypoint to ensure the default admin (admin/admin123, must-change-on-first-login) exists via `bin/db/seed-users.sql`. Fresh databases get the same flagged admin from migrations V002+V039 regardless. **Never set in production.**
- Running `bin/container.sh -e base` starts the stack with the base compose only (no overlays) — useful for debugging compose variable substitution or running the stack without the dev or prod overlay.

---

## 5. Embeddings Administration

The Knowledge Graph was removed; what remains of its admin surface is the embedding index and embedding call monitoring, at **Admin › Embeddings** (`/admin/embeddings`). The **Content embeddings** tab shows index health (chunks and pages embedded, model, dimension), the frontmatter backfill and the list of pages without frontmatter; the **Embedding activity** tab shows about the last hour of in-flight and recent embedding calls. Rebuilds are triggered from the same page or with `bin/trigger-rebuild-indexes.sh`. See [AdminPanel.md](AdminPanel.md) and [IndexRebuild.md](IndexRebuild.md).
