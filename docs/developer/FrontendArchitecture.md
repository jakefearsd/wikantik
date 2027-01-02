# Wikantik React SPA

The `wikantik-frontend` module implements Wikantik's user interface as a React
19 single-page application. It is built with Vite as part of the standard
Maven build, bundled into the WAR, and served at the web root — there is no
separate hosting, no CORS configuration, and no legacy JSP templates alongside
it.

## Status

Fully implemented. The SPA covers reading, inline editing, search, change
history, similar-pages discovery, attachment management, comments/mentions,
dark mode, the admin panel (users, content, security, embeddings, API
keys, retrieval quality, page ownership, audit, connectors, content
intelligence), and the Page Graph viewer.

## Architecture

| Concern | Choice |
|---------|--------|
| Framework | React 19 (`react`, `react-dom`) |
| Routing | React Router v7 (`react-router-dom ^7.18`) |
| Build | Vite 8 (Rolldown) (`@vitejs/plugin-react ^6`) |
| Editor | CodeMirror 6 (`@uiw/react-codemirror` + `@codemirror/lang-markdown`) |
| Article rendering | Server-rendered HTML (`contentHtml`) decorated client-side; `react-markdown` + `remark-gfm`, `remark-math`, `rehype-katex` for the editor preview (see [Rendering Pipeline](#markdown-rendering-pipeline)) |
| Math and code highlighting | `katex` and `lowlight` (highlight.js "common" grammars), each code-split and loaded only for pages that need it |
| Graph visualisation | `cytoscape` via `react-cytoscapejs`, laid out by `d3-force` in short slices (`graph-layout.js`) |
| Testing | Vitest + Testing Library + `happy-dom` |
| Styling | Hand-written CSS with a token-based design system (no framework) |
| State | React state + hooks; no external store library |

The build runs automatically during `mvn package`: `wikantik-war/pom.xml`
uses `exec-maven-plugin` to run `npm ci --no-audit --no-fund --ignore-scripts`
and then `npm run build` in `wikantik-frontend` (Node and npm must already be
installed), and the resulting `dist/` is copied into the WAR.

## Routing

The SPA uses client-side routing for all interactive views. Deep links are
handled by `SpaRoutingFilter` (`com.wikantik.rest.SpaRoutingFilter` in `wikantik-rest`), which forwards recognised
SPA paths to `/index.html` so React Router can take over. The site root `/` (and `/index.html`) serves the
front page in place, and `/wiki` and `/wiki/` redirect 301 to `/`; `/graph` redirects 301 to `/page-graph`.

The route lists live in `SpaRoutes` (`SPA_PREFIXES`, `SPA_EXACT`) and are dual-registered: each route must
also be a pattern of the filter's registration in `WikiFilters` (and in `container-surface.json`), or the container never sends it there. They are:

- **Prefix routes** (anything under): `/wiki/`, `/edit/`, `/diff/`, `/admin/`
- **Exact routes**: `/admin`, `/admin/insights` (redundant with the `/admin/`
  prefix, listed explicitly in `SPA_EXACT` anyway), `/search`, `/page-graph`,
  `/preferences`, `/reset-password`, `/login`,
  `/me/mentions`, `/change-password`

The full route table from `main.jsx`:

| Route | Component | Notes |
|-------|-----------|-------|
| `/` | `PageView` | The front page (the server serves it in place, so there is no redirect) |
| `/wiki/:name` | `PageView` | Article reader (eager-loaded) |
| `/wiki` | `<Navigate to="/" replace />` | Client-side fallback; the server already redirects 301 |
| `/edit/:name` | `PageEditor` | Wiki page editor |
| `/diff/:name` | `DiffViewer` | Side-by-side version diff |
| `/search` | `SearchResultsPage` | Full-text + faceted search |
| `/page-graph` | `PageGraphView` | Page Graph (wikilink edges) viewer |
| `/preferences` | `UserPreferencesPage` | Personal settings |
| `/me/mentions` | `MentionsPage` | @-mention inbox |
| `/reset-password` | `ResetPasswordPage` | Password reset flow |
| `/login` | `LoginPage` | Login (dual-registered in `WikiFilters` + `SPA_EXACT`) |
| `/change-password` | `ChangePasswordPage` | Forced password change flow |
| `/admin` (index) | `OverviewDashboard` | Admin overview |
| `/admin/users` | `AdminUsersPage` | User management |
| `/admin/content` | `AdminContentPage` | Content & index tools |
| `/admin/security` | `AdminSecurityPage` | Groups + policy grants |
| `/admin/embeddings` | `AdminEmbeddingsPage` | Content embeddings + Embedding activity |
| `/admin/apikeys` | `AdminApiKeysPage` | API key management |
| `/admin/retrieval-quality` | `AdminRetrievalQualityPage` | Retrieval experiment harness |
| `/admin/drift` | `AdminDriftPage` | Vocabulary drift burn-down dashboard |
| `/admin/insights` | `InsightsPanel` | Search-visibility / content-intelligence panel |
| `/admin/page-ownership` | `AdminPageOwnershipPage` | Page-owner assignment |
| `/admin/audit` | `AdminAuditPage` | Tamper-evident audit log; rows are clickable and open a record-detail modal |
| `/admin/connectors` | `AdminConnectorsPage` | Connector list + detail (settings/authorization/runs/pages tabs) |
| `/admin/connectors/new` | `AddConnectorWizard` | Guided add-connector wizard |
| `/admin/connectors/:id` | `ConnectorDetailPage` | Single connector detail |

All `/admin/*` routes are nested under `AdminLayout` (lazy-loaded), which sends anyone
without the Admin role back to the wiki. The data behind them is protected
server-side: `AdminAuthFilter` requires `AllPermission` for every `/admin/*` API
call (a browser navigation that asks for HTML gets the SPA shell, which carries no
admin data).

The graph viewer route gets a full-bleed `app-content-full` layout; editor and
admin routes use `app-content-wide`; wiki article routes use the narrow reading
column.

The REST API lives under `/api/` and admin endpoints under `/admin/`. Two MCP
servers (`/wikantik-admin-mcp` and `/knowledge-mcp`) plus the OpenAPI tool
server at `/tools/*` are serviced by separate backend modules and are not part
of the SPA. Servlet counts are in [Architecture.md](Architecture.md); MCP tool
counts are owned by the admin MCP documentation.

## Project Layout

```
wikantik-frontend/
├── package.json
├── vite.config.js
├── index.html
├── public/
└── src/
    ├── main.jsx                 Entry point + route table
    ├── App.jsx                  Layout shell (Outlet + sidebar context-swap)
    ├── api/
    │   └── client.js            Fetch wrapper for /api/*; dispatches wikantik:version-mismatch
    ├── components/
    │   ├── PageView.jsx         Article rendering (server HTML + client DOM passes)
    │   ├── PageEditor.jsx       Inline editor (CodeMirror 6): page load, save/publish/conflict, preview, layout; the rest is in hooks
    │   ├── editor/              The editor's own panels, forms and dialogs (rail, status bar, link card, conflict dialog, …)
    │   ├── Sidebar.jsx          Cluster-grouped navigation (reader)
    │   ├── QuickOverlay.jsx     Quick switcher (Mod-K / Mod-O) and command palette (Mod-P)
    │   ├── MetadataPanel.jsx    Frontmatter chips
    │   ├── ChangeNotesPanel.jsx History + diffs
    │   ├── SimilarPagesPanel.jsx
    │   ├── AttachmentPanel.jsx
    │   ├── BacklinksPanel.jsx   "Referenced by" backlinks (GET /api/backlinks/{name})
    │   ├── CommentsDrawer.jsx   Threaded comments + @-mention composer
    │   ├── DiffViewer.jsx
    │   ├── MentionsPage.jsx     @-mention inbox (/me/mentions)
    │   ├── PersonalZone.jsx     Personal zone widget
    │   ├── LoginPage.jsx / LoginForm.jsx / SsoLoginButton.jsx
    │   ├── UserPreferencesPage.jsx / ResetPasswordPage.jsx
    │   ├── TableOfContents.jsx / Breadcrumbs.jsx
    │   ├── admin/               Admin panel pages + forms (see below)
    │   ├── pagegraph/           Page Graph viewer (lazy-loaded)
    │   └── ui/                  Shared primitive components (see below)
    ├── collab/                  Collaborative editing: the session and its transport, presence, shared-draft banners and dialogs
    ├── commands/                Command registry shared by the overlay, slash menu, toolbar and key bindings
    ├── navigation/              NavigationGuardProvider: confirm-before-leaving dialog while a guard is registered
    ├── newpage/                 NewPageProvider: the New page dialog and its command
    ├── hooks/                   custom hooks (see below)
    ├── utils/                   utility modules (see below)
    └── styles/
        ├── globals.css          Reset, CSS variables, theme tokens
        ├── article.css
        └── admin.css
```

## Markdown Rendering Pipeline

There are two rendering paths, and the reader does not use `react-markdown`.

**Reader (`PageView`).** The server renders the page (Flexmark `MarkdownRenderer`)
and `GET /api/pages/{name}` returns the result as `contentHtml`; a `/wiki/{name}`
navigation also embeds the same data in the served `index.html`
(`window.__WIKANTIK_PAGE__`), so the client can seed its state without a render-critical
fetch. `PageView` injects that HTML and then runs idempotent client-side DOM passes over it:

- `renderMath` — typesets the server-emitted `.math-inline` / `.math-display`
  elements with KaTeX. KaTeX (CSS and fonts bundled from the npm package, not a CDN)
  is fetched only for a page that contains math.
- `highlightCodeBlocks` — syntax-highlights `language-*` code blocks with `lowlight`,
  loaded lazily and only when the HTML contains such a block.
- `addCopyButtons` and `addHeadingAnchors` — copy buttons on code blocks and
  hover-reveal anchor links on `h2`/`h3` headings.
- Comment-thread anchoring (`commentHighlight`) — marks the text ranges that
  comment threads are attached to.

**Editor preview, search snippets and chunk views.** These render markdown in the
browser with `react-markdown`. The editor preview (`EditorPreviewMarkdown`, fed by
`PageEditor`) uses this plugin chain:

- `remark-gfm` — tables, strikethrough, task lists
- `remark-math` plus the custom `remarkInlineMath` — `$…$` and `$$…$$`, with
  Pandoc's inline-math rule
- `remarkCallouts` — Obsidian-style callouts, mirroring the server's `CalloutExtension`
- `remarkWikiMarkup` — `[{…}]` plugin and directive markup that remark would
  otherwise leave as literal text
- `remarkWikiLinks` and `remarkMissingLinks` — native `[[wikilinks]]` and `![[embeds]]`
  (mirroring the server's native-links extension), and links to pages that do not exist
- `remarkAttachments` — rewrites attachment links so they resolve relative to the
  current page
- `rehype-katex` — typesets math
- `rehypeHighlightCode` (lowlight) — code highlighting
- `rehypeSourceLine` — stamps each element with `data-line` so a click in the preview
  jumps the editor caret to that source line

See [MathematicalNotation.md](../user/MathematicalNotation.md) for the full math
syntax reference.

## Graph Viewer

The SPA ships one lazy-loaded graph viewer, for the Page Graph. (The Knowledge Graph
viewer was removed with the Knowledge Graph in 2026-11; see
[PageGraphVsKnowledgeGraph](../wikantik-pages/PageGraphVsKnowledgeGraph.md) for history.)

### `/page-graph` — Page Graph viewer

Real wikilink edges between pages. Nodes are pages; edges are wikilinks
parsed from page bodies, with co-resident structural information
(`canonical_id`, `cluster`) layered in. Hubs (nodes above a configurable
degree threshold) are highlighted; anomalies (restricted pages, orphans)
can be toggled into view. Components live under
`wikantik-frontend/src/components/pagegraph/`:

| Component | Role |
|-----------|------|
| `PageGraphView.jsx` | Top-level container — fetches snapshot, owns state |
| `GraphCanvas.jsx` | Cytoscape canvas with CoSE-Bilkent layout |
| `GraphToolbar.jsx` | Edge-type filters, anomaly toggle, refresh |
| `GraphZoomSlider.jsx` | Manual zoom control (semantic zoom) |
| `GraphLegend.jsx` | Hub threshold and edge-type legend |
| `GraphDetailsDrawer.jsx` | Selected-node details + incident edges |
| `FilterPanel.jsx` | Per-cluster / tag filtering |
| `GraphErrorBoundary.jsx` / `GraphErrorState.jsx` | Failure UI |
| `graph-data.js` | Converts the REST snapshot into Cytoscape elements |
| `graph-style.js` | Cytoscape stylesheet |

Snapshot comes from `PageGraphSnapshotResource` in `wikantik-rest`,
backed by the Page Graph subsystem (`com.wikantik.pagegraph.*`). A
`?focus=PageName` query parameter auto-centres and selects a node on
load — useful for linking to the graph from an article.

## Design System

The CSS design system is intentionally minimal and framework-free. Tokens live
in `src/styles/globals.css` and drive light and dark themes. The key tokens
from the `:root` block (light theme; spacing, transition, and radius tokens
omitted for brevity):

```css
:root {
  /* Typography */
  --font-display: 'Playfair Display', Georgia, 'Times New Roman', serif;
  --font-body: 'Source Serif 4', Georgia, serif;
  --font-ui: 'DM Sans', -apple-system, BlinkMacSystemFont, sans-serif;
  --font-mono: 'JetBrains Mono', 'Fira Code', 'Cascadia Code', monospace;

  /* Light theme */
  --bg: #FEFCF8;
  --bg-elevated: #FFFFFF;
  --bg-sidebar: #F7F4EE;
  --text: #2D2D2D;
  --text-secondary: #6B6560;
  --text-muted: #6F6964;
  --accent: #AF5236;           /* terracotta */
  --accent-hover: #A8442A;
  --sage: #7A8B6F;
  --sage-light: #E8EDE4;
  --border: #E8E4DC;
  --border-strong: #D0C8BC;
  --code-bg: #F3F0EA;

  /* Semantic state */
  --success: #2a8d2a;
  --danger: #b13a3a;
  --warning: #b8860b;

  /* Layout */
  --sidebar-width: 280px;
  --content-max-width: 1470px;
  --content-max-width-wide: 1600px;
  --toc-width: 200px;
}

[data-theme="dark"] {
  --bg: #1A1A1E;
  --bg-elevated: #222226;
  --bg-sidebar: #18181C;
  --text: #E8E4DC;
  --text-secondary: #A8A09A;
  --accent: #E07151;           /* lighter terracotta for dark bg */
  --accent-hover: #F08060;
  /* … */
}
```

`body` uses `var(--font-ui)` (DM Sans). Long-form article text uses
`var(--font-body)` (Source Serif 4) applied in `article.css`. The
`--content-max-width` of 1470px is for the main reading/article layout; admin
and wide contexts use `--content-max-width-wide: 1600px`.

## Comments and Mentions

`CommentsDrawer` renders threaded comment threads anchored to page text
selections. It mounts inside `PageView` alongside `BacklinksPanel`. The
`@`-mention composer is powered by `useMentionPicker` + `MentionPicker`.
Unread mention counts are tracked by `useUnreadMentions`. The personal
mention inbox lives at `/me/mentions` (`MentionsPage`).

For the full feature spec see [docs/user/CommentsAndMentions.md](../user/CommentsAndMentions.md).

## Personal Zone

`PersonalZone` (`/components/PersonalZone.jsx`) surfaces the current user's
recently-edited pages, drafts, and other personal signals. Related hooks:
`useMyPages`, `useRecentlyViewed`, `useDraft`, `useDrafts`.

For the full feature spec see [docs/user/PersonalZone.md](../user/PersonalZone.md).

## Update Toast

`App.jsx` listens for the custom DOM event `wikantik:version-mismatch`,
dispatched by `api/client.js` when the server's `X-Build-Version` response
header (set by `BuildVersionFilter` in `wikantik-rest`) differs from the
embedded `__BUILD_VERSION__` constant (stamped at Vite build time via
`vite.config.js`'s `buildVersionPlugin`; a content hash of the shipped frontend
sources plus the app version, `scripts/buildVersion.js`, so a redeploy with an
unchanged frontend at the same app version does not raise the toast). When a mismatch is detected the app
renders a non-blocking "A new version is available." toast with a Reload button.
Dismissing the toast is remembered for the browser session, per server version
(`sessionStorage`), so a later deploy shows it again. Separately, the stale-asset
recovery script in `index.html` sets a `__wikantik_reload` retry flag, which
`main.jsx` clears once the app has rendered.

## Admin Panel

Accessed at `/admin`; its `/admin/*` API calls are protected server-side by
`AdminAuthFilter` (requires `AllPermission`). `AdminSidebar` replaces the reader `Sidebar` via a context
swap in `App.jsx` whenever `location.pathname.startsWith('/admin')`.

### AdminSidebar navigation

Links are grouped into four sections:

**People & Access**
- Users (`/admin/users`)
- Security (`/admin/security`)
- API Keys (`/admin/apikeys`) — see [docs/admin/ApiKeys.md](../admin/ApiKeys.md)

**Content**
- Content & Index (`/admin/content`)
- Page Ownership (`/admin/page-ownership`) — see [docs/admin/PageOwnership.md](../admin/PageOwnership.md)
- Connectors (`/admin/connectors`)

**Knowledge & Search**
- Embeddings (`/admin/embeddings`) — content embeddings and Embedding activity; see [docs/admin/AdminPanel.md](../admin/AdminPanel.md)
- Retrieval Quality (`/admin/retrieval-quality`) — see [docs/admin/RetrievalQuality.md](../admin/RetrievalQuality.md)
- Drift (`/admin/drift`) — vocabulary drift burn-down dashboard
- Search Visibility (`/admin/insights`)

**Observability**
- Audit (`/admin/audit`) — see [docs/admin/AuditLog.md](../admin/AuditLog.md)

Plus an **Overview** index link at `/admin` (exact match).

### AdminContentPage tabs

`AdminContentPage` uses a tab bar defined as:

```
Dashboard | Orphaned Pages | Broken Links | Versions | Chunk Inspector | Index Status
```

- **Dashboard** — page count, orphan count, broken link count, cache statistics table, and a "Flush All Caches" action.
- **Orphaned Pages** — pages with no inbound links; bulk-delete with checkbox selection.
- **Broken Links** — missing target pages and their referrers.
- **Versions** — look up a page by name, inspect its version list, purge old versions keeping N latest.
- **Chunk Inspector** — (`ChunkInspectorTab`) inspect embedding chunks per page.
- **Index Status** — (`IndexStatusTab`) search index health and rebuild trigger.

### AdminEmbeddingsPage tabs

`AdminEmbeddingsPage` has two tabs:

- **Content embeddings** (`ContentEmbeddingsTab`) — dense-index health; bulk-backfill missing frontmatter; list pages without frontmatter.
- **Embedding activity** (`EmbeddingActivityTab`) — live in-memory view of recent/in-flight embedding calls; last ~1 hour only, cleared on restart.

## Shared UI Components (`components/ui/`)

A set of reusable primitives used across both the reader and admin panel:

| Component | Purpose |
|-----------|---------|
| `Badge.jsx` | Inline status/label badge |
| `Card.jsx` | Content card container |
| `Chip.jsx` | Removable filter chip |
| `Combobox.jsx` | Searchable select with typeahead |
| `ConfirmDialog.jsx` | Confirmation modal |
| `EmptyState.jsx` | Zero-results placeholder with icon |
| `Icon.jsx` | Icon wrapper |
| `Modal.jsx` | Accessible modal dialog |
| `Select.jsx` | Styled native-select wrapper |
| `Skeleton.jsx` | Loading skeleton placeholder |
| `Spinner.jsx` | Loading spinner |
| `Tabs.jsx` | Tab bar |
| `TagInput.jsx` | Freeform multi-tag input |
| `ToastProvider.jsx` | Toast context + renderer (used by `useToast`) |

## Hooks (`src/hooks/`)

47 hook modules (counted 2026-12-22; most have a `.test` file). The main groups:

- **Auth & session**: `useAuth.jsx` (login state, current user via `AuthProvider` context), `useCapabilities.jsx` (server-advertised feature flags)
- **Theme**: `useDarkMode.js` (toggle + localStorage persistence)
- **Data fetching**: the fetch wrapper is `api/client.js`; the hooks are `useAttachments.js`, `useMyPages.js`, `useAsyncAction.js`
- **Editor (one concern of `PageEditor` each)**: `useEditorWrites.js` (every programmatic change to the body, queued while a shared editor takes none), `useSaveProblems.js` (what blocks a save), `useEditorUploads.js`, `useEditorPaste.js`, `useEditorHotkeys.js`, `useInsertForms.js`, `useCopyBlockLink.js`, `useLinkCompletion.js`, `useMentionLinking.js`, `useSourceLinkPreview.js`
- **Editor**: `useEditorDrop.js` (drag-and-drop into editor), `useDraft.js` / `useDrafts.js` (auto-save draft management), `useFrontmatterValidation.js` (debounced live frontmatter validation)
- **Comments / mentions**: `useMentionPicker.js` (debounced `@`-mention autocomplete with caret tracking), `useUnreadMentions.js`
- **Navigation / UX**: `useGlobalHotkeys.js` (Mod-K / Mod-O open the quick overlay on pages, Mod-P on commands, Mod-Alt-N today's daily note), `useScrollSpy.js` (ToC active heading), `useDocumentTitle.js`, `usePageTrail.js` (per-tab reader breadcrumb trail)
- **History**: `useRecentlyViewed.js`
- **Toast**: `useToast.js` (consumes `ToastProvider` context)

## Utils (`src/utils/`)

112 utility modules, 17 of them under `utils/livePreview/` (counted 2026-12-21; most have a `.test` file). The main groups:

- **Markdown / rendering**: `remarkAttachments.js` (custom remark plugin for attachment links), `math.js` (lazy KaTeX renderer for the server-emitted math elements), `rehypeSourceLine.js`, `headingAnchors.js`, `headings.js`, `codeCopy.js`, `highlight.js`, `markdownFormat.js`
- **Page / URL**: `pageUrl.js`, `slugUtils.js`, `frontmatterUtils.js`, `readingTime.js`
- **Comments**: `commentAnchor.js`, `commentHighlight.js`, `caretCoords.js`
- **Search**: `searchFacets.js`
- **Editor**: `wikiLinkComplete.js`, `scrollSync.js` (editor/preview scroll sync), `draftKeys.js`
- **Attachments**: `attachmentNameValidator.js`
- **Time**: `datetime.js`

## Authentication

The SPA uses session cookies set by the standard Wikantik login flow. All
`/api/*` calls include the session cookie; ACLs and policy grants are
enforced server-side by `RestServletBase.checkPagePermission()`. There is no
token or JWT layer — the SPA is a thin client of the same session the wiki
uses server-side.

Google SSO is available at the login page via `SsoLoginButton` when the
server is configured with `wikantik.sso.*` properties.

## Running the Frontend Standalone (Development)

For fast frontend iteration without a full Maven rebuild:

```bash
cd wikantik-frontend
npm install
npm run dev         # Vite dev server at http://localhost:5173/
```

The Vite dev server proxies three path prefixes to `http://localhost:8080`
(hard-coded in `vite.config.js` — there is no `VITE_API_BASE` environment
variable):

| Proxy path | Target |
|-----------|--------|
| `/api` | `http://localhost:8080` |
| `/attach` | `http://localhost:8080` |
| `/admin` | `http://localhost:8080` |

A running backend instance on port 8080 is required for most functionality.

Unit tests:

```bash
npm test            # vitest run (single pass)
npm run test:watch  # vitest watch mode
```

Note: Vitest concurrency can cause false failures in some hook tests — if a
test file fails in a full run, re-run it in isolation before chasing the
failure.

## Production Build

The production build runs as part of `mvn package`. To build the frontend
directly:

```bash
cd wikantik-frontend
npm run build       # outputs to dist/
```

The `vite.config.js` `buildVersionPlugin` stamps a `build-version.txt` asset
and a `<meta name="build-version">` tag into `index.html` at build time. The
version is a content hash of the shipped frontend sources (`src/` minus tests,
fixtures and benches, `public/`, `index.html`, `package-lock.json`, `vite.config.js`
and the scripts it imports) plus the app version (`WIKANTIK_VERSION`), so identical
inputs give an identical build, and a redeploy with an unchanged frontend at the
same app version does not raise the update toast;
`BuildVersionFilter` (in `wikantik-rest`) reads this file and echoes the
version in `X-Build-Version` response headers so the update toast can detect
stale bundles.

The `wikantik-war` module's `pom.xml` copies `dist/` into the WAR during the
packaging phase — no manual copy step is required.
