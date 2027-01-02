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
package com.wikantik.tools;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith( MockitoExtension.class )
class OpenApiDocumentTest {

    @Mock HttpServletRequest request;

    @Test
    void rendersValidOpenApi31Document() {
        final Properties props = new Properties();
        props.setProperty( "wikantik.public.baseURL", "https://wiki.example.com" );
        final ToolsConfig config = new ToolsConfig( props );

        final String json = OpenApiDocument.render( request, config );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();

        assertEquals( "3.1.0", root.get( "openapi" ).getAsString() );
        assertTrue( root.has( "info" ) );
        assertTrue( root.has( "paths" ) );
        assertTrue( root.has( "components" ) );
    }

    /** ICL-04: programs get the inside address, whatever address the document was asked for at; people's links stay public. */
    @Test
    void serverUrlIsTheInsideAddressWhenOneIsSet() {
        final Properties wiki = new Properties();
        wiki.setProperty( "wikantik.internal.baseURL", "http://wiki.lan:8080/" );
        final Properties own = new Properties();
        own.setProperty( "wikantik.public.baseURL", "https://wiki.example.com" );
        final ToolsConfig config = new ToolsConfig( own ).withInternalBaseUrlOf( wiki );

        assertEquals( "http://wiki.lan:8080/tools", serverUrl( config ) );
        assertEquals( "https://wiki.example.com/wiki/Main", ResultShaper.citationUrl( "Main", request, config.publicBaseUrl() ) );
        assertEquals( "https://wiki.example.com/tools", serverUrl( new ToolsConfig( own ).withInternalBaseUrlOf( new Properties() ) ) );
    }

    private String serverUrl( final ToolsConfig config ) {
        return JsonParser.parseString( OpenApiDocument.render( request, config ) ).getAsJsonObject()
                .getAsJsonArray( "servers" ).get( 0 ).getAsJsonObject().get( "url" ).getAsString();
    }

    @Test
    void exposesSearchAndGetPageOperations() {
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject paths = root.getAsJsonObject( "paths" );

        assertTrue( paths.has( "/search_wiki" ) );
        assertTrue( paths.has( "/page/{name}" ) );
        assertEquals( "search_wiki", paths.getAsJsonObject( "/search_wiki" )
                .getAsJsonObject( "post" ).get( "operationId" ).getAsString() );
        assertEquals( "get_page", paths.getAsJsonObject( "/page/{name}" )
                .getAsJsonObject( "get" ).get( "operationId" ).getAsString() );
    }

    @Test
    void declaresBearerSecurityScheme() {
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject scheme = root.getAsJsonObject( "components" )
                .getAsJsonObject( "securitySchemes" )
                .getAsJsonObject( "bearerAuth" );
        assertEquals( "http", scheme.get( "type" ).getAsString() );
        assertEquals( "bearer", scheme.get( "scheme" ).getAsString() );
    }

    @Test
    void usesPublicBaseUrlForServerWhenConfigured() {
        final Properties props = new Properties();
        props.setProperty( "wikantik.public.baseURL", "https://wiki.example.com/" );
        final ToolsConfig config = new ToolsConfig( props );

        final String json = OpenApiDocument.render( request, config );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final String url = root.getAsJsonArray( "servers" )
                .get( 0 ).getAsJsonObject().get( "url" ).getAsString();
        assertEquals( "https://wiki.example.com/tools", url );
    }

    @Test
    void fallsBackToRequestHostWhenNoBaseUrl() {
        when( request.getScheme() ).thenReturn( "http" );
        when( request.getServerName() ).thenReturn( "localhost" );
        when( request.getServerPort() ).thenReturn( 8080 );
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final String url = root.getAsJsonArray( "servers" )
                .get( 0 ).getAsJsonObject().get( "url" ).getAsString();
        assertEquals( "http://localhost:8080/tools", url );
    }

    @Test
    void searchOperationCarriesWorkedExamplesForAgents() {
        // AG-Phase 6: every tool's request/response carries a worked example so
        // OpenAPI clients see a concrete payload, not just a typed schema.
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject searchOp = root.getAsJsonObject( "paths" )
                .getAsJsonObject( "/search_wiki" )
                .getAsJsonObject( "post" );

        // Request body example
        final JsonObject reqContent = searchOp.getAsJsonObject( "requestBody" )
                .getAsJsonObject( "content" )
                .getAsJsonObject( "application/json" );
        assertTrue( reqContent.has( "example" ),
                "search_wiki request body must include a worked example for agent first-call success" );

        // 200 response example
        final JsonObject okContent = searchOp.getAsJsonObject( "responses" )
                .getAsJsonObject( "200" )
                .getAsJsonObject( "content" )
                .getAsJsonObject( "application/json" );
        assertTrue( okContent.has( "example" ),
                "search_wiki 200 response must include a worked example" );
    }

    @Test
    void getPageOperationCarriesWorkedExamplesForAgents() {
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject getPageOp = root.getAsJsonObject( "paths" )
                .getAsJsonObject( "/page/{name}" )
                .getAsJsonObject( "get" );

        // Path/query parameters carry per-parameter examples
        final var params = getPageOp.getAsJsonArray( "parameters" );
        boolean anyParamHasExample = false;
        for ( int i = 0; i < params.size(); i++ ) {
            if ( params.get( i ).getAsJsonObject().has( "example" ) ) {
                anyParamHasExample = true;
                break;
            }
        }
        assertTrue( anyParamHasExample, "get_page parameters must include at least one example" );

        // 200 response example
        final JsonObject okContent = getPageOp.getAsJsonObject( "responses" )
                .getAsJsonObject( "200" )
                .getAsJsonObject( "content" )
                .getAsJsonObject( "application/json" );
        assertTrue( okContent.has( "example" ),
                "get_page 200 response must include a worked example" );
    }

    @Test
    void searchResultSchemaIncludesContributingChunksAndRelatedPages() {
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final JsonObject schemas = root.getAsJsonObject( "components" )
                .getAsJsonObject( "schemas" );

        assertTrue( schemas.has( "ContributingChunk" ), "ContributingChunk schema must be present" );
        assertTrue( schemas.has( "RelatedPageHint" ), "RelatedPageHint schema must be present" );

        final JsonObject searchResultProps = schemas.getAsJsonObject( "SearchResult" )
                .getAsJsonObject( "properties" );
        assertTrue( searchResultProps.has( "contributingChunks" ), "SearchResult must have contributingChunks" );
        assertTrue( searchResultProps.has( "relatedPages" ), "SearchResult must have relatedPages" );

        final String chunksRef = searchResultProps.getAsJsonObject( "contributingChunks" )
                .getAsJsonObject( "items" ).get( "$ref" ).getAsString();
        assertEquals( "#/components/schemas/ContributingChunk", chunksRef );

        final String relatedRef = searchResultProps.getAsJsonObject( "relatedPages" )
                .getAsJsonObject( "items" ).get( "$ref" ).getAsString();
        assertEquals( "#/components/schemas/RelatedPageHint", relatedRef );
    }

    @Test
    void serverUrlFallsBackToBarePathWhenNoBaseUrlOrRequest() {
        final String json = OpenApiDocument.render( null, new ToolsConfig( new Properties() ) );
        final JsonObject root = JsonParser.parseString( json ).getAsJsonObject();
        final String url = root.getAsJsonArray( "servers" ).get( 0 ).getAsJsonObject().get( "url" ).getAsString();
        assertEquals( "/tools", url );
    }

    @Test
    void authorIsDocumentedAsADisplayNameNotALogin() {
        final String json = OpenApiDocument.render( request, new ToolsConfig( new Properties() ) );

        assertFalse( json.contains( "Last author login" ), json );
        assertTrue( json.contains( "Display name of the last author, when recorded" ), json );
    }

    @Test
    void bothAnswersDescribeTheApprovalObject() {
        final JsonObject schemas = JsonParser.parseString(
                        OpenApiDocument.render( request, new ToolsConfig( new Properties() ) ) ).getAsJsonObject()
                .getAsJsonObject( "components" ).getAsJsonObject( "schemas" );

        assertTrue( schemas.has( "Approval" ), "no Approval schema in " + schemas.keySet() );
        final JsonObject approval = schemas.getAsJsonObject( "Approval" ).getAsJsonObject( "properties" );
        assertEquals( java.util.List.of( "state", "version", "at", "by", "item", "url", "changed" ),
                java.util.List.copyOf( approval.keySet() ) );
        assertEquals( "[\"draft\",\"approved\",\"changed_since_approval\",\"built\",\"changed_since_built\"]",
                approval.getAsJsonObject( "state" ).get( "enum" ).toString() );
        for ( final String answer : java.util.List.of( "SearchResult", "PageContent" ) ) {
            final JsonObject property = schemas.getAsJsonObject( answer ).getAsJsonObject( "properties" )
                    .getAsJsonObject( "approval" );
            assertNotNull( property, answer + " has no approval property" );
            assertEquals( "#/components/schemas/Approval", property.get( "$ref" ).getAsString() );
        }
    }

    // ---- mutation-driven additions ----

    private String serverUrlFor( final String scheme, final int port ) {
        when( request.getScheme() ).thenReturn( scheme );
        when( request.getServerName() ).thenReturn( "h.example" );
        when( request.getServerPort() ).thenReturn( port );
        final JsonObject root = JsonParser.parseString( OpenApiDocument.render( request, new ToolsConfig( new Properties() ) ) )
                .getAsJsonObject();
        return root.getAsJsonArray( "servers" ).get( 0 ).getAsJsonObject().get( "url" ).getAsString();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource( { "http,80,http://h.example/tools", "https,443,https://h.example/tools",
            "http,443,http://h.example:443/tools", "https,80,https://h.example:80/tools",
            "http,8080,http://h.example:8080/tools" } )
    void serverUrlOmitsThePortOnlyWhenItIsTheSchemesDefault( final String scheme, final int port, final String expected ) {
        assertEquals( expected, serverUrlFor( scheme, port ) );
    }

    @Test
    void infoBlockNamesTheServerAndStatesThatTheToolsActAsAnAnonymousReader() {
        final JsonObject info = JsonParser.parseString( OpenApiDocument.render( request, new ToolsConfig( new Properties() ) ) )
                .getAsJsonObject().getAsJsonObject( "info" );
        assertEquals( "Wikantik Tool Server", info.get( "title" ).getAsString() );
        assertFalse( info.get( "version" ).getAsString().isBlank() );
        assertTrue( info.get( "description" ).getAsString().contains( "signed-out reader" ),
                "the document must tell clients which visibility rule the tools apply" );
    }
}
