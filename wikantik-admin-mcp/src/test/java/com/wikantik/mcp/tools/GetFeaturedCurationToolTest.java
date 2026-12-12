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
import com.wikantik.featured.EngagementSettings;
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Unit tests for {@link GetFeaturedCurationTool}. */
class GetFeaturedCurationToolTest {

    private static JsonObject json( final McpSchema.CallToolResult r ) {
        return new Gson().fromJson( ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text(), JsonObject.class );
    }

    @Test
    void definition_isReadOnlyWithNoArgumentsAndNamesThePlugin() {
        final McpSchema.Tool d = new GetFeaturedCurationTool( () -> null ).definition();
        assertEquals( "get_featured_curation", d.name() );
        assertTrue( d.annotations().readOnlyHint() );
        assertTrue( d.description().contains( "[{FeaturedPages}]" ) );
        assertTrue( d.description().contains( "Main" ) );
    }

    @Test
    void returnsConfigAndSelection() {
        final FeaturedSelection service = mock( FeaturedSelection.class );
        when( service.config() ).thenReturn( new CurationConfig( "curated",
                List.of( new CuratedEntry( "01ABC", "T", null ) ), new EngagementSettings( 14, "visitors", 5 ),
                "alice", Instant.parse( "2026-12-12T00:00:00Z" ) ) );
        when( service.select( FeaturedSelection.MAX_CAP ) )
                .thenReturn( List.of( new FeaturedPage( "01ABC", "Slug", "T", "S" ) ) );

        final McpSchema.CallToolResult r = new GetFeaturedCurationTool( () -> service ).execute( Map.of() );

        assertFalse( Boolean.TRUE.equals( r.isError() ) );
        final JsonObject out = json( r );
        final JsonObject config = out.getAsJsonObject( "config" );
        assertEquals( "curated", config.get( "source" ).getAsString() );
        assertEquals( "01ABC", config.getAsJsonArray( "curated" ).get( 0 ).getAsJsonObject().get( "id" ).getAsString() );
        assertEquals( 14, config.getAsJsonObject( "engagement" ).get( "days" ).getAsInt() );
        assertEquals( "alice", config.get( "updatedBy" ).getAsString() );
        assertEquals( "Slug", out.getAsJsonArray( "selection" ).get( 0 ).getAsJsonObject().get( "slug" ).getAsString() );
    }

    @Test
    void nullService_isAnError() {
        final McpSchema.CallToolResult r = new GetFeaturedCurationTool( () -> null ).execute( Map.of() );
        assertTrue( r.isError() );
        assertTrue( ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text().contains( "not available" ) );
    }
}
