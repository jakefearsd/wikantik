/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package com.wikantik.knowledge;

import com.wikantik.api.core.Context;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.search.SearchResult;
import com.wikantik.search.SearchManager;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * BM25 retrieval takes a natural-language query. The fake search manager parses what it is given with Lucene's classic
 * query parser, as the real searcher does, and refuses what Lucene refuses, so a query that reaches it still holding
 * query syntax fails here the way it fails in production.
 */
class Bm25SearchTest {

    private final Context ctx = mock( Context.class );
    private final List< String > parsed = new ArrayList<>();

    private SearchManager lucenePickySearchManager() throws Exception {
        final SearchManager sm = mock( SearchManager.class );
        when( sm.findPages( anyString(), any() ) ).thenAnswer( inv -> {
            final String query = inv.getArgument( 0 );
            try {
                new QueryParser( "contents", new StandardAnalyzer() ).parse( query );
            } catch ( final ParseException e ) {
                throw new ProviderException( "You have entered a query Lucene cannot process [" + query + "]: " + e.getMessage(), e );
            }
            parsed.add( query );
            return List.of( mock( SearchResult.class ) );
        } );
        return sm;
    }

    @ParameterizedTest
    @ValueSource( strings = {
            "tools/search_wiki response JSON fields results snippet url score; GET /tools/page response fields",
            "hybrid/retrieval",
            "a/b",
            "unbalanced \"quote here",
            "what is (this",
            "field:value and [brackets",
            "trailing AND",
            "NOT sure about this",
            "wild*card? and ~fuzzy^2 {x} \\ back",
            "state-of-the-art && foo || bar !baz",
    } )
    void punctuationInANaturalLanguageQueryNeverEmptiesTheResult( final String query ) throws Exception {
        final var found = new Bm25Search( lucenePickySearchManager() ).search( query, ctx );

        assertTrue( found.isPresent(), "query rejected by Lucene: " + query );
        assertEquals( 1, found.get().size() );
    }

    @Test
    void theWordsOfTheQueryReachTheSearchUnchangedApartFromEscaping() throws Exception {
        new Bm25Search( lucenePickySearchManager() ).search( "tools/search_wiki: response", ctx );

        assertEquals( 1, parsed.size() );
        assertTrue( parsed.get( 0 ).contains( "search_wiki" ) && parsed.get( 0 ).contains( "response" ), parsed.get( 0 ) );
    }

    @Test
    void aFailureIsStillEmpty() throws Exception {
        final SearchManager failing = mock( SearchManager.class );
        when( failing.findPages( anyString(), any() ) ).thenThrow( new ProviderException( "index gone" ) );

        assertTrue( new Bm25Search( failing ).search( "some query", ctx ).isEmpty() );
    }
}
