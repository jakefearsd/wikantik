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
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DeleteAttachmentToolTest extends AttachmentToolTestBase {

    private DeleteAttachmentTool tool;

    @BeforeEach
    void setUp() throws Exception {
        startEngine();
        tool = new DeleteAttachmentTool( service() );
        engine.saveText( "DelPage", "x" );
        attachments.storeAttachment( com.wikantik.api.spi.Wiki.contents().attachment( engine, "DelPage", "a.png" ),
                new ByteArrayInputStream( PNG ) );
    }

    private Map< String, Object > args( final Object confirm ) {
        final Map< String, Object > m = new HashMap<>();
        m.put( "slug", "DelPage" );
        m.put( "fileName", "a.png" );
        if ( confirm != null ) {
            m.put( "confirm", confirm );
        }
        return m;
    }

    @Test
    void deletesWithConfirm() throws Exception {
        final var r = tool.execute( args( true ) );
        assertFalse( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertEquals( true, dataOf( r ).get( "deleted" ) );
        assertNull( attachments.getAttachmentInfo( "DelPage/a.png" ) );
    }

    @Test
    void refusesWithoutConfirm() throws Exception {
        final var r = tool.execute( args( null ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "not confirmed" ) && textOf( r ).contains( "confirm=true" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "DelPage/a.png" ) );
    }

    @Test
    void notFoundIsAnError() {
        final var m = args( true );
        m.put( "fileName", "zzz.png" );
        final var r = tool.execute( m );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "Attachment not found: DelPage/zzz.png" ), textOf( r ) );
    }

    @Test
    void systemPageIsRefused() throws Exception {
        final var r = new DeleteAttachmentTool( service( "DelPage"::equals ) ).execute( args( true ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "system page" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "DelPage/a.png" ) );
    }

    @Test
    void definitionIsDestructive() {
        assertEquals( "delete_attachment", tool.definition().name() );
        assertTrue( tool.definition().annotations().destructiveHint() );
    }

    @Test
    void pathInFileNameCannotReachAnotherPagesAttachment() throws Exception {
        engine.saveText( "Left", "x" );
        engine.saveText( "LeftMenu", "sys" );
        attachments.storeAttachment( com.wikantik.api.spi.Wiki.contents().attachment( engine, "LeftMenu", "x.png" ),
                new ByteArrayInputStream( PNG ) );
        final var m = args( true );
        m.put( "slug", "Left" );
        m.put( "fileName", "Menu/x.png" );
        final var r = new DeleteAttachmentTool( service( "LeftMenu"::equals ) ).execute( m );
        assertTrue( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertTrue( textOf( r ).contains( "'/'" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "LeftMenu/x.png" ) );
    }

    @Test
    void lowercaseSlugOfExistingPageIsRefused() throws Exception {
        final var m = args( true );
        m.put( "slug", "delPage" );
        final var r = tool.execute( m );
        assertTrue( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertTrue( textOf( r ).contains( "case-sensitive" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "DelPage/a.png" ) );
    }
}
