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
package com.wikantik.tools;

import com.google.gson.JsonObject;

import com.wikantik.api.core.Engine;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Dispatcher servlet for the OpenAPI tool server. Maps URL paths under {@code /tools}
 * to the individual tool implementations and serves the OpenAPI 3.1 document.
 *
 * <p>The servlet runs behind {@link ToolsAccessFilter} so authentication and rate
 * limiting are already enforced by the time {@code doGet}/{@code doPost} is called.</p>
 */
public class ToolsOpenApiServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    private static final Logger LOG = LogManager.getLogger( ToolsOpenApiServlet.class );

    private static final String PLACEHOLDER_SPEC = """
        {
          "openapi": "3.1.0",
          "info": {
            "title": "Wikantik Tool Server",
            "version": "0.1.0-skeleton",
            "description": "Tool server is not fully initialized — engine unavailable."
          },
          "paths": {}
        }
        """;

    @SuppressWarnings( "PMD.UnusedPrivateField" ) // Held as liveness signal; servlet rejects requests when engine is null via the null-check tools below.
    private final transient Engine engine;
    private final transient ToolsConfig config;
    private final transient ToolsMetrics metrics;
    private final transient SearchWikiTool searchTool;
    private final transient GetPageTool getPageTool;

    public ToolsOpenApiServlet() {
        this( null, null, null );
    }

    public ToolsOpenApiServlet( final Engine engine, final ToolsConfig config,
                                final ToolsMetrics metrics ) {
        this.engine = engine;
        this.config = config;
        this.metrics = metrics != null ? metrics : new ToolsMetrics();
        this.searchTool = engine != null && config != null ? new SearchWikiTool( engine, config ) : null;
        this.getPageTool = engine != null && config != null ? new GetPageTool( engine, config ) : null;
    }

    /**
     * Package-visible injection constructor used by unit tests that need to swap
     * in tool-specific stubs (e.g. a {@link GetPageTool} that raises
     * {@link PageAccessDeniedException} to exercise the 403 path) without standing
     * up a real engine.
     */
    ToolsOpenApiServlet( final ToolsConfig config, final ToolsMetrics metrics,
                         final SearchWikiTool searchTool, final GetPageTool getPageTool ) {
        this.engine = null;
        this.config = config;
        this.metrics = metrics != null ? metrics : new ToolsMetrics();
        this.searchTool = searchTool;
        this.getPageTool = getPageTool;
    }

    /** Number of tools this servlet serves ({@code search_wiki}, {@code get_page}); zero for the placeholder. */
    int toolCount() {
        return ( searchTool != null ? 1 : 0 ) + ( getPageTool != null ? 1 : 0 );
    }

    @Override
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final String path = req.getPathInfo();
        if ( path == null || "/".equals( path ) || "/openapi.json".equals( path ) ) {
            serveOpenApi( req, resp );
            return;
        }
        if ( path.startsWith( "/page/" ) ) {
            handleGetPage( path, req, resp );
            return;
        }
        ToolsHttp.writeNotImplemented( resp );
    }

    @Override
    protected void doPost( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final String path = req.getPathInfo();
        if ( path == null ) {
            ToolsHttp.writeNotImplemented( resp );
            return;
        }
        if ( "/search_wiki".equals( path ) ) {
            handleSearch( req, resp );
            return;
        }
        ToolsHttp.writeNotImplemented( resp );
    }

    private void serveOpenApi( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        resp.setStatus( HttpServletResponse.SC_OK );
        resp.setContentType( "application/json" );
        if ( config == null ) {
            resp.getWriter().write( PLACEHOLDER_SPEC );
            return;
        }
        resp.getWriter().write( OpenApiDocument.render( req, config ) );
        metrics.recordOpenapiServed();
    }

    private void handleSearch( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        if ( searchTool == null ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Tool server not initialized (engine unavailable)" );
            return;
        }
        final JsonObject body = ToolsHttp.readJsonBody( req );
        final com.google.gson.JsonElement queryEl = body == null ? null : body.get( "query" );
        if ( queryEl != null && !queryEl.isJsonNull()
                && !( queryEl.isJsonPrimitive() && queryEl.getAsJsonPrimitive().isString() ) ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST, "Field 'query' must be a string" );
            return;
        }
        final String query = queryEl == null || queryEl.isJsonNull() ? null : queryEl.getAsString();
        if ( query == null || query.isBlank() ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST, "Field 'query' is required" );
            return;
        }
        final com.google.gson.JsonElement maxEl = body.get( "maxResults" );
        int maxResults = 0;
        if ( maxEl != null && !maxEl.isJsonNull() ) {
            // A numeric string ("5") was always accepted (Gson parses it); anything else non-numeric is a 400.
            double d;
            try {
                d = maxEl.isJsonPrimitive() ? maxEl.getAsDouble() : Double.NaN;
            } catch ( final NumberFormatException e ) {
                d = Double.NaN;
            }
            if ( !maxEl.isJsonPrimitive() || maxEl.getAsJsonPrimitive().isBoolean() || Double.isNaN( d ) ) {
                ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST,
                        "Field 'maxResults' must be a number" );
                return;
            }
            // getAsInt() wraps past 2^31 (4294967298 -> 2); saturate so an out-of-range value stays out of range.
            maxResults = Double.isNaN( d ) ? 0 : d >= Integer.MAX_VALUE ? Integer.MAX_VALUE
                    : d <= Integer.MIN_VALUE ? Integer.MIN_VALUE : ( int ) d;
        }

        try {
            final Map< String, Object > result = searchTool.execute( query, maxResults, req );
            final Object results = result.get( "results" );
            final int count = results instanceof java.util.List< ? > list ? list.size() : 0;
            metrics.recordSearchSuccess( count );
            ToolsHttp.writeJson( resp, HttpServletResponse.SC_OK, result );
        } catch ( final Exception e ) {
            metrics.recordSearchError();
            LOG.warn( "search_wiki failed for '{}': {}", query, e.getMessage() );
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "search failed: " + e.getMessage() );
        }
    }

    private void handleGetPage( final String path, final HttpServletRequest req, final HttpServletResponse resp )
            throws IOException {
        if ( getPageTool == null ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Tool server not initialized (engine unavailable)" );
            return;
        }
        final String rawName = path.substring( "/page/".length() );
        if ( rawName.isBlank() ) {
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_BAD_REQUEST, "Page name is required" );
            return;
        }
        final String pageName = URLDecoder.decode( rawName, StandardCharsets.UTF_8 );
        final int maxChars = ToolsHttp.parseIntParam( req.getParameter( "maxChars" ) );

        try {
            final Map< String, Object > result = getPageTool.execute( pageName, maxChars, req );
            if ( result == null ) {
                metrics.recordGetPageNotFound();
                ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_NOT_FOUND, "Page not found: " + pageName );
                return;
            }
            final boolean truncated = Boolean.TRUE.equals( result.get( "truncated" ) );
            metrics.recordGetPageSuccess( truncated );
            ToolsHttp.writeJson( resp, HttpServletResponse.SC_OK, result );
        } catch ( final PageAccessDeniedException e ) {
            metrics.recordGetPageForbidden();
            LOG.warn( "get_page denied for '{}': ACL check failed", e.getMessage() );
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_FORBIDDEN, "Access denied: " + e.getMessage() );
        } catch ( final Exception e ) {
            metrics.recordGetPageError();
            LOG.warn( "get_page failed for '{}': {}", pageName, e.getMessage() );
            ToolsHttp.writeJsonError( resp, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "get_page failed: " + e.getMessage() );
        }
    }
}
