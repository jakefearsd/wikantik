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
package com.wikantik.knowledge.eval;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/** Audit row S6: the nightly timer's tick does nothing while the container is not active. */
class DefaultRetrievalQualityRunnerActiveOnlyTest {

    private final RetrievalQualityDao dao = mock( RetrievalQualityDao.class );

    /** A runner whose first tick fires one second after scheduling, instead of at the next 03:00 UTC. */
    private DefaultRetrievalQualityRunner runner() {
        final DefaultRetrievalQualityRunner r = spy( new DefaultRetrievalQualityRunner( dao, ( mode, q ) -> List.of(),
            slug -> Optional.empty(), mock( RetrievalQualityMetrics.class ) ) );
        doReturn( 1L ).when( r ).secondsUntilNextRun( any( Instant.class ) );
        return r;
    }

    @Test
    void doesNothingWhileNotActive() throws Exception {
        final DefaultRetrievalQualityRunner r = runner();
        try {
            r.scheduleNightlyGated( () -> false );
            Thread.sleep( 2_500 ); // sleep kept: negative check, nothing may run while not active
            verify( dao, never() ).querySetExists( anyString() );
        } finally {
            r.close();
        }
    }

    @Test
    void runsWhenActive() {
        final AtomicBoolean active = new AtomicBoolean( true );
        final DefaultRetrievalQualityRunner r = runner();
        try {
            r.scheduleNightlyGated( active::get );
            verify( dao, timeout( 5_000 ) ).querySetExists( "core-agent-queries" );
        } finally {
            r.close();
        }
    }
}
