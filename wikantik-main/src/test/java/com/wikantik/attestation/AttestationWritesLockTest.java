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
package com.wikantik.attestation;

import com.wikantik.TestEngine;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.event.WikiEventListener;
import com.wikantik.event.WikiEventManager;
import com.wikantik.event.WikiPageEvent;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import com.wikantik.page.subsystem.lifecycle.PageLifecycle;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The page neither changes nor goes between the comparison of its hash and the write of the record. */
@RequiresPostgres
class AttestationWritesLockTest {

    private static TestEngine engine;

    @BeforeAll
    static void start() {
        AttestationFixture.truncate();
        engine = AttestationFixture.start( true );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    private static AttestationWrites writes() {
        return new AttestationWrites( engine.getManager( AttestationStore.class ),
                engine.getManager( PageManager.class ), lifecycle() );
    }

    private static PageLifecycle lifecycle() {
        return PageSubsystemBridge.fromLegacyEngine( engine ).pageLifecycle();
    }

    private static AttestationWrites.Request approval( final String canonicalId, final String hash, final String key ) {
        return new AttestationWrites.Request( AttestationKind.APPROVED, canonicalId, hash, null, "Dana", null, null,
                Instant.parse( "2026-12-30T10:00:00Z" ), "wikantikwork", null, null, key );
    }

    /** Runs {@code body} on a thread of its own and returns once that thread waits for a lock. */
    private static Thread blocked( final Runnable body ) throws InterruptedException {
        final Thread thread = new Thread( body );
        thread.start();
        for ( int i = 0; i < 1000 && thread.getState() != Thread.State.WAITING; i++ ) {
            assertTrue( thread.isAlive(), "did not wait for the page lock" );
            Thread.sleep( 10 );
        }
        assertEquals( Thread.State.WAITING, thread.getState() );
        return thread;
    }

    @Test
    void aSaveInProgressIsWaitedForAndItsTextCompared() throws Exception {
        final String cid = AttestationFixture.newCanonicalId();
        engine.saveText( "LockedSave", AttestationFixture.page( cid, "one" ) );
        final PageManager pages = engine.getManager( PageManager.class );
        final String before = BodyHashes.bodyHash( pages.getPureText( "LockedSave", -1 ) );
        final AtomicReference< AttestationWrites.Outcome > outcome = new AtomicReference<>();
        final AtomicReference< Thread > thread = new AtomicReference<>();

        lifecycle().underPageLock( "LockedSave", () -> {
            try {
                thread.set( blocked( () -> outcome.set( writes().record( approval( cid, before, "a" ), "work" ) ) ) );
            } catch ( final InterruptedException e ) {
                throw new IllegalStateException( e );
            }
            pages.putPageText( pages.getPage( "LockedSave" ), AttestationFixture.page( cid, "two" ) );
            return null;
        } );
        thread.get().join( 10_000 );

        assertInstanceOf( AttestationWrites.Changed.class, outcome.get() );
    }

    @Test
    void aDeleteStartedBeforeTheRecordIsRefusedAndRemovesNothing() throws Exception {
        final String cid = AttestationFixture.newCanonicalId();
        engine.saveText( "LockedDelete", AttestationFixture.page( cid, "one" ) );
        engine.addAttachment( "LockedDelete", "kept.txt", new byte[] { 1 } );
        final PageManager pages = engine.getManager( PageManager.class );
        final AttachmentManager attachments = engine.getManager( AttachmentManager.class );
        final List< Integer > announced = new CopyOnWriteArrayList<>();
        final WikiEventListener listener = event -> announced.add( event.getType() );
        WikiEventManager.addWikiEventListener( pages, listener );
        final String hash = BodyHashes.bodyHash( pages.getPureText( "LockedDelete", -1 ) );
        final AtomicReference< Exception > refused = new AtomicReference<>();
        final AtomicReference< Thread > thread = new AtomicReference<>();

        lifecycle().underPageLock( "LockedDelete", () -> {
            try {
                thread.set( blocked( () -> {
                    try {
                        pages.deletePage( "LockedDelete" );
                    } catch ( final Exception e ) {
                        refused.set( e );
                    }
                } ) );
            } catch ( final InterruptedException e ) {
                throw new IllegalStateException( e );
            }
            assertInstanceOf( AttestationWrites.Recorded.class,
                    writes().record( approval( cid, hash, "b" ), "work" ) );
            return null;
        } );
        thread.get().join( 10_000 );

        assertInstanceOf( AttestedPageException.class, refused.get() );
        assertTrue( pages.pageExists( "LockedDelete" ) );
        assertEquals( 1, attachments.listAttachments( pages.getPage( "LockedDelete" ) ).size() );
        assertFalse( announced.contains( WikiPageEvent.PAGE_DELETE_REQUEST ), "announced a refused delete" );
        WikiEventManager.removeWikiEventListener( pages, listener );
    }
}
