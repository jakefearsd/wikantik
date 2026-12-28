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
package com.wikantik.knowledge.currency;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.wikantik.api.core.Page;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.livevalues.LiveValues;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.StructuralIndexService;
import com.wikantik.api.pagegraph.Verification;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.knowledge.chunking.ChangeNotes;
import com.wikantik.knowledge.chunking.ChangeNotes.Note;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * How current a served section is: the {@link ChangeNotes} that apply to it, and when its page was last edited and
 * verified. Read when an answer is written out, for sections the caller may already view; it checks no access itself.
 * A page that cannot be read has no notes and no dates, with a warning in the log: this never fails an answer.
 */
public final class PageCurrency {

    private static final Logger LOG = LogManager.getLogger( PageCurrency.class );

    /** Pages whose notes stay cached; only pages that may hold one are cached at all. */
    private static final int CACHED_PAGES = 1024;

    /** Knows nothing about any page. */
    public static final PageCurrency NONE = new PageCurrency( slug -> Facts.UNKNOWN );

    /** What is known about one page; the dates are null when unknown. */
    private record Facts( Map< List< String >, List< Note > > notes, LocalDate edited, LocalDate verified ) {
        static final Facts UNKNOWN = new Facts( Map.of(), null, null );
    }

    /** A page's text by length and hash: an edit misses, without keeping the text itself. */
    private record Key( String slug, int length, int hash ) {}

    private final Function< String, Facts > facts;

    private PageCurrency( final Function< String, Facts > facts ) {
        this.facts = facts;
    }

    /**
     * @param pages      where page text and edit dates come from; null gives {@link #NONE}
     * @param index      where verification dates come from; null means none are known
     * @param liveValues resolved per page, may yield null; headings are matched as readers see them, tokens expanded
     */
    public static PageCurrency of( final PageManager pages, final StructuralIndexService index,
                                   final Supplier< LiveValues > liveValues ) {
        if ( pages == null ) {
            return NONE;
        }
        // Direct executor: eviction runs on the calling thread, so the bound holds without a background hop.
        final Cache< Key, Map< List< String >, List< Note > > > cache =
                Caffeine.newBuilder().maximumSize( CACHED_PAGES ).executor( Runnable::run ).build();
        return new PageCurrency( slug -> {
            try {
                final Page page = pages.getPageWithoutMetadata( slug, PageProvider.LATEST_VERSION );
                return page == null ? Facts.UNKNOWN : new Facts(
                        notesOf( slug, pages.getPureText( slug, PageProvider.LATEST_VERSION ), liveValues.get(), cache ),
                        page.getLastModified() == null ? null : day( page.getLastModified().toInstant() ),
                        verifiedDay( index, slug ) );
            } catch ( final RuntimeException e ) {
                LOG.warn( "Could not read how current page '{}' is; serving it without change notes and dates: {}",
                        slug, e.getMessage(), e );
                return Facts.UNKNOWN;
            }
        } );
    }

    /** The same answers, with each page looked up once: for one response, which asks about a page many times. */
    public PageCurrency snapshot() {
        final Map< String, Facts > seen = new HashMap<>();
        return new PageCurrency( slug -> seen.computeIfAbsent( slug, facts ) );
    }

    /** The notes that apply to a section, those of its enclosing sections first; empty when there are none. */
    public List< Note > notes( final String slug, final List< String > headingPath ) {
        return facts.apply( slug ).notes().getOrDefault( headingPath, List.of() );
    }

    /** The day (UTC) the page was last saved. */
    public Optional< LocalDate > edited( final String slug ) {
        return Optional.ofNullable( facts.apply( slug ).edited() );
    }

    /** The day (UTC) somebody last confirmed the page is right. */
    public Optional< LocalDate > verified( final String slug ) {
        return Optional.ofNullable( facts.apply( slug ).verified() );
    }

    private static Map< List< String >, List< Note > > notesOf( final String slug, final String pageText,
            final LiveValues liveValues, final Cache< Key, Map< List< String >, List< Note > > > cache ) {
        if ( pageText == null || !ChangeNotes.mayHaveNotes( pageText ) ) {
            return Map.of();
        }
        final String body = pageText.substring( FrontmatterParser.bodyOffset( pageText ) );
        final String shown = liveValues == null ? body : liveValues.expandBody( body );
        return cache.get( new Key( slug, shown.length(), shown.hashCode() ), k -> ChangeNotes.byHeadingPath( shown ) );
    }

    private static LocalDate verifiedDay( final StructuralIndexService index, final String slug ) {
        return index == null ? null : index.resolveCanonicalIdFromSlug( slug ).flatMap( index::verificationOf )
                .map( Verification::verifiedAt ).map( PageCurrency::day ).orElse( null );
    }

    private static LocalDate day( final Instant when ) {
        return LocalDate.ofInstant( when, ZoneOffset.UTC );
    }
}
