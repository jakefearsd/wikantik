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
import com.wikantik.featured.FeaturedPage;
import com.wikantik.featured.FeaturedSelection;
import com.wikantik.featured.FeaturedWiringHelper;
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

/**
 * Public {@code GET /api/featured?max=N}: the current Featured selection. Never fails because of the selection: no
 * service, or a failing one, is an empty list.
 */
@RestController
@RequestMapping( "/api/featured" )
public class FeaturedResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( FeaturedResource.class );

    public FeaturedResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        final FeaturedSelection service = FeaturedWiringHelper.serviceOf( getEngine() );
        List< FeaturedPage > pages = List.of();
        if ( service != null ) {
            try {
                final String etag = "W/\"f-" + service.fingerprint() + "\"";
                if ( etag.equals( request.getHeader( "If-None-Match" ) ) ) {
                    response.setHeader( "ETag", etag );
                    response.setHeader( "Cache-Control", "public, no-cache" );
                    response.setStatus( HttpServletResponse.SC_NOT_MODIFIED );
                    return;
                }
                pages = service.select( parseMax( request.getParameter( "max" ) ) );
                response.setHeader( "ETag", etag );
                response.setHeader( "Cache-Control", "public, no-cache" );
            } catch ( final RuntimeException e ) {
                LOG.warn( "GET /api/featured: selection failed, answering an empty list: {}", e.getMessage(), e );
                pages = List.of();
            }
        }
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "pages", FeaturedJson.pages( pages ) );
        out.put( "count", pages.size() );
        sendJson( response, out );
    }

    private static int parseMax( final String raw ) {
        if ( raw == null || raw.isBlank() ) {
            return FeaturedSelection.DEFAULT_MAX;
        }
        try {
            final int n = Integer.parseInt( raw.trim() );
            return n < 1 ? FeaturedSelection.DEFAULT_MAX : Math.min( FeaturedSelection.MAX_CAP, n );
        } catch ( final NumberFormatException e ) {
            LOG.debug( "GET /api/featured: max='{}' is not a number; using the default", raw );
            return FeaturedSelection.DEFAULT_MAX;
        }
    }
}
