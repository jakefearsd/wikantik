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
import com.wikantik.api.search.SearchResult;
import com.wikantik.search.SearchManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.queryparser.classic.QueryParser;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The BM25 stage of retrieval, split out of {@link DefaultContextRetrievalService}. Invariant: never throws --
 * a failed search yields an empty Optional (retrieval then returns an empty result), logged by failure class.
 */
final class Bm25Search {

    private static final Logger LOG = LogManager.getLogger( DefaultContextRetrievalService.class );

    /** Pass as {@code maxResults} to take every match. */
    static final int UNBOUNDED = 0;

    private final SearchManager searchManager;

    Bm25Search( final SearchManager searchManager ) {
        this.searchManager = searchManager;
    }

    /**
     * @param effectiveQuery a natural-language query (any ontology expansion terms included): it is searched as words,
     *                       never as Lucene query syntax, so punctuation in it cannot empty the result
     * @return the matches, or empty when the search failed
     */
    Optional< Collection< SearchResult > > search( final String effectiveQuery, final Context ctx ) {
        return search( effectiveQuery, ctx, UNBOUNDED );
    }

    /**
     * As {@link #search(String, Context)}, but when {@code maxResults} is positive only the first that many matches
     * (the same ones, in the same order, as the leading part of the full list), so the lexical search loads and
     * permission-checks no more hits than the caller will look at.
     */
    Optional< Collection< SearchResult > > search( final String effectiveQuery, final Context ctx, final int maxResults ) {
        final String words = asWords( effectiveQuery );
        try {
            final Collection< SearchResult > found = maxResults > 0
                    ? searchManager.findPages( words, ctx, maxResults )
                    : searchManager.findPages( words, ctx );
            return Optional.of( java.util.Objects.requireNonNullElse( found, List.< SearchResult >of() ) );
        } catch ( final Exception e ) {
            // ParseException-rooted failures are client-class (malformed query
            // from the caller). Log without a stack trace to keep operator logs
            // clean. Anything else is server-class — keep the trace.
            if ( isQueryParseFailure( e ) ) {
                LOG.warn( "BM25 search rejected query [{}]: {}", effectiveQuery, e.getMessage() );
            } else {
                LOG.warn( "BM25 search failed for query [{}]: {}", effectiveQuery, e.getMessage(), e );
            }
            return Optional.empty();
        }
    }

    /**
     * The lexical results of just the named pages, with the scores the full search gives them; a name that does not
     * match, or that the caller may not view, is absent.
     *
     * @return by page name, or empty when the lookup failed
     */
    Optional< java.util.Map< String, SearchResult > > lookup( final String effectiveQuery, final Context ctx,
                                                              final Collection< String > names ) {
        try {
            final java.util.Map< String, SearchResult > byName = new java.util.HashMap<>();
            final Collection< SearchResult > found = searchManager.findPagesNamed( asWords( effectiveQuery ), ctx, names );
            if ( found != null ) {
                for ( final SearchResult sr : found ) {
                    if ( sr.getPage() != null ) {
                        byName.put( sr.getPage().getName(), sr );
                    }
                }
            }
            return Optional.of( byName );
        } catch ( final Exception e ) {
            LOG.warn( "BM25 lookup of {} named pages failed for query [{}]: {}", names.size(), effectiveQuery, e.getMessage() );
            return Optional.empty();
        }
    }

    /**
     * The query with every Lucene query-syntax character escaped, so it parses as plain words: a {@code /} would open
     * a regular expression, {@code :} a field, a quote or bracket an unbalanced phrase or range. The bare operators
     * {@code AND}, {@code OR} and {@code NOT} become ordinary words; as operators they make an empty or unparsable query.
     */
    static String asWords( final String query ) {
        if ( query == null ) {
            return null;
        }
        final StringBuilder out = new StringBuilder( query.length() + 8 );
        for ( final String token : QueryParser.escape( query ).split( "\\s+" ) ) {
            if ( token.isEmpty() ) {
                continue;
            }
            if ( out.length() > 0 ) {
                out.append( ' ' );
            }
            out.append( "AND".equals( token ) || "OR".equals( token ) || "NOT".equals( token )
                    ? token.toLowerCase( java.util.Locale.ROOT ) : token );
        }
        return out.toString();
    }

    /** True iff this exception (or any cause) is a Lucene query-parse failure. */
    private static boolean isQueryParseFailure( final Throwable t ) {
        for ( Throwable c = t; c != null; c = c.getCause() ) {
            if ( c instanceof org.apache.lucene.queryparser.classic.ParseException ) return true;
        }
        return false;
    }
}
