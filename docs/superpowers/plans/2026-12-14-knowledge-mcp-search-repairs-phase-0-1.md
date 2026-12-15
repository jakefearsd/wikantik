# Knowledge MCP Search Repairs, Phases 0 and 1 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make every coverage label and score on `/knowledge-mcp` true for what was returned, make absent topics visible to the gap loop, and give the bundle eval harness the categories and token metrics that phase 2 and 3 will be judged by.

**Architecture:** Phase 0 extends the bundle eval (`com.wikantik.knowledge.eval`) with three report-only categories and three metrics; nothing persisted changes. Phase 1 fixes six signals in place: coverage maths in `BundleCoverageCalculator`/`BundleCoverage`, section scoring in `HybridChunkSectionSource`, the `retrieve_context` MCP projection, the briefing budget, and one threshold value. No response shape changes on `assemble_bundle`; `retrieve_context` loses `totalMatched` and gains `coverage`.

**Tech Stack:** Java 25, JUnit 5, Maven; `PostgresTestDb` only where an existing test already uses it.

**Spec:** `docs/superpowers/specs/2026-12-14-knowledge-mcp-search-repairs-design.md` (sections 3, 4, 8).

## Global Constraints

- No schema change and no migration. `BundleEvalRun` and its table keep their columns.
- No ranking change: for hybrid and dense modes the returned sections and their order must be byte-identical before and after this plan. Only `score`, `topSimilarity` and `confidence` values may differ.
- `GET /api/bundle` and `/api/search` keep their shapes (decision D4).
- Every new or changed `wikantik.*` key is declared in `wikantik-main/src/main/resources/ini/wikantik.properties` first, then `bin/config-reference.sh --write`.
- Strong threshold stays 0.55. The three-section floor stays for bundles thinned by the ACL gate or a cluster scope.
- TDD: each task's test is written and seen failing before the code. No empty catch blocks.
- Work on `main`. Do not commit until `bin/run-tests.sh --parallel 4` is green (task 9); stage files by name.
- Do not call the production MCP from tests or scripts in this plan, except the single calibration run in task 8.

## Review Focus

1. **A bundle with zero sections after the ACL gate, requested with `maxSections=1`** — must be `weak` (or `unknown` when the dense signal is absent), never `strong`. Test in task 3.
2. **Lexical mode when the embedder is down** — must still return BM25 sections with `unknown`, not throw and not `weak`. Test in task 4.
3. **Dense index down for `retrieve_context`** — every page then has zero contributing chunks; they must NOT be dropped (the drop applies only when the dense pass produced chunks), and `coverage` is `unknown`. Test in task 6.
4. **Briefing budget smaller than the header alone (e.g. `budget=50`)** — returns the header and a warning, never an empty string and never an exception. Test in task 7.
5. **A corpus CSV line with a quoted field containing a comma and an escaped quote (`""`)** — parses to one field; an unbalanced quote fails the load naming the line number. Test in task 1.

---

### Task 1: Eval corpus — new categories, quoted CSV fields, seed rows

**Files:**
- Modify: `wikantik-api/src/main/java/com/wikantik/api/eval/BundleCategory.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/knowledge/eval/BundleCorpusLoader.java`
- Create: `eval/bundle-corpus/queries-external.csv`, `eval/bundle-corpus/queries-absent.csv`
- Read: `eval/bundle-corpus/external-2026-12-14-seed.json` (already in the tree: 16 queries / 32 gold sections, 10 absent probes)
- Test: `wikantik-main/src/test/java/com/wikantik/knowledge/eval/BundleCorpusLoaderTest.java`

**Interfaces:**
- Produces: `BundleCategory.EXTERNAL`, `BundleCategory.ABSENT`, `BundleCategory.PARAPHRASE`; `BundleCategory.isBaseline()` — true only for `SIMILARITY`, `RELATIONAL`, `BOUNDARY`; `BundleCategory.hasGold()` — false only for `ABSENT`.
- Produces: the loader accepts RFC-4180 quoted fields and, for an `ABSENT` row, empty `gold_canonical_id` and `gold_heading_path` (the question gets an empty gold list).

- [ ] **Step 1: Write the failing tests** in `BundleCorpusLoaderTest`:

```java
@Test void quotedFieldKeepsItsComma() {
    final var qs = load( "q1,\"a, b\",SIMILARITY,01ID,\"Scrum: Control, Cadence>Sprint Goal\",n" );
    assertEquals( "a, b", qs.get( 0 ).query() );
    assertEquals( List.of( "Scrum: Control, Cadence", "Sprint Goal" ), qs.get( 0 ).gold().get( 0 ).headingPath() );
}
@Test void doubledQuoteIsOneQuote() { /* "say ""hi""" -> say "hi" */ }
@Test void unbalancedQuoteFailsNamingTheLine() { /* message contains "line 1" */ }
@Test void absentRowHasNoGold() {
    final var qs = load( "a01,fractional indexing,ABSENT,,,probe" );
    assertEquals( BundleCategory.ABSENT, qs.get( 0 ).category() );
    assertTrue( qs.get( 0 ).gold().isEmpty() );
}
@Test void goldlessRowOutsideAbsentIsRefused() { /* SIMILARITY with empty gold id -> IllegalArgumentException */ }
@Test void baselineAndGoldFlags() {
    assertTrue( BundleCategory.SIMILARITY.isBaseline() );  assertFalse( BundleCategory.EXTERNAL.isBaseline() );
    assertFalse( BundleCategory.ABSENT.hasGold() );        assertTrue( BundleCategory.PARAPHRASE.hasGold() );
}
```

Use whatever accessor names the existing question record has; `load(String)` is a test helper wrapping the loader's existing reader entry point.

- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest=BundleCorpusLoaderTest` — expect compile failure on the new enum members.
- [ ] **Step 3: Implement.** Replace `line.split( ",", -1 )` with a small quoted-field splitter private to the loader. Add the enum members and the two predicates.
- [ ] **Step 4: Generate the two CSV files** from the seed JSON with a throwaway script (not committed). `queries-external.csv`: one row per gold section, id `x-<qid>`, category `EXTERNAL`, heading path = the seed `headingPath` elements joined with `>`, quoted when it contains a comma, notes `eval-2026-12-14`. `queries-absent.csv`: ten rows, category `ABSENT`. Both start with the same header comment block as `queries.csv`, amended to name the new categories and the quoting rule. Before writing a row, check how `BundleMetricsCalculator` compares heading paths (prefix match from element 0) against a real bundle section's path and emit the form that matches; state which form you used in the file header.
- [ ] **Step 5: Add a test** `shippedExternalAndAbsentCorporaLoad` asserting 16 distinct EXTERNAL questions, 32 gold rows and 10 ABSENT questions. Declare the two files as `maven.build.cache.input.N` in `wikantik-main/pom.xml` beside the existing corpus entry.
- [ ] **Step 6: Run the test class** — expect PASS.

### Task 2: Eval report — baseline-only overall, recall@6, tokens, top similarity

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/knowledge/eval/BundleEvalReport.java`, `BundleMetricsCalculator.java`, `BundleEvalRunner.java`, `BundleEvalWiring.java`
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties` (new key)
- Test: `BundleMetricsCalculatorTest.java`, `BundleEvalRunnerTest.java`

**Interfaces:**
- Consumes: `BundleCategory.isBaseline()`, `hasGold()` (task 1).
- Produces: `BundleEvalReport` gains `double overallRecallAt6`, `double meanSectionTokens`, `double tokensPerGoldHit`, `double absentWeakRate`, `List< QuerySimilarity > similarities` where `record QuerySimilarity( String queryId, BundleCategory category, double topSimilarity, String confidence )`.
- Produces: `BundleEvalReport.suggestedPartialThreshold( double maxFalseWeak )` — the largest threshold `t` such that at most `maxFalseWeak` of gold-bearing queries have `topSimilarity < t`; `OptionalDouble.empty()` when there are no gold-bearing queries.
- Produces: config key `wikantik.bundle.eval.extra_corpora` (Type: list, default `eval/bundle-corpus/queries-external.csv,eval/bundle-corpus/queries-absent.csv`), loaded after `wikantik.bundle.eval.corpus`.

- [ ] **Step 1: Write failing tests.**
  - `overallRecallIgnoresNonBaselineCategories`: a report over one SIMILARITY hit and one EXTERNAL miss has `overallRecall == 1.0` and `recallByCategory.get( EXTERNAL ) == 0.0`.
  - `absentQuestionsScoreNoRecallButCountWeakRate`: two ABSENT questions with confidences `weak` and `partial` give `absentWeakRate == 0.5` and no ABSENT key in `recallByCategory`. `unknown` counts as weak.
  - `recallAt6CountsOnlyTheFirstSixSections`: gold at rank 7 → `overallRecall == 1.0`, `overallRecallAt6 == 0.0`.
  - `tokenMetrics`: two sections of 400 and 800 characters, one gold hit → `meanSectionTokens == 300.0`, `tokensPerGoldHit == 300.0` (`TokenEstimator.estimate`, chars/4, summed per bundle, averaged over bundles; per-hit = total tokens / total hits, `0.0` when no hits).
  - `suggestedThresholdIsTheFalseWeakQuantile`: gold-bearing similarities `0.40, 0.50, 0.60 × 18` with `maxFalseWeak = 0.05` → `0.50`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest='BundleMetricsCalculatorTest,BundleEvalRunnerTest'` — expect FAIL.
- [ ] **Step 3: Implement.** `BundleEvalRun.from` and the regression check keep reading `overallRecall` and the three baseline categories, so persisted runs and `thresholds.properties` are unaffected. The runner logs one INFO line with the new figures.
- [ ] **Step 4: Run** the two classes plus `BundleEvalRunTest`, `BundleEvalRegressionCheckTest`, `BundleEvalWiringTest`, `ConfigSurfaceDriftTest` — expect PASS. Run `bin/config-reference.sh --write`.

### Task 3: R1 — caller-limited bundles keep `strong`

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/knowledge/bundle/BundleCoverageCalculator.java`, `DefaultBundleAssemblyService.java`
- Modify: `wikantik-api/src/main/java/com/wikantik/api/bundle/BundleCoverage.java`
- Modify: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/AssembleBundleTool.java`
- Test: `BundleCoverageCalculatorTest`, `BundleCoverageTest`, `AssembleBundleToolTest`

**Interfaces:**
- Produces: `BundleCoverage compute( double topSimilarity, List< BundleSection > sections, int requestedMax )` — strong when `top >= strong && ( n >= 3 || ( n > 0 && n == requestedMax ) )`. The two-argument `compute` stays and delegates with `Integer.MAX_VALUE`.
- Produces: `static BundleCoverage recount( BundleCoverage original, List< BundleSection > gated, int requestedMax )` with the same exemption; the two-argument `recount` delegates with `Integer.MAX_VALUE`.

- [ ] **Step 1: Failing tests.**

```java
@Test void oneRequestedSectionAtHighSimilarityIsStrong() {
    assertEquals( "strong", calc.compute( 0.77, sections( 1 ), 1 ).confidence() );
}
@Test void twoSectionsWhenTwelveWereRequestedStaysPartial() {
    assertEquals( "partial", calc.compute( 0.77, sections( 2 ), 12 ).confidence() );
}
@Test void zeroSectionsIsWeakEvenWhenOneWasRequested() {          // Review Focus 1
    assertEquals( "weak", calc.compute( 0.77, sections( 0 ), 1 ).confidence() );
}
```

Mirror the three in `BundleCoverageTest` for `recount`. In `AssembleBundleToolTest`: `maxSections=1` over a strong service bundle answers `confidence: strong`; a cluster-scoped call that keeps 2 of a wanted 12 answers `partial`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-api -Dtest=BundleCoverageTest` and `mvn test -pl wikantik-main -Dtest=BundleCoverageCalculatorTest` — expect FAIL.
- [ ] **Step 3: Implement.** `DefaultBundleAssemblyService.assemble(query, mode, effectiveMax)` passes `effectiveMax` only when it came from `BundleOptions.maxSections()`; the configured default passes `Integer.MAX_VALUE`. `AssembleBundleTool` passes `maxSections` to `recount` when the caller set it and no cluster scope is active; the cluster path is unchanged.
- [ ] **Step 4: Run** the three test classes — expect PASS.

### Task 4: R2 + R3 — coverage and score describe the returned sections

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/knowledge/bundle/HybridChunkSectionSource.java`, `DefaultBundleAssemblyService.java`
- Modify: `wikantik-main/src/main/java/com/wikantik/search/subsystem/SearchWiringHelper.java:510-517`
- Test: `HybridChunkSectionSourceTest`, `HybridChunkSectionSourceCandidatesTest`, `DefaultBundleAssemblyServiceTest`

**Interfaces:**
- Produces: `HybridChunkSectionSource( embedder, denseIndex, bm25Index, chunkRepo, fuser, topK, boolean lexicalOnly )`; the six-argument constructor delegates with `false`. `SearchWiringHelper` passes `true` for `RetrievalMode.LEXICAL`.
- Produces: `groupToSections` sets each section's `denseScore` to the **maximum** dense cosine over every fused id that falls in that section; order and text are unchanged (still the first-fused chunk).
- Produces: in `DefaultBundleAssemblyService.assemble`, when `cand.denseCosineScale()` and `cand.topSimilarity() >= 0`, coverage is computed from `max( BundleSection::score )` over the returned sections (`0.0` when none); otherwise from `cand.topSimilarity()` as today.

- [ ] **Step 1: Failing tests.**
  - `sectionScoreIsItsBestChunkNotItsFirstFused`: fused order `[c1(sec A, cos 0.50), c2(sec A, cos 0.70), c3(sec B, cos 0.60)]` → sections `[A, B]`, A's score `0.70`, A's text is `c1`'s.
  - `lexicalOnlyReportsUnknownScale`: `candidates(q)` on a `lexicalOnly` source returns `topSimilarity == -1.0` and `denseCosineScale == false`; sections still come back.
  - `lexicalOnlySkipsNothingWhenEmbedderIsDown` (Review Focus 2): embedder returns `Optional.empty()`, BM25 has hits → sections returned, `topSimilarity == -1.0`, no exception.
  - In `DefaultBundleAssemblyServiceTest`, `topSimilarityIsTheBestReturnedSection`: candidates top `0.75`, but the returned sections' best score is `0.72` → `coverage.topSimilarity() == 0.72`. And `orderIsUnchangedByTheScoreFix`: the slug/heading sequence equals the sequence from the same fixture before the change (pin it as a literal list).
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest='HybridChunkSectionSource*Test,DefaultBundleAssemblyServiceTest'` — expect FAIL.
- [ ] **Step 3: Implement.** In lexical-only mode section scores stay as they are (dense cosine where the chunk had one, else `0.0`); only the candidates' `topSimilarity`/scale flag change, which yields `unknown` through the existing `topSimilarity < 0` branch.
- [ ] **Step 4: Run** the same classes plus `KneeCutoffTest`, `BundleHarnessGateTest`, `BundleServiceWiringTest` — expect PASS.

### Task 5: R4a — `retrieve_context` service: drop chunk-less pages, carry coverage

**Files:**
- Modify: `wikantik-api/src/main/java/com/wikantik/api/knowledge/RetrievalResult.java`
- Modify: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/DefaultContextRetrievalService.java:240-287`
- Test: `wikantik-knowledge/src/test/java/com/wikantik/knowledge/DefaultContextRetrievalServiceBehaviourTest.java`, `ContextRetrievalRecordsTest.java`

**Interfaces:**
- Produces: `RetrievalResult( String query, List< RetrievedPage > pages, int totalMatched, double topChunkSimilarity )`; the three-argument constructor delegates with `-1.0`. `topChunkSimilarity` is the best `RetrievedChunk.chunkScore()` across the returned pages, `-1.0` when the dense pass produced no chunks at all.
- Produces: pages are selected in hybrid order as today, but when the dense pass produced at least one chunk for the query, a page with no contributing chunks is skipped and the next ranked page fills the slot.

- [ ] **Step 1: Failing tests.**
  - `chunklessPageIsSkippedAndTheSlotRefilled`: ordered pages `[A(chunks), B(none), C(chunks)]`, `maxPages=2` → `[A, C]`.
  - `denseDownKeepsLexicalPages` (Review Focus 3): no chunks for any page → `[A, B]` returned, `topChunkSimilarity == -1.0`.
  - `topChunkSimilarityIsTheBestReturnedChunk`: chunk scores 0.41 and 0.66 → `0.66`.
  - `filteredTotalStillCountsPassingMatches`: with a filter, `totalMatched` keeps today's meaning.
- [ ] **Step 2: Run** `mvn test -pl wikantik-knowledge -Dtest='DefaultContextRetrievalServiceBehaviourTest,ContextRetrievalRecordsTest'` — expect FAIL.
- [ ] **Step 3: Implement.** Contributing chunks are already fetched before page selection (`chunksByPage`), so the skip is a condition in the existing selection loop. Check every other caller of `ContextRetrievalService.retrieve` (`/api/search`, the tools search surface) with one grep: they keep the old behaviour only if the skip is applied in the service for all callers — it is; confirm their tests still pass and say so in the task report. If a REST test pins a chunk-less page, stop and report rather than editing that test.
- [ ] **Step 4: Run** `mvn test -pl wikantik-knowledge` — expect PASS.

### Task 6: R4b — `retrieve_context` MCP projection

**Files:**
- Modify: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/RetrieveContextTool.java`
- Modify: `wikantik-knowledge/src/main/resources/wikantik-mcp-instructions.txt` only if it names `totalMatched` (grep first)
- Modify: `docs/api-reference/catalogue/*.json` only if a catalogue entry describes this tool's fields (grep first), then `bin/api-reference.sh --write`
- Test: `wikantik-knowledge/src/test/java/com/wikantik/knowledge/mcp/RetrieveContextToolTest.java`

**Interfaces:**
- Consumes: `RetrievalResult.topChunkSimilarity()` (task 5); `BundleCoverageCalculator` thresholds via the same two config keys (`wikantik.bundle.coverage.strong_similarity`, `.partial_similarity`). The calculator is package-private in `wikantik-main`; do not widen it — the tool applies the two thresholds itself through a small `static String confidence( double top, int pages, double strong, double partial )` in `RetrieveContextTool`: `unknown` when `top < 0`, `weak` when `pages == 0` or `top < partial`, `strong` when `top >= strong`, else `partial`.
- Produces: MCP response `{ query, pages: [ … ], coverage: { pageCount, topSimilarity, confidence } }`. No `totalMatched`. Each page's `score` is `round3( 1.0 / rank )` with rank 1-based in the returned order.

- [ ] **Step 1: Failing tests.**

```java
@Test void scoresFallWithRank() {          // three pages
    assertEquals( List.of( 1.0, 0.5, 0.333 ), scoresOf( call( "q" ) ) );
}
@Test void responseHasCoverageAndNoTotalMatched() {
    final JsonObject r = call( "q" );
    assertFalse( r.has( "totalMatched" ) );
    assertEquals( "strong", r.getAsJsonObject( "coverage" ).get( "confidence" ).getAsString() );   // top chunk 0.66
}
@Test void denseDownIsUnknown() { /* topChunkSimilarity -1 -> "unknown", topSimilarity -1.0 */ }
@Test void noPagesIsWeak()      { /* empty result, top 0.2 -> "weak", pageCount 0 */ }
```

- [ ] **Step 2: Run** `mvn test -pl wikantik-knowledge -Dtest=RetrieveContextToolTest` — expect FAIL.
- [ ] **Step 3: Implement.** Update the tool description to: `Returns {query, pages: [{name, url, score, summary, cluster, tags, contributingChunks, relatedPages, author, lastModified}], coverage: {pageCount, topSimilarity, confidence}}. score is a rank score (1/rank), comparable only within one response.` Update the `outputSchema` example to match. The ACL gate that already filters pages runs before ranks are assigned.
- [ ] **Step 4: Run** `mvn test -pl wikantik-knowledge` and `mvn test -pl wikantik-knowledge -Dtest='InstructionsRegistryDriftTest'` — expect PASS.

### Task 7: R5 — the briefing honours its budget

**Files:**
- Create: `wikantik-main/src/main/java/com/wikantik/knowledge/briefing/BriefingBudgetFitter.java`
- Modify: the class that renders a `Briefing` to markdown for `/api/briefing` and `get_briefing` (`MarkdownBriefingRenderer` is the renderer; apply the fitter at its single call site for markdown output, and in `GetBriefingTool` if it renders separately — grep `MarkdownBriefingRenderer` usages)
- Test: `wikantik-main/src/test/java/com/wikantik/knowledge/briefing/BriefingBudgetFitterTest.java`, `MarkdownBriefingRendererTest.java`

**Interfaces:**
- Produces: `static Briefing fit( Briefing b, Function< Briefing, String > render )` — returns `b` unchanged when `TokenEstimator.estimate( render.apply( b ) ) <= b.budgetTokens()`. Otherwise removes, one at a time and re-rendering after each, in this order: last "Available on request" pointer, last "Elsewhere in the wiki" pointer, last cited-contract pointer, last task-relevant section. Stops when it fits or only the header remains. The result's `usedTokens` is the rendered estimate, and it carries the warning `briefing trimmed to fit budget: <n> items dropped` when anything was removed, or `budget below the briefing header; nothing but the header fits` when only the header remains.

- [ ] **Step 1: Failing tests** (build briefings with `BriefingTestFixtures`):
  - `fitsWithinBudgetForEveryBudget`: for budgets 500, 1000, 2000, 6000 over a fixture with 6 sections, 12 cited, 8 elsewhere and 30 pointers, `TokenEstimator.estimate( render( fit( b ) ) ) <= budget`.
  - `untouchedWhenAlreadyWithinBudget`: same instance returned, no warning.
  - `trimOrderIsPointersThenElsewhereThenCitedThenSections`: a budget that forces dropping exactly the 30 pointers leaves elsewhere, cited and sections intact.
  - `usedTokensIsTheRenderedEstimate`.
  - `budgetBelowHeaderKeepsHeaderAndWarns` (Review Focus 4): `budget=50` → non-empty output, the header-only warning, no exception.
- [ ] **Step 2: Run** `mvn test -pl wikantik-main -Dtest=BriefingBudgetFitterTest` — expect compile failure.
- [ ] **Step 3: Implement.** Assembly (`DefaultBriefingAssemblyService`, `ItemAssembler`) is not changed: pointers stay free during assembly and are charged here, at render time. Re-rendering per removal is acceptable (at most ~60 items).
- [ ] **Step 4: Run** `mvn test -pl wikantik-main -Dtest='Briefing*Test,MarkdownBriefingRendererTest,DefaultBriefingAssemblyServiceTest'` and `mvn test -pl wikantik-knowledge -Dtest='GetBriefingTool*Test'` — expect PASS.

### Task 8: R6a — recalibrate `partial_similarity`

**Files:**
- Modify: `wikantik-main/src/main/resources/ini/wikantik.properties:2181` and `BundleCoverageCalculator.DEFAULT_PARTIAL`
- Modify: `eval/bundle-corpus/baseline-notes.md` (append the run)
- Test: `BundleCoverageCalculatorTest`

**Interfaces:**
- Consumes: `BundleEvalReport.suggestedPartialThreshold( 0.05 )`, `absentWeakRate`, `similarities` (task 2).

This task needs the production corpus, because the checkout's pages are a mirror and similarities differ. It is run by the controller, not a subagent.

- [ ] **Step 1: Deploy tasks 1–7 locally** (`mvn clean install -DskipTests -T 1C && bin/redeploy.sh`) and confirm the eval runs end to end against the local corpus; record its figures as a smoke check only.
- [ ] **Step 2: Calibration run against production data.** Run the bundle eval where the production corpus and index are (the admin retrieval-quality surface on docker1 after the release that carries tasks 1–7, or a prod-clone if one is up). Record `suggestedPartialThreshold( 0.05 )`, the maximum ABSENT `topSimilarity`, and `absentWeakRate` at the suggested value.
- [ ] **Step 3: Decide the value.** Use the suggested threshold rounded down to two decimals, capped at 0.54 (it must stay below strong 0.55). If the maximum ABSENT similarity is above the suggested threshold, keep the suggested threshold and record the ABSENT queries that stay `partial` in `baseline-notes.md`; do not raise it past the 5% false-weak bound. If the suggestion is below 0.45, stop and report: the evaluation's 0.53 estimate did not hold and R6 (phase 2) needs rethinking.
- [ ] **Step 4: Failing test, then change.** `defaultPartialThresholdIsTheCalibratedValue` asserts `BundleCoverageCalculator.DEFAULT_PARTIAL` equals the decided value and that a 0.47 bundle of 12 sections is `weak` (adjust 0.47 if the decided value is at or below it). Change the constant and the property, update the property's comment with the date and the two figures, run `bin/config-reference.sh --write`.
- [ ] **Step 5: Run** `mvn test -pl wikantik-main -Dtest='BundleCoverageCalculatorTest,ConfigSurfaceDriftTest,ConfigReferenceRegressionTest'` — expect PASS. Check `wikantik-insights` tests that pin `partial`/`weak` strings still pass: `mvn test -pl wikantik-insights`.

### Task 9: Gate, docs, commit

- [ ] **Step 1:** `bin/run-tests.sh --parallel 4` through `bin/agent-build.sh` — expect SUCCESS. Fix anything red in this session.
- [ ] **Step 2:** Update the wiki page `McpIntegration` (and `HybridRetrieval` if it describes coverage thresholds) through the admin MCP for: `retrieve_context` fields, lexical mode reporting `unknown`, the calibrated threshold. Add an `SA-<n>` entry to `SimpleAgilityDecisionLog` for the `retrieve_context` shape change (it is read by agents in other repositories) and link it from `McpIntegration`.
- [ ] **Step 3:** Request code review (`requesting-code-review`), address findings.
- [ ] **Step 4:** Commit, staging files by name. Tasks 1–7 and 9 are one commit series; task 8 lands after the calibration run and may be a later commit.

## Task dependencies

```
1 ──► 2 ──────────────────────────► 8 ──► 9
3 (api + bundle + mcp)   ┐
4 (bundle + wiring)      ├─ independent of 1–2, but 3 and 4 both edit DefaultBundleAssemblyService: run 3 then 4
5 ──► 6 (knowledge)      │
7 (briefing)             ┘
```

Parallel groups for subagents: {1→2}, {3→4}, {5→6}, {7}. Task 8 waits for all of them.
