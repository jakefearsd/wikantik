# Scaling step 1: the spare serves reads — design

Status: designed 2026-12-06, **not approved, not planned, not built.** The owner asked for the design to be written in
detail and the work to stop there for now. Blue/green phase 1 (stages A–E, specs `2026-12-02` to `2026-12-05`) is
the base; its decisions stay in force unless this document says otherwise.

## Intent

Phase 1 gave the wiki zero-downtime releases and automatic failover: two app containers ("slots") on one host, one
Postgres, one shared page folder, a Postgres lease that makes exactly one container the writer. The other container
is a warm spare that answers nothing but health checks and runs the previous version for an instant rollback.

The owner's next step (2026-12-06): **after a release has soaked, bring the spare up to the same version and let both
containers serve.** Longer term the owner sees several readers, all content (pages and attachments) in PostgreSQL,
and shared caches (memcached or similar) in front of it to keep that load off the database. The owner's guiding
judgment, recorded here because it rules out whole families of designs:

> "Putting just more and more storage tech behind the wiki seems the path to unreasonable complexity."

So: **one writer, many readers, one durable store (Postgres), caches that may be thrown away.** No NFS, no object
store, no replicated filesystem. Step 1 is the first slice of that road that can be built today, on today's storage,
without painting the later steps into a corner.

## Decisions the owner made

From phase 1 (in force): one writer guaranteed by the lease; failover is automatic; no automatic failback; a short
write pause at a handover is acceptable; clustering is opt-in and one container stays the default.

From 2026-12-06:

1. **Readers, not writers.** Both containers serve; writes stay with the lease holder. (The owner accepted the
   analysis that a second writer means rebuilding page locking, file writes, every background job, TDB2, co-editing
   and rate limiting, for a workload whose writes are tiny next to its reads.)
2. **The spare moves to the current version after a soak.** Until then it keeps the previous version warm, exactly as
   today.
3. **Postgres is the one durable store in the end state**, with caches in front of it. Adding storage systems is an
   anti-goal (above).

Calls this design makes on the owner's behalf are marked *(call)*; each is listed at the end for review.

## Goals

1. **G1. A converged spare serves anonymous reads.** When both slots run the same image, the standby answers
   anonymous `GET`/`HEAD` page, search and asset requests, and the proxy spreads that traffic over both slots.
2. **G2. Nothing a reader sees is wrong for longer than a bounded lag.** A reader is at most a few seconds behind
   for page text and at most one catch-up period behind for search ranking, and it takes itself out of the read pool
   when it falls further behind or cannot tell.
3. **G3. Writers and editors notice nothing.** Logged-in users, every write, co-editing, MCP sessions and admin
   traffic go to the active slot, as today. An editor never reads a page older than the one they just saved.
4. **G4. Failover and releases keep working unchanged.** The reader is still the failover candidate. `release`,
   `rollback`, the hold, the drain and the reboot behaviour are untouched; the read split switches itself off
   whenever the two slots run different versions.
5. **G5. Opt-in, one command each way, no restart.** Turning reads on or off for the spare is one `bluegreen.sh`
   subcommand that takes effect within seconds and needs no container restart and no proxy reload.
6. **G6. Measured.** Before and after numbers for read throughput and latency on the current host, so the owner
   decides about further readers on evidence. Step 1 is allowed to show that one host gains little; it must show it
   with numbers.
7. **G7. The shape carries forward.** The read pool, the reader readiness check, the version gate and the routing
   rules work unchanged for N readers on other hosts once content is in Postgres (see "Where this leads").

## Non-goals

- A second writer, write forwarding, or any form of multi-master.
- More than one host, moving the database to another host, database replicas. (Step 1 must not make them harder.)
- Moving pages or attachments into Postgres. That is step 2 (outline at the end), designed separately.
- A shared cache (memcached). Step 1 keeps each slot's own caches; the shared cache arrives with step 2, when the
  page store makes it worthwhile.
- Sticky sessions, Tomcat session replication, or serving logged-in users from the reader.
- Keeping a warm previous-version spare *and* a converged reader at once (that needs a third slot; see "Approaches").

## Anti-goals (a failure even if everything "works")

- **A reader that writes shared state.** The write guard stays closed on the reader; nothing here opens it. The one
  exception is deliberate and enforced by Postgres: a reader may append to its outbox table and to nothing else (R6.1).
- **A reader that serves a page an editor has just replaced, to that editor.**
- **A reader on a different build serving the SPA**: its `index.html` names asset files the other slot does not have,
  and the browser's next request lands on the other slot and gets 404s. Mixed versions must never share the read
  pool.
- **A reader silently far behind**: a stuck catch-up or a dead page watcher that leaves the reader serving hours-old
  text with a 200.
- **A new storage system.**
- **A read split that is on by default.** Single-container deployments and blue/green deployments that do not ask for
  it behave exactly as today.

## Constraints

- One host (docker1), one Postgres, one shared page folder bind-mounted into both slots; per-slot work volumes
  (Lucene, lucene-hnsw, TDB2).
- Caddy is the front door (`docker/proxy/Caddyfile`), behind the Cloudflare tunnel; it publishes the only host port.
- The standby already starts fully and keeps every derived index current: the page watcher (`PageDirectoryWatcher`,
  3 s) for page caches, references and Lucene; `StandbyCatchUp` (`wikantik.ha.standby.refreshSeconds`, 30 s) for the
  structural index, Page Graph, dense and BM25 chunk indexes, grants, groups and connector config (stage C, C6).
- The standby's database connections are read-only at the server (`GuardedDataSource`), its file writes are refused
  (`ProviderWriteGuard`), and its background jobs are off (`RoleGated`) (stage C, C4–C5).
- Two JVMs on one host share its CPU. The throughput gain is bounded by the host, not by the design.
- The lease row already records the holder's version (`ha_lease.holder_version`, V101).

## Approaches considered

| Approach | What it is | Trade-off | Verdict |
|---|---|---|---|
| **A. Reader standby** | The existing standby, once on the active's version, also serves anonymous reads. Two slots, as today. | Cheapest; reuses every phase 1 mechanism. During a soak there is no reader (the spare runs X-1); after convergence a rollback is a re-release of the old image (zero downtime, about two minutes) instead of an instant handover. | **Chosen** *(call)* |
| B. Third slot | Keep blue/green as is (warm X-1 spare) and add a dedicated reader slot that always runs the active's version. | Keeps instant rollback and adds read capacity at once. A third JVM on the same host competes for the same CPU and RAM (each slot has a 3 GB limit), the compose overlay and `bluegreen.sh` grow a third role, and N-readers arrives before step 2 makes it pay. | Revisit when readers move to other hosts. |
| C. Proxy cache only | Leave the standby idle; put an HTTP cache (Caddy cache module or Cloudflare cache rules) in front for anonymous pages. | Large read relief for little code, but it adds a cache layer with its own invalidation (page saves must purge it), does nothing for failover readiness, and builds nothing towards N readers. | Complementary later; not step 1. |

Approach A matches what the owner described ("take the warm spare to version X and allow both to serve") and leaves
B as a straightforward extension: B is A plus one more reader slot.

## Design

### R1. Two read modes for a standby

A standby is in one of two modes:

- **spare** (today's behaviour, the default): answers health, readiness, metrics and `/admin/ha*` only.
- **reader**: additionally serves the read requests listed in R3.

The mode is decided by the standby itself, every lease poll (1 s), from three facts:

1. **The switch is on.** A new boolean column on the lease row, `ha_lease.standby_serves_reads`, `NOT NULL DEFAULT
   false`, added by migration `V102__ha_read_split.sql` (or the next free number), which also adds `active_version`
   (fact 2) and the reader outbox (R6.1). The switch lives on the lease row because the standby already reads that row
   every second, `bluegreen.sh` already writes it with `psql` inside the db container (no credential passes through
   the script), and a database switch needs no restart and survives one *(call)*.
2. **Same version as the writer.** The standby's own version equals the lease row's new `active_version` column, and
   the lease is held (a holder, not released, not expired on the database clock). `holder_version` cannot serve here:
   it is a boot-preference input that a suppressed acquire leaves unchanged and a give-back restores to the previous
   value (`JdbcLeaseStore.java:69,88`), so it can name a version that is not the one serving. `active_version` is
   written by the active container on every renew once its promotion has finished, and cleared by every release and
   give-back; a standby that reads it empty or stale (lease not held) is a spare *(call)*. Equal versions from the same
   image tag mean identical SPA asset names. The comparison uses the image's full version label including any
   `-SNAPSHOT` suffix; snapshot images are not expected in production *(call)*.
3. **Fresh.** The last page-watcher scan completed within `wikantik.ha.reader.maxWatcherLagSeconds` (default 15) and
   the last `StandbyCatchUp` completed within `wikantik.ha.reader.maxCatchUpLagSeconds` (default 40, four catch-up
   periods at the reader's 10 s, R5), and the last lease read succeeded. These need two new "last completed" timestamps (monotonic clock),
   one on the watcher and one on the catch-up.

**Joining and leaving** *(call)*. A standby joins the read pool only after all three facts have held continuously
for `wikantik.ha.reader.joinSeconds` (default 10) and, after a boot, not before its first catch-up has completed and
`wikantik.ha.reader.warmupSeconds` (default 60) have passed since it became a standby, so a freshly restarted JVM with
cold caches (after a failover or a `converge`) does not take half the anonymous reads at once. It leaves at once when
the switch goes off, the versions differ or the lease row cannot be read; it leaves on staleness only when a bound is
exceeded, and the bounds (15 s, 40 s) are five and four times the normal periods, so one slow scan or GC pause does
not flip it. Reads already in flight when it leaves finish normally; new ones get the hand-off answer (R4).

All three true (and joined) → reader; otherwise spare. Every change of mode logs `ha.reader_mode` (ECS, `event.action`) with
the reason (`switch_off`, `version_mismatch`, `watcher_stale`, `catchup_stale`, `lease_unreadable`) and is visible on
`GET /admin/ha` (new fields `readMode`, `readModeReason`) and as a meter (R7).

The active container ignores the switch: it always serves everything. A promoting, draining or exiting container is
never a reader (draining and exiting already serve reads to requests the proxy sends before its next check; that
stays as it is, spec D3.9).

### R2. Reader readiness: a second health endpoint

`GET /api/health/read-ready`: `200` when the container is **active and ready** or **a standby in reader mode**;
otherwise `503` with `{"role": "...", "readMode": "spare", "reason": "..."}`. It passes `HaRoleFilter` like the other
health paths (it is added to `HaRoleFilter.passes()`) and has the same network restriction as `/api/health/ready`.
The health servlet and `InternalNetworkFilter` live in `wikantik-observability`, so the endpoint is a change there as
well as in `wikantik-rest`. In single mode it answers like `/api/health`.

`/api/health/ready` keeps its exact meaning ("this is the writer"); nothing that routes writes changes.

### R3. What a reader serves

`HaRoleFilter` gains one rule: a STANDBY in reader mode passes a request when it is **read-only** and **on the read
allow-list**; everything else gets today's `503 standby` answer.

Read-only: `GET`, `HEAD` (not `OPTIONS`: CORS preflights go to the writer with the request that follows), and no
request body.

Allow-list *(call; the full table below is the builder's starting point and is fixed by the inventory in R6)*:

| Path | Why |
|---|---|
| SPA shell and static assets (`/`, `/index.html`, `/assets/*`, favicon, `robots.txt`, `sitemap*.xml`, feeds) | The bulk of anonymous traffic; identical bytes on both slots when versions match. |
| Rendered pages: `/wiki/*` (including `?format=md|json`), the SPA routes that render a page | Page reads. |
| Read APIs: `/api/pages/*` (GET), `/api/search`, `/api/bundle`, `/api/briefing`, `/api/pagegraph/*` (GET) | The read side of the REST surface. Their log entries go through the outbox (R6.1). |
| Attachments: `/attach/*` (GET), `/api/attachments/*` (GET) | Images inside pages. `/attach/*` only once it stops creating sessions (R6 item I3). |
| `/api/capabilities`, `/api/health*`, `/metrics` | Already pass or harmless. |

Also on a reader: the anonymous identity probes `GET /api/auth/user|me|session|status`. They only look up the session
(`AuthResource.java:85-91`), and a request reaching a reader carries no identity cookie (R4 rule 2), so the answer is
"anonymous" on either slot; keeping them on the writer would send every anonymous page view to the writer anyway.

Never on a reader, whatever the method: `/api/collab*`, `/admin/*` (except `/admin/ha*`, which already passes), the
rest of `/api/auth/*`, `/login`, `/logout`, `/sso/*`, every MCP endpoint (`/knowledge-mcp`, `/wikantik-admin-mcp`,
`/work-mcp`), `/tools/*`, `/sparql`, `/scim/*`, `/api/work/*`, and anything that creates a session. MCP is excluded
even for read-only tools because an MCP session lives in one JVM and the next call of that session could land on the other
slot; agents stay on the writer *(call)*.

A request that passes and then trips the write guard anyway (a read path that writes, missed by the inventory) gets
today's `503 not-active-writer` answer, which the proxy retries on the writer (R4). It also counts in
`wikantik_ha_refused_writes_total` with a new label `served_as="reader"`, so a missed write path shows up as a metric
instead of as a user-visible error.

### R4. The proxy: two pools

Caddy gets two named upstream sets for the same two slots:

- **write pool**: today's block unchanged (`lb_policy first`, `health_uri /api/health/ready`).
- **read pool**: `health_uri /api/health/read-ready`, `lb_policy least_conn` *(call: least-connections favours the
  less busy JVM; round robin is the fallback if measurement shows no difference)*, the same health intervals as the
  write pool, and the hand-off route below so a reader that turns spare mid-request hands the request to the writer.

Routing (first match wins):

1. Method is not `GET`/`HEAD` → write pool.
2. Request carries a session or identity cookie (`JSESSIONID`, `WikantikUID`, `WikantikAssertedName`, or the legacy
   `JSPWikiUID` / `JSPWikiAssertedName`; R6 item I7) or an `Authorization` header → write pool. This is what keeps
   editors on the writer (G3) and makes read-your-writes hold for them without any lag logic.
3. Path is on the never-on-a-reader list (R3) → write pool.
4. Otherwise → read pool.

The read pool always contains the active slot (its read-ready is 200), so with the switch off or the versions
different it degenerates to "everything to the active", which is today's behaviour. The switch therefore needs no
Caddy reload; the Caddyfile changes once, in the release that ships step 1.

**The hand-off is a must-have, not best effort.** Caddy's own retries (`lb_try_duration`) cover only failures to
connect, not a `503` answer. So the read-pool `reverse_proxy` carries a `handle_response` route matching status `503`
that sends the same request to the write pool (a second `reverse_proxy` inside the route). Every request the read pool
takes is a `GET` or `HEAD` without a body, so re-sending it is safe. This one mechanism covers a reader that left the
pool between health checks, a request carrying an identity cookie that reached a reader anyway (I7), and an
allow-listed path that tripped the write guard (`not-active-writer`). The first build task is a spike that proves it on
the image in use (`caddy:2.11.9-alpine` or its successor), and the e2e suite asserts it (R9). If Caddy cannot do it
cleanly, the build stops and this section is redesigned: without the hand-off, those cases become user-visible
`503`s and G2/G4 do not hold.

### R5. Freshness and its limits

| Data | How the reader learns of a change | Worst case lag |
|---|---|---|
| Page text, rendered HTML, page caches, references, Lucene | `PageDirectoryWatcher` | about 3 s, plus the time to re-render on next read |
| Attachments (bytes) | Shared folder, read directly | none for the bytes; listings as per the watcher (inventory confirms) |
| Structural index (clusters, hubs, titles, aliases), Page Graph | `StandbyCatchUp` | `reader.refreshSeconds` (10 s) |
| Dense and BM25 chunk indexes | `StandbyCatchUp`, on chunk-table change | 10 s after the active's embedding queue has written the chunks (which itself lags the save) |
| Grants, groups, connector config | `StandbyCatchUp` | 10 s |
| Private clusters (`wikantik.access.privateClusters`) | Configuration, identical in both slots by the compose overlay | none |

Two consequences the owner should know:

- **An anonymous reader may see a page up to about 3 s old, and search ranking up to about 10 s behind the embedding queue.** That is the
  price of reads without a shared cache; step 2 removes most of it.
- **A permission change takes up to 10 s to reach the reader.** For anonymous users this matters only when a page is
  made *more* private: the reader could serve it for up to 10 s after the change. Making a page private is an edit
  of the page itself (inline ACL) and so travels at watcher speed (about 3 s); only database grants and group
  changes take the 10 s path. *(call: accepted as is; the alternative is a reader that re-reads grants per request.)*

When serving reads, the catch-up period drops to `wikantik.ha.reader.refreshSeconds` (default 10) *(call)*. The cost
is a listing diff and a few table fingerprints every 10 s, cheap when nothing changed; the dense-index reload on a
chunk change is the expensive part and is the first thing measured (R8). If a full dense reload per change proves
too heavy while serving, the builder makes the reload incremental (reload only the changed pages' chunks) before
anything else.

### R6. The read-path inventory (prerequisite)

Before the allow-list is fixed, the builder audits every path on it for writes and node-local state, the same way
stage C audited boot steps. Each finding is resolved one of three ways: the write is made active-only and skipped on
a reader (with a log line at DEBUG), the write is handed to the writer through the reader outbox (R6.1), or the path
leaves the allow-list.

Known items to settle (from the 2026-12-06 survey; see the appendix for evidence):

| # | Finding | Resolution *(call)* |
|---|---|---|
| I1 | **Search logs are lost on a reader.** `retrieval_query_log` and `briefing_log` entries (search, bundle, briefing) are dropped at submit when the node is not active (`JdbcQueryLogService.log`, `JdbcBriefingLogService`). These tables are a functional input (Content Intelligence, under-served-query sweeps), so a reader that serves search would silently starve them. | **Reader outbox** (R6.1). |
| I2 | **Audit entries pile up on a reader.** Reads raise audit entries: `page.read` on pages whose audit policy opts in, `ACCESS_DENIED` on every denied permission check (an anonymous visitor probing a private page). The audit writer does not poll while not active, so entries sit in the bounded queue (10 000) and, once it is full, every further entry is dropped with a WARN each: a log flood and an audit gap. The audit log is hash-chained (`audit_log.seq`, `prev_hash`, `row_hash`, V036), so a reader can never insert into it directly. | **Reader outbox** (R6.1); the writer chains the entries in drain order. |
| I3 | **`/attach/*` creates an HTTP session for anonymous visitors.** `WikiServletFilter` (mapped to `/attach/*` only) calls `authentication().login(request)`, which calls `request.getSession()`. Rendered pages embed images as `/attach/<page>/<file>` (`remarkAttachments.js`), so one page view with an image hands the browser a `JSESSIONID`, after which rule 2 of R4 routes that visitor to the writer for good, and the reader that issued it holds a session nobody returns to. | **Fix first, in every mode:** an anonymous `/attach/*` GET goes through `SessionRequestClassifier` like every other path and creates no session. Worth doing on its own merits (fewer sessions in single mode). |
| I4 | **Page ETags carry a fingerprint of the deployed `index.html`** (`SpaCacheHeaders`), so they differ between builds. | Covered by the version gate (R1): mixed builds never share the read pool. No change. |
| I5 | **Rate limits are per node** (`RateLimitFilter`, keyed on the client address restored by Tomcat's `RemoteIpValve`). With reads spread over two slots a client gets up to twice its per-client and expensive-path budget. | Accept for step 1 and say so in the operations doc; a shared limiter belongs with the shared cache in step 2. |
| I6 | **MCP sessions live in one JVM** (the SDK's streamable transport; `KeyOnlyMcpAccessFilter` binds session to key in memory) and every MCP call is a `POST`. | MCP stays on the writer (R3). No change. |
| I7 | **Identity cookies**: `JSESSIONID` (node-local session), `WikantikUID` (remember-me, legacy `JSPWikiUID`), `WikantikAssertedName` (legacy `JSPWikiAssertedName`). `RememberMeAuthFilter` would log a `WikantikUID` browser in on the reader (a `login_token` read) and make a session there. | The proxy routes any of these cookies, and `Authorization`, to the writer (R4 rule 2). As a backstop, a reader answers a request carrying any of them with the hand-off `503` before any filter logs it in. |
| I8 | **One admin GET writes** (`GET /api/admin/insights/backlog` upserts `content_opportunity_seen`, fail-soft). | Admin paths are never served by a reader (R3). No change. |
| I9 | **`last_login` and API-key `last_used_at`** are already gated on `Ha::mayWrite` / `isActive` and skipped. | Unreachable on a reader anyway (identity goes to the writer). No change. |
| I10 | **Page views are in-memory metrics only** (`WikiMetrics`, no database counter); the analytics proxy to Umami is a stateless relay. | Each slot reports its own; jakemon already scrapes both slots (`slot` label) and sums. No change. |

Nothing on an anonymous read path writes a page or attachment file (`ProviderWriteGuard.check` is reached only from
put, delete, move, archive and migrate), and nothing on it turns a closed guard into a 500 except through the paths
above.

#### R6.1 The reader outbox

A reader cannot write the log tables and must not try (anti-goal 1, and the audit chain has one writer by
construction). It hands the entries to the writer through a single append-only table:

- `ha_reader_outbox (id BIGSERIAL, kind TEXT CHECK (kind IN ('query_log','briefing_log','audit')), payload JSONB,
  recorded_at TIMESTAMPTZ, reader TEXT)`, in the same migration as the switch.
- **A database guard rail against bugs, not a security boundary.** The migration creates a `NOLOGIN` role
  (`wikantik_reader_outbox`) that has `INSERT` on that one table (and `USAGE` on its sequence) and nothing else, and
  grants it to `:app_user`; `:app_user` itself gets `SELECT, DELETE` on the outbox for the drain. The reader's outbox
  writer uses its own small connection set (like the lease store's), outside the write guard, and runs
  `SET ROLE wikantik_reader_outbox` on each connection, so a code path that wanders onto those connections cannot
  write anything else by accident. It is not a boundary: the same login can `RESET ROLE`, and the reader holds the
  application credential anyway for its read-only pool. A separate login role would add a secret without adding
  protection against anything that can run code in the reader *(call)*.
- **On a reader**, `JdbcQueryLogService`, `JdbcBriefingLogService` and the audit service send their entries to the
  outbox writer instead of dropping or queueing them. It batches (every second or 100 entries), is bounded (drop
  oldest at 10 000 entries in memory, one WARN per minute through the existing `OncePerMinute`, a counter
  `wikantik_ha_outbox_dropped_total`), and never blocks a request. Entries are lost only when the outbox insert itself
  fails (the database is unreachable, when the writer could not log them either); once inserted they survive reader
  and writer restarts.
- **On the active container**, a role-gated drain (every 2 s, at most 500 rows per transaction: about 250 rows a
  second, far above any search rate this wiki sees) moves rows in `id` order into the real tables: query
  and briefing log rows as they are; audit entries through the normal audit service, which assigns `seq` and the
  hash chain at that moment while keeping the entry's original `recorded_at`. Each batch is one transaction: insert,
  then delete the drained rows.
- **Ordering**: audit chain order is drain order, not event time, across nodes. The chain's guarantee (tamper
  evidence) is unaffected; the admin audit view already sorts and filters by time.
- In single mode and in spare mode the outbox is unused and the drain finds nothing.
- Step 2 and later (readers on other hosts) keep this unchanged: it is already a database hand-off.

### R7. Operations

**`bin/bluegreen.sh`** gains:

- `readers on` / `readers off`: sets `ha_lease.standby_serves_reads` with `psql` in the db container, then waits up
  to 15 s for the spare's `/api/health/read-ready` to reach the expected answer and prints the spare's read mode and
  reason. `readers on` with the slots on different versions succeeds, prints `spare stays out of the read pool:
  version_mismatch`, and exits 0: the switch records intent, convergence is a separate step.
- `converge`: recreate the spare slot on the active slot's image (the same steps `release` uses to start a standby,
  without the handover), wait for it to be a healthy standby, then report its read mode. Refused when there is no
  active slot or when the spare already runs the active's image. It removes the warm X-1 spare: the script prints
  that the instant rollback is gone and how to get back (`release <previous image>`).
- `status` shows the switch, each slot's read mode and reason, and the proxy's read-pool membership.

**Release flow with readers on** (nothing new to remember; the version gate does the work):

1. `release X+1`: the spare is recreated on X+1 and takes over. The old active (X) becomes the spare. Versions differ,
   so the spare leaves the read pool by itself. This is the soak, with instant rollback available.
2. After the soak, `converge`: the spare is recreated on X+1, catches up, and rejoins the read pool.
3. A problem found after `converge` is handled with `release X` (zero downtime, about two minutes: boot plus
   catch-up), not `rollback`.

`bin/deploy-release.sh` stays as it is; `converge` is a separate, deliberate command *(call: the owner decides when a
soak is over; nothing converges automatically)*.

**Failover with readers on.** The reader is still the standby: when the active dies, it takes the lease as today,
stops being a reader for the length of its promotion, and becomes the writer. The proxy's write pool follows
`/api/health/ready` as today; its read pool loses the dead slot within a second. Anonymous reads continue on the
promoting slot as soon as its promotion finishes.

**Monitoring (jakemon).** Two new meters, `wikantik_ha_reader{slot}` (1 when the standby is in reader mode) and
`wikantik_ha_outbox_dropped_total`, the gauge `wikantik_ha_outbox_backlog` (rows waiting, reported by the active),
and the `served_as` label on refused writes. These names bind jakemon: the step that ships them adds an `SA-<n>` entry to
`SimpleAgilityDecisionLog` and a line to `SimpleAgilityTelemetryContract` §5, beside SA-38/SA-39. Alert proposal for
jakemon: `WikiHaReaderRefusedWrites` (warning) when `increase(wikantik_ha_refused_writes_total{served_as="reader"}[15m])
> 0`: an allow-listed path writes; `WikiHaOutboxStuck` (warning) when the backlog stays above 5 000 for 10m: the
writer is not draining. No alert on reader mode itself: being out of the read pool is safe.

**Docs.** `docs/admin/WikantikOperations.md` (a section beside §1.26), the wiki `DockerDeployment` and
`BlueGreenReleasesDesign` pages, and this spec published to the wiki under `wikantik-development`.

### R8. Measuring it

On the docker2 replica (stage E's `remote-docker2.env`), then on docker1:

- **First, the real request mix:** a week of docker1's Caddy or Tomcat access logs, split into what R4 would send to
  the read pool and what it would keep on the writer (by method, cookie presence and path). That share bounds the gain
  before anything is built, and the load mix below copies it.

- **Load:** the existing load-test tooling (WikantikOperations, load testing runbook) with an anonymous read mix:
  page views (`/wiki/*`), SPA assets, search, bundle; plus a light editor stream (saves every few seconds) to exercise
  the watcher and the catch-up.
- **Compare:** readers off vs on, same load. Record requests per second at a fixed p95 target, p50/p95/p99 latency,
  host CPU, each JVM's CPU and GC, Postgres connections and query rate.
- **Freshness under load:** time from a save on the writer to the reader serving the new text (target ≤ 5 s p95),
  and from the embedding of a changed page to the reader's search reflecting it (target ≤ 2 × `refreshSeconds`).
- **Dense reload cost** on the reader during an edit stream (CPU seconds per reload, latency impact while reloading).
- **Failover with readers on:** the stage E crash drill again; zero failed anonymous reads beyond the proxy's retry
  window.

The step is a success if it is correct (anti-goals hold, drills pass) even when the throughput gain on one host is
small. The numbers decide whether step 2 is worth starting.

### R9. Testing

- Unit: the read-mode decision (each reason, each transition, monotonic-clock lag), `HaRoleFilter` reader rules
  (allow-list, method, body, never-list, `served_as` counting), `read-ready` answers per role and mode.
- DB test (`PostgresTestDb`): the migration, the switch read on the lease poll, `bluegreen.sh`'s `UPDATE`; the
  outbox role (after `SET ROLE`) can insert into the outbox and is refused everything else (an `UPDATE` of `ha_lease`, an insert into
  `audit_log`); the drain moves query, briefing and audit rows in order, chains audit entries, and rolls a failed
  batch back with nothing deleted (`FaultInjectingDataSource`).
- Unit: an anonymous `/attach/*` GET creates no session (I3), in single mode too.
- IT (`bin/run-tests.sh --module ha`): a standby in reader mode serves an anonymous page, refuses a POST and an MCP
  call, hands a request carrying `WikantikUID` to the writer, logs a search it served into `retrieval_query_log`
  (through the outbox) and an anonymous denied read into the audit log, leaves reader mode on version mismatch (simulated `holder_version`) and on a stalled catch-up.
- E2E (`--module bluegreen`): the Caddy hand-off (a reader forced to answer `503` mid-test; the client sees a 200 from
  the writer), `readers on`, anonymous reads reach both slots (by a response header naming the slot,
  added for this *(call)*: `X-Wikantik-Slot`, only when lease mode is on), a logged-in request always reaches the
  writer, `release` drops the spare from the read pool, `converge` brings it back, a crash drill with readers on.
- Shell tests for the new `bluegreen.sh` subcommands, in the style of `bin/tests/`.

## Where this leads (outline, not designed)

**Step 2: pages and attachments in Postgres, a shared cache in front.** The owner's end state: readers that hold no
content of their own, so a reader can run on any host.

- A database page provider (page text, version history, page properties as rows; attachments as `bytea` or large
  objects, versioned the same way) replaces `VersioningFileProvider` behind the existing provider interface. The write
  guard already covers it: the reader's connections are read-only at the server.
- Change notification through Postgres `LISTEN/NOTIFY` (one channel; the payload names the page and version) replaces
  the page-folder watcher and most of `StandbyCatchUp`'s polling. Lag drops from seconds to milliseconds and the shared
  folder disappears.
- A shared cache in front of the database: the opt-in `wikantik-cache-memcached` module already implements the
  `CachingManager` contract (not wired into the WAR today). Rendered pages and attachment bytes keyed by
  `(page, version)` never need invalidation, only eviction; the "latest version of page P" pointer is invalidated by
  the same NOTIFY.
- Lucene, lucene-hnsw and TDB2 stay per-node derived indexes, rebuilt from the database; each reader keeps its own.
- What has to move with it: `pages-push`, the repo mirror and backups (today file-based), and prod's CRLF and footer
  conventions (CLAUDE.md, corpus divergence).

**Step 3: readers on other hosts, then a database replica.** The proxy's read pool gains remote readers (G7: the same
health endpoint and routing). The database moves to its own host; later a streaming replica serves reader queries,
which is where `holder_version`-style gates come back as "replica lag" gates.

Each step is designed and approved on its own.

## Calls made on the owner's behalf (review these)

1. Approach A (reader standby) over a third slot or a proxy cache.
2. The switch lives on the lease row and needs no restart.
3. The version gate compares the full image version string.
4. Freshness bounds: watcher 15 s, catch-up 40 s; catch-up every 10 s while serving reads.
5. Least-connections balancing in the read pool.
6. MCP endpoints stay on the writer, even read-only tools.
7. Grants and group changes may take up to 10 s to reach an anonymous reader.
8. `converge` is manual; nothing ends a soak automatically.
9. An `X-Wikantik-Slot` response header in lease mode, for tests and diagnosis.
10. The reader outbox: a reader's query, briefing and audit entries reach the writer through one append-only table;
    a `NOLOGIN` role is a guard rail against bugs, not a security boundary; audit chain order becomes drain order.
11. Anonymous `/attach/*` stops creating sessions, in every mode.
12. Per-node rate limits are accepted for step 1 (a client can get twice its budget).
13. A new `ha_lease.active_version` column for the version gate, instead of `holder_version`.
14. The Caddy hand-off (`handle_response` on `503`, re-sent to the write pool) is a must-have, proven by a spike first.
15. Join after 10 s of good state and, after a boot, a 60 s warm-up; leave at once except on staleness.
16. Anonymous identity probes (`GET /api/auth/user|me|session|status`) are served by readers.

## Left to the builder

- The exact allow-list, from the R6 inventory.
- Whether the "fresh" check uses the watcher's scan or its last-event time.
- The Caddy matcher syntax for cookies and the hand-off route (within R4's requirement).
- Incremental dense reload, if R8 shows the full reload is too heavy.

## Appendix: read-path survey (2026-12-06)

Read-only code survey at commit `5a996b4d6e` (no runtime checks). Evidence for R6, with file references:

- Query and briefing logs dropped at submit when not active: `JdbcQueryLogService.java:86-90`,
  `JdbcBriefingLogService.java:72-76`; callers in `SearchResource`, `BundleResource`, `BriefingResource`,
  `AssembleBundleTool`, `GetBriefingTool`, `SearchWikiTool`.
- Audit: `PageReadHandler.java:222-246` (`page.read`), `DefaultAuthorizationManager.java:133` (`ACCESS_DENIED`),
  `AuditEventListener.java:48-52`; queue bound 10 000 (`AuditWiringHelper.java:54,77`), WARN per drop
  (`DefaultAuditService.java:43-49`), writer idle while not active (`AuditWriterThread.java:128-134`); chain columns
  in `V036__audit_log.sql`.
- Sessions: anonymous requests use a shared guest and create no session (`WikiSession.java:386-396`,
  `SessionRequestClassifier.java:55-89`); `/attach/*` exception via `WikiServletFilter.java:118` and
  `DefaultAuthenticationManager.java:181` (web.xml mapping 443-449).
- CSRF on `/api/*` and `/admin/*` is an Origin check with no token (`CsrfProtectionFilter.java:56-66`); nothing is
  issued on a GET.
- Cookies: `CookieAuthenticationLoginModule.java:75-76` (`WikantikUID`), `CookieAssertionLoginModule.java:60-61`
  (`WikantikAssertedName`); `RememberMeAuthFilter.java:75-101`.
- MCP transport in memory: `McpEndpointBootstrapper.java:147-165`, `KeyOnlyMcpAccessFilter.java:50-66`;
  `file_agent_report` fails soft on a refused store (`FileAgentReportTool.java:150-157`).
- Rate limits: `RateLimitFilter.java:257-289` (per node, web.xml 143-149); MCP and `/tools` limiters default off.
- Cache headers: `SpaCacheHeaders.java:55-135` (ETag includes the shell fingerprint), `CacheHeaderFilter.java:64-85`
  (hashed assets immutable), `AttachmentServlet.java:270-285` with `ConditionalGet.java:52-54` (deterministic,
  Last-Modified only); `?format=md|json` and `/api/pages/*` set no validators.
- Not verified: the full `/work-mcp` and admin MCP tool lists (irrelevant: never on a reader); where
  `file_agent_report`'s hourly counter lives (likewise).
