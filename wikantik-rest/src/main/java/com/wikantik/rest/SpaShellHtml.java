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

import jakarta.servlet.ServletContext;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Pure string surgery on the deployed SPA {@code index.html}: context-path rewriting, per-page head/body/island
 * splicing, and removal of the generic title and no-JS notice. No engine, request or response is touched, so every
 * method is a function of its arguments; each marker is optional and a shell missing one is left without that
 * fragment rather than failing (the SPA still renders client-side).
 */
final class SpaShellHtml {

    private SpaShellHtml() {
    }

    /** The deployed shell, or {@code null} when the context or its {@code /index.html} is missing. */
    static String readIndexHtml( final ServletContext ctx ) throws IOException {
        try ( InputStream in = ctx != null ? ctx.getResourceAsStream( "/index.html" ) : null ) {
            return in == null ? null : new String( in.readAllBytes(), StandardCharsets.UTF_8 );
        }
    }

    /** Splice {@code fragment} in at {@code index}; a negative index (marker absent) or empty fragment is a no-op. */
    static String insertBefore( final String doc, final int index, final String fragment ) {
        if ( index < 0 || fragment.isEmpty() ) {
            return doc;
        }
        return doc.substring( 0, index ) + fragment + doc.substring( index );
    }

    /**
     * Splice the per-page head, body and data island into the shell. Each marker is optional: a shell missing one is
     * left without that fragment rather than failing, because the SPA still renders client-side.
     */
    static String assembleDocument( final String indexHtml, final String head, final String rootBody,
                                            final String island ) {
        // Drop the static shell <title>; renderHead emits a per-page <title>,
        // so stripping the shell one leaves exactly one (correct) title element.
        // Likewise drop the "JavaScript is required" notice: this page carries real content, and crawlers
        // that read <noscript> would otherwise index the notice as part of it.
        String out = stripNoscriptNotice( stripShellTitle( indexHtml ) );
        out = insertBefore( out, out.indexOf( "</head>" ), head );
        // Replace the SPA loading fallback inside <div id="root"> with the
        // server-rendered body fragment. React will overwrite this when it
        // mounts on the root element.
        final int rootOpen = out.indexOf( "<div id=\"root\">" );
        if ( rootOpen >= 0 ) {
            final int rootInner = rootOpen + "<div id=\"root\">".length();
            final int rootClose = findMatchingDivClose( out, rootInner );
            if ( rootClose > rootInner ) {
                out = out.substring( 0, rootInner ) + rootBody + out.substring( rootClose );
            }
        }
        if ( island != null ) {
            out = insertBefore( out, out.lastIndexOf( "</body>" ), island );
        }
        return out;
    }

    /**
     * Remove the static shell {@code <title>...</title>} element so that the
     * per-page {@code <title>} emitted by {@link SemanticHeadRenderer#renderHead}
     * is the only title in the served document. Without this the page would have
     * two {@code <title>} elements (the generic shell one and the page one), and
     * crawlers honour the first — defeating per-page titles.
     *
     * <p>No-op when the html has no title element. Package-private for unit testing.
     *
     * @param html the index.html (or {@code null})
     * @return the html with the first {@code <title>} element removed
     */
    static String stripShellTitle( final String html ) {
        if ( html == null ) {
            return null;
        }
        return html.replaceFirst( "(?is)<title>.*?</title>", "" );
    }

    /**
     * Removes the shell's {@code <noscript>} "JavaScript is required" element (the one holding
     * {@code id="noscript-notice"}). Other {@code <noscript>} elements, such as the font stylesheet
     * fallback in the head, are untouched.
     *
     * @param html the index.html (or {@code null})
     * @return the html without the notice element
     */
    static String stripNoscriptNotice( final String html ) {
        if ( html == null ) {
            return null;
        }
        return NOSCRIPT_NOTICE.matcher( html ).replaceFirst( "" );
    }

    /** One {@code <noscript>} element that contains the notice marker; never spans two noscript elements. */
    private static final java.util.regex.Pattern NOSCRIPT_NOTICE = java.util.regex.Pattern.compile(
            "(?is)<noscript>(?:(?!</noscript>).)*?id=\"noscript-notice\"(?:(?!</noscript>).)*</noscript>\\s*" );

    /**
     * Scan forward from {@code start} counting nested {@code <div>} opens and
     * closes to find the matching {@code </div>} for the outermost root div.
     * Returns the index of the opening {@code <} of the closing tag, or
     * {@code -1} if no matching close is found.
     */
    private static int findMatchingDivClose( final String html, final int start ) {
        int depth = 1;
        int i = start;
        while ( i < html.length() ) {
            final int nextOpen = html.indexOf( "<div", i );
            final int nextClose = html.indexOf( "</div>", i );
            if ( nextClose < 0 ) {
                return -1;
            }
            if ( nextOpen >= 0 && nextOpen < nextClose ) {
                depth++;
                i = nextOpen + 4;
            } else {
                depth--;
                if ( depth == 0 ) {
                    return nextClose;
                }
                i = nextClose + 6;
            }
        }
        return -1;
    }

    /**
     * Switch the design system on in the shell as it was built: mark the document (every rule of the system's style
     * sheet asks for the mark, and the frontend reads it once at start), load that sheet, which the build names but
     * disables, and show the system's icon. In the HTML, so the first paint has the right look and no script or request
     * decides it. Run it before any page text is spliced in. The frontend's {@code scripts/designShell.js} does the
     * same for its development server, and {@code scripts/check-dist.js} holds the build to these three marks.
     */
    static String withDesignSystem( final String html ) {
        return html.replaceFirst( "<html\\b", "<html data-design-system" )
                .replace( " data-design-sheet disabled", " data-design-sheet" )
                .replace( "href=\"/favicon.svg\"", "href=\"/favicon-design.svg\"" );
    }

    /**
     * Rewrite the vite-built {@code index.html} so it works when deployed at a
     * non-root context path. Injects {@code window.__WIKANTIK_BASE__} so client
     * JavaScript can prefix its own fetch() calls. Also rewrites static
     * {@code src=/assets/}, {@code href=/assets/} and {@code href=/favicon}
     * references which are otherwise absolute to the host root.
     *
     * <p>Package-private for direct unit testing without standing up a servlet
     * container.
     */
    static String rewriteIndexHtml( final String html, final String contextPath ) {
        final String ctx = contextPath == null ? "" : contextPath;
        String out = html;
        if ( !ctx.isEmpty() ) {
            out = out.replace( "src=\"/assets/", "src=\"" + ctx + "/assets/" );
            out = out.replace( "href=\"/assets/", "href=\"" + ctx + "/assets/" );
            out = out.replace( "href=\"/favicon", "href=\"" + ctx + "/favicon" );
        }
        final StringBuilder injected = new StringBuilder();
        if ( !ctx.isEmpty() ) {
            injected.append( "<script type=\"importmap\">{\"imports\":{\"/assets/\":\"" )
                    .append( ctx )
                    .append( "/assets/\"}}</script>" );
        }
        injected.append( "<script>window.__WIKANTIK_BASE__=\"" ).append( ctx ).append( "\";" );
        if ( !ctx.isEmpty() ) {
            injected.append( "window.addEventListener('vite:preloadError',function(e){e.preventDefault()});" );
            injected.append( "window.addEventListener('error',function(e){var t=e.target;" )
                    .append( "if(t&&t.tagName==='LINK'){var h=t.getAttribute('href');" )
                    .append( "if(h&&h.startsWith('/assets/'))e.stopImmediatePropagation()}" )
                    .append( "},true);" );
        }
        injected.append( "</script>" );
        final String injection = injected.toString();
        final int scriptIdx = out.indexOf( "<script" );
        final int headCloseIdx = out.indexOf( "</head>" );
        if ( scriptIdx >= 0 && ( headCloseIdx < 0 || scriptIdx < headCloseIdx ) ) {
            out = out.substring( 0, scriptIdx ) + injection + out.substring( scriptIdx );
        } else if ( headCloseIdx >= 0 ) {
            out = out.substring( 0, headCloseIdx ) + injection + out.substring( headCloseIdx );
        }
        return out;
    }
}
