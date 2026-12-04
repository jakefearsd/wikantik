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
package com.wikantik.providers;

import com.wikantik.TestEngine;
import com.wikantik.api.core.Attachment;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.jdbc.guard.WriteGuard;
import com.wikantik.jdbc.guard.WriteGuards;
import com.wikantik.jdbc.guard.WriteRefusedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One test per guard check site: a guard that refuses only the statement whose description starts with a given
 * prefix, so no earlier check can shadow the one under test. Deleting a single check makes its test fail.
 */
class ProviderWriteGuardSiteTest {

    /** Refuses exactly the checks whose description starts with {@code prefix}. */
    private static final class PrefixGuard implements WriteGuard {
        private final String prefix;
        PrefixGuard( final String prefix ) { this.prefix = prefix; }
        @Override public boolean isOpen() { return true; }
        @Override public String describe() { return "refuses " + prefix; }
        @Override public void check( final String what ) throws WriteRefusedException {
            if( what.startsWith( prefix ) ) {
                throw new WriteRefusedException( what, describe() );
            }
        }
    }

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if( engine != null ) {
            engine.stop();
        }
    }

    private Properties props( final String key, final File dir ) {
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( key, dir.getAbsolutePath() );
        return props;
    }

    private VersioningFileProvider versioning( final File dir ) throws Exception {
        final Properties pr = props( AbstractFileProvider.PROP_PAGEDIR, dir );
        final VersioningFileProvider p = new VersioningFileProvider();
        p.initialize( engine, pr );
        return p;
    }

    private FileSystemProvider plain( final File dir ) throws Exception {
        final Properties pr = props( AbstractFileProvider.PROP_PAGEDIR, dir );
        final FileSystemProvider p = new FileSystemProvider();
        p.initialize( engine, pr );
        return p;
    }

    private BasicAttachmentProvider attachments( final File dir ) throws Exception {
        final Properties pr = props( BasicAttachmentProvider.PROP_STORAGEDIR, dir );
        final BasicAttachmentProvider p = new BasicAttachmentProvider();
        p.initialize( engine, pr );
        return p;
    }

    private Page page( final String name ) {
        final Page p = Wiki.contents().page( engine, name );
        p.setAuthor( "tester" );
        return p;
    }

    private Attachment att() {
        final Attachment a = Wiki.contents().attachment( engine, "P", "f.txt" );
        a.setAuthor( "tester" );
        return a;
    }

    private static ByteArrayInputStream bytes( final String s ) {
        return new ByteArrayInputStream( s.getBytes( StandardCharsets.UTF_8 ) );
    }

    @FunctionalInterface
    private interface Op { void run() throws Exception; }

    /** The operation, run under a guard refusing only {@code prefix}, must fail naming that statement. */
    private static void refused( final String prefix, final Op op ) throws Exception {
        try( WriteGuards.Installed ignored = WriteGuards.install( new PrefixGuard( prefix ) ) ) {
            final ProviderException e = assertThrows( ProviderException.class, op::run );
            assertTrue( e.getMessage().contains( prefix ), e.getMessage() );
        }
    }

    // ---- AbstractFileProvider (through FileSystemProvider) ----

    @Test
    void firstSaveWritePageFileRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        refused( "write page file", () -> p.putPageText( page( "P" ), "one" ) );
        assertFalse( new File( dir, "P.md" ).exists() );
        assertFalse( new File( dir, "P.txt" ).exists() );
    }

    @Test
    void migrateTxtToMdRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        Files.writeString( new File( dir, "P.txt" ).toPath(), "legacy" );
        final Page pg = page( "P" );
        pg.setAttribute( Page.MARKUP_SYNTAX, "markdown" );
        refused( "migrate page file", () -> p.putPageText( pg, "new" ) );
        assertTrue( new File( dir, "P.txt" ).exists() );
        assertFalse( new File( dir, "P.md" ).exists() );
    }

    @Test
    void abstractDeleteVersionRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "delete page file", () -> p.deleteVersion( "P", PageProvider.LATEST_VERSION ) );
        assertTrue( new File( dir, "P.md" ).exists() );
    }

    @Test
    void abstractDeletePageRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "delete page file", () -> p.deletePage( "P" ) );
        assertTrue( new File( dir, "P.md" ).exists() );
    }

    // ---- FileSystemProvider ----

    @Test
    void fileSystemPropertiesWriteRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        refused( "write page properties", () -> p.putPageText( page( "P" ), "one" ) );
        assertFalse( new File( dir, "P.properties" ).exists() );
    }

    @Test
    void fileSystemDeletePagePropertiesRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "delete page properties", () -> p.deletePage( "P" ) );
        assertTrue( new File( dir, "P.properties" ).exists() );
    }

    @Test
    void fileSystemMovePageRefused( @TempDir final File dir ) throws Exception {
        final FileSystemProvider p = plain( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "move page", () -> p.movePage( "P", "Q" ) );
        assertTrue( new File( dir, "P.md" ).exists() );
        assertFalse( new File( dir, "Q.md" ).exists() );
    }

    // ---- VersioningFileProvider ----

    @Test
    void archiveVersionRefused( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "archive version", () -> p.putPageText( page( "P" ), "two" ) );
        assertFalse( new File( dir, "OLD/P/1.txt" ).exists() );
    }

    @Test
    void versionPropertiesWriteRefusedAfterTextWritten( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "write version properties", () -> p.putPageText( page( "P" ), "two" ) );
    }

    @Test
    void deleteVersionHistoryRefused( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        refused( "delete version history", () -> p.deletePage( "P" ) );
        assertTrue( new File( dir, "OLD/P/1.txt" ).exists() );
    }

    @Test
    void deleteVersionPropertiesRefused( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        refused( "delete version properties", () -> p.deleteVersion( "P", PageProvider.LATEST_VERSION ) );
    }

    @Test
    void restorePreviousVersionRefused( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        refused( "restore previous version", () -> p.deleteVersion( "P", PageProvider.LATEST_VERSION ) );
    }

    @Test
    void deleteOldVersionRefused( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        p.putPageText( page( "P" ), "three" );
        refused( "delete version 1 of", () -> p.deleteVersion( "P", 1 ) );
        assertTrue( new File( dir, "OLD/P/1.txt" ).exists() );
    }

    @Test
    void versioningMovePageRefused( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        p.putPageText( page( "P" ), "one" );
        refused( "move page", () -> p.movePage( "P", "Q" ) );
        assertTrue( new File( dir, "P.md" ).exists() );
    }

    // ---- BasicAttachmentProvider ----

    @Test
    void attachmentDataWriteRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        refused( "write attachment P/f.txt", () -> p.putAttachmentData( att(), bytes( "v1" ) ) );
    }

    @Test
    void attachmentPropertiesWriteRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        refused( "write attachment properties", () -> p.putAttachmentData( att(), bytes( "v1" ) ) );
    }

    @Test
    void attachmentDeleteVersionRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        p.putAttachmentData( att(), bytes( "v1" ) );
        p.putAttachmentData( att(), bytes( "v2" ) );
        refused( "delete attachment version", () -> p.deleteVersion( att() ) );
    }

    @Test
    void attachmentDeleteAllRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        p.putAttachmentData( att(), bytes( "v1" ) );
        refused( "delete attachment P/f.txt", () -> p.deleteAttachment( att() ) );
    }

    @Test
    void attachmentMoveRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        p.putAttachmentData( att(), bytes( "v1" ) );
        refused( "move attachments of", () -> p.moveAttachmentsForPage( "P", "Q" ) );
    }

    @Test
    void noGuardInstalledEverythingPasses( @TempDir final File dir ) throws Exception {
        final VersioningFileProvider p = versioning( dir );
        assertDoesNotThrow( () -> p.putPageText( page( "P" ), "one" ) );
    }
}
