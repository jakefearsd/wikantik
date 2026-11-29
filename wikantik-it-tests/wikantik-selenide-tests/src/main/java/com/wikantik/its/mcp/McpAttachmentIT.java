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
package com.wikantik.its.mcp;

import com.wikantik.its.environment.Env;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Wire-level cycle for the attachment tools: an agent creates a page, uploads an image, sees it listed, fetches
 * the bytes back over HTTP, renames it, deletes it, and is refused on a system page.
 */
public class McpAttachmentIT extends WithMcpTestSetup {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==" );

    private static byte[] fetch( final String page, final String file ) throws Exception {
        final HttpResponse< byte[] > resp = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder( URI.create( Env.TESTS_BASE_URL + "/attach/" + page + "/" + file ) ).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray() );
        Assertions.assertEquals( 200, resp.statusCode(), "GET /attach/" + page + "/" + file );
        return resp.body();
    }

    @SuppressWarnings( "unchecked" )
    @Test
    public void uploadListFetchRenameDeleteCycle() throws Exception {
        final String page = uniquePageName( "AttachIT" ).replace( "_", "" );
        mcp.importPage( page, "# Attachment cycle\n\nbody\n" );

        final Map< String, Object > up = mcp.callTool( "upload_attachment", Map.of(
                "slug", page, "fileName", "pixel.png",
                "contentBase64", Base64.getEncoder().encodeToString( PNG ),
                "changeNote", "IT upload" ) );
        Assertions.assertEquals( Boolean.TRUE, up.get( "uploaded" ), String.valueOf( up ) );
        Assertions.assertEquals( "/attach/" + page + "/pixel.png", up.get( "url" ) );
        Assertions.assertEquals( "![pixel](pixel.png)", up.get( "markdown" ) );

        final Map< String, Object > listed = mcp.callTool( "list_attachments", Map.of( "slug", page ) );
        Assertions.assertEquals( 1.0, ( ( Number ) listed.get( "count" ) ).doubleValue() );
        final Map< String, Object > first = ( ( List< Map< String, Object > > ) listed.get( "attachments" ) ).get( 0 );
        Assertions.assertEquals( "pixel.png", first.get( "fileName" ) );

        Assertions.assertArrayEquals( PNG, fetch( page, "pixel.png" ), "downloaded bytes must match the upload" );

        final Map< String, Object > dup = mcp.callToolExpectingError( "upload_attachment", Map.of(
                "slug", page, "fileName", "pixel.png", "contentBase64", Base64.getEncoder().encodeToString( PNG ) ) );
        Assertions.assertTrue( String.valueOf( dup ).contains( "already exists" ), String.valueOf( dup ) );

        final Map< String, Object > ren = mcp.callTool( "rename_attachment", Map.of(
                "slug", page, "oldName", "pixel.png", "newName", "dot.png" ) );
        Assertions.assertEquals( Boolean.TRUE, ren.get( "renamed" ), String.valueOf( ren ) );
        Assertions.assertArrayEquals( PNG, fetch( page, "dot.png" ) );

        final Map< String, Object > noConfirm = mcp.callToolExpectingError( "delete_attachment", Map.of(
                "slug", page, "fileName", "dot.png", "confirm", false ) );
        Assertions.assertTrue( String.valueOf( noConfirm ).contains( "not confirmed" ), String.valueOf( noConfirm ) );

        final Map< String, Object > del = mcp.callTool( "delete_attachment", Map.of(
                "slug", page, "fileName", "dot.png", "confirm", true ) );
        Assertions.assertEquals( Boolean.TRUE, del.get( "deleted" ), String.valueOf( del ) );
        final Map< String, Object > after = mcp.callTool( "list_attachments", Map.of( "slug", page ) );
        Assertions.assertEquals( 0.0, ( ( Number ) after.get( "count" ) ).doubleValue() );
    }

    @Test
    public void systemPageRefusesAttachmentWrites() {
        final Map< String, Object > refused = mcp.callToolExpectingError( "upload_attachment", Map.of(
                "slug", "TextFormattingRules", "fileName", "pixel.png",
                "contentBase64", Base64.getEncoder().encodeToString( PNG ) ) );
        Assertions.assertTrue( String.valueOf( refused ).contains( "system page" ), String.valueOf( refused ) );
    }

    @Test
    public void uploadToMissingPageIsRefused() {
        final Map< String, Object > refused = mcp.callToolExpectingError( "upload_attachment", Map.of(
                "slug", "NoSuchPageForAttachIT", "fileName", "pixel.png",
                "contentBase64", Base64.getEncoder().encodeToString( PNG ) ) );
        Assertions.assertTrue( String.valueOf( refused ).contains( "Page not found" ), String.valueOf( refused ) );
    }

    @Test
    public void lowercaseSlugOfExistingPageIsRefused() {
        final String page = uniquePageName( "AttachCaseIT" ).replace( "_", "" );
        mcp.importPage( page, "# Case\n\nbody\n" );
        final String wrongCase = Character.toLowerCase( page.charAt( 0 ) ) + page.substring( 1 );
        final Map< String, Object > refused = mcp.callToolExpectingError( "upload_attachment", Map.of(
                "slug", wrongCase, "fileName", "pixel.png",
                "contentBase64", Base64.getEncoder().encodeToString( PNG ) ) );
        Assertions.assertTrue( String.valueOf( refused ).contains( "case-sensitive" ), String.valueOf( refused ) );
    }
}
