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

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The BM25 stage of retrieval, split out of {@link DefaultContextRetrievalService}. Invariant: never throws --
 * a failed search yields an empty Optional (retrieval then returns an empty result), logged by failure class.
 */
final class Bm25Search {

    private static final Logger LOG = LogManager.getLogger( DefaultContextRetrievalService.class );

    private final SearchManager searchManager;

    Bm25Search( final SearchManager searchManager ) {
        this.searchManager = searchManager;
    }

    /** @return the matches, or empty when the search failed */
    Optional< Collection< SearchResult > > search( final String effectiveQuery, final Context ctx ) {
        try {
            return Optional.of( java.util.Objects.requireNonNullElse( searchManager.findPages( effectiveQuery, ctx ), List.< SearchResult >of() ) );
        } catch ( final Exception e ) {
            // ParseException-rooted failures are client-class (malformed query
            // from the caller). Log without a stack trace to keep operator logs
            // clean. Anything else is server-class — keep the trace.
            if ( isQueryParseFailure( e ) ) {
                LOG.warn( "BM25 search rejected malformed query: {}", e.getMessage() );
            } else {
                LOG.warn( "BM25 search failed: {}", e.getMessage(), e );
            }
            return Optional.empty();
        }
    }

    /** True iff this exception (or any cause) is a Lucene query-parse failure. */
    private static boolean isQueryParseFailure( final Throwable t ) {
        for ( Throwable c = t; c != null; c = c.getCause() ) {
            if ( c instanceof org.apache.lucene.queryparser.classic.ParseException ) return true;
        }
        return false;
    }
}
