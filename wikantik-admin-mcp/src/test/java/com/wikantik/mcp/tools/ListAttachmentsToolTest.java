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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ListAttachmentsToolTest extends AttachmentToolTestBase {

    private ListAttachmentsTool tool;

    @BeforeEach
    void setUp() {
        startEngine();
        tool = new ListAttachmentsTool( service() );
    }

    @SuppressWarnings( "unchecked" )
    @Test
    void listsAttachmentsWithMetadata() throws Exception {
        engine.saveText( "ListPage", "x" );
        final var att = com.wikantik.api.spi.Wiki.contents().attachment( engine, "ListPage", "a.png" );
        att.setAuthor( "alice" );
        attachments.storeAttachment( att, new ByteArrayInputStream( PNG ) );

        final var r = tool.execute( Map.of( "slug", "ListPage" ) );
        assertFalse( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        final Map< String, Object > d = dataOf( r );
        assertEquals( "ListPage", d.get( "page" ) );
        assertEquals( 1.0, d.get( "count" ) );
        final Map< String, Object > a = ( ( List< Map< String, Object > > ) d.get( "attachments" ) ).get( 0 );
        assertEquals( "ListPage/a.png", a.get( "name" ) );
        assertEquals( "a.png", a.get( "fileName" ) );
        assertEquals( (double) PNG.length, a.get( "size" ) );
        assertEquals( 1.0, a.get( "version" ) );
        assertEquals( "/attach/ListPage/a.png", a.get( "url" ) );
        assertEquals( "alice", a.get( "author" ) );
        assertNotNull( a.get( "lastModified" ) );
    }

    @Test
    void emptyPageListsNothing() throws Exception {
        engine.saveText( "EmptyList", "x" );
        final var d = dataOf( tool.execute( Map.of( "slug", "EmptyList" ) ) );
        assertEquals( 0.0, d.get( "count" ) );
    }

    @Test
    void missingPageIsAnError() {
        final var r = tool.execute( Map.of( "slug", "Nope" ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "Page not found: Nope" ), textOf( r ) );
    }

    @Test
    void definitionIsReadOnly() {
        final var def = tool.definition();
        assertEquals( "list_attachments", def.name() );
        assertTrue( def.annotations().readOnlyHint() );
    }

    @Test
    void lowercaseSlugOfExistingPageIsRefused() throws Exception {
        engine.saveText( "CasePage", "x" );
        final var r = tool.execute( Map.of( "slug", "casePage" ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertTrue( textOf( r ).contains( "case-sensitive" ), textOf( r ) );
    }
}
