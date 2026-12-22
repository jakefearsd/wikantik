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
package com.wikantik.insights.readers;

import com.wikantik.jdbc.Jdbc;

import java.sql.Date;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Ranks pages by reader engagement over a trailing window of {@code reader_engagement_daily}, for the
 * Featured plugin. Returns canonical ids, best first.
 *
 * <p>Window: {@code today - days < day <= today}, where today is {@code LocalDate.now(clock)} in UTC. The
 * site row ({@code canonical_id = ''}) is excluded, only ids with {@code SUM(visitors) >= minVisitors}
 * qualify, and ties break by {@code canonical_id} ascending.
 *
 * <p>Scores:
 * <ul>
 *   <li>{@code visitors}: {@code SUM(visitors)}.</li>
 *   <li>{@code reading}: {@code SUM(visitors) * (1 + LEAST(active, 300) / 60.0)
 *       * (1 + actions / GREATEST(SUM(views), 1))}, where {@code active} is the views-weighted mean of
 *       {@code active_median_s} (NULL counted as 0) and {@code actions} is
 *       {@code SUM(exits_scroll75 + wikilink_clicks + code_copies + toc_clicks + diagram_interacts)}.
 *       This rewards reading time and continued clicks over landings.</li>
 * </ul>
 */
public final class EngagementRanking {

    private static final String SQL_PREFIX = """
        SELECT canonical_id
          FROM reader_engagement_daily
         WHERE site_host = ? AND day > ? AND day <= ? AND canonical_id <> ''
         GROUP BY canonical_id
        HAVING SUM(visitors) >= ?
         ORDER BY\s""";

    private static final String SQL_SUFFIX = ", canonical_id ASC LIMIT ?";

    private static final String ORDER_VISITORS = "SUM(visitors) DESC";

    private static final String ORDER_READING = """
        SUM(visitors)
          * (1 + LEAST(SUM(views * COALESCE(active_median_s, 0)) / GREATEST(SUM(views), 1), 300) / 60.0)
          * (1 + SUM(exits_scroll75 + wikilink_clicks + code_copies + toc_clicks + diagram_interacts)
                 / GREATEST(SUM(views), 1)::numeric) DESC""";

    private final Jdbc jdbc;
    private final Clock clock;

    public EngagementRanking( final Jdbc jdbc, final Clock clock ) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * @param days        window length in days, today (UTC) included
     * @param metric      {@code "reading"} or {@code "visitors"}; anything else throws
     *                    {@link IllegalArgumentException}
     * @param minVisitors least total visitors over the window for a page to qualify
     * @param limit       most ids returned
     * @return canonical ids, best first
     */
    public List< String > rank( final String siteHost, final int days, final String metric,
                                final int minVisitors, final int limit ) {
        final String order = switch ( metric == null ? "" : metric ) {
            case "reading" -> ORDER_READING;
            case "visitors" -> ORDER_VISITORS;
            default -> throw new IllegalArgumentException( "Unknown engagement metric: " + metric );
        };
        final LocalDate today = LocalDate.now( clock.withZone( ZoneOffset.UTC ) );
        final LocalDate after = today.minusDays( days );
        try {
            return jdbc.query( SQL_PREFIX + order + SQL_SUFFIX, ps -> {
                ps.setString( 1, siteHost );
                ps.setDate( 2, Date.valueOf( after ) );
                ps.setDate( 3, Date.valueOf( today ) );
                ps.setInt( 4, minVisitors );
                ps.setInt( 5, limit );
            }, rs -> rs.getString( "canonical_id" ) );
        } catch ( final SQLException e ) {
            throw new IllegalStateException( "Could not rank reader engagement: " + e.getMessage(), e );
        }
    }
}
