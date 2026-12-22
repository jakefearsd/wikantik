/*
    Licensed to the Apache Software Foundation (ASF) under one
    or more contributor license agreements.  See the NOTICE file
    distributed with this work for additional information
    regarding copyright ownership.  The ASF licenses this file
    to you under the Apache License, Version 2.0 (the
    "License"); you may not use this file except in compliance
    with the License.  You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing,
    software distributed under the License is distributed on an
    "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
    KIND, either express or implied.  See the License for the
    specific language governing permissions and limitations
    under the License.
 */
package com.wikantik.insights;

import java.time.LocalDate;

/**
 * One row of {@code search_visibility_snapshot}, keyed by (snapshotDate, engine, siteHost, pagePath,
 * queryText). Three shapes share the key, told apart by which of {@code pagePath} and
 * {@code queryText} is blank:
 * <ul>
 *   <li><strong>page rollup</strong> ({@code queryText = ""}): the engine's totals for one page. This
 *       is the authoritative page total; the others break the same impressions down by query, so adding
 *       them to it would count them twice.</li>
 *   <li><strong>query</strong> ({@code pagePath = ""}): totals for one query across the site.</li>
 *   <li><strong>query_page</strong> (both set): one query as it reached one page.</li>
 * </ul>
 * Every row is already a trailing {@code windowDays}-day aggregate stamped with the window's end date
 * ({@code snapshotDate}), so rows of different dates overlap and must never be summed.
 */
public record VisibilityRow(
        LocalDate snapshotDate,
        int windowDays,
        String engine,
        String siteHost,
        String pagePath,
        String queryText,
        int impressions,
        int clicks,
        Double position ) {

    /**
     * The reporting window a snapshot was taken over: the date the snapshot was taken, and the
     * trailing number of days it aggregates (e.g. a Search-Console-style 28-day rolling window).
     * Grouped because every {@link #of} caller derives both from the same snapshot document and
     * passes them together.
     *
     * @param snapshotDate the snapshot date
     * @param windowDays   the reporting window in days
     */
    public record SnapshotWindow( LocalDate snapshotDate, int windowDays ) {}

    /**
     * Factory method that creates a new VisibilityRow, or returns null if engine or siteHost
     * is null or blank. Guards the allowlist contract at the type boundary.
     *
     * @param window       the snapshot date and reporting window in days
     * @param engine       the search engine name; must not be blank
     * @param siteHost     the site host; must not be blank
     * @param pagePath     the page path
     * @param queryText    the query text
     * @param impressions  the number of impressions
     * @param clicks       the number of clicks
     * @param position     the average position (may be null)
     * @return a new VisibilityRow, or null if engine or siteHost is blank
     */
    public static VisibilityRow of( final SnapshotWindow window,
                                    final String engine, final String siteHost,
                                    final String pagePath, final String queryText,
                                    final int impressions, final int clicks,
                                    final Double position ) {
        if ( engine == null || engine.isBlank() || siteHost == null || siteHost.isBlank() ) {
            return null;
        }
        return new VisibilityRow( window.snapshotDate(), window.windowDays(), engine, siteHost,
                pagePath, queryText, impressions, clicks, position );
    }
}
