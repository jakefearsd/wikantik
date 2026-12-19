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
package com.wikantik.pagegraph.references;

import com.wikantik.MockEngineBuilder;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Reference reads are answered from an immutable published view: they take no monitor, so a save or snapshot write
 * never delays them, and they see an update entirely or not at all. Latches and bounded waits only.
 */
class DefaultReferenceManagerLockFreeReadsTest {

    private static final long WAIT_SECONDS = 20;

    private final ExecutorService pool = Executors.newCachedThreadPool( r -> {
        final Thread t = new Thread( r, "refmgr-test" );
        t.setDaemon( true );
        return t;
    } );

    @Test
    void readsProceedWhileTheWritePathIsHeld( @TempDir final File workDir ) throws Exception {
        final DefaultReferenceManager mgr = manager( workDir, mock( PageManager.class ) );
        mgr.initialize( List.of() );
        mgr.updateReferences( "A", List.of( "B", "Ghost" ) );

        final CountDownLatch held = new CountDownLatch( 1 );
        final CountDownLatch release = new CountDownLatch( 1 );
        // A writer parked inside the manager's monitor, exactly where an update or snapshot copy used to run.
        final Future< ? > writer = pool.submit( () -> {
            synchronized ( mgr ) {
                held.countDown();
                await( release );
            }
        } );
        assertTrue( held.await( WAIT_SECONDS, TimeUnit.SECONDS ) );
        try {
            final Future< Object[] > reads = pool.submit( () -> new Object[] {
                mgr.findReferrers( "B" ), mgr.findReferredBy( "B" ), mgr.findRefersTo( "A" ),
                mgr.findUnreferenced(), mgr.findUncreated(), mgr.findCreated(), mgr.currentSnapshot() } );
            final Object[] r = reads.get( WAIT_SECONDS, TimeUnit.SECONDS );   // TimeoutException = a reader was blocked
            assertEquals( Set.of( "A" ), r[ 0 ] );
            assertEquals( Set.of( "A" ), r[ 1 ] );
            assertEquals( new TreeSet<>( List.of( "B", "Ghost" ) ), new TreeSet<>( ( java.util.Collection< ? > ) r[ 2 ] ) );
        } finally {
            release.countDown();
            writer.get( WAIT_SECONDS, TimeUnit.SECONDS );
        }
    }

    @Test
    void aReaderNeverSeesAHalfAppliedUpdate( @TempDir final File workDir ) throws Exception {
        final PageManager pm = mock( PageManager.class );
        final CountDownLatch midUpdate = new CountDownLatch( 1 );
        final CountDownLatch release = new CountDownLatch( 1 );
        final DefaultReferenceManager mgr = manager( workDir, pm );
        mgr.initialize( List.of() );
        mgr.updateReferences( "P", List.of( "A" ) );
        // The update P: {A} -> {B} replaces refersTo[P] first, then cleans A's referrers and asks whether A exists:
        // park there, so the live maps are half-applied while the reader runs.
        when( pm.wikiPageExists( "A" ) ).thenAnswer( inv -> {
            if ( Thread.currentThread().getName().equals( "refmgr-writer" ) ) {
                midUpdate.countDown();
                await( release );
            }
            return false;
        } );

        final Future< ? > writer = pool.submit( () -> {
            Thread.currentThread().setName( "refmgr-writer" );
            mgr.updateReferences( "P", List.of( "B" ) );
        } );
        assertTrue( midUpdate.await( WAIT_SECONDS, TimeUnit.SECONDS ) );
        try {
            final Future< Object[] > reads = pool.submit( () -> new Object[] {
                mgr.findRefersTo( "P" ), mgr.findReferrers( "A" ), mgr.findReferrers( "B" ) } );
            final Object[] r = reads.get( WAIT_SECONDS, TimeUnit.SECONDS );
            assertEquals( new TreeSet<>( Set.of( "A" ) ), new TreeSet<>( ( java.util.Collection< ? > ) r[ 0 ] ), "still the old references" );
            assertEquals( Set.of( "P" ), r[ 1 ], "A is still referred to by P" );
            assertEquals( Set.of(), r[ 2 ], "B is not yet referred to" );
        } finally {
            release.countDown();
        }
        writer.get( WAIT_SECONDS, TimeUnit.SECONDS );
        assertEquals( List.of( "B" ), List.copyOf( mgr.findRefersTo( "P" ) ) );
        assertEquals( Set.of( "P" ), mgr.findReferrers( "B" ) );
        assertEquals( Set.of(), mgr.findReferrers( "A" ) );
    }

    @Test
    void theViewAlwaysEqualsTheLiveIndexAfterEveryKindOfUpdate( @TempDir final File workDir ) throws Exception {
        final DefaultReferenceManager mgr = manager( workDir, mock( PageManager.class ) );
        mgr.initialize( List.of() );
        final Random rnd = new Random( 20261218L );
        for ( int i = 0; i < 400; i++ ) {
            final String page = "P" + rnd.nextInt( 30 );
            switch ( rnd.nextInt( 4 ) ) {
                case 0, 1 -> {
                    final List< String > refs = new java.util.ArrayList<>();
                    for ( int k = rnd.nextInt( 6 ); k > 0; k-- ) refs.add( "P" + rnd.nextInt( 40 ) );
                    mgr.updateReferences( page, refs );
                }
                case 2 -> {
                    final Page gone = mock( Page.class );
                    when( gone.getName() ).thenReturn( page );
                    mgr.pageRemoved( gone );
                }
                default -> mgr.updateReferences( page, List.of() );
            }
            for ( final String key : mgr.getReferredBy().keySet() ) {
                final Set< String > live = mgr.getReferredBy().get( key );
                assertEquals( live == null ? null : new TreeSet<>( live ), mgr.findReferredBy( key ), "referredBy[" + key + "] after step " + i );
            }
            assertEquals( new TreeSet<>( mgr.getRefersTo().keySet() ), new TreeSet<>( mgr.findCreated() ), "keys after step " + i );
            for ( final String key : mgr.getRefersTo().keySet() ) {
                assertEquals( new TreeSet<>( mgr.getRefersTo().get( key ) ), new TreeSet<>( mgr.findRefersTo( key ) ), "refersTo[" + key + "] after step " + i );
            }
        }
    }

    private static void await( final CountDownLatch latch ) {
        try {
            if ( !latch.await( WAIT_SECONDS, TimeUnit.SECONDS ) ) throw new IllegalStateException( "latch timed out" );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException( e );
        }
    }

    private static DefaultReferenceManager manager( final File workDir, final PageManager pm ) throws Exception {
        final AttachmentManager am = mock( AttachmentManager.class );
        when( am.listAttachments( any( Page.class ) ) ).thenReturn( Collections.emptyList() );
        when( pm.getPageText( anyString(), anyInt() ) ).thenReturn( "no links" );
        when( pm.wikiPageExists( anyString() ) ).thenReturn( true );
        final Engine engine = MockEngineBuilder.engine()
                .with( PageManager.class, pm )
                .with( AttachmentManager.class, am )
                .build();
        when( engine.getWorkDir() ).thenReturn( workDir.getAbsolutePath() );
        when( engine.getFinalPageName( anyString() ) ).thenAnswer( inv -> inv.getArgument( 0 ) );
        return new DefaultReferenceManager( engine, pm, am );
    }
}
