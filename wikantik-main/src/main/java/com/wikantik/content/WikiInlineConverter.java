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

    private static final Pattern PLUGIN_SYNTAX = Pattern.compile( "\\[\\{([^}]*)\\}\\]" );
    private static final Pattern WIKI_LINK_WITH_TEXT = Pattern.compile( "\\[([^\\]|]+)\\|([^\\]]+)\\]" );
    private static final Pattern WIKI_BARE_LINK = Pattern.compile( "\\[([^\\]\\[|]+?)\\](?!\\()" );
    private static final Pattern BOLD_SYNTAX = Pattern.compile( "__([^_]+?)__" );
    private static final Pattern ITALIC_SYNTAX = Pattern.compile( "''([^']+?)''" );
    private static final Pattern INLINE_CODE = Pattern.compile( "\\{\\{([^}]+?)\\}\\}" );
    private static final Pattern LINE_BREAK = Pattern.compile( "\\\\\\\\" );

    private WikiInlineConverter() {
    }

    /**
     * Applies inline syntax conversions (plugins, links, bold, italic, code, line breaks).
     */
    static String convert( final String line ) {
        String result = line;

        // 0. Escape sequences: [[ → placeholder (restored at end)
        final String ESCAPED_BRACKET = "\u0000ESC_BRACKET\u0000";
        result = result.replace( "[[", ESCAPED_BRACKET );

        // 1. Plugin/ACL/variable syntax: [{...}] → [{...}]()
        //    Must run BEFORE link conversion to avoid false matches
        result = PLUGIN_SYNTAX.matcher( result ).replaceAll( "[{$1}]()" );

        // 2. Wiki links with text: [text|url] → [text](url)
        result = WIKI_LINK_WITH_TEXT.matcher( result ).replaceAll( "[$1]($2)" );

        // 3. Bare wiki links: [PageName] → [PageName]()
        //    Negative lookahead (?!\() prevents matching already-converted links
        result = WIKI_BARE_LINK.matcher( result ).replaceAll( "[$1]()" );

        // 4. Bold: __text__ → **text**
        result = BOLD_SYNTAX.matcher( result ).replaceAll( "**$1**" );

        // 5. Italic: ''text'' → *text*
        result = ITALIC_SYNTAX.matcher( result ).replaceAll( "*$1*" );

        // 6. Inline code: {{text}} → `text`
        //    Pattern already excludes {{{ via the [^}] character class
        result = INLINE_CODE.matcher( result ).replaceAll( "`$1`" );

        // 7. Line breaks: \\ → two trailing spaces
        result = LINE_BREAK.matcher( result ).replaceAll( "  " );

        // 8. Restore escaped brackets: [[ → \\[ (never emit native wikilink syntax)
        result = result.replace( ESCAPED_BRACKET, "\\[" );

        return result;
    }
}
