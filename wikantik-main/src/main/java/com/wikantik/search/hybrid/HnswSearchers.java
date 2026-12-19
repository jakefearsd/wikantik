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
package com.wikantik.search.hybrid;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.store.AlreadyClosedException;

import java.io.IOException;

/** Acquire-use-release of a {@link SearcherManager} searcher for {@link LuceneHnswChunkVectorIndex}. */
final class HnswSearchers {

    private static final Logger LOG = LogManager.getLogger( LuceneHnswChunkVectorIndex.class );

    /** A read against an acquired searcher. */
    @FunctionalInterface
    interface SearcherCall< T > {
        T apply( IndexSearcher searcher ) throws IOException;
    }

    private HnswSearchers() {
    }

    /**
     * Runs {@code call} on a searcher acquired from {@code manager} and always releases it. Fail-closed: an I/O failure
     * or a use after close logs {@code WARN} and yields {@code fallback}.
     */
    static < T > T withSearcher( final SearcherManager manager, final String what, final T fallback,
                                 final SearcherCall< T > call ) {
        IndexSearcher searcher = null;
        try {
            searcher = manager.acquire();
            return call.apply( searcher );
        } catch ( final AlreadyClosedException | IOException e ) {
            LOG.warn( "Lucene HNSW {} failed", what, e );
            return fallback;
        } finally {
            if ( searcher != null ) {
                try {
                    manager.release( searcher );
                } catch ( final IOException e ) {
                    LOG.warn( "Lucene HNSW searcher release failed", e );
                }
            }
        }
    }
}
