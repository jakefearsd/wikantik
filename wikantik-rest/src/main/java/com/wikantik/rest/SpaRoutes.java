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

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.List;

/**
 * The ordered "which kind of request is this" decision behind {@link SpaRoutingFilter}, as a chain of responsibility:
 * the first rule that claims the request handles it, and a request no rule claims is left for the rest of the filter
 * chain.
 *
 * <p>ORDER IS LOAD-BEARING. The redirects precede the site-root rule; static assets are let through before any SPA
 * rule can claim a path containing a dot; and the unconditional {@code /wiki/} rule precedes the Accept-gated one,
 * because crawlers send {@code Accept: *}{@code /*} (or none) and still need the server-rendered head.</p>
 *
 * <p>{@link #SPA_PREFIXES} and {@link #SPA_EXACT} are dual-registered: every SPA route must also be mapped in
 * {@code WikiFilters}, or the container never routes it here.</p>
 */
final class SpaRoutes {

    private static final String[] SPA_PREFIXES = { "/wiki/", "/edit/", "/diff/", "/admin/" };
    private static final String[] SPA_EXACT = { "/admin", "/admin/insights", "/search", "/page-graph", "/preferences", "/reset-password", "/login", "/me/mentions", "/change-password" };

    /** The shell-serving actions the rules delegate to; implemented by the filter, which owns the engine and caches. */
    interface Host {
        /** Serve the SPA shell, server-rendering {@code pageName} when non-null. */
        void serveShell( HttpServletRequest req, HttpServletResponse resp, String contextPath,
                         String pageName, String frontPageName ) throws IOException;

        /** Serve the site root: the front page in place, or the plain shell when it does not exist. */
        void serveSiteRoot( HttpServletRequest req, HttpServletResponse resp, String contextPath ) throws IOException;

        /** The engine's front page name, or {@code null} when the engine is not available. */
        String frontPageName();
    }

    /** Everything one rule needs. {@code path} has the context path already stripped. */
    private record Request( HttpServletRequest req, HttpServletResponse resp, FilterChain chain,
                            String contextPath, String path ) { }

    /** One rule: returns {@code true} when it fully handled the request. */
    @FunctionalInterface
    private interface Rule {
        boolean handle( Request r ) throws IOException, ServletException;
    }

    private final Host host;
    private final List< Rule > rules;

    SpaRoutes( final Host host ) {
        this.host = host;
        this.rules = List.of( this::redirectRenamedRoute, this::redirectWikiRoot, this::serveSiteRoot,
                this::passStaticAsset, this::serveWikiPage, this::serveBrowserNavigation );
    }

    /**
     * Run the chain.
     *
     * @param path the request path with the context path stripped, so matching is context-agnostic
     * @return {@code true} when a rule handled the request; {@code false} to pass it down the filter chain
     */
    boolean route( final HttpServletRequest req, final HttpServletResponse resp, final FilterChain chain,
                   final String contextPath, final String path ) throws IOException, ServletException {
        final Request r = new Request( req, resp, chain, contextPath, path );
        for ( final Rule rule : rules ) {
            if ( rule.handle( r ) ) {
                return true;
            }
        }
        return false;
    }

    /** 301 redirect for the renamed {@code /graph} SPA route, preserving the query string. */
    private boolean redirectRenamedRoute( final Request r ) throws IOException {
        if ( !"/graph".equals( r.path() ) ) {
            return false;
        }
        final String qs = r.req().getQueryString();
        sendMovedPermanently( r.resp(), r.contextPath() + "/page-graph" + ( qs != null ? "?" + qs : "" ) );
        return true;
    }

    /** {@code /wiki} and {@code /wiki/} have no page of their own; the front page lives at the site root. */
    private boolean redirectWikiRoot( final Request r ) throws IOException {
        if ( !"/wiki/".equals( r.path() ) && !"/wiki".equals( r.path() ) ) {
            return false;
        }
        sendMovedPermanently( r.resp(), r.contextPath() + "/" );
        return true;
    }

    /** The site root, and {@code /index.html} which the container's welcome-file handling resolves it to. */
    private boolean serveSiteRoot( final Request r ) throws IOException {
        if ( !SpaRoutingFilter.isReaderRoot( r.path() ) ) {
            return false;
        }
        host.serveSiteRoot( r.req(), r.resp(), r.contextPath() );
        return true;
    }

    /** Let static assets through (JS, CSS, images, fonts, favicon); cache headers are set by CacheHeaderFilter. */
    private boolean passStaticAsset( final Request r ) throws IOException, ServletException {
        if ( !r.path().contains( "." ) || r.path().endsWith( ".html" ) ) {
            return false;
        }
        r.chain().doFilter( r.req(), r.resp() );
        return true;
    }

    /**
     * {@code /wiki/*} is always a browser navigation target: nothing else is mapped to that URL space. Always
     * forward, regardless of Accept header, so crawlers still receive the server-rendered semantic head + body.
     */
    private boolean serveWikiPage( final Request r ) throws IOException {
        if ( !r.path().startsWith( "/wiki/" ) ) {
            return false;
        }
        host.serveShell( r.req(), r.resp(), r.contextPath(), SpaRoutingFilter.extractPageName( r.path() ),
                host.frontPageName() );
        return true;
    }

    /**
     * Other SPA prefixes ({@code /edit/}, {@code /diff/}, {@code /admin/}) and exact routes ({@code /search} etc.)
     * share URL space with JSON APIs, so forwarding is gated on {@code Accept: text/html} to let fetch() calls reach
     * their servlets.
     */
    private boolean serveBrowserNavigation( final Request r ) throws IOException {
        final String accept = r.req().getHeader( "Accept" );
        if ( accept == null || !accept.contains( "text/html" ) || !isSpaShellPath( r.path() ) ) {
            return false;
        }
        host.serveShell( r.req(), r.resp(), r.contextPath(), null, null );
        return true;
    }

    /**
     * Whether a browser's request for an HTML document at {@code path} is answered here with the page shell and
     * so never reaches a controller. {@code path} is the address as written (undecoded, context path stripped),
     * the same text {@link SpaRoutingFilter} routes on. A filter that waves a "browser navigation" past its own
     * check must ask this, and nothing looser: any address this does not claim goes on to a controller.
     */
    static boolean servesShellToBrowser( final String path ) {
        return path != null && isSpaShellPath( path ) && !( path.contains( "." ) && !path.endsWith( ".html" ) );
    }

    private static boolean isSpaShellPath( final String path ) {
        for ( final String prefix : SPA_PREFIXES ) {
            if ( path.startsWith( prefix ) ) {
                return true;
            }
        }
        for ( final String exact : SPA_EXACT ) {
            if ( path.equals( exact ) || path.startsWith( exact + "?" ) ) {
                return true;
            }
        }
        return false;
    }

    /**
     * Emits a 301 with the given {@code Location} only when the target is free
     * of CR/LF — guarding against HTTP response-splitting, since the redirect
     * target is built from request-derived path/query fragments. A tainted
     * target yields a 400 instead.
     */
    private static void sendMovedPermanently( final HttpServletResponse resp, final String target )
            throws IOException {
        if ( target.indexOf( '\r' ) >= 0 || target.indexOf( '\n' ) >= 0 ) {
            resp.sendError( HttpServletResponse.SC_BAD_REQUEST );
            return;
        }
        resp.setStatus( HttpServletResponse.SC_MOVED_PERMANENTLY );
        resp.setHeader( "Location", target );
    }
}
