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
package com.wikantik.mcp.tools;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure projections from a page's frontmatter facts to the structured-data blocks that
 * {@link PreviewStructuredDataTool} reports (meta description, Open Graph, JSON-LD, Atom feed, news sitemap),
 * plus the frontmatter field readers they share. Split out so the tool keeps only orchestration.
 * Invariant: stateless; every method is a deterministic function of its arguments (the news sitemap reads the clock).
 */
final class StructuredDataBuilders {

    /** Days a page stays news-eligible; keep equal to {@code SitemapServlet.NEWS_CUTOFF_DAYS}, which the live sitemap uses. */
    private static final int NEWS_CUTOFF_DAYS = 2;

    private StructuredDataBuilders() {
    }

    static Map< String, Object > metaDescription( final String pageName, final String appName,
                                                          final String summary ) {
        final Map< String, Object > desc = new LinkedHashMap<>();
        if ( summary != null ) {
            desc.put( "text", summary );
            desc.put( "source", "frontmatter_summary" );
            desc.put( "length", summary.length() );
        } else {
            final String fallback = pageName + " - " + appName + " wiki page.";
            desc.put( "text", fallback );
            desc.put( "source", "generic_fallback" );
            desc.put( "length", fallback.length() );
        }
        return desc;
    }

    static Map< String, Object > openGraph( final String pageName, final String appName,
                                                    final String summary, final List< String > tags ) {
        final Map< String, Object > og = new LinkedHashMap<>();
        og.put( "title", pageName + " - " + appName );
        og.put( "type", "article" );
        og.put( "description", summary != null ? summary : pageName + " - A page on " + appName + "." );
        if ( !tags.isEmpty() ) {
            og.put( "articleTags", tags );
        }
        return og;
    }

    /**
     * The frontmatter-derived facts the JSON-LD block is computed from; grouped so {@link #jsonLd} takes
     * one value rather than seven loose parameters whose order is easy to transpose (several are Strings).
     * A null {@code summary}, {@code date} or {@code cluster} means the field is absent; the lists are never null.
     */
    record JsonLdFacts( String pageName, String summary, List< String > tags, String date,
                                String cluster, List< String > related, boolean isHub ) {
    }

    static Map< String, Object > jsonLd( final JsonLdFacts f, final String baseUrl ) {
        final String pageName = f.pageName();
        final String summary = f.summary();
        final List< String > tags = f.tags();
        final String date = f.date();
        final String cluster = f.cluster();
        final boolean isHub = f.isHub();
        final Map< String, Object > ld = new LinkedHashMap<>();
        ld.put( "@type", isHub ? "CollectionPage" : "Article" );
        ld.put( "headline", pageName );

        if ( summary != null ) {
            ld.put( "description", summary );
        }
        if ( !tags.isEmpty() ) {
            ld.put( "keywords", String.join( ", ", tags ) );
        }
        if ( date != null ) {
            ld.put( "datePublished", date );
        }
        if ( cluster != null ) {
            ld.put( "articleSection", cluster );
        }

        addRelations( ld, f, baseUrl );

        return ld;
    }

    /**
     * Adds the relation properties, which differ by page kind: a hub lists its related pages as {@code hasPart},
     * while a non-hub page names its cluster in {@code isPartOf} and links its related pages as {@code relatedLink}.
     * Mirrors what the published JSON-LD emitter does for the same page.
     */
    private static void addRelations( final Map< String, Object > ld, final JsonLdFacts f, final String baseUrl ) {
        final List< String > related = f.related();
        if ( f.isHub() ) {
            if ( !related.isEmpty() ) {
                final List< Map< String, String > > parts = new ArrayList<>();
                for ( final String rel : related ) {
                    parts.add( Map.of( "@type", "Article", "name", rel,
                            "url", baseUrl + "/wiki/" + rel ) );
                }
                ld.put( "hasPart", parts );
            }
            return;
        }
        if ( f.cluster() != null ) {
            ld.put( "isPartOf", Map.of( "@type", "CollectionPage", "name", f.cluster() ) );
        }
        if ( !related.isEmpty() ) {
            final List< String > links = new ArrayList<>();
            for ( final String rel : related ) {
                links.add( baseUrl + "/wiki/" + rel );
            }
            ld.put( "relatedLink", links );
        }
    }

    static Map< String, Object > atomFeed( final String summary, final List< String > tags ) {
        final Map< String, Object > atom = new LinkedHashMap<>();
        atom.put( "included", true );
        atom.put( "hasSummary", summary != null );
        if ( !tags.isEmpty() ) {
            atom.put( "categoryTags", tags );
        }
        return atom;
    }

    static Map< String, Object > newsSitemap( final Instant changed, final List< String > tags,
                                                      final Map< String, Object > metadata ) {
        final Map< String, Object > news = new LinkedHashMap<>();

        if ( tags.isEmpty() ) {
            news.put( "eligible", false );
            news.put( "reason", "No tags — pages without frontmatter tags never appear in News Sitemap" );
            return news;
        }

        if ( metadata.isEmpty() ) {
            news.put( "eligible", false );
            news.put( "reason", "No frontmatter metadata" );
            return news;
        }

        final long cutoffMillis = System.currentTimeMillis()
                - ( ( long ) NEWS_CUTOFF_DAYS * 24 * 60 * 60 * 1000 );
        if ( changed != null && changed.toEpochMilli() >= cutoffMillis ) {
            news.put( "eligible", true );
            news.put( "reason", "Has tags and modified within " + NEWS_CUTOFF_DAYS + " days" );
        } else {
            news.put( "eligible", false );
            news.put( "reason", "Page not modified within the last " + NEWS_CUTOFF_DAYS + " days" );
        }

        return news;
    }

    // Same shape JsonLdEmitter publishes for dateModified.
    static final DateTimeFormatter DATE_MODIFIED =
            DateTimeFormatter.ofPattern( "yyyy-MM-dd'T'HH:mm:ss'Z'" ).withZone( ZoneOffset.UTC );

    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern( "yyyy-MM-dd" );

    static String stringField( final Map< String, Object > metadata, final String key ) {
        final Object val = metadata.get( key );
        if ( val == null ) {
            return null;
        }
        // SnakeYAML parses ISO dates as java.util.Date — convert back to string.
        // ZoneOffset.UTC, not systemDefault(): SnakeYAML anchors a bare `date: 2026-03-15`
        // at UTC midnight, so reading it back in a zone west of Greenwich reports the
        // previous day. This preview is what a curator checks their structured data
        // against, so it must show the same date PageSeoModel will publish.
        if ( val instanceof java.util.Date dateVal ) {
            return ISO_DATE.format( dateVal.toInstant().atZone( ZoneOffset.UTC ).toLocalDate() );
        }
        return val.toString();
    }

    @SuppressWarnings( "unchecked" )
    static List< String > listField( final Map< String, Object > metadata, final String key ) {
        final Object val = metadata.get( key );
        if ( val instanceof List< ? > list && !list.isEmpty() ) {
            final List< String > result = new ArrayList<>();
            for ( final Object item : list ) {
                result.add( item.toString() );
            }
            return result;
        }
        return List.of();
    }
}
