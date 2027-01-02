# Changelog

All notable changes to Wikantik are recorded here. Format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [2.14.7] - 2027-01-02

- Security: a deploy reports itself (`bin/report-deployment.sh`, WikantikWork's file) only to an `https` address, or to an `http` one inside a private network; to another address the key is not sent and the deploy's last line names the setting (SA-131).
- Added: every run of `bin/run-tests.sh` writes `.runs/<start>/gate.json` beside its log, with every part of the gate, run or not, and why not (SA-141). The summary shows the test count of every module, where it showed one module's.
- Fixed: `bin/run-tests.sh` ended with "ALL PASSED" when it had skipped its integration tests because the WAR lacked a module jar; such a run now fails.

## [2.14.6] - 2027-01-02

- Changed: with `wikantik.ui.designSystem` on, **Edit** and **Rename** of an article stand in the top bar and stay in reach while you scroll. On a phone **Edit** is an icon there and **Rename** stays on the page; **Delete** stays on the page everywhere. The bar also fits windows of 769 to 1280 pixels with these buttons in it.
- Fixed: when the network changed while a page was loading (another Wi-Fi, a VPN), a signed-in reader was shown as a guest until the next load, and the editor opened without the others editing the page. The app now asks again, twice within two seconds.

## [2.14.5] - 2027-01-02

- Security: an address that a credential or a signing key travels to must be `https`, or `http` to a private IP address, to a name without a dot, or to a name ending in `.lan`, `.internal`, `.local` or `.home.arpa`, and must not contain a user name (SA-131). New for `wikantik.sso.oidc.discoveryUri`, `wikantik.sso.staff.discoveryUri` and the token, key and user information addresses their documents name, for `wikantik.sso.saml.identityProviderMetadataPath` when it is an address, for `wikantik.search.embedding.base-url` when an API key is set, and for a Confluence connector's `base_url`. **Before you upgrade:** with another `http` address, such as `http://auth.corp.example`, that sign-in, dense search or connector is off after the upgrade and the log names the setting. Use `https`, the host's IP address, or one of these names.
- Fixed: with `wikantik.ui.designSystem` on, the focus ring of an entry in the menu under the signed-in reader's name is no longer cut off at its left and right edges.

## [2.14.4] - 2027-01-02

- Fixed: with `wikantik.ui.designSystem` on, the menu under the signed-in reader's name no longer scrolls a few pixels sideways (design system 0.3.1).

## [2.14.3] - 2027-01-02

- Security: no log line holds the id of a browser session any more; whoever read one could take the session over. Denied administration requests (`Admin access denied`, field `session=`, formerly `sessionId=`) and debug lines name a session by the first 8 digits of a hash.
- Fixed: a link from another site to the single sign-on callback with `?error=` no longer makes the reader's next sign-in fail once. An error counts as a cancellation only with the `state` of the sign-in under way.

## [2.14.2] - 2027-01-02

- Changed: an access token of an identity provider (a bearer credential that begins with `eyJ`) on `GET /api/pages/{name}` and `GET /api/structure/pages` is answered 401 when this wiki takes none, because `wikantik.serviceTokens.*` is blank or cannot be used. It was ignored, so a program read as a guest and could not tell. An API key and every other credential there are treated as before. An install behind a proxy that passes its users' tokens on to the wiki must stop passing them.
- Security: `wikantik.serviceTokens.keysUri` must be `https`, or `http` inside a private network; `wikantik.serviceTokens.audience` must not be the client ID of a sign-in. Otherwise no access token is taken and the log says why at the start.

## [2.14.1] - 2027-01-02

- Fixed: a search result no longer shows the search engine's own score as a percentage ("2458% match"); the order of the results already says it. The staff sign-in button on `/admin` has room above it.

## [2.14.0] - 2027-01-02

- Added: a program with its own account at the identity provider can read pages with an access token from there instead of an API key, on `GET /api/pages/{name}` and `GET /api/structure/pages` only (SA-125, ICL-12). Off until `wikantik.serviceTokens.issuer` and `.keysUri` are set (`WIKANTIK_SERVICE_TOKENS_*` in the container). What a program may read stands in a record an administrator makes under Administration > API keys (`mcp_read` or `mcp_agent`); without one it is refused. The record may also limit the program to pages of one type (`pageType`, e.g. `runbook`): any other page is a 404 and is not listed. Migration V112.
- Fixed: the Page graph froze the browser while it was laid out (44 s for 1,800 pages on a fast workstation) and then showed "Laying out graph..." for another 15 s, because the layout had ended before the page listened for its end. It is now laid out in short slices by `d3-force` instead of `cytoscape-cose-bilkent`, and shown in about 5 s.

## [2.13.1] - 2027-01-01

- Changed: with `wikantik.ui.designSystem` on, an article takes its type, sizes and widths from version 0.3.0 of the design system instead of the wiki's own copy of them. Muted text, red, green and three callout colours are a little darker in the light theme, and the smaller headings start at a window of 600px, not 768px. With the switch off nothing changes (SA-122).

## [2.13.0] - 2027-01-01

- Changed: `api_called` is written only for a request with an API key that changes something (any method but `GET`, `HEAD` and `OPTIONS`), no longer for reads. `mcp_tool_called` is unchanged (SA-127).
- Added: `wikantik.ui.designSystem` (`WIKANTIK_UI_DESIGN_SYSTEM` in the container), off by default. On, the whole wiki is drawn with the Simple Agility design system; the server writes the switch into every page, so the first paint is right. The running text of an article is in Source Serif 4, everything around it in DM Sans; links are underlined clearly and visited ones are slate blue. Every page then has one top bar (main places, Create, search, mentions, the person's menu), the tree of clusters beside the text and, on a phone, in a drawer. A screen not yet built from the system's controls takes its colours and type (SA-120, SA-122, WikantikOperations §1.19).
- Security: with a staff provider switched on, administrator rights come only from a sign-in through it, for `wikantik.sso.staff.administrationHours` (10) from the moment it asked who the person is, or from a password. The same account signed in as a reader has a reader's rights, and cannot change its email address or delete itself. "Forgot password" mails an administrator no password then, only the address where staff sign in (SA-119).
- Added: staff can sign in through an OpenID Connect provider of their own, such as a second Keycloak realm, at `/sso/staff/login`, while readers go on through the first, and reach the account they read with by its Google id, never by name or address. Signing out ends both sessions, and either provider can end the ones it made (`wikantik.sso.staff.*`, `WIKANTIK_SSO_STAFF_*`; off by default; SA-119).

## [2.12.1] - 2027-01-01

- Added: a page that changed after its design approval leads to the decision (needs `wikantik.attestation.enabled`; DPA-52, WIKIENG-36). For a reader who may edit the page, the banner's work item link reads "Decide on PLAT-3" in the states `changed_since_approval` and `changed_since_built`, and the same link stands above the diff from the approved version and in the editor's notice. It opens the address the approval was recorded with; the wiki calls nothing. An approved or built page keeps the plain work item link.
- Added: an MCP tool call's log event (`mcp_tool_called`, on both MCP endpoints) always has the `trace.id` of the request that made the call, and names the caller from its API key: `caller.kind`, `caller.id`, `caller.name`, `caller.owner`. `caller.kind` is `none` for a call let in by address range or unrestricted mode (SA-114).
- Added: log event `api_called` for each call with an API key to `/tools/*`, `/api/briefing`, `/api/pins/*`, `/api/attestations` and attachments, with the same caller fields, the route, the status and the duration. HTTP Basic calls write none (SA-114).
- Changed: a call to the analytics server made by background work carries a new trace id; before, it carried none.
- Security: only the reverse proxy can say which address a request comes from. `PROXY_ADDRESS` (`-Dwikantik.proxy.address`) names it, by host name or address; the blue/green slots believe their proxy only. In that proxy, `WIKANTIK_TUNNEL_CONNECTOR` names the Cloudflare tunnel connector, the only peer whose `CF-Connecting-IP` counts; everyone else arrives under the address they connect from. Before, any host on the private network could name its own address, and so choose the one that rate limits, address ranges and the audit log saw. A request that somebody else forwarded is never taken for an internal one: `/metrics`, `/api/health`, the address ranges of the MCP and tool servers and the rate limit's exemptions refuse it. Without the settings any private address is still believed; the wiki logs a warning at start, and `bin/bluegreen.sh status` says when `WIKANTIK_TUNNEL_CONNECTOR` is missing. Setting `WIKANTIK_TUNNEL_CONNECTOR` needs the proxy container recreated (WikantikOperations §1.17).
- Added: `wikantik.internal.baseURL` (`WIKANTIK_INTERNAL_BASE_URL` in the container), the wiki's address for programs on its own network. Where it is set, the dialog that shows a new or rotated API key names it, and `/tools/openapi.json` gives it as the server address, whatever address the caller used. Links for people keep the public address. Unset, nothing changes (ICL-04).
- Added: `bin/remote.sh deploy` and `rollback` (and so `bin/deploy-release.sh`) report what they did in production to WikantikWork, when this workstation holds a key for it (SA-88). Without a key they say so in one line. A report never changes the outcome of a deploy. See "Reporting deployments to WikantikWork" in `docs/admin/DockerDeployment.md`.
- Changed: the wiki serves its own fonts. A reader's browser no longer asks Google for them, so Google no longer learns the reader's address and page, and the fonts also show where Google is blocked. They are the same files, so nothing looks different; they come with the page instead of after it. The Content-Security-Policy no longer allows `fonts.googleapis.com` and `fonts.gstatic.com`. The privacy policy says so; on an existing wiki its page `PrivacyPolicy` must be updated by hand (SDS-32).
- Fixed: formulas are drawn in their own fonts when the wiki runs under a context path. The style sheets named font files from the server's root, where they are not.
- Fixed: under a context path, browsers keep the frontend's files as long as they do at the root, and do not keep the page that names them.
- Security: the spam filter and the names of anonymous authors use the connection's address; before, they took the first `X-Forwarded-For` value, which any caller could send.

## [2.12.0] - 2027-01-01

- Added: changing an approved design page is a supported flow (needs `wikantik.attestation.enabled`; decided on WIKIENG-33). The page editor says above the text that a page is approved at version N and that saving a change to the text marks it as changed, or that the text already differs, with a link to the changes. The answer to a save carries the page's `approval` object as it stands after the save, on `PUT` and `PATCH /api/pages/{name}`, the collaborative editor's publish and `update_page`, so an agent that changed approved text learns it at once; the editor says so after saving.
- Added: a save warns (`approval.field`) when the frontmatter of a page that has an attestation carries `approved_version`, `approved_by`, `approved_at` or `approved_how`. Those fields record no approval. The save succeeds; a page without an attestation gets no warning.
- Added: the tool server's `/tools/page/{name}` and `/tools/search_wiki` carry the `approval` object too (decided on WIKIENG-31). The approver, the work item and its link go only to a key that covers `mcp_agent`, which on the tool server is a key of scope `all`.
- Fixed: in the collaborative editor, text typed into a passage that an outside save deletes at the same time no longer lands inside the word before that passage. It happened when the deleted passage ended with the same characters as the text before it, and the typing sat just before those characters; no text was lost, but the typing split a word the page kept. The merge now places such a deletion so the typing lands at the clearest break (found by the full-size fuzz, seed CALM 439342126132440233).
- Fixed: deleting the latest version of a page whose version just below it had been purged no longer loses the page's text. The delete failed half way, after the current file was removed. The newest version that still exists now becomes the current one; when none is left, the page is deleted.
- Changed: withdrawing a design approval also ends the `built` records written under it (decided on WIKIENG-31). Before, such a record went on counting: a page could read `built` over an older approval of another text, and a page whose only approval was withdrawn read `draft` but could still not be deleted. A `built` record now counts, for the state and for delete protection, only while the approval that was in force when it was written is not withdrawn. Nothing is written for it; the record stays in the list. The feature is off by default, so no stored record changes meaning in an installation that has not switched it on.
- Added: the design approval of a page is shown on the remaining surfaces where an agent receives page text or a page descriptor (needs `wikantik.attestation.enabled`; nothing changes for a page without an approval). `read_pages`, `get_page` and `retrieve_context` carry the `approval` object before the text, with the changed requirement identifiers where the text goes with it. `get_briefing` and `/api/briefing` say the state in a line before each section or body and at the end of a pointer line; the JSON form of `/api/briefing` gains `pages: [{slug, canonicalId, approval}]`. `get_page_neighbors`, `list_clusters` with `detail: true`, `/api/pages/by-id` and `/api/structure` carry it on page descriptors. The approver's name, the work item and its link go only to a key that covers `mcp_agent`.
- Fixed: removing a connector together with its pages no longer reports a page as deleted when its delete was refused (the page has a design approval) or failed. The connector is still removed; such a page stays, marked `derived_orphaned: true` like a page kept on purpose, and the answer of `DELETE /admin/connectors/{id}?deletePages=true` names it with the reason in the new member `keptPages`. The admin screen lists the kept pages until the message is dismissed.
- Fixed: the audit log names the administrator who made a change on an admin screen. Entries for policy grants, API keys, user locks and bulk actions, connectors and their credentials, and featured pages were written without an actor for an administrator signed in through the wiki, and an API key issued or revoked there had no `created by` or `revoked by`. Entries written before this release stay as they are.
- Security: a user who must change their password can no longer read data by sending `Accept: text/html` on a `GET`. The forced password change let every such request through, on any address; it now lets through only the addresses that answer with the page shell, as the admin check does since 2.11.13.

## [2.11.13] - 2026-12-31

- Added: API-key scope `attest` for products that record design approvals (migration V109). An `all` key does not satisfy it, and it satisfies no other scope. Only an administrator issues it, on `/admin/apikeys`; self-service refuses it for everyone. The design approval API below requires it.
- Security: an address that is not written as `/admin/...` but that the server reads as one (an encoded letter, a doubled slash, a path parameter) no longer passes the admin check when the request asks for an HTML document. Such a `GET` reached the admin controller without a sign-in and was answered with its data, for example the list of API keys (owners, labels and scopes, never a token) and the audit log. Calls that change something were not affected. After updating, look in the access log for requests to such addresses.
- Added: design approval API, off by default (`wikantik.attestation.enabled`, needs a page store that keeps history). Another product records that a page's text was approved or built, with a key of scope `attest`: `/api/pins` describes a page (version, body hash, requirement sections by identifier, state), checks pins and lists changes; `/api/attestations` records and lists approvals, confirmations and withdrawals. No call returns page text. The state (`draft`, `approved`, `changed_since_approval`, `built`, `changed_since_built`) is on page descriptors, the agent projection, bundles and the page call, and `read_pages` takes `approved: true` for the approved text. A page shows its state in a banner with a link to what changed since. A page or version an approval names cannot be deleted or purged until an administrator releases it under Administration > Attestations (`/admin/attestations`). Migrations V110 and V111. Design: `SimpleAgilityDesignApprovalApi`.
- Fixed: a connector keeps the mapping of a derived page whose delete was refused or failed, counts it as failed, and tries again on the next full sync. Before, the page stayed and the connector forgot it.

## [2.11.12] - 2026-12-30

- Changed: `full: true` on `read_pages` lifts the 45,000-character limit only for a page asked for alone. Agents set it by habit on batches of three to five pages, and every such answer above the limit (53,000 to 126,000 characters) ended up in a file on the agent's side. A batch now always fits, with `truncated: true` and an outline for the pages that were cut.
- Security (development): `ws` 8.23.4 in the frontend's test tools (GHSA-rx28-c24h-x234, GHSA-w7p6-25gg-jppr). It is not part of the shipped wiki.
- Fixed (development): `bin/docker-cleanup.sh`, which every `bin/run-tests.sh` runs first, now removes what a killed `bin/compat-check.sh`, `bin/backup/verify-restore.sh` or `bin/e2e/bluegreen-e2e.sh` left; before, their containers kept running, and the blue/green scratch folder made the next `mvn clean` fail. Its search for orphaned database volumes had matched nothing of ours since PostgreSQL 18 and could only have matched another project's; it now removes just the empty volumes our in-memory databases leave.

## [2.11.11] - 2026-12-30

- Fixed: `sparql_query` with `format: "compact"` works in clients that validate answers, such as Claude Code, which refused every one. The rows were also sent as `structuredContent`, where MCP allows only an object, not an array. They now come as text only; the text itself is unchanged.

## [2.11.10] - 2026-12-29

- Changed: `list_pages_by_filter` keeps an answer below 45,000 characters, like `read_pages`. A larger list is cut there, about 80 pages, with `truncated: true` and the `nextCursor` that continues it. The default call (100 pages) had grown to 51,799 characters, more than a coding agent's client shows.

## [2.11.9] - 2026-12-29

- Changed: `read_pages` and `retrieve_context` keep an answer below 45,000 characters, the size a coding agent's client still shows the agent; 12 of 113 answers in three weeks were larger and went to a file instead. In `read_pages` the smallest pages come whole, and a page that does not fit comes with `truncated: true`, its beginning, `totalChars` and an `outline` whose headings can be passed back as `heading`. `full: true` returns everything as before. In `retrieve_context` the chunks of the lower-ranked pages lose their text and keep their heading paths.
- Changed: a briefing whose sections hardly match the prompt (coverage `weak`) gives up to 3 links under "Nearest matches" instead of the text of those sections, as `assemble_bundle` does. In JSON they are items with the new origin `nearest`. A section the prompt names, by page name or identifier, is still delivered.

## [2.11.8] - 2026-12-29

- Knowledge search finds a page by its name. A query with the exact name of a page (`HostDocker2 ports`) returns that page first (`assemble_bundle` and `/api/bundle`, hybrid and lexical mode), and weak similarity no longer withholds it. Before, 38 of the 45 page names agents used most did not bring their own page up first, and 10 did not bring it up at all.
- Fixed: `list_pages_by_filter` says when it did not return every matching page. An answer cut at `limit` (default 100) now carries `truncated: true` and a `nextCursor` to pass back as `cursor`; before, `count: 100` looked like the whole list.
- Fixed: `retrieve_context` returns as many pages as asked for when some of the best matches are hidden from the caller. Hidden pages used up places of `maxPages`.

## [2.11.7] - 2026-12-29

- Changed: `assemble_bundle` and `/api/bundle` serve each section whole, not only the passage that matched, so a table comes with its explanation and a procedure with all its steps. A section above 1000 tokens is still served in part and says so with `truncated: true`. In a trial of 78 questions on the production wiki, sections holding a table, numbered steps or code came whole in 172 of 180 cases, up from 63, for answers about 40% longer. `citation.spanSha256` covers the text served. `wikantik.bundle.expand.enabled = false` restores the old behaviour. Session briefings are unchanged.

## [2.11.6] - 2026-12-29

- Knowledge search finds a record by its identifier. A query such as `SA-92` or `CVE-2026-1234` returns first the section whose heading starts with it (`assemble_bundle` and `/api/bundle`, hybrid and lexical mode), and weak similarity no longer withholds it. `read_pages` accepts a heading's start (`SA-92`) when only one heading on the page has it.
- Documentation: the README explains how to connect a coding agent. The `wiki-context` agent skill no longer names tools that were removed with the Knowledge Graph (`traverse`, `query_nodes`), and it now says when to read a whole page, how to look up an identifier and how to use change notes.

## [2.11.5] - 2026-12-29

- Security: the REST endpoints that read a page by name (`/api/pages`, history, diff, links, attachments, comment threads) answer for a page of a private cluster exactly as for a page that does not exist. They answered 403, which confirmed the name to anyone who guessed it. A page closed by its own `[{ALLOW ...}]` rule keeps the 403, and so do writes.

## [2.11.4] - 2026-12-28

- Added: API-key scope `mcp_agent` for coding agents (migration V108). It reads what `mcp_read` reads plus the pages of private clusters, on the knowledge MCP and, as a bearer token, on `/api/briefing`. It can edit nothing, and a page with its own `[{ALLOW ...}]` rule stays hidden from it. Only administrators can issue one.
- Changed: `mcp_admin` and `all` keys now read private clusters on the knowledge MCP too; before, every caller there was a guest.
- Changed: `/api/briefing` refuses a bearer token that is unknown, revoked or too narrow (401, 403). It used to ignore the header.
- Added: change notes. `> **Changed by <reference>** ...` or `> **Superseded by <reference>** ...` directly under a heading is shown with everything `assemble_bundle` and the markdown briefing serve from that section and its sub-sections. Both also show when a page was last edited and verified.
- Added: the session-start hooks in `clients/` take an API key in `WIKANTIK_API_KEY`.

## [2.11.3] - 2026-12-26

- Security: libraries updated for published vulnerabilities: OWASP Java HTML Sanitizer 20261223.1 (a page with many unclosed `svg` tags could hold a request for many seconds), ROME 2.1.2 (the same for a crafted feed in a feed connector), dd-plist 1.32.0 (the same for a crafted file given to document ingest), Apache Tika 4.3.0 (CVE-2026-149058, only with Tesseract installed) and Jackson 2.23.1 and 3.3.1 (CVE-2026-142546, -142547, -142548, -150521).
- Security: the Docker image installs Ubuntu's pending security updates when it is built and no longer contains `pebble`, which nothing used. The backup container uses the newest build of `postgres:19.0-alpine`.
- Changed: the bundled privacy policy page describes the shared sign-in service as in use since 2026-12-25; it was announced as a coming change.
- Fixed: links in a Mermaid or PlantUML diagram inside a list item could be missing from "What links here" when the list followed a quote or the diagram sat in a nested item numbered other than 1.

## [2.11.2] - 2026-12-25

- Fixed: with Keycloak as the identity provider, signing out after an idle hour or a restart of the wiki asked "Do you want to log out?", and a reader who left that page was signed in again by the next click on the sign-in button. The remember-me record now keeps the ID token of the sign-in (migration V107; not with Google directly), so the sign-out goes through at once. People who are signed in during the upgrade may see the question once more, for up to 12 hours.
- Fixed: a table with a very long name or address in a cell ran underneath "On this page" at the right of the page. Such a name now breaks inside its cell, and a table that is still too wide scrolls sideways within the article.
- Changed: the bundled privacy policy page announces the shared sign-in service and says that Google sign-in sets the "stay signed in" cookie too, for 12 hours.

## [2.11.1] - 2026-12-24

- Fixed: the generated HTTP API and configuration reference pages showed only part of their text (40 of 94 endpoints, 10 of 50 headings), because a description that mentions an HTML tag or wiki syntax was read as such. It also logged a warning for a plugin `canonical_id` on every view.
- Changed: three log warnings that asked for no action are gone: a long table row split for search, the evaluation thresholds when no evaluation is scheduled, and MCP tools reported as missing from the instructions although they are described there.
- Fixed: when two mails were sent at the same moment right after a start, one could fail for want of a sender address. This needed a mail session from JNDI without a sender of its own.
- Fixed: a saved page listing that is valid JSON but incomplete stopped a standby's catch-up; it now starts from the boot listing with a warning, as for any unreadable file.

## [2.11.0] - 2026-12-24

- Changed for developers: the engine's services are Spring beans, so a class that Spring creates can take `Engine`, `PageManager` and others in its constructor. `getManager` and `setManager` work as before (ADR-0013).
- Changed for developers: the REST, SCIM, feed, attachment and health endpoints are Spring MVC controllers. An endpoint names its URLs on its class and is registered in `com.wikantik.boot.WikiControllers`; URLs and answers are as before.
- Changed for developers: sign-in, access, CSRF and response-header filters run in Spring Security filter chains (`SecurityConfig`), with the same rules, order and answers. Code can read the signed-in reader from Spring's `SecurityContextHolder`.
- Changed: single sign-on uses Spring Security instead of pac4j (ADR-0015). Settings, addresses, the requests a provider receives and the checks of its answers are the same, but for a few rare cases that the ADR lists, so nothing has to be registered again. People who add SAML to the WAR themselves (it is not packaged) need `spring-security-saml2-service-provider` instead of `pac4j-saml`.

## [2.10.0] - 2026-12-23

- **Breaking, for people who put `Wikantik.war` into their own Tomcat:** that is no longer supported. The wiki is now a Spring Boot application with an embedded Tomcat, started with `bin/wikantik-run.sh APP CONF_DIR` on JDK 25. **Upgrade step:** move your settings files out of Tomcat's `lib/` into a folder of their own and give the database as `POSTGRES_*` environment variables instead of a context XML. See `docs/admin/GettingStartedGuide.md`.
- Changed: URLs, the REST API, MCP, settings file names and keys, and the database schema are as before. With Docker, the environment variables, ports, volumes, the `migrate` and `contract-check` commands and blue/green are unchanged.
- **Upgrade step for operators who reach into the container:** the application is in `/opt/wikantik/app`, the generated settings in `/opt/wikantik/conf`, and the access log in `/opt/wikantik/logs/access.<date>.log` (was `/usr/local/tomcat/logs`). The start command is `/opt/wikantik/wikantik-run.sh` instead of `catalina.sh run`. `CATALINA_OPTS` and `JAVA_OPTS` are still read.
- Changed: the container refuses to start when only one of `-Dwikantik.ha.mode=lease` and `-Dwikantik.ha.holderId` is set.
- Changed: Tomcat's own log lines are in the ECS JSON on stdout. They were plain text on stderr.
- Changed: the container no longer writes the database password into a Tomcat context file.
- Added: `POSTGRES_POOL_MAX_TOTAL` (90), `POSTGRES_POOL_MAX_IDLE` (30) and `POSTGRES_URL_OPTIONS`, for example `sslmode=verify-full`, so the container can check the database server's certificate too.
- Security: the forced password change at first login refuses the password already in use. It accepted `admin123` again.
- Changed: when the port is taken, the wiki exits with code 1 before it opens its data. It used to run on without a port.
- Removed: container-managed sign-in and roles, which needed an edited `web.xml`.
- Changed for developers: `web.xml` and the module `wikantik-tomcat-listener` are gone. Servlets and filters are registered in `com.wikantik.boot` and listed in `wikantik-war/src/main/surface/container-surface.json`, which a test compares. The local wiki runs from `run/` instead of `tomcat/tomcat-11` (`bin/deploy-local.sh`, `bin/redeploy.sh`, `bin/local-app.sh`; `--upgrade-tomcat` is gone). Integration tests start the wiki without Cargo. Tomcat, Spring and the PostgreSQL driver versions are set only in the root `pom.xml` (ADR-0012).

## [2.9.26] - 2026-12-23

- Added: signing out at another site that shares the identity provider also signs the reader out of the wiki, in that browser, and no remember-me cookie brings them back. The provider calls the new `POST /sso/backchannel` (OpenID Connect Back-Channel Logout). It has no effect with Google used directly. **Upgrade step for Keycloak:** set the client's backchannel logout URL to `wikantik.baseURL` + `/sso/backchannel`, with the session id required.
- Changed: internal cleanup, no change for readers or editors: the page editor component is split into hooks and smaller components, and unused Java and frontend helpers are removed.

## [2.9.25] - 2026-12-22

- Added: sign-in through a broker such as Keycloak in front of Google. `wikantik.sso.oidc.idpHint` sends readers straight to the provider, and `wikantik.sso.accountLinkClaim` finds the accounts they already have (migration V105, table `sso_identity`). Both are blank by default. See `docs/admin/SingleSignOn.md`.
- Added: signing out also ends the session at an OpenID Connect provider that supports it; `POST /api/auth/logout` and account deletion then answer with `signOutUrl`. **Upgrade step for Keycloak and similar providers:** register `wikantik.baseURL` + `/` as a post-logout redirect URI, or the provider shows an error page after signing out. Google is not affected.
- Changed: an OpenID Connect sign-in is recognised by issuer and subject once it has succeeded, so a reader whose email address changed at the provider keeps their account.
- Changed: when the wiki declines a sign-in the provider accepted, the login page says why and offers another account. It used to leave the reader signed out without a message. When the provider is down, the login page says so instead of sending the reader to an error page.
- Changed: OpenID Connect requests always use PKCE with `S256`.
- Fixed: an SSO sign-in whose account could not be created, for example because the login name belonged to a deleted account, was let in without an account. It is refused now, and so is a sign-in during a database error.
- Fixed: when the wiki refused an SSO sign-in, an older remember-me cookie in the same browser could sign its owner in instead.
- Fixed: signing out of the wiki also cleared the cookies of every other site on the same registered domain, which signed the person out there. It now clears only what the wiki itself stored.
- Fixed: one account row with unreadable attributes made the admin user list fail.
- Changed: when the knowledge MCP can't create its guest session at startup, it hides every page until the restart that fixes it. It used to show all pages, restricted ones included.
- Changed: security reports can be sent through GitHub's private vulnerability reporting, as well as by email.
- Removed: the setting `wikantik.storeUserName`, which had no effect, and the field `relation_issue_count` with its conflict kind `RELATION_ISSUE` in `/admin/page-graph/conflicts`, which was always 0.
- Removed: unused code, including `SecurityVerifier` and its helpers, `InsightsMetrics` and six methods of the frontend's API client.

## [2.9.24] - 2026-12-21

- Fixed: an image or file link to a page's own attachment, `![alt](file.png)` or `[text](file.pdf)`, was recorded as a link to a page of that name. `get_broken_links` and `verify_pages` reported it as broken, and `get_orphaned_pages` listed the attachment as an orphan. The first start after the upgrade rescans every page once.
- Fixed: removing the last member of a group on the admin screen or through SCIM answered success and changed nothing, so that person kept the group's access. The group is now emptied. The Admin group still can't be emptied.
- Fixed: a connector whose listing was cut off by `max_files` or `max_pages`, or that met one unreadable file, treated the missing items as deleted at the source and removed their pages. Such a run now removes nothing and shows the new status `incomplete`; a run that read nothing shows `failed` instead of `ok`.
- Fixed: a SCIM PUT or PATCH that changed a profile together with its active state dropped the profile changes. Malformed SCIM bodies get a 400 with a SCIM error instead of a server error, and a list never returns more than the advertised 1,000 resources.
- Fixed: a timed account lock ended at 00:00 of its last day, so a lock ending the same day had no effect. It now ends at its exact time.
- Fixed: when moving a page's attachments failed half-way, the only complete copy could be deleted. Every file now stays in one place or the other.
- Fixed: a metadata PATCH, the frontmatter backfill and a cluster rename could overwrite an edit saved at the same moment. PATCH applies itself again to the new text; the other two report the page for a retry.
- Fixed: the page editor could show page A's text while editing page B when answers arrived out of order, or replace typed text with a late answer.
- Fixed: a frontmatter field without a value, such as `summary:`, made the page lose its other metadata and made saving fail.
- Fixed: renaming a Markdown page turned its `.md` file into `.txt`.
- Fixed: the audit log names the user or agent who deleted a page, instead of "system", and session expiry is recorded. Two agents writing at the same time are no longer credited with each other's edits.
- Fixed: the frontmatter validator told callers whether a page they may not view exists. The knowledge MCP's `list_pages_by_filter` counts only visible pages towards `limit`.
- Fixed: admin user, group and policy calls answer 500 when the database fails; they used to say 404 or 409. Deleting a group that does not exist answers 404 instead of 400.
- Fixed: a failed group save could leave the membership in memory different from the database. `get_wiki_stats` counts match the lists they summarise. An expired login during an upload, rename or import leads to the login page. Page names with long numbers sort without an error.
- Fixed: a database password containing `&`, `<` or `"` no longer breaks the container's `ROOT.xml`, and `bin/deploy-local.sh` accepts passwords containing `|`, `&` or `\`.
- Fixed: `bin/deploy-local.sh` reads every option and refuses unknown ones; `bin/redeploy.sh` stops before touching Tomcat when `ROOT.xml` is missing; `bin/remote.sh deploy` refuses a health timeout that is not a number; `bin/dr-restore.sh` no longer ends without a message when the target name does not resolve. `bin/mcp_call.sh` and `bin/trigger-rebuild-indexes.sh` now need `jq`.
- Security: updated `parse5` to 8.1.1 (GHSA-wp8c-jm64-5g84, denial of service).
- Changed: a quality pass over the whole code base: documentation that matches the code, clearer names, better protected shared state. The README, security policy, contributor and admin guides and the marketing site were checked against the code. The marketing site also has new icons, section lists and a readable header.

## [2.9.23] - 2026-12-19

- Housekeeping only; the running application is unchanged from 2.9.22:
  - The last work-module guard tests are gone (`wka_` bearer handling, the sidebar `/work` link), and a CSRF test no longer uses `/work` as its near-miss path.
  - Build-only `semver` raised to 6.3.2 / 7.8.6 (GHSA-rfgr-cjwv-66j6); the `pg-upgrade` script test reads the runbook section number instead of hard-coding it.

## [2.9.22] - 2026-12-19

- Housekeeping only; the running application is unchanged from 2.9.21:
  - The last traces of the removed work module are gone: its guard tests, old plans and specs, and the documentation and marketing lines that still mentioned it. Migrations V074–V099 and V104 stay as applied.
  - `bin/run-tests.sh` runs narrower by default so the workstation stays usable: 3 modules at once, 4 test JVMs per forking module (each told 2 CPUs), 8 vitest workers, a 3-wide IT phase, at nice 10. `UNIT_PARALLELISM`, `UNIT_FORKS`, `UNIT_FORK_CPUS`, `VITEST_WORKERS` and `GATE_NICE` override it. CI is unaffected.

## [2.9.21] - 2026-12-19

- Faster under load (profiling campaign of 2026-12-18). The API shapes are unchanged; dense retrieval results can differ slightly from 2.9.20 (see below):
  - Dense retrieval: the `lucene-hnsw` index is memory-mapped from the work volume instead of held on the heap, kept to one segment, and resolves hits from numeric docvalues; saves no longer wait on a reload, and a standby's promotion applies only the changed chunks instead of reloading.
  - Search and `retrieve_context` read a bounded window of lexical results instead of the whole list, looking up only the pages the dense pass promotes from beyond it.
  - Promotion re-indexes only the pages changed since the standby's last rebuild and skips the structural re-parse when it can vouch for the index.
  - Readers never wait for the "related pages" refresh or the reference snapshot; the admin index-status, search-visibility and full-corpus scan results are cached (the page scans are dropped on any page change).
  - HTTP Basic: password verifications in steady use are refreshed in the background (on a dedicated thread), so no request waits on bcrypt.
  - Quieter logs: `Search: query=…` is DEBUG; embedding write failures no longer log the batch SQL, and the delete-race case (SQL state 23503) is one INFO line; the Tomcat TLD scan is off.
- Operators must know:
  - Search and bundle results are not byte-identical to 2.9.20. On a production clone, 100 real queries gave the same top result in 91 (`/api/search`) and 95 (bundles) cases; most differences are one result of ten, or the same results in another order. The single-segment dense index is the likely cause; it is not proven, and retrieval quality was not re-evaluated.
  - An anonymous page view no longer opens a server session or receives a `JSESSIONID` cookie (reading preferences no longer creates one). Login, the attachment servlet and SSO still open sessions.
  - The work volume now holds the dense index under `<wikantik.workDir>/dense-hnsw/` (with the default `lucene-hnsw` backend). It is disposable, swept and rebuilt at every start, and needs disk headroom of about 3× the index while a reload or merge runs; the work directory must be a real disk, not tmpfs. See WikantikOperations §1.2.
  - A Basic-auth request without a session cookie gets no session cookie and holds no server session. A Basic client that keeps a cookie jar therefore now logs in on every request and writes one `login.ok` audit row per request. The SecurityLog `LOGIN_AUTHENTICATED` line for such logins is DEBUG, and they produce no `SESSION_EXPIRED` line.
  - The proxy (Caddy) access log no longer carries response headers, nor request headers other than `User-Agent`, `Referer`, `Cf-Ipcountry`, `Cf-Ray` and `X-Request-Id`; the SA-41 fields jakemon reads are unchanged.

## [2.9.20] - 2026-12-18

- Removed: work management (now the separate product WikantikWork, SA-61). `/api/work/*`, `/work-mcp`, the `work` key scope, `wka_` tokens and the `wikantik.work.*` settings are gone, and the `work_*` tables are dropped.

## [2.9.19] - 2026-12-15

- Bundle coverage: the `partial` threshold default (`wikantik.bundle.coverage.partial_similarity`) is 0.53, was 0.40, calibrated on the production corpus; a bundle whose best section scores below it is `weak` (MCP `assemble_bundle` then returns pointers only).

## [2.9.18] - 2026-12-14

- Knowledge MCP search repairs (design `docs/superpowers/specs/2026-12-14-knowledge-mcp-search-repairs-design.md`; SA-58, SA-59). The REST `/api/search`, `/api/bundle` and `/api/briefing` shapes are unchanged.
  - `assemble_bundle` is gated on coverage: up to 6 sections at `strong` or `unknown`, 3 at `partial`, and at `weak` no sections but up to 3 `nearest` `{slug, heading}` pointers (`includeWeak: true` returns the sections anyway). An explicit `maxSections` replaces the 6 and the 3. A withheld bundle logs 0 results, so the content-gap loop sees the topic.
  - `assemble_bundle` answers `{query, coverage: {confidence, topSimilarity}, pages: [{slug, version, title, sections: [{heading, score, text}]}]}`, as text only (no `structuredContent`). `canonicalId`, `url` and the span hash return with `cite: "full"`. A `hint` names a page that supplies at least half the sections. Carriage returns are stripped from section text.
  - Coverage describes what was returned: `topSimilarity` is the best returned, viewable section's cosine, a section's `score` is its best chunk's, a bundle limited by `maxSections` can be `strong`, and `mode=lexical` reports `unknown`.
  - `retrieve_context` answers `{query, pages, coverage: {pageCount, topSimilarity, confidence}}`: `score` is `1/rank`, `totalMatched` is gone, and a page with no supporting chunk is left out.
  - `get_briefing` markdown (and `/api/briefing?format=md`) fits its `budget`, counted on the rendered text; the briefing log records what was served.
  - MCP JSON no longer HTML-escapes `=`, `<`, `>`, `&` and `'` (every MCP tool except `get_page_for_agent`).
- Bundle ranking options, all off by default (each is to be switched on only after a harness run on the production corpus; recipes in `eval/bundle-corpus/baseline-notes.md`): rerank stages `nav-demote` and `page-cap` (`wikantik.bundle.rerank.page_cap.max`), whole-section expansion (`wikantik.bundle.expand.*`), short-query fusion weights (`wikantik.bundle.bm25.short_query.*`) and a cluster pre-filter for `assemble_bundle` `clusters` (`wikantik.bundle.cluster_prefilter.enabled`).
- Bundle eval: extra corpora (`wikantik.bundle.eval.extra_corpora`; external, absent-topic and identifier questions), recall@6, tokens per gold hit, per-category recall and a suggested `partial` threshold in the `bundle-eval figures:` log line.

## [2.9.17] - 2026-12-12

- Knowledge MCP, agent ergonomics (design `docs/superpowers/specs/2026-12-12-agent-mcp-ergonomics-design.md`). The REST `/api/bundle` and `/api/briefing` shapes are unchanged.
  - `assemble_bundle`: each section's text is sent once (`citation` keeps `version` and `spanSha256`; `span` only when it differs from `text`). New `maxSections` (1 to 12) and `clusters` (the bundle is cut to those clusters, reports `scope.outOfScopeDropped`, and computes its confidence from the sections returned; an unknown cluster is an error).
  - `list_clusters`: entries are `{name, hub, title, articleCount, updatedAt}` and every cluster comes back in one call; `detail: true` restores the full `hubPage` descriptor, 50 per page.
  - `read_pages`: optional `heading` returns one section (sub-sections included); a heading that is not found lists the page's headings.
  - `get_briefing` without `clusters` or `pins` names the clusters the prompt matched and uses a 2000-token budget unless `budget` is given.
  - `get_page` and `get_page_for_agent` descriptions say they return metadata, and point to `read_pages` for the body.
  - `retrieve_context` no longer returns nothing for a query containing Lucene syntax such as `/`.
- Chunker: a short caption stays in the chunk of the code block or list it introduces; a trailing sentence stays in its own section; a fragment-only section carries its heading when it merges forward; overlap starts only at a paragraph break or sentence end and never carries fenced code or a table row. Takes effect for a page when it is next chunked: run a content-index rebuild to apply it to the whole wiki.
- Collaborative editing: a title, summary or tag edit made just before "Continue editing" after a resync is no longer lost. If its 400 ms send delay ran out while the editor was reconnecting, the edit was dropped without a message; it is now carried to the new session and offered in the recovery panel when someone else changed the same field.
- New generated wiki page `WikantikHttpApiReference`: every `/api/` and `/tools/` endpoint (94) with auth, rate tier, parameters, response fields, errors and examples, one heading per endpoint. `bin/api-reference.sh --write` regenerates it from `docs/api-reference/catalogue/*.json`; a web.xml `/api/` or `/tools/` pattern without a catalogue entry or an exclusion fails the build. `/api/work/*` is not catalogued.

## [2.9.16] - 2026-12-12

- Featured pages (design `docs/superpowers/specs/2026-12-11-front-page-plain-markdown-and-featured-design.md`, Part 2): the `[{FeaturedPages}]` plugin lists the curated pages (optional `max`), public `GET /api/featured` returns them, and an Admin sets the list with `PUT /admin/featured` or the admin MCP `set_featured_curation` / `get_featured_curation` (curated, engagement or curated-then-engagement). Only anonymous-viewable, non-system, non-draft pages are listed; titles and summaries render as plain text; the page's shell ETag follows the selection.

## [2.9.15] - 2026-12-12

- Front page (design `docs/superpowers/specs/2026-12-11-front-page-plain-markdown-and-featured-design.md`, Part 1): `Main` is an ordinary Markdown page, no longer generated. The `GenerateMainPageCli` generator, `Main.pins.yaml` and their tests are removed.
  - Only an Admin may write `Main`: new setting `wikantik.systemPages.adminEditOnly` (default `Main`). Edit, upload, modify, rename and delete are refused to everyone else on every surface; viewing, commenting and link rewrites by a rename are unchanged.
  - Agents edit it with the admin MCP `update_page`: `wikantik.systemPages.mcpEditable` now defaults to `About,Main`. System-page refusal hints no longer suggest `pages-push`.
  - REST refuses to delete or rename a system page, for everyone (409), as MCP already did: page DELETE, rename and the admin bulk delete.
  - The front page now leads with "Featured Technical Deep Dives"; the platform section moved to the end.
- Page store (BH-A1): a page file that exists but cannot be read (permissions, I/O error) is now an error, not "page missing". A save over such a page fails and leaves its text alone; on the non-versioning file provider it used to replace text nobody could read. Its access rules fail closed (the page locks) instead of reading as none. A page rename whose file, properties or version history cannot be moved now fails and puts the page back, instead of logging and carrying on. Start-up search indexing and the reference scan skip an unreadable page with a warning rather than failing.
- Obsidian export (BH-A5): two attachments whose names differ only in characters the export replaces no longer collide; the second gets `~2` before its extension and links point at the file written (before, the download was truncated with "duplicate zip entry").
- Import and cluster rename (BH-A16): a page that was stored but whose post-save handling failed now counts as saved, with a `post_save_failed` warning, instead of a failure; a retried import no longer refuses it as "already exists". The warning carries the same generic text as REST and MCP saves.
- Agent page outline (BH-A8): a code fence indented 1–3 spaces is recognised, so `##` lines inside it are no longer listed as headings.
- Agent page outline (BH-A23): a heading indented 1–3 spaces is now listed; 4 or more is still code.
- Diagrams (BH-A12): a mermaid or PlantUML fence containing a control character, a lone surrogate or a Unicode noncharacter is drawn instead of shown as source; a tampered fence token is still refused.
- Mentions (BH-A14): frontmatter detection for unlinked mentions now uses the page parser's rule, so a `---` line with trailing blanks no longer opens or closes frontmatter.
- SPARQL (BH-A6, BH-A21): a query that parses but cannot be built now answers 400 "invalid SPARQL query" instead of a container error page; MCP `sparql_query` failures return the fixed text "query execution failed", as the public endpoint does, with the cause logged.
- Ontology settings (BH-A15): a boolean setting that is neither `true` nor `false` (say `ture`) logs a warning and uses its default instead of silently meaning false.
- Obsidian import (BH-A10): another user's import job answers 404 like an unknown id, not 403.
- Admin MCP (BH-A17): `update_page` refuses a null metadata value with the same message as `write_pages`.
- MCP (BH-A18): the protocol guard parses each request body once instead of up to three times.
- Diagram links in page references (BH-A11): the fence scanner counts a tab as indent to the next multiple of 4 columns, and a blank line inside a list-item fence is empty, as the renderer does. A block quote inside a list item is still not modelled (backlog).
- MCP tool descriptions (BH-A20) state the validation tightened in 2.9.14: the `list_pages_by_filter` type list, `retrieve_context` filter keys, `verify_pages` check names, whitespace in new page names, and the plain link `upload_attachment` returns for a non-image.

## [2.9.14] - 2026-12-11

- Bug hunt (base 2.9.13): mutation testing (PIT over the wikantik-main packages not scored before and the whole of wikantik-rest), SpotBugs/find-sec-bugs, PMD, a browser pass over the UI, REST and MCP probing, and logic review. About 155 defect fixes, each with a test that failed first; no features. What it found and did not fix: `docs/superpowers/bughunt-2026-12-10-backlog.md`.
  - Rendering: a deeply nested page (`> > > …`, `1. 1. …`) no longer overflows the stack. On 2.9.13 one such page broke `/api/recent-articles` for everyone. Pages too deep to render show as preformatted text; access rules are read separately and stay enforced. `$$` math detection, the YouTube, plugin-link and inline-code scanners, and the wiki-to-Markdown converter are linear-time. The diagram fence scanner now agrees with Flexmark about which fences exist, so diagram links in page references are right. A long `----…` line no longer overflows the stack. Inline image link text can no longer inject HTML attributes.
  - Rename: rewrites only link targets, titled links and reference definitions, never link-text substrings. A titled Markdown link is an edge to its page. Old rename damage may still be in pages (backlog BH-D3).
  - REST: about 30 server-error responses no longer echo internal exception messages; the detail is logged. Validation tightened: metadata shapes, `expectedVersion`, booleans, NUL bytes, `since`, recent-articles bounds, attachment `Content-Disposition` names and sizes over 2 GiB. A CSRF refusal answers JSON 403. PATCH answers 422 with the reason for frontmatter and content validation, as PUT does.
  - MCP: error-message sanitising is no longer open to ReDoS. A write that overflows the stack still answers. Stack traces are gone from protocol 400/404. Non-object arguments are refused. A page stored but failing post-save handling reports success with a `post_save_failed` warning in `write_pages`, `update_page` and `mark_page_verified`. Stricter slug, metadata, `canonical_id`, filter and check-name validation (see BH-A20). Only `StackOverflowError` becomes a tool reply; other `Error`s propagate.
  - Plugins: Search `max`, InsertPage negative `maxlength` and its recursion marker, the Image plugin's escape-once, and JDBCPlugin `maxresults` (now `setMaxRows`).
  - Page Graph: taxonomy conflicts refresh without a rebuild; cluster rename pages through members; edge ids no longer collide on the separator.
  - Citations: `cite://` anchors use the heading slug; a lone `%` or `+` no longer breaks the page's citation sync; `#` lines inside fences are not headings (citations and the headings outline both honour `~~~` and fence closer rules).
  - Export/import: `+` and `%` in links survive Obsidian export; colliding names no longer truncate the zip; an import never overwrites a page created mid-job.
  - Other: the sitemap percent-encodes image URLs. An id-less connector key no longer fails the connectors boot step. Trailing spaces in ontology properties no longer disable it or fail boot. Null page dates no longer break sorting. A transient database error can no longer overwrite an assigned page owner. Mentions on a page starting `---text` are found. Diff limit overflow and attachment version deletion are fixed.
  - Frontend: the show-once API key survives a backdrop click. Drafts are per page. New-article dates are local. Comboboxes ignore stale answers. A slow page load no longer clears the next page's draft. Reading time, clipboard copy and recent searches are fixed. Several UI states (labels, error banners, page titles, the graph legend) and contrast are fixed.

## [2.9.13] - 2026-12-10

- Design: library leverage pass, stage 3a (spec `docs/superpowers/specs/2026-12-10-library-leverage-pass-stage3-design.md`; plan `docs/superpowers/plans/2026-12-10-library-leverage-stage3a.md`). The wiki-page side of the frontend fetches through TanStack Query modules in `src/queries/` (pages, search, comments, mentions, profile, capabilities, attachments, admin); `useApi`, `usePaginatedQuery`, the hover-preview LRU, `clearPreviewCache`, the tag-suggestion promise singleton and the admin `setInterval` pollers are deleted. A boundary test (`src/queries/queriesBoundary.test.js`) fails on any API import outside `src/queries/` beyond its allow-lists, which only shrink.
  - The signed-in identity's first resolution no longer resets the cache (it used to refetch the page a signed-in reader had just loaded); a real sign-in or sign-out still resets it, except capabilities. The server-supplied page is shown once: after a sign-out the previous viewer's page is not put back on screen.
  - After a save, rename or delete, the page view opens from its loading state, never from the pre-edit copy.
  - Marking a mention read (or all read) now also updates the sidebar's unread badge.
  - Admin pollers keep their intervals and stop conditions and pause while the tab is hidden.
  - Fix: the content-embeddings back-fill status poll stopped only on completion; it now also stops when you leave the tab.
  - Fix: a slow attachment list for one page could overwrite the next page's list in the editor; a slow comment-thread or backlinks answer could show under the wrong page. Each is keyed by page now.
  - Fix: the sidebar's recent changes, the attachment list and the change-notes panel could update after their component was gone.

- Fix: `bin/remote.sh deploy` and `bootstrap` ship the compose files without `rsync --update`, so a newer host copy can no longer keep the previous release's image pins. `pg-upgrade` and `pg-rollback` hints: ignore restore.sh's "next step", retag `wikantik:latest` after a by-hand start, and remove `docker-compose.yml.pg-upgrade` before redeploying; a completed rollback is "nothing to do". Rehearsal results in `docs/admin/WikantikOperations.md` section 1.27.

## [2.9.12] - 2026-12-10

- PostgreSQL 19.0 (published 2026-11-19; pgvector held at 0.8.7, so the db image is `pgvector/pgvector:0.8.7-pg19`; backup sidecar `postgres:19.0-alpine`; data volume key `pgdata19`). The restore drill is strict about what it restores. New `bin/remote.sh pg-upgrade` (dump and restore onto a new volume, counts and roles verified, old volume kept) and `pg-rollback REF`. Both are for blue/green hosts and refuse a single-topology one. WARNING: on a single-topology host holding data, run no plain `up -d` between deploying this release and the cutover: it recreates `db` on the new, empty `pgdata19` volume. Switch such a host to blue/green first and follow `docs/admin/WikantikOperations.md` section 1.27.

## [2.9.11] - 2026-12-10

- Design: library leverage pass, stage 2 (spec `docs/superpowers/specs/2026-12-10-library-leverage-pass-stage2-design.md`; the owner waived the two-week rule for its two dependencies).
  - Frontend: TanStack Query 5.108.7. The admin pages' `useAdminResource` is a small adapter over `useQuery`; its hand-written abort, race and loading code is gone. Returning to an admin page within five minutes shows its last data at once and refreshes it. The query cache is reset whenever the signed-in identity changes, so one person's admin data never reaches the next.
  - SSO: pac4j 6.7.1 (from 6.6.1; oauth2-oidc-sdk 11.39, nimbus-jose-jwt 10.11 transitive). No code change.

## [2.9.10] - 2026-12-10

- Design: library leverage pass, stage 1 (spec `docs/superpowers/specs/2026-12-10-library-leverage-pass-design.md`). Hand-kept code gives way to what the JDK and existing libraries already provide; no behaviour change is intended except the fixes below.
  - The `/tools/*` rate limiter is the shared Caffeine `SlidingWindowRateLimiter` (`ToolsRateLimiter` deleted). The login throttle and the password-reset throttle share a Caffeine-backed `SlidingWindowCounter` (`TimedCounterList` deleted). `SectionAnchorCache` is a Caffeine cache, `CallerIdentity` a `ScopedValue`, and hex encoding uses `HexFormat`. `ByteUtils`, `TextUtil.replaceString(String,String,String)` and `TextUtil.toHexString` are deleted.
  - Apache Jena 6.3.0 (libthrift 0.25.0, transitive).
  - Frontend: `Modal` is a native `<dialog>` opened with `showModal()`: the browser supplies the top layer, inert background, focus trap and Esc. `useFocusTrap` and `useScrollLock` are deleted; scroll lock is CSS. Toasts join the top layer while a modal is open.
  - Fix: the login throttle's delay fell to a negative value (no delay) after 63 failed attempts inside the window; it now stays at the 20 s cap.
  - Fix: the rename audit record, the access-denied audit detail and the IndexNow request body are built with Gson, so a quote, backslash or control character (a newline in a denial reason) no longer produces invalid JSON.
  - Fix: a rate limiter's per-client window expires only when the client goes idle (`expireAfterAccess`). It used to be thrown away a fixed time after creation even under load, which let a busy client through at up to twice its limit for a moment: once an hour on the API limiters, and once a minute on `/tools/*`.
  - Known: while a modal is open, toasts show above it but cannot be clicked (the browser makes everything outside an open modal dialog inert), so an error toast stays until the modal closes.

## [2.9.9] - 2026-12-09

- Reader analytics: Web Vitals are collected at last. Umami starts its vitals collector only with auto-track on, and the tag had turned that off, so no vitals were ever sent. Now auto-track is on, auto-pageview is off, the tracker's own URL drops query and hash, and a before-send hook keeps vitals to reader routes. `page-exit` carries `words`, the rendered word count (SA-41 W4). The admin reader panel and `list_reader_engagement` label vitals as sample-weighted means of daily p75 and show `vitals_samples` (migration V102); true percentiles are on jakemon's site dashboard. Privacy fix: the search page's title (`Search: <query>`) no longer reaches Umami; the hook replaces it on every payload.

## [2.9.8] - 2026-12-09

- Security: PostgreSQL JDBC driver 42.7.15 (fixes several advisories in 42.7.14 and earlier, including JDBC-escape and dollar-quote parsing that let quoted text run as SQL), Tomcat 11.0.30 (CVE-2026-133325 for clustering, which Wikantik does not use, plus header-parsing hardening), and the backup sidecar's `postgres:18.7-alpine` rebuilt image (14 HIGH OS findings cleared). Frontend patch fixes: CodeMirror commands and search, the Markdown parser, React Router 7.18.7, Vite 8.3.8. Tests now pin pgvector 0.8.7, as production does, instead of the `pg18` tag that moved to pgvector 1.0.0. Details: `docs/developer/dependency-upgrade-log.md`.

## [2.9.7] - 2026-12-08

- Metrics: `http_server_requests_seconds` publishes latency histogram buckets (10 ms, 25 ms, 50 ms, 100 ms, 250 ms, 500 ms, 1 s, 2.5 s, 5 s, 10 s), so p95/p99 per route come from Prometheus. A path no `uri` template matches is tagged `NOT_FOUND` on a 404, and after 100 such distinct paths `OTHER`, so scanners cannot mint series.
- Metrics: `wikantik_mcp_tool_duration_seconds{server,tool,outcome}`, the latency of each MCP tool call (admin, knowledge and work endpoints) with the same buckets; the request timer sees only one route per MCP endpoint.
- Logs: ECS field names (SA-6). `service.name=wikantik` replaces `application`; the request keys are `transaction.id`, `http.request.method`, `url.path`, `client.ip` and `user_agent.original` (were `requestId`, `method`, `uri`, `remoteAddr`, `userAgent`); a new `trace.id` comes from an inbound W3C `traceparent`, else `X-Correlation-Id`, else is minted, is returned as the `X-Correlation-Id` response header, and travels onward to Umami as `traceparent` and `X-Correlation-Id`. jakemon's human-access dashboard reads both the old and new names.
- Logs: reader events on logger `com.wikantik.events.reader` (SA-41 W2, W3): `search_performed` (`search.query`, `search.results`, `search.surface` `spa` or `api`; submitted searches only) and `page_not_found` (`wiki.page`, `url.path`, `http.request.referrer`; a page that does not exist, not one the reader may not see). The SPA marks its searches `surface=spa`.
- Ops: `bin/simple-agility-conformance.sh` checks the ECS keys (`@timestamp`, `log.level`, `message`, `service.name`, flat or nested) and reports `logs-trace-id` in place of `logs-correlation-id`; histogram `_bucket` families count label sets without `le`.

- Ops: the backup sidecar's `/backups` bind no longer creates `BACKUP_DIR` (`create_host_path: false`): when the folder is missing, such as a second disk that failed to mount, the sidecar refuses to start instead of backing up onto the system disk unseen, and `WikantikBackupStale` reports it. Create the folder once when setting up a host. `docs/admin/BackupAndRecovery.md` §2.3 covers moving `BACKUP_DIR` to another disk.

## [2.9.6] - 2026-12-07

- Reader analytics: a browser that has signed in stops counting itself (it sets `umami.disabled`, which the Umami tracker honours, and the wrapper sends nothing); it stays marked after sign-out. Preferences gains "Count my visits from this browser" to undo that per browser.
- Reader analytics: a new `engaged` event, `{trigger: "pointer"|"key"|"touch"|"wheel"}`, sent once per page view on the first trusted (`isTrusted`) pointer, key, touch or wheel input, never on scroll or a timer; `page-exit` gains `interacted: true|false`. Same name and shape as Pressroom (SA-entry in `SimpleAgilityDecisionLog`).
- Ops: the blue/green proxy logs every request but `/api/health*` as JSON, logger `http.log.access.wiki`, reader address from `CF-Connecting-IP` (SA-41 W1), to stdout and to `/var/log/caddy/access.log` on the `wikantik-proxy-logs` volume (30 days), with the slot that answered; the health checker logs only warnings. Applied by recreating the proxy.

## [2.9.5] - 2026-12-06

- Fixed: collaborative editing could splice a co-author's unpublished text into the middle of a word when an outside save (another editor or an agent) deleted a run that reads the same at several positions; the text now lands at the clearest break (line break, space, punctuation) the deletion leaves. Found by the deep convergence fuzz (seed CALM 384696393395053656), kept as a regression trace.
- Fixed: the "rerun with -Dtests.fuzz.seed=0x…" line of a failed deep fuzz run threw NumberFormatException for about half of all run seeds.
- Build: `bin/run-tests.sh --all` builds one image from Phase 1's WAR (Dockerfile `runtime` stage + `docker/Dockerfile.prebuilt-war`) that the compat check and the blue/green end-to-end both test, instead of compat compiling the tree twice more and blue/green testing whatever `wikantik:latest` was; the opt-in suites run in two lanes (Maven beside Docker) and are skipped when Phase 1 fails. The default Dockerfile build (releases) produces the same image as before.

## [2.9.4] - 2026-12-06

- Fixed: deleting a page's latest version now fails with an error when the previous version cannot be copied back over the live page; it used to log and report success, possibly leaving the page missing or stale. Deleting a page's only version no longer attempts that copy (and no longer logs a spurious FATAL line).
- Fixed: a failed attachment version delete keeps the underlying I/O error as the cause.
- Fixed: Lucene indexed the text of any attachment whose name merely ended in "htm" (the suffix list had `htm` without its dot); only `.htm` and the other listed extensions are indexed now. The duplicate `.xml` entry is gone.
- Fixed: `PagePermission.equals` was false for a permission without a wiki prefix compared with itself.
- Fixed: when the configured group database failed to initialize, the manager kept handing out the uninitialized instance; it now keeps no database and retries the load on next use. The failure log line says "GroupDatabase" instead of "UserDatabase".
- Fixed: an engine built without a servlet context (`new WikiEngine( Properties )`) no longer fails with a NullPointerException computing its base URL (it is the ROOT path, empty).
- Class-level complexity pass (no behaviour change): the remaining 54 PMD findings (God Class, class-total cyclomatic complexity, too many methods) on 41 classes are cleared, so a fresh `bin/pmd-complexity-report.sh` over the whole reactor reports 0 violations. Each class keeps its public and protected API and delegates to package-private collaborators named for one concern: `WikiEngine` (settings, instance registry, component installer, service lifecycle, datasource boot, retrieval patch), `DefaultAuthorizationManager` (an ordered `AccessDecider`, static policy, bootstrap admin, private-cluster access), `WikiSession`, `DefaultReferenceManager` (reference index, attribute store, link scanner), `DefaultRenderingManager` (render cache layer), the file and attachment providers, Lucene indexing, embedding indexing and both vector indexes, the plugin manager and JDBC plugin, the REST resources and filters (SPA shell, CORS, comment actions, user admin, password reset, API keys), SCIM, the MCP structured-data preview, context retrieval, chunking, frontmatter validation and the utility classes. Weakly covered classes got characterization tests first (`WikiEngine` 83%/56% to 92%/77% line/branch, plus `SpaRoutingFilter`, `BasicAttachmentProvider`, `AdminUserResource`, `SelfApiKeysResource`, `LuceneSearchProvider`, `WikiContext`, `WikiSession`, `DefaultPluginManager`, `JDBCPlugin`). The complexity baseline drops to two entries, both in modules outside the default reactor.

## [2.9.3] - 2026-12-05

- Complexity pass (no behaviour change): a fresh PMD complexity run went from 129 findings to 54. Every method over the cyclomatic, cognitive, NPath, size or parameter-count limits was decomposed, so only class-level totals and God Class findings remain. Highlights: the SPA routing decision is now an ordered chain of route rules (`SpaRoutes`); SCIM PATCH dispatches by operation; MCP `update_page` validates through a parsed request (`UpdatePageIntake`); variable resolvers, LaTeX lint rules, page-name rules, event names and the CLI option parsers are tables; versioned-page property files have their own class (`PageVersionProperties`); the SSO account rules (adoption guard, lock check, provisioning) have theirs (`SSOAccountRules`); search wiring is split per concern; `DefaultContextRetrievalService` and the insights engine's `EvaluationInput` are built through Builders. 58 of the 114 rules in `build-support/pmd-complexity-baseline.properties` came out (70 classes to 42), and none were added. Characterization tests pin the SCIM PATCH outcomes and the embedding text (about 17,000 input combinations), so stored embeddings do not change.
- `bin/pmd-complexity-report.sh [module…]` prints a fresh, unsuppressed complexity report worst-first and lists the baseline entries that no longer trip. The `complexity-gate` profile's baseline path can be overridden with `-Dpmd.complexity.baseline`.

## [2.9.2] - 2026-12-05

- MCP `read_page` `section` and `update_page` `insertAfterHeading` accept a unique heading prefix at a word boundary (`SA-39` finds `SA-39: …`); an ambiguous prefix is refused with the candidates, and a section read names the heading it resolved to.
- A database connection lend no longer sends `SET default_transaction_read_only` when the server already reports the wanted state, halving database transactions per second under load (found by the 2026-12-05 soak).
- A login or profile event reaches only the session it names instead of every live session, so CPU per request no longer grows with the number of live sessions (cookieless Basic-auth traffic grew it from 3% to 33% of samples in an hour).
## [2.9.1] - 2026-12-05

- A rate-limited request (429) on the MCP endpoints, `/tools` and `/api` now carries `Retry-After` (whole seconds) and `retryAfterMs`, from the limiter's live window, so scripted bulk passes know how long to wait.
- Editor: the restore-draft banner says how many lines differ from the saved page and can show the differences; when Save is blocked, "Show first problem" jumps to the first frontmatter field or math error, or to the problems panel.
- MCP `update_page` takes `edits`: exact find/replace (`{old, new, replaceAll?}`, unique match required, overlapping matches counted), `{append}` and `{insertAfterHeading, text}`, applied to the current body server-side with the page's line endings kept. An edits-only call needs no `expectedContentHash`; every save now pins the hash of the text it was built from, so concurrent appends both land (rebuilt up to 3 times) and a change is never silently lost. A save that changes nothing answers `unchanged:true`, `newVersion` is the version written, and a `sha256:` prefix on the hash is accepted. On a page over 20,000 characters a hash mismatch no longer returns the whole text. Unknown arguments are refused with the valid names; the system-page refusal names the way to change one.
- MCP `read_page` takes `outline: true` (headings with offsets), `section` (one section) and `offset`/`limit` (a character window); `contentHash` is always the whole page's. It says `systemPage: true` for a page MCP will not edit. `write_pages` no longer warns `related.unresolved` for a page created in the same batch; `diff_page` names `version1`/`version2` when sent `fromVersion`/`toVersion`.
- Editor: a version conflict shows a diff of your text against the server's, with who saved it and when; Overwrite is pinned to the version shown, and a further conflict reopens the dialog instead of overwriting. Find (Mod-F), Replace and a Keyboard shortcuts list are in the command palette.
## [2.9.0] - 2026-12-04

- Blue/green stage E: `bin/bluegreen-probe.sh` (read-only host check: Docker and systemd stop settings, restart policies, stop grace, clock sync, disk, memory, boot-to-first-lease-read; exit 0/1/2) and `bin/bluegreen-drill.sh` (release, rollback, kill, pause, dbrestart, hold, stackrestart, reboot-prepare/verify, with a reader through the proxy, an optional writer, lease and per-slot metric sampling and an evidence folder; `--writes` is refused against production, disruptive drills need `--disruptive`). Every failure mode was drilled on a production replica before activation.
- Replicas: `bin/replica-env.sh` writes a replica's env from a production env file (outbound integrations removed, a fresh database password, the replica's own base URL and embedder; JVM options that would override a replica switch are refused). `WIKANTIK_REPLICA=true` makes the entrypoint append `replica.properties`, which switches off mail, SSO, IndexNow, connectors, work notifications and webhooks, analytics and memcached. `bin/dr-restore.sh --env-file` ships such a file (and refuses one without `WIKANTIK_REPLICA=true`); `remote.sh` honours `LOCAL_ENV_FILE` from the host env file.
- Faster planned handover (write pause measured 10.7–12.6 s, now about 8 s): the standby polls the lease every second (`wikantik.ha.standby.pollSeconds`, was 5); the promoting slot reloads its chunk indexes alongside the page catch-up and skips a structural rebuild the deferred persist repeats; a standby pass stops between areas when a promotion begins; the proxy checks health every 500 ms (1 s timeout; two failures drop a slot, two passes bring one back).
- After `clear-hold`, a standby on the version last active takes a lease that stayed still during the hold at its next poll (measured 34.5 s, now under 4 s); a slot that should defer after a host restart still waits its longer window from the clear.
- A planned drain keeps accepting reads and writes for `wikantik.ha.drain.readinessGraceMillis` (default 2 s) after its readiness turns 503, so the proxy has stopped routing to it before writes are refused (a drill had seen one save refused during a rollback).
- A save, rename or delete that passed the role filter while the container was active but was then refused by the write guard (a JVM frozen past its lease deadline) now answers 503 with `Retry-After: 5` and `{"error":"not-active-writer"}`, like a standby, instead of 500.
- Fixed: under blue/green each slot's `JAVA_OPTS` replaced the `.env` value instead of extending it, silently dropping production's `-Dwikantik.access.privateClusters`, `seo.*`, collab and work flags (private clusters would have gone public on activation); the slots now keep the `.env` `JAVA_OPTS` and append their lease options.
- Blue/green proxy hold raised from 30 s to 60 s (`lb_try_duration` in `docker/proxy/Caddyfile`): a crash takeover after a killed active takes about 25–45 s, so requests are now held through it instead of failing.

- Blue/green stage D (opt-in; a host runs single until `bin/remote.sh topology bluegreen`): `bin/bluegreen.sh` owns the topology (`status`, `active`, `spare`, `enable`, `disable`, `release`, `rollback`, `reset-lease`, `clear-hold`), and `docker-compose.bluegreen.yml` with a Caddy proxy (`docker/proxy/Caddyfile`, routing on `/api/health/ready`) runs two lease-mode slots, `wikantik-blue` and `wikantik-green`. The `Dockerfile` labels the image `com.wikantik.ha.lease-supported=true`. See `docs/admin/WikantikOperations.md` section 1.26.
- `bin/remote.sh topology [single|bluegreen]` switches a host; on a blue/green host `deploy` releases into the spare slot, `rollback [--to X.Y.Z]` hands over, `status` shows the slots and `restore` resets the lease and points `wikantik:latest` at the active slot's image. `bin/container.sh` maps the service name `wikantik` to the active slot and starts with `up --no-recreate`; in the single topology `bin/container.sh -e prod up` refuses (exit 2) while a `wikantik-blue` or `wikantik-green` container exists.
- `remote.sh restore` now removes only the app containers and keeps `db` and `backup` running, which the sidecar restore needs.
- In lease mode a host reboot no longer leaves the wiki without an active container: a takeover of a lease last renewed before Postgres started (the stack restarted) is never suppressed and does not arm the 30-minute failover hold window (a set hold still blocks it; Postgres on another host gets no exemption). After a reboot a young slot on another version defers only when the lease went free before it saw it, so a running spare takes over a crash after one lease period. A slot that was taking the lease when its own shutdown began hands it back, after the promotion step in progress, with the row's previous version, and an abandoned promotion is not counted in `wikantik_ha_promotions_total`. `wikantik.ha.version` (tests only) overrides the version a slot records in the lease row.
- In lease mode a hung active container exits (code 3) once its lease has been taken, and after a host restart the version that was last active wins the race for the lease, whether the old active's lease expired or its shutdown released it; a container that is shutting down never takes the lease.
- `/tools/*` is exempt from the CSRF token check, like the MCP endpoints: a CIDR-allowlisted or `allowUnrestricted` caller that POSTs without a Bearer key is no longer redirected to the error page; callers with a Bearer key are unchanged.
- The Tomcat access log records the real client address (from the forwarded header the proxy sets) instead of the proxy's.
- In lease mode a container that is leaving (EXITING) still serves reads (GET, HEAD, OPTIONS) until it exits, as a draining one does; writes and co-editing get 503 and readiness is unchanged.
- In single mode, `POST /admin/ha/step-down` and `POST`/`DELETE /admin/ha/hold` (refused with 409) are recorded in the admin audit as DENIED.
- Local image builds carry the version label `dev` (no longer the base image's), so `remote.sh deploy` of a local build tags it `wikantik:dev`.
- New metrics `wikantik_ha_hold` and `wikantik_ha_promotions_total{kind}` (lease mode only).
- In lease mode a restarted slot saves the page listing its indexes reflect (`ha/page-listing.json`) and catches up on pages changed or deleted while it was down.
- `POST /admin/ha/step-down`, `POST /admin/ha/hold` and `DELETE /admin/ha/hold` are recorded in the admin audit with their outcome; `/api/health/drain` waits (up to 20 s) for a step-down already in progress; `ToolsAccessFilter` runs after the other filters, so a standby answers `/tools/*` with `503` before any key lookup.

## [2.8.17] - 2026-12-04

- A save that would overwrite an archived version with different content is refused; temp file names can no longer clash between two processes with the same process id.
- New `wikantik.ha.*` settings (default `single`, no behaviour change) and the `ha_lease` table (migration V101) prepare lease mode for two-container deployments.
- In lease mode a container that is not the active writer answers 503 with `Retry-After: 5` (health, readiness, metrics and `/admin/ha` excepted), and `/api/health/ready` is 200 only on the active container; single mode is unchanged.
- In lease mode a standby container writes nothing shared while it starts: the remember-me file import, the embedding reconcile, canonical-id and verification rows, and the follow-up of an ontology rebuild (citations reconcile, drift sweep) wait for promotion. Signing in on a standby works; its last-login stamp and the re-hash of a legacy password are left for a sign-in on the active container. Single mode is unchanged.
- In lease mode a standby container catches up every `wikantik.ha.standby.refreshSeconds` (thread `wikantik-ha-catchup`): pages the active container changed are re-indexed for search, references, the structural index, the Page Graph and the ontology; the chunk indexes reload when the shared chunk tables change; grants and groups are re-read, and the connector registry is rebuilt when the connector settings changed. The first pass also catches pages changed while the standby booted and reloads the chunk indexes and connector registry once; an area that fails is retried on the next pass; a group reload is not audited again. A page changed in the page folder is now also listed at once, not after the all-pages cache TTL.
- In lease mode a standby that wins the lease promotes itself on its own thread (`wikantik-ha-promotion`) while it keeps renewing: a final catch-up, then the write guard opens, the writes held back at its start run, the active-only jobs start, and readiness turns 200. It logs `ha.promoted` with the epoch, the takeover kind and the duration, and a WARN when promotion took over 10 s. A failing step is logged by name and does not stop the rest.
- In lease mode the active container can hand over without a takeover wait: it stops taking writes, waits for the requests in flight (up to `wikantik.ha.drain.seconds`), stores the co-editing drafts and answers parked co-editing polls, stops the active-only jobs, writes the audit queue, releases the lease and logs `ha.stepped_down`; the standby then takes over at once. `POST /api/health/drain` (internal network only) runs it when the header `X-Wikantik-Drain-Token` matches the `wikantik.ha.drainToken` system property, and answers 403 when that property is unset. A shutdown also stops an unfinished promotion (waiting up to 2 s), and a lost lease turns the active-only jobs off before the process exits.
- `/api/capabilities` reports `ha.mode` and `ha.leaseSupported`; lease mode adds `/admin/ha` (status, step-down, hold), `/api/health/ready` and HA metrics (`wikantik_ha_role`, `_epoch`, `_seconds_since_renew`, `_refused_writes_total`) (opt-in, tested, not deployed).
- `wikantik.ha.holderId` is a prefix: every start adds a dash and 8 random hex characters, so two containers given the same value, or a restarted container, are always different lease holders.
- The container image's Tomcat runs a drain listener (`wikantik-tomcat-listener`): on shutdown it asks the app to hand over (waiting up to 25 s) before Tomcat stops; in single mode the app answers at once. The development image leaves it out.
- dompurify 3.5.0 (GHSA-qm7q-q8h9-jg8q, GHSA-hrxw-jjj6-2g2j).

## [2.8.16] - 2026-12-03

- On shutdown the audit log writes every queued entry (up to 10 s, retries intact) instead of one batch, and the compose `wikantik` service allows 30 s to stop.
- Single sign-on users now get a fixed 12-hour remember-me cookie when `wikantik.cookieAuthentication = true` (`wikantik.cookieAuthentication.ssoExpiryHours`, default 12, `0` turns it off), so they stay signed in across a restart or an idle session; the sign-on callback holds its redirect until the cookie is set.
- Remember-me records now live in the database (`login_token`, only a hash of each token) instead of files in `<workDir>/logincookies`, so a restart or a second container keeps readers signed in. Leftover cookie files are imported once at startup. Use no longer extends a record: it expires `wikantik.cookieAuthentication.expiry` days after issue. A remembered cookie never signs in a deleted account (`deleted_logins`), whichever release wrote the record or deleted the account. Rolling back to 2.8.15 means password users sign in again once (2.8.15 reads only the files). A logout made on 2.8.15 does not revoke a record this version wrote; that record expires within its normal life.

## [2.8.15] - 2026-12-03

- Every hashed asset is cached for a year. `CacheHeaderFilter` recognised a Vite hash only when it held letters and digits, but the hashes are base64url and can contain `-` and `_`, so about one asset in six (63 of 364 in 2.8.14, among them the main `index-*.js`) was sent as `private` and fetched again by returning visitors.
- New `YouTube` plugin: `[{YouTube id='VIDEO_ID' title='Title readers would search for'}]()`. `id` (or `url`: a youtube.com/watch, youtu.be, /shorts/ or /embed/ address) and `title` (required; link text, alt text, player title and video name) are the main parameters; `start` is whole seconds and `uploaded` is `YYYY-MM-DD`. Values take single quotes. Readers see a thumbnail (from YouTube's image host) and play the video in place from `youtube-nocookie.com`; without JavaScript it is a titled link to the video on YouTube. The editor has Insert, Video and a slash command. When `uploaded` is given, the page's JSON-LD announces the video to search engines as a `VideoObject` (and now writes `<` and `>` in any JSON-LD string as `\u003c` and `\u003e`). Agents are told in the MCP instructions and the `wiki-content` skill.
- `Cross-Origin-Embedder-Policy` is no longer sent: it blocked the YouTube player and nothing needed cross-origin isolation. The Content Security Policy gains `frame-src https://www.youtube-nocookie.com`. As a result, images hot-linked from other sites, which `img-src https:` already allowed, now load.

## [2.8.14] - 2026-12-03

- New `bin/compat-check.sh [--from X.Y.Z] [--keep]`, run last by `bin/run-tests.sh --all`: it builds this checkout, writes through REST on a fresh database and pages, then starts the previous release (default: the highest `vX.Y.Z` tag that does not point at HEAD) on them and fails if it will not start, will not read back the page, attachment or comment, or logs an ERROR line not in `bin/compat-check.allow`. A previous image that cannot be pulled fails the check (exit 2), so a release cannot skip it.
- A tab left open across a release no longer shows an empty page when it asks for a page's code the new build has dropped: the app reloads once to the same address, then says "This page could not be loaded" with a Reload button. A part of a page that cannot load (math, diagrams) shows the "A new version is available." toast and leaves typed text alone. The `index.html` reload ladder now acts only before the app has started, and its `_r`/`_cb` are cleared once the app has started. The route reload keeps its own record (`_rr=<chunk>` in the address and a session marker), settled only when that chunk loads, so a page whose layout waits for data cannot reload in a loop. The editor does not ask a second time before this reload, and a reload that was stopped ends in the message.
- A missing file under `/assets/` is no longer cached for a year. `CacheHeaderFilter` marked error responses `immutable` like real files, so a browser or proxy that had seen a 404 never asked again and Reload could not recover; errors now get `no-store`.
- Connection budget and out-of-memory exit. Postgres starts with `max_connections=200` in the production compose file and the cloud overlay's bundled database (two app pools of 90 plus 20 spare; a managed cloud database must allow 200, see `CloudDeployment.md`). The image's `CATALINA_OPTS` gains `-XX:+ExitOnOutOfMemoryError`, so an app out of heap exits and the restart policy replaces it. `docker compose up -d` recreates a database container whose command changed, so the next deploy restarts the database once, briefly (it is the same recreate the version pins above already cause).
- `bin/remote.sh deploy` (so `deploy-release.sh`) and `rollback` refuse an unsafe schema. A deploy runs `entrypoint.sh contract-check deploy` in the new image against the running version's label and, if a pending contracting migration needs a newer release, restores the previous image and exits 1; a rollback runs `contract-check rollback` over the applied migrations before retagging anything, in the current image or, when that lacks an applied migration (V100 or later; `contract-check` then exits 4), in the target. Deploying an older release is judged the same way by the image it replaces; if neither image can judge, the deploy or rollback is refused. With no running container the deploy is compared with the previous image. A check that cannot run refuses; there is no override (manual recovery: `WikantikOperations.md`). New `entrypoint.sh contract-check deploy|rollback VERSION`.
- Migrations follow "expand, then contract": from `V100`, a migration that drops, renames or tightens something carries a `-- contract-since: X.Y.Z` header naming a tagged release that no longer needs the old shape. `bin/db/contract-check.sh` classifies migrations, `verify` enforces the rule (run by `bin/tests/test-migration-contract.sh` in CI and in every `bin/run-tests.sh` gate; migrations already in the latest tag are not judged again), and `against` lets the deploy refuse a migration the running version cannot yet survive.
- `bin/db/migrate.sh` is safe to run from two places at once: applying takes a PostgreSQL advisory lock (waits up to `MIGRATE_LOCK_TIMEOUT` seconds, default 300, then fails), and each migration commits together with its `schema_migrations` row, so a failure leaves neither. New `--check` (exit 3 when migrations are pending) and `--pending` options change nothing. If the applied versions cannot be read, every mode fails (exit 1) and nothing is applied.
- The container can migrate as its own step: `docker compose run --rm wikantik migrate` applies pending migrations and exits without starting Tomcat, and `WIKANTIK_MIGRATIONS=check` makes a start fail, changing nothing, when any are pending. The default (`apply`, also when empty) is unchanged.
- Deploys no longer leave old releases behind. `bin/remote.sh deploy` (and so `deploy-release.sh`) now ends with `bin/prune-releases.sh` on the target and on the shipping machine: it keeps the current image, two backups (`ROLLBACK_KEEP`, was five version tags) and anything a container uses. The old rule missed registry tags from `--pull`, tags that were not `X.Y.Z`, untagged builds and everything on the shipping machine. A deploy that fails its health check now removes the image it rejected. The backup sidecar no longer leaves an anonymous volume after each `down`. The dormant CI deploy workflows use the same script and keep the outgoing image as `:rollback`.
- The database and backup containers are pinned by version and digest: PostgreSQL 18.7 (52 security fixes) with pgvector 0.8.7, and the 18.7 backup client. The floating tags were never re-pulled, which left production on 18.6 and 18.4. Production was updated on 2026-12-02; on an existing database run `ALTER EXTENSION vector UPDATE` once after the new image starts. The next deploy recreates the database container once.

## [2.8.13] - 2026-11-29

- Agents can put images on pages (SA-31). The admin MCP gains `upload_attachment`, `list_attachments`, `rename_attachment` and `delete_attachment` (28 tools). An upload is base64, at most 10 MiB, goes to an existing page and follows the operator's attachment policy, and the result carries the Markdown to embed. `/api/attachments/*` now accepts `mcp_admin` or `all` bearer keys (`AttachmentApiKeyFilter`). Before, the bearer header was ignored and the upload got a 403 as if the caller were a guest. Now an unknown key gets a 401 and a narrower scope a 403 that names the problem. A key may write only to an existing page spelled exactly, never to a system page, and the attachment is credited to the key's owner. Both surfaces apply one set of rules, `AttachmentWriteService` in `wikantik-main`. A rename onto an existing file name is now refused with a 409 for every caller; it used to copy over that file.

## [2.8.12] - 2026-11-27

- Collaborative editing could lose a word: when a save from outside the editor deleted text next to a repeated run, and a collaborator had already deleted part of it, the merge could cut the following token out of the draft. An ambiguous deletion now lands on the text the draft already deleted (found by the release gate's fresh-seed fuzz run).
- Work: onboarding. A getting-started card on `/work`, starter queues, a project default product (cleared when the product is archived), people and group suggestions when adding members, registering and admitting an agent in one pass with a copyable `claude mcp add` command, and a `setup` hint in `get_work_context` saying why an agent can claim nothing.
- Build: the work management ITs run in their own IT module, `wikantik-it-test-work` (`bin/run-tests.sh --module work`), beside the REST ITs instead of after them; the gate still runs at most four IT modules at once.
- Build: no SBOM goal is bound to the Maven lifecycle any more. The inherited `makeAggregateBom` binding is an aggregator goal, so parallel builds ran it with exclusive access and stalled other modules (gate 15 min to 11 min); CI's OSV scan still builds its SBOM explicitly.
- The Page Graph showed the graph as it was up to a minute before: its snapshot cache was never dropped when a page was saved, deleted or renamed. It is now dropped once each change reaches the structural index.
- Build: REST ITs no longer sleep out cache and audit-flush windows (an audit fence proves earlier entries are stored; about 90 s off the serial REST IT module); test engines poll their reference manager every millisecond instead of every 50 ms; the TDB2 compaction test churns 8 cycles instead of 40.

## [2.8.11] - 2026-11-27

- Build: seeded generator tests run a twentieth of their cases on fixed seeds in the gate and every case on fresh seeds under `bin/run-tests.sh --all` or `--deep` (`com.wikantik.testing.Fuzz`). wikantik-main's unit run no longer waits minutes on one 6,000-page test.
- Work: the claim sweeper runs four times per claim expiry, at most once a minute (unchanged at the default 240-minute expiry), so a short claim no longer lapses up to a whole extra minute late.
- Build: faster tests with no loss of coverage: `WorkClaimExpiryIT` backdates the claim instead of sleeping out the minute (103 s to 14 s); two render-oracle tests no longer save a page per fixture input (103 s to 17 s); wikantik-work runs its tests in three JVMs, each with its own database (117 s to 43 s).

## [2.8.10] - 2026-11-27

Defects found by a mutation-testing pass (PIT, new opt-in `-Pmutation` profile), each fixed with a test that failed first.

- Security: the connector egress guard (SSRF) now also blocks 0.0.0.0/8, 100.64.0.0/10 (carrier-grade NAT, some cloud metadata) and IPv4 targets carried in IPv6 (IPv4-compatible, NAT64, 6to4).
- Security: the remember-me cookie lookup no longer accepts a file in a sibling directory that shares the cookie directory's name prefix.
- Renaming a page with referrer rewriting kept a link's anchor and attachment path twice (`New#frag/file.png#frag`) and left `Old#a/b` links unrenamed.
- The file page providers validated custom page properties after writing: a refused save could still replace the text, and in the versioning provider the next save then overwrote the real previous version.
- `update_page` with a blank `canonical_id` no longer replaces the page's existing id.
- The verification confidence mix (admin overview, `/admin/verification`) and the `/admin/verification` page list counted only the first 100 pages.
- A save that changed no text crashed the spam rate limiter for non-admin users.
- The `/api/changes` feed refused malformed `since` values (it read a valid prefix and resumed from the wrong time); admin lock expiry dates are parsed strictly.
- Several REST endpoints answered 500 instead of 4xx: bad `updated_since`, negative or overflowing limits and offsets, the Drive authorize path with no connector id, negative connector run limits.
- SCIM: explicit JSON nulls no longer cause a 500, filter operators and attribute names are case-insensitive (RFC 7644), PATCH `remove` clears `emails`/`externalId` or answers `mutability`/`noTarget`, `PUT /Groups/{unknown}` answers 404, PATCH `active` without a value answers 400.
- The first `X-Forwarded-For` hop is used as the client address (a multi-hop header gave a malformed value).
- `Jdbc.queryOne` treats a row mapped to null as no value; the reader refresh time no longer throws for a site with no rollups; a cleared connector cursor loads as none.
- Event listeners with equal hash codes are both listed; attachment names made only of separators are refused as empty.
- Test suite: database tests share a pooled connection reset with `DISCARD ALL` (the work module's tests run about 4x faster), and many tests now assert exact values.

## [2.8.9] - 2026-11-26

- Every MCP tool call on the knowledge, admin and work servers writes one `mcp_tool_called` ECS event (tool, client, salted session hash, outcome, duration, response size; never arguments) for jakemon (SA-21).
- Agent field reports: new module `wikantik-agent-reports` (migration V098), `file_agent_report` on `/knowledge-mcp` (its one write), `list_agent_reports` on the admin MCP and `/admin/agent-reports` (SA-22). New key `wikantik.agentReports.maxPerHourPerKey` (default 60).
- Skills `agent-field-report` and `agent-activity-digest`.

## [2.8.8] - 2026-11-25

- Analytics proxy talks HTTP/1.1 to Umami; the default h2c upgrade made Umami drop every request (502 on `/analytics/script.js`).

## [2.8.7] - 2026-11-25

- Privacy policy (`/privacy-policy.html`) discloses reader analytics: what is recorded, retention, no cookies.
- Analytics proxy and reader report refactored to clear the PMD complexity ratchet; no behaviour change.
- `bin/apply-privacy-policy.sh` pushes a drafted PrivacyPolicy wiki page to prod and the repo mirror.

## [2.8.6] - 2026-11-25

- Docker: the entrypoint maps `WIKANTIK_ANALYTICS_*` environment variables onto the reader-analytics settings.

## [2.8.5] - 2026-11-24

- Reader analytics (off by default): same-origin Umami tracker on reader pages via `/analytics/*`, page-exit reading time and scroll depth, and code-copy, wikilink, outbound, diagram, table-of-contents and sign-in events; campaign parameters leave the address bar after the landing is recorded.
- Reader analytics: nightly read-back of the back-office suite's engagement, page-speed and acquisition views into `reader_engagement_daily` / `reader_acquisition_daily` (V097); traffic channels (search engine, AI assistant, social, referral, email, paid, direct) per landing page, continuation and returning-this-month share.
- `/admin/insights` gains a reader panel (`GET /admin/insights/readers`) with a search-click coverage check; admin MCP tool `list_reader_engagement`.
- Insights schedulers now stop on engine shutdown.
- Dependencies: exec-maven-plugin 3.7.0, @vitejs/plugin-react 6.3.0 (releases under 14 days old held; see the dependency upgrade log).

## [2.8.4] - 2026-11-24

- Live values: pages can write `{{wiki:articles}}`, `{{wiki:clusters}}`, `{{wiki:cluster.<path>.pages}}`, `{{wiki:version}}` and similar tokens in the body or the frontmatter `summary`; readers, feeds, search, MCP read tools, bundles and the ontology see the current value, while editing surfaces (admin MCP `read_page`, export, `/api/pages` content) keep the token. Options `|round=N` and `|else=text`; switch off with `wikantik.liveValues.enabled`.
- Live values: counts include only pages a guest may view; unknown tokens and malformed ones are WARNINGs on save and listed at `GET /admin/drift/live-values`; a save that drops a token returns a warning naming it.
- Main: the summary and intro state the article and cluster counts as live values.

## [2.8.3] - 2026-11-23

- SEO: `wikantik.seo.noindexClusters` marks listed clusters (and their sub-clusters) `noindex, follow`, sends `X-Robots-Tag: noindex`, and leaves their pages out of the sitemap and the Atom feed; pages stay readable to people, the API and MCP.
- SEO: `wikantik.seo.gonePages` answers 410 Gone for listed pages that were deliberately removed.
- SEO: news-sitemap entries use the page title instead of the page name; page ETags change when the noindex list changes.
- Atom feed: noindexed pages or a cluster filter no longer leave the feed with fewer entries than requested.

## [2.8.2] - 2026-11-23

- Sidebar and front page: the blog link goes to `https://blog.wikantik.com/wikantik/` (it went to the blog root).

## [2.8.1] - 2026-11-23

- Work: a label typed into the label box but not yet added (no Enter) is now saved with the item instead of being dropped, in the item view and the new-item form; several labels can be typed with commas.
- Work: the project Settings tab is shown only to a lead (it turned everyone else back to the board).
- Work: a lead is now told (inbox reason `requested`, shown as "Request", and by email when it is on) when a person who only reports files a request, and when that person comments on a request nobody is assigned to yet (V096).
- Work: "Waiting on you" names who assigned an item when the assignee was set by editing the field (it said "Assigned by someone"); with no name to give it says "Assigned to you" or "Mentioned in a comment".
- Work: sprint dates read the same in the sprint list and the sprint report ("Nov 23 – Dec 6 2026"); the burndown chart is larger, names its first and last day and has a legend.
- Work: a webhook's Slack text and an email line for a new item say "created this" instead of "updated this".
- Sidebar: "Browse Clusters" lists every declared cluster with its true count and loads a cluster's pages when it is opened. It was built from the first 500 pages by name, so on a larger wiki it silently left out the rest, and it fetched that list on every page view. Clusterless pages are no longer grouped there (Page Index lists them), and the tree no longer marks synced pages.
- Sidebar: cluster pages and "Recently Modified" show page titles, not page names; a signed-in user's name and sign-out appear once, not twice; "Export to Obsidian" and "Import Obsidian vault" moved into the collapsed "Me" section; the "News" link is replaced by a link to the blog.
- Front page: rewritten to say what the wiki is and offer three ways in (read, connect an agent, see how it is built) in place of a long description of internals; entries are short topic names with one-line descriptions; a new section links finance, leadership, philosophy and engineering subjects that had no link; the blog link pointed at an address that does not exist; hand-typed cluster and tool counts and the pin for the retired Knowledge Graph explainer are gone.
- Tests: integration tests for the intake daily cap (429 `intake_limit`) and the reporter upload share (413 `reporter_full`).
- Tests: a browser integration test walks a request from the reporter through the lead (labels, assignee, status) to the member and back (`WorkJourneyIT`); an API integration test covers the request notice to leads and the name on a field-edit assignment.

## [2.8.0] - 2026-11-22

### Added

- Work items have a type (feature, bug or chore) and up to ten labels. Both can be set from the board's new-item form, the item page, REST (`type`, `labels`; `GET /api/work/projects/{key}/labels`) and the work MCP (`create_item`, `update_item`), and the board and dates views filter by them. Schema `V084`.
- Sprints and estimates in work management: a project lead plans, starts and closes sprints; members plan stories and tasks into them and estimate them in points (agents may estimate, never plan); starting records the commitment, closing records what was completed and moves unfinished work on; the Sprints view shows a burndown and velocity computed from the item history; the board filters by sprint and defaults to the active one; claimable work offers the active sprint first. REST under `/api/work/sprints/*`, `update_item` takes `estimate`. Schema `V085`.
- Work notifications: an inbox (`/work/inbox`, `/api/work/inbox`) of mentions, assignments, hand-offs and watched items, watching and muting per item, optional email (each or daily digest), and signed webhooks (generic JSON or Slack) that project leads add. Only the new assignee hears of an assignment; a mention beats a watch; nobody hears of their own action; nothing from before notifications were switched on is ever notified. The inbox is on with work management; email and webhooks are off until an operator sets `wikantik.work.notify.email.enabled`, `wikantik.work.notify.webhooks.enabled` and a base URL (`wikantik.work.notify.baseUrl` or `wikantik.baseURL`). Schema `V086` rewrites `work_event` once to add a `tx` column; the key `INBOX` is now reserved (see "Before deploying" below). The agent registry refuses a name that belongs to a person; where one already exists the person keeps their notices.
- Work: find items across all your projects at `/work/find`, save filters, share them with a project, and open Assigned to me, Reported by me and Watching from work home. `GET /api/work/items` without `project` is the find; `/api/work/filters` holds saved filters. Schema `V087` (one table). The key `FIND` is now reserved (see "Before deploying" below). V087 is plain DDL applied by `bin/db/migrate.sh`.
- Work attachments: attach files to work items and comments (paste or drop into the text, or use the attachment list), with images shown in the text through `work-attachment:<id>`. Bytes are stored in PostgreSQL (migration V088); only PNG, JPEG, GIF and WebP show inline, everything else downloads. New keys `wikantik.work.attachments.maxBytes` (10 MB) and `.maxItemBytes` (50 MB); REST `/api/work/items/{key}/attachments`; `get_item` lists them.
- Work code-host integration: a product's GitHub (or generic) hook fills in change records from pushes, pull requests and approvals, with no polling and no token. One pull request is one change; people are matched by profile email and outside authors are named as outsiders; a merge nobody reviewed, or a disallowed direct commit, is flagged for a lead to acknowledge ("Merged outside policy"), and a late approval can clear an unacknowledged flag. The leads' inbox and email notice of a flag shows only while the flag still waits: once a later delivery clears or supersedes it, or any lead acknowledges it, it disappears for every lead (acknowledging an already cleared flag answers 409 saying so). A delivery never changes an item. A wiki admin turns it on per product; keys `wikantik.work.codehost.enabled` (off by default) and `wikantik.work.codehost.maxBodyBytes`; migration V089. See WikantikOperations section 1.19.
- Work flow and delivery figures: each project has a Flow tab (`/work/<project>/flow`) with weekly throughput, cycle and lead time (median and 85th percentile), and work in progress with ages, and a delivery view with deployment frequency, lead time for changes, change failure rate, time to recover, rework and how changes were merged; wiki admins also get the whole-product view (`/work/products/<key>/dora`). REST `GET /api/work/projects/{key}/flow` and `/dora`, `GET /api/work/products/{key}/dora`. A status move counts the same however it happened (a status change, a hand-off, an agent's claim), so work an agent claims and hands off as done is in throughput, cycle and lead time, and a sprint's velocity agrees with the flow page's throughput for it. A deployment can name the earlier one it fixes (`remediates`, in the request form, REST and `request_deployment`), which is how a fix-forward ends a failure's clock, including a fix filed under another project of the same product. Everything is computed when you open the page and nothing is stored; a first commit more than 30 days before a change was opened counts as 30 days before. Migration V090 (one column and three indexes, no table, nothing to configure).
- Work attachments: a file attached to a comment that has been removed can no longer be listed, opened or removed (not found); the file itself is kept.
- Work changes take a `first_commit_at` (REST `firstCommitAt` on open and update, MCP `open_change` and `update_change`), shown on the change.
- Work intake: a project lead can give a person or group the `reporter` role. A reporter is not a member: they file a request at `/work/submit` (REST `POST /api/work/intake/items`; files can be attached from the form, and a failed upload leaves the request filed without that file), arrive as a draft marked "reported from outside" on the board, and may follow only what they filed: a reduced view, the whole discussion, their own attachments and notices of status changes and comments (no note, assignee or queue). Every other work route answers a reporter as it answers a stranger. Leads are not notified when a request is filed, so watch the board's drafts. There is no intake rate cap (a daily filing cap was added later, see Hardening (#157)); remove the reporter row to stop abuse; text is capped at 20,000 characters. `GET /api/work/me` gains `reportable`; items and cards gain `reportedFromOutside`. The key `SUBMIT` is now reserved, and V091 refuses an agent role above `member` (see "Before deploying" below).

### Hardening (#157)

- Work notifications: an event the dispatcher cannot process is skipped and recorded in `work_notify_skipped` (V092), logged at ERROR and counted in `wikantik_work_notify_skipped_total`, instead of stalling the inbox and email wiki-wide; transient failures (connection, pool, timeout) are still retried and never skip. Notifications and skipped records older than `wikantik.work.notify.retentionDays` (default 180, `0` keeps them, 3 days minimum) are pruned daily.
- Work code host: a push is attributed to the pusher the host asserts (`sender.login`; a generic sender sends `actor`), never to a commit address; GitHub push deliveries must include `sender` (GitHub always does). Changes already recorded keep their old attribution. The hook refuses a missing or malformed signature before reading the body, does the same work for an unknown product as for a wrong signature, logs pre-verification refusals at DEBUG only and counts them in `wikantik_work_codehost_rejected_total{reason}`. The newest head report is never pruned and approvals are not pruned by head reports (a rare overflow of more than 200 later-stamped reports or approvals can still drop an approval), and a closed item's change converges on the latest close, moving `closed_at` only when the delivery logged its event.
- Work flow figures: cycle time no longer counts the time a reopened item sat in Done; DORA reports `excluded` (changes with negative lead time) and the panel notes it; find's default sort and the DORA deployment reads are indexed (V094). Figures remain as of the request.
- Work attachments and intake: downloads stream in 256 KiB pieces; a reporter's own uploads to one item are capped (`wikantik.work.attachments.reporterItemBytes`, 10 MiB, 413 `reporter_full`); a reporter may file `wikantik.work.intake.maxPerDay` requests per 24 hours (default 20, `0` = no cap; 429 `intake_limit`), replacing the earlier "no intake rate cap"; reporters see display names, never user ids, in item text; a blank member principal is refused (V095).
- Known limits: the hook's per-IP limit can be bypassed from a private network until `internalProxies` is restricted to the proxy; attribution trusts profile e-mails; global id sequences reveal volume.

### Before deploying (work management, V084 to V095, no V093)

These eight work features reach production in one deploy. Run on the production database first (details in WikantikOperations section 1.22):

1. `SELECT key FROM work_project WHERE upper(key) IN ('DEPLOYMENTS','INBOX','FIND','SUBMIT');` must return no row: these project keys are now reserved; rename any project it finds.
2. `SELECT project_id, principal, role FROM work_member WHERE principal_kind='agent' AND role NOT IN ('viewer','member');` must return no row, or migration V091 fails and rolls back (`bin/db/migrate.sh` stops there; V084 to V090 stay applied). Repair with `UPDATE work_member SET role='member' WHERE principal_kind='agent' AND role='lead';`.
3. V086 rewrites `work_event` once, under an exclusive lock, to add `tx`: check its size (`SELECT pg_size_pretty(pg_total_relation_size('work_event'));`) and deploy when work writes can pause.
4. No long `idle in transaction` sessions (`SELECT pid, xact_start FROM pg_stat_activity WHERE state = 'idle in transaction';`): they block the rewrite and pause notification dispatch.
5. On as soon as `wikantik.work.enabled=true`: the notification dispatcher thread (inbox only), attachments (10 MiB per file, 50 MiB per item, in the database), intake, flow figures, sprints and find. Off until switched on: email (`wikantik.work.notify.email.enabled`), webhooks (`wikantik.work.notify.webhooks.enabled`) and the code-host hook (`wikantik.work.codehost.enabled`, then per product by a wiki admin). Keep all three off on the first deploy.

Known limits: outside reporters are capped per day and per item but their attachments count against no wiki-wide total; the code-host hook has never received real GitHub traffic; none of the new screens has been checked in a browser by a person. After a restore into a new database cluster, work notifications need the step in BackupAndRecovery section 5.3.

## [2.7.8] - 2026-11-21

### Added

- `wikantik.search.hybrid.embedder.concurrency.mode` (default `adaptive`) with `concurrency.initial` / `.min` / `.max` / `.min-gain`: how many query embeddings may run at once. See Changed. `max-in-flight` is now the cap for `concurrency.mode = fixed`.

### Changed

- Search under load: the limit on query embeddings running at once is learned from the embedding service instead of fixed at 4. The wiki measures how much throughput each extra parallel embedding buys and settles where one more stops paying, so the limit follows the GPU, `OLLAMA_NUM_PARALLEL`, and load from background re-embedding without a load test. It only rises while searches are being turned away, halves on a timeout, and re-checks itself every 30 s. Searches past the limit still get keyword results at once. The limit is published as `wikantik_search_hybrid_embedder_concurrency_limit` (with `…_concurrency_in_flight`) and shown as **Concurrency Limit** on the admin index-status page. Set `concurrency.mode = fixed` to keep a measured cap.

### Fixed

- Search after the embedding service restarts: dense retrieval could stay off indefinitely. Since 2.7.6 a query embedding that timed out cancelled its request, and the embedding service (Ollama) abandons loading its model when the request is cancelled, so a model that took longer than the 2 s query timeout to load was never loaded by searches; dense results came back only when a page save's re-embedding happened to load it. A timed-out query embedding is now cancelled only while the service is answering other calls; otherwise it is left to finish loading. Measured: dense search back about 15 s after a restart under search traffic, instead of not at all.

## [2.7.7] - 2026-11-20

### Changed

- Library upgrades (stable releases only): Tomcat 11.0.29, Micrometer 1.18.0, httpcore5 5.5, google-auth-library 1.58.0, Selenium 4.53.0 / Selenide 7.19.2 (tests), and on the frontend Mermaid 12.3.0 (newer DOMPurify), Vite 8.3.6 and Vitest 5.1.0. The Docker build stage and the release build use Node 24 (Node 20 is end-of-life). No change to what pages, the editor, the APIs or the agent tools do; details in `docs/developer/dependency-upgrade-log.md`.

## [2.7.6] - 2026-11-20

### Added

- Work management: a product's setting changes are recorded and shown as a **History** list under the product form, in the form's own wording (migration V083, `work_product_event`). Any user name or password in a repository URL is masked there.
- Work management: a user guide, `docs/user/WorkManagement.md`, written as a first-use walkthrough, linked from the Work home.
- `wikantik.search.hybrid.embedder.max-in-flight` (default 4): the most query embeddings run at once. See Changed.

### Changed

- Search under load: when the embedding service is busy, a search whose query embedding would exceed the in-flight cap gets keyword (BM25) results at once instead of waiting up to 2 s, and that never opens the embedder's circuit breaker. Before, a burst of new queries could queue to the timeout and switch dense retrieval off for every search until the breaker's cooldown. Measured on a copy of production: the breaker no longer opens under overload, three times as many searches get dense results, and the slowest searches went from about 1.7 s to about 0.25 s. Shed calls are counted as `wikantik_search_hybrid_embedder_calls_total{result="shed"}` and shown as **Calls Shed** on the admin index-status page.
- A query embedding that times out now cancels its request to the embedding service, so the abandoned request no longer holds a place in the service's queue.
- Work management: a task or story a person creates starts as **Ready**. Epics, and every item an agent creates, still start as Draft.
- Work management: a squash or merge commit counts as reviewed when nothing was pushed after the approval; an agent may merge it under the same condition.
- Work management: a product's repository URL may not carry a user name or password; a plain user on an `ssh://` URL (`ssh://git@host/…`) is still accepted.
- Work management screen fixes: the New item dialog fits its window, project tabs scroll inside themselves on narrow screens, an empty board says what to do next, the created-item message says when a new draft is hidden, Approve is no longer offered on a change whose approval stands, and a deployment's page has a Work breadcrumb.
- Page views no longer rebuild their cluster's tag counts on every read, and the read-audit check reuses the page's already-parsed frontmatter.
- The admin MCP prompts named five tools that do not exist (`search_pages`, `export_content`, `import_content`, `preview_import`, `query_metadata`); they now name the real ones and say which endpoint each is on.
- Internal design pass with no change to what pages, the editor, the APIs or the agent tools do: page-event listeners, admin MCP prompts, work-agent tool declarations, work-management permissions, save refusals, editor toolbar commands, recent-articles rendering, REST bulk actions and routing, the admin content endpoints, the recent-changes plugin, `verify_pages` checks, keyword search, the live-preview decorator, form busy/error handling and MCP endpoint start-up were reorganised around shared building blocks.

### Fixed

- Work management: a card dropped between cards of equal rank keeps its place after a reload (the server renumbers the column).
- A login through the container, single sign-on or the remember-me cookie reported failure to its caller although the user was signed in.
- Shutting down while the reference index was saving could skip a save requested just before it, or write after shutdown.

## [2.7.5] - 2026-11-20

### Fixed

- Signing in with single sign-on from a page now returns you to that page instead of the front page. The sign-in page also honours its `return` parameter for password sign-in. Only a page path on this wiki is accepted as the place to return to.

## [2.7.4] - 2026-11-19

### Changed

- Internal design pass with no change to what pages, the editor, the APIs or the agent tools do: the dense-search backends, connector types, REST path dispatch, the page API, Content Intelligence's opportunity rules and store, the reference index's saved snapshot, the login success path, the engine's start-up sequence and several editor and admin-screen internals were reorganised around shared building blocks.
- A connector whose saved settings do not match its type is skipped with a warning naming the connector, instead of stopping the other connectors from starting.
- Validating connector settings with no type returns an "unknown type" error instead of failing.
- On the comment-thread, mentions and personal API-key endpoints, a doubled slash in the path is read as a single one (as Tomcat already normalises it).
- On the admin screens that refresh their data, a successful refresh clears an error left over from an earlier failed one.
- An unreadable or disallowed reference-index snapshot is logged as a warning with its cause (the index is then rebuilt, as before).

### Fixed

- Content Intelligence read a search result with no recorded ranking position as position 0 (a perfect rank), which could skew engine-divergence and stale-traffic opportunities.

## [2.7.3] - 2026-11-19

### Changed

- Errors from `/api/briefing` and `/api/structure/*` use the same JSON error body as every other endpoint (`error: true`, `status`, `message`); `message` carries the text that `error` used to hold.
- PATCH requests to the page and comment-thread endpoints get the same CORS headers as the other methods.

### Fixed

- In the Rich editor, a Mermaid or PlantUML diagram's **Show source** button keeps the drawing and opens its source underneath, as the preview does; **Expand** opens the full-size view. Both used to swap the drawing for raw text.
- In the Rich editor, a click just below a drawn diagram or table lands on the line under the pointer, not the line above.
- In a shared draft, a field edit (summary, tags…) made just before a too-large edit forced a resync is offered in the recovery panel instead of being lost.
- An error message containing a backslash or line break no longer produces invalid JSON from `/api/briefing` and `/api/structure/*`.
- If your session expires during an Obsidian vault import, you are asked to sign in again, as with every other request.
- The feed, sitemap and web-crawler connectors skip a sync cycle that hits an unexpected error instead of throwing it.

## [2.7.2] - 2026-11-19

### Changed

- The preview follows scrolling with less work per frame, so long pages scroll more smoothly.

### Fixed

- Clicking or scrolling in the preview leaves it where you put it; the editor no longer drags it a few pixels after it lines up.
- Paragraphs inside quotes and callouts line up with their own lines in the editor, not the whole quote as one block.
- A long word or address in a table cell wraps inside the cell instead of making the whole preview scroll sideways.
- The marker for the row the cursor is in shows in Safari.

## [2.7.1] - 2026-11-19

### Added

- The rendered preview stays level with the editor block by block: a heading, paragraph, formula, picture or table sits at the same height in both panes, at the height of the cursor, and scrolling either pane scrolls the other the same way. The preview lightly marks the block the cursor is in.
- A **Preview** button in the editor's header hides or shows the side pane; the choice is remembered in the browser, and the pane is shown by default.

### Fixed

- The editor and the preview share the width equally: a wide table, code block or long address in the preview no longer squeezes the editor; it scrolls inside the preview.

### Changed

- Edit Page Help and the user editing guide describe the preview pane.

## [2.7.0] - 2026-11-19

### Added

- **Rich editor mode.** The editor has two modes, **Rich** and **Source**, switched only by the toolbar control or Mod+E; Rich replaces "Live preview" and is the default. In Rich, heading, list, task, quote and fence markers stay hidden under the cursor; bold, italic and the other inline marks still show on the cursor's line. The page text is the same Markdown in both modes, and opening a page in Rich and saving it changes nothing.
- **Tables are edited as a grid** in Rich mode: type in a cell, Tab / Shift+Tab / Enter to move, **+ row**, **+ col** and a menu for alignment, moving and deleting (Alt+T from the keyboard). A cell edit rewrites only that cell, so two people editing different cells of one table both keep their edits.
- **Link, embed and image cards**: click one in Rich mode to change its page, heading, text or address; Mod+K opens the same card and writes nothing until it is confirmed.
- **Toolbar**: a Heading menu, an Insert menu (code block, Mermaid and PlantUML diagrams, math block, callouts, image, page embed, footnote, highlight, comment, horizontal rule, access rule), numbered list, task list, quote and strikethrough; buttons show the state at the cursor. The slash menu and the command palette offer the same commands.
- Language and callout-type lists on code blocks and callouts, reachable from the keyboard with the palette command "Change code language / callout type".
- A read-only **Markdown source pane** beside the Rich editor that follows the cursor.

### Fixed

- The editor pairs `[[…]]` brackets as the reader does: a pair may span lines and nothing inside one is code; hidden comments on the server follow the render there too (#130).
- A read-only editor (no edit permission, or a shared draft catching up) takes no formatting or insert command, and a write it refuses is reported: "Convert to Markdown" no longer marks or publishes a page whose body it could not convert.
- The Footnote command writes two small insertions instead of rewriting the page from the cursor to the end.

### Changed

- Edit Page Help and the user editing guide describe Rich and Source modes.

## [2.6.4] - 2026-11-17

### Fixed

- Link syntax shown as code (`` `[Page Name]()` ``, `` `[text](Page)` `` or the same inside a code fence) is no longer read as a link: it is not reported as a broken link, gives the named page no backlink, and is left alone when that page is renamed. `[[Page]]` examples already behaved this way. Existing entries clear when the page is next saved or the reference index is rebuilt.

### Changed

- Front page and About: counts corrected to the live corpus (1,100+ articles, 60+ clusters) and the last finance mention removed; `About.md` re-synced from production (22/38 MCP tools, Pressroom).

## [2.6.3] - 2026-11-17

### Changed

- Front page: the Personal Finance, Investing & Geopolitics section is gone and the description no longer mentions finance (`Main.pins.yaml`, `Main.md` regenerated).

## [2.6.2] - 2026-11-17

### Changed

- Work settings: a refused role change is shown on that member's row and a refused add next to the form, in the server's words, instead of in a toast.
- Work agents page: "Take over" is offered only where the server would allow it (the agents list carries `mayTakeOver`), so a lead of an unrelated project no longer sees a button that always fails.
- An item's policy note says when an inherited autonomy level is capped by the product (the policy carries `uncappedAutonomy`).

## [2.6.1] - 2026-11-17

### Changed

- **Work pages ask before a step that cannot be undone**: abandoning a change, rejecting, failing or rolling back a deployment, removing a member. A refusal is shown in the confirmation, which stays open.
- **A project's default autonomy can be set on its Settings page.** The page used to say the setting would take effect in a later release.
- The work pages show failures that were only logged before (posting a comment, acknowledging an item, loading an item's policy, what it shipped in, a product's deployments), ask a signed-out visitor to sign in, lead back to the Work home from Products, Agents and Deployments, and say when drafts are hidden on a board.
- "Done means" is offered on epics only; "Allow direct" reads "Direct commits by agents"; a product's limits read "Agents may do at most" and "Deployments are approved by".
- `update_change` (work MCP) refuses a `note` unless the state is `abandoned`, and an empty `review_url` removes the link.

### Fixed

- **Work: an agent's write to a change is refused when another agent claimed the item a moment before**, decided on the locked row. A change is opened against the product the item has at that moment.
- **Work: only a deployment of the product an item targets now counts as shipping it.** A roll-back records when the deployment ended.
- Work: a product's deployment list is no longer cut short by deployments the caller cannot see.
- Work: two people taking over one agent at once can no longer displace each other; the claim sweep no longer ends a claim taken under a new sponsor; a failed "last used" write no longer refuses a valid agent token.
- Work: creating a project or product twice at the same moment answers "already exists" instead of a server error.
- Work: an update to a change that changes nothing writes no event; branch names take no invisible or direction-changing characters.
- Work board: a late answer for a project you have left no longer blanks the board you are on; a card can no longer vanish when its column is missing.
- Work: an archived project's items no longer stay in the "done without you" lane.

## [2.6.0] - 2026-11-16

### Added

- **Deployments (work management phase 4, behind `wikantik.work.enabled`).** A product version going to production is a record that carries the items it ships: requested, approved, running, then verified or failed; one not yet running can be rejected or withdrawn. It lives on `/work/deployments`, `/api/work/deployments/*` and three new `/work-mcp` tools (`request_deployment`, `get_deployment`, `update_deployment`; 16 tools in all). Marking a deployment verified needs the health and smoke-test output as evidence.
- **The deploy gate takes effect.** Each product says whether a person or an agent approves its deployments (Products page; a person by default). Under a person's gate an agent can only request, whatever the autonomy level. Deployments waiting for your approval are listed on the Work home.
- **"Done means in production" takes effect.** Stories and tasks under an epic set that way cannot be closed until a verified deployment to production carried them, verified after their last merged change. Moving such an item out of its epic takes a project lead. Every item page shows what it shipped in.
- **`bin/work-deploy-gate.sh`** asks whether a deployment is approved for a version and environment. `bin/deploy-release.sh` and `bin/remote.sh deploy` call it when `WORK_DEPLOYMENT_ID` is set, about the version they are actually about to ship, and refuse to deploy on anything but a yes; with the variable unset they behave as before.
- A deployment is visible only through the items it carries: a member of one carried project sees that project's items and nothing of the rest.
- Metric `wikantik_work_deployments_total{state}`. Migration `V082` adds the deployment tables.

### Changed

- **Under an epic whose "Done means" is "In production", items can no longer be closed at merged**, by people or agents. The field was stored but had no effect before; an epic that was set to it will now hold its items open until a deployment carrying them is verified.

## [2.5.25] - 2026-11-16

### Added

- **Change records (work management phase 3b, still behind `wikantik.work.enabled`).** An item's code changes are recorded from branch to merge: open, in review, merged or abandoned. People use the "Changes" panel on the item page; agents use four new `/work-mcp` tools (`open_change`, `update_change`, `review_change`, `merge_change`, 13 tools in all) or `/api/work/changes/*`. An approval is for one commit, and a change can be recorded as merged in one step for work that went straight to the base branch.
- **Autonomy levels take effect.** The `supervised`, `delegated` and `autonomous` settings, stored since the first release of work management, now decide what an agent may do without a person: approve work as ready, merge a change it reviewed, close an item. The level comes from the item, else its story or epic, else the project's default, and the product's ceiling caps it. The item page states the effective level. People are never restricted by it.
- **"Done without you".** An item an agent closes at the autonomous level waits, on the Work home, the board and the item page, until a person acknowledges it.
- An agent never reviews or merges a change it opened or put a commit on, and no item can be done while one of its changes is open or in review. Neither can be configured.
- A product's autonomy ceiling can be set on the Products page. Metric `wikantik_work_gates_total{gate,outcome}` counts the gates agents meet.

### Changed

- **An agent can no longer close an item at the `supervised` level**, or approve refined work as ready (or bring cancelled work back) below `autonomous`; it could do both before. Projects default to `delegated`, where an agent still closes items, so only items, epics, projects or products set to `supervised` behave differently.
- A project member, not only a lead, may set an item's autonomy to something stricter than it inherits. Loosening it (including by moving the item under a looser epic or product), the `autonomous` level, and the "Allow direct" and "Done means" fields take a lead.
- Migration `V081` adds the `work_change` table and three acknowledgement columns on `work_item`.

## [2.5.24] - 2026-11-16

### Added

- **Work agents have a sponsor (work management phase 3a, still behind `wikantik.work.enabled`).** The person who registers an agent stands behind it. The agent has only what it was given (project membership, a role, queues) and can never read or do more than its sponsor could at that moment; this is looked up on every request, so demoting or removing the sponsor takes effect on the agent's next call and restoring them brings it back with nothing re-entered. A wiki administrator sponsor limits nothing.
- **Project leads register agents**, not only administrators, on `/work/agents`. A sponsor hands an agent on with "Release sponsorship"; a lead of a project it is in, or an administrator, takes it over. Every sponsor an agent has had is kept.
- **Agents have their own tokens.** An agent's credential starts with `wka_`, is shown once at registration and rotation, and is accepted on `/api/work/*` and `/work-mcp` only. New setting `wikantik.work.api.rateLimit.perKey` (default 20 requests a second per credential on `/api/work/*`).
- The claim sweeper also ends claims whose holder's sponsor lost standing through a change made elsewhere (a wiki group, the administrator role, a deleted account). The log records these, and those caused by membership changes and takeovers, as "sponsor access removed".
- A project's member list says when an agent's row has no effect and why.

### Changed

- **An API key is never an agent.** A key with the `work` scope acts as its owner and rotates and revokes like any other key; the agent badges and the 409/503 refusals on the key pages are gone. Migrations `V079` and `V080` add the sponsor and credential tables and drop the link between agents and API keys.
- A request carrying an agent token, like one carrying an API key, never becomes a browser session, even with a login cookie on the same request.
- On `/api/work/*`, a database or user-directory outage while identifying the caller now answers 503, not 500.

### Upgrade notes

- Before upgrading a deployment that has agents registered under 2.5.23, retire them or revoke their API keys: afterwards such a key is an ordinary personal `work` key. After the upgrade each remaining agent has no sponsor and no token; an administrator takes it over and rotates it.
- Rolling back to 2.5.23 after migration `V080` has run breaks that version's Agents page and agent registration (it reads a column `V080` drops). Projects, boards and items are unaffected; roll forward again to restore agents.

## [2.5.23] - 2026-11-16

### Added

- **Work management, phase 2: agents (still behind `wikantik.work.enabled`).** An instance admin registers agents and queues at `/work/agents`. An agent is a named actor with its own API key, shown once at registration and at rotation; a project lead adds it to a project like any other member. Work is assigned to a person or to a queue. An agent claims a ready or in-review item from a queue it serves, which moves the item to in progress, and the claim lapses unless renewed (`wikantik.work.claim.expiryMinutes`, default 240).
- **An agent endpoint, `/work-mcp`.** It accepts only an API key with the new `work` scope and offers nine tools: `get_work_context`, `list_claimable`, `get_item`, `claim_item`, `update_item`, `comment_on_item`, `handoff_item`, `release_item` and `create_item`. The same key works on `/api/work/*`. An agent sees only the projects it is a member of and never acts with its key owner's access; items it creates start as drafts, and a person moves a draft forward.
- **A log of assignments and claims** at `/work/log` and `/work/{project}/log`. It lists every assignment, claim, renewal, release, expiry and status move with who did it. Every ending of a claim is recorded with its cause: released, moved, reassigned, access removed, agent retired, project archived or expired.
- New metrics for claims, and `wikantik_work_sweeper_alive`, which reads 0 if the background task that expires claims has stopped. Migrations `V076`–`V078` add the tables, columns and index.

### Changed

- **Agent keys are managed only on the Agents page.** "My API keys" and the admin key page show them with a badge and no Rotate or Revoke buttons, and the server refuses both with a 409. While work management is not running, a key with the `work` scope cannot be rotated from "My API keys".
- **A request that carries an API key never becomes a browser session**, on `/api/work/*`, `/work-mcp`, the other MCP endpoints and `/tools/*`, even if it also carries a login cookie.
- Archiving a project releases its claims at once. An unclaimed item in a queue is ready or in review, never in progress.
- Registering, renaming, rotating and retiring agents and queues is written to the admin audit trail.
- A dialog taller than the window now scrolls inside itself instead of being clipped.

### Fixed

- A database outage while checking an API key no longer makes valid keys fail as "invalid" for the following minute; the request gets a 503.

## [2.5.22] - 2026-11-15

### Fixed

- **A `-Dwikantik.*` system property now overrides the configured value for every setting.** The property loader merged system properties under malformed keys, so an override only worked for settings read through one particular helper and was silently ignored for the rest, including `wikantik.work.enabled`. System properties are now merged under their exact names.

## [2.5.21] - 2026-11-15

### Added

- **Work management, phase 1 (off by default).** A new `wikantik-work` module keeps projects, epics, stories and tasks as first-class rows in `work_*` tables, not as wiki pages. Each project has a key, its own members (viewer, member or lead; users or groups) and a board; products are instance-wide. Items carry a kind (software, documentation, admin), status, priority, dates, an assignee, a parent, comments, links and a hand-off action. The UI lives at `/work`: project home, board with drag between columns, item and epic pages with in-place editing and conflict review, a dates view, an activity feed and project settings. The REST API is `/api/work/*`. Switch it on with `wikantik.work.enabled = true`.
- **Work is invisible to non-members.** Someone who is not a member of a project gets the same 404 for a project, item or comment that exists as for one that does not, and work never appears in wiki search, page rendering or link resolution. Item and comment text renders through the Markdown pipeline in a restricted mode that does no page lookups. People are shown by display name; logins appear only to instance admins.
- **Every change is recorded.** An append-only event log holds each status move, field edit, hand-off, comment, link, membership change, settings change and archive, with who did it. Nothing is hard-deleted: items are cancelled and projects archived (archived projects are read-only). Migrations `V074` and `V075` add the tables and grants.
- Later phases (agent queues and a work MCP endpoint, changes and autonomy levels, deployments and incidents) are designed in `docs/superpowers/specs/2026-11-15-work-management-design.md` and not built; their policy columns are stored but have no effect yet.

### Changed

- Markdown link rendering has a "links as typed" mode (`Context.VAR_LINKS_AS_TYPED`) used by work text. Ordinary page rendering is unchanged.

## [2.5.20] - 2026-11-15

### Added

- **Reader comments are now a feedback loop for publishing agents.** A new-comment form carries a checkbox, "Agents may respond to this comment", ticked by default. Two admin MCP tools expose the threads readers left open to agents: `list_comment_threads` (by page or cluster) and `respond_to_comment_thread`, which replies, resolves or dismisses with a required written body. A thread closes once: the first agent to resolve or dismiss wins and a second is refused. The commenter is told through the existing mentions feed.
- **A trust rule for agent responses.** A comment is marked trusted only when its author was signed in and could edit the page when posting. An agent may resolve a thread only when it holds a trusted human comment; otherwise it can reply or dismiss. Comment bodies reach agents as data, with each comment marked trusted or not.
- **Dismissed threads.** `dismissed` is a third thread status beside open and resolved. The reason stays visible as the agent's closing comment and the thread can be reopened. Agent comments show an "agent" badge and are stored under `agent:<client name>`, so a client cannot post under a member's name. Migration `V073` adds the columns; existing threads become available to agents but carry no trusted comment until an editor replies.

### Fixed

- **Headings no longer show a zero as a lowercase "o".** The display font drew old-style figures, so "Stage 0" read as "Stage o"; headings now use lining figures.
- **Resolving or reopening a missing comment thread no longer reports success.** The REST handler returned the new status even when nothing changed; it now returns 404.
- A non-boolean `agentAvailable` value on thread creation returns 400 instead of a server error.

### Changed

- **Production embeds on the wiki host.** The prod compose file maps `host.docker.internal` to the host so the wiki can use an embedder running there; the deployment docs describe the on-host iGPU embedder, with the previous inference host as the fallback. Dev and the integration suite embed from a separate host.
- The admin MCP now has 22 tools; `docs/admin/McpAgents.md`, the server instructions and the `wiki-content` skill describe the comment inbox.

## [2.5.19] - 2026-11-14

### Fixed

- **Search finds restricted pages for callers allowed to view them, even when the embedder is down.** `/api/search` ran its BM25 half as a guest, so a page in a private cluster (or under a page ACL) was dropped before the caller's own view check, and a viewer or admin could find it only through the dense half, or not at all while embeddings were unavailable. The lexical search now runs as the caller (`ContextRetrievalService.retrieve(query, caller)`). MCP `retrieve_context` and `/tools` `search_wiki` still search as a guest.

### Changed

- **Dependencies upgraded.** Backend: Lucene 10.6.0, pac4j 6.6.1, mcp-sdk 2.2.0, Jackson 2.23.0 / 3.3.0, Bouncy Castle 1.87, Guava 33.8.0, jsoup 1.24.1, OpenTelemetry 1.68.0, Tika 4.2.0 and junrar 8.1.2, nibor autolink 0.12.0, and the Maven plugins. `anthropic-java` is removed (unused since 2.5.15). Frontend: vitest 5.0.5, KaTeX 0.19.1, Mermaid 12.2.0 and minor bumps. Held: `@codemirror/view` at 6.43.13 (6.43.15 misplaces ArrowDown on wrapped lines) and google-auth-library at 1.57.0.
- **Test infrastructure:** `bin/run-tests.sh` can use an external embedder (`IT_EMBED_URL`, from the environment or `.env`) instead of starting a local Ollama container, and the non-dense IT modules no longer reach any embedder.

## [2.5.18] - 2026-11-14

### Fixed

- **A save can no longer re-key an existing page.** Saving a page with a `canonical_id` that differs from the id already bound to its slug, when the new id is unknown, now keeps the bound id (WARN logged). Bulk content rewrites had minted new ids for existing pages, leaving them indexed under the new id while their ownership, verification, comments and citations stayed on the old one, with a "slug is already claimed" WARN on every start (21 pages in production). Re-saving an affected page repairs it.
- **Deleted pages no longer come back into search.** A save queued for indexing just before a delete was written after the delete, putting the deleted page back into the Lucene index until a search tripped over it (found by the 2026-11-14 write soak). The index drain now skips pages that no longer exist.

- **MCP tool help no longer teaches the old argument name.** The `write_pages` input example and description still showed `pageName` for each page, which the schema refuses; several tools' error messages (`delete_pages`, `mark_page_verified`, `verify_pages`, `preview_structured_data`, `read_page`, `update_page`, and the knowledge `get_page`/`read_pages`) also named the old arguments. They now say `slug`/`slugs`. A test checks every declared input example of both MCP endpoints against the tool's own schema.
- The load-test harness opens MCP sessions on protocol `2025-11-25` and checks the negotiated version, so it no longer logs an "unsupported protocol version" WARN per session.

### Changed

- **Release images are `linux/amd64` only.** The arm64 leg was built under QEMU emulation, made every release slower, and once hung for hours. There is no ARM deployment target; restore `linux/arm64` in `release.yml` if one appears.
- **Operator scans are cached.** `/admin/content` broken block references and `/admin/audit/verify` are cached like `/admin/embeddings/pages-without-frontmatter`, for `wikantik.admin.scanCacheTTL` seconds (default 30; `0` disables). The audit verify reply adds `verifiedAt`, the time the chain was really checked. **Renamed key:** `wikantik.admin.kg.pagesWithoutFrontmatterCacheTTL` is replaced by `wikantik.admin.scanCacheTTL`.
- **"LLM activity" is now "Embedding activity".** It only ever recorded embedding calls. Keys `wikantik.llm_activity.*` are now `wikantik.embedding_activity.*` (same defaults), the endpoint `/admin/llm-activity` is now `/admin/embedding-activity`, and the admin tab and overview card are renamed to match.
- **Metric renamed:** `wikantik_hub_summary_synthesis_total` is now `wikantik_hub_summary_overlay_total`. It counts the template summary overlaid on hub pages for agents, and no model is involved. The admin overview key `hubSynthesis` is now `hubSummaryOverlays`.

## [2.5.17] - 2026-11-13

### Fixed

- **Similar pages no longer re-rank the whole wiki on every call.** Context retrieval asks for the related pages of every result page, and each ask scored and sorted every page centroid: 44% of all CPU under the soak profile. Each page's ranking is now computed once per centroid snapshot (10 minutes), with the caller's view filter and limit still applied per call. CPU per request fell 41%, mean latency 30% and p95 latency 38% (`loadtest/results/CAMPAIGN-2026-11-13.md`).
- **Scans over a page body are linear.** Link, citation, plugin and tag scans on the save and read paths no longer rescan the body once per unclosed `[`, which cost about 2 s per scan at 40 KB and minutes at the 256 KB page cap.
- **The load-test harness targets the requested host and really writes.** A `BASE_URL` or `--base-url` from the caller now wins over `loadtest/loadtest.env`. The write scenario uses the current admin MCP argument names (`slug`, `slugs`) and valid display math, and its checks fail a batch write or delete that refused a page. Before, the scenario saved nothing while every check passed.

### Changed

- The generated front page declares a title and summary, carries one `<h1>`, and no longer links the private home-lab hub.

## [2.5.16] - 2026-11-12

### Added

- **Private clusters.** `wikantik.access.privateClusters` and `.viewers` hide every page in the listed clusters (and their sub-clusters) from everyone except Admin and the viewer groups, on every surface. Default blank (off). See WikantikOperations section 1.12.
- **Content dates.** Sitemap `lastmod`, the news sitemap and JSON-LD `dateModified` now use a content-changed date (`page_content_dates`, migration `V072`) that moves only on a substantial body edit (`wikantik.seo.contentChange.minPercent`, `.minWords`). Backfill with `POST /admin/seo/content-dates/backfill`.

### Changed

- `/` serves the front page server-rendered with canonical `{base}/`; `/wiki` and `/wiki/` redirect 301 to `/`.
- The browser title is `{title} - Wikantik`, matching the server-rendered title (a title that already contains "Wikantik" is used as is, on both sides); server-rendered pages carry one `<h1>` and no "JavaScript is required" text.
- These apply to every install, with or without private clusters:
  - `/api/changes` and `/api/outbound-links` now check view permission and leave out pages the caller may not view.
  - `/api/bundle?debug=rankings` is admin-only and its `k` is capped. Scripts that read the rankings must log in as an admin.
  - The export pickers (`/api/export/options`), the cluster list and its counts (`/api/structure/clusters`, MCP `list_clusters`), `cluster_status.member_count` on `/api/pages/{name}` and MCP `list_stale_citations` cover only what the caller may view. A cluster with no member the caller may view is not listed.
  - The page-listing plugins (`IndexPlugin`, `UnusedPagesPlugin`, `UndefinedPagesPlugin`, `ReferringPagesPlugin`, `ReferredPagesPlugin`, `ReferringUndefinedPagesPlugin`, `RecentChangesPlugin`, `HubSetPlugin`) list only pages the reader may view, and their output is never cached across readers. `IfPlugin page=` and `HubSetPlugin hub=` treat a page the reader may not view as missing.
  - The for-agent projection (`/api/pages/for-agent/{id}`, MCP `get_page_for_agent`) names in `agent_hints.prefer_pages`, a hub's synthesized summary and `stale_citations` only pages the caller may view.
  - A hub's server-rendered JSON-LD `hasPart` names only members the caller may view. Server-rendered pages whose content depends on the reader (hubs, plugins, transclusions) keep a validator for anonymous readers only; a signed-in reader's copy is sent `Cache-Control: private, no-store`.
  - Hidden nodes in the page graph snapshot have opaque ids, no longer derived from the page name.

## [2.5.15] - 2026-11-09

### Removed

- **The remaining chat-LLM code paths are deleted.** The bundle's LLM listwise section reranker
  (`wikantik.bundle.reranker.*`, the `llm` stage of `wikantik.bundle.rerank.chain`) and LLM query decomposition
  (`wikantik.bundle.decomposition.*`) were measured, rejected and default-off; they, `OllamaChatRequest` and their
  `/admin/llm-activity` recording are gone (the panel stays and still records embedding calls). Wikantik now performs no
  chat inference, so `wikantik.genai.mode` is `full | none`; `embeddings-only` is still accepted as a legacy alias for
  `full`. `wikantik.bundle.rerank.chain` keeps its `mmr` and `metadata-boost` stages.
- Migration `V071` drops the vestigial `drift_sweeps.shacl_checked` column (the SHACL check it recorded left with the Knowledge Graph).

### Changed

- The shipped default for the embedding Ollama URL is now `http://localhost:11434` (was the no-longer-resolvable `inference.jakefear.com`). Deployments using a shared inference host set it explicitly (prod already does via `WIKANTIK_EMBEDDING_BASE_URL`).
- Content-opportunity `agent_gap` suggestions no longer tell editors to curate the (removed) Knowledge Graph; they now say to write or extend the section that answers the query. Opportunity text is computed at read time, so no stored rows carry the old wording.
- Retrieval-quality admin: the mode filter offers only `bm25`/`hybrid`, and `POST /admin/retrieval-quality/run` rejects a retired mode (`hybrid_graph`, `hybrid_graph_weighted`) with a 400 naming the valid modes. Historical runs of retired modes still display.
- `WikiEngine.initKnowledgeGraph()` renamed `initDataSourceSubsystems()`; Knowledge Graph wording removed from stale comments; Selenide `KnowledgeGraphVisualizationIT` renamed `PageGraphVisualizationIT`.

### Fixed

- `bin/remote.sh pages-push` now syncs with `-rltvz` instead of `-a`. Archive mode copied the local staging
  directory's permissions onto the remote pages directory, stripping its setgid bit, so every page the wiki saved
  afterwards came out `root:root 0640` and unreadable to the deploying user.

## [2.5.14] - 2026-11-09

### Fixed
- **For-agent projections no longer point agents at a removed tool.** A tagged page with no authored
  `mcp_tool_hints` synthesised a hint to `/knowledge-mcp/search_knowledge`, which left with the Knowledge Graph in
  2.5.12; it now points at `retrieve_context`.

## [2.5.13] - 2026-11-08

### Removed
- **The Knowledge Graph is deleted (step 2 of its removal).** Everything 2.5.12 switched off is now gone from the
  code: LLM entity extraction, the judge, KG curation and proposals, the inclusion policy, hub discovery and hub
  proposals, the `[{Relationships}]` plugin, the KG CLIs and `bin/kg-*` scripts, the KG REST and admin endpoints
  (now 404), and the KG config keys (`wikantik.knowledge.enabled`, `wikantik.knowledge.extractor.*`,
  `wikantik.kg.*`, `wikantik.kg_policy.enabled`, `wikantik.hub.discovery.*`, `wikantik.hub.overview.*`,
  `wikantik.hub.reviewPercentile`, `wikantik.ontology.incremental.enabled`) along with their Docker and Terraform
  pass-throughs. Migration `V070` drops the 15 KG tables (`kg_nodes`, `kg_edges`, `kg_proposals`,
  `chunk_entity_mentions`, `hub_*` and the rest); `kg_content_chunks` and `content_chunk_embeddings`, which serve
  dense retrieval, stay. Production's KG tables were archived before the upgrade.
- **The ontology is pages and concepts only.** The 9 entity classes, the 21 KG relationship predicates, the SHACL
  edge shapes, `/id/entity/*` and `/admin/ontology/violations` are gone; `get_ontology` reports the content classes
  and the concept scheme, with an empty `objectProperties` list. A page type the ontology does not know now maps to
  `wk:Article` instead of the removed `wk:Concept`. The drift dashboard's `shacl` family is retired.
- The `wikantik-it-test-knowledge-disabled` integration-test module is gone with the flag it tested.

### Changed
- Wiki pages that documented Wikantik's own Knowledge Graph are marked retired (`status: archived` and a notice),
  and the live MCP and architecture pages were updated for the 20-tool admin and 16-tool knowledge MCP servers.

## [2.5.12] - 2026-11-08

### Changed
- **The Knowledge Graph is retired (step 1: switched off, code kept).** `wikantik.knowledge.enabled` now defaults to
  **false**. With it off, nothing reads the KG tables (`kg_nodes`, `kg_edges`, `kg_proposals`, entity mentions, the
  inclusion policy, hub discovery): the KG services are not built, the ontology projects pages and concepts only (the
  next full rebuild purges entity graphs, so `/id/entity/*` stops resolving), and the KG MCP tools are not registered
  (admin-mcp: `list_proposals`, `inspect_proposals`, `propose_knowledge`, `review_proposals`, `curate_edges`,
  `curate_nodes`, `query_nodes`, `search_knowledge`, `list_orphaned_kg_nodes`; knowledge-mcp: `discover_schema`,
  `query_nodes`, `get_node`, `traverse`, `search_knowledge`, `find_similar`). Setting the flag to `true` revives the
  backend until the deletion release; an ArchUnit freeze rule stops new code from depending on KG classes. Dense
  retrieval, chunking, bundles and briefings are unaffected.
- **All Knowledge Graph UI is gone.** The reader `/knowledge-graph` viewer, the Knowledge Graph and KG-policy admin
  pages, Hub Discovery and Hub Proposals, the overview's KG cards, the editor's Knowledge tab and the "Include in KG"
  frontmatter field are removed (existing `kg_include` values are kept and ignored). Content Embeddings and LLM Activity
  moved to a new **Admin › Embeddings** page; its status now reports the real dense-retrieval index (model, dimension,
  pages and chunks embedded) through `GET /admin/embeddings/status`, and the frontmatter backfill moved to
  `/admin/embeddings/{pages-without-frontmatter,backfill-frontmatter}`.
- **"Similar pages" and agent `relatedPages` come from page embeddings.** Each page is represented by the centroid of its
  chunk embeddings. The reader panel previously fed page names into Knowledge Graph node similarity and linked to entity
  names that are not pages; `retrieve_context` and `search_wiki` related pages previously came from extracted entity
  mentions. Suggestions are filtered to pages that exist and that the caller may view.

## [2.5.11] - 2026-11-07

### Changed
- **Collaborative editing is on in production.** wiki.wikantik.com runs with `wikantik.collab.enabled=true` and
  `wikantik.collab.draft.retentionDays=30` since 2026-11-07, after a stress pass through Cloudflare (four concurrent
  editors with outside saves, publishes, a rename and a delete mid-edit; abuse and rate-limit probes). The shipped
  defaults are unchanged (off, keep drafts forever). `docs/MultiEdit.MD` section 15 records the decisions: drafts are
  kept 30 days, no per-group gate, and the `/api/collab/` per-IP limit stays at 100 requests a second. The week-long
  soak and the default flip remain open.

## [2.5.10] - 2026-11-07

### Added
- **Collaborative editing: shared drafts, publishing and attribution (dark).** Behind `wikantik.collab.enabled`
  (default off), several editors can edit one page at once in a shared draft that survives closing the editor, and
  **Save** becomes **Publish**. A banner shows who has unpublished changes and when they last edited; publishing goes
  through a dialog with the diff, the changed frontmatter fields and the contributors; and every published version
  records its contributors, shown by display name in the page history. Discard, offline-draft import, and Convert and
  publish for legacy-syntax pages are included. Operators get `collab.*` audit entries, `wikantik_collab_*` metrics,
  draft retention (`wikantik.collab.draft.retentionDays`, default keep forever), an admin drafts list and purge
  (`GET`/`DELETE /admin/collab/drafts`), and a k6 load scenario (`loadtest/collab-load.js`); the page and for-agent
  payloads carry `draft_active`. Not enabled anywhere by default: the default-on checklist is in `docs/MultiEdit.MD`
  section 15, and the user guide is `docs/user/CollaborativeEditing.md`.
- **Collaborative editing: presence, tags and outside writers (dark).** Behind `wikantik.collab.enabled` (default off),
  editors on the same page now see each other's carets and names, co-edit tags and other frontmatter fields, and have
  saves from the REST API, MCP, renames and the directory watcher merged into the live draft. A page rename takes the
  session to the new name, and a delete freezes the draft until someone with `createPages` recreates the page. Page
  reads fail loudly instead of reading as missing or empty, so a provider hiccup cannot empty a draft. Not enabled
  anywhere by default; see `docs/MultiEdit.MD` section 15.

### Fixed
- **A strict-mode save could be silently overtaken.** A save carrying `expectedVersion` checked the version before the
  pre-save filters ran and outside any lock, so an unguarded save landing in between was overwritten. The check now runs
  under a per-page lock together with the write, and `PageSaveHelper.saveTracked` reports the version this call wrote.
- **A refused stale save no longer runs the pre-save filters.** A strict-mode save whose `expectedVersion` is already
  stale now fails before the filters, so refused retries no longer count against the spam filter. The identical-text
  check also runs under the page lock.
- **Renames and deletes could silently revert or resurrect a concurrent save.** A rename read the page text unlocked
  and re-wrote it under the new name after the move, reverting a save that landed in between. A delete could also land
  between a guarded save's check and its write, so the save recreated the page. Each referrer's link rewrite had the
  same problem, losing a save of that referrer. Renames now hold the old and new names' save locks, taken in name order,
  across the checks, the read, the move and the re-write. Referrer rewrites, ACL rewrites, deletes, version deletes and
  every `putPageText` take the page's save lock. An ACL rewrite also fires `POST_SAVE_BEGIN`, so render caches flush.
  The page cache also no longer stores a page it read just before a delete or a write invalidated it, so a deleted
  page no longer reads as still existing.
- **A save that persisted but then failed in its post-save handling no longer looks like a failed save.** The save now
  throws `SavedButPostSaveFailedException`, a `WikiException` subtype that carries the version written. This includes
  a post-save `RuntimeException`, which used to surface unwrapped. REST `PUT`/`PATCH` answer 200 with the saved version
  and a generic `post_save_failed` warning; the cause goes to the server log only.

### Changed
- **Every `/api/*` filter is now async-capable.** The request-metrics filter times async requests to completion and
  request correlation ids are cleared on the request thread; groundwork for upcoming editor work, no behaviour change.
- **`/api/collab/*` gets its own per-IP rate-limit bucket** (`WIKANTIK_RATELIMIT_SESSION_PERCLIENT`, default 100/s).
  Requests carrying an `Authorization` header always use the default bucket. Turning the rate limiter fully off now
  also requires the session limit to be 0.

## [2.5.9] - 2026-11-06

### Security
- **A long paragraph no longer takes minutes to parse** (#129). flexmark's heading factory (0.62 through 0.64.8) rebuilt the open
  paragraph's text on every line that starts with a non-letter, so 4,000 lines of `> %x` took 5.6 s and a page at the
  256 KB cap took minutes, on every uncached view and (since 2.5.8) inside the structural-index update. Every flexmark
  parser is now built by `FlexmarkParsers`, which asks flexmark's heading factory only about lines that could start a
  heading; the same lines now parse in milliseconds. Parses are unchanged: node-for-node and HTML-identical to flexmark's
  over every production and repository page. ArchUnit rule F-1 (`FlexmarkParserArchTest`) forbids `Parser.builder(..)`
  anywhere else.

### Fixed
- **`$$` display math follows the page's block structure** (#128). The reader's `$$` pre-pass was a code-blind regex; it
  now finds blocks with a flexmark parse using the editor's rules: `$$` lines inside a fenced code block stay code (they
  used to break the block), a ```` ``` ```` line inside the math is math (the generated fence is longer than any inside
  it), a block ends with its list item without leaving a stray fence that swallowed the rest of the page, and a `$$`
  closer at any indent closes, in the editor too. The rewritten text is identical for every production and repository
  page. Directive-shaped text inside math is hidden from readers wherever the math is, as it was in plain math.
- **`$$x$$` in prose reads the same everywhere** (#128): `$` + inline math `x` + `$`, as the page renders it. The editor
  preview pane and the math lint read it as one `$$…$$` span.

## [2.5.8] - 2026-11-06

### Changed
- **Tags and comments come from the reader's parse.** The server's hand-written code/math/comment/tag masks
  (`ObsidianComments`, `MathMask`, `QuotedFences`, the GFM table scanners, `InlineTagMasks`, `InlineTagSyntax.scan`) are
  deleted; `ReaderComments` and `ReaderTags` read the same parse the page renders from, so the inline tags a page lists,
  indexes and filters by now match the rendered tag links exactly. The structural index rebuilds itself at every
  startup; **after deploying, rebuild the Lucene search index** (`bin/trigger-rebuild-indexes.sh`, which drives
  `POST /admin/content/rebuild-indexes`) so its stored tag sets are recomputed.
- **The editor reads `%%comments%%` the way the page renders them** (#127). Where the editor and the render disagreed,
  the render wins: tables follow flexmark (several header rows, no column-count match, code and math kept whole across a
  `|`); `$$x$$` written inline is not math; a code span or `$` math opened inside a `[[wikilink]]` defeats the link;
  display math ends with its list item; CRLF text reads like LF. The live-preview table widget draws every header row
  and keeps extra body cells.
- **Guards:** a checked-in differential fixture (2,000 generated documents, LF and CRLF) pins editor and server comment
  ranges to each other with an empty allow list, and an independent render oracle pins the server to the rendered page.
  `bin/reader-text-diff.sh <ref> <pagesDir>` compares what readers see (text, comment ranges, inline tags) between a
  release and HEAD over a page corpus; it exits 3 when any page shows readers more.

### Fixed
- Tag filters (`list_pages_by_filter`, retrieval filters) read inline tags from the structural index instead of
  re-reading every candidate page's body.

### Removed
- **wikantik-api:** `ObsidianComments`, `MathMask`, `QuotedFences`, the `GfmTable*` scanners, `InlineTagMasks`,
  `InlineTagSyntax.scan`, `InlineTagSyntax.normalisedTags`, `InlineTagSyntax.writtenTags`, `InlineTagSyntax.Tag` and the
  `findableTags(List, String)` overload (use `ReaderComments` / `ReaderTags` in wikantik-main, and
  `findableTags(List, List)`). Nothing outside this repository consumed them.

## [2.5.7] - 2026-11-03

### Changed
- **One editor dialect.** Live preview reads math, `%%comments%%`, `==highlight==`, inline `#tags` and `[[wikilinks]]`
  from the editor's one syntax tree (Lezer extensions in `src/utils/dialect/`) instead of per-construct line scanners and
  a hand-written code/math mask. The editor's base is CommonMark + GFM without subscript, superscript or emoji, which the
  reader does not support either. Each construct is pinned to the reader by a shared fixture and guarded by a linear-time
  test. Block-id `^markers` stay a pattern read on tree nodes.
- **The gate runs the frontend.** `bin/run-tests.sh` now runs `eslint` and `vitest run --coverage`, and both fail the
  run. The WAR build reuses `node_modules` installed from the same `package-lock.json` + `package.json`
  (`FORCE_NPM_CI=1` forces a reinstall), and `mvn clean` no longer deletes it. Docker builds and fresh checkouts always
  run `npm ci`.

### Fixed
- **#126: a `%%comment%%` in a table could be shown to readers** when other rows held `$`: a table row's `$` paired with
  the next row's as inline math, which hid the comment from the comment mask. Table blocks are now detected (pipe-less
  too) and math never crosses a cell or a row.
- **An unterminated `$$` line hid every later comment's markers**, so the comments after it were shown to readers. An
  unclosed `$$` is now text.
- **Server code mask:** a code span may cross a line break inside a paragraph; a fence in a list item ends with its
  item; on CRLF pages a new list item ends a code-span run; indented code in a list item starts four columns past its
  content; an HTML comment block holds no code. Checked against flexmark over the production corpus: the mask now
  disagrees with the reader on 51 characters, down from 3,600, and the comments and tags it yields are unchanged on
  every page.
- **Tags:** a `#tag` right after a block-quote marker (`>#foo`) is indexed, and a `#tag` inside an unresolved
  `[reference]` renders as a tag, so the page and the index agree.
- **Live preview:** nothing inside a `%%comment%%` is decorated; a click on a wikilink's closing `]` opens it; display
  math follows the reader's rule (blank lines inside, a full-line `$$`, never outliving its container); an escaped `=`
  ends a highlight; deeply nested highlights no longer crash the editor; two keystroke-time quadratics (comment scan,
  display-math lookahead) are linear.

## [2.5.6] - 2026-11-01

### Added
- **Pasted images upload as attachments.** Paste as Markdown now keeps images that arrive embedded as `data:` URIs
  (Google Docs, Word and web copies): each PNG, JPEG, GIF or WebP becomes a page attachment named
  `pasted-image-…`, linked at the spot where it appeared. A paste brings in at most 20 images, each image may be at
  most 25 MiB decoded, and the whole paste at most 64 MiB. A placeholder holds each image's place until its upload
  finishes. A failed upload removes only its own placeholder. On a page not yet saved, the uploads wait for
  "Save and upload". SVG, `blob:`, `file:` and `cid:` images are dropped, and the toast says how many were skipped.
- **Inline `#tags` (Obsidian).** A `#tag` in prose renders as `<a class="tag inline-tag" href="/search?tag=…">` in the
  reader and the editor preview, and counts wherever tags are found: the Lucene `tags` field, the structural index
  (`list_tags`, `list_pages_by_filter`, `/api/structure`), and the tag view `/search?tag=x` (no `q`), which lists the
  pages carrying a tag. A tag's identity is its normalised form (lowercase, `/` to `-`): `#Foo`, `#foo` and a
  frontmatter `Foo` are one tag, `#a/b` is `a-b`, and tag filters compare normalised forms. Frontmatter tag chips now
  link to the same view. The rule (one implementation, `InlineTagSyntax`, mirrored by a shared fixture): the `#` follows
  a line start or whitespace, the tag needs a non-digit (`#123` is text, `#fff` is a tag), and headings, code, math, links
  and `%%comments%%` are never tagged. SEO keywords, feeds, the sitemap and JSON-LD stay frontmatter-only. Live preview
  chips tags (`cm-lp-tag`, off the caret line, text never replaced); typing `#` and a letter completes from the tags in
  use, most used first. The vault importer no longer lifts inline tags into frontmatter: they stay where they were written.
  Tags are compared and counted by normalised form only at comparison points (filters including the MCP `list_pages` and
  `retrieve_context` tag filters, the tag view, tag counts, export by tag, the Lucene field); every page's own tags keep
  their written form in chips, the ontology and tool hints. Tag counts (`/api/structure/tags`, a cluster's tag
  distribution, `list_tags`) now cover only pages the caller can view, which also closes an existing leak of restricted
  pages' frontmatter tags. The tag view pages with a correct total instead of stopping at 500. Raw HTML (attributes,
  `<style>`/`<script>` bodies), table cells, headings inside quotes and lists and link text follow the same rule in the
  index, the reader and both editor modes.
- **`==highlight==` (Obsidian).** `==text==` renders as `<mark>` in the reader and the editor preview, and live preview
  styles it (`cm-lp-mark`, delimiters hidden off the caret line). Same flanking rules as strikethrough: `a == b` and
  `== x ==` stay text, `==**x**==` nests, only a run of exactly two `=` pairs; code and math are never processed.
  `Mod-Shift-H` (or the palette's Highlight) highlights or un-highlights the selection; a highlight may cross a soft line
  break, as in the reader; excerpts and summaries drop the delimiters. Paste-as-Markdown turns `<mark>` into `==…==`.
- **`%%comments%%` (Obsidian) are hidden from every reader surface.** A comment, inline or over several lines, is removed
  from the rendered page and its server-rendered data island, `?format=md|json`, excerpts and summaries, the for-agent
  projection, briefings, chunks and embeddings and the search index, block listings, link previews and embeds, and the
  editor preview. For anyone who cannot edit the page it is also removed from `GET /api/pages`, diffs and vault exports.
  A comment is not structure either: a link inside one is no Page Graph edge or backlink, a `cite://` inside one is no
  citation, a commented-out `# H1` is no title, and a comment-only paragraph is no block (block ordinals and copy block link
  match the reader; a block inside a comment cannot be linked or embedded). Live preview dims it with its `%%` visible, and
  `Mod-/` (or the palette's Toggle comment) wraps or unwraps the selection (it replaces the stock HTML-comment toggle). Code
  (fences in quotes and callouts included), Mermaid fences and math are never read, for an opening `%%` or a closing one,
  and an unterminated `%%` stays literal. Comments are hidden, not private: editors and their view of history show them,
  and an access rule inside one is still enforced. The vault importer now keeps `%%` comments instead of stripping them.
  **Upgrade note:** search-index rows, chunks and embeddings written before this release keep any comment text until they
  are rebuilt. After upgrading, the operator should run the rebuild once: `POST /admin/content/rebuild-indexes`
  (`bin/trigger-rebuild-indexes.sh`; Lucene and chunks), then re-embed (`bin/kg-rebuild.sh --skip-extract` does both).

### Fixed
- **Configuration reference: wiki directive syntax in description prose is now shown as code.** Text such as
  `[{ALLOW edit Charlie}]` or `[{TableOfContents}]` in a key's description was published bare, where the wiki
  renderer would execute it. It is now quoted as an inline code span (#106). Pushing the regenerated `WikantikConfigurationReference` page to an install
  that holds the old page also lifts that page's stray `[{ALLOW edit Charlie}]`, which had restricted its editing to
  Charlie; its effective access changes (it becomes editable by anyone with edit rights).
- **Markdown render cost is bounded.** A crafted `{…}` run could make the attributes extension quadratic or overflow the
  stack. The render's parse now reads through the same budget as the access-rule check; over budget, the page is
  re-parsed without attributes (and, failing that, shown as escaped preformatted text), and the result is cached (#105).
  The parse budget is disarmed once a parse succeeds, so later work on the same render is not charged against it.
- **A page rename no longer overwrites a page with empty text.** When the provider could not read the page's text,
  the rename carried on and wrote an empty page; it now aborts and leaves the page as it was.
- **`GET /api/structure/pages` now returns `total` and `next_cursor`** so a client can page through every match; `limit`
  is clamped to 1000 (and `limit=0` is read as 1).
- **MCP page descriptors gain an additive `inlineTags` field** (the page's inline `#tags`, as written), in
  `list_pages_by_filter`, `get_page_by_id` and `list_clusters` (hub descriptors) output. Existing fields are unchanged.

### Security
- **Deleted accounts show as "former member", and their logins cannot be registered again.** A hard delete now records
  the login in `deleted_logins` (V065) before the account row goes (a failed write aborts the delete). Old content by
  that login shows "former member" instead of the raw login, and self-registration, admin create, SCIM create and a
  rename onto it all refuse it ("this login name belonged to a deleted account"); matching ignores case, like live login
  uniqueness. Deletions made before this release have no tombstone and stay as written. An SSO sign-in with a deleted
  account's login is refused until an admin releases the name (see the operations runbook) (#107).
- **Page access rules have one reader, and a rule it cannot read locks the page.** Two readings used to set a page's
  ACL and disagreed on several shapes, so what was enforced depended on whether the page had been rendered first (and
  could be the union of both). The ACL now comes only from the page text, read once per version; a render never sets
  it. Where the intent is plain the text is a rule: a one-line `[{ALLOW view Admin}]` in body text as before, and now
  also a rule wrapped over lines (its lines joined with single spaces), `ALLOW` or the permission in any case
  (`[{allow VIEW Bob}]` reads as `ALLOW view Bob`), and a space after the brace. An escaped `\[{ALLOW …}]` is literal
  text, as are rules in code spans and code blocks. Directive-shaped text that the old readings disagreed on — `DENY`,
  `ALLOWED`, a rule in frontmatter, an HTML block, math or a link with a target, a permission the parser refuses, or a
  page that cannot be parsed within budget — locks the page to administrators until it is fixed (the lock is logged
  once per version). `DENY` locks in any case and after any whitespace (`[{deny …}]`, `[{ Deny …}]`), wherever it is
  outside code — frontmatter, HTML, math and links included — because the same spelling of `ALLOW` is enforced. A
  wrapped rule whose line break falls inside a name with no comma beside it (`Jane` / `Bob`: one name or two?) locks
  too. Other text neither old reading took for a rule (`[{Allowance}]`, a rule in a YAML code span) stays text. Readers who may not edit the page never see a rule the wiki enforces. ACL rewrites
  edit exactly the rules the reader found, and leave documentation examples alone (#104).
  An access rule inside a `%%comment%%` is still a rule, and it locks the page too (shape `IN_COMMENT`), and a save that
  adds one is refused: commenting a rule out does not disable it. Delete the rule, or put it in a code span. A rule whose
  status as code or not-code changes when comments are stripped also locks the page.
  **Upgrade note:** shapes the reader now takes for rules for the first time (wrapped over lines, case variants,
  a leading space) can add principals to an existing rule on the same page. On installs other than the maintainers'
  (whose corpus audited with no change), run `AclShapeAuditCli --dir` against a copy of the page store before
  upgrading and review every page flagged `changed`; see the operations runbook, section 1.9.1.
- **A save cannot lock a page, and administrators see why a page is locked.** Every save that goes through the page
  save pipeline (the editor, REST, MCP and the importer; only two in-process writers bypass the check, the ACL rewrite and a page
  rename's rewrite of the pages that link to it, both machine-generated) refuses a text that
  adds an access rule the reader cannot read — otherwise any editor could lock a page out, themselves included, by
  typing `[{DENY …}]`. The check reads the text that is stored, after every save filter has rewritten it, so a rule
  that only a filter spells out (a YAML escape in the frontmatter, decoded when the frontmatter is re-emitted) is
  refused too. Pages written outside the pipeline (the startup corpus, files placed in the page store, a page rename's
  verbatim copy) are not checked; `GET /admin/content/locked-pages` finds those. REST answers 422 `access_rule_shape`
  with one `ACCESS_RULE_SHAPE` violation per rule (shape; the body line the editor shows, or the frontmatter `field`;
  text; and how to write it instead: canonical `[{ALLOW …}]`, or a code span to show the syntax). A refusal lists at
  most 50 violations and states the total count;
  `update_page`/`write_pages` return the same violations. A disputed rule the stored page already holds may stay, so
  an administrator can still save other fixes to a locked page. For administrators only, the page payload carries
  `accessRules: { locked, reasons }` and the page shows a banner listing each reason by body line or frontmatter
  field; `GET /admin/content/locked-pages` lists every locked page (#104).
- **The `list_metadata_values` MCP tool is now view-gated.** It no longer returns values that come only from pages the
  caller cannot view.

## [2.5.5] - 2026-11-01

### Added
- **Live preview is complete, and it is the default editing mode.** Off the cursor's line the editor now draws
  GFM tables as tables (click a row to edit its source), `[{…}]` plugin, variable and access-rule lines as
  labelled chips, footnotes, reference-style links (when the definition exists), `<url>` and bare-URL links,
  backslash escapes, underlined headings, and HTML blocks as muted markup. ArrowUp/ArrowDown move into tables,
  diagrams, math and embeds instead of jumping over them. Switching modes never changes the page text.
- **The editing mode is a per-user preference**, saved to your account (Preferences → Editor → "Default editing
  mode"; `editorMode` on `GET/PUT /api/auth/profile`). New users start in live preview; a choice made in a
  browser before this release moves to the account once. Pages in legacy JSPWiki syntax stay in source mode.

### Changed
- **Bare URLs, `www.` addresses and email addresses in page text are now links on the published page**, styled
  like other external links (as on GitHub and Obsidian, and as the editor already showed them). Only web and
  email addresses are linked — never inside code, existing links, wikilinks or plugin lines.
- **Tables whose separator row uses fewer than three dashes (`|--|`) now render as tables** on the published page
  and in the Obsidian export (GFM rule); a separator row with no header row stays text.

### Fixed
- An Obsidian alias link `[[Page|alias]]` no longer makes a page look like legacy JSPWiki syntax (which made the
  editor refuse live preview).
- Saving a page without edits no longer creates a new version when save-time frontmatter (`canonical_id`,
  defaults) was added with different line endings from the page.
- `mailto:` and other scheme links are no longer shown as missing attachments in the editor preview.
- Live preview typing cost on large pages is back to the earlier baseline (link-reference definitions are carried
  through edits instead of re-scanned per keystroke).

### Testing
- New editor-mode compatibility suite: live preview over every repo page; every editor browser test runs in
  source and live mode; real-browser keyboard and whole-page round-trip tests; one fixture that checks the
  editor's live preview, its preview pane and the published page agree.

## [2.5.4] - 2026-11-01

### Added
- **Obsidian block references.** End a paragraph or list item with ` ^id` (or put `^id` alone on the
  paragraph's last line; for a table, list, quote, callout, code or math block put it on its own line after a
  blank line) to give that block an anchor. `[[Page#^id]]` and `[[#^id]]` link to it and `![[Page#^id]]`
  embeds just that block. Heading lines take no ids; ids are case-sensitive and the first occurrence wins.
  - **Reader:** a gutter button on each block copies `[[Page#^id]]` (or the URL), adding a 6-character id when
    the block has none and you can edit the page (a new page version, refused with a reload hint if the page
    changed meanwhile). Opening a `#^id` link lands on the block and briefly highlights it; hover previews show
    the block.
  - **Editor:** `[[Page#^` completes blocks (assigning an id on pick when needed), a "Copy block link"
    command, block ids in the preview and live preview (duplicates flagged).
  - **API/agents:** `GET /api/pages/{name}/blocks` lists a page's blocks; `POST` assigns an id
    (version-checked); `POST /api/pages/{name}/blocks/draft` reads the editor's unsaved text with the server's
    block model, so every id the editor adds or copies is the one readers will see. `/preview` and `/embed`
    accept `section=^id`. `get_broken_links` and the admin content
    page list links to missing blocks. Agents read and write markers as page text (no new MCP tools).
  - Block markers are removed from excerpts, search, chunk text and embeddings, `?format=md|json` and the
    for-agent projection, and kept in page source.
- **Paste as Markdown** in the editor: rich clipboard HTML (Google Docs, Word, Confluence, GitHub, web pages and
  this wiki) converts to Markdown. Mod-Shift-V and "Paste as plain text" paste verbatim; pasting a URL over a
  selection links it. Never converts inside code or on legacy wiki-markup pages.

### Changed
- The Obsidian vault importer keeps `^id` block markers and `[[x#^id]]` / `![[x#^id]]` links instead of
  stripping them (a combined `Heading#^id` fragment becomes `#^id`). Vaults imported before this release lost
  their block ids; re-import a vault to recover them.
- Rendered pages carry `data-block` ordinals on their own blocks (plugin output has none).

### Fixed
- Toasts no longer re-run reader effects: a toast after opening a `#fragment` link no longer scrolls back to
  the target.

### Security
- OpenTelemetry pinned to 1.67.0 (GHSA-ccrj-gw8r-854m, via anthropic-java-core and Selenium).

## [2.5.3] - 2026-10-28

### Changed
- `bin/check-plantuml.sh` starts about twice as fast and uses about half the CPU per run (≈0.6 s → ≈0.35 s for a
  page's diagrams): it jars the classes, trains a JDK 25 AOT cache once on a built-in sample (rebuilt when the
  classes, the classpath or the JVM change) and runs with the C1 compiler only. JVM log output goes to stderr, so
  `--json` stdout stays a pure report. If the jar or cache cannot be built, the check still runs, without them.
- `check-mermaid.mjs` caches compiled modules (Node 22.1+, `node_modules/.cache/check-mermaid`), ≈15% faster
  per run.

## [2.5.2] - 2026-10-26

### Added
- PlantUML fences accept `@startsalt` wireframes and `@startnwdiag` network diagrams, which PlantUML only recognises
  under their own start line. Every other policy rule still applies to them.

## [2.5.1] - 2026-10-26

### Added
- **PlantUML diagrams render.** A ` ```plantuml ` fence draws server-side as class, object, component,
  deployment, sequence, activity (fork/join, swimlanes), state, use case, timing, C4 and ArchiMate diagrams,
  in light and dark variants, in the reader, server-rendered pages, embeds and both editor previews
  (`POST /api/fences/render`). ` ```plantuml example ` stays code. `[[/wiki/Page]]` links in a diagram count as
  page references. Only `@startuml` diagrams are accepted; other `@start…` kinds are refused as unsupported.
- **`bin/check-plantuml.sh`** checks every PlantUML diagram in a file or folder (same contract as
  `check-mermaid.mjs`).
- New module `wikantik-plantuml`; 12 `wikantik.fences.plantuml.*` settings (kill switch
  `wikantik.fences.plantuml.enabled`).

### Security
- PlantUML runs in its SANDBOX profile with Graphviz unreachable (Smetana layout only): no file, URL or
  environment access, `!include` limited to the bundled C4 library, info/help/crash commands refused. Output SVG
  is scrubbed to an allow-list and spliced in after the HTML sanitizer; render caches hold signed placeholders
  only. Per-diagram timeout, bounded pool, byte-capped outcome cache and per-page diagram/time/size limits.
- Licensing: the shaded PlantUML MIT build ships with Ditaa (LGPL) removed and the stdlib stripped to C4, with
  the MIT and Smetana EPL-1.0 notices in `META-INF`; `PlantUmlLicenseArchTest` guards it.

### Fixed
- The Mermaid Expand dialog now suffixes `#id` selectors inside cloned styles, so expanded diagrams keep
  their styling.

## [2.5.0] - 2026-10-25

### Added
- **Mermaid diagrams render.** A ` ```mermaid ` fence now draws as a diagram in the reader, the editor preview,
  the live preview and inside `![[embeds]]`; ` ```mermaid example ` stays code. The source stays in the server
  HTML, `?format=md` and the agent view, with a Show source toggle and copy button. `click Node "/wiki/Page"`
  makes a node a real page link counted by backlinks, the Page Graph and broken links (renames do not rewrite
  it yet). Built on a general rendered-fence hook (`com.wikantik.markdown.extensions.fences`) for future
  renderers.
- **`wikantik-frontend/scripts/check-mermaid.mjs`** parses every Mermaid diagram in a file or folder
  (exit 0 ok, 1 broken diagrams, 2 checker failure).

### Security
- Diagrams are validated fail-closed on the server and in the browser against one shared fixture: `%%{…}%%`
  directives, front matter, `javascript:` and click callbacks are refused and shown as source with the reason.
  Mermaid runs at `securityLevel: antiscript` with forms and inline styles stripped from labels.

### Changed
- The reference manager's cache version is bumped, so the first startup rescans every page's links.

## [2.4.66] - 2026-10-24

### Changed
- **Briefing standing context is a rank-ordered prefix.** Once a tier-1 member's body does not fit the remaining
  budget, every lower-ranked member is a pointer however small, instead of a later short page being included
  ahead of the hub and contracts ranked above it. Cited pages follow the same rule independently of the members;
  pins are unaffected, and pointers past the first degraded page are built without reading their bodies.

## [2.4.65] - 2026-10-24

### Changed
- **Briefing tier 1 puts `type: runbook` members last.** In a cluster-scoped briefing, runbook members now
  sort after every non-runbook member (hub still first; each group keeps its in-degree, summary, recency order),
  so a cluster's densely cross-linked incident runbooks no longer outrank its contracts and reference pages in
  the standing context.

## [2.4.64] - 2026-10-24

Project-context separation for session briefings
([ADR-0011](docs/adr/0011-project-context-is-derived-from-citations.md)).

### Added
- **Tiered project scope in briefings.** A briefing for a cluster now draws on the cluster's members
  (tier 1), then on the pages outside it that those members link to (tier 2, origin `cited`), so a
  `roller` briefing carries the shared contracts Roller pages cite without any page declaring it.
  Tier 2 is ranked by citers, then reach (distinct citing clusters), and capped. The cited pages render
  under `## Contracts this project cites`; items carry the new `origin` value `cited` and a `cluster`
  field in JSON.
- **`elsewhere` pointers.** In `prefer` mode, task-relevant sections outside both tiers become one pointer per
  page under `## Elsewhere in the wiki` (grouped by cluster) instead of body text; `strict` drops them. They are
  ACL-gated like every other item and spend no budget.
- **Config keys** (declared in `ini/wikantik.properties`): `wikantik.briefing.sections_per_page` (4),
  `wikantik.briefing.candidate_pool` (36), `wikantik.briefing.scope.cited.enabled` (true),
  `wikantik.briefing.scope.cited.max` (12), `wikantik.briefing.elsewhere.max` (8),
  `wikantik.briefing.pointers.max` (30), plus the previously code-only `wikantik.briefing.enabled`,
  `wikantik.briefing.default_budget` and `wikantik.briefing.max_budget`.
- **`briefing_log` tier columns (V064).** `cited_count`, `elsewhere_count` and `scope_mode` record the tiers and
  effective scope mode of each briefing. DDL only; no read surface.
- **Unknown-argument warnings.** `GET /api/briefing` and `get_briefing` add `unknown argument: <name>` for each
  parameter they do not recognise, so `scope=strict` (the parameter is `scope_mode`) no longer silently runs as
  `prefer`. The request still runs with defaults. `assemble_bundle` is unchanged: `ContextBundle` has no
  warnings channel.
- **`BundleAssemblyService.assemble(query, BundleOptions)`.** An additive method with a `maxSections` override
  that the briefing uses for its candidate pool. `/api/bundle` and `assemble_bundle` do not call it.
- **Eval harness `eval/briefing-scope/`.** Eight cases seeded from the 2026-10-23 prod runs, a separation and a
  diversity score, and recorded baselines in `BASELINE.md`.

### Changed
- **Standing context is ranked by in-degree, not recency.** Cluster members are ordered hub first, then by how
  many other members link to them, then summary present, then `updated` newest first. A recently edited
  plan or runbook no longer outranks the pages the cluster is built around.
- **`prefer` mode turns out-of-scope sections into pointers.** They were appended as body text and spent
  budget on other projects' plans.
- **`pointerCount` (and `briefing_log.pointer_count`) counts only budget-trimmed pin and cluster items.**
  Cited pointers are counted in `cited_count` and `elsewhere` pointers in `elsewhere_count`.
- **Per-page cap on task-relevant sections** (`wikantik.briefing.sections_per_page`, default 4), applied to every
  briefing including ones with no clusters. It draws on a larger candidate pool, so the vacated slots are
  filled by other pages' sections rather than left empty.
- **"Available on request" is ranked and capped** (`wikantik.briefing.pointers.max`, default 30) for cluster
  members, in rank order instead of `updated` order. Cited pointers are bounded by
  `wikantik.briefing.scope.cited.max` and do not count against it, so a large cluster cannot starve the cited tier.

### Fixed
- **The query log records what retrieval found.** `ContextBriefing.retrievalCoverage` (JSON: `retrievalCoverage`) is
  the bundle's coverage before the cluster-scope partition; `GET /api/briefing` and `get_briefing` log its
  confidence and delivered-sections-plus-`elsewhere` as the result count, read from the pre-gate briefing. A prompt
  whose hits all lie outside the requested cluster used to log `0 / weak`, a false content-gap signal. In the
  response the ACL gate recounts `retrievalCoverage` over the sections the caller can view (the retrieval backend does
  not ACL-filter), and the markdown coverage line mentions the number of `elsewhere` hits.
- **`prefer` with only unknown clusters keeps its sections.** A typo in a project's configured cluster turned every
  retrieved section into an `elsewhere` pointer; it now degrades to an unscoped briefing (the warning remains).
  `strict` still drops everything.
- **A scope that cannot be computed no longer fails the briefing.** It degrades to unscoped with a
  `scope computation failed; clusters skipped` warning.
- **A member left out by the per-cluster cap is not reported as cited**, and its sections stay tier 1.

## [2.4.63] - 2026-10-23

Database and disk hygiene pass.

### Fixed
- **Page delete leaves rows behind.** A true page delete now retires the page's `canonical_id` and drops its
  owners, comment threads and outbound citations, and drops its chunks (with their embeddings and Knowledge
  Graph mentions) instead of leaving them retrievable until the next admin rebuild. Removed chunk ids are
  evicted from the in-process BM25 and dense indexes. Nothing is retired while the page file still exists
  (a failed file delete now throws instead of announcing the delete) or while another live page carries the
  same `canonical_id`. One delete fires one `PAGE_DELETED`.
- **Renames.** The structural index and the ontology now hear `WikiPageRenameEvent` (they only listened to the
  page manager, so renames went unnoticed until the next save or nightly reconcile). A rename re-keys the
  page's chunks so embeddings and mentions survive.
- **User delete.** Self-delete, admin delete and admin bulk delete share one `UserDeletionService`: it checks
  the login exists, then revokes API keys, group memberships, the trusted-author entry and remember-me cookie
  files (each fail-closed), orphans owned pages, deletes the profile and demotes the user's live sessions.
  Admin delete previously left API keys active and group memberships (including Admin) in place for a later
  account with the same login to inherit.
- **Temp files.** `Engine.findConfigFile` no longer leaves a `deleteOnExit` temp file on every lookup; the
  unused `<workDir>/attach-tmp` is no longer created.

### Changed
- **V063** drops 16 redundant or unused indexes (each covered by a primary key or unique index with the same
  leading column, or never used by any query).
- The profiling directory prunes the oldest finished JFR recordings when over its size cap instead of refusing
  to record.
- Tomcat access logs keep 14 days; every service in `docker-compose.cloud.yml` gets json-file log caps; the
  Docker image no longer carries the WAR in a layer (~150 MB smaller).
- Build hygiene: three IT WAR modules skip `~/.m2` install; `bin/agent-build.sh` prunes logs older than 7 days;
  `bin/deploy-local.sh` drops the legacy `data/` dirs and keeps only the newest Tomcat upgrade backup.

## [2.4.62] - 2026-10-22

Database and disk profiling fixes. Findings and repairs are written up on the wiki page
`WikantikDatabaseAndDiskProfiling` and in `loadtest/results/CAMPAIGN-2026-10-22-db-disk.md`.

### Fixed
- **Ontology store growth.** The ontology store grew without bound (79.7 GB in production) and each full rebuild
  wrote about 15 GB to disk.
  - The rebuild is now one write transaction, and rebuilding unchanged content commits nothing.
  - Compaction is scheduled from a persisted marker, so an overdue store (including production's) compacts
    5 minutes after startup.
  - The reconciliation rebuild first runs 10 minutes after startup.
- **"Rebuild indexes" was destructive.** `POST /admin/content/rebuild-indexes` deleted every chunk, which cascaded
  to every embedding and every Knowledge Graph entity mention. It now keeps unchanged chunks and their embeddings
  and mentions, sweeps only removed pages (never on an empty listing, never a page created mid-rebuild), and
  re-embeds only stale chunks.
- **Silent data loss on page writes.** Page text, page and attachment properties, attachment data and the
  reference-manager files were rewritten in place, and page write errors were swallowed (the save reported
  success). All are now written atomically (temp file, fsync, atomic rename, directory fsync), and failures raise
  `ProviderException`.
- **Incomplete page listings.** `getAllPages()` silently left out pages whose per-page cache entry had expired
  (60 s) inside the 300 s all-pages TTL, and a renamed page vanished from the listing. The listing is now an
  explicit snapshot.
- **Unaudited page saves.** Page saves were never audited, because the listener mapped an event that production
  does not fire. Each save now writes one `page.save` row naming the authenticated user.
- **Policy refresh on DB error.** A database error during a policy refresh published an empty grant set; the
  previous grants are now kept.
- **Lost audit batches.** A failed audit batch was dropped; it is now retried with backoff first.
- **Lucene index on shutdown.** The final commit, and the release of the index lock, could be lost when the
  indexer thread was interrupted at shutdown.

### Changed
- **Page saves.** Saves no longer commit ontology transactions on the request thread: page sync runs on a
  coalescing background worker. Saves went from 180–277 ms to 17–42 ms locally.
- **Lucene.** One long-lived writer and a shared reader replace a new reader per query and two writer commits
  per page update. The admin reindex went from 1,213 commits and 64 s to a single commit per drained batch.
- **Change feeds.** `/api/changes`, `/api/recent-changes`, `/api/me/pages` and `/feed.xml` are served from the
  page cache instead of re-reading hundreds of property files per request.
- **N+1 queries.** Verification lookups, related pages, bundle citation ids, KG proposal conflict flags (REST and
  MCP `list_proposals`), the page knowledge slice and the drift trend each run a constant number of statements.
  For example, `/api/pages/for-agent` went from 182 to 5 and `/admin/agent-grade-audit` from 2,377 to 5.
- **Embedding transactions.** Embedding no longer holds a database transaction across HTTP calls to the embedder.
  `Jdbc.forEachRow` with a fetch size now streams.
- **Startup.** Vectors are no longer loaded twice, and unchanged canonical-id rows are no longer rewritten on
  every boot.
- **Audit and login hot paths.** `last_login` writes are throttled to once per 5 minutes per login. The audit
  chain-head lookup prunes old partitions and checks partition existence once per month.
- **Connection pool.** The pool sets `connectTimeout=10`, `socketTimeout=300` and `tcpKeepAlive=true`. The dev
  context template no longer validates every borrow.
- **Log retention.** Rotated logs are deleted after 30 days (90 days for the security log).
- **CI.** The complexity ratchet, red since 2.4.60, passes again.

### Database
- Migration `V062__io_profile_indexes.sql`: indexes on `users(uid)` and `retrieval_runs(mode, started_at DESC)`,
  and a partial index for the KG judge claim.

## [2.4.61] - 2026-10-22

### Fixed
- Context bundles re-parsed every cited page on every request to work out the section links added in 2.4.60,
  which made bundle assembly roughly 1.6–1.8× as expensive. Each page's section anchors are now cached until the
  page's text changes.
- Since 2.4.59, a bare-metal Tomcat stopped with `shutdown.sh` never exited: the MCP SDK's idle-session sweeper
  thread kept the JVM alive. The next start (`bin/redeploy.sh`) then could not open the ontology store, so
  `/knowledge-mcp` came up with 10 tools and `/api/bundle` answered 503. The sweeper is now disposed when the
  webapp stops, and the Lucene search pool, whose idle threads held the JVM open for up to a minute after search
  traffic, now uses daemon threads. `bin/redeploy.sh` also waits for the old JVM to exit, not only for port 8080,
  and sends it SIGTERM after 30 s, so it never starts a second instance beside one that is still shutting down.
  Docker deployments were not affected: a container stop ends the JVM regardless.

## [2.4.60] - 2026-10-22

### Added
- Context bundles (`assemble_bundle`, `GET /api/bundle`) give each section a `url` that opens the wiki at that
  section: `wikantik.baseURL` + `/wiki/<page>#<anchor>`, site-relative when `wikantik.baseURL` is blank. A section
  below h3 links to its nearest h2/h3, and a section whose heading has left the page links to the page.
- `get_page_neighbors` on `/knowledge-mcp` (22 tools when fully wired): a page's 1-hop Page Graph neighborhood
  without page bodies — the pages it wikilinks to, the pages that wikilink to it, and its cluster siblings with
  each cluster's hub. Pages an anonymous visitor cannot view are left out.
- Clicking a heading's `#` anchor in the reader copies the section's link.

### Fixed
- Opening a link to a section (`/wiki/Page#section`) now lands on the section; it used to stop thousands of
  pixels away, because the browser scrolled the server-rendered page before the reader replaced it with a
  taller layout. The section is held in place while web fonts and math finish loading, until the reader scrolls.
- `retrieve_context` page URLs were bare page names (`"url":"HybridRetrieval"`); they are now reader links built
  from `wikantik.baseURL`, else the context path.
- `get_page_for_agent` no longer advertises a "typed relations" field it never returned.

## [2.4.59] - 2026-10-17

### Upgrade notes
- `docker-compose.prod.yml` no longer runs the CPU `ollama` embedding sidecar. Before deploying, set
  `WIKANTIK_EMBEDDING_BASE_URL` (and `WIKANTIK_EXTRACTOR_BASE_URL` for Knowledge Graph extraction) in the prod
  `.env` to an Ollama host that resolves from the container and serves `qwen3-embedding:0.6b`; without one,
  retrieval falls back to BM25. An existing `ollama` container is left running as an orphan: remove it with
  `docker compose ... up -d --remove-orphans`, and drop the `ollama-models` volume if nothing else uses it.

### Changed
- Tomcat 11.0.27 in the `Dockerfile` and `bin/deploy-local.sh` (HTTP/2 flow-control leak, chunked-body and
  DefaultServlet byte-range truncation fixes). Run `bin/deploy-local.sh --upgrade-tomcat` for a bare-metal install.
- MCP Java SDK 2.1.0. Both MCP endpoints now ping open sessions every 30 minutes and close sessions that
  have had no request and no open stream for 30 to 60 minutes; a client returning after that receives 404 and
  re-initializes, as it already must after a redeploy. Protocol version 2024-11-05 is no longer offered over
  Streamable HTTP, and a POST whose `Content-Type` is not `application/json` is refused with 415.
- Dependencies: anthropic-java 2.73.0 (brings `opentelemetry-api`; inert, no tracer provider is registered).
  Frontend: React 19.3.1, Cytoscape 3.34.4; ESLint 10.13.0 and Vitest 4.1.12 (dev only).

## [2.4.58] - 2026-10-14

### Upgrade notes
- People are now shown to each other by **display name** instead of login name (with Google sign-in a
  login is an email address). After deploying, in this order:
  1. Run the one-time cleanup that brings existing display names in line with the new uniqueness rule.
     `bin/db/one-shots/dedupe_display_names.sh` is a dry run; add `--apply` to commit. In each group of
     accounts whose display names match (ignoring case) the earliest-created account keeps its name and the
     others become `<name> 2`, `<name> 3`, ...; a blank or `@`-containing display name becomes `Member N`.
     It also gives every account with no stored user id one (the id keys @-mentions) and reports stored ids
     that cannot appear in a mention token. It prints display names only. Against the production container:
     `PSQL_COMMAND='bin/remote.sh psql --' bin/db/one-shots/dedupe_display_names.sh`
     (runbook: `docs/admin/WikantikOperations.md`).
  2. Rebuild the indexes (**Admin → Content → Index Status → Rebuild Indexes**, or
     `POST /admin/content/rebuild-indexes`) so chunk text and the Lucene content field lose access-rule
     directives and the search author field carries display names. Search is empty and the embeddings are
     rebuilt while it runs.
  3. Rebuild the ontology (`POST /admin/ontology/rebuild`) so the materialised `dct:creator` literals carry
     display names.
- Roll forward rather than back: once 2.4.58 has saved a page, running 2.4.57 again would show that author's
  login in page history.
- Comments written before this release can contain legacy `@login` text, because the old mention picker inserted
  `@<login>` (an email address under Google sign-in) and comment bodies are returned as written. To see whether
  yours do, run this read-only count (it names no one) through the same psql route as step 1 (for production,
  `bin/remote.sh psql -- -Atc "<the query>"`); zero means there is nothing to do:
  `SELECT count(*) FROM comments WHERE regexp_replace(body, '@\[[^]\n]{1,64}\]\(user:[A-Za-z0-9-]{1,64}\)', ' ', 'g') ~ '(^|[^A-Za-z0-9_])@[A-Za-z0-9._-]+';`
  It counts bodies containing an `@word` that is not a new-style mention token. A non-zero count means some
  bodies may carry a login (or just a word after an `@`): look at those rows and edit or delete the ones that do,
  since the wiki does not rewrite them.
- Page history written before this release is not rewritten. Authorship is stored as the login from now on and
  resolved to the account's current display name when read. Older entries hold the name their author had then
  and are shown as written, except an email address, which is shown as "unknown contributor".
- Display-name uniqueness is checked by the application, not by a database index, so there is no migration.
- Client-visible API changes: `GET /api/users/mentionable` returns `{users: [{id, displayName}]}` (no
  `loginName` or `fullName`); `GET /api/comment-threads` returns display names and adds `createdById`,
  `resolvedById`, `comments[].authorId` and a `mentions` map from user id to display name; `GET /api/auth/user`
  adds `userId` (absent when signed out); `mentionedBy` on `GET /api/me/mentions` is a display name. In
  `GET /api/pages/{name}`, `metadata.author` and `metadata.verified_by` that are logins come back as display names,
  except for a caller who can edit the page, who gets the stored frontmatter so the editor never saves a display
  name over a login; the server-rendered page's data island always carries the display names. Mentions are stored as
  `@[Display Name](user:<id>)`; a hand-typed `@login` still notifies but is shown as typed.

### Added
- Display-name rules (`ProfileNameRules`): required, 2 to 64 characters, no `@`, control or invisible
  formatting characters, not reserved, not another account's login, and unique ignoring case and
  surrounding whitespace. They apply to Preferences, Admin → Users, SSO provisioning and SCIM
  `name.formatted`. A malformed or reserved name is refused with `400` (SCIM `invalidValue`), a taken one
  with `409` (SCIM `uniqueness`).
- `PublicIdentity`, the one service that turns a stored login into the account's current display name for every
  non-admin surface (cached for 60 seconds, never throws).
- Preferences and Admin → Users label the field "Display name", check the rules in the browser and show the
  server's reason under the field. The login name stays visible to its owner, read-only.
- `bin/db/one-shots/dedupe_display_names.sh` and its offline guard `bin/tests/test-dedupe-display-names.sh`.
- `DisplayNameLeakProbeIT`: an account whose login looks like an email address edits, comments, is mentioned
  and is named in an access rule; every public surface is then asserted not to return the login.

### Changed
- SSO first login takes the display name from the IdP `name` claim when it passes the rules, adds ` 2`, ` 3`,
  ... when it is taken, and otherwise uses `Member N` (it used to fall back to the login). It never uses the
  email or login.
- `POST /admin/users` now requires a display name (`400` "A display name is required"). SCIM `POST /Users`
  without `name.formatted` creates the account as `Member N`, and a malformed or reserved SCIM name is `400`
  `invalidValue` (it was `409`).
- "My pages" lists the pages whose latest stored author is the caller's login, so a page last saved under a
  legacy full name reappears after its next save.
- The RecentChanges plugin no longer links author names (a link target would be the login).
- Saving a profile (your own or an administrator's edit) updates the live session's name at once.
- The mention picker lists display names and inserts `@[Display Name](user:<id>)`; comment chips show the
  person's current display name.

### Security
- Login names (email addresses under Google sign-in) are no longer exposed to anonymous visitors or other
  signed-in users. The page, list, history and recent-changes APIs, search, the for-agent projection, comment
  threads, mentions and the mention picker, `/feed.xml`, `/api/recent-articles`, the knowledge MCP, `/tools/*`
  and the public ontology (`dct:creator`) now return display names. Only the account's owner, `/admin/*` and
  the admin MCP server see logins.
- `[{ALLOW ...}]` and `[{DENY ...}]` directives, which name people by login, are removed from page text returned
  to callers without `edit` on the page (page API, `?format=md|json`, the diff endpoint, `/tools/get_page`,
  Obsidian export) and for everyone from the agent projection, `read_pages`, briefings, chunks and the Lucene
  index. Name groups rather than people in access rules.
- The recent-articles manager behind the feeds and `GET /api/recent-articles` no longer lists pages an
  anonymous visitor cannot view, and `GET /api/me/mentions` omits the comment snippet when the recipient
  cannot view the page.
- `/tools/search_wiki` and the RecentChanges plugin drop pages the caller cannot view. `search_wiki`
  over-fetches 20 results, filters, then trims, which narrows but cannot fully close a result-count oracle.
- The change note `mark_page_verified` records, `verified by <login>`, names the verifier by display name in page
  history, `/api/recent-articles`, the RecentChanges plugin and the for-agent `recent_changes`, notes written before
  this release included (an email address that is no account is shown as "unknown contributor").
- The `author` filter of `list_pages` and `retrieve_context` matches the name readers see, ignoring case, and never the
  stored login, so it cannot confirm authorship by login or email address. A frontmatter `author:` or `verified_by:`
  holding an email address that is no account is shown as "unknown contributor".

### Fixed
- The "My pages" list matched authors by full name as well as login, so accounts sharing a name saw each
  other's pages; it now matches the stored login exactly.
- The page-owner bootstrap compared the version author (a full name) with logins and almost never resolved
  an owner; the author is now a login.

## [2.4.57] - 2026-10-13

### Upgrade notes
- Approving a Knowledge Graph `new-node` proposal is now first-writer-wins: when a node with that name already
  exists it is left unchanged (logged at INFO), instead of having its type, provenance and properties replaced.
  Run the pending approved-proposal replay (`bin/kg-materialize-approved.sh`) only on 2.4.57 or later.
- `bin/kg-rebuild.sh --reset-kg` deletes only machine-tier `ai-inferred` nodes (SQL in
  `bin/db/kg-reset-machine-tier.sql`); human-approved nodes, and machine nodes that anchor a human-tier edge,
  survive. It used to delete every `ai-inferred` node, including approved ones.
- A standalone (non-JNDI) mail session now applies the documented defaults when the keys are unset:
  `mail.smtp.starttls.enable=true` and 5-second connect/read timeouts. Set a key explicitly to override.

### Fixed
- The audit log's Actor filter (`GET /admin/audit?actor=`, Admin → Audit) matched only `actor_id`, which no
  writer sets, so it never found anything. It now matches the actor principal (and `actor_id` when present).
- Admin-side API-key revocation (`DELETE /admin/apikeys/{id}` and bulk revoke) is now audited as
  `apikey.revoke`, one entry per revoked key, like the self-service path.
- Approving a Knowledge Graph `new-edge` proposal no longer rewrites an endpoint node that already exists.
  Both endpoints were upserted as placeholder `concept` nodes, which reset an existing node's `node_type`,
  provenance and properties (a `technology` node became a `concept`, so valid `implements` edges then failed
  the SHACL gate). A missing endpoint is still created as `concept`; an existing one is left unchanged.
- The generated configuration reference (`docs/ConfigurationReference.md` and the wiki page
  `WikantikConfigurationReference`) escapes a bare `$` in descriptions. Two of them paired into one inline-math
  span and rendered about 20 lines of the wiki page as a formula.

### Security
- SCIM no longer writes the `Admin` group. Membership of that group is administrator access, but
  `PUT`/`PATCH /scim/v2/Groups/Admin` rewrote its membership and `DELETE` removed it, so anyone holding the
  SCIM bearer token could make an account an administrator or remove every administrator. `POST`, `PUT`,
  `PATCH` and `DELETE` on the Admin group (any letter case) now return `403` without changing it, logged at
  WARN and audited as `DENIED`. Change administrators in **Admin → Security → Groups**.
- `GET /api/users/mentionable` (the @-mention autocomplete) answered anonymous callers with login and display
  names for every active account — with Google sign-in, login names are email addresses. It now requires a
  signed-in session (401 otherwise), and the comment UI no longer calls it for signed-out visitors.
- The privacy policy (`/privacy-policy.html` and the wiki page `PrivacyPolicy`) is rewritten to match what the
  site actually collects and shares (Cloudflare, Google Fonts, Google sign-in, cookies, logs, retention); the
  terms no longer mention Facebook sign-in.

## [2.4.56] - 2026-10-12

### Upgrade notes
- The container image and `bin/deploy-local.sh` now install PostgreSQL JDBC driver 42.7.14, replacing 42.7.4.
  The driver is fixed to the version the test suites run against, and `bin/tests/test-entrypoint.sh` fails
  if the two diverge. Re-run `bin/deploy-local.sh` and restart Tomcat to replace the driver in a bare-metal
  install. Earlier versions of the script only downloaded a driver when none was present, so they never
  replaced an old one. A JDBC URL whose `requireAuth` excludes every authentication method, or names none,
  is now refused rather than ignored (see Security).

### Changed
- Dependencies: anthropic-java 2.71.0, Caffeine 3.3.1, HttpClient 5.6.5, OWASP Java HTML Sanitizer
  20261011.1; test and build tooling Selenide 7.19.0, Selenium 4.51.0, SpotBugs 4.10.5, versions-maven-plugin
  2.23.0. Frontend: @codemirror/language 6.13.1, Vite 8.3.4, happy-dom 20.14.6.

### Security
- PostgreSQL JDBC driver 42.7.14 (CVE-2026-107314, CVE-2026-107315). Production loads the driver from
  Tomcat's `lib/`, which held 42.7.4, a version in the affected range of CVE-2026-107315: a value shorter
  than its declared length could be padded with bytes from earlier statements on the same connection.

## [2.4.55] - 2026-10-11

### Added
- `WIKANTIK_JVM_MAX_RAM_PERCENTAGE` container variable: the Java heap's share of the container memory limit
  (1–99). It overrides the image default of 70%, so a deployment can raise its memory limit for off-heap
  headroom without the heap taking most of it. A malformed value stops the container at startup.

### Changed
- docker1 production (`docker-compose.prod.yml`): the wiki container's memory limit rises from 2G to 3G and
  its heap share falls to 50%, so the heap stays at about 1.5G and the extra gigabyte goes to off-heap
  memory and cached index pages.

### Security
- Frontend: KaTeX 0.18.11 (GHSA-238p-pmpm-9mq7) and source-map-js 1.2.2 (GHSA-68fv-2mgg-jv7q).

## [2.4.54] - 2026-10-06

### Upgrade notes
- The full-admin MCP API-key scope is renamed from `mcp` to `mcp_admin`. Nothing breaks: existing `mcp`
  keys keep full admin access and `"scope": "mcp"` is still accepted when minting (it mints `mcp_admin`).
  Each use of a key stored as `mcp` logs a WARN from `com.wikantik.auth.apikeys.LegacyScopeUseLog` with the
  key id, label, principal, client IP and User-Agent (at most hourly per key and address), and the API-key
  screens mark such keys "legacy 'mcp'". Re-mint them as `mcp_admin` and update the clients. Migration
  `V061` allows the new value.
- Page ACL user entries are login names only. An entry naming a full or wiki name now grants nobody,
  even when one account holds that name. Search the page store for `[{ALLOW` and replace display names
  with login names before deploying.

### Changed
- API-key scope `mcp` is now `mcp_admin`; `mcp` remains an alias (see Upgrade notes).

### Security
- A page ACL user entry is resolved by login name only. Before, a full or wiki name held by one account
  resolved to that account, so an entry naming someone who had no account yet could be claimed by
  taking that name as a full name, once the ACL was next read.

## [2.4.53] - 2026-10-05

### Upgrade notes
- **Before deploying, run the pre-upgrade authorization checks in
  [docs/admin/Security.md](docs/admin/Security.md#upgrading-to-2453-authorization-checks)
  ("Upgrading to 2.4.53").** The upgrade changes no data, but access is now decided by login name:
  - group members that are not login names (for example an `Admin` member stored by full name) lose
    their membership. Startup logs a `WARN` listing such members, and an `ERROR` for the `Admin` group;
  - `role`- or `group`-typed policy grants that name a user stop matching that user; re-create them as
    `user` grants with the login name;
  - `user`-typed grants whose principal is not a login name grant nothing;
  - page ACL entries that name a shared display name stop granting. ACLs live in page
    bodies: search the page store for `[{ALLOW` and use login names.
- Pages removed from the shipped page set (`LeftMenu`, `LeftMenuFooter`, `MoreMenu`, `TitleBox`,
  `CopyrightNotice`, `InstallationTips`, `ApprovalRequiredForUserProfiles`, `EditFindAndReplaceHelp`,
  `RecentArticlesTemplate`, `Community`, `WikiWiki` and the `CSS*` pages) stay in an existing page store
  as ordinary pages. Delete them if you do not want them listed in search
  and the sitemap.

### Security
- The bootstrap admin override (`wikantik.admin.bootstrap`) requires an authenticated login session.
- Database policy grants are matched by principal type: `role` and `group` rows match only roles and
  groups, and `user` rows match only an authenticated session's login name.
- Group membership matches login names only. A user entry in a page ACL resolves to exactly one
  account (login name first, then a full or wiki name only one account holds) and matches only that
  account's login. A shared full or wiki name grants nobody; a name no account holds matches only a
  session whose login is exactly that name (a container-authenticated user without a wiki profile),
  never a full or wiki name.
- Numbered wiki names (`JohnSmith2`) are read back from the user store instead of being re-derived from
  the full name, so a second account sharing a full name can be saved again and its session no longer
  carries the first account's wiki name. A login or wiki name that collides on save is refused with a
  generic message (SCIM `409 uniqueness`; admin create/update and self-service `400`).
- A full or wiki name may not equal a built-in role, `Admin`, a role or group in use, or another
  account's login name. This applies to self-service and admin profile edits, SCIM and SSO provisioning.
- Self-service API keys are limited to the `tools` and `mcp_read` scopes for non-administrators,
  including on rotation.
- Connector credentials are bound to the scheme, host and port they were stored for, and the check fails
  closed when the stored origin is unknown.
- Tomcat 11.0.22 → 11.0.26 (CVE-2026-55956 and 11 other fixes) in the Dockerfile, `bin/deploy-local.sh`
  and the root pom (the integration-test container).

### Changed
- Two accounts may share a full name ("John Smith"). Wiki names stay unique: the second account gets a
  numbered wiki name (`JohnSmith2`), which is kept when an identity provider re-sends the same name.
  SCIM returns `409 uniqueness` only for a reserved name or another account's login name.
- SCIM `POST /Groups` returns `409 uniqueness` for a group name that is an account's login, full or wiki
  name. The admin group editor accepts only existing login names as members.
- Documentation reorganised into `docs/user`, `docs/admin`, `docs/developer` and `docs/archive`, verified
  against the code; the README is rewritten and the shipped help pages describe the React UI.
- Every caught exception is now logged; `NoSwallowedExceptionsTest` guards against new silent catch blocks.
- Line-coverage floors raised (`wikantik-api`, `wikantik-connectors`, `wikantik-extract-cli` 0.88;
  `wikantik-ingest`, `wikantik-jdbc` 0.90); PMD complexity baseline 105 → 99 entries.
- Dependency updates: anthropic-java 2.68.0, commons-lang3 3.21.0, Lucene 10.5.2, owasp-html-sanitizer
  20260924.2, pac4j 6.5.9, google-auth-library 1.54.0, Guava 33.7.2, httpcore5 5.4.4, Mockito 5.24.0,
  Selenium 4.50.0, ArchUnit 1.5.1; frontend CodeMirror commands 6.11.1, Vite 8.3.2, ESLint 10.12.0.
- UI: form hint text is styled as secondary text; connector-wizard type cards and Page Graph toolbar
  buttons show a visible hover state in both themes.

### Removed
- JSPWiki-era default pages and the es, ru and zh_CN page translations.
- The deprecated `SSOAutoProvisionService.provisionIfNeeded(String, UserProfile)` overload; use the
  three-argument form with the IdP subject.
- The SystemInfo page's "Base address" row (it showed the servlet context path, which is blank at ROOT).

### Internal
- Four intermediate commits of the PMD burn-down (`4e448bd28b`, `6daf357642`, `c26657773b`,
  `5382865aaf`) do not compile on their own; the extracted classes landed in `28a10ed7f8`. Skip them
  when bisecting.

## [2.4.52] - 2026-10-04

### Security
- jackson-core pinned to 2.22.3 (GHSA-7hhh-6rmp-j9qf, GHSA-p6pp-m3f8-5c89: two JSON-parsing denial-of-service
  advisories). Tika's CAD parser module pulled 2.22.1 onto the document-ingestion and extractor-CLI classpaths;
  the deployed WAR already resolved 2.22.3.
- brace-expansion 5.0.9 → 5.0.12, a frontend build-time dependency of ESLint (GHSA-6j4f-fj2g-mc7p,
  GHSA-qhr7-859c-m2p7, GHSA-q2hr-2g5m-vwhr). Not part of the shipped application.

## [2.4.51] - 2026-10-03

### Changed
- Performance: the first read of a freshly saved page no longer runs a full render-grade parse just to read its
  metadata when the page has no `[{…}]` markup (most pages) — the frontmatter is all the metadata there is.
  Renames of widely-linked pages ~55% faster, Obsidian import ~15% faster, the startup link rescan ~13% faster.
- Performance: embedded page bodies (`![[Page]]`) are reused between page views while they do not depend on the
  viewer, and refreshed with the embedded page's other render caches (its save, a save of a page it links to,
  delete, rename, attachment change). A page embedding 25 large pages renders ~5x faster (~55 ms → ~12 ms) and
  allocates ~83% less per view. The view-permission check still runs for every viewer.

## [2.4.50] - 2026-10-03

### Added
- Editor Live Preview: an Obsidian-style editing mode that renders markdown in place (headings, emphasis,
  links and `[[wikilinks]]`, images and attachment embeds, page embeds `![[Page]]`, quotes and callouts,
  rules, bullets, KaTeX math) while the lines you are editing show raw source. Task checkboxes are
  clickable (one undo step). Toggle with the toolbar's **Live** button, `Ctrl/Cmd-E`, or the command palette's
  "Toggle live preview"; the choice is remembered per browser (default: source). Tables, HTML and plugins stay source.
- "Open today's daily note" command (palette and `Ctrl/Cmd-Alt-N`): opens or starts `YYYY-MM-DD` as an article
  tagged `daily-note` (in the `journal` cluster when a hub declares it).
- Obsidian vault import: upload a zipped vault, review a dry-run plan (new / existing / reserved / failing pages,
  attachments, clusters and hubs to create or join), then import it as a background job with per-page results.
  Folders become clusters (or one chosen cluster, or none); links are kept as native `[[ ]]` and re-targeted only
  where a page name had to change; referenced attachments are imported, unreferenced and blocked ones reported.
  `POST /api/import/obsidian/{plan,apply}`, `GET /api/import/obsidian/jobs/{id|current}` (createPages), config
  `wikantik.import.{maxUploadBytes,maxUncompressedBytes,maxEntries,maxPages,maxConcurrent}`. No schema change.
- Native Obsidian-style wikilinks and embeds: `[[Page]]`, `[[Page|Alias]]`, `[[Page#Heading]]`, `[[#Heading]]`,
  `![[Page]]`, `![[Page#Heading]]`, `![[Owner/file.png|300]]` render in pages and the editor preview and are
  understood by the Page Graph, backlinks, rename, unlinked mentions, `?format=md`, excerpts and Obsidian export.
  `[[` targets resolve case-insensitively and by title/alias. The `[[` completion now inserts native syntax.
- `GET /api/pages/{name}/embed` (rendered embed body, view-gated) and `GET /api/pages?names=…&resolve=true`.
- Config `wikantik.embed.maxChars` (20000).
- Page embeds render per view under a budget of 25 per page render (repeats reuse the first render);
  past the budget, with plugins disabled (`/api/convert`) or for a same-page `![[#H]]`, an embed shows
  as a plain link. References for pages already using `[[ ]]` are rebuilt once the title index is
  ready at startup.

### Changed
- Performance: the final-HTML render cache is now active (repeat views ~1.5 ms → ~0.01 ms) and is refreshed on
  save, delete, rename and attachment changes; renames of widely-linked pages are ~13x faster; reference data
  is written to disk at most every 5 s; Obsidian import ~2.5x faster. Editor: typing with the preview open on
  a 2,000-line page ~184 ms → ~1.5 ms per keystroke (large pages refresh the preview after a short pause);
  live preview cost no longer grows with page length; initial JavaScript ~519 → ~258 kB gzip.
- The editor parses GitHub-flavoured markdown (tables, strikethrough, task lists) in both modes, like the
  editor preview.
- Published pages now render `~~strikethrough~~` and GitHub-style task lists (`- [ ]` / `- [x]` as read-only
  checkboxes). Strikethrough is double-tilde only everywhere, as in Obsidian, so `~5 min to ~10 min` stays plain text.
- Inline math follows the Pandoc/Obsidian `$…$` rule on the published page, in the editor preview and in live
  preview: a closing `$` followed by a digit is not math (`$20,000 and $30,000` is plain text) and `\$` inside a
  formula is a dollar sign (`$c_o = \$1.00$`). Pages whose math needed it were repaired to keep their intent
  (audit: `docs/superpowers/specs/2026-10-02-gfm-and-inline-math-alignment.md`).
- KaTeX loads only for pages that contain math (initial load ~283 → ~198 kB gzip).
- `[{InsertPage}]` now renders the inserted page as its own real page, so plugins and variables inside
  it (`AliasPlugin`, `{$attr}` fallbacks) see the inserted page, not the host.

### Fixed
- Concurrent page saves no longer corrupt the reference (backlink) maps.
- Creating a Knowledge Graph node whose existing source page is excluded no longer fails with a null result.
- `RenderingManager.textToHTML` no longer writes viewer-sensitive renders (ACL-aware plugins, embeds) to the
  shared HTML cache.
- The legacy-syntax converter emits `\[` for JSPWiki `[[` escapes so its output can never form a wikilink.
- `disableAccessRules()` / `textToHTML(..., parseAccessRules=false, …)` now takes effect for Markdown pages.
- Unit tests no longer leak SSO configuration between test classes.

### Security
- Page variables (`[{$name}]`) no longer read HTTP request parameters or session attributes; previously
  `?msg=<b>…</b>` was rendered into the page and cached for every viewer.
- The render filters can no longer be switched off with a request parameter (`wikantik.runFilters`), and a
  render that skipped the filters is never cached.
- Pages included with `[{InsertPage}]` (and the new `![[embeds]]`) no longer apply their own `[{ALLOW}]`/`[{DENY}]` rules to the host page; previously an authorised view of a host could restrict it — or, when the included page granted wider access, widen it — for every later reader.
- `POST /api/convert` renders on a throwaway page; previously `[{ALLOW}]` lines and frontmatter in the
  converted text could rewrite the live ACL and attributes of a shared page (the front page) until the
  page cache refreshed.
- Pages containing `![[embeds]]` or `[{InsertPage}]` are served without an ETag (`private, no-store`), so
  a browser can no longer revalidate one viewer's rendering for another viewer after a logout.

## [2.4.29] - 2026-10-01

### Added
- Editor workspace: quick overlay (Ctrl-K/Ctrl-O pages with title/alias/fuzzy ranking, Ctrl-P commands,
  full-text and create rows); command palette shared with the toolbar and a `/` slash menu; link hover
  previews (read view and editor) and Ctrl/Cmd-click to open links from the editor; type-aware page
  templates for all five page types; `aliases:` frontmatter field; outgoing unlinked mentions in the
  editor rail; heading/frontmatter folding; tag autocomplete; Obsidian callouts (`> [!type]`,
  foldable `+`/`-`) in pages and the editor preview; endpoints `GET /api/pages/{name}/preview`,
  `GET /api/page-templates`, `POST /api/mentions/scan`; `GET /api/pages?q=` ranks titles, aliases
  and fuzzy matches.
- `GET /api/pages` gains `q=` (ranked, ACL-filtered page search) and `names=` (existence check,
  up to 50 names, ACL-filtered) for the editor.
- Editor: paste/drop uploads of images and files; live link completion (`[[`, `](`, `#` headings,
  and "Link to new page"); preview signals (missing-page links, plugin/directive chips, citation
  badges); syntax highlighting of fenced code in the editor, preview and page view; restore a
  previous version by opening it in the editor; side rail with live outline and backlinks, plus a
  word-count status bar.
- `GET /api/export` (with `/preview` and `/options`): Obsidian-vault zip export scoped by
  clusters, tags, type and status, with 0-2 outbound-link hops, a manifest and ACL checks per hop.
  New wiki permission `export`, granted to Authenticated by migration V060. Config
  `wikantik.export.maxPages` (2000) and `wikantik.export.maxConcurrent` (2; over the cap returns 429).

### Changed
- In-app navigation away from an unsaved draft now asks first (the editor's Cancel uses the same dialog).
- Editor workspace polish: the quick overlay shows page titles (with the page name muted), labelled
  sections, a single full-width selection, platform-aware key hints (Ctrl+B on Linux/Windows, ⌘B on Mac), word-start fuzzy matching
  (so "bond" no longer matches BackgroundJobProcessing) and a pinned "Search full text" / "Create page"
  footer; `GET /api/pages` entries carry `title` when it differs from the page name. Themed slash and
  link-completion popups with per-kind icons, logical slash ordering and short "Callout: X" labels;
  fold markers only on headings, frontmatter and code fences, with a visible fold placeholder; callout
  `[!type]` markers styled as markers in the source; real buttons in the guard dialog, mention rail and
  draft banner; a tidier link-preview card; SVG callout icons.
- Obsidian-export heading anchors now match the page view's slugs, so links to headings containing
  `_`, `&`, non-ASCII characters or repeated hyphens resolve. Previously exported vaults keep
  their old anchors.
- Missing-page links (`class="createpage"`) are now styled in the reader view.

### Fixed
- Removing a field in the structured frontmatter editor now removes it on save (`replaceMetadata`
  was dropped by the client); the new-page dialog detects existing pages beyond the first 500;
  Ctrl/Cmd-K inside the editor no longer also opens the search overlay.
- Renaming an attachment, converting wiki markup, restoring a draft or reloading after a save conflict no longer races typing in the editor; converting while you type now refuses rather than discarding your edits.
- Hovering a link to a missing page on the read view now shows the "Not created yet" preview card;
  "Leave without saving" on a non-SPA link no longer triggers a second browser prompt; a page body
  that starts with a horizontal rule no longer loses editor highlighting, folding and the slash menu.
- Dark mode: the frontmatter form, shared select/combobox/tag inputs, comments drawer, code-copy
  button, derived-page banner and drift progress bar no longer render white or unreadable (undefined
  colour tokens are now a build-time test failure); secondary text in the new editor surfaces meets
  WCAG AA contrast.

### Removed
- The unused page-locking API (`PageManager.lockPage/unlockPage/getCurrentLock/getActiveLocks`,
  `com.wikantik.api.pages.PageLock`, `PageLockService` and its reaper thread) and the config key
  `wikantik.lockExpiryTime` (an existing override is now ignored).

### Security
- The operator attachment policy (`wikantik.attachment.maxsize/allowed/forbidden`) is now enforced
  on the REST upload path the SPA uses (`POST /api/attachments/{page}` returns 413/415); previously
  only the legacy servlet honoured it. Admins remain exempt.

## [2.4.28] - 2026-09-26

### Changed
- Permission decisions and non-rendering page reads no longer force a full markdown parse.
  `PageManager.getPage` routes through `CachingProvider.refreshMetadata`, which runs a full
  flexmark parse (plus a second inside `collectLinks`) purely to populate `[{SET}]` page
  variables. An ACL decision reads none of them: `PermissionFactory.getPagePermission` uses only
  the page's wiki and name, and inline `[{ALLOW ...}]` ACLs are resolved independently by
  `DefaultAclManager.getPermissions` from the raw page text behind its own version-keyed cache.
  `DefaultAuthorizationManager.decide`, `PermissionFilter.permissionFor`, `WikiPageFormatFilter`
  and `PageResource.doGet` (unless `render=true`) now use the metadata-free
  `getPageWithoutMetadata` accessor, matching what `filterViewable()` already did on the batch
  path. JFR on a production-shaped host attributed **11.6% of all CPU** to `refreshMetadata`;
  it is now **0.15%**. Measured across n=4 baseline vs n=3 post-fix 3-minute runs at 40/10 VUs
  against an 18,792-chunk corpus: **-18.2% CPU per 1,000 requests** (non-overlapping
  distributions, exact Mann-Whitney U=12/12, p=0.029), **-33% GC collections**, **-21.6% median
  latency**. p95 moved -4.7% and the failure rate is unchanged, so the gain is headroom rather
  than user-visible latency.
- `/admin/derived/status` and `/admin/knowledge-graph/pages-without-frontmatter` memoise their
  corpus scan behind a short TTL instead of re-scanning every poll — roughly **10x** and **9x**
  faster respectively on a warm cache. `handleReflow` invalidates the derived-status cache, and
  the knowledge-graph endpoint caches the scan *result* rather than the response, so `limit` /
  `offset` pagination is unaffected.

### Added
- `wikantik.search.dense.lucene.quantization` (default `none`) selects the Lucene HNSW vector
  codec: `none`, `seven_bit`, `unsigned_byte` or `packed_nibble`. **Shipped opt-in and not
  recommended on current evidence** — measured, it gave no CPU benefit, because
  `Lucene104ScalarQuantizedVectorsFormat` retains the raw float32 vectors alongside the quantized
  ones for exact rescoring, so the reads that dominate the frame do not go away. A recall parity
  gate (`inmemory_and_quantized_hnsw_within_recall_epsilon`) pins 7-bit quantization within
  nDCG@5 <= 0.02 of brute force. `SearchWiringHelper` and `SearchSubsystemFactory` now log the
  resolved `quantization=`: an operator-facing toggle that cannot be observed is not finished.
- `wikantik.admin.derived.statusCacheTTL` and
  `wikantik.admin.kg.pagesWithoutFrontmatterCacheTTL` (both default 30s) control the admin
  memoisation above.

### Fixed
- `bin/lib/jfr-cpu-report.py` streams `jfr print` output line by line instead of buffering the
  whole expansion in memory. At `--stack-depth 40` an allocation pass over ~23k events is
  hundreds of MB of text, arriving at the end of a profiling run when the box is already loaded.
  Peak RSS is now 878 MB with byte-identical output.

## [2.4.27] - 2026-09-22

### Security
- `owasp-java-html-sanitizer` 20260313.1 -> 20260922.1, which carries GHSA-vqwm-jvq2-mfwc
  ("encode CSS URL content after rewriting"). How this surfaced is worth recording: an OSV.dev
  batch over all 15 current pins reported every one of them clean, and fetching the advisory by
  id still returns `Vulnerability not found` -- it is not indexed yet. A same-day advisory
  against the HTML sanitizer is therefore invisible to OSV, and so to CI's `osv-scan` job. This
  bump was taken on the upstream release notes, not on a scanner result. Upstream shipped
  20260921.1 and 20260922.1 one day apart; the second is the security fix.

### Changed
- Dependency sweep, stable releases only: `anthropic-java` 2.62.0 -> 2.65.0, `caffeine`
  3.2.4 -> 3.3.0, `mcp-sdk` 2.0.0 -> 2.0.1, `selenide` 7.18.1 -> 7.18.2, `sec.jackson2`
  2.22.2 -> 2.22.3, `sec.jackson3` 3.2.2 -> 3.2.3, `plugin.install` 3.1.4 -> 3.2.0,
  `plugin.cargo` 1.10.28 -> 1.10.29,
  `slf4j` 2.0.19 -> 2.0.20. Frontend, all within their declared ranges:
  `@codemirror/state` 6.7.6, `@codemirror/view` 6.43.13, `eslint` 10.11.0,
  `react-router-dom` 7.18.4. `npm audit` stays at 0 across 384 packages.
- The connector endpoint/credential host rule moved out of `ConnectorConfigService` into
  `ConnectorEndpointBinding`. Inlining it had pushed the service's class-total cyclomatic
  complexity to 82 against the ratchet's limit of 80; the rule now has direct unit coverage, and
  the credential lookup stays lazy (consulted only when the host actually changes).
- `bin/lib/embeddings.sh` no longer silently rewrites a configured
  `wikantik.search.embedding.base-url`. It special-cased the shared inference host on the
  grounds that "no one can be deliberately depending on it" because that host was "provably,
  permanently dead" — a premise that expired when the host came back online, leaving a guard
  that would clobber a deployment deliberately pointing at it. No host is special-cased now:
  every configured value follows the same contract it already applied to custom endpoints —
  warn when it is not serving the expected model, never overwrite.
- The shared inference host is reachable again, so the configuration reference no longer tells
  operators that `wikantik.search.embedding.base-url`, the KG extractor/judge endpoint and the
  (default-off) reranker/decomposition endpoints point at a decommissioned host every deployment
  must override. Each now says what the endpoint actually has to serve. The docker deployment
  still keeps embeddings on its bundled sidecar deliberately, so the retrieval hot path does not
  depend on a host outside the stack.

### Added
- `build-support/versions-stable-rules.xml`, wired as the versions-maven-plugin `rulesUri` in
  pluginManagement so CLI sweeps and the reporting run share it. Dependency sweeps now report
  stable releases only. `docs/dependency-upgrade-log.md` has told readers to "scan with the
  stable-only rules file" since 2026-08-16, but no such file existed -- so every sweep since has
  re-proposed the same ~15 alphas, betas and milestones already rejected there by name, which is
  how a rejected pre-release eventually gets merged by reflex.
  It also stopped masking a real update on its first run: the plugin reports only the single
  latest version, so slf4j's `2.1.0-alpha1` had been hiding the stable `2.0.20` patch. Suppressing
  pre-releases revealed it, and it is included in this sweep.
- `WIKANTIK_EXTRACTOR_BASE_URL` and `WIKANTIK_EXTRACTOR_MODEL` entrypoint passthroughs, so a
  container deployment can name the KG extractor's Ollama endpoint and model explicitly instead
  of relying on the ini default. The KG judge follows both unless
  `wikantik.kg.judge.{endpoint,model}` are set. Neither has any effect unless
  `WIKANTIK_GENAI_MODE=full` — an embeddings-only ceiling blocks chat inference regardless.

### Added
- **`wikantik.search.embedding.profile` (`cpu` | `gpu`) — two hardware paths for embedding
  batch size.** The profile supplies a *default* for
  `wikantik.search.embedding.batch-size` only; an explicit batch-size still wins, and an
  absent or unrecognised profile resolves to `cpu` (fail safe, not closed — guessing `gpu`
  from a typo would hand a CPU-only deployment a batch it cannot finish inside `timeout-ms`,
  which is the exact failure that made the default 10). `gpu` uses 64, measured as the
  throughput knee on the inference host. The extractor CLI gains a matching
  `--embedding-profile`, since it previously hardcoded the CPU-safe batch and so could never
  benefit from batching at all.

### Changed
- **KG node-embedding warmup now batches.** `KgNodeEmbeddingService.warmUp` embedded one node
  per HTTP round-trip, and `BootstrapExtractionCli` compounded it by wrapping a perfectly good
  batching `OllamaEmbeddingClient` in a single-text adapter — throwing the batching away.
  Measured against the GPU inference host: **59.9 ms/item sequential vs 9.5 ms/item at batch
  64**, i.e. ~6.3x, which on the 6,599-node production cache is ~6.6 min down to ~1 min.
  Concurrency was measured too and deliberately not used: 1/2/4/8 workers all land at
  ~104-108 emb/s, because the backend serialises embedding work, so threading would add
  contention for ~3%. The single-text constructor is retained for callers that genuinely have
  one; a failed batch is reported as an error for every node in it rather than silent success.

### Fixed
- **`--dry-run` extraction no longer writes to the database.** The bootstrap entity-extraction
  batch guarded the `kg_proposals` upsert behind the dry-run flag, but ran mention attribution
  unconditionally afterwards — keyed on `forceOverwrite`, never on `dryRun` — so a smoke run
  still reached `chunk_entity_mentions.upsertAll` and wrote rows to whatever database it was
  pointed at. Attribution is now skipped on a dry run (and logged, like the upsert skip). It was
  incoherent there in any case: the accepted proposals are never persisted on a dry run, so the
  only nodes those mentions could attach to are ones that already existed. Affects both
  `bin/kg-extract.sh --dry-run` and `POST /admin/knowledge-graph/extract-mentions`, which share
  the same indexer.

## [2.4.26] - 2026-09-20

### Security
- **Knowledge-Graph entities extracted from ACL-restricted pages no longer reach the anonymous
  ontology.** `KgMaterializationService` wrote every materialized node with a null `source_page`,
  so `PublicProjectionFilter.isNodePublic` had no provenance to test and passed the node through to
  the unauthenticated `/sparql`, `/id/*` and `/export/*` surfaces — exposing entity names and the
  typed relations between them. Materialization now carries `proposal.sourcePage()` onto both edge
  endpoints (which also restores the `prov:wasDerivedFrom` triple `EntityProjector` could not emit),
  and the filter **fails closed** for a machine-derived node (`ai-inferred`/`ai-reviewed`, or
  unrecognised provenance) that records no source page — such a node was extracted from a page we
  can no longer identify, possibly a restricted one. A node a curator created by hand is an
  explicit act of publication with no page body behind it, so human-authored/curated nodes without
  a source page stay public and keep syncing as before. Page bodies never leaked; `PageProjector`
  was already ACL-filtered. **Operator note:** existing machine-derived `kg_nodes` rows carry
  `source_page = NULL` and are therefore withheld from the public ontology until a KG
  re-materialization repopulates their provenance — run one and confirm the public entity count
  recovers.
- **Connector credentials are bound to the endpoint host they were issued against.** A Confluence
  connector's `base_url` was fully caller-controlled on update, while the stored `api_token` is sent
  to whatever host it names as HTTP Basic — so a scoped admin could repoint the connector at a host
  they control and harvest the token. `ConnectorConfigService.update` now refuses the change (an
  error on `base_url`) whenever it would move a credential-bearing connector to a different host;
  delete the stored credentials and re-enter them for the new host. The internal-host half was
  already closed by `EgressGuard` in 2.4.17. GitHub needs no equivalent guard:
  `HttpGithubApiFactory` targets `api.github.com` and `GithubConfig` exposes no caller-controlled
  host.

### Fixed
- **`/admin/agent-grade-audit` now honours the configured verification staleness window.** The
  servlet constructed its own `ConfidenceComputer( name -> false )`, which also pinned the stale
  window to the 90-day default — so a deployment setting `wikantik.verification.stale_days` lower
  than that under-reported stale pages. The computer is now supplied by the Page Graph subsystem
  bridge, carrying both the configured window and the real trusted-author predicate from
  `TrustedAuthorsDao`.

### Removed
- `HybridSearchService.rerank()`, the deprecated (2026-05-20) forwarder that had no production
  callers left. Its twelve test call sites moved to `rerankWithChunks( … ).fusedPageNames()`, so
  the fusion, tail-preservation and immutability contracts stay covered.

## [2.4.25] - 2026-09-18

### Changed
- Test containers run `pgvector/pgvector:pg18`, matching production and the development workstation,
  which both run PostgreSQL 18. The full gate passes against 18.6: unit reactor, all five default IT
  modules, and the Authentik SCIM full-loop.
- Production was refreshed to PostgreSQL 18.6 with pgvector 0.8.6, in two independent steps. Pulling
  the database image moves the server binaries, while the database keeps its registered extension
  version until an explicit `ALTER EXTENSION vector UPDATE`. Application deploys never touch the
  database container, so neither step is tied to a release.

## [2.4.24] - 2026-09-15

### Security
- **SHA-1 password formats removed.** `{SHA}` (unsalted SHA-1) and `{SSHA}` (salted SHA-1) no longer
  verify in `AbstractUserDatabase.validatePassword` or `CryptoUtil`, and `CryptoUtil` can no longer
  produce `{SSHA}`. A read-only count of production on 2026-09-14 found no rows in either format
  (3 `{bcrypt}`, 2 `{SHA-256}`, 5 SSO accounts with no password). An account still holding one must
  reset its password. `{SHA-256}` stays verifiable because the canonical admin seed and the
  `CryptoUtil --hash` CLI still produce it; any legacy hash is re-hashed to bcrypt on the next
  successful login, as before.

### Fixed
- **Plugin `debug=true` could leak raw server stack traces to every viewer.** The
  parameter was page-content-controlled and ungated, so any editor could make a
  failing plugin render its full stack trace (internal class/package names) to
  anonymous readers. Debug rendering now also requires admin permissions
  (`DefaultPluginManager`).
- **Two `int * 60 * 1000` overflows** in `DefaultPageLockService.lockPage` and
  `SpamHost` produced expiry timestamps in the past for large durations; both now
  multiply in `long`.
- Complexity ratchet restored to green: the CI static gate had been red since
  2026-09-10 on three classes (`AbstractUserDatabase`, `JDBCUserDatabase`,
  `GenerateConfigReferenceCli`), each decomposed into collaborators
  (`PasswordVerifyCache`, `JdbcUserProfileRowMapper`, `configref.*`) rather than
  baselined.
- `WikiSessionTest` was order-dependent through the shared mock HttpSession; the three
  container-principal/cookie tests now use isolated sessions (surfaced by surefire
  3.6.0, which shuffles JUnit 5 methods under `runOrder=random`).
- Visibility races: `ConnectorRuntime.isSchedulerRunning()` read `executor` outside
  the lock; `DefaultReferenceManager`'s unmodifiable views and
  `DefaultRenderingManager.beautifyTitle` are now `volatile`.
- **Change-password threw a NullPointerException for SSO accounts.** SSO-provisioned users have a
  NULL stored password, so the SPA's current-password check (and `DefaultUserManager`'s old-password
  check) returned a 500. `validatePassword` now returns false for a null stored or supplied password.
- **Custom page-property limits were process-wide.** `AbstractFileProvider.MAX_PROPLIMIT`,
  `MAX_PROPKEYLENGTH` and `MAX_PROPVALUELENGTH` were static fields written by every engine's
  `initialize()`, so in a multi-engine JVM the last engine's configuration applied to all of them.
  They are now per-instance.
- **CI complexity ratchet hid violations.** With `-fae`, Maven skipped every module downstream of the
  first failing one; the step now runs `-fn` and passes only on `BUILD SUCCESS`.
- `DiffViewer` could keep showing a stale diff after re-selecting the same version pair, and
  `CommentBody` mutated a shared module-level regex's `lastIndex` during render; both fixed with
  regression tests.
- `WikiTest` asserted a property count that grew with any exported `WIKANTIK_*` variable; it now
  asserts the expected keys.

### Changed
- **Coverage ratchets.** Every module pins a JaCoCo line-coverage floor
  (`wikantik.coverage.line.minimum`, enforced by `jacoco:check` under `-Pcoverage`,
  run by `bin/site.sh` and the weekly CI unit-suite job); the frontend pins vitest
  thresholds (`npm run test:coverage`, now the CI step). Floors are the measured
  level rounded down and only ever go up (cap 95%). Reactor unit line coverage
  84.3% -> 85.5%; frontend lines 81.3% -> 85.1% (measured over all `src/` files,
  including the 11 never-imported ones).
- Coverage: `wikantik-mcp-core` gains its first test suite (0% -> 88.5%); Content
  Intelligence admin surfaces (`Insights*Resource`, `ListContentOpportunitiesTool`,
  `SnoozeOpportunityTool`) 0-33% -> 88-100%; `AbstractApiAccessFilter`,
  `PropertyReader`, `AttachmentManager`, `PageSaveHelper`, `Engine` covered directly;
  frontend `api/client.js` 22% -> 100%.
- PMD complexity baseline burned down (near-threshold entries cleared by local
  extractions); PMD CPD duplication at zero blocks (>=100 tokens); mechanical PMD
  cleanups across 46 files; the dead `FileUtil.runSimpleCommand` (find-sec-bugs
  COMMAND_INJECTION) deleted.
- Dependencies (patch/minor only; no CVEs justified a major bump, so Tika 4, junrar 8,
  katex 0.18 and vitest 5 stay): pac4j 6.5.8, bouncycastle 1.86, snakeyaml 2.7,
  slf4j 2.0.19, jsoup 1.23.2 (connectors now use the shared `sec.jsoup.version`
  pin), okio 3.18.2, anthropic-java 2.62.0, google-api-client 2.9.1 /
  auth-library 1.52.0 / drive rev20260901, selenide 7.18.1, selenium 4.49.0, h2
  2.5.250 (test), surefire/failsafe 3.6.0, compiler 3.16.0, spotbugs 4.10.4.1,
  build-helper 3.6.2, exec 3.6.4, properties 1.3.1, sonar 5.8, clirr 2.9;
  frontend react 19.3.0, vite 8.3.0, happy-dom 20.14.5.
- CI opens one GitHub issue per failing Quality Gates job on main, comments while it stays red, and
  closes it when the job next passes.
- Complexity: 33 more near-threshold methods reduced below their thresholds across main, api, rest,
  scim, ingest, admin-mcp, util and extract-cli, retiring 58 baseline entries (239 -> 181 entries,
  123 -> 105 classes). New collaborators: `UserProfileValidator`, `UserProfileCreationNotifier`,
  `PageGraphSnapshotBuilder`. `HumanComparator.compare` and `HttpUtil.checkFor304` were verified
  against their pre-refactor versions (1.4M comparisons; all 900 conditional-GET header combinations).
- PMD: fields turned into locals where safe; the audit listener fields stay, documented, because
  WikiEventManager holds listeners weakly. Defensive copies for `WikiEvent.getArgs`,
  `PolicyVerifier.policyPrincipals` and `SearchResult.getContexts`.
- Frontend: tests for the 11 source files no test imported (all 98-100% lines); a first test suite for
  `useApi`. Coverage now lines 87.9% / statements 85.8% / functions 85.1% / branches 76.8%, and the
  vitest thresholds were ratcheted to 87 / 85 / 85 / 76. ESLint warnings went from 247 to 0.
  `react-hooks/set-state-in-effect` and
  `react-hooks/refs` sites were fixed with promise-chain loaders, render-time derivation and
  `useSyncExternalStore`, not suppressions.
- Removed the unused `cobertura-maven-plugin`, whose `com.sun:tools` dependency broke
  `dependency:resolve-plugins` on JDK 25. `wikantik-ingest`'s coverage floor rose to 0.81.


## [2.4.23] - 2026-09-10

### Fixed
- **Hybrid page fusion could not surface a page the BM25 leg alone had found, and
  systematically hid short pages.** Two independent defects in
  `com.wikantik.search.hybrid`, both measured against the two live gold query sets:

  1. *The BM25 leg was inert.* In weighted RRF a page at BM25 rank 1 contributes
     `bm25Weight/(k+1)`, while the last contributing dense page (rank `truncate`)
     contributes `denseWeight/(k+truncate)`. At the shipped 1.0/1.5 with `k=60`,
     `truncate=20` that is 0.016393 against 0.018750 — so a page found *only* by BM25
     scored below **every** dense page and could never enter the 20-page window
     (`ContextQuery.MAX_PAGES_CAP`). Searching production for the exact page name
     `PlanningAMigrationChange` ranked it #1 in Lucene (score 12.5, ACL filter dropped
     nothing) and the API returned 20 results without it. `bm25-weight` is now 1.5, and
     `HybridFuserTest` guards the invariant
     `bm25Weight/denseWeight > (k+1)/(k+truncate)` against the shipped defaults.
  2. *Page aggregation had a length bias.* `page-aggregation` was `sum_top_3`, which
     **adds** a page's three best chunk cosines, making chunk count a score multiplier —
     a 1-chunk page could score at most about a third of a 3-chunk page regardless of
     relevance. Separation was total: every gold page with <=2 chunks was absent from the
     top 20, every page with >=4 chunks was present. The default is now `mean_top_3`,
     which averages instead, so the score measures how good a page's best sections are.

  Measured offline against production's Lucene index and chunk embeddings, exactly
  reproducing the nightly harness (baseline nDCG@5 0.4528 vs the nightly's 0.4528):

  | set | before | after |
  |---|---|---|
  | core-agent-queries | 0.4528 | 0.9297 |
  | core-agent-queries-expanded | 0.9446 | 0.9262 |
  | all 36 queries | 0.7260 | 0.9277 |
  | recall@20 | 0.7639 | 0.9861 |

  Queries returning nothing relevant in the top 5 went from 8 of 36 to none, and the
  worst per-query nDCG@5 rose from 0.0000 to 0.6131. Two expanded-set queries regress
  partially (-0.369 each). Both keys remain configurable; only the defaults changed.

- **The Lucene missing-page sweep counted deleted documents as indexed.**
  `DefaultLuceneIndexer.getIndexedPageNames()` scanned `reader.maxDoc()`, which still
  reads back the stored id of a document deleted but not yet reclaimed by a merge. A
  page whose document was deleted and never successfully re-added therefore looked
  present to the sweep — so it was never re-indexed and stayed unmatchable by search
  indefinitely, while the sweep logged `0 pages missing` on every pass. The scan now
  walks each leaf and honours `liveDocs`. Production's index carried 173 deletions
  across three segments at the time of the fix.

## [2.4.22] - 2026-09-09

### Fixed
- **The embedding batch size could not complete within its own timeout.**
  `wikantik.search.embedding.batch-size` shipped as 32, sized for the GPU inference host
  decommissioned in July. Ollama serves one task per slot, so a batch of N is N *sequential*
  inferences inside a single HTTP request that must finish within
  `wikantik.search.embedding.timeout-ms`. On the bundled CPU embedder one inference measures
  about 1.9s, so 32 needed roughly 61 seconds against a 30 second timeout and could never
  succeed on any boot, warm or cold — which is the real reason the startup stale-reconcile
  failed identically on five consecutive restarts across 19 days, always with `committed=0`.
  The default is now 10 (about 19 seconds, with headroom), and the key documents the
  relationship so the next person sizes it against the timeout rather than against throughput.
  Verified in production: batch failures went from immediate-and-repeating to zero.

- **Dependency refresh, patch-level only.** Runtime: `pac4j` 6.5.6, `micrometer` 1.17.1, and
  the two `sec.*` security override pins that force transitives up for known CVEs —
  `jackson-databind` 2.22.2 (via pac4j-core and tika-parser-cad) and `guava` 33.7.1-jre (via
  pac4j-oidc/pac4j-saml's opensaml). Frontend: `@codemirror/view` 6.43.10, `@codemirror/state`
  6.7.2, `react-router-dom` 7.18.3, `cytoscape` 3.34.2. Build/test only: `vite` 8.2.2,
  `@vitejs/plugin-react` 6.1.1, `@testing-library/react` 16.3.3, `happy-dom` 20.14.0, `globals`
  17.12.0, `eslint` 10.10.0 — the eslint bump was checked against the lint gate separately
  because CI runs `npm run lint` on every push, and it holds at 0 errors.
  **Deliberately excluded:** Tika 4.0.0. It is a major version sitting under document
  ingestion (PDFBox/POI), which is not a patch-release change.
- **`vitest` / `@vitest/mocker` 4.1.11.** Clears GHSA-82fw-gwwq-j7x9 (CVSS 5.9) against
  4.1.10, which `osv-scan` flags on every push. Both are devDependencies — the test runner,
  nothing that reaches the WAR — so no released artifact was affected.

## [2.4.21] - 2026-09-09

### Fixed
- **Display math lost its large delimiters on every page.** KaTeX embeds several of its faces
  as `data:font/woff2` inside its own stylesheet — `KaTeX_Size3`, the large-delimiter face,
  among them — but `font-src` listed only `'self'` and the Google font host, so the browser
  blocked them and every page with display math fell back to a substitute for its big
  parentheses, sums and integrals. Found in production by a headless-browser probe reporting
  a real violation (`blockedURI: "data"`, `violatedDirective: "font-src"`), not by reading the
  policy.
- **The stale-asset recovery ladder could redirect forever.** Its two-attempt ceiling was
  stored only in `sessionStorage`, so a browser that accepts `setItem` but never persists it —
  private modes, blocked site data, partitioned storage — made every reload look like the
  first, and the ladder never terminated. Measured against a fixture with exactly that storage
  shape: **1,069 requests in 8 seconds**, each appending another `_cb` to an ever-growing URL.
  The attempt counter now travels in the query string, which `location.replace` always
  preserves, so the ceiling holds with no storage at all; storage access is wrapped for both
  reads and writes, and the cache-buster is replaced rather than appended. Same fixture after:
  6 requests, then the fallback error screen. This is the same guard that turned Cloudflare's
  injected analytics beacon into a redirect loop in production; 2.4.20 stopped the third-party
  trigger, and this closes the underlying unbounded path.
- **Every authenticated request from a service account logged a stack trace.**
  `JDBCUserDatabase.mapProfileRow` guarded only against a null `attributes` column, but an
  empty string passes that guard, decodes to zero bytes, and makes `ObjectInputStream` throw
  `EOFException` reading the stream header — so a row written outside `save()` produced an
  ERROR per request while the login itself succeeded. Blank now degrades quietly like null,
  and the message for genuinely corrupt data names the affected login instead of leaving an
  operator to guess. `bin/db/one-shots/null_out_empty_user_attributes.sh` repairs existing
  rows (a one-shot, not a migration).
- **The SSO self-check reported an outage that wasn't one.** A single OIDC discovery attempt
  at boot lost a cold-start network race on 2 of 5 production restarts and logged "SSO login
  will not work until this is resolved" — while Google SSO worked minutes later. It now
  retries a bounded number of times before declaring failure, says how many attempts it made,
  and logs recovery at INFO; startup is still never blocked on it.
- **The nightly retrieval-quality sweep evaluated two modes that cannot produce a result.**
  `HYBRID_GRAPH` and `HYBRID_GRAPH_WEIGHTED` are wire-compat labels for a rerank deleted in
  2026-07, so each nightly run spent two full query sets reproducing the HYBRID row byte for
  byte (runs 470/471/472 in production share an identical ndcg@5) and logged a warning per
  query. `RetrievalMode.retired()` now carries that fact on the enum itself, so the sweep
  skips them and retiring the next mode is one edit; explicitly requesting a retired mode
  still runs it.

### Operations

- **The Cloudflare deploy gate could pass a looping build.** `cf-probe.py` read chromedriver's
  response unconditionally, so when a WebDriver call raced an in-flight navigation the returned
  *error object* was stored into `url_history` as though it were a URL. A page reloading ~120
  times a second therefore reported `url_change_count: 0`, `loop_detected: false`, and exit 0.
  Navigation aborts are now counted as evidence of navigation rather than sampled as URLs, a
  sustained run of them reports a loop, and a run that never obtains a single stable reading
  fails outright — a gate that cannot see must not report "clean".
- **`bin/smoke-wiki.sh` could not smoke a public deployment.** It led with `/api/health`, which
  `InternalNetworkFilter` correctly blocks from external IPs, so against the live site it
  aborted on a 403 before testing anything. A 403 from a non-local host is now reported as
  "correctly firewalled" and the run continues; on a loopback/RFC1918/`.lan` host every health
  failure still fails the smoke, including a 403.
- **Production logs kept hours, not weeks.** No compose file set a `logging:` block, so
  retention was whatever the daemon happened to default to — an audit could recover only 3,544
  lines across 3 days, with a confirmed zero-data gap from 2026-08-21 to 2026-09-07 that made
  the Cloudflare incident undiagnosable after the fact. `docker-compose.prod.yml` now pins
  json-file logging with an explicit size and file count for every long-lived service.
- **A cold embedding backend permanently disabled the startup reconcile.** The wiki finishes
  booting before its sibling embedding container is warm, so the first stale-reconcile attempt
  raced it and lost. The run is one-shot per process and never re-arms, and the dense-index
  reload hook fires only on the success branch — so one lost race left recently-edited chunks
  unembedded until somebody restarted the wiki again. Production showed five consecutive
  restarts across 19 days all ending `stale-reconcile FAILED ... Embedding backend unavailable
  after 3 retries` with `committed=0`; `stale-reconcile COMPLETED` never appeared once. The
  reconcile now retries a bounded number of times before declaring failure, since a backend
  that is merely slow to warm is not a permanent failure, and the failure message now says the
  dense index keeps whatever it loaded at boot rather than leaving that to be inferred. A
  healthy boot pays nothing: the first attempt succeeds and no delay is waited.
- **A page could be permanently unsearchable and nothing would say so.** The startup
  missing-page sweep logged only when it found something, so "swept and everything was present"
  and "compared an empty page list against the index and therefore could not find anything"
  produced identical output: silence. A page absent from BOTH the index and the enumeration the
  sweep compares against is invisible forever — never re-indexed, and nothing in the boot log to
  go on. Found in production, where a 33 KB page served fine at `/wiki/` while a term occurring
  only in that page returned zero BM25 matches, and the logs could not distinguish a healthy
  sweep from a vacuous one. The sweep now always reports what it compared — pages enumerated,
  documents in the index, pages missing — and warns outright when it compared an empty page list
  against a non-empty index, which proves nothing and must not read as a clean run.
- **The integration gate could deploy code that was not in the tree.** Every IT module builds
  by overlaying `wikantik-war`, and the war plugin reuses an exploded overlay left in
  `target/` rather than rebuilding it — but `bin/run-tests.sh` invoked each IT module with a
  bare `install`. The opt-in Authentik suite duly deployed a WAR carrying a pre-2.4.18
  `ApiKeyService`, so `KnowledgeMcpInitializer` threw `NoSuchFieldError` on the missing
  `MCP_READ` constant, the servlet context never started, and every request — Authentik's SCIM
  sync among them — received Tomcat's HTML 404. The suite then failed 60s later with a
  provisioning timeout that named none of that. Re-running the same module with `clean` passed
  in 3.5s. All five IT invocations now run `clean install`, with a regression assertion in
  `bin/tests/test-embeddings.sh`. The false failure cost an evening; the same staleness can
  produce a false PASS against code that no longer exists, which is the worse half.
- **`reconcile_page_canonical_ids.sh` fixed two pages that were no longer the problem.** It
  carried hardcoded slug/id pairs from a previous incident while production was warning about
  22 different ones on every restart. It now parses the recovery hint that
  `PageCanonicalIdsDao` already logs, de-duplicates to distinct pairs (which is why 110 raw
  warnings collapse to 22 pages — the same unfixed row re-warns on every boot), validates each
  value before it reaches SQL, and keeps the dry-run-by-default, `--apply`-to-commit contract.

## [2.4.20] - 2026-09-07

### Fixed
- **Read-only MCP API keys can be minted again.** `api_keys_scope_chk` (V010) enumerated
  `('mcp', 'tools', 'all')` and was never widened when 2.4.18 split off `mcp_read`, so
  `ApiKeyService.generate(…, MCP_READ, …)` failed the INSERT on every real PostgreSQL database.
  The unit test ran against a hand-written H2 schema without the CHECK and could not see it.
  V058 widens the constraint; `ApiKeyServiceTest` now mints every `Scope` against the migrated
  schema.
- **Hub discovery, hub proposals and the hub overview read hub-membership edges again.**
  Five readers (`HubDiscoveryService`, `HubMemberLoader`, `HubOverviewService`,
  `HubProposalService`, `RelationshipsPlugin`) still queried `kg_edges` for the literals
  `related` / `links_to`, which the V027/V030 closed `relationship_type` vocabulary made
  unreachable — they had been returning nothing since those migrations shipped. All five now
  use `related_to`. Found the first time the test fixture applied the real migrations.
- **Five more transaction boundaries roll back on unchecked failure.** `CitationRepository.
  replaceForSource`, `DriftSnapshotRepository.insertSweep`, `KgProposalRepository`
  (`getProposalsForJudging`, and `updateTierByProvenance`, which ran two UPDATEs with no
  transaction at all), `JdbcAuditRepository.append` (whose partition DDL survived a failed
  append), and the three embedding writers (`EmbeddingIndexService`, `PgVectorBackfillCli`,
  `PgVectorChunkVectorIndex`, which additionally did not roll back on `Error`) all caught only
  `SQLException` around `rollback()`, so an unchecked exception skipped the rollback and the
  `finally { setAutoCommit(prev) }` committed the partial work — the same defect class 2.4.19
  fixed in three other places. Each has a failing-first test that injects a `RuntimeException`
  mid-transaction (`FaultInjectingDataSource`) and asserts no partial rows.
- **The shipped Lucene analyzer default resolves again.** `wikantik.lucene.analyzer` named the
  Lucene 8 class `org.apache.lucene.analysis.standard.ClassicAnalyzer`; Lucene 9 moved it to
  `org.apache.lucene.analysis.classic.ClassicAnalyzer`, so a deployment that left the default
  in place failed `Class.forName` at search-provider startup. Fixed alongside two blank-value
  startup traps found by the same configuration-surface sweep: a blank `wikantik.policy.file`
  in `DefaultAuthorizationManager` was looked up as a literal empty filename instead of falling
  back to the built-in `wikantik.policy`, and several other properties readers (blank
  `wikantik.datasource`, `wikantik.preferences.default-locale`, and others) did not treat a
  blank value the same as an absent one.
- **The audit log stops accepting writes on 2026-09-01 on a least-privilege deployment.**
  V036 pre-created `audit_log` partitions for June–August 2026 only ("current plus two
  months", written in June). The writer's `ensurePartition()` is meant to cover the gap, but
  it issues `CREATE TABLE … PARTITION OF`, and the documented least-privilege application role
  has no `CREATE` on schema `public` — so from 2026-09-01 every audit write failed with
  *permission denied for schema public* and the tamper-evident trail silently stopped
  recording. V059 pre-creates every month through 2028-12 in an idempotent `DO` loop. (A
  `DEFAULT` partition would also have prevented the failure, but would then block attaching
  any later monthly partition whose rows had already landed in it.)
- **Stored dates resolve in UTC, not the server's time zone.** Three sites, one bug class,
  all of them wrong for any deployment west of Greenwich. `JdbcInsightsStore` cast a
  `TIMESTAMPTZ` with `applied_at::date`, which resolves in the *session* zone that pgjdbc
  takes from the JVM default — shifting every change date by up to a day and mis-aligning the
  before/after windows `EffectEvaluator` measures against. `PageSeoModel` and
  `PreviewStructuredDataTool` formatted the `Date` SnakeYAML parses from a bare
  `date: 2026-03-20` (UTC midnight) in the JVM default zone, so pages advertised the wrong
  `datePublished` in their JSON-LD and `article:published_time`, and the curator preview
  disagreed with what was actually published.
- **A blocked webfont CDN stopped pages from ever finishing loading.** `index.html` pulled
  the Google Fonts stylesheet as an ordinary `<link>`, which is a load-blocking resource. On
  a network that *blackholes* `fonts.googleapis.com` / `fonts.gstatic.com` — privacy
  blocklists commonly do, and they drop the packets rather than refusing the connection —
  every page sat at `document.readyState` `"interactive"` with its font faces pending until
  Chrome gave up, around 80 seconds later. Text was readable the whole time (`display=swap`
  paints the fallback stack immediately), so this was invisible in casual use, but the page
  never signalled that it had loaded, which stalls anything waiting on that signal: browser
  automation, `onload` handlers, and load-timing telemetry. The stylesheet is now injected
  after the window `load` event, making the webfonts strictly additive — a reachable CDN
  swaps them in a moment later, an unreachable one costs the page nothing. Measured on one
  such network, against the same page: `driver.get()` 82.9s → 0.151s, `loadEventEnd` never →
  77ms. `media="print"`/`rel="preload"` were tried first and are *not* sufficient; both are
  still load-blocking fetches. Separately, the stale-asset recovery guard in `index.html`
  now ignores cross-origin failures — a blocked font CDN was previously enough to make it
  diagnose a bad deploy and reload the page twice.
- **`MCP_ACCESS_KEYS` was a silent no-op that seven documents told deployers to set.**
  `mcp.access.keys` / `tools.access.keys` stopped being read when 2.4.18 split the MCP
  scopes, but `docker/entrypoint.sh` still wrote `mcp.access.keys` into
  `wikantik-mcp.properties` on every container boot, and `DockerDeployment`, `ApiKeys`,
  `WikantikOperations`, `production-container-architecture`, `WikantikOnDocker`,
  `McpIntegration` and `OpenWebUIToolServer` all documented it as the way to authorise an
  agent client. A deployer who followed them got a 403 and no explanation. The dead writes
  are gone from the entrypoint and `docker-compose.dev.yml`, and every one of those
  documents now describes the real mechanism: database-backed keys minted at
  `/admin/apikeys` (SHA-256 hashed in `api_keys`, rank-based scopes `mcp_read` ⊂ `mcp`), a
  CIDR allowlist, or an explicit `allowUnrestricted` — otherwise fail-closed 503.
- **Six live configuration keys were never declared.**
  `wikantik.knowledge.extractor.prefilter.{enabled,dry_run,skip_pure_code,skip_no_proper_noun,
  skip_too_short,min_tokens}` are read through `PrefixedProperties`, which hides the full key
  literal from the configuration-surface scanner — so they escaped the MISSING rule, and
  `DYNAMIC_PREFIXES` then kept them from tripping UNREFERENCED either. They are now declared
  with the defaults `EntityExtractorConfig` actually applies.
- **A stale security warning and a wrong one.** A JSPWiki-era "THIS IS A DANGEROUS OPTION!
  … ANY sort of malicious JavaScript, or plugin, or ActiveX" block sat in
  `ini/wikantik.properties` attached to no key at all, 400 lines from the
  `wikantik.translatorReader.allowHTML` setting it once described — which now routes every
  rendered page through `WikantikHtmlSanitizer`. The orphan is deleted and the real key's
  description rewritten from `MarkdownRenderer`. Conversely `wikantik.attachment.maxsize`
  understated its risk: it and `wikantik.attachment.forbidden` both ship blank, so a fresh
  install accepts an upload of any size and any type, bounded only by disk.
- **Documentation that contradicted the code it described.** `JDBCUserDatabase` and
  `JDBCGroupDatabase` published a Javadoc table advertising fourteen configurable
  table/column mappings; both classes read exactly one property (`wikantik.datasource`) and
  hardcode every identifier. `HybridRetrieval` documented a
  `wikantik.search.hybrid.query.*` family that does not exist (the real prefix is
  `…hybrid.embedder.`). `KgInclusionPolicy` listed six `wikantik.kg_policy.*` keys of which
  one is real. `Sitemap` and `McpIntegration` each documented a fabricated key. README
  claimed "unit tests use in-memory H2" — there has been no H2 schema since the migrations
  became the only schema definition. ROADMAP listed "more extractor backends" with Ollama
  as the only one, three months after the Claude backend shipped. All corrected from source.
- **ADR-0006's decision was never implemented.** It chose OWL-RL reasoning and rejected
  RDFS-only precisely because "RDFS-only left the `owl:equivalentClass` / `subPropertyOf`
  axioms silently inert"; `OntologyModelManager.buildInferenceSnapshot()` calls
  `ModelFactory.createRDFSModel`. By the ADR's own argument the schema.org and SKOS
  equivalences authored in `wikantik.ttl` do nothing at query time. The decision is left
  standing with an implementation-status section recording the gap — changing the reasoner
  is a behaviour and performance change, not a documentation edit.
- **Javadoc that was never published.** Twenty-three places had two Javadoc blocks stacked
  with nothing between them, which makes Javadoc silently drop the first. Most were created
  by a later insertion pushing a member down and away from its own documentation — including
  two from this release's own performance work (`FrontmatterParser.split`,
  `RestServletBase`'s date serializer), both of which were left undocumented while an
  unrelated block sat above them. Two in `SSOLoginModule` documented fields that had been
  deleted.
- **A swallowed plugin failure.** `PluginContent` rendered an inline error for the reader
  when a plugin threw, but its log call was commented out, so an administrator had no trace
  of it anywhere.
- **The generated configuration reference was not usable as a document.** 75 of its key
  descriptions ran past 300 characters inside a Markdown table cell — the worst,
  `wikantik.loginModule.class`, at 1,925 — because the generator joined a key's entire
  preceding comment run into one cell, `Example:` lines and all. `wikantik.applicationName`
  had swallowed the defaults file's whole header preamble ("This is the Wikantik
  configuration file. You'll need to edit this a bit…"). The generator now summarises in the
  table and preserves every word beneath it, hoists a section's preamble to its heading,
  renders `Example:` lines as code, and adds a secrets-to-provision index, per-file tables of
  contents, and disambiguated anchors for headings that repeat across source files. Longest
  cell is now 157 characters and none exceed 200.

### Performance

A profiling campaign (JFR, eight iterations, `bin/profile-iteration.sh`) against a load mix
that for the first time included `/admin/*` traffic. Results are recorded in
`loadtest/results/CAMPAIGN-2026-08-25.md`.

- **HTTP Basic authentication no longer pays a bcrypt verify per request.** Three defects
  compounded: `BasicAuthFilter`'s session fast path compared the supplied username against
  `getUserPrincipal()`, which `WikiSession` sets to the user's *full name* rather than the
  login name on `getLoginPrincipal()` — so for any user whose full name differs from their
  login name the fast path was dead code; stateless clients (pollers, cron, CI) that
  re-present credentials on every request had no cache at all; and once one was added, every
  in-flight request recomputed the same hash the instant the entry expired. bcrypt at cost 12
  was 96% of all server CPU under the admin-inclusive mix. Session-holding clients now go
  312ms → 1.6ms per admin request, stateless clients 369ms → 7.4ms, and concurrent misses
  collapse onto a single verify under Caffeine's per-key loader (`verifySaltedPassword`
  −74% of samples). Only *successful* verifications are cached and the key binds the stored
  hash, so a wrong password always pays full price and a password change takes effect
  immediately rather than after the TTL; account lockout is unaffected
  (`UserDatabaseLoginModule` checks `isLocked()` after `validatePassword()`). Kill switch:
  `wikantik.auth.password.verifyCache.ttlSeconds = 0`.
- **Search no longer parses every page it is about to filter out.** `DefaultLuceneSearcher.
  findPages` called `getPage()` per Lucene hit, which routes through
  `CachingProvider.refreshMetadata` and runs a full flexmark parse purely to populate
  frontmatter attributes the search path never reads — and `DefaultAuthorizationManager.
  filterViewable` paid it a second time per result. New `PageManager.getPageWithoutMetadata`
  / `PageProvider.getPageInfoNoMetadata` default methods delegate to the existing ones, so no
  provider implementation changes. `findPages` CPU −64%, p90 −19%, p95 −12%, results
  byte-identical. `DefaultLuceneIndexer` deliberately keeps `getPage()` — it reads the
  `keywords` attribute at index time and genuinely needs the parse.
- **The HNSW chunk index resolves docvalues once per leaf instead of twice per hit.**
  `topKChunks` constructed up to 600 `TermsDict` instances per query at the shipped
  `top_k = 300`, making it the largest allocator in the process. Docvalues are now resolved in
  docid order and emitted in the original score order, so the returned list is identical:
  `topKChunks` allocation 37.6% → 4.3%. Separately, `chunk_id` is a UUID and therefore unique
  per document, so a sorted term dictionary over it had cardinality equal to the doc count —
  it is now stored as two `NumericDocValues` halves and read as `new UUID(hi, lo)`, taking
  `topKChunks` a further −64% in CPU samples. `page_name` stays sorted, where its low
  cardinality makes a shared dictionary the right structure. No migration: the index is a
  `ByteBuffersDirectory` rebuilt from `content_chunk_embeddings` at every boot.
- **`read_page` and `read_pages` stopped parsing pages to read their metadata.** Both needed
  only existence, version and `lastModified` — all available from the provider's page info —
  but called `getPage()`, costing up to 20 wasted full-markup parses per `read_pages` call.
  Bodies still come from `getPureText()`.
- **`FrontmatterParser.split()` no longer copies the page body to look at four characters.**
  It ran a regex over `text.substring(yamlStart)` — copying the entire remaining body on every
  call, for every page, then discarding it — purely to test whether a closing `---`
  immediately follows the opening one. `String.startsWith(prefix, offset)` allocates nothing
  and gives the identical answer: `split()` allocation 8.50% → 4.11% of samples.
- **Display-math preprocessing is skipped on pages with no `$$`.** The DOTALL/MULTILINE
  backtracking scan ran over every page body on every parse, including the overwhelming
  majority with no math in them, once per hit on the search path.

### Changed
- **Every configuration key is now declared in `ini/wikantik.properties` with an explicit
  default.** Production Java read 267 distinct `wikantik.*` keys before this work; the shipped
  defaults file declared fewer than half of them, the rest only as commented-out examples or
  not at all. Every key any production module reads (`wikantik.*` in `ini/wikantik.properties`,
  `mcp.*` in `wikantik-mcp.properties`, `tools.*` in `wikantik-tools.properties`) is now
  uncommented with its effective default spelled out, documented, and enforced from source by
  `ConfigSurfaceDriftTest` (`wikantik-war`). See `docs/ConfigurationReference.md`.
- **`wikantik.datasource` is now declared as `jdbc/WikiDatabase`.** A deployment with no JNDI
  DataSource configured now fails fast at startup instead of silently degrading to the
  file-based `WEB-INF/wikantik.policy` fallback — user accounts, groups, database-backed policy
  grants and API keys have no other storage path in this codebase.
- **`wikantik.admin.notification.email` no longer ships a default.** Set it explicitly to
  keep receiving admin notification emails on new-user registration; a blank value now means
  "no notification is sent," matching every other blank-safe reader.
- **A blank properties value now consistently means "use the default."** Every reader that
  goes through `TextUtil.getStringProperty` (and the equivalents for int/long/boolean) treats
  `key =` the same as the key being entirely absent, rather than as a literal empty string —
  required once the defaults file started declaring blank values for keys whose default is "no
  value," instead of leaving them undeclared.
- **One way to touch the database.** New module `wikantik-jdbc` holds the only data-access
  primitive, `com.wikantik.jdbc.Jdbc` (`query/queryOne/update/insertReturningKey/batch/
  forEachRow/execute/ping/withConnection/inTransaction`); `inTransaction` rolls back on any
  `Throwable` and restores the prior auto-commit state only after commit/rollback.
  All 53 production classes that executed raw JDBC (four coexisting transaction idioms,
  13 hand-rolled `setAutoCommit` sites) now go through it, SQL text unchanged; the three
  redundant helpers (`CommentStore`'s private `inTransaction`, `AbstractJDBCDatabase`'s
  begin/commit/rollback, `Transactions` call sites) are gone. `AdminPolicyResource`'s four
  statements moved out of the servlet into `DatabasePolicy`. Enforced by `wikantik-war`
  `JdbcAccessArchTest` (ArchUnit rule J-1; sole carve-out `JDBCPlugin`). ADR-0010.
- **The migrations are the only schema definition.** The four legacy `bin/db/postgresql*.ddl`
  snapshots, the 24-table `postgresql-test.sql`, and the hand-written `CREATE TABLE` blocks in
  30 test files are gone; `com.wikantik.jdbc.testing.PostgresTestDb` (wikantik-jdbc test-jar)
  applies `bin/db/migrations/` to a per-JVM pgvector container and every database test runs
  against it (`TestSchemaSingleSourceTest` forbids test DDL). Schema drift the old fixtures
  hid: `kg_edges.relationship_type` vocabulary (≈20 tests used invalid literals), FK/NOT NULL
  constraints on `comments`, `page_owners`, `page_slug_history`, `page_verification`,
  `kg_content_chunks`, and the two defects under *Fixed*.
- `wikantik-insights` and `wikantik-connectors` depend on `wikantik-jdbc` (JDBC + log4j-api
  only; still no `wikantik-api`/`wikantik-main`).
- `Jdbc.batchReturningKeys` (batched INSERT with generated keys, one key row per batched
  statement in batch order) so `JdbcInsightsStore.upsertSeen` is one round-trip again, as it
  was before the consolidation.
- The `DevelopingWithPostgresql` and `DatabaseBackedPermissions` wiki pages describe the
  migrations (`install-fresh.sh` / `migrate.sh`) instead of the retired `postgresql*.ddl`
  scripts and a stale inline schema.

### Tests
- Database tests are **Postgres-only** and need Docker: `@RequiresPostgres` replaces
  `@Testcontainers(disabledWithoutDocker = true)`; locally an absent daemon skips with a
  visible reason, CI (`ci-cd.yml`, `quality-gates.yml`, `staging-deploy.yml`) and
  `bin/run-tests.sh` pass `-Dtests.requireDocker=true` so it **fails** instead of
  silently skipping 70+ tests. H2 survives only inside `wikantik-jdbc`'s own primitive tests.
- `JudgeRunnerTest` and the extract-cli CLI tests seed vocabulary-valid relationship types and
  run on `PostgresTestDb` instead of private containers with hand-written init scripts.
- `FaultInjectingDataSource` (wikantik-jdbc test-jar) now injects an `Error` as well as a
  `RuntimeException` and counts `rollback()`/`commit()` calls — the honest discriminator against a
  raw, unpooled connection, which discards an open transaction on close regardless of whether
  the code rolled back. The ad-hoc `RollbackTrackingDataSource` is folded into it.
- **The load-test harness can drive `/admin/*` and profile itself.** Every optimisation arc
  before this one was measured against a mix containing zero admin traffic. `bin/loadtest.sh`
  gains a weighted admin scenario behind `--admin` / `--admin-vus` (dashboard polling,
  operator management reads, expensive full-corpus audits, reversible policy/API-key writes),
  the retrieval scenario now drives the real agent tools on `/knowledge-mcp` rather than an
  approximation of them, and `bin/profile-iteration.sh` wraps a run in JFR and reduces it to
  CPU-by-application-frame tables.
- **`loadtest/seed-loadtest-data.sh` seeded nothing, silently.** Its property reader's `grep`
  tripped `set -euo pipefail` on any absent optional key and killed the script before it wrote
  a row; `CryptoUtil` needed bcrypt on the classpath and its stderr was being swallowed; and
  the seeded `testbot` was granted Admin through the legacy `roles` table rather than
  `group_members`, so it got 403 on every `/admin/*` endpoint. Fixed alongside an unquoted
  `WIKANTIK_SSO_OIDC_SCOPE` in `.env.example`, which made `set -a; source .env` try to execute
  `profile` and broke `bin/deploy-local.sh`.

### Admin UI

- **A failed check reported a clean result.** The broken-links tab caught its fetch error
  with an empty handler and then rendered "No broken links found. All references point to
  existing pages." — telling an operator the wiki was clean when nothing had been checked.
  It now distinguishes error from empty. The reader sidebar swallowed its page-list and
  recent-changes failures the same way and simply stayed blank forever.
- **Deleting orphaned pages in bulk asked for no confirmation at all**, unlike every other
  bulk delete in the admin panel. Deleting a Knowledge Graph node had no error handling: a
  failed delete threw, the refresh callback never ran, and the user saw nothing happen.
- **One confirmation dialog instead of five.** `ConfirmDialog` was private to the
  index-status tab and hardcoded to say "Confirm Rebuild", so the remaining destructive
  actions used bare `confirm()`/`alert()`. It is now `ui/ConfirmDialog` and backs
  clear-Knowledge-Graph (which now names what it is about to destroy), node delete,
  KG-policy clear, embedding backfill and the orphaned-page delete above.
- **Dark mode never applied to any semantic state colour.** Ten custom properties that
  components style against — `--color-danger`, `--color-danger-text`, `--error`,
  `--color-error`, `--color-error-bg`, `--color-success`, `--color-success-text`,
  `--color-success-bg`, `--color-warning`, `--color-warning-bg` — were never defined
  anywhere, so every rule using them fell through to a hardcoded light-mode fallback. That
  left four different reds in use for one meaning, none of which changed with the theme.
  They are now aliases of the real `--danger`/`--success`/`--warning` tokens and track the
  dark-theme overrides. (The remaining undefined names are structural rather than semantic
  and are deliberately left alone, with the reason recorded in `globals.css`.)
- Keyboard and screen-reader fixes: the page-graph legend toggle and the sidebar tab handle
  were `<div onClick>` and unreachable by keyboard; the mentions dismiss button had a
  `title` but no accessible name; every admin route rendered two `<h1>`s. Admin pages now
  show the shared `Spinner` while loading instead of bare text.
- Copy: "Deleted 1 pages" / "Purged 1 old versions" pluralise correctly, "Knowledge Graph"
  and "Page Graph" are capitalised consistently in the error states, API-key buttons name
  one action one way, and the user-side Revoke button is styled as destructive like its
  admin-side twin.

### Removed

- `AbstractJDBCDatabase.closeQuietly` — the raw close-in-a-finally idiom the `wikantik-jdbc`
  primitive replaced, kept alive only by its own three unit tests, and carrying three empty
  catch blocks.
- The twenty dead `wikantik.userdatabase.*` / `wikantik.groupdatabase.*` per-column keys the
  Docker entrypoint wrote into every container's live configuration, and the
  `MCP_ACCESS_KEYS` block beside them. `wikantik.userdatabase`, `wikantik.groupdatabase` and
  `wikantik.datasource` — the three that are real — are unchanged.
- Twenty unused imports, two commented-out debug prints, and a `.gitignore` entry matching
  nothing.

## [2.4.19] - 2026-08-22

### Fixed
- **A failed comment write no longer commits its partial rows.** `createThread`,
  `addComment` and `editComment` each opened a manual transaction and caught only
  `SQLException`, but all three call `MentionService` inside it. Per the JDBC contract,
  restoring auto-commit in a `finally` COMMITS an open transaction — so an unchecked failure
  in the mention work skipped the rollback and persisted the thread and comment without their
  mentions, while reporting failure to the caller. All three now share one `inTransaction`
  helper that rolls back on any exception, and a failing rollback no longer replaces the
  exception that caused it.
- **`kg-policy purge` no longer reports a committed purge as rolled back.** The audit row was
  written on a second connection AFTER the deletions had committed, but still inside the try
  whose handler says "purge rolled back". If that insert failed, `chunk_entity_mentions`,
  `kg_edges`, `kg_nodes` and `kg_excluded_pages` rows were permanently gone, no audit record
  existed, and the operator was told the purge had been rolled back. The audit row is now
  written in the same transaction, so the purge and its record stand or fall together.
- **Policy-grant creations are now findable in the audit log.** Create filed its audit entry
  under a composite descriptor (`role:Admin:wiki:*`) while update and delete used the numeric
  grant id, so auditing "what happened to grant 7" found the update and the delete but never
  the creation. All three now file under the grant id, with the descriptor in `targetLabel`.
- **`preview_structured_data` now classifies hub pages the way the renderer does.** Ten places
  re-derived "is this page a hub" from frontmatter in three different ways. Because a
  non-canonical enum value is only an advisory warning at save time, a page written
  `type: Hub` rendered as `CollectionPage` with `hasPart` but previewed as `Article` with a
  fabricated `isPartOf`, and was simultaneously a hub to the structural spine and not a hub to
  hub-member loading, hub overview, `HubSetPlugin` and KG maintenance. Every
  frontmatter-sourced check now resolves through `PageType.fromFrontmatter`.
- **`preview_structured_data` SEO warnings now run the same checks as `verify_pages`.** The
  preview re-implemented the five SEO rules `PageChecks` already provides and had drifted from
  them: a whitespace-only summary was reported as a 3-character "too short" summary rather than
  a missing one. Both surfaces now run the shared checks.
- **`verify_pages` no longer passes cluster paths the save path rejects.** The audit's
  cluster-slug regex was written independently of `FrontmatterSchema.CLUSTER_SLUG_PATTERN` and
  differed in one character, allowing unlimited sub-cluster depth. A page with
  `cluster: a/b/c` warned on every save while the audit reported it clean. The check now
  compiles the schema constant, so the depth limit really does live in one place.

### Security
- **Failed user and group writes are rolled back explicitly instead of relying on the
  connection pool.** `AbstractJDBCDatabase.runInTransaction` and the three `JDBCUserDatabase`
  write paths turned auto-commit off and then, on failure, closed the connection with the
  transaction still open. What happens then is pool-defined — DBCP2 defaults
  `rollbackOnReturn` to true, but that is configured nowhere in the repo. The partial writes at
  stake are security-relevant: a group left half-way through a membership rewrite, a `users`
  row whose role insert failed (an account with no permissions), or a `login_name` renamed in
  `users` but not in `roles`. No live defect was observed; this removes the dependency on
  unpinned pool behaviour.
- **One implementation of the paid-Anthropic-API cost guard.** `JudgeExperimentCli` carried a
  hand-copied second copy of the checks gating billable Claude calls. The copies agreed, but a
  guard on real spend should not depend on two implementations staying in step. `ClaudeCostGuard`
  now owns them, and new tests pin that each paid path has its own gate, so opting into the
  extractor never opens the judge.

### Changed
- Single sources of truth for three values that were previously restated in two places and
  could drift: the dense-retrieval backend names and their rejection message (`DenseBackends`),
  the real-provider lookup shared by the caching decorators (`ProviderBootstrap`), and the
  admin audit-entry envelope (`RestAuditSupport.recordAdminAudit`). Behaviour is unchanged.
- Removed three `AbstractJDBCDatabase` methods with no production callers, superseded by
  `runInTransaction`: `detectTransactionSupport`, `prepareForTransaction` and
  `commitIfSupported`.

### Tests
- Browser start-up in the parallel IT gate is retried (3 attempts, 2 s backoff, `WebDriverException`
  only), and Selenium's HTTP read timeout is lowered from 180 s to 60 s so a stalled start is
  caught in a minute rather than three. A contended machine could previously stall a Chrome
  start past the timeout and fail an entire test class.
- Fixed a `CachingProviderTest` case that raced its own cache priming: it asserted a cache hit
  against an entry written during engine construction, with a 1 s TTL, so a loaded machine
  outran the TTL and the assertion failed legitimately.
- New coverage for previously untested paths: `runInTransaction` rollback behaviour, provider
  bootstrap error branches, the cluster-slug and hub-detection parity contracts, and the
  cost-guard gates.

## [2.4.18] - 2026-08-20

### Security
- **MCP API-key scope split: `mcp_read` (knowledge consumer) vs `mcp` (admin).** A single
  `mcp` scope previously granted BOTH the read-only `/knowledge-mcp` retrieval surface AND
  the 27-tool admin write surface, so a leaked "read-only knowledge agent" token was in fact
  a full content-write + KG-curation credential. A new `mcp_read` scope is confined to the
  ACL-gated `/knowledge-mcp` endpoint; `mcp` remains full admin and existing keys are
  unchanged (the wire value stayed `"mcp"`). Scope matching is now rank-based
  (`mcp_read ⊂ mcp`), enforced at the endpoint access filter, and the key-mint UI offers the
  new scope. (An intermediate `mcp_content` tier — page/KG read-write without admin — is
  designed but deferred: it needs per-tool enforcement on the shared admin endpoint, which
  the MCP SDK's off-thread tool dispatch prevents a request-thread guard from doing; it will
  return with a session-scoped bridge.)

## [2.4.17] - 2026-08-19

### Security
Third wave of the 2026-08-19 review — the remaining correctness-favouring fixes.
- **Viewer-dependent renders are no longer shared through the principal-less cache.**
  The document and HTML render caches key on page+version only, so a render whose
  output depends on the viewer — a plugin that consults ACLs (`InsertPage` emits
  another page's body subject to *its* ACL; `Search` filters by caller) or a
  session-dependent variable (`$username`/`$loginstatus`) — was cached once and
  served to every user, bypassing view ACLs and leaking identity across sessions.
  Such a render now marks itself viewer-sensitive (`Context.VAR_VIEWER_SENSITIVE`)
  and is skipped by both shared caches; static pages cache and invalidate as before.
  Per-principal keying was rejected because it would break cache invalidation.
- **SSRF egress policy on connector fetches.** Connector target URLs are
  admin-supplied but the server sits on a private Docker/LAN network (DB, embedder,
  cloud metadata), so an unrestricted fetch is SSRF. A new `EgressGuard` rejects
  non-http(s) schemes and any host resolving to a loopback/private/link-local (incl.
  `169.254.169.254`)/multicast/IPv6-ULA address, wired into the web/sitemap/feed
  fetcher (which now follows redirects manually so every hop is re-validated) and the
  GitHub/Confluence clients. Default-deny for private networks;
  `-Dwikantik.connectors.egress.allowPrivate=true` opts a deliberate internal crawl
  back in. This also blocks the internal-host half of the Confluence
  caller-controlled-base_url finding; the public-host credential-exfil half (bind the
  stored token to its endpoint host) remains open, pending the credential-store schema
  change.

## [2.4.16] - 2026-08-19

### Security
- **JDBCPlugin is disabled by default.** It executes page-authored SQL against the
  wiki datasource; two review findings hit it — results reach non-admin readers
  through the principal-less render cache, and the app connects as a high-privilege
  DB role (`lo_export` arbitrary file write). It ships off behind
  `wikantik.plugin.jdbc.enabled` (default false), checked before even the admin
  gate, so page-authored SQL never runs in a default deployment. Enable it
  deliberately if you accept that exposure.

## [2.4.15] - 2026-08-19

### Security
Second wave of the 2026-08-19 security review — the HIGH/MEDIUM findings after the
two CRITICALs shipped in 2.4.14.
- **Unauthenticated SSRF + arbitrary classloading on the public SPARQL surface.**
  `/sparql` (public) and the knowledge-MCP `sparql_query` tool ran user queries from
  the server's network position: a `SERVICE` clause fetched an attacker-chosen URL
  (SSRF into the Docker network / DB / embedder / cloud metadata), and a `java:`
  function IRI forced `Class.forName` over the whole webapp classpath. New
  `SparqlQueryGuard` disables `SERVICE` federation engine-wide and per-execution and
  syntactically rejects `SERVICE`/`java:` before execution.
- **Public structure endpoints leaked restricted pages' metadata.** `/api/structure/*`
  and `/api/pages/by-id/*` never filtered by view permission, exposing the title,
  cluster, tags and summary of ACL-restricted pages (and confirming their existence).
  Both now filter descriptors through `filterViewable`; by-id 404s a non-viewable
  canonical_id.
- **Expensive-tier rate limit bypassable by percent-encoding.** `RateLimitFilter`
  classified on the raw (still-encoded) request URI while the container maps on the
  decoded path, so `GET /%73parql` reached the SPARQL servlet in the cheap tier. It
  now classifies on the decoded `getServletPath()`+`getPathInfo()`.
- **Wiki markup leaked secrets.** `[{$wikantik.…}]` variable expansion exposed every
  `wikantik.*` property — OIDC client secret, connector-credential AES key, SCIM
  token, DB/SAML passwords — to any editor or viewer. Secret-bearing property names
  are now refused; ordinary config still resolves.
- **Wiki markup could load and instantiate arbitrary classes.** The plugin name in
  `[{ClassName …}]` is editor-controlled and was handed to `loadClass`+`newInstance`
  with no `Plugin`-interface check, so any public no-arg class on the ~250-jar
  classpath was loaded, initialised and constructed. A non-`Plugin` class is now
  rejected before instantiation, reported like a missing plugin (no classpath oracle).
- **Attachment stored-XSS via active-content variants.** Inline-vs-download was decided
  by an active-content *extension* denylist, which missed `.xht`/`.svgz`/`.mhtml` — served
  inline with their real content type, they execute script on the wiki origin. Now
  decided from the resolved MIME type against a safe allowlist, defaulting to
  attachment.
- **`/api/convert/markdown-to-html` executed plugins on attacker markup.** The preview
  path ran the full plugin pipeline for any authenticated caller with no page
  permission or audit trail. Plugin execution is now disabled on the headless preview
  context (`VAR_EXECUTE_PLUGINS=FALSE`).

## [2.4.14] - 2026-08-19

### Security
- **Unauthenticated admin-data disclosure via the SPA-navigation bypass (CRITICAL).**
  `AdminAuthFilter` waved any `GET` carrying `Accept: text/html` past authentication
  so `SpaRoutingFilter` could serve the React shell — but `SpaRoutingFilter` treats
  any path containing a dot (not ending `.html`) as a *static asset* and forwards it
  to the servlet instead of the shell. So a browser-shaped request to a dotted admin
  path skipped auth **and** reached the real admin servlet. Confirmed live:
  `GET /admin/apikeys/a.b` with `Accept: text/html` returned the API-key inventory
  (principal logins, labels, ids) to an anonymous caller, and the whole GET surface
  of `/admin/*` was exposed the same way. The bypass now mirrors `SpaRoutingFilter`'s
  own static-asset carve-out exactly, so a path can never both skip auth and reach a
  servlet — the gap between the two filters was the vulnerability.
- **Arbitrary file write → RCE via unvalidated attachment filename (CRITICAL).** The
  REST upload route's `originalFileName` fallback (`AttachmentResource`) and
  `POST /api/ingest` built an `Attachment` straight from the client's multipart
  filename with no sanitisation. `BasicAttachmentProvider.mangleName` is
  `TextUtil.urlEncode`, whose switch passes `/` through **unencoded** (the page
  providers add a `%2F` replacement the attachment provider omits), so a filename like
  `../../../usr/local/tomcat/webapps/ROOT/x.jsp` escaped the attachment store and
  wrote attacker bytes anywhere the container process could — a JSP-drop RCE as root
  in the stock image. Reachable by any authenticated user (`page:*:modify` implies
  `upload`). The blocklist and path-stripping that protect the legacy `/attach`
  servlet were wired to that one route only. Fixed at the chokepoint every upload
  route shares — `DefaultAttachmentManager.storeAttachment` now rejects any filename
  carrying a path separator or NUL, or a blocked active-content extension, before the
  bytes reach a provider. This also closes the REST/ingest active-content blocklist
  bypass (`.jsp`/`.svg`/`.html` could previously land via those routes).

### Fixed
- **Search index-not-ready is a transient empty state again, not a hard error.**
  2.4.13 made `findPages` throw `SearchIndexNotReadyException` when the Lucene index
  had no committed segments yet, to stop a not-ready index masquerading as
  authoritative "no results". That distinction was right but the tool was wrong:
  throwing from a best-effort read turned a transient state into a failure every
  caller and test had to special-case, and under the `-T 1C` load the release gate
  runs at, it surfaced as intermittent failures in `PluginCoverageTest` and
  `LuceneSearchProviderTest` (a genuinely-empty query counted by the metrics path
  now threw). `IndexNotFoundException` (no committed segments — a fresh install *or*
  a mid-commit index) is now treated as "no results yet": return empty, and let a
  waiting caller retry. A genuine `IOException` (corruption, disk fault) still
  propagates as a `ProviderException` — that was the original 2.4.12 defect and it
  stays fixed. `SearchIndexNotReadyException` is removed. The flaky
  `testSearchWithResults` is fixed at its real cause: it now drives its assertion
  *through* the plugin inside the retry, instead of warming up with one search and
  then executing the plugin once in a window where the plugin's own search could
  still hit the not-ready state.

## [2.4.13] - 2026-08-19

### Fixed
- **Search reported an unreadable index as "no results".** Lucene writes
  `pending_segments_N` and only renames it to `segments_N` on commit, so a search
  landing in that window makes `DirectoryReader.open` raise
  `IndexNotFoundException`. That is an `IOException`, and
  `DefaultLuceneSearcher.findPages` caught `IOException`, logged it, and returned
  its empty accumulator — a wrong answer the caller could not distinguish from a
  correct one. The Search plugin duly rendered its "No results" table. Captured on
  a real run as
  `IndexNotFoundException: no segments* file found in ... files: [pending_segments_1, write.lock]`.
  Now the two states that share that exception are answered differently: an index
  that was never built still returns zero results (a fresh install legitimately has
  nothing indexed), while an index that is mid-build raises the new
  `SearchIndexNotReadyException`. Every other `IOException` is also propagated as a
  `ProviderException` instead of being flattened into an empty result — a failed
  search must never look like a successful empty one. This was the root cause of
  the intermittent `PluginCoverageTest.testSearchWithResults` failure: under
  `-T 1C` the machine is loaded, the window widens, and the run lands in it.
- **A search could delete entries from the index.** When a hit's page failed to
  load, the *read* path called `indexer.pageRemoved(...)`. A null page is
  ambiguous — genuinely deleted, or a transient page-provider failure — so a single
  bad read permanently dropped a valid document, and the only symptom was fewer
  results. Absence is now confirmed with an explicit `wikiPageExists` check; when
  that check cannot answer, the hit is skipped for this search and the index is
  left intact. Self-healing for genuinely deleted pages is retained.
- **`bin/run-tests.sh` SIGKILLed every Maven process on the machine.** Its
  `clean_zombies` sweep was a single
  `pkill -9 -f "surefire.*booter|plexus.classworlds|org.codehaus.cargo"`, and
  `plexus.classworlds` is Maven's launcher class — it is on the command line of
  *every* `mvn`, so the sweep matched another repo's build, another checkout of
  this one, and any concurrent build in this tree. `run_step` calls it before
  every phase and every module, so a single run fired it repeatedly. Observed
  killing an unrelated `mvn clean install` mid-`cyclonedx:makeAggregateBom`
  (exit 137, no kernel OOM record — the cause of several previously unexplained
  137s). The markers still select candidates, but a candidate is now killed only
  when its own command line also names this checkout: Maven carries
  `-Dmaven.multiModuleProjectDirectory`, a surefire booter carries the module's
  target path, and Cargo carries a `catalina.base` under the repo. Read with
  `ps -o args=` rather than `/proc/<pid>/cmdline`, which does not exist on macOS.
  The check fails closed — leaving a genuine stray alive is cheap, destroying
  someone else's build is not.
- **Integration-test containers leaked when a module died before teardown.**
  `pg-stop` is bound to `post-integration-test`, which Maven never reaches if the
  build fails earlier (Cargo or Keycloak failing to start, a process kill), so the
  containers and their anonymous Postgres data volumes survived into the next run.
  Two modules had no safety net: `wikantik-it-test-sso` redeclares the
  docker-maven-plugin `<images>` list, which dropped `containerNamePattern` from
  its pgvector image (leaving it with the plugin's generated `pgvector-N` name,
  so nothing could sweep it by name) and, by redeclaring `exec-maven-plugin`,
  dropped the parent's `pg-cleanup-stale` execution entirely; and
  `wikantik-it-test-scim-fullloop` starts five containers while the inherited
  sweep targeted only the wiki DB. Both now force-remove every container they
  start at `initialize`. Evidence of the leak on the dev box: three orphaned
  anonymous PostgreSQL 17 data volumes from a crashed run.
- **A killed `run-tests.sh` left the shared embedder running.** Teardown hung off
  a bare `trap embed_stop EXIT`; bash sets SIGINT to `SIG_IGN` for a
  non-job-control asynchronous child, so a cancelled run silently ran to
  completion and left the container bound to port 11435. INT and TERM are now
  trapped explicitly, tear the embedder down, and re-raise for the conventional
  128+signo exit. A pre-start sweep also clears an embedder left by an earlier
  killed run. Neither path passes `-v`, so the ~600 MB cached model volume
  survives, exactly as before.

### Added
- **Periodic TDB2 compaction, so the ontology store stops growing without bound.**
  Jena's B+Trees are copy-on-write and never truncate, while the nightly rebuild
  and the per-save incremental sync rewrite the store continuously — nothing ever
  called `DatabaseMgr.compact`. Production reached **94.6 GB** for a store whose
  actual content is a few hundred MB (the quad indexes were 5–21 GB each and their
  `.idn` free-block lists 6–8 GB, while the triple indexes were 8 MB), growing
  ~1.35 GB/day since 2026-06-10. `OntologyModelManager.compact()` uses
  `DatabaseMgr.compact(dsg, true)` — the 1-arg overload keeps the old generation
  and would double the problem — driven by
  `wikantik.ontology.compaction.interval.hours` (default 168 = weekly, `<=0`
  disables) on `OntologyRebuildScheduler`'s existing executor, and made mutually
  exclusive with a full rebuild through `OntologyRebuildCoordinator`'s existing
  state guard (`State.COMPACTING`) rather than a second lock.
- **`bin/docker-cleanup.sh`** — a strictly allowlisted sweep for what a crashed
  IT run leaves behind: stale per-module containers (names derived from the IT
  module directories and each module's own pom, never guessed), a leftover shared
  embedder, and orphaned anonymous IT database volumes (dangling **and**
  anonymous-labelled **and** containing a `PG_VERSION` matching the pinned
  `<pgvector.image>` major). Dry-run by default. It never calls a blanket
  `volume`/`container`/`system prune`, so it cannot reach another project's data
  on a shared dev box — asserted by its own test suite.
- **`bin/run-tests.sh` now runs that sweep on every invocation**, so simply running
  the suite keeps the machine clean instead of relying on anyone remembering.
  The per-module pom sweeps only clean the module about to run, so anything
  orphaned by a module that is *not* in this invocation used to sit there
  indefinitely. Dispatched before Phase 1 — so it also runs for `--unit`, and for
  a run whose Phase 1 fails, which is exactly when the machine is dirtiest — and
  before the embedder starts, since the sweep tears down the `wikantik-embed-test`
  compose project and would otherwise kill the embedder the run just started. It
  can never fail the run: a missing script, absent docker, or an unreachable
  daemon is reported and stepped over.

### Changed
- **CI's `shell-tests` job now globs `bin/tests/test-*.sh`** instead of iterating a
  hardcoded suite list. The list had already gone stale, which is precisely the
  failure this job exists to prevent.

## [2.4.12] - 2026-08-19

### Changed
- **Merged the two CPU-inference pages, which collided case-insensitively.**
  `docs/wikantik-pages/` held both `CPUInference.md` and `CpuInference.md` — the
  only case-collision in the repo. On a case-insensitive filesystem (macOS APFS
  default) git can materialise only one of the pair, so one page silently
  vanished from a Mac clone and corpus-walking tests saw a different file set
  there than on Linux.

  They were two genuinely different pages rather than a stray duplicate —
  distinct `canonical_id`s, "CPU Inference" (cluster `machine-learning/mlops`)
  versus "CPU Inference for Large Language Models" (cluster `agentic-ai`) — but
  heavily overlapping in substance, both covering AVX-512/AMX, quantization,
  llama.cpp and OpenVINO. They are now one page under the surviving
  `CPUInference.md` and its `canonical_id`, keeping the LLM-specific material
  the other page had alone: the memory-bandwidth bottleneck and its quantization
  mitigation, ARM SME, and the serving-architecture comparison. Tags and
  `related` are unioned; the three inbound `CpuInference` links (from
  `OpenSourceLLMs` and `ModelQuantization`) are retargeted.

  **`cluster:` deliberately stays the scalar `machine-learning/mlops` rather
  than becoming a two-cluster list.** Multi-membership would be the natural fit
  for a page spanning both, but Knowledge Graph inclusion is fail-closed — an
  explicit EXCLUDE on *any* membership wins outright — and the policy table is
  default-exclude and lives in the database, so it cannot be checked from the
  repo. Adding `agentic-ai` blind risked silently dropping the merged page out
  of the KG. Worth revisiting deliberately by someone who can read the policy.

  Also dropped a generation artefact from the surviving page: a trailing
  "Summary of Technical implementation added" section that was meta-commentary
  about the edit rather than content.

  **Live wiki brought in line (2026-08-18).** Prod turned out to hold materially
  better versions of *both* pages than the repo mirror — prod is authoritative
  for content and the two corpora had diverged. So the prod merge was redone
  from the prod bodies, not the repo ones: `CPUInference` (~2,500 words, Roofline
  model, TCO analysis, five application domains) absorbed the only material
  `CpuInference` held alone — the memory-bandwidth/token-rate ceiling with its
  hardware table, and the GGUF K-quant formats — and `CpuInference` was deleted
  after its four prod backlinks (`AIInfrastructureHub`, `HomeLabInfrastructureHub`,
  `ModelQuantization`, `OpenSourceLLMs`) were retargeted. Prod had four backlinks
  where the repo had two, and one of those referrers does not exist in the repo
  at all. `kg_include: true` was carried over so the merge does not quietly drop
  the absorbed content out of the Knowledge Graph. The repo copy of the page is
  now synced to the prod result, which also corrects its `cluster` to the prod
  value `machine-learning`.

  Two defects in the retired page are worth recording rather than repeating: its
  body was **truncated** (the intro promised thread pinning and llama.cpp
  optimizations, then stopped mid-section 2), and its `$$` block was **corrupted**
  — the stored bytes held control characters where `\approx` and `\frac` should
  have been. The formula was rewritten cleanly rather than carried across.
  `verify_pages` reports 0 broken links and no metadata/SEO/retrieval warnings,
  and an `assemble_bundle` check ranks the new section second for
  "how many tokens per second can a CPU generate for a quantized 7B LLM".

- **PMD complexity ratchet burned down: 150 -> 132 baseline entries.** Fifteen
  classes were refactored until PMD stopped flagging them, and their baseline
  lines deleted; three more lines were already stale and simply removed; seven
  further lines had a rule dropped. Every burn-down target was chosen because it
  was the class's *only* violation, so clearing it deletes a whole line rather
  than shrinking one.

  Cleared: `WikiBackgroundThread.run`, `SearchMatcher.matchPageContent`,
  `PropertyReader.propertyExpansion`, `HubSetPlugin.renderCards`,
  `DefaultSpamRateLimiter.checkSinglePageChange` (Cognitive); `NodeSignature
  .stripEdgeNoise`, `FrontmatterParser.parseStrict`, `WikiSecurityEvent`'s two
  name/description switches, `PageListEngine.matchesFilter`, `MathSpanExtractor
  .extract`, `JfrProfilingService.start`, `MarkupParser.compileGlobPattern`,
  `OllamaEmbeddingClient.parseEmbeddings`, `QueryEmbedder.invokeWithTimeout`
  (Cyclomatic); and `VisibilityRow.of` (ExcessiveParameterList, 9 params -> 8 via
  a `SnapshotWindow` record) — which retires one of the four `wikantik-insights`
  lines added earlier the same day, as promised when they were fenced.

  Behaviour-preserving throughout; no test was modified, and the suite is
  unchanged at 9,174 unit + 380 integration + 1,568 frontend tests.

  Two of the seven trims cost nothing at all: `FrontmatterParser` and
  `ScimUserResource` stopped tripping `CognitiveComplexity` as a side effect of
  the de-duplication pass, and the burn-down then cleared `FrontmatterParser`
  outright.

  **Recorded in the file header so they are not re-derived as easy wins:**
  `KgEdgeRepository.upsertEdge` looks like a one-over `CyclomaticComplexity` fix
  but the class also trips a *class-total* cyclomatic of 95 against a threshold
  of 80 under the same rule name, so the method fix cannot clear the line; and
  `DefaultContextRetrievalService`'s dead `similarity` constructor argument only
  takes 11 parameters to 10 against a threshold of 8, clearing nothing while
  touching a DI composition root.

### Fixed
- **Integration tests failed on macOS because select-all was hard-coded to
  Ctrl+A.** `EditWikiPage.saveText()` clears the editor with a select-all chord
  before typing, but CodeMirror 6 binds select-all to `Mod-a`, and `Mod` resolves
  to Command on macOS. On a Mac the chord selected nothing, the following single
  `DELETE` removed about one character, and the next line —
  `shouldHave( exactText( "" ) )` — failed as an exact-text assertion. It only
  bit when the editor already had content, which is why a first save to a new
  empty page passed and a second save to that now-populated page failed.
  Reported as four failures in `wikantik-it-test-custom-jdbc` (the only module
  that runs the Selenide browser suite), including
  `EditIT.createPageAndTestEditPermissions` and `SearchIT.performSearches`.

  New `PlatformKeys.selectAll()` resolves the modifier once from `os.name`;
  both call sites use it (the other was `StructuredFrontmatterEditorIT`, a plain
  textarea — still ⌘A on macOS). A sweep of the IT tree found no other
  platform-sensitive key usage.

  `saveText` also gained the check whose absence let this surface late and
  confusingly: after typing it now proves the CodeMirror buffer matches what was
  typed, reading it via `innerText` rather than Selenide's text extraction
  (which normalises whitespace and would mask a mismatch). The only prior guard
  was a *contains* check on the preview pane — the file's own comment already
  noted that could not catch appended content.

- **`PreviewClickHoldsStillIT` flaked roughly one run in three, on Linux.**
  Measured over repeated runs: `Clicked block moved 2.7 px` against a `<= 2` px
  tolerance. The comment above the assertion claimed it was "deterministic across
  runs"; it was not. Both tolerances raised to 8 px — about 3x the observed noise
  floor, while a genuine scroll echo (the bug this test exists to catch) moves
  content by hundreds of px, so the gate still cannot miss a real regression.
  The 2.7 px sample is recorded inline so the number is not re-tightened later.

- **Four admin ITs raced the post-login session-principal binding.**
  `AdminAuthFilter` is mapped to `/admin/*` and runs before `SpaRoutingFilter`,
  so it gates the page navigation itself — losing the race 403s the navigation
  and every later selector times out. `RestSeedHelper.awaitAdminReady()` exists
  for exactly this and three sibling ITs already called it;
  `EdgeCurationBrowserIT`, `KnowledgeTabIT`, `HubDiscoveryAdminIT` and
  `HubOverviewAdminIT` now do too. `JDBCPluginIT`'s own comment records why this
  matters beyond a timeout: a lost race renders "requires administrator
  privileges" into the page-render cache, poisoning later tests in the class.

- **Five unconditional `Thread.sleep`-then-assert sites replaced with bounded
  polls** — `RestApiIT.testSearch` / `testBacklinks` /
  `testPageGraphSnapshotRendersSeededWikilinks`, `SelfApiKeyLifecycleIT` and
  `AdminDriftIT`. Each waited on genuinely async work (Lucene indexing, the
  reference manager, cache invalidation, a startup sweep) with one fixed sleep
  and no retry. Budgets are 20-30s with failure messages naming what was awaited
  and the last observed value. `RestApiIT`'s deliberate `@Order` sequence and
  every assertion are unchanged.

  Validation: the IT phase now passes four consecutive runs (380 tests) where it
  previously failed one in three, plus 9,174 unit tests and the complexity gate.

- **The weekly `unit-tests` CI job is green again.** It had been failing before
  the 2.4.11 work as well (the 2026-08-17 scheduled run was already red) and went
  unnoticed because the job is `if: github.event_name != 'push'` — hosted-minute
  thrift means a normal push never runs the Java suite. Two test-isolation
  defects, no production code involved, so the 2.4.11 artifact is unaffected.

  `LuceneSearchProviderTest.testSearchMetricsIncrementOnHit` sampled the
  zero-result counter *before* an Awaitility wait that itself issues searches
  against a cold index. Each failed poll legitimately bumps the counter the test
  then asserts is unchanged, so the test measured its own polling: one poll on a
  fast machine (passes), four on a slower CI runner (`expected: <0> but was: <4>`).
  The counters are now sampled after the index is warm, around a single query.

  `DefaultPageManagerTest.testLatestGet{,2,3,4}` raced the ontology subsystem's
  startup self-heal (`OntologyRebuildCoordinator#rebuildIfEmpty`), whose
  `wikantik-ontology-rebuild` daemon walks pages through `VerySimpleProvider` and
  overwrites `m_latestReq` between the call under test and the assertion. These
  tests assert which page the provider was asked for, so they now disable the
  ontology subsystem outright rather than racing it — which also drops the class
  from ~35s to ~2s.


## [2.4.11] - 2026-08-18

### Fixed
- **The CI quality gates are green again.** Two independent failures had been
  red on every run of `quality-gates.yml` for at least four consecutive pushes.

  *Complexity ratchet:* `wikantik-insights` carried 11 PMD violations and had no
  entry in the burn-down baseline at all — the module postdates the 2026-07-03
  baseline generation and was never fenced, so the gate failed the moment the
  module gained enough logic to trip a rule. Four baseline lines now fence that
  inherited debt (`ImportedOpportunityParser`, `JdbcInsightsStore`,
  `OpportunityEngine`, `VisibilityRow`). This is **new debt being fenced, not
  burned down**, which the baseline's own rules require to be justified: 9 of
  the 11 are structural (`OpportunityEngine` is a God Class at WMC=88,
  `JdbcInsightsStore` has a class-total cyclomatic complexity of 118), and
  decomposing them is real work rather than a mechanical fix. The two cheap ones
  — `VisibilityRow.of`'s 9-parameter list and `ImportedOpportunityParser.parseRow`
  — are the first candidates to come back out.

  *OSV scan:* five known vulnerabilities, all in unmanaged transitive Maven
  dependencies (the npm side was clean). `httpcore5` 5.2.5
  (GHSA-hf6x-8p5f-cgmf, 7.5 HIGH) and `httpcore5-h2` 5.2.4
  (GHSA-v3jc-474w-2wm6, 7.5 HIGH) are pinned to 5.4.3; `httpclient5` 5.3.1/5.6.2
  (GHSA-hjcp-jmpx-g3qm) to 5.6.4; `jsoup` 1.15.4 (GHSA-pmhh-3w7g-xqp8) to
  1.23.1, the version `wikantik-connectors` already declared directly. All five
  are `dependencyManagement` pins in the root POM following the existing `sec.*`
  convention — no code change, and no collision with the two standing holds
  (Apache parent 39, libthrift 0.23).

- **`wikantik-insights` was missing from the aggregate coverage report.** The
  module was never added to `wikantik-coverage-report`'s dependency list, so its
  25 main classes were invisible in every coverage figure the project reported.

### Changed
- **De-duplication pass across seven modules — 991 lines removed, 538 added.**
  Every item was identified by PMD CPD and is a behavior-preserving extraction;
  no test was modified. The largest was a 104-line block duplicated between
  `KgJdbcSupport` and `SpineJdbcSupport`, which was *deliberate* — the Page Graph
  copy existed to avoid a knowledge/pagegraph coupling. That rationale no longer
  holds: both classes live in the same Maven module and no ArchUnit rule enforces
  the boundary, so the shared Template Method core moved to a neutral
  `com.wikantik.jdbc.JdbcSupport` and `SpineJdbcSupport` was deleted outright.

  Also extracted: `RestJson` (killing the 8 methods whose own Javadoc read
  "Verbatim copy of `RestServletBase#…`"), `UserProfileMapping`, `ScimIo`,
  `ScimUserFields`, `WebConnectorSupport` (a 3-way duplicate, not the 2-way one
  CPD reported), and `SlugPatternCheck`. `FrontmatterParser.parse()` and
  `parseStrict()` now share one delimiter-splitting routine and differ only in
  error policy, and `Release`'s two version comparators share one walk.

  Three CPD findings were deliberately **not** actioned: the MCP tool-builder
  boilerplate (an idiom repeated across 18 files, not a two-file defect), CLI
  argument parsing (a fix requires threading a loop index across files), and two
  hot-path blocks where a holder object would touch more lines than the
  duplicate. One duplicate turned out to be two *different* operations wearing
  the same shape — `KgMaterializationService` deletes a rejection where the judge
  path inserts one — and was left alone.


## [2.4.10] - 2026-08-17

### Added
- **The expected-CTR curve is now imported from jakemon rather than invented.**
  `ENGINE_DIVERGENCE` priority is `weak_impressions × (ctr(strong_pos) −
  ctr(weak_pos))`, so those findings were being priced with a placeholder table
  while jakemon's measured curve arrived in the ingest payload and was silently
  discarded. `V057` stores the shipped 1–10 table and
  `ExpectedCtrCurve.fromTable` mirrors jakemon's lookup exactly — clamp-to-1
  rounding, table hit, page-2 floor, beyond-20 decay.

  Falls back to the built-in curve when no shipment exists or the latest has
  gone stale, and both read surfaces (`list_content_opportunities` and
  `GET /admin/insights/backlog`) now report `ctrCurveSource` —
  `imported:<date>` or `builtin` — because a shipment going quiet must be
  visible rather than merely inferable from the numbers looking different.

  **One deliberate coupling:** jakemon ships the table but not `_DEEP_CTR`
  (0.008) or the beyond-20 decay, so those two scalars are mirrored here as
  configuration (`wikantik.insights.ctr.deep`, `…deep_max_position`). A parity
  test names the exact expected values, so a future divergence fails a test
  rather than quietly mis-pricing opportunities.

## [2.4.9] - 2026-08-17

### Fixed
- **Admin-area grants are now creatable through the policy API.** Adding the
  permission type to the model was not sufficient: the REST layer validates
  `permissionType` and `actions` against two *separate* allowlists, and `admin`
  was missing from the second — so the grant could not be created at all, while
  every unit test of the permission class itself still passed. The first attempt
  against a deployed instance returned `Invalid action 'access' for permission
  type 'admin'. Valid actions: []`.

### Added
- **Integration coverage for scoped admin grants** (`ScopedAdminGrantIT`): four
  accounts across the full assertion matrix. The cross-checks carry the proof — a
  scoped account returning 200 on its own area demonstrates nothing, since a full
  administrator passes that too, so each scoped account asserts **403 on the
  other's area**. Also asserts the audit behaviour in both directions: an allowed
  scoped request must not log `access.denied`, and a genuine denial still must.
  Verified non-vacuous by mutation.

## [2.4.8] - 2026-08-17

### Added
- **Scoped `/admin/*` grants.** The admin surface spans 26 functional areas
  behind a single `AllPermission` check, so any credential able to reach one
  could reach all of them — including `connector-credentials` (the encrypted
  GitHub / Confluence / Drive secret store), `apikeys` (mint credentials), and
  `policy` (rewrite the permission model itself). An integration that only posts
  visibility rows should not hold that.

  New `AdminPermission` (`permission_type='admin'`, target = the area, e.g.
  `insights`) gives `AdminAuthFilter` a second, narrower way to pass. **Strictly
  additive:** `AllPermission` implies every `AdminPermission`, so no existing
  administrator's reach changes. The area is *derived* from the first path
  segment rather than read from a lookup table, so there is no map to drift out
  of sync — a newly added endpoint gets its own area, nobody holds a grant for
  it, and it keeps requiring `AllPermission` exactly as before. Grants are
  creatable at `/admin/security`, carrying the same broad-role guard
  `AllPermission` has, so `admin:*` cannot be given to `Authenticated`.

  Two failure modes are guarded explicitly, because either would have been
  silent. `AllPermission.implies()` returns false for any type absent from
  `PermissionChecks.isJSPWikiPermission`, so omitting the new type there locks
  **every** administrator out of the **entire** admin surface. And
  `checkPermission` is the audited call, so testing `AllPermission` first would
  have emitted `access.denied` for requests that then *succeeded* via a scoped
  grant — false denials for allowed traffic. The scoped check therefore runs
  first, through the silent `isPermitted` twin, leaving the audit path unchanged.

## [2.4.7] - 2026-08-17

### Added
- **The ingest parser now reads the `query_page` cross product.** It previously
  read only `by_page` and `by_query` — two *disjoint* projections, neither of
  which attributes a query to a page, so nothing in the fact store could say
  which queries a given page ranks for. Such rows need no schema change (the
  primary key is already `(snapshot_date, engine, site_host, page_path,
  query_text)`, so a row with both slots populated sits alongside the two
  rollups rather than colliding with them), but without the parser reading the
  array the upstream collector change would have landed with nowhere to go.

  Unblocks, once the collector ships those rows: the shared-query restriction on
  `ENGINE_DIVERGENCE`, case (a) of `VOCABULARY_GAP`, and effect measurement's
  `query_intersection` mode — which until then degrades to `page_rollup` and
  records per verdict that it did.

## [2.4.6] - 2026-08-17

### Added
- **Content Intelligence Phase 2 — the loop closes.** The opportunity engine
  shipped in 2.4.5 was a library with no consumer: nothing in production
  constructed it. It is now wired end to end. `ContentOpportunityService`
  assembles demand, visibility, page facts, snoozes and cooldowns, runs the rule
  engine, and is reachable from two new admin MCP tools
  (`list_content_opportunities`, `snooze_opportunity` — the admin surface moves
  27 → 29), `GET /admin/insights/backlog`, and a Backlog panel on
  `/admin/insights`.
- **Effect measurement** (`EffectEvaluator` + a nightly scheduler): recorded
  content changes get an `improved` / `no_effect` / `regressed` /
  `insufficient_data` verdict 28 days on, with a difference-in-differences
  adjustment against the site's own trend.
- **Self-calibration** (`WeightCalibrator`): once a rule type has enough
  evaluated outcomes, its priority weight moves toward the observed
  predicted-vs-realised ratio, damped and clamped. Eligibility counts usable
  calibration *samples*, not evaluated changes — `insufficient_data` verdicts
  carry no click delta and would otherwise let a type cross the threshold on
  rows that teach it nothing.
- Imported-opportunity ingestion (`V056`): the ingest endpoint accepts jakemon's
  five detector opportunities and the engine ranks them alongside the native
  four. Inert until the collector ships them.
- `V054` opportunity provenance ledger and `V055` calibration columns.
- All of the design's configuration keys are now real (`wikantik.insights.*`),
  documented in `ini/wikantik.properties`.

### Changed
- **The three volume-driven rules now sit behind a site traffic gate**
  (`wikantik.insights.rules.gate.impressions28d`, default 5000). Measured against
  production: 479 pages share 2,626 impressions and 10 clicks per 28 days, median
  page 2 impressions, so the specified thresholds selected 0–1 pages and a page
  reported at "position 2.0" had been seen once. Below the gate those rules do
  not run and are reported as `suppressed` with measured-vs-required values, so
  an empty backlog is distinguishable from an untested one. `AGENT_GAP` is never
  gated — its denominator is retrieval traffic.
- `ENGINE_DIVERGENCE` moved onto page-rollup rows and now requires a support
  floor on **both** engines. It previously required a row carrying both a
  non-blank page path and a non-blank query, which no row in the store satisfies,
  so the rule matched zero rows and was silently dead. Its priority is expected-CTR
  uplift rather than clicks, which at 10 clicks sitewide scored every finding zero.

### Fixed
- **The MCP retrieval surfaces recorded no bundle coverage.** `assemble_bundle`
  and `get_briefing` called the four-argument query-log overload while their REST
  twins passed coverage, so every agent retrieval stored `coverage` NULL. The
  `AGENT_GAP` rule triggers on `coverage ∈ {weak, unknown}`, and 37 of 52 logged
  retrievals in a 28-day production window came through that path — the one rule
  with a live denominator was running on half its designed input.

## [2.4.5] - 2026-08-16

## [2.4.4] - 2026-08-16

## [2.4.3] - 2026-08-16

### Added
- **npm supply-chain hardening.** The shipped WAR now builds the frontend with
  `npm ci --ignore-scripts` rather than `npm install`, so the bundle is installed
  from `package-lock.json` exactly. `npm install` re-resolved every caret range at
  build time across 406 transitive packages, meaning a malicious patch release
  published after the last lockfile update would be pulled silently into the
  production bundle — and CI already used `npm ci`, so the tree that was *tested*
  was not guaranteed to be the tree that *shipped*. The build step is now
  `npm run build` instead of `npx vite build`, because `npx` silently downloads
  from the registry when it cannot resolve a package locally.
- `wikantik-frontend/.npmrc`: `ignore-scripts` (the install-time RCE vector; only
  `fsevents` declares one here, dev/macOS-only), an explicit `registry=` pin so a
  stray environment variable cannot redirect resolution, and `audit-level=high`.
- Dependabot now covers **npm** as well as maven — the 406-package frontend tree
  previously received no automated vulnerability PRs at all, on the more actively
  attacked of the two registries.
- `quality-gates.yml` runs `npm audit signatures`, `npm audit`, and asserts the
  install did not rewrite the lockfile. These run on push to main, which is the
  path this repo actually uses; `dependency-review.yml` is pull_request-only and
  so only ever sees Dependabot's PRs.

### Changed
- Dependency sweep to latest stable: anthropic-java 2.54.0, archunit 1.5.0,
  commons-collections 4.6.0, junit 6.1.3, lucene 10.5.1, nekohtml 3.0.4,
  docker-maven-plugin 0.49.0, jackson3 3.2.2, selenium 4.47.0,
  crawler-commons 1.6, and `@testing-library/jest-dom` 6 → 7 plus seven frontend
  patch bumps. katex is held at 0.16 (rehype-katex hard-depends on `^0.16.0`;
  taking 0.18 would bundle two katex copies and split editor/reader math
  rendering) and the junrar 8.x major is held (Tika 3.3.2 targets 7.6.0).
- **Browser integration tests now run headless by default.** Four headed Chrome
  instances contending for one compositor — with Chrome throttling unpainted
  windows — was a standing source of timing flakiness under parallel ITs.

### Fixed
- **junrar 7.6.1** — carries "prevent directory creation outside target
  directory", a path-traversal fix in the RAR parser Tika uses, which is
  reachable from `POST /api/ingest` and the connector ingestion path.
- **Anonymous Docker volume leaked per integration-test container.** The
  postgres/pgvector images declare `VOLUME /var/lib/postgresql/data`, so Docker
  auto-creates a volume per container; it carries no reapable label and dies only
  with `docker rm -v`, which nothing in the test path passed. On the development
  machine this had accumulated 3,345 volumes / 169GB. Fixed at all four sites, and
  `fulltestsuite.sh` no longer force-removes *every* pgvector container on the
  host (it matched `ancestor=`, killing other projects' live testcontainers).
- **Three intermittent gate failures, root-caused rather than retried.**
  `TestEngine` deleted its work directory while a Lucene indexer was still
  writing to it (engine shutdown only *requests* that a background thread stop),
  which orphaned indexers that then starved later tests; `WikiBackgroundThread`
  now wakes a sleeping thread on shutdown so this costs 27ms rather than 1s per
  engine. `KnowledgeTabIT`'s two "panel ready" guards were both ineffective —
  Selenide's `shouldNot(exist)` passes vacuously before an element mounts, and
  `[class*=kg-panel-]` is a substring match that also matches the
  `kg-panel-loading` placeholder. `KnowledgeGraphNavDisabledIT` asserted a
  negative against a deliberately fail-open capabilities UI on too tight a budget.
- Documentation reconciled against code truth across the repo, the marketing site
  and the module site docs: MCP tool counts (admin 26 → 27), connector counts
  (documented as six while listing seven; six are admin-creatable), migration
  range (V001..V049), plus removal of three documented-but-nonexistent things
  (`get_cluster`, `traverse_relations`, and two KG "Missing/Low-Plausibility
  Edges" features) and a `jspwiki.plugin.searchPath` property that silently
  no-ops.

## [2.4.2] - 2026-08-16

### Added
- **`update_page` gains `removeKeys` — the MCP surface can now retire a frontmatter field.**
  The metadata merge is unconditional by design (the existing frontmatter is always the base, so a
  one-field edit cannot drop the rest), which meant there was no way to *delete* a field at all:
  passing `hubs: null` writes a null-valued key rather than removing it, and frontmatter inside
  `content` merges the same way. `removeKeys` takes a list of field names and is applied **after**
  the merge, so a single call can set one field and retire another, and an explicitly-removed key
  cannot be resurrected by the existing frontmatter. Keys the page does not carry are ignored
  rather than erroring.

  `canonical_id` is **refused**: it is the page's rename-stable identity, and dropping it would make
  the save-time filter mint a fresh one, orphaning the page's history and every citation pinned to
  it. Silently ignoring the request would have been worse than refusing — an agent would believe it
  had succeeded.

  Found while planning the production `hubs:` retirement (ClusterDeclarationDesign Phase 5): the
  corpus migration is impossible through the MCP surface without it.

## [2.4.1] - 2026-08-15

### Changed
- **Restored the complexity ratchet and OSV scan to green after 2.4.0.** The cluster work tripped
  three static gates, and only one of them was a false positive:
  - `PageDescriptor` and `PageRecord` grew single-cluster convenience constructors that trip
    `ExcessiveParameterList`. PMD cannot see that a record's canonical constructor already carries
    the same list, so these are suppressed with justification — removing the overloads would force
    every single-cluster call site to spell out a redundant derived argument.
  - `DefaultStructuralIndexService.applyIncrementalUpdate` exceeded the NPath threshold. Extracting
    `toDescriptor()` and `persistCanonicalId()` fixes it and removes a genuine duplication: the full
    rebuild and the incremental update were each carrying their own copy of the
    frontmatter-to-descriptor mapping, which is exactly the pair that must never disagree about how
    a page is read.
  - `SchemaDrivenFrontmatterValidator` exceeded its cyclomatic budget. The cluster rules moved to a
    dedicated `ClusterFieldValidator`: `cluster` is the one schema field that is scalar-or-list,
    whose legality depends on another field (`type`), and which consults the live structural index —
    so isolating it keeps the generic validator generic.

  These are complexity-only changes with no behavioural difference; the 2.4.0 artifact is
  unaffected, and this release exists so the released tag reflects the tidied code.
- Pinned `nanoid` to 3.3.18 via an npm `overrides` entry (GHSA-2v37-7h3g-55p8, CVSS 8.2, a dev-only
  transitive). Pinned rather than added as a direct dev-dependency, which would have been a phantom
  import and tripped `knip`.

## [2.4.0] - 2026-08-15

### Added
- **Cluster declaration — the hub page is now the authoritative declaration of its cluster**
  (`ClusterDeclarationDesign`, ADR-0009; all seven phases). A cluster exists if and only if exactly
  one page carries `type: hub` plus a `cluster: <path>` — the pair the corpus already wrote, now a
  declaration rather than a coincidence. No new frontmatter fields. This was prompted by an
  evaluation of directory-structured content storage, which is **rejected and recorded as such**:
  a path in frontmatter is data (validatable, re-projectable, multi-valued, revertable per page),
  while a path in the filesystem is a location that would bind page identity, `page_slug_history`,
  `OLD/`, `-att/`, URLs and wikilinks to one axis — and every partition that became a retrieval
  filter in this system has measurably *cost* recall. Cluster nesting deeper than one level, and
  any filesystem-shaped export of the corpus, are permanently out of scope.
- **Multi-membership.** `cluster:` may now be a scalar **or a list** on non-hub pages; the first
  entry is primary and drives breadcrumbs, JSON-LD `articleSection`/`isPartOf`, the embedding
  prefix and sidebar placement, so no tie-break field was needed. Hubs stay scalar — a list-valued
  hub is a 422 at save and a `MULTI_CLUSTER_HUB` conflict on `/admin/drift`. This consolidates a
  capability the corpus was *already* asserting: 89 pages carried multiple `hubs:` entries in a
  field the schema did not even describe.
- **`rename_cluster`** — `POST /admin/clusters/rename?from=&to=[&confirm=true]` and an MCP tool on
  `/wikantik-admin-mcp` (26 → **27** tools). Renames a cluster across every member in one
  operation, carrying sub-clusters along. Unlike `rename_page`, an unconfirmed call is **not an
  error — it returns the plan**: a bulk rewrite is exactly the operation whose blast radius a
  curator should see first, and computing the plan writes nothing. A target another hub already
  declares is refused (409 / MCP error naming the incumbent) *before* any write, so a half-applied
  rename can never split the corpus across two names; past that gate the sweep never aborts and
  reports failed pages by name. It rewrites frontmatter only — no page names, `canonical_id`s or
  URLs move.
- **`cluster_status` on the page payload** — `{path, parent, hub_slug, hub_declared, member_count}`,
  plus an additive `memberships[]` array when a page has more than one. Whether a cluster has a
  declaring hub is not in the page's own frontmatter, so the server derives it. `hub_declared` is
  an always-present boolean because Gson omits null keys and a reader must not have to infer
  meaning from an absent field.
- **Cluster status in the reader** (`ClusterStatus.jsx` in `PageMeta`): four states — hub
  declaration, member of a declared cluster, member of an undeclared one, unclustered — **gated on
  `page.permissions.edit` and rendered client-side only**, never in SSR. A reader who cannot edit
  sees exactly what they saw before, so the anonymous render path stays byte-identical, ongoing SEO
  tuning is unconfounded, and edge caching is untouched.
- **`CorpusDivergenceCli`** (`wikantik-extract-cli`) — compares `docs/wikantik-pages/` against a
  live wiki's `/api/structure/sitemap`. It exists because the repository corpus and the production
  page store turned out to be *different corpora, not two copies*: planning a corpus-wide change
  from the checkout produced a plan that was wrong for production and briefly introduced the exact
  duplicate-declaration defect this design forbids. **Exit 2 means refused because a snapshot was
  incomplete** — a partial corpus turns every unread page into a phantom "missing from production",
  so comparing one is worse than not comparing at all.
- Four new `StructuralConflict.Kind` values feeding the `/admin/drift` burn-down —
  `DUPLICATE_CLUSTER_DECLARATION`, `HEADLESS_CLUSTER`, `UNDECLARED_CLUSTER`, `CLUSTERLESS_HUB` —
  plus `MULTI_CLUSTER_HUB` from the multi-membership phase.

### Changed
- **Knowledge Graph inclusion resolves cluster policy segment-aware and fail-closed.** Two fixes in
  one: `DefaultKgInclusionPolicy` now walks ancestors, so a `parent/sub` cluster inherits its
  parent's policy instead of matching exactly and being silently excluded — a live defect that
  would have removed every newly created sub-cluster from the Knowledge Graph; and across several
  memberships an explicit EXCLUDE on **any** of them wins outright. Inclusion is the one place
  cluster is authoritative rather than advisory, so anything weaker would let an unrelated author
  undo a curator's deliberate exclusion by adding a second membership.
- **Hub selection is deterministic.** Pages arrive from `listFiles()` in unsorted filesystem order,
  and the previous last-writer-wins `put()` made `list_clusters` report a different hub run to run
  without ever reporting a conflict. Ties now break on lowest slug and the loser is reported.
- **Cluster matching is segment-aware everywhere**, through a single `ClusterPath` class in
  `wikantik-api`. A bare `startsWith` reports `machine-learning-ops` as a descendant of
  `machine-learning`, silently merging two unrelated clusters. Membership is transitive and resolved
  at query time, so re-parenting needs no reindex, and the transitive lookup de-duplicates: a page
  naming both a parent and its own sub-cluster would otherwise be counted twice.
- **Hub `hasPart` is derived from real cluster membership** rather than the hub's `related:` list,
  with `related` retained only as a degraded-index fallback. This fixes a live SEO defect — `MLHub`
  was publishing `hasPart` for ten pages that were not in its cluster at all. Hub `related:` is
  rescoped to editorial highlights.
- **The ontology projects one `dct:subject` per membership**, each sub-cluster keeping its own
  `skos:broader` chain. `PageRecord` is now built from the page's frontmatter rather than the
  `page_canonical_ids` row, which stores only the primary — without that the multi-valued
  projection could never have emitted anything.
- **The structured frontmatter editor round-trips a list-valued `cluster`.** The field used the
  plain TEXT widget, where React coerces an array to `"a,b"` and the first edit saved that back as
  a single invalid slug — silent destruction of a page's memberships. It now emits a scalar for one
  value and an array for several, matching the server's rule exactly.
- Corpus migration: 90 hubs declaring 90 distinct clusters in production, with 0 duplicate
  declarations, 0 headless clusters, 0 clusterless hubs and 28 sub-clusters, all one level deep.

### Removed
- **`HubSyncFilter` and the `hubs:` frontmatter field.** The wiki carried *three* rival membership
  mechanisms — `cluster:` (validated, read by every consumer), `hubs:` (473 pages, 40% of the
  corpus, absent from `FrontmatterSchema` so no schema grep would find it), and hub `related:` —
  with a bidirectional filter rewriting the latter two on every save. They had fully diverged:
  `MLHub` listed 11 related members against 44 actual, `hubs:` pointed at 46 pages that do not
  exist, and 13 pages named themselves as their own hub. The filter's bulk re-save cascades were
  load-bearing enough that two unrelated subsystems carried explicit workarounds for them. The
  repository migration resolved 586 `hubs:` entries across 473 pages: 410 redundant, 46 dangling,
  33 pointing at pages that declare no cluster, 45 sitting on hub pages (hub-to-hub navigation, not
  membership — promoting those would have made 17 hubs list-valued), and **52 kept, giving 51 pages
  a second cluster membership**. Every migrated page kept its original value as the first entry, so
  no page's primary cluster moved.

### Notes
- The Phase 2 duplicate-declaration 422 ships **dark**:
  `wikantik.cluster_declaration.enforcement.enabled` defaults to `false`. Both corpora verified
  clean, so the flip is safe — but enabling it against a corpus that still holds duplicates makes
  the offending hub pages un-saveable, trapping exactly the content that needs editing to fix them.
- Production is authoritative for content, and the `hubs:` retirement was applied to the
  repository corpus only; the same migration must be run against production separately.

## [2.3.17] - 2026-08-15

### Removed
- **Dead-code sweep (2026-08-15 audit).** Nineteen commits, 113 files, 28,694 deletions against 171
  insertions of production change. Stale JSPWiki-era wiring — four `classmappings.xml` mappings for
  classes deleted long ago (`RSSGenerator`, `EditorManager`, `TemplateManager`, `AdminBeanManager`),
  the dead `plain` editor module block, seven JSP-era `WikiModuleInfo` getters, a
  `com.wikantik.WikiServlet` log4j2 logger plus the orphaned `AccessLog` appender it fed (both the
  Tomcat and Docker log configs), and two dead root-`pom.xml` entries. Unread configuration keys —
  `wikantik.rss.*`, ~50 `wikantik.defaultprefs.*`, `wikantik.securecookie`,
  `wikantik.cache.custom-config-file`. The entire JSP-template i18n bundle —
  `templates/default{,_es,_ru}.properties` (464 keys × 3 locales; the 4 still-read
  `notification.createUserProfile.*` keys moved to `CoreResources`) — plus 105 dead `install.jsp.*`
  keys and the 217-line `TranslationsCheck` CLI that existed only to diff those bundles. The
  `PAGE_RSS`/`WIKI_INSTALL`/`WIKI_WORKFLOW`/`WIKI_MESSAGE` commands and the whole JSP
  content-template column (`Command.getContentTemplate()`, the third `ContextEnum` constructor
  argument across all 23 surviving constants). 16 unreferenced Java classes and their 12 test
  classes, plus 16 unreferenced methods — among the classes, the finished `AssignCanonicalIdsCli`
  backfill (made redundant by save-time `canonical_id` enforcement) and the unused
  `ContextServiceBundleRetriever` eval adapter. A final orphan re-scan caught one more a level
  deeper: `MathSyntaxFixer`, the library `MathSyntaxFixCli` alone drove, deleted alongside its test
  once nothing else called it — deletions cascade, and a per-task sweep cannot see that.
  4 unused frontend dependencies, a dead probe script, 8 unused exports, and 2 duplicate default exports
  (`knip` now reports zero findings). Non-Tomcat deployment descriptors (`geronimo-web.xml`,
  `jboss-deployment-structure.xml`), JSPWiki's inherited 543 KB `OldChangeLog`, duplicated IDE
  config, an unreferenced container policy file, and licence files for artifacts no longer shipped.
  Also repaired: dangling `[{SessionsPlugin}]`/`[{ListLocksPlugin}]` invocations and five
  pre-rebrand `jspwiki.` variables in the three translated `SystemInfo` pages, and `wikantik.rss.*`
  references in the shipped `SystemInfo`/`InstallationTips` pages. The SpamFilter chain and the
  `wikantik-cache-memcached` module were reviewed and deliberately kept as dormant,
  re-activatable subsystems; both now document why they are inert.

## [2.3.16] - 2026-08-06

### Added
- `WIKANTIK_EMBEDDING_BATCH_SIZE` and `WIKANTIK_EMBEDDING_TIMEOUT_MS` entrypoint passthroughs. These
  two are coupled to how much CPU the embedding backend is allowed: a batch must complete inside the
  timeout, or the request fails, is classified transient, and after 3 retries the entire reconcile
  aborts. Capping the embedder's cores (a docker `cpus:` limit) multiplies per-batch time, so the
  stock 32-texts/30s pair — fine unthrottled — starts timing out and embedding fails outright rather
  than merely running slower. Found the hard way on a host capped to 2 CPUs to stop it power-cycling
  under sustained all-core inference. Neither knob was reachable from the container env before, so
  the only way to survive a CPU cap was to rebuild the WAR.
- `WIKANTIK_EMBEDDING_COMMIT_BATCH_SIZE` entrypoint passthrough for
  `wikantik.search.embedding.commit-batch-size`, so the embedding backfill's commit interval can be
  tuned per host from `.env` without rebuilding the WAR. Added because the setting matters most
  exactly where you cannot rebuild conveniently: a host that keeps dying mid-backfill wants a small
  interval (the value is how much embedding work a crash discards), and the default of 256 is chosen
  for a machine that stays up.

## [2.3.15] - 2026-08-06

### Fixed
- **The embedding backfill could never persist anything, so dense retrieval had been silently running
  empty.** `EmbeddingIndexService.indexAll`/`indexStale` wrapped the *entire corpus* in one
  transaction — `setAutoCommit(false)`, drain ~19.5k chunks, single `commit()` at the very end. On a
  CPU embedder that is roughly 3.5 hours in one open transaction, so any interruption (crash,
  restart, redeploy) rolled back every embedded row. Production had `content_chunk_embeddings`
  row_count 0 for days while looking healthy: the embedder was fine, ollama was fine, and the
  progress log cheerfully reported "2208 rows upserted so far" — all of it uncommitted, and all of it
  discarded when the host died mid-run.
  Completed work is now committed every `wikantik.search.embedding.commit-batch-size` rows (default
  256 — eight embedding batches, so commits land on batch boundaries). The interval is sized against
  inference cost, not commit cost: a commit is sub-millisecond next to seconds-per-chunk embedding,
  so there is no throughput argument for a larger window, and it bounds an interrupted run's loss to
  minutes instead of everything.
  Two details worth knowing. The drain uses **separate read and write connections** because the
  SELECT streams behind a server-side cursor and committing on that same connection would invalidate
  it mid-drain. And the progress callback now fires *after* the commit, so observers never see
  progress a crash would erase — the old message said "upserted", which is what made a
  never-persisting backfill look like a working one. `indexChunks` (the page-save path) deliberately
  keeps single-transaction semantics: all-or-nothing for one page is correct, and the set is tiny.

### Changed
- **Jena 6.1.0 → 6.2.0, retiring the `libthrift` security pin.** `libthrift` had been held at 0.23.0
  because 0.24.0 is binary-incompatible with jena-arq 6.1.0 and breaks TDB2 write transactions —
  `Tdb2SmokeTest` failed with a masked "forced abort", and the KG/ontology subsystem then reported
  itself disabled, 503-ing every admin KG endpoint. Jena 6.2.0 declares libthrift 0.24.0 itself, so
  the incompatibility is resolved upstream and the override is deleted rather than carried forward —
  the version now floats in from jena-arq, which is what the pin block's own rule asks for ("remove
  a pin once the declaring dependency ships the fix itself"). 0.24.0 still carries the
  CVE-2026-43869 fix, so dropping the pin costs nothing on the security side.
- **The Google Drive connector stack moves as one unit.** google-api-client 2.7.0 → 2.9.0,
  google-auth-library-oauth2-http 1.30.1 → 1.50.0, google-api-services-drive `rev20240914` →
  `rev20260720`, and the google-http-client family 1.45.3 → 2.2.0. They cannot move independently:
  google-api-client 2.9.0 requires google-http-client 2.x. All five versions now live in
  `google-*.version` properties, so the family convergence the old inline comment merely *asked* for
  is enforced by the build instead of by hand.
  google-http-client 2.0's sole breaking change is its Guava dependency moving to the `-android`
  flavour, which changes nothing here: 1.45.3 already requested `-android` (30.1.1) and the
  `sec.guava` pin has been overriding that all along. pac4j declares guava 33.6.0-jre — the exact
  version the pin carries — so the WAR still resolves a single guava and the SSO stack is untouched
  (`SSOLoginIT`/`SAMLLoginIT`/`SSOEdgeCaseIT` green). A class-level diff of google-http-client
  1.45.3 → 2.2.0 shows zero removals, three additions, and an unchanged Java 8 baseline.
  Note: no test exercises a live Drive OAuth exchange, so this is verified to compile and to not
  regress anything else — an `/admin/connectors` dry-run against a real Drive connector is still
  the only thing that proves Drive sync itself.
- Routine dependency refresh: jsoup 1.18.3 → 1.23.1 (the connectors' HTML parser), okio 3.18.0 →
  3.18.1, cyclonedx-maven-plugin 2.9.2 → 2.9.3, and the local dev Tomcat download 11.0.18 → 11.0.24.
  Frontend in-range updates land in `package-lock.json` only — the existing carets already permitted
  them — moving react/react-dom to 19.2.8, vite to 8.2.0, vitest and `@vitest/coverage-v8` to 4.1.10,
  eslint to 10.8.0, react-router-dom to 7.18.2, plus the CodeMirror and tooling packages.
  `actions/setup-node` in `quality-gates.yml` goes v4 → v6, matching `release.yml`.
  Deliberately held: `katex` (0.18.1 is out, but `rehype-katex@7.0.1` still pins `katex: ^0.16.0` and
  the app imports katex directly too, so bumping would ship two copies and split math rendering
  between the two paths) and `@testing-library/jest-dom` 7.0.0 (major, no benefit here).

### Removed
- **The blog feature is gone in its entirety.** `BlogManager` and its engine wiring, the
  `/api/blog` REST surface, the `/blog/*` SPA routes, the `BlogListing`/`ArticleListing`/
  `LatestArticle` plugins, the six React blog screens, and all blog content. Blogging moved to a
  separate application, so this removes a subsystem rather than deprecating it.
  The notable part is the page-storage layer: blog pages had their own on-disk layout
  (`blog/<username>/<slug>` as real subdirectories, with `OLD/` nested *inside* the user directory
  rather than at the top level) plus username case-folding on every cache key. That special-casing
  reached ~12 sites across `AbstractFileProvider` and `VersioningFileProvider` — shared code on the
  hot path for every page, not just blog ones — and is now gone, collapsing eight
  `isBlogPage(…) ? normaliseBlogName(…) : …` ternaries to their else-branch.

## [2.3.14] - 2026-08-01

### Fixed
- **The lexical half of `/api/bundle` stopped seeing new content the moment a page was saved.**
  `LuceneBm25ChunkIndex` was built once, at wiring time, and had no update path at all — so every
  page written since the last restart was invisible to BM25 chunk retrieval, while the dense half
  of the same fused query upserted on every save. BM25 is precisely the half that catches exact
  terms, identifiers and rare tokens that embeddings miss, and on a wiki whose pages are authored
  continuously by agents over MCP the gap widened for as long as an instance stayed up. The index
  is now maintained in place (`upsertChunks`/`reload` over a `SearcherManager`), driven from the
  chunk-projection seam. Deliberately *not* from the post-embedding callback: that only fires when
  the embedding succeeded, and BM25 — which needs chunk text alone — is what retrieval degrades to
  when the embedding backend is down, so gating its refresh there would have frozen lexical
  retrieval during exactly that outage. The same reasoning fixed the no-embedding-client
  configuration, which previously had no refresh path whatsoever in the one mode where BM25 is the
  only ranker. Reconciliation is page-scoped rather than id-scoped, because the save-time
  notification carries only the chunk ids a page still has: a page re-chunked from three chunks
  down to one would otherwise leave the two dropped chunks searchable forever.
- **`ChunkProjector`'s post-chunk sink silently dropped a consumer.** It was a single slot with two
  unrelated registrants — the search wiring and the entity-extraction wiring — and the second
  displaced the first. The only thing preventing lost work was a hand-rolled chain in
  `KnowledgeWiringHelper` that had to know about its neighbour. Sinks now accumulate
  (`addPostChunkSink`) with per-sink failure isolation, so registering a third consumer no longer
  requires knowing about the first two.

### Changed
- The embeddings test container's healthcheck matches its model tag exactly (`awk` on the first
  field) instead of `grep "^tag[[:space:]]"` — the tag contains a `.`, which was a regex wildcard,
  and the anchored prefix also matched longer variant tags whose embedding dimension differs.
- `bin/run-tests.sh` is now the single source of the IT embedder port, passing it as
  `-Dit.embed.port`; the deployed wiki's `embedding.base-url` and `DenseBundleIT`'s readiness probe
  both derive from it rather than repeating the literal.
- The SSO callback logs a WARN naming the session ID and response-committed state when it completes
  without throwing but leaves the session anonymous — instrumentation for a single unreproduced
  `SSOLoginIT` failure (#49) that previously left no evidence at all.

## [2.3.13] - 2026-07-31

### Removed
- **The Knowledge-Graph page-level graph rerank is gone** — 2,464 lines across seven production
  classes (`GraphRerankStep`, `GraphProximityScorer`, `QueryEntityResolver`, `PageMentionsLoader`,
  `InMemoryGraphNeighborIndex`, `GraphNeighborIndex`, `GraphRerankConfig`) and their seven test
  classes, plus the `wikantik.search.graph.*` properties. The 2026-06-16 ceiling spike settled it
  twice over: the shipped dense-chunk context bundle never invoked the step at all (output was
  bit-identical at every boost value), and on the page-gated path where it did run it was
  net-negative — re-extracting the evaluation slice with a much richer Claude-generated knowledge
  graph moved the result only to *zero* net lift at recall@12 and −1 at recall@5. Relational
  section relevance is not an entity-proximity signal: the graph knows which entities relate, not
  which passage answers the question. Evidence and verdict in `eval/kg-spike/A1-findings.md`.
  `RetrievalMode.HYBRID_GRAPH` / `HYBRID_GRAPH_WEIGHTED` are retained as wire-compatible labels so
  historical `retrieval_runs` rows still parse; requesting either mode now logs a warning and
  degrades to `HYBRID`. The Knowledge Graph and RDF ontology are unaffected — they remain
  first-class for the human knowledge base, agent traversal, and SPARQL.

### Fixed
- **SCIM provisioning was broken against any strictly-validating IdP.** Our
  `/scim/v2/ServiceProviderConfig` emitted `"documentationUri": ""`. The field is OPTIONAL
  (RFC 7643 §5) and an empty string is not a valid URI reference, so Authentik — which
  validates it as a URL — failed to parse the document, logged "failed to get
  ServiceProviderConfig", could not establish our capabilities, and then silently
  provisioned nobody. Every one of our own SCIM tests passed because none of them
  URL-validate. The field is now omitted, pinned by `ScimDiscoveryResourceTest` plus a
  recursive guard that no `*Uri`/`*Url` field in the payload is ever blank.
- **A rendering defect in the admin security page.** `ContainerRoleVerifier` built its roles
  header with `.append(roles.length).append(1)`, which concatenates digits rather than adding —
  two roles rendered `colspan="21"` instead of `colspan="3"`. Caught by a test written to fail
  first.
- **A repeat deploy no longer destroys the rollback target.** `remote.sh deploy` tagged the
  remote `wikantik:latest` as `wikantik:rollback` *before* loading the new image, so deploying
  the same image twice — a retry, a double-invoke, an idempotent re-deploy — copied the
  just-deployed image onto `:rollback`, leaving `:rollback == :latest` and nothing to roll back
  to (observed on the 2.3.12 deploy). The prior image is now parked under a temp tag and
  promoted to `:rollback` only once the newly-loaded image is known to differ. IDs are compared
  remote-side because `docker save | docker load` recomputes the image ID when the two daemons
  use different storage backends.
- **A deploy that silently changes nothing now fails.** The health poll only proved *something*
  healthy was listening, so it passed when compose declined to recreate the container and the
  previous version stayed up. Deploy now asserts the running container's image is the image it
  just shipped, and fails loudly naming both IDs.

- **The backup sidecar no longer overwrites a caller's environment.**
  `docker/backup/backup.sh` unconditionally reset `PATH` and re-exported every variable from
  PID 1's environ (the BusyBox crond fix), which clobbered any explicitly-supplied `PATH` or
  env — silently defeating the offline test harness, whose `pg_dump`/`psql` stubs were dropped
  on the floor so `bin/tests/test-backup.sh` could never pass anywhere. Both steps now *repair*
  a stripped environment instead of overwriting a good one: `PATH` is restored only when
  `pg_dump` is not already resolvable, and PID 1's values fill in only variables the caller
  left unset. Cron behaviour is unchanged.
- **Two green CI gates that were red.** The complexity ratchet caught two violations introduced
  by the 2.3.12 design-pattern pass — `AnthropicHttpCaller.call` at 9 parameters and
  `PageCanonicalIdsDao.upsert` at cognitive complexity 24 (threshold 20). The former groups its
  four connection arguments into an `Endpoint` record; the latter splits its INSERT and UPDATE
  branches into `insertNew`/`updateExisting` with a shared stale-slug-owner warning. Behaviour
  is unchanged. Dependency scanning flagged `brace-expansion` and `postcss` (both dev-only,
  both upgraded).

### Added
- **Version-identified rollback targets.** Deploy tags `wikantik:<X.Y.Z>` on the remote from the
  image's `org.opencontainers.image.version` label and retains the newest `ROLLBACK_KEEP`
  (default 5), so prior releases stay addressable instead of becoming dangling `<none>` images
  that `docker image prune` deletes. `remote.sh rollback --to X.Y.Z` re-promotes a named
  version (validated as X.Y.Z before it reaches a remote shell) and lists what is available
  when the requested one is absent.
- **The `bin/tests/` shell suites now run in CI** (`quality-gates.yml`), covering `remote.sh`,
  `container.sh`, the backup sidecar and the DB helpers — none of which the Maven reactor
  touches, so until now they only ran when someone remembered to. The job seeds `.env` from
  `.env.example` first, because the compose files declare it as a required `env_file` and
  without it `docker compose config` fails outright.
- **`osv-scanner.toml`** — a reviewed suppression list for the dependency gate. Its single
  entry documents why the react-router RSC advisory cannot apply here (the SPA uses no RSC
  APIs) and that no fixed version exists for `react-router-dom`, with an expiry so it cannot
  rot silently.

## [2.3.12] - 2026-07-26

### Fixed
- **Six latent defects from the 2026-07-25 quality audit.** `COEPFilter` read its mode from
  an init-param named `CORPValue`, so a configured `COEPValue` was silently ignored and the
  filter always emitted its default policy. `BasicAttachmentProvider.deleteVersion` was a
  `// FIXME: Does nothing yet` stub that returned normally without deleting the version file
  or its author/changenote properties. The plugin registry used a plain
  `HashMap` mutated after publication (unsafe under concurrent plugin lookup). `ReferenceManager.clearPageEntries`
  NPE'd on a page with no recorded references. `GenericCommand.toString` doubled the target
  in its output. `AdminProfilingServlet` swallowed exceptions in unlogged catch blocks and
  returned Tomcat's HTML error page instead of the JSON error envelope; it also set
  `Content-Disposition` download headers before the 404 check, attaching them to JSON error
  responses.

### Changed
- **Design-pattern consolidation pass** across the header filters, MCP tool surface, JDBC
  repositories and request context — behaviour-preserving except where noted. Ten
  single-header security filters now share `SingleValueHeaderFilter`; `AbstractMcpTool` moved
  to mcp-core and covers all 43 tools, which means **ten admin MCP tools that previously
  returned bare error strings now return the standard JSON error envelope**. Also: a
  `RouteTable` dispatcher, `KgJdbcSupport`/`SpineJdbcSupport` JDBC Template Method (68 methods
  across 7 repositories), `WikiContext` scope objects, `isNodePublic` as the single ACL
  authority for ontology projection, and extracted `OllamaHttpCaller`/`AnthropicHttpCaller`
  helpers shared by the four extractor/judge implementations.

### Internal
- **Test-suite performance and reliability pass.** Per-class `TestEngine` instances for 15
  wikantik-rest and 5 wikantik-main classes (~85s of class setup saved), a shared
  `RestTestSupport` fixture, a `deleteQuietly` helper replacing ad-hoc cleanup in 17 files,
  a session-id isolation seam, a sub-second CLI poll seam, parameterized `TextUtilTest`, and
  vacuous asserts (post-polling `if (size > 0)` guards that passed on zero results) repaired.

## [2.3.11] - 2026-07-25

### Added
- **Code-health site.** `bin/site.sh` generates an aggregated Maven site — unit+IT
  coverage, module coupling (graphviz SVG), PMD/CPD, SpotBugs, surefire, tech-debt
  (TODO/FIXME) and dependency-update reports, with per-module drill-down — and
  `bin/deploy-site.sh` publishes it to https://wikantik.com/site (excluded from
  indexing). Reporting only: no build gate and no change to `mvn install`.

### Removed
- **The legacy `pageName` / `pageNames` / `name` aliases for `slug` / `slugs`** on the
  admin and knowledge MCP tools. Every affected tool already declared `slug` required
  and advertised it in its description; the aliases only worked because mcp-sdk 1.x did
  not validate tool inputs. Under 2.0.0 the SDK rejects an alias-only call before the
  tool runs, so the aliases are gone rather than left half-working. **Callers must send
  `slug`/`slugs`.** MCP *prompt* arguments (e.g. `audit-links`) are a separate surface
  and still use `pageName`; response payloads still carry a `pageName` field.

### Security
- **Server-side rendering of `/wiki/*` now enforces the view ACL.** `SpaRoutingFilter`
  rendered the full page body into the SSR `#root` and the JSON data island for every
  HTML request, with no permission check at all — so an anonymous `GET /wiki/RestrictedPage`
  returned the entire body even though `GET /wiki/RestrictedPage?format=md` correctly 404'd
  (`WikiPageFormatFilter`, mapped to the same URL pattern, has always gated on `view`).
  The SSR path now resolves the caller's session and applies the same check, serving the
  bare SPA shell with a 404 when denied — hiding the body, title, summary and the page's
  existence. The permission decision is also folded into the ETag, so a browser cannot be
  handed a 304 for a body it is no longer allowed to see after logging out.
- **Inline page ACLs now grant to the principal they name.** The page-text fast path handed
  `parseAcl` the whole `[{ALLOW view Admin}]` match, whose `StringTokenizer` folded the
  trailing `}]` into the *last* principal name — so `[{ALLOW view Admin}]` produced an entry
  for a principal literally called `Admin}]`. The ACL was non-empty (so the page was
  restricted) but matched nobody, denying every non-admin caller including the intended
  grantee; with a comma-separated list only the final principal was affected. The braces are
  now stripped before parsing, exactly as the render path has always done.

### Changed
- **mcp-sdk 1.1.2 → 2.0.0.** The SDK now validates tool inputs against the declared JSON
  schema before `execute()` runs, and returns the input schema as a plain `Map` rather than
  a typed `JsonSchema`. Consequently the **legacy `pageName`/`pageNames`/`name` aliases for
  `slug`/`slugs` are retired** on the admin and knowledge MCP tools: every one of those tools
  already declared `slug` required and advertised it in its description, and the aliases only
  worked because 1.x validated nothing. Callers must send `slug`/`slugs`. The MCP *prompt*
  arguments (e.g. `audit-links`) are a separate surface and still use `pageName`.
- **Dependency refresh to latest stable.** apache parent 35 → 39 (which also required pinning
  `maven.compiler.release`/`javaVersion` — the new parent derives all three compiler
  coordinates from its own `javaVersion`, default 8, and `release` wins over `source`/`target`,
  which silently compiled the reactor to Java 8), anthropic-java 2.44.0 → 2.52.0, junit
  6.1.0 → 6.1.2, log4j2 2.26.0 → 2.26.1, pac4j 6.5.4 → 6.5.5, postgresql 42.7.11 → 42.7.13,
  tika 3.3.1 → 3.3.2, selenide 7.16.2 → 7.17.0, selenium 4.45.0 → 4.46.0, bouncycastle
  1.84 → 1.85, jackson3 3.2.0 → 3.2.1, okio 3.17.0 → 3.18.0, plus cargo/jar/spotbugs/taglist/
  versions plugin bumps. `libthrift` is deliberately held at 0.23.0: 0.24.0 is binary-
  incompatible with jena-arq 6.1.0 and breaks TDB2 write transactions (which in turn made the
  Knowledge Graph subsystem report itself disabled and 503 every admin KG endpoint), and
  0.23.0 already carries the CVE-2026-43869 fix.
- **Code-quality pass** from a full SpotBugs + PMD + CPD sweep. Three swallowed auth
  exceptions now log (notably `JDBCGroupDatabase`, where a `SQLException` made a database
  failure look like an empty group, silently suppressing every permission its members
  derive from it); the five worst CPD duplications were factored out; dead loggers, fields
  and imports removed; `QueryStructureHeuristic` pinned to `Locale.ROOT` (its ASCII markers
  stopped matching under a Turkish default locale). `LuceneSearchProvider` lost two
  vestigial ACL fields and a stale comment that together implied it filtered results by
  permission — it does not; that happens at the REST layer.

### Fixed
- **`bin/run-tests.sh` no longer reports IT results from a stale build.** Phase 1 ends with
  `install`; when it failed, the IT modules (which resolve from `~/.m2` without `-am`) ran
  against the *previous* build's jars and reported pass/fail for code that was not in the
  working tree. The IT phase is now skipped with an explicit reason when the unit phase
  fails. `--it` still runs unconditionally — that flag already means "assumes `--unit` ran".

## [2.3.10] - 2026-07-21

### Added
- **CPU embedding sidecar for prod (docker-compose.prod.yml).** An `ollama` service
  (no host port, compose-network only, `cpus: 6` / 4G limits, model kept resident)
  serves `qwen3-embedding:0.6b` so docker1 runs `genai.mode=embeddings-only` while
  the GPU inference host is packed: hybrid search and the dense bundle source stay
  live (~150 ms warm query embeds on the Ryzen 5825U); chat inference (extractor,
  judge, reranker) remains force-disabled.

## [2.3.9] - 2026-07-21

### Fixed
- **Context bundle now works without an LLM.** With no embedding client (hybrid search
  disabled, or the `wikantik.genai.mode` ceiling forcing embeddings off) the search wiring
  bailed out before registering the bundle's chunk sources — so `/api/bundle`, `/api/briefing`,
  and the `assemble_bundle`/`get_briefing` MCP tools returned zero sections even though the
  BM25 lexical index needs no LLM at all. The LEXICAL/HYBRID sources are now wired BM25-only
  in that configuration; an explicitly-dense request honestly returns empty. Found while
  validating an inference-host-offline deployment.
- **Per-thread guest sessions no longer leak across engines.** The static guest-session cache
  handed the first engine's guest (with that engine's manager references) to any engine on the
  same thread — in embedded multi-engine hosts this could silently drop permission-filtered
  results or fail session lookups. The cache now rebinds when the engine changes.

### Changed
- **Gang-of-Four refactoring pass.** Builders for the entity-extraction indexer,
  `DefaultKnowledgeGraphService`, and `RetrievedPage`; a Template Method base enforcing the
  fail-closed `poll()` contract once for the Confluence/GitHub/Drive connectors and the shared
  error envelope for all 19 knowledge MCP tools; admin content/hub-discovery resources aligned
  to the house Command dispatch-table idiom; shared bulk-action result envelope. No wire-format
  changes; PMD complexity ratchet unchanged.

## [2.3.8] - 2026-07-21

### Fixed
- **Concurrent renders of one page could throw and silently serve raw markdown.** The parsed-
  document cache shares a single flexmark AST across requests, and flexmark mutates document
  state during render (footnote ordinal resolution) — concurrent first-renders of the same page
  intermittently threw `ConcurrentModificationException`, and the SPA then degraded to showing
  the page's raw markdown instead of HTML. Renders are now serialized per document instance
  (repeat renders of a hot page are absorbed by the HTML cache before that point), a regression
  test hammers the path from 16 threads, and the render-failure log now includes the stack trace
  instead of just the exception message.

### Changed
- **Test-suite overhaul: full pre-commit gate 23:44 → ~4:30 with more coverage.** Canonical gate
  is now `bin/run-tests.sh --parallel 4` (unit tests once + all four IT modules 4-wide on
  reserved ports; the previously-omitted `knowledge-disabled` IT module is back in the default
  gate). Unit-test JVMs run with a reduced bcrypt work factor via the new clamped, warn-logged
  `com.wikantik.util.bcrypt.cost` system property — production and the IT Tomcat keep cost 12
  and runtime behavior is unchanged. Ten flaky or order-dependent tests were root-caused and
  fixed, and five previously-vacuous search assertions now assert for real.

- **`bin/container.sh smoke-test` / `-e test` now run the compose overlay on its base file.**
  `docker-compose.test.yml` is deltas-only; standalone use was invalid, collided with a
  bare-metal Tomcat instance on port 8080, and `down -v` shared the `dev` project's Docker
  namespace (risking cross-environment volume deletion). It now runs base + overlay under a
  dedicated `-p wikantik-test` project with `WIKANTIK_HOST_PORT=18080`.

## [2.3.7] - 2026-07-16

### Added
- **`wikantik.genai.mode` cost ceiling.** A new `GenAiMode` enum (`full` | `embeddings-only` |
  `none`) caps which LLM operations a deployment is allowed to perform. Each config resolves the
  ceiling once inside its own `fromProperties` (extractor, judge, reranker, decomposition,
  embedding) and ANDs it into the effective enabled/backend value, rather than checking it at
  scattered call sites. An absent, blank, or unrecognized value falls back to `full` with a logged
  warning — existing deployments and operator typos degrade gracefully instead of failing closed.
- **`wikantik.knowledge.enabled` subsystem flag.** Turning the Knowledge Graph off skips KG
  service construction entirely — no KG tools registered on either MCP server,
  `/admin/knowledge-graph/*` and `/api/page-knowledge/*` return 503 naming the flag — while
  chunking and the embedding/dense-retrieval pipeline stay fully active; entity extraction is
  skipped regardless of the configured extractor backend.
- **`GET /api/capabilities`.** A public, pre-login endpoint reporting `knowledgeGraph`,
  `hybridSearch`, `genaiMode`, `ontology`, `connectors`, and `citations` flags computed fresh from
  wiki properties on every request. The frontend fetches it once via a fail-open
  `CapabilitiesProvider` and hides Knowledge Graph navigation (reader + admin sidebar) up front
  instead of flashing it and then hiding it.
- **Cloud deployment reference infrastructure.** `deploy/aws/` and `deploy/gcp/` are minimal
  single-VM Terraform modules (EC2 + EBS/DLM snapshots or Compute Engine + a persistent disk with
  snapshots, one security group / two firewall rules, a static IP, secrets in SSM Parameter Store
  / Secret Manager, an optional DNS record) sharing one cloud-init template that installs Docker,
  relocates its data root onto the persistent volume, fetches secrets, and brings up the Compose
  stack for a chosen GenAI tier and ingress mode. A new `docker-compose.cloud.yml` overlay adds the
  registry image reference (no local build), `caddy` (Let's Encrypt) / `cloudflared` (tunnel) /
  `ollama-embed` (CPU embeddings) profiles, and a named-volume backup sidecar.
- **Pull-based VM updates.** `deploy/bin/wikantik-update.sh` (GHCR pull, retag-to-rollback, `.env`
  image swap, health-poll, auto-rollback) and a new `bin/remote.sh deploy --pull TAG` mode
  (remote-side pull + tag instead of a local build/save/ssh-load) let a cloud-init-provisioned VM
  upgrade without a local build.
- **Reranker and decomposition rows in the llm-activity log**, plus GenAI cost-tier documentation
  (`docs/CostTiers.md`) covering which LLM seams `wikantik.genai.mode` gates and how to verify
  enforcement.
- **Claude page extractor wired for admin batch KG extraction.** `POST
  /admin/knowledge-graph/extract-mentions` previously returned 503 under `backend=claude` because
  the bootstrap-indexer dispatch only ever built an `OllamaPageExtractor`; it now selects the
  extractor by the configured backend, so a cloud (Anthropic-only) tier can backfill Knowledge
  Graph mentions across an existing corpus.

### Changed
- **`RemoteIpValve` header is now configurable.** `wikantik.proxy.remoteIpHeader` (default
  `CF-Connecting-IP`, unchanged for docker1) lets a cloud deployment behind a different trusted
  proxy (an AWS/GCP load balancer, etc.) supply its own header via `PROXY_REMOTE_IP_HEADER`.
- **`capabilities.hybridSearch` is now ceiling-adjusted.** It ANDs the raw flag with
  `GenAiMode.allowsEmbeddings()` — mirroring `EmbeddingConfig`'s effective-enablement formula —
  instead of a raw property pass-through, closing a drift where `/api/capabilities` could report
  hybrid search as available under `genai.mode=embeddings-only`/`none` when the embedding config
  itself had disabled it. A parity test (`CapabilitiesResourceTest`) guards the two from drifting
  apart again.

### Fixed
- **Cloud compose overlay review fixes.** A dedicated DB host/port seam avoids `POSTGRES_HOST`
  shadowing between the app and bundled-db containers, the textfile-collector volume is
  unconditionally named (was silently anonymous with the backup profile off), and the Caddy
  empty-domain failure mode is verified rather than assumed.
- **AWS cloud-init secret handling hardened.** Secrets are fetched fail-closed and are never
  sourced as shell variables, closing an injection surface in the boot script.
- **`bin/remote.sh deploy --pull TAG` validates the tag/image ref before interpolation**, and
  `wikantik-update.sh` gained a self-lock plus documented notes on when a rollback is skipped.
- **RSS/Atom feed connector: an all-feeds-unreachable sync now returns an incomplete batch**
  instead of an empty-but-successful one, so the sync-status probe correctly reports "unreachable"
  rather than silently looking healthy.
- **Hub-discovery 503s now cite `wikantik.knowledge.enabled` by name** instead of a generic error
  when the Knowledge Graph subsystem is off.

## [2.3.6] - 2026-07-15

### Added
- **Connector framework — six external-source connector types syncing into derived pages.** A new
  `wikantik-connectors` module adds a `SourceConnector` SPI (`com.wikantik.api.connectors`) and a
  hash-dedup, cursor-resume, tombstone-deriving `SyncOrchestrator` shared by filesystem, auth-free
  web-crawler (jsoup + crawler-commons; BFS with scope/depth/robots.txt/politeness), sitemap
  (urlset + sitemapindex), RSS/Atom feed (Rome-backed; full-article or inline; archive-window
  semantics), Google Drive (OAuth2 refresh-token consent flow; Google Docs → markdown), and
  GitHub + Confluence (static-token REST clients) connectors. Every connector rides the existing
  derived-page ingestion pipeline (`derived_from` provenance, machine-owned body per ADR-0004) via
  a new `DerivedPageSinkAdapter`; `poll()` is contractually never-throws, so one connector's
  failure never blocks the sync scheduler or mass-deletes pages from a stale/failed listing.
- **Admin UI for connector management** at `/admin/connectors` — a list + detail view
  (overview/settings/authorization/runs/pages tabs, gated delete) and a guided **Add Connector
  wizard** (type picker → source config → authorize → dry-run test → review) that also supports
  one-click import of legacy properties-defined connectors and an OAuth deep-link flow for Google
  Drive consent.
- **DB-backed connector configuration with hot-apply.** Connector definitions now live in
  `connector_configs` (migration V048; `ConnectorConfigCodec` validates all 6 typed shapes) and are
  CRUD'd through `/admin/connectors/*` REST; `ConnectorConfigService` rebuilds and hot-swaps the
  connector registry on every change — no restart required. Per-connector sync intervals are driven
  by a due-tick scheduler (replacing one fixed-rate loop shared by every connector), and per-run
  history is recorded in `connector_sync_run` (migration V049, purged on connector delete so a
  recreated connector id starts clean).
- **Encrypted connector credentials store.** Secrets (GitHub token, Confluence API token, Google
  Drive client secret + refresh token) are AES-256-GCM encrypted (`AesGcmCipher`) in a new
  `connector_credentials` table (migration V047) keyed by `wikantik.connectors.crypto.key`,
  injected/listed/deleted via `/admin/connector-credentials/*`; the config-body validator
  independently rejects secret-named keys submitted in plaintext as a defense-in-depth backstop.
- **Reader-facing provenance for derived pages.** A provenance banner on the page view and ↯
  badges in search results and the sidebar mark pages that originated from a connector sync;
  per-connector content defaults (cluster/tags/name-prefix) apply only at page creation, never
  overwriting curation.
- **Kill switch.** `wikantik.connectors.enabled` (default **true** — it's a kill switch, not an
  opt-in) is a hard stop for syncing; config CRUD keeps working even when disabled, so a read
  replica or a maintenance window can pause syncing without losing configuration.
- **Experimental query decomposition for the context bundle** (default off). A fail-closed LLM
  query planner (`wikantik.bundle.decomposition.*`) can split a multi-part query into sub-queries
  fused via N-ary RRF. Measured on a relational eval set it scored *worse* than the undecomposed
  control (hop-recall 0.611 → 0.500 with RRF score-sum letting the majority co-mention topic drown
  out the minority side); a round-robin fusion variant closed part of the gap but still trailed
  control. Ships disabled pending a larger multi-hop eval corpus — verdicts banked in
  `eval/bundle-corpus/baseline-notes.md`.

### Fixed
- **GitHub / Confluence connector hardening (final review).** GitHub URL path segments are now
  percent-encoded before use, and a malformed Confluence listing page no longer silently tombstones
  the rest of the sync batch (`PageListing.skippedMalformed` surfaces the fault instead).
- **Tombstones never derive from an untrusted snapshot.** A connector-side listing failure could
  previously be misread as "everything was deleted"; tombstone derivation now requires a trusted,
  complete snapshot, closing a mass-delete-on-outage risk.
- **Per-connector sync lock.** A manual `/admin` sync trigger could previously race the scheduler's
  own due-tick for the same connector; both paths now share one lock.
- **Response and download sizes are capped** across the HTTP-based connectors (GitHub, Confluence,
  Google Drive, web crawler) via a shared `CappedBodySubscriber`, as an OOM defense against a
  malicious or misconfigured upstream.

## [2.3.5] - 2026-07-10

### Changed
- **MCP `update_page` can now edit editorial default-content system pages (e.g. `About`).**
  System pages stay write-protected against MCP, but pages exempted via the new
  `SystemPageRegistry.isMcpEditable` predicate (configurable through
  `wikantik.systemPages.mcpEditable`, default `About`) are curator-maintainable through
  the agent surface. Destructive operations (`delete_pages`, `rename_page`,
  `mark_page_verified`) remain blocked for all system pages, so the discovery anchor
  cannot be removed or renamed.

## [2.3.4] - 2026-07-08

### Changed
- **Toolchain and runtime upgraded from Java 21 to Java 25 (LTS).** The `jdk.version`
  21→25 bump cascades to the compiler source/target, the `requireJavaVersion` enforcer
  gate, and every PMD `targetJdk`; the Docker build/runtime images move to
  `maven:3.9-eclipse-temurin-25` / `tomcat:11.0.22-jdk25-temurin`; CI + release workflows
  and the operator/developer prerequisite docs are synced to JDK 25. The pinned toolchain
  (JaCoCo 0.8.15, Mockito 5.23.0) already supports class-file v69; the incubating Vector
  API stays enabled via `--add-modules=jdk.incubator.vector`.
- Local deploy scripts now fail loud when run on a JDK older than 25.

### Added
- **Fail-loud OIDC discovery reachability self-check at startup.** When SSO is configured,
  the engine verifies the OIDC discovery endpoint is reachable at boot and fails loud,
  instead of surfacing the misconfiguration only on the first (lazily fetched, cached)
  login attempt.

## [2.3.3] - 2026-07-05

### Added
- Context briefing service: get_briefing MCP tool + GET /api/briefing (session-start context injection for coding agents), briefing_log telemetry (V044), client shims under clients/.

## [2.3.1] - 2026-07-03

### Changed
- **Ontology snapshots are now cached.** `/sparql`, the `sparql_query` MCP tool, ontology-aware
  query expansion, and the RDF export no longer rebuild the full corpus-wide RDFS materialization
  per call; `OntologyModelManager` caches the inference/union snapshots and invalidates on write,
  guarded by a write-generation counter against concurrent-build races.
- **Default dense retrieval backend is now `lucene-hnsw`** (was `inmemory`). True ANN with
  incremental upserts replaces the O(corpus) brute-force scan per query; `inmemory` remains
  available for dev/small corpora. One canonical `ChunkVectorIndex` instance is now shared by the
  hybrid search wiring and `retrieve_context`'s dense path (previously two full index builds per
  boot, one silently stale).
- **SSR `/wiki/*` responses are now revalidatable.** `private, no-cache` + weak ETag (shell
  fingerprint, page version, mtime) replaces `no-store`; repeat navigations get 304s that skip the
  body read, render, and injection entirely. Frontmatter is parsed once per SSR request (was 2-3×).

### Fixed
- **`PermissionFactory` could return the wrong page's permission on a hashcode collision** (the
  long-standing XOR-key FIXME). Replaced the `synchronized(WeakHashMap)` — a process-global lock
  taken on every permission check — with a bounded Caffeine cache keyed by a value record.
- **Bulk viewability filtering no longer re-reads page bodies.** `DefaultAclManager` caches parsed
  ACLs keyed by (name, version, mtime), and `/api/pages` uses a batch filter with a one-time
  blanket-grant fast path — ACL-less pages skip per-page policy evaluation entirely; response
  semantics (`total` over the viewable set, restricted names hidden) unchanged.
- **`GET /admin/users` N+1 query storm.** One `SELECT` via the new `UserDatabase.findAllProfiles()`
  replaces 1+N pool checkouts; a single unmappable profile no longer fails the whole response.
- **Rendering no longer builds throwaway flexmark machinery.** `MarkdownRenderer` stops
  instantiating a full discarded `MarkdownParser` per render; the six stateless stock flexmark
  extensions are shared statics; `InMemoryChunkVectorIndex.upsertChunks` drops from ~3 corpus
  copies per save to 1.

## [2.3.0] - 2026-07-03

### Added
- **Two-tier per-IP rate limiting on the public HTTP surface.** A `RateLimitFilter`
  (sliding-window, Caffeine-backed) guards `/api/*`, `/sparql`, `/id/*`, and `/export/*` against
  compute-amplification abuse, with separate burst and sustained tiers per client IP. Client IP is
  resolved through Tomcat's `RemoteIpValve` (CF-Connecting-IP), so limits key on the real caller
  behind Cloudflare. Default-on; tunable via `WIKANTIK_RATELIMIT_*` environment variables. The
  reusable `SlidingWindowRateLimiter` lives in `wikantik-http`.
- **Retrieval-coverage signal on the context bundle.** Every `/api/bundle` response and
  `assemble_bundle` MCP result now carries a `coverage` block — `sectionCount`, `distinctPageCount`,
  `topSimilarity` (true dense cosine), and a `confidence` label (`strong` / `partial` / `weak`) —
  so an agent can tell how well-grounded an answer will be before composing it. Coverage is recounted
  after the ACL view-gate, downgrading `strong`→`partial` when access filtering thins the result
  below the strong floor. MCP tool descriptions now route count / enumeration questions to the
  structured `sparql_query` / ontology tools rather than the prose bundle.

### Changed
- **`wikantik-mcp-core` module extracted.** The shared MCP substrate (`McpTool`, `McpToolUtils`,
  `McpAudit`, endpoint bootstrap, access filter, config, and the shared `query_nodes` /
  `search_knowledge` tools) moved into a new `wikantik-mcp-core` module, eliminating the
  `wikantik-knowledge → wikantik-admin-mcp` dependency edge (a module cycle).
- **WikiEngine god-class reduced via a late-bound service registry.** The 78 hand-maintained
  `mgr_*` fields and their typed reader/writer maps are replaced by a generic
  `EngineServiceRegistry` (CBO 143→86, ~2337→1894 LOC); an ArchUnit guard (R-5) prevents
  re-accretion of service fields/setters. Documented in ADR-0008.
- **Three critical-area god-class / complexity decompositions.** `AdminKnowledgeResource`
  (1666→290 LOC dispatch-only; handlers extracted to `com.wikantik.rest.knowledge`),
  `DefaultContextRetrievalService` (644→396 LOC; `RelatedPagesFinder` / `PageListEngine` /
  `ContributingChunkAssembler` extracted), and `SemanticHeadRenderer` (516→182 LOC facade;
  `PageSeoModel` + `JsonLdEmitter` + `HeadTagWriter`, NPath 46,080→clean) — all behavior-preserving,
  guarded by their characterization suites.

### Fixed
- **SpotBugs real findings repaired.** A lock-chain return-value bug and dead `WikiEngine.injector`
  Guice plumbing were fixed; two idiom-level detectors that produce only false positives in this
  codebase were suppressed.

### Internal
- **CI complexity ratchet.** A `pmd:check`-backed `complexity-gate` profile fails the build on any
  *new* PMD design-rule violation not already in `build-support/pmd-complexity-baseline.properties`
  (a burn-down baseline — entries only ever come out). `SemanticHeadRenderer` (6 rules) is the first
  burn-down.
- **Retrieval-experiment harness moved out of the production WAR.** The 14 experiment classes moved
  from `src/main` to `src/test` (test-scope only); the production jar now contains zero experiment
  classes. The grounded-agent eval harness defaults to a local Ollama (`gemma4:12b`) backend.

## [2.2.0] - 2026-06-29

### Added
- **Per-request retrieval-mode toggle on the context bundle.** `GET /api/bundle?mode=hybrid|dense|lexical`
  and a `mode` argument on the `assemble_bundle` MCP tool now select the retrieval strategy per call:
  `hybrid` (default — unchanged behavior), `dense` (vector-only), `lexical` (BM25-only). Backed by a
  `RetrievalMode` enum and a per-mode candidate-source map wired through the bundle assembly service;
  an unavailable mode degrades to the default with a logged warning, and an invalid value returns a
  clear error listing the valid modes. The existing `assemble(query)` API and the no-`mode` request
  path are fully backward compatible.

### Changed
- **`assemble_bundle` repositioned as the primary answer-grounding MCP tool; `retrieve_context`
  reframed as page/section discovery.** The tool descriptions now steer agents to `assemble_bundle`
  (ranked, de-duplicated, version-pinned, citation-bearing section text) for composing answers, and
  add anti-loop and ground-only-in-returned-text guardrails to `retrieve_context`. Measured against
  the grounded-agent eval: agents adopt `assemble_bundle` as their primary tool (from unused to
  most-used) and per-answer retrieval looping drops sharply, with answer correctness held flat.
- **KG judge guard-rejections log at INFO instead of WARN.** Closed-vocabulary and
  SHACL-non-conformant edge skips are the ontology gate working as designed; they no longer read as
  errors in the logs.

### Fixed
- **Embedding indexer distinguishes transient backend failures from poison-pill chunks.** A
  503 / timeout / connection error while (re)embedding is now retried with bounded backoff instead of
  being treated like a permanently-bad chunk and mass-skipped, so a brief inference-backend hiccup no
  longer leaves silent holes in the dense index. Transactional indexing paths also roll back
  explicitly on a runtime error rather than relying on connection-close.
- **KG judge log-spam during a backend outage.** The per-proposal WARN flood is replaced by one
  per-tick transient-unavailable summary, and transport + parse failures are demoted to DEBUG (they
  are aggregated in the tick summary).
- **KG judge JSON parsing hardened.** A judge response missing its message content now degrades to a
  clean transient-retry verdict instead of throwing a `NullPointerException`.
- **`wikantik.bundle.dense.enabled=false` honored again.** The page-gated fallback that this property
  documents was inadvertently bypassed by the per-mode rewiring; it is restored.

### Internal
- **Grounded-agent eval harness** (`eval/agent-grounding/`) — a reproducible scorecard measuring
  whether MCP grounding beats a cold model on Wikantik-internals questions; gained an opt-in
  `--samples N` median mode for noise-robust gated runs and was used to validate the interface
  changes above.

## [2.1.7] - 2026-06-27

### Changed
- **Dependency upgrades.** Apache Jena 5.2.0 → 6.1.0 (major; the ontology RDF/SPARQL/SHACL/TDB2
  surface uses only bedrock APIs and is unaffected), Lucene 10.4 → 10.5, pac4j 6.5.3 → 6.5.4,
  anthropic-java 2.42 → 2.44, cyclonedx-maven-plugin 2.9.1 → 2.9.2. Verified across the full unit
  and integration suites.
- **Frontend upgraded to React 19 and Vite 8 (Rolldown).** React 18 → 19 and the build toolchain to
  Vite 8 with the Rust-based Rolldown bundler — ~8× faster production builds, and esbuild + rollup are
  dropped (clearing their advisories; `npm audit` is clean). Heavy vendor libraries (React, katex,
  CodeMirror, Cytoscape) are split into separate long-term-cacheable chunks, shrinking the eager entry
  bundle. Node 20.19+ (or 22.12+) is the documented build prerequisite (corrected from "18+").

### Fixed
- **React 19 rendering regression.** React 19 re-applies `dangerouslySetInnerHTML` on every re-render
  of the host element (React 18 skipped an unchanged value), which wiped the copy buttons, KaTeX
  output, and comment highlights that post-render effects inject into rendered pages. The article
  element is now memoized on its HTML string, so unrelated re-renders (scroll-spy, drawer, text
  selection, modals) keep the enhancements. Affected the page reader (`PageView`) and the blog views.
- **Spam rate-limiter crash.** `DefaultSpamRateLimiter` cleared its temporary-ban list and
  modification queue via `CopyOnWriteArrayList.iterator().remove()`, which throws
  `UnsupportedOperationException` — so cleanup threw whenever an expired entry was present. Rewritten
  with `removeIf()`.
- **`WikiDocument.getContext()` NPE** when `setContext()` had never been called (the `WeakReference`
  field was null); now null-guarded.

### Removed
- **Dead Guice integration.** `WikiModule`, the `WikiEngine` Guice `injector` field/branch, and the
  `com.google.inject:guice` dependency are removed — Guice was scaffolded but never wired (never
  instantiated, no injector ever assigned, no `@Inject` anywhere). The `guava` security pin is
  retained (guava is still pulled transitively via pac4j-oidc/pac4j-saml).

### Internal
- **Code-quality pass.** Extracted `KnowledgeJsonMapper` from `AdminKnowledgeResource` (Extract Class),
  deduplicated the SCIM resource HTTP dispatch into `AbstractScimServlet` (Template Method), and added
  ~315 behavior-asserting unit tests — reactor line coverage 79.0% → 80.2%.
- **SpotBugs configured for deeper analysis** (effort=Max, threshold=Low). Fixed the genuine findings
  (audit-chain `ResultSet` handling, `Locale.ROOT` on locale-independent case conversions, XHTML DTD
  constants made `final`) and suppressed the documented-convention noise so the scan stays actionable.

## [2.1.6] - 2026-06-26

### Security
- **Security headers now actually reach server-rendered HTML pages.** The `Content-Security-Policy`,
  `X-Frame-Options`, HSTS, `X-Content-Type-Options`, Referrer-Policy, and COEP/CORP filters were
  mapped in `web.xml` *after* `SpaRoutingFilter` / `WikiPageFormatFilter` — and those filters serve
  `/wiki/*` (and the SPA shell) by writing the response body and returning **without** continuing the
  filter chain. The net effect: no server-rendered page (`/wiki/*` and every SPA route a browser
  loads) carried any security header — they appeared only on API/JSON and static-asset responses, so
  the 2.1.4 CSP/clickjacking hardening never protected the pages users actually view. The
  content-serving filters are now ordered last in the chain, after the header filters. Locked in by a
  web.xml-ordering unit guard (`SecurityHeaderRegistrationTest`) and a `/wiki/*` wire-level case in
  `SecurityHeadersIT`.

## [2.1.5] - 2026-06-26

### Security
- **`list_clusters` (knowledge-mcp) no longer leaks a restricted cluster hub page.** Each cluster's
  hub-page descriptor (slug, title) is now redacted to `null` when the hub page is not viewable by an
  anonymous guest, completing the slug-gateable part of the agent-surface access-control work for the
  aggregate enumeration tools. The cluster name and article count are unchanged.

## [2.1.4] - 2026-06-25

### Added
- **Admin → Content & Index: "Reindex Search (Lucene)" action.** A lightweight,
  non-destructive button that re-indexes every page into Lucene **only** — no rechunk
  and no re-embedding — for backfilling new Lucene index fields (such as the 2.1.3
  page-id DocValues) across existing segments without the full *Rebuild Indexes* cost.
  Surfaces the existing `POST /admin/content/reindex` endpoint, which previously had no
  UI control.

### Security
A hardening sweep across the read, agent, auth, and deployment surfaces, each change
landing with a failing-first test and gated on the full integration suite.

- **Read-path access control.** REST read endpoints that returned page content/metadata
  without an ACL check — `/api/diff` (full raw page text), `/api/history`, `/api/backlinks`,
  `/api/recent-changes`, `/api/pages`, `/api/search`, and `/api/pages/for-agent` — now enforce
  each page's view ACL (audited 403 for single-page reads; silent visibility-filtering for
  list/search results).
- **Agent-surface access control.** The `/knowledge-mcp` retrieval tools and Knowledge Graph
  tools (`query_nodes`, `search_knowledge`, `get_node`, `traverse`, `find_similar`), plus
  `GET /api/bundle`, now filter to guest-viewable content using the same publicity rule as the
  public RDF surface. `/wikantik-admin-mcp` keeps full (admin) access.
- **Password hashing → bcrypt.** New and changed passwords use bcrypt (cost 12); existing
  salted-SHA-256 / SSHA accounts migrate transparently to bcrypt on their next successful login
  — no reset, no password change, no schema migration.
- **Session-fixation defense.** A successful form login now rotates the `JSESSIONID`.
- **Browser security headers.** `Content-Security-Policy` and `X-Frame-Options: DENY` are now
  emitted on every response (the filters existed but were never registered in `web.xml`).
- **Tomcat hardening.** The bare-metal and container `server.xml` close the open-shutdown-port,
  runtime `autoDeploy`, WAR-context-injection, and error-page information-leak gaps; the dead
  `docker-files/` directory — which committed default `admin/admin` Tomcat Manager credentials —
  was removed. JSESSIONID `Secure` / `SameSite=Lax` / `HttpOnly` hardening is locked in by a new
  config regression guard.

## [2.1.3] - 2026-06-24

### Added
- **Pure `isPermitted()` authorization evaluator + enriched `access.denied` records.**
  `AuthorizationManager` gains an event-free `isPermitted(session, permission)` twin of
  `checkPermission` (both share one private `decide()`), and every *enforced* denial now records
  a `reason` (`no-session` / `policy-denied` / `acl-denied`), the caller's `authStatus`, and the
  `roles` held — merged into the existing audit `detail` JSON. No schema migration: the
  tamper-evident hash chain stays intact and pre-existing rows still verify.
- **Clickable audit-log rows open a record-detail modal.** Admin → Observability → Audit rows are
  keyboard-accessible and open a per-record modal that renders every stored field (target, actor,
  the request `detail` including the new reason/authStatus/roles, sourceIp, userAgent,
  correlationId, and the row/prev hash) — the table itself stays lean.

### Changed
- **Speculative permission checks no longer pollute the audit log.** Visibility/filtering checks —
  search and sitemap, Page-Graph and KG-snapshot, ontology guest view, `[{InsertPage}]`
  inclusion, and the REST capability-hint builders — route through a silent path
  (`isPermitted` / `PermissionFilter.canAccessQuietly` / `RestServletBase.hasPagePermission`);
  only genuine enforcement (a 403/redirect/blocked action) still emits an `ACCESS_DENIED` audit
  row. Previously a single page load fired five `hasPagePermission` checks that each wrote a
  denial row for an action nobody attempted.

### Performance
- **Read path: three allocation/CPU hot spots removed (read-mix p95 −64% in local profiling).**
  (1) `FrontmatterParser` reuses its hardened SnakeYAML parser per-thread (a `ThreadLocal`)
  instead of constructing a new one — compiling ~10 regex `Pattern`s — on every parse.
  (2) BM25 search reads each hit's page id from columnar **DocValues** instead of stored fields,
  removing an LZ4 stored-block decompression per hit (search p95 8.4 ms → 3.98 ms; the dominant
  search allocation → 0; correct via a stored-field fallback on pre-DocValues segments).
  (3) The context retriever reads page metadata through the existing `FrontmatterMetadataCache`
  instead of re-reading and re-parsing every candidate page's frontmatter per query
  (−75% parse allocation; retrieval p95 −23%). Details in `docs/ScalingCharacterization.md` §15.

### Operations
- **The DocValues search optimization needs a one-time index rebuild to take effect.** After
  deploying, run `POST /admin/content/rebuild-indexes` to populate the new page-id DocValues
  field on existing segments. Until then search results stay correct via the stored-field
  fallback — just without the per-hit decompression saving.

## [2.1.2] - 2026-06-21

### Security
- **Vulnerable transitive dependencies pinned to patched versions.** An OSV.dev scan of the
  resolved dependency tree flagged 8 vulnerable transitives; all are remediated compatibly via
  `dependencyManagement` pins (no direct-dependency major upgrade required): BouncyCastle
  1.83→1.84 (CVE-2026-5598/-0636/-5588), commons-beanutils 1.9.4→1.11.0 (CVE-2025-48734),
  Jackson 3 core/databind/dataformat-yaml 3.0.3→3.2.0 (CVE-2026-29062 +2), libthrift
  0.21.0→0.23.0 (CVE-2026-43869), junrar 7.5.8→7.6.0 (CVE-2026-41245), Guava 31.0.1→33.6.0-jre
  (CVE-2023-2976, CVE-2020-8908), and okio 3.2.0→3.17.0 (CVE-2023-3635). A post-pin re-scan
  reports zero known vulnerabilities.
- **Frontend build toolchain upgraded** (Vite 5.4→7.3.5, Vitest 1.6→4.1.9, @vitest/coverage-v8
  4.1.9, @vitejs/plugin-react 5.2.0), clearing 5 npm advisories (2 critical, 1 high, 2 moderate)
  in the dev/build toolchain — none of which ships in the production bundle.

### Changed
- **Routine compatible dependency and plugin upgrades:** anthropic-java 2.42.0, Micrometer 1.17.0,
  Tika 3.3.1, jaxen 2.0.6, Selenium 4.45.0 (test), SpotBugs 4.10.2, JaCoCo 0.8.15, and
  maven-site-plugin 3.22.0.

## [2.1.1] - 2026-06-21

### Added
- **First-class `all` (AllPermission) policy-grant type.** Admin → Security's "Grant AllPermission"
  control now round-trips end-to-end: the validator accepts `permissionType: all` (it was previously
  rejected, silently breaking the toggle). To keep the model unambiguous, AllPermission is expressed
  **only** via the `all` type, under strict rules — it must pin `target='*'` / `actions='*'`, and it
  cannot be granted to the built-in broad roles (`All`/`Anonymous`/`Asserted`/`Authenticated`),
  closing a one-typo "everyone is an admin" misconfiguration.
- **`access.denied` audit records now carry full forensic context.** Authorization denials record the
  *resource and attempted action* as the audit target (e.g. `edit → SecretPage`, or `all` for
  admin-surface denials), plus `sourceIp`, `userAgent`, `correlationId`, and a `detail` with the exact
  endpoint (URI/method) — sourced from the denied `Permission` and the request-thread MDC. The same
  request-context enrichment now applies to every audited security event, so `login.failed` also
  surfaces source IP and user-agent (brute-force visibility). Forward-only: no schema migration, and
  previously these rows showed a null target. Visible in Admin → Observability → Audit.

### Changed
- **Wildcard `*` actions are rejected on scoped (`page`/`wiki`/`group`) grants.** Such a grant
  silently resolved to AllPermission at runtime (a footgun); use the `all` type to grant AllPermission
  instead. Existing grants keep working at runtime (back-compat preserved). Migration `V043` converges
  the default Admin `page`/`wiki` wildcard rows onto a single canonical `all` row — conservatively, so
  a deliberately locked-down install is never re-granted.

## [2.1.0] - 2026-06-20

### Added
- **Corpus math-syntax fixer.** `MathSyntaxFixCli` (with `MathSyntaxFixer`) batch-repairs the page
  corpus: it escapes prose-currency `$` and reformats single-line `$$ x $$` into blank-line-isolated
  display blocks. It mirrors `MathStructureValidator` exactly — escaping the opening `$` of a
  prose-flagged inline pair only when it is followed by a digit, iterating to a fixpoint — so
  number-led math (`$2^{256}$`, `$90^\circ$`) is never broken.

### Changed
- **Documentation refreshed for the current architecture.** `WikantikArchitecture` was rewritten as
  a deep architecture reference (the module reactor, the three-graph model, the retrieval stack, the
  knowledge + ontology layer, and the agent MCP surface, with strengths, an honest critique, and a
  roadmap) and the front page was reframed around the human + AI-agent value proposition. The README,
  the marketing site, and the linked docs now describe production retrieval as BM25 + dense fused
  with RRF (fail-closed); the Knowledge-Graph-aware rerank is shelved and off by default, having
  measured no net ranking lift. MCP tool counts were corrected throughout (knowledge-mcp 20 tools,
  admin-mcp 26).

### Fixed
- **Frontmatter save-warnings no longer leak across pages.** `FrontmatterWarningSink` was a flat
  per-thread slot, so a nested or concurrent save of a different page could clobber the outer page's
  warnings (surfacing a foreign "summary is 188 chars" warning on `update_page`). The stash is now
  keyed by page name, so `update_page`, `write_pages`, and `PageResource` each drain exactly their own.

## [2.0.21] - 2026-06-20

### Removed
- **Legacy property-file API keys removed.** The `mcp.access.keys` and `tools.access.keys`
  comma-separated property keys are gone — not deprecated. DB-minted keys (via `/admin/apikeys`)
  are now the only Bearer-token key source. The CIDR allowlist (`*.access.allowedCidrs`) and
  `*.access.allowUnrestricted` flags are unchanged. **Operators must have at least one DB-minted
  key before upgrading** or the endpoint fails closed with HTTP 503.

### Added
- **Retrieval-aware content authoring.** `verify_pages` gains a `retrieval_readiness` check
  (summary specificity, heading quality, cluster, title — the frontmatter levers prepended into
  chunk embeddings) and a new `list_retrieval_queries` admin-MCP tool over the real query log
  (V041) for finding under-served queries. The `wiki-content` skill now documents the
  author → static-lint → live-bundle-check verification loop.
- **Self-service API keys.** Logged-in users can list, generate, rotate, and revoke their own
  API keys from the **API Keys** section of `/preferences`, backed by a new ownership-enforced
  `/api/self/apikeys` resource. Keys are bound to the caller's own principal (no privilege
  escalation), secrets are shown once, and storage stays hashed-only — "recovery" is by reissue.
- **Last-login column in admin → Users.** A new `users.last_login` column (V042) is stamped on
  every successful authentication (form login, SSO, remember-me re-auth) and shown next to
  *Created*; accounts that have not authenticated since the column shipped render as an em dash.

### Fixed
- **`update_page` (admin-MCP) is merge-safe.** Metadata now merges onto the page's existing
  frontmatter instead of silently wiping it, and `content` is optional — omit it for a
  metadata-only edit that leaves the body untouched.
- **Embeddings self-heal on startup.** Stale or dropped chunk embeddings (from a bulk edit or a
  crash mid-re-embed) are reconciled at boot, so retrieval converges without a manual rebuild.

## [2.0.20] - 2026-06-19

### Added

- **Retrieval query logging.** Every retrieval query across `/api/bundle`, `/api/search`,
  `assemble_bundle` (knowledge-mcp) and `search_wiki` (`/tools`) is captured to a new
  `retrieval_query_log` table — query text, inferred actor (`human` | `agent` | `unknown`),
  source surface, and result count — to ground the section-recall eval corpus in real traffic.
  Human vs agent is inferred from surface + auth (MCP/tools are agent by construction; `/api` is
  `human` when session-authed, `agent` when `Authorization`-header'd, else `unknown`). Writes are
  asynchronous and fail-open — a logging failure never slows or breaks retrieval — and capture
  query text only (never results), so restricted content never enters the log. Default ON via
  `wikantik.querylog.enabled` (migration `V041`).

### Removed

- **Lexical-injection retrieval stack + superseded eval spikes.** The shelved code-symbol
  lexical-injection path (`LexicalInjectionSource`, `InjectionConfig`, `SymbolDetector`, the
  `wikantik.bundle.inject.*` knobs) was removed after the retrieval-experiment review found the base
  hybrid already handles ~88% of identifier queries (revive from git history if real agent traffic
  shows code-symbol queries). Twelve measured-and-rejected one-shot eval spike scripts were also
  deleted; their verdicts are banked in `eval/bundle-corpus/baseline-notes.md`.

### Fixed

- **Two benign startup ERROR logs eliminated.** (1) A malformed wikilink with a whitespace-only
  target (e.g. illustrative `[ ]( )` syntax inside a code span, which the regex scanner still
  matched) produced a blank page reference and logged `Illegal page name: ''` during reference-graph
  init — `MarkdownLinkScanner.findLocalLinks` now drops blank link targets, and the `related:`
  frontmatter scan filters whitespace-only entries. (2) A non-absolute `mcp.instructions.file` is now
  ignored quietly (the override must be an absolute path) instead of logging an ERROR before the
  (correct) fallback to the bundled instructions; a genuinely-unreadable absolute path now logs WARN.

## [2.0.19] - 2026-06-16

### Added

- **Derived pages — document ingestion (RAG-as-a-Service Phase 2).** PDFs, office documents
  (docx/pptx/xlsx), and text/markdown files become first-class wiki pages: the source binary is
  retained as an attachment, the body is **extracted via Apache Tika** (XHTML→markdown), and the
  page carries `derived_from` provenance frontmatter — riding every existing rail (search,
  embeddings, Knowledge Graph, ontology, chunking, the context bundle). The pure extractor lives in
  a new **`wikantik-ingest`** module (isolates the heavy PDFBox/POI dependencies). Ingestion is
  idempotent (filename-named page, update-in-place, source-SHA dedup); the body is **machine-owned
  and regenerable** (ADR-0004) — human edits are at-own-risk, version history is the recovery path.
  Surfaces: **`POST /api/ingest`** (multipart upload, `createPages`-gated), a batch
  **`IngestDocumentsCli`** (HTTP client over `/api/ingest`), and **`/admin/derived/{reflow,status}`**
  — reflow re-extracts from the retained source, clobbering the body while preserving
  body-independent curation (tags, verification, KG). A frontend "ingest as derived page" action +
  an editor "machine-owned body" banner. New code in `com.wikantik.ingest.*` (module) and
  `com.wikantik.derived.*` (wikantik-main). Config: `wikantik.citations.enabled` unaffected; Tika 3.3.0.

- **Citation edges + self-healing grounding (RAG-as-a-Service Phase 3).** Claims grounded in
  other pages are written as inline `cite://` body markup —
  `[claim](cite://<canonical_id>/<Heading Path> "verbatim span")` — and parsed at save into a
  derived, re-derivable `citations` table (migration `V040`). Each citation is version-pinned
  and span-hashed; staleness is **graded** and **span-level**: `current` → the cited span is
  still present in the target section, `stale` → the span drifted (content changed / heading
  moved), `target_missing` → the target page is gone (rename-safe via `canonical_id` liveness).
  Version drift alone is ignored (churn is the steady state). A `WikiEventListener` reconciles a
  page's outbound citations and re-grades inbound citations on every save/rename/delete, and a
  full `reconcileAll()` rides the ontology-rebuild cadence as the completeness safety net.
- **Bidirectional stale-citation surfaces.** `GET /admin/drift/citations` (outbound + inbound +
  status counts), the read-only **`list_stale_citations`** tool on `/knowledge-mcp`, and a
  `stale_citations` field on the `/api/pages/for-agent/{id}` projection — so agents and humans
  work the same self-healing curation queue. Rendered `cite://` links resolve to the target
  page; staleness is never shown to anonymous readers. Config: `wikantik.citations.enabled`
  (default true; no-op without a datasource). New code in `com.wikantik.citation`.

### Security

- **Page authorship is now derived from the authenticated session, not caller input.** `POST /api/ingest`,
  `PUT /api/pages`, and `/admin/derived/reflow` record the author as the session principal; a caller-supplied
  `author` (query param or request body) is ignored. Closes an authorship-spoofing / audit-forgery gap.
- **Document-upload surface hardening (derived pages).** Upload filenames are sanitized into a safe page name
  via the same `MarkupParser.cleanLink` the attachment store uses — preventing path traversal and arbitrary-page
  overwrite (ingest now refuses to overwrite a non-derived page). Tika extraction is bounded by a write limit +
  timeout so a malicious upload cannot OOM or hang the server. A failed attachment store rolls back a
  newly-created page (no orphans). The batch CLI uses HTTP Basic auth (the only scheme `/api/*` accepts).

## [2.0.18] - 2026-06-14

### Added

- **RAG-as-a-Service context bundle.** `GET /api/bundle?q=…` (REST) and the
  `assemble_bundle` tool on `/knowledge-mcp` return an assembled **context bundle** —
  a ranked, de-duplicated, **version-pinned-cited** set of wiki sections for a query,
  for grounding an agent. It does **not** synthesize an answer. Each section carries a
  `CitationHandle` (canonical_id + page version + span SHA-256). Backed by the new
  `com.wikantik.knowledge.bundle` layer.
- **Bundle-quality evaluation harness** — a frozen, section-level gold corpus
  (`eval/bundle-corpus/`) plus a deterministic recall / precision@K / citation-faithfulness
  runner, wired as a pre-merge gate.
- **Contextual document embeddings.** Each chunk is embedded with its page context
  (`Page: {title} | Cluster: {cluster} | Section: {heading-path}` + summary, from
  frontmatter) prepended — the largest single retrieval-recall lever (global
  section-recall@12 ≈ 0.60 → 0.74). The query side keeps its instruction prefix.
- **Configurable chunking knobs** — `wikantik.chunker.fragment_floor_tokens` (default 24)
  and `wikantik.chunker.overlap_tokens` (default 40); bundle knobs
  `wikantik.bundle.{dense.enabled, dense.top_k, sections_per_page, reranker.enabled}`.

### Changed

- **Bundle retrieval is global dense-chunk by default** — the top-K chunks across the
  whole corpus, grouped to sections, instead of a page-gated shortlist. It realizes the
  retrieval ceiling that the page pre-select was capping (realized bundle recall@12
  0.50 → 0.71 across the release's retrieval work).
- **Knowledge-graph extraction defaults to `gemma4-graph:12b`** with `think:false` sent
  on every Ollama extraction/judge request (a reasoning trace breaks structured-JSON
  extraction and is 10–20× slower).
- **KG rerank stays off** (`graph.boost = 0.0`) pending a Phase-4 fair trial on relational
  questions — replacing a stale `boost=0` "TEMP DIAGNOSTIC" override with an explicit state.

### Fixed

- **Chunker heading fidelity.** The chunker's merge-forward logic let a short preamble
  carry the *first* section's `heading_path` onto later sections' content, so early /
  first-`##` sections were unfindable by their own heading **and their citations were
  mis-anchored**. Each chunk's `heading_path` now matches the section its content came
  from. (Requires a content rebuild to take effect on existing pages.)

## [2.0.17] - 2026-06-12

### Added

- **Breadcrumb is now a clickable navigation-history trail.** The reader
  breadcrumb shows the last 3 distinct pages visited in the tab (oldest → newest);
  prior pages link to `/wiki/{slug}` and the current page is the last entry. Backed
  by a per-tab `usePageTrail` hook (sessionStorage — survives refresh, fresh per
  tab, works for anonymous readers). The SEO `BreadcrumbList` JSON-LD emitted
  server-side stays hierarchical and is intentionally unaffected.
- **Knowledge MCP `sparql_query` gains an optional `format: "compact"`** that
  returns token-dense flat `{var: value}` rows for `SELECT` queries.
- **`list_tags` / `list_clusters` are paginated** (`limit` default 50, `offset`,
  with `count` / `returned` / `hasMore` in the response).

### Changed

- **MCP page-identifier parameters converge on `slug` / `slugs`** across the admin
  and knowledge tool surfaces. Legacy `pageName` / `pageNames` (and guessable
  `name` / `page`) are still accepted as aliases via shared `pageSlug` /
  `pageSlugs` accessors, but only `slug` / `slugs` are advertised in the schemas;
  a convergence-guard test keeps it that way.
- **Stricter math validation on save.** Single-line or text-glued `$$ … $$`
  display math (which the parser mis-renders) is now a blocking **ERROR**, and
  prose inside inline `$…$` (e.g. an unescaped currency `$`) raises an advisory
  **WARNING**, both false-positive-guarded.
- **`ping_search_engines` is annotated as not read-only** (`readOnlyHint=false`,
  `openWorldHint=true`).

### Fixed

- **Blocked-save errors on non-common frontmatter fields are now visible.** The
  editor auto-expands the "More fields" disclosure when a field inside it has a
  validation error, so a 422-blocked save always shows its reason (regression from
  the 2.0.16 density redesign, which hid those inline errors inside the collapsed
  section).
- **Further corpus formula-rendering repairs** — isolated single-line `$$` display
  math across additional pages and resolved the remaining currency-`$` / glued-`$$`
  defects surfaced by the production render audit.

## [2.0.16] - 2026-06-12

### Added

- **Math (LaTeX) validation on save.** A KaTeX-oracle-derived LaTeX syntax linter
  (`MathValidationPageFilter`) runs on every page save, flagging malformed or
  un-isolated display math as blocking **errors** or advisory **warnings**. The
  violations are surfaced inline in the editor (`MathValidationSummary`, with
  click-to-jump), returned as structured `ContentViolation`s from the REST save
  path (`PageResource`), and enforced on the admin MCP write tools
  (`write_pages` / `update_page`).

### Changed

- **Structured frontmatter editor is far denser.** Fields are split into an
  always-open **Common** block (title/type/status/summary/tags/cluster) and a
  collapsible **More fields** disclosure (whose summary shows a `(N set)` count of
  populated fields); the read-only derived fields (canonical_id/confidence/
  agent_hints) move to a compact muted meta strip; every field is an inline
  `[label][control]` row. The default footprint shrinks ~65% (≈700–900px → ≈475px).
- **Page-scoped Knowledge Graph tab densified.** Tighter rows, smaller embedded
  type-selects and provenance badges, relation rows aligned compact-left, and a
  compact empty-state so empty Entities/Relations sections no longer reserve ~128px
  of padding (all-empty tab ≈561px → ≈228px).
- **Database application role defaults to `wikantik`**, and deploy-time migrations
  run as the owning role.

### Fixed

- **Corpus-wide math rendering repair** — isolated inline-glued display-math
  delimiters across 102 pages, and CRLF is normalized before math validation.
- **`bin/redeploy.sh` migration step.** It hardcoded a nonexistent `migrate` DB
  role with no password and never sourced `.env`, so the migration step failed and
  aborted every local redeploy before Tomcat started. It now sources `.env` and
  runs migrations as the app role (`POSTGRES_USER`, default `wikantik`) with a
  `postgres` superuser fallback, mirroring `deploy-local.sh`.

## [2.0.15] - 2026-06-11

### Added

- **First-login forced password change.** A fresh install seeds exactly one
  account — `admin` / `admin123` — flagged so the first login *requires* choosing
  a new password before anything else works. The general-purpose
  `users.password_must_change` flag (migration V039) is also raised when an
  administrator sets or resets a user's password and when the password-reset email
  issues a temporary one; it is cleared when the user changes their own password
  (NIST-validated, so the seeded default cannot be re-chosen). A
  `MustChangePasswordFilter` gates `/api/*` and `/admin/*` with
  `403 PASSWORD_CHANGE_REQUIRED` for flagged sessions — exempting only the auth
  surface needed to fix the situation — and the SPA routes flagged users to a
  forced `/change-password` screen (at login and mid-session).
- **Getting Started guide** (`docs/GettingStartedGuide.md`) walking first-time
  deployers through both the Docker Compose and bare-metal Tomcat paths, with a
  first-build pitfalls table.
- **First-start banners** in `deploy-local.sh` and the container entrypoint that
  print the initial credentials and the forced-change notice on a fresh database.

### Changed

- **Single canonical admin seed across both install paths.** The container init
  SQL (`docker/db/001-init.sql`) is reduced to enabling `pgvector`; schema and the
  admin seed now come exclusively from the numbered migrations via `migrate.sh`.
  This removes the long-standing split where a fresh container seeded a *different*
  admin password (`admin`) than the migrations (`admin123`). `seed-users.sql` is
  now admin-only and insert-if-absent, so a changed password survives every
  redeploy; personal/dev accounts move to a gitignored `seed-users.local.sql`.
- **`install-fresh.sh` fails fast on missing secrets.** It no longer defaults
  `DB_APP_PASSWORD`, and requires either `DB_MIGRATE_PASSWORD` or an explicit
  `--no-migrate-role` opt-out — surfacing the schema-ownership decision up front
  instead of as a failing ALTER migration later. Docs (`CLAUDE.md`, README, Docker
  and PostgreSQL deployment guides) were aligned to the single `admin / admin123`
  forced-change credential story and a consistent `wikantik` local DB user.

### Security

- No Wikantik install runs with a known default credential past first login: the
  seeded admin must set a password before any gated API call succeeds, and
  `DELETE /api/auth/*` (account self-deletion) stays gated for flagged sessions so
  a hijacked first-login session cannot delete the account in lieu of changing the
  password.

### Fixed

- **Scheduled off-box backups never ran (day-1 bug).** BusyBox `crond` in the
  backup sidecar silently ignored the bind-mounted crontab because the
  git-checkout file is group-writable and not root-owned; every snapshot since the
  feature shipped was a manual trigger. The compose entrypoint now stages the
  crontab to `/etc/crontabs/root` as `root:root 0600` before starting `crond`, and
  the proven `/proc/1/environ` env-import in `backup.sh` (cron strips the compose
  environment) is now committed.

## [2.0.14] - 2026-06-10

### Added

- **Live validation in the structured frontmatter editor.** Debounced, race-safe,
  fail-open validation against `/api/frontmatter/validate` surfaces errors and
  warnings inline as you edit. Save is disabled while blocking (ERROR-severity)
  issues exist; advisory warnings never block. Runbook sub-field violations now
  render against the matching control, with a validation-summary strip
  (counts + jump-to-field). The editor CSS was rebased onto the app's design
  tokens with a denser two-column grid.
- **Synonym-aware entity-type classification.** Both extractors resolve common
  LLM type synonyms (`database`/`framework`/`library`/`tool`/`service`/… →
  `technology`, plus organization/person/place/event/… synonyms) via a shared
  `EntityTypeVocabulary.TYPE_ALIASES`, instead of collapsing them to `concept`
  (chunk extractor) or dropping them (page extractor) — the source of mis-typed
  technologies under the `wk:implements` SHACL shape.

### Fixed

- **Audit writer dropped every batch under a least-privilege DB role.**
  `JdbcAuditRepository.ensurePartition` ran `CREATE TABLE … PARTITION OF` on every
  append; that DDL fails with `permission denied for schema public` for an app role
  with `USAGE` but not `CREATE` on schema `public` (the correct posture, and the
  PostgreSQL 15+ default), even when the partition already exists. It now checks
  existence first via a privilege-free `to_regclass` lookup.
- **Runbook frontmatter validator rejected legitimate `related_tools` entries.**
  `/admin/*` REST surfaces and kebab-case CLI tool names (`kg-policy`, `kg-extract`)
  are now accepted; a runbook validation failure returns a structured HTTP 422
  (field-addressable violations) instead of an opaque error, for all clients.

## [2.0.13] - 2026-06-08

### Fixed

- **MCP `update_page` returned a stale, unusable content hash.** The
  `newContentHash` was computed from a tool-side *reconstruction* of the submitted
  text, but the save-time `StructuralSpinePageFilter` rewrites the persisted bytes
  afterwards (canonical_id injection, frontmatter/date/line-ending normalization).
  The returned hash therefore drifted from what `read_page` reports, so an agent
  that chained a second edit using it hit a false `hash mismatch`. `update_page`
  now hashes the **actual persisted text** (re-read via `getPureText` — the same
  source `read_page` and the optimistic-lock check use), so the returned hash is
  authoritative and directly chainable. Tool docs corrected: content hashes are
  bare lowercase hex (no `sha256:` prefix) and come from `read_page`.

### Changed

- **Audit event listener** refactored to table-driven dispatch (declarative lookup
  maps replace the security/page-event `switch` blocks); behavior unchanged. Adds
  unit coverage for the audit mappings and for ten previously untested
  `wikantik-api` value/exception classes.
- **IndexNow verification key** rotated (ownership re-verification); the new key is
  served at the web root.

## [2.0.12] - 2026-06-07

A focused SEO / crawlability / rendering release. The headline fix: Google was
classifying every `/wiki/` page as a **Soft 404**, so none of them ranked.

### Added

- **SEO: social/sharing images.** Every page emits `og:image` + `twitter:image`
  (`twitter:card=summary_large_image`) — a per-page frontmatter `image:` when set, else a
  bundled 1200×630 default (`og-default.png`) — so links unfurl with a card on
  Slack/X/LinkedIn and qualify for Google Discover.
- **SEO: sitelinks search box.** The homepage emits `WebSite` + `SearchAction` JSON-LD so
  Google can show a search box for branded queries.
- **SEO: fuller SERP snippets.** `<meta name="robots" content="max-image-preview:large,
  max-snippet:-1, max-video-preview:-1">` on every page (does not affect indexability).
- **IndexNow.** `ping_search_engines` can now notify Bing/Yandex: `WIKANTIK_INDEXNOW_API_KEY`
  is wired through the container entrypoint to `wikantik.indexnow.apiKey`, with the key
  served as a static verification file at the web root.
- **SSR data island.** `SpaRoutingFilter` injects `window.__WIKANTIK_PAGE__` (the page's
  rendered HTML + metadata) so the React reader paints content immediately instead of
  refetching `/api/pages` — and crawlers' JS renderers never see an empty "Loading…" DOM.
- **Footer build version.** The site footer now shows the running build version.

### Fixed

- **Soft 404 across the wiki.** The reader refetched content from
  `/api/pages/{name}?render=true`, but `robots.txt` blocked all of `/api/`, so Google's
  renderer fetched nothing and saw an empty page. `robots.txt` now `Allow: /api/pages/`
  (ordered before the broad `Disallow: /api/`); the JSON stays `X-Robots-Tag: noindex`.
- **HTTP 404 for missing pages.** `/wiki/{nonexistent}` now returns HTTP 404 (with the SPA
  shell body so React still renders its NotFound view) instead of 200, so search engines
  drop dead URLs instead of soft-404'ing them.
- **baseURL for request-less tools.** `ping_search_engines` and `preview_structured_data`
  now read the configured `wikantik.baseURL` instead of the empty ROOT-context servlet
  context path, so they build absolute sitemap / IndexNow / structured-data URLs.

### Changed

- **Duplicate-content guards.** `/wiki/{slug}?format=md|json` responses are now
  `X-Robots-Tag: noindex` + `Link: rel="canonical"` to the HTML page.
- **robots.txt** blocks thin / auth-only routes: `/page-graph`, `/knowledge-graph`,
  `/login`, `/me/mentions`.
- **Crawlable no-JS body.** `SpaRoutingFilter` injects the full rendered HTML into `#root`
  (rendered once, reused by the data island) so non-JS crawlers get real content rather
  than a raw-text fallback.
- **Reduced layout shift (CLS).** The Similar-Pages and Backlinks panels render below the
  article instead of above it, so their async load no longer pushes the LCP element down.
- **Richer publisher metadata.** Article / CollectionPage JSON-LD `Organization` publisher
  now includes `url` + `logo`.

## [2.0.11] - 2026-06-06

### Added

- **AdSense `ads.txt`.** Added the Google authorized-sellers record
  (`google.com, pub-5083997587716933, DIRECT, f08c47fec0942fa0`) at the root of both
  served domains so AdSense can verify ad ownership: `wikantik-war/src/main/webapp/ads.txt`
  (served verbatim at `https://wiki.wikantik.com/ads.txt` — `SpaRoutingFilter` passes any
  `.`-bearing, non-`.html` path through to the default servlet, so it isn't swallowed by
  SPA routing) and `marketing/ads.txt` (served at `https://www.wikantik.com/ads.txt`; the
  apex `wikantik.com/ads.txt` reaches it via the existing CF apex→www redirect). A
  build-time guard (`AdsTxtTest`) pins the exact publisher line and fails closed on HTML
  contamination.

- **test:** opt-in parallel IT execution. `bin/run-tests.sh --it --parallel N` (or the
  `IT_PARALLELISM` env var) runs all four IT modules in a single `-T N` reactor; each
  module now reserves its own free TCP ports (Postgres, Cargo servlet + RMI + AJP,
  OIDC/SAML mock servers) via build-helper and uses a per-module-unique pgvector container
  name, so they no longer collide on the shared `55432`/`18080`/`8205`/`8009` ports.
  Module configs (`jdbc.url`, OIDC `discoveryUri`, `wikantik.baseURL`) were parameterised
  on the reserved ports. Default behaviour is unchanged (sequential, one module at a
  time); `--parallel 4` cuts the IT phase from ~3.5 min to ~1.5 min.

- **test:** parallelize an audited cluster of read-only browser ITs (JUnit-5 `@Execution(CONCURRENT)`) to trim custom-jdbc wall-clock.

- **Audit log retention purge.** `bin/db/audit-retention.sh` (scheduled monthly via a
  systemd timer, `bin/db/audit-retention-install-timer.sh`) pre-creates upcoming
  `audit_log` partitions and **archives-then-drops** partitions older than a
  configurable window (default **7 years**): each over-age partition is `pg_dump`ed to
  the off-box-backed archive directory and verified before it is dropped. Runs as the
  privileged `migrate` role (the app role stays INSERT/SELECT-only); the hash chain
  re-anchors on the oldest surviving row with no application-code change. A `< 1`-month
  guardrail and `--dry-run`/`--status` flags guard against accidental mass-drops.
- **SCIM 2.0 group provisioning** (`/scim/v2/Groups`). An IdP can sync group
  membership (which drives Wikantik ACLs / policy grants) via SCIM: create / read /
  list+filter (by `displayName`) / `PUT` / `PATCH` (member add, remove via
  `members[value eq "<uid>"]`, replace) / hard `DELETE`. Member changes flow through
  the audited `GroupManager` path. **Hard invariant: SCIM Groups never grant the
  Wikantik `Admin` role** — groups and the role table are separate stores, enforced by
  an integration-test assertion. `externalId` is keyed on `displayName` (not persisted).
- **SCIM 2.0 user provisioning** (`/scim/v2/Users` + discovery endpoints). An IdP
  (Okta/Entra) can automate onboarding and offboarding via bearer-authed SCIM. All
  deactivate/reactivate flows go through one unified, audited `UserLifecycleService`
  (shared by the admin UI and SCIM): `active:false` and `DELETE` both soft-decommission
  via the existing indefinite-lock mechanism (the user row is retained so audit and
  page-ownership references stay intact), `active:true` reactivates. SCIM-created users
  reconcile with SSO via the `sso.subject` marker (fail-closed on a non-SSO name
  collision). New `wikantik-scim` module. See
  [ScimProvisioningDesign](docs/wikantik-pages/ScimProvisioningDesign.md).

### Changed

- **Unified modal dialog styling.** The rename and delete dialogs now match the New
  Article / Login dialog family: centered display-font heading, muted field labels,
  bordered inputs, and a right-aligned action row. Extracted shared `.form-input` and
  `.field-label` classes and promoted `.modal-actions` into `globals.css` so reader-side
  dialogs pick them up regardless of route; `Modal` now honours a `style` prop, and the
  `search-dialog` double-padding was removed. The Graph/Edge explorer filter inputs gain
  real styling (the `.form-input` class was previously undefined).

### Fixed

- **Integration-test gate restored.** The post-2.0.10 dynamic-ports refactor left
  `wikantik-selenide-tests` without the `build-helper` re-declaration (so its Cargo
  servlet port resolved to empty → "Invalid port number"), and the SCIM sample fixtures
  were committed under `wikantik-it-test-rest` rather than the shared selenide
  test-resources directory every IT module reads from (so `ScimVendorPayloadIT` failed
  with "missing fixture"). Both fixed; the full IT reactor is green again.

- **Audit hash chain now verifies for events with a `detail` payload.** `detail` was
  stored as JSONB, which PostgreSQL reformats on read, so the verify-time rehash no
  longer matched the insert-time hash — any audited event carrying `detail` (e.g.
  `page.rename`, SCIM `user.deactivate`) broke `verifyChain`. `detail` is now stored as
  TEXT (exact round-trip; migration V037). Also fixed `page.rename` events never being
  audited (the listener was not registered against the `PageRenamer`).

- **Tamper-evident audit log.** A compliance-first, append-only audit trail
  capturing authentication/authorization (login, logout, session expiry, access
  denied), content changes (page save/delete/rename), admin/security-config
  actions (policy-grant changes, user enable/disable, API-key issuance), and
  opt-in sensitive page reads (frontmatter `audit_reads: true` or a configured
  cluster set, default off). Records are written by a single async writer under a
  PostgreSQL advisory lock and chained with SHA-256 (each row hashes the previous
  row's hash), so any edit or deletion of history is detectable. The `audit_log`
  table is month-partitioned and `INSERT`/`SELECT`-only to the app role
  (`UPDATE`/`DELETE` revoked). New admin surface: `GET /admin/audit` (filterable),
  `GET /admin/audit/verify` (chain integrity), `GET /admin/audit/export?format=csv`,
  and an **Audit** tab in the admin panel. Dropped-entry count is exposed as the
  `wikantik_audit_dropped_total` gauge. See
  [AuditLogDesign](docs/wikantik-pages/AuditLogDesign.md).

## [2.0.10] - 2026-06-02

### Changed

- **Side-by-side editor overhaul.** The source and preview panes now share one
  fixed-height region and each scroll internally (the preview no longer clipped
  early while the source grew). Scrolling/typing in either pane keeps the other
  aligned (bidirectional, frontmatter-zone-aware), and clicking a block in the
  preview jumps + centers the editor caret on that block's source line. The
  stripped frontmatter is shown as a compact collapsible card atop the preview.

### Fixed

- **Theme toggle now updates the editor pane immediately.** `useDarkMode` held
  per-instance state, so toggling in the sidebar left the editor's CodeMirror on
  its old theme until a refresh; all consumers now share one store.

### Dependencies

- npm: react-markdown 9→10, react-router-dom 6→7, plus minor/patch bumps
  (cytoscape, happy-dom, katex). React 19 and the vite 8 / vitest 4 toolchain
  deferred (real migrations).
- Maven GA minor/patch: junit 6.1.0, selenide 7.16.2, pac4j 6.5.3,
  anthropic-java 2.35.0, jaxen 2.0.5, jaxb-runtime 4.0.9, plus surefire,
  maven-dependency, and sonar plugins.

## [2.0.9] - 2026-06-02

### Changed

- **Sidebar cluster navigation** is consolidated under a single collapsible
  **"Browse Clusters"** section (collapsed by default) rather than a long stack
  of per-cluster sections; the active page's cluster still auto-expands inside.
  Its header matches the other section titles, top-level nav titles now use full
  text colour, and the expanded cluster tree has tighter spacing.

### Security

- **HTTP response-splitting guard** on the SPA `Location` redirects in
  `SpaRoutingFilter` — request-derived path/query fragments are rejected if they
  contain CR/LF before being written to the redirect header.

### Fixed

- SpotBugs `WMI_WRONG_MAP_ITERATOR` in `WatchDog`, `AbstractFileProvider`, and
  `DefaultKnowledgeGraphService` (iterate `entrySet()` instead of `keySet()` + `get()`).

### Internal

- Cut `PageForAgentResource.toJson` from an NPath complexity of ~110k to
  straight-line by extracting per-section JSON builders (wire format unchanged).
- Removed duplication flagged by CPD: shared `KgProposalRepository` filter clause,
  an `AbstractSpamStrategy` base for the spam helpers, a shared `ProposalVerdictParser`
  for the Claude/Ollama judges, and `denseRanking` lifted into `ExperimentHarness`.

## [2.0.8] - 2026-06-01

### Added

- **Backlinks panel.** The reader page view now shows a "Referenced by" panel
  listing the pages that link to the current page (backed by `/api/backlinks`).
- **Collapsible cluster tree** in the reader sidebar — clusters are now
  expandable/collapsible sections (state persisted), with the active page's
  cluster auto-expanded and an "Uncategorized" bucket for clusterless pages.
- **Search faceting.** The search results page gained a filter rail
  (topic / author / tag / modified-date) that narrows results client-side.
- **Editor insert helpers.** Table and fenced-code-block toolbar buttons, plus
  `[[`-triggered autocomplete that inserts internal `[Name](Name)` wiki links
  from the page list.

### Fixed

- **Sidebar cluster grouping.** `/api/pages` returned a cluster for only the
  first 100 pages (the structural-index query silently capped at 100), so the
  sidebar dumped most pages into "Uncategorized". It now reads the full sitemap
  projection — cluster coverage went from 100 to 1161 of 1204 pages.

## [2.0.7] - 2026-05-31

## [2.0.6] - 2026-05-30

## [2.0.5] - 2026-05-25

### Fixed

- **Search-engine indexing.** `robots.txt` advertised the sitemap on the wrong
  host (`wiki.jakefear.com`), so cross-domain rules made Google ignore it;
  it now points at `https://wiki.wikantik.com/sitemap.xml`. Every wiki page
  served the generic `<title>Wikantik</title>` — pages now emit a unique
  `<title>` from their frontmatter `title:` (falling back to the page name),
  and that readable title also flows into `og:title`/`twitter:title` instead of
  the raw page slug. Operator guide: [docs/SeoAndCrawling.md](docs/admin/SeoAndCrawling.md).

## [2.0.4] - 2026-05-25

### Added

- Site footer on reader pages (including the home page) linking to the privacy
  policy and terms of service, satisfying OAuth-provider home-page requirements
  for SSO app verification.

## [2.0.3] - 2026-05-24

### Added

- **Single Sign-On (OIDC + SAML 2.0 via pac4j).** Google OIDC is live in
  production. Configurable through `wikantik.sso.*` (and `WIKANTIK_SSO_*` env
  vars in containers); full operator reference in
  [docs/SingleSignOn.md](docs/admin/SingleSignOn.md). Includes a `/login` SPA route
  that surfaces SSO `?error=` codes, and public privacy/terms pages for
  provider onboarding.
- **Self-service account deletion** — `DELETE /api/auth/profile` with a
  preferences-page UI, a lockout-safe last-admin guard, and cascade cleanup of
  the user's group memberships and API keys.
- **Admin UI refresh** — grouped context-swap sidebar, a sectioned Overview
  dashboard landing page, and hybrid table density.
- **Off-box backup & recovery** — pull-model NAS backups, per-tier Prometheus
  textfile metrics, restore-drill verification, and `bin/dr-restore.sh` for
  one-command disaster recovery to a fresh host.

### Security

- SSO identity binding keys on the immutable `wikantik.sso.identityClaim`
  (default `sub`); auto-provisioned profiles carry an `sso.subject` marker and
  a name collision with a non-SSO local account **fails closed**. Successful
  SSO login rotates the HTTP session (fixation defense); IdP claims are
  sanitised (multi-valued normalised to first scalar, blank/control-character
  login names rejected).
- Anonymous and stateless API-key requests no longer create `HttpSession`s
  (fixes a session-leak regression).

## [2.0.2] - 2026-05-22

### Added

- **Lucene HNSW dense-retrieval backend** (`wikantik.search.dense.backend=lucene-hnsw`),
  now the production default — an in-process approximate-nearest-neighbour index
  (RAM `ByteBuffersDirectory`, rebuilt on boot from `content_chunk_embeddings`)
  that replaces the brute-force vector scan. Tunable via
  `wikantik.search.dense.lucene.{m,ef_construction,ef_search}`; rollback is a
  one-line flip to `inmemory`. Recall held within 0.02 nDCG@5 of brute force.

### Performance

- Dense retrieval no longer scans every chunk per query (had been ~60% of search
  CPU); the HNSW index visits a few hundred candidates, with chunk metadata read
  via Lucene DocValues (no per-hit stored-field decompression).
- Eliminated DB connection-pool exhaustion under load by caching the per-request
  lookups that drained it — API-key verification, user lookup by login name, and
  Knowledge Graph mention joins (short-TTL Caffeine; auth caches evict on
  revoke/mutation). At a 1200-VU search-heavy load this moved the server from
  congestion collapse (233 RPS, p95 11 s) to healthy (825 RPS, p95 361 ms).
- Removed per-request shared-lock contention on the request hot path: `Collator`
  (principal sort in every authz check), `TimeZone` (JSON date serialization),
  and `SecureRandom` (request-correlation IDs) are no longer re-acquired per
  request.
- Cut three search read-path costs: Lucene stored-field over-read when the
  highlighter is off, the wiki-syntax heuristic on every page GET, and a
  per-query regex recompile in Knowledge Graph entity resolution.

### Changed

- Backpressure admission cap (`WIKANTIK_MAX_INFLIGHT_REQUESTS`) default lowered
  700 → **390**: it must sit below Tomcat `maxThreads` (400) to take effect — the
  filter holds permits on worker threads, so the old default could never fire.
- DBCP `maxWaitMillis` 10 s → 5 s — fail faster now that the connection pool is
  no longer the bottleneck.

## [2.0.1] - 2026-05-17

## [2.0.0] - 2026-05-16

### Added — Admin UI

- `AdminTable` + selection-bar primitives with server-driven pagination,
  server-driven filtering, and a uniform bulk-action surface across all
  admin views.
- Bulk-action verticals: API Keys (revoke), Users (lock / unlock / delete),
  Knowledge Graph Proposals (approve / reject).
- Knowledge Graph Proposals admin: typed `Details` renderer (no more raw
  JSON), clickable `Machine` reasoning column with timestamps, machine-rejected
  filter, "Reject (no reason)" one-click speed action.
- Knowledge Graph Viewer reader route at `/knowledge-graph` (mirrors the
  Page Graph viewer): tier filter, node-type colours, provenance/status
  badges, large-graph warning.
- Knowledge Graph inclusion policy (cluster-primary), with admin dashboard
  at `/admin/kg-policy/*`, `bin/kg-policy.sh` CLI, and `kg_include` page
  frontmatter override.
- Verification metadata in frontmatter (`verified_at`, `verified_by`,
  `confidence`, `audience`) plus operator triage at `/admin/verification`.
- Runbook page type (`type: runbook`) with a six-key schema, save-time
  validation, and graceful read-time degradation.

### Added — Agent-facing surface

- 25 write/analytics MCP tools on `/wikantik-admin-mcp`.
- 16 read-only retrieval / Knowledge Graph traversal / structural-spine /
  agent-projection MCP tools on `/knowledge-mcp`.
- 2 OpenAPI 3.1 tools on `/tools/*` for OpenWebUI-compatible non-MCP clients.
- Worked input/output examples on every MCP / OpenAPI tool schema for
  reliable first-call success.
- `GET /api/pages/for-agent/{canonical_id}` token-budgeted page projection
  (summary, key facts, headings, recent changes, MCP tool hints, verification
  state) backed by a 1h / 5K-entry cache.
- Retrieval-quality CI (`DefaultRetrievalQualityRunner`): nightly nDCG@5/@10,
  Recall@20, MRR across BM25 / HYBRID / HYBRID_GRAPH, persisted to
  `retrieval_runs`, exposed at `/admin/retrieval-quality` and as Prometheus
  gauges.

### Added — Retrieval / search

- Hybrid retrieval pipeline: BM25 + dense (pgvector) + Knowledge Graph-aware
  rerank, with fail-closed BM25 fallback.
- Per-page entity-extraction pipeline (`bin/kg-extract.sh`) feeding the
  Knowledge Graph proposal queue with deduplicated, evidence-grounded
  extractions.
- LLM judge for proposal verdicts with per-proposal-type prompt branching
  (edge vs. node) and a pre-flight validator that synthesises explicit
  abstain reasons for malformed proposals.

### Added — Page Graph subsystem

- Structural-spine save-time enforcement: pages saved without `canonical_id`
  get one auto-assigned (toggle: `wikantik.structural_spine.enforcement.enabled`).
- Generated `Main.md` from `Main.pins.yaml` (hand-edits now revert on
  regeneration).
- `/api/structure/*` REST surface and matching MCP tools.
- Operator triage at `/admin/page-graph/conflicts`.

### Added — Deployment

- Tomcat 11.0.22 with hands-off `bin/deploy-local.sh` upgrade flow
  (snapshot, restore, template materialisation).
- Container-first deploy path: `Dockerfile`, `docker/entrypoint.sh`,
  `docker-compose.{yml,dev,prod,test}.yml` with `pgvector/pgvector:pg17`,
  automatic migration runner, env-injected DB password,
  `<CookieProcessor sameSiteCookies="strict"/>`, single canonical Tomcat-conf
  source-of-truth, stdout dual-write logging.
- `bin/db/migrate.sh` idempotent migration runner with `schema_migrations`
  ledger; runs automatically on every container start and every
  `deploy-local.sh` invocation.
- `bin/redeploy.sh` fast iteration helper: shutdown → rotate `catalina.out` →
  swap WAR → startup, no template / migration / secrets work.

### Added — Security

- AdminAuthFilter passes SPA navigation through to the React shell so the
  SPA's own login flow handles unauthenticated state.
- SPA `wikantik:auth-required` event: 401/403 mid-session triggers an
  auth-state refresh so stale-session clicks fail visibly.
- Database-backed policy grants (`policy_grants` table) and database-backed
  groups, both manageable from `/admin/security`.
- `<CookieProcessor sameSiteCookies="strict"/>` on both bare-metal and
  container deploys.
- NIST 800-63B password validation with common-password blocklist.
- `ObjectInputFilter` whitelists on every `ObjectInputStream` usage.

### Changed

- Frontend bundle structure: admin pages, editors, blog, and graph
  viewers are now lazy-loaded; only the reader hot path stays in the main
  chunk.
- `WikiEngine` initialisation refactored across 11 phases — typed subsystem
  accessors, factory-driven wiring, registry deletion. `getManager(Class)`
  removed from the public `Engine` interface; callers use typed subsystem
  reads.
- Search: `LuceneSearchProvider` decomposed (1251 → 724 LOC) into a facade
  plus three helpers; Lucene helpers wired into the Search subsystem.
- Typed `relations:` frontmatter removed (2026-05-02). Use `get_outbound_links`
  / `get_backlinks` on `/wikantik-admin-mcp` for Page Graph traversal instead.

### Fixed

- 66 pages with malformed YAML frontmatter (60 orphaned `relations:` children
  from the typed-relations removal, 6 unquoted-colon titles) — frontmatter now
  parses for the entire corpus.
- Knowledge Graph judge was sending edge-shaped prompts for new-node
  proposals, causing 99.93% of new-node proposals to abstain. Fix: branch the
  system prompt by proposal type and add a pre-flight validator for required
  fields.
- `/admin/knowledge-graph/proposals` machine-rejected filter actually loads
  rejected proposals.
- `JSESSIONID` no longer hard-codes `Secure` (broke local HTTP development);
  the cookie's secure flag is set by the container's session config.
- 15 integration tests in `wikantik-it-test-rest` were silently skipped
  due to an explicit failsafe whitelist; now discovered via `**/*IT.java`.
- Pagination on `/admin/knowledge-graph/proposals` is now stable across pages
  (id-DESC tiebreak; `count_proposals_filtered` mirrors the list filter).

### Operations

- Backup sidecar tested end-to-end: `pg_dump` + `pages.tar.gz` with SHA-256
  checksums, tiered retention, full restore round-trip verified
  (1079 pages + 25 migrations preserved across a wipe + restore).
- `docs/DockerDeployment.md` covers external services (Postgres, Ollama,
  SMTP), bare-metal ↔ container coexistence on alternate ports, and the
  one-time bare-metal-to-container migration procedure.
