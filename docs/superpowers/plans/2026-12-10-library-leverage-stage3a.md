# Library leverage pass, stage 3a (wiki pages onto TanStack Query) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every server read and write on the wiki-page side of the frontend goes through `src/queries/`, the
hand-written fetch machinery there is deleted, and a guard test keeps it that way.

**Architecture:** One module per area under `wikantik-frontend/src/queries/` (keys + `useQuery`/`useMutation`
hooks). Components and shared hooks keep their files and exports but call those modules instead of `api`. A
boundary test fails on any `api/client`/`api/work` import outside `src/queries/` beyond a permanent and a
temporary allow-list; each task removes its files from the temporary list.

**Tech Stack:** React 19, `@tanstack/react-query` 5.108.7 (already installed), Vitest 4 + happy-dom + Testing
Library, the app client in `src/queryClient.js`, test helpers in `src/test/queryClient.jsx`.

**Spec:** `docs/superpowers/specs/2026-12-10-library-leverage-pass-stage3-design.md` — read it whole, including
"Plan-time corrections" at the end, which override the earlier text where they differ. Inventory of every file's
current behaviour: `/tmp/claude-1000/s/169589897890/scratchpad/stage3a-inventory.md` (copy it into the SDD
workspace at setup; it is the "what it does today" reference for each task).

## Global Constraints

- No new dependency and no version change. TanStack Query 5.108.7 only.
- Client defaults unchanged: `retry: false`, `refetchOnWindowFocus: false`, `refetchOnReconnect: false`,
  `staleTime` 0, default `gcTime`. A per-query override only where a task says so.
- No optimistic update that does not exist today. The two that exist (comment resolve/reopen; mention mark-read and
  mark-all-read) are kept, via `onMutate` + rollback in `onError`.
- No change to what any screen shows: same loading, empty and error texts and conditions as today (inventory).
- No more requests than today for the same user actions (debounce delays, back-offs and caches keep their values).
- Keys: `['page', name, …]` per page; `['pages', …]` for cross-page lists; area roots `['search']`,
  `['comments', name]`, `['mentions']`, `['profile']`, `['capabilities']`, `['attachments', name]`, `['admin', …]`.
  Every value a fetcher uses is in its key, except viewer identity (the identity reset covers it).
- Fetchers pass TanStack's `signal` to the `api` call wherever the `api` function accepts one.
- Tests render components that now use queries with `renderWithQueryClient` / `queryClientWrapper` from
  `src/test/queryClient.jsx` (a fresh client per test). Keep the existing `api/client` mocks.
- TDD: a behaviour this plan promises gets a test that fails without it. No empty `catch`; a swallowed error
  keeps today's `console.warn` with context.
- Per-task check: `cd wikantik-frontend && npx vitest run <the task's test files> src/queries` and
  `npx eslint <changed files>`. Do not run Maven or `bin/run-tests.sh` inside a task; Task 10 runs the gate.
- Commits: stage files by name; message 1–3 lines ending with
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>` and
  `Claude-Session: https://claude.ai/code/session_01F1Gxe455xk9Dc7iQJN6hWc`.

## Review Focus

1. **A signed-in reader opens a page:** no spinner, no extra requests at startup (the identity's first
   resolution must not reset anything). Test in Task 1 (reset rule) and Task 2 (view).
2. **Sign-out on a private page:** the previous viewer's body never reappears; the view shows loading, then the
   refetched result (404 page or public body). Test in Task 2.
3. **A→B→A navigation:** backlinks, similar pages, comments and history never show page A's data under page B
   (except `keepPreviousData` lists, which keep the old rows only until the new ones arrive and are keyed per
   page). Test in Task 4 (backlinks) and Task 3 (threads).
4. **Typing in the editor:** missing-page and link-resolution lookups issue no more requests than today for the
   same keystrokes (500 ms debounce, per-name known cache, 5 s failure back-off kept). Test in Task 7.
5. **Marking mentions read** now also updates the sidebar unread badge, and a failure reverts both. Test in Task 6.

---

### Task 1: Foundation — `src/queries/`, the identity reset rule, the boundary test

**Files:**
- Create: `wikantik-frontend/src/queries/admin.js` (moved from `src/hooks/useAdminResource.js`, same contract)
- Move: `src/hooks/useAdminResource.test.js` → `src/queries/admin.test.js`
- Modify: the 14 admin importers of `useAdminResource` (import path only), `src/hooks/useAuth.jsx`,
  `src/hooks/useAuth.test.jsx`
- Create: `wikantik-frontend/src/queries/queriesBoundary.test.js`

**Interfaces:**
- Produces: `useAdminResource(queryKey, fetcher, { refetchShowsLoading, refetchInterval })` from
  `src/queries/admin.js` — `refetchInterval` is passed straight to `useQuery` (number, `false` or function);
  absent means no polling. Contract otherwise exactly stage 2's.
- Produces: the boundary test's two lists, `PERMANENT` and `TEMPORARY` (arrays of `src/`-relative paths with a
  one-line reason each); later tasks delete entries from `TEMPORARY`.

- [ ] **Step 1: Failing tests.**
  - `useAuth.test.jsx`: `'the first identity resolution does not reset the cache'` — seed a query in the client,
    render `AuthProvider` with `api.getUser` resolving a signed-in user; after it resolves, the seeded query still
    has its data and its fetcher was not called again.
  - `'a change from one known identity to another resets every query except capabilities'` — seed
    `['page','X','view']` and `['capabilities']`; sign out (identity auth:alice → anon:); the page query is reset
    (refetched/emptied), the capabilities query keeps its data.
  - `admin.test.js`: `'refetchInterval polls'` — fake timers, `refetchInterval: 1000`, fetcher called again after
    1000 ms.
  - `queriesBoundary.test.js`: `'no file outside src/queries imports the API clients unless allow-listed'` and
    `'every allow-list entry still imports an API client'` (a stale entry fails, so the lists only shrink).
- [ ] **Step 2: Run them; the reset tests and the interval test fail.**
  Run: `cd wikantik-frontend && npx vitest run src/hooks/useAuth.test.jsx src/queries`
- [ ] **Step 3: Implement.**
  - Move the hook; add the `refetchInterval` passthrough; update the 14 imports.
  - `useAuth.jsx`: keep the previous identity in a ref; call
    `queryClient.resetQueries({ predicate: (q) => q.queryKey[0] !== 'capabilities' })` only when the previous
    identity was non-null and differs. Keep `clearPreviewCache()` beside it until Task 8 deletes it.
  - Boundary test: scan `src/**/*.{js,jsx}` (not `*.test.*`, not `*.bench.*`), match
    `from '…/api/client'` and `from '…/api/work'`. `PERMANENT` = the spec's list (`components/PageEditor.jsx`,
    `hooks/useAuth.jsx`, `utils/embedCache.js`, `utils/fences/serverRenderer.js`, `components/ImportDialog.jsx`).
    `TEMPORARY` = every other current importer (about 94 files), generated once and pasted in sorted.
- [ ] **Step 4: Run the Step 2 command; all pass. Run the whole admin suite:** `npx vitest run src/components/admin`.
- [ ] **Step 5: Commit** — `refactor(frontend): src/queries foundation; identity reset skips the first resolution; API boundary test`.

### Task 2: Page view and search

**Files:**
- Create: `src/queries/pages.js`, `src/queries/search.js` (+ `pages.test.js`, `search.test.js`)
- Modify: `src/components/PageView.jsx`, `src/components/SearchResultsPage.jsx`, their tests
- Delete: `src/hooks/useApi.js`, `src/hooks/useApi.test.js`

**Interfaces:**
- Produces (`pages.js`): `pageKeys` = `{ page(name), view(name), previews(name), preview(name, section),
  backlinks(name), similar(name, limit), history(name), diff(name, from, to), source(name), lists(),
  recentChanges(limit), titles(names), clusters(), clusterPages(cluster), pageCluster(name), pageSearch(term),
  myPages(), resolve(names), missing(names) }` (`page(name)` = `['page', name]`, `lists()` = `['pages']`, the rest
  nest under those two).
- Produces: `usePageView(name, { initialData })` → TanStack result; key `pageKeys.view(name)`;
  fetcher `api.getPage(name, { render: true, signal })`.
- Produces (`search.js`): `searchKeys`, `useSearch({ query, tag })` → `{ data: { results, total, nextCursor },
  isPending, error, fetchNextPage, hasNextPage, isFetchingNextPage }`; the tag view is a `useInfiniteQuery` over
  `api.listPagesByTag(tag, { cursor, signal })` (replaces the hand-held `more` state); the query view is a single
  page from `api.search(query, 50, { signal })`.

- [ ] **Step 1: Failing tests** (`PageView.test.jsx`, `SearchResultsPage.test.jsx` move to `renderWithQueryClient`;
  SearchResultsPage's `vi.mock('../hooks/useApi')` goes, keep its `api/client` mock):
  - `'first render shows the seeded page with no loading element and no request before paint'`.
  - `'after an identity change the seeded body is not shown again'` — render seeded, call
    `queryClient.resetQueries()`, assert the loading element shows and the seeded body text is gone until
    `getPage` resolves.
  - `'a background refresh keeps the current page visible'` (today's guard: spinner only when no page or another
    page's data).
  - Search: `'load more appends the next cursor page'` and `'changing the tag drops the loaded-more rows'`.
- [ ] **Step 2: Run; they fail.** `npx vitest run src/components/PageView.test.jsx src/components/SearchResultsPage.test.jsx src/queries`
- [ ] **Step 3: Implement.** `initialData` is a function that returns the island page only once per page load
  (a module-level "consumed" flag set when first read; the existing mount effect still deletes
  `window.__WIKANTIK_PAGE__`), with `initialDataUpdatedAt: 0`. Error handling keeps `error.status === 404` →
  NotFound. Remove `user?.authenticated` as a refetch trigger (the reset covers it). Delete `useApi.js`.
  Remove both files from `TEMPORARY`.
- [ ] **Step 4: Run Step 2's command; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): page view and search on TanStack Query; useApi deleted`.

### Task 3: Page writes and comment threads

**Files:**
- Create: `src/queries/comments.js` (+ test)
- Modify: `src/queries/pages.js` (mutations), `src/components/PageView.jsx`, `src/components/CommentsDrawer.jsx`,
  their tests

**Interfaces:**
- Produces (`comments.js`): `commentKeys.threads(name)` = `['comments', name, 'threads']`;
  `useCommentThreads(name)` → data `{ threads, mentions }` from `api.listCommentThreads(name, 'all')`;
  mutations `useCreateThread(name)`, `useReplyToThread(name)`, `useDeleteThread(name)`, `useResolveThread(name)`,
  `useReopenThread(name)` — each invalidates `commentKeys.threads(name)` on settle; resolve/reopen keep today's
  optimistic status flip with rollback. `fetchMentionableUsers(q)` → `queryClient.fetchQuery` with key
  `['users', 'mentionable', q]`, `staleTime: 60_000`, errors → `[]` with `console.warn` (as today).
- Produces (`pages.js`): `useDeletePage()`, `useRenamePage()`, `useAssignBlockId(name)`; delete/rename invalidate
  `pageKeys.page(old)`, `pageKeys.page(new)` (rename), `pageKeys.lists()`; block id invalidates `pageKeys.view(name)`.

- [ ] **Step 1: Failing tests:** `'creating a thread refetches the thread list'`; `'a failed resolve restores the
  thread status'`; `'threads of page A are never shown under page B'` (render A, navigate to B with B's fetch
  pending: no A thread visible); `'renaming invalidates the page lists'`.
- [ ] **Step 2: Run; fail.** `npx vitest run src/components/PageView.test.jsx src/components/CommentsDrawer.test.jsx src/queries`
- [ ] **Step 3: Implement;** delete `loadThreads`, the `ignore`-flag effect and the `finally await loadThreads()`
  calls. Remove `CommentsDrawer.jsx` and (if no `api` import remains) `PageView.jsx` from `TEMPORARY`.
- [ ] **Step 4: Run; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): page writes and comment threads through src/queries`.

### Task 4: Page panels

**Files:** Modify `BacklinksPanel.jsx`, `SimilarPagesPanel.jsx`, `ChangeNotesPanel.jsx`, `DiffViewer.jsx`,
`pagegraph/PageGraphView.jsx` and their tests; extend `src/queries/pages.js`.

**Interfaces:**
- Produces (`pages.js`): `useBacklinks(name)`, `useSimilarPages(name, limit = 5)`,
  `usePageHistory(name, { enabled })`, `usePageSource(name)` (DiffViewer's `canEdit` read, `api.getPage(name)`),
  `usePageDiff(name, from, to, { enabled })`, `usePageGraphSnapshot()` (key `['pages', 'graph']`).

- [ ] **Step 1: Failing tests:** `'backlinks of page A are not shown while page B loads'`;
  `'change notes fetch history only on first expand'` (`enabled` flips on expand, never refetched by a re-render);
  `'graph refresh keeps the selected node'` (refresh = `refetch()`); keep every existing panel test passing
  with the wrapper. SimilarPagesPanel: today it keeps the previous page's list until the new one arrives — keep that
  (`placeholderData: keepPreviousData`), and test it.
- [ ] **Step 2: Run; fail.** `npx vitest run src/components/BacklinksPanel.test.jsx src/components/SimilarPagesPanel.test.jsx src/components/ChangeNotesPanel.test.jsx src/components/DiffViewer.test.jsx src/components/pagegraph src/queries`
- [ ] **Step 3: Implement;** errors keep today's texts and variants (PageGraphView maps `error.status` 401/403/other
  as now). Remove the five files from `TEMPORARY`.
- [ ] **Step 4: Run; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): page panels on TanStack Query`.

### Task 5: Navigation — sidebar, cluster tree, quick overlay, global commands

**Files:** Modify `Sidebar.jsx`, `ClusterTree.jsx`, `QuickOverlay.jsx`, `commands/useGlobalCommands.js` (and
`utils/dailyNote.js` if it needs a new argument), their tests; extend `pages.js` and `search.js`.

**Interfaces:**
- Produces (`pages.js`): `useRecentChanges(limit)`, `usePageTitles(names, { enabled })` (dependent:
  `enabled: names.length > 0`), `useClusters({ enabled })`, `useClusterPages(cluster, { enabled })`,
  `usePageCluster(name)`, `usePageNameSearch(term, { enabled })` (`api.listPages({ q: term, limit: 8 })`),
  `useOpenDailyNote()` → a function `(go) => Promise` wrapping `openDailyNote({ api, go })`.
- Produces (`search.js`): `useTypeaheadSearch(term, { enabled })` (`api.search(term, 8, { typeahead: true, signal })`).

- [ ] **Step 1: Failing tests:** Sidebar keeps `'listClusters is not called until the section opens'`;
  `'recent changes titles load after recent changes'`; QuickOverlay `'typing debounces: one page-name request per
  80 ms pause and one full-text request per 200 ms pause'` (fake timers; the debounced term is component state,
  the queries key on it, `keepPreviousData` keeps the old suggestions while typing).
- [ ] **Step 2: Run; fail.** `npx vitest run src/components/Sidebar.test.jsx src/components/QuickOverlay.test.jsx src/commands src/queries`
- [ ] **Step 3: Implement;** remove the four files from `TEMPORARY` (and `utils/dailyNote.js` stays free of `api`
  imports: it receives `api` as today).
- [ ] **Step 4: Run; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): sidebar, cluster tree and quick overlay on TanStack Query`.

### Task 6: Mentions, my pages, profile, capabilities

**Files:**
- Create: `src/queries/mentions.js`, `src/queries/profile.js`, `src/queries/capabilities.js` (+ tests)
- Modify: `MentionsPage.jsx`, `hooks/useUnreadMentions.js`, `hooks/useMyPages.js`, `UserPreferencesPage.jsx`,
  `hooks/useEditorMode.js`, `hooks/useCapabilities.jsx`, their tests

**Interfaces:**
- Produces (`mentions.js`): `mentionKeys` (root `['mentions']`), `useMyMentions(status)`,
  `useUnreadMentionCount({ enabled })` (`refetchOnWindowFocus: true`; errors → 0 as today),
  `useMarkMentionRead()`, `useMarkAllMentionsRead()` — optimistic as today, invalidate `['mentions']` on settle.
- Produces (`profile.js`): `profileKeys.me()` = `['profile']`, `useProfile({ enabled })`, `useUpdateProfile()`
  (writes the response into `['profile']`), `useDeleteAccount()`.
- Produces (`capabilities.js`): `useCapabilitiesQuery()` with `staleTime: Infinity`; fail-open to
  `DEFAULT_CAPABILITIES` merged as today. `CapabilitiesProvider` keeps its context shape `{ capabilities, loading }`.
- Hooks keep their exports: `useUnreadMentions({ enabled }) → { count, refresh }`, `useMyPages({ enabled }) →
  { pages, loading }`, `useEditorMode(...) → [mode, toggle]`.

- [ ] **Step 1: Failing tests:** `'marking a mention read updates the unread count'` (both hooks mounted under one
  client); `'a failed mark-all-read restores the list and the count'`; `'the unread count refetches when the tab
  becomes visible and not on an interval'`; `useEditorMode` `'the one-time migration writes once'` (existing test
  kept green); `'capabilities survive an identity change'`.
- [ ] **Step 2: Run; fail.** `npx vitest run src/components/MentionsPage.test.jsx src/hooks/useUnreadMentions.test.js src/hooks/useMyPages.test.js src/components/UserPreferencesPage.test.jsx src/hooks/useEditorMode.test.js src/hooks/useCapabilities.test.jsx src/queries`
- [ ] **Step 3: Implement;** remove the six files from `TEMPORARY`.
- [ ] **Step 4: Run; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): mentions, profile and capabilities on TanStack Query`.

### Task 7: Editor-side shared hooks and attachments

**Files:**
- Create: `src/queries/attachments.js` (+ test)
- Modify: `hooks/useTagSuggestions.js`, `hooks/useMissingPages.js`, `hooks/useWikiLinkResolution.js`,
  `hooks/useUnlinkedMentions.js`, `hooks/useFrontmatterValidation.js`, `hooks/useAttachments.js`, their tests;
  extend `pages.js` and `mentions.js`

**Interfaces:**
- Produces (`attachments.js`): `attachmentKeys.list(name)` = `['attachments', name]`, `useAttachmentList(name)`,
  `useUploadAttachment(name)`, `useRenameAttachment(name)`, `useDeleteAttachment(name)` — each invalidates
  `attachmentKeys.list(name)` and `pageKeys.view(name)`.
- Produces (`pages.js`): `useTagList()` (`['pages', 'tags']`, `staleTime: Infinity`; replaces the module promise
  and `__resetTagSuggestionsForTest`), `fetchPageNames(names, { resolve, signal })` and `fetchMissing(names)` used
  through `queryClient.fetchQuery` per chunk (key `pageKeys.resolve(chunk)` / `pageKeys.missing(chunk)`,
  `staleTime: Infinity`).
- Produces (`mentions.js`): `scanUnlinkedMentions({ page, text, signal })` as a query keyed
  `['mentions', 'unlinked', page, text]` with `retry: (n, err) => err?.status === 503`, `retryDelay: 5000`
  (replaces the nonce timer).
- Hooks keep their exports and return shapes (inventory). `useFrontmatterValidation` keeps its injectable
  `validate` option (key includes the yaml; the request-id counter goes).

- [ ] **Step 1: Failing tests:** `'one listTags request serves every mount'`; `'typing in bursts sends no more
  lookups than names first seen'` (useMissingPages and useWikiLinkResolution: 500 ms debounce, a name resolved
  once is not requested again, a failed chunk is not retried for 5 s); `'a 503 retries after 5 s'`;
  `'renaming an attachment refetches the list once'`; `'a slow listAttachments for page A never overwrites page B'`
  (today's race, fixed by keys).
- [ ] **Step 2: Run; fail.** `npx vitest run src/hooks/useTagSuggestions.test.js src/hooks/useMissingPages.test.js src/hooks/useWikiLinkResolution.test.js src/hooks/useUnlinkedMentions.test.js src/hooks/useFrontmatterValidation.test.js src/hooks/useAttachments.test.js src/queries`
- [ ] **Step 3: Implement;** the debounce timers stay in the hooks (they are input handling, not fetching). Then run
  every editor suite that mounts these hooks: `npx vitest run src/components/PageEditor`. Remove the six hooks from
  `TEMPORARY`.
- [ ] **Step 4: Run both commands; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): editor-side hooks and attachments on TanStack Query`.

### Task 8: Page previews

**Files:** Modify `hooks/usePagePreview.js`, `hooks/useAuth.jsx`, their tests; extend `pages.js`.

**Interfaces:**
- Consumes: the app client from `src/queryClient.js`.
- Produces: `loadPreview(name, section, signal)` and `evictPreview(name)` keep their exports and results
  (`{ status: 'ok', data }` | `{ status: 'missing' }` for 404; other errors rethrown, not cached).
  `loadPreview` = `queryClient.fetchQuery({ queryKey: pageKeys.preview(name, section), staleTime: Infinity })`;
  `evictPreview(name)` = `queryClient.removeQueries({ queryKey: pageKeys.previews(name) })`.
  `clearPreviewCache` and `__resetPreviewCacheForTest` are deleted.

- [ ] **Step 1: Failing tests:** `'a preview is fetched once and then served from cache'`; `'evictPreview removes
  previews but not a mounted page view'`; `'an identity change drops previews'` (useAuth test, now through the
  reset); `'a non-404 failure is not cached'`.
- [ ] **Step 2: Run; fail.** `npx vitest run src/hooks/usePagePreview.test.js src/hooks/useAuth.test.jsx src/hooks/useLinkPreview.test.jsx src/queries`
- [ ] **Step 3: Implement;** update test mocks that name `clearPreviewCache` (inventory: PageView.test and the
  PageEditor suites mock the module wholesale). Remove `hooks/usePagePreview.js` from `TEMPORARY`.
- [ ] **Step 4: Run Step 2's command and `npx vitest run src/components/PageEditor src/components/PageView.test.jsx`; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): page previews in the query cache; the LRU and clearPreviewCache go`.

### Task 9: Admin pollers

**Files:** Modify `components/admin/OverviewDashboard.jsx`, `IndexStatusTab.jsx`, `EmbeddingActivityTab.jsx`,
`ContentEmbeddingsTab.jsx`, `AdminDriftPage.jsx` and their tests.

**Interfaces:**
- Consumes: `useAdminResource(queryKey, fetcher, { refetchInterval })` (Task 1).
- Intervals (exact, from today's code): Overview 20 000 ms; IndexStatus 2 000 ms while
  `rebuild.state !== 'IDLE' || rebuild.errors.length > 0 || embeddings.bootstrap.state === 'RUNNING'`, else
  10 000 ms; EmbeddingActivity 2 000 ms while `inFlight > 0`, else 10 000 ms; ContentEmbeddings back-fill status
  2 000 ms while `running`, `false` when done (then `reload()` of the content status, as today), and only while a
  back-fill was started; AdminDrift its `STATUS_POLL_INTERVAL_MS` and stop condition as today.

- [ ] **Step 1: Failing tests:** for each, `'polls at the fast interval while active and the slow one when idle'`
  (fake timers); ContentEmbeddings `'the back-fill poll stops on unmount'` (today it leaks); IndexStatus
  `'a successful poll clears the error'` only if today's code does — otherwise keep today's behaviour and test that.
  Admin files keep their `api` imports (they stay in `TEMPORARY` until 3c).
- [ ] **Step 2: Run; fail.** `npx vitest run src/components/admin/OverviewDashboard.test.jsx src/components/admin/IndexStatusTab.test.jsx src/components/admin/EmbeddingActivityTab.test.jsx src/components/admin/ContentEmbeddingsTab.test.jsx src/components/admin/AdminDriftPage.test.jsx`
- [ ] **Step 3: Implement;** `setInterval`/`setTimeout` polling and their refs are deleted.
- [ ] **Step 4: Run; pass.**
- [ ] **Step 5: Commit** — `refactor(frontend): admin pollers use refetchInterval`.

### Task 10: Close-out (controller)

- [ ] `TEMPORARY` holds only work, admin and 3c files: `grep` it and confirm no 3a file remains.
- [ ] `cd wikantik-frontend && npx --no-install eslint . && npx --no-install vitest run --coverage` — all pass and
  coverage stays at or above its thresholds (lines 91, statements 89, functions 87, branches 80).
- [ ] CHANGELOG `[Unreleased]`: one entry for stage 3a (what moved, the mention badge now updates, the leaks and
  races fixed). Commit.
- [ ] `bin/agent-build.sh start s3a -- bin/run-tests.sh --all`; poll to SUCCESS.
- [ ] Fresh review of the 3a range (most capable model).
- [ ] Real-browser check (local Tomcat, `bin/redeploy.sh`): page view first paint with JavaScript off and on; a
  signed-in reload makes no duplicate `getPage`; sign out on a private page (no flash); search and load-more;
  hover previews before and after sign-out; mark a mention read and watch the badge; an admin poller. Compare the
  network request counts for a page view and the sidebar before (2.9.12 build) and after: not higher.
- [ ] Ask the owner for the exact version string; release, deploy and verify only then.
