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
package com.wikantik.rest;

import com.wikantik.api.parser.WikiLinkSyntax;
import com.wikantik.wikilink.WikiLinkFragments;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Rewrites a page body's links into absolute-URL markdown for the raw {@code ?format=md} representation: native
 * {@code [[ ]]} wikilinks and {@code ![[ ]]} embeds, then relative {@code [text](Page)} links. Pure functions of
 * their inputs, split out of {@link WikiPageFormatFilter}. Code spans and fences are left untouched.
 */
final class RawMarkdownLinks {

    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger( WikiPageFormatFilter.class );

    private RawMarkdownLinks() {
    }

    /**
     * Rewrites native {@code [[ ]]} wikilinks and {@code ![[ ]]} embeds into standard markdown links with
     * absolute URLs. Page embeds are not expanded: they become a link labelled {@code Embedded: ...}.
     * Code spans and fences are left untouched.
     */
    static String rewriteWikiLinks( final String body, final String baseUrl, final String currentPage,
                                    final UnaryOperator< String > resolvePage,
                                    final Predicate< String > isCurrentPageAttachment ) {
        final String base = withoutTrailingSlash( baseUrl );
        return WikiLinkSyntax.replaceAll( body, ref -> {
            if ( !ref.isSamePage() && ( ref.isAttachment() || isCurrentPageAttachment.test( ref.target() ) ) ) {
                return attachmentMarkdown( ref, base, currentPage );
            }
            final String page = ref.isSamePage() ? currentPage : resolvedPage( resolvePage, ref.target() );
            final String url = base + "/wiki/" + encodeSegment( page )
                    + ( ref.heading() == null ? "" : "#" + WikiLinkFragments.of( ref.heading() ) );
            final String label = ref.embed() ? "Embedded: " + ref.displayText()
                    : ref.isSamePage() && ref.alias() == null ? ref.heading() : ref.displayText();
            return "[" + escapeLabel( label ) + "](" + url + ")";
        } );
    }

    /** {@code baseUrl} without one trailing {@code /}; the empty string for null. */
    private static String withoutTrailingSlash( final String baseUrl ) {
        return baseUrl == null ? ""
                : ( baseUrl.endsWith( "/" ) ? baseUrl.substring( 0, baseUrl.length() - 1 ) : baseUrl );
    }

    private static String resolvedPage( final UnaryOperator< String > resolvePage, final String target ) {
        final String resolved = resolvePage.apply( target );
        return resolved == null || resolved.isEmpty() ? target : resolved;
    }

    private static String attachmentMarkdown( final WikiLinkSyntax.WikiLinkRef ref, final String base,
                                              final String currentPage ) {
        final String owner = ref.isAttachment() ? ref.pageName() : currentPage;
        final String url = base + "/attach/" + encodeSegment( owner ) + "/" + encodeSegment( ref.fileName() );
        final String shown = ref.isAttachment() ? ref.target() : ref.fileName();
        return ref.embed() ? "![](" + url + ")" : "[" + escapeLabel( ref.alias() != null ? ref.alias() : shown ) + "](" + url + ")";
    }

    /** Escapes backslash and square brackets so a label can never end or escape the markdown link it sits in. */
    private static String escapeLabel( final String label ) {
        return label.replace( "\\", "\\\\" ).replace( "[", "\\[" ).replace( "]", "\\]" );
    }

    private static String encodeSegment( final String name ) {
        final String[] parts = name.split( "/", -1 );
        final StringBuilder sb = new StringBuilder();
        for ( int i = 0; i < parts.length; i++ ) {
            if ( i > 0 ) {
                sb.append( '/' );
            }
            sb.append( URLEncoder.encode( parts[ i ], StandardCharsets.UTF_8 ).replace( "+", "%20" ) );
        }
        return sb.toString();
    }

    /**
     * Prefixes relative {@code [text](Page)} link targets with {@code baseUrl/wiki/}. A target is internal when it is
     * non-empty and holds no {@code /} or {@code :} and does not start with {@code #}; image links are left as they are.
     */
    static String rewriteInternalLinks( final String body, final String baseUrl ) {
        final String base = withoutTrailingSlash( baseUrl );
        final StringBuilder out = new StringBuilder( body.length() + 64 );
        int i = 0;
        while ( i < body.length() ) {
            final int open = body.indexOf( "](", i );
            if ( open < 0 ) {
                out.append( body, i, body.length() );
                break;
            }
            final int close = body.indexOf( ')', open + 2 );
            if ( close < 0 ) {
                out.append( body, i, body.length() );
                break;
            }
            out.append( body, i, open + 2 );
            final String target = body.substring( open + 2, close );
            final boolean isImage = isImageLink( body, open );
            if ( !isImage && isInternalTarget( target ) ) {
                out.append( base ).append( "/wiki/" ).append( target );
            } else {
                out.append( target );
            }
            out.append( ')' );
            i = close + 1;
        }
        return out.toString();
    }

    /**
     * Returns true when the <code>](</code> at position <code>close</code>
     * belongs to an image link (<code>![alt](target)</code>). Walks backward
     * from <code>close</code> looking for the opening <code>[</code> and
     * checks whether it is preceded by a <code>!</code>.
     */
    private static boolean isImageLink( final String body, final int close ) {
        for ( int k = close - 1; k >= 0; k-- ) {
            final char c = body.charAt( k );
            if ( c == '[' ) {
                return k > 0 && body.charAt( k - 1 ) == '!';
            }
            if ( c == ']' ) {
                return false;
            }
        }
        return false;
    }

    private static boolean isInternalTarget( final String t ) {
        return t != null && !t.isEmpty()
                && !t.contains( "/" )
                && !t.contains( ":" )
                && !t.startsWith( "#" );
    }

    /** Whether {@code owner} carries an attachment named {@code file}; a failed lookup counts as absent. */
    static boolean hasAttachment( final com.wikantik.api.core.Engine eng, final String owner, final String file ) {
        try {
            return com.wikantik.page.subsystem.PageSubsystemBridge.fromLegacyEngine( eng ).attachments()
                    .getAttachmentInfo( owner + "/" + file ) != null;
        } catch ( final com.wikantik.api.exceptions.ProviderException | RuntimeException e ) {
            LOG.warn( "WikiPageFormatFilter: attachment lookup failed for '{}/{}': {}", owner, file, e.getMessage() );
            return false;
        }
    }
}
