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

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.wikantik.featured.CuratedEntry;
import com.wikantik.featured.CurationConfig;
import com.wikantik.featured.CurationUpdate;
import com.wikantik.featured.EngagementSettings;
import com.wikantik.featured.FeaturedSelection;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unit tests for {@link SetFeaturedCurationTool}. */
class SetFeaturedCurationToolTest {

    private FeaturedSelection service;
    private SetFeaturedCurationTool tool;

    @BeforeEach
    void setUp() {
        service = mock( FeaturedSelection.class );
        tool = new SetFeaturedCurationTool( () -> service );
        tool.setDefaultAuthor( "agent-bot" );
        when( service.canonicalIdOf( "HybridRetrieval" ) ).thenReturn( Optional.of( "01HYB" ) );
        when( service.canonicalIdOf( "Nope" ) ).thenReturn( Optional.empty() );
        when( service.config() ).thenReturn( CurationConfig.defaults() );
        when( service.select( FeaturedSelection.MAX_CAP ) ).thenReturn( List.of() );
    }

    private static JsonObject json( final McpSchema.CallToolResult r ) {
        return new Gson().fromJson( ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text(), JsonObject.class );
    }

    private static String text( final McpSchema.CallToolResult r ) {
        return ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text();
    }

    private void updateReturns( final CurationConfig c, final List< String > warnings ) {
        when( service.update( any(), any(), any() ) ).thenReturn( new FeaturedSelection.UpdateResult( c, warnings ) );
    }

    @Test
    void definition_describesPluginAndNoPageEdit() {
        final McpSchema.Tool d = tool.definition();
        assertEquals( "set_featured_curation", d.name() );
        assertTrue( d.description().contains( "[{FeaturedPages}]" ) );
        assertTrue( d.description().contains( "Main" ) );
        assertTrue( d.description().contains( "edits no page" ) );
        assertFalse( d.annotations().readOnlyHint() );
    }

    @Test
    void slugEntry_isStoredAsCanonicalId_withAuthorAndMcpChannel() {
        updateReturns( new CurationConfig( "curated", List.of( new CuratedEntry( "01HYB", "T", null ) ),
                EngagementSettings.defaults(), "agent-bot", Instant.parse( "2026-12-12T00:00:00Z" ) ), List.of( "w1" ) );

        final McpSchema.CallToolResult r = tool.execute( Map.of( "source", "curated",
                "curated", List.of( Map.of( "slug", "HybridRetrieval", "title", "T" ) ) ) );

        assertFalse( Boolean.TRUE.equals( r.isError() ), text( r ) );
        final ArgumentCaptor< CurationUpdate > cap = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( service ).update( cap.capture(), eq( "agent-bot" ), eq( "mcp" ) );
        assertEquals( "curated", cap.getValue().source() );
        assertEquals( List.of( new CuratedEntry( "01HYB", "T", null ) ), cap.getValue().curated() );
        assertNull( cap.getValue().engagement() );
        final JsonObject out = json( r );
        assertEquals( "01HYB", out.getAsJsonObject( "config" ).getAsJsonArray( "curated" ).get( 0 )
                .getAsJsonObject().get( "id" ).getAsString() );
        assertEquals( "w1", out.getAsJsonArray( "warnings" ).get( 0 ).getAsString() );
        assertTrue( out.has( "selection" ) );
    }

    @Test
    void blankOverridesMeanNoOverride_andAnEntryWithoutIdOrSlugIsRefusedWithTheSharedMessage() {
        updateReturns( CurationConfig.defaults(), List.of() );
        tool.execute( Map.of( "source", " ",
                "curated", List.of( Map.of( "id", "01HYB", "title", "", "summary", " " ) ) ) );
        final ArgumentCaptor< CurationUpdate > cap = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( service ).update( cap.capture(), any(), any() );
        assertNull( cap.getValue().source() );
        assertEquals( List.of( new CuratedEntry( "01HYB", null, null ) ), cap.getValue().curated() );

        final McpSchema.CallToolResult r = tool.execute( Map.of( "curated", List.of( Map.of( "title", "orphan" ) ) ) );
        assertTrue( r.isError() );
        assertTrue( text( r ).contains( "each curated entry needs an id or a slug" ), text( r ) );
    }

    @Test
    void omittedArguments_meanKeep() {
        updateReturns( CurationConfig.defaults(), List.of() );
        tool.execute( Map.of() );
        final ArgumentCaptor< CurationUpdate > cap = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( service ).update( cap.capture(), any(), any() );
        assertNull( cap.getValue().source() );
        assertNull( cap.getValue().curated() );
        assertNull( cap.getValue().engagement() );
    }

    @Test
    void engagement_mergesOntoCurrentSettings() {
        updateReturns( CurationConfig.defaults(), List.of() );
        tool.execute( Map.of( "engagement", Map.of( "days", 7 ) ) );
        final ArgumentCaptor< CurationUpdate > cap = ArgumentCaptor.forClass( CurationUpdate.class );
        verify( service ).update( cap.capture(), any(), any() );
        assertEquals( new EngagementSettings( 7, "reading", 3 ), cap.getValue().engagement() );
    }

    @Test
    void unknownCanonicalId_fromService_isErrorWithMessage() {
        when( service.update( any(), any(), any() ) )
                .thenThrow( new IllegalArgumentException( "unknown canonical id(s): 01ZZZ" ) );
        final McpSchema.CallToolResult r = tool.execute( Map.of( "curated", List.of( Map.of( "id", "01ZZZ" ) ) ) );
        assertTrue( r.isError() );
        assertTrue( text( r ).contains( "unknown canonical id(s): 01ZZZ" ) );
    }

    @Test
    void unknownSlug_isErrorAndNothingSaved() {
        final McpSchema.CallToolResult r = tool.execute( Map.of( "curated", List.of( Map.of( "slug", "Nope" ) ) ) );
        assertTrue( r.isError() );
        assertTrue( text( r ).contains( "unknown page slug: Nope" ) );
        verify( service, never() ).update( any(), any(), any() );
    }

    @Test
    void malformedArguments_areErrorsNotExceptions() {
        for ( final Map< String, Object > args : List.< Map< String, Object > >of(
                Map.of( "curated", List.of( Map.of( "title", "no id" ) ) ),
                Map.of( "curated", "notAList" ),
                Map.of( "curated", List.of( "str" ) ),
                Map.of( "engagement", "x" ),
                Map.of( "engagement", Map.of( "days", "seven" ) ),
                Map.of( "engagement", Map.of( "days", 1.5 ) ),
                Map.of( "source", 5 ) ) ) {
            final McpSchema.CallToolResult r = tool.execute( args );
            assertTrue( r.isError(), "expected error for " + args );
        }
        verify( service, never() ).update( any(), any(), any() );
    }

    @Test
    void nullService_isError() {
        final SetFeaturedCurationTool t = new SetFeaturedCurationTool( () -> null );
        final McpSchema.CallToolResult r = t.execute( Map.of() );
        assertTrue( r.isError() );
        assertTrue( text( r ).contains( "not available" ) );
    }
}
