# Blue/green releases, stage C (roles) — design

Status: approved by the owner (2026-12-03); built on main (unreleased); lease mode tested, not deployed.
A container shut down during promotion keeps the lease until it expires (the standby then waits out the expiry); SIGTERM during PROMOTING does no handover.
Earlier stages: `2026-12-02-blue-green-stages-a-b-design.md` (A shipped in 2.8.14, B in 2.8.16). Its section
"What stage C must do for the lease to be safe" is binding here and is restated where it applies.

## Intent

Wikantik runs unattended. Phase 1 of scaling it puts two app containers on one host, sharing one database and one
page folder. One is **active**: it takes all traffic, does every write and runs every background job. The other is
a **standby**: it runs the wiki with writing switched off, keeps itself current, and takes over by itself when the
active one fails. Stage C builds that machinery inside the app. Stage D adds the proxy, the two-container compose
file and the deploy scripts that use it; stage E drills failover and rollback.

## Decisions the owner made

From 2026-12-02 (still in force): the spare is the **previous version**, kept warm; a **short write pause** at
cutover is acceptable; failover is **automatic**; one active writer is guaranteed by a **Postgres lease**;
clustering is **opt-in** and one container stays the default.

From 2026-12-03:

1. **Failover time.** A few minutes would be acceptable; faster is better at limited extra cost.
2. **Warm standby.** The standby runs the whole wiki with writing switched off and keeps catching up (approach A
   below), even though that is more code than starting the wiki on takeover. Shorter downtime wins.
3. **No automatic failback.** After a failover the previous version stays active. The crashed container rejoins as
   the standby; switching back is the owner's deliberate act.

## Goals

1. With the feature on, at most one container writes at any time, including when one freezes and wakes up later.
2. When the active container dies, the standby is serving within about 40 seconds, unattended.
3. A database outage never causes a failover.
4. A planned handover (stage D's release cutover) pauses writes for a few seconds, not for a lease period.
5. A background job added later that forgets the role check cannot become a second writer: its writes are refused.
6. With the feature off (the default), behaviour is exactly today's.

## Non-goals

- The proxy, the blue/green compose file, deploy and rollback scripts, jakemon alert rules (stage D).
- Failover and rollback drills (stage E).
- The standby serving reader traffic. It answers health and readiness only.
- Surviving the loss of the host or the database. Both stay single points of failure.
- Keeping MCP sessions, live co-editing connections or half-finished SSO sign-ins across a switch: clients
  reconnect. Server sessions are restored by remember-me (stage B).
- Demoting a running container in place. A container that stops being active exits and restarts as the standby.

## Anti-goals

- A standby that writes anything shared (database rows, page files) before it holds the lease.
- A switch caused by a slow or briefly unreachable database.
- A container flapping between versions while nobody watches.

## Constraints

- The same image serves docker1, the cloud overlay, staging, tests and bare metal. Defaults keep one container
  working with no new setting.
- The previous version must be able to run on what this version leaves (stage A rules; V101 below is expand-only).
- Database access goes through `com.wikantik.jdbc.Jdbc`; tests run on `PostgresTestDb`. Migrations are DDL only.
- TDD; new `wikantik.*` keys declared in `ini/wikantik.properties` and the generated references regenerated.
- The two containers each need **their own work folder** (`wikantik.workDir`): the Lucene index and the ontology
  store (TDB2) lock out a second process. Both are rebuildable from the pages and the database.

## Approaches considered

| Approach | Failover | Cost |
|---|---|---|
| **A. Warm standby — chosen by the owner** | ~30–40 s: lease wait plus a short final catch-up | Role check in each writing job, catch-up for the areas the page watcher does not refresh, a write guard |
| B. Start the wiki on takeover | ~50–60 s: lease wait plus a 15–20 s start plus index catch-up | Least code, nothing can go stale; a release switch holds all traffic ~20 s; a standby that cannot start is found only when needed |
| C. Apply each change as it happens (event feed) | Fastest | Most code; an event format the old and new versions must both understand, fragile across releases |

Measured on production 2.8.16 (2026-12-03): the wiki starts in about 15 s; the Page Graph index rebuild takes
5.3 s for 1,234 pages; loading 25,253 dense vectors takes about 2 s.

## Design

### C1. Mode

`wikantik.ha.mode = single | lease`, default `single`. In `single` nothing below runs: no lease, no write guard, no
role filter; readiness equals health. Everything else in this document applies to `lease` mode only.

Each container has a **holder id**: `wikantik.ha.holderId`, blank meaning the host name plus a random id made at
start (so a restarted container is a new holder).

### C2. The lease

Migration `V101__ha_lease.sql` (expand only): table `ha_lease` with one row per lease name (`active`): `holder`
(nullable), `epoch` (bigint, starts 0), `expires` (timestamptz), `renewed` (timestamptz), `released` (boolean),
`holder_version` (text), `last_takeover` (timestamptz, nullable), `takeover_kind` (`planned|unplanned`, nullable),
`hold` (boolean: switching suspended). The row is inserted by the migration (`ON CONFLICT DO NOTHING`). All times
come from the database's `now()`; the app never compares its own wall clock with the database's.

Operations, each a single conditional `UPDATE`, through a `Jdbc` that bypasses the write guard (C5):

| Operation | Effect | Succeeds only if |
|---|---|---|
| acquire | holder = me, epoch + 1, expires = now() + lease, released = false, last_takeover, takeover_kind | the row still has the epoch the caller saw, and it is released, never held (epoch 0), or expired; and `hold` is false |
| renew | expires = now() + lease, renewed = now() | holder = me and epoch = mine (expired or not) |
| release | holder = null, released = true, expires = now() | holder = me and epoch = mine |
| set/clear hold | hold = true/false | admin only (C9) |

Defaults: `wikantik.ha.lease.seconds = 30`, `wikantik.ha.lease.renewSeconds = 10`,
`wikantik.ha.lease.deadlineSeconds = 20` (must be below the lease; refused at start otherwise).

### C3. The active container

- **Renewing.** Every `renewSeconds`, the active container first probes **itself** over HTTP on the loopback address
  (`GET /api/health`, full filter chain, 5 s timeout). Only if the probe succeeds does it renew. A hung request path
  therefore stops renewing.
- **Deadline.** Just before each renew it reads the JVM's monotonic clock (`t0`). When the renew succeeds, its
  deadline becomes `t0 + deadlineSeconds`. The deadline is shorter than the lease and measured from before the
  request, so it always passes before the database considers the lease expired.
- **Past the deadline** (renewals failing, database unreachable, or the process frozen): the write guard closes
  (C5) and the container logs `ha.deadline_passed`, but it does **not** exit. It keeps trying to renew. A renew
  succeeds only while the row still has its holder and epoch, even if the lease has expired meanwhile (renew does
  not require an unexpired lease). On success the guard reopens. This is what keeps a database outage from causing
  a switch: when the database returns, the active container renews within one renew interval (10 s), well before
  the standby's window (a full lease period of successful reads) can fill.
- **Lease taken** (a renew updates no row because the epoch or holder changed): the container logs
  `ha.lease_lost` and the process exits with a distinct code. Compose restarts it and it comes back as a standby.
- A frozen process that wakes meets the deadline check in the write guard before its next write, then finds the
  lease taken at its next renew and exits.
- A request path that hangs while the process stays up stops renewing; the standby takes over and the hung
  container never writes again (its guard is closed). It cannot restart itself; stage D must restart a container
  whose health check keeps failing (Docker's `restart: always` does not act on health).

### C4. The standby container

- **Starts fully** (search, Page Graph, dense index, ontology on its own work folder) with the write guard closed.
- **Role filter.** A servlet filter first in the chain answers every request with `503` and `Retry-After: 5`,
  except `/api/health` (liveness), `/api/health/ready` (C8), `/metrics`, and `/admin/ha/*` (C9).
- **Background jobs.** Every job that writes shared state or calls out runs only while active. From the stage C
  inventory (2026-12-03), these are: the embedding queue and the boot-time embedding reconcile; connectors; work
  claim sweeper and notification dispatcher (webhooks, email); insights effect evaluation and reader analytics;
  the nightly retrieval-quality job and bundle eval; ontology rebuild/compaction and per-save ontology sync (these
  write only the TDB2 store in the work folder, not the database); drift sweep; collab tick and publishing; structural-index `persistCanonicalId`; the remember-me file
  import; audit writing; query and briefing logs; API-key last-used; the hooks that run after an ontology rebuild
  (citations `reconcileAll`, the drift sweep). Jobs that write only the container's own work folder run on the
  standby: Lucene indexing, reference snapshots, and building or updating its own TDB2 store (including
  `rebuildIfEmpty` at start, since a new standby's work folder is empty).
- **Starting with the guard closed.** A write refused by the guard during start-up is logged and never aborts the
  remaining boot steps (today most steps abort the rest on failure). The plan includes an audit of every boot step
  and every `POST_SAVE_BEGIN` listener for shared writes; each one found is either made active-only or deferred
  to promotion (C7).
- **Watching the lease.** Every `wikantik.ha.standby.pollSeconds = 5` *(1 since stage E)* it reads the lease row. It keeps a window,
  measured on its own monotonic clock, during which every read succeeded and the row's `(epoch, renewed)` did not
  change. Any failed read resets the window. It acquires when either:
  - the lease is **released** or **never held** (epoch 0): at once; or
  - the lease is **expired** on the database clock **and** the window has lasted a full lease period: so a database
    outage, during which nothing can renew, never by itself causes a takeover.
- **Hold.** If `hold` is set, it never acquires; it logs `ha.failover_suppressed` once per minute while the lease
  is expired.

### C5. The write guard

One `WriteGuard` per container, open only while the container is active and before its deadline.

- **In the database.** In lease mode the app's `DataSource` is wrapped: every connection lent while the guard is
  closed is put in read-only mode **at the server** (`default_transaction_read_only`), and put back when returned.
  PostgreSQL then refuses any write, whichever path it takes: every `Jdbc` method (including
  `insertReturningKey`, `batchReturningKeys`, `withConnection` and `INSERT … RETURNING` through a query), raw
  connections, functions. Transactions that only read keep working.
- **At each statement.** `Jdbc` also checks the guard (and so the deadline) before every statement that can
  write, so a connection lent before the deadline passed cannot start a new write after it. A refused write throws
  a dedicated `SQLException` subclass; callers already log failures. One transaction already in flight when a
  process freezes can still commit; that is the same accepted risk as the single late page save (C11).
- The page and attachment providers check it **immediately before a file is put in place**:
  `AbstractFileProvider.putPageText` before `AtomicFileWriter.write`, `VersioningFileProvider` before archiving the
  old version and before writing `page.properties`, `deleteVersion`, `movePage`, and the attachment provider's
  writes.
- The lease store uses its own connections, which are never made read-only. The work-folder-only writers are
  not covered by the guard.
- In `single` mode the guard is always open and costs one field read.

This is the safety net behind goal 5: a job that forgets its role check gets refused writes on the standby, with
a WARN, instead of becoming a second writer.

### C6. Catching up

The existing page-folder watcher (`PageDirectoryWatcher`, on by default, 3 s) stays on in the standby. For a page
changed by the other container it already clears the page caches, updates references and reindexes Lucene within
seconds. It does not refresh the structural index, the Page Graph, the ontology, the dense index or anything held
from the database.

One `StandbyCatchUp` routine covers the rest. It runs every `wikantik.ha.standby.refreshSeconds = 30` on the
standby, once more at promotion, and does nothing when nothing changed. Its driver is the page provider's listing
compared with what the routine last saw (name, version, last modified), giving changed, added and deleted pages.

For those pages it repeats the watcher's work as a backstop (cache invalidation including the for-agent cache,
references, Lucene), queues them for the ontology's per-page sync (work folder only), and, when any page changed,
rebuilds the structural index (clusters, hubs, titles, aliases) and invalidates the Page Graph snapshot.
Independently of pages it reloads the dense and BM25 chunk indexes when the chunk table has changed since the
last reload, refreshes permission grants (`DatabasePolicy.refresh()`) and connector configuration
(`ConnectorConfigService.rebuild()`), both of which exist, and reloads groups (`DefaultGroupManager`), which gains
a reload. On the standby the structural-index rebuild must not persist canonical ids (it writes `page_canonical_ids`
today); it gains a no-persist mode.

### C7. Promotion and handover

**Promotion** (the standby acquired the lease): final catch-up; open the write guard; run the deferred boot-time
writes found by the audit in C4 (at least the embedding reconcile, `persistCanonicalId`, the remember-me file
import, and citations `reconcileAll` plus a drift sweep if the standby rebuilt its ontology); start the active-only jobs; mark
ready. Log `ha.promoted` with the epoch, the takeover kind and how long promotion took. Target: under 10 s.

**Planned handover** (`POST /admin/ha/step-down`, used by stage D): readiness turns `503 draining`; new write
requests get `503` with `Retry-After`; in-flight requests finish (bounded by `wikantik.ha.drain.seconds = 10`);
live co-editing sessions are closed (each stores its snapshot); parked co-editing polls are answered so clients
reconnect; active-only jobs stop; the audit queue drains; the lease is **released**; the process exits normally and
restarts as the standby. The standby sees `released` and takes over at once. The write pause is the drain plus the
standby's final catch-up.

**Shutdown** (SIGTERM, for example `docker stop`): the same sequence as a planned handover, started by a Tomcat
`Server` lifecycle listener on `before_stop`, so it runs while the connector still accepts and before Tomcat's
own graceful wait. A webapp cannot register such a listener, so it ships as a small jar in the image's Tomcat
`lib` folder, listed in `docker/config/server.xml` (part of the image), and asks the webapp to drain over the
loopback address. In `single` mode the webapp answers at once and nothing changes. Bare-metal installs may add the
same line to their `server.xml`; without it, shutdown behaves as today. If no standby is running, releasing the
lease costs nothing.

### C8. Readiness

`GET /api/health/ready`: `200` only when the container is active, promotion has finished and it is not draining;
otherwise `503` with `{"role": "standby" | "promoting" | "draining"}`. The proxy in stage D routes on it. In
`single` mode it answers like `/api/health`. `/api/health` itself keeps meaning "this process is alive and can
reach the database", so Docker keeps a healthy standby running. Same network restriction as `/api/health`.

### C9. Admin

`GET /admin/ha` (role, holder, epoch, lease expiry, last takeover and its kind, hold), `POST /admin/ha/step-down`,
`POST /admin/ha/hold` and `DELETE /admin/ha/hold`. Admin only (`AdminAuthFilter`). No UI in this stage. These
paths pass the standby's role filter so an operator can inspect either container.

### C10. Flapping and alerts

When a standby would take over **unplanned** within `wikantik.ha.failover.holdMinutes = 30` of the previous
unplanned takeover, it sets `hold` instead of taking over and logs `ha.failover_suppressed` (the 2026-12-02 rule:
a second failure soon after a failover stops further switching).
The wiki stays on whichever container is active; if that one has also died, the wiki is down until the owner
clears the hold. Planned handovers never count.

Events, as ECS log events with `event.action`: `ha.promoted`, `ha.deadline_passed`, `ha.lease_lost`, `ha.stepped_down`,
`ha.failover_suppressed`, `ha.stale_write` (C11). Metrics: role, epoch, seconds since the last renew. Alert rules
belong to jakemon (stage D wires them). The event names and fields bind jakemon, so they get a new
`SA-<n>` entry in `SimpleAgilityDecisionLog` and a section on `SimpleAgilityTelemetryContract` in the same work.

### C11. The frozen-writer save

The accepted remaining risk (stage A/B design): a container frozen after its last guard check can complete one save
after another has become active.

- **History is not overwritten.** When archiving the previous version finds `OLD/<page>/<n>.txt` already present,
  it compares contents. Identical (what a crash between the copy and the page write leaves behind): carry on, as
  today. Different (a second writer already moved the page on): refuse the save. This is safe in `single` mode.
- **Temp files cannot clash.** Both containers run Java as process 1, and `AtomicFileWriter` names temp files by
  process id and a counter starting at 0. The temp name gains a random part (also fixed in `single` mode).
- **Detection, best effort.** Each save records the lease epoch in that version's `page.properties` (`ha.epoch`).
  The active container logs `ha.stale_write` with the page name when it meets a version whose `ha.epoch` is lower
  than its own and that was written after its promotion: when the watcher reports a change to the live page file,
  and when the active container next saves that page. Versions with no epoch (an operator's `pages-push`) are not
  flagged. The watcher ignores a page for 5 s after the container's own save of it, so a late save inside that
  window is caught only at the next save, or refused outright by the archive rule above.

Co-editing needs nothing here: every accepted update is stored before it is applied, and a session reloads from
its latest snapshot plus the stored updates after it, so a crash loses no accepted edit.

## The first release with stage C

The previous version of the first release containing stage C has no lease code: run beside it, it would be a
second writer. Stage D's scripts must refuse to run two containers unless both images report lease support
(`/api/capabilities` gains `ha: {mode, leaseSupported}`). Until then lease mode is tested, not deployed.

## Testing

| Part | Proof |
|---|---|
| C2 | `PostgresTestDb`: acquire/renew/release, epoch increments, a stale epoch loses, two contenders at once and exactly one wins, `hold` blocks acquire |
| C3, C4 | A role state machine driven by a fake clock and a fake lease store: renew only after a good probe; deadline passes before expiry; past the deadline the guard closes and a later renew with the same epoch reopens it; exit only when the lease is taken; the window resets on a failed read; after a simulated 60 s database outage the active keeps the lease and the standby does not take over; immediate takeover on release; a guard refusal during a boot step does not stop start-up |
| C5 | On `PostgresTestDb`: a connection lent while the guard is closed refuses `INSERT`, `INSERT … RETURNING`, `insertReturningKey`, `batchReturningKeys` and a write through `withConnection`, and still reads; a connection returned and lent again after the guard opens writes; `Jdbc` refuses a write after the deadline on a connection lent before it; each provider write is refused when the guard closes just before the file would be put in place; the lease store is not refused |
| C6 | A page changed outside the container is found by search, references, Page Graph and cluster index after one catch-up; a deleted page disappears; nothing runs when nothing changed |
| C7, C8 | Step-down: readiness turns 503, in-flight requests finish, the lease is released, the process exits normally; SIGTERM does the same |
| C10 | A second unplanned takeover inside the window sets `hold` instead; planned handovers do not count |
| C11 | An existing archive file with the same content lets the save through; one with different content refuses it; temp names differ between two writers with the same process id; a lower-epoch version raises `ha.stale_write` on the watcher path and on the next save, a version with no epoch does not |
| End to end | New IT module: two app instances on one database and one page folder, separate work folders. A page saved on the active one is found on the standby after a catch-up; killing the active makes the standby ready within 45 s; step-down hands over in under 15 s; a second kill inside the hold window does not switch |

## Order

C5 guard and C11 file-safety fixes first (useful and safe in `single` mode), then C2 lease, C3/C4 roles, C6 catch-up,
C7/C8 promotion, handover and readiness (with the boot-write audit before C7), C9 admin, C10 events and hold,
end-to-end IT last.

## Left to the builder

Class and package names; how jobs learn the role (listener or check per tick); how the chunk-table change is
detected cheaply; the exact exit code; the IT module's harness for two instances.
