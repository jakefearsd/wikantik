# Performance Tuning 2026-12-18 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development to implement this plan task-by-task.

**Goal:** Make the wiki faster in the blue/green topology after the work module's removal: lower CPU per search, a shorter traffic pause at a planned release, no periodic stalls, less database and log load.

**Architecture:** Phase A measured a production clone on docker2 (blue/green, 2.9.20) and ranked the opportunities. This plan implements the code changes in five independent tasks, each with tests, then phase B re-measures on the same clone and the configuration changes are settled from those numbers.

**Tech Stack:** Java 25, Lucene 10 (HNSW, BM25), PostgreSQL 19, Tomcat 11, Caddy, k6, JFR.

**Spec:** `loadtest/results/perf-2026-12-18/PHASE-A.md` (untracked measurement report), section 7 "Tuning opportunities". Each task names its items there (O1…O11, O-C1…O-C5); the evidence, code locations and proposed change for an item are in that section. Line numbers there are at commit `f8c37e755b`.

## Global Constraints

- Sole developer: work on `main`. Stage files by name, never `git add -A`. Commit messages 1-3 lines.
- Pre-commit gate: `bin/run-tests.sh --parallel 4` green before every commit. Long Maven runs through `bin/agent-build.sh`.
- Test first: every behaviour change gets a test that fails before the change. A pure performance change with no observable behaviour gets a test that pins the behaviour that must NOT change, plus a test of the new mechanism (for example: one segment after a reload; no stored-field read on the hot path; a reader not blocked while a refresh runs).
- **Retrieval results must not change**: never touch chunk-top, `efSearch`, quantization, RRF weights or ranking. A change that can alter approximate-nearest-neighbour results must pass the repository's retrieval parity/eval check and report the numbers.
- HA correctness outranks speed: at most one writer; a standby never serves stale content it believes is current; a promotion never skips changes it has not consumed.
- Every new `wikantik.*` key is declared in `ini/wikantik.properties` first (section, description, `Type:`, default); references regenerated with `bin/config-reference.sh --write`. No new metric store, poller or alerting in the product (jakemon owns those).
- No empty catch blocks. PMD ratchet: baseline entries only come out. Coverage floors never lowered, no exclusions added.
- No migration unless a task says so. docker1 (production) is not touched. No release without the owner.
- Owner decisions NOT taken by this plan, to be raised at the end: de-duplicating the `login.ok` audit row (audit semantics); shortening the HA lease (false-failover risk); raising the 3 GiB slot limit.

## Review Focus

1. A page saved or deleted while the single-segment index is being merged or reloaded: the next search sees it exactly as before (Task 1).
2. A search whose top hits are mostly pages the caller may not view: still returns a full page of permitted results and a sane total; deep paging still works (Task 2).
3. A promotion right after a burst of writes, and a promotion where the standby's last reload failed: the new active serves every change (Task 3).
4. Readers during a refresh that fails or is slow: they get the previous data, never an exception and never an unbounded wait; a first-ever load still blocks correctly (Task 4).
5. A Basic-auth request with wrong credentials, a locked account, or a must-change-password account: refused exactly as before, and still audited (Task 5).

---

### Task 1: Chunk search hot path (O1 steps 1-2, O2)

**Files:** `LuceneHnswChunkVectorIndex.java`, `HnswHitResolver.java`, `LuceneBm25ChunkIndex.java` and their tests (find the modules with `git grep -l`).

- [ ] **Step 1:** Tests first. HNSW: after `reload()` and after a burst of `upsertChunks` followed by the refresh the save path uses, the searcher has exactly one segment, and a fixed query over a fixture corpus returns the same top-k chunk ids as before the change (pin with the current code first). BM25: `topKChunks` returns the same ids and pages as today for a fixture corpus (pin first), and does not call stored-field retrieval on the hot path (assert through the mechanism the code exposes, e.g. the index has docvalues fields for id and page and the method reads them).
- [ ] **Step 2:** HNSW into one segment (RAM buffer above the index size and/or a merge after reload and after an upsert burst; a merge must never block or lose a concurrent save). Move the HNSW index off the heap (`MMapDirectory` under the instance's work directory, cleaned at start and rebuilt at boot as today; fall back to the in-heap directory with a WARN if the directory cannot be created). Keep `COSINE`: do not change the similarity function.
- [ ] **Step 3:** BM25: write chunk id and page as docvalues at `addDocument`; read them per leaf in `topKChunks`.
- [ ] **Step 4:** Run the retrieval parity/eval check the repository provides for dense changes and report before/after numbers. `mvn test` for the touched modules, then the gate. Commit `perf(search): one HNSW segment off-heap; BM25 chunk ids from docvalues`.

### Task 2: Page search stops loading every hit (O3, O11 search log line)

**Files:** `DefaultLuceneSearcher.java` and its callers' tests.

- [ ] **Step 1:** Tests first: with N matching pages of which the first K are not viewable by the caller, a search for `limit` results returns `limit` permitted results in the same order as today; offset paging returns the same pages as today; the reported total is what the API documents (keep today's value if any caller or the REST contract depends on an exact count: find out, and say so in the report). Pin today's behaviour before changing.
- [ ] **Step 2:** Search `(offset + limit) × overfetch`, re-query deeper only when permission filtering leaves too few; do not load bodies or check ACLs for hits that will be trimmed. Per-search INFO line to DEBUG.
- [ ] **Step 3:** Module tests, gate. Commit `perf(search): page search fetches what it returns`.

### Task 3: Promotion without a duplicate reload (O5 step 1, O-C5)

**Files:** `SharedTablesCatchUp.java`, `StandbyCatchUp` and the promotion path (`com.wikantik.ha.*`), `DefaultStructuralIndexService.java`, their tests; `docker/config` Tomcat `catalina.properties` for the TLD scan.

- [ ] **Step 1:** Tests first: a promotion whose last successful catch-up consumed the current chunk fingerprint does not reload the chunk indexes again; a promotion after a change it has not consumed does; a promotion after a failed catch-up does a full reload; the structural rebuild at promotion covers every page changed since the last pass (and everything, when that is unknown). Use the existing HA test style (`DeferredBootWritesTest`, `StandbyBootWritesTest`).
- [ ] **Step 2:** Implement. Do not change who may write when, the lease, or readiness semantics.
- [ ] **Step 3:** Skip the TLD jar scan in the image's Tomcat configuration (the app has no JSP tag libraries: verify first; if any exists, leave the scan and report).
- [ ] **Step 4:** `bin/run-tests.sh --module ha` and `--module bluegreen`, then the gate. Commit `perf(ha): a promotion does not repeat the reload it just finished`.

### Task 4: Stalls and database load (O4, O6, O9, O10, O11 demand rows)

**Files:** `PageEmbeddingSimilarity.java`, `DefaultReferenceManager.java`, `ContentChunkRepository.java` / `ContentIndexRebuildService.java`, the admin content-audit handlers, `JdbcDemandStore.java`, and tests.

- [ ] **Step 1:** Tests first: a reader during a similarity refresh is not blocked and gets the previous snapshot; a failed refresh keeps the previous snapshot and logs; reference reads proceed while an update holds the write path, and a reader never sees a half-applied update; index-status aggregates are computed once per chunk fingerprint (or TTL) and again after it changes; the audit results are recomputed after a save; demand rows equal today's result for a fixture (pin first), computed with SQL `GROUP BY`.
- [ ] **Step 2:** Implement: stale-while-revalidate for the similarity snapshot; an immutable published snapshot for reference reads; memoised index-status inputs keyed on `ChunkTableFingerprint`; audit results cached per page-store version; `GROUP BY` in SQL.
- [ ] **Step 3:** Module tests, gate. Commit `perf: no reader waits on a refresh; admin aggregates are cached`.

### Task 5: Basic-auth requests and log volume (O7 without the audit change, O8, O-C4)

**Files:** `BasicAuthFilter.java`, `PasswordVerifyCache.java`, the security log call, `EmbeddingIndexService` / `AsyncEmbeddingIndexListener.java`, `docker/proxy/Caddyfile`, tests.

- [ ] **Step 1:** Tests first: a cookieless Basic request creates no container session and still authenticates, authorises and audits exactly as today (Review Focus 5 cases); a Basic request that carries a session cookie behaves as today; an expired password-verify entry does not block callers while it refreshes, and a changed password is never accepted from the cache after the change; the embedding-race log line carries the page and chunk count and no vector.
- [ ] **Step 2:** Implement. `login.ok` audit rows stay one per request (owner decision pending); only the per-request security log line moves to DEBUG.
- [ ] **Step 3:** Caddy access log without response headers (keep status, duration, method, URI, remote, User-Agent; check what jakemon's log pipeline parses from it first, read-only, and keep those fields).
- [ ] **Step 4:** Module tests, gate. Commit `perf(auth): stateless Basic requests hold no session; quieter logs`.

### Task 6: Re-measure and settle the configuration (phase B; controller-run)

- [ ] Build the image from `main`, load it on docker2, release into both slots of the clone, age the JVMs as phase A did.
- [ ] Re-run B2, B3, D1, D3, C1, C3 and compare with phase A per item's "Prove" line. On the clone, try O-C1 (in-flight cap 96 and 192, Tomcat threads 200) and O-C2 (`MALLOC_ARENA_MAX=2`, with NMT) and record the numbers.
- [ ] Commit the configuration values the numbers support (compose / `.env.example` / `server.xml`), write `loadtest/results/CAMPAIGN-2026-12-18.md`, and present the owner decisions.
