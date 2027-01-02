# MCP Agents and Tool Endpoints

This page is for administrators and developers who connect AI agents or other
programmatic clients to Wikantik. It covers the agent-facing endpoints, how a
client authenticates and opens a session, example client configuration, and the full
tool catalogue. **This is the one page that owns tool counts**; other docs link here
instead of repeating the numbers.

## Endpoints at a glance

| Endpoint | Protocol | Tools | Access | Minimum key scope |
|---|---|---|---|---|
| `/wikantik-admin-mcp` | MCP (Streamable HTTP) | 30 read and write tools | `McpAccessFilter` | `mcp_admin` |
| `/knowledge-mcp` | MCP (Streamable HTTP) | 17 tools: 16 read-only plus `file_agent_report` | `McpAccessFilter`, registered as `KnowledgeMcpAccessFilter` (required scope `mcp_read`) | `mcp_read` |
| `/tools/*` | OpenAPI 3.1 over plain HTTP | 2 | `ToolsAccessFilter` | `tools` |

Counts are as of **2.9.23**. The URL patterns come from `WikiControllers` and `WikiFilters` (`/tools/*`) and the
MCP bootstrapper (`/wikantik-admin-mcp`, `/knowledge-mcp`).

### The counts depend on wiring

The numbers above are what a default deployment advertises; a deployment without an optional subsystem advertises fewer.

**`/wikantik-admin-mcp`** (registered in `McpToolRegistry`, verified against
`McpProtocolIT.EXPECTED_TOOLS`, which lists 30):

- 29 tools are always registered (everything in `EXPECTED_TOOLS` except `list_retrieval_queries`, including `list_reader_engagement`, which refuses at call time without a datasource).
- `list_retrieval_queries` needs a datasource-backed query-log reader.
- `rename_cluster`, `list_content_opportunities` and `snooze_opportunity` are
  registered unconditionally, but refuse at call time with an explanation when the
  structural index or the content-intelligence subsystem is missing. They stay in
  `tools/list` so the advertised surface does not vary with wiring.

**`/knowledge-mcp`** (registered in `KnowledgeMcpInitializer.assembleTools`; the
endpoint is not mounted at all unless the context retrieval service or the structural
index exists):

| Tools | Registered only when |
|---|---|
| `retrieve_context`, `get_page`, `list_pages`, `list_metadata_values`, `read_pages` | the context retrieval service is present |
| `list_clusters`, `list_tags`, `list_pages_by_filter`, `get_page_by_id`, `get_page_neighbors` | the structural index is present |
| `get_page_for_agent` | the for-agent projection service is present |
| `assemble_bundle` | the bundle assembly service is present (retrieval wired) |
| `get_briefing` | the briefing service is present |
| `get_ontology`, `sparql_query` | the ontology model manager is present (`wikantik.ontology.enabled`) |
| `list_stale_citations` | the citation repository is present (`wikantik.citations.enabled` with a datasource) |

To see what your deployment really exposes, call `tools/list` (see
[Open a session with curl](#open-a-session-with-curl)). A default local server returns exactly the 16 names in the knowledge catalogue below.

## Get a key

Both MCP endpoints and `/tools/*` accept a **bearer token** that is a database-minted
API key. Mint one at **Admin → API Keys** (`/admin/apikeys`); the plaintext is shown
once. [ApiKeys.md](ApiKeys.md) is the full reference for issuing, scoping and revoking
keys, including the self-service surface. Non-admins can self-mint only `tools` and `mcp_read`
keys; `mcp_agent`, `mcp_admin` and `all` keys are issued by an administrator at `/admin/apikeys`.
The short version:

| You want an agent that… | Scope |
|---|---|
| reads and searches public content over `/knowledge-mcp` only | `mcp_read` |
| writes code or runs the hosts: the same, plus the pages of private clusters | `mcp_agent` |
| curates content over `/wikantik-admin-mcp` (and can also use `/knowledge-mcp`) | `mcp_admin` |
| calls only the OpenAPI `/tools/*` endpoints | `tools` |
| reaches every key-protected surface | `all` |

`/wikantik-admin-mcp` is **fully privileged**. The principal bound to the key is used
only for attribution and the audit trail. Authorisation is the scope check in the access
filter, the admin tools perform no per-user permission checks, and pages are saved
through a request-less context, so any `mcp_admin` or `all` key can read and write every
non-system page. Treat `mcp_admin` keys as admin credentials.
The scope was named `mcp` before 2.4.54; keys stored under the old name still work and log a
WARN on each use (see [Legacy `mcp` scope name](ApiKeys.md#legacy-mcp-scope-name)).
A narrower `mcp_content` tier was proposed
([GitHub issue #62](https://github.com/jakefearsd/wikantik/issues/62)) and closed won't-fix.
`/knowledge-mcp` is different: its read tools enforce page view rules, and the key's scope alone decides how,
whichever principal owns it. With `mcp_read`, or without a key where the address is allowed, a caller reads as an
**anonymous guest**. With `mcp_agent` or wider it also reads the pages of
[private clusters](WikantikOperations.md#112-private-clusters). No key opens a page whose own `[{ALLOW ...}]` rule keeps
guests out; a caller that needs one has to use the privileged admin endpoint. (With `mcp.access.allowUnrestricted=true`
keys are not looked at, so everybody is a guest.)

Authentication has two other ways to succeed, per `McpAccessFilter` and
`ToolsAccessFilter`: the caller's IP is in `mcp.access.allowedCidrs` /
`tools.access.allowedCidrs`, or `mcp.access.allowUnrestricted=true` /
`tools.access.allowUnrestricted=true` (both default `false`). With no key, no CIDR
allowlist and no unrestricted flag configured, the endpoint fails closed with HTTP 503.
A key with the wrong scope gets HTTP 403. Each endpoint also has its own rate limit
(requests per second; module defaults `mcp.ratelimit.global` 100 and `mcp.ratelimit.perClient` 10,
and the `tools.ratelimit.*` keys have the same defaults. The bare-metal template sets the MCP limits to 300
and 100; the container's `MCP_RATE_LIMIT_GLOBAL` and `MCP_RATE_LIMIT_PER_CLIENT` default to 500 and 50). See [Security.md](Security.md#api-keys-and-agent-access).

## Open a session with curl

MCP over Streamable HTTP needs three steps, in order: `initialize`, then read the
`Mcp-Session-Id` response header, then send `notifications/initialized`. Every later
call must carry that header. Without it, the request falls through to the HTTP filter
chain and you get a raw 400/500 instead of an MCP response.

```bash
BASE=http://localhost:8080
KEY=wkk_your_key_here         # the token shown once at creation (tokens start with wkk_)
H=(-H "Authorization: Bearer $KEY" \
   -H 'Content-Type: application/json' \
   -H 'Accept: application/json, text/event-stream')

# 1. initialize; keep the response headers
curl -s -D headers.txt -X POST "$BASE/knowledge-mcp" "${H[@]}" -d '{
  "jsonrpc":"2.0","id":1,"method":"initialize",
  "params":{"protocolVersion":"2025-06-18","capabilities":{},
            "clientInfo":{"name":"curl","version":"0"}}}'

# 2. extract the session id
SID=$(grep -i '^mcp-session-id' headers.txt | awk '{print $2}' | tr -d '\r')

# 3. confirm initialization (returns 202, no body)
curl -s -X POST "$BASE/knowledge-mcp" "${H[@]}" -H "Mcp-Session-Id: $SID" \
  -d '{"jsonrpc":"2.0","method":"notifications/initialized"}'

# 4. list the tools this deployment exposes
curl -s -X POST "$BASE/knowledge-mcp" "${H[@]}" -H "Mcp-Session-Id: $SID" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'
```

Responses to `tools/call` and `tools/list` may arrive as `text/event-stream`. Split the
body on newlines, take the line that starts with `data:`, and parse the JSON after it;
the tool output is in `result.content[0].text`. The MCP SDK (2.0.1) accepts protocol
versions `2024-11-05`, `2025-03-26`, `2025-06-18` and `2025-11-25`.

A call looks like this:

```bash
curl -s -X POST "$BASE/knowledge-mcp" "${H[@]}" -H "Mcp-Session-Id: $SID" -d '{
  "jsonrpc":"2.0","id":3,"method":"tools/call",
  "params":{"name":"assemble_bundle","arguments":{"query":"how do I deploy locally"}}}'
```

## Configure Claude Code

`https://wiki.example.com` stands for your wiki's address. A program on the wiki's own network uses the inside address
(`wikantik.internal.baseURL`, for example `http://wiki.lan:8080`), not the one in your browser; where it is set, the
dialog that shows a new key names it.

Add the endpoints to a project `.mcp.json` (or with `claude mcp add --transport http`).
The `type: "http"` entries use Streamable HTTP and send your key as a bearer header:

```json
{
  "mcpServers": {
    "wikantik-knowledge": {
      "type": "http",
      "url": "https://wiki.example.com/knowledge-mcp",
      "headers": { "Authorization": "Bearer ${WIKANTIK_API_KEY}" }
    },
    "wikantik-admin": {
      "type": "http",
      "url": "https://wiki.example.com/wikantik-admin-mcp",
      "headers": { "Authorization": "Bearer ${WIKANTIK_MCP_ADMIN_KEY}" }
    }
  }
}
```

Use an `mcp_agent` key (or `mcp_read`, for public pages only) for the knowledge entry and an `mcp_admin` key for the admin entry.

`WIKANTIK_API_KEY` is also the variable the [session-start hook](../../clients/claude-code/README.md) reads, so one
`mcp_agent` key in your own environment serves both.

Keep the admin entry out of any shared or checked-in config unless the key comes from
the environment.

### Get good answers

`assemble_bundle` returns the best-matching sections, not whole pages. Four habits make up for that:

- **Read the whole page before you act on it.** Each section comes whole unless it says `truncated: true`, but a
  runbook spreads its explanation, commands and rollback over several. Pass the page's `slug` to `read_pages`, with
  `heading` for one section and its sub-sections.
- **Look up an identifier as it is written.** `assemble_bundle` with `SA-92` returns the section whose heading starts
  with it. When you know the page, `read_pages` with `heading: "SA-92"` returns the whole section. An ID that no
  heading starts with, only mentioned in the text, still matches poorly: ask for its subject instead. A query with a
  page's exact name (`HostDocker2 ports`) returns that page first.
- **Read a large page by section.** `read_pages` returns a page that is too large for one answer as its beginning and an
  outline. Pick a heading from the outline and call again with it. Do not set `full: true` by habit: a page that fits
  comes whole anyway. It lifts the limit for one page asked for alone, for a program that needs the whole text; a
  coding agent's client usually writes such an answer to a file.
- **Follow `notes`.** Where a section and its change note disagree, the note is right.

The [wiki-context skill](../../clients/skills/wiki-context/SKILL.md) puts these rules in a form an agent can load.

## Use /tools/* from non-MCP clients

`/tools/*` is an OpenAPI 3.1 tool server for clients that do not speak MCP, such as
OpenWebUI. It exposes two tools over three HTTP routes, all gated by a `tools` (or `all`) key:

| Operation | Request | Purpose |
|---|---|---|
| `GET /tools/openapi.json` (also `GET /tools/`) | none | the OpenAPI document that describes the tools |
| `POST /tools/search_wiki` | JSON body `{"query": "...", "maxResults": 10}` (`query` required; `maxResults` 1-25, default 10) | full-text wiki search |
| `GET /tools/page/{name}` | none | fetch one page by name |

Point the client at `https://wiki.example.com/tools/openapi.json` and supply the key as
a bearer token.

## Tool catalogue

"Access" says what the tool can change: **read** tools never modify wiki content;
**write** tools do.

### /wikantik-admin-mcp (30 tools by default)

`list_agent_reports` lists agent field reports (window, kind of work, product, client, skill, outcome); the same data is at `GET /admin/agent-reports`.

The authoritative per-tool descriptions are in
`wikantik-admin-mcp/src/main/resources/wikantik-mcp-instructions.txt`, which the server
returns as its instructions on `initialize`. Every write tool refuses system pages
(CSS themes, menu fragments, help pages, `Main`) unless the page is listed in
`wikantik.systemPages.mcpEditable` (default `About,Main`).

| Tool | Purpose | Access |
|---|---|---|
| `read_page` | Raw Markdown body, frontmatter and `contentHash` of one page | read |
| `get_page_history` | Version history of a page, newest first | read |
| `diff_page` | Text diff between two versions of a page | read |
| `get_backlinks` | Pages that link to a given page | read |
| `get_outbound_links` | Pages a given page links to | read |
| `get_broken_links` | Every reference to a page that does not exist | read |
| `get_orphaned_pages` | Pages with no incoming links | read |
| `get_wiki_stats` | Total pages, broken-link count, orphan count, recent changes | read |
| `verify_pages` | Compound integrity and optional SEO-readiness check across pages | read |
| `preview_structured_data` | Meta description, Open Graph, JSON-LD and feed output a page produces | read |
| `ping_search_engines` | Notify Google ping or IndexNow of content changes (needs absolute `wikantik.baseURL`; IndexNow needs `wikantik.indexnow.apiKey`) | read (calls external services) |
| `write_pages` | Batch-create new pages | write |
| `update_page` | Edit a page with optimistic locking (`expectedContentHash`); merges frontmatter | write |
| `delete_pages` | Batch-delete pages (`confirm=true` required; skips pages with backlinks unless told otherwise) | write |
| `rename_page` | Rename a page, moving history and attachments, optionally rewriting referrers; a Markdown page keeps its `.md` file | write |
| `rename_cluster` | Rewrite a cluster path across every member page; returns a plan unless `confirm=true` | write |
| `mark_page_verified` | Stamp `verified_at`/`verified_by` and optionally pin `confidence` | write |
| `list_retrieval_queries` | Real retrieval queries from the query log, ranked by frequency | read |
| `list_content_opportunities` | The ranked content-opportunity backlog; see [ContentIntelligence.md](ContentIntelligence.md) | read |
| `list_reader_engagement` | Per-page reader engagement (views, typical active time, scroll depth, landings by channel, returning share, web vitals) from the analytics rollups | read |
| `snooze_opportunity` | Decline an opportunity for 1-365 days with a required reason | write |
| `get_featured_curation` | The Featured pages curation (config plus the list it selects now); the list renders through `[{FeaturedPages}]` on `Main` | read |
| `set_featured_curation` | Change the Featured source, curated list or engagement settings; edits no page, audited | write |
| `list_comment_threads` | Reader comment threads the commenter made available to agents, by page or cluster; each comment is marked `trusted` or not | read |
| `respond_to_comment_thread` | Reply to, resolve or dismiss a comment thread as an agent; `resolve` needs a trusted comment, `dismiss` needs a reason | write (comments only) |
| `list_attachments` | A page's attachments (name, size, version, author, `/attach/...` URL) | read |
| `upload_attachment` | Store a file (base64, at most 10 MiB, operator upload policy applies) on an existing page; returns the Markdown to embed it. The way to put an image on a page: inline SVG and `data:` URIs are sanitized away, and a hot-linked image depends on another site staying up and allowing it, so an attachment is the dependable way | write |
| `rename_attachment` | Rename an attachment on a page (extension must not change) | write |
| `delete_attachment` | Delete an attachment (`confirm=true` required) | write |

### /knowledge-mcp (17 tools by default)

`file_agent_report` is the endpoint's one write: it files an agent field report into the report store (never a page), under `mcp_read`, with client, session hash and key owner filled in by the server (SA-22). The other 16 are read-only with respect to content. `assemble_bundle` and `get_briefing`
record query telemetry (`retrieval_query_log`, `briefing_log`), which does not change
wiki content. Tools that take the view gate described under
[Get a key](#get-a-key) do not return pages the caller may not view: `assemble_bundle`, `get_briefing`,
`retrieve_context`, `get_page`, `read_pages`, `get_page_for_agent`, `get_page_by_id`,
`get_page_neighbors`, `list_pages`, `list_pages_by_filter`, `list_clusters`, `list_tags`,
`list_metadata_values` and `list_stale_citations`. `get_ontology` and `sparql_query` take no gate: they read the
ontology, which is limited to publicly viewable content for every key. If the guest session cannot be built at startup,
the endpoint shows no page at all until a restart; if the agent session cannot, `mcp_agent` keys read as guests. Both
log an `ERROR`.

`assemble_bundle` and `get_briefing` also say how current a section is: when its page was last edited and verified, and
any change note that covers it (see [RagContextBundle.md](RagContextBundle.md#change-notes-and-dates)).

| Tool | Purpose |
|---|---|
| `assemble_bundle` | Primary answer-grounding tool: ranked, de-duplicated, version-pinned, cited section texts (no synthesized answer); returns a `coverage` block |
| `get_briefing` | Session-start context briefing as injection-ready markdown; call once at the start of a session |
| `retrieve_context` | Discover which pages and sections are relevant to a query. In an answer above about 45,000 characters (`truncated: true`) the chunks of the lower-ranked pages keep their `headingPath` and lose their text |
| `get_page` | Fetch one page's frontmatter metadata and URL by name |
| `read_pages` | Batched raw-markdown read of up to 20 pages. Optional `heading` returns one section of each page (its sub-sections included, frontmatter left out); it accepts the heading text, the anchor from a section URL, or a start only one heading has (`SA-92`), and a page without that heading answers `heading_not_found` with its heading list. An answer stays below about 45,000 characters: a page that does not fit comes with `truncated: true`, its beginning, `totalChars` and an `outline` of `{heading, level, chars}` whose `heading` values can be passed back; `full: true` with a single slug returns that page whole, with several it changes nothing |
| `get_page_for_agent` | Token-budgeted page projection: summary, key facts, outline, verification state, and `draft_active` (true while someone is editing the page collaboratively or its shared draft holds unpublished changes; your write still lands and merges into the draft, but a human may publish over it soon) |
| `get_page_by_id` | Resolve a rename-stable `canonical_id` to the current page descriptor |
| `get_page_neighbors` | A page's 1-hop Page Graph neighborhood without bodies: wikilinks out and in, plus cluster siblings and hub |
| `list_pages` | Browse pages by metadata filters |
| `list_pages_by_filter` | List pages by structural filter (type, cluster, tags, freshness) from the Page Graph index; the `tags` filter also matches inline `#tags`, and descriptors carry `inlineTags`. An answer cut at `limit` (default 100) or at about 45,000 characters (about 80 pages) carries `truncated: true` and a `nextCursor` to pass back as `cursor` |
| `list_clusters` | Every cluster as `{name, hub, title, articleCount, updatedAt}` (pass `detail=true` for the full hub page descriptor) |
| `list_tags` | The tag dictionary with page counts (frontmatter and inline `#tags`, by normalised form) |
| `list_metadata_values` | Distinct values of a frontmatter field with counts |
| `get_ontology` | The formal ontology T-Box (classes, properties, SKOS schemes) |
| `sparql_query` | Read-only SPARQL over the materialized ontology (10,000-row cap, 30 s timeout) |
| `list_stale_citations` | Citations whose status is `stale` or `target_missing` |

**Removed Knowledge Graph tools.** The Knowledge Graph (entity nodes, edges, proposals, curation and the `query_nodes`, `traverse`, `search_knowledge`, `find_similar` family) was deleted; neither server registers those tools. For content discovery use `retrieve_context` and `assemble_bundle`.

## Where to go next

- [ApiKeys.md](ApiKeys.md): issue, scope and revoke keys.
- [Security.md](Security.md): the rest of the security model.
- [RagContextBundle.md](RagContextBundle.md): how `assemble_bundle` builds a bundle.
- [OntologyManagement.md](OntologyManagement.md): the ontology behind `get_ontology` and `sparql_query`.
