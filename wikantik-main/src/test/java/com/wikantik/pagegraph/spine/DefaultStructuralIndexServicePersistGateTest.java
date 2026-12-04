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
package com.wikantik.pagegraph.spine;

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Audit rows B3, B4 and L3: while persisting is not allowed (a standby: the write guard is closed) the index is built
 * in memory as always, but no canonical-id or verification row is written. Once it is allowed, a rebuild writes them.
 */
@SuppressWarnings( { "unchecked", "rawtypes" } )
class DefaultStructuralIndexServicePersistGateTest {

    private static final String ID = "01PERSISTGATE0000000000001";

    private PageManager pageManager;
    private PageCanonicalIdsDao dao;
    private PageVerificationDao verificationDao;
    private DefaultStructuralIndexService svc;
    private final AtomicBoolean mayPersist = new AtomicBoolean( false );

    @BeforeEach
    void setUp() throws Exception {
        pageManager = mock( PageManager.class );
        dao = mock( PageCanonicalIdsDao.class );
        when( dao.upsert( anyString(), anyString(), anyString(), anyString(), any() ) )
                .thenReturn( PageCanonicalIdsDao.UpsertResult.WRITTEN );
        verificationDao = mock( PageVerificationDao.class );
        when( verificationDao.findAll() ).thenReturn( Map.of() );
        svc = new DefaultStructuralIndexService( pageManager, dao, verificationDao, null, new StructuralIndexMetrics() );
        svc.setPersistAllowed( mayPersist::get );

        final Page p = mock( Page.class );
        when( p.getName() ).thenReturn( "GatedPage" );
        when( p.getLastModified() ).thenReturn( new java.util.Date( 1700000000000L ) );
        when( pageManager.getPureText( p ) ).thenReturn( "---\ncanonical_id: " + ID
                + "\ntitle: Gated\ntype: article\nverified_at: 2026-01-01T00:00:00Z\nverified_by: alice\n---\nbody" );
        when( pageManager.getAllPages() ).thenReturn( (Collection) List.of( p ) );
        when( pageManager.getPage( "GatedPage" ) ).thenReturn( p );
    }

    @Test
    void rebuildIndexesInMemoryButPersistsNothingWhileNotAllowed() {
        svc.rebuild();

        assertTrue( svc.getByCanonicalId( ID ).isPresent(), "the page is indexed in memory" );
        verify( dao, never() ).upsert( anyString(), anyString(), anyString(), anyString(), any() );
        verify( verificationDao, never() ).upsert( anyString(), any() );
    }

    @Test
    void aSavedPageIsIndexedButNotPersistedWhileNotAllowed() {
        svc.rebuild();
        svc.onPageSaved( "GatedPage" );

        assertTrue( svc.getByCanonicalId( ID ).isPresent() );
        verify( dao, never() ).upsert( anyString(), anyString(), anyString(), anyString(), any() );
        verify( verificationDao, never() ).upsert( anyString(), any() );
    }

    @Test
    void aRebuildOnceAllowedPersistsTheRows() {
        svc.rebuild();
        mayPersist.set( true );
        svc.rebuild();

        verify( dao, times( 1 ) ).upsert( anyString(), anyString(), anyString(), anyString(), any() );
        verify( verificationDao, times( 1 ) ).upsert( anyString(), any() );
    }

    /**
     * A standby re-indexing a saved page writes no row but keeps the in-memory verification view current, so it
     * does not rely on promotion's full rebuild reloading the table.
     */
    @Test
    void aSavedPageUpdatesTheInMemoryVerificationWhileNotAllowedToPersist() {
        svc.rebuild();   // loads the (empty) table: the in-memory view is live from here on
        assertTrue( svc.verificationOf( ID ).isEmpty() );

        svc.onPageSaved( "GatedPage" );

        assertEquals( "alice", svc.verificationOf( ID ).orElseThrow().verifiedBy() );
        verify( verificationDao, never() ).upsert( anyString(), any() );
    }
}
