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
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Design C11: history is never overwritten with different content. */
class VersioningFileProviderArchiveRuleTest {

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if( engine != null ) {
            engine.stop();
        }
    }

    private VersioningFileProvider provider( final File pageDir ) throws Exception {
        engine = TestEngine.build();
        final Properties props = new Properties();
        props.putAll( engine.getWikiProperties() );
        props.setProperty( AbstractFileProvider.PROP_PAGEDIR, pageDir.getAbsolutePath() );
        final VersioningFileProvider p = new VersioningFileProvider();
        p.initialize( engine, props );
        return p;
    }

    private Page page() {
        final Page p = Wiki.contents().page( engine, "P" );
        p.setAuthor( "tester" );
        return p;
    }

    private static String read( final Path p ) throws Exception {
        return Files.readString( p, StandardCharsets.UTF_8 );
    }

    @Test
    void identicalArchiveLetsTheSaveThrough( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        p.putPageText( page(), "one" );
        p.putPageText( page(), "two" );
        final Path archived = pageDir.toPath().resolve( "OLD/P/2.txt" );
        Files.writeString( archived, "two", StandardCharsets.UTF_8 ); // the crash leftover

        p.putPageText( page(), "three" );

        assertEquals( "two", read( archived ) );
        assertEquals( "three", p.getPageText( "P", PageProvider.LATEST_VERSION ) );
    }

    @Test
    void differentArchiveRefusesTheSave( @TempDir final File pageDir ) throws Exception {
        final VersioningFileProvider p = provider( pageDir );
        p.putPageText( page(), "one" );
        p.putPageText( page(), "two" );
        final Path archived = pageDir.toPath().resolve( "OLD/P/2.txt" );
        Files.writeString( archived, "someone else's two", StandardCharsets.UTF_8 );
        final Path props = pageDir.toPath().resolve( "OLD/P/page.properties" );
        final String propsBefore = read( props );

        final ProviderException e = assertThrows( ProviderException.class, () -> p.putPageText( page(), "three" ) );

        assertEquals( "version 2 of P is already archived with different content; another writer saved this page",
                      e.getMessage() );
        assertEquals( "two", p.getPageText( "P", PageProvider.LATEST_VERSION ) );
        assertEquals( "someone else's two", read( archived ) );
        assertEquals( propsBefore, read( props ) );
    }
}
