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
package com.wikantik.api.frontmatter;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Splits page text into a frontmatter YAML block plus body (split out of {@link FrontmatterParser}); no YAML is loaded here. */
final class FrontmatterSplit {

    /** Matches the opening --- followed by a newline (LF or CRLF). */
    private static final Pattern OPENING = Pattern.compile( "\\A---\\r?\\n" );

    /** Matches the closing delimiter on its own line. */
    private static final Pattern CLOSING = Pattern.compile( "\\r?\\n---\\r?\\n" );

    private FrontmatterSplit() {
    }

    /**
     * Outcome of splitting page text into a frontmatter YAML block plus body, without any
     * YAML loading or error policy applied. {@link #parse(String)} and {@link #parseStrict(String)}
     * share this delimiter-scanning algorithm and diverge only in how they react to each outcome.
     */
    sealed interface SplitResult permits NoFrontmatter, EmptyBlock, Unclosed, Block {
        /** Where the body begins in {@code text}, the text this result was split from. */
        default int bodyOffset( final String text ) {
            return 0;
        }
    }

    /** No opening {@code ---} delimiter at all, or an opened-but-unclosed block that couldn't
     *  even be salvaged by the no-trailing-newline tolerance (the geometrically degenerate case
     *  where the salvaged body would start before the YAML block does). Callers treat the whole
     *  original text as the body. */
    record NoFrontmatter() implements SplitResult {
    }

    /** Opening {@code ---} immediately followed by closing {@code ---} — a zero-content block. */
    record EmptyBlock( String body ) implements SplitResult {
        @Override
        public int bodyOffset( final String text ) {
            return text.length() - body.length();
        }
    }

    /** Opened with {@code ---} but never closed, and the text does not end with a bare
     *  (no-trailing-newline) {@code ---} that could be salvaged as the closing delimiter. */
    record Unclosed() implements SplitResult {
    }

    /** A YAML block (possibly blank) with its trailing body, either delimited normally or
     *  salvaged from a trailing {@code ---} with no newline after it. */
    record Block( String yamlBlock, String body ) implements SplitResult {
        @Override
        public int bodyOffset( final String text ) {
            return text.length() - body.length();
        }
    }

    /**
     * Length of a closing {@code ---} delimiter sitting immediately at {@code from}
     * (the empty-frontmatter case), or 0 if there is none.
     *
     * <p>Checked with {@link String#startsWith(String, int)} rather than a regex over
     * {@code text.substring(from)}: that substring copied the ENTIRE remaining page body
     * on every call, for every page, just to test four characters — and then discarded
     * it. It measured as a top allocator under load (2026-08-25 campaign).</p>
     */
    private static int immediateClosingLength( final String text, final int from ) {
        if ( text.startsWith( "---\n", from ) ) {
            return 4;
        }
        if ( text.startsWith( "---\r\n", from ) ) {
            return 5;
        }
        return 0;
    }

    /**
     * Scans {@code text} for a {@code ---}-delimited frontmatter block and splits it into a YAML
     * block plus body, applying no error policy. Callers ({@link #parse(String)} and
     * {@link #parseStrict(String)}) turn the outcome into a {@link ParsedPage} or an exception
     * according to their own tolerance for malformed input. {@code text} must be non-null and
     * non-empty — callers handle that case before calling this method.
     */
    static SplitResult split( final String text ) {
        final Matcher openMatcher = OPENING.matcher( text );
        if ( !openMatcher.find() ) {
            return new NoFrontmatter();
        }

        final int yamlStart = openMatcher.end(); // position right after "---\n" or "---\r\n"

        // Check for empty frontmatter: closing --- immediately follows opening ---
        final int immediateLen = immediateClosingLength( text, yamlStart );
        if ( immediateLen > 0 ) {
            return new EmptyBlock( text.substring( yamlStart + immediateLen ) );
        }

        final Matcher closeMatcher = CLOSING.matcher( text );
        if ( !closeMatcher.find( yamlStart ) ) {
            // No closing delimiter found — check if text ends with \n--- (no trailing newline)
            if ( text.endsWith( "\n---" ) || text.endsWith( "\r\n---" ) ) {
                final int lastDelim = text.lastIndexOf( "---" );
                // Walk back past optional \r
                int bodyEnd = lastDelim;
                if ( bodyEnd > 0 && text.charAt( bodyEnd - 1 ) == '\n' ) {
                    bodyEnd--;
                }
                if ( bodyEnd > 0 && text.charAt( bodyEnd - 1 ) == '\r' ) {
                    bodyEnd--;
                }
                if ( bodyEnd >= yamlStart ) {
                    return new Block( text.substring( yamlStart, bodyEnd ), "" );
                }
                return new NoFrontmatter();
            }
            return new Unclosed();
        }

        final String yamlBlock = text.substring( yamlStart, closeMatcher.start() );
        final String body = text.substring( closeMatcher.end() );
        return new Block( yamlBlock, body );
    }
}
