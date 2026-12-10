# Library leverage pass, stage 1 (design and task list)

Date: 2026-12-10. The owner chose approach A on 2026-12-10: "A, use subagents, and carry it out now without stopping."

## Intent

Make the design simpler by using what the JDK (Java 25), our existing libraries and the browser already provide, instead of code we maintain. Be aggressive, but do not ship a broken system. Research on 2026-12-09 found that newer library *versions* bring almost no design gain, because the stack is at or next to the latest release. The gains come from adopting features we already have.

## Approaches considered

- **A. Two stages (chosen).**
  - Stage 1, now: the backend cleanup, the JSON fixes, test waits, the Jena bump and the native `<dialog>`.
  - Stage 2, after 2026-12-22: TanStack Query (a new dependency, which meets the two-week rule only then), migrated a few screens at a time, plus pac4j 6.7.x.
- **B. Everything at once after 2026-12-22.** Rejected: nothing would ship for two weeks.
- **C. Backend and tests only.** Rejected: it leaves the frontend's hand-written data loading and modal plumbing in place.

## Stage 1 work items

Each task is TDD (pin current behaviour with a test before changing code) and leaves no empty catch blocks.

- **T1. One rate limiter.**
  - Delete `wikantik-tools/.../ToolsRateLimiter.java`. Its callers use the Caffeine-based `SlidingWindowRateLimiter` (`wikantik-http/.../ratelimit/`), moved to `wikantik-mcp-core` if `wikantik-tools` cannot reach `wikantik-http`.
  - **Call:** use the http version's semantics (`retryAfterMs` does not create a bucket, and idle buckets expire). The idle expiry becomes configurable by constructor so the tools filter keeps its 60 s.
  - Port `ToolsRateLimiterTest` to the shared class's `Ticker` seam.
- **T2. wikantik-util cleanups.**
  - **Delete `ByteUtils`** and its test (no callers).
  - **Replace `TimedCounterList`** (only user: `DefaultAuthenticationManager` login throttle) with a Caffeine-backed per-login structure.
    - **Call:** keep today's semantics exactly. Each failed attempt expires on its own (a sliding count), and the delay computed from the count is unchanged. Pin them with tests first.
    - Delete `TimedCounterList` and its test.
  - **`TextUtil.replaceString`:** inline `String.replace` at the callers. Guard the one caller where `src` can be empty (`DefaultPageRenamer`) so it keeps returning the original. Delete the helper.
  - **`TextUtil.toHexString`:** use `HexFormat.of().withUpperCase()` at its one caller (`PageAttributeStore`). Delete the helper.
- **T3. Main and REST leftovers.**
  - **`HexFormat`:** replaces the `String.format("%02x")` loops in `BundleMetricsCalculator`, `DefaultBundleAssemblyService`, `ApiKeyService`, `PlantUmlService` and `SpaCacheHeaders`. The output must stay byte-identical, so pin it with tests.
  - **Caffeine:** `SectionAnchorCache` moves to a Caffeine bounded cache. If a test asserts strict LRU order, rewrite it to assert boundedness, not eviction order. Check `CollabDraft.buckets` first, and convert it only if its compute-under-lock semantics survive.
  - **`ScopedValue`:** `CallerIdentity` (wikantik-admin-mcp) moves from `ThreadLocal` to `ScopedValue` (final in Java 25). The warning sinks stay as they are.
  - **JSON through Gson:** `AuditEventListener.mapRename` and `PingSearchEnginesTool`'s IndexNow body. Each gets a test with a control character, quote and backslash in a page name or URL that fails today.
- **T5. Native `<dialog>` for `components/ui/Modal.jsx`.**
  - Use `showModal()` for the focus trap, inert background, Esc and top layer. Delete `useFocusTrap` and `useScrollLock` if nothing else uses them; otherwise keep the ones still used.
  - The 13 Modal users keep the same API, and a backdrop click still closes.
  - **Check:** anything that must sit above a modal (CodeMirror tooltips, menus, toasts) still appears. In the top layer, a portal outside the dialog is hidden behind it.
- **T6. Jena 6.2.0 to 6.3.0** (2026-11-17; brings libthrift 0.25.0).
  - Prove TDB2 with `Tdb2SmokeTest` and the ontology tests, and record the result.
  - Correct the stale "libthrift held at 0.23.0" note in `docs/developer/dependency-upgrade-log.md`: no pom pins it, and 0.24.0 has run with Jena 6.2.0 in production.
- **T4 (second wave, after T1–T3 land). Awaitility for test waits.**
  - Convert `Thread.sleep` in unit tests where the sleep waits for an asynchronous condition and an assertion follows, to `await().atMost(…).until…`.
  - Leave a sleep that deliberately advances wall-clock time (timestamps, TTL expiry without a ticker seam). Add a one-line comment saying why it stays.
  - Never lengthen a test's worst case.

## Not in stage 1

- TanStack Query and pac4j 6.7.x (stage 2, from 2026-12-22).
- React Router 8, React 19 `<title>`, the React Compiler, a retry library, a mass `Math.clamp` or `getFirst`/`getLast` sweep, and the warning-sink `ScopedValue` conversion.

## Verification

- Each task's own module tests.
- On the integrated `main`: `bin/run-tests.sh --all`.
- A fresh reviewer reads the whole range.
- A browser check of a modal: open one, press Tab, press Esc, click the backdrop, and check that the editor's pop-ups appear above it.
- Release and deploy only on the owner's version string.
