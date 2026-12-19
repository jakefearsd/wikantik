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

import org.apache.lucene.index.LeafReaderContext;
import org.apache.lucene.index.NumericDocValues;
import org.apache.lucene.search.DocIdSetIterator;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.util.Bits;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The chunk ids a Lucene chunk index holds, read from the two numeric docvalues its documents carry the id in (high
 * and low 64 bits). Shared by the BM25 and HNSW indexes for the sweep of {@code applyDelta}: every id the index holds
 * that the database no longer has.
 */
final class LuceneChunkIds {

    private static final Logger LOG = LogManager.getLogger( LuceneChunkIds.class );

    /** The chunk ids the database holds for an index. */
    @FunctionalInterface
    interface IdSource {
        Set< UUID > ids() throws SQLException;
    }

    private LuceneChunkIds() {
    }

    /**
     * The ids an {@code applyDelta} must bring current: {@code changed}, plus every id the index holds that
     * {@code present} no longer lists. Empty (WARN logged) when the index or the database cannot be read.
     */
    static Optional< Set< UUID > > deltaTargets( final String index, final Collection< UUID > changed,
                                                 final SearcherManager searchers, final String hiField,
                                                 final String loField, final IdSource present ) {
        try {
            final Set< UUID > targets = new LinkedHashSet<>( changed );
            targets.addAll( vanished( searchers, hiField, loField, present.ids() ) );
            return Optional.of( targets );
        } catch ( final SQLException | IOException | RuntimeException e ) {
            LOG.warn( "{} chunk catch-up could not compare the index with the database: {}", index, e.getMessage(), e );
            return Optional.empty();
        }
    }

    /** The live documents' chunk ids that are not in {@code present}. */
    static Set< UUID > vanished( final SearcherManager searchers, final String hiField, final String loField,
                                 final Set< UUID > present ) throws IOException {
        final Set< UUID > gone = new HashSet<>();
        final IndexSearcher searcher = searchers.acquire();
        try {
            for ( final LeafReaderContext leaf : searcher.getIndexReader().leaves() ) {
                collect( leaf, hiField, loField, present, gone );
            }
        } finally {
            searchers.release( searcher );
        }
        return gone;
    }

    private static void collect( final LeafReaderContext leaf, final String hiField, final String loField,
                                 final Set< UUID > present, final Set< UUID > gone ) throws IOException {
        final NumericDocValues hi = leaf.reader().getNumericDocValues( hiField );
        final NumericDocValues lo = leaf.reader().getNumericDocValues( loField );
        if ( hi == null || lo == null ) {
            return;
        }
        final Bits live = leaf.reader().getLiveDocs();
        for ( int doc = hi.nextDoc(); doc != DocIdSetIterator.NO_MORE_DOCS; doc = hi.nextDoc() ) {
            if ( ( live == null || live.get( doc ) ) && lo.advanceExact( doc ) ) {
                final UUID id = new UUID( hi.longValue(), lo.longValue() );
                if ( !present.contains( id ) ) {
                    gone.add( id );
                }
            }
        }
    }
}
