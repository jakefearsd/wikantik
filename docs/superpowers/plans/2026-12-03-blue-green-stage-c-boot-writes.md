# Blue/green stage C: boot-write audit

Task 8 of `2026-12-03-blue-green-stage-c.md`. It lists every write to shared state that a standby container can
reach: the database, the shared page and attachment folders, and calls to outside services. Each write gets one
ruling. Tasks 9 and 10 implement the rulings. Design: `docs/superpowers/specs/2026-12-03-blue-green-stage-c-design.md`
(C4 standby, C5 guard, C6 catch-up, C7 promotion).

Rulings:

- **active-only (Task 9)**: the job or writer does nothing while the container is not active. The predicate follows
  one rule:
  - Schedulers, daemons, writer queues and request-path writers gate on **`Ha.isActive()`**. It is true once
    promotion has started the active-only jobs, and false from the start of a drain.
  - Code that runs as part of promotion or drain gates on **`Ha.mayWrite()`** (the write guard is open). This covers
    the `PromotionTasks`, hooks that can fire while the role is `PROMOTING` (the B6 completion hooks, and S9 when
    the B6 hook triggers it), and the audit drain at shutdown (S12).

  A row gated by anything other than `Ha.isActive()` says so in its Ruling cell.
- **deferred to promotion (Task 10)**: a one-shot that runs at boot on an active container. At boot, `Ha.isActive()`
  decides. A standby skips the one-shot and registers it as a promotion task, which runs after the guard opens
  (gate: `Ha.mayWrite()`).
- **skipped on standby (Task 10)**: a listener or step that does its work in memory and skips only the shared
  write while `!Ha.mayWrite()`.
- **not reachable on standby**: no path a standby runs gets there. The reason is stated in the row.

Paths are relative to `wikantik-main/src/main/java/com/wikantik/` unless a module is named. Line numbers are at
commit `6955d8b8de`.

## Measurement

`wikantik-main/src/test/java/com/wikantik/ha/StandbyBootWritesTest.java` boots a lease-mode `TestEngine` against
Postgres. Another holder owns the lease until an hour from now, so the engine stays standby. The test seeds the
following:

- three pages with authored canonical ids, whose `page_canonical_ids` rows the active container has already written;
- a remember-me cookie file in the work folder;
- `wikantik.work.enabled=true` and `wikantik.collab.enabled=true`.

The test waits for the structural-index bootstrap, the ontology `rebuildIfEmpty` and any drift sweep to finish. It
then writes a page file into the page folder, so the watcher fires `POST_SAVE_BEGIN`, and waits 5 s.

Result on `6955d8b8de`: **8 refusals** (`WriteGuards.refusals()` delta) from these logged sources:

| # | Logger [thread] | Refused statement, at |
|---|---|---|
| 1 | `auth.login.LoginCookieFileImport` [main] | INSERT `login_token`, `LoginTokenStore.java:74` (row B1) |
| 2-4 | `pagegraph.spine.PageVerificationDao` [structural-index-bootstrap] ×3 | INSERT … ON CONFLICT `page_verification`, `PageVerificationDao.java:63` (row B4) |
| 5 | `work.runtime.WorkClaimSweeper` [work-claim-sweeper] | UPDATE (refused by the server's read-only session), `wikantik-work/…/JdbcWorkClaims.java:472` (row S3) |
| 6 | `work.runtime.WorkNotifyDispatcher` [work-notify-dispatcher] | INSERT, `wikantik-work/…/JdbcNotifyDispatch.java:107` (row S3) |
| 7 | `work.runtime.WorkNotifyDispatcher` [work-notify-dispatcher] | DELETE, `wikantik-work/…/JdbcNotifyRetention.java:56` (row S3) |
| 8 | `drift.DriftSnapshotRepository` [wikantik-drift-sweep] | INSERT, `DriftSnapshotRepository.java:57`, from the ontology rebuild's completion hook (row B6). `DriftSweepService` logs the same failure a second time |

An earlier run had no `page_canonical_ids` rows, so it showed 3 refused INSERTs at `PageCanonicalIdsDao.java:109`
(row B3) in place of the steady-state `page_verification` refusals. The test does not exercise the embedding
bootstrap (B2), because hybrid retrieval is off in unit tests and the chunk table is empty. It does not exercise
any row that needs a request or a save (S1, L2, S13-S15) or a timer longer than the test (S4-S8). Those rows are
ruled from the code. The test is committed `@Disabled` until Task 10 makes it pass.

## Boot steps and one-shots

| # | Where (file:line) | Trigger | Writes | Ruling |
|---|---|---|---|---|
| B1 | `auth/login/LoginTokens.java:53` → `auth/login/LoginCookieFileImport.java:66` → `LoginTokenStore.insertIfAbsent` (`:74`) | boot step `login-tokens` | `login_token` INSERT; deletes the imported cookie files (work folder) | **deferred to promotion** (Task 10, `remember-me-import`). Measured. |
| B2 | `search/subsystem/SearchWiringHelper.java:318` `BootstrapEmbeddingIndexer.startIfNeeded` → `submitStale` (`search/embedding/BootstrapEmbeddingIndexer.java:297`) → `EmbeddingIndexService.indexStale` | boot step `hybrid-retrieval`; thread `wikantik-embedding-bootstrap` | `content_chunk_embeddings` upserts; calls the embedding server | **deferred to promotion** (Task 10, `embedding-reconcile`). Deferring `startIfNeeded` also defers its reload-when-empty hook (`setReloadWhen(denseIndexEmpty)`): a standby whose boot-time dense-index load failed serves BM25-only retrieval until the catch-up (C6, Task 11) reloads the chunk index or promotion runs the reconcile. |
| B3 | `pagegraph/spine/DefaultStructuralIndexService.java:178` `persistCanonicalId` → `PageCanonicalIdsDao.upsert` (`:109` insert, update path below it) | boot step `structural-spine`; thread `structural-index-bootstrap` (`pagegraph/subsystem/PageGraphWiringHelper.java:121`) | `page_canonical_ids` INSERT/UPDATE, `page_slug_history`. An unchanged row is skipped (a read only) | **skipped on standby** (Task 10, `setPersistAllowed(Ha::mayWrite)`). Promotion re-runs `rebuild()` (`structural-index-persist`). Measured on a fresh database. |
| B4 | `pagegraph/spine/DefaultStructuralIndexService.java:530` `persistVerification` → `VerificationStore.save` → `PageVerificationDao.upsert` (`:63`) | same thread, inside `persistCanonicalId` | `page_verification` INSERT … ON CONFLICT DO UPDATE … WHERE IS DISTINCT. This is refused on **every** standby boot, even when the server would write nothing, because `Jdbc` checks the statement kind before sending it. | **skipped on standby** by the B3 gate (it runs inside `persistCanonicalId`). Promotion's `rebuild()` writes it. Measured (steady state). **Not named in the design.** |
| B5 | `ontology/runtime/OntologyWiringHelper.java:126` `rebuildIfEmpty` → `OntologyRebuildCoordinator.runRebuild` | boot step `ontology`; thread `wikantik-ontology-rebuild` | TDB2 store in the work folder only. `page_canonical_ids` is read | runs on the standby (work folder only, C4). |
| B6 | `ontology/runtime/OntologyRebuildCoordinator.java:176-178` completion hooks: `citation/CitationWiringHelper.java:138` `reconcileAll` → `CitationSync.java:114` `updateStatus`; `drift/DriftWiringHelper.java:81` → `DriftSweepService.triggerAsync` (`:160`) → `DriftSnapshotRepository.insertSweep` (`:53`) | end of any full rebuild. The boot steps `drift` and `citations` register these hooks after `ontology` has started the rebuild, so a rebuild still running at that point fires them. In the measurement it did, with 3 pages | `citations` UPDATE when a status changes; drift sweep and snapshot INSERTs | **deferred to promotion** (Task 10: hooks run only when `Ha.mayWrite()`, else `hooksPending = true`; promotion runs `runHooksIfPending()`, `ontology-hooks`). Measured (drift). |
| B7 | `derived/ConnectorWiringHelper.java:132` `ConnectorConfigService.rebuild` | boot step `connectors` | reads `connector_configs` and credentials; swaps the in-memory registry | not a write: runs on the standby (C6 repeats it in catch-up). |
| B8 | `providers/AbstractFileProvider.java:219`, `providers/VersioningFileProvider.java:138`, `providers/BasicAttachmentProvider.java:123` (`mkdirs`) | `initManagers`: PageManager, AttachmentManager | creates the page, `OLD` and attachment folders on the shared volume if they are missing | **not reachable on standby, under a deployment assumption**: the active container started first on the shared volume and created these folders, and `mkdirs` on an existing folder writes nothing. A standby started on a fresh volume creates only its own local work folders. If the assumption fails (both containers start at once on a fresh shared volume), the standby **can** reach these `mkdirs`. Ruling for that case: **runs on the standby, unguarded**. An empty folder holds no state, and refusing it would fail the boot. A simultaneous `mkdirs` by both containers makes `AbstractFileProvider.java:219` (and `VersioningFileProvider.java:138`) throw in the loser, so that container's first start fails and its restart succeeds. The attachment folder only WARNs. |
| B9 | `auth/sso/OidcDiscoverySelfCheck.java:226` | boot, when SSO is configured | outbound GET of the discovery document; no write | runs on the standby (a read). |
| B10 | the remaining start-up work: `initManagers` (Lucene index, reference scan and snapshot: work folder), steps `persistence`, `audit-dropped-gauge`, `knowledge-core`, `content-services`, `collaboration` (wiring), `content-dates`, `query-log`, `insights` (wiring), `agent-reports`, `reader-readback` (wiring), `work-management` (`WorkWiring.build`), `briefing-log`, `save-filters`; `initAuditSubsystem` (starts S11); `initExtraComponents` (none mapped); `buildSearchSubsystem` (dense index loads from the database, read); `buildPageGraphSubsystem` | boot | nothing shared at start: constructors, reads, listener and filter registration, and thread starts. Each thread they start is its own row | none: the measurement saw no refusal from them. |

## Schedulers, daemons and writer queues

Every row here gates on `Ha.isActive()` unless its Ruling cell names another predicate. Timers keep the schedule
they got at boot and skip ticks while the container is not active. The first tick after promotion runs as
scheduled, and promotion never triggers a run (note 7).

| # | Where (file:line) | Trigger | Writes | Ruling |
|---|---|---|---|---|
| S1 | `search/embedding/AsyncEmbeddingIndexListener.java:155` submit → `runIndex` (`:186`) | `ChunkProjector` sinks on a save (save pipeline) | `content_chunk_embeddings`; calls the embedding server | **active-only** (Task 9). Not reachable today (saves answer 503 on a standby); gated anyway. |
| S2 | `wikantik-connectors/…/connectors/runtime/ConnectorRuntime.java:158-163` due tick, started at `derived/ConnectorWiringHelper.java:136` | 60 s scheduler | derived page files (guarded by the provider check), `connector_sync_state`, `connector_sync_runs`; calls the sources | **active-only** (Task 9). The gate is `Ha::isActive`, passed as a `BooleanSupplier` to the new `startDueTickScheduler` overload, because wikantik-connectors does not depend on wikantik-main. It is checked once per tick. |
| S3 | `work/runtime/WorkDaemon.java:57` loop, used by `WorkClaimSweeper.java:65` and `WorkNotifyDispatcher.java:62`, started at `WikiEngine.java:1913` and `:1952` | daemon threads; the first cycle runs at start | claim expiry UPDATE (`wikantik-work/…/JdbcWorkClaims.java:472`), notification INSERT (`JdbcNotifyDispatch.java:107`), retention DELETE (`JdbcNotifyRetention.java:56`); webhook and email call-outs | **active-only** (Task 9, `Ha::isActive`, checked once per cycle in the `WorkDaemon` loop). The claim sweeper's UPDATE has to be gated at the loop: it bypasses `Jdbc`'s statement check (it was refused by the server's read-only session), so no statement-level gate would catch it. Measured (3 refusals). |
| S4 | `insights/runtime/EffectEvaluationScheduler.java:74`, started at `insights/runtime/InsightsWiring.java:108` | every 24 h | insights effect verdicts | **active-only** (Task 9). |
| S5 | `insights/runtime/ReaderAnalyticsScheduler.java:68`, started at `insights/runtime/InsightsWiring.java:144` | 5 min after start, then every `readbackHours` | reader rollups; reads Umami | **active-only** (Task 9). |
| S6 | `knowledge/eval/DefaultRetrievalQualityRunner.java:131` (`scheduleNightly` `:118`, called at `search/subsystem/SearchWiringHelper.java:474`) | nightly | retrieval-quality run rows | **active-only** (Task 9). |
| S7 | `knowledge/eval/BundleEvalScheduler.java:71`, started at `WikiEngine.java:1670` (`patchContextRetrievalService`) | every `wikantik.bundle.eval.interval.hours` (default 0, off) | `bundle_eval_runs` | **active-only** (Task 9). |
| S8 | `ontology/runtime/OntologyRebuildScheduler.java:117` (rebuild, first run 10 min after start) and `:144` (compaction tick) | 24 h / 168 h | TDB2 (work folder); a rebuild fires the B6 hooks | **active-only** (Task 9, per C4). Compaction itself writes only the work folder: see note 4. |
| S9 | `drift/DriftSweepService.java:167` `triggerAsync` | the ontology hook (B6); admin request | drift sweep and snapshot rows | **active-only** (Task 9). Gate: **`Ha::mayWrite`**, not `isActive`. The B6 hook can trigger the sweep while the role is `PROMOTING`, when `isActive()` is still false. The admin request path is already refused on a standby. Measured via B6. |
| S10 | `collab/adapter/CollabWiring.java:126` tick → `collab/CollabSessionRegistry.java:362` `renames.retryPending`, `:366` draft retention, per-session settle and publish | 1 s scheduler | collab draft rows; page files (publish) | **active-only** (Task 9, `Ha::isActive`, checked once per tick; the tick thread keeps running). With no drafts past retention and no sessions it writes nothing (measured). |
| S11 | `audit/AuditWriterThread.java:109` `run` → `:66` `repository.append`, started at `audit/AuditSubsystemFactory.java:34` | thread polling the audit queue | `audit_log` | **active-only** (Task 9: entries wait; overflow is counted as dropped). The standby still enqueues entries for sign-ins and denials on `/admin/ha`. |
| S12 | `WikiEngine.java:1898` `AuditWriterThread.shutdownAndDrain` (`audit/AuditWriterThread.java:148`) | engine shutdown | `audit_log` (the queued entries) | **active-only** (Task 9). Gate: **`Ha.mayWrite()`**, not `isActive`. `isActive()` turns false at the start of a drain, yet a planned handover must still drain the queue before it releases the lease (C7). A standby's guard is closed, so its shutdown drains nothing. **Not named in the design**, see note 2. |
| S13 | `knowledge/querylog/JdbcQueryLogService.java:79`, `:93` (writer `QueryLogWiring.java:65`) | search and MCP retrieval requests | `retrieval_query_log` | **active-only** (Task 9: drop at submit). Not reachable today (those requests answer 503). |
| S14 | `knowledge/querylog/JdbcBriefingLogService.java:65` (writer `BriefingLogWiring.java:59`) | `get_briefing` requests | `briefing_log` | **active-only** (Task 9: drop at submit). Not reachable today. |
| S15 | `auth/apikeys/ApiKeyService.java:259` → `touchLastUsed` (`:418`) | any bearer-key verification, which includes `wikantik-tools/…/ToolsAccessFilter`. That filter is registered with `isMatchAfter=false` (`wikantik-tools/…/tools/ToolsServerInitializer.java:82`), so on `/tools/*` it runs **before** `HaRoleFilter` | `api_keys.last_used_at` UPDATE | **active-only** (Task 9: drop at submit). **Reachable on a standby** through `/tools/*`, see note 3. |

## Event listeners and the save pipeline

On a standby, `PageDirectoryWatcher.invalidateCaches` (`providers/PageDirectoryWatcher.java:346`) fires only
`POST_SAVE_BEGIN`. Its other work (references, Lucene) stays in the work folder. Saves, deletes and renames through
the page manager answer 503, and the background page writers (S2, S10) are active-only, so `POST_SAVE_END`,
`PAGE_DELETED` and rename events do not occur on a standby.

| # | Where (file:line) | Trigger | Writes | Ruling |
|---|---|---|---|---|
| L1 | `collab/adapter/CollabPageEventListener.java:131` | `POST_SAVE_BEGIN` (the watcher) and `POST_SAVE_END` | settling a live session: page file publish, collab rows | **skipped on standby** (Task 10, `Ha::mayWrite`). A standby holds no live session (`/api/collab/*` answers 503), so it does nothing today. Measured: the watcher's event wrote nothing. |
| L2 | `auth/LastLoginEventListener.java:86` → `auth/user/JDBCUserDatabase.java:541` `recordLastLogin` | `LOGIN_AUTHENTICATED`: sign-in on `/admin/ha` through `BasicAuthFilter`, `RememberMeAuthFilter` or the form | `users.last_login` | **skipped on standby** (Task 10). The sign-in itself succeeds. |
| L3 | `pagegraph/spine/StructuralIndexEventListener.java:83` → `DefaultStructuralIndexService.java:374` `applyIncrementalUpdate` → `persistCanonicalId` | `POST_SAVE_END` | `page_canonical_ids`, `page_verification` | **skipped on standby** (the B3 gate covers it, since both paths go through `persistCanonicalId`). Not reachable today. |
| L4 | `pagegraph/spine/DefaultStructuralIndexService.java:466`, `:481` `onPageDeleted` → `dao.delete` and the retirement listeners (`pagegraph/subsystem/PageGraphWiringHelper.java:183`, `:188`; `citation/CitationWiringHelper.java` `registerRetirementCleanup`) | `PAGE_DELETED` | `page_canonical_ids`, `page_owners`, comment threads, `citations` | **not reachable on standby**: only a delete through the page manager fires `PAGE_DELETED`, and that answers 503. The watcher's delete path fires `POST_SAVE_BEGIN` only. |
| L5 | `comments/PageOwnershipSaveFilter.java:86` → `PageOwnerService.getOwner` (find-or-create; it **does** write: `comments/PageOwnerService.java:100` `insertRow`) | save filter `postSave` | `page_owners` | **not reachable on standby** (save pipeline only). The other caller, `wikantik-rest/…/CommentThreadResource.java:207`, is a request that answers 503. |
| L6 | the other `event/PageLifecycleListener` subclasses: `CitationEventListener`, `seo/ContentDateEventListener`, `knowledge/chunking/ChunkLifecycleListener`, `ontology/runtime/OntologyEventListener` | `POST_SAVE_END`, `PAGE_DELETED`, rename. `PageLifecycleListener.actionPerformed` ignores `POST_SAVE_BEGIN` | citations, content dates, chunks; the ontology one writes TDB2 only | **not reachable on standby**. |
| L7 | data-source save filters added at `WikiEngine.java:1247-1262` (`ChunkProjector`, `FrontmatterDefaultsFilter`, `StructuralSpinePageFilter` and the validators, `PageOwnershipSaveFilter`) | save pipeline | chunks, canonical ids, owners | **not reachable on standby**. |
| L8 | `auth/user/AbstractUserDatabase.java:244` → `save( profile )` (`:246`), the transparent `{SHA-256}` → bcrypt re-hash in `validatePassword` | a successful sign-in against a legacy hash (form, Basic auth on `/admin/ha`) | `users.password` | **skipped on standby** (Task 10, gate **`Ha.mayWrite()`**): the sign-in succeeds and the re-hash waits for a sign-in on the active container. Before the gate, the refused save made `validatePassword` return false, so the **sign-in failed** on a standby. Found by Task 10's `StandbyLoginTest`; not in the first audit. |

## Considered: no shared write

These run on the standby unchanged:

- `POST_SAVE_BEGIN` listeners other than L1: `render/DefaultRenderingManager.java:635` (render cache), `wikantik-observability/…/WikiMetrics` (counters), `wikantik-admin-mcp/…/resources/WikiEventSubscriptionBridge` (in-memory MCP notifications), `audit/AuditEventListener` (audits `POST_SAVE_END` and `PAGE_DELETED` only).
- Work-folder writers: Lucene (`search/LuceneSearchProvider.java` `LuceneUpdater`), the reference snapshot (`pagegraph/references/ReferenceSnapshotStore.java:76`), TDB2 (B5, `ontology/runtime/OntologyPageSyncQueue.java:68`, compaction), JFR (`wikantik-observability/…/JfrProfilingService`).
- The lease store (`ha/JdbcLeaseStore.java`): its own connections, never read-only by design (C5).
- Health and metrics: `wikantik-observability/…/health/DatabaseHealthCheck.java` reads.
- In-memory refreshes: `search/subsystem/SearchWiringHelper.java:85` BM25 refresh, the dense-index reload hooks, live values.
- Request-only writers (REST, MCP, SCIM, admin handlers, import and backfill jobs, `ContentIndexRebuildService`, remember-me issue/delete in `CookieAuthenticationLoginModule`): every such request answers 503 on a standby (`wikantik-rest/…/HaRoleFilter.java`). The exception is `/tools/*` (S15).

## Row count by ruling

| Ruling | Rows |
|---|---|
| active-only (Task 9) | 15: S1-S15 |
| deferred to promotion (Task 10) | 3: B1, B2, B6 |
| skipped on standby (Task 10) | 6: B3, B4, L1, L2, L3, L8 |
| not reachable on standby | 5: B8, L4, L5, L6, L7 |
| runs on the standby, no shared write (outside the four rulings) | 4: B5, B7, B9, B10 |

## Notes for Tasks 9 and 10

1. **B4 is the steady-state refusal.** Once the active container has written the canonical-id rows, a standby boot
   refuses one `page_verification` statement per page with an authored canonical id, so on a production corpus
   that is one refusal for most pages on every standby start. The B3 gate in `persistCanonicalId` covers it, because
   `persistVerification` runs inside `persistCanonicalId`. Task 10's tests should assert on `page_verification`, not
   only on `page_canonical_ids`.
2. **S12, the shutdown drain.** `WikiEngine.shutdown` calls `shutdownAndDrain`, and that writes the queued entries
   directly. A standby that is stopped would have its writes refused. Proposed: while `!Ha.mayWrite()`,
   `shutdownAndDrain` writes nothing and logs at WARN how many entries it leaves. The gate is `mayWrite`, not the
   writer thread's `isActive`, so a draining active (guard still open) still writes its queue.
3. **S15, `/tools/*` reaches the standby.** `ToolsAccessFilter` is mapped with `isMatchAfter=false`, so for
   `/tools/*` it runs before `HaRoleFilter`. A standby therefore verifies the bearer key, which reads `api_keys`
   and submits the last-used touch, and applies the tools rate limit, all before it answers 503. Task 9's
   drop-at-submit removes the write. Registering the tools filter with `isMatchAfter=true` would make `HaRoleFilter`
   first for every path, as `web.xml` intends; that is outside Tasks 9 and 10.
4. **The design's C4 list against the code.** C4 lists "per-save ontology sync to the database" as active-only. The
   code (`ontology/runtime/OntologyPageSync.java`) writes only the TDB2 store and reads `page_canonical_ids`, so there
   is no shared write to gate. On a standby the sync is driven by the Task 11 catch-up, as C6 says. Ontology
   compaction (S8) also writes only the work folder. It stays active-only per C4. As a result, a long-lived standby's
   TDB2 store is compacted only after a promotion.
5. **B6 is a race, and it fires on a real standby.** The hooks are added to a list that is read when the rebuild
   completes. The `drift` and `citations` boot steps add them a few milliseconds after `ontology` starts
   `rebuildIfEmpty`. In the measurement a 3-page rebuild outlasted that window and the drift sweep ran. A production
   corpus always will.
6. **Statements outside `Jdbc`'s check.** The claim sweeper's UPDATE (`JdbcWorkClaims.java:472`) was refused by the
   read-only session at the server, not by `Jdbc`'s statement check. The guard still held, and the refusal was
   counted.
7. **Timer cadence across promotion.** Active-only timers (S2, S4-S8, S10) are scheduled once at boot, on the
   standby as on an active container. Each tick that arrives while `!Ha.isActive()` does nothing, and after
   promotion the next scheduled tick runs. No promotion task triggers a first run. After a long standby, a job can
   therefore wait up to one configured interval after promotion (24 h by default for the nightly jobs, 168 h for compaction, S8; S5 and S7 are configurable). A
   planned handover promotes minutes after the standby booted, so it loses nothing. The daemons (S3) and the
   writer queues (S1, S11, S13-S15) resume on their next cycle or submit.
8. **One predicate rule.** See "active-only" above: `Ha.isActive()` for schedulers, queues and request-path writes,
   `Ha.mayWrite()` for promotion and drain code. The rows that use `mayWrite` are B6, S9 and S12, plus every Task 10
   "skipped on standby" row and the promotion tasks.
