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

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JdbcInsightsStoreSharedTest {

    @Test
    void sharedIsOnePerDataSourceAndReleaseDropsItSoNothingIsRetained() {
        final DataSource ds = mock( DataSource.class );
        final int before = JdbcInsightsStore.sharedCount();
        final JdbcInsightsStore first = JdbcInsightsStore.shared( ds );
        assertSame( first, JdbcInsightsStore.shared( ds ) );
        assertEquals( before + 1, JdbcInsightsStore.sharedCount() );

        JdbcInsightsStore.release( ds );

        assertEquals( before, JdbcInsightsStore.sharedCount(), "the registry no longer holds the old store" );
        final JdbcInsightsStore second = JdbcInsightsStore.shared( ds );
        assertNotSame( first, second, "a restarted engine gets a fresh store and memo" );
        JdbcInsightsStore.release( ds );
    }

    @Test
    void releasingNullOrAnUnknownDataSourceIsHarmless() {
        JdbcInsightsStore.release( null );
        JdbcInsightsStore.release( mock( DataSource.class ) );
    }
}
