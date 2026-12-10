# Library leverage pass, stage 3: one way to fetch data (design)

Date: 2026-12-10. Stage 1 shipped as 2.9.10, stage 2 as 2.9.11 (TanStack Query 5.108.7 for the 14 admin pages,
`2026-12-10-library-leverage-pass-stage2-design.md`). Owner decisions, 2026-12-10: stage 3 covers **all** remaining
data fetching ("All of it"), built as **approach A** (one query module per area, saves declare what they change).

## Why

The pass exists to make the design simpler by using what libraries already provide instead of hand-maintained code.
After stage 2 the frontend still has about 65 files that load data their own way: `useApi` (page view, search), a
hand-written poller (`useWorkUnread`), a hand-written LRU cache (`usePagePreview`), `setInterval` pollers in four
admin tabs, and roughly 40 work-management screens that each load in a `useEffect` and, after a save, reload only
themselves. The last is a visible defect, not just untidiness: claiming an item leaves the inbox, the board and the
unread badge stale until you go there or reload.

## Goals

1. **One way to fetch.** Every server read in the app goes through a TanStack query defined in `src/queries/`;
   every write that changes server state goes through a mutation hook defined there. Components draw; they do not
   load, cancel, retry, poll or reload.
2. **Saves refresh what they change, everywhere.** A mutation declares the query keys it invalidates; every mounted
   screen showing that data refetches; unmounted ones are marked stale and refresh on next visit.
3. **Delete the hand-written machinery:** `useApi`, `usePaginatedQuery` (no callers today), the `useWorkUnread`
   poller object, the `usePagePreview` LRU and its generation counter, `clearPreviewCache`, the admin `setInterval`
   pollers, and the per-component abort/cancel/race code.
4. **Keep it that way:** an architecture test fails when a file outside `src/queries/` imports the API clients,
   except an explicit allow-list that only ever shrinks.

## Non-goals

- No new dependency, and no version change: TanStack Query 5.108.7 is already in.
- No optimistic updates (drawing a change before the server confirms it). A save waits for the server, as now.
- No global client state store; TanStack's cache is the store for server data.
- No change to what any screen shows or to any REST endpoint. No backend change.
- `useAuth`'s own user/login/logout calls stay as they are: it drives the cache reset on identity change and is
  outside the cache by design (allow-listed).

## Anti-goals (would make this a failure even if it works)

- **The page view's first paint must not change.** It shows the server-supplied page (`window.__WIKANTIK_PAGE__`)
  with no fetch and no loading state; crawlers must never see an empty or loading DOM (Google flags it as a soft
  404). It may refresh in the background exactly as now.
- **The editor must never edit from cached text.** The document the editor loads (`api.getPage` in `PageEditor`)
  is always fetched fresh on open; a cached copy would become the base of the next save and cause false conflicts
  or a lost update. Draft restore, conflict reload and save keep their current behaviour.
- **No data outlives the person who fetched it.** The existing `resetQueries()` on identity change (stage 2) now
  also covers page previews, mentions, work data and capabilities; nothing keeps a private cache beside it.
- **No new chatter.** Converting must not add requests: no refetch on window focus or reconnect (stage 2 defaults
  stay), pollers keep their current intervals and back-off, and one poll serves every component showing a count.

## Constraints

- QueryClient defaults stay as stage 2 set them: `retry: false`, `refetchOnWindowFocus: false`,
  `refetchOnReconnect: false`, `staleTime: 0`, default `gcTime` (5 min). A query may override per use only where
  this document says so.
- Stage 2's `useAdminResource` contract (`{ data, setData, loading, error, reload }`) stays unchanged for its 14
  callers; the file moves into `src/queries/admin.js`.
- Tests use `src/test/queryClient.jsx` (a fresh client per test). The repo's TDD rule applies: each behaviour
  promised here gets a test that fails without it.
- Each release goes through `bin/run-tests.sh --all`, a fresh review of its range, a real-browser check of what it
  touched, and a release only on the owner's version string.

## Approaches considered

- **A. One query module per area (chosen).** `src/queries/{pages,search,mentions,attachments,capabilities,
  profile,admin,work}.js`, each with key factories and small `use…` hooks; mutations invalidate by key. Components
  lose their loading code; saves refresh related screens. Costs a real change in every file and a careful review of
  each mutation's invalidations.
- **B. A drop-in `useApi` over `useQuery`** (stage 2's adapter pattern). One- or two-line change per component, but
  saves still refresh only their own screen, so the stale inbox/board stays. Rejected: it skips the main gain.
- Dropped: optimistic updates (rollback code for little gain on a single-user wiki); a global store (the cache is
  already one).

## Design

### The query modules

`src/queries/` holds one file per area. Each exports:

- **A key factory**, hierarchical so a prefix covers a whole area, e.g.
  `workKeys = { all: ['work'], project: (k) => ['work', 'project', k], board: (k, filters) => ['work', 'project',
  k, 'board', filters], item: (key) => ['work', 'item', key], inbox: () => ['work', 'me', 'inbox'], unread: () =>
  ['work', 'me', 'unread'], … }`; `pageKeys = { page: (name) => ['page', name], view: (name) => ['page', name,
  'view'], previews: (name) => ['page', name, 'preview'], preview: (name, section) => ['page', name, 'preview',
  section ?? ''], backlinks: (name) => ['page', name, 'backlinks'], … }`. `['page', name]` is the prefix for
  everything about one page; `pageKeys.lists()` = `['pages']` is the prefix for cross-page lists (sidebar, cluster
  tree, my pages, missing pages, the link-completion page list, tag suggestions).
  Every value a fetcher uses is in its key, except the viewer's identity: data that differs by viewer is covered by
  the identity reset (below), not by a key element. *(My call: one reset is simpler than threading identity
  through every key, and it is what stage 2 already relies on.)*
- **Read hooks** (`useWorkBoard(project, filters)`, `usePage(name, { initialData })`, …) wrapping `useQuery`, with
  the fetcher receiving TanStack's `signal`.
- **Mutation hooks** (`useClaimItem()`, `useSaveSprint()`, …) wrapping `useMutation`, whose `onSuccess`
  invalidates the keys listed in the invalidation map below and returns the server's response to the caller.

Components import hooks from `src/queries/` only, never `api/client` or `api/work`.

### The invalidation rule for work

Simple and broad, because only mounted queries actually refetch:

| A mutation on… | invalidates |
|---|---|
| an item (create, update, claim, release, handoff, comment, attach, link, watch) | `item(key)`, the project's item views `['work','project',k,'board']` and `['work','project',k,'items']` (lists, find, epics, timeline), `['work','me']` (inbox, unread, my items) — **not** the project record or its sprints |
| a sprint, queue, member, product, webhook or project setting | the project prefix `project(k)` |
| a change or deployment | `item(key)` where it names one, `project(k)`, and the deployment's own key |
| a notice (mark read, mark all read) | `['work','me']` |
| anything else in work | `['work']` (the whole area) — the builder narrows it only with a test showing the narrower set is enough |

The map lives as one table in `src/queries/work.js`, not scattered through components. Key layout follows it: the
project record is `['work','project',k,'meta']`, sprints `['work','project',k,'sprints']`, so an item save does not
refetch them. *(My call, from the review: invalidating the whole project on every comment would add requests,
against the "no new chatter" anti-goal.)*

### The invalidation rule for wiki pages

| A mutation on… | invalidates |
|---|---|
| page save (editor, quick edits such as a task checkbox) | `['page', name]` (view, previews, backlinks of that page), `['pages']` (cross-page lists). The backlinks of pages the save now links to are not refreshed: they update on next visit. |
| page create, rename, delete | `['page', old]`, `['page', new]`, `['pages']` |
| attachment upload, rename, delete | the page's attachments key and `['page', name, 'view']` |
| comment thread post, reply, resolve | the page's threads key |
| profile / preferences save | the profile key (and capabilities if the response changes them) |
| API key create, revoke | the API-keys key |

*(My call: the review asked what a page save refreshes; these are the screens that show what a save changes.)*

### Wiki-page specifics

- **Page view:** `usePage(name, { initialData })` seeds from the data island when its name matches, with
  `initialDataUpdatedAt: 0` so it refreshes in the background once, as `useApi` did. The key is
  `pageKeys.view(name)` (the rendered fetch, `render: true`). The component keeps rendering the seeded page while
  that refresh runs. Today a sign-in or sign-out refetches the page (`user?.authenticated` is a dependency); after
  this the identity reset does it. **Risk:** sign-in state resolves just after first paint, which fires the reset;
  TanStack's `resetQueries` restores a query's `initialData`, so the body must stay. Tests assert: the first render
  shows the seeded body with no loading element and no request before paint; and the identity resolving after
  paint never blanks the body or shows a spinner.
- **Page previews (hover cards):** `usePagePreview` becomes `pageKeys.preview` queries with `staleTime: Infinity`
  (a preview never refetches by itself), fetched imperatively with `queryClient.fetchQuery` where hover code needs
  a promise. `evictPreview(name)` becomes `removeQueries({ queryKey: pageKeys.previews(name) })`, previews only,
  so a mounted page view is never removed. The 200-entry LRU is
  replaced by `gcTime` (unused previews leave after 5 minutes); the generation counter and `clearPreviewCache` go,
  because the identity reset covers them.
- **Editor:** the document load stays a direct, uncached call (allow-listed in the architecture test). The editor's
  reference reads (frontmatter schema, tags, attachments, page list for link completion, mentions) become queries.
  A successful save invalidates `pageKeys.page(name)` so the page view shows the new version.
- **Search:** `useSearch(query, options)`; the previous results stay visible while a new query loads
  (`keepPreviousData`), as now.

### Pollers

- `useWorkUnread` and `useUnreadMentions` become queries with `refetchInterval` as a function: 60 s normally,
  doubling on each consecutive failure up to 10 min, `false` after a 401/403 (stop quietly) and while the tab is
  hidden (`refetchIntervalInBackground: false`). One query key means one request per interval however many
  components show the count. A stopped poll restarts two ways: the identity reset (sign-in) restarts both pollers,
  and a successful work mutation calls `resetQueries` on the unread key (a plain invalidate does not clear the
  error state that holds the interval at `false`). The 401/403 stop, the back-off and both restarts each get a
  test on fake timers. *(My call, from the review.)*
- The four admin tabs (`ContentEmbeddingsTab`, `IndexStatusTab`, `EmbeddingActivityTab`, `OverviewDashboard`)
  use `refetchInterval` as a function carrying their current fast/slow intervals and stop conditions (e.g.
  `ContentEmbeddingsTab` stops when its job completes: the function returns `false`).
- Any list whose filters or page change while on screen (work board, find, logs, timelines, search, admin
  tables) uses `placeholderData: keepPreviousData`, so the old rows stay until the new ones arrive, as today.
- The identity reset stays where stage 2 put it: `useAuth`'s effect on the identity string. A sign-in in another
  tab behaves as it does today (not covered; a non-goal).

### Architecture test

`src/queries/queriesBoundary.test.js` scans `src/` and fails when a non-test file outside `src/queries/` imports
`api/client` or `api/work`. Its **permanent** allow-list, each with its reason in the test:

- `PageEditor.jsx` — the document load, save, draft and conflict paths (anti-goal: never edit from cache).
- `hooks/useAuth.jsx` — sign-in state drives the reset; it cannot sit inside the cache it resets.
- `utils/embedCache.js`, `utils/fences/serverRenderer.js` — caches used by render code outside React components
  (embeds, server-drawn fences); they are not screens and stay outside TanStack. *(My call.)*
- `ImportDialog.jsx` — streams an upload with progress; it calls a mutation-shaped API, not a read.

A temporary allow-list holds every not-yet-moved file and empties release by release. At 3c's end only the
permanent list remains. A new file needing an entry needs a reason a reviewer accepts.

### Files the release lists must also cover

Found by the review; assigned here so nothing is left unnamed:

- **3a:** `CommentsDrawer` and PageView's comment threads (`loadThreads` goes), `ChangeNotesPanel`,
  `pagegraph/PageGraphView`, `commands/useGlobalCommands`, `hooks/useFrontmatterValidation`.
- **3c:** `MyApiKeys`, `ChangePasswordPage`, `ResetPasswordPage`, `ExportDialog`, `AttachmentPanel`,
  `frontmatter/schemaClient`, and `collab/*` where it reads over REST (its live channel stays as it is).

## Releases

Each is its own release with its own version string from the owner.

1. **3a: foundation and wiki pages.** `src/queries/` with pages, search, mentions, attachments, capabilities,
   profile and admin (the stage 2 hook moves here); page view, search, backlinks, similar pages, sidebar, cluster
   tree, diff viewer, quick overlay, mentions page, user preferences, the shared hooks (`useCapabilities`,
   `useMyPages`, `useMissingPages`, `useTagSuggestions`, `useUnlinkedMentions`, `useUnreadMentions`,
   `useWikiLinkResolution`, `useEditorMode`, `useAttachments`), page previews, the remaining admin page fetches and
   the four admin pollers. `useApi.js` and `usePaginatedQuery` are deleted. The architecture test lands here with
   the work files on its allow-list.
2. **3b: work management.** `src/queries/work.js` with the invalidation table; `WorkLayout`'s project and sprints
   become queries (the `useWorkProject` context keeps its shape for its 22 users, backed by the queries); every work
   screen and `useWorkUnread`/`useWorkNavVisible`. The work entries leave the allow-list. A test per table row shows
   that a mutation refreshes a second mounted screen (e.g. claim in the item view refreshes the board and the
   unread count).
3. **3c: editor and dialogs.** The editor's reference reads, `NewArticleModal`, `FrontmatterEditor`,
   `WorkSettings` leftovers and anything else still allow-listed that can move. The allow-list ends with only the
   entries this document names.

## Verification (each release)

- `bin/run-tests.sh --all`; a fresh review of the release's range.
- A real-browser check of what moved. 3a: page view first paint with JavaScript disabled and enabled (seeded body,
  no spinner), search, hover previews before and after signing out, an admin poller. 3b: claim an item with the
  board and inbox open in the layout, the unread badge updating, a sprint edit, the poll stopping after sign-out.
  3c: open, edit, save, reopen a page; a conflict; draft restore.
- Request counts on a page view and a work board before and after, from the browser's network log: not higher.

## Left to the builder

- Exact hook and file names inside `src/queries/`, and how each component's loading/error drawing maps onto
  `isPending`/`error` (keep what the screen shows today).
- Whether a read used by a single screen gets its own hook or uses a generic one in its area module.
- Narrowing the work invalidation table where a test proves the narrower set suffices.

## Plan-time corrections (2026-12-10, from the 3a inventory)

Found while planning 3a; each corrects a statement above, which stays as written for the record.

1. **`useUnreadMentions` does not poll.** It fetches on mount and when the tab becomes visible. It becomes a query
   with `refetchOnWindowFocus: true` (TanStack's focus event is `visibilitychange`), not a 60-second interval:
   an interval would add requests. Only `useWorkUnread` (3b) gets the interval with back-off.
2. **The identity reset skips the first resolution.** `useAuth`'s identity goes from `null` to its first value on
   every page load; resetting then would refetch every mounted query at startup and double the startup requests.
   The reset fires only when a known identity changes to a different one. (The first fetches already carry the
   session cookie, so they are right for the real viewer.)
3. **The page view's server-supplied page is used once.** `initialData` returns the data island only on the first
   mount after the page loads. After an identity change the reset must not put the previous viewer's page back on
   screen (a private page would flash after sign-out), so the view shows its loading state and refetches.
4. **Admin pages keep their `api` imports until 3c.** Stage 2's admin callers pass fetchers that call `api`, and
   every admin page writes through `api` directly. 3a converts the admin *pollers* (four tabs, the embeddings
   back-fill poll, the drift page's status poll) to `refetchInterval`; moving every admin fetcher and write into
   `src/queries/admin.js` is 3c, and the admin files stay on the temporary allow-list until then.
5. **Hooks keep their files and export names.** `hooks/useAttachments.js`, `hooks/usePagePreview.js` and the other
   shared hooks keep their paths and exports, so their consumers and the many test mocks of them stay valid; their
   bodies call `src/queries/` instead of `api`. `clearPreviewCache` is deleted (the identity reset covers it).
6. **Capabilities are not reset by identity.** They describe the server, not the viewer; their query gets
   `staleTime: Infinity` and is excluded from the identity reset (`resetQueries({ predicate })` skips
   `['capabilities']`).
