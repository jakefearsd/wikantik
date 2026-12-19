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
package com.wikantik.knowledge.testfakes;

import com.wikantik.api.search.SearchResult;
import com.wikantik.event.WikiEvent;
import com.wikantik.search.SearchManager;
import com.wikantik.search.SearchProvider;

import java.util.*;

/**
 * Minimal SearchManager fake for unit tests.
 * The only abstract method on SearchManager itself is getSearchEngine();
 * all PageFilter and WikiEventListener methods have default implementations.
 * We override findPages() directly (it has a default but calls getSearchEngine),
 * so tests can inject results without a real search provider.
 */
public class FakeSearchManager implements SearchManager {

    private List< SearchResult > nextResults = List.of();
    private final java.util.Map< String, List< SearchResult > > byToken = new java.util.LinkedHashMap<>();
    private volatile String lastQuery;

    public void setResults( final List< SearchResult > results ) {
        this.nextResults = List.copyOf( results );
    }

    /** Query-sensitive mode: return {@code results} only when the query contains {@code token}. */
    public void whenQueryContains( final String token, final SearchResult... results ) {
        byToken.put( token.toLowerCase( java.util.Locale.ROOT ), List.of( results ) );
    }

    private com.wikantik.api.core.Context lastContext;

    /** The context most recently passed to {@link #findPages} (whose session the lexical search runs as). */
    public com.wikantik.api.core.Context lastContext() {
        return lastContext;
    }

    /** The query string most recently passed to {@link #findPages} (e.g. to assert expansion). */
    public String lastQuery() {
        return lastQuery;
    }

    @Override
    public Collection< SearchResult > findPages( final String query,
            final com.wikantik.api.core.Context ctx ) {
        this.lastQuery = query;
        this.lastContext = ctx;
        unboundedCalls.incrementAndGet();
        if ( !byToken.isEmpty() ) {
            final String q = query == null ? "" : query.toLowerCase( java.util.Locale.ROOT );
            final List< SearchResult > out = new java.util.ArrayList<>();
            for ( final var e : byToken.entrySet() ) {
                if ( q.contains( e.getKey() ) ) {
                    out.addAll( e.getValue() );
                }
            }
            return out;
        }
        return nextResults;
    }

    private volatile int lastMaxResults = -1;
    private final java.util.concurrent.atomic.AtomicInteger unboundedCalls = new java.util.concurrent.atomic.AtomicInteger();

    /** How many unbounded {@code findPages(query, ctx)} searches ran (bounded ones delegate here, so see {@link #fullSearches()}). */
    public int fullSearches() {
        return unboundedCalls.get() - boundedCalls;
    }

    private int boundedCalls;

    /** The {@code maxResults} of the most recent bounded {@code findPages}, or -1 when none was made. */
    public int lastMaxResults() {
        return lastMaxResults;
    }

    /** The bounded search: the same results as the unbounded one, cut to {@code maxResults}, like a real provider. */
    @Override
    public Collection< SearchResult > findPages( final String query,
            final com.wikantik.api.core.Context ctx, final int maxResults ) {
        lastMaxResults = maxResults;
        boundedCalls++;
        final Collection< SearchResult > all = findPages( query, ctx );
        return all.size() <= maxResults ? all : all.stream().limit( maxResults ).toList();
    }

    /** The lookup by name: the full search's results for those pages only. */
    @Override
    public Collection< SearchResult > findPagesNamed( final String query,
            final com.wikantik.api.core.Context ctx, final Collection< String > pageNames ) {
        boundedCalls++;
        return findPages( query, ctx ).stream().filter( r -> pageNames.contains( r.getPage().getName() ) ).toList();
    }

    @Override
    public SearchProvider getSearchEngine() {
        throw new UnsupportedOperationException();
    }

    @Override
    public void actionPerformed( final WikiEvent event ) {
        throw new UnsupportedOperationException();
    }
}
