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
package com.wikantik.api.parser;


import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight utility for extracting Markdown-style links ({@code [text](Page)}) and native
 * wikilinks ({@code [[Page]]}) from raw wiki page text
 * without invoking the full rendering pipeline.
 *
 * <p>Used by the reference manager's link scanner for fast
 * link extraction during reference updates, and by MCP audit/verification
 * tools for structural analysis.
 *
 * <p>This class operates on raw Markdown text with a linear scan — no AST construction,
 * no Flexmark, no rendering.  Typical execution time is microseconds per page.
 */
public final class MarkdownLinkScanner {

    private MarkdownLinkScanner() {
    }

    /** A CommonMark link title after the destination: whitespace, then {@code "..."}, {@code '...'} or {@code (...}. */
    private static final java.util.regex.Pattern TITLE = java.util.regex.Pattern.compile( "^(\\S.*?)\\s+[\"'(].*$", java.util.regex.Pattern.DOTALL );

    /** The destination of a link target, without a trailing title ({@code Page "t"} gives {@code Page}). */
    private static String stripTitle( final String target ) {
        final java.util.regex.Matcher m = TITLE.matcher( target );
        return m.matches() ? m.group( 1 ) : target;
    }

    /**
     * Finds all local wiki page targets in the given body text.
     * External URLs (http/https/ftp/mailto) and anchor links (#fragment) are excluded, and so is link syntax
     * inside fenced, indented or inline code: an example of a link is not a link.
     * Anchor suffixes ({@code PageName#section}) are stripped — only the page name is returned.
     *
     * <p>Handles both link formats used in this wiki:
     * <ul>
     *   <li>{@code [text](PageName)} — standard Markdown, page name is in the target</li>
     *   <li>{@code [PageName]()} — wikantik convention, page name is in the text (target is empty)</li>
     * </ul>
     *
     * @param bodyText the Markdown body text to scan
     * @return an ordered set of local page names referenced in the text
     */
    public static Set< String > findMarkdownLinks( final String bodyText ) {
        if ( bodyText == null || bodyText.isEmpty() ) {
            return Set.of();
        }
        final Set< String > locals = new LinkedHashSet<>();
        final InlineLinkMatcher matcher = InlineLinkMatcher.outsideCode( bodyText );
        while ( matcher.find() ) {
            final String linkText = matcher.text();
            String target = stripTitle( matcher.target() );

            // Wikantik convention: [PageName]() — empty target means the text IS the page name
            if ( target.isEmpty() ) {
                // Skip plugin syntax [{...}](), variable syntax [{$...}](),
                // Markdown checkboxes ([ ](), [x]()), and other single-char non-page matches
                if ( linkText.length() > 1 && !linkText.startsWith( "{" ) ) {
                    locals.add( linkText );
                }
                continue;
            }

            if ( "local".equals( classifyLink( target ) ) ) {
                // Strip anchor: [text](PageName#section) → PageName
                final int hash = target.indexOf( '#' );
                if ( hash > 0 ) {
                    target = target.substring( 0, hash );
                }
                if ( !target.isEmpty() ) {
                    locals.add( target );
                }
            }
        }
        // Drop blank/whitespace-only entries — a malformed link such as [ ]( ) (e.g. illustrative
        // syntax inside a code span the scan still matches) would otherwise yield a blank target
        // that becomes an illegal '' page reference downstream.
        locals.removeIf( s -> s == null || s.isBlank() );
        return locals;
    }

    /**
     * Finds all local wiki page targets, both Markdown links ({@link #findMarkdownLinks}) and native
     * {@code [[Page]]} / {@code ![[Page]]} wikilinks. Same-page {@code [[#Heading]]} links are excluded.
     *
     * @param bodyText the Markdown body text to scan
     * @return an ordered set of local page names (or {@code Owner/file} attachment targets)
     */
    public static Set< String > findLocalLinks( final String bodyText ) {
        if ( bodyText == null || bodyText.isEmpty() ) {
            return Set.of();
        }
        final Set< String > locals = new LinkedHashSet<>( findMarkdownLinks( bodyText ) );
        for ( final WikiLinkSyntax.WikiLinkRef ref : WikiLinkSyntax.findAll( bodyText ) ) {
            if ( !ref.isSamePage() ) {
                locals.add( ref.target() );
            }
        }
        locals.removeIf( s -> s == null || s.isBlank() );
        return locals;
    }

    /**
     * Scans the given text and returns all links outside code with their classification.
     *
     * @param text the Markdown text to scan
     * @return a new list, in document order, of link entries, each a map with keys {@code target} (as written, title not
     *         stripped), {@code text} and {@code type} (see {@link #classifyLink}); empty for null or empty text
     */
    public static List< Map< String, String > > scanAll( final String text ) {
        final List< Map< String, String > > links = new ArrayList<>();
        if ( text == null || text.isEmpty() ) {
            return links;
        }
        final InlineLinkMatcher matcher = InlineLinkMatcher.outsideCode( text );
        while ( matcher.find() ) {
            final String linkText = matcher.text();
            final String target = matcher.target();
            final Map< String, String > link = new LinkedHashMap<>();
            link.put( "target", target );
            link.put( "text", linkText );
            link.put( "type", classifyLink( target ) );
            links.add( link );
        }
        return links;
    }

    /**
     * Classifies a link target as external, anchor, or local.
     *
     * @param target the link target as written
     * @return {@code "external"} for an {@code http://}, {@code https://}, {@code ftp://} or {@code mailto:} target (case-sensitive),
     *         {@code "anchor"} for one that starts with {@code #}, else {@code "local"}
     */
    public static String classifyLink( final String target ) {
        if ( target.startsWith( "http://" ) || target.startsWith( "https://" )
                || target.startsWith( "ftp://" ) || target.startsWith( "mailto:" ) ) {
            return "external";
        }
        if ( target.startsWith( "#" ) ) {
            return "anchor";
        }
        return "local";
    }
}
