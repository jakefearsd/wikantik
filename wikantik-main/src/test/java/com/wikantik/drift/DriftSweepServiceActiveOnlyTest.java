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
package com.wikantik.drift;

import com.wikantik.api.managers.PageManager;
import com.wikantik.api.frontmatter.schema.FrontmatterSchema;
import com.wikantik.frontmatter.schema.SchemaDrivenFrontmatterValidator;
import com.wikantik.frontmatter.schema.ValidationCtx;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Audit row S9: the async trigger starts no sweep while the write guard is closed (gate: mayWrite). */
class DriftSweepServiceActiveOnlyTest {

    private final DriftSnapshotRepository repo = mock( DriftSnapshotRepository.class );

    private DriftSweepService service() throws Exception {
        final PageManager pm = Mockito.mock( PageManager.class );
        Mockito.doReturn( List.of() ).when( pm ).getAllPages();
        when( repo.insertSweep( any(), anyInt(), anyLong(), anyString(), anyList() ) ).thenReturn( 1L );
        return new DriftSweepService( pm, new SchemaDrivenFrontmatterValidator( FrontmatterSchema.defaultSchema() ),
            ValidationCtx.lenient(), repo );
    }

    @Test
    void doesNothingWhileNotActive() throws Exception {
        final DriftSweepService svc = service();
        svc.setMayRun( () -> false );
        svc.triggerAsync( "scheduled" );
        Thread.sleep( 200 ); // sleep kept: negative check, nothing may happen while not active
        verify( repo, never() ).insertSweep( any(), anyInt(), anyLong(), anyString(), anyList() );
        assertFalse( svc.isRunning() );
    }

    @Test
    void runsWhenActive() throws Exception {
        final AtomicBoolean open = new AtomicBoolean( false );
        final DriftSweepService svc = service();
        svc.setMayRun( open::get );
        svc.triggerAsync( "scheduled" );
        open.set( true );
        svc.triggerAsync( "scheduled" );
        verify( repo, timeout( 5_000 ) ).insertSweep( any(), anyInt(), anyLong(), anyString(), anyList() );
    }
}
