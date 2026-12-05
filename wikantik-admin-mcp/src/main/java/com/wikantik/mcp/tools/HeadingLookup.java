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

import java.util.ArrayList;
import java.util.List;

/** Resolves heading text a caller typed (read_page section, update_page insertAfterHeading) to headings. */
final class HeadingLookup {

    private HeadingLookup() {
    }

    /**
     * The headings that {@code wanted} names: those whose text equals it exactly when any do, else those whose
     * text starts with it (case-insensitive) and continues, if at all, with a character that is not a letter or
     * digit (so {@code SA-3} does not name {@code SA-39}, but {@code SA-39} names {@code SA-39: Title}).
     */
    static List< MarkdownHeadings.Heading > find( final String body, final List< MarkdownHeadings.Heading > headings, final String wanted ) {
        final List< MarkdownHeadings.Heading > exact = new ArrayList<>();
        final List< MarkdownHeadings.Heading > prefixed = new ArrayList<>();
        final String key = wanted.strip();
        for ( final MarkdownHeadings.Heading hd : headings ) {
            final String text = hd.text( body );
            if ( text.equals( key ) ) {
                exact.add( hd );
            } else if ( !key.isEmpty() && text.regionMatches( true, 0, key, 0, key.length() )
                    && ( text.length() == key.length() || !Character.isLetterOrDigit( text.charAt( key.length() ) ) ) ) {
                prefixed.add( hd );
            }
        }
        return exact.isEmpty() ? prefixed : exact;
    }
}
