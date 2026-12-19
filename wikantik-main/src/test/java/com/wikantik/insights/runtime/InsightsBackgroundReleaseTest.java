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
package com.wikantik.insights.runtime;

import com.wikantik.insights.JdbcInsightsStore;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

class InsightsBackgroundReleaseTest {

    @Test
    void engineShutdownReleasesTheSharedStoreSoARestartedEngineGetsAFreshOne() {
        final DataSource ds = mock( DataSource.class );
        final InsightsBackground background = new InsightsBackground();
        background.releaseStoreOnClose( ds );
        final JdbcInsightsStore before = JdbcInsightsStore.shared( ds );
        assertSame( before, JdbcInsightsStore.shared( ds ) );

        background.close();   // what EngineServiceLifecycle.shutdown does

        final JdbcInsightsStore after = JdbcInsightsStore.shared( ds );
        assertNotSame( before, after );
        JdbcInsightsStore.release( ds );
    }

    @Test
    void theStoreIsReleasedOnlyAfterEveryOtherPartHasStopped() {
        final DataSource ds = mock( DataSource.class );
        final InsightsBackground background = new InsightsBackground();
        final JdbcInsightsStore registered = JdbcInsightsStore.shared( ds );
        // Registered BEFORE the scheduler part, as the boot step does; the release must still run last.
        background.releaseStoreOnClose( ds );
        final java.util.concurrent.atomic.AtomicReference< JdbcInsightsStore > seenWhileStopping =
            new java.util.concurrent.atomic.AtomicReference<>();
        background.add( () -> seenWhileStopping.set( JdbcInsightsStore.shared( ds ) ) );   // a scheduler's last tick

        background.close();

        assertSame( registered, seenWhileStopping.get(), "a scheduler still stopping must see the live shared store" );
        JdbcInsightsStore.open( ds );
        JdbcInsightsStore.release( ds );
    }
}
