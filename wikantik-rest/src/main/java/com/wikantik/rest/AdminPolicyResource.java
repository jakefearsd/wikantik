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
import com.wikantik.auth.AuthorizationManager;
import com.wikantik.auth.DatabasePolicy;
import com.wikantik.auth.DefaultAuthorizationManager;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST controller for admin policy grant management.
 * <p>
 * Mapped to {@code /admin/policy/*}. All requests are pre-authorized by
 * {@link AdminAuthFilter}. Handles:
 * <ul>
 *   <li>{@code GET /admin/policy} — list all policy grants</li>
 *   <li>{@code POST /admin/policy} — create a new grant</li>
 *   <li>{@code PUT /admin/policy/{id}} — update a grant</li>
 *   <li>{@code DELETE /admin/policy/{id}} — delete a grant</li>
 * </ul>
 */
@RestController
@RequestMapping( { "/admin/policy/**", "/admin/policy" } )
public class AdminPolicyResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( AdminPolicyResource.class );

    public AdminPolicyResource( final Engine engine ) {
        super( engine );
    }

    @Override
    protected boolean isCrossOriginAllowed() {
        return false;
    }

    /**
     * Returns the DatabasePolicy from the DefaultAuthorizationManager, or null
     * if the engine is using file-based policy.
     */
    DatabasePolicy getDatabasePolicy() {
        final AuthorizationManager authMgr = getSubsystems().auth().authorization();
        if ( authMgr instanceof DefaultAuthorizationManager dam ) {
            return dam.getDatabasePolicy();
        }
        return null;
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        // Only the collection is readable; /admin/policy/{anything} used to answer with the whole list.
        if ( extractPathParam( request ) != null ) {
            sendNotFound( response, "No such resource" );
            return;
        }
        handleListGrants( response );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        handleCreateGrant( request, response );
    }

    @PutMapping
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String idStr = extractPathParam( request );
        if ( idStr == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Grant ID required in path" );
            return;
        }
        handleUpdateGrant( request, response, idStr );
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String idStr = extractPathParam( request );
        if ( idStr == null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Grant ID required in path" );
            return;
        }
        handleDeleteGrant( request, response, idStr );
    }

    private void handleListGrants( final HttpServletResponse response ) throws IOException {
        final DatabasePolicy dbPolicy = getDatabasePolicy();
        if ( dbPolicy == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Database policy is not configured. Policy grants are managed via file-based policy." );
            return;  // intentionally not using requireDatabasePolicy() — different error message
        }

        try {
            final List< DatabasePolicy.GrantRecord > rows = dbPolicy.listGrants();

            final List< Map< String, Object > > grants = new ArrayList<>();
            for ( final DatabasePolicy.GrantRecord row : rows ) {
                final Map< String, Object > grant = new LinkedHashMap<>();
                grant.put( "id", row.id() );
                grant.put( "principalType", row.principalType() );
                grant.put( "principalName", row.principalName() );
                grant.put( "permissionType", row.permissionType() );
                grant.put( "target", row.target() );
                grant.put( "actions", row.actions() );
                grants.add( grant );
            }

            sendJson( response, Map.of( "grants", grants ) );
        } catch ( final SQLException e ) {
            LOG.error( "Failed to list policy grants", e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to list policy grants" );
        }
    }

    private record GrantFields( String principalType, String principalName,
                                 String permissionType, String target, String actions ) {}

    /**
     * Parses and validates the five grant fields from the request body.
     * Sends an appropriate error response and returns {@code null} on failure.
     */
    private GrantFields parseGrantFields( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final JsonObject body = parseJsonBody( request, response );
        if ( body == null ) return null;

        final String principalType = getJsonString( body, "principalType" );
        final String principalName = getJsonString( body, "principalName" );
        final String permissionType = getJsonString( body, "permissionType" );
        final String target = getJsonString( body, "target" );
        final String actions = getJsonString( body, "actions" );

        final String validationError = GrantValidator.validateGrantFields( principalType, principalName, permissionType, target, actions );
        if ( validationError != null ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, validationError );
            return null;
        }
        return new GrantFields( principalType, principalName, permissionType, target, actions );
    }

    /**
     * Returns the DatabasePolicy, or sends a 503 error and returns {@code null}.
     */
    private DatabasePolicy requireDatabasePolicy( final HttpServletResponse response ) throws IOException {
        final DatabasePolicy dbPolicy = getDatabasePolicy();
        if ( dbPolicy == null ) {
            sendError( response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Database policy is not configured." );
        }
        return dbPolicy;
    }

    private void handleCreateGrant( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final GrantFields gf = parseGrantFields( request, response );
        if ( gf == null ) return;

        final DatabasePolicy dbPolicy = requireDatabasePolicy( response );
        if ( dbPolicy == null ) return;

        try {
            final int generatedId = dbPolicy.insertGrant(
                    gf.principalType, gf.principalName, gf.permissionType, gf.target, gf.actions );

            // Refresh the in-memory cache
            dbPolicy.refresh();

            LOG.info( "Created policy grant: {} {} {} {} {}", gf.principalType, gf.principalName,
                    gf.permissionType, gf.target, gf.actions );

            recordGrantAudit( request, "policy.grant.update", String.valueOf( generatedId ),
                    gf.principalType + ":" + gf.principalName + ":" + gf.permissionType + ":" + gf.target );

            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "success", true );
            result.put( "id", generatedId );
            result.put( "principalType", gf.principalType );
            result.put( "principalName", gf.principalName );
            result.put( "permissionType", gf.permissionType );
            result.put( "target", gf.target );
            result.put( "actions", gf.actions );

            response.setStatus( HttpServletResponse.SC_CREATED );
            sendJson( response, result );
        } catch ( final SQLException e ) {
            LOG.error( "Failed to create policy grant", e );
            // 23505 = unique_violation: the grant already exists. Any other database failure is the server's.
            sendError( response, "23505".equals( e.getSQLState() )
                            ? HttpServletResponse.SC_CONFLICT : HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to create policy grant" );
        }
    }

    /**
     * Records a policy-grant mutation, delegating the audit envelope to
     * {@link RestAuditSupport#recordAdminAudit} — the same helper the connector and
     * API-key surfaces use. It is try/catch-wrapped there, so a broken audit backend
     * never fails a mutation that already succeeded.
     *
     * <p>{@code targetId} is ALWAYS the grant id, for create as much as for update and
     * delete, so one grant's whole history is found under one key. {@code AdminPolicyAuditTest} pins this.
     *
     * <p>NOTE: the create path reports eventType {@code "policy.grant.update"}, not a create type. This is
     * deliberate: existing audit rows carry that type, and changing it would change their meaning;
     * {@code AdminPolicyAuditTest} pins it so a correction is a deliberate act.
     */
    private void recordGrantAudit( final HttpServletRequest request, final String eventType,
                                    final String targetId, final String targetLabel ) {
        RestAuditSupport.recordAdminAudit( getEngine(), eventType,
            RestAuditSupport.currentLogin( getEngine(), request ), "policy", targetId, targetLabel );
    }

    private void handleUpdateGrant( final HttpServletRequest request, final HttpServletResponse response,
                                     final String idStr ) throws IOException {
        final int id;
        try {
            id = Integer.parseInt( idStr );
        } catch ( final NumberFormatException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid grant ID: " + idStr );
            return;
        }

        final GrantFields gf = parseGrantFields( request, response );
        if ( gf == null ) return;

        final DatabasePolicy dbPolicy = requireDatabasePolicy( response );
        if ( dbPolicy == null ) return;

        try {
            final int rows = dbPolicy.updateGrant(
                    id, gf.principalType, gf.principalName, gf.permissionType, gf.target, gf.actions );
            if ( rows == 0 ) {
                sendNotFound( response, "Grant not found: " + id );
                return;
            }

            // Refresh the in-memory cache
            dbPolicy.refresh();

            LOG.info( "Updated policy grant {}: {} {} {} {} {}", id, gf.principalType, gf.principalName,
                    gf.permissionType, gf.target, gf.actions );

            recordGrantAudit( request, "policy.grant.update", String.valueOf( id ),
                    gf.principalType + ":" + gf.principalName + ":" + gf.permissionType + ":" + gf.target );

            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "success", true );
            result.put( "id", id );
            result.put( "principalType", gf.principalType );
            result.put( "principalName", gf.principalName );
            result.put( "permissionType", gf.permissionType );
            result.put( "target", gf.target );
            result.put( "actions", gf.actions );

            sendJson( response, result );
        } catch ( final SQLException e ) {
            LOG.error( "Failed to update policy grant {}", id, e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to update policy grant" );
        }
    }

    private void handleDeleteGrant( final HttpServletRequest request, final HttpServletResponse response,
                                     final String idStr ) throws IOException {
        final int id;
        try {
            id = Integer.parseInt( idStr );
        } catch ( final NumberFormatException e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid grant ID: " + idStr );
            return;
        }

        final DatabasePolicy dbPolicy = requireDatabasePolicy( response );
        if ( dbPolicy == null ) return;

        try {
            final int rows = dbPolicy.deleteGrant( id );
            if ( rows == 0 ) {
                sendNotFound( response, "Grant not found: " + id );
                return;
            }

            // Refresh the in-memory cache
            dbPolicy.refresh();

            LOG.info( "Deleted policy grant: {}", id );

            // No label: the DELETE never loads the row, so the descriptor is not available
            // here. targetId still matches the create/update events for this grant.
            recordGrantAudit( request, "policy.grant.delete", String.valueOf( id ), null );

            sendJson( response, Map.of( "success", true ) );
        } catch ( final SQLException e ) {
            LOG.error( "Failed to delete policy grant {}", id, e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Failed to delete policy grant" );
        }
    }

    /** Validates all grant fields. Returns an error message if validation fails, or null if valid. */
    String validateGrantFields( final String principalType, final String principalName,
                                final String permissionType, final String target,
                                final String actions ) {
        return GrantValidator.validateGrantFields( principalType, principalName, permissionType, target, actions );
    }

    /** Validates that each comma-separated action is valid for the permission type; error message or null. */
    String validateActions( final String permissionType, final String actions ) {
        return GrantValidator.validateActions( permissionType, actions );
    }

}
