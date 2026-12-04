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
import com.wikantik.api.managers.PageManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CachingProvider#externalChanges()} hands out the directory watcher's processing even when the watcher thread
 * is off, and that processing keeps the cached page listing in step with the page folder: a page written or deleted
 * behind the provider's back is listed, or unlisted, at once rather than after the all-pages TTL.
 */
class CachingProviderExternalChangesTest {

    private TestEngine engine;

    @AfterEach
    void tearDown() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void externalChangesAreListedAtOnce() throws Exception {
        engine = TestEngine.build();
        final CachingProvider provider = ( CachingProvider ) engine.getManager( PageManager.class ).getProvider();
        assertNull( provider.getPageDirectoryWatcher(), "the default test configuration runs no watcher thread" );
        final PageDirectoryWatcher changes = provider.externalChanges();
        assertNotNull( changes, "a file-based store always has external-change processing" );
        assertSame( changes, provider.externalChanges() );

        provider.getAllPages(); // fills the listing; its TTL is minutes
        final Path dir = Path.of( engine.getWikiProperties().getProperty( FileSystemProvider.PROP_PAGEDIR ) );
        final Path file = dir.resolve( "WrittenBehindItsBack.md" );
        try {
            Files.writeString( file, "# Written behind its back\n", StandardCharsets.UTF_8 );
            assertFalse( names( provider ).contains( "WrittenBehindItsBack" ), "the listing is cached" );

            assertTrue( changes.processExternalChange( "WrittenBehindItsBack" ) );
            assertTrue( names( provider ).contains( "WrittenBehindItsBack" ) );

            Files.delete( file );
            assertTrue( changes.processExternalDelete( "WrittenBehindItsBack" ) );
            assertFalse( names( provider ).contains( "WrittenBehindItsBack" ) );
        } finally {
            Files.deleteIfExists( file );
        }
    }

    private static Set< String > names( final CachingProvider provider ) throws Exception {
        return provider.getAllPages().stream().map( Page::getName ).collect( Collectors.toSet() );
    }
}
