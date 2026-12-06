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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pagegraph.PageType;
import com.wikantik.api.spi.Wiki;
import com.wikantik.auth.permissions.PermissionFilter;
import com.wikantik.page.subsystem.PageSubsystemBridge;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Who may see a page the SPA shell is about to be served for, and whether what they see differs per viewer.
 *
 * <p>Invariant: every answer fails <em>closed</em>. A permission failure denies server-side rendering; an unreadable
 * page counts as viewer-dependent; an unresolvable session is "may view nothing, share nothing". A denied answer
 * costs SEO on that page, a wrong "allowed" answer discloses restricted content. Logs under the filter's logger.
 */
final class SpaViewAccess {

    private static final Logger LOG = LogManager.getLogger( SpaRoutingFilter.class );

    private final SpaEngineAccess access;

    SpaViewAccess( final SpaEngineAccess access ) {
        this.access = access;
    }

    /**
     * What is known about the caller's right to the page, resolved ONCE per request and threaded into both the ETag
     * and the injection step: a denied caller must neither be server-rendered nor share a validator with a
     * permitted one. {@code cacheablePage} is {@code null} for non-page routes (then the rest is neutral).
     */
    record ViewState( Page cacheablePage, Session viewer, boolean viewAllowed, boolean viewerDependent ) { }

    ViewState resolveViewState( final HttpServletRequest req, final String pageName ) {
        final Page cacheablePage = pageName != null && !pageName.isEmpty()
                ? resolvePageForCaching( pageName ) : null;
        if ( cacheablePage == null ) {
            return new ViewState( null, null, true, false );
        }
        final Session viewer = viewerSession( req );
        return new ViewState( cacheablePage, viewer, mayView( viewer, pageName ), isViewerDependent( pageName ) );
    }

    /** A native embed, or any plugin or variable call other than the {@code ALLOW}/{@code SET} directives. */
    private static final java.util.regex.Pattern VIEWER_DEPENDENT_MARKUP =
            java.util.regex.Pattern.compile( "!\\[\\[|\\[\\{(?!\\s*(?:ALLOW|SET)\\b)", java.util.regex.Pattern.CASE_INSENSITIVE );

    /**
     * Whether the page's rendered output depends on who is viewing: its raw text transcludes other pages
     * ({@code ![[...]]} native embeds, {@code InsertPage}), calls a plugin or variable (page listings, {@code If},
     * {@code $username}, ...), or it is a hub, whose JSON-LD {@code hasPart} names only the members the caller may
     * view. Fails <em>closed</em>: an unreadable page is treated as viewer-dependent.
     */
    private boolean isViewerDependent( final String pageName ) {
        final Engine eng = access.resolveEngine();
        if ( eng == null ) {
            return true;
        }
        try {
            final String text = PageSubsystemBridge.fromLegacyEngine( eng ).pages().getPureText( pageName, -1 );
            return text == null || VIEWER_DEPENDENT_MARKUP.matcher( text ).find() || isHub( text );
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: could not read '{}' to classify viewer-dependence; treating as dependent: {}",
                    pageName, ex.getMessage() );
            return true;
        }
    }

    /** Whether the text declares {@code type: hub} in its frontmatter (only frontmatter is parsed, and only if present). */
    private static boolean isHub( final String text ) {
        return text.startsWith( "---" )
                && PageType.fromFrontmatter( FrontmatterParser.parse( text ).metadata().get( "type" ) ) == PageType.HUB;
    }

    /** Null-safe page lookup mirroring injectSemantic's ladder; null = engine/pm/page unavailable. */
    Page resolvePageForCaching( final String pageName ) {
        final Engine eng = access.resolveEngine();
        if ( eng == null || pageName == null || pageName.isEmpty() ) {
            return null;
        }
        try {
            final PageManager pm = PageSubsystemBridge.fromLegacyEngine( eng ).pages();
            if ( pm == null || !pm.wikiPageExists( pageName ) ) {
                return null;
            }
            return pm.getPage( pageName );
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: page lookup for caching failed for '{}': {}",
                    pageName, ex.getMessage() );
            return null;
        }
    }

    /**
     * Whether the caller may {@code view} {@code pageName}. The server-rendered body,
     * head metadata and JSON data island are all page content, so this path must apply
     * the same view ACL that {@link WikiPageFormatFilter} applies to the raw-content
     * representation of the very same URL.
     *
     * <p>Fails <em>closed</em>: if the permission subsystem throws, the page is not
     * server-rendered. A denied answer costs SEO on that page; a wrong "allowed"
     * answer discloses restricted content.
     *
     * @param viewer   the caller's session (a transient guest when unauthenticated);
     *                 {@code null} when it could not be resolved, which is denied
     * @param pageName the wiki page being navigated to
     * @return {@code true} if the caller holds {@code view} on the page
     */
    private boolean mayView( final Session viewer, final String pageName ) {
        final Engine eng = access.resolveEngine();
        if ( eng == null ) {
            // Without an engine nothing is server-rendered anyway (injectSemantic bails
            // on the same condition), so there is no content to protect here.
            return true;
        }
        if ( viewer == null ) {
            return false;
        }
        try {
            return new PermissionFilter( eng ).canAccess( viewer, pageName, "view" );
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: view-permission check failed for '{}' ({}) — refusing to server-render",
                    pageName, ex.toString() );
            return false;
        }
    }

    /**
     * The caller's session (a transient guest when unauthenticated), or {@code null} when it cannot be resolved —
     * every caller of this treats {@code null} as "may view nothing, share nothing".
     */
    private Session viewerSession( final HttpServletRequest req ) {
        final Engine eng = access.resolveEngine();
        if ( eng == null ) {
            return null;
        }
        try {
            return Wiki.session().find( eng, req );
        } catch ( final RuntimeException ex ) {
            LOG.warn( "SpaRoutingFilter: session lookup failed ({}) — treating the caller as unknown", ex.toString() );
            return null;
        }
    }

    /** Anonymous visitors are one audience: they all hold the same permissions, so they may share a cached copy. */
    static boolean isAnonymous( final Session viewer ) {
        return viewer != null && viewer.isAnonymous();
    }
}
