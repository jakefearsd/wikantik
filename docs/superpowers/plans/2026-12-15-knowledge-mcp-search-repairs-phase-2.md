# Knowledge MCP Search Repairs, Phase 2 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give MCP `assemble_bundle` a lean, page-grouped, coverage-gated result: at most 6 sections for a covered query, pointers only for an absent topic, one copy on the wire, no HTML escapes, no carriage returns.

**Architecture:** All change is in the MCP projection (`wikantik-knowledge` `com.wikantik.knowledge.mcp`) plus two shared Gson instances and one helper in `wikantik-mcp-core`. The bundle service, its ranking, `GET /api/bundle`, `/api/search` and `/api/briefing` are untouched. New logic goes into three new small classes (`AssembleBundleRequest`, `BundleGate`, a rewritten `AssembleBundleWire`) so `AssembleBundleTool.doExecute` shrinks instead of growing.

**Tech Stack:** Java 25, JUnit 5, Mockito, Maven. Jackson 2 (`com.fasterxml.jackson.databind`, already on the `wikantik-knowledge` test classpath) for serialization checks.

**Spec:** `docs/superpowers/specs/2026-12-14-knowledge-mcp-search-repairs-design.md` §5 (R6–R10), §7, §8 (D1–D4). Phases 0–1 are in HEAD `ad9120bc48` (SA-58).

## Planner rulings

Where the spec is silent or disagrees with the code, these decide. Each names the cost if it is wrong.

1. **`heading` drops the page title only when the page's returned sections share it.** The chunker strips leading empty heading slots (`HeadingPaths.path`), so element 0 of a `headingPath` is the H1 only on pages that have one (28 of 1,202 mirror pages have none, and several `queries.csv` gold paths start below an H1). Rule: within one page group, when every returned section's path is non-empty and they all share element 0, that element is emitted once as the page's `title` and dropped from each `heading`; otherwise no `title` and full paths. `[title] + heading` is always the stored path, so D1's pin (slug + version + heading path) stays complete. *Cost if wrong:* a no-H1 page whose returned sections share one H2 shows that H2 as `title` — mislabelled, nothing lost.
2. **The gate decides on the post-gate list, then labels what it returns.** Order: view gate → cluster scope → head = first `ceiling` sections (`maxSections`, else 6) → `decision = coverageFor(original, head, requestedMax)` → cut by the table. After a `partial` cut to 3 the coverage is recomputed on the 3; if that is `weak` the response becomes the weak shape (goal 2: every label true for what is returned; weak means no sections). *Cost:* a query whose only partial-grade section sits at rank 4–6 returns pointers instead of 3 weak sections, and the pointers (the first 3 of the head) may not name that section — rare, because R3 makes the fused head score-led.
3. **A weak-gated response reports the decision coverage** (its `topSimilarity` is the best visible section's), not a recount of the empty list (which would say 0.0). `pages` is always present (empty when gated); `nearest` appears only when gated.
4. **`nearest` = up to 3 `{slug, heading}` from the head in rank order**, de-duplicated on `(slug, heading)`, where `heading` is the *leaf* heading string (omitted when the path is empty) because `read_pages` takes one heading text. Built only from the view-gated, in-scope list, so it never names a page the caller cannot view.
5. **Pages are ordered by their best-ranked section** (first appearance), not by score: rank is the service's fused order, and score is a max cosine that can disagree with it.
6. **Wire `coverage` is `{confidence, topSimilarity}` only** (the spec's example); `sectionCount`/`distinctPageCount` are derivable from `pages`. `topSimilarity` rounds to 3 decimals, `-1.0` stays `-1.0`.
7. **`hint` fires when at least 3 sections are returned and one page supplies at least half** (`count * 2 >= n`); ties go to the first page. Text exactly `"<k> of <n> sections are from <slug>; read_pages may be cheaper"`. Without the `n >= 3` floor every 1- and 2-section bundle would carry a hint.
8. **Fetch sizes do not change.** No `maxSections`: the tool asks the service for its cap (12, as today) and the gate cuts to 6, so view-gated sections are refilled. Explicit `maxSections=k`: asks for `k`, as today. Cluster scope: pool `max(40, 4 × wanted)` with `wanted = maxSections ?? 6`.
9. **Gate sizes are constants, not config** (`BundleGate.DEFAULT_SECTIONS = 6`, `PARTIAL_SECTIONS = 3`, `NEAREST = 3`): they are contract values recorded in the SA entry. No new `wikantik.*` key in this phase, so no config-reference regeneration.
10. **R8 is scoped to the two named instances.** `McpToolUtils.SHARED_GSON` is used only by MCP surfaces (admin-mcp tools and `WikiResources`, `WorkMcpTool`, `AbstractMcpTool`'s error envelope, `AssembleBundleTool`); `KnowledgeMcpUtils.GSON` is package-private to the knowledge MCP tools. Their output travels as JSON-RPC (`application/json` / `text/event-stream`), never into HTML. REST keeps its own instances (`BundleResource.BUNDLE_GSON` etc.), and `JsonLdEmitter`'s Gson — which IS embedded in `<script>` — is untouched. `GetPageForAgentTool.PROJECTION_GSON` is out of scope (not named by the spec). *Cost:* `get_page_for_agent` keeps paying `=`.
11. **R9: `get_briefing` already returns text only** (`GetBriefingTool.doExecute` builds a `CallToolResult` with markdown content and no `structuredContent`), so R9 there is a pinning test. **SDK finding** (mcp-core 2.2.0, `McpAsyncServer$StructuredOutputCallToolHandler`, same in the stateless server, disassembled): an `isError` result passes through; a tool with **no** `outputSchema` that sets `structuredContent` passes through but logs `WARN "Tool call with no outputSchema is not expected to have a result with structured content, but got: {}"` with the whole payload — today every `assemble_bundle` call does this; a tool **with** an `outputSchema` and no `structuredContent` is replaced by an `isError` result; with both, `structuredContent` is validated against the schema. So `assemble_bundle` (no `outputSchema`) may drop `structuredContent` safely; `retrieve_context`, `read_pages`, `get_page_for_agent` (schema) must keep it.
12. **The "instructions mirror" for knowledge tools is `KnowledgeMcpInitializer.serverInstructions()`**, the `/knowledge-mcp` initialize text. `wikantik-admin-mcp/src/main/resources/wikantik-mcp-instructions.txt` is the admin endpoint's file and names `assemble_bundle` only inside `list_retrieval_queries`; it gets one line (task 6). `McpProtocolIT` and `McpInstructionsDriftIT` run against the admin endpoint and gain nothing (no tool added or renamed, `EXPECTED_TOOLS` unchanged). The knowledge-endpoint IT is `KnowledgeMcpToolsIT` (task 5).
13. **New arguments:** `includeWeak` is `{"type": "boolean"}`; `cite` is `{"type": "string", "enum": ["full"]}`. The SDK validates input against the schema before the tool runs; the tool validates again (unit tests call `execute` directly): a non-boolean `includeWeak` or a `cite` other than `"full"` is refused naming the argument.
14. **`scope.outOfScopeDropped` stays in phase 2** and the SA entry calls it deprecated: present only while the cluster post-filter exists (phase 3 R15 removes it behind a flag).
15. **Two commits.** Commit A = task 1 (escaping off + the text-only helper): no shape change, green on its own. Commit B = tasks 2–6.
16. **`\r` is stripped in the MCP wire only**, from `text` and from an emitted `span`; `spanSha256` passes through untouched (a hash of the stored chunk text, CRs and live-value tokens included). With `cite: "full"`, `citation.span` appears only when `span` and `text` differ by more than carriage returns.

## Global Constraints

- No schema change, no migration, no new `wikantik.*` key.
- `GET /api/bundle`, `/api/search`, `/api/briefing` keep their shapes (byte-identical); the bundle service's sections and order are unchanged.
- `assemble_bundle` sets no `structuredContent`. Every result built by this plan is checked with Jackson (`new ObjectMapper().writeValueAsString( result.structuredContent() )` when present, else `assertNull`).
- No new logic in `AssembleBundleTool.doExecute` beyond calls into the new classes; it must get shorter. Every task runs `mvn pmd:check -Pcomplexity-gate -pl <touched modules>` (the ratchet failed the phase-1 gate; `doExecute` sits near its limits). Public or package signatures stay at 8 parameters or fewer (PMD 7.17 `ExcessiveParameterList` reports above 8; private constructors are exempt).
- Cluster comparisons only through `ClusterLookup`/`ClusterPath`, never `startsWith`. No empty catch blocks.
- TDD: each test is seen failing before the code (a pinning test of existing behaviour is marked as such).
- Implementers never commit and never touch the wiki; the controller runs `bin/run-tests.sh --parallel 4` through `bin/agent-build.sh` and commits, staging files by name.
- Before any `mvn test -pl` of a downstream module after editing `wikantik-mcp-core` or `wikantik-api`, run `mvn install -pl <that module> -DskipTests -q`.

## Review Focus

1. **Weak gate with `includeWeak`** — weak returns sections up to the ceiling and no `nearest`; `includeWeak` never changes a strong or partial result. Tests `weakWithIncludeWeakReturnsSectionsAndNoPointers`, `includeWeakLeavesPartialAtThree` (task 2).
2. **`maxSections` with partial coverage** — returns up to the number asked, not 3. Test `partialWithExplicitMaxSectionsKeepsTheNumberAsked` (task 2).
3. **A partial cut that loses its best section** — the label is recomputed and the response becomes the weak shape. Test `partialCutThatLeavesOnlyWeakSectionsIsGated` (task 2).
4. **`cite: "full"` round-trip** — `[title] + heading`, page `version` and `citation.spanSha256` reproduce the service's `BundleSection.headingPath`, `citation.version` and `citation.spanSha256` for every section. Test `citeFullRoundTripsToTheServiceCitation` (task 3).
5. **A page whose `headingPath` is only the H1** — `title` is the H1, `heading` is `[]`. Test `h1OnlySectionHasPageTitleAndEmptyHeading` (task 3).
6. **Hint threshold** — none at n=2 from one page, none when no page reaches half, first page on a tie. Test `hintThreshold` (task 3).
7. **`\r` stripping vs `spanSha256`** — text loses CRs, the hash is the service's, `span` is not emitted when it differs only by CRs. Test `carriageReturnsStrippedHashUntouched` (task 3).
8. **A weak bundle must not point at a hidden page** — `nearest` built after the view gate. Test `weakBundleNeverPointsAtAHiddenPage` (task 4).
9. **A gated bundle logs `result_count = 0` with `weak`** (the gap loop's input). Test `weakGatedBundleLogsZeroResults` (task 4).
10. **Vacuous assertions after the escaping change** — `assertFalse( text.contains( "\\u0027SiblingB" ) )` would pass forever once quotes stop being escaped; every such assertion is rewritten to the literal form. Task 1, step 4.

---

### Task 1: R8 escaping off, and a text-only result helper (commit A)

**Files:**
- Modify: `wikantik-mcp-core/src/main/java/com/wikantik/mcp/tools/McpToolUtils.java`
- Modify: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/KnowledgeMcpUtils.java`
- Test: `wikantik-mcp-core/src/test/java/com/wikantik/mcp/tools/McpToolUtilsTest.java`, `wikantik-knowledge/src/test/java/com/wikantik/knowledge/mcp/KnowledgeMcpUtilsTest.java`
- Fix (escape-pinning tests): `wikantik-admin-mcp/src/test/java/com/wikantik/mcp/tools/SaveRefusalsTest.java` (`PARSE_TAIL`), `wikantik-admin-mcp/src/test/java/com/wikantik/mcp/tools/WritePagesToolTest.java` (the five `"related page \\u0027…"` assertions around lines 373–405), `wikantik-work-mcp/src/test/java/com/wikantik/work/mcp/CreateItemToolTest.java:222` (drop the escaped alternative of the `||`)

**Interfaces:**
- Produces: `SHARED_GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create()`; `KnowledgeMcpUtils.GSON` gains `.disableHtmlEscaping()`, adapters unchanged.
- Produces: `public static McpSchema.CallToolResult jsonTextResult( final Gson gson, final Object data )` — one `TextContent` holding `gson.toJson( data )`, `isError(false)`, **no** `structuredContent`. Javadoc cites ruling 11 (only for tools that declare no `outputSchema`).

- [ ] **Step 1: Failing tests.**
  - `McpToolUtilsTest.sharedGsonWritesHtmlCharactersLiterally`: `SHARED_GSON.toJson( Map.of( "t", "a=b <c> & 'd'" ) )` equals `{"t":"a=b <c> & 'd'"}`.
  - `McpToolUtilsTest.sharedGsonStillSerializesNulls`: a `LinkedHashMap` with `"k" -> null` serializes to `{"k":null}`.
  - `McpToolUtilsTest.jsonTextResultHasOneTextCopyAndNoStructuredContent`: for a `Map` and for a `JsonObject` payload: `structuredContent()` is null, `content()` has one `TextContent` equal to `gson.toJson( data )`, `isError()` is false. (No Jackson call here: `wikantik-mcp-core`'s test classpath may not carry Jackson 2, and there is no structured content to serialize; the Jackson checks live in `wikantik-knowledge`.)
  - `KnowledgeMcpUtilsTest.gsonWritesHtmlCharactersLiterally`: same assertion with `KnowledgeMcpUtils.GSON`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-mcp-core -Dtest=McpToolUtilsTest` and `mvn test -pl wikantik-knowledge -Dtest=KnowledgeMcpUtilsTest` — expect FAIL.
- [ ] **Step 3: Implement**, then `mvn install -pl wikantik-mcp-core -DskipTests -q`.
- [ ] **Step 4: Find and fix every escape pin.** `grep -rnE '\\\\u00(3[cde]|26|27)' --include=*.java wikantik-*/src/test wikantik-it-tests/*/src`. Classify each hit in the task report: (a) pins output of one of the two changed instances → rewrite to the literal character (the `assertFalse` ones in `WritePagesToolTest` are the vacuous-pass trap: rewrite, never delete); (b) accepts both forms (`PrivateClusterSurfaceIT`, `AttachmentToolTestBase`'s unescape helper) → leave; (c) pins another Gson (`JsonLdEmitterTest`, `BulkActionsTest`, `ToolsOpenApiServletDispatchTest`) → leave, and confirm by reading that the instance under test is not one of the two.
- [ ] **Step 5: Run** `mvn test -pl wikantik-mcp-core,wikantik-knowledge,wikantik-admin-mcp,wikantik-work-mcp` — expect PASS. Then `mvn pmd:check -Pcomplexity-gate -pl wikantik-mcp-core,wikantik-knowledge`.
- [ ] **Step 6 (controller):** gate green → commit A: `feat(mcp): MCP JSON stops HTML-escaping; jsonTextResult for tools with no output schema`.

### Task 2: R6 — `BundleGate`

**Files:**
- Create: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/BundleGate.java`
- Test: `wikantik-knowledge/src/test/java/com/wikantik/knowledge/mcp/BundleGateTest.java`

**Interfaces:**
- Produces (package-private, final, no state):

```java
static final int DEFAULT_SECTIONS = 6;
static final int PARTIAL_SECTIONS = 3;
static final int NEAREST = 3;

/** Leaf heading may be null (empty path). */
record Pointer( String slug, String heading ) {}

/** sections: what is returned; coverage: what the response reports; nearest: non-empty only when gated. */
record Outcome( List< BundleSection > sections, BundleCoverage coverage, List< Pointer > nearest ) {}

@FunctionalInterface
interface Recount { BundleCoverage of( BundleCoverage original, List< BundleSection > sections, int requestedMax ); }

/** visible: view-gated, in-scope, rank order. maxSections: null when the caller gave none. */
static Outcome apply( List< BundleSection > visible, BundleCoverage original, Integer maxSections,
                      boolean includeWeak, int requestedMax, Recount recount );
```

- Behaviour (ruling 2): `ceiling = maxSections ?? DEFAULT_SECTIONS`; `head = visible[0, min(ceiling, size))`; `decision = recount.of( original, head, requestedMax )`; by `decision.confidence()`: `strong`/`unknown` → `head`; `partial` → `head` when `maxSections != null`, else its first `PARTIAL_SECTIONS`, then `recount` the cut list and, if that says `weak`, continue as weak; `weak` → `includeWeak ? head (coverage = decision, no pointers) : no sections, coverage = decision, nearest = pointers(head)`. The gate never compares a similarity itself — all thresholds come through `Recount` (production: `service::coverageFor`, which reads `wikantik.bundle.coverage.*`).

- [ ] **Step 1: Failing tests.** A test helper `recount( strong, partial )` returns a `Recount` that mirrors `BundleCoverageCalculator` (top = max section score; `weak` on empty; `strong` when `top >= strong && (n >= 3 || n == requestedMax)`; `partial` when `top >= partial`; else `weak`); `sections( double... scores )` builds sections on distinct slugs `P0…`; `original` = `new BundleCoverage( n, n, 0.9, "strong" )` unless stated.
  - `strongDefaultKeepsSix`: 12 sections at 0.80 → 6, `strong`.
  - `strongExplicitKeepsTheNumberAsked`: `maxSections=10` → 10.
  - `partialDefaultKeepsThree`: 12 at 0.50 (thresholds 0.55/0.40) → 3, `partial`.
  - `partialWithExplicitMaxSectionsKeepsTheNumberAsked` (RF 2): `maxSections=12`, 12 at 0.50 → 12.
  - `partialCutThatLeavesOnlyWeakSectionsIsGated` (RF 3): scores `0.30, 0.30, 0.30, 0.50, 0.30, 0.30` → no sections, `weak`, `nearest` = slugs `P0, P1, P2`.
  - `weakDefaultReturnsPointersOnly`: 12 at 0.20 → 0 sections, coverage `weak` with `topSimilarity == 0.20`, 3 pointers in rank order.
  - `weakExplicitMaxSectionsStillGated`: `maxSections=12` → 0 sections.
  - `weakWithIncludeWeakReturnsSectionsAndNoPointers` (RF 1): default → 6 sections, `weak`, `nearest` empty; with `maxSections=2` → 2.
  - `includeWeakLeavesPartialAtThree` (RF 1): partial fixture + `includeWeak` → 3.
  - `unknownKeepsSixOrTheNumberAsked`: `original` top `-1`, recount returning `unknown` → 6; `maxSections=9` → 9.
  - `fewerVisibleThanTheCeiling`: 2 sections at 0.77, `requestedMax = MAX_VALUE` → `partial` (three-section floor), both returned.
  - `nothingVisibleIsWeakWithNoPointers`: empty list → 0 sections, no pointers.
  - `pointersAreLeafHeadingsDeduplicated`: head paths `[T, A, Leaf]`, `[T, B, Leaf]` on one slug, then `[]` on another → pointers `(S, "Leaf")`, `(S2, null)`.
  - `thresholdsComeOnlyFromTheRecount`: a `Recount` that labels everything `partial` → 3 sections whatever the scores (proves no threshold is assumed; nothing here pins 0.53).
- [ ] **Step 2: Run** `mvn test -pl wikantik-knowledge -Dtest=BundleGateTest` — expect compile failure.
- [ ] **Step 3: Implement.** Small private helpers (`pointers`, `cut`); no method above cyclomatic 10.
- [ ] **Step 4: Run** the test class — PASS. `mvn pmd:check -Pcomplexity-gate -pl wikantik-knowledge`.

### Task 3: R7 + R8 (`\r`) — the page-grouped wire

**Files:**
- Modify (rewrite): `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/AssembleBundleWire.java` — `compact` is replaced; its only caller is `AssembleBundleTool` (task 4)
- Test: `wikantik-knowledge/src/test/java/com/wikantik/knowledge/mcp/AssembleBundleWireTest.java` (new)

**Interfaces:**
- Consumes: `BundleGate.Outcome`, `BundleGate.Pointer` (task 2).
- Produces:

```java
static Map< String, Object > grouped( String query, BundleGate.Outcome outcome, boolean citeFull,
                                      List< String > clusters, int outOfScopeDropped );
```

Key order: `query`, `coverage`, `pages`, then `nearest` (only when `outcome.nearest()` is non-empty), `hint` (ruling 7), `scope` (only when `clusters` is non-empty: `{clusters, outOfScopeDropped}`). Shapes:
- `coverage`: `{confidence, topSimilarity}` (ruling 6).
- page: `{slug, version?, title?, sections}`; `version` from the first section's `citation().version()` (omitted when its citation is null); `title` per ruling 1.
- section: `{heading, score, text}` — `heading` a list (possibly empty), `score` rounded to 3 decimals, `text` with every `\r` removed. With `citeFull` also `canonicalId`, `url`, `citation: {version, spanSha256, span?}`; `span` only when `span.replace("\r","")` differs from the served text, and then CR-free.
- pointer: `{slug, heading?}`.
- Every value is a `String`, `Number`, `Boolean`, `List` or `Map` — never a record, `BundleCoverage` or Gson element (Jackson-safe even though task 4 sends text only).

- [ ] **Step 1: Failing tests** (parse `KnowledgeMcpUtils.GSON.toJson( grouped( … ) )` back with `JsonParser`):
  - `groupsByPageInFirstRankOrder`: ranks `A1, B1, A2, C1` → pages `A[A1, A2]`, `B[B1]`, `C[C1]`.
  - `sharedFirstElementBecomesThePageTitle`: A's paths `[T, X]`, `[T, Y, Z]` → `title == "T"`, headings `[X]`, `[Y, Z]`.
  - `h1OnlySectionHasPageTitleAndEmptyHeading` (RF 5): one section `[T]` → `title == "T"`, `heading == []`.
  - `noSharedFirstElementKeepsFullPaths`: paths `[X]`, `[Y]` → no `title` key, headings `[X]`, `[Y]`.
  - `emptyPathHasNoTitle`: path `[]` → no `title`, `heading == []`.
  - `defaultOmitsCitationFields`: the JSON text contains none of `canonicalId`, `spanSha256`, `"url"`, `citation`, `headingPath`.
  - `citeFullRoundTripsToTheServiceCitation` (RF 4): for each input `BundleSection` s, its output section has `canonicalId == s.canonicalId()`, `url == s.url()`, `citation.version == s.citation().version()`, `citation.spanSha256 == s.citation().spanSha256()`, the page `version` equals it too, and `[title] + heading` (title only when present) equals `s.headingPath()`.
  - `carriageReturnsStrippedHashUntouched` (RF 7): text and span `"a\r\nb"`, hash `"h1"` → `text == "a\nb"`, `citeFull` gives `spanSha256 == "h1"` and no `span`; with span `"a {v}\r\n"` and text `"a 5\r\n"` → `span == "a {v}\n"`.
  - `hintThreshold` (RF 6): 6 sections, 3 from A → `"3 of 6 sections are from A; read_pages may be cheaper"`; 6 with at most 2 per page → no `hint`; 2 from one page → no `hint`; 4 as A, B, A, B → hint names A.
  - `coverageHasOnlyConfidenceAndTopSimilarity`: keys exactly `{confidence, topSimilarity}`; `0.123456` → `0.123`; `-1.0` → `-1.0`.
  - `gatedShapeHasEmptyPagesAndPointers`: `pages == []`, `nearest == [{slug:S, heading:L}, {slug:S2}]`, no `hint`.
  - `scopeBlockOnlyWithClusters`.
  - `wireHoldsOnlyPlainJavaValues`: walk the returned map recursively and assert every leaf/container type is in the allowed set; `new ObjectMapper().writeValueAsString( map )` succeeds.
- [ ] **Step 2: Run** `mvn test -pl wikantik-knowledge -Dtest=AssembleBundleWireTest` — expect FAIL.
- [ ] **Step 3: Implement.** Keep page grouping in a private static helper or a small package-private record (`BundlePage`) if PMD flags the class; no method above cyclomatic 10.
- [ ] **Step 4: Run** the class — PASS; `mvn pmd:check -Pcomplexity-gate -pl wikantik-knowledge`.

### Task 4: R6/R7/R9/R10 — wire the tool, its description and the server instructions

**Files:**
- Create: `wikantik-knowledge/src/main/java/com/wikantik/knowledge/mcp/AssembleBundleRequest.java`
- Modify: `AssembleBundleTool.java`, `KnowledgeMcpInitializer.java` (`serverInstructions()` only)
- Test: `AssembleBundleToolTest.java` (migrate + new), `GetBriefingToolTest.java` (pin), `KnowledgeMcpInitializerTest.java`, `ToolDescriptionRoutingTest.java` (must still pass unchanged)

**Interfaces:**
- Produces: `record AssembleBundleRequest( String query, RetrievalMode mode, Integer maxSections, List< String > clusters, boolean includeWeak, boolean citeFull )` with `static AssembleBundleRequest parse( Map< String, Object > args )` (throws `IllegalArgumentException` with the caller-facing message; `parseMaxSections` moves here unchanged), `int wanted()` (= `maxSections ?? BundleGate.DEFAULT_SECTIONS`) and `int requestedMax()` (= `clusters.isEmpty() && maxSections != null ? maxSections : Integer.MAX_VALUE`, the phase-1 rule). Cluster-name validation stays in the tool (it needs the lookup).
- Produces: `doExecute` = parse (refusal → `errorResult`) → `assemble(req)` (unchanged fetch rules, ruling 8) → view gate → `ClusterLookup.scopeTo` → `BundleGate.apply( inScope, bundle.coverage(), req.maxSections(), req.includeWeak(), req.requestedMax(), service::coverageFor )` → `logQuery` → `McpToolUtils.jsonTextResult( McpToolUtils.SHARED_GSON, AssembleBundleWire.grouped( … ) )`. `coverageOf` is deleted (the gate owns recounting). `logQuery` logs `outcome.sections().size()` and the outcome's confidence (`null` for `mode=lexical`, as today).
- Produces: input schema adds `includeWeak` and `cite` (ruling 13); `maxSections` description: "Most sections to return, 1 to 12 (default: 6 at strong coverage, 3 at partial)."
- Produces: tool description, verbatim (asserted below; keep the phrases the routing test needs: `coverage`, `sparql_query`):

> PRIMARY tool for answering a question from the wiki: ranked, de-duplicated, version-pinned wiki sections to ground your answer on. Ground your answer ONLY in the returned text and cite it as slug @ version. Does NOT synthesize an answer. Returns {query, coverage: {confidence, topSimilarity}, pages: [{slug, version, title, sections: [{heading, score, text}]}], nearest, hint, scope}; title, nearest, hint and scope appear only when they apply. Pages come in the rank order of their best section; title + heading is the section's full heading path. How many sections you get depends on coverage: strong or unknown up to 6, partial up to 3, weak none — instead 'nearest' lists up to 3 {slug, heading} pointers (pass heading to read_pages); refine the query, or pass includeWeak: true to see the weak sections. 'maxSections' (1 to 12) returns up to that many unless coverage is weak. cite: "full" adds canonicalId, url and citation {version, spanSha256} to each section; spanSha256 hashes the section as stored, carriage returns and live-value tokens included. Optional 'mode': hybrid (default), dense, or lexical; lexical is for exact identifiers (config keys, class names) and always reports coverage unknown. Optional 'clusters' limits sections to those clusters and their sub-clusters (names from list_clusters). When coverage is weak or partial, refine your query or escalate to sparql_query / get_ontology for exact counts and enumerations. A returned section can be one part of what sits under its heading; read_pages with heading returns the whole section.

- Produces: `serverInstructions()` changes `(primary answer-grounding tool; optional maxSections and clusters)` to `(primary answer-grounding tool: up to 6 sections by coverage, pointers only when coverage is weak; optional maxSections, clusters, includeWeak and cite: "full")`.

- [ ] **Step 1: Failing tests (new)** in `AssembleBundleToolTest` (use the existing `recomputingService` helper; its 0.55/0.40 are the test's own thresholds):
  - `defaultStrongBundleReturnsSixSectionsGroupedByPage`: 12 visible strong sections over 4 pages → 6 sections total under `pages`, no top-level `sections` key.
  - `weakGatedBundleLogsZeroResults` (RF 9): 12 sections at 0.20 → `pages == []`, 3 `nearest`; `qlog.log( q, AGENT, MCP_ASSEMBLE_BUNDLE, 0, "weak", null )`.
  - `includeWeakLogsWhatItReturns`: same with `includeWeak: true` → 6 sections, logged `6, "weak"`.
  - `weakBundleNeverPointsAtAHiddenPage` (RF 8): rank-1 section on `Hidden` (view gate denies), the rest weak → no pointer or text names `Hidden`.
  - `clusterScopedWeakPointersStayInScope`: pointers come only from in-scope pages.
  - `resultIsTextOnly`: `structuredContent()` is null and `content()` is exactly one `TextContent` (the Jackson safety of the payload itself is `AssembleBundleWireTest.wireHoldsOnlyPlainJavaValues`).
  - `textCarriesNoHtmlEscapes`: a section text `"x = y <z> & 'w'"` appears literally in the result text; the text contains no `=`.
  - `citeFullAddsCitationFields` and `citeOtherThanFullIsRefused` (`cite: "compact"` → error naming `cite`, no service call).
  - `includeWeakMustBeBoolean`: `includeWeak: "yes"` → error naming `includeWeak`.
  - `definitionDescribesGateShapeAndArguments`: schema has `includeWeak` (`boolean`) and `cite` (`enum ["full"]`); description contains `includeWeak`, `nearest`, `cite: "full"`, `spanSha256`, `lexical is for exact identifiers`, `strong or unknown up to 6, partial up to 3`, and ends with `read_pages with heading returns the whole section.`
  - `GetBriefingToolTest.resultIsTextOnly` (pin of existing behaviour — passes before and after): a successful call has `structuredContent() == null` and one `TextContent`.
  - `KnowledgeMcpInitializerTest.instructionsNameTheBundleArguments`: `serverInstructions()` contains `includeWeak` and `cite: "full"`.
- [ ] **Step 2: Migrate existing `AssembleBundleToolTest` tests** to the grouped shape, keeping each test's intent. By name: `execute_returns_bundle_json` (read `pages[0]`; the `canonicalId`/`citation.version` asserts move under `cite: "full"`); `execute_recordsBundleCoverage_soAgentGapHasItsInput` (the one-section weak bundle is now gated: expect count `0`, `"weak"` — this is R6, say so in a comment); `serializesCoverageBlock` (drop `sectionCount`; assert the two keys); `compactShape_omitsSpanWhenEqualToText_andDropsDuplicatedCitationFields` and `compactShape_keepsSpanWhenDifferentFromText` (rewrite as `cite: "full"` tool tests or delete as covered by task 3 — say which in the report); `clusters_keepsMembersAndSubClusterMembers_dropsOthers_neverByStringPrefix`, `clusters_requestsALargerPool_thenCutsToMaxSections`, `clusters_nothingLeft_isNotAnError_andLogsFinalCount` (read slugs from `pages`; recheck expected counts against the gate table and record any change and why); `definition_describesTheNewParametersAndShape` (replaced by the new definition test); `aHiddenSectionDoesNotLiftTheCoverageOfTheVisibleOnes` (`sectionCount` → count of returned sections, still 3). Tests that only check logging, modes, refusals and `maxSections` pass-through stay as they are.
- [ ] **Step 3: Run** `mvn test -pl wikantik-knowledge -Dtest='AssembleBundleToolTest,GetBriefingToolTest,KnowledgeMcpInitializerTest,ToolDescriptionRoutingTest'` — expect FAIL on the new tests only.
- [ ] **Step 4: Implement.** Keep `POOL_FACTOR`/`MIN_POOL` and the cluster post-filter (phase 3 R15 replaces them behind a flag).
- [ ] **Step 5: Run** `mvn test -pl wikantik-knowledge` — PASS. `mvn pmd:check -Pcomplexity-gate -pl wikantik-knowledge`; report `doExecute`'s line count before and after.

### Task 5: Integration tests

**Files:**
- Modify: `wikantik-it-tests/wikantik-it-test-rest/src/test/java/com/wikantik/its/rest/KnowledgeMcpToolsIT.java`
- Modify: `wikantik-it-tests/wikantik-it-test-dense/src/test/java/com/wikantik/its/dense/PrivateClusterDenseIT.java:112`

- [ ] **Step 1:** `KnowledgeMcpToolsIT.assembleBundle_answersTheGroupedShapeAsTextOnly`: call `assemble_bundle` with `{query: <a phrase from a seeded page>, maxSections: 3}` through the SDK client; assert not an error, `structuredContent()` null, the text parses to an object with `query`, `coverage.confidence` and a `pages` array, no top-level `sections`, and the raw text contains no `=`. Do not assert section counts (the IT corpus and embedder decide coverage). Add `assembleBundle_refusesAnUnknownCite` (`cite: "compact"` → `callExpectErrorText`, names `cite`).
- [ ] **Step 2:** `PrivateClusterDenseIT`: pass `"includeWeak", true` to the `assemble_bundle` call so the positive control (`assembled.contains( PUBLIC_PAGE )`) tests the ACL, not the gate; `assertHidden` stays. Comment why.
- [ ] **Step 3:** Run `bin/agent-build.sh start it-rest -- bin/run-tests.sh --module rest`, then the same for `--module dense`, polling with `status`/`wait` until each reports SUCCESS (never a bare foreground call).
- [ ] **Step 4:** Confirm unaffected, with one line each in the task report: `PrivateClusterSurfaceIT` (absence assertions; `nearest` is view-gated), `DenseBundleIT` (REST), `McpProtocolIT`/`McpInstructionsDriftIT` (admin endpoint; ruling 12), `eval/agent-grounding` (the MCP arm forwards tool text to the model; `bundle_client.py` is REST), `loadtest/lib/mcp-result.js` (`mcpToolOk` falls back to parsing the text), `clients/antigravity/*` (tool names only), `marketing/` (no field names).

### Task 6: Docs, skills, ADR

**Files:**
- Modify: `.claude/skills/wiki-content/SKILL.md` (live check, lines ~203–207)
- Modify: `clients/skills/wiki-context/SKILL.md` (§2 coverage block, §4 citation discipline)
- Modify: `docs/admin/RagContextBundle.md` (MCP section shape and coverage table, lines ~50–70)
- Modify: `docs/adr/0001-rag-returns-context-bundle-not-synthesized-answer.md` (append a note, D1)
- Modify: `wikantik-admin-mcp/src/main/resources/wikantik-mcp-instructions.txt` (`list_retrieval_queries` block, one line)
- Modify: `docs/agents/content-feedback-loop.md` (one line near 146)

- [ ] **Step 1: wiki-content skill.** The live check reads `pages[].sections[]` (`heading`, `score`, `text`), says a weak bundle returns `nearest` pointers only, and tells the author to call `assemble_bundle(query, maxSections=12, includeWeak=true)` to see where the page ranks.
- [ ] **Step 2: wiki-context skill.** Coverage block is `{confidence, topSimilarity}`; `weak` returns no sections and up to 3 `nearest` pointers (read them with `read_pages`); cite as `slug @ version` from the page entry; pass `cite: "full"` when a span hash is needed.
- [ ] **Step 3: RagContextBundle.md.** Replace the "compact section shape" paragraph with the grouped shape, the gate table (spec §5 R6), `includeWeak`, `cite: "full"`, `hint`, text-only result; split the coverage table into REST (unchanged four fields) and MCP (two fields).
- [ ] **Step 4: ADR-0001.** Append `## Note, 2026-12-15 (SA-<n>)`: on the `assemble_bundle` MCP tool the span hash is opt-in (`cite: "full"`); the default pin is slug + version + heading path; `GET /api/bundle` still carries the full citation handle; the bundle is still a cited context bundle, never an answer. Leave `<n>` for the controller.
- [ ] **Step 5: Admin instructions.** In `list_retrieval_queries`, add: "A knowledge-MCP bundle withheld for weak coverage logs 0 results, so max_avg_results=0 lists topics the wiki lacks." Introduce no new snake_case token that starts with a tool verb (`McpInstructionsDriftIT` treats those as tool names).
- [ ] **Step 6: content-feedback-loop.md.** One line: since phase 2, a weak MCP bundle logs `result_count = 0` with coverage `weak`.
- [ ] **Step 7: Run** `mvn test -pl wikantik-admin-mcp -Dtest=InstructionsRegistryDriftTest` — PASS.

### Task 7 (controller): gate, review, commit B, wiki, SA entry

- [ ] **Step 1:** `bin/run-tests.sh --parallel 4` via `bin/agent-build.sh` — SUCCESS; fix anything red in this session. Then `requesting-code-review` on the diff since commit A; address findings.
- [ ] **Step 2: Commit B**, files by name: `feat(knowledge): assemble_bundle answers page-grouped, coverage-gated sections as text only (SA-<n>)`.
- [ ] **Step 3: SA entry** in `SimpleAgilityDecisionLog` (next free number; supersede nothing). It must state:
  - **Decision:** `/knowledge-mcp` `assemble_bundle` answers `{query, coverage: {confidence, topSimilarity}, pages: [{slug, version, title?, sections: [{heading, score, text}]}], nearest?, hint?, scope?}` as text content only (no `structuredContent`). Sections by coverage: strong/unknown ≤ 6, partial ≤ 3, weak 0 with ≤ 3 `nearest` `{slug, heading}` pointers; explicit `maxSections` (1–12) returns up to that many unless weak; `includeWeak: true` returns weak sections. `cite: "full"` adds `canonicalId`, `url`, `citation {version, spanSha256, span?}` per section; `spanSha256` hashes the stored text. `text` has carriage returns removed. `coverage.sectionCount`/`distinctPageCount` leave the MCP response. `scope.outOfScopeDropped` is deprecated: present only while the cluster post-filter is in use. A weak-gated bundle logs `result_count = 0`. All MCP JSON (both endpoints and `/work-mcp`) stops HTML-escaping (`=`, `<`, `>`, `&`, `'` are literal; values unchanged for a JSON parser). `GET /api/bundle`, `/api/search`, `/api/briefing` are unchanged.
  - **Why:** the 2026-12-14 evaluation: 4,246-token average bundle, 61% irrelevant tokens, 42% envelope, absent topics returned 12 sections, 72% of direct answers inside the top 6.
  - **Consequences:** clients reading `sections`, `headingPath`, `canonicalId` or `citation` must read `pages[].sections[]` and pass `cite: "full"` to verify spans; a weak result has no text; ADR-0001 carries the D1 note; skills `wiki-content` and `wiki-context` updated in the same commit.
- [ ] **Step 4: Wiki pages** (admin MCP, prod is authoritative; keep CRLF and `**Cluster Hub:**` footers): `McpIntegration` (the `assemble_bundle` row; link the SA entry), `CitingAWikiPage` (the bundle handle paragraph: slug @ version by default, `cite: "full"` for the hash), `HybridRetrieval` (coverage section: the MCP response carries two fields and the gate). Then search the live wiki (`retrieve_context` for "assemble_bundle sections headingPath spanSha256") for any other page describing the MCP shape and update it. Fill `<n>` in ADR-0001 and amend commit B only if it is still unpushed; otherwise a follow-up commit.
- [ ] **Step 5:** File one field report (`file_agent_report`, SA-22).

## Task dependencies

```
1 (commit A) ──► 2 ──► 3 ──► 4 ──► 5 ──► 7 (commit B)
                              └──► 6 ──┘
```

One implementer subagent per task, sequential. Tasks 5 and 6 touch disjoint files and may run in either order.
