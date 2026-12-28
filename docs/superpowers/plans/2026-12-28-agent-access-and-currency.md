# Agent Access and Currency Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Coding agents with an `mcp_agent` key read the private clusters, and every agent is told when a served section has been replaced and how fresh its page is.

**Architecture:** An agent view is a guest `WikiSession` marked as an agent reader; `PrivateClusterAccess` waives the private-cluster rule for it, for viewing only. `/knowledge-mcp` builds its tools twice (guest, agent) and picks per call from the key in the transport context; `/api/briefing` picks from the key on the request. Currency is a lookup beside the bundle (`PageCurrency`), read when a bundle or briefing is written out, so `BundleSection` and the REST JSON do not change.

**Tech Stack:** Java 25, Spring Boot (embedded Tomcat), MCP Java SDK, flexmark, PostgreSQL, React, JUnit 5.

**Spec:** `docs/superpowers/specs/2026-12-28-agent-access-and-currency-design.md`

**Execution:** native, on `main`, one commit per part after the full gate is green (owner's rules).

## Global Constraints

- Scope wire name `mcp_agent`, rank 2. `SELF_SERVICE_SCOPES` stays `tools`, `mcp_read`.
- A page's own `[{ALLOW ...}]` is judged as for a guest. A caller with no key record is a guest.
- `sparql_query`, `get_ontology`, `/tools/*` and the JSON of `/api/bundle` and `/api/briefing` do not change.
- Note forms, directly under a heading: `> **Changed by <ref>** (<date>): <text>` and `> **Superseded by <ref>** ...`.
- Keyed briefing answers `Cache-Control: private, no-store`.
- New files carry the ASF licence header; no empty catch blocks; no new PMD baseline entries.

## Review Focus

1. The agent gate leaks into a guest call on the same MCP session or thread: the guest must still get `not_found`. (Task 3)
2. Keyword search drops a private page before the gate: an agent must find it with `retrieve_context`. (Task 3)
3. A key in the briefing request is wrong or revoked: a clear 401, never a silent guest briefing. (Task 4)
4. A served section is a later part of a long entry, or a sub-section: the note must still appear. (Tasks 5, 6)
5. A page quotes the note syntax in a code fence or mid-section: it must not count as a note. (Task 5)

---

## Part A: access

### Task 1: The `mcp_agent` scope

**Files:** Modify `wikantik-main/.../auth/apikeys/ApiKeyService.java` (enum, Javadoc), `wikantik-frontend/src/components/MyApiKeys.jsx`, `.../admin/AdminApiKeysPage.jsx`, `docs/api-reference/catalogue/other.json`. Create `bin/db/migrations/V108__api_keys_scope_mcp_agent.sql`. Test `ApiKeyScopeTest`, `ApiKeyServiceTest`, `SelfApiKeysResourceTest`, both `.test.jsx`.

**Produces:** `ApiKeyService.Scope.MCP_AGENT` (wire `mcp_agent`).

- [ ] Failing tests: `MCP_AGENT` matches `MCP_READ` and itself, not `MCP_ADMIN` or `TOOLS`; `MCP_READ` does not match `MCP_AGENT`; `MCP_ADMIN` and `ALL` do; `validWireNames()` is `"mcp_read, mcp_agent, mcp_admin, tools, all"`; an `mcp_agent` key round-trips through Postgres; a non-admin gets 403 for minting **and** for rotating one.
- [ ] Run them: they fail (no such constant; the CHECK refuses the row).
- [ ] Add the constant and V108 (drop and re-add `api_keys_scope_chk` with `mcp_agent`, as V061 does).
- [ ] Add the option to both pages: `{ value: 'mcp_agent', label: 'MCP agent (read, private clusters included)' }`; `ADMIN_SCOPES` becomes `['tools', 'mcp_read', 'mcp_agent', 'mcp_admin', 'all']`.
- [ ] Update the catalogue text, run `bin/api-reference.sh --write`; Java and vitest tests pass.

### Task 2: The agent-reader session

**Files:** Modify `wikantik-main/.../WikiSession.java`, `WikiContext.java`, `auth/PrivateClusterAccess.java`, `auth/AccessDecider.java`. Test `PrivateClusterAuthorizationTest`.

**Produces:** `static Session WikiSession.agentReaderSession( Engine )`; `boolean WikiSession.isAgentReader()`; `static Context WikiContext.forSession( Engine, Page, Session )`.

- [ ] Failing tests: the agent reader views a private page and a sub-cluster page; `filterViewable` returns both; it is refused `edit`, `comment` and `delete` on a private page; it is refused a private page and a public page carrying `[{ALLOW view Admin}]`; an anonymous session is still refused.
- [ ] Implement. The waiver applies when the session is an agent reader and the permission asked for is implied by `view` on that page.
- [ ] Tests pass, with the whole of `com.wikantik.auth`.

### Task 3: Per-call view on `/knowledge-mcp`

**Files:** Create `wikantik-knowledge/.../mcp/CallerView.java`, `ToolViews.java`. Modify `KnowledgeMcpInitializer`, `KnowledgeToolDeps`, `RetrieveContextTool`, `PageViewGate` (Javadoc), `FileAgentReportTool` (shares the record lookup). Test `ToolViewsTest`, `KnowledgeMcpInitializerTest`, `RetrieveContextToolTest`; an IT in a module that checks keys.

**Consumes:** Task 1, Task 2.
**Produces:** `enum CallerView { GUEST, AGENT; static CallerView of( McpSyncServerExchange ) }`; `ToolViews.pick( String toolName, CallerView )`; `KnowledgeToolDeps.searchContext()`, a `Supplier<Context>` (null result means guest).

- [ ] Failing tests: `CallerView.of` is `AGENT` for `MCP_AGENT`, `MCP_ADMIN` and `ALL` records, and `GUEST` for `MCP_READ`, `TOOLS`, `UNKNOWN`, no record and a null exchange; alternating calls on one exchange never share a view; `retrieve_context` passes the supplied context to the service; when the agent gate cannot be built the guest list serves both.
- [ ] Implement: assemble the tools once per view from the same services; register the guest definitions; pick inside the call handler. `file_agent_report` is one shared instance, so its hourly limit is not doubled.
- [ ] IT with real keys: `mcp_agent` reads the private page with `read_pages`, `retrieve_context`, `list_pages_by_filter`, `list_clusters`, `list_tags` and `get_page_neighbors`; `mcp_read` gets none of them; a private page with its own lock is hidden from both.

### Task 4: Keyed briefing and the hook

**Files:** Create `wikantik-rest/.../BearerScopeFilter.java` (the shared body of `AttachmentApiKeyFilter`), `BriefingApiKeyFilter.java`. Modify `AttachmentApiKeyFilter`, `BriefingResource`, `SecurityConfig`, `container-surface.json`, `clients/claude-code/briefing-hook.sh`, `clients/antigravity/antigravity-briefing-hook.sh`, both READMEs. Test `BriefingApiKeyFilterTest`, `BriefingResourceTest`, registration test, `PrivateClusterDenseIT`.

- [ ] Failing tests: no bearer header leaves the request untouched; invalid or revoked key 401; `mcp_read` key 403 `{"error":"Key not authorized for the briefing"}`; key store down 503; an `mcp_agent` key keeps private sections and items, and sets `Cache-Control: private, no-store`; the request exposes no user principal.
- [ ] Implement; a chain for `/api/briefing` ahead of `/api/*` with the filter straight after `BasicAuthFilter`.
- [ ] Hook: `WIKANTIK_API_KEY`, when set, is sent as `Authorization: Bearer` and wins over `WIKANTIK_BASIC_AUTH`; pass it to curl through `--config -`, so it is not visible in the process list. Verify against a local listener.
- [ ] `PrivateClusterDenseIT`: the private section is in the keyed briefing and the agent's bundle, and absent without the key.

## Part B: currency

### Task 5: Reading change notes

**Files:** Create `wikantik-main/.../knowledge/chunking/ChangeNotes.java`. Test `ChangeNotesTest`.

**Produces:** `record ChangeNotes.Note( boolean superseded, String text )`; `static Map< List< String >, List< Note > > byHeadingPath( String markdownBody )`, where each path already includes the notes of its ancestors, outermost first.

- [ ] Failing tests: LF and CRLF; a note under the h1 reaches every section; a parent's note reaches its sub-section and not its sibling; two notes on one section keep their order; a block quote after a paragraph, inside a fence, or without a reference is no note; a skipped heading level gives the path the chunker gives.
- [ ] Implement on the parser and `HeadingPaths`, as `SectionAnchors` does. `text` is one line, without the `>` and the asterisks.

### Task 6: Showing notes and dates

**Files:** Create `wikantik-main/.../knowledge/currency/PageCurrency.java`. Modify `AssembleBundleWire`, `AssembleBundleTool`, `GetBriefingTool`, `KnowledgeToolDeps`, `KnowledgeMcpInitializer`, `MarkdownBriefingRenderer`, `BriefingResource`. Test each beside its class.

**Consumes:** Task 5.
**Produces:** `PageCurrency.of( PageManager, StructuralIndexService, Supplier< LiveValues > )`; `PageCurrency.NONE`; `List< Note > notes( String slug, List< String > headingPath )`; `Optional< LocalDate > edited( String slug )`; `Optional< LocalDate > verified( String slug )`; `MarkdownBriefingRenderer.render( ContextBriefing, PageCurrency )`.

- [ ] Failing tests: a wire section has `notes: [ "Changed by SA-87 (2026-12-26): ..." ]`, and no `notes` key when there are none or the text already holds it; a wire page has `edited`, and `verified` only when known; the briefing prints the note above the text and only heading and note for a superseded section; the heading reads `(… @ v103, edited 2026-12-27, verified 2026-10-24)`; the fitted briefing stays within its budget with notes; a page that cannot be read gives no notes, no dates and one warning in the log.
- [ ] Implement. Cache notes by slug, length and hash, as `SectionAnchorCache` does. `render( ContextBriefing )` stays and uses `NONE`.
- [ ] The `/api/bundle` and `/api/briefing` JSON tests pass unchanged.

### Task 7: Documentation, gate and review

- [ ] `docs/admin/ApiKeys.md`, `Security.md`, `McpAgents.md`, `DatabaseMigrations.md` (V108), `WikantikOperations.md` 1.12 (its stated purpose changes), `docs/user/AccountAndLogin.md`, `ProjectReference.md` (scopes, wire), `SECURITY.md`, `CHANGELOG.md` if it has an unreleased section.
- [ ] `bin/run-tests.sh --parallel 3` is green.
- [ ] A fresh reviewer reads the whole diff against the spec; fix what it finds and re-run what that touches.

### Task 8: On production, after the release

- [ ] Decision-log entry, linked from `McpIntegration`; notes on the entries in spec section 5; the rule in `SimpleAgilityAgentCoordination`. The notes come after the release, so they are not shown as plain text by the old build.
- [ ] The owner creates the key; run the acceptance list in spec section 7.
