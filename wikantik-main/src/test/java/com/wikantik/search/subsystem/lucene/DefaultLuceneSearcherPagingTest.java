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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.NIOFSDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.search.SearchResult;
import com.wikantik.auth.AuthorizationManager;

/**
 * What the page search returns, and what it loads to get there. The first group pins the results of the unbounded
 * search (it must not change); the second asserts that a bounded search returns the same leading results while
 * loading and permission-checking only as many hits as it needs.
 */
class DefaultLuceneSearcherPagingTest {

    /** Words in every document, so the score of "alpha" depends only on how often it occurs. */
    private static final int DOC_WORDS = 60;

    @TempDir
    Path indexDir;

    private LuceneIndexLifecycle lifecycle;
    private PageManager pageManager;
    private Engine engine;
    private Context context;
    private AuthorizationManager authManager;
    private final Set< String > forbidden = new HashSet<>();
    private final AtomicInteger pagesLoaded = new AtomicInteger();
    private final AtomicInteger namesChecked = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        lifecycle = mock( LuceneIndexLifecycle.class );
        pageManager = mock( PageManager.class );
        engine = mock( Engine.class );
        context = mock( Context.class );
        authManager = mock( AuthorizationManager.class );

        when( lifecycle.getAnalyzer() ).thenReturn( new StandardAnalyzer() );
        when( engine.getWikiProperties() ).thenReturn( new Properties() );
        when( context.getWikiSession() ).thenReturn( mock( Session.class ) );
        when( context.getEngine() ).thenReturn( engine );
        when( pageManager.getPageWithoutMetadata( anyString(), anyInt() ) ).thenAnswer( inv -> {
            pagesLoaded.incrementAndGet();
            final Page page = mock( Page.class );
            when( page.getName() ).thenReturn( inv.getArgument( 0 ) );
            return page;
        } );
        when( authManager.filterViewable( any(), any() ) ).thenAnswer( inv -> {
            final List< String > names = inv.getArgument( 1 );
            namesChecked.addAndGet( names.size() );
            final Set< String > viewable = new HashSet<>( names );
            viewable.removeAll( forbidden );
            return viewable;
        } );
    }

    private DefaultLuceneSearcher newSearcher() {
        final Executor direct = Runnable::run;
        return new DefaultLuceneSearcher( () -> indexDir.toString(), lifecycle, mock( LuceneIndexer.class ),
                pageManager, engine, direct, authManager );
    }

    /** Page{i} holds "alpha" {@code count - i} times, so Page0 scores highest and the order is strict. */
    private void indexRanked( final int count ) throws IOException {
        try ( Directory dir = new NIOFSDirectory( indexDir );
              IndexWriter writer = new IndexWriter( dir, new IndexWriterConfig( new StandardAnalyzer() ) ) ) {
            for ( int i = 0; i < count; i++ ) {
                final int alphas = Math.min( DOC_WORDS, count - i );
                writer.addDocument( doc( pageName( i ), "alpha ".repeat( alphas ) + "filler ".repeat( DOC_WORDS - alphas ) ) );
            }
            writer.commit();
        }
    }

    /** {@code count} documents that match "alpha" equally well. */
    private void indexTied( final int count ) throws IOException {
        try ( Directory dir = new NIOFSDirectory( indexDir );
              IndexWriter writer = new IndexWriter( dir, new IndexWriterConfig( new StandardAnalyzer() ) ) ) {
            for ( int i = 0; i < count; i++ ) {
                writer.addDocument( doc( pageName( i ), "alpha beta gamma" ) );
            }
            writer.commit();
        }
    }

    private static Document doc( final String name, final String contents ) {
        final Document doc = new Document();
        doc.add( new StringField( DefaultLuceneIndexer.LUCENE_ID, name, Field.Store.YES ) );
        doc.add( new TextField( DefaultLuceneIndexer.LUCENE_PAGE_CONTENTS, contents, Field.Store.YES ) );
        return doc;
    }

    private static String pageName( final int i ) {
        return "Page" + i;
    }

    private void forbidTop( final int k ) {
        for ( int i = 0; i < k; i++ ) {
            forbidden.add( pageName( i ) );
        }
    }

    private static List< String > names( final java.util.Collection< SearchResult > results ) {
        final List< String > out = new ArrayList<>();
        for ( final SearchResult r : results ) {
            out.add( r.getPage().getName() );
        }
        return out;
    }

    // ---- pinned behaviour of the unbounded search -------------------------------------------------------------

    @Test
    void theUnboundedSearchReturnsEveryMatchBestFirst() throws Exception {
        indexRanked( 30 );

        final List< String > all = names( newSearcher().findPages( "alpha", 0, context ) );

        final List< String > expected = new ArrayList<>();
        for ( int i = 0; i < 30; i++ ) {
            expected.add( pageName( i ) );
        }
        assertEquals( expected, all );
    }

    @Test
    void theUnboundedSearchDropsPagesTheSessionMayNotViewAndKeepsTheOrder() throws Exception {
        indexRanked( 30 );
        forbidTop( 12 );

        final List< String > all = names( newSearcher().findPages( "alpha", 0, context ) );

        assertEquals( 18, all.size() );
        assertEquals( pageName( 12 ), all.get( 0 ) );
        assertEquals( pageName( 29 ), all.get( 17 ) );
    }

    // ---- bounded search: same leading results -----------------------------------------------------------------

    @Test
    void aBoundedSearchReturnsTheLeadingResultsOfTheUnboundedOne() throws Exception {
        indexRanked( 50 );
        final DefaultLuceneSearcher searcher = newSearcher();
        final List< String > all = names( searcher.findPages( "alpha", 0, context ) );

        assertEquals( all.subList( 0, 5 ), names( searcher.findPages( "alpha", 0, context, 5 ) ) );
        assertEquals( all.subList( 0, 1 ), names( searcher.findPages( "alpha", context, 1 ) ) );
        assertEquals( all, names( searcher.findPages( "alpha", 0, context, 50 ) ) );
    }

    @Test
    void successivePagesCutFromBoundedSearchesMatchThePagesOfTheFullList() throws Exception {
        indexRanked( 50 );
        forbidTop( 7 );
        final DefaultLuceneSearcher searcher = newSearcher();
        final List< String > all = names( searcher.findPages( "alpha", 0, context ) );

        final int pageSize = 10;
        for ( int offset = 0; offset < all.size(); offset += pageSize ) {
            final List< String > bounded = names( searcher.findPages( "alpha", 0, context, offset + pageSize ) );
            final List< String > page = bounded.subList( offset, Math.min( bounded.size(), offset + pageSize ) );
            assertEquals( all.subList( offset, Math.min( all.size(), offset + pageSize ) ), page, "page at offset " + offset );
        }
    }

    @Test
    void aBoundedSearchStillFillsAPageWhenTheTopHitsAreMostlyNotViewable() throws Exception {
        indexRanked( 60 );
        forbidTop( 45 );
        final DefaultLuceneSearcher searcher = newSearcher();
        final List< String > all = names( searcher.findPages( "alpha", 0, context ) );

        final List< String > top = names( searcher.findPages( "alpha", 0, context, 10 ) );

        assertEquals( 10, top.size() );
        assertEquals( all.subList( 0, 10 ), top );
        assertEquals( pageName( 45 ), top.get( 0 ) );
        assertTrue( top.stream().noneMatch( forbidden::contains ), "a page the session may not view must never come back" );
    }

    @Test
    void aBoundedSearchWithFewerMatchesThanWantedReturnsThemAll() throws Exception {
        indexRanked( 6 );
        forbidTop( 2 );

        assertEquals( 4, newSearcher().findPages( "alpha", 0, context, 25 ).size() );
        assertTrue( newSearcher().findPages( "alpha", 0, context, 0 ).isEmpty() );
    }

    @Test
    void aBoundedSearchWhoseEveryHitIsForbiddenReturnsNothing() throws Exception {
        indexRanked( 40 );
        forbidTop( 40 );

        assertTrue( newSearcher().findPages( "alpha", 0, context, 5 ).isEmpty() );
    }

    @Test
    void aBoundedSearchWithSnippetsReturnsTheSnippetsOfTheLeadingResults() throws Exception {
        indexRanked( 30 );
        final DefaultLuceneSearcher searcher = newSearcher();
        final List< SearchResult > all = new ArrayList<>( searcher.findPages( "alpha", LuceneSearcher.FLAG_CONTEXTS, context ) );

        final List< SearchResult > top = new ArrayList<>( searcher.findPages( "alpha", LuceneSearcher.FLAG_CONTEXTS, context, 4 ) );

        assertEquals( 4, top.size() );
        for ( int i = 0; i < 4; i++ ) {
            assertEquals( all.get( i ).getPage().getName(), top.get( i ).getPage().getName() );
            assertEquals( all.get( i ).getScore(), top.get( i ).getScore() );
            assertNotNull( top.get( i ).getContexts() );
            assertFalse( top.get( i ).getContexts().length == 0, "a snippet is still produced for a returned hit" );
        }
    }

    // ---- bounded search: only what it returns is fetched ------------------------------------------------------

    @Test
    void aBoundedSearchDoesNotLoadOrPermissionCheckHitsItDoesNotReturn() throws Exception {
        indexTied( 400 );

        final int returned = newSearcher().findPages( "alpha", 0, context, 5 ).size();

        assertEquals( 5, returned );
        assertEquals( 5, pagesLoaded.get(), "pages loaded for a 5-result search" );
        assertEquals( 5, namesChecked.get(), "names permission-checked for a 5-result search" );
    }

    @Test
    void anUnboundedSearchStillLoadsEveryHit() throws Exception {
        indexTied( 400 );

        assertEquals( 400, newSearcher().findPages( "alpha", 0, context ).size() );
        assertEquals( 400, pagesLoaded.get() );
        assertEquals( 400, namesChecked.get() );
    }

    @Test
    void aBoundedSearchDeepensOnlyAsFarAsPermissionFilteringRequires() throws Exception {
        indexRanked( 300 );
        forbidTop( 100 );

        final int returned = newSearcher().findPages( "alpha", 0, context, 5 ).size();

        assertEquals( 5, returned );
        assertTrue( pagesLoaded.get() < 220, "loaded " + pagesLoaded.get() + " pages to find 5 past 100 forbidden ones" );
    }

    @Test
    void aSearchByNameReturnsOnlyTheNamedPagesThatMatchAndAreViewableWithTheirFullSearchScores() throws Exception {
        indexRanked( 300 );
        forbidden.add( pageName( 250 ) );
        final DefaultLuceneSearcher searcher = newSearcher();
        final List< SearchResult > all = new ArrayList<>( searcher.findPages( "alpha", 0, context ) );
        pagesLoaded.set( 0 );

        final List< SearchResult > named = new ArrayList<>( searcher.findPagesNamed( "alpha", context,
                List.of( pageName( 200 ), pageName( 250 ), pageName( 7 ), "NoSuchPage" ) ) );

        assertEquals( List.of( pageName( 7 ), pageName( 200 ) ), names( named ) );
        for ( final SearchResult r : named ) {
            final SearchResult same = all.stream().filter( a -> a.getPage().getName().equals( r.getPage().getName() ) ).findFirst().orElseThrow();
            assertEquals( same.getScore(), r.getScore() );
        }
        assertTrue( pagesLoaded.get() <= 4, "loaded " + pagesLoaded.get() + " pages to look up 4 names" );
    }

    @Test
    void aSearchByNameIsNotCountedAsASearchAndNeverReportsZeroResults() throws Exception {
        indexRanked( 30 );
        final DefaultLuceneSearcher searcher = newSearcher();

        assertTrue( searcher.findPagesNamed( "alpha", context, List.of( "NoSuchPage" ) ).isEmpty() );
        assertEquals( 1, searcher.findPagesNamed( "alpha", context, List.of( pageName( 3 ) ) ).size() );

        org.mockito.Mockito.verify( lifecycle, org.mockito.Mockito.never() ).recordSearchMetrics( org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyBoolean() );

        searcher.findPages( "alpha", 0, context, 5 );
        org.mockito.Mockito.verify( lifecycle, org.mockito.Mockito.times( 1 ) ).recordSearchMetrics( org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.eq( false ) );
    }
}
