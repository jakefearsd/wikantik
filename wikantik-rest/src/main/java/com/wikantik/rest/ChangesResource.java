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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.util.BaseUrlResolver;
import java.util.Locale;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * REST controller for the changes feed used by OpenWebUI's sync script and other
 * indexing pipelines.
 *
 * <p>Mapped to <code>/api/changes</code>. Handles:
 * <ul>
 *   <li><code>GET /api/changes</code> &mdash; list all recently changed pages (full export)</li>
 *   <li><code>GET /api/changes?since=2026-04-11T00:00:00Z</code> &mdash; pages modified after the timestamp</li>
 * </ul>
 */
@RestController
@RequestMapping( "/api/changes" )
public class ChangesResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( ChangesResource.class );

    /**
     * Local Gson that preserves null fields so the {@code since} key is always
     * present in the response (even on a full export where the client did not
     * supply a {@code since} parameter).
     */
    private static final Gson NULL_SAFE_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .registerTypeAdapter( Date.class, UTC_ISO_DATE_SERIALIZER )
            .serializeNulls()
            .create();

    public ChangesResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        try {
            Date since = null;
            final String sinceParam = request.getParameter( "since" );
            if ( sinceParam != null && !sinceParam.isBlank() ) {
                try {
                    since = parseIso8601( sinceParam );
                } catch ( final ParseException e ) {
                    LOG.warn( "Rejected /api/changes request with invalid 'since' parameter: {}", sinceParam );
                    sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                            "Invalid 'since' parameter '" + sinceParam
                            + "' — expected ISO 8601, e.g. 2026-05-01T00:00:00Z." );
                    return;
                }
            }

            final Engine engine = getEngine();
            final PageManager pm = getSubsystems().page().pages();

            final Set< Page > pages = ( since != null )
                    ? pm.getRecentChanges( since )
                    : pm.getRecentChanges();

            // The feed is public, not unfiltered: a page the caller may not view (its own ACL, or a private
            // cluster) is neither named nor dated here.
            final Set< String > viewable = filterViewable( request, pages.stream().map( Page::getName ).toList() );

            final String baseUrl = BaseUrlResolver.resolve( engine, request, null );

            final List< Map< String, Object > > out = new ArrayList<>( pages.size() );
            for ( final Page p : pages ) {
                if ( shouldSkipStale( p, since ) || !viewable.contains( p.getName() ) ) {
                    continue;
                }
                final Map< String, Object > entry = new LinkedHashMap<>();
                entry.put( "slug", p.getName() );
                entry.put( "modified_at", p.getLastModified() );
                entry.put( "url", baseUrl + "/wiki/" + encodePathSegment( p.getName() ) );
                out.add( entry );
            }

            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "since", since );
            result.put( "generated_at", new Date() );
            result.put( "pages", out );

            LOG.debug( "GET /api/changes since={} returned {} pages", since, out.size() );
            response.setContentType( "application/json" );
            response.setCharacterEncoding( "UTF-8" );
            response.getWriter().write( NULL_SAFE_GSON.toJson( result ) );
        } catch ( final RuntimeException e ) {
            LOG.error( "Error handling /api/changes: {}", e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Internal error" );
        }
    }

    /**
     * Percent-encodes a page name for use in a URL path segment. Uses
     * form-encoding then rewrites {@code +} to {@code %20} because
     * {@code +} means literal plus in a path segment, not a space.
     */
    static String encodePathSegment( final String name ) {
        return URLEncoder.encode( name, StandardCharsets.UTF_8 )
                .replace( "+", "%20" );
    }

    /**
     * Belt-and-braces filter for {@code since} &mdash; some {@link PageManager}
     * implementations may ignore the timestamp argument, so we re-check
     * here. A page with a null {@code lastModified} is kept (we have no
     * basis to drop it).
     */
    static boolean shouldSkipStale( final Page page, final Date since ) {
        if ( since == null ) return false;
        final Date lastMod = page.getLastModified();
        return lastMod != null && lastMod.before( since );
    }

    private static final java.util.regex.Pattern STRICT_ISO = java.util.regex.Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}(?:T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2}))?" );

    /**
     * Parses an ISO 8601 datetime. Accepts {@code yyyy-MM-dd'T'HH:mm:ss'Z'},
     * the same with milliseconds, a timezone offset form, or a bare
     * {@code yyyy-MM-dd} date. All parse attempts run in UTC.
     */
    static Date parseIso8601( final String s ) throws ParseException {
        // SimpleDateFormat reads "2026-1-1", "26-01-01" and "02026-01-01" happily; fix the field widths first.
        if ( s == null || !STRICT_ISO.matcher( s ).matches() ) {
            throw new ParseException( String.valueOf( s ), 0 );
        }
        if ( s.indexOf( '.' ) >= 0 ) {
            // Fractions of 1-9 digits (Instant.now(), Python isoformat): read exactly, not as SSS milliseconds.
            try {
                return Date.from( java.time.OffsetDateTime.parse( s ).toInstant() );
            } catch ( final java.time.format.DateTimeParseException e ) {
                throw new ParseException( s, Math.max( 0, e.getErrorIndex() ) );
            }
        }
        final String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd"
        };
        ParseException last = null;
        for ( final String p : patterns ) {
            final SimpleDateFormat f = new SimpleDateFormat( p, Locale.ROOT );
            f.setTimeZone( TimeZone.getTimeZone( "UTC" ) );
            f.setLenient( false );
            // parse( String ) stops at the first character it cannot use and succeeds on the prefix: "2026-04-11T99:00:00Z"
            // would read as the date alone. The whole text must be the date.
            final java.text.ParsePosition at = new java.text.ParsePosition( 0 );
            final Date parsed = f.parse( s, at );
            if ( parsed != null && at.getIndex() == s.length() ) {
                return parsed;
            }
            last = new ParseException( s, Math.max( at.getErrorIndex(), at.getIndex() ) );
        }
        throw last == null ? new ParseException( s, 0 ) : last;
    }
}
