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

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.providers.WikiProvider;
import com.wikantik.api.search.SearchResult;

import java.io.IOException;
import java.util.Collection;

/**
 *  Interface for the search providers that handle searching the Wiki
 *
 *  @since 2.2.21.
 */
public interface SearchProvider extends WikiProvider {

    /**
     * Delete a page from the search index.
     *
     * @param page Page to remove from search index.
     */
    void pageRemoved( Page page );

    /**
     * Adds a WikiPage for indexing queue. This is called a queue, since this method is expected to return pretty quickly, and indexing to
     * be done in a separate thread.
     *
     *  @param page The WikiPage to be indexed.
     */
    void reindexPage( Page page );

    /**
     * Search for pages matching a search query.
     *
     * @param query query to search for
     * @param wikiContext the context within which to run the search
     * @return collection of pages that match query
     * @throws ProviderException if the search provider failed.
     * @throws IOException if for some reason the query could not be executed.
     */
    Collection< SearchResult > findPages( String query, Context wikiContext ) throws ProviderException, IOException;

    /**
     * The first {@code maxResults} results of {@link #findPages(String, Context)}, in the same order. A provider
     * that can stop early overrides this; the default searches in full and trims.
     *
     * @param query query to search for
     * @param wikiContext the context within which to run the search
     * @param maxResults the most results wanted
     * @return at most {@code maxResults} pages that match the query
     * @throws ProviderException if the search provider failed.
     * @throws IOException if for some reason the query could not be executed.
     */
    default Collection< SearchResult > findPages( final String query, final Context wikiContext, final int maxResults )
            throws ProviderException, IOException {
        final Collection< SearchResult > all = findPages( query, wikiContext );
        return all == null || all.size() <= maxResults ? all : all.stream().limit( Math.max( 0, maxResults ) ).toList();
    }

    /**
     * The results of {@link #findPages(String, Context)} that are among {@code pageNames}, as the full search scores
     * them. A provider that can look the names up directly overrides this; the default searches in full and filters.
     *
     * @param query query to search for
     * @param wikiContext the context within which to run the search
     * @param pageNames the pages wanted
     * @return the named pages that match the query and that the session may view
     * @throws ProviderException if the search provider failed.
     * @throws IOException if for some reason the query could not be executed.
     */
    default Collection< SearchResult > findPagesNamed( final String query, final Context wikiContext,
                                                       final Collection< String > pageNames ) throws ProviderException, IOException {
        final Collection< SearchResult > all = findPages( query, wikiContext );
        return all == null ? java.util.List.of()
                : all.stream().filter( r -> r.getPage() != null && pageNames.contains( r.getPage().getName() ) ).toList();
    }

}
