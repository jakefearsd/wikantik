# Knowledge MCP Search Repairs, Phase 3 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the five ranking/scope repairs R11–R15 so each can be switched on by configuration once a harness run on the production corpus shows it helps. Nothing changes for any caller while the flags stay at their defaults.

**Architecture:** R11 and R12 are new stages of the existing `wikantik.bundle.rerank.chain` (`BundleRerankers` → `SectionRerankChain`). R13 is a post-cut step inside `DefaultBundleAssemblyService` that asks the candidate source for a section's stored chunks. R14 is a query-conditional fuser inside `HybridChunkSectionSource`. R15 adds a page predicate to `BundleOptions` that the chunk sources apply before fusion truncation, and an MCP switch that uses it for `clusters`. All live in `wikantik-main` `com.wikantik.knowledge.bundle` except R15's MCP part (`wikantik-knowledge`) and R15's option (`wikantik-api`).

**Tech Stack:** Java 25, JUnit 5, Mockito, Maven; `PostgresTestDb` for the one new repository query (R13).

**Spec:** `docs/superpowers/specs/2026-12-14-knowledge-mcp-search-repairs-design.md` §6 (R11–R15), §7. Phase 2 (`docs/superpowers/plans/2026-12-15-knowledge-mcp-search-repairs-phase-2.md`) is assumed committed; R15 builds on its `AssembleBundleTool`/`AssembleBundleWire`/`AssembleBundleRequest`.

## Planner rulings

1. **One golden fixture proves "flag off is byte-identical".** Task 1 step 1 creates `BundleFlagOffGoldenTest` on the pre-phase-3 code and captures its output into `src/test/resources/bundle/flag-off-golden.json`; every task re-runs it unchanged. It builds the service through `BundleServiceWiring.build` with the **shipped** `ini/wikantik.properties` loaded from the classpath (so it also proves every new default is off) and a stub source. Sources changed internally (R14, R15) add their own source-level identity tests. *Cost if wrong:* none beyond a stale golden, which fails loudly.
2. **R11 definitions.** Leaf heading = last `headingPath` element with leading section numbering (`^\d+(\.\d+)*\.?\s+`), emphasis/backtick markers and a trailing colon removed. Navigational when the leaf matches (case-insensitive, whole leaf) `references | see also | further reading | related\b.* | where to go next | member pages | start here`, **or** link characters exceed half the stripped text: link characters = total length of matches of `\[[^\]\n]*\]\([^)\n]*\)` and `\[\[[^\]\n]*\]\]`. The query "asks for references" when it matches `\b(references?|links?|sources?|see also|further reading|citations?|bibliography)\b` (case-insensitive); then the stage returns its input. *Cost:* "Related …" also demotes headings like "Related work in X"; a references-asking query phrased otherwise ("where can I read more") still demotes.
3. **R12's "head" is per page, not per cut.** A stage cannot know the eventual cut, so: walk in order; a section whose page already has `max` sections kept moves to an overflow list; result = kept + overflow, both in original order. With one page only, the order is unchanged.
4. **R13 is not a rerank stage.** It runs after the cut, per kept section, inside `DefaultBundleAssemblyService`, and only for the first `BundleServiceWiring.MAX_SECTIONS` (12) sections of a bundle — the briefing asks the service for a larger pool, and an unbounded per-section lookup there would be dozens of queries. Pool knowledge travels in a side map on `SectionCandidates` (not a new `CandidateSection` component, which would break record equality in every source test). The chunk lookup is a default method on `SectionCandidateSource`, implemented by the two chunk sources that already hold the `ContentChunkRepository`, so no wiring signature grows. `citation.spanSha256` then hashes the expanded raw (pre-live-value) span — still "a hash of the stored text"; nothing server-side verifies span hashes (grep: only `CitationHandle`, `AssembleBundleWire`, `AssembleBundleTool` mention them). *Cost:* a caller that verified a hash against one stored chunk sees a mismatch when the flag is on; the SA entry says so.
5. **R13 overlap removal** reverses `ChunkOverlap`: the next chunk of the same heading path may begin with a clean tail of the previous chunk's text followed by a blank line; the merger drops the longest prefix `p` of the next chunk such that `p` ends right before a `"\n\n"`, `p` is non-empty, and the previous chunk's text ends with `p`. Chunks join with `"\n\n"`. If the stored chunk at the anchor index no longer equals the candidate's text (page re-chunked since retrieval), the candidate's text is kept.
6. **R14 needs an enable switch** the spec does not name: `wikantik.bundle.bm25.short_query.enabled` (default `false`), beside the spec's `.bm25_weight`/`.dense_weight` (1.0/1.0) and a `.max_terms` (3). It applies to the HYBRID source only (LEXICAL already ignores dense). A term is a whitespace-separated token holding at least one letter or digit.
7. **R14's evidence needs the identifier corpus in the Java harness.** `queries-identifiers.csv` uses category `IDENTIFIER`, which `BundleCategory` does not have (it was scored by Python spikes). Task 4 adds `IDENTIFIER` (not baseline, has gold) and adds `recallByCategory` to the `bundle-eval figures:` INFO line, so the evidence run reads SIMILARITY and IDENTIFIER recall in one place.
8. **R15 is flagged and goes last.** §6 puts every phase-3 change "behind a flag, default off", and the removal of `scope.outOfScopeDropped` is stated as a consequence of removing the post-filter ("removed with them"), so it follows the pre-filter's flag: `wikantik.bundle.cluster_prefilter.enabled` (default `false`). Off: today's post-filter, pool arithmetic and `outOfScopeDropped`, unchanged. On: the predicate goes to the service, no pool arithmetic, and `scope` is `{clusters}` only. Phase 2's SA entry already marks `outOfScopeDropped` deprecated. The legacy path and constants are deleted in the follow-up that flips the default, not here. While on, the tool still drops any out-of-scope section after assembly (a `BundleAssemblyService` whose default `assemble(query, options)` ignores the predicate must not leak scope), but reports no count. Scoped calls keep the three-section floor (`requestedMax = MAX_VALUE`), as in phase 1.
9. **Evidence runs are the controller's, on the production corpus, and cost about an hour per arm**: the bundle eval runs only from `BundleEvalScheduler`, whose interval is whole hours and whose first tick is one interval after start. Each task only writes the recipe and the ship criterion into `eval/bundle-corpus/baseline-notes.md`.
10. **Signature limits.** PMD 7.17 `ExcessiveParameterList` reports above 8 parameters (private constructors exempt; verified from the rule's bytecode). New public constructors stay at 7: R13 adds `BundleOutputShaping( KneeCutoff knee, SectionExpansion expansion )` instead of an 8th parameter; R14 adds a 7-argument `HybridChunkSectionSource` constructor whose last parameter is a `ShortQueryFusion` (the boolean `lexicalOnly` overload stays) over a private 8-argument one.

## Global Constraints

- Every new behaviour is off by default, and with it off the bundle, REST `GET /api/bundle`, the briefing and MCP output are byte-identical to before (golden, ruling 1).
- Every new key is declared in `wikantik-main/src/main/resources/ini/wikantik.properties` first (section, description, `Type:`, explicit default), read in code with the same default, then `bin/config-reference.sh --write`; `ConfigSurfaceDriftTest` and `ConfigReferenceRegressionTest` pass. An edited key comment also needs the regeneration.
- No schema change and no migration (R13's query uses the existing `(page_name, chunk_index)` unique index; `heading_path` is `TEXT[]`).
- Database access only through `com.wikantik.jdbc.Jdbc` (`ContentChunkRepository extends JdbcSupport`). Cluster comparisons only through `ClusterPath`/`ClusterLookup`. Rerank stages reorder only, never drop, and return their input on failure. No empty catch blocks.
- Each task leaves the gate green on its own and is its own commit (controller step at the end of each task). Each task's verification includes `mvn pmd:check -Pcomplexity-gate -pl <touched modules>`. No new logic inside `DefaultBundleAssemblyService.assemble`, `AssembleBundleTool.doExecute` or `HybridChunkSectionSource.candidates` beyond a call into a helper.
- No harness evidence run in any task; no production write.
- Before testing a downstream module after editing `wikantik-api`, run `mvn install -pl wikantik-api -DskipTests -q`.

## Review Focus

1. **Flag off is byte-identical** — `BundleFlagOffGoldenTest.shippedDefaultsAreByteIdentical` (created task 1, re-run by every task), plus `shortQueryDisabled_isIdentical` (task 4) and `nullPageFilter_isIdentical` (task 5).
2. **nav-demote on a query that asks for references** — order untouched. `queryAskingForReferencesKeepsOrder` (task 1).
3. **"Related" vs "Relational"; numbered headings** — `navigationalHeadings` and `ordinaryHeadingsAreNotNavigational` (task 1).
4. **page-cap with fewer pages than the cap, or one page** — `onePageKeepsItsOrder`, `fourthSectionMovesBehindTheNextPage` (task 2).
5. **Expansion budget edge and overlap false positives** — `budgetIsInclusive`, `textWithoutBlankLineIsNotTreatedAsOverlap` (task 3).
6. **Expansion against a re-chunked page** — `staleAnchorKeepsCandidateText`, `noStoredChunksKeepsCandidateText` (task 3).
7. **Expanded span vs hash vs live values** — `expandedSectionIsServedAndHashedAsStoredText` (task 3).
8. **Short-query term counting** — `termCount` cases incl. punctuation-only tokens and dotted identifiers (task 4).
9. **Pre-filter reaches past the fusion truncation and reports in-scope similarity** — `pageFilterAppliesBeforeFusionTruncation`, `pageFilterTopSimilarityIsInScope` (task 5).
10. **A service that ignores the predicate cannot leak scope; sibling-prefix clusters stay out** — `prefilterOn_serviceIgnoringThePredicateStillStaysInScope`, `prefilterOn_predicateUsesClusterPathNotPrefix` (task 5).

## Evidence-run recipe (for the controller, referenced by every task's notes)

On a deployment holding the production corpus and dense index (a prod-clone; any docker1 change is handed to the owner as a `!` command):

1. Absolute paths: `wikantik.bundle.eval.corpus = /…/eval/bundle-corpus/queries.csv` (with `thresholds.properties` beside it), `wikantik.bundle.eval.extra_corpora = /…/queries-external.csv,/…/queries-absent.csv` (task 4 adds `/…/queries-identifiers.csv`), `wikantik.bundle.eval.interval.hours = 1`.
2. Control arm: the flag(s) under test at their defaults. Restart; after the first tick (one hour) record the `bundle-eval figures:` line from `catalina.out` and `SELECT run_at, overall_recall, recall_similarity, recall_relational, recall_boundary FROM bundle_eval_run ORDER BY run_at DESC LIMIT 1;`.
3. Treatment arm: the flag(s) on, same corpus, restart, same capture.
4. Fill the task's table in `baseline-notes.md`, state the verdict against the criterion, set `interval.hours` back to `0`.

---

### Task 1: R11 — `nav-demote` stage

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/knowledge/bundle/NavDemoteSectionReranker.java`
- Create: `wikantik-main/src/test/java/com/wikantik/knowledge/bundle/BundleFlagOffGoldenTest.java`, `wikantik-main/src/test/resources/bundle/flag-off-golden.json`
- Modify: `BundleRerankers.java` (stage name), `ini/wikantik.properties` (the `wikantik.bundle.rerank.chain` comment lists `nav-demote`), `eval/bundle-corpus/baseline-notes.md`
- Test: `NavDemoteSectionRerankerTest.java` (new), `BundleServiceWiringTest.java`

**Interfaces:**
- Produces: `final class NavDemoteSectionReranker implements SectionReranker` (no-arg constructor); `static boolean isNavigational( CandidateSection s )`; `static boolean asksForReferences( String query )`; `static double linkShare( String text )`. `rerank` returns the **same list instance** when the query asks for references or no section is navigational; otherwise non-navigational sections in order, then navigational ones in order.
- Produces: chain stage name `nav-demote` in `BundleRerankers.buildChain`.

- [ ] **Step 1: Golden first, on unchanged code.** `BundleFlagOffGoldenTest.shippedDefaultsAreByteIdentical`: load `ini/wikantik.properties` from the classpath; build the service with `BundleServiceWiring.build( retrieval, Map.of( HYBRID, fixture ), dao, pageManager, props )` (mock the DAO and page manager the way `build_densePath_usesDenseSource_resolvesCanonicalAndVersion` does). The fixture source returns 18 candidates over 5 pages: a page with 5 sections, a `References` section, a `7. See Also` section, a link-list section, a `Related Pages` section, sections with multi-line text. Serialize with `new GsonBuilder().serializeNulls().create()` the bundles for `assemble( "kanban wip limits" )`, `assemble( "sources for kanban" )` and `assemble( "kanban wip limits", new BundleOptions( RetrievalMode.HYBRID, 6 ) )` as one JSON array; on the first run write it to the resource file and fail with "golden written; re-run"; afterwards compare to the file. Commit the resource with this task. It must pass on the code as it is before step 4.
- [ ] **Step 2: Failing tests** in `NavDemoteSectionRerankerTest`:
  - `referencesSectionMovesToTheTail`: `[Refs, A, B]` → `[A, B, Refs]`.
  - `navigationalHeadings` (RF 3): leaves `References`, `7. See Also`, `**Further Reading**`, `Related Pages`, `Related`, `Where to Go Next`, `Member pages`, `Start here:` → navigational.
  - `ordinaryHeadingsAreNotNavigational` (RF 3): `Relational Model`, `Starting a Sprint`, `Sources of Variation`, `Referenced Configuration`, empty path → not.
  - `linkListBodyIsNavigational`: heading `Overview`, body `"- [A](A)\n- [B](B)\n- [[C]]"` → navigational; a body with links at 40% of characters → not.
  - `queryAskingForReferencesKeepsOrder` (RF 2): `"sources for kanban WIP limits"`, `"scrum references"`, `"links about sprints"` → `assertSame` input.
  - `noNavigationalSectionReturnsTheSameList`: `assertSame`.
  - `demoteIsAStablePermutation`: for `Fuzz.cases( 200 )` random lists (seed `Fuzz.seed( 20261215L )`, `Fuzz.reproduce()` in the message) the output has the same multiset, non-navigational order preserved, navigational order preserved, every navigational after every non-navigational.
  - `BundleServiceWiringTest.rerankChainNavDemote_buildsChainContainingNavDemote` (chain `nav-demote` → `SectionRerankChain` whose only stage is a `NavDemoteSectionReranker`).
- [ ] **Step 3: Run** `mvn test -pl wikantik-main -Dtest='NavDemoteSectionRerankerTest,BundleServiceWiringTest'` — FAIL.
- [ ] **Step 4: Implement.** Patterns as `static final Pattern` constants (ruling 2).
- [ ] **Step 5: Run** `mvn test -pl wikantik-main -Dtest='NavDemoteSectionRerankerTest,BundleServiceWiringTest,BundleFlagOffGoldenTest,SectionRerankChainTest,ConfigSurfaceDriftTest'`; `bin/config-reference.sh --write`; `mvn test -pl wikantik-main -Dtest=ConfigReferenceRegressionTest`; `mvn pmd:check -Pcomplexity-gate -pl wikantik-main` — PASS.
- [ ] **Step 6: Notes.** Append `## R11 nav-demote measurement gate (2026-12-15)` to `baseline-notes.md`: control `wikantik.bundle.rerank.chain =` (blank), treatment `= nav-demote`; recipe per this plan; table columns `recall@12 | recall@6 | meanSectionTokens | tokensPerGoldHit | verdict`. **Ship criterion:** recall@12 ≥ control (demote never drops, so a fall means a navigational section was gold — inspect before shipping), recall@6 ≥ control, tokensPerGoldHit ≤ control.
- [ ] **Step 7 (controller):** gate green → commit `feat(bundle): nav-demote rerank stage, off unless named in the chain (R11)`.

### Task 2: R12 — `page-cap` stage

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/knowledge/bundle/PageCapSectionReranker.java`
- Modify: `BundleRerankers.java`, `ini/wikantik.properties`, `eval/bundle-corpus/baseline-notes.md`
- Test: `PageCapSectionRerankerTest.java` (new), `BundleServiceWiringTest.java`

**Interfaces:**
- Produces: `PageCapSectionReranker( int max )` (a value `< 1` becomes 3); `rerank` per ruling 3, same instance when nothing overflows.
- Produces: `static int pageCapMax( Properties props )` in `BundleRerankers`, key `wikantik.bundle.rerank.page_cap.max` (Type: int, default `3`, read only when `page-cap` is in the chain); stage name `page-cap`. The chain comment recommends `nav-demote,page-cap` order.

- [ ] **Step 1: Failing tests.**
  - `fourthSectionMovesBehindTheNextPage` (RF 4): `[A1, A2, A3, A4, B1]` → `[A1, A2, A3, B1, A4]`.
  - `overflowKeepsOriginalOrder`: `[A1, A2, A3, A4, A5, B1, A6]` → `[A1, A2, A3, B1, A4, A5, A6]`.
  - `onePageKeepsItsOrder` (RF 4): ten sections of `A` → `assertSame`.
  - `fewerSectionsPerPageThanTheCapIsUnchanged`: `[A1, B1, A2, C1]` → `assertSame`.
  - `nonPositiveMaxFallsBackToThree`.
  - `neverDrops`: `Fuzz.cases( 200 )` random lists — same multiset, each page's internal order preserved.
  - `BundleServiceWiringTest.rerankChainPageCap_readsMax` (`page_cap.max = 2` → a list of three `A` then `B` becomes `A, A, B, A`) and `pageCapMax_defaultsToThree`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest='PageCapSectionRerankerTest,BundleServiceWiringTest'` — FAIL.
- [ ] **Step 3: Implement**; declare the key first.
- [ ] **Step 4: Run** the two classes plus `BundleFlagOffGoldenTest`, `ConfigSurfaceDriftTest`; `bin/config-reference.sh --write`; `ConfigReferenceRegressionTest`; `mvn pmd:check -Pcomplexity-gate -pl wikantik-main` — PASS.
- [ ] **Step 5: Notes.** `## R12 page-cap measurement gate (2026-12-15)`: control = the chain as currently shipped (blank, or `nav-demote` if R11 shipped), treatment = control + `page-cap` (`max` 3; also record `max` 2). Same table plus `mean distinct pages @6`. **Ship criterion:** recall@12 ≥ control and recall@6 ≥ control, with mean distinct pages @6 up.
- [ ] **Step 6 (controller):** gate → commit `feat(bundle): page-cap rerank stage (R12)`.

### Task 3: R13 — whole-section expansion

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/knowledge/bundle/SectionTextMerger.java`, `SectionExpansion.java`, `BundleOutputShaping.java`
- Modify: `SectionCandidates.java`, `SectionCandidateSource.java`, `HybridChunkSectionSource.java`, `DenseChunkSectionSource.java`, `DefaultBundleAssemblyService.java`, `BundleServiceWiring.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/knowledge/chunking/ContentChunkRepository.java`
- Modify: `ini/wikantik.properties`, `eval/bundle-corpus/baseline-notes.md`
- Test: `SectionTextMergerTest`, `SectionExpansionTest` (new); `ContentChunkRepositoryTest`; `HybridChunkSectionSourceTest`; `DenseChunkSectionSourceTest`; `DefaultBundleAssemblyServiceTest`; `BundleServiceWiringTest`

**Interfaces:**
- Produces: `ContentChunkRepository.findBySection( String pageName, List< String > headingPath ) : List< MentionableChunk >` — `WHERE page_name = ? AND heading_path = ?` (a `text[]` bound with `createArrayOf( "text", … )`), `ORDER BY chunk_index`; bypasses the id cache; on `SQLException` logs WARN and throws, like `fetchByIdsFromDb`.
- Produces: `SectionCandidates` gains a fourth component `Map< SectionKey, List< Integer > > pooledChunkIndexes` (anchor chunk first, then the other pooled chunk indexes of that section in fused/score order); the existing three-argument constructor and both `of(…)` factories delegate with `Map.of()`; new `static SectionCandidates of( sections, topSimilarity, denseCosineScale, pooled )`; `List< Integer > pooled( SectionKey key )` (empty when absent).
- Produces: `SectionCandidateSource.sectionChunks( String slug, List< String > headingPath )` default `List.of()`; `HybridChunkSectionSource` and `DenseChunkSectionSource` override it with `chunkRepo.findBySection` and fill `pooledChunkIndexes` (Hybrid: anchor = first-fused chunk; Dense: anchor = best-scoring chunk, the one whose text the section carries). `groupToSections` keeps its signature; pooling is a separate static helper so existing tests stay valid.
- Produces: `final class SectionTextMerger { static String join( List< String > chunkTexts ) }` (ruling 5).
- Produces: `record SectionExpansion( boolean enabled, int maxTokens )`, `static SectionExpansion disabled()`, `String expand( CandidateSection cs, List< Integer > pooled, List< MentionableChunk > stored )`: disabled or `stored` empty → `cs.text()`; anchor (`pooled.get( 0 )`) missing from `stored` or its stored text ≠ `cs.text()` → `cs.text()`; whole = `join( all stored texts )`, returned when `TokenEstimator.estimate( whole ) <= maxTokens`; else the longest run of consecutive `chunk_index` values around the anchor that are all in `pooled` → `join` of the run when it has ≥ 2 chunks, else `cs.text()`.
- Produces: `record BundleOutputShaping( KneeCutoff knee, SectionExpansion expansion )` with `static BundleOutputShaping of( KneeCutoff knee )`; new 7-argument `DefaultBundleAssemblyService( RetrievalRouting, SectionReranker, CitationResolvers, int, BundleCoverageCalculator, BundleOutputShaping, Supplier< LiveValues > )`; the existing 7-argument constructor with `KneeCutoff` delegates with `BundleOutputShaping.of( knee )`. Within `citeAndDedup` the raw text for each kept section among the first `MAX_SECTIONS` is `rawText( cs, cand, src )` (a helper): expansion when enabled, else `cs.text()`. The hash is `sha256( raw )`, the served text `lv.expandBody( raw )` — the existing order.
- Produces: `BundleServiceWiring.expansionFrom( Properties )` reading `wikantik.bundle.expand.enabled` (boolean, default `false`) and `wikantik.bundle.expand.max_tokens` (int, default `400`); `build` passes `new BundleOutputShaping( knee, expansionFrom( props ) )`. No `build` overload gains a parameter.

- [ ] **Step 1: Failing tests.**
  - `SectionTextMergerTest`: `singleChunkUnchanged`; `noOverlapJoinsWithBlankLine`; `overlapPrefixIsRemoved` (`c2 = tail(c1) + "\n\n" + body2` → `c1 + "\n\n" + body2`); `textWithoutBlankLineIsNotTreatedAsOverlap` (RF 5: `c2` starts with `c1`'s last sentence but no `"\n\n"` follows it → both kept whole); `threeChunksChainedOverlap`.
  - `SectionExpansionTest`: `disabledReturnsCandidateText`; `smallSectionBecomesWhole` (three chunks, 1,400 chars total); `budgetIsInclusive` (RF 5: merged text of exactly 1,600 chars with `maxTokens = 400` → whole; 1,601 → not; `TokenEstimator` is `ceil(chars / 4)`); `largeSectionMergesOnlyAdjacentPooledChunks` (chunks 0–5, 3,600 chars, anchor 2, pooled `[2, 3, 5]` → join of 2 and 3); `anchorWithoutPooledNeighbourKeepsCandidateText`; `staleAnchorKeepsCandidateText` (RF 6: anchor index absent, or stored text differs); `noStoredChunksKeepsCandidateText` (RF 6).
  - `ContentChunkRepositoryTest` (`@RequiresPostgres`, `PostgresTestDb.truncate` in `@BeforeEach`): `findBySectionReturnsOnlyThatPathInChunkOrder` (page with paths `[T, A]` at indexes 0, 2, 3 and `[T, B]` at 1 → `[T, A]` gives 0, 2, 3); `findBySectionOfAnotherPageIsEmpty`.
  - `HybridChunkSectionSourceTest.pooledIndexesListTheAnchorFirst`; `DenseChunkSectionSourceTest.pooledIndexesListTheBestChunkFirst`.
  - `DefaultBundleAssemblyServiceTest.expandedSectionIsServedAndHashedAsStoredText` (RF 7): expansion on, stored chunks with a live-value token → served text is the expanded whole section with the value substituted, `citation.spanSha256 == sha256( raw whole section )`, `citation.span` the served text.
  - `DefaultBundleAssemblyServiceTest.expansionStopsAfterTwelveSections`: 20 kept sections → `sectionChunks` called 12 times.
  - `BundleServiceWiringTest.expansionDefaultsOffAndReadsMaxTokens`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest='SectionTextMergerTest,SectionExpansionTest,ContentChunkRepositoryTest,HybridChunkSectionSourceTest,DenseChunkSectionSourceTest,DefaultBundleAssemblyServiceTest,BundleServiceWiringTest'` — FAIL.
- [ ] **Step 3: Implement**; declare the two keys first.
- [ ] **Step 4: Run** the same classes plus `BundleFlagOffGoldenTest`, `HybridChunkSectionSourceCandidatesTest`, `KneeCutoffTest`, `BundleLiveValuesTest`, `BundleHarnessGateTest`, `ConfigSurfaceDriftTest`; `bin/config-reference.sh --write`; `ConfigReferenceRegressionTest`; `mvn pmd:check -Pcomplexity-gate -pl wikantik-main` — PASS.
- [ ] **Step 5: Notes.** `## R13 whole-section expansion measurement gate (2026-12-15)`: control `wikantik.bundle.expand.enabled = false`, treatment `true` with `max_tokens` 400 (also 300 and 600). Table adds `p95 assemble latency`. **Ship criterion (spec):** tokensPerGoldHit does not rise; recall@12 ≥ control. Note that turning it on changes `text` and `spanSha256` on `GET /api/bundle` and `cite: "full"`, so the flip needs its own SA entry.
- [ ] **Step 6 (controller):** gate → commit `feat(bundle): whole-section expansion behind wikantik.bundle.expand.enabled (R13)`.

### Task 4: R14 — short-query fusion

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/knowledge/bundle/ShortQueryFusion.java`
- Modify: `HybridChunkSectionSource.java`, `wikantik-main/src/main/java/com/wikantik/search/subsystem/SearchWiringHelper.java` (`buildBundleSourceMap`), `ini/wikantik.properties`
- Modify: `wikantik-api/src/main/java/com/wikantik/api/eval/BundleCategory.java`, `wikantik-main/src/main/java/com/wikantik/knowledge/eval/BundleEvalRunner.java` (figures line), `wikantik-main/pom.xml` (cache input for `queries-identifiers.csv`), `eval/bundle-corpus/baseline-notes.md`
- Test: `ShortQueryFusionTest` (new), `HybridChunkSectionSourceCandidatesTest`, `SearchWiringHelperTest`, `BundleCorpusLoaderTest`, `BundleEvalRunnerTest`, `wikantik-api` `BundleRecordsTest`

**Interfaces:**
- Produces: `record ShortQueryFusion( boolean enabled, int maxTerms, HybridFuser fuser )`, `static ShortQueryFusion disabled()`, `static int termCount( String query )` (ruling 6), `HybridFuser pick( String query, HybridFuser normal )` — `normal` (same instance) unless enabled and `1 <= termCount <= maxTerms`.
- Produces: `public HybridChunkSectionSource( QueryEmbedder, ChunkVectorIndex, LuceneBm25ChunkIndex, ContentChunkRepository, HybridFuser, int topK, ShortQueryFusion shortQuery )` (HYBRID only, `lexicalOnly = false`); both existing constructors delegate with `ShortQueryFusion.disabled()`; `candidates` fuses with `shortQuery.pick( query, fuser )`. `debugRankings` is unchanged.
- Produces: package-private `static ShortQueryFusion shortQueryFusionFrom( Properties props, int rrfK, int truncate )` in `SearchWiringHelper`; keys `wikantik.bundle.bm25.short_query.enabled` (boolean, `false`), `.bm25_weight` (double, `1.0`), `.dense_weight` (double, `1.0`), `.max_terms` (int, `3`). The HYBRID source gets it; LEXICAL does not.
- Produces: `BundleCategory.IDENTIFIER` — `isBaseline()` false, `hasGold()` true. The `bundle-eval figures:` line gains `recallByCategory={SIMILARITY=…, EXTERNAL=…, IDENTIFIER=…}` (categories present in the run, enum order, 3 decimals).

- [ ] **Step 1: Failing tests.**
  - `ShortQueryFusionTest.termCount` (RF 8): `"WIP limit"` → 2; `"wikantik.cors.allowedorigins"` → 1; `"  "` → 0; `"- / ?"` → 0; `"how do I set WIP limits"` → 6; `"C++ vs. Go"` → 3.
  - `disabledAlwaysPicksNormal` (`assertSame`); `oneToThreeTermsPickTheShortFuser`; `fourTermsPickNormal`; `zeroTermsPickNormal`.
  - `HybridChunkSectionSourceCandidatesTest.shortQueryUsesTheShortQueryWeights`: fixtures where `fuser(0.5/1.5)` and `fuser(1.0/1.0)` order two sections differently; a two-term query on an enabled source returns the 1.0/1.0 order, a five-term query the 0.5/1.5 order.
  - `HybridChunkSectionSourceCandidatesTest.shortQueryDisabled_isIdentical` (RF 1): the 6-argument and the 7-argument-with-`disabled()` sources return equal `SectionCandidates` for the same fixtures.
  - `SearchWiringHelperTest.shortQueryFusionDefaultsOff` and `shortQueryFusionReadsItsWeights`.
  - `BundleCorpusLoaderTest.identifierRowsLoad` and `shippedIdentifierCorpusLoads` (count the distinct ids in the file and pin them); `BundleRecordsTest`: `IDENTIFIER` is not baseline and has gold.
  - `BundleEvalRunnerTest.figuresLineCarriesRecallByCategory` (capture the INFO line with the log4j test appender the class's other tests use, or assert on the report-to-string helper if one exists).
- [ ] **Step 2: Run** `mvn test -pl wikantik-api -Dtest=BundleRecordsTest`, then `mvn install -pl wikantik-api -DskipTests -q`, then `mvn test -pl wikantik-main -Dtest='ShortQueryFusionTest,HybridChunkSectionSourceCandidatesTest,SearchWiringHelperTest,BundleCorpusLoaderTest,BundleEvalRunnerTest'` — FAIL.
- [ ] **Step 3: Implement**; declare the four keys first; add `eval/bundle-corpus/queries-identifiers.csv` as the next `maven.build.cache.input.N` in `wikantik-main/pom.xml`. Before relying on the identifier corpus, check that `BundleCorpusLoader` accepts its rows (header, quoting, `>` separators) and that its gold paths are prefixes of real chunk paths (`python3 bin/eval/verify-golds.py eval/bundle-corpus/queries-identifiers.csv` against a local deployment); report rows that do not resolve rather than editing gold.
- [ ] **Step 4: Run** the classes plus `BundleFlagOffGoldenTest`, `HybridChunkSectionSourceTest`, `Bm25EnabledResolutionTest`, `BundleSourcesWithoutEmbedderTest`, `ConfigSurfaceDriftTest`; `bin/config-reference.sh --write`; `ConfigReferenceRegressionTest`; `mvn pmd:check -Pcomplexity-gate -pl wikantik-api,wikantik-main` — PASS.
- [ ] **Step 5: Notes.** `## R14 short-query fusion measurement gate (2026-12-15)`: add the identifier corpus to `extra_corpora`; control `short_query.enabled = false`, treatment `true` at 1.0/1.0 (also 1.0/1.5). Columns `recall@12 SIMILARITY | recall@12 IDENTIFIER | recall@6 overall | verdict`. **Ship criterion (spec):** IDENTIFIER recall improves and SIMILARITY recall@12 does not regress. Evidence today is one query ("WIP limit"): treat as an experiment.
- [ ] **Step 6 (controller):** gate → commit `feat(bundle): short-query fusion weights behind a flag; IDENTIFIER eval category (R14)`.

### Task 5: R15 — cluster pre-filter (last)

**Files:**
- Modify: `wikantik-api/src/main/java/com/wikantik/api/bundle/BundleOptions.java`
- Modify: `SectionCandidateSource.java`, `HybridChunkSectionSource.java`, `DenseChunkSectionSource.java`, `DefaultBundleAssemblyService.java`
- Modify: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/{AssembleBundleTool,AssembleBundleWire,ClusterLookup,KnowledgeToolDeps,KnowledgeMcpInitializer}.java`
- Modify: `ini/wikantik.properties`, `docs/admin/RagContextBundle.md` (the `clusters` paragraph: both behaviours), `eval/bundle-corpus/baseline-notes.md`
- Test: `BundleOptionsTest` (wikantik-api; create if absent), `HybridChunkSectionSourceCandidatesTest`, `DenseChunkSectionSourceTest`, `DefaultBundleAssemblyServiceTest`, `AssembleBundleToolTest`, `AssembleBundleWireTest`, `KnowledgeMcpInitializerTest`

**Interfaces:**
- Produces: `record BundleOptions( RetrievalMode mode, Integer maxSections, java.util.function.Predicate< String > pageFilter )` — `pageFilter` tests a slug, null = no filter; `BundleOptions( mode, maxSections )` delegates with `null`; `defaults()` unchanged in meaning. Javadoc: the interface's default `assemble( query, options )` ignores `pageFilter`.
- Produces: `SectionCandidateSource.candidates( String query, Predicate< String > pageFilter )` default: `null` → `candidates( query )`; else that result with sections filtered by slug (top similarity, scale and the pooled map carried over, pooled entries of dropped sections removed). `HybridChunkSectionSource` and `DenseChunkSectionSource` override it: filter the dense and BM25 `ScoredChunk` lists by `pageName` **before** top-similarity, ranking and fusion truncation; `candidates( query )` becomes `candidates( query, null )` with identical output.
- Produces: `DefaultBundleAssemblyService.assemble( query, options )` passes a non-null `options.pageFilter()` to `src.candidates( query, filter )`; a null filter calls `src.candidates( query )` exactly as today.
- Produces: `ClusterLookup.scopePredicate( List< String > clusters ) : Predicate< String >` — one sitemap read, then `slug -> inAny( memberships.get( slug ), clusters )` (`ClusterPath.isSelfOrDescendant`).
- Produces: key `wikantik.bundle.cluster_prefilter.enabled` (boolean, `false`), read in `KnowledgeMcpInitializer` with `TextUtil.getBooleanProperty`, carried by `KnowledgeToolDeps.Builder.clusterPrefilter( boolean )`; `AssembleBundleTool( service, queryLog, viewGate, structuralIndex, boolean clusterPrefilter )` (the 4-argument constructor delegates with `false`). With the flag on and `clusters` given: `service.assemble( query, new BundleOptions( mode, maxSections, predicate ) )` (no pool arithmetic), then view gate, then the predicate again as a guard (ruling 8), and the wire gets no dropped count.
- Produces: `AssembleBundleWire.grouped( …, Integer outOfScopeDropped )` — `null` omits the key, so `scope` is `{clusters}`.

- [ ] **Step 1: Failing tests.**
  - `BundleOptionsTest.twoArgumentConstructorHasNoPageFilter`; `defaultsHaveNoPageFilter`.
  - `HybridChunkSectionSourceCandidatesTest.pageFilterAppliesBeforeFusionTruncation` (RF 9): 30 dense and 30 BM25 chunks, in-scope pages only at ranks 21–30 (beyond `truncate = 20`) → with the filter, sections of in-scope pages come back; without it, none do.
  - `HybridChunkSectionSourceCandidatesTest.pageFilterTopSimilarityIsInScope` (RF 9): best overall cosine 0.80 out of scope, best in scope 0.62 → `topSimilarity == 0.62`.
  - `HybridChunkSectionSourceCandidatesTest.nullPageFilter_isIdentical` (RF 1): `candidates( q, null ).equals( candidates( q ) )` on the existing fixtures.
  - `DenseChunkSectionSourceTest.pageFilterDropsOutOfScopeChunksBeforeGrouping`.
  - `DefaultBundleAssemblyServiceTest.pageFilterReachesTheSource` and `defaultSourceFilterPostFiltersBySlug` (a lambda source with no override).
  - `AssembleBundleToolTest.prefilterOn_passesAClusterPredicateAndNoPool`: verify `assemble( q, options )` with `options.maxSections()` equal to the caller's (null when absent) and a predicate accepting a sub-cluster member, rejecting an out-of-cluster page.
  - `AssembleBundleToolTest.prefilterOn_predicateUsesClusterPathNotPrefix` (RF 10): clusters `["agile"]` — predicate rejects a page in `agile-extra`, accepts one in `agile/scrum`.
  - `AssembleBundleToolTest.prefilterOn_serviceIgnoringThePredicateStillStaysInScope` (RF 10): a stub returning out-of-scope sections → none in `pages` or `nearest`.
  - `AssembleBundleToolTest.prefilterOn_scopeHasNoOutOfScopeDropped`: `scope` keys exactly `{clusters}`.
  - `AssembleBundleToolTest.prefilterOff_keepsTodaysPoolAndCount`: the existing cluster tests pass untouched (name them in the report) plus one asserting `outOfScopeDropped` is still present.
  - `AssembleBundleWireTest.nullDroppedCountOmitsTheKey`; `KnowledgeMcpInitializerTest.clusterPrefilterDefaultsOff`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-api -Dtest=BundleOptionsTest`; `mvn install -pl wikantik-api -DskipTests -q`; `mvn test -pl wikantik-main -Dtest='HybridChunkSectionSourceCandidatesTest,DenseChunkSectionSourceTest,DefaultBundleAssemblyServiceTest'`; then `mvn install -pl wikantik-main -DskipTests -q` and `mvn test -pl wikantik-knowledge -Dtest='AssembleBundleToolTest,AssembleBundleWireTest,KnowledgeMcpInitializerTest'` — FAIL.
- [ ] **Step 3: Implement**; declare the key first. The flag branch lives in `assemble( req )` and a `scope( … )` helper, not in `doExecute`.
- [ ] **Step 4: Run** `mvn test -pl wikantik-api`, the `wikantik-main` classes plus `BundleFlagOffGoldenTest`, `ConfigSurfaceDriftTest`, then `mvn test -pl wikantik-knowledge`; `bin/config-reference.sh --write`; `ConfigReferenceRegressionTest`; `mvn pmd:check -Pcomplexity-gate -pl wikantik-api,wikantik-main,wikantik-knowledge` — PASS. Grep the REST `BundleResource` and the briefing (`DefaultBriefingAssemblyService`) for `new BundleOptions(` and confirm they compile unchanged and pass no filter.
- [ ] **Step 5: Notes.** `## R15 cluster pre-filter measurement gate (2026-12-15)`. The harness has no scoped questions, so: (a) the unscoped harness with the flag on must match control exactly (sanity: the flag only acts on scoped calls); (b) a scoped probe — for each EXTERNAL question whose gold pages share a cluster (read with `get_page_by_id`), call `assemble_bundle` with `clusters: [that cluster], maxSections: 12, includeWeak: true` on `/knowledge-mcp` (raw-call recipe: `docs/agents/raw-mcp-calls.md`), flag off then on; columns `query | cluster | sections off/on | gold hits @6 off/on | gold hits @12 off/on`. **Ship criterion:** on every probe, sections returned and gold hits @12 with the flag on ≥ off, and @6 not lower in total. Flipping the default is a caller-visible change (`scope.outOfScopeDropped` disappears): it needs its own SA entry, and the follow-up then deletes the legacy post-filter, `POOL_FACTOR` and `MIN_POOL`.
- [ ] **Step 6 (controller):** gate (`bin/run-tests.sh --parallel 4`) → commit `feat(knowledge): cluster pre-filter inside retrieval, behind wikantik.bundle.cluster_prefilter.enabled (R15)`.

### Task 6 (controller): SA entry, wiki, report

- [ ] **Step 1: SA entry** in `SimpleAgilityDecisionLog` (next free number, after phase 2's; supersedes nothing). It must state:
  - **Decision:** the bundle service gains five options, all off by default and shipped dark: `nav-demote` and `page-cap` rerank stages (`wikantik.bundle.rerank.chain`, `wikantik.bundle.rerank.page_cap.max`), whole-section expansion (`wikantik.bundle.expand.enabled`, `.max_tokens`), short-query fusion (`wikantik.bundle.bm25.short_query.*`), and the cluster pre-filter (`wikantik.bundle.cluster_prefilter.enabled`). With every flag off, `assemble_bundle`, `GET /api/bundle` and `/api/briefing` are byte-identical to the phase-2 contract.
  - **Why:** spec §6; each ships only on a recorded harness run meeting its criterion in `eval/bundle-corpus/baseline-notes.md`.
  - **Consequences:** turning on expansion changes section `text` (whole sections) and `spanSha256` (hash of the expanded stored span) on `GET /api/bundle` and on `assemble_bundle` with `cite: "full"`; turning on the pre-filter removes `scope.outOfScopeDropped` from `assemble_bundle` (deprecated by the phase-2 entry). Each of those two flips gets its own SA entry when it happens; the ranking stages change order only.
- [ ] **Step 2: Wiki:** `HybridRetrieval` (the bundle tuning section lists the five flags, defaults off, and points at `baseline-notes.md`); `McpIntegration` links the SA entry. Generated `WikantikConfigurationReference` was regenerated by the tasks; push it if the release process does not.
- [ ] **Step 3:** `requesting-code-review` over the five commits; address findings in follow-up commits.
- [ ] **Step 4:** File one field report (`file_agent_report`, SA-22).

## Task dependencies

```
1 (golden + R11) ──► 2 (R12) ──► 3 (R13) ──► 4 (R14) ──► 5 (R15) ──► 6
```

Sequential, one implementer subagent per task, one commit per task. Task 1 must run first because it creates the golden every later task re-runs; task 5 depends on task 3 (the pooled map its default filter carries) and on phase 2's MCP classes.
