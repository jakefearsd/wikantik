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
package com.wikantik.extractcli;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Hand-written descriptions on their way into a generated wiki page. They mention wiki syntax and HTML tags as words,
 * and the page must show them as words.
 */
public final class ProseText {

    /** Code spans, which are literal already, and what the renderer would act on. */
    private static final Pattern CODE_SPAN_OR_MARKUP = Pattern.compile(
            "(?<code>(?<!`)(?<ticks>`++).+?(?<!`)\\k<ticks>(?!`))"
                    + "|(?<comment>%%)"
                    + "|(?<escaped>\\\\\\p{Punct})"
                    + "|(?<plugin>\\[\\{)"
                    + "|\\[(?=\\[|[^\\[\\]]*+]\\()"
                    + "|<(?=[A-Za-z/!?])"
                    + "|\\{(?![{\"])"
                    + "|\\*"
                    + "|(?<![A-Za-z0-9])_|_(?![A-Za-z0-9])" );

    private ProseText() {}

    /**
     * Escapes, outside code spans, what would not be shown as written: <code>[{name}]</code> runs as a plugin,
     * {@code [[Name]]} and {@code [text](target)} become links, <code>{name}</code> is read as attributes,
     * {@code *} and {@code __} as emphasis, a comment between two {@code %%} is hidden, and {@code <name>} is taken for
     * an HTML tag. That last one can cost the rest of the page: everything after a {@code <title>} or {@code <script>}
     * is dropped as its content.
     */
    public static String escape( final String prose ) {
        final Matcher m = CODE_SPAN_OR_MARKUP.matcher( prose );
        final StringBuilder out = new StringBuilder( prose.length() + 16 );
        while ( m.find() ) {
            m.appendReplacement( out, Matcher.quoteReplacement( literal( m ) ) );
        }
        return m.appendTail( out ).toString();
    }

    private static String literal( final Matcher m ) {
        if ( m.group( "code" ) != null || m.group( "escaped" ) != null ) {
            return m.group();
        }
        if ( m.group( "comment" ) != null ) {
            return "%\\%"; // before the pair, the backslash would leave it a comment marker
        }
        // The wiki adds "()" to a plugin call before it reads the backslashes, so the brace needs one of its own.
        return m.group( "plugin" ) != null ? "\\[\\{" : "\\" + m.group();
    }
}
