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
import com.wikantik.api.pagegraph.StructuralConflict;
import com.wikantik.api.pagegraph.StructuralIndexService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

/**
 * {@code GET /admin/page-graph/conflicts} — admin-only listing of pages the
 * structural-index rebuild flagged as needing attention. The structural-spine
 * Phase 4 enforcement filter prevents new pages from joining this list, but
 * existing rows surface here until an author resolves them.
 */
@RestController
@RequestMapping( "/admin/page-graph/conflicts" )
public class AdminStructuralConflictsResource extends RestServletBase {

    public AdminStructuralConflictsResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest req, final HttpServletResponse resp ) throws IOException {
        final StructuralIndexService svc = getSubsystems().pageGraph().structuralIndexService();
        if ( svc == null ) {
            resp.setStatus( 503 );
            resp.setContentType( "application/json; charset=UTF-8" );
            resp.getWriter().write( "{\"error\":\"structural index unavailable\"}" );
            return;
        }
        final List< StructuralConflict > conflicts = svc.conflicts();
        final String kindFilter = req.getParameter( "kind" );

        final JsonArray arr = new JsonArray();
        int missingIds = 0;
        for ( final StructuralConflict c : conflicts ) {
            if ( kindFilter != null && !kindFilter.isBlank()
                    && !c.kind().name().equalsIgnoreCase( kindFilter ) ) {
                continue;
            }
            // Cluster conflicts are listed and counted below, but have no counter of their own.
            if ( c.kind() == StructuralConflict.Kind.MISSING_CANONICAL_ID ) {
                missingIds++;
            }
            final JsonObject o = new JsonObject();
            o.addProperty( "slug", c.slug() );
            if ( c.canonicalId() != null ) {
                o.addProperty( "canonical_id", c.canonicalId() );
            }
            o.addProperty( "kind", c.kind().name() );
            o.addProperty( "detail", c.detail() );
            arr.add( o );
        }

        final JsonObject data = new JsonObject();
        data.add( "conflicts", arr );
        data.addProperty( "count", arr.size() );
        data.addProperty( "missing_canonical_id_count", missingIds );

        final JsonObject envelope = new JsonObject();
        envelope.add( "data", data );
        resp.setContentType( "application/json; charset=UTF-8" );
        resp.setStatus( 200 );
        resp.getWriter().write( GSON.toJson( envelope ) );
    }
}
