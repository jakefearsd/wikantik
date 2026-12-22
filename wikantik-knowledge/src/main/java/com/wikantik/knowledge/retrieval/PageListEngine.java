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
package com.wikantik.knowledge.retrieval;

import com.wikantik.api.pagegraph.ClusterPath;
import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.markdown.InlineTagSyntax;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.knowledge.PageList;
import com.wikantik.api.knowledge.PageListFilter;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.parser.markdown.ReaderTags;
import com.wikantik.search.FrontmatterMetadataCache;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import com.wikantik.api.exceptions.ProviderException;

/**
 * Listing, filtering, and frontmatter-metadata access for
 * {@link com.wikantik.knowledge.DefaultContextRetrievalService}.
 *
 * <p>{@link #metadataFor} is the single copy shared by every caller that
 * needs frontmatter metadata (list, filter, and per-page retrieval).</p>
 *
 * <p>Permissions: this class applies none itself. {@link #listPages(PageListFilter, java.util.function.Predicate)}
 * drops pages the caller's {@code viewable} predicate refuses before reading their metadata or body;
 * {@link #matchesFilter} and {@link #metadataFor} act on whatever page they are given. Stateless apart from
 * its final collaborators; safe for concurrent use.</p>
 */
public final class PageListEngine {

    private static final Logger LOG = LogManager.getLogger( PageListEngine.class );

    private final PageManager pageManager;
    private final FrontmatterMetadataCache fmCache;
    private final BiFunction< Page, Map< String, Object >, RetrievedPage > pageBuilder;
    private final Supplier< PublicIdentity > publicIdentity;
    private final Function< String, Optional< List< String > > > indexedInlineTags;

    /**
     * @param pageBuilder builds a {@link RetrievedPage} from a page and its
     *                    parsed metadata, using score {@code 0.0} and no
     *                    chunks/related pages — mirrors
     *                    {@code DefaultContextRetrievalService.buildRetrievedPage}'s
     *                    zero-score call shape from {@code listPages}. Kept as a
     *                    callback so the RetrievedPage-construction logic (URL
     *                    building included) stays a single copy on the owning
     *                    class rather than being duplicated here.
     */
    public PageListEngine(
            final PageManager pageManager,
            final FrontmatterMetadataCache fmCache,
            final BiFunction< Page, Map< String, Object >, RetrievedPage > pageBuilder ) {
        this( pageManager, fmCache, pageBuilder, () -> null );
    }

    /**
     * @param publicIdentity lets the {@code author} filter take the display name readers see; {@code () -> null}
     *        keeps exact matching on the stored string (tests, and engines without an identity service)
     */
    public PageListEngine(
            final PageManager pageManager,
            final FrontmatterMetadataCache fmCache,
            final BiFunction< Page, Map< String, Object >, RetrievedPage > pageBuilder,
            final Supplier< PublicIdentity > publicIdentity ) {
        this( pageManager, fmCache, pageBuilder, publicIdentity, name -> Optional.empty() );
    }

    /**
     * @param indexedInlineTags page name to the structural index's {@code writtenTags()} for that page; empty when the
     *        index is absent or does not hold the page, in which case the body is read and parsed instead
     */
    public PageListEngine(
            final PageManager pageManager,
            final FrontmatterMetadataCache fmCache,
            final BiFunction< Page, Map< String, Object >, RetrievedPage > pageBuilder,
            final Supplier< PublicIdentity > publicIdentity,
            final Function< String, Optional< List< String > > > indexedInlineTags ) {
        this.indexedInlineTags = indexedInlineTags == null ? name -> Optional.empty() : indexedInlineTags;
        this.pageManager = pageManager;
        this.fmCache = fmCache;
        this.pageBuilder = pageBuilder;
        this.publicIdentity = publicIdentity == null ? () -> null : publicIdentity;
    }

    public PageList listPages( final PageListFilter filter ) {
        return listPages( filter, name -> true );
    }

    /**
     * @param viewable whether the caller may view the page of that name: a page it refuses is dropped before matching, so
     *                 its body is never read for inline tags and it never counts towards {@link PageList#totalMatched()}
     */
    public PageList listPages( final PageListFilter filter, final java.util.function.Predicate< String > viewable ) {
        final PageListFilter f = filter == null ? PageListFilter.unfiltered() : filter;

        final Collection< Page > allPages;
        try {
            allPages = pageManager.getAllPages();
        } catch ( final ProviderException e ) {
            LOG.warn( "getAllPages failed: {}", e.getMessage(), e );
            return new PageList( List.of(), 0, f.limit(), f.offset() );
        }

        final List< RetrievedPage > matched = new ArrayList<>();
        for ( final Page page : allPages ) {
            if ( page == null || !viewable.test( page.getName() ) ) continue;
            final Map< String, Object > meta = metadataFor( page );
            if ( !matchesFilter( page, meta, f ) ) continue;
            matched.add( pageBuilder.apply( page, meta ) );
        }
        final int total = matched.size();
        final int from = Math.min( f.offset(), total );
        final int to = Math.min( from + Math.max( f.limit(), 1 ), total );
        return new PageList( matched.subList( from, to ), total, f.limit(), f.offset() );
    }

    public boolean matchesFilter( final Page page, final Map< String, Object > meta, final PageListFilter f ) {
        return clusterMatches( meta, f )
                && typeMatches( meta, f )
                && authorMatches( page, f )
                && tagsMatch( page, meta, f )
                && modifiedAfterMatches( page, f )
                && modifiedBeforeMatches( page, f );
    }

    /**
     * A page matches when ANY membership is the requested cluster or sits beneath
     * it. Comparing the raw frontmatter value would never match a list-valued {@code cluster:}.
     */
    private static boolean clusterMatches( final Map< String, Object > meta, final PageListFilter f ) {
        return f.cluster() == null
                || ClusterPath.memberships( meta.get( "cluster" ) ).stream()
                              .anyMatch( m -> ClusterPath.isSelfOrDescendant( m, f.cluster() ) );
    }

    private static boolean typeMatches( final Map< String, Object > meta, final PageListFilter f ) {
        return f.type() == null || f.type().equals( meta.get( "type" ) );
    }

    /**
     * The filter value is compared with what readers see in {@code author} — the stored author's
     * {@link PublicIdentity#displayName display name}, ignoring case and surrounding whitespace — and never with the
     * stored value itself. So typing a login (an email address under SSO) can never confirm authorship, whether the
     * account still exists, has no stored uid, or is gone and shown as "unknown contributor"; a stored legacy full name
     * or agent label is shown, and so matched, as written.
     */
    private boolean authorMatches( final Page page, final PageListFilter f ) {
        final String wanted = f.author();
        if ( wanted == null ) {
            return true;
        }
        final String stored = page.getAuthor();
        if ( stored == null ) {
            return false;
        }
        final PublicIdentity identity = publicIdentity.get();
        if ( identity == null ) {
            return wanted.equals( stored );
        }
        return identity.displayName( stored ).trim().equalsIgnoreCase( wanted.trim() );
    }

    /**
     * Tags compare by normalised identity over frontmatter and inline {@code #tags} (the same rule as
     * {@code list_pages_by_filter}). The body is read only when the frontmatter alone does not satisfy the filter.
     */
    private boolean tagsMatch( final Page page, final Map< String, Object > meta, final PageListFilter f ) {
        if ( f.tags() == null || f.tags().isEmpty() ) {
            return true;
        }
        final List< String > required = f.tags().stream().filter( java.util.Objects::nonNull )
                .map( InlineTagSyntax::normalise ).filter( t -> !t.isEmpty() ).toList();
        final List< String > fmTags = InlineTagSyntax.findableTags( stringList( meta.get( "tags" ) ), List.of() );
        if ( fmTags.containsAll( required ) ) {
            return true;
        }
        return InlineTagSyntax.findableTags( stringList( meta.get( "tags" ) ), inlineTagsOf( page ) )
                .containsAll( required );
    }

    /** The page's inline tags: the structural index's when it holds the page, else read off the body. */
    private List< String > inlineTagsOf( final Page page ) {
        try {
            final Optional< List< String > > indexed = indexedInlineTags.apply( page.getName() );
            if ( indexed != null && indexed.isPresent() ) {
                return indexed.get();
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Structural index lookup of inline tags failed for page '{}', reading the body instead: {}",
                    page.getName(), e.getMessage() );
        }
        final String text = pageManager.getPureText( page.getName(), PageProvider.LATEST_VERSION );
        final String body = text == null ? null : FrontmatterParser.parse( text ).body();
        return ReaderTags.written( body );
    }

    private static boolean modifiedAfterMatches( final Page page, final PageListFilter f ) {
        if ( f.modifiedAfter() == null ) return true;
        final Date d = page.getLastModified();
        return d != null && !d.toInstant().isBefore( f.modifiedAfter() );
    }

    private static boolean modifiedBeforeMatches( final Page page, final PageListFilter f ) {
        if ( f.modifiedBefore() == null ) return true;
        final Date d = page.getLastModified();
        return d != null && !d.toInstant().isAfter( f.modifiedBefore() );
    }

    /**
     * Returns the frontmatter metadata for the given page. The retrieval path
     * needs only metadata (never the body), so this routes through the shared
     * {@link FrontmatterMetadataCache} — keyed on {@code (pageName, lastModified)}
     * so an edit invalidates naturally — avoiding a fresh text read + YAML parse of
     * every candidate page on every query. The cache is an optional dependency; when
     * absent the read degrades to a direct parse. Returns an empty (never null) map.
     */
    public Map< String, Object > metadataFor( final Page page ) {
        if ( fmCache != null ) {
            return fmCache.get( page.getName(), page.getLastModified() );
        }
        final String text = pageManager.getPureText( page.getName(), PageProvider.LATEST_VERSION );
        return FrontmatterParser.parse( text == null ? "" : text ).metadata();
    }

    public static String stringOrEmpty( final Object o ) {
        return o == null ? "" : o.toString();
    }

    public static String stringOrNull( final Object o ) {
        return o == null ? null : o.toString();
    }

    @SuppressWarnings( "unchecked" )
    public static List< String > stringList( final Object o ) {
        if ( !( o instanceof List< ? > raw ) ) return List.of();
        final List< String > out = new ArrayList<>( raw.size() );
        for ( final Object item : raw ) if ( item != null ) out.add( item.toString() );
        return List.copyOf( out );
    }
}
