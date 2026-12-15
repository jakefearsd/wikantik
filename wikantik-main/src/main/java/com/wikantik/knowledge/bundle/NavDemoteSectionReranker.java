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
package com.wikantik.knowledge.bundle;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Moves navigational sections (reference lists, "See also", link lists) behind the substantive ones, keeping
 *  the order inside each group. Reorder-only; leaves the input untouched when the query itself asks for
 *  references or no section is navigational. */
final class NavDemoteSectionReranker implements SectionReranker {

    private static final Pattern NUMBERING = Pattern.compile( "^\\d+(\\.\\d+)*\\.?\\s+" );
    private static final Pattern MARKUP = Pattern.compile( "[*_`]" );
    private static final Pattern NAV_LEAF = Pattern.compile(
        "references|see also|further reading|related\\b.*|where to go next|member pages|start here",
        Pattern.CASE_INSENSITIVE );
    private static final Pattern MD_LINK = Pattern.compile( "\\[[^\\]\\n]*\\]\\([^)\\n]*\\)" );
    private static final Pattern WIKI_LINK = Pattern.compile( "\\[\\[[^\\]\\n]*\\]\\]" );
    private static final Pattern ASKS_FOR_REFERENCES = Pattern.compile(
        "\\b(references?|links?|sources?|see also|further reading|citations?|bibliography)\\b",
        Pattern.CASE_INSENSITIVE );

    @Override
    public List< CandidateSection > rerank( final String query, final List< CandidateSection > sections ) {
        if ( sections == null ) {
            return List.of();
        }
        if ( asksForReferences( query ) ) {
            return sections;
        }
        final List< CandidateSection > kept = new ArrayList<>( sections.size() );
        final List< CandidateSection > demoted = new ArrayList<>();
        for ( final CandidateSection s : sections ) {
            ( isNavigational( s ) ? demoted : kept ).add( s );
        }
        if ( demoted.isEmpty() ) {
            return sections;
        }
        kept.addAll( demoted );
        return kept;
    }

    static boolean asksForReferences( final String query ) {
        return query != null && ASKS_FOR_REFERENCES.matcher( query ).find();
    }

    static boolean isNavigational( final CandidateSection s ) {
        return NAV_LEAF.matcher( leaf( s ) ).matches() || linkShare( s.text() ) > 0.5;
    }

    /** Share of the stripped text made of markdown or wiki link syntax, 0 for blank text. */
    static double linkShare( final String text ) {
        if ( text == null ) {
            return 0.0;
        }
        final String stripped = text.strip();
        if ( stripped.isEmpty() ) {
            return 0.0;
        }
        return ( linkChars( MD_LINK, stripped ) + linkChars( WIKI_LINK, stripped ) ) / (double) stripped.length();
    }

    private static int linkChars( final Pattern p, final String text ) {
        final Matcher m = p.matcher( text );
        int total = 0;
        while ( m.find() ) {
            total += m.end() - m.start();
        }
        return total;
    }

    private static String leaf( final CandidateSection s ) {
        if ( s.headingPath().isEmpty() ) {
            return "";
        }
        String leaf = s.headingPath().get( s.headingPath().size() - 1 ).strip();
        leaf = NUMBERING.matcher( leaf ).replaceFirst( "" );
        leaf = MARKUP.matcher( leaf ).replaceAll( "" ).strip();
        return leaf.endsWith( ":" ) ? leaf.substring( 0, leaf.length() - 1 ).strip() : leaf;
    }
}
