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
package com.wikantik.attestation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The hash rule for page bodies and requirement sections, version {@code v1}
 * (wiki page {@code SimpleAgilityDesignApprovalApi}, DPA-03 and DPA-04). Callers keep these hashes as pins, so
 * <strong>{@code v1} must never change what it gives for any text: a changed rule needs a new prefix.</strong>
 *
 * <p>The hash of a source text:</p>
 * <ol>
 *   <li>Take the source as stored. For a body: everything after the closing line of the frontmatter block, or the whole
 *       text when there is none. For a section: from the first character of its heading line to the last character
 *       before the next heading of the same or a higher level.</li>
 *   <li>Replace every CRLF and every lone CR with LF.</li>
 *   <li>Remove whitespace at the end of the text ({@link String#stripTrailing()}; a no-break space is not whitespace).</li>
 *   <li>SHA-256 over the UTF-8 bytes, written as {@code v1:} and 64 lowercase hex characters.</li>
 * </ol>
 *
 * <p>The frontmatter block is the one the wiki's own {@code FrontmatterParser} recognises: it opens with a line
 * {@code ---} at the very first character (so a byte-order mark means there is none) and closes at the next such line;
 * lines end in LF or CRLF. The byte-order mark is part of the hashed text.</p>
 *
 * <p>A requirement heading is a heading whose text, as written, starts with {@code [A-Z][A-Z0-9]*-[0-9]+} not followed
 * by a letter or digit. Headings are ATX ({@code #} to {@code ######}) or setext (a paragraph underlined with
 * {@code =} or {@code -}), indented at most three spaces. Lines in a fenced code block, an indented code block or an
 * HTML comment block are not headings, and neither are headings written inside a blockquote or on a list marker's line.</p>
 */
public final class BodyHashes {

    private static final String PREFIX = "v1:";

    private static final Pattern IDENTIFIER = Pattern.compile( "[A-Z][A-Z0-9]*-[0-9]+(?![\\p{L}\\p{N}])" );

    private BodyHashes() {
    }

    /**
     * The hash of a page's body.
     *
     * @param pageText the whole stored text of the page, frontmatter included
     * @return {@code v1:} followed by 64 lowercase hex characters
     */
    public static String bodyHash( final String pageText ) {
        return hash( body( pageText ) );
    }

    /**
     * The requirement sections of a page, each with the hash of its own text, sub-sections included.
     *
     * @param pageText the whole stored text of the page, frontmatter included
     * @return every requirement section in page order, repeated identifiers included
     */
    public static RequirementSections requirementSections( final String pageText ) {
        final String body = normalizeLineEndings( body( pageText ) );
        final List< Heading > headings = new HeadingScan( body ).headings();
        final List< RequirementSection > sections = new ArrayList<>();
        for ( int i = 0; i < headings.size(); i++ ) {
            final Heading heading = headings.get( i );
            final Matcher id = IDENTIFIER.matcher( heading.text() );
            if ( id.lookingAt() ) {
                final String source = body.substring( heading.start(), sectionEnd( headings, i, body.length() ) );
                sections.add( new RequirementSection( id.group(), heading.text(), heading.level(), hash( source ) ) );
            }
        }
        return new RequirementSections( sections );
    }

    /**
     * The hash of the body with every requirement section taken out, by the same rule: whether two texts differ outside
     * their requirements. It is compared within one answer only and is not a pin.
     *
     * @param pageText the whole stored text of the page, frontmatter included
     */
    public static String outsideRequirementsHash( final String pageText ) {
        final String body = normalizeLineEndings( body( pageText ) );
        final List< Heading > headings = new HeadingScan( body ).headings();
        final StringBuilder outside = new StringBuilder();
        int from = 0;
        for ( int i = 0; i < headings.size(); i++ ) {
            final Heading heading = headings.get( i );
            // A heading before "from" is inside a section that is already left out.
            if ( heading.start() >= from && IDENTIFIER.matcher( heading.text() ).lookingAt() ) {
                outside.append( body, from, heading.start() );
                from = sectionEnd( headings, i, body.length() );
            }
        }
        return hash( outside.append( body.substring( from ) ).toString() );
    }

    private static int sectionEnd( final List< Heading > headings, final int index, final int bodyEnd ) {
        final int level = headings.get( index ).level();
        return headings.stream().skip( index + 1L ).filter( h -> h.level() <= level )
                .mapToInt( Heading::start ).findFirst().orElse( bodyEnd );
    }

    private static String hash( final String source ) {
        final String text = normalizeLineEndings( source ).stripTrailing();
        try {
            final MessageDigest sha = MessageDigest.getInstance( "SHA-256" );
            return PREFIX + HexFormat.of().formatHex( sha.digest( text.getBytes( StandardCharsets.UTF_8 ) ) );
        } catch ( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "SHA-256 is required of every Java platform", e );
        }
    }

    private static String normalizeLineEndings( final String text ) {
        return text.replace( "\r\n", "\n" ).replace( '\r', '\n' );
    }

    // ---- frontmatter: the same delimiting as the wiki's FrontmatterSplit, repeated here so that v1 stays fixed ----

    private static final Pattern OPENING = Pattern.compile( "\\A---\\r?\\n" );
    private static final Pattern EMPTY_CLOSING = Pattern.compile( "---\\r?\\n" );
    private static final Pattern CLOSING = Pattern.compile( "\\r?\\n---\\r?\\n" );

    private static String body( final String pageText ) {
        final Matcher opening = OPENING.matcher( pageText );
        if ( !opening.find() ) {
            return pageText;
        }
        final int yamlStart = opening.end();
        final Matcher empty = EMPTY_CLOSING.matcher( pageText ).region( yamlStart, pageText.length() );
        if ( empty.lookingAt() ) {
            return pageText.substring( empty.end() );
        }
        final Matcher closing = CLOSING.matcher( pageText );
        if ( closing.find( yamlStart ) ) {
            return pageText.substring( closing.end() );
        }
        return closedByLastLine( pageText, yamlStart ) ? "" : pageText;
    }

    /** A closing {@code ---} that ends the text without a newline. */
    private static boolean closedByLastLine( final String pageText, final int yamlStart ) {
        if ( !pageText.endsWith( "\n---" ) ) {
            return false;
        }
        int end = pageText.length() - "\n---".length();
        if ( end > 0 && pageText.charAt( end - 1 ) == '\r' ) {
            end--;
        }
        return end >= yamlStart;
    }

    // ---- headings ----

    /** A heading: the offset of its first line in the body, its level and its text as written. */
    private record Heading( int start, int level, String text ) {
    }

    /** An open fenced code block: its character, the length of its run and the column the run may be indented from. */
    private record Fence( char mark, int length, int column ) {

        private static final Pattern OPENER = Pattern.compile(
                "^( {0,3}(?:(?:[-+*]|[0-9]{1,9}[.)])[ \\t]+)?)(`{3,}+|~{3,}+)(.*)$" );

        /** The fence {@code line} opens, or null. A backtick fence's info string may not contain a backtick. */
        static Fence openedBy( final String line ) {
            final Matcher m = OPENER.matcher( line );
            if ( !m.matches() || m.group( 2 ).charAt( 0 ) == '`' && m.group( 3 ).indexOf( '`' ) >= 0 ) {
                return null;
            }
            return new Fence( m.group( 2 ).charAt( 0 ), m.group( 2 ).length(), m.group( 1 ).length() );
        }

        boolean closedBy( final String line ) {
            final String run = line.strip();
            return run.length() >= length && line.indexOf( mark ) <= column + 3
                    && run.chars().allMatch( c -> c == mark );
        }
    }

    /** One pass over an LF-only body, collecting its headings. */
    private static final class HeadingScan {

        private static final Pattern ATX = Pattern.compile( "^ {0,3}(#{1,6})(?:[ \\t](.*))?$" );
        private static final Pattern UNDERLINE = Pattern.compile( "^ {0,3}(=++|-++)[ \\t]*+$" );
        private static final Pattern BREAK = Pattern.compile( "^ {0,3}([-_*])(?:[ \\t]*+\\1){2,}+[ \\t]*+$" );
        private static final Pattern COMMENT = Pattern.compile( "^ {0,3}<!--" );
        /** A line that is, or starts, a block other than a paragraph: list item, blockquote, table row, HTML. */
        private static final Pattern NOT_PARAGRAPH = Pattern.compile(
                "^ {0,3}(?:[-+*](?:[ \\t]|$)|[0-9]{1,9}[.)](?:[ \\t]|$)|[>|<])" );

        private static final int NONE = -1;
        private static final int OTHER = -2;

        private final String body;
        private final List< Heading > found = new ArrayList<>();
        /** The offset where the running paragraph began, or {@link #NONE} or {@link #OTHER}. */
        private int paragraph = NONE;
        private Fence fence;
        private boolean comment;

        HeadingScan( final String body ) {
            this.body = body;
        }

        List< Heading > headings() {
            int start = 0;
            for ( final String line : body.split( "\n", -1 ) ) {
                read( line, start );
                start += line.length() + 1;
            }
            return found;
        }

        private void read( final String line, final int start ) {
            if ( fence != null ) {
                fence = fence.closedBy( line ) ? null : fence;
            } else if ( comment ) {
                comment = !line.contains( "-->" );
            } else if ( !opensBlock( line, start ) ) {
                text( line, start );
            }
        }

        /** Handles an ATX heading, a fence opener or a comment opener; false for any other line. */
        private boolean opensBlock( final String line, final int start ) {
            final Matcher atx = ATX.matcher( line );
            if ( atx.matches() ) {
                found.add( new Heading( start, atx.group( 1 ).length(), atxText( atx.group( 2 ) ) ) );
            } else if ( COMMENT.matcher( line ).find() ) {
                comment = !line.contains( "-->" );
            } else {
                fence = Fence.openedBy( line );
                if ( fence == null ) {
                    return false;
                }
            }
            paragraph = NONE;
            return true;
        }

        /** A line of ordinary text, which may underline the paragraph before it into a setext heading. */
        private void text( final String line, final int start ) {
            final Matcher underline = UNDERLINE.matcher( line );
            if ( paragraph >= 0 && underline.matches() ) {
                final int level = underline.group( 1 ).charAt( 0 ) == '=' ? 1 : 2;
                found.add( new Heading( paragraph, level, setextText( body.substring( paragraph, start ) ) ) );
                paragraph = NONE;
            } else if ( line.isBlank() || BREAK.matcher( line ).matches() ) {
                paragraph = NONE;
            } else if ( NOT_PARAGRAPH.matcher( line ).find() ) {
                paragraph = OTHER;
            } else if ( paragraph == NONE ) {
                paragraph = Character.isWhitespace( line.charAt( 0 ) ) ? OTHER : start;
            }
        }

        /** The heading's text without surrounding space and without a closing run of {@code #}. */
        private static String atxText( final String rest ) {
            final String text = rest == null ? "" : rest.strip();
            int end = text.length();
            while ( end > 0 && text.charAt( end - 1 ) == '#' ) {
                end--;
            }
            final boolean closing = end == 0 || Character.isWhitespace( text.charAt( end - 1 ) );
            return closing ? text.substring( 0, end ).strip() : text;
        }

        private static String setextText( final String lines ) {
            return String.join( " ", lines.strip().lines().map( String::strip ).toList() );
        }
    }
}
