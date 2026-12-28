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
package com.wikantik.knowledge.chunking;

import com.vladsch.flexmark.ast.BlockQuote;
import com.vladsch.flexmark.ast.Heading;
import com.vladsch.flexmark.ast.Paragraph;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.ast.Document;
import com.vladsch.flexmark.util.ast.Node;
import com.wikantik.parser.markdown.FlexmarkParsers;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the notes that say a section has been replaced since it was written. An author puts one directly under the
 * section's heading, as a block quote:
 *
 * <pre>
 * ## SA-86: Production embeds on inference
 *
 * &gt; **Changed by SA-87** (2026-12-26): the stand-by embedder moved.
 * </pre>
 *
 * <p>{@code Changed by} means part of the section no longer holds, {@code Superseded by} that none of it does. A note
 * covers its section and every section below it. Only a block quote that comes first under a heading counts, so a page
 * may quote or explain the form anywhere else. Paths are rebuilt the way {@link ContentChunker} records them; when a
 * path occurs twice, its notes are joined, because a served section cannot say which of the two it came from, and they
 * count as superseding only when every section with that path is superseded.
 */
public final class ChangeNotes {

    private static final Parser PARSER = FlexmarkParsers.builder().build();

    /** The bold lead of a note, at the start of a line; the reference must not be blank. */
    private static final Pattern LEAD = Pattern.compile( "(?m)^\\*\\*(Changed|Superseded) by\\s+([^*\\s][^*]*)\\*\\*" );

    private static final Pattern QUOTE_MARKER = Pattern.compile( "(?m)^[ \\t]{0,3}>[ \\t]?" );
    private static final Pattern WHITESPACE = Pattern.compile( "\\s+" );

    /**
     * One note.
     *
     * @param superseded true when nothing in the section holds any more, so its text may be left out
     * @param text       the note on one line, without the quote marker and the bold, e.g. {@code Changed by SA-87: ...}
     */
    public record Note( boolean superseded, String text ) {}

    /** A heading-stack slot with the notes under that heading; {@link #PAD} fills a skipped level. */
    private record Entry( String title, List< Note > notes ) {}

    private static final Entry PAD = new Entry( "", List.of() );

    private ChangeNotes() {}

    /**
     * The notes that apply to each section of a page body, those of the enclosing sections first. Sections without a
     * note are absent; the map is empty for a null body or one without notes.
     */
    public static Map< List< String >, List< Note > > byHeadingPath( final String markdownBody ) {
        final String body = ContentChunker.chunkableBody( markdownBody );
        if ( !mayHaveNotes( body ) ) {
            return Map.of();
        }
        final Document doc = FlexmarkParsers.parseBounded( PARSER, body, "change notes" );
        final Deque< Entry > stack = new ArrayDeque<>();
        final Map< List< String >, List< List< Note > > > occurrences = new HashMap<>();
        for ( final Node child : doc.getChildren() ) {
            if ( child instanceof Heading heading ) {
                HeadingPaths.push( stack, heading.getLevel(), new Entry( HeadingPaths.title( heading ), under( heading ) ), PAD );
                final List< Note > applying = stack.stream().flatMap( e -> e.notes().stream() ).toList();
                occurrences.computeIfAbsent( HeadingPaths.path( stack.stream().map( Entry::title ).toList() ),
                        k -> new ArrayList<>() ).add( applying );
            }
        }
        final Map< List< String >, List< Note > > out = new HashMap<>();
        occurrences.forEach( ( path, noted ) -> {
            final List< Note > joined = joined( noted );
            if ( !joined.isEmpty() ) {
                out.put( path, joined );
            }
        } );
        return out;
    }

    /** False when {@code text} certainly holds no note: most pages, for far less than a parse costs. */
    public static boolean mayHaveNotes( final String text ) {
        return text.contains( "Changed by" ) || text.contains( "Superseded by" );
    }

    /** Those of {@code notes} a reader of {@code servedText} does not already see in it. */
    public static List< Note > notIn( final String servedText, final List< Note > notes ) {
        if ( notes.isEmpty() ) {
            return notes;
        }
        final String seen = plain( QUOTE_MARKER.matcher( servedText ).replaceAll( "" ) );
        return notes.stream().filter( n -> !seen.contains( plain( n.text() ) ) ).toList();
    }

    private static String plain( final String markdown ) {
        return WHITESPACE.matcher( markdown.replace( "**", "" ) ).replaceAll( " " ).strip();
    }

    /** The notes in the block quotes that directly follow {@code heading}. */
    private static List< Note > under( final Heading heading ) {
        final List< Note > notes = new ArrayList<>();
        for ( Node next = heading.getNext(); next instanceof BlockQuote; next = next.getNext() ) {
            for ( final Node block : next.getChildren() ) {
                // Only prose: a fenced example inside the quote is not a note.
                if ( block instanceof Paragraph ) {
                    notes.addAll( in( QUOTE_MARKER.matcher( block.getChars().toString().replace( "\r", "" ) ).replaceAll( "" ) ) );
                }
            }
        }
        return notes;
    }

    /** Each lead starts a note that runs to the next lead or the end of the paragraph. */
    private static List< Note > in( final String paragraph ) {
        final List< Note > notes = new ArrayList<>();
        final Matcher lead = LEAD.matcher( paragraph );
        int start = lead.find() ? lead.start() : -1;
        while ( start >= 0 ) {
            final boolean superseded = "Superseded".equals( lead.group( 1 ) );
            final String bold = lead.group( 1 ) + " by " + lead.group( 2 ).strip();
            final int rest = lead.end();
            final int end = lead.find() ? lead.start() : -1;
            final String text = bold + paragraph.substring( rest, end < 0 ? paragraph.length() : end );
            notes.add( new Note( superseded, WHITESPACE.matcher( text ).replaceAll( " " ).strip() ) );
            start = end;
        }
        return notes;
    }

    /** The notes of all sections with one path; not superseding while one of those sections still holds. */
    private static List< Note > joined( final List< List< Note > > noted ) {
        final boolean allSuperseded = noted.stream().allMatch( notes -> notes.stream().anyMatch( Note::superseded ) );
        return noted.stream().flatMap( List::stream )
                .map( n -> new Note( n.superseded() && allSuperseded, n.text() ) ).distinct().toList();
    }
}
