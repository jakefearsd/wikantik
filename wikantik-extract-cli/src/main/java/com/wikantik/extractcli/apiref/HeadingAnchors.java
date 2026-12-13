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
package com.wikantik.extractcli.apiref;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Heading anchors as the wiki's reader derives them ({@code wikantik-frontend/src/utils/headings.js}
 * {@code extractHeadings}): lowercase, whitespace to hyphens, anything but {@code a-z0-9-} dropped, hyphen runs
 * collapsed and trimmed; a repeated slug gets {@code -2}, {@code -3}, and so on, in document order.
 */
final class HeadingAnchors {

    private final Map< String, Integer > seen = new HashMap<>();

    /** The slug of heading text, without the uniqueness suffix. */
    static String slugify( final String text ) {
        return text.toLowerCase( Locale.ROOT )
                .replaceAll( "\\s+", "-" )
                .replaceAll( "[^a-z0-9-]", "" )
                .replaceAll( "-+", "-" )
                .replaceAll( "^-|-$", "" );
    }

    /** The anchor of the next heading in document order. */
    String next( final String headingText ) {
        final String base = slugify( headingText );
        final int count = seen.getOrDefault( base, 0 );
        seen.put( base, count + 1 );
        return count == 0 ? base : base + "-" + ( count + 1 );
    }
}
