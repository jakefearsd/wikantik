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

import com.google.gson.JsonObject;
import com.wikantik.api.core.Engine;
import com.wikantik.featured.CurationUpdate;
import com.wikantik.featured.FeaturedSelection;
import com.wikantik.featured.FeaturedWiringHelper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Admin {@code GET/PUT /admin/featured}: read and change the Featured curation. Authorization is
 * {@link AdminAuthFilter}'s (area {@code featured}, which nobody holds, so AllPermission).
 */
@RestController
@RequestMapping( "/admin/featured" )
public class AdminFeaturedResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminFeaturedResource.class );

    public AdminFeaturedResource( final Engine engine ) {
        super( engine );
    }

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        final FeaturedSelection service = service( response );
        if ( service == null ) {
            return;
        }
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "config", FeaturedJson.config( service.config() ) );
        out.put( "selection", FeaturedJson.pages( service.select( FeaturedSelection.MAX_CAP ) ) );
        sendJson( response, out );
    }

    @PutMapping
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        final FeaturedSelection service = service( response );
        if ( service == null ) {
            return;
        }
        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) {
            return;
        }
        final FeaturedSelection.UpdateResult result;
        try {
            final CurationUpdate update = FeaturedJson.update( body, service );
            result = service.update( update, RestAuditSupport.currentLogin( getEngine(), request ), "rest" );
        } catch ( final IllegalArgumentException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, e.getMessage() );
            return;
        } catch ( final RuntimeException e ) {
            LOG.warn( "PUT /admin/featured failed: {}", e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Failed to update featured pages" );
            return;
        }
        final Map< String, Object > out = new LinkedHashMap<>();
        out.put( "config", FeaturedJson.config( result.config() ) );
        out.put( "warnings", result.warnings() );
        out.put( "selection", FeaturedJson.pages( service.select( FeaturedSelection.MAX_CAP ) ) );
        sendJson( response, out );
    }

    private FeaturedSelection service( final HttpServletResponse response ) throws IOException {
        final FeaturedSelection service = FeaturedWiringHelper.serviceOf( getEngine() );
        if ( service == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "featured pages unavailable" );
        }
        return service;
    }
}
