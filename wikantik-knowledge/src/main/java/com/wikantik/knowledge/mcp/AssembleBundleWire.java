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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.bundle.BundleSection;
import com.wikantik.api.bundle.CitationHandle;
import com.wikantik.knowledge.chunking.ChangeNotes;
import com.wikantik.knowledge.chunking.ChangeNotes.Note;
import com.wikantik.knowledge.currency.PageCurrency;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The {@code assemble_bundle} response shape: plain maps and lists, sent as the text content only (no structuredContent). */
final class AssembleBundleWire {

    private static final int MIN_HINT_SECTIONS = 3;

    private AssembleBundleWire() { }

    /** The page-grouped wire: pages in first-rank order, plain Java values only. */
    static Map< String, Object > grouped( final String query, final BundleGate.Outcome outcome, final boolean citeFull,
                                          final List< String > clusters, final Integer outOfScopeDropped,
                                          final PageCurrency currency ) {
        return grouped( query, outcome, citeFull, clusters, outOfScopeDropped, currency, Map.of() );
    }

    /** @param approvals the {@code approval} object of each page that has one, by canonical id */
    static Map< String, Object > grouped( final String query, final BundleGate.Outcome outcome, final boolean citeFull,
                                          final List< String > clusters, final Integer outOfScopeDropped,
                                          final PageCurrency currency,
                                          final Map< String, Map< String, Object > > approvals ) {
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "query", query );
        final Map< String, Object > coverage = new LinkedHashMap<>();
        coverage.put( "confidence", outcome.coverage().confidence() );
        coverage.put( "topSimilarity", round3( outcome.coverage().topSimilarity() ) );
        out.put( "coverage", coverage );
        final Map< String, List< BundleSection > > byPage = groupByPage( outcome.sections() );
        final List< Object > pages = new ArrayList<>();
        for ( final Map.Entry< String, List< BundleSection > > e : byPage.entrySet() ) {
            pages.add( page( e.getKey(), e.getValue(), citeFull, currency, approvals ) );
        }
        out.put( "pages", pages );
        if ( !outcome.nearest().isEmpty() ) {
            out.put( "nearest", pointers( outcome.nearest() ) );
        }
        final String hint = hint( byPage, outcome.sections().size() );
        if ( hint != null ) {
            out.put( "hint", hint );
        }
        if ( !clusters.isEmpty() ) {
            final Map< String, Object > scope = new LinkedHashMap<>();
            scope.put( "clusters", new ArrayList<>( clusters ) );
            if ( outOfScopeDropped != null ) {
                scope.put( "outOfScopeDropped", outOfScopeDropped );
            }
            out.put( "scope", scope );
        }
        return out;
    }

    private static Map< String, List< BundleSection > > groupByPage( final List< BundleSection > sections ) {
        final Map< String, List< BundleSection > > byPage = new LinkedHashMap<>();
        for ( final BundleSection s : sections ) {
            byPage.computeIfAbsent( s.slug(), k -> new ArrayList<>() ).add( s );
        }
        return byPage;
    }

    private static Map< String, Object > page( final String slug, final List< BundleSection > sections,
                                               final boolean citeFull, final PageCurrency currency,
                                               final Map< String, Map< String, Object > > approvals ) {
        final Map< String, Object > page = new LinkedHashMap<>();
        page.put( "slug", slug );
        final CitationHandle first = sections.get( 0 ).citation();
        if ( first != null ) {
            page.put( "version", first.version() );
        }
        currency.edited( slug ).ifPresent( day -> page.put( "edited", day.toString() ) );
        currency.verified( slug ).ifPresent( day -> page.put( "verified", day.toString() ) );
        // Before the sections, so a changed page says so before its text (DPA-21).
        final String canonicalId = sections.get( 0 ).canonicalId();
        if ( canonicalId != null && approvals.containsKey( canonicalId ) ) {
            page.put( "approval", approvals.get( canonicalId ) );
        }
        final String title = sharedTitle( sections );
        if ( title != null ) {
            page.put( "title", title );
        }
        final List< Object > out = new ArrayList<>();
        for ( final BundleSection s : sections ) {
            out.add( section( s, title != null, citeFull, currency ) );
        }
        page.put( "sections", out );
        return page;
    }

    /** The shared first heading element, or null unless every section has a non-empty path starting with it. */
    private static String sharedTitle( final List< BundleSection > sections ) {
        String title = null;
        for ( final BundleSection s : sections ) {
            if ( s.headingPath().isEmpty() ) {
                return null;
            }
            final String head = s.headingPath().get( 0 );
            if ( title == null ) {
                title = head;
            } else if ( !title.equals( head ) ) {
                return null;
            }
        }
        return title;
    }

    private static Map< String, Object > section( final BundleSection s, final boolean dropTitle,
                                                  final boolean citeFull, final PageCurrency currency ) {
        final Map< String, Object > m = new LinkedHashMap<>();
        final List< String > path = s.headingPath();
        m.put( "heading", new ArrayList<>( dropTitle ? path.subList( 1, path.size() ) : path ) );
        m.put( "score", round3( s.score() ) );
        final String text = stripCr( s.text() );
        final List< String > notes = ChangeNotes.notIn( text, currency.notes( s.slug(), path ) ).stream().map( Note::text ).toList();
        if ( !notes.isEmpty() ) {
            m.put( "notes", notes );
        }
        m.put( "text", text );
        if ( Boolean.TRUE.equals( s.truncated() ) ) {
            m.put( "truncated", true );
        }
        if ( citeFull ) {
            m.put( "canonicalId", s.canonicalId() );
            m.put( "url", s.url() );
            final CitationHandle c = s.citation();
            if ( c != null ) {
                m.put( "citation", citation( c, text ) );
            }
        }
        return m;
    }

    private static Map< String, Object > citation( final CitationHandle c, final String text ) {
        final Map< String, Object > cit = new LinkedHashMap<>();
        cit.put( "version", c.version() );
        cit.put( "spanSha256", c.spanSha256() );
        final String span = stripCr( c.span() );
        if ( !span.equals( text ) ) {
            cit.put( "span", span );
        }
        return cit;
    }

    private static List< Object > pointers( final Collection< BundleGate.Pointer > nearest ) {
        final List< Object > out = new ArrayList<>();
        for ( final BundleGate.Pointer p : nearest ) {
            final Map< String, Object > m = new LinkedHashMap<>();
            m.put( "slug", p.slug() );
            if ( p.heading() != null ) {
                m.put( "heading", p.heading() );
            }
            out.add( m );
        }
        return out;
    }

    private static String hint( final Map< String, List< BundleSection > > byPage, final int n ) {
        if ( n < MIN_HINT_SECTIONS ) {
            return null;
        }
        String best = null;
        int bestCount = 0;
        for ( final Map.Entry< String, List< BundleSection > > e : byPage.entrySet() ) {
            if ( e.getValue().size() > bestCount ) {
                best = e.getKey();
                bestCount = e.getValue().size();
            }
        }
        return best != null && bestCount * 2 >= n
            ? bestCount + " of " + n + " sections are from " + best + "; read_pages may be cheaper"
            : null;
    }

    private static String stripCr( final String s ) {
        return s == null ? "" : s.replace( "\r", "" );
    }

    private static double round3( final double v ) {
        return Math.round( v * 1000.0 ) / 1000.0;
    }
}
