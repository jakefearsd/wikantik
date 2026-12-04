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
package com.wikantik.collab;

import com.wikantik.collab.CollabSessionRegistry.Joined;
import com.wikantik.collab.model.JoinRequest;
import com.wikantik.collab.model.PullResponse;
import com.wikantik.collab.model.PushResponse;
import com.wikantik.collab.model.SessionRecord;
import com.wikantik.collab.model.Update;
import com.wikantik.collab.testing.InMemoryCollabStore;
import com.wikantik.collab.testing.MutableClock;
import com.wikantik.collab.testing.ScriptedPageWriter;
import com.wikantik.collab.text.ChangeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Lease mode's planned handover (blue/green stage C, C7): every live session stores its draft markers, as
 * {@link CollabSessionRegistry#close} does, and every parked pull is answered so its client re-polls (and is sent to
 * the container that takes over).
 */
class CollabDrainForHandoverTest {

    private static final String PAGE = "Page";
    private static final String BODY = "hello\nworld\n";
    private static final Instant T0 = Instant.parse( "2026-01-01T00:00:00Z" );

    /** Records completions; a second completion fails the test. */
    private static final class Waiter implements PullWaiter {
        final List< PullResponse > got = new ArrayList<>();

        @Override
        public void complete( final PullResponse r ) {
            if( !got.isEmpty() ) {
                fail( "waiter completed twice: " + got + " then " + r );
            }
            got.add( r );
        }
    }

    private InMemoryCollabStore mem;
    private CollabSessionRegistry registry;

    @BeforeEach
    void setUp() {
        final MutableClock clock = new MutableClock( T0 );
        mem = new InMemoryCollabStore( clock );
        final ScriptedPageWriter writer = new ScriptedPageWriter();
        writer.seed( PAGE, BODY, Map.of( "title", "T" ) );
        writer.seed( "Other", BODY, Map.of( "title", "O" ) );
        final CollabPermissions everyone = new CollabPermissions() {
            @Override
            public boolean canEdit( final Object participantSession, final String pageName ) {
                return true;
            }

            @Override
            public boolean canCreate( final Object participantSession, final String pageName ) {
                return true;
            }
        };
        registry = new CollabSessionRegistry( mem, writer, everyone, key -> null, clock,
            new CollabConfig( true, 20, 65536, 25, 3600, 30, 100, 500, 10, 0, 1000 ), 1 << 20 );
    }

    @Test
    void parkedPullIsAnsweredAndMarkersStored() {
        final Joined a = join( PAGE, "alice" );
        assertEquals( 200, type( a, "alice", "x" ).status() );
        final int head = a.session().view().head();
        final Waiter w = new Waiter();
        // a text-only pull at head: nothing it asked for will move, so only the handover answers it
        assertNull( a.session().pullOrPark( a.response().participantId(), "alice", head, null, w ) );
        assertTrue( mem.session( a.response().sessionId() ).orElseThrow().lastEditAt() == null, "not yet stored" );

        registry.drainForHandover();

        assertEquals( 1, w.got.size(), "the parked pull was answered" );
        final PullResponse r = w.got.get( 0 );
        assertEquals( 200, r.status() );
        assertTrue( r.updates().isEmpty(), "an empty batch: the client re-polls" );
        assertEquals( head, r.version() );
        final SessionRecord stored = mem.session( a.response().sessionId() ).orElseThrow();
        assertTrue( stored.hasUnpublished(), "a restart reads the draft as unpublished" );
        assertEquals( T0, stored.lastEditAt() );
    }

    @Test
    void everyParkedPullOfEverySessionIsAnswered() {
        final Joined a = join( PAGE, "alice" );
        final Joined b = join( PAGE, "bob" );
        final Joined c = join( "Other", "carol" );
        final List< Waiter > waiters = new ArrayList<>();
        for( final Object[] p : new Object[][]{ { a, "alice" }, { b, "bob" }, { c, "carol" } } ) {
            final Joined j = ( Joined ) p[ 0 ];
            final Waiter w = new Waiter();
            assertNull( j.session().pullOrPark( j.response().participantId(), ( String ) p[ 1 ],
                j.session().view().head(), null, w ) );
            waiters.add( w );
        }

        registry.drainForHandover();

        for( final Waiter w : waiters ) {
            assertEquals( 1, w.got.size() );
            assertEquals( 200, w.got.get( 0 ).status() );
        }
    }

    @Test
    void aStoreFailureStillAnswersTheParkedPull() {
        final Joined a = join( PAGE, "alice" );
        assertEquals( 200, type( a, "alice", "x" ).status() );
        final Waiter w = new Waiter();
        assertNull( a.session().pullOrPark( a.response().participantId(), "alice", a.session().view().head(), null,
            w ) );
        mem.failOn( InMemoryCollabStore.Op.UPDATE_SESSION, 1 );

        registry.drainForHandover();

        assertEquals( 1, w.got.size() );
    }

    private Joined join( final String page, final String author ) {
        return assertInstanceOf( Joined.class, registry.join( page,
            new JoinRequest( author, null, author, author.toUpperCase(), null, null ) ) );
    }

    private static PushResponse type( final Joined j, final String author, final String text ) {
        final CollabSession.View v = j.session().view();
        return j.session().push( j.response().participantId(), author, v.head(),
            List.of( new Update( j.response().clientId(), ChangeSet.replace( v.doc().length(), 0, 0, text ) ) ) );
    }
}
