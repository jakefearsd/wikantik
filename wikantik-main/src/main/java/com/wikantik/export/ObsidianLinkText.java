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
package com.wikantik.export;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Pure string helpers for {@link ObsidianLinkRenderer}: target decoding, alias cleaning, wikilink assembly. */
final class ObsidianLinkText {

    private static final Logger LOG = LogManager.getLogger( ObsidianLinkText.class );
    private static final Set< String > IMAGE_EXTENSIONS =
            Set.of( "png", "jpg", "jpeg", "gif", "svg", "webp", "bmp", "avif" );

    private ObsidianLinkText() {}

    /**
     * Percent-decodes a link destination. A page name may contain a literal {@code +} (C++), so for page targets a plus
     * is kept; a malformed escape (a stray {@code %}) leaves the text as written rather than aborting the whole page.
     */
    static String decodeTarget( final String raw, final boolean plusIsLiteral ) {
        try {
            return URLDecoder.decode( plusIsLiteral ? raw.replace( "+", "%2B" ) : raw, StandardCharsets.UTF_8 );
        } catch ( final IllegalArgumentException e ) {
            LOG.warn( "Export: link destination {} is not percent-decodable, using it as written: {}", raw, e.getMessage(), e );
            return raw;
        }
    }

    /** {@code [[target]]}, or {@code [[target|alias]]} when the cleaned alias differs; inside a table the pipe is escaped. */
    static String wikiLink( final String target, final String alias, final boolean inTable ) {
        final String clean = stripAliasChars( alias );
        if ( clean.equals( target ) ) {
            return "[[" + target + "]]";
        }
        return "[[" + target + ( inTable ? "\\|" : "|" ) + clean + "]]";
    }

    /** Removes the characters that would break a wikilink alias: {@code [}, {@code ]} and {@code |}. */
    static String stripAliasChars( final String alias ) {
        final StringBuilder sb = new StringBuilder( alias.length() );
        for ( int i = 0; i < alias.length(); i++ ) {
            final char c = alias.charAt( i );
            if ( c != '[' && c != ']' && c != '|' ) {
                sb.append( c );
            }
        }
        return sb.toString();
    }

    static boolean isImageExtension( final String filename ) {
        final int dot = filename.lastIndexOf( '.' );
        return dot >= 0 && IMAGE_EXTENSIONS.contains( filename.substring( dot + 1 ).toLowerCase( Locale.ROOT ) );
    }

    static boolean looksLikeFile( final String s ) {
        final int dot = s.lastIndexOf( '.' );
        if ( dot <= 0 || dot == s.length() - 1 ) {
            return false;
        }
        final String ext = s.substring( dot + 1 );
        return ext.length() <= 10 && ext.chars().allMatch( Character::isLetterOrDigit );
    }
}
