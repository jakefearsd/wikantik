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

import com.wikantik.jdbc.guard.GuardedDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JdbcInsightsStoreSharedTest {

    private final DataSource raw = mock( DataSource.class );

    /** Lease mode: every JNDI lookup is a new wrapper (no equals/hashCode) over the same raw pool. */
    private DataSource lookup() {
        final com.wikantik.jdbc.guard.WriteGuard guard = mock( com.wikantik.jdbc.guard.WriteGuard.class );
        org.mockito.Mockito.when( guard.isOpen() ).thenReturn( true );
        return new GuardedDataSource( raw, guard );
    }

    @AfterEach
    void cleanUp() {
        JdbcInsightsStore.release( raw );
        JdbcInsightsStore.open( raw );
        JdbcInsightsStore.release( raw );
        JdbcInsightsStore.open( raw );
    }

    @Test
    void sharedIsOnePerDataSourceAndReleaseDropsItSoNothingIsRetained() {
        final int before = JdbcInsightsStore.sharedCount();
        final JdbcInsightsStore first = JdbcInsightsStore.shared( raw );
        assertSame( first, JdbcInsightsStore.shared( raw ) );
        assertEquals( before + 1, JdbcInsightsStore.sharedCount() );

        JdbcInsightsStore.release( raw );
        assertEquals( before, JdbcInsightsStore.sharedCount(), "the registry no longer holds the old store" );

        JdbcInsightsStore.open( raw );   // engine restart
        assertNotSame( first, JdbcInsightsStore.shared( raw ), "a restarted engine gets a fresh store and memo" );
    }

    @Test
    void twoWrappersOverOneRawPoolShareOneStore() {
        assertSame( JdbcInsightsStore.shared( lookup() ), JdbcInsightsStore.shared( lookup() ) );
        assertSame( JdbcInsightsStore.shared( lookup() ), JdbcInsightsStore.shared( raw ) );
    }

    @Test
    void manyLookupsLeaveOneRegistryEntry() {
        final int before = JdbcInsightsStore.sharedCount();
        for ( int i = 0; i < 50; i++ ) {
            JdbcInsightsStore.shared( lookup() );
        }
        assertEquals( before + 1, JdbcInsightsStore.sharedCount() );
    }

    @Test
    void releaseThroughADifferentWrapperRemovesTheEntry() {
        final int before = JdbcInsightsStore.sharedCount();
        JdbcInsightsStore.shared( lookup() );

        JdbcInsightsStore.release( lookup() );

        assertEquals( before, JdbcInsightsStore.sharedCount() );
    }

    @Test
    void aLateRequestAfterReleaseGetsAnUnregisteredStoreSoNothingIsRetained() {
        final int before = JdbcInsightsStore.sharedCount();
        JdbcInsightsStore.shared( lookup() );
        JdbcInsightsStore.release( raw );

        final JdbcInsightsStore late = JdbcInsightsStore.shared( lookup() );

        assertEquals( before, JdbcInsightsStore.sharedCount(), "a request during shutdown must not re-register" );
        assertNotSame( late, JdbcInsightsStore.shared( lookup() ), "and it is a private throwaway, not a shared store" );
    }

    @Test
    void releasingNullOrAnUnknownDataSourceIsHarmless() {
        JdbcInsightsStore.release( null );
        JdbcInsightsStore.open( null );
        final DataSource other = mock( DataSource.class );
        JdbcInsightsStore.release( other );
        JdbcInsightsStore.open( other );
    }
}
