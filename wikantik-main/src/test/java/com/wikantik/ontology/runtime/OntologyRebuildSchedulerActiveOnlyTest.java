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
package com.wikantik.ontology.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Audit row S8: rebuild and compaction ticks do nothing while the container is not active. */
@ExtendWith( MockitoExtension.class )
class OntologyRebuildSchedulerActiveOnlyTest {

    @Mock OntologyRebuildCoordinator coordinator;

    @Test
    void doesNothingWhileNotActive() {
        final OntologyRebuildScheduler s = new OntologyRebuildScheduler( coordinator, 24, 168 );
        s.setMayRun( () -> false );
        s.runRebuildOnce();
        final var next = s.runCompactionOnce();
        verifyNoInteractions( coordinator );
        assertEquals( java.time.Duration.ofHours( 168 ), next, "the compaction tick keeps its normal cadence" );
    }

    @Test
    void runsWhenActive() {
        final AtomicBoolean active = new AtomicBoolean( false );
        final OntologyRebuildScheduler s = new OntologyRebuildScheduler( coordinator, 24, 168 );
        s.setMayRun( active::get );
        s.runRebuildOnce();
        s.runCompactionOnce();
        verify( coordinator, never() ).triggerRebuild();
        active.set( true );
        s.runRebuildOnce();
        s.runCompactionOnce();
        verify( coordinator, times( 1 ) ).triggerRebuild();
        verify( coordinator, times( 1 ) ).triggerCompaction();
    }
}
