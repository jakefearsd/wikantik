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

import com.wikantik.api.core.Context;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.diff.DifferenceManager;
import com.wikantik.auth.acl.AclDirectiveText;
import com.wikantik.parser.markdown.ReaderText;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * REST controller for page version diffs.
 * <p>
 * Mapped to {@code /api/diff/*}. Handles:
 * <ul>
 *   <li>{@code GET /api/diff/PageName?from=1&to=3} - Diff between two versions</li>
 * </ul>
 * Needs {@code view} on the page (an unknown page is 404 before that check). Rule directives and
 * {@code %%comments%%} show only to a caller who may {@code edit}. {@code from} and {@code to} are required
 * integers (400); any failure while diffing is a 500.
 */
@RestController
@RequestMapping( "/api/diff/**" )
public class DiffResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( DiffResource.class );

    public DiffResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String pageName = extractPathParam( request );
        if ( pageName == null || pageName.isEmpty() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Page name is required" );
            return;
        }

        final String fromParam = request.getParameter( "from" );
        final String toParam = request.getParameter( "to" );

        if ( fromParam == null || toParam == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Both 'from' and 'to' version parameters are required" );
            return;
        }

        final int fromVersion;
        final int toVersion;
        try {
            fromVersion = Integer.parseInt( fromParam );
            toVersion = Integer.parseInt( toParam );
        } catch ( final NumberFormatException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Version parameters must be integers" );
            return;
        }

        LOG.debug( "GET diff: {} from={} to={}", pageName, fromVersion, toVersion );

        final Engine engine = getEngine();
        final PageManager pm = getSubsystems().page().pages();

        final Page page = pm.getPage( pageName );
        if ( page == null || isHiddenAsMissing( request, pageName ) ) {
            sendNotFound( response, "Page not found: " + pageName );
            return;
        }

        // Authorization: a diff exposes the full raw wiki text of each version, so it must
        // honour the page's view ACL. Without this an anonymous caller could read the body
        // of an [{ALLOW view ...}]-restricted page via /api/diff.
        if ( !checkPagePermission( request, response, pageName, "view" ) ) {
            return;
        }

        try {
            // Access-rule directives name people by login, and %%comments%% are hidden from readers: a diff is view-gated,
            // so only someone who may edit the page sees either in it (spec 1.11a's per-caller seam).
            final boolean canEdit = hasPagePermission( request, pageName, "edit" );
            final String fromText = ReaderText.forViewer( canEdit,
                    AclDirectiveText.forViewer( canEdit, pm.getPureText( pageName, fromVersion ) ) );
            final String toText = ReaderText.forViewer( canEdit,
                    AclDirectiveText.forViewer( canEdit, pm.getPureText( pageName, toVersion ) ) );

            // D31: structured diff format. The legacy DifferenceManager renders an HTML
            // table which is hostile to JSON consumers. Default to the structured form;
            // accept ?format=html to retain backwards compatibility for the React UI.
            final String format = request.getParameter( "format" );
            final boolean htmlFormat = "html".equalsIgnoreCase( format );

            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "page", pageName );
            result.put( "from", fromVersion );
            result.put( "to", toVersion );

            if ( htmlFormat ) {
                final Context context = Wiki.context().create( engine, page );
                final DifferenceManager diffManager = getSubsystems().rendering().differenceManager();
                final String diff = diffManager.makeDiff( context, fromText, toText );
                result.put( "format", "html" );
                result.put( "diff", diff );
            } else {
                // Default: line-level structured diff. Returns added (new lines) and
                // removed (old lines) plus a unified-diff-style "hunks" array for clients
                // that want positions.
                result.put( "format", "structured" );
                result.putAll( computeStructuredDiff( fromText, toText ) );
            }

            sendJson( response, result );

        } catch ( final Exception e ) {
            LOG.error( "Error computing diff for {}: {}", pageName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error computing diff; see server log" );
        }
    }

    /**
     * D31: produces a JSON-friendly structured diff: line-level lists of added and
     * removed strings. This is intentionally simple — it does not compute longest
     * common subsequence; it merely surfaces lines that exist on one side but not
     * the other. Clients that need richer position information can fall back to
     * {@code ?format=html}.
     */
    static Map< String, Object > computeStructuredDiff( final String fromText, final String toText ) {
        final java.util.List< String > fromLines = fromText == null
                ? java.util.List.of() : java.util.Arrays.asList( fromText.split( "\\R", -1 ) );
        final java.util.List< String > toLines = toText == null
                ? java.util.List.of() : java.util.Arrays.asList( toText.split( "\\R", -1 ) );

        final java.util.Set< String > fromSet = new java.util.LinkedHashSet<>( fromLines );
        final java.util.Set< String > toSet = new java.util.LinkedHashSet<>( toLines );

        final java.util.List< String > added = new java.util.ArrayList<>();
        for ( final String line : toLines ) {
            if ( !fromSet.contains( line ) ) {
                added.add( line );
            }
        }
        final java.util.List< String > removed = new java.util.ArrayList<>();
        for ( final String line : fromLines ) {
            if ( !toSet.contains( line ) ) {
                removed.add( line );
            }
        }
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "added", added );
        out.put( "removed", removed );
        return out;
    }

}
