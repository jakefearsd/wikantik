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
package com.wikantik.mcp.tools;

import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Who a write is credited to: the caller of that one call, never another client's name left on the shared tool. */
class CallerAttributionTest {

    /** Exposes the protected author of {@link DefaultAuthorTool}. */
    private static final class Probe extends DefaultAuthorTool {
        @Override public String name() { return "probe"; }
        @Override public McpSchema.Tool definition() { return null; }
        @Override protected McpSchema.CallToolResult doExecute( final Map< String, Object > a ) { return null; }
        String author() { return getDefaultAuthor(); }
    }

    @Test
    void overlappingCallsFromTwoClientsEachSeeTheirOwnName() throws Exception {
        final Probe tool = new Probe();
        final CountDownLatch bothInside = new CountDownLatch( 2 );
        final ExecutorService pool = Executors.newFixedThreadPool( 2 );
        try {
            final Future< String > a = pool.submit( () -> CallerIdentity.runAs( "alice", () -> {
                bothInside.countDown();
                await( bothInside );
                return tool.author();
            } ) );
            final Future< String > b = pool.submit( () -> CallerIdentity.runAs( "bob", () -> {
                bothInside.countDown();
                await( bothInside );
                return tool.author();
            } ) );
            assertEquals( "alice", a.get( 10, TimeUnit.SECONDS ) );
            assertEquals( "bob", b.get( 10, TimeUnit.SECONDS ) );
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aClientThatSendsNoNameDoesNotInheritThePreviousClientsName() {
        final Probe tool = new Probe();
        assertEquals( "alice", CallerIdentity.runAs( "alice", tool::author ) );
        assertEquals( "mcp-agent", CallerIdentity.runAs( null, tool::author ) );
    }

    @Test
    void deletePagesPassesTheCallerAsTheActorAndAuditsIt() throws Exception {
        final PageManager pm = mock( PageManager.class );
        final ReferenceManager refs = mock( ReferenceManager.class );
        when( pm.getPage( "Doomed" ) ).thenReturn( mock( Page.class ) );
        when( refs.findReferrers( anyString() ) ).thenReturn( Set.of() );
        final DeletePagesTool tool = new DeletePagesTool( pm, refs, null );

        final List< String > lines = SecurityLogCapture.during( () -> CallerIdentity.runAs( "alice",
                () -> tool.execute( Map.of( "slugs", List.of( "Doomed" ), "confirm", true ) ) ) );

        verify( pm ).deletePage( "Doomed", "alice" );
        assertEquals( List.of( "MCP_WRITE tool=delete_pages action=deleted target=Doomed author=alice" ), lines );
    }

    private static void await( final CountDownLatch latch ) {
        try {
            if ( !latch.await( 5, TimeUnit.SECONDS ) ) {
                throw new IllegalStateException( "calls did not overlap" );
            }
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException( e );
        }
    }
}
