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
package com.wikantik.search.subsystem.lucene;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TopDocs;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.auth.AuthorizationManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Turns Lucene hits into the pages a session may view, loading and permission-checking no more of them than the
 * caller asked for. Read-side helper of {@link DefaultLuceneSearcher}; every method runs while the caller holds the
 * reader lease.
 */
final class PermittedHitCollector {

    private static final int MAX_HITS = DefaultLuceneSearcher.MAX_SEARCH_HITS;

    /**
     * Stored-field selector for the case where only the page id is needed back from a hit: it skips materialising
     * the large {@code contents} stored field, which the search path would otherwise decompress and discard.
     */
    private static final Set< String > ID_ONLY_FIELDS = Set.of( DefaultLuceneIndexer.LUCENE_ID );

    /** A Lucene hit whose page loaded: the page, the raw Lucene score and the Lucene document id. */
    record Hit( Page page, float score, int docId ) {}

    private final PageManager pageManager;
    private final LuceneIndexer indexer;
    private final Engine engine;
    private final Supplier< AuthorizationManager > authorization;

    PermittedHitCollector( final PageManager pageManager, final LuceneIndexer indexer, final Engine engine,
                           final Supplier< AuthorizationManager > authorization ) {
        this.pageManager = pageManager;
        this.indexer = indexer;
        this.engine = engine;
        this.authorization = authorization;
    }

    /**
     * The first {@code want} hits, in Lucene order, whose page loads and the session may view. An unbounded
     * request ({@code want} at {@link DefaultLuceneSearcher#MAX_SEARCH_HITS}) takes every hit in one pass. A bounded
     * one asks Lucene for {@link DefaultLuceneSearcher#OVERFETCH} times what it wants, loads and permission-checks
     * the hits in batches only as far as it needs, and when too few were permitted asks again
     * {@link DefaultLuceneSearcher#DEEPEN} times deeper (up to {@link DefaultLuceneSearcher#MAX_SEARCH_HITS}),
     * never reloading a hit it has already judged. Must run while the reader lease is held.
     */
    List< Hit > collect( final IndexReader reader, final IndexSearcher searcher, final Query luceneQuery,
                         final Session session, final int want ) throws IOException, ProviderException {
        final List< Hit > permitted = new ArrayList<>();
        if ( want == 0 ) {
            return permitted;
        }
        final boolean bounded = want < MAX_HITS;
        int fetch = bounded ? Math.min( MAX_HITS, Math.max( want * DefaultLuceneSearcher.OVERFETCH, DefaultLuceneSearcher.MIN_FETCH ) )
                : MAX_HITS;
        int judged = 0;
        while ( true ) {
            final TopDocs hits = searcher.search( luceneQuery, fetch );
            final int available = hits.scoreDocs.length;
            while ( judged < available && permitted.size() < want ) {
                final int batchEnd = bounded
                        ? Math.min( available, judged + batchSize( want - permitted.size(), judged, permitted.size() ) ) : available;
                permitted.addAll( viewableHits( reader, hits, judged, batchEnd, session ) );
                judged = batchEnd;
            }
            if ( permitted.size() >= want || available < fetch || fetch >= MAX_HITS ) {
                break;
            }
            fetch = ( int ) Math.min( ( long ) MAX_HITS, ( long ) fetch * DefaultLuceneSearcher.DEEPEN );
        }
        return permitted.size() > want ? new ArrayList<>( permitted.subList( 0, want ) ) : permitted;
    }

    /**
     * How many hits to judge next when {@code missing} more are wanted, {@code judged} are done and {@code kept} of
     * them were permitted. The first batch is exactly what is wanted, so nothing that will be trimmed is loaded;
     * after a shortfall the batch grows by the share of hits seen to be hidden, so a mostly hidden top is passed
     * in a few rounds.
     */
    private static int batchSize( final int missing, final int judged, final int kept ) {
        if ( judged == 0 ) {
            return Math.max( 1, missing );
        }
        final long scaled = kept == 0 ? judged : ( long ) missing * judged / kept;
        // At most doubling the work done so far, so a wrong guess about the hidden share costs less than it has already.
        return ( int ) Math.max( missing, Math.min( 2L * judged, scaled ) );
    }

    /**
     * The hits in {@code [from, to)} whose page loads and the session may view, in order. Pass 1 (loadHits) loads
     * each hit's page; pass 2 keeps the ones the session may view, asked of the authorization manager in one batch.
     */
    private List< Hit > viewableHits( final IndexReader reader, final TopDocs hits, final int from, final int to,
                                      final Session session ) throws IOException, ProviderException {
        final List< Hit > loaded = loadHits( reader, hits, from, to );
        final Set< String > viewable = filterViewable( session, loaded );
        return loaded.stream().filter( hit -> viewable.contains( hit.page().getName() ) ).toList();
    }

    /**
     * Loads the page of each hit in {@code [from, to)}. Must run while the reader lease is held: it reads the id.
     * A hit whose page is null is handed to the {@link StaleHitReconciler} and dropped. The body is not read here:
     * only a hit that is returned, and only when highlighting, needs it ({@code DefaultLuceneSearcher.toResult}).
     */
    private List< Hit > loadHits( final IndexReader reader, final TopDocs hits, final int from, final int to )
            throws IOException, ProviderException {
        final StoredFields storedFields = reader.storedFields();
        final StaleHitReconciler reconciler = new StaleHitReconciler( pageManager, indexer, engine );
        final List< Hit > loaded = new ArrayList<>( to - from );
        for ( int i = from; i < to; i++ ) {
            final ScoreDoc hit = hits.scoreDocs[ i ];
            // Read only the id, and via DocValues so we never decompress the stored-fields block.
            final String pageName = LuceneHitSupport.readPageId( reader, storedFields, hit.doc, ID_ONLY_FIELDS );
            // Deliberately skips the frontmatter parse: this page is used only for
            // ACL/permission checks + lastModified below, never for page variables.
            final Page page = pageManager.getPageWithoutMetadata( pageName, PageProvider.LATEST_VERSION );
            if ( page != null ) {
                loaded.add( new Hit( page, hit.score, hit.doc ) );
            } else {
                reconciler.reconcile( pageName );
            }
        }
        return loaded;
    }

    /**
     * The names of the loaded hits the session may view, in one batch: the authorization manager's
     * filterViewable fast path is the only no-ACL shortcut, so every rule it applies (inline ACLs,
     * private clusters) applies here too.
     */
    private Set< String > filterViewable( final Session session, final List< Hit > loaded ) {
        return loaded.isEmpty() ? Set.of()
                : authorization.get().filterViewable( session, loaded.stream().map( h -> h.page().getName() ).toList() );
    }
}
