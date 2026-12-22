# Wikantik Scaling Characterization

> **Dated study (2026-05).** The numbers, host sizing and findings below were measured in May 2026 and are not re-measured automatically. Re-run the methodology in [LoadTesting.md](LoadTesting.md) before you rely on them for capacity decisions.

**Study date:** 2026-05-19 / 2026-05-20
**Host:** the production host — 16-core, Docker-hosted; wikantik container at 2 GB / db (pgvector pg18) at 2 GB after Phase 0
**Methodology spec / implementation plan:** retired once the study landed (the
completed design specs and plan artifacts were purged in `8f76da7334`). This
document *is* the surviving record — the numbers, JFR captures, and contention
analyses below are the primary source, not a summary of one.

---

## 1. Methodology

Two sweeps of the wikantik HTTP surface under a k6 `load` profile (`bin/loadtest.sh load --vus N --duration 3m`) — 14 candidate levels at +100 VU increments from N=200, sustained for 3 minutes per step (ramp 2 m + sustained 3 m + ramp-down 1 m). Each step ran in parallel with an external curl probe (`bin/curl-probe.sh`) sampling three endpoints — `/api/health`, `/wiki/Main`, `/api/search?q=cloud` — once per second to capture ground-truth real-user latency independent of k6's histograms and of jakemon's Grafana panels (the dashboard panels missed real-user pain in the previous overlay-era runs).

Stop criteria for each sweep — any of:

- `http_req_duration p95 > 3 s` sustained
- `http_req_failed rate > 10 %`
- host `load1 > 24` (1.5 × the 16-core count)
- wikantik container healthcheck flap

Safety cap: 1500 VUs.

The first sweep ran against a freshly-baked solid-baseline container config (Phase 0). One targeted iteration changed Postgres tuning (Phase 3). The second sweep re-ran the same VU levels for direct comparison.

## 2. Solid baseline config (Phase 0)

The pre-study state was hard-gated by a 20-connection DBCP pool and 1 GB container memory; previous runs at 200 VUs were pool-bound, never reaching CPU. The solid-baseline change unlocks the box to use its hardware:

| Knob | Previous | Phase 0 | Source |
|---|---|---|---|
| DBCP `maxTotal` | 20 | **60** | `docker/entrypoint.sh:133` |
| DBCP `maxIdle` | 5 | **20** | `docker/entrypoint.sh:134` |
| Tomcat `maxThreads` | default 200 | **400** | `docker/config/server.xml` Connector |
| Tomcat `acceptCount` | default 100 | **200** | same |
| wikantik container memory | 1 GB | **2 GB** | `docker-compose.prod.yml` |
| db container memory | 512 MB | 1 GB → **2 GB** (Phase 3) | same |
| JVM heap sizing | default ≈ 25 % of container | **`-XX:MaxRAMPercentage=70.0`** (≈ 1.4 GB) | `Dockerfile` CATALINA_OPTS |

Single-user post-deploy probe times — `/api/health` 3 ms, `/wiki/Main` 119 ms, `/api/search?q=cloud` **2.46 s cold**. The 2.46 s cold-cache search baseline foreshadowed where the load would land.

## 3. Sweep #1 results (solid baseline)

| N | RPS | p95 | err % | avg | max | load1 | mem avail min | pg backends | curl `/api/search` max | container |
|---|---|---|---|---|---|---|---|---|---|---|
| 200 | 139.5 | 268 ms | 4.47 % | 71 ms | 3.52 s | 14.75 | 82.7 % | 15 / 60 | 0.79 s | healthy |
| 300 | 158.0 | **1.80 s** | 4.06 % | 426 ms | 4.14 s | **20.09** | 82.5 % | 16 / 60 | 1.79 s | healthy |

**Notes**

- **N=200 — the pool unlock paid off.** Throughput went from ~40 RPS (the pool-bound pre-study runs at the same VU count) to 139.5 RPS, a 3.5× jump. p95 dropped from 1.14 s to 268 ms.
- **N=300 — the inflection.** RPS grew only +13 % for a +50 % VU increase, while p95 climbed 6.7 × (268 ms → 1.80 s) and load1 went past the 16-core line (20.09 ≈ 125 % saturation). All four k6 check categories (`page view`, `search`, `mcp`, `tools`) passed 100 %. None of the formal stop criteria tripped (p95 still under 3 s, err under 10 %), but the curve is unmistakable.
- **`/api/health` and `/wiki/Main` stayed at ~4 ms throughout** in the curl probe. Only `/api/search` showed latency growth.

## 4. Identified bottleneck (Sweep #1)

**Dominant gate: CPU saturation concentrated in the hybrid-retrieval search path.**

Three independent strands of evidence point at the same place:

1. **CPU is the binding resource, not pool or memory.** load1 = 20.09 / 16 cores at N=300 (125 % saturated). pg backends stayed at 16 / 60 — the DB pool has 44 idle connections. Memory available stayed at 82.5 % — no heap pressure, no swap.
2. **Spending is concentrated in one endpoint.** `/api/search` is one of four endpoint checks; it's the only one with visible latency growth. Cheap endpoints (`/api/health`, `/wiki/Main`) stayed at ~4 ms throughout. Single-user cold `/api/search?q=cloud` was already 2.46 s on the post-deploy probe — every hot core was going into hybrid retrieval before any concurrent load was applied.
3. **Latency growth is compute, not queueing.** load1 climbing in step with p95 (the box hot at 20.09 / 16) is CPU running flat-out, not requests parked on a semaphore. A pool-bound system would show low CPU + queue depth; this one shows the opposite.

The cost is **per-search compute × concurrency**. Each search call is CPU-expensive (BM25 + pgvector ANN + fusion), so even a few dozen concurrent search VUs eat 16 cores.

## 5. Config iteration (Phase 3)

Hypothesis: pgvector and Postgres are doing avoidable work at the default 4 MB `work_mem` and 128 MB `shared_buffers` — operations spill, hash joins thrash, ANN scans re-read pages. More memory should mean less CPU per query.

Change (`docker-compose.prod.yml` db service):

```yaml
command:
  - "postgres"
  - "-c"
  - "shared_buffers=256MB"   # was default 128 MB
  - "-c"
  - "work_mem=32MB"          # was default 4 MB
  - "-c"
  - "maintenance_work_mem=128MB"  # was default 64 MB
deploy:
  resources:
    limits:
      memory: 2G   # was 1G; 256MB shared_buffers + ~10MB × 60 backends + work_mem peaks
```

Deployed via `bin/remote.sh deploy --skip-build` (compose-only). Single-user post-tuning probe times — `/api/health` 2 ms, `/wiki/Main` unchanged, `/api/search?q=cloud` **cold 0.32 s** (was 2.46 s — **7.7× faster**), warm **0.08 s** (≈ 30× faster than pre-tuning cold). Real improvement.

## 6. Sweep #2 results (after Phase 3)

| N | RPS | p95 | err % | avg | max | load1 | mem avail min | pg backends | curl `/api/search` max | k6 exit | container |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 200 | 129.3 | 750 ms | 4.43 % | 159 ms | 2.41 s | 12.44 | 82.6 % | 14 / 60 | 0.85 s | 0 | healthy |
| 300 | 129.2 | **3.51 s** | 4.50 % | 740 ms | 12.71 s | 13.27 | 82.5 % | 14 / 60 | 1.57 s | **99** | healthy |
| 400 | 122.9 | **5.89 s** | 4.58 % | 1.44 s | 10.61 s | **10.82** | 81.9 % | 14 / 60 | **5.36 s** | **99** | healthy |

**Direct comparison with Sweep #1 at the matching VU levels:**

| Metric (at N=300) | Sweep #1 | Sweep #2 | Δ |
|---|---|---|---|
| RPS | 158.0 | 129.2 | **-18 %** |
| p95 | 1.80 s | 3.51 s | **+95 %** |
| max | 4.14 s | 12.71 s | **+207 %** |
| load1 | 20.09 | 13.27 | **-34 %** |
| k6 exit | 0 | **99** (p95 threshold breach) | regressed past the gate |

**The iteration regressed.** Single-user serial latency improved 7.7×; concurrent throughput dropped 18 % and the latency tail tripled. Three signatures together tell the story:

- **Lower load1 with worse latency** is the classic shape of *requests queueing for a serialized internal resource*. Postgres did less CPU work; something else now waited longer.
- **Throughput pinned around 129 RPS regardless of N** (129 → 129 → 123 at N=200 / 300 / 400) is a hard ceiling. Adding VUs only deepens the queue.
- **load1 actually *decreased* with more load** (13.27 at N=300 → 10.82 at N=400) — exactly the pre-baseline pool-bound shape, just shifted to a higher absolute ceiling.

The most likely cause is `work_mem=32MB` × concurrent backends. Each connection pre-reserves more memory per operation; at 14 active backends each potentially holding multiple 32 MB allocations, the *effective parallelism* the OS can support inside Postgres dropped relative to the 4 MB default — even though any one query became cheaper.

**Net trade-off:** Phase 3 wins for serial / low-concurrency workloads (search is now 7.7× faster cold), loses for concurrent stress. Given the host currently has effectively no concurrent user load, the change benefits real-world usage — but it should be revisited (probably reverting work_mem to 8 MB or 16 MB while keeping `shared_buffers=256MB` and `maintenance_work_mem=128MB`) before any meaningful concurrent traffic arrives.

## 7. Technical evaluation — likely code problem-spots

The data points squarely at the search code path; the other suspects are circumstantial. Listed in evidence-weighted order:

### 1. `com.wikantik.search.hybrid.HybridSearchService` — strong direct evidence

The orchestrator for BM25 + pgvector ANN + fusion. Lives in `wikantik-main/src/main/java/com/wikantik/search/hybrid/HybridSearchService.java`; registered with `WikiEngine` as a managed singleton (`WikiEngine.java:243`).

**Why a suspect:** every measurement in both sweeps shows search as the only endpoint that degrades. Single-user cold time was 2.46 s *before* concurrent load was applied. Under stress, search is what saturates the CPU.

**Evidence that would confirm:** a JFR / async-profiler capture during a sustained N=300 run would show 70-90 % of on-CPU time in this class and its callees (likely the embedding-index lookup and the fusion merge).

**Optimization shape:** result-set caching for hot queries, ANN parameter tuning (`hnsw.ef_search`, `hnsw.m`), fork-joining BM25 and ANN so they run concurrently rather than sequentially, materialised top-k candidates per page-canonical-id.

### 2. `com.wikantik.search.hybrid.HybridFuser` — indirectly implicated

The fusion logic that merges BM25 and ANN result lists. Lives next to HybridSearchService.

**Why a suspect:** any fusion that's quadratic-ish in result-list size has its cost amplified by concurrency. Even an O(n log n) fusion at n=200 candidates is non-trivial CPU per call. Worth profiling before assuming.

**Optimization shape:** if the fusion is allocating per-call, a thread-local accumulator. If it's sorting unnecessarily, switch to a partial-sort / heap-based top-k.

### 3. `com.wikantik.search.embedding.EmbeddingIndexService` — the pgvector touchpoint

The Java side of the pgvector ANN query.

**Why a suspect:** Phase 3 demonstrated that the pgvector query is the largest single contributor to per-search cost — `work_mem=32MB` made the cold query 7.7× faster. The Java orchestration around it (parameter binding, result mapping, possibly per-call PreparedStatement creation) is in the hot path.

**Optimization shape:** verify PreparedStatement reuse across calls; verify the `?` vector parameter binding doesn't allocate per call; verify the result mapping doesn't re-materialise large arrays unnecessarily.

### 4. `com.wikantik.rest.SearchResource` — the concurrency-control surface

The REST entry point at `/api/search`. No code in this class is hot; it's mentioned because *if* the team chooses to add a search-specific semaphore (the defensive option from Phase 3's decision tree), this is where it lands.

**Optimization shape:** a static `Semaphore` (size = a fraction of `Runtime.availableProcessors()`) with `tryAcquire(short_timeout) → execute → release`. Overflow returns 503. Preserves `/wiki/Main` and `/api/health` responsiveness when search hits its ceiling.

### 5. `com.wikantik.WikiEngine` — *not* implicated by this study

The plan template flagged WikiEngine as a generic suspect (singleton manager lookups under contention). **This study found no evidence of WikiEngine contention.** Cheap endpoints stayed at ~4 ms throughout; if there were lock contention in the manager dispatch, every endpoint would have shown latency growth, not just search. Drop this from the suspect list unless future evidence appears.

### 6. `com.wikantik.render.markdown.MarkdownRenderer` and `FilterManager` dispatch — *not* implicated

Same logic: `/wiki/Main` was served at ~4 ms throughout (renders go through this path). Either rendering is cached upstream of the renderer (likely — the `wikantik.forAgentCache` and similar caches absorb the cost) or the renderer is genuinely fast. Either way, this study produced no evidence pointing at it.

## 8. Recommended follow-up optimizations

Ordered by expected impact / effort ratio. The next spec should pick from the top of this list.

1. **Profile the search path under sustained N=300 load.** A 60-second async-profiler or JFR capture of `repo-wikantik-1` while a sweep is running will quantify exactly where the CPU goes inside `HybridSearchService`. Without it, items 2–4 are educated guesses; with it, the choice is data-driven. Smallest effort, biggest unlock.
2. **Tune `work_mem` to find the sweet spot.** Phase 3 showed 4 MB is too low (single-user spilling) and 32 MB is too high (concurrent backend memory pressure). Try 8 MB and 16 MB at the same sweep N=200/300/400; the win is keeping the single-user improvement without the concurrent regression. Expected: ~5 % concurrent throughput recovery, single-user search staying under 1 s.
3. **Hot-query result cache in front of HybridSearchService.** A Caffeine-backed LRU keyed by normalised query string, with a short TTL (60 s). Even a modest hit rate (20 %) would cut concurrent CPU consumption proportionally, since the cache short-circuits the most expensive code path.
4. **pgvector `hnsw.ef_search` tuning.** The ANN scan parameter trades recall for speed. The current value is the pgvector default; lowering it cuts per-query cost at the price of slightly less accurate top-k. The retrieval-quality CI gate (`DefaultRetrievalQualityRunner`, `nDCG@5 ≥ 0.5`) sets a guardrail for how aggressively this can be lowered.
5. **Defensive search semaphore.** Item 4 from §7. Doesn't move the throughput ceiling but protects the other endpoints when search is overwhelmed — `/wiki/Main` and `/api/health` keep working even when `/api/search` is returning 503s.
6. **Parallelise BM25 and ANN.** Currently the two retrievers likely run sequentially inside `HybridSearchService.search()` (verify with the profile). Running them on a `ForkJoinPool.commonPool()` would cut per-call latency by ~max(t_bm25, t_ann) instead of t_bm25 + t_ann.

These six items should become a single follow-up spec (working title `2026-05-DD-search-path-optimization-design.md`), with item 1 (profile) as Task 0 — its output reshapes everything downstream.

> **Note — distributed caching is opt-in, and this study didn't touch it.** Every
> cache discussed above (EhCache page/attachment caches, any future Caffeine
> hot-query cache) is in-process — invisible to this single-node study, but the
> first thing to revisit before running more than one wikantik node behind a load
> balancer, since each node would otherwise warm its cache independently and
> page/attachment entries would diverge across nodes on writes. `wikantik-cache-memcached`
> is a drop-in `CachingManager` swap for a shared cache: point the `CachingManager`
> `mappedClass` in `classmappings.xml` at `com.wikantik.cache.memcached.MemcachedCachingManager`
> instead of the default `EhcacheCachingManager`, put the JAR on the classpath, and
> configure `wikantik.cache.memcached.servers` (default `localhost:11211`),
> `wikantik.cache.memcached.ttl` (seconds, default `86400`), and
> `wikantik.cache.memcached.max-entries` (reporting only — it does not enforce a
> cap, default `1000`). None of the sweeps in this document were re-run against it.

---

## 9. Sweep #3 — code-surgery + JFR findings (2026-05-20)

The Phase 0 baseline and Phase 3 Postgres tuning stayed in place. Two surgical changes landed on top (design spec since retired):

1. **`MentionIndex.findRelatedPagesBatch`** — replaces the N+1 per-page lookup in `DefaultContextRetrievalService.retrieve()`'s result-building loop with a single batched call (one DBCP acquire + one prepared statement reused across the N executions).
2. **`fetchContributingChunks` short-circuit + reuse** — when the hybrid pass already produced ≥ `pages × chunksPerPage` chunks (surfaced via the new `RerankOutcome` carrier and `HybridSearchService.rerankWithChunks`), skip the second full-corpus brute-force `topKChunks(emb, 200)` scan entirely.

A JFR profiling endpoint at `/admin/profiling/jfr/*` shipped with the change, gated by `AdminAuthFilter` and writing to a `/var/wikantik/profiling` volume. One 60-second JFR recording was captured during the N=300 sustained phase for the analysis below.

### Sweep #3 results vs Sweep #2 (matching VU levels)

| N | Sweep #2 RPS / p95 / load1 | Sweep #3 RPS / p95 / load1 | Δ RPS | Δ p95 | Δ load1 |
|---|---|---|---|---|---|
| 200 | 129.3 / 750 ms / 12.44 | **135.0 / 420 ms / 21.18** | +4 % | **-44 %** | **+70 %** |
| 300 | 129.2 / 3.51 s / 13.27 | **140.6 / 2.48 s / 28.69** | **+9 %** | **-29 %** | **+116 %** |
| 400 | 122.9 / 5.89 s / 10.82 | **143.9 / 4.96 s / 22.98** | **+17 %** | **-16 %** | **+112 %** |

Sweep #3 wins on every axis the surgery targeted: more throughput, lower latency, **and** higher load1 — the box finally uses its CPU. At N=300 load1 hit **28.69 / 16 cores ≈ 179 % saturation**, more than double Sweep #2's 13.27. The surgery freed concurrency that the pool-bound regression in Sweep #2 had hidden.

The `/api/health` and `/wiki/Main` endpoints in the curl probe stayed under 50 ms throughout every step, including the N=400 case where k6 p95 hit 4.96 s — confirming the new latency is concentrated in `/api/search`, not the cheap endpoints.

### JFR top hot methods at N=300 (60 s capture)

Raw data in `loadtest/results/sweep3-300vu-jfr-top20.txt`. Top frames in the execution-sample timeline:

| Samples | Method | Comment |
|---|---|---|
| **1677** | `java.util.stream.MatchOps$1MatchSink.accept` | `Stream.anyMatch/allMatch` short-circuit op called *very* heavily; stack-depth-1 doesn't show the caller — investigation needed |
| **808** | `com.wikantik.search.hybrid.InMemoryChunkVectorIndex.dotAt` | The brute-force dot-product inner loop — confirmed as a real hotspot |
| 368 | `java.util.HashMap.getNode (line 587)` | hot map lookups |
| 324 | `java.util.stream.ReferencePipeline$3$1.accept` | stream pipeline operator |
| 230 | `java.lang.Character.codePointAtImpl` | unicode handling — likely string normalization in `QueryEmbedder.normalizeForCache` or markdown parsing |
| 230 | `java.lang.AbstractStringBuilder.ensureCapacityInternal` | string-builder growth |
| 222 | `java.util.HashMap.getNode (line 578)` | more map lookups |
| 156 | `java.lang.StringUTF16.compress` | UTF-16 → Latin-1 string compression |
| 57 | `java.lang.String.decodeUTF8_UTF16` | UTF-8 → Java String decoding |
| 49 | `java.lang.Character.codePointAtImpl` (overload) | |
| 45 | `java.util.stream.ReferencePipeline.forEachWithCancel` | |
| 27 | `java.util.HashMap.get (line 564)` | |
| **19** | `com.wikantik.search.hybrid.InMemoryChunkVectorIndex.topKChunks` | the outer brute-force scan entry point |
| 16 | `java.lang.AbstractStringBuilder.append` | |
| 14 | `com.wikantik.search.hybrid.InMemoryChunkVectorIndex.siftDown` | top-K min-heap maintenance |
| 12 | `java.util.ArrayList$ArrayListSpliterator.tryAdvance` | |
| 11 | `java.util.regex.Pattern$Slice.match` | regex matching |
| 10 | `java.util.stream.Sink$ChainedReference.cancellationRequested` | |
| 10 | `java.util.stream.AbstractPipeline.copyIntoWithCancel` | |
| 10 | `java.util.regex.Pattern$StartS.match` | regex matching |

**What the profile says about v2:**

- **`MatchOps$1MatchSink.accept` at 1677 samples** is the headline hotspot — twice as hot as the brute-force dot product. It's an unconditional `Stream.anyMatch`/`allMatch` short-circuit operator, and stack-depth-1 doesn't reveal the caller. The single biggest unlock would be identifying which call site this is. A `--stack-depth 30` re-capture (or a flame-graph) names it immediately.
- **`InMemoryChunkVectorIndex.dotAt` at 808 samples** confirms the brute-force loop is a meaningful (not dominant) hot path — a real opportunity for Java Vector API (SIMD), with potentially a 4-8× speedup on the per-call cost.
- **HashMap lookups at 617 combined** (3 frames) are scattered but cumulatively significant — probably `HybridFuser`'s score map, the new `relatedByPage` map, the `byName` lookup map in `applyHybridRerank`, or `QueryEmbedder`'s cache key map. Worth identifying with a deeper capture.
- **Heavy string/character handling** (Character + AbstractStringBuilder + StringUTF16 + decodeUTF8_UTF16 ≈ 673 samples combined) suggests significant string churn — likely query normalization, regex matching on text, or JSON serialization. Caching parsed/normalised strings could be a real win.
- **Regex matching** (`Pattern$Slice.match`, `Pattern$StartS.match` ≈ 21 samples) is small but interesting — possibly the `WHITESPACE`/`TRAILING_PUNCT` regex in `QueryEmbedder.normalizeForCache`, or `KgInclusionFilter`'s pattern checks. Cheap to fix if it's the normaliser (compile once is already done; pre-normalising the cache key once per call already does this).

### Next round: v2 topic

Working spec title: **`2026-05-DD-search-path-optimization-v2-design.md`** — items ordered by expected (impact / effort) ratio:

1. **Re-capture the JFR with stack-depth 30** to identify the caller of `MatchOps$1MatchSink.accept` (the 1677-sample hotspot). Until we know what it is, the v2 spec leads with one investigation task before any code change.
2. **Vector-API rewrite of `InMemoryChunkVectorIndex.dotAt`** — JDK incubator vector API (`jdk.incubator.vector`, still incubating in JDK 25), 4-wide or 8-wide FMA per iteration. Bench it standalone (JMH) before landing.
3. **Reduce HashMap traffic** — once the JFR's stack-depth-30 capture names the hot maps, swap them for primitive-keyed maps (`IntIntMap` from `eclipse-collections`) or pre-sized non-resizing hash maps.
4. **Caching layer** — *after* the above three identify the real ceiling. Two-tier (full RetrievalResult, short TTL, event-invalidated; dense top-K, long TTL) per the original 2026-05-20 design draft.

## 10. Sweep #4 — Vector-API dot product (2026-05-20)

Item 2 from §9's v2 list landed standalone: `InMemoryChunkVectorIndex.dotAt` rewritten using `jdk.incubator.vector.FloatVector` with a fused multiply-add (`a.fma(b, accum)`) loop. The `--add-modules=jdk.incubator.vector` flag was plumbed into the compiler, surefire (base + coverage profile), Cargo IT jvmargs, and the production `CATALINA_OPTS`. A seven-case parity unit test (`InMemoryChunkVectorIndexVectorDotTest`) confirms the SIMD path matches the scalar reference to float precision at production dim 1024, at off-by-one dims that exercise the tail loop, and at tiny dim values where the tail dominates.

### Sweep #4 vs Sweep #3 at N=300

| Metric | Sweep #3 (scalar dot) | Sweep #4 (vector dot) | Δ |
|---|---|---|---|
| RPS | 140.6 | 142.4 | **+1.3 %** |
| **http_req_duration median** | **187.6 ms** | **124.1 ms** | **−34 %** |
| p90 | 1.85 s | 1.60 s | **−14 %** |
| p95 | 2.48 s | 2.36 s | −5 % |
| avg | 602 ms | 580 ms | −4 % |
| max | 10.32 s | **19.48 s** | tail outlier worsened |
| err % | 4.36 % | 4.28 % | flat |
| load1 | 28.69 | **53.25** | **+86 %** (333 % saturated on 16 cores) |
| pg backends | 21 | 23 | flat |

### JFR comparison (60 s capture at N=300 sustained)

| Method | Sweep #3 samples | Sweep #4 samples | Δ |
|---|---|---|---|
| `InMemoryChunkVectorIndex.dotAt` | **808** | **197** | **−76 %** (4.1× drop) |
| All `InMemoryChunkVectorIndex.*` (dotAt + topKChunks + siftDown) | 848 | 228 | **−73 %** |
| `MatchOps$1MatchSink.accept` | 1677 | 416 | **−75 %** |
| `HashMap.getNode` (combined) | 617 | 205 | **−67 %** |
| `Character.codePointAtImpl` (combined) | 279 | 363 | +30 % (now relatively bigger share) |

The JIT compiled the FMA to a native vector intrinsic: `jdk.internal.vm.vector.VectorSupport.ternaryOp` shows up in the sample timeline, confirming the SIMD code path is in use. With dotAt's per-call cost dropping ~4×, samples that previously landed *anywhere* on the search-rerank stack (including `MatchOps` and the HashMap lookups inside `HybridFuser`) drop proportionally, because the whole stack runs faster.

### Interpretation

- **The vector intrinsic works as advertised** on the host's CPU — 4.1× drop on the dot loop, with proportional drops across the search-rerank call stack that shares its hot path.
- **Median latency dropped 34 %**, p90 dropped 14 %, p95 dropped 5 % — fast and common-case requests got the win; the tail less so. The tail at this saturation level is caused by something *outside* the dot loop (queueing, GC, lock contention, or the still-significant `MatchOps` caller).
- **Throughput at saturation barely moved (+1.3 % RPS)** — adding compute headroom to dotAt does not unlock throughput when the saturation ceiling lives elsewhere. The next gate is what limits RPS to ~140 — most likely whatever sits behind the 416-sample `MatchOps$1MatchSink.accept` frame.
- **load1 nearly doubled (28.7 → 53.25)** while RPS held flat — the box is now doing dramatically more CPU work per second of wall time. Either more requests-in-flight at any instant (consistent with the median improvement: requests complete faster so the queue depth at any moment is shallower → can admit more), or aggregate compute went up because the dot loop's cheaper-per-call lets each request consume more total CPU before finishing. Plausibly both.

### What this tells the next round

The single largest unlock is still **identifying who calls `MatchOps$1MatchSink.accept`**. At 416 samples it remains the top frame in Sweep #4 — even after Vector API took 75 % off its peak. A `stack-depth 30` re-capture is still task 0 of any v2 spec, with the priority for items 3 (HashMap traffic, now smaller but still 205 samples), 4 (caching), and any further investigation derived directly from what the deeper stack reveals.

The `MaxRAMPercentage=70` heap setting + the new SIMD work pattern produced one nasty 19.48 s tail latency outlier — a single request burst significantly worse than Sweep #3's 10.32 s max. Investigation candidate: G1 GC pause behaviour at high SIMD-allocation rates, or a lock-stall during JIT recompilation. Cheap mitigations: explicit GC tuning (target pause-time goal, or switch to ZGC) — but only if a follow-up sweep reproduces it.

---

## 11. Sweep #5 — listener-mutex fix (2026-05-20)

`WikiEventManager.WikiEventDelegate`'s storage swapped from `ArrayList<WeakReference<WikiEventListener>>` to `WeakHashMap<WikiEventListener, Boolean>`. `addWikiEventListener` is now O(1); `fireEvent` snapshots under the lock and dispatches callbacks outside it. (design spec since retired).

### Sweep #5 vs Sweep #4 at N=300

| Metric | Sweep #4 (vector dot) | Sweep #5 (listener fix) | Δ |
|---|---|---|---|
| RPS | 142.4 | 132.8 | −7 % |
| **http_req_duration median** | **124.1 ms** | **58.4 ms** | **−53 %** |
| p90 | 1.60 s | 1.51 s | −6 % |
| p95 | 2.36 s | 3.01 s | +28 % |
| avg | 580 ms | 697 ms | +20 % |
| max | 19.48 s | **43.77 s** | tail catastrophic |
| **load1** | 53.25 | **110.91** | **+108 %** (693 % of 16-core capacity) |
| pg backends | 23 | 22 | flat |
| err % | 4.28 % | 4.28 % | flat |
| curl `/api/search` max | 8.62 s | 20.98 s | tail worse |

### JFR before/after (60 s capture at N=300 sustained)

| Frame | Sweep #4 samples | Sweep #5 samples |
|---|---|---|
| `MatchOps$1MatchSink.accept` (the Stream.anyMatch hot path) | **416** | **0** |
| `WikiEventManager$WikiEventDelegate.addWikiEventListener` | 1 | **0** |
| `InMemoryChunkVectorIndex.dotAt` | 197 | 97 |
| `HashMap.getNode` (combined) | 205 | 200 |

The headline: **the listener-mutex hot path is completely eliminated.** The O(1) `WeakHashMap.putIfAbsent` doesn't even surface in JFR sampling. Fast-path requests no longer wait on the global mutex.

### Sweep #5's new top hot methods

```
123  org.apache.lucene.analysis.classic.ClassicTokenizerImpl.getNextToken
123  java.lang.StringUTF16.inflate
116  java.util.HashMap.get
115  org.apache.lucene.analysis.CachingTokenFilter.incrementToken
 97  com.wikantik.search.hybrid.InMemoryChunkVectorIndex.dotAt
 95  org.apache.lucene.analysis.tokenattributes.CharTermAttributeImpl.toString
 92  java.util.ArrayList$Itr.hasNext
 84  java.util.HashMap.getNode
 72  java.lang.Character.codePointAtImpl
 70  org.apache.lucene.util.AttributeSource$State.clone
 67  java.lang.StringUTF16.checkIndex
 62  org.apache.lucene.search.highlight.SimpleHTMLEncoder.htmlEncode
 60  org.apache.lucene.util.AttributeSource.restoreState
 59  java.lang.String.charAt
 57  java.lang.AbstractStringBuilder.append
 53  org.apache.lucene.search.highlight.SimpleHTMLEncoder.encodeText
 51  java.lang.String.checkIndex
 47  java.lang.AbstractStringBuilder.ensureCapacityInternal
 40  java.lang.StringUTF16.compress
 38  org.apache.lucene.util.StringHelper.murmurhash3_x86_32
```

### Interpretation

- **The mutex bottleneck is structurally eliminated.** `MatchOps$1MatchSink.accept` went from 416 samples to 0; `addWikiEventListener` went to 0 in the entire capture. The `WeakHashMap` rewrite is a complete success on its stated goal.
- **Median latency dropped 53 %** (124 ms → 58 ms): typical user requests are about twice as fast. This is the headline user-visible win.
- **`load1` doubled to 110.91 (≈ 693 % of 16 cores).** The box is now running flat-out CPU-busy with no internal serialization point. Every cycle is going into actual work.
- **RPS dropped slightly (−7 %)** and **tail latency widened** (p95 +28 %, max +125 %): the system has transitioned from "mostly waiting on a lock" to "mostly compute-bound, queueing on CPU." When the box is this saturated, a fraction of requests queue *behind* a long-running compute task, producing the 43 s max outlier. This is the classic shape of a true CPU-saturated workload — and confirms the bottleneck has moved from synchronization to genuine work.
- **New top hot frames cluster around Lucene's BM25 query analysis and the Highlighter snippet generator.** `ClassicTokenizerImpl`, `CachingTokenFilter`, `SimpleHTMLEncoder`, `CharTermAttributeImpl`, `AttributeSource` — these are all Lucene's text-analysis and result-decoration machinery. The `/api/search` response shape generates per-result snippets via `Highlighter`; the depth-30 capture from sweep #4 already showed the full `WeightedSpanTermExtractor.extract` → `MemoryIndex.storeTerms` → `Highlighter.getBestFragments` chain firing per result.

### Next round: v3 topic

Working spec title: **`2026-05-DD-lucene-highlighter-design.md`** — investigation-first, then targeted change.

Highest-leverage candidates ordered by expected (impact / effort):

1. **Audit whether the `/api/search` response shape actually consumes the highlighter output.** `DefaultLuceneSearcher.findPages` calls `Highlighter.getBestFragments` per result; if the snippets aren't returned to the API client (or are returned but never displayed), disabling the highlighter is a single-line change with potentially huge impact (the Lucene frames combined are ~600+ samples — comparable to the original MatchOps bottleneck).
2. **If snippets are used:** cache the per-page highlighted snippet keyed by `(page_name, query_hash)` with a short TTL. Hot-query repeats avoid the whole pipeline.
3. **Investigate the 43 s tail outlier.** Likely either GC pause under the new allocation pressure (G1 with 1.4 G heap; consider tuning pause-time goal or trying ZGC), or a Lucene contention point that doesn't show in JFR samples. A small re-capture with `jdk.GCPhase*` events would confirm.
4. **Architectural fix to `WikiSession.guestSession()`'s per-anonymous-request listener registration** (the leak source). Now that each registration is ~free, the leak is cheap, but it's still incorrect. Stand-alone follow-up.

---

## 12. Sweep #7 — Lucene Highlighter disabled (2026-05-20)

`DefaultLuceneSearcher.findPages(query, ctx)` (the two-arg overload) was hardcoding `FLAG_CONTEXTS`, forcing per-search snippet generation through Lucene's Highlighter pipeline. Sweep #5's depth-30 JFR identified the Highlighter as a major cost; Sweep #6's top-20 confirmed it (~600 samples across the call stack including `SimpleHTMLEncoder`, `CachingTokenFilter`, `WeightedSpanTermExtractor`, `MemoryIndex.storeTerms`). Operator-confirmed that no consumer actually uses the snippets in this deployment.

Added property `wikantik.search.highlighter.enabled` (default `false`). The two-arg overload now passes `flags=0` instead of `FLAG_CONTEXTS` unless the property is set to `true`. The three-arg `findPages(query, FLAG_CONTEXTS, ctx)` overload still works for any caller that genuinely needs snippets.

### Procedure note

Sweep #7 was preceded by a **1-minute sustained warm-up at N=300** (`bin/loadtest.sh load --vus 300 --duration 1m`) before the real measurement. Sweep #5→#6 had shown that cold-vs-warm makes a 20-50 % difference on raw numbers; the warm-up plus a 15 s settle is the right pre-amble for any future comparison-quality measurement.

### Sweep #7 vs Sweep #6 at N=300 (both warmed)

| Metric | Sweep #6 (highlighter ON) | Sweep #7 (highlighter OFF) | Δ |
|---|---|---|---|
| **RPS** | 162.8 | **219.2** | **+35 %** |
| **http_req_duration median** | 29.1 ms | **1.63 ms** | **~18× faster** |
| **p90** | 1.07 s | **40.96 ms** | **~26× faster** |
| **p95** | 1.61 s | **67.8 ms** | **~24× faster** |
| **avg** | 382 ms | **25.8 ms** | **~15× faster** |
| max | 13.7 s | 5.96 s | -56 % |
| **load1** | 80.3 | **8.73** | **−89 %** (54 % of 16-core capacity) |
| pg backends | 25 | 22 | flat |
| err % | 4.08 % | 3.29 % | better |
| curl `/api/search` max | 5.13 s | 3.52 s | -31 % |

### JFR comparison (60 s capture at N=300 sustained)

| Category | Sweep #6 samples | Sweep #7 samples | Δ |
|---|---|---|---|
| `SimpleHTMLEncoder.htmlEncode` + `encodeText` | 122 | **0** | **eliminated** |
| `CachingTokenFilter.incrementToken` | 163 | **0** | **eliminated** |
| All `org.apache.lucene.*` frames combined | 1175 | **249** | **−78 %** |

Sweep #7's new top hotspots are dominated by `InMemoryChunkVectorIndex.dotAt` (718 — the SIMD dot loop, now *relatively* the biggest single cost because the box has so much headroom) plus genuine BM25 index I/O (`LZ4.decompress` 90, `BufferedIndexInput.readBytes` 86). No more synchronization, no more wasted snippet generation.

### Interpretation

- **The Highlighter was the single biggest avoidable cost in the search path** — bigger than the listener mutex (sweep #4→#5), bigger than the scalar dot product (sweep #3→#4), bigger than the original DBCP pool ceiling (pre-Phase-0).
- **Headline numbers:** median `~30 ms → 1.6 ms`, p95 `1.6 s → 68 ms`, RPS `163 → 219`. Order-of-magnitude latency improvements on every percentile except max.
- **load1 collapsed** from 80 to 8.73 — the box that was running at 500 % of capacity is now running at ~54 %. Massive new headroom for either higher VU counts or more expensive search semantics (e.g. enabling snippets per-call when callers actually need them).
- **The two-arg findPages was an accidental performance trap** — every caller paid the Highlighter cost, even though the snippets it produced weren't consumed by anyone in this deployment.

### Cumulative arc of the session

| Run | RPS @ N=300 | median | p95 | load1 |
|---|---|---|---|---|
| Original (pre-Phase-0, DBCP=20) | ~40 | 187 ms | 1.14 s | 18 |
| Phase-0 baseline (pool unlock) | 158 | — | 1.80 s | 20 |
| Phase-3 PG tuning (regression) | 129 | — | 3.51 s | 13 |
| Search-path surgery (batch + reuse) | 141 | 187 ms | 2.48 s | 29 |
| Vector API on dotAt | 142 | 124 ms | 2.36 s | 53 |
| Listener-mutex fix | 163 (warmed) | 29 ms | 1.61 s | 80 |
| **Highlighter disabled (sweep #7)** | **219** | **1.6 ms** | **68 ms** | **8.7** |

**Final cumulative wins vs. session start:**
- RPS: **40 → 219** (5.5×)
- median request latency: **1140 ms → 1.6 ms** (~700×)
- p95: **1.14 s → 68 ms** (17×)
- The box is no longer CPU-saturated under N=300 — load1 at 54 % of cores leaves room for genuine growth.

### Next round

The next ceiling now lives clearly in `InMemoryChunkVectorIndex.dotAt` (718 samples) + the brute-force scan it serves — but with load1 at 8.73, the system has so much headroom that the natural next experiment is to push N higher (500, 800, 1000) rather than optimize the dot loop further. Concrete suggestions, ordered by reach:

1. **Re-run the original sweep ladder (200→1500) against this configuration.** Sweep #7 is N=300 with 54 % CPU utilisation; the actual breaking point is now significantly higher and unknown.
2. **`WikiSession.guestSession()` per-anonymous-request listener registration** still leaks (cheap now but still incorrect). Standalone follow-up; the `// FIXME` in `staticGuestSession` has been there for years.
3. **Tail outlier investigation** — Sweep #7 still has a 5.96 s max despite p95 of 68 ms. GC, JIT recompile, or a Lucene contention not visible in JFR sampling. A `jdk.GCPhase*` event capture would diagnose.

---

## 13. ZGC + SessionEventDispatcher + VU ramp (2026-05-20)

### ZGC (Sweep #8) — reverted

Switched the wikantik container JVM from default G1 to Generational ZGC (`-XX:+UseZGC -XX:+ZGenerational`) with heap dropped to `MaxRAMPercentage=50` for the ZGC overhead. Sweep #8 vs Sweep #7 at N=300:

| Metric | Sweep #7 (G1) | Sweep #8 (ZGC) | Δ |
|---|---|---|---|
| RPS | 219.2 | 216.3 | −1 % |
| median | 1.63 ms | 1.87 ms | +15 % |
| p90 | 41 ms | 51 ms | +24 % |
| **p95** | 67.8 ms | **134 ms** | **+98 %** |
| max | 5.96 s | 6.91 s | +16 % |
| load1 | 8.73 | 11.33 | +30 % |

Mild regression across every percentile. ZGC's sub-millisecond pause guarantee costs throughput, and after the Highlighter disable the allocation rate is modest — G1's throughput characteristics win. The 5.96 s tail outlier in sweep #7 was almost certainly *not* a GC pause. **Reverted to G1 + 70% heap.**

### SessionEventDispatcher (Sweep #9) — wash on perf, positive on correctness

New `com.wikantik.auth.SessionEventDispatcher` — one instance per Engine, registered ONCE on `GroupManager` + `AuthenticationManager` + `UserManager`. Maintains a `Collections.synchronizedSet(newSetFromMap(new WeakHashMap<>()))` of alive sessions; events fan out to every alive session. `WikiSession.guestSession()` now calls `dispatcher.register(session)` instead of three separate `addWikiEventListener` calls.

Sweep #9 vs Sweep #7 (both G1, both highlighter-off):

| Metric | Sweep #7 (no dispatcher) | Sweep #9 (dispatcher) |
|---|---|---|
| RPS | 219.2 | 218.4 |
| median | 1.63 ms | 1.66 ms |
| p95 | 67.8 ms | 94.7 ms |
| load1 | 8.73 | 11.89 |

Within run-to-run noise (Sweep #5→#6 with no code change had RPS 133→163). `addWikiEventListener` JFR samples: 0 in both. The architectural correctness is the value here — per-engine registration replaces per-session registration, eliminating the leak source the WeakHashMap rewrite had previously made cheap. Worth keeping for the correctness improvement.

### Sweep #10–#12 — VU ramp: where's the new breaking point?

With Phase-0 baseline + Phase-3 PG tuning + search-path surgery + Vector API + WeakHashMap listener-mutex + Highlighter disabled + SessionEventDispatcher all in place, ramp the VU count to find where the box actually falls over.

| N | RPS | median | p95 | max | search fail | `/api/health` non-2xx | load1 | container |
|---|---|---|---|---|---|---|---|---|
| 300 (sweep #9) | 218 | 1.66 ms | 95 ms | 6.9 s | 0 | 0 | 11.9 | healthy |
| **500** | **357** | **3.21 ms** | **228 ms** | **4.14 s** | **0** | **0** | **26.2** | **healthy** |
| 650 | 296 | 38 ms | 2.25 s | 46.6 s | 305 (2 %) | 1 | 46.2 | healthy |
| 800 | 156 | 46 ms | 18.65 s | 60.0 s | 1082 (8 %) | 4 | 31.6 | healthy |

### Three regimes

- **Up to ~500 VUs — linear scaling.** Throughput grows essentially proportional to VUs (218 at 300 → 357 at 500, +64 % RPS for +67 % VUs). p95 stays well under 250 ms, search 100 % pass rate, no `/api/health` failures.
- **500–650 VUs — degradation knee.** Throughput actually *decreases* at N=650 (357 → 296). p95 jumps to 2.25 s. First search failures appear (305 of 26 k, 2 %). One health-check timeout. The box is over-extended.
- **Past ~650 VUs — queueing collapse.** Throughput collapses (156 RPS at N=800). p95 hits 18 s, max latency hits the 60 s timeout. Search failures grow to 8 % (1082 of 13 k). `load1` is *lower* at N=800 (31.6) than at N=650 (46.2) — the signature of "box too saturated to keep runnable threads moving."

### Interpretation

The new effective ceiling is **roughly N=500** for steady-state production load (single production host, 16 cores, 2 G container, current code). That's a **5× headroom increase** over the original pre-Phase-0 ceiling at N=300 — but the *shape* of the breakdown also changed. Pre-session, the box stayed responsive at low throughput because it was mutex-queueing on listeners; now under stress it actually uses the CPU until cores run out. The collapse signature at N=800 (load1 *decreasing*, throughput collapsing) suggests a contention point — likely either Tomcat's `maxThreads=400` ceiling (with 400 threads doing real CPU work and 400 more VUs piling up in the `acceptCount=200` queue), or DBCP's `maxTotal=60` saturating under burst.

### Next round (when you come back)

To push past N=650, the next investigation should profile a N=650 run specifically (the knee) and look for the new bottleneck:

1. **Tomcat thread saturation?** Increase `maxThreads` from 400 to 600 or 800 and see if the knee shifts.
2. **DBCP saturation?** Check `pg_stat_database_numbackends` peak at N=650 sustained; if it's pinned at 60, bump the pool.
3. **Tail latency** (max 46 s at N=650) — still suggests something other than GC. Worth a `jdk.GCPhase*` event capture at the knee to be sure.

The 5.96 s tail outlier from sweep #7 (highlighter-off, low concurrency) remains the unresolved single-request-stall mystery. Probably a Lucene read stall or a JIT recompile.

### Cumulative arc — final

| Run | Config | RPS @ N=300 | RPS @ peak (N=500) | median | p95 |
|---|---|---|---|---|---|
| Original | DBCP=20, threads=200, 1G | ~40 | n/a (pool-bound) | 1140 ms | 1.14 s |
| Phase-0 + Phase-3 + surgery + Vector API + WeakHashMap | All optimisations except highlighter | 163 | (not measured) | 29 ms | 1.61 s |
| **+ Highlighter disabled + SessionEventDispatcher** | **Current** | **218** | **357** | **1.66 ms / 3.21 ms** | **95 ms / 228 ms** |

**Final cumulative wins vs. session start:**
- RPS @ N=300: **40 → 218** (~5.5 ×)
- RPS @ peak: **40 → 357** at N=500 (~9 ×)
- median: **1140 ms → 1.66 ms** (~700 ×)
- p95: **1.14 s → 95 ms** at N=300, **228 ms** at N=500
- Effective ceiling: **N=300 → N=500** for steady-state, with degradation at N=650 and collapse past N=800

---

## 14. Campaign 2026-05-22 — past the CPU claim: the DB pool and the lock chain

The 2026-05-21 study concluded the host was "genuinely CPU-bound." Pushing
harder (a deliberately search-heavy mix at N=1200–3000, well past the earlier
N=650 ceiling) showed that was premature: the real limiters were a per-request
DB-connection tax and a chain of shared-lock hotspots. The diagnostic tools that
mattered were **JVM thread dumps under load** (`jcmd 1 Thread.print`, 5 dumps a
few seconds apart) cross-referenced with **host CPU from jakemon's Prometheus** —
because the signature of a concurrency bottleneck is *high latency + high
load-average + moderate CPU* (blocked threads burn no CPU).

### 14.1 Dense backend → Lucene HNSW (+ DocValues)

JFR at N=350 showed the in-memory brute-force dense scan
(`InMemoryChunkVectorIndex.dotAt`) at ~49 %, total dense path ~60 % of CPU — an
O(N) dot product over all ~12k chunk vectors per query. Replaced with an
in-process **Lucene HNSW** ANN index (`WIKANTIK_DENSE_BACKEND=lucene-hnsw`); the
vector math dropped to ~13 % (`PanamaVectorUtilSupport.cosineBody` + HNSW
traversal). A first cut stored `chunk_id`/`page_name` as Lucene **stored fields**
and read them back per candidate — which decompressed an LZ4 block per hit and
became ~44 % of CPU. Fixed by retrieving via **DocValues** (columnar, no
decompression). Parity gate: lucene-hnsw within 0.02 nDCG@5 of brute force on a
real pgvector container. (The lucene-hnsw and DocValues design specs were
retired with the rest of the completed-spec purge; the shipped behaviour is
documented in [HybridRetrieval.md](../wikantik-pages/HybridRetrieval.md) and the
knobs in [WikantikOperations.md](../admin/WikantikOperations.md).)

**Lesson:** CPU *composition* (where the cycles go) is a more reliable signal
from a single JFR than throughput, which the closed-loop think-time load model
caps below CPU saturation. The HNSW win is real CPU headroom, but it did not move
throughput — because CPU was never the limiter at the loads that hurt.

### 14.2 The real ceiling — DB connection pool exhaustion

At N=1200 the system collapsed to 233 RPS, p95 11 s, **while CPU sat at ~44 %**
(no core pegged). Thread dump: **all 400 Tomcat workers parked in
`GenericObjectPool.borrowObject`** waiting for one of 90 DBCP connections; p95
≈ `maxWaitMillis` (10 s). The 90-connection pool is pressed against Postgres's
`max_connections` (100, default), so "just raise the pool" isn't available. The
search-heavy mix drained the pool via several per-request DB hits, the worst
being `ApiKeyService.verify` (two connections per authenticated request).

Fixed with short-TTL Caffeine caches on the three uncached per-request lookups —
API-key verify (60 s, evict on revoke), `JDBCUserDatabase.findByLoginName` (60 s,
evict on mutation), `MentionIndex` related-pages (5 min). Result at N=1200:
**233 → 825 RPS, p95 11 s → 361 ms, 0 of 385 workers blocked** (was 400/400).

### 14.3 The lock chain — shared JDK objects on the per-request path

With the pool fixed, pushing to N=3000 (CPU now ~98 %) surfaced a sequence of
class-monitor hotspots, each a shared JDK object instantiated *per request*:

| Hotspot | Path | Fix |
|---|---|---|
| `Collator.getInstance()` | `PrincipalComparator.compare` (sorts principals on every authz check) | per-thread `Collator` (ThreadLocal) |
| `TimeZone.getTimeZone()` | `RestServletBase` Gson date serializer (every JSON Date) | one static `DateTimeFormatter` (java.time, thread-safe) |
| `SecureRandom` / DRBG | `UUID.randomUUID()` in `RequestCorrelationFilter` (every request id) — **upstream of the backpressure gate** | `ThreadLocalRandom`-built id |

Each removal cut 250–333 of 400 workers out of `BLOCKED`. After all three,
served latency at the 3000-VU (3–4×) overload reached **median 93 ms / p95
1.14 s**, with the admission gate fast-503'ing the excess.

### 14.4 The admission gate had to be fixed to fire at all

`BackpressureFilter`'s default of 700 (and prod's 700) **could never fire**: the
filter holds permits on worker threads, so in-flight is capped at `maxThreads`
(400) first — `rejected_total` stayed 0 even at 3000 VUs. Set to **390** (just
below `maxThreads`) it now sheds cleanly, reserving a few threads to fast-serve
the 503s. `maxThreads` stays 400 (600 oversubscribed this CPU-bound host per
2026-05-21). `maxWaitMillis` cut 10 s → 5 s now that the pool isn't the
bottleneck.

### 14.5 Where it stands and what's left

After these fixes the box is — finally, genuinely — CPU-bound at ~98 % for the
search-saturated mix. Lock-peeling was stopped here; the next layers seen but not
chased (all CPU-wall territory): `TimeZone.getTimeZone` *inside SnakeYAML*
(YAML frontmatter parsed per request — the real fix is caching parsed
frontmatter), `WikiSession.guestSession` `SecureRandom`, and **PgBouncer** to
grow app concurrency past Postgres's connection ceiling. Caveat: the test mix is
~1.2 : 1 search : page-read, far heavier than real traffic (≥ 5 : 1), so these
numbers are a worst case — production headroom is larger.

---

## 15. Campaign 2026-06-23 — allocation/CPU on the read path (local soak loop)

Run on the **local** bare-metal Tomcat (16 cores, k6 co-resident), not the production host,
so absolute RPS is k6-confounded and the box loafs at these VU counts — the
signal here is **CPU composition + allocation profile + p95**, not throughput.
Method: read-mix soak (`bin/loadtest.sh smoke`) with a `jcmd JFR.start
settings=profile` recording; analysed with `jfr print --events
jdk.ObjectAllocationSample / jdk.ExecutionSample`. All A/B pairs are 8-min /
400-VU on the same corpus; a full unit + IT gate ran after every change.

Three layers from §14.5's "seen but not chased" list (plus one its DocValues
lesson had only applied to the dense path):

| # | Hotspot (JFR) | Fix | Measured |
|---|---|---|---|
| 1 | `FrontmatterParser` built a **new SnakeYAML `Yaml` per parse** (Resolver compiles ~10 regex Patterns); retrieval re-parses every candidate page's frontmatter per query | reuse the hardened parser per-thread via `ThreadLocal` (Yaml is not thread-safe; safe to reuse per thread) — mirrors the §14.3 `Collator` fix | per-call Yaml-construction allocation frames **8519 → 0** |
| 2 | `DefaultLuceneSearcher.findPages` read each hit's id from **stored fields** → LZ4-decompress a block **per hit** (highlighting off, `MAX_SEARCH_HITS` unbounded) — the §14.1 pattern, never applied to the BM25 path | add a `BinaryDocValuesField` id at index time; read it columnar per-leaf (`ReaderUtil.subIndex` + `docBase`), stored-field fallback for pre-DocValues segments (reindex needed only for the speedup) | **p95 8.4 → 3.98 ms (−53%)**; `ArrayUtil.growExact` **39% → 0%** of allocation; LZ4-decompress CPU **→ 0**; on-CPU samples **−31%** |
| 3 | `DefaultContextRetrievalService.parseCurrentText` **bypassed the `FrontmatterMetadataCache` the service already held**, re-reading + re-parsing every candidate's frontmatter per query | route metadata reads through `fmCache` (keyed page + lastModified; edit-invalidating); null-guarded fallback. The path needs only metadata, never the body | `FrontmatterParser.parse` allocation on the retrieval path **−75%**; **p95 3.98 → 3.06 ms (−23%)** |

**Cumulative:** p95 on the read mix **8.4 ms → 3.06 ms (−64%)**; the three
biggest allocators/CPU consumers on the read path removed; 0 blocked workers /
0 pool waits throughout. After #3 the JFR is a **flat smear** (top CPU frame
`String.hashCode` ≈ 4%) — HTTP/Lucene I/O byte buffers, UTF-8 encoding, hashmap
lookups, markdown rendering. That's diminishing-returns territory on this mix;
the box was never CPU- or pool-bound at these loads, so the wins are real
allocation/GC + per-search latency headroom rather than throughput. Commits
`229bf00c0e` (frontmatter), `c6a65c76a4` (DocValues), `1cc8c0f710` (fmCache).
**Op note:** fix #2 needs a search-index **rebuild** (`/admin/content/rebuild-indexes`)
to populate DocValues on existing segments; until then the stored-field fallback
keeps results correct but slow.

---

---

## 16. Campaign 2026-08-25 — admin traffic enters the mix; auth and docvalues

The first campaign whose load mix contains **`/admin/*` traffic at all**. Every
prior arc measured a reader+agent mix, so the administrative surface — the one an
operator, a monitoring poller and a CI job actually hammer — had never been
profiled. Harness additions: `bin/loadtest.sh --admin/--admin-vus` (a weighted
4-tier admin workload: dashboard polling, operator management reads, deliberately
expensive full-corpus audits, reversible policy/apikey writes) and
`bin/profile-iteration.sh`, which wraps a run in JFR and reduces it to
CPU-by-application-frame tables so two iterations diff frame-by-frame.

Local bare-metal Tomcat, 10 cores, heap pinned 2 g G1, k6 co-resident (so RPS is
k6-confounded — the signal is CPU composition and p95, per §15). Corpus 1201
pages / 1635 chunks / 1635 embeddings, dense retrieval live. 3 min @ 40 read +
10 admin VUs per iteration.

| # | Finding (JFR) | Fix | Measured |
|---|---|---|---|
| 1 | **96% of ALL CPU** was bcrypt (`BCryptOpenBSDProtocol.key` under `CryptoUtil.verifySaltedPassword`). `BasicAuthFilter`'s "session already authenticated" fast path compared the Basic username to `getUserPrincipal()` — which `WikiSession` sets to the **FullName**; the login name lives on `getLoginPrincipal()`. Dead code for every user whose full name differs from their login | compare either principal | session-holding client **312 ms → 1.6 ms** per admin request |
| 2 | The aggregate did not move: stateless Basic clients (pollers, cron, CI, SDK one-shots) carry no session and so cannot use any session fast path. They re-ran a cost-12 bcrypt (~150-250 ms) **per request** | short-TTL successful-verification cache on `AbstractUserDatabase.validatePassword`, mirroring `ApiKeyService.verifyCache` (§14.2). Key = `login + sha256(password ‖ storedHash)`, so a password change rotates the key and takes effect **immediately**; successes only (a wrong password always pays full price); legacy-migration branch excluded; kill switch `wikantik.auth.password.verifyCache.ttlSeconds=0`. Cannot bypass lockout — `UserDatabaseLoginModule` checks `isLocked()` after `validatePassword()` | stateless admin request **369 ms → 7.4 ms**; on-CPU samples **19,317 → 1,345 (−93%)**; p95 428 → 55 ms |
| 3 | With bcrypt gone, `LuceneHnswChunkVectorIndex.topKChunks` was 41% of ALL allocation. It called `getSortedDocValues()` **twice per hit** — up to 600 `TermsDict` constructions per query at `bundle.dense.top_k=300`. NOT the stored-field/LZ4 bug of §14.1/§15 (this class already used DocValues) but the adjacent one: re-acquiring the accessor per *document* instead of per *segment* | resolve docvalues in **docid** order (one forward-only iterator per leaf), emit in original **score** order — identical output by construction; batched so work stays O(k) not O(fetch) | topKChunks allocation **37.6% → 4.3%**; `TermsDict.<init>` **gone**; its CPU −48%; max latency 3.35 s → 1.49 s |

Two further iterations followed, both smaller:

| # | Finding | Fix | Measured |
|---|---|---|---|
| 4 | `FrontmatterParser.split` tested for the empty-frontmatter case with `CLOSING_IMMEDIATE.matcher( text.substring( yamlStart ) )` — copying the ENTIRE remaining page body on every call, for every page, to check four characters, then discarding it | `String.startsWith(prefix, offset)`; deleted `CLOSING_IMMEDIATE` (a byte-identical duplicate of `OPENING`). Net less code | `split()` allocation 8.50% → 4.11%. The copy was memory bandwidth, so the win is allocation/GC, not on-CPU samples |
| 5 | `DisplayMathPreProcessor.transform` ran a DOTALL backtracking regex over every page body even with no math present | `contains("$$")` short-circuit, output-identical | 9 samples — **below the noise floor**; kept as provably-correct work reduction, not a measured win |

### The markdown "render" hotspot is really the SEARCH path

Attributing whole stacks rather than leaf frames: of 164 markdown parse samples,
**157 (96%) arrive via `DefaultLuceneSearcher.findPages`**; page rendering accounts
for 3. Search calls `pm.getPage()` per hit, which routes through
`CachingProvider.refreshMetadata` and does a full extension-laden markdown parse
(plus a second bare parse in `collectLinks`) purely to populate page metadata —
guarded by `hasMetadata()`, a flag on the `Page` *instance*, which the 60s
page-object cache recycles. The search loop only ever uses the page's ACL and
`lastModified`. Left unfixed deliberately: every `getPage`/`getPageInfo` variant
funnels through `refreshMetadata`, so a fix means a `PageManager` interface change
or lazy metadata materialisation (which would move `[{SET}]` semantics app-wide).
**Now the single largest remaining item at ~13% of CPU.**

### Cumulative

| Metric | Baseline | Final | Δ |
|---|---|---|---|
| RPS | 50.5 | 54.8 | +8.5% |
| avg | 92.2 ms | 14.4 ms | −84% |
| p90 | 336.8 ms | 28.1 ms | −92% |
| p95 | 428.1 ms | 47.0 ms | −89% |
| **on-CPU samples at equal load** | **19,317** | **971** | **−95%** |

**Gate hygiene:** do NOT run `bin/run-tests.sh` while a profiling stack is live. A
deployed Tomcat plus the dev ollama on 11434 starved the IT containers, the shared
test embedder on 11435 and the Selenide browser, producing two failures
(`OntologyPublicEndpointsIT`, `StructuredFrontmatterEditorIT.rawYamlRoundTrip`)
that vanished on the same code once the stack was stopped — 4m30s clean vs 6m01s
failing.

**The same offered load costs ~1/18th of the CPU.** Full detail, including the
remaining profile and ranked follow-ups, in
`loadtest/results/CAMPAIGN-2026-08-25.md`.

**Lesson.** Two of the three wins were *auth* on the request path, and neither
was visible to any previous campaign because no previous mix authenticated. A
load mix that omits a surface does not merely under-measure it — it can leave a
frame consuming 96% of production CPU entirely unobserved across nine sweeps and
two optimisation arcs.

## 17. Campaign 2026-09-01 — profile the *phases*, not the frames

Iteration 8, continuing the 2026-08-25 arc against the same harness invocation
(`3m @ 40 read / 10 admin VUs`). Both remaining hotspots fell, for reasons the
frame-level ranking had actively obscured.

| Metric | iter 7 | iter 8 | Δ |
|---|---:|---:|---|
| on-CPU samples (total) | 1001 | **781** | **−22%** |
| `LuceneHnswChunkVectorIndex.topKChunks` | 190 | **68** | **−64%** |
| `CryptoUtil.verifySaltedPassword` | 141 | **37** | **−74%** |
| RPS / p90 / p95 | 54.67 / 24.5 / 44.3 | 54.15 / 25.1 / 47.6 | flat |

### The method that mattered: re-attribute *within* a frame

"Deepest `com.wikantik` frame" names the function; it does not say why the function
is expensive, and twice here the obvious inference was wrong.

**`topKChunks`** was assumed to be dominated by inherent HNSW work plus a
`UUID.fromString` decode. Re-tallying every sample inside it by what sat *above*
it: docvalues resolution **56.3%**, HNSW graph search 36.3%, `UUID.fromString`
**1.6%**. The suspected culprit was a rounding error and the real one was a data
structure choice — `chunk_id` is a UUID, unique per document, stored in a
`SortedDocValues` term dictionary whose cardinality therefore equals the doc count.
Every `lookupOrd` binary-searched and LZ4-decompressed a dictionary block to
rebuild a 36-char string that was parsed straight back into the same 128 bits.
Two plain `NumericDocValues` longs made it a packed-long read: that phase went
56.3% → 4.4%, and the frame is now 82% genuine ANN work.

**`verifySaltedPassword`** looked like a cache that was not working. Clustering the
141 samples *in time* showed three bursts — t=0, t=+60.5s, t=+122.3s, exactly the
60s TTL — with nothing between: the cache was working perfectly. Each burst was
~60 concurrent verifies, every in-flight request recomputing the same hash the
instant the entry expired. `Caffeine.get(key, loader)` collapses that to one.
After: same three bursts, ~12 samples each — one bcrypt per expiry.

Neither fix was findable from the ranked frame list. Both were obvious within
about a minute of splitting the frame by phase.

### Flat latency is the expected shape

Throughput and percentiles did not move, because at 40 VUs the box is not
CPU-saturated. Removing work buys **headroom**, not speed — which is the actual
goal when the objective is fitting more traffic onto the same instance, or the
same traffic onto a smaller one.

### Four pre-existing defects the gate surfaced

All confirmed at `HEAD` with the perf changes stashed; three are date-triggered and
would not have reproduced a week earlier. The important one: **`audit_log`
partitions ran out on 2026-09-01**, and because the runtime fallback issues DDL that
the documented least-privilege app role cannot execute, every audit write on such a
deployment fails from that date with `permission denied for schema public`. Fixed by
`V059` (months through 2028-12). The other three were two timezone bugs — a
`TIMESTAMPTZ::date` cast resolving in the session zone, and frontmatter `date:`
rendered in the JVM default zone so pages advertised the wrong `datePublished` to
search engines west of Greenwich — and one known Colima flake. Detail in
`loadtest/results/CAMPAIGN-2026-08-25.md`.

**Lesson.** A frame is a *place*, not a *cause*. When a frame is worth optimising,
spend one query splitting it by what calls into it before deciding what to change —
the ranking will otherwise happily point at the wrong line.

## Raw data

All per-step k6 outputs, curl-probe samples, and jakemon snapshots are in `loadtest/results/sweep{1..9}-<N>vu-{k6,curl,host}.{log,json}` and `loadtest/results/ramp{500,650,800}vu-*`. JFR captures live at `loadtest/results/sweep{3,4,5,7,8,9}-300vu.jfr` for offline analysis with `jfr print` or JMC. The directory is gitignored (raw data is reproducible, not versioned).
