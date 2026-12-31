---
name: wiki-context
description: Use when you need company/wiki context to ground a task — session briefings, follow-up retrieval, and escalation over the Wikantik knowledge MCP tools
---

## Overview

Grounds a task in the Wikantik knowledge base using its MCP tool surface —
`get_briefing`, `assemble_bundle`, `retrieve_context`, `read_pages`,
`get_page_neighbors`, `sparql_query`, and related read tools on the wiki's
knowledge MCP server.

> **Portability (MCP-only):** every action in this skill goes through MCP
> server tools. Never fall back to a raw HTTP request, curl, or a shell
> command against the wiki to answer a question or fetch content — if the
> MCP server is unreachable, say so and stop, don't route around it. This is
> what makes the skill run identically regardless of which agent host is
> driving it.

## 1. Session start — call `get_briefing`

At the start of a new session or task, before doing any other work, call
`get_briefing` with:
- `pins`: the project's configured pinned pages (if any)
- `clusters`: the project's configured clusters (if any) — the briefing lists
  the project's own pages and the shared pages it cites
- `prompt`: the user's first request, verbatim
- `scope_mode`: `prefer` (default) turns task-relevant hits outside the
  project into one-line pointers under "Elsewhere in the wiki", or `strict`
  drops them. It has no effect without `clusters`.

The response is injection-ready markdown starting `# Wiki context briefing`,
with a coverage line and then, each omitted when empty: `## Task-relevant
sections` (or `## Nearest matches`, links only, when nothing matched your
prompt well), `## Standing context`, `## Contracts this project cites` (shared
pages the project's own pages link to), `## Elsewhere in the wiki` (pointers to
relevant pages outside the project) and `## Available on request` (pointers) —
treat it as authoritative standing context for the rest of the session.
Call `get_briefing` **once per session**; do not re-call it on later turns
just because the topic shifts — use follow-up retrieval instead (below).

If a host-specific mechanism has already injected a briefing automatically
before this skill runs (a client-side hook or rules file), skip this step —
don't call `get_briefing` a second time for the same session.

## 2. Follow-ups — `assemble_bundle` + the coverage block

For any question during the session that the initial briefing doesn't
already answer, call `assemble_bundle` with the question as the query. Every
bundle carries a coverage block (`confidence`, `topSimilarity`). Sections are
grouped by page under `pages`. Branch on `confidence`:

- **`strong`** — cite the returned sections and proceed. Before you *act* on a
  runbook or a table, read the page with `read_pages`: a bundle returns the
  best-matching sections, so the commands or some rows can be missing.
- **`partial`** — the bundle is thin (up to 3 sections); don't answer from it
  as-is. Escalate (step 3) before making any claim.
- **`weak`** — no sections come back. The bundle lists up to 3 `nearest`
  pointers (`slug`, `heading`); read them with `read_pages`, or escalate
  (step 3). Pass `includeWeak: true` only when you want to see the weak
  sections themselves.
- **`unknown`** — treat the same as `partial`/`weak`: escalate rather than
  assume.

A section's `text` is everything under its own heading. `truncated: true` means
it is only a part (long sections): call `read_pages` with that page and `heading`
before you rely on a table being complete or a procedure having all its steps.
Sub-sections are separate sections and may not be in the bundle.

A section can carry `notes`. `Superseded by` means none of it holds any more,
`Changed by` means part of it does not; where they disagree, follow the note.
`edited` and `verified` say how current the page is.

For an identifier (`SA-92`), pass it to `assemble_bundle` as it is written: the
section whose heading starts with it comes first and can be used even when
coverage is `partial`. For the whole section, call `read_pages` with that page
and `heading: "SA-92"`. If the answer is `weak` or `heading_not_found` (an ID
no heading starts with, or an older server), pick from the headings it lists,
or search for the subject. A query with a page's exact name (`HostDocker2`)
returns that page first in the same way.

Never present a `partial`/`weak`/`unknown` bundle's contents as if it were a
confident answer.

## 3. Escalation ladder

When `assemble_bundle` alone doesn't clear the bar, escalate in this order —
stop as soon as one step gives you what you need:

1. **`retrieve_context`** — broader page/section discovery when
   `assemble_bundle` under-returned or you need to find *which* pages are
   relevant before reading them in full.
2. **`read_pages`** (≤20 slugs per call) — pull full page bodies once you
   know which pages matter, to read past what a section snippet showed. A page
   too large for one answer comes with `truncated: true`, its beginning and an
   `outline`: call again with a `heading` from it. Leave `full` out: a page
   that fits comes whole anyway, and for several pages it changes nothing.
3. **`get_page_neighbors`** — when the question is how pages relate: a page's
   wikilinks in and out, plus the other pages of its cluster.
4. **`sparql_query`** — for counts, enumeration, or any question whose
   answer is "how many" / "list all" rather than "what does the wiki say
   about X". Passage retrieval is a poor tool for counting; the ontology
   query surface is built for it.

A page the key may not see answers `not_found`, the same as a page that does
not exist. If you expected a host page or a runbook, say that the key may be too
narrow (`mcp_agent` reads private clusters, `mcp_read` does not).

If every rung of the ladder still comes up empty, say the wiki doesn't have
grounding for the question — don't fill the gap from general knowledge and
present it as wiki-sourced.

## 4. Citation discipline

Every claim attributed to the wiki must be traceable to something you
actually retrieved in this session:

- Cite as `slug @ version`, taking both from the page entry in the bundle
  (page reads carry a version too) — never a bare page name with no version.
  Pass `cite: "full"` to `assemble_bundle` when you need the span hash
  (`citation.spanSha256`).
- Never claim "the wiki says X" (or imply grounding) without a section you
  retrieved in this conversation backing it up. A `get_briefing` pointer
  that was never actually fetched, or a low-confidence bundle you chose not
  to escalate on, does not count as grounding.
- If the user later asks a question the current session's retrieved
  material doesn't cover, retrieve again (step 2 or 3) rather than
  reasoning from what's already in context — content may have changed since
  the session started.
