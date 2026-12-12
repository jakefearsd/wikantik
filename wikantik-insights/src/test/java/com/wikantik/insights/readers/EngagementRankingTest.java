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
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@RequiresPostgres
class EngagementRankingTest {

    private static final String HOST = "wiki.example.com";
    private static final LocalDate TODAY = LocalDate.of( 2026, 12, 12 );

    private DataSource ds;
    private EngagementRanking ranking;

    @BeforeEach
    void setUp() {
        ds = PostgresTestDb.createDataSource();
        PostgresTestDb.truncate( "reader_engagement_daily" );
        final Clock clock = Clock.fixed( Instant.parse( "2026-12-12T10:00:00Z" ), ZoneOffset.UTC );
        ranking = new EngagementRanking( Jdbc.unguarded( ds ), clock );
    }

    private void row( final String host, final LocalDate day, final String id, final int views,
                      final int visitors, final Double activeS, final int actions ) throws Exception {
        try ( Connection c = ds.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO reader_engagement_daily (day, site_host, canonical_id, views, visitors, "
                + "active_median_s, exits_scroll75) VALUES (?,?,?,?,?,?,?)" ) ) {
            ps.setDate( 1, java.sql.Date.valueOf( day ) );
            ps.setString( 2, host );
            ps.setString( 3, id );
            ps.setInt( 4, views );
            ps.setInt( 5, visitors );
            if ( activeS == null ) {
                ps.setNull( 6, java.sql.Types.NUMERIC );
            } else {
                ps.setDouble( 6, activeS );
            }
            ps.setInt( 7, actions );
            ps.executeUpdate();
        }
    }

    @Test
    void readingRanksALongReadAboveABounce() throws Exception {
        row( HOST, TODAY, "A", 20, 20, 240.0, 15 );
        row( HOST, TODAY, "B", 30, 30, 5.0, 0 );
        assertEquals( List.of( "A", "B" ), ranking.rank( HOST, 28, "reading", 3, 10 ) );
        assertEquals( List.of( "B", "A" ), ranking.rank( HOST, 28, "visitors", 3, 10 ) );
    }

    @Test
    void theFloorAndTheWindowApply() throws Exception {
        row( HOST, TODAY, "A", 10, 10, 30.0, 0 );
        row( HOST, TODAY, "C", 2, 2, 30.0, 0 );
        row( HOST, TODAY.minusDays( 40 ), "D", 50, 50, 30.0, 0 );
        row( HOST, TODAY, "", 500, 500, 30.0, 0 );
        assertEquals( List.of( "A" ), ranking.rank( HOST, 28, "visitors", 3, 10 ) );
        assertEquals( List.of( "A" ), ranking.rank( HOST, 28, "reading", 3, 10 ) );
    }

    @Test
    void windowEdgesAreExclusiveOldInclusiveToday() throws Exception {
        row( HOST, TODAY.minusDays( 28 ), "OLD", 10, 10, null, 0 );
        row( HOST, TODAY.minusDays( 27 ), "EDGE", 10, 10, null, 0 );
        row( HOST, TODAY.plusDays( 1 ), "FUTURE", 10, 10, null, 0 );
        assertEquals( List.of( "EDGE" ), ranking.rank( HOST, 28, "visitors", 3, 10 ) );
    }

    @Test
    void anotherSiteHostIsIgnored() throws Exception {
        row( HOST, TODAY, "A", 10, 10, null, 0 );
        row( "other.example.com", TODAY, "Z", 99, 99, null, 0 );
        assertEquals( List.of( "A" ), ranking.rank( HOST, 28, "reading", 3, 10 ) );
    }

    @Test
    void limitTruncatesAndTiesBreakById() throws Exception {
        row( HOST, TODAY, "C", 5, 5, null, 0 );
        row( HOST, TODAY, "A", 5, 5, null, 0 );
        row( HOST, TODAY, "B", 5, 5, null, 0 );
        assertEquals( List.of( "A", "B" ), ranking.rank( HOST, 28, "visitors", 3, 2 ) );
    }

    @Test
    void unknownMetricIsRejected() {
        assertThrows( IllegalArgumentException.class, () -> ranking.rank( HOST, 28, "bogus", 3, 10 ) );
    }
}
