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
import com.wikantik.api.managers.ReferenceManager;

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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * REST controller for page backlinks (referrers).
 * <p>
 * Mapped to {@code /api/backlinks/*}. Handles:
 * <ul>
 *   <li>{@code GET /api/backlinks/PageName} - List pages that link to this page</li>
 * </ul>
 */
@RestController
@RequestMapping( "/api/backlinks/**" )
public class BacklinksResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( BacklinksResource.class );

    public BacklinksResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        // Accept either path-style (/api/backlinks/X) or query-string (/api/backlinks?page=X).
        // The path form is the primary documented surface; the query form mirrors the
        // ?page= shape used by older clients and matches what curl users expect.
        String pageName = extractPathParam( request );
        if ( pageName == null || pageName.isEmpty() ) {
            pageName = request.getParameter( "page" );
        }
        if ( pageName == null || pageName.isEmpty() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST,
                    "Page name is required (use /api/backlinks/{name} or ?page={name})" );
            return;
        }

        LOG.debug( "GET backlinks: {}", pageName );

        // Authorization: the link graph of a restricted page is itself sensitive — deny
        // enumeration of backlinks for a page the caller is not permitted to view.
        // A page a private cluster hides is answered as a missing one is: with the viewable pages that link to the
        // name, each of which shows the link itself.
        if ( !isHiddenAsMissing( request, pageName ) && !checkPagePermission( request, response, pageName, "view" ) ) {
            return;
        }

        final ReferenceManager refManager = getSubsystems().page().referenceManager();

        final Set< String > referrers = refManager.findReferrers( pageName );

        // Drop referrers the caller cannot view, so a public target never discloses the
        // names of ACL-restricted pages that link to it.
        final Set< String > viewable = filterViewable( request,
                referrers == null ? List.of() : referrers );
        final List< String > backlinks = referrers == null
                ? List.of()
                : referrers.stream().filter( viewable::contains ).sorted().toList();

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "name", pageName );
        result.put( "backlinks", backlinks );
        result.put( "count", backlinks.size() );

        sendJson( response, result );
    }

}
