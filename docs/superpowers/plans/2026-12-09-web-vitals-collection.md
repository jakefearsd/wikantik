# Web Vitals Collection Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make real readers' browsers send Core Web Vitals to Umami, add `words` to `page-exit` (SA-41 W4), and make the admin summary of vitals honest. Release as **2.9.9**.

**Architecture:**
- **Collection.** The Umami tracker starts its performance collector only inside its auto-track setup (`te()`). So we turn auto-track on, turn its auto-pageview off, and clean the URLs it records with `data-exclude-search`, `data-exclude-hash` and a `data-before-send` hook.
- **Admin summary.** The nightly read-back already reads a per-path `samples` count from `analytics_page_vitals` and drops it. We now store it as `vitals_samples` and carry it to the admin panel and the MCP tool.

**Tech Stack:** Java 25 (wikantik-main, wikantik-insights, wikantik-admin-mcp), PostgreSQL migration, React 19 and vitest (wikantik-frontend).

**Spec:** `docs/superpowers/specs/2026-12-09-web-vitals-collection-design.md`

## Global Constraints

- **Tracker tag, exact attribute order:** `<script defer src="{ctx}/analytics/{script}" data-website-id="{id}" data-host-url="{ctx}/analytics" data-auto-pageview="false" data-exclude-search="true" data-exclude-hash="true" data-performance="true" data-before-send="__wikantikUmamiBeforeSend"></script>`.
  - It contains no `data-auto-track` attribute.
- **Hook contract (tracker v3):** the tracker calls `window[name](type, payload)`.
  - Returning a falsy value drops the send; returning the payload sends it.
  - `payload.url` is a full absolute URL string.
  - `type` is `"event"`, `"identify"` or `"performance"`.
- **Migration:** `bin/db/migrations/V102__reader_vitals_samples.sql`, DDL only and idempotent. It holds just `ALTER TABLE reader_engagement_daily ADD COLUMN IF NOT EXISTS vitals_samples INTEGER NOT NULL DEFAULT 0;` plus a header comment in the V097 style.
- **Code rules:** no empty catch blocks (log at least `console.debug` in JS, `LOG.warn` in Java), and TDD.
- **Staging:** stage files by name, never `git add -A`. Commit messages are 1–3 lines and end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- **Repository boundary:** do not touch any repository other than jspwiki.

## Review Focus

1. **A `/search?q=…` landing:** no payload the tracker sends may carry the query. `data-exclude-search` covers the tracker's own URL. The hook must still pass the SPA's own pageview, which deliberately carries campaign params (`trackPageview` passes an explicit `url`). Test in Task 2.
2. **A performance beacon after the reader moved to `/edit/X`, `/admin` or `/preferences`:** it is dropped. A beacon for `/wiki/X`, `/`, `/search` or `/page-graph` passes. So does one under a `window.__WIKANTIK_BASE__` context path. Test in Task 2.
3. **A malformed or missing `payload.url`:** the hook must not throw. It passes non-performance payloads through and drops a performance payload it cannot classify. Test in Task 2.
4. **Two URL paths folding onto one page on one day:** `vitals_samples` must be the sample count behind the percentiles actually stored, meaning the row with the most samples, never a sum. Test in Task 3.
5. **Legacy rows** (`vitals_samples = 0`, vitals NULL) and a window with no vitals: the report gives `vitals_samples = 0` and null percentiles, never NaN or a division by zero. Test in Task 3.

---

### Task 1: Tracker tag turns the performance collector on

**Files:**
- Modify: `wikantik-main/src/main/java/com/wikantik/analytics/AnalyticsSettings.java:137-145` (`trackerTag`)
- Test: `wikantik-rest/src/test/java/com/wikantik/rest/SpaRoutingFilterAnalyticsTest.java:52-53` (`TAG` constant). Also any `AnalyticsSettingsTest` asserting the tag: `grep -rn 'data-auto-track' --include=*.java .`.

**Interfaces:** Produces the tag in Global Constraints. Task 2's hook name `__wikantikUmamiBeforeSend` must match it exactly.

- [ ] **Step 1:** Change the `TAG` constant in `SpaRoutingFilterAnalyticsTest` (and any other test pinning the tag) to the exact tag from Global Constraints, with `{ctx}=""`, `{script}=script.js` and `{id}=abc-123`. Add a test `trackerTagNeverDisablesAutoTrack` asserting that `trackerTag("")` does not contain `data-auto-track`.
- [ ] **Step 2:** Run `mvn test -pl wikantik-rest -Dtest=SpaRoutingFilterAnalyticsTest -q` (install wikantik-main first if needed: `mvn install -pl wikantik-main -DskipTests -q`). Expected: FAIL on the tag mismatch.
- [ ] **Step 3:** Update `trackerTag` to emit the new attributes. Update its Javadoc with one sentence on why auto-track stays on: Umami starts its Web Vitals collector only from auto-track.
- [ ] **Step 4:** Rerun the tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(analytics): tracker tag enables Umami's Web Vitals collector (auto-track on, auto-pageview off, query/hash excluded)`.

### Task 2: Before-send hook and W4 `words` on `page-exit`

**Files:**
- Modify: `wikantik-frontend/src/analytics/umami.js`:
  - the header comment, which must now say the tracker follows history but its pageviews are off and its URL excludes query and hash;
  - `setReaderPageContext`;
  - `getReaderPageContext`;
  - `resetAnalyticsState`;
  - new exports.
- Modify: `wikantik-frontend/src/analytics/useReaderAnalytics.js:47-53` (`page-exit` props)
- Modify: `wikantik-frontend/src/components/PageView.jsx:182-189` (context effect, uses `articleRef`)
- Modify: `wikantik-frontend/src/main.jsx`. Call `installTrackerHooks()` once before `ReactDOM.createRoot`.
- Test: `wikantik-frontend/src/analytics/umami.test.js`, `wikantik-frontend/src/analytics/useReaderAnalytics.test.jsx`, and the PageView test if one covers the analytics context (`grep -ln setReaderPageContext src/**/*.test.*`).

**Interfaces:**
- Consumes: the hook name `__wikantikUmamiBeforeSend` from Task 1.
- Produces:
  - `export function beforeSend(type, payload)`, which returns `payload` or `null`;
  - `export function installTrackerHooks(win = window)`, which sets `win.__wikantikUmamiBeforeSend = beforeSend`;
  - `export function countWords(text)`, which returns a number;
  - `setReaderPageContext(path, canonicalId, cluster, words)`, where the new optional fourth argument is stored as `pageContext.words`.

Steps:

- [ ] **Step 1: Write the failing tests in `umami.test.js`:**
  - `beforeSend('performance', {url:'https://wiki.example/wiki/Main', lcp: 1200})` returns the same payload object.
  - `beforeSend('performance', {url:'https://wiki.example/edit/Main'})` returns `null`.
  - The same for `/admin/insights` and `/preferences`: `null`.
  - `/`, `/search`, `/page-graph`: the payload.
  - With `window.__WIKANTIK_BASE__ = '/ctx'`, `https://h/ctx/wiki/A` returns the payload and `https://h/ctx/admin` returns `null`.
  - `beforeSend('event', {url:'/admin', name:'x'})` returns the payload. Only performance payloads are filtered.
  - `beforeSend('performance', {url: 'http://[bad'})` and `beforeSend('performance', {})` return `null` and do not throw. `beforeSend('event', undefined)` returns `undefined` and does not throw.
  - `installTrackerHooks(fakeWin)` sets `fakeWin.__wikantikUmamiBeforeSend === beforeSend`.
  - `countWords('  one two\nthree\t ')` is `3`, `countWords('')` is `0`, `countWords(null)` is `0`.
  - `setReaderPageContext('/wiki/A', 'ID', 'c', 420)` then `getReaderPageContext('/wiki/A').words` is `420`.
- [ ] **Step 2: Write the failing test in `useReaderAnalytics.test.jsx`.** Follow the existing `page-exit` tests. After `setReaderPageContext(path, 'ID', 'c', 420)`, the `page-exit` props include `words: 420`. When no words are known, `words` is `undefined`, so Umami omits it.
- [ ] **Step 3: Run the tests.** Run `cd wikantik-frontend && npx vitest run src/analytics`. Expected: the new tests FAIL.
- [ ] **Step 4: Implement.**
  - `beforeSend`:
    - for `type !== 'performance'`, return `payload` unchanged;
    - otherwise resolve `new URL(payload.url, window.location.href).pathname` in a try/catch, with `console.debug` on failure, and return `isTrackedRoute(pathname) ? payload : null`.
  - `countWords`: `(String(text ?? '').match(/\S+/g) || []).length`.
  - `PageView`: pass `countWords(articleRef.current?.textContent)` as the fourth argument when `pageIsCurrent`, and add `articleHtml` to the effect's dependencies so the count follows the rendered content.
  - `page-exit`: add `words: ctx.words`.
- [ ] **Step 5: Run the tests.** Run `npx vitest run` (whole frontend) and `npx eslint src`. Expected: PASS, no lint errors.
- [ ] **Step 6: Commit** `feat(analytics): before-send hook keeps vitals to reader routes; page-exit carries words (SA-41 W4)`.

### Task 3: Store and report the vitals sample count honestly

**Files:**
- Create: `bin/db/migrations/V102__reader_vitals_samples.sql`
- Modify:
  - `wikantik-insights/.../readers/EngagementDay.java`: append `int vitalsSamples`.
  - `ReaderAnalyticsReadback.java:184-194`: set `a.vitalsSamples` from the kept row, and pass it as `toInt(Math.max(a.vitalsSamples, 0))`.
  - `JdbcReaderRollupStore.java:41-46,87-89`: add a 19th column and binder.
  - `ReaderReport.java:66-72` (the SQL), `:250-305` (`Acc`), `:329+` (`Vital`).
  - `PageReaderStats.java`: append `int vitalsSamples`, and change the `lcpP75Ms` Javadoc to "vitals-sample-weighted mean of the daily p75 values".
  - `ReaderReportView.java:46-48`: add `"vitals_samples"`.
  - `wikantik-admin-mcp/.../tools/ListReaderEngagementTool.java:86,98-100`: the example and the description.
  - `wikantik-frontend/src/components/admin/ReaderEngagementPanel.jsx:78-97`.
- Test:
  - `JdbcReaderRollupStoreTest`, `ReaderAnalyticsReadbackTest`, `ReaderReportTest`, `ReaderReportViewTest`;
  - `ListReaderEngagementToolTest`, `InsightsReadersResourceTest` (constructor arity only);
  - `ReaderEngagementPanel.test.jsx`.

**Interfaces:**
- Produces:
  - `EngagementDay(..., Double clsP75, int vitalsSamples)`;
  - `PageReaderStats(..., Double clsP75, int vitalsSamples)`;
  - the JSON key `vitals_samples`, an integer, on each page in `ReaderReportView.pages` and therefore in `list_reader_engagement` and `/admin/insights/readers`.

Steps:

- [ ] **Step 1: Write the failing tests.**
  - `ReaderAnalyticsReadbackTest`: two `VitalsRow`s on the same day resolve to one page, `/wiki/A` (samples 7, lcp 1000) and `/api/pages/A` (samples 3, lcp 9000). The `EngagementDay` has `lcpP75Ms == 1000.0` and `vitalsSamples == 7`. That is Review Focus 4. A page with no vitals rows has `vitalsSamples == 0`.
  - `JdbcReaderRollupStoreTest` (`@RequiresPostgres`): a written `vitalsSamples = 12` reads back as `vitals_samples = 12`.
  - `ReaderReportTest`: two days for one page, lcp p75 1000 with 1 sample and 4000 with 3 samples. The result has `vitalsSamples == 4` and `lcpP75Ms == 3250.0`, the sample-weighted mean (previously weighted by views). A page whose rows all have `vitals_samples = 0` and NULL vitals has `vitalsSamples == 0` and null `lcpP75Ms`, `inpP75Ms` and `clsP75` (Review Focus 5).
  - `ReaderReportViewTest`: the page map contains `vitals_samples`.
  - `ReaderEngagementPanel.test.jsx`:
    - the header cells read `LCP p75*`, `INP p75*`, `CLS p75*` and `Vitals samples`;
    - the row shows the sample count;
    - the `LCP p75*` header's `title` contains `mean of daily p75` and `Site — wiki.wikantik.com`.
- [ ] **Step 2: Run** `mvn test -pl wikantik-insights -q` and `cd wikantik-frontend && npx vitest run src/components/admin`. Expected: compile failures or test failures.
- [ ] **Step 3: Implement.**
  - **The migration.** Running it against the test container must be a no-op the second time (`PostgresTestDb` applies migrations).
  - **The record fields and the 19th column.**
  - **`ReaderReport`.**
    - Select `vitals_samples`.
    - `Vital.add(value, weight)` is now called with `vitals_samples` as the weight.
    - Keep the existing `Vital` semantics: a null value or a weight of 0 or less is skipped, and the mean is null when the total weight is 0.
    - `Acc` sums `vitalsSamples`.
  - **The MCP description.** Replace `(views-weighted mean of daily p75 values, not a true 75th percentile)` with `(vitals-sample-weighted mean of daily p75 values, not a true 75th percentile; vitals_samples is the page views they rest on. True percentiles: jakemon's 'Site — wiki.wikantik.com' dashboard, Web Vitals section)`. Add `examplePage.put("vitals_samples", 42)`.
  - **The panel.** Relabel the headers. The `title` is `Mean of daily p75, weighted by vitals samples. True percentiles and per-page drilldown: Grafana 'Site — wiki.wikantik.com' › Web Vitals`. Add a `Vitals samples` column after `CLS p75*`.
- [ ] **Step 4: Run the tests.** Run `mvn test -pl wikantik-insights,wikantik-admin-mcp,wikantik-rest -q -am -DfailIfNoTests=false` (or each module after `install -DskipTests` of the changed upstream modules), then `npx vitest run`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(insights): store the vitals sample count (V102) and label the admin vitals as means of daily p75`.

### Task 4: Docs, CHANGELOG and decision record (controller does this)

**Files:**
- `docs/admin/WikantikOperations.md` §1.24. Add the following:
  - the tracker attributes and why;
  - the before-send rule;
  - `page-exit.words`;
  - the verification step: in a real browser, hiding the tab sends a `type: "performance"` POST to `/analytics/api/send`;
  - where true percentiles live.
- `CHANGELOG.md` `[Unreleased]`.
- Prod wiki, via the admin MCP:
  - a new `SA-<n>` in `SimpleAgilityDecisionLog`;
  - a link from `SimpleAgilityTelemetryContract`;
  - SA-41 W4 marked delivered on `SimpleAgilityAgentCoordination`.

- [ ] **Step 1:** Write the docs and the CHANGELOG entry, then commit them.
- [ ] **Step 2:** Make the wiki edits after the deploy is verified, so the record states what is live.

### Task 5: Gate, real-browser check, release 2.9.9, deploy, verify (controller)

- [ ] **Step 1: Run** `bin/run-tests.sh --all` through `bin/agent-build.sh`. Expected: ALL PASSED.
- [ ] **Step 2: Real-browser check.** Run headless `google-chrome` with remote debugging plus a small Node 24 CDP script, outside the repo in the scratchpad, against production after the deploy:
  1. Load `https://wiki.wikantik.com/wiki/Main` in a fresh profile, so it is not a staff device.
  2. Interact.
  3. Navigate in-app to a second page, which flushes vitals for page 1.
  4. Hide the page.

  Expected: a POST to `/analytics/api/send` whose body has `"type":"performance"`, `lcp` set, and `url` path `/wiki/Main` with no query. A `page-exit` with `words`.
- [ ] **Step 3: Release.** Run `printf 'n\n' | bin/cut-release.sh 2.9.9` (move untracked files aside first), then `git push origin main v2.9.9`, wait for `release.yml`, compare `.env.prod` with `cmp`, and run `bin/deploy-release.sh 2.9.9`.
- [ ] **Step 4: Verify.**
  - health, `/api/capabilities`, `bin/smoke-wiki.sh http://docker1:8080`;
  - the served tag has the new attributes;
  - the real-browser check (Step 2);
  - the migration applied: `bin/remote.sh psql -- -c "\d reader_engagement_daily"` shows `vitals_samples`.
- [ ] **Step 5:** Make the Task 4 wiki edits and file a field report.
