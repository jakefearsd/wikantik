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

import com.wikantik.WikiEngine;
import com.wikantik.WikiSession;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.spi.EngineSPI;
import com.wikantik.api.spi.Wiki;
import io.modelcontextprotocol.server.McpSyncServer;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletContextEvent;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class KnowledgeMcpInitializerTest {

    @Test
    void contextInitialized_returnsSilentlyWhenEngineUnavailable() {
        final ServletContextEvent sce = mock( ServletContextEvent.class );
        final ServletContext ctx = mock( ServletContext.class );
        when( sce.getServletContext() ).thenReturn( ctx );
        final EngineSPI spi = mock( EngineSPI.class );
        when( spi.find( any( ServletContext.class ), isNull() ) )
            .thenThrow( new RuntimeException( "engine down" ) );

        try ( final MockedStatic< Wiki > mocked = mockStatic( Wiki.class ) ) {
            mocked.when( Wiki::engine ).thenReturn( spi );
            new KnowledgeMcpInitializer().contextInitialized( sce );
        }
        // No filter or servlet registered when the engine can't be located.
        verify( ctx, never() ).addFilter( any( String.class ), any( jakarta.servlet.Filter.class ) );
        verify( ctx, never() ).addServlet( any( String.class ), any( jakarta.servlet.Servlet.class ) );
    }

    @Test
    void contextInitialized_returnsSilentlyWhenNeitherKnowledgeServicePresent() {
        final ServletContextEvent sce = mock( ServletContextEvent.class );
        final ServletContext ctx = mock( ServletContext.class );
        when( sce.getServletContext() ).thenReturn( ctx );
        final WikiEngine engine = mock( WikiEngine.class );
        when( engine.getManager( ContextRetrievalService.class ) ).thenReturn( null );
        final EngineSPI spi = mock( EngineSPI.class );
        when( spi.find( any( ServletContext.class ), isNull() ) ).thenReturn( engine );

        try ( final MockedStatic< Wiki > mocked = mockStatic( Wiki.class ) ) {
            mocked.when( Wiki::engine ).thenReturn( spi );
            new KnowledgeMcpInitializer().contextInitialized( sce );
        }
        verify( ctx, never() ).addFilter( any( String.class ), any( jakarta.servlet.Filter.class ) );
        verify( ctx, never() ).addServlet( any( String.class ), any( jakarta.servlet.Servlet.class ) );
    }

    /** No guest session means no way to tell public pages from restricted ones, so nothing may be shown. */
    @Test
    void guestViewGate_hidesEveryPageWhenTheGuestSessionCannotBeBuilt() {
        final WikiEngine engine = mock( WikiEngine.class );
        try ( final MockedStatic< WikiSession > sessions = mockStatic( WikiSession.class ) ) {
            sessions.when( () -> WikiSession.guestSession( engine ) )
                    .thenThrow( new IllegalStateException( "no guest session" ) );

            final PageViewGate gate = KnowledgeMcpInitializer.guestViewGate( engine );

            assertFalse( gate.canView( "Main" ) );
            assertFalse( gate.canView( null ) );
        }
    }

    /** Without an agent session an agent key must still get an answer, and never more than a guest's. */
    @Test
    void toolViews_serveAgentsTheGuestToolsWhenTheAgentSessionCannotBeBuilt() {
        final WikiEngine engine = mock( WikiEngine.class );
        final com.wikantik.api.pagegraph.StructuralIndexService index = mock( com.wikantik.api.pagegraph.StructuralIndexService.class );
        try ( final MockedStatic< WikiSession > sessions = mockStatic( WikiSession.class ) ) {
            sessions.when( () -> WikiSession.agentReaderSession( engine ) )
                    .thenThrow( new IllegalStateException( "no agent session" ) );

            final ToolViews views = KnowledgeMcpInitializer.toolViews( engine, null, KnowledgeToolDeps.builder().structuralIndex( index ) );

            assertFalse( views.guest().isEmpty() );
            for ( final com.wikantik.mcp.tools.McpTool tool : views.guest() ) {
                org.junit.jupiter.api.Assertions.assertSame( tool, views.pick( tool.name(), CallerView.AGENT ) );
            }
        }
    }

    // -----------------------------------------------------------------------
    // contextDestroyed — shutdown must be null-safe and must never propagate.
    // -----------------------------------------------------------------------

    @Test
    void contextDestroyed_withoutAServer_isANoOp() {
        // contextInitialized never ran (or bailed out), so mcpServer is still null.
        new KnowledgeMcpInitializer().contextDestroyed( mock( ServletContextEvent.class ) );
    }

    @Test
    void contextDestroyed_closesTheServer() throws Exception {
        final KnowledgeMcpInitializer initializer = new KnowledgeMcpInitializer();
        final McpSyncServer server = mock( McpSyncServer.class );
        injectServer( initializer, server );

        initializer.contextDestroyed( mock( ServletContextEvent.class ) );

        verify( server ).close();
    }

    @Test
    void contextDestroyed_swallowsCloseFailures() throws Exception {
        final KnowledgeMcpInitializer initializer = new KnowledgeMcpInitializer();
        final McpSyncServer server = mock( McpSyncServer.class );
        doThrow( new IllegalStateException( "transport already gone" ) ).when( server ).close();
        injectServer( initializer, server );

        // Container shutdown must not be derailed by a failing MCP close.
        initializer.contextDestroyed( mock( ServletContextEvent.class ) );

        verify( server ).close();
    }

    /** The field is only ever assigned by the boot path, which needs a live engine. */
    private static void injectServer( final KnowledgeMcpInitializer initializer,
                                      final McpSyncServer server ) throws Exception {
        final java.lang.reflect.Field f =
                KnowledgeMcpInitializer.class.getDeclaredField( "mcpServer" );
        f.setAccessible( true );
        f.set( initializer, server );
    }

    @org.junit.jupiter.api.Test
    void serverInstructions_doNotAdvertiseKnowledgeGraphTools() {
        final String text = KnowledgeMcpInitializer.serverInstructions();
        for ( final String kgTool : new String[] { "discover_schema", "query_nodes", "get_node", "traverse",
                "search_knowledge", "find_similar", "Knowledge Graph" } ) {
            org.junit.jupiter.api.Assertions.assertFalse( text.contains( kgTool ), "advertises " + kgTool );
        }
        org.junit.jupiter.api.Assertions.assertTrue( text.contains( "assemble_bundle" ) );
    }

    @org.junit.jupiter.api.Test
    void instructionsNameTheBundleArguments() {
        final String text = KnowledgeMcpInitializer.serverInstructions();
        org.junit.jupiter.api.Assertions.assertTrue( text.contains( "includeWeak" ), text );
        org.junit.jupiter.api.Assertions.assertTrue( text.contains( "cite: \"full\"" ), text );
    }

    @org.junit.jupiter.api.Test
    void serverDisplayName_isNotKnowledgeGraph() {
        org.junit.jupiter.api.Assertions.assertEquals( "Wikantik Knowledge",
            KnowledgeMcpInitializer.SERVER_DISPLAY_NAME );
    }

    @org.junit.jupiter.api.Test
    void clusterPrefilterDefaultsOff() {
        org.junit.jupiter.api.Assertions.assertFalse( KnowledgeMcpInitializer.clusterPrefilterEnabled( new java.util.Properties() ) );
        org.junit.jupiter.api.Assertions.assertFalse( KnowledgeToolDeps.builder().build().clusterPrefilter() );
        final java.util.Properties on = new java.util.Properties();
        on.setProperty( "wikantik.bundle.cluster_prefilter.enabled", "true" );
        org.junit.jupiter.api.Assertions.assertTrue( KnowledgeMcpInitializer.clusterPrefilterEnabled( on ) );
        org.junit.jupiter.api.Assertions.assertTrue(
            KnowledgeToolDeps.builder().clusterPrefilter( true ).build().clusterPrefilter() );
    }

    @org.junit.jupiter.api.Test
    void clusterPrefilterBadValueStaysOff() {
        final java.util.Properties bad = new java.util.Properties();
        bad.setProperty( "wikantik.bundle.cluster_prefilter.enabled", "yes please" );
        org.junit.jupiter.api.Assertions.assertFalse( KnowledgeMcpInitializer.clusterPrefilterEnabled( bad ) );
    }

    @org.junit.jupiter.api.Test
    void clusterPrefilterAcceptsOnlyTrueAndFalseWords() {
        final java.util.Properties yes = new java.util.Properties();
        yes.setProperty( "wikantik.bundle.cluster_prefilter.enabled", "yes" );
        org.junit.jupiter.api.Assertions.assertFalse( KnowledgeMcpInitializer.clusterPrefilterEnabled( yes ) );
        final java.util.Properties on = new java.util.Properties();
        on.setProperty( "wikantik.bundle.cluster_prefilter.enabled", " On " );
        org.junit.jupiter.api.Assertions.assertFalse( KnowledgeMcpInitializer.clusterPrefilterEnabled( on ) );
        final java.util.Properties t = new java.util.Properties();
        t.setProperty( "wikantik.bundle.cluster_prefilter.enabled", " TRUE " );
        org.junit.jupiter.api.Assertions.assertTrue( KnowledgeMcpInitializer.clusterPrefilterEnabled( t ) );
    }
}
