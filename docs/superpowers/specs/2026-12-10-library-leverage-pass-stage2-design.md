# Library leverage pass, stage 2 (design and task list)

Date: 2026-12-10. Stage 1 shipped as 2.9.10 (`2026-12-10-library-leverage-pass-design.md`). Stage 2 was set for
2026-12-22 by the repo's two-week rule (a version is taken only once it has been published for 14 days). The owner
waived the rule for this stage on 2026-12-10: "In this case, I want to take them now, and get this work done. Do
stage 2 right now." The waiver covers these two dependencies only, and is recorded in the dependency upgrade log.

## S1. TanStack Query for the admin resources

`@tanstack/react-query` 5.108.7 (published 2026-12-08), a new runtime dependency.

- One `QueryClient` for the app, provided in `main.jsx` inside `StrictMode`. Defaults chosen to keep today's
  behaviour: `retry: false` (an admin error shows at once, as now), `refetchOnWindowFocus: false` and `refetchOnReconnect: false`
  (local `setData` edits are not overwritten when the tab regains focus or the network returns). The cache is reset
  (`resetQueries`, not `clear`) whenever the signed-in identity changes, so admin data never outlives the person who
  fetched it and a page mounted in that same render still gets its data. `staleTime` stays 0 and `gcTime` the default 5 minutes, so
  returning to an admin page shows its last data at once and refreshes it in the background: the one visible gain.
- `useAdminResource` becomes a thin adapter over `useQuery`. New signature:
  `useAdminResource(queryKey, fetcher, { refetchShowsLoading })`. `queryKey` is an array that starts with a stable
  name for the resource (`['admin', 'users', ...]`) and includes what the old `deps` held. `fetcher` receives the
  `AbortSignal` TanStack passes (`queryFn: ({ signal }) => fetcher(signal)`).
- The returned shape is unchanged for every caller: `{ data, setData, loading, error, reload }`.
  - `loading` is true only while the current key has no data yet (`isPending`). A `reload()` is silent (data stays).
  - When the key changes, the previous key's data stays as `data` while the new key loads
    (`placeholderData: keepPreviousData`), as the old hook did. With `refetchShowsLoading`, `loading` is also true
    and `error` null during that load (`loading = isPending || (refetchShowsLoading && isPlaceholderData)`).
  - `error` is the thrown error's message as a string (an empty message stays empty), or `String(err)` for a non-error.
  - `setData(valueOrUpdater)` writes the query cache (`queryClient.setQueryData`).
  - `reload()` returns a promise that settles when the refetch does (`refetch()`), never rejects.
- All 14 callers in `components/admin/` move to the new signature. The hand-rolled abort, race and loading code in
  the hook is deleted; TanStack owns it.
- Tests: every test that renders a component using the hook gets a fresh `QueryClient` (retry off) per test, through
  one shared helper in `src/test/`. The hook's own tests are rewritten against the adapter, keeping one test per
  promise above.

Not in S1: `useApi` / `usePaginatedQuery` (PageView's server-seeded first paint and search), and the ~25 components
that fetch in their own `useEffect`. Those move later, a few screens at a time.

## S2. pac4j 6.7.1

`pac4j.version` 6.6.1 to 6.7.1 (SSO: OIDC and SAML in `com.wikantik.auth.sso`). Read the 6.7.0 and 6.7.1 release
notes; adapt any changed API; keep the transitive security pins in the root pom (Bouncy Castle, Jackson, Guava,
httpclient5) at or above what 6.7.1 brings. Tests: the SSO unit tests, then the `sso` IT module and the Authentik
`scim-fullloop` suite in the release gate.

## Verification

- `bin/run-tests.sh --all`; a fresh review of the stage 2 range.
- A real-browser check of two admin pages: first load, a save that reloads silently, leaving and returning (cached
  data shows at once), and a filter change on a page that sets `refetchShowsLoading`.
- Release and deploy only on the owner's version string.
