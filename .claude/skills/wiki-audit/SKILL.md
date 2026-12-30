---
name: wiki-audit
description: Use when auditing wiki health, running maintenance checks, or generating audit reports — periodic or on-demand structural integrity, metadata completeness, SEO readiness, and staleness checks across the Wikantik wiki
---

## Overview

Audit the wiki's structural integrity, metadata completeness, and SEO readiness. Auto-fix trivial issues, produce a prioritized Markdown report for follow-up via the wiki-content skill.

## Demand and Freshness Checks (run on every audit)

### D1 — Under-served real queries

```
misses = list_retrieval_queries(max_avg_results=1, since_days=<days since last audit>)   # admin-mcp
for each miss:
    bundle = assemble_bundle(query=miss.query)          # knowledge-mcp, one at a time — confirm the miss is real
    if confirmed: add to report → either fix an existing page's summary/headings
                  (wiki-content retrieval loop) or queue a new page (project-anchored writing)
```

A query with no owning page is a content-gap signal; a query whose owning page exists but
doesn't surface is a frontmatter/heading fix (see wiki-content skill, Retrieval Verification Loop).

### D2 — Tool-practice staleness

Tool-versioned content decays in ~a year; decision-rule content decays slowly. Flag, don't auto-fix:

```
for cluster in [operations-research, data-science-practice, software-engineering-practices]:
    pages = list_pages_by_filter(cluster=cluster)   # while the answer has a nextCursor, call again with it as cursor
    verify_pages(slugs=<those pages>, checks=["metadata_completeness"])   # admin-mcp; returns verified_at
    flag pages where verified_at is absent OR older than 12 months
```

Flagged pages go in the report under **Suggestion** as re-verification candidates: web-check the
fast-decaying claims (versions, licensing, maintenance status, API spellings), fix, then
`mark_page_verified`. Never re-verify by rereading alone — the point is checking against the world.

Run the `assemble_bundle` calls one at a time, not in parallel. `topSimilarity: -1.0` means dense search did
not run, so that answer proves nothing: run the query again alone. An empty answer can also mean that the
matching pages are hidden from the knowledge MCP's key. Check with `verify_pages` (admin-mcp) whether the page
exists before you call it a content gap.

## Structural audit

### Step 1 — Map the wiki

`list_clusters` (knowledge-mcp) gives the clusters; `list_pages_by_filter(cluster=…)` gives each
cluster's pages (while an answer has a `nextCursor`, call again with it as `cursor`). For a **scoped audit**, do this for the one cluster only.

### Step 2 — Lint each cluster

Run `verify_pages` (admin-mcp) over each cluster's pages. `seo_readiness` and `retrieval_readiness` run
only when requested, so pass the full list:

```
verify_pages(slugs=<cluster's pages>, checks=["existence", "broken_links", "backlinks", "outbound_links",
             "metadata_completeness", "seo_readiness", "retrieval_readiness"])
```

Keep each page's `summary` as you go; Step 3 compares them across clusters.

`verify_pages` does not report a missing hub backlink. Find them yourself: every page in the cluster whose
`outboundLinks` lacks the cluster's hub. For a sub-cluster that is the sub-cluster's own hub, not the parent's.

### Step 3 — Wiki-wide rollup

- `get_orphaned_pages` and `get_broken_links` (admin-mcp) for the whole wiki.
- From the Step 1 and 2 data: identical summaries, cluster pairs that share tags but do not link to each
  other, and hubs not linked from `Main` (`get_outbound_links`).

### Step 4 — Apply auto-fixes

Apply the fixes the policy below allows with `update_page`, one page at a time: `metadata` for a missing
field, `edits` for a link or a hub backlink. Log each one for the report.

### Step 5 — Write report

Write to `docs/audits/YYYY-MM-DD-wiki-audit.md`. Rotate: if >52 files in `docs/audits/`, delete the oldest.

## Auto-Fix Policy

**Always apply:**
- Missing `status`: set `active`
- Missing `date`: set the last-modified date (`get_page_history`)
- Missing `cluster`, when the page is already linked from the hub
- Missing hub backlink: add the link to an existing See Also section
- Typo in a link, when exactly one candidate page exists

**Never auto-fix:**
- Summary text, tags, author, related — require editorial judgment
- Adding/removing pages from clusters
- Cross-cluster links
- Body content beyond hub backlinks
- Anything ambiguous

## Report Format

```markdown
# Wiki Audit — YYYY-MM-DD

**Pages:** {totalPages} | **Clusters:** {clusterCount} | **Issues:** {totalIssues} | **Auto-fixed:** {fixCount}

## Auto-Fix Log

| Page | Action | Detail | Previous |
|------|--------|--------|----------|
(one row per applied fix)

## Cluster: {cluster name}

**Pages:** {pageCount} | Critical: {critical} | Warning: {warning} | Suggestion: {suggestion}

### Critical
(structural issues: missing backlinks, broken links, non-existent pages)

### Warning
(metadata gaps, SEO warnings, summary length violations, author=MCP)

### Suggestion
(stale pages, stalled drafts)

(repeat for each cluster)

## Wiki-Wide

### Orphaned Pages
(pages with no incoming links)

### Cross-Cluster Gaps
(cluster pairs sharing tags but no cross-references)

### Duplicate Summaries
(page pairs with identical summaries)

### Main Page Gaps
(cluster hubs not linked from Main)

### Global Broken Links
(broken links not already reported per-cluster)

## Recommended Tasks

(consolidated, prioritized checklist — critical first, then warnings, then suggestions)
(each task names the wiki-content section that covers it, e.g. Update an existing page, Rename / reorganize)
```

## Error Handling

- If an MCP call fails for a cluster, log the error and continue with remaining clusters
- Always produce a report, even if partial — include a **Failures** section listing what couldn't be checked
- Do not retry failed calls — the next run will catch it
