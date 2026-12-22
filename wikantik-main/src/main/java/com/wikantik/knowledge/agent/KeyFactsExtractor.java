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
package com.wikantik.knowledge.agent;

import com.wikantik.api.agent.KeyFact;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pulls {@link KeyFact} entries from a page in two passes:
 *
 * <ol>
 *   <li>If frontmatter has a {@code key_facts:} list, every non-null entry is
 *       passed through verbatim ({@code toString()}) with
 *       {@code sourceHint = "frontmatter"}.
 *   <li>Otherwise, the first {@link #MAX_PARAGRAPHS} paragraphs are split into
 *       sentences and the first {@link #MAX_FACTS} sentences containing
 *       <em>both</em> a verb-shaped token and a capitalised word or a numeric
 *       value are surfaced with {@code sourceHint = "body"}.
 * </ol>
 *
 * <p>The heuristic is deliberately cheap. It is not a competitor to a real
 * summariser — its job is to surface "definite-sounding" sentences when the
 * author hasn't authored {@code key_facts} themselves.</p>
 */
public final class KeyFactsExtractor {


    public static final int MAX_FACTS = 6;
    public static final int MAX_PARAGRAPHS = 3;
    private static final int MAX_FACT_CHARS = 240;
    /** Shortest sentence that can count as a fact. */
    private static final int MIN_FACT_CHARS = 20;

    private static final Pattern SENTENCE_SPLIT = Pattern.compile( "(?<=[.!?])\\s+" );
    private static final Pattern PARAGRAPH_SPLIT = Pattern.compile( "\\r?\\n\\s*\\r?\\n" );
    // Verb-shaped: small set of common copula/auxiliaries, or any -s/-ed/-ing token.
    private static final Pattern HAS_VERB = Pattern.compile(
            "\\b(?:is|are|was|were|has|have|had|does|do|did|can|will|" +
            "[A-Za-z]+(?:s|ed|ing))\\b" );
    private static final Pattern HAS_NUMBER = Pattern.compile( "\\b\\d+(?:[.,]\\d+)?\\b" );
    private static final Pattern HAS_CAPITAL_WORD = Pattern.compile( "\\b[A-Z][A-Za-z0-9]+\\b" );

    /**
     * Frontmatter-authored facts win outright; the body heuristic runs only when the frontmatter
     * yields nothing (absent key, non-list value, or a list of blank/null entries).
     */
    public List< KeyFact > extract( final Map< String, Object > frontmatter, final String body ) {
        final List< KeyFact > authored = fromFrontmatter( frontmatter );
        if ( !authored.isEmpty() ) {
            return authored;
        }
        return fromBody( body );
    }

    /** Verbatim {@code key_facts} entries (trimmed, blanks skipped), capped at {@link #MAX_FACTS}; empty if none. */
    private static List< KeyFact > fromFrontmatter( final Map< String, Object > frontmatter ) {
        if ( frontmatter == null || !( frontmatter.get( "key_facts" ) instanceof List< ? > list ) ) {
            return List.of();
        }
        final List< KeyFact > out = new ArrayList<>();
        for ( final Object o : list ) {
            if ( o == null ) continue;
            final String s = o.toString().trim();
            if ( s.isEmpty() ) continue;
            out.add( new KeyFact( truncate( s ), "frontmatter" ) );
            if ( out.size() >= MAX_FACTS ) break;
        }
        return List.copyOf( out );
    }

    /** Heuristic pass over the first {@link #MAX_PARAGRAPHS} paragraphs; stops at {@link #MAX_FACTS} facts. */
    private static List< KeyFact > fromBody( final String body ) {
        if ( body == null || body.isEmpty() ) {
            return List.of();
        }
        final String[] paragraphs = PARAGRAPH_SPLIT.split( body, -1 );
        final List< KeyFact > out = new ArrayList<>();
        final int paragraphLimit = Math.min( paragraphs.length, MAX_PARAGRAPHS );
        for ( int i = 0; i < paragraphLimit && out.size() < MAX_FACTS; i++ ) {
            final String para = paragraphs[ i ].strip();
            if ( para.isEmpty() ) continue;
            for ( final String sentence : SENTENCE_SPLIT.split( para ) ) {
                final String s = sentence.trim();
                if ( !isFactSentence( s ) ) continue;
                out.add( new KeyFact( truncate( s ), "body" ) );
                if ( out.size() >= MAX_FACTS ) break;
            }
        }
        return List.copyOf( out );
    }

    /** A "definite-sounding" sentence: long enough, verb-shaped, and carrying a number or capitalised word. */
    private static boolean isFactSentence( final String s ) {
        return s.length() >= MIN_FACT_CHARS
                && HAS_VERB.matcher( s ).find()
                && ( HAS_NUMBER.matcher( s ).find() || HAS_CAPITAL_WORD.matcher( s ).find() );
    }

    private static String truncate( final String s ) {
        if ( s.length() <= MAX_FACT_CHARS ) return s;
        return s.substring( 0, MAX_FACT_CHARS - 1 ).trim() + "…";
    }
}
