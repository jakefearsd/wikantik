# Knowledge MCP Search Repairs — Design

**Date:** 2026-12-14. **Status:** approved; owner decisions D1–D4 settled 2026-12-14 (section 8).
**Scope:** `assemble_bundle`, `retrieve_context` and `get_briefing` on `/knowledge-mcp`. `GET /api/bundle` keeps its current shape.

## 1. Why

A 2026-12-14 evaluation ran 29 scrum-board-building queries (about 110 calls) against production and had an
independent grader score 263 returned sections. Token counts use `cl100k_base`, a proxy for Claude's tokenizer.

| Measured | Value |
|---|---|
| Average bundle | 4,246 tokens, always padded to 12 sections |
| Tokens graded irrelevant | 61% |
| Envelope share of the payload (`spanSha256`, `canonicalId`, `url`, `headingPath`) | 42% |
| Direct-answer rate at ranks 1–3 / 10–12 | 21% / 3% |
| Share of all direct answers inside the top 5 / top 6 | 66% / 72% |
| Sections that were link lists / unintelligible fragments | 28 / 19 of 263 |
| Bundle for an absent topic (sourdough) | 12 sections, 5,291 tokens |

Signals that were wrong:

- `maxSections` below 3 forces `partial` at any similarity (`BundleCoverageCalculator`, `BundleCoverage.recount`).
- `mode=lexical` reports the dense `topSimilarity`, so unrelated lexical results were labelled `strong`.
- Absent topics (LexoRank, burndown, fractional indexing) scored 0.42–0.53 = `partial`; `AgentGapRule` only sees `weak`/`unknown`, and `result_count` was 12, so the gap loop never sees them.
- `retrieve_context.score` is the raw BM25 page score while the order is the hybrid order; pages come back with zero contributing chunks; there is no coverage block.
- `clusters` is a post-filter over a pool of `max(MIN_POOL, POOL_FACTOR × wanted)` sections, not a search inside the cluster.
- `get_briefing(budget=1000)` returned about 1,300 tokens: the budget counts section text only (`TokenEstimator`, chars/4), not the rendered headings and pointer lists.

What works and is not touched: latency (77–156 ms), determinism, typo tolerance, the dense-led fusion weights
(tuned 2026-06-18), and the 0.55 strong threshold.

## 2. Goals and non-goals

**Goals**

1. Cut the default bundle to at most 1,800 tokens for a covered query and at most 150 for an absent one.
2. Make every confidence label true for the sections actually returned.
3. Make absent topics visible to the content-gap loop.
4. Lower the irrelevant-token share from 61% to at most 35% on the 22 graded queries.
5. No regression in recall@12 on `eval/bundle-corpus/queries.csv` when a caller asks for 12 sections.

**Non-goals**

- No LLM reranker, query rewriting, HyDE or doc2query (measured dead; Wikantik never calls a chat model).
- No knee cutoff (failed measurement); the gate in R6 is an absolute-similarity gate, a different mechanism.
- No embedder or chunker change, so no corpus re-embed.
- The keyword-free paraphrase miss ("two users overwriting each other's edits") is an embedder limit. It is handled as content work (problem-statement wording in summaries and headings), not here.

## 3. Phase 0 — measurement before any ranking change

Ranking repairs (phase 3) ship only on harness evidence, so the harness grows first.

- **E1. Two new eval categories** in `eval/bundle-corpus/`:
  - `ABSENT` — queries the corpus cannot answer, with no gold section. Pass means the bundle is gated (R6). Seed with the ten absent probes from the evaluation.
  - `PARAPHRASE` — keyword-free rewordings of existing SIMILARITY rows, same gold. Reported, not gated; it tracks the embedder limit.
- **E2. Token metrics** in the bundle eval report: mean response tokens (`TokenEstimator` over the MCP text), and tokens per gold section hit.
- **E3. recall@6** reported beside recall@12, since 6 becomes the default.
- **E4. Seed set**: the 22 graded scrum queries (grade-2 sections as gold) go in as category `EXTERNAL`, the first rows not written by someone who knew the corpus.

## 4. Phase 1 — signal fixes (no ranking or shape change)

**R1. Caller-limited bundles keep their label.** `compute(topSimilarity, sections, requestedMax)`: `strong` when
`top >= strong && (n >= 3 || n == requestedMax)`. `BundleCoverage.recount` gets the same rule. The `n >= 3` floor
stays for bundles thinned by the ACL gate or a cluster scope.

**R2. Coverage describes what was returned.** `topSimilarity` becomes the highest dense cosine among the returned
sections. A source that carries no dense score (`denseCosineScale() == false`, i.e. lexical mode) reports
`topSimilarity: -1` and `confidence: unknown`. This reuses the path `coverageFor` already has.

**R3. A section's score is its best chunk.** `HybridChunkSectionSource.groupToSections` keeps fused order but sets
the section score to the maximum dense cosine over that section's chunks in the candidate list (as
`DenseChunkSectionSource` already does), so the top section's score and `topSimilarity` agree.

**R4. `retrieve_context` tells the truth.**
- `score` becomes the fused rank score (monotonic with order). The raw BM25 number is dropped.
- When the dense index is healthy, a page with zero contributing chunks is dropped; `maxPages` is filled from the next ranked page.
- A `coverage` block is added, computed by the same calculator from the best contributing-chunk cosine.
- `totalMatched` is removed from the MCP response (it is the lexical OR match count, 550 for a sourdough query). `/api/search` keeps it.

**R5. The briefing honours its budget.** Budgeting moves to the rendered markdown: the header, section headings and
each pointer line are charged as they are appended, and assembly stops when the next item would exceed the budget.
`usedTokens` reports the rendered total.

**R6a. Recalibrate `partial_similarity`.** Run the harness over SIMILARITY + ABSENT and set
`wikantik.bundle.coverage.partial_similarity` at the value that keeps false-`weak` on answerable queries under 5%.
The evaluation's 34 data points put it near 0.53 (absent topics peaked at 0.527). This is a config change; with it,
absent topics log `coverage = weak` and `AgentGapRule` works unchanged.

## 5. Phase 2 — result contract (MCP `assemble_bundle` only)

**R6. Gate on coverage.**

| Coverage | Default response | With explicit `maxSections` |
|---|---|---|
| `strong` | up to 6 sections | up to the number asked (cap 12) |
| `partial` | up to 3 sections | up to the number asked |
| `weak` | no sections; `nearest`: up to 3 `{slug, heading}` pointers | same, unless `includeWeak: true` |
| `unknown` (dense down, lexical mode) | up to 6 sections | up to the number asked |

A gated bundle logs `result_count = 0`, so `list_retrieval_queries(max_avg_results=0)` and `AgentGapRule` both see it.

**R7. Lean, page-grouped shape.** Page-level fields appear once; `canonicalId`, `url` and `spanSha256` leave the
default response. `slug` + `version` + heading path still pins a citation.

```json
{
  "query": "…",
  "coverage": {"confidence": "strong", "topSimilarity": 0.77},
  "pages": [
    {"slug": "OfflineConcurrencyPatterns", "version": 4,
     "sections": [
       {"heading": ["2. Optimistic Offline Lock", "Atomic SQL Compare-and-Swap"], "score": 0.67, "text": "…"}
     ]}
  ],
  "hint": "5 of 6 sections are from OfflineConcurrencyPatterns; read_pages may be cheaper"
}
```

- Pages are ordered by their best section; sections keep rank order inside a page.
- `heading` omits the page title (element 0 of today's `headingPath`).
- `cite: "full"` restores `canonicalId`, `url` and `citation{version, spanSha256}` per section for callers that verify spans.
- `hint` appears only when one page supplies at least half the sections.
- Measured on the 29 captured bundles: 12 sections drop from 4,246 to about 2,860 tokens (−33%); at 6 sections the default lands near 1,500.

**R8. Serialization.** `disableHtmlEscaping()` on `McpToolUtils.SHARED_GSON` and `KnowledgeMcpUtils.GSON` (every MCP
tool benefits; `=` costs 4 tokens where `=` costs 1). Strip `\r` from section text when serving. `spanSha256`
stays a hash of the stored chunk text, and the tool description says so; `citation.span` is emitted only when it
differs from `text` by more than carriage returns.

**R9. One copy on the wire.** `assemble_bundle` and `get_briefing` declare no `outputSchema`, so they stop setting
`structuredContent` (a text-only variant of `jsonResult`). `retrieve_context` and `read_pages` declare one and stay
as they are. Claude Code already shows the model one copy; this protects clients that forward both.

**R10. Tool description.** Rewritten for the new shape and gate, and it states that `mode=lexical` is for exact
identifiers and reports `unknown` coverage. `wikantik-mcp-instructions.txt` is updated in step.

## 6. Phase 3 — ranking (each behind a flag, default off, shipped on harness evidence)

All four are stages or options on the existing `wikantik.bundle.rerank.chain`, which is blank today.

**R11. `nav-demote` stage.** A section is navigational when its leaf heading matches
`References|See Also|Further Reading|Related …|Where to Go Next|Member pages|Start here` **or** more than half its
characters sit inside Markdown links. Navigational sections move to the tail unless the query itself asks for
references, links or sources. Demote, never drop, so recall@12 cannot fall.

**R12. `page-cap` stage.** At most 3 sections per page in the head of the list; the overflow moves to the tail in
its original order. `wikantik.bundle.rerank.page_cap.max = 3`.

**R13. Whole-section expansion.** After ranking, when every chunk under the section's heading path totals at most
400 tokens, the section text becomes the whole section (chunks concatenated in `chunk_index` order, overlap
removed). Otherwise adjacent chunks of the same section that are both in the candidate pool are merged. Needs one
`ContentChunkRepository` lookup by `(page, heading path)` per returned section. Ships only if tokens-per-gold-hit
does not rise.

**R14. Short-query fusion.** A query of one to three terms uses `wikantik.bundle.bm25.short_query.bm25_weight` /
`.dense_weight` (start at 1.0 / 1.0). Evidence is one query ("WIP limit"), so this is an experiment: it ships only
if `queries-identifiers.csv` improves and SIMILARITY does not regress.

**R15. Cluster pre-filter.** `BundleOptions` gains a page predicate. The sources apply it to the ranked chunk list
(300 dense, plus BM25) before truncation and grouping, so a scoped query searches inside the cluster. The post-filter
and its pool arithmetic are removed; `scope.outOfScopeDropped` is removed with them.

## 7. Compatibility, tests and rollout

**Cross-repo contract.** Agents in every Simple Agility repository read `/knowledge-mcp`, so R6 and R7 bind other
repositories: record an `SA-<n>` entry in `SimpleAgilityDecisionLog` in the same piece of work and link it from
`McpIntegration`. The briefing hook reads `/api/briefing` and is affected only by R5.

**Config.** Every new key is declared in `ini/wikantik.properties` first, then `bin/config-reference.sh --write`.
No schema change, no migration.

**Tests (written failing first).**

| Repair | Unit | Integration |
|---|---|---|
| R1, R2 | `BundleCoverageCalculatorTest`: `maxSections=1` at 0.77 is strong; lexical is unknown | `McpProtocolIT` bundle call with `maxSections=1` |
| R3 | `HybridChunkSectionSourceTest`: section score = max chunk cosine | — |
| R4 | `DefaultContextRetrievalServiceTest`: scores monotonic, no chunk-less page | knowledge MCP IT |
| R5 | `BriefingAssemblerTest`: rendered tokens ≤ budget for budgets 500–6000 | `/api/briefing` IT |
| R6–R9 | `AssembleBundleToolTest`: gate table, grouped shape, `cite=full`, no `=`, no `\r` | `McpProtocolIT`, `McpInstructionsDriftIT` |
| R11–R15 | one test class per stage; flag off is byte-identical to today | harness run recorded in `eval/bundle-corpus/baseline-notes.md` |

**Order.**

1. Phase 0 and phase 1 in one release. No caller-visible shape change except `retrieve_context`.
2. Phase 2 in the next release, with the SA entry.
3. Phase 3 one stage at a time, each with a recorded harness run.

**Housekeeping.** The evaluation left about 110 synthetic rows in the production `retrieval_query_log`
(2026-12-15 01:41–01:50Z, agent actor). They should be deleted before the next Content Intelligence run so they do
not read as demand.

## 8. Decisions (settled by the owner, 2026-12-14)

- **D1. Citation fields are opt-in.** `spanSha256`, `canonicalId` and `url` leave the default `assemble_bundle` response and return with `cite: "full"`. The default pin is `slug` + `version` + heading path. ADR-0001 gets a note that the span hash is opt-in on the MCP tool.
- **D2. Weak coverage returns pointers only.** No section text; up to 3 `nearest` pointers; `includeWeak: true` is the escape.
- **D3. The default is 6 sections** at strong coverage (cap stays 12).
- **D4. `retrieve_context` changes both fields.** `score` becomes the fused rank score and `totalMatched` is removed from the MCP response. `/api/search` is unchanged.
