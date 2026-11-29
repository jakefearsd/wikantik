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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RenameAttachmentToolTest extends AttachmentToolTestBase {

    private RenameAttachmentTool tool;

    @BeforeEach
    void setUp() throws Exception {
        startEngine();
        tool = new RenameAttachmentTool( service() );
        engine.saveText( "RenPage", "x" );
        attachments.storeAttachment( com.wikantik.api.spi.Wiki.contents().attachment( engine, "RenPage", "old.png" ),
                new ByteArrayInputStream( PNG ) );
    }


    private io.modelcontextprotocol.spec.McpSchema.CallToolResult rename( final String o, final String n ) {
        return tool.execute( Map.of( "slug", "RenPage", "oldName", o, "newName", n ) );
    }

    @Test
    void renamesAndKeepsBytes() throws Exception {
        final var r = CallerIdentity.runAs( "agent-x", () -> rename( "old.png", "new.png" ) );
        assertFalse( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        final var d = dataOf( r );
        assertEquals( true, d.get( "renamed" ) );
        assertEquals( "old.png", d.get( "oldName" ) );
        assertEquals( "new.png", d.get( "newName" ) );
        assertEquals( "/attach/RenPage/new.png", d.get( "url" ) );
        assertNull( attachments.getAttachmentInfo( "RenPage/old.png" ) );
        assertArrayEquals( PNG, read( "RenPage", "new.png" ) );
        assertEquals( "agent:agent-x", attachments.getAttachmentInfo( "RenPage/new.png" ).getAuthor() );
    }

    @Test
    void extensionMismatchIsRefused() throws Exception {
        final var r = rename( "old.png", "new.jpg" );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "Extension mismatch" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "RenPage/old.png" ) );
    }

    @Test
    void invalidNewNameIsRefused() {
        final var r = rename( "old.png", "bad name.png" );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "a-zA-Z0-9._-" ), textOf( r ) );
    }

    @Test
    void targetExistsIsRefused() throws Exception {
        attachments.storeAttachment( com.wikantik.api.spi.Wiki.contents().attachment( engine, "RenPage", "other.png" ),
                new ByteArrayInputStream( new byte[] { 9 } ) );
        final var r = rename( "old.png", "other.png" );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "already exists" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "RenPage/old.png" ) );
    }

    @Test
    void oldMissingIsRefused() {
        final var r = rename( "ghost.png", "new.png" );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "Attachment not found: RenPage/ghost.png" ), textOf( r ) );
    }

    @Test
    void systemPageIsRefused() {
        final var r = new RenameAttachmentTool( service( "RenPage"::equals ) )
                .execute( Map.of( "slug", "RenPage", "oldName", "old.png", "newName", "new.png" ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ) );
        assertTrue( textOf( r ).contains( "system page" ), textOf( r ) );
    }

    @Test
    void definitionNamed() {
        assertEquals( "rename_attachment", tool.definition().name() );
    }

    @Test
    void pathInOldNameCannotReachAnotherPagesAttachment() throws Exception {
        engine.saveText( "Left", "x" );
        engine.saveText( "LeftMenu", "sys" );
        attachments.storeAttachment( com.wikantik.api.spi.Wiki.contents().attachment( engine, "LeftMenu", "x.png" ),
                new ByteArrayInputStream( PNG ) );
        final var r = tool.execute( Map.of( "slug", "Left", "oldName", "Menu/x.png", "newName", "y.png" ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertTrue( textOf( r ).contains( "'/'" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "LeftMenu/x.png" ) );
        assertNull( attachments.getAttachmentInfo( "LeftMenu/y.png" ) );
    }

    @Test
    void lowercaseSlugOfExistingPageIsRefused() throws Exception {
        final var r = tool.execute( Map.of( "slug", "renPage", "oldName", "old.png", "newName", "new.png" ) );
        assertTrue( Boolean.TRUE.equals( r.isError() ), textOf( r ) );
        assertTrue( textOf( r ).contains( "case-sensitive" ), textOf( r ) );
        assertNotNull( attachments.getAttachmentInfo( "RenPage/old.png" ) );
        assertNull( attachments.getAttachmentInfo( "RenPage/new.png" ) );
    }
}
