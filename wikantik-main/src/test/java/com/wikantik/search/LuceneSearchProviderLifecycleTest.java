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
package com.wikantik.search;

import com.wikantik.TestEngine;
import com.wikantik.api.managers.AttachmentManager;
import com.wikantik.api.managers.PageManager;
import com.wikantik.search.subsystem.lucene.LuceneDirectoryFactory;
import org.apache.lucene.analysis.classic.ClassicAnalyzer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.File;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Characterises {@link LuceneSearchProvider#initialize} configuration handling (analyzer fallback, directory
 * kind, work directory layout), identity lookup, and the updater thread's shutdown behaviour.
 */
class LuceneSearchProviderLifecycleTest {

    private static Properties props( final String suffix ) {
        final Properties props = TestEngine.getTestProperties();
        final long stamp = System.nanoTime();
        props.setProperty( SearchManager.PROP_SEARCHPROVIDER, "LuceneSearchProvider" );
        props.setProperty( "wikantik.lucene.indexdelay", "0" );
        props.setProperty( "wikantik.lucene.initialdelay", "0" );
        props.setProperty( "wikantik.workDir", props.getProperty( "wikantik.workDir" ) + suffix + stamp );
        props.setProperty( "wikantik.fileSystemProvider.pageDir",
                props.getProperty( "wikantik.fileSystemProvider.pageDir" ) + suffix + stamp );
        return props;
    }

    @Test
    void publicIdentityIsNullWithoutAnEngine() {
        final LuceneSearchProvider provider = new LuceneSearchProvider(
                Mockito.mock( PageManager.class ), Mockito.mock( AttachmentManager.class ) );
        assertNull( provider.publicIdentity() );
    }

    @Test
    void initializeFallsBackToClassicAnalyzerWhenConfiguredClassIsMissing() {
        final Properties props = props( "badAnalyzer" );
        props.setProperty( LuceneSearchProvider.PROP_LUCENE_ANALYZER, "com.example.NoSuchAnalyzer" );
        final TestEngine engine = TestEngine.build( props );
        try {
            final LuceneSearchProvider provider =
                    (LuceneSearchProvider) engine.getManager( SearchManager.class ).getSearchEngine();
            assertTrue( provider.getIndexLifecycle().getAnalyzer() instanceof ClassicAnalyzer );
            assertNotNull( provider.publicIdentity(), "a real WikiEngine exposes the identity service" );
            assertEquals( "LuceneSearchProvider", provider.getProviderInfo() );
            assertNotNull( provider.getEngine() );
        } finally {
            engine.stop();
        }
    }

    @Test
    void initializeCreatesLuceneDirectoryUnderWorkDirAndAcceptsMmapKind() {
        final Properties props = props( "mmap" );
        props.setProperty( LuceneDirectoryFactory.PROP_KIND, "mmap" );
        final TestEngine engine = TestEngine.build( props );
        try {
            assertTrue( new File( engine.getWorkDir(), "lucene" ).isDirectory() );
            final LuceneSearchProvider provider =
                    (LuceneSearchProvider) engine.getManager( SearchManager.class ).getSearchEngine();
            assertTrue( provider.documentCount() >= 0 );
        } finally {
            engine.stop();
        }
    }

    @Test
    void engineStoppedDuringInitialDelayLeavesTheProviderClosable() {
        final Properties props = props( "delay" );
        props.setProperty( "wikantik.lucene.initialdelay", "30" );
        final TestEngine engine = TestEngine.build( props );
        final LuceneSearchProvider provider =
                (LuceneSearchProvider) engine.getManager( SearchManager.class ).getSearchEngine();
        engine.stop();
        provider.close(); // idempotent after the updater's shutdownTask
        assertEquals( 0, provider.getReindexQueueDepth() );
    }
}
