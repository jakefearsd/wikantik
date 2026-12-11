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

import java.util.Optional;
import java.util.regex.Pattern;

import com.vladsch.flexmark.ast.InlineLinkNode;
import com.vladsch.flexmark.ext.tables.TableCell;
import com.vladsch.flexmark.util.ast.Node;

/**
 * Renders a single flexmark {@code Link}/{@code Image} node into its Obsidian markdown form
 * (wikilink, embed, citation footnote, or a fallback for an out-of-export/unresolvable target).
 * Split out of {@link ObsidianPageConverter} purely to keep each class's size in check; the two
 * are one algorithm sharing {@link ConversionState}. Package-private: an implementation detail,
 * not part of the export package's public surface.
 */
final class ObsidianLinkRenderer {

    private static final Pattern EXTERNAL_SCHEME = Pattern.compile( "^[A-Za-z][A-Za-z0-9+.-]*:" );

    private ObsidianLinkRenderer() {}

    /** @return the replacement markdown, or {@code null} if the link should be left unchanged. */
    static String render( final InlineLinkNode link, final boolean isImageNode, final String alias,
                           final boolean inTable, final ConversionState state ) {
        final String url = link.getUrl().toString();
        if ( url.startsWith( "cite://" ) ) {
            state.citeCounter++;
            return renderCitation( url, link.getTitle().toString(), alias, inTable, state );
        }
        if ( EXTERNAL_SCHEME.matcher( url ).find() ) {
            return null;
        }
        if ( url.startsWith( "#" ) ) {
            return renderSamePageAnchor( url.substring( 1 ), alias, inTable, state );
        }
        final int slash = url.lastIndexOf( '/' );
        if ( slash >= 0 ) {
            return renderSlashTarget( url, slash, alias, isImageNode, inTable, state );
        }
        if ( ObsidianLinkText.looksLikeFile( url ) ) {
            final Optional< String > target = state.ctx.attachmentTarget( state.currentPage, url );
            if ( target.isPresent() ) {
                state.attachments.add( new AttachmentRef( state.currentPage, url ) );
                return renderAttachment( target.get(), alias, isImageNode, inTable );
            }
        }
        return renderPageOrAnchor( url, alias, inTable, state );
    }

    private static String renderSlashTarget( final String url, final int slash, final String alias,
                                              final boolean isImageNode, final boolean inTable, final ConversionState state ) {
        final String pagePart = url.substring( 0, slash );
        final String filePart = url.substring( slash + 1 );
        final Optional< String > target = state.ctx.attachmentTarget( pagePart, filePart );
        if ( target.isPresent() ) {
            state.attachments.add( new AttachmentRef( pagePart, filePart ) );
            return renderAttachment( target.get(), alias, isImageNode, inTable );
        }
        return renderPageOrAnchor( url, alias, inTable, state );
    }

    private static String renderPageOrAnchor( final String rawUrl, final String alias, final boolean inTable,
                                               final ConversionState state ) {
        final String decoded = ObsidianLinkText.decodeTarget( rawUrl, true );
        final int hash = decoded.indexOf( '#' );
        final String page = hash < 0 ? decoded : decoded.substring( 0, hash );
        final String slug = hash < 0 ? null : decoded.substring( hash + 1 );
        if ( slug != null ) {
            final Optional< String > heading = state.ctx.headingText( page, slug );
            if ( heading.isPresent() ) {
                return ObsidianLinkText.wikiLink( linkTarget( page, state ) + "#" + heading.get(), alias, inTable );
            }
        }
        return renderPageLink( page, alias, inTable, state );
    }

    private static String renderSamePageAnchor( final String rawSlug, final String alias, final boolean inTable,
                                                 final ConversionState state ) {
        final String slug = ObsidianLinkText.decodeTarget( rawSlug, true );
        final Optional< String > heading = state.ctx.headingText( state.currentPage, slug );
        return heading.map( h -> ObsidianLinkText.wikiLink( "#" + h, alias, inTable ) ).orElse( null );
    }

    private static String renderPageLink( final String page, final String alias, final boolean inTable,
                                           final ConversionState state ) {
        if ( !state.ctx.inExport( page ) && state.ctx.unresolvedMode() == UnresolvedLinkMode.URL ) {
            return "[" + ObsidianLinkText.stripAliasChars( alias ) + "](" + state.ctx.liveUrl( page ) + ")";
        }
        return ObsidianLinkText.wikiLink( linkTarget( page, state ), alias, inTable );
    }

    /**
     * Obsidian link target for a page: the vault file basename the layout chose when the page is
     * in the export (it differs after sanitising or a case-collision {@code ~N} suffix), else the
     * page name itself.
     */
    static String linkTarget( final String page, final ConversionState state ) {
        return state.ctx.vaultBasename( page ).orElse( page );
    }

    private static String renderCitation( final String url, final String span, final String alias,
                                           final boolean inTable, final ConversionState state ) {
        final int citeNumber = state.citeCounter;
        final String withoutScheme = url.substring( "cite://".length() );
        final int slash = withoutScheme.indexOf( '/' );
        final String canonicalId = slash < 0 ? withoutScheme : withoutScheme.substring( 0, slash );
        final String encodedPath = slash < 0 ? "" : withoutScheme.substring( slash + 1 );
        final String decodedPath = ObsidianLinkText.decodeTarget( encodedPath, false );
        final int lastSlash = decodedPath.lastIndexOf( '/' );
        final String headingText = lastSlash < 0 ? decodedPath : decodedPath.substring( lastSlash + 1 );
        final String cleanAlias = ObsidianLinkText.stripAliasChars( alias );
        final String footnoteRef = "[^c" + citeNumber + "]";
        state.footnoteLines.add( "[^c" + citeNumber + "]: " + span );

        final Optional< String > pageSlug = state.ctx.slugForCanonicalId( canonicalId );
        if ( pageSlug.isPresent() ) {
            return "[[" + linkTarget( pageSlug.get(), state ) + "#" + headingText + ( inTable ? "\\|" : "|" )
                    + cleanAlias + "]]" + footnoteRef;
        }
        state.warnings.add( state.currentPage + ": citation target " + canonicalId + " not found" );
        return cleanAlias + footnoteRef;
    }

    private static String renderAttachment( final String target, final String alias, final boolean isImageNode,
                                             final boolean inTable ) {
        if ( isImageNode || ObsidianLinkText.isImageExtension( target ) ) {
            return "![[" + target + "]]";
        }
        return ObsidianLinkText.wikiLink( target, alias, inTable );
    }

    static boolean inTableCell( final Node n ) {
        for ( Node p = n.getParent(); p != null; p = p.getParent() ) {
            if ( p instanceof TableCell ) {
                return true;
            }
        }
        return false;
    }
}
