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
import com.wikantik.api.core.Page;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A rename keeps the page's file extension: a Markdown page stays {@code .md}, a legacy page stays {@code .txt}. */
class MovePageExtensionTest {

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if( engine != null ) {
            engine.stop();
        }
    }

    private <T extends AbstractFileProvider> T provider( final T p, final File dir ) throws Exception {
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( AbstractFileProvider.PROP_PAGEDIR, dir.getAbsolutePath() );
        p.initialize( engine, props );
        return p;
    }

    private void markdownPageKeepsMd( final AbstractFileProvider p, final File dir ) throws Exception {
        p.putPageText( Wiki.contents().page( engine, "From" ), "# Heading" ); // new pages are Markdown
        assertTrue( new File( dir, "From.md" ).exists() );

        p.movePage( "From", "To" );

        assertTrue( new File( dir, "To.md" ).exists(), "the moved page must keep its .md file" );
        assertFalse( new File( dir, "To.txt" ).exists(), "a Markdown page must not become To.txt" );
        final Page info = p.getPageInfo( "To", PageProvider.LATEST_VERSION );
        assertEquals( "markdown", info.getAttribute( Page.MARKUP_SYNTAX ) );
    }

    private void legacyPageKeepsTxt( final AbstractFileProvider p, final File dir ) throws Exception {
        Files.writeString( new File( dir, "Old.txt" ).toPath(), "!!! Heading", StandardCharsets.UTF_8 );

        p.movePage( "Old", "New" );

        assertTrue( new File( dir, "New.txt" ).exists() );
        assertFalse( new File( dir, "New.md" ).exists() );
        assertEquals( "wiki", p.getPageInfo( "New", PageProvider.LATEST_VERSION ).getAttribute( Page.MARKUP_SYNTAX ) );
    }

    @Test
    void versioningProviderKeepsMarkdownExtension( @TempDir final File dir ) throws Exception {
        markdownPageKeepsMd( provider( new VersioningFileProvider(), dir ), dir );
    }

    @Test
    void versioningProviderKeepsLegacyTxtExtension( @TempDir final File dir ) throws Exception {
        legacyPageKeepsTxt( provider( new VersioningFileProvider(), dir ), dir );
    }

    @Test
    void fileSystemProviderKeepsMarkdownExtension( @TempDir final File dir ) throws Exception {
        markdownPageKeepsMd( provider( new FileSystemProvider(), dir ), dir );
    }

    @Test
    void fileSystemProviderKeepsLegacyTxtExtension( @TempDir final File dir ) throws Exception {
        legacyPageKeepsTxt( provider( new FileSystemProvider(), dir ), dir );
    }
}
