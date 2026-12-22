# Wiki Audit — 2026-12-21 (scoped: `agentic-ai/agent-loops`)

**Pages:** 4 | **Clusters:** 1 of 68 | **Issues:** 6 | **Auto-fixed:** 2

Issues are counted for the cluster only. Wiki-wide findings are listed separately below.

## Auto-Fix Log

| Page | Action | Detail | Previous |
|------|--------|--------|----------|
| AgentLoops (v13) | Fixed link syntax | `[ToolUse]()` in Further reading, matching the other links in the list | `[ToolUse]` (v12) |
| AgentPlanning (v12) | Added hub backlink | `[AgentLoopsHub](AgentLoopsHub)` appended to See Also | No link to the sub-cluster hub (v11) |

## Cluster: agentic-ai/agent-loops

**Pages:** 4 (hub + AgentLoops, AgentPlanning, AgentReasoning) | Critical: 2 | Warning: 1 | Suggestion: 1 (after fixes)

### Critical
- **AgentLoops and AgentReasoning do not link to AgentLoopsHub.** Neither has a See Also section, so the
  policy does not allow an auto-fix. Their `**Cluster Hub:**` footers name the parent, AgenticAiHub.

### Warning
- **The hub's Members list does not match the cluster.** It lists AgentMemory, AgentObservability,
  AgentTesting and LlmEvaluationMetrics, whose `cluster` does not include `agentic-ai/agent-loops`.

### Suggestion
- AgentLoopsHub has no `verified_at`. The three articles were verified on 2026-11-24.

No metadata, SEO or retrieval-readiness warnings, and no open comment threads. The two reported broken links
are false positives (see Global Broken Links).

## Wiki-Wide

### Under-served queries (D1, 69 days)
Six logged queries average one result or fewer. Two are not real demand (`query`, a sourdough question).
- **SA-10 accounting boundaries:** weak coverage (0.497), but the pointers name the right sections.
- **Firing ContainerImage alerts from jakemon**, and **cloudflared / Pi-hole / edge host:** empty when run alone.
  HostDocker2 and HomeLabFleetAndIngress exist but read `not_found` on the knowledge MCP, so the likely cause is
  that the matching pages are hidden from this key, not missing content.
- **HomeLabFleetAndIngress, new tunnel hostname:** not a gap. Run alone, the logged wording gets partial coverage
  (0.683) with the right section (SA-46).

### Dense retrieval drop-outs
4 of 11 `assemble_bundle` calls returned `topSimilarity: -1.0` (BM25 only): three of five sent in parallel, and
one sent just after two page saves. "How does an LLM agent loop fail in production" ranked
AgentLoops fifth without dense search and first with it (0.789). Cause not confirmed; the query embedder sheds
calls above its concurrency limit by design.

### Orphaned Pages
348 entries: 329 are attachments, 19 are pages. The pages are 17 `Incident*` runbooks,
BlueGreenReadSplitDesign and PostgreSqlNineteenUpgradeEvaluation.

### Main Page Gaps
None for this cluster: its parent hub, AgenticAiHub, is linked from Main.

### Global Broken Links
512 entries: 508 are PNG names, 4 are not.
- **PNG entries look like false positives.** The files on the three pages sampled (AgentLoops, AgentPlanning,
  Trigonometry; 5 files) are all attached. `WikiLinkScanner` resolves `![[file.png]]` against the page's own
  attachments but takes `![alt](file.png)` as a page name. The same gap puts those attachments in the orphan list.
- **CollaborativeEditing** (from EditPageHelp) does not exist.
- `Name`, `Wikilinks` and `user:<id>` come from the generated WikantikHttpApiReference and look like syntax examples.

## Failures and checks not run

- D2 (tool-practice staleness), duplicate summaries and cross-cluster gaps: skipped, outside the scope.
- How `[ToolUse]` rendered before the fix was not checked.

## Recommended Tasks

- [ ] Critical: link AgentLoops and AgentReasoning to AgentLoopsHub (wiki-content: Update an existing page)
- [x] Code: resolve `![alt](file)` against the page's own attachments in `WikiLinkScanner`. Fixed in the repo and
      checked on the local instance; production reports the false positives until the next release.
- [ ] Warning: add the four pages to the sub-cluster, or move them out of the hub's Members list
      (wiki-content: Rename / reorganize)
- [ ] Warning: find out whether these dense drop-outs are load shedding or a fault
- [ ] Warning: create CollaborativeEditing or remove the link from EditPageHelp (a bundled system page)
- [ ] Suggestion: link the 19 orphaned pages from a hub
- [ ] Suggestion: verify AgentLoopsHub
