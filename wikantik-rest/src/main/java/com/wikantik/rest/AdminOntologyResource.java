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

import java.io.IOException;
import java.util.Map;

import com.wikantik.api.core.Engine;
import com.wikantik.ontology.runtime.OntologyRebuildCoordinator;
import com.wikantik.ontology.runtime.OntologyRebuildStatus;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin endpoint: POST /admin/ontology/rebuild (trigger), GET /admin/ontology/status. */
@RestController
@RequestMapping( "/admin/ontology/**" )
public class AdminOntologyResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminOntologyResource.class );

    public AdminOntologyResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String action = extractPathParam( request );
        if ( "status".equals( action ) ) {
            handleStatus( response );
        } else {
            sendNotFound( response, "Unknown ontology endpoint: " + action );
        }
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String action = extractPathParam( request );
        if ( "rebuild".equals( action ) ) {
            handleRebuild( response );
        } else {
            sendNotFound( response, "Unknown ontology endpoint: " + action );
        }
    }

    private OntologyRebuildCoordinator service() {
        return getSubsystems().pageGraph().ontologyRebuildCoordinator();
    }

    private void handleStatus( final HttpServletResponse response ) throws IOException {
        final OntologyRebuildCoordinator svc = service();
        if ( svc == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "ontology service not available" );
            return;
        }
        RestJson.sendJsonKeepingNulls( response, 200, toMap( svc.status() ) );
    }

    private void handleRebuild( final HttpServletResponse response ) throws IOException {
        final OntologyRebuildCoordinator svc = service();
        if ( svc == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE, "ontology service not available" );
            return;
        }
        try {
            final OntologyRebuildStatus snap = svc.triggerRebuild();
            LOG.info( "Ontology rebuild triggered" );
            RestJson.sendJsonKeepingNulls( response, 202, toMap( snap ) );
        } catch ( final OntologyRebuildCoordinator.ConflictException e ) {
            LOG.warn( "Ontology rebuild rejected — already running: {}", e.getMessage() );
            RestJson.sendJsonKeepingNulls( response, HttpServletResponse.SC_CONFLICT, toMap( svc.status() ) );
        } catch ( final OntologyRebuildCoordinator.DisabledException e ) {
            LOG.warn( "Ontology rebuild rejected — disabled" );
            RestJson.sendJsonKeepingNulls( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    Map.of( "error", "ontology disabled", "flag", "wikantik.ontology.enabled" ) );
        }
    }

    private Map< String, Object > toMap( final OntologyRebuildStatus s ) {
        return Map.of( "state", s.state(), "enabled", s.enabled(),
                "graphCount", s.graphCount(), "lastError", s.lastError() == null ? "" : s.lastError() );
    }

}
