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

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class UploadAttachmentToolTest extends AttachmentToolTestBase {

    private UploadAttachmentTool tool;

    @SuppressWarnings( "unchecked" )
    @BeforeEach
    void setUp() {
        startEngine();
        tool = newTool( systemPages::isSystemPage );
    }

    private UploadAttachmentTool newTool( final java.util.function.Predicate< String > systemPage ) {
        return new UploadAttachmentTool( service( systemPage ) );
    }

    private McpSchema.CallToolResult upload( final String slug, final String file, final String content ) {
        final Map< String, Object > args = new HashMap<>();
        args.put( "slug", slug );
        args.put( "fileName", file );
        args.put( "contentBase64", content );
        return tool.execute( args );
    }

    @Test
    void happyPathRoundTripThenOverwriteBumpsVersion() throws Exception {
        engine.saveText( "ImgPage", "hello" );
        final McpSchema.CallToolResult r = upload( "ImgPage", "pic.png", b64( PNG ) );
        assertFalse( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        final Map< String, Object > d = dataOf( r );
        assertEquals( true, d.get( "uploaded" ) );
        assertEquals( "ImgPage", d.get( "pageName" ) );
        assertEquals( "pic.png", d.get( "fileName" ) );
        assertEquals( (double) PNG.length, d.get( "size" ) );
        assertEquals( 1.0, d.get( "version" ) );
        assertEquals( "/attach/ImgPage/pic.png", d.get( "url" ) );
        assertEquals( "![pic](pic.png)", d.get( "markdown" ) );
        assertArrayEquals( PNG, read( "ImgPage", "pic.png" ) );

        final byte[] second = new byte[] { 1, 2, 3, 4 };
        final McpSchema.CallToolResult again = upload( "ImgPage", "pic.png", b64( second ) );
        assertTrue( Boolean.TRUE.equals( again.isError() ) );
        assertTrue( textOf( again ).contains( "already exists" ) && textOf( again ).contains( "overwrite=true" ), textOf( again ) );

        final Map< String, Object > args = new HashMap<>();
        args.put( "slug", "ImgPage" );
        args.put( "fileName", "pic.png" );
        args.put( "contentBase64", b64( second ) );
        args.put( "overwrite", true );
        final McpSchema.CallToolResult over = tool.execute( args );
        assertFalse( Boolean.TRUE.equals( over.isError() ), textOf( over ) );
        assertEquals( 2.0, dataOf( over ).get( "version" ) );
        assertArrayEquals( second, read( "ImgPage", "pic.png" ) );
    }

    @Test
    void embeddedMarkdownRendersToTheAttachmentUrl() throws Exception {
        engine.saveText( "RenderPage", "x" );
        upload( "RenderPage", "pic.png", b64( PNG ) );
        engine.saveText( "RenderPage", "![pic](pic.png)" );
        final String html = engine.getI18nHTML( "RenderPage" );
        assertTrue( html.contains( "attach" ) && html.contains( "RenderPage/pic.png" ), html );
    }

    @Test
    void stripsDataUriPrefixAndAcceptsMimeWhitespace() throws Exception {
        engine.saveText( "DataPage", "x" );
        final String enc = b64( PNG );
        final String wrapped = "data:image/png;base64," + enc.substring( 0, 20 ) + "\r\n" + enc.substring( 20 );
        final McpSchema.CallToolResult r = upload( "DataPage", "pic.png", wrapped );
        assertFalse( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertArrayEquals( PNG, read( "DataPage", "pic.png" ) );
    }

    @Test
    void invalidBase64IsRefused() throws Exception {
        engine.saveText( "BadB64", "x" );
        final McpSchema.CallToolResult r = upload( "BadB64", "pic.png", "!!!not base64!!!" );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).toLowerCase().contains( "base64" ), textOf( r ) );
    }

    @Test
    void emptyContentIsRefused() throws Exception {
        engine.saveText( "EmptyPage", "x" );
        final McpSchema.CallToolResult r = upload( "EmptyPage", "pic.png", "data:image/png;base64," );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).toLowerCase().contains( "empty" ), textOf( r ) );
    }

    @Test
    void oversizeBeyondHardCapIsRefused() throws Exception {
        engine.saveText( "BigPage", "x" );
        final byte[] big = new byte[ UploadAttachmentTool.MAX_BYTES + 1 ];
        final McpSchema.CallToolResult r = upload( "BigPage", "big.bin", b64( big ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "10485760" ) || textOf( r ).contains( "10 MiB" ), textOf( r ) );
        assertNull( attachments.getAttachmentInfo( "BigPage/big.bin" ) );
    }

    @SuppressWarnings( "unchecked" )
    @Test
    void operatorMaxSizeIsEnforced() throws Exception {
        stopEngine();
        startEngine( Map.entry( "wikantik.attachment.maxsize", "100" ) );
        tool = newTool( systemPages::isSystemPage );
        engine.saveText( "SmallCap", "x" );
        final McpSchema.CallToolResult r = upload( "SmallCap", "pic.png", b64( new byte[ 101 ] ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "100" ) && textOf( r ).toLowerCase().contains( "size" ), textOf( r ) );
    }

    @SuppressWarnings( "unchecked" )
    @Test
    void forbiddenTypeIsRefused() throws Exception {
        stopEngine();
        startEngine( Map.entry( "wikantik.attachment.forbidden", ".exe .svg" ) );
        tool = newTool( systemPages::isSystemPage );
        engine.saveText( "TypePage", "x" );
        final McpSchema.CallToolResult r = upload( "TypePage", "evil.svg", b64( PNG ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "may not be uploaded" ) && textOf( r ).contains( ".svg" ), textOf( r ) );
    }

    @Test
    void invalidFileNameIsRefusedCitingTheRule() throws Exception {
        engine.saveText( "NamePage", "x" );
        final McpSchema.CallToolResult r = upload( "NamePage", "my pic.tar.png", b64( PNG ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "a-zA-Z0-9._-" ) && textOf( r ).contains( "40" ) && textOf( r ).contains( "one period" ),
                textOf( r ) );
    }

    @Test
    void missingPageIsRefusedWithHint() {
        final McpSchema.CallToolResult r = upload( "NoSuchPage", "pic.png", b64( PNG ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "Page not found: NoSuchPage" ) && textOf( r ).contains( "write_pages" ), textOf( r ) );
    }

    @Test
    void systemPageIsRefused() throws Exception {
        engine.saveText( "SysPage", "x" );
        tool = newTool( "SysPage"::equals );
        final McpSchema.CallToolResult r = upload( "SysPage", "pic.png", b64( PNG ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "system page" ), textOf( r ) );
        assertNull( attachments.getAttachmentInfo( "SysPage/pic.png" ) );
    }

    @Test
    void invalidSlugIsRefused() {
        final McpSchema.CallToolResult r = upload( "bad name!", "pic.png", b64( PNG ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
    }

    @Test
    void authorComesFromCallerIdentity() throws Exception {
        engine.saveText( "AuthorPage", "x" );
        CallerIdentity.runAs( "claude-code", () -> upload( "AuthorPage", "pic.png", b64( PNG ) ) );
        assertEquals( "agent:claude-code", attachments.getAttachmentInfo( "AuthorPage/pic.png" ).getAuthor() );
        upload( "AuthorPage", "two.png", b64( PNG ) );
        assertEquals( "agent:unknown", attachments.getAttachmentInfo( "AuthorPage/two.png" ).getAuthor() );
    }

    @Test
    void definitionDocumentsEveryProperty() {
        final McpSchema.Tool def = tool.definition();
        assertEquals( "upload_attachment", def.name() );
        assertEquals( java.util.List.of( "slug", "fileName", "contentBase64" ),
                com.wikantik.mcp.ToolSchemas.required( def.inputSchema() ) );
        com.wikantik.mcp.ToolSchemas.properties( def.inputSchema() ).forEach( ( k, v ) -> {
            final Map< ?, ? > p = ( Map< ?, ? > ) v;
            assertNotNull( p.get( "description" ), k );
            assertNotNull( p.get( "examples" ), k );
        } );
    }

    @Test
    void lowercaseSlugOfExistingPageIsRefusedAndCannotDefeatOverwriteGuard() throws Exception {
        engine.saveText( "CaseUp", "x" );
        assertFalse( Boolean.TRUE.equals( upload( "CaseUp", "p.png", b64( PNG ) ).isError() ) );
        final McpSchema.CallToolResult r = upload( "caseUp", "p.png", b64( new byte[] { 9, 9, 9 } ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertTrue( textOf( r ).contains( "case-sensitive" ), textOf( r ) );
        assertArrayEquals( PNG, read( "CaseUp", "p.png" ) );
    }

    /** E20: a non-image attachment gets a plain link, not an image tag. */
    @Test
    void aNonImageAttachmentGetsALinkNotAnImageTag() throws Exception {
        engine.saveText( "DocPage", "hello" );
        final McpSchema.CallToolResult r = upload( "DocPage", "notes.txt", b64( new byte[] { 'h', 'i' } ) );
        assertFalse( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertEquals( "[notes](notes.txt)", dataOf( r ).get( "markdown" ) );
    }
}
