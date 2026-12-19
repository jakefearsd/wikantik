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

import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.SqlBinder;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Reads retrieval-query demand, aggregated per query text. Held by {@link JdbcInsightsStore}.
 */
final class JdbcDemandStore {

    private static final Logger LOG = LogManager.getLogger( JdbcDemandStore.class );

    // One pass over the window's rows, grouped in SQL: 596k rows per 10 minutes under load became a few thousand
    // result rows. The coverage mode is the most frequent non-null value, ties broken alphabetically (COLLATE "C" is
    // String.compareTo for these ASCII labels); the average is rounded in Java from SUM and COUNT, as it always was.
    // The CTE is referenced twice, so PostgreSQL materialises it and scans retrieval_query_log once.
    private static final String DEMAND_ROWS_SQL = """
        WITH base AS (
            SELECT query_text, session_hash, result_count, coverage
            FROM retrieval_query_log
            WHERE created_at >= ?
        ),
        agg AS (
            SELECT query_text,
                   COUNT(*)                     AS occurrences,
                   COUNT(DISTINCT session_hash) AS distinct_sessions,
                   COALESCE(SUM(result_count), 0)::bigint AS result_count_sum,
                   COUNT(result_count)          AS result_count_count
            FROM base
            GROUP BY query_text
        ),
        top_coverage AS (
            SELECT DISTINCT ON (query_text) query_text, coverage
            FROM (
                SELECT query_text, coverage, COUNT(*) AS n
                FROM base
                WHERE coverage IS NOT NULL
                GROUP BY query_text, coverage
            ) per_value
            ORDER BY query_text, n DESC, coverage COLLATE "C" ASC
        )
        SELECT agg.query_text, agg.occurrences, agg.distinct_sessions,
               agg.result_count_sum, agg.result_count_count, top_coverage.coverage
        FROM agg
        LEFT JOIN top_coverage ON top_coverage.query_text = agg.query_text
        ORDER BY agg.query_text
        """;

    private final Jdbc jdbc;

    JdbcDemandStore( final Jdbc jdbc ) {
        this.jdbc = jdbc;
    }

    List<DemandRow> demandRows( final int sinceDays ) {
        final Instant cutoff = Instant.now().minus( sinceDays, ChronoUnit.DAYS );
        try {
            return jdbc.query( DEMAND_ROWS_SQL, ps -> ps.setTimestamp( 1, Timestamp.from( cutoff ) ), rs -> {
                final long sum = rs.getLong( "result_count_sum" );
                final long count = rs.getLong( "result_count_count" );
                final int avgResultCount = count == 0 ? 0 : (int) Math.round( (double) sum / count );
                return new DemandRow( rs.getString( "query_text" ), rs.getString( "coverage" ), avgResultCount,
                        rs.getInt( "occurrences" ), rs.getInt( "distinct_sessions" ) );
            } );
        } catch ( final SQLException e ) {
            LOG.warn( "Failed to read demand rows for the last {} days: {}",
                    sinceDays, e.getMessage(), e );
            throw new IllegalStateException( "demand rows query failed", e );
        }
    }
}
