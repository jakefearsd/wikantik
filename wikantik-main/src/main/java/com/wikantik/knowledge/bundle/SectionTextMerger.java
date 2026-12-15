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

import java.util.List;

/**
 * Joins the stored chunks of one section back into continuous text. The chunker prepends a clean tail of the
 * previous chunk (ending at a paragraph break) to the next chunk of the same heading path, so the merger reverses
 * that: the next chunk's longest prefix that ends right before a blank line and is also the end of the previous
 * chunk (starting at a word boundary there) is dropped. Chunks are joined with a blank line.
 */
final class SectionTextMerger {

    private static final String BREAK = "\n\n";

    private SectionTextMerger() {
    }

    static String join( final List< String > chunkTexts ) {
        if ( chunkTexts.isEmpty() ) {
            return "";
        }
        final StringBuilder out = new StringBuilder( chunkTexts.get( 0 ) );
        for ( int i = 1; i < chunkTexts.size(); i++ ) {
            final String body = withoutOverlap( chunkTexts.get( i - 1 ), chunkTexts.get( i ) );
            if ( !body.isEmpty() ) {
                out.append( BREAK ).append( body );
            }
        }
        return out.toString();
    }

    /** {@code next} without a leading copy of the end of {@code previous}, or {@code next} whole when it has none. */
    private static String withoutOverlap( final String previous, final String next ) {
        int at = next.lastIndexOf( BREAK );
        while ( at > 0 ) {
            if ( endsAtBoundary( previous, next.substring( 0, at ) ) ) {
                return next.substring( at + BREAK.length() );
            }
            at = next.lastIndexOf( BREAK, at - 1 );
        }
        return next;
    }

    /** True when {@code previous} ends with {@code prefix} and that copy starts at the text start or after whitespace. */
    private static boolean endsAtBoundary( final String previous, final String prefix ) {
        if ( !previous.endsWith( prefix ) ) {
            return false;
        }
        final int start = previous.length() - prefix.length();
        return start == 0 || Character.isWhitespace( previous.charAt( start - 1 ) );
    }
}
