# Web Vitals collection, Wikantik side (short design)

Date: 2026-12-09. Status: proposed.

## Intent

The owner wants to see how fast pages are in readers' browsers:

- broad behaviour as aggregated percentiles;
- a drilldown into any page that is slow;
- maximum transparency.

No "slow pages" rule is wanted. The analysis belongs to jakemon: a Web Vitals section on the "Site — wiki.wikantik.com" Grafana dashboard, specified in `~/source/jakemon/NewFeature.md`. Wikantik must:

- collect the data;
- keep it clean;
- make its own small summary honest.

## The defect

No vitals have ever been collected. Production `reader_engagement_daily` has 283 rows (2026-11-25 to 2026-12-09), and every `lcp_p75_ms`, `inp_p75_ms` and `cls_p75` value is NULL.

The served Umami tracker (`/analytics/script.js`) starts its performance collector only inside its auto-track setup. That setup runs only when `data-auto-track` is not `"false"`. `AnalyticsSettings.trackerTag` sets it to `"false"`, so `data-performance="true"` has no effect.

The back-office smoke test missed this because it posted a synthetic beacon instead of loading the tracker in a browser.

## Approaches considered

- **A. Grafana section in jakemon, Wikantik only collects (chosen as part of C).** Percentiles are computed from raw Umami samples over any time range. This is jakemon's job under SA-1.
- **B. Build the percentile and drilldown views into `/admin/insights`.** Rejected. True percentiles over arbitrary windows would need raw observation data copied into a product table, which SA-1 forbids for look-only data, and it would duplicate jakemon's dashboard.
- **C. A, plus an honest in-product summary (chosen).**

For collection specifically, there were two options:

- **Umami's own collector (chosen).** The suite's `analytics_page_vitals` view and jakemon read its columns.
- **The `web-vitals` library sending custom events.** Rejected. Those land in `event_data`, which the suite view doesn't read, and changing the view would mean changing another repository.

## Changes

1. **Tracker tag** (`AnalyticsSettings.trackerTag`, test in `SpaRoutingFilterAnalyticsTest`):
   - Remove `data-auto-track="false"`.
   - Add `data-auto-pageview="false"`, so the SPA keeps sending its own pageviews.
   - Add `data-exclude-search="true"`, so the tracker's own URL never carries a `/search` query. It also keeps the campaign-parameter strip (`replaceState`) from looking like a navigation, which would flush vitals early and lose LCP on every campaign landing.
   - Add `data-exclude-hash="true"`, so table-of-contents jumps don't count as navigations.
   - Add `data-before-send="__wikantikUmamiBeforeSend"`.

   The wrapper's own `track()` and `trackPageview()` calls already pass an explicit `url`, so pageviews still carry campaign parameters.
2. **Before-send hook** (`wikantik-frontend/src/analytics/umami.js`): a global function that drops `performance` payloads whose URL is not a tracked reader route (mirroring `isTrackedRoute`), and passes everything else unchanged. It never throws. Update the file's header comment, since the tracker now follows history.
3. **W4, `words` on `page-exit`:** the word count of the page's rendered article text, captured when the page loads and carried in the reader page context. *Builder's call:* count the rendered text, not the Markdown source.
4. **Honest admin summary:**
   - Store the vitals sample count that `UmamiViews.VitalsRow.samples` already reads and currently drops. This needs a migration adding `vitals_samples INTEGER NOT NULL DEFAULT 0` to `reader_engagement_daily`, DDL only.
   - Carry it through `ReaderReport`, `PageReaderStats`, `ReaderReportView`, `list_reader_engagement` and `ReaderEngagementPanel`.
   - Relabel the three columns "LCP p75 (mean of daily)" and so on, with a tooltip pointing to the Grafana section for true percentiles.
5. **Decision log:** a new `SA-<n>` in `SimpleAgilityDecisionLog`:
   - the wiki sends Umami performance beacons;
   - the URL rules (no query, no hash, reader routes only);
   - `page-exit.words`;
   - jakemon reads `website_event` vitals directly.

   Link it from `SimpleAgilityTelemetryContract`, and mark SA-41 W4 delivered on the coordination page.

## Verification

- Unit tests:
  - the tag attributes;
  - the hook: drops performance events on untracked routes, passes tracked ones, passes non-performance events, never throws;
  - `words` on `page-exit`;
  - the sample count through the store and report (a `PostgresTestDb` test).
- **A real-browser check**, which is the step the suite's smoke test lacked: load a reader page locally with the tracker, background the tab, and confirm a `type: "performance"` POST to `/analytics/api/send` with `lcp` set. Repeat on production after the deploy, then confirm the next nightly read-back fills `lcp_p75_ms` and `vitals_samples`.

## Non-goals

- A slow-pages rule.
- Percentile or drilldown views inside Wikantik.
- Any change to jakemon or backoffice.
