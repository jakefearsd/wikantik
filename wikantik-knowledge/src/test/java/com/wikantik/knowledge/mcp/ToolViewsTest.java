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
package com.wikantik.knowledge.mcp;

import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.mcp.tools.McpTool;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Which of the two tool sets a call gets, decided from the caller's key alone and afresh for every call. */
class ToolViewsTest {

    private static McpSyncServerExchange exchange( final Scope scope ) {
        final McpSyncServerExchange ex = mock( McpSyncServerExchange.class );
        when( ex.transportContext() ).thenReturn( context( scope ) );
        return ex;
    }

    private static McpTransportContext context( final Scope scope ) {
        return scope == null ? McpTransportContext.EMPTY
                : McpTransportContext.create( Map.of( com.wikantik.mcp.McpCallContext.KEY, new ApiKeyService.Record(
                        1, "hash", "jake", "label", scope, Instant.EPOCH, "jake", null, null, null, false, null ) ) );
    }

    private static McpTool tool( final String name ) {
        final McpTool t = mock( McpTool.class );
        when( t.name() ).thenReturn( name );
        return t;
    }

    @ParameterizedTest
    @EnumSource( Scope.class )
    void onlyKeysCoveringTheAgentScopeGetTheAgentView( final Scope scope ) {
        final CallerView expected = switch ( scope ) {
            case MCP_AGENT, MCP_ADMIN, ALL -> CallerView.AGENT;
            case MCP_READ, TOOLS, ATTEST, UNKNOWN -> CallerView.GUEST;
        };
        assertEquals( expected, CallerView.of( exchange( scope ) ), scope.wire() );
    }

    @Test
    void aCallerWithoutAKeyIsAGuest() {
        assertEquals( CallerView.GUEST, CallerView.of( null ) );
        assertEquals( CallerView.GUEST, CallerView.of( exchange( null ) ) );
        assertEquals( CallerView.GUEST, CallerView.of( mock( McpSyncServerExchange.class ) ), "no transport context" );
    }

    @Test
    void theViewIsDecidedPerCallNotPerSession() {
        final McpTool guest = tool( "read_pages" );
        final McpTool agent = tool( "read_pages" );
        final ToolViews views = new ToolViews( List.of( guest ), List.of( agent ) );
        final McpSyncServerExchange oneSession = mock( McpSyncServerExchange.class );
        when( oneSession.transportContext() ).thenReturn( context( Scope.MCP_AGENT ), context( Scope.MCP_READ ),
                context( Scope.MCP_AGENT ), McpTransportContext.EMPTY );

        assertSame( agent, views.pick( "read_pages", CallerView.of( oneSession ) ) );
        assertSame( guest, views.pick( "read_pages", CallerView.of( oneSession ) ) );
        assertSame( agent, views.pick( "read_pages", CallerView.of( oneSession ) ) );
        assertSame( guest, views.pick( "read_pages", CallerView.of( oneSession ) ) );
    }

    @Test
    void withoutAnAgentSetEveryCallerGetsTheGuestTools() {
        final McpTool guest = tool( "read_pages" );
        final ToolViews views = new ToolViews( List.of( guest ), List.of() );

        assertSame( guest, views.pick( "read_pages", CallerView.AGENT ) );
        assertEquals( List.of( guest ), views.guest() );
    }
}
