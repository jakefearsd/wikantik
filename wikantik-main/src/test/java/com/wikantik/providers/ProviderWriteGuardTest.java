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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Every page and attachment file write asks the write guard immediately before the file lands. */
class ProviderWriteGuardTest {

    private final AtomicBoolean open = new AtomicBoolean( true );
    private final WriteGuard guard = new WriteGuard() {
        @Override public boolean isOpen() { return open.get(); }
        @Override public String describe() { return "test guard"; }
    };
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

    /** Closes the guard when getCustomProperties is called for the n-th time. */
    private final class Hooked extends VersioningFileProvider {
        final AtomicInteger calls = new AtomicInteger();
        volatile int closeOnCall = Integer.MAX_VALUE;
        @Override
        protected void getCustomProperties( final Page page, final Properties defaultProperties ) throws IOException {
            if( calls.incrementAndGet() >= closeOnCall ) {
                open.set( false );
            }
            super.getCustomProperties( page, defaultProperties );
        }
    }

    private Hooked hooked( final File dir ) throws Exception {
        final Hooked p = new Hooked();
        final Properties pr = props( AbstractFileProvider.PROP_PAGEDIR, dir );
        p.initialize( engine, pr );
        return p;
    }

    private Page page( final String name ) {
        final Page p = Wiki.contents().page( engine, name );
        p.setAuthor( "tester" );
        return p;
    }

    private static String snapshot( final Path root ) throws Exception {
        try( Stream< Path > s = Files.walk( root ) ) {
            return s.sorted().map( p -> {
                try {
                    return root.relativize( p ) + ( Files.isRegularFile( p ) ? "=" + Files.readString( p ) : "/" );
                } catch( final IOException e ) {
                    throw new IllegalStateException( e );
                }
            } ).collect( Collectors.joining( "|" ) );
        }
    }

    @Test
    void putPageTextRefusedWhenGuardClosesBeforeTheFileIsPutInPlace( @TempDir final File dir ) throws Exception {
        final Hooked p = hooked( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        final String before = snapshot( dir.toPath() );
        p.closeOnCall = p.calls.get() + 1; // the preflight call of the next save
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.putPageText( page( "P" ), "three" ) );
        }
        assertEquals( before, snapshot( dir.toPath() ) );
    }

    @Test
    void versionPropertiesWriteRefused( @TempDir final File dir ) throws Exception {
        final Hooked p = hooked( dir );
        p.putPageText( page( "P" ), "one" );
        final Path props = dir.toPath().resolve( "OLD/P/page.properties" );
        final String propsBefore = Files.readString( props );
        // calls per save: preflight (1), then after super.putPageText (2)
        p.closeOnCall = p.calls.get() + 2;
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.putPageText( page( "P" ), "two" ) );
        }
        assertEquals( propsBefore, Files.readString( props ) );
    }

    @Test
    void deleteVersionRefused( @TempDir final File dir ) throws Exception {
        final Hooked p = hooked( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        final String before = snapshot( dir.toPath() );
        open.set( false );
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.deleteVersion( "P", PageProvider.LATEST_VERSION ) );
            assertThrows( ProviderException.class, () -> p.deleteVersion( "P", 1 ) );
        }
        assertEquals( before, snapshot( dir.toPath() ) );
    }

    @Test
    void deletePageRefused( @TempDir final File dir ) throws Exception {
        final Hooked p = hooked( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        final String before = snapshot( dir.toPath() );
        open.set( false );
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.deletePage( "P" ) );
        }
        assertEquals( before, snapshot( dir.toPath() ) );
    }

    @Test
    void movePageRefused( @TempDir final File dir ) throws Exception {
        final Hooked p = hooked( dir );
        p.putPageText( page( "P" ), "one" );
        p.putPageText( page( "P" ), "two" );
        final String before = snapshot( dir.toPath() );
        open.set( false );
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.movePage( "P", "Q" ) );
        }
        assertEquals( before, snapshot( dir.toPath() ) );
    }

    private BasicAttachmentProvider attachments( final File dir ) throws Exception {
        final BasicAttachmentProvider p = new BasicAttachmentProvider();
        final Properties pr = props( BasicAttachmentProvider.PROP_STORAGEDIR, dir );
        p.initialize( engine, pr );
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

    @Test
    void attachmentPutRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        p.putAttachmentData( att(), bytes( "v1" ) );
        final String before = snapshot( dir.toPath() );
        open.set( false );
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.putAttachmentData( att(), bytes( "v2" ) ) );
        }
        assertEquals( before, snapshot( dir.toPath() ) );
    }

    @Test
    void attachmentDeleteRefused( @TempDir final File dir ) throws Exception {
        final BasicAttachmentProvider p = attachments( dir );
        p.putAttachmentData( att(), bytes( "v1" ) );
        p.putAttachmentData( att(), bytes( "v2" ) );
        final String before = snapshot( dir.toPath() );
        open.set( false );
        try( WriteGuards.Installed ignored = WriteGuards.install( guard ) ) {
            assertThrows( ProviderException.class, () -> p.deleteVersion( att() ) );
            assertThrows( ProviderException.class, () -> p.deleteAttachment( att() ) );
            assertThrows( ProviderException.class, () -> p.moveAttachmentsForPage( "P", "Q" ) );
        }
        assertEquals( before, snapshot( dir.toPath() ) );
    }

    @Test
    void singleModeWritesAsToday( @TempDir final File pages, @TempDir final File atts ) throws Exception {
        final Hooked p = hooked( pages );
        assertDoesNotThrow( () -> {
            p.putPageText( page( "P" ), "one" );
            p.putPageText( page( "P" ), "two" );
            p.movePage( "P", "Q" );
            p.deleteVersion( "Q", PageProvider.LATEST_VERSION );
            p.deletePage( "Q" );
        } );
        final BasicAttachmentProvider a = attachments( atts );
        assertDoesNotThrow( () -> {
            a.putAttachmentData( att(), bytes( "v1" ) );
            a.putAttachmentData( att(), bytes( "v2" ) );
            a.deleteVersion( att() );
            a.moveAttachmentsForPage( "P", "Q" );
            a.deleteAttachment( Wiki.contents().attachment( engine, "Q", "f.txt" ) );
        } );
    }
}
