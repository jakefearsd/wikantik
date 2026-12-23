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
package com.wikantik.rest;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.wikantik.api.core.Engine;
import com.wikantik.wikilink.WikiLinkResolver;
import com.wikantik.api.core.Page;
import com.wikantik.api.exceptions.ProviderException;
import com.wikantik.api.identity.IdentityDisplay;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST controller for listing pages.
 * <p>
 * Mapped to {@code /api/pages} (no path info). Handles:
 * <ul>
 *   <li>{@code GET /api/pages} - List all pages with optional prefix filter and pagination</li>
 * </ul>
 * <p>
 * Query parameters:
 * <ul>
 *   <li>{@code prefix} - Filter pages whose names start with this prefix</li>
 *   <li>{@code limit} - Maximum number of results (default 100)</li>
 *   <li>{@code offset} - Number of results to skip (default 0)</li>
 *   <li>{@code q} - Case-insensitive substring search on page names, ranked exact, prefix, then substring</li>
 *   <li>{@code names} - Comma-separated page names (at most 50); returns only those that exist and are viewable</li>
 * </ul>
 */
@RestController
@RequestMapping( "/api/pages" )
public class PageListResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( PageListResource.class );

    private static final int DEFAULT_LIMIT = 100;

    /** D8: cap on {@code limit} to keep responses bounded; requests above this are rejected. */
    static final int MAX_LIMIT = 1_000;

    public PageListResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        LOG.debug( "GET page list" );

        final String prefix = request.getParameter( "prefix" );
        final int limit = parseIntParam( request, "limit", DEFAULT_LIMIT );
        final int offset = parseIntParam( request, "offset", 0 );
        final String q = request.getParameter( "q" );
        final String namesParam = request.getParameter( "names" );
        final List< String > wantedNames = PageNameQuery.parseNames( namesParam );

        // D8: a negative limit would reach Stream.limit() and throw IllegalArgumentException (a 500);
        // validate here and answer 400 instead.
        if ( limit < 0 ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "limit must be >= 0 (got " + limit + ")" );
            return;
        }
        if ( limit > MAX_LIMIT ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "limit must be <= " + MAX_LIMIT + " (got " + limit + ")" );
            return;
        }
        if ( offset < 0 ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "offset must be >= 0 (got " + offset + ")" );
            return;
        }

        if ( wantedNames.size() > PageNameQuery.MAX_NAMES ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "names accepts at most " + PageNameQuery.MAX_NAMES + " page names (got " + wantedNames.size() + ")" );
            return;
        }

        final PageManager pm = getSubsystems().page().pages();
        final PublicIdentity identity = getSubsystems().auth().publicIdentity();

        final Collection< Page > candidates;
        try {
            candidates = namesParam != null ? pagesNamed( pm, wantedNames ) : pm.getAllPages();
        } catch ( final ProviderException e ) {
            LOG.error( "Error listing pages: {}", e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error listing pages; see server log" );
            return;
        }

        // Prefix filter, then q= ranking (alphabetical when q is absent), then the ACL filter below.
        List< Page > filtered = PageNameQuery.rank(
                candidates.stream().filter( page -> prefix == null || page.getName().startsWith( prefix ) ).toList(),
                Page::getName, q, titleLookup() );

        // Authorization: drop pages the caller cannot view so ACL-restricted page names
        // are not disclosed in the global listing. Filter before pagination so `total`
        // and offset/limit operate over the viewable set.
        final java.util.Set< String > viewable = filterViewable( request,
                filtered.stream().map( Page::getName ).toList() );
        filtered = filtered.stream()
                .filter( page -> viewable.contains( page.getName() ) )
                .toList();

        final int total = filtered.size();

        filtered = filtered.stream()
                .skip( offset )
                .limit( limit )
                .toList();

        // Cluster membership and the derived flag both live in the structural
        // index (frontmatter-derived), not on the Page itself. Build a slug→cluster
        // map plus a derived-slug set so the sidebar can group pages by cluster
        // and badge synced-from-external-source pages. Restricted to the returned
        // slice (post-pagination) so this doesn't walk the entire sitemap on every
        // request. Degrades gracefully if the index is unavailable.
        final java.util.Set< String > sliceNames = filtered.stream()
                .map( Page::getName )
                .collect( java.util.stream.Collectors.toSet() );
        final SpineMeta spineMeta = loadSpineMeta( sliceNames );

        final List< Map< String, Object > > pageList = filtered.stream()
                .map( page -> toEntry( page, spineMeta, identity ) )
                .toList();

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "pages", pageList );
        result.put( "total", total );
        result.put( "offset", offset );
        result.put( "limit", limit );

        if ( "true".equals( request.getParameter( "resolve" ) ) && namesParam != null ) {
            sendWithResolved( request, response, result, wantedNames );
            return;
        }
        sendJson( response, result );
    }

    /**
     * Adds {@code resolved}: each requested name (verbatim) to the page it resolves to, or JSON null when it does
     * not resolve or the caller cannot view the target (so the map is not an existence oracle).
     */
    private void sendWithResolved( final HttpServletRequest request, final HttpServletResponse response,
                                   final Map< String, Object > result, final List< String > wantedNames )
            throws IOException {
        final WikiLinkResolver resolver = new WikiLinkResolver( getEngine()::getFinalPageName, this::titleLookup );
        final Map< String, String > targets = new LinkedHashMap<>();
        for ( final String wanted : wantedNames ) {
            final WikiLinkResolver.Resolution r = resolver.resolve( wanted );
            targets.put( wanted, r.exists() ? r.pageName() : null );
        }
        final java.util.Set< String > viewable = filterViewable( request,
                targets.values().stream().filter( java.util.Objects::nonNull ).distinct().toList() );
        final JsonObject resolved = new JsonObject();
        targets.forEach( ( wanted, target ) -> resolved.add( wanted,
                target != null && viewable.contains( target ) ? new JsonPrimitive( target ) : JsonNull.INSTANCE ) );
        // Tree first (default null handling for the payload), then write with nulls kept for the resolved map.
        final JsonObject tree = GSON.toJsonTree( result ).getAsJsonObject();
        tree.add( "resolved", resolved );
        RestJson.sendJsonKeepingNulls( response, tree );
    }

    /** One {@code pages[]} entry; the structural-index fields are present only when the index knows them. */
    private static Map< String, Object > toEntry( final Page page, final SpineMeta spineMeta,
                                                  final PublicIdentity identity ) {
        final Map< String, Object > entry = new LinkedHashMap<>();
        entry.put( "name", page.getName() );
        entry.put( "lastModified", page.getLastModified() );
        entry.put( "version", Math.max( page.getVersion(), 1 ) );
        entry.put( "author", IdentityDisplay.ofAuthor( identity, page.getAuthor() ) );
        putIfPresent( entry, "cluster", spineMeta.clusterBySlug().get( page.getName() ) );
        if ( spineMeta.derivedSlugs().contains( page.getName() ) ) {
            entry.put( "derived", true );
        }
        putIfPresent( entry, "title", spineMeta.titleBySlug().get( page.getName() ) );
        return entry;
    }

    private static void putIfPresent( final Map< String, Object > entry, final String key, final String value ) {
        if ( value != null ) {
            entry.put( key, value );
        }
    }

    /** The pages among {@code names} that exist ({@code names=} existence check); unknown names are dropped. */
    private static Collection< Page > pagesNamed( final PageManager pm, final List< String > names ) {
        return names.stream().map( n -> pm.getPageWithoutMetadata( n, PageProvider.LATEST_VERSION ) ).filter( java.util.Objects::nonNull ).toList();
    }

    /**
     * Slug → cluster map, the set of derived-page slugs, and slug → display title
     * (only where the frontmatter title differs from the slug), all sourced from
     * the structural index in a single {@code sitemap()} pass, restricted to
     * {@code wanted} (the page names actually returned in this response, i.e.
     * the post-pagination slice).
     */
    private record SpineMeta( Map< String, String > clusterBySlug, java.util.Set< String > derivedSlugs,
                              Map< String, String > titleBySlug ) {

        SpineMeta() {
            this( new HashMap<>(), new java.util.HashSet<>(), new HashMap<>() );
        }

        void accept( final PageDescriptor d ) {
            if ( d.cluster() != null && !d.cluster().isBlank() ) {
                clusterBySlug.put( d.slug(), d.cluster() );
            }
            if ( d.derived() ) {
                derivedSlugs.add( d.slug() );
            }
            if ( d.title() != null && !d.title().isBlank() && !d.title().equals( d.slug() ) ) {
                titleBySlug.put( d.slug(), d.title().trim() );
            }
        }
    }

    /**
     * Loads {@link SpineMeta} for {@code wanted}. Returns empty collections
     * (never null) when the index is unavailable or errors, so the page list
     * still renders — just without cluster grouping or derived badges in the
     * sidebar.
     */
    private SpineMeta loadSpineMeta( final java.util.Set< String > wanted ) {
        final SpineMeta meta = new SpineMeta();
        if ( wanted.isEmpty() ) {
            return meta;
        }
        try {
            final StructuralIndexService idx = getSubsystems().pageGraph().structuralIndexService();
            if ( idx == null ) {
                return meta;
            }
            // Use sitemap() — the full, unbounded projection. listPagesByFilter
            // (with StructuralFilter.none()) silently caps at 100 pages, which
            // would leave all but the first 100 pages clusterless in the sidebar.
            for ( final PageDescriptor d : idx.sitemap().pages() ) {
                if ( wanted.contains( d.slug() ) ) {
                    meta.accept( d );
                }
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not load cluster/derived/title metadata for page list: {}", e.getMessage() );
        }
        return meta;
    }


    private java.util.Optional< com.wikantik.api.pagegraph.PageTitleLookup > titleLookup() {
        try {
            final com.wikantik.api.pagegraph.StructuralIndexService idx =
                    getSubsystems().pageGraph().structuralIndexService();
            return idx == null ? java.util.Optional.empty() : idx.titleLookup();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Title lookup unavailable; ranking by page name only: {}", e.getMessage(), e );
            return java.util.Optional.empty();
        }
    }
}
