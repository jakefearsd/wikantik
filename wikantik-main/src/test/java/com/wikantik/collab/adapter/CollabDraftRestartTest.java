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
package com.wikantik.collab.adapter;

import com.wikantik.TestEngine;
import com.wikantik.auth.AuthorKeys;
import com.wikantik.collab.CollabSession;
import com.wikantik.collab.CollabSessionRegistry;
import com.wikantik.collab.model.JoinRequest;
import com.wikantik.collab.model.Update;
import com.wikantik.collab.text.ChangeSet;
import com.wikantik.jdbc.Jdbc;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An unpublished collaborative draft written on one engine is still there on the next engine over the same database. */
@RequiresPostgres
class CollabDraftRestartTest {

    @BeforeEach
    void clean() {
        PostgresTestDb.truncate( "collab_session", "page_version_contributor" );
    }

    @Test
    void unpublishedDraftSurvivesAnEngineRestart() throws Exception {
        final String page = "CollabDraftRestart";
        final java.util.Properties props = TestEngine.getTestProperties( "/wikantik-vers-custom.properties" );

        TestEngine a = TestEngine.build( props );
        final CollabWiring wiringA;
        try {
            a.saveText( page, "hello\n" );
            wiringA = CollabTestWiring.wire( a, new JdbcCollabStore( new Jdbc( PostgresTestDb.createDataSource() ) ) );
            final com.wikantik.api.core.Session admin = a.adminSession();
            final String key = AuthorKeys.authorKeyFor( admin );
            final CollabSessionRegistry.Joined j = assertInstanceOf( CollabSessionRegistry.Joined.class,
                wiringA.registry().join( page, new JoinRequest( key, null, admin, "Admin", null, null ) ) );
            final CollabSession.View v = j.session().view();
            assertEquals( 200, j.session().push( j.response().participantId(), key, v.head(), java.util.List.of(
                new Update( j.response().clientId(), ChangeSet.replace( v.doc().length(), 0, 0, "x" ) ) ) ).status() );
            wiringA.close();   // what engine shutdown does
        } finally {
            a.stop();
        }

        final TestEngine b = TestEngine.build( props );
        CollabWiring wiringB = null;
        try {
            wiringB = CollabTestWiring.wire( b, new JdbcCollabStore( new Jdbc( PostgresTestDb.createDataSource() ) ) );
            final CollabSessionRegistry registry = wiringB.registry();
            // the draft index loads on the first tick (1 s)
            final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos( 15 );
            while ( !registry.draftActive( page ) && System.nanoTime() < deadline ) Thread.sleep( 100 );
            assertTrue( registry.draftActive( page ), "the unpublished draft is known after the restart" );

            final com.wikantik.api.core.Session admin = b.adminSession();
            final String key = AuthorKeys.authorKeyFor( admin );
            final CollabSessionRegistry.Joined j = assertInstanceOf( CollabSessionRegistry.Joined.class,
                registry.join( page, new JoinRequest( key, null, admin, "Admin", null, null ) ) );
            assertEquals( "xhello\n", j.session().view().doc() );
            b.deleteQuietly( page );
        } finally {
            if ( wiringB != null ) wiringB.close();
            b.stop();
        }
    }
}
