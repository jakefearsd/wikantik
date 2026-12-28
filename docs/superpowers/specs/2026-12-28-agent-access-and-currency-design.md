# Agent Access to Private Clusters, and Signs of What Is Current: Design

**Date:** 2026-12-28. **Status:** approved by the owner 2026-12-28.
**Scope:** `/knowledge-mcp`, `/api/briefing` and the session-start hook, API-key scopes, and a note convention for
wiki pages. Two parts that can ship separately: A (access) first, then B (currency).

## 1. Why

Wikantik's main purpose is to serve coding agents. The 150 newest agent field reports (2026-12-06 to 12-27) and live
checks on 2026-12-27 show two ways it fails them:

- **Agents cannot see pages they need.** The knowledge MCP treats every caller as an anonymous guest, so pages in the
  private clusters answer `not_found`. Reports 147, 149 and 164 describe it. On 2026-12-25 a query for the
  `IncidentPressroomBlogDown` runbook returned nothing: that page is in `home-lab-infrastructure`.
- **Agents cannot tell what is outdated.** A Pressroom briefing on 2026-12-27 gave docker1 as the production host and
  also returned SA-45 in full, which says docker2. Nothing marks SA-45 as outdated. At least a dozen reports describe
  stale wiki pages.

**Owner's direction (2026-12-27):** the wiki should generally be wide open to coding agents; that is its main purpose.

## 2. Goals, non-goals, anti-goals

**Goals**

1. A coding agent with the owner's key reads the private clusters through every knowledge tool that returns pages,
   and in its session-start briefing.
2. An agent that is served a replaced decision is told so in the same answer, even when it gets only part of the entry.
3. An agent sees when a page was last edited and last verified, without another call.

**Non-goals**

- Ranking changes. Replaced sections are labelled, not demoted; demotion needs a harness run on the production corpus.
- `sparql_query` and `get_ontology`. They read the public dataset, which leaves private pages out.
- The `/tools/*` surface.
- Finding outdated facts automatically. Someone still has to write down that a fact changed.

**Anti-goals**

- Private pages must not reach the public: not anonymous readers, search engines, or a reader with a self-made key.
- No new write power for agents.

## 3. Findings that shape the design

- **"Every key" would mean the public.** A signed-in reader without admin rights may create `mcp_read` keys
  (`SelfApiKeysResource.SELF_SERVICE_SCOPES`), and `wikantik.sso.autoProvision` defaults to `true`. Opening
  `mcp_read` would show the private pages to anyone who signs in.
- **The caller's key is already available.** `PageViewGate`'s Javadoc says the transport carries no caller identity.
  That is out of date: `FileAgentReportTool.extract` puts the verified key record into the transport context on each
  HTTP request.
- **The scope ranking has a free place.** `MCP_READ` is rank 1 and `MCP_ADMIN` is rank 3.
- **Replacement is often partial.** SA-87 replaces only "the way back" in SA-86; SA-45 replaces only SA-43's hosts.
  A yes/no "superseded" flag would be wrong.
- **A verified date alone misleads.** The decision log was verified on 2026-10-24 and edited on 2026-12-27.
- **Some changes were never recorded.** No entry in the decision log's index records Pressroom's return to docker1 on
  2026-12-08, so no software change alone would have caught that error. Asked for exactly that move, `assemble_bundle`
  answered with SA-45 at `strong` coverage (0.761).

## 4. Part A: access

### Approaches

| | Approach | Trade-off |
|---|---|---|
| **A1 (chosen)** | A new scope, `mcp_agent`, that only an admin can issue | One clear rule. Agents using an `mcp_read` key need a new key once |
| A2 | A key sees what its owner may see | No new scope, but it widens existing keys silently, and an admin's read-only key would see everything |
| A3 | Each key lists the private clusters it may read | Finest control, and more to manage than "wide open" calls for |

### Design

**A-1. Scope.** Add `MCP_AGENT( "mcp_agent", 2 )` to `ApiKeyService.Scope`: read-only knowledge access, private
clusters included. The existing ranking then gives:

| Key | `/knowledge-mcp` | Private clusters there | Admin MCP |
|---|---|---|---|
| `mcp_read` | yes | no (unchanged) | no |
| `mcp_agent` | yes | **yes** | no |
| `mcp_admin`, `all` | yes | **yes** (they can already read them through the admin MCP) | yes |

`SELF_SERVICE_SCOPES` does not change, so only an admin can create or rotate an `mcp_agent` key. A migration adds the
value to `api_keys_scope_chk`. The admin key page and an admin's own key page offer the scope.

**A-2. What the scope opens.** Only the private-cluster rule is skipped, and only for viewing. A page's own
`[{ALLOW ...}]` rules are still judged as for a guest, so locking a page individually remains the way to keep it from
agents. The view is a session: a guest session marked as an agent reader, for which `PrivateClusterAccess` waives the
rule. (Changed while planning: a separate check on `AuthorizationManager` would have missed the keyword search inside
`retrieve_context`, which filters by session before the tools' own check runs.)

**A-3. Choosing the view per call.** `KnowledgeMcpInitializer` builds the tool list twice from the same services: once
with the guest gate and once with the agent gate. For each call it picks the list from the key in the transport
context. Tools do not change. A call without a key (address allowlist, unrestricted mode) gets the guest list. If
the agent gate cannot be built, those keys get the guest view and the log says why.

**A-4. Session-start briefing.** `GET /api/briefing` accepts a bearer key that covers `mcp_agent` and applies the same
view. A missing key means today's behaviour; an invalid or too narrow key is refused. The key never becomes a login
session (`ApiKeyRequests.KeyRequest` is the pattern). `clients/claude-code/briefing-hook.sh`, which reads the public
wiki anonymously today, sends `WIKANTIK_API_KEY` when it is set. The key belongs in the user's own environment, never
in the committed `.claude/settings.json` that configures the hook.

**A-5. Caching.** Private text served to a key must not enter a shared cache: the keyed briefing answers
`Cache-Control: private, no-store`.

### Accepted consequences

- What an agent reads goes into session transcripts and to the model provider.
- An agent could copy private facts into a public page or post. Agents whose job is publishing should keep `mcp_read`
  for reading where they can.
- After a rollback to a release without the scope, `mcp_agent` keys read as `UNKNOWN` and are refused. That fails
  safe, but agents lose the knowledge MCP until the release is restored.

## 5. Part B: what is current

### Approaches

| | Approach | Trade-off |
|---|---|---|
| B1 | Only write a note into the old entry | No code, but an agent served a later part of a long entry never sees the note |
| **B2 (chosen)** | The note in the old entry, and retrieval attaches it to anything served from that entry | Small code, one source of truth, visible to people too |
| B3 | A marker in the new entry; a table derives the reverse | Old entries stay untouched, but it needs a table and sync, and a person reading the old entry sees nothing |

### Design

**B-1. The note.** Directly under the heading of the section it concerns, on any page:

```markdown
## SA-86: Wikantik production embeds on inference, in an Ollama of its own

> **Changed by SA-87** (2026-12-26): docker1's embedder is gone; the stand-by is docker2's.
```

`Changed by` means part of the section no longer holds, and the text says which part. `Superseded by` means none of it
holds. The note applies to the section and its sub-sections. The original text stays as it was, so "supersede, never
rewrite" still holds.

**B-2. Attaching it.** When a section is served, its page's notes are looked up by heading path. The parser accepts
CRLF, which production pages use, ignores fenced code, and leaves a malformed note as ordinary text. Notes are cached
per page version. A note already present in the served text is not repeated.

- `assemble_bundle`: a section gains `notes: [...]`, left out when there are none.
- `get_briefing` and the markdown of `/api/briefing`: the note is printed above the section text. A section marked
  `Superseded by` shows only its heading and note. The budget still counts its full text while sections are chosen,
  because the JSON form sends that text; the room saved goes to pinned pages and pointers.

**B-3. Dates.** `assemble_bundle` pages gain `edited` and, when there is one, `verified`. A briefing section heading
shows the same: `(… @ v103, edited 2026-12-27, verified 2026-10-24)`. The computed `confidence` label is not shown: a
page that was never verified counts as `stale`, which would mark most of the wiki.

**B-4. Contracts.** The MCP additions are new optional fields. The JSON of `/api/bundle` and `/api/briefing` does not
change. Both parts bind other repositories, so they get one new decision-log entry (next free number at the time of
writing), linked from `McpIntegration`.

### Content work that goes with it

1. Record Pressroom's return to docker1 (2026-12-08) in a new entry, after checking the live host. Mark SA-45
   `Superseded by` or `Changed by` it, depending on what still holds. Correct SA-47's "the first real move is pending"
   with a note.
2. Add notes for the replacements the index already states:

| Old entry | Changed by | What changed |
|---|---|---|
| SA-5 | SA-34 | the list of product short names |
| SA-20 | SA-36 | the password rotation step |
| SA-26 | SA-28, SA-30, SA-71 | the endpoint name; read-only; one server for all plane tools |
| SA-27 | SA-30, SA-78 | manual submission; the gate for query work |
| SA-32 | SA-33, SA-34 | the `www` twin rule; what `crafter` targets measure |
| SA-34 | SA-46 | where tunnel routes are edited |
| SA-43 | SA-45 | the hosts |
| SA-61 | SA-64 | no public hostname |
| SA-63 | SA-69, SA-70 | which product moves first; the way into the admin console |
| SA-65 | SA-66 | no social sign-in for `internal` |
| SA-86 | SA-87 | the way back |

3. Add the rule to the log's "How to use this page" and to `SimpleAgilityAgentCoordination`: whoever replaces a
   decision adds the note to the old entry in the same edit.

## 6. Testing

Each behaviour starts with a failing test.

- **Scope:** the full matrix of held and required scopes; a non-admin cannot create or rotate `mcp_agent`; the
  migration re-applies as a no-op.
- **Access, for every page-returning knowledge tool:** guest, `mcp_read` and `mcp_agent` against a public page, a
  private-cluster page, a sub-cluster page, and a private-cluster page with its own lock. Also counts, tags, neighbours
  and pointers, which could reveal names.
- **Isolation:** an `mcp_agent` call followed by an `mcp_read` call in the same MCP session, and both at once, never
  share a view.
- **Integration:** real keys against `/knowledge-mcp` and `/api/briefing` in the module that already has an
  `it-private` cluster.
- **Notes:** CRLF, sub-sections, two notes on one section, a note inside a code fence, a malformed note, a later part
  of a long entry, and the briefing's budget.

## 7. Rollout and acceptance

1. Ship A. The owner creates an `mcp_agent` key and puts it in the MCP configuration and the hook's environment.
2. Ship B, then do the content work.
3. Done when, on production:
   - `read_pages` returns `HostDocker2` and `HomeLabFleetAndIngress` with an `mcp_agent` key, and still answers
     `not_found` with an `mcp_read` key;
   - a query for the Pressroom blog-down runbook returns it;
   - an anonymous reader still gets a 404 for all three pages;
   - the Pressroom briefing of 2026-12-27, run again, no longer presents docker2 as the current host;
   - a bundle that returns SA-86 carries the SA-87 note.

## 8. Calls made by the author, for the owner to check

- Pages with their own lock stay hidden from `mcp_agent` keys.
- `mcp_admin` and `all` keys gain the private clusters on the knowledge MCP as soon as A ships.
- The session-start briefing is included in A, because it is the first thing most sessions read.
- Replaced sections are labelled but not ranked lower.
