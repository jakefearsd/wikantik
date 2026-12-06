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

import com.wikantik.search.subsystem.lucene.LuceneDirectoryFactory;
import com.wikantik.util.TextUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.classic.ClassicAnalyzer;
import com.wikantik.util.ClassUtil;

import java.io.File;
import java.io.IOException;
import java.util.Properties;

/**
 * The start-up configuration of {@link LuceneSearchProvider}, read once from the engine properties, plus the
 * two start-up steps that depend only on it: building the configured analyzer and checking the index directory.
 *
 * <p>Split from the provider so that it stays a facade: the property names, defaults and fallbacks live here.
 * Property keys and defaults are unchanged; log messages keep the provider's logger name.</p>
 *
 * @param initialDelay             seconds the updater waits before the first full reindex
 * @param indexDelay               seconds between drains of the update queue
 * @param missingPageCheckInterval seconds between missing-page sweeps; 0 disables them
 * @param analyzerClass            class name of the analyzer to build
 * @param dirKind                  the raw {@code wikantik.search.lucene.directory.kind} value
 * @param useMMap                  whether {@code dirKind} selects {@link org.apache.lucene.store.MMapDirectory}
 */
record LuceneProviderSettings( int initialDelay, int indexDelay, int missingPageCheckInterval,
                               String analyzerClass, String dirKind, boolean useMMap ) {

    private static final Logger LOG = LogManager.getLogger( LuceneSearchProvider.class );

    private static final String PROP_LUCENE_INDEXDELAY   = "wikantik.lucene.indexdelay";
    private static final String PROP_LUCENE_INITIALDELAY = "wikantik.lucene.initialdelay";

    /**
     * How often (in seconds) to check for pages that exist on disk but are not in the Lucene index.
     * Default is 300 seconds (5 minutes). Set to 0 to disable periodic checks.
     */
    private static final String PROP_LUCENE_MISSINGPAGECHECK_INTERVAL = "wikantik.lucene.missingPageCheckInterval";
    private static final int DEFAULT_MISSING_PAGE_CHECK_INTERVAL = 300;

    /** Seconds between drains of the update queue, when not configured. */
    static final int INDEX_DELAY = 5;

    /** Seconds before the first full reindex, when not configured. */
    static final int INITIAL_DELAY = 60;

    /**
     * Reads the settings from {@code props}.
     *
     * @param props         the engine properties
     * @param defaultAnalyzer the analyzer class name used when none is configured
     * @return the settings
     */
    static LuceneProviderSettings read( final Properties props, final String defaultAnalyzer ) {
        final int initialDelay = TextUtil.getIntegerProperty( props, PROP_LUCENE_INITIALDELAY, INITIAL_DELAY );
        final int indexDelay   = TextUtil.getIntegerProperty( props, PROP_LUCENE_INDEXDELAY, INDEX_DELAY );
        final int missingPageCheckInterval = TextUtil.getIntegerProperty( props,
                PROP_LUCENE_MISSINGPAGECHECK_INTERVAL, DEFAULT_MISSING_PAGE_CHECK_INTERVAL );
        final String analyzerClass = TextUtil.getStringProperty( props,
                LuceneSearchProvider.PROP_LUCENE_ANALYZER, defaultAnalyzer );

        // Resolve the Directory backend once at init time so both the searcher
        // and indexer agree. Default 'nio' (current behaviour); 'mmap' selects
        // MMapDirectory (Lucene's recommended default on 64-bit Linux).
        final String dirKind = TextUtil.getStringProperty( props,
                LuceneDirectoryFactory.PROP_KIND, LuceneDirectoryFactory.DEFAULT_KIND );
        final boolean useMMap = LuceneDirectoryFactory.parseKind( dirKind );
        LOG.info( "Lucene directory backend: {} ({})",
                useMMap ? "MMapDirectory" : "NIOFSDirectory",
                LuceneDirectoryFactory.PROP_KIND + "=" + dirKind );
        return new LuceneProviderSettings( initialDelay, indexDelay, missingPageCheckInterval,
                analyzerClass, dirKind, useMMap );
    }

    /** @return the configured analyzer, or a {@link ClassicAnalyzer} when it cannot be built */
    Analyzer buildAnalyzer() {
        try {
            final Analyzer built = ClassUtil.buildInstance( analyzerClass );
            LOG.info( "Lucene analyzer initialized: {}", analyzerClass );
            return built;
        } catch ( final Exception e ) {
            LOG.error( "Could not initialize LuceneAnalyzer class {}, using default ClassicAnalyzer", analyzerClass, e );
            return new ClassicAnalyzer();
        }
    }

    /**
     * Creates the index directory if need be and checks it is usable. A failure is logged and swallowed, as it
     * always was: the provider carries on and its first index operation reports the real problem.
     *
     * @param dir the Lucene index directory
     */
    static void prepareDirectory( final File dir ) {
        LOG.info( "Lucene enabled, cache will be in: {}", dir.getAbsolutePath() );
        try {
            if ( !dir.exists() && !dir.mkdirs() ) {
                LOG.warn( "Failed to create Lucene directory: {}", dir.getAbsolutePath() );
            }
            if ( !dir.exists() || !dir.canWrite() || !dir.canRead() ) {
                LOG.error( "Cannot write to Lucene directory, disabling Lucene: {}", dir.getAbsolutePath() );
                throw new IOException( "Invalid Lucene directory." );
            }
            final String[] filelist = dir.list();
            if ( filelist == null ) {
                throw new IOException( "Invalid Lucene directory: cannot produce listing: " + dir.getAbsolutePath() );
            }
        } catch ( final IOException e ) {
            LOG.error( "Problem while creating Lucene index - not using Lucene.", e );
        }
    }
}
