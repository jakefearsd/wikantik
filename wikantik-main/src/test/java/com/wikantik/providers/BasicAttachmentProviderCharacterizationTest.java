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
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.util.TextUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Date;
import java.util.List;
import java.util.Properties;

/**
 * Characterization of {@link BasicAttachmentProvider}'s on-disk layout and its version, delete and
 * move behaviour, written before the class was decomposed. Asserts file names, property keys and
 * results, so it survives any internal restructuring.
 */
class BasicAttachmentProviderCharacterizationTest {

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if( engine != null ) {
            engine.stop();
        }
    }

    private BasicAttachmentProvider buildProvider( final File storageDir ) throws Exception {
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( BasicAttachmentProvider.PROP_STORAGEDIR, storageDir.getAbsolutePath() );
        final BasicAttachmentProvider provider = new BasicAttachmentProvider();
        provider.initialize( engine, props );
        return provider;
    }

    private static ByteArrayInputStream content( final String text ) {
        return new ByteArrayInputStream( text.getBytes( StandardCharsets.UTF_8 ) );
    }

    private Attachment att( final String page, final String file ) {
        return Wiki.contents().attachment( engine, page, file );
    }

    private static File attDir( final File storage, final String page, final String file ) {
        return new File( new File( storage, TextUtil.urlEncodeUTF8( page ) + BasicAttachmentProvider.DIR_EXTENSION ),
                         TextUtil.urlEncodeUTF8( file + BasicAttachmentProvider.ATTDIR_EXTENSION ) );
    }

    private static String read( final InputStream in ) throws IOException {
        try( in ) {
            return new String( in.readAllBytes(), StandardCharsets.UTF_8 );
        }
    }

    private static Properties loadProps( final File dir ) throws IOException {
        final Properties props = new Properties();
        try( InputStream in = Files.newInputStream( new File( dir, BasicAttachmentProvider.PROPERTY_FILE ).toPath() ) ) {
            props.load( in );
        }
        return props;
    }

    @Test
    void putCreatesVersionedFilesAndPropertyFile( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        final Attachment a = att( "Layout", "doc.pdf" );
        a.setAuthor( "alice" );
        a.setAttribute( Page.CHANGENOTE, "first" );
        p.putAttachmentData( a, content( "one" ) );
        p.putAttachmentData( att( "Layout", "doc.pdf" ), content( "two" ) );

        final File dir = attDir( storage, "Layout", "doc.pdf" );
        Assertions.assertEquals( "one", Files.readString( new File( dir, "1.pdf" ).toPath() ) );
        Assertions.assertEquals( "two", Files.readString( new File( dir, "2.pdf" ).toPath() ) );
        final Properties props = loadProps( dir );
        Assertions.assertEquals( "alice", props.getProperty( "1.author" ) );
        Assertions.assertEquals( "first", props.getProperty( "1.changenote" ) );
        Assertions.assertEquals( "unknown", props.getProperty( "2.author" ), "null author is stored as 'unknown'" );
        Assertions.assertNull( props.getProperty( "2.changenote" ) );
    }

    @Test
    void putWithNoExtensionUsesBin( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "NoExt", "README" ), content( "x" ) );
        Assertions.assertTrue( new File( attDir( storage, "NoExt", "README" ), "1.bin" ).isFile() );
    }

    @Test
    void putFailureFromBrokenStreamIsRethrownAsIoException( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        final InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException( "boom" );
            }
        };
        Assertions.assertThrows( IOException.class, () -> p.putAttachmentData( att( "Broken", "f.txt" ), broken ) );
    }

    @Test
    void versionHistoryIsNewestFirstWithAuthorsAndNotes( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        for( int i = 1; i <= 3; i++ ) {
            final Attachment a = att( "Hist", "f.txt" );
            a.setAuthor( "user" + i );
            a.setAttribute( Page.CHANGENOTE, "note" + i );
            p.putAttachmentData( a, content( "v" + i ) );
        }

        final List< Attachment > history = p.getVersionHistory( att( "Hist", "f.txt" ) );
        Assertions.assertEquals( 3, history.size() );
        Assertions.assertEquals( 3, history.get( 0 ).getVersion() );
        Assertions.assertEquals( "user3", history.get( 0 ).getAuthor() );
        Assertions.assertEquals( "note3", history.get( 0 ).getAttribute( Page.CHANGENOTE ) );
        Assertions.assertEquals( 1, history.get( 2 ).getVersion() );
        Assertions.assertEquals( "user1", history.get( 2 ).getAuthor() );
        Assertions.assertEquals( 2L, history.get( 1 ).getSize() );

        final Attachment info = p.getAttachmentInfo( Wiki.contents().page( engine, "Hist" ), "f.txt", 2 );
        Assertions.assertEquals( "user2", info.getAuthor() );
        Assertions.assertEquals( "v2", read( p.getAttachmentData( info ) ) );
    }

    @Test
    void versionHistoryOfUnknownAttachmentIsEmpty( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        Assertions.assertTrue( p.getVersionHistory( att( "Nothing", "none.txt" ) ).isEmpty() );
        Assertions.assertNull( p.getAttachmentInfo( Wiki.contents().page( engine, "Nothing" ), "none.txt",
                                                    WikiProvider.LATEST_VERSION ) );
    }

    @Test
    void getAttachmentDataOfMissingVersionThrowsProviderException( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "Gone", "f.txt" ), content( "x" ) );
        final Attachment ghost = att( "Gone", "f.txt" );
        ghost.setVersion( 7 );
        final ProviderException ex = Assertions.assertThrows( ProviderException.class, () -> p.getAttachmentData( ghost ) );
        Assertions.assertEquals( "No such page was found.", ex.getMessage() );
    }

    @Test
    void getAttachmentInfoForMissingVersionFileIsNull( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "Gap", "f.txt" ), content( "x" ) );
        Assertions.assertNull( p.getAttachmentInfo( Wiki.contents().page( engine, "Gap" ), "f.txt", 9 ) );
    }

    @Test
    void deleteVersionRemovesLatestFileAndItsProperties( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        for( int i = 1; i <= 2; i++ ) {
            final Attachment a = att( "DelV", "f.txt" );
            a.setAuthor( "u" + i );
            a.setAttribute( Page.CHANGENOTE, "n" + i );
            p.putAttachmentData( a, content( "v" + i ) );
        }
        p.deleteVersion( att( "DelV", "f.txt" ) );

        final File dir = attDir( storage, "DelV", "f.txt" );
        Assertions.assertFalse( new File( dir, "2.txt" ).exists() );
        Assertions.assertTrue( new File( dir, "1.txt" ).exists() );
        final Properties props = loadProps( dir );
        Assertions.assertNull( props.getProperty( "2.author" ) );
        Assertions.assertNull( props.getProperty( "2.changenote" ) );
        Assertions.assertEquals( "u1", props.getProperty( "1.author" ) );
    }

    @Test
    void deleteVersionPropertyWriteFailureKeepsTheCause( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "DelCause", "f.txt" ), content( "1" ) );
        p.putAttachmentData( att( "DelCause", "f.txt" ), content( "2" ) );
        // A non-empty directory where the property file belongs makes the atomic property write fail.
        final File propFile = new File( attDir( storage, "DelCause", "f.txt" ), BasicAttachmentProvider.PROPERTY_FILE );
        Assertions.assertTrue( propFile.delete() );
        Assertions.assertTrue( propFile.mkdir() );
        Files.writeString( new File( propFile, "blocker" ).toPath(), "x" );

        final ProviderException e = Assertions.assertThrows( ProviderException.class,
                () -> p.deleteVersion( att( "DelCause", "f.txt" ) ) );
        Assertions.assertInstanceOf( IOException.class, e.getCause() );
    }

    @Test
    void deleteVersionOfSpecificVersionAndOfMissingVersion( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "DelS", "f.txt" ), content( "1" ) );
        p.putAttachmentData( att( "DelS", "f.txt" ), content( "2" ) );
        final Attachment first = att( "DelS", "f.txt" );
        first.setVersion( 1 );
        p.deleteVersion( first );
        final File dir = attDir( storage, "DelS", "f.txt" );
        Assertions.assertFalse( new File( dir, "1.txt" ).exists() );
        // already gone: no-op, no exception
        Assertions.assertDoesNotThrow( () -> p.deleteVersion( first ) );
        Assertions.assertTrue( new File( dir, "2.txt" ).exists() );
    }

    @Test
    void deleteAttachmentRemovesDirectoryAndEmptyPageDirectory( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "DelA", "a.txt" ), content( "a" ) );
        p.putAttachmentData( att( "DelA", "b.txt" ), content( "b" ) );
        final File pageDir = new File( storage, "DelA" + BasicAttachmentProvider.DIR_EXTENSION );

        p.deleteAttachment( att( "DelA", "a.txt" ) );
        Assertions.assertFalse( attDir( storage, "DelA", "a.txt" ).exists() );
        Assertions.assertTrue( pageDir.isDirectory(), "page dir stays while another attachment remains" );

        p.deleteAttachment( att( "DelA", "b.txt" ) );
        Assertions.assertFalse( pageDir.exists(), "last attachment gone removes the page directory" );
    }

    @Test
    void deleteAttachmentThatDoesNotExistIsNoOp( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        Assertions.assertDoesNotThrow( () -> p.deleteAttachment( att( "Never", "x.txt" ) ) );
    }

    @Test
    void legacyPlainDirectoryNameIsFoundAndListed( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        // Pre-"-dir" layout: directory named with the plain file name and a property file.
        final File pageDir = new File( storage, "Legacy" + BasicAttachmentProvider.DIR_EXTENSION );
        final File legacy = new File( pageDir, "old.txt" );
        Assertions.assertTrue( legacy.mkdirs() );
        Files.writeString( new File( legacy, "1.txt" ).toPath(), "legacy body" );
        Files.writeString( new File( legacy, BasicAttachmentProvider.PROPERTY_FILE ).toPath(), "1.author=olduser\n" );
        // A directory without a property file and without the -dir suffix is not an attachment.
        Assertions.assertTrue( new File( pageDir, "junk" ).mkdirs() );
        // Plain files in the page directory are ignored.
        Files.writeString( new File( pageDir, "stray.txt" ).toPath(), "stray" );

        final Page page = Wiki.contents().page( engine, "Legacy" );
        final List< Attachment > list = p.listAttachments( page );
        Assertions.assertEquals( 1, list.size() );
        Assertions.assertEquals( "old.txt", list.get( 0 ).getFileName() );
        Assertions.assertEquals( "olduser", list.get( 0 ).getAuthor() );
        Assertions.assertEquals( "legacy body", read( p.getAttachmentData( list.get( 0 ) ) ) );

        // putting a new version goes into the legacy directory
        p.putAttachmentData( att( "Legacy", "old.txt" ), content( "newer" ) );
        Assertions.assertTrue( new File( legacy, "2.txt" ).isFile() );
    }

    @Test
    void legacyBinExtensionFileWithTrailingDotIsFound( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        final File dir = attDir( storage, "Dot", "noext" );
        Assertions.assertTrue( dir.mkdirs() );
        Files.writeString( new File( dir, "1." ).toPath(), "old bin" );
        final Attachment a = att( "Dot", "noext" );
        a.setVersion( 1 );
        Assertions.assertEquals( "old bin", read( p.getAttachmentData( a ) ) );
    }

    @Test
    void listAttachmentsOfPageWithoutDirectoryIsEmpty( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        Assertions.assertTrue( p.listAttachments( Wiki.contents().page( engine, "Empty" ) ).isEmpty() );
    }

    @Test
    void listAllChangedFiltersByTimestampAndSortsNewestFirst( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "ChA", "old.txt" ), content( "o" ) );
        p.putAttachmentData( att( "ChB", "new.txt" ), content( "n" ) );
        p.putAttachmentData( att( "ChB", "newer.txt" ), content( "n" ) );
        final long now = System.currentTimeMillis();
        Assertions.assertTrue( new File( attDir( storage, "ChA", "old.txt" ), "1.txt" ).setLastModified( now - 100_000 ) );
        Assertions.assertTrue( new File( attDir( storage, "ChB", "new.txt" ), "1.txt" ).setLastModified( now - 5_000 ) );
        Assertions.assertTrue( new File( attDir( storage, "ChB", "newer.txt" ), "1.txt" ).setLastModified( now - 1_000 ) );

        final List< Attachment > all = p.listAllChanged( new Date( 0 ) );
        Assertions.assertEquals( 3, all.size() );
        final List< Attachment > recent = p.listAllChanged( new Date( now - 50_000 ) );
        Assertions.assertEquals( 2, recent.size() );
        Assertions.assertEquals( "newer.txt", recent.get( 0 ).getFileName() );
        Assertions.assertEquals( "new.txt", recent.get( 1 ).getFileName() );
        Assertions.assertTrue( p.findAttachments( null ).isEmpty() );
        Assertions.assertEquals( "", p.getProviderInfo() );
    }

    @Test
    void moveWhoseRenameAndCopyBothFailRollsBackAndThrows( @TempDir final File storage ) throws Exception {
        final BasicAttachmentProvider p = buildProvider( storage );
        p.putAttachmentData( att( "MvSrc", "f.txt" ), content( "payload" ) );
        // A read-only storage directory makes both renameTo and the copy fallback fail.
        Assumptions.assumeTrue( storage.setWritable( false ) );
        try {
            Assumptions.assumeFalse( new File( storage, "probe" ).mkdir(), "running with write access despite chmod (root?)" );
            final ProviderException ex = Assertions.assertThrows( ProviderException.class,
                    () -> p.moveAttachmentsForPage( "MvSrc", "MvDest" ) );
            Assertions.assertTrue( ex.getMessage().startsWith( "Failed to move attachments from 'MvSrc' to 'MvDest'" ),
                                   ex.getMessage() );
        } finally {
            Assertions.assertTrue( storage.setWritable( true ) );
        }
        Assertions.assertTrue( new File( attDir( storage, "MvSrc", "f.txt" ), "1.txt" ).isFile(), "source untouched" );
        Assertions.assertFalse( new File( storage, "MvDest" + BasicAttachmentProvider.DIR_EXTENSION ).exists() );
    }

    @Test
    void initializeRejectsStorageThatIsAFile( @TempDir final File tmp ) throws Exception {
        final File file = new File( tmp, "afile" );
        Files.writeString( file.toPath(), "x" );
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( BasicAttachmentProvider.PROP_STORAGEDIR, file.getAbsolutePath() );
        Assertions.assertThrows( IOException.class, () -> new BasicAttachmentProvider().initialize( engine, props ) );
    }
}
