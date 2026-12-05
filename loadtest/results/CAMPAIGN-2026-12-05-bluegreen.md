# Soak and profiling 2026-12-05: what does blue/green cost?

Question (owner): compared with a single container on the same data and host, what does the blue/green
topology (Caddy proxy, an active slot, a warm standby polling the lease every second and catching up in the
background) change in latency, throughput, memory, database load and long-run stability?

## Environment

- **Target:** the docker2 replica (compose project `repo`; Ryzen 7 5800U, 16 threads, 30 GB; jakemon, backoffice
  and umami stacks resident but idle), production data restored 2026-12-04: 1,238 structural pages, 25,257 chunks
  and embeddings, `lucene-hnsw`, app 3 GB and db 2 GB limits as on docker1, collab and work on.
- **Image:** the published **2.9.0** (`ghcr.io/jakefearsd/wikantik:2.9.0`) in both topologies. `bin/bluegreen.sh
  release` was run twice, so both slots ran it; the single runs used the same image through `remote.sh topology
  single` (`wikantik:latest` is re-tagged to the active slot's image). Pre-campaign state was stage-E main builds.
- **Load generator:** k6 v2.0.0 on docker2 against `http://localhost:8080` (the Caddy proxy in blue/green, the
  published container port in single mode). Rate limiter exempted for the private ranges
  (`WIKANTIK_RATELIMIT_EXEMPT_CIDRS`, one line appended to the replica `.env`, removed at the end). Harness:
  `bin/loadtest.sh` unchanged; a staged copy of `loadtest/lib/config.js` on docker2 adds zero-effect thresholds so
  `--summary-export` carries per-surface p50/p95/p99 (`K6_SUMMARY_TREND_STATS`). The 2 write VUs use the MCP key
  path (`mcpWriteCycle`), so write latency is inside the `mcp_tool` surface.
- **Accounts:** replica-only admin `perfbot` and an `all`-scope key (inserted with psql, deleted at the end).
- **Sampling:** every 10 s: `docker stats` (slots, proxy, db), `jstat -gc` and VmRSS inside each JVM,
  `pg_stat_activity` / `pg_stat_database`, host MemAvailable and CPU. JFR (`profile` settings) through
  `jcmd 1 JFR.start` in each slot container (same method both topologies), reduced with `bin/lib/jfr-cpu-report.py`.
  Standby lag: a 5-30 s poller of each slot's `/metrics` (`wikantik_search_hybrid_vector_index_size`,
  `wikantik_structural_index_pages`).
- Raw outputs: `loadtest/results/bluegreen-2026-12-05/<run>/` (`k6-summary.json`, `samples/*.csv`, `*.jfr`, JFR
  reductions; JFR, JSON and logs are not versioned). Runs: `B0..B4` blue/green, `S0..S4` single, `R0..R3` a
  single-mode re-run of S0..S3 (see Harness notes), `B0b` idle blue/green without JFR, `B5` standby-lag test.

## Headline (single vs blue/green, same image, same host)

| run | load | topology | req/s | p50 / p95 / p99 ms | failed |
|---|---|---|---:|---|---:|
| S1 / B1 | 40 read + 10 admin, 3 min | single | 54.7 | 2.1 / 29.7 / 110* | 0.08% |
| | | blue/green | 54.3 | 2.4 / 28.5 / 65.6 | 0.15% |
| S2 / B2 | + 2 write VUs | single | 56.4 | 2.0 / 28.9 / 60.8 | 0.18% |
| | | blue/green | 56.7 | 2.4 / 28.6 / 58.9 | 0.14% |
| S3 / B3 | stress ramp to 400 read + 10 admin + 2 write | single | 157.7 | 1.4 / 22.6 / 36.4 | 0.20% |
| | | blue/green | 157.2 | 1.9 / 24.6 / 41.4 | 0.19% |
| S4 / B4 | soak 60 min, 40 + 10 + 2 | single | 56.8 | 4.5 / 34.9 / 60.4 | 0.15% |
| | | blue/green | 56.9 | 5.1 / 35.6 / 55.7 | 0.17% |

\* S1 p99 is a cold-JIT tail on the first run after a restart (bundle/search p99 260-480 ms); B1 ran on a
JVM that had already served the idle run. The "failed" rate is the 403s from private clusters/ACL pages on the
`page` surface (same pages both topologies, as in 2026-11-20); no 5xx, nothing shed, no 429.

Per surface, S2 vs B2 / S3 vs B3 (p50 / p95 ms):

| surface | S2 | B2 | S3 | B3 |
|---|---|---|---|---|
| page read | 1.3 / 2.0 | 1.7 / 2.5 | 0.9 / 1.7 | 1.4 / 2.8 |
| search | 13.0 / 19.5 | 14.0 / 20.3 | 10.6 / 18.9 | 12.5 / 22.2 |
| assemble_bundle | 11.1 / 13.4 | 11.5 / 13.6 | 8.8 / 13.3 | 9.3 / 14.2 |
| retrieve_context | 14.5 / 20.1 | 15.1 / 21.2 | 10.9 / 19.6 | 13.0 / 22.6 |
| mcp tool calls (incl. writes) | 1.3 / 26.2 | 1.6 / 26.4 | 1.0 / 26.3 | 1.3 / 28.1 |

Bottom line: **blue/green costs about 0.4-0.5 ms at p50 and 1-3 ms at p95 under stress, no throughput loss and
no new errors.** Active-slot CPU per request is the same: JFR execution samples per 1k requests were 399 / 390 /
341 (B1/B2/B3) against 424 / 400 / 324 (S1/S2/S3).

## Resource cost

| | single | blue/green |
|---|---|---|
| idle, app CPU (B0b, no JFR) | 0.7% (aged JVM, R0) | active 0.4%, standby 0.7% |
| RSS idle (fresh restart) | 1.20 GiB | active 1.5-1.7, standby 1.4 then 2.0 GiB after catch-up reloads |
| soak RSS start to end (B4 / S4) | 2.55 to 2.71 GiB | active 2.27 to 2.70; standby 1.54 to 1.51 GiB |
| two-JVM RSS peak | n/a | 2.70 + 1.60 = 4.3 GiB; host MemAvailable never under 20.8 GiB of 30 |
| proxy (Caddy) | none | 0.4% idle, 4.7% at 55 req/s, 12.6% at 157 req/s, 19-50 MiB |
| db connections (limit 200) | 13 idle, 18-31 under load | 17 idle (active 4, standby 4, +local), 21-25 under load |
| db transactions/s, idle | 0.5 | 2.4 |
| db transactions/s, soak | 89 | 172 (see Finding 1) |
| db CPU, soak | 14.6% | 14.7% |

The standby costs little: **1.2% average CPU during the 60-minute soak**, 0.7% idle, 7.9% average over B2 and a
165% spike lasting seconds in B3 when a catch-up reloaded the chunk indexes after writes. In its mid-soak 10
minute JFR the standby took 154 CPU samples (about 0.5% of one core): `ReferenceSnapshotStore.write` 27%,
`DefaultReferenceManager.currentSnapshot` 22%, `DefaultLuceneIndexer.getIndexedPageNames` 14%. Its GC was 13
young collections in an hour.

## Finding 1: every connection lend runs an extra `SET` round trip, doubling database transactions

`GuardedDataSource.guarded()` (wikantik-jdbc, `GuardedDataSource.java` lines 74-90) executes `SET
default_transaction_read_only = on|off` on **every** `getConnection()`, plus a `commit()` when autocommit is off.
Under load, `pg_stat_database` transactions per second are 109 / 169 / 213 / 172 (B1 to B4) against 58-63 / 83-91
/ 108 / 89 single, a constant extra of about one transaction per borrowed connection. Cost today is small
(GuardedDataSource is 0.9% of active CPU samples in B2, 0.4% in B3; db CPU unchanged at about 15%), but it is
the only new frame in the active hot path and it is a network round trip inside every request's latency.
**Proposal:** remember the last value set per physical connection (a flag on the unwrapped connection, or Hikari
`connectionInitSql` for the initial value plus a one-time `SET` when the guard flips), and issue the `SET` only on
a change; an idle standby already adds 2 transactions/s of its own (lease poll plus catch-up probes), which is
fine.

## Finding 2: soak drift in both topologies: `SessionEventDispatcher` grows to a third of CPU in an hour (not a blue/green effect)

The soak shows a drift identical in single and blue/green. Sample share of
`SessionEventDispatcher.actionPerformed` (the deepest wikantik frame):

| point in the run | B (active) | S |
|---|---|---|
| 3 min runs (B1/S1) | 1.1% | 1.3% |
| 8 min stress (B3/S3) | 2.9% | 3.0% |
| soak, minutes 25-35 (B4/S4) | **34.2%** | **32.0%** |

Active CPU by 10-minute bucket in B4: 35, 35, 39, 38, 43, 41%; in S4: 42, 32, 39, 43, 44, 45%. Heap old-gen floor
331 to 444 MiB (B4) and 372 to 470 MiB (S4); RSS rose to about 2.7 GiB in both (G1 growing toward the 3 GiB
limit). Direct proof: R1, the same single JVM re-run after the hour of soak, had p50 5.0 / p95 37.5 ms against
2.1 / 29.7 ms for the fresh S1, the same as every freshly started JVM measured earlier.

Cause: stack `BasicAuthFilter.doFilter:135` -> `DefaultAuthenticationManager.login` -> `establish:318` ->
`fireEvent` -> `SessionEventDispatcher.actionPerformed:122-126`. Each Basic-auth request (the 10 admin VUs and
any script or agent using Basic auth) builds a new `WikiSession` that registers in the dispatcher's weak set;
each login event copies the whole set under the lock (`new ArrayList<>(sessions)`, line 122) and calls every
session. Dead sessions leave the weak set only when the GC clears them, so the live set and the per-event cost
grow between old-gen collections: roughly quadratic. Same root as Finding 3 of 2026-11-20 (a `login.ok` audit
row per Basic request). **Proposals:** (a) `BasicAuthFilter` should not establish a registered session or fire a
session-wide login event for a stateless Basic request; (b) the dispatcher should route an event by its
target principal (a map principal to sessions) instead of broadcasting to every alive session; (c) at a minimum
iterate without the array copy. Browser and API-key traffic is not affected, so production impact depends on how
much Basic-auth scripting runs; docker1's heap floor and GC trend are worth a look.

## Finding 3: the standby keeps up, in about 30 s steps (B5)

300 pages created through the proxy at 2/s (158 s), left 4 minutes, then deleted at 4/s (83 s). The standby
catches up on a roughly 30-second cadence (page count and vector count step together): maximum lag was about 65
pages, about 33 s of writes; it was exactly level 16 s after the last create and 7 s after the last delete, and it
never fell further behind during the run. The 60-minute soak writes create and delete a page within a cycle, so
it produced only two catch-up log lines in B3 and none in B4 (nothing for the standby to reload); B5 is the
meaningful lag test. Catch-up is gentle: no WARNs on the standby in any run. A planned handover immediately
after a burst of writes should still wait for lag zero (`bin/bluegreen.sh release` already waits for readiness).

## Finding 4: standby memory after catch-up reloads is worth watching

Fresh, the standby JVM is 1.37 GiB RSS; after the B5 churn (many chunk-index reloads) it read 2.0-2.1 GiB with
heap used up to 1.19 GiB and old-gen 487 to 645 MiB at idle (B0b). It stayed flat (1.54 to 1.51 GiB) through the
B4 soak where no reload happened. Each reload builds a fresh Lucene HNSW (25k x 1024 floats, about 100 MB)
while the old one is released, so a steady write stream with the 3 GB container limit leaves less headroom on the
standby than the active slot has. No evidence of a leak (not measured past one churn), but production soaks with
real write rates should chart standby RSS; the host has plenty (4.3 GiB for both JVMs of 30 GB).

## Other observations

- **Idle standby work:** the lease poll and `PageListingSnapshot`/`getIndexedPageNames` show as the top idle
  frames on both slots (13-26% of about 50 samples in 280 s: negligible); the idle standby adds 2 db
  transactions/s.
- **Embedding-race WARNs** on the active, as in 2026-11-20 Finding 3: 413 `Async embedding reindex failed
  (chunks=1)` and about 3,000 `onPageDeleted: cannot resolve canonical_id` lines per stress run (same in single).
- **Proxy:** Caddy at 157 req/s uses 12.6% of a core, p50 +0.5 ms; the run never saturated either component.

## Harness notes

- `~/perf` on docker2 had no `bin/loadtest.sh`, `loadtest/` or env; re-staged from the checkout, and a fresh
  `~/perf/loadtest.env` written with the replica-only account (shredded at the end).
- **Sampler bug in S0-S3:** `docker stats` was given the proxy container, which does not exist in single mode, so
  it printed nothing and S0-S3 have no docker CPU/memory series (k6, JFR, jstat, RSS and db series are fine; S4 was
  fixed mid-flight and has all of them). R0-R3 repeat S0-S3 with the working sampler **on a single JVM already aged
  by the hour-long S4 soak**, so their CPU/latency are inflated by Finding 2 and are not a fresh comparison; the
  fresh single-versus-blue/green comparison rests on k6 latency and JFR samples per request.
- No overall latency time series: k6 summary-export is an aggregate, so drift is shown by the 10-minute
  resource buckets and the R1 re-run rather than by latency per window.
- B1-B3 and S1-S3 ran with both slots (B) or the one JVM (S) recording JFR; profiling overhead is the same across
  the pair. B0 idle CPU (2.2% / 2.0%) is JFR-inflated; B0b (0.4% / 0.7%) is the clean figure.

## Replica end state

Switched back with `topology bluegreen`, then released 2.9.0 twice so both slots were recreated without the
rate-limit exemption (`.env` line removed, verified absent from both containers' environments), `perfbot` and its
key deleted, hold clear. `bin/bluegreen.sh status` at the end:

```
topology: bluegreen
wikantik-blue   running    2.9.0      health 200  role active
wikantik-green  running    2.9.0      health 200  role standby
lease: holder blue-0a0ec4fa  epoch 39  released f  hold f  version 1.0.0-git-01  expires 2026-12-05 11:26:32.575514+00
proxy: running
```

## Validation of the fixes (2026-12-05)

Run V1: an image built from main (`1b3a425f84` write-guard skip, `b730e9361b` session-event routing; `docker build`
of the checkout, tagged `wikantik:2.9.2-soakfix`, loaded on docker2) released into both blue/green slots, then the
B4 load for 30 minutes through the proxy (40 read + 10 admin + 2 write VUs), the same 10 s sampler, JFR on the
active slot (blue) for minutes 20-30 plus a 4-minute JFR at minutes 8-12 (the early point; B4 had no early JFR).
Account `perfbot` and the rate-limit exemption were re-created for the run and removed afterwards. Raw outputs:
`loadtest/results/bluegreen-2026-12-05/V1/` (`analysis.txt`, `jfr-early/`, `jfr-late/`, `samples/`).

| metric | B4 (2.9.0) | V1 (2.9.2 fixes) |
|---|---|---|
| db transactions/s, soak | 172.3 (172.6 first 10 min, 173.6 last 10) | **85.2** (85.3 first 10, 85.0 last 10) |
| `SessionEventDispatcher.actionPerformed`, share of wikantik-frame samples | 34.2% (min 25-35); 1.1-2.9% in the 3-8 min runs | **0% at 8-12 min and at 20-30 min** (frame absent) |
| req/s | 56.9 (60 min) | 56.8 (30 min) |
| p50 / p95 / p99 ms | 5.1 / 35.6 / 55.7 (60 min aggregate) | 2.1 / 27.9 / 64.7 (30 min) |
| failed | 0.17% | 0.00% |
| active heap used / old gen at 10 min, end (MiB) | 740 / 382, 938 / 485 (60 min) | 692 / 342, 561 / 401 (30 min) |
| active RSS at 10 min, 20 min, end (GiB) | 2.27, 2.32, 2.63 | 1.93, 2.03, 2.20 |
| standby CPU / db CPU / proxy CPU (first 30 min) | 1.5% / 14.4% / 5.2% | 2.1% / 15.7% / 5.2% |
| db connections, max | 25 | 21 |
| active CPU by 10 min bucket | 35, 35, 39 (min 0-30) | 57, 41, 53 (JFR running in buckets 0 and 2) |

Caveats: B4's latency figures are a 60-minute aggregate, V1's a 30-minute one, and k6 exports no time series, so
the latency comparison is not like for like; the drift B4 showed grows with time, so at 30 minutes it was
already far into the slow regime (CPU 39% and rising).

Findings:
- **Fix 1 confirmed:** transactions/s halved (172 to 85, within 5% of the single-mode 89), flat across the run.
  `GuardedDataSource.call` is 0.8% of active samples.
- **Fix 2 confirmed:** `SessionEventDispatcher.actionPerformed` does not appear in the sampled stacks at either
  point; in B4 it held a third of all CPU samples at minutes 25-35. Heap old-gen floor stayed 287-401 MiB and RSS
  2.2 GiB at the end (B4 2.63 GiB at 60 min, 2.32 at 20).
- **Not explained, worth a look:** active-slot CPU (docker stats) was higher in V1 than B4 (about 50% against
  36% over the first 30 minutes) at the same req/s and with a lower JFR sample count per request is not the cause
  (13,472 samples in 10 minutes against 13,999). The profile is now dominated by `LuceneHnswChunkVectorIndex.topKChunks`
  at 40% (B4: 18% of a smaller total), i.e. the vector search that was previously diluted. The CPU gap was not
  diagnosed here (no V1 run without the fixes on the same fresh JVM, so a fresh-JVM effect cannot be separated
  from a fix effect); a fresh-JVM 2.9.0 control would settle it.
- Warnings: 1,780 WARN lines per slot, the known embedding-race noise (as in B4).

Replica end state: exemption line removed from `.env` and confirmed absent from both containers, `perfbot`, its
keys and group rows deleted, staged env file shredded, both slots recreated on the released 2.9.0 image, blue
active, hold clear, health 200. `bin/bluegreen.sh status`:

```
topology: bluegreen
wikantik-blue   running    2.9.0      health 200  role active
wikantik-green  running    2.9.0      health 200  role standby
lease: holder blue-18616f3a  epoch 47  released f  hold f  version 1.0.0-git-01  expires 2026-12-05 12:26:26.941371+00
proxy: running
```

### Control run (V2): fresh 2.9.0, same soak

Both slots released onto the published 2.9.0 (active a freshly started JVM, as in V1), the same 30 minute load,
sampler and JFR windows (minutes 8-12 and 20-30). Raw outputs: `loadtest/results/bluegreen-2026-12-05/V2/`.

| metric (first 30 min) | B4 (2.9.0, JVM aged by B0-B3) | V1 (fixes, fresh) | V2 (2.9.0, fresh) |
|---|---|---|---|
| active CPU by 10 min bucket | 35, 35, 39 | 57, 41, 53 | 68, 43, 53 |
| mean active CPU | 36.4% | 50.2% | 54.5% |
| CPU-ms per request (CPU% x 10 / req/s) | 6.4 | 8.8 | 9.6 |
| `topKChunks` share of wikantik-frame samples | 18% (min 25-35) | 38.6% / 40.3% (8-12 / 20-30) | 36.3% / 34.3% |
| `SessionEventDispatcher` share | 34% (min 25-35) | 0% / 0% | 5.4% / 10.7% |
| db xact/s | 172 | 85 | 167 |
| p50 / p95 / p99 ms | 5.1 / 35.6 / 55.7 (60 min) | 2.1 / 27.9 / 64.7 | 2.9 / 31.2 / 70.4 |
| req/s, failed | 56.9, 0.17% | 56.8, 0% | 56.8, 0% |

Index state: at V2 start the page index had 2 Lucene segments (10 files, 16 MB) and the dense HNSW index loaded
25,262 rows; the standby's catch-up reload at start was normal; 2 segments and 10 files again at the end. The
V1 start logs were not kept (slots recreated since), so V1's index state cannot be compared directly; the data
are identical (same restored corpus, 25.2k chunks) and no merges or reloads appear in the 30 minute window apart
from the two one-page catch-up lines.

**Conclusion:** the CPU difference is a fresh-JVM effect, not a cost of the fixes. The fresh 2.9.0 control
(54.5%, 9.6 CPU-ms/request) looks like V1 (50.2%, 8.8), not like B4 (36.4%, 6.4). B4's JVM had already served the
B0-B3 runs (about 25 minutes of load, JIT and caches warm) before its soak started. The fixes did their jobs
(xact/s 167 to 85; the dispatcher share 5-11% at 30 minutes in the fresh control against 0% with the fix), and
they cost about 4 CPU points less, not more, than the control. Corollary: the 2.9.0 dispatcher drift also shows
in a fresh JVM (5% at 10 minutes, 11% at 30), and CPU-per-request on a freshly started slot is about 40% above a
warmed one, so judge a deploy's CPU after the JIT warm-up.

Replica end state after V2: exemption and `perfbot` removed (confirmed absent from both containers), both slots
on 2.9.0, blue active, hold clear, health 200 (`V2/end-status.txt`).
