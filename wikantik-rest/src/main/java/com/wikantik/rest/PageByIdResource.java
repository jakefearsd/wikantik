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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.wikantik.api.core.Engine;
import com.wikantik.api.pagegraph.PageDescriptor;
import com.wikantik.api.pagegraph.StructuralIndexService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Optional;

/**
 * {@code GET /api/pages/by-id/{canonical_id}} — resolves a canonical_id to the
 * page descriptor. Callers that want the full body should follow up with
 * {@code GET /api/pages/{slug}} using the returned {@code slug}.
 */
@RestController
@RequestMapping( "/api/pages/by-id/**" )
public class PageByIdResource extends RestServletBase {

    public PageByIdResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final String pathInfo = Optional.ofNullable( req.getPathInfo() ).orElse( "" );
        if ( pathInfo.length() < 2 ) {
            resp.setStatus( 400 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"canonical_id required in path\"}" );
            return;
        }
        final String canonicalId = pathInfo.substring( 1 );

        final StructuralIndexService svc = getSubsystems().pageGraph().structuralIndexService();
        if ( svc == null ) {
            resp.setStatus( 503 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"structural index unavailable\"}" );
            return;
        }

        final Optional< PageDescriptor > found = svc.getByCanonicalId( canonicalId );
        // Hide a restricted page's existence: a non-viewable canonical_id is
        // indistinguishable from a missing one (both 404). This endpoint is public,
        // and a descriptor leaks title/cluster/tags/summary of the restricted page.
        if ( found.isEmpty()
                || filterViewable( req, java.util.List.of( found.get().slug() ) ).isEmpty() ) {
            resp.setStatus( 404 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( RestJson.errorBody( "no page for canonical_id " + canonicalId ) );
            return;
        }

        final PageDescriptor p = found.get();
        final JsonObject data = new JsonObject();
        data.addProperty( "id",      p.canonicalId() );
        data.addProperty( "slug",    p.slug() );
        data.addProperty( "title",   p.title() );
        data.addProperty( "type",    p.type().asFrontmatterValue() );
        if ( p.cluster() != null ) data.addProperty( "cluster", p.cluster() );
        if ( p.summary() != null ) data.addProperty( "summary", p.summary() );
        if ( p.updated() != null ) data.addProperty( "updated", p.updated().toString() );
        final JsonArray tags = new JsonArray();
        p.tags().forEach( tags::add );
        data.add( "tags", tags );
        RestApprovals.describe( this, java.util.List.of( data ) );

        final JsonObject envelope = new JsonObject();
        envelope.add( "data", data );
        resp.setContentType( "application/json; charset=UTF-8" );
        resp.setStatus( 200 );
        resp.getWriter().write( GSON.toJson( envelope ) );
    }
}
