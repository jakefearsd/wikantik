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
import com.wikantik.TestEngine;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.SystemPageRegistry;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;

import java.io.InputStream;
import java.util.Map;

/** Shared fixture for the four attachment tool tests: a real {@link TestEngine} round-trip. */
abstract class AttachmentToolTestBase {

    static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==" );

    final Gson gson = new Gson();
    TestEngine engine;
    AttachmentManager attachments;
    PageManager pages;
    SystemPageRegistry systemPages;

    void startEngine( final Map.Entry< String, String >... props ) {
        engine = TestEngine.build( props );
        attachments = PageSubsystemBridge.fromLegacyEngine( engine ).attachments();
        pages = engine.getManager( PageManager.class );
        systemPages = engine.getManager( SystemPageRegistry.class );
    }

    /** The shared write service over the test engine, with a stubbed system page predicate. */
    com.wikantik.attachment.AttachmentWriteService service( final java.util.function.Predicate< String > systemPage ) {
        return new com.wikantik.attachment.AttachmentWriteService( engine, pages, attachments, systemPage );
    }

    com.wikantik.attachment.AttachmentWriteService service() {
        return com.wikantik.attachment.AttachmentWriteService.forEngine( engine );
    }

    @AfterEach
    void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    static String textOf( final McpSchema.CallToolResult r ) {
        // Gson HTML-escapes = ' < > & as \\uXXXX; undo it so assertions read like the message.
        return ( ( McpSchema.TextContent ) r.content().get( 0 ) ).text()
                .replace( "\\u003d", "=" ).replace( "\\u0027", "'" ).replace( "\\u003c", "<" )
                .replace( "\\u003e", ">" ).replace( "\\u0026", "&" );
    }

    @SuppressWarnings( "unchecked" )
    Map< String, Object > dataOf( final McpSchema.CallToolResult r ) {
        return gson.fromJson( textOf( r ), Map.class );
    }

    byte[] read( final String slug, final String file ) throws Exception {
        try ( InputStream in = attachments.getAttachmentStream( attachments.getAttachmentInfo( slug + "/" + file ) ) ) {
            return in.readAllBytes();
        }
    }

    static String b64( final byte[] b ) {
        return java.util.Base64.getEncoder().encodeToString( b );
    }
}
