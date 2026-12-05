# Editor and MCP editing enhancements: design

Status: directed by the owner on 2026-12-05 ("take a light touch and make UI enhancements for editors to maximize
their utility in content editing, including the MCP surface ... an iterative and ongoing feedback loop ... making minor
enhancements to increase the quality and speed, for agents, of the MCP surfaces for editing content"). The owner
handed over the how; every choice below is the controller's call and the owner may correct it.

Evidence: `.superpowers/sdd/editor-enhancements-research.md` (50 agent field reports, the admin MCP tool code, the
React editor). The two recurring agent complaints are that a small edit means resending the whole body (8 reports) and
that a large page overflows `read_page` (6 reports, pages of 66-105 KB). Agents work around both with a script.

## Intent

Make a small edit to a large page cheap and safe for an agent (one call, bytes proportional to the change, no
read-then-write race for append-only logs), and remove the few footguns left in the human editor. Light touch: change
existing tools additively, no new MCP tool, no schema change, no new config key.

Non-goals: a new batch edit tool (A9), a new editor mode, any change to collab drafts. Anti-goals: a silent wrong
match (an edit applied in the wrong place), changing a page's line endings, breaking an agent that uses today's
arguments.

## Approaches considered

1. **Edit operations on `update_page` (chosen).** An optional `edits` array applied server-side to the current body.
   Additive; old callers unaffected; one tool for every edit.
2. A new `edit_page` tool. Clearer name, but a new tool costs registry, instructions and IT churn and splits the edit
   story in two. Rejected for the light touch.
3. JSON-patch / line-number patches. Line numbers go stale between read and write, and CRLF pages make offsets
   fragile. Rejected: exact-text anchors are what agents already hold.

## The design

### MCP (admin server)

- **`update_page` `edits`** (A1, A2): a list applied in order to the current body (frontmatter excluded):
  - `{old, new, replaceAll?}`: `old` must occur exactly once (or at least once with `replaceAll`); otherwise nothing is
    saved and the answer names the edit index and the match count.
  - `{append}`: text added at the end of the body, on its own line.
  - `{insertAfterHeading, text}`: text added at the end of the section under the heading whose text matches uniquely
    (any level; the section ends at the next heading of the same or higher level).
  - Matching treats CRLF and LF as equal and the saved page keeps its original line endings.
  - `edits` with `content` is refused. `edits` with `metadata`/`removeKeys` is allowed.
  - `expectedContentHash` becomes optional when the only body change is `edits` (the anchors are the lock; append and
    insert are meant to apply to whatever is current). A supplied hash is still enforced.
  - A metadata-only edit without a hash stays refused as today.
- **Bounded mismatch answer** (A4): above 20,000 characters the hash-mismatch answer omits `latestContent` and says
  `latestContentOmitted: true`, `totalChars`, and how to refetch a section. A constant, not a config key.
- **Hash prefix tolerance** (A5): a `sha256:` prefix on `expectedContentHash` is stripped; the `read_page` schema
  example shows bare hex.
- **`read_page` windowing** (A3): optional `section` (heading text; that section only), `offset`/`limit`
  (characters), `outline: true` (headings with level and character offset, no body). The answer carries `totalChars`
  and `truncated`, and `contentHash` is always the hash of the whole page (documented as such).
- **System pages** (A7): `read_page` says `systemPage: true` for bundled system pages; the `update_page` refusal names
  the way to change one.
- **`write_pages` related warnings** (A6): a `related:` entry naming a page created in the same batch raises no
  `related.unresolved` warning, in either order.
- **Unknown argument names** (A5): a refusal for a misspelt argument lists the valid names (no aliases).
- `wikantik-mcp-instructions.txt`: the edit loop teaches `edits` first, `read_page` `outline`/`section` for large pages.

### Human editor (React)

- **Conflict dialog** (H1): shows a diff of the editor's text against the server's, with the server version's author
  and time when available; Overwrite sends `expectedVersion` of the server version it showed, and a second conflict
  reopens the dialog instead of overwriting blind. Diff capped for very large pages.
- **Keyboard shortcuts** (H2): a palette entry and a `?`-style dialog listing every command in `editorCommands.js`
  that has keys. No new route.
- **Find and replace** (H3): verify Mod-F/Mod-H in the real editor first; expose Find and Replace in the command
  palette; add `@codemirror/search` only if it is not already bound.

### Feedback loop

After the change reaches production, use the new arguments for real wiki edits (the decision log append, hub link
additions), file field reports, read `list_agent_reports` friction, and make further minor enhancements in rounds
until a round produces no new editing friction. Measures: bytes and calls per small edit on a large page (target:
one call, about twice the changed text), first-call refusals, script fallbacks reported.

## Constraints

- Test-first; unit plus IT for MCP integrity behaviour (`McpProtocolIT` round trip for `edits`).
- No new tool, so `EXPECTED_TOOLS` is unchanged; `InstructionsRegistryDriftTest` stays green.
- No swallowed exceptions; every refusal logged.
- Additive arguments do not bind another repository; if another repository starts to rely on `edits`, record an
  `SA-<n>` entry then.
