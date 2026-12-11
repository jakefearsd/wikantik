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
package com.wikantik.attachment;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.attachment.AttachmentWriteService.Caller;
import com.wikantik.attachment.AttachmentWriteService.Reason;
import com.wikantik.attachment.AttachmentWriteService.Stored;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The attachment rules every write surface shares (REST endpoint, admin MCP tools), on a real engine. */
class AttachmentWriteServiceTest {

    private static final byte[] DATA = "png-bytes".getBytes( StandardCharsets.UTF_8 );
    private static final Caller AGENT = Caller.agent( "agent:claude-code" );
    private static final Caller SESSION = Caller.session( false );

    private TestEngine engine;
    private AttachmentManager attachments;
    private AttachmentWriteService service;

    @BeforeEach
    void setUp() throws Exception {
        start( Map.entry( "wikantik.systemPages.extraPatterns", "SysPage" ),
               Map.entry( "wikantik.attachment.maxsize", "1000" ),
               Map.entry( "wikantik.attachment.forbidden", ".exe" ) );
    }

    @SafeVarargs
    private void start( final Map.Entry< String, String >... props ) throws Exception {
        if ( engine != null ) {
            engine.stop();
        }
        engine = TestEngine.build( props );
        engine.saveText( "ContentPage", "body" );
        engine.saveText( "SysPage", "system" );
        attachments = engine.getManager( AttachmentManager.class );
        service = AttachmentWriteService.forEngine( engine );
    }

    @AfterEach
    void tearDown() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    private Stored upload( final Caller caller, final String page, final String file, final byte[] bytes,
                           final boolean overwrite ) throws Exception {
        return service.upload( caller, page, file, bytes.length, null, overwrite, new ByteArrayInputStream( bytes ) );
    }

    private static Reason refused( final Executable call ) {
        return assertThrows( AttachmentRefusedException.class, call ).reason();
    }

    private byte[] read( final String page, final String file ) throws Exception {
        try ( InputStream in = attachments.getAttachmentStream( attachments.getAttachmentInfo( page + "/" + file ) ) ) {
            return in.readAllBytes();
        }
    }

    // ----- upload -----

    @Test
    void sessionUploadRefusesPathSeparatorsInTheFileNameAsInvalid() throws Exception {
        // Without this rule the storage chokepoint throws a ProviderException that surfaces as a 500 carrying an i18n key.
        for ( final String name : new String[] { "sub/evil.png", "../x.png", "..\\x.png", "a\0b.png" } ) {
            assertEquals( Reason.INVALID, refused( () -> upload( SESSION, "ContentPage", name, DATA, true ) ), name );
        }
        assertNull( attachments.getAttachmentInfo( "ContentPage/sub/evil.png" ) );
    }

    @Test
    void agentUploadStoresBytesAuthorAndChangeNote() throws Exception {
        final Stored s = service.upload( AGENT, "ContentPage", "pic.png", DATA.length, "add diagram", false,
                new ByteArrayInputStream( DATA ) );
        assertEquals( "ContentPage", s.pageName() );
        assertEquals( "pic.png", s.fileName() );
        assertEquals( DATA.length, s.size() );
        assertEquals( 1, s.version() );
        assertArrayEquals( DATA, read( "ContentPage", "pic.png" ) );
        final Attachment att = attachments.getAttachmentInfo( "ContentPage/pic.png" );
        assertEquals( "agent:claude-code", att.getAuthor() );
        assertEquals( "add diagram", att.getAttribute( Page.CHANGENOTE ) );
    }

    @Test
    void existingNameNeedsOverwrite() throws Exception {
        upload( AGENT, "ContentPage", "pic.png", DATA, false );
        final AttachmentRefusedException e = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "ContentPage", "pic.png", DATA, false ) );
        assertEquals( Reason.CONFLICT, e.reason() );
        assertTrue( e.getMessage().contains( "already exists" ), e.getMessage() );
        assertEquals( 2, upload( AGENT, "ContentPage", "pic.png", DATA, true ).version() );
    }

    @Test
    void agentNeedsAnExistingPageInItsExactSpelling() {
        final AttachmentRefusedException missing = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "NoSuchPage", "pic.png", DATA, false ) );
        assertEquals( Reason.NOT_FOUND, missing.reason() );
        assertTrue( missing.getMessage().contains( "Page not found: NoSuchPage" ), missing.getMessage() );
        assertTrue( missing.getMessage().contains( "case-sensitive" ), missing.getMessage() );
        // The attachment manager would resolve these spellings to ContentPage / SysPage.
        assertEquals( Reason.NOT_FOUND, refused( () -> upload( AGENT, "contentPage", "pic.png", DATA, false ) ) );
        assertEquals( Reason.NOT_FOUND, refused( () -> upload( AGENT, "sysPage", "pic.png", DATA, false ) ) );
        // A path separator is no page name at all.
        assertEquals( Reason.INVALID, refused( () -> upload( AGENT, "Sys/Page", "pic.png", DATA, false ) ) );
    }

    @Test
    void agentMayNotWriteSystemPages() {
        final AttachmentRefusedException e = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "SysPage", "pic.png", DATA, false ) );
        assertEquals( Reason.FORBIDDEN, e.reason() );
        assertTrue( e.getMessage().contains( "system page" ), e.getMessage() );
    }

    @Test
    void agentFileNameMustBeValid() {
        final AttachmentRefusedException e = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "ContentPage", "my pic.png", DATA, false ) );
        assertEquals( Reason.INVALID, e.reason() );
        assertTrue( e.getMessage().contains( "a-zA-Z0-9._-" ) && e.getMessage().contains( "one period" ),
                e.getMessage() );
    }

    @Test
    void agentEmptyContentIsRefused() {
        assertEquals( Reason.INVALID, refused( () -> upload( AGENT, "ContentPage", "pic.png", new byte[ 0 ], false ) ) );
    }

    @Test
    void uploadPolicyAppliesToAgents() {
        final AttachmentRefusedException big = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "ContentPage", "big.png", new byte[ 1001 ], false ) );
        assertEquals( Reason.TOO_LARGE, big.reason() );
        assertTrue( big.getMessage().contains( "1000 bytes" ), big.getMessage() );
        final AttachmentRefusedException exe = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "ContentPage", "tool.exe", DATA, false ) );
        assertEquals( Reason.UNSUPPORTED_TYPE, exe.reason() );
        assertTrue( exe.getMessage().contains( "Files of type .exe may not be uploaded" ), exe.getMessage() );
    }

    /** E20: an active-content name is refused with resolved text, never the bare message key. */
    @Test
    void blockedActiveContentNameIsRefusedWithHumanText() {
        for ( final String name : new String[] { "page.html", "pic.svg" } ) {
            final AttachmentRefusedException e = assertThrows( AttachmentRefusedException.class,
                    () -> upload( AGENT, "ContentPage", name, DATA, false ), name );
            assertEquals( Reason.UNSUPPORTED_TYPE, e.reason() );
            assertFalse( e.getMessage().startsWith( "attach." ), e.getMessage() );
            assertTrue( e.getMessage().contains( "Unwanted file name" ), e.getMessage() );
        }
    }

    @Test
    void sessionAdminIsExemptFromPolicyButNotOthers() throws Exception {
        assertEquals( Reason.TOO_LARGE,
                refused( () -> upload( SESSION, "ContentPage", "big.png", new byte[ 1001 ], true ) ) );
        assertEquals( 1001, upload( Caller.session( true ), "ContentPage", "big.png", new byte[ 1001 ], true ).size() );
    }

    @Test
    void sessionUploadKeepsLegacyLatitude() throws Exception {
        // Session callers passed the page ACL check already; the agent guard rails do not apply to them.
        assertEquals( "SysPage", upload( SESSION, "SysPage", "pic.png", DATA, true ).pageName() );
        assertEquals( "My Photo.png", upload( SESSION, "ContentPage", "My Photo.png", DATA, true ).fileName() );
        // No agent attribution: the attachment manager records its own default author.
        assertFalse( String.valueOf( attachments.getAttachmentInfo( "ContentPage/My Photo.png" ).getAuthor() )
                .startsWith( "agent:" ) );
    }

    // ----- list -----

    @Test
    void listReturnsThePagesAttachments() throws Exception {
        upload( AGENT, "ContentPage", "a.png", DATA, false );
        upload( AGENT, "ContentPage", "b.png", DATA, false );
        final List< Attachment > list = service.list( AGENT, "ContentPage" );
        assertEquals( List.of( "a.png", "b.png" ), list.stream().map( Attachment::getFileName ).sorted().toList() );
        // Reading a system page's attachments is fine.
        assertTrue( service.list( AGENT, "SysPage" ).isEmpty() );
    }

    @Test
    void listNeedsAnExistingPage() {
        assertEquals( Reason.NOT_FOUND, refused( () -> service.list( AGENT, "NoSuchPage" ) ) );
        assertEquals( Reason.NOT_FOUND, refused( () -> service.list( AGENT, "contentPage" ) ) );
        assertEquals( Reason.NOT_FOUND, refused( () -> service.list( SESSION, "NoSuchPage" ) ) );
        assertEquals( Reason.INVALID, refused( () -> service.list( AGENT, " " ) ) );
    }

    // ----- delete -----

    @Test
    void deleteRemovesTheAttachment() throws Exception {
        upload( AGENT, "ContentPage", "gone.png", DATA, false );
        service.delete( AGENT, "ContentPage", "gone.png" );
        assertNull( attachments.getAttachmentInfo( "ContentPage/gone.png" ) );
        final AttachmentRefusedException e = assertThrows( AttachmentRefusedException.class,
                () -> service.delete( AGENT, "ContentPage", "gone.png" ) );
        assertEquals( Reason.NOT_FOUND, e.reason() );
        assertTrue( e.getMessage().contains( "Attachment not found: ContentPage/gone.png" ), e.getMessage() );
    }

    @Test
    void agentDeleteRefusesSeparatorsSpellingsAndSystemPages() throws Exception {
        upload( SESSION, "SysPage", "logo.png", DATA, true );
        assertEquals( Reason.INVALID, refused( () -> service.delete( AGENT, "ContentPage", "../SysPage/logo.png" ) ) );
        assertEquals( Reason.INVALID, refused( () -> service.delete( AGENT, "ContentPage", "a\\logo.png" ) ) );
        assertEquals( Reason.NOT_FOUND, refused( () -> service.delete( AGENT, "sysPage", "logo.png" ) ) );
        assertEquals( Reason.FORBIDDEN, refused( () -> service.delete( AGENT, "SysPage", "logo.png" ) ) );
        assertNotNull( attachments.getAttachmentInfo( "SysPage/logo.png" ), "system page attachment must survive" );
    }

    // ----- rename -----

    @Test
    void renameMovesBytesUnderTheNewNameAndAttributesTheCaller() throws Exception {
        upload( SESSION, "ContentPage", "old.png", DATA, true );
        final Stored s = service.rename( AGENT, "ContentPage", "old.png", "new.png" );
        assertEquals( "new.png", s.fileName() );
        assertEquals( DATA.length, s.size() );
        assertNull( attachments.getAttachmentInfo( "ContentPage/old.png" ) );
        assertArrayEquals( DATA, read( "ContentPage", "new.png" ) );
        assertEquals( "agent:claude-code", attachments.getAttachmentInfo( "ContentPage/new.png" ).getAuthor() );
    }

    @Test
    void renameRules() throws Exception {
        upload( AGENT, "ContentPage", "one.png", DATA, false );
        upload( AGENT, "ContentPage", "two.png", DATA, false );
        assertEquals( Reason.INVALID, refused( () -> service.rename( AGENT, "ContentPage", "one.png", null ) ) );
        assertEquals( Reason.INVALID, refused( () -> service.rename( AGENT, "ContentPage", "one.png", "bad name.png" ) ) );
        final AttachmentRefusedException ext = assertThrows( AttachmentRefusedException.class,
                () -> service.rename( AGENT, "ContentPage", "one.png", "one.jpg" ) );
        assertEquals( Reason.INVALID, ext.reason() );
        assertTrue( ext.getMessage().contains( "Extension mismatch" ), ext.getMessage() );
        assertEquals( Reason.NOT_FOUND, refused( () -> service.rename( AGENT, "ContentPage", "zzz.png", "y.png" ) ) );
        // Renaming onto an existing file is refused for every caller: copy-then-delete would bury it.
        assertEquals( Reason.CONFLICT, refused( () -> service.rename( AGENT, "ContentPage", "one.png", "two.png" ) ) );
        assertEquals( Reason.CONFLICT, refused( () -> service.rename( SESSION, "ContentPage", "one.png", "two.png" ) ) );
        assertArrayEquals( DATA, read( "ContentPage", "one.png" ) );
    }

    @Test
    void agentRenameRefusesSystemPages() throws Exception {
        upload( SESSION, "SysPage", "logo.png", DATA, true );
        assertEquals( Reason.FORBIDDEN, refused( () -> service.rename( AGENT, "SysPage", "logo.png", "x.png" ) ) );
        assertNotNull( attachments.getAttachmentInfo( "SysPage/logo.png" ) );
    }

    @Test
    void sessionDeleteAndRenameHaveNoAgentGuardRails() throws Exception {
        upload( SESSION, "SysPage", "logo.png", DATA, true );
        service.rename( SESSION, "SysPage", "logo.png", "logo2.png" );
        service.delete( SESSION, "SysPage", "logo2.png" );
        assertNull( attachments.getAttachmentInfo( "SysPage/logo2.png" ) );
    }

    @Test
    void sessionDeleteAndRenameCannotReachAnotherPagesFileThroughAPathSeparator() throws Exception {
        upload( SESSION, "SysPage", "logo.png", DATA, true );
        for ( final String name : new String[] { "../SysPage/logo.png", "a\\logo.png", "SysPage/logo.png" } ) {
            // A clean refusal with a reason (not found under this page), never a 500 and never the other page's file.
            assertEquals( Reason.NOT_FOUND, refused( () -> service.delete( SESSION, "ContentPage", name ) ), name );
            assertEquals( Reason.NOT_FOUND, refused( () -> service.rename( SESSION, "ContentPage", name, "x.png" ) ), name );
        }
        assertNotNull( attachments.getAttachmentInfo( "SysPage/logo.png" ), "another page's file must survive" );
    }

    @Test
    void refusalCarriesAHintForAgents() {
        final AttachmentRefusedException e = assertThrows( AttachmentRefusedException.class,
                () -> upload( AGENT, "NoSuchPage", "pic.png", DATA, false ) );
        assertNotNull( e.hint() );
        assertFalse( e.hint().isBlank() );
    }
}
