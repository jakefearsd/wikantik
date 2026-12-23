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
package com.wikantik.content;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSerializer;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import com.wikantik.WikiContext;
import com.wikantik.api.spi.Wiki;
import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.http.mvc.HttpController;

import java.io.IOException;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * REST controller for retrieving recent articles as JSON.
 *
 * <p>Endpoint: {@code GET /api/recent-articles}
 *
 * <p>Query parameters:
 * <ul>
 *   <li>{@code count} - Maximum number of articles to return (default: 10, max: 100)</li>
 *   <li>{@code since} - Number of days to look back (default: 30, at most 3650; larger is a 400)</li>
 *   <li>{@code excerpt} - Include excerpts: true/false (default: true)</li>
 *   <li>{@code excerptLength} - Maximum excerpt length (default: 200, clamped to 2000)</li>
 *   <li>{@code exclude} - Regex pattern for pages to exclude</li>
 *   <li>{@code include} - Regex pattern for pages to include (only matching pages returned)</li>
 * </ul>
 *
 * <p>Response format (JSON):
 * <pre>{@code
 * {
 *   "articles": [
 *     {
 *       "name": "PageName",
 *       "title": "Page Title",
 *       "author": "Jane Doe",
 *       "lastModified": "2025-12-08T14:30:00Z",
 *       "excerpt": "First paragraph of content...",
 *       "changeNote": "Updated section X",
 *       "version": 5,
 *       "url": "/wiki/PageName",
 *       "size": 1234
 *     }
 *   ],
 *   "returned": 10,
 *   "query": {
 *     "count": 10,
 *     "sinceDays": 30,
 *     "includeExcerpt": true,
 *     "excerptLength": 200
 *   }
 * }
 * }</pre>
 *
 * @since 3.0.7
 */
@RestController
@RequestMapping( "/api/recent-articles" )
public class RecentArticlesServlet extends HttpController {

    private static final Logger LOG = LogManager.getLogger( RecentArticlesServlet.class );

    private static final int MAX_COUNT = 100;
    /** Ten years: a larger {@code since} is almost certainly a date ({@code 20260101}) mistaken for a day count. */
    private static final int MAX_SINCE_DAYS = 3650;
    private static final int MAX_EXCERPT_LENGTH = 2000;

    private final Engine engine;
    private final Gson gson;

    public RecentArticlesServlet( final Engine engine ) {
        this.engine = engine;

        // Configure Gson with ISO 8601 date format. setDateFormat alone uses the JVM
        // default timezone — register a UTC-explicit serializer so the literal 'Z'
        // suffix matches the digits.
        final JsonSerializer< Date > utcDate = ( src, typeOfSrc, context ) -> {
            if ( src == null ) {
                return null;
            }
            final SimpleDateFormat fmt = new SimpleDateFormat( "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT );
            fmt.setTimeZone( TimeZone.getTimeZone( "UTC" ) );
            return new JsonPrimitive( fmt.format( src ) );
        };
        gson = new GsonBuilder()
            .registerTypeAdapter( Date.class, utcDate )
            .setPrettyPrinting()
            .create();

        LOG.info( "RecentArticlesServlet initialized" );
    }

    /**
     * {@inheritDoc}
     */
    @SuppressWarnings( "PMD.CloseResource" ) // PrintWriter from HttpServletResponse is container-managed; closing it is harmful.
    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        response.setContentType( "application/json" );
        response.setCharacterEncoding( "UTF-8" );

        // CORS headers for SPA support
        response.setHeader( "Access-Control-Allow-Origin", "*" );
        response.setHeader( "Access-Control-Allow-Methods", "GET, OPTIONS" );
        response.setHeader( "Access-Control-Allow-Headers", "Content-Type" );

        // Cache control - allow caching for 60 seconds
        response.setHeader( "Cache-Control", "public, max-age=60" );

        try {
            final RecentArticlesQuery query = parseQuery( request );
            final Context context = createContext( request );

            final RecentArticlesManager manager = CoreSubsystemBridge.fromLegacyEngine( engine ).recentArticlesManager();
            if ( manager == null ) {
                sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                           "RecentArticlesManager not available" );
                return;
            }

            final List<ArticleSummary> articles = manager.getRecentArticles( context, query );

            // Build response
            final Map<String, Object> result = new HashMap<>();
            result.put( "articles", articles );
            result.put( "returned", articles.size() );
            result.put( "query", buildQueryInfo( query ) );

            final PrintWriter out = response.getWriter();
            out.print( gson.toJson( result ) );
            out.flush();

        } catch ( final IllegalArgumentException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() );
        } catch ( final Exception e ) {
            LOG.error( "Error processing recent articles request", e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Internal server error" );
        }
    }

    /**
     * {@inheritDoc}
     */
    @RequestMapping( method = RequestMethod.OPTIONS )
    protected void doOptions( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        // Handle CORS preflight
        response.setHeader( "Access-Control-Allow-Origin", "*" );
        response.setHeader( "Access-Control-Allow-Methods", "GET, OPTIONS" );
        response.setHeader( "Access-Control-Allow-Headers", "Content-Type" );
        response.setStatus( HttpServletResponse.SC_OK );
    }

    /**
     * Parses query parameters from the request.
     */
    private RecentArticlesQuery parseQuery( final HttpServletRequest request ) {
        final RecentArticlesQuery query = new RecentArticlesQuery();

        parsePositiveInt( request, "count" ).ifPresent( v -> query.count( Math.min( v, MAX_COUNT ) ) );
        // Accept both 'since' (documented) and 'sinceDays' (matches the response JSON
        // key, which callers commonly mirror back). 'sinceDays' wins if both are set.
        parsePositiveInt( request, "since" ).ifPresent( v -> query.sinceDays( checkedDays( "since", v ) ) );
        parsePositiveInt( request, "sinceDays" ).ifPresent( v -> query.sinceDays( checkedDays( "sinceDays", v ) ) );
        parsePositiveInt( request, "excerptLength" )
                .ifPresent( v -> query.excerptLength( Math.min( v, MAX_EXCERPT_LENGTH ) ) );

        final String excerptParam = request.getParameter( "excerpt" );
        if ( excerptParam != null ) {
            query.includeExcerpt( Boolean.parseBoolean( excerptParam ) );
        }

        final String excludeParam = request.getParameter( "exclude" );
        if ( excludeParam != null && !excludeParam.isEmpty() ) {
            query.excludePattern( excludeParam );
        }

        final String includeParam = request.getParameter( "include" );
        if ( includeParam != null && !includeParam.isEmpty() ) {
            query.includePattern( includeParam );
        }

        return query;
    }

    private static int checkedDays( final String name, final int days ) {
        if ( days > MAX_SINCE_DAYS ) {
            throw new IllegalArgumentException( name + " is a number of days, at most " + MAX_SINCE_DAYS );
        }
        return days;
    }

    /**
     * Parses a required-positive integer parameter from the request.
     * Returns empty if the parameter is absent; throws on invalid values.
     */
    private static java.util.OptionalInt parsePositiveInt( final HttpServletRequest request,
                                                            final String name ) {
        final String raw = request.getParameter( name );
        if ( raw == null ) {
            return java.util.OptionalInt.empty();
        }
        try {
            final int value = Integer.parseInt( raw );
            if ( value <= 0 ) {
                throw new IllegalArgumentException( name + " must be positive" );
            }
            return java.util.OptionalInt.of( value );
        } catch ( final NumberFormatException e ) {
            throw new IllegalArgumentException( "Invalid " + name + " parameter: " + raw, e );
        }
    }

    /**
     * Creates a WikiContext for the request.
     */
    private Context createContext( final HttpServletRequest request ) {
        return Wiki.context().create( engine, request, WikiContext.VIEW );
    }

    /**
     * Builds query info for the response.
     */
    private Map<String, Object> buildQueryInfo( final RecentArticlesQuery query ) {
        final Map<String, Object> info = new HashMap<>();
        info.put( "count", query.getCount() );
        info.put( "sinceDays", query.getSinceDays() );
        info.put( "includeExcerpt", query.isIncludeExcerpt() );
        info.put( "excerptLength", query.getExcerptLength() );
        if ( query.getExcludePattern() != null ) {
            info.put( "excludePattern", query.getExcludePattern() );
        }
        if ( query.getIncludePattern() != null ) {
            info.put( "includePattern", query.getIncludePattern() );
        }
        return info;
    }

    /**
     * Sends an error response as JSON.
     */
    @SuppressWarnings( "PMD.CloseResource" ) // PrintWriter from HttpServletResponse is container-managed; closing it is harmful.
    private void sendError( final HttpServletResponse response, final int status, final String message )
            throws IOException {
        response.setStatus( status );
        final Map<String, Object> error = new HashMap<>();
        error.put( "error", true );
        error.put( "status", status );
        error.put( "message", message );

        final PrintWriter out = response.getWriter();
        out.print( gson.toJson( error ) );
        out.flush();
    }
}
