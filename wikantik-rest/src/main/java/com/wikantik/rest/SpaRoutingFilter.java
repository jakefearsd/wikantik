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

import com.wikantik.analytics.AnalyticsSettings;
import com.wikantik.api.core.Engine;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * SPA routing filter for the React frontend.
 *
 * <p>Handles three concerns:
 * <ol>
 *   <li><b>Redirects</b> — {@code /wiki} and {@code /wiki/} redirect 301 to the site root,
 *       which serves the front page in place. {@code /graph} redirects 301 to {@code /page-graph}
 *       (renamed SPA route).</li>
 *   <li><b>SPA forwarding</b> — the route lists are in {@link SpaRoutes} and must match this filter's
 *       mappings in {@code WikiFilters}. {@code /wiki/*} always gets the React app's {@code /index.html} (server-rendered
 *       for the page); the other SPA routes only when the request accepts {@code text/html}, so admin API
 *       endpoints like {@code /admin/content/stats} pass through to their servlets.</li>
 *   <li><b>Static assets</b> — requests containing a file extension (other than
 *       {@code .html}) pass through to Tomcat's default servlet.</li>
 * </ol>
 *
 * <p>All prefix/exact matching is done on the path <em>after</em> stripping the
 * servlet context path. This lets the WAR be deployed either at root
 * ({@code /}) or under a sub-context ({@code /wikantik-it-test-custom}) and
 * still match {@code /wiki/*} correctly. Redirects are also context-aware so
 * browsers land on a URL inside the current context.
 *
 * <p>The React bundle references its own assets with absolute paths
 * ({@code /assets/index-*.js}) because the vite {@code base} is set to
 * {@code "/"}. That works only at root context; under a sub-context the
 * browser would resolve {@code /assets/...} to the host root and miss the
 * WAR entirely. When serving {@code index.html} for a non-root context,
 * {@link SpaShellHtml#rewriteIndexHtml(String, String)} injects the context prefix into
 * asset URLs so the browser fetches them from inside the WAR. It also
 * injects an {@code <script type="importmap">} that remaps {@code /assets/}
 * to the context-prefixed path, so lazy-loaded chunks resolved via
 * {@code import()} at runtime also hit the correct WAR. A
 * {@code vite:preloadError} listener suppresses the CSS-preload 404 that
 * Vite's helper would otherwise throw (Vite prepends {@code /} instead of
 * the context path when constructing {@code <link>} tags at runtime for
 * lazy-chunk CSS deps). Finally, it exposes {@code window.__WIKANTIK_BASE__}
 * so the API client can prepend the same prefix to fetch calls.
 */
public class SpaRoutingFilter implements Filter {

    private static final Logger LOG = LogManager.getLogger( SpaRoutingFilter.class );

    private final SpaEngineAccess access = new SpaEngineAccess();
    private final SpaViewAccess viewAccess = new SpaViewAccess( access );
    private final SpaCacheHeaders cacheHeaders = new SpaCacheHeaders( access );
    private final SpaPageInjector injector = new SpaPageInjector( access );

    @Override
    public void init( final FilterConfig filterConfig ) throws ServletException {
        access.init( filterConfig != null ? filterConfig.getServletContext() : null );
    }

    /** Test seam: inject a resolved engine so unit tests can exercise the
     *  semantic-injection / 404 path without a live servlet container. */
    void setEngineForTest( final Engine e ) {
        access.setEngine( e );
    }

    /** Test seam: fix the analytics settings instead of reading them from the engine properties. */
    void setAnalyticsForTest( final AnalyticsSettings settings ) {
        access.setAnalytics( settings );
    }

    /** The site root and its welcome-file alias, which serve the front page in place. */
    static boolean isReaderRoot( final String path ) {
        return "".equals( path ) || "/".equals( path ) || "/index.html".equals( path );
    }

    /**
     * Whether the SPA shell served for {@code path} is a reader page that carries the analytics tracker. Admin,
     * editor, diff, work and account routes never do.
     */
    static boolean isReaderRoute( final String path ) {
        return isReaderRoot( path )
                || path.startsWith( "/wiki/" ) || "/search".equals( path ) || "/page-graph".equals( path );
    }

    /** The ordered routing decision; this filter supplies the shell-serving actions via {@link SpaRoutes.Host}. */
    private final SpaRoutes routes = new SpaRoutes( new SpaRoutes.Host() {
        @Override
        public void serveShell( final HttpServletRequest req, final HttpServletResponse resp,
                                final String contextPath, final String pageName,
                                final String frontPageName ) throws IOException {
            serveIndexHtml( req, resp, contextPath, pageName, frontPageName );
        }

        @Override
        public void serveSiteRoot( final HttpServletRequest req, final HttpServletResponse resp,
                                   final String contextPath ) throws IOException {
            SpaRoutingFilter.this.serveSiteRoot( req, resp, contextPath );
        }

        @Override
        public String frontPageName() {
            return SpaRoutingFilter.this.frontPageName();
        }
    } );

    @Override
    public void doFilter( final ServletRequest request, final ServletResponse response,
                           final FilterChain chain ) throws IOException, ServletException {
        final HttpServletRequest req = ( HttpServletRequest ) request;
        final HttpServletResponse resp = ( HttpServletResponse ) response;

        // Strip the context path so prefix matching is context-agnostic.
        // For root-context deployments contextPath is "", for subcontexts (like
        // IT test WARs) it's e.g. "/wikantik-it-test-custom". Without this
        // strip, "/wikantik-it-test-custom/wiki/Main".startsWith("/wiki/") is
        // false and every browser navigation falls through to a 404.
        final String contextPath = req.getContextPath() != null ? req.getContextPath() : "";
        final String rawUri = req.getRequestURI();
        final String path = rawUri != null && rawUri.startsWith( contextPath )
            ? rawUri.substring( contextPath.length() )
            : rawUri;

        if ( !routes.route( req, resp, chain, contextPath, path ) ) {
            // Everything else passes through
            chain.doFilter( request, response );
        }
    }

    /**
     * The site root (and {@code /index.html}, which the container's welcome-file handling resolves it to) serves the
     * front page in place, so the root URL carries real content and is canonical.
     */
    private void serveSiteRoot( final HttpServletRequest req, final HttpServletResponse resp,
                                final String contextPath ) throws IOException {
        final Engine eng = access.resolveEngine();
        final String front = eng != null ? eng.getFrontPage() : null;
        // A missing front page still gets the plain shell with a 200 (never a 404 at the site root).
        final boolean frontExists = front != null && !front.isEmpty() && viewAccess.resolvePageForCaching( front ) != null;
        serveIndexHtml( req, resp, contextPath, frontExists ? front : null, front );
    }

    /** The engine's front page name, or {@code null} when the engine is not available. */
    private String frontPageName() {
        final Engine eng = access.resolveEngine();
        return eng != null ? eng.getFrontPage() : null;
    }

    /**
     * Pull the page name out of a {@code /wiki/PageName} path, stripping any
     * query string and URL-decoding the segment. Returns an empty string for
     * {@code /wiki/} so callers can short-circuit safely.
     */
    static String extractPageName( final String wikiPath ) {
        if ( wikiPath == null ) {
            return "";
        }
        int start = "/wiki/".length();
        if ( wikiPath.length() <= start ) {
            return "";
        }
        String rest = wikiPath.substring( start );
        final int slashIdx = rest.indexOf( '/' );
        if ( slashIdx >= 0 ) {
            rest = rest.substring( 0, slashIdx );
        }
        final int queryIdx = rest.indexOf( '?' );
        if ( queryIdx >= 0 ) {
            rest = rest.substring( 0, queryIdx );
        }
        final int hashIdx = rest.indexOf( '#' );
        if ( hashIdx >= 0 ) {
            rest = rest.substring( 0, hashIdx );
        }
        try {
            return URLDecoder.decode( rest, StandardCharsets.UTF_8 );
        } catch ( final IllegalArgumentException ex ) {
            // Client-supplied path; the raw path is the best available answer.
            LOG.debug( "Path '{}' is not valid URL-encoding; using it undecoded: {}", rest, ex.getMessage() );
            return rest;
        }
    }


    /**
     * Read {@code /index.html} from the servlet context, rewrite asset URLs to
     * include the current context path, inject semantic head/body for the
     * requested wiki page (if any), and write the result to the response.
     *
     * @param pageName the wiki page name for {@code /wiki/*} navigations, or
     *                 {@code null} for other SPA routes where no semantic
     *                 rendering is needed
     */
    private void serveIndexHtml( final HttpServletRequest req, final HttpServletResponse resp,
                                  final String contextPath, final String pageName,
                                  final String frontPageName ) throws IOException {
        // The tracker tag is part of the shell this caller gets, so it is part of the validator: a copy cached with
        // the tag must not 304 once analytics is switched off, and vice versa.
        final SpaViewAccess.ViewState view = viewAccess.resolveViewState( req, pageName );
        final String trackerTag = readerRoute( req, contextPath ) ? access.analyticsSettings().trackerTag( contextPath ) : "";
        if ( cacheHeaders.applyCacheValidators( req, resp, view, trackerTag ) ) {
            return;
        }
        final ServletContext ctx = req.getServletContext();
        final String html = SpaShellHtml.readIndexHtml( ctx );
        if ( html == null ) {
            resp.sendError( HttpServletResponse.SC_NOT_FOUND, "index.html not found" );
            return;
        }
        String rewritten = SpaShellHtml.rewriteIndexHtml( access.designSystem() ? SpaShellHtml.withDesignSystem( html ) : html,
                contextPath );
        if ( pageName != null && !pageName.isEmpty() ) {
            if ( view.viewAllowed() ) {
                rewritten = injector.injectSemantic( rewritten, req, resp, pageName, frontPageName, view.viewer() );
            } else {
                // Denied: serve the bare SPA shell with a 404, exactly as for a page
                // that does not exist, so the restricted page's existence — and its
                // body, title, summary and JSON data island — stay hidden. The SPA
                // then renders its own not-found/permission view client-side.
                LOG.info( "SpaRoutingFilter: denying unauthorized server-side render of '{}'", pageName );
                resp.setStatus( HttpServletResponse.SC_NOT_FOUND );
            }
        }
        rewritten = SpaShellHtml.insertBefore( rewritten, rewritten.indexOf( "</head>" ), trackerTag );
        final byte[] bytes = rewritten.getBytes( StandardCharsets.UTF_8 );
        resp.setContentType( "text/html;charset=UTF-8" );
        resp.setCharacterEncoding( "UTF-8" );
        resp.setContentLength( bytes.length );
        resp.getOutputStream().write( bytes );
    }


    private static boolean readerRoute( final HttpServletRequest req, final String contextPath ) {
        final String uri = req.getRequestURI();
        return uri != null && isReaderRoute( uri.startsWith( contextPath ) ? uri.substring( contextPath.length() ) : uri );
    }

    /** See {@link SpaShellHtml#rewriteIndexHtml}. Package-private for direct unit testing. */
    static String rewriteIndexHtml( final String html, final String contextPath ) {
        return SpaShellHtml.rewriteIndexHtml( html, contextPath );
    }

    /** See {@link SpaShellHtml#stripShellTitle}. */
    static String stripShellTitle( final String html ) {
        return SpaShellHtml.stripShellTitle( html );
    }

    /** See {@link SpaShellHtml#stripNoscriptNotice}. */
    static String stripNoscriptNotice( final String html ) {
        return SpaShellHtml.stripNoscriptNotice( html );
    }

    /** See {@link SpaCacheHeaders#etagFor(String, int, long, boolean)}. */
    static String etagFor( final String shellFp, final int version, final long lastModifiedMillis,
                            final boolean viewAllowed ) {
        return SpaCacheHeaders.etagFor( shellFp, version, lastModifiedMillis, viewAllowed );
    }

    /** See {@link SpaCacheHeaders#etagFor(String, int, long, boolean, boolean)}. */
    static String etagFor( final String shellFp, final int version, final long lastModifiedMillis,
                            final boolean viewAllowed, final boolean anonymousAudience ) {
        return SpaCacheHeaders.etagFor( shellFp, version, lastModifiedMillis, viewAllowed, anonymousAudience );
    }

    @Override
    public void destroy() {
    }
}
