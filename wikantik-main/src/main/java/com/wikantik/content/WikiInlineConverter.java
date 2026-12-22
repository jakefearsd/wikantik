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
package com.wikantik.content;

import java.util.regex.Pattern;

/**
 * Inline legacy-wiki to Markdown rewriting (plugins, links, bold, italic, code, line breaks). Split out of
 * {@link WikiToMarkdownConverter}. The substitution ORDER is load-bearing: plugin syntax must be converted
 * before link syntax, and escaped {@code [[} is parked in a placeholder until the end.
 */
final class WikiInlineConverter {

    private static final Pattern WIKI_BARE_LINK = Pattern.compile( "\\[([^\\]\\[|]+?)\\](?!\\()" );
    private static final Pattern BOLD_SYNTAX = Pattern.compile( "__([^_]+?)__" );
    private static final Pattern ITALIC_SYNTAX = Pattern.compile( "''([^']+?)''" );
    private static final Pattern LINE_BREAK = Pattern.compile( "\\\\\\\\" );

    /** Parks an escaped {@code [[} while the link rules run, so it cannot be read as a link; restored as a backslash and {@code [}. */
    private static final String ESCAPED_BRACKET = "\u0000ESC_BRACKET\u0000";

    private WikiInlineConverter() {
    }

    /**
     * Applies inline syntax conversions (plugins, links, bold, italic, code, line breaks).
     */
    static String convert( final String line ) {
        String result = line;

        // 0. Escape sequences: [[ → placeholder (restored at end)
        result = result.replace( "[[", ESCAPED_BRACKET );

        // 1. Plugin/ACL/variable syntax: [{...}] → [{...}]()
        //    Must run BEFORE link conversion to avoid false matches
        result = convertPlugins( result );

        // 2. Wiki links with text: [text|url] → [text](url)
        result = convertLinksWithText( result );

        // 3. Bare wiki links: [PageName] → [PageName]()
        //    Negative lookahead (?!\() prevents matching already-converted links
        result = WIKI_BARE_LINK.matcher( result ).replaceAll( "[$1]()" );

        // 4. Bold: __text__ → **text**
        result = BOLD_SYNTAX.matcher( result ).replaceAll( "**$1**" );

        // 5. Italic: ''text'' → *text*
        result = ITALIC_SYNTAX.matcher( result ).replaceAll( "*$1*" );

        // 6. Inline code: {{text}} → `text`
        //    Pattern already excludes {{{ via the [^}] character class
        result = convertInlineCode( result );

        // 7. Line breaks: \\ → two trailing spaces
        result = LINE_BREAK.matcher( result ).replaceAll( "  " );

        // 8. Restore escaped brackets: [[ → \\[ (never emit native wikilink syntax)
        result = result.replace( ESCAPED_BRACKET, "\\[" );

        return result;
    }

    /**
     * Next index at or after a moving start of any of two characters, cached so that a run of failed
     * openers shares one scan instead of each rescanning to the same closer (the regexes this replaces
     * were quadratic on unclosed openers).
     */
    private static final class NextOf {
        private final String s;
        private final char a;
        private final char b;
        private int cached = -2;   // -2 = nothing cached; -1 = none at or after cachedFrom
        private int cachedFrom;

        NextOf( final String s, final char a, final char b ) {
            this.s = s;
            this.a = a;
            this.b = b;
        }

        int at( final int from ) {
            if( cached == -1 && from >= cachedFrom ) {
                return -1;
            }
            if( cached >= from && from >= cachedFrom ) {
                return cached;
            }
            int i = from;
            while( i < s.length() && s.charAt( i ) != a && s.charAt( i ) != b ) {
                i++;
            }
            cachedFrom = from;
            cached = i < s.length() ? i : -1;
            return cached;
        }
    }

    /** {@code [{...}]} to {@code [{...}]()}; the body is everything up to the first {@code }}, which must be followed by {@code ]}. */
    private static String convertPlugins( final String s ) {
        final StringBuilder out = new StringBuilder( s.length() + 16 );
        final NextOf brace = new NextOf( s, '}', '}' );
        int copied = 0;
        int i = 0;
        while( ( i = s.indexOf( "[{", i ) ) >= 0 ) {
            final int j = brace.at( i + 2 );
            if( j < 0 ) {
                break;
            }
            if( j + 1 < s.length() && s.charAt( j + 1 ) == ']' ) {
                out.append( s, copied, i ).append( s, i, j + 2 ).append( "()" );
                copied = i = j + 2;
            } else {
                i++;
            }
        }
        return out.append( s, copied, s.length() ).toString();
    }

    /** {@code [text|url]} to {@code [text](url)}: text has no {@code ]} or {@code |}, url has no {@code ]}; both non-empty. */
    private static String convertLinksWithText( final String s ) {
        final StringBuilder out = new StringBuilder( s.length() + 16 );
        final NextOf stop = new NextOf( s, ']', '|' );
        final NextOf close = new NextOf( s, ']', ']' );
        int copied = 0;
        int i = 0;
        while( ( i = s.indexOf( '[', i ) ) >= 0 ) {
            final int bar = stop.at( i + 1 );
            if( bar < 0 ) {
                break;
            }
            if( bar > i + 1 && s.charAt( bar ) == '|' ) {
                final int end = close.at( bar + 1 );
                if( end < 0 ) {
                    // no ']' anywhere later: no opener can match any more
                    break;
                }
                if( end > bar + 1 ) {
                    out.append( s, copied, i ).append( '[' ).append( s, i + 1, bar ).append( "](" )
                       .append( s, bar + 1, end ).append( ')' );
                    copied = i = end + 1;
                    continue;
                }
            }
            i++;
        }
        return out.append( s, copied, s.length() ).toString();
    }

    /** {@code {{text}}} to {@code `text`}: text is non-empty and holds no {@code }}. */
    private static String convertInlineCode( final String s ) {
        final StringBuilder out = new StringBuilder( s.length() + 16 );
        final NextOf brace = new NextOf( s, '}', '}' );
        int copied = 0;
        int i = 0;
        while( ( i = s.indexOf( "{{", i ) ) >= 0 ) {
            final int j = brace.at( i + 2 );
            if( j < 0 ) {
                break;
            }
            if( j > i + 2 && j + 1 < s.length() && s.charAt( j + 1 ) == '}' ) {
                out.append( s, copied, i ).append( '`' ).append( s, i + 2, j ).append( '`' );
                copied = i = j + 2;
            } else {
                i++;
            }
        }
        return out.append( s, copied, s.length() ).toString();
    }
}
