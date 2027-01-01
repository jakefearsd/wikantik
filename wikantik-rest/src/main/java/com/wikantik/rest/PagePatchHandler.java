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
import com.wikantik.api.content.ContentValidationException;
import com.wikantik.api.content.ContentWarningSink;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Page;
import com.wikantik.api.core.Session;
import com.wikantik.api.exceptions.AccessRuleShapeException;
import com.wikantik.api.exceptions.FrontmatterValidationException;
import com.wikantik.api.exceptions.WikiException;
import com.wikantik.api.frontmatter.FrontmatterParser;
import com.wikantik.api.frontmatter.FrontmatterWriter;
import com.wikantik.api.frontmatter.ParsedPage;
import com.wikantik.api.frontmatter.schema.FieldViolation;
import com.wikantik.api.frontmatter.schema.FrontmatterWarningSink;
import com.wikantik.api.identity.IdentityDisplay;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.api.pages.SaveOptions;
import com.wikantik.api.pages.VersionConflictException;
import com.wikantik.api.providers.PageProvider;
import com.wikantik.api.spi.Wiki;
import com.wikantik.attestation.SaveApproval;
import com.wikantik.auth.AuthorKeys;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code PATCH} of {@code /api/pages/{name}}: changes frontmatter only and never overwrites an edit saved in between.
 * {@code PUT} is {@link PageSaveHandler}; both share {@link PageSaveErrors}.
 */
final class PagePatchHandler {

    private static final Logger LOG = LogManager.getLogger( PagePatchHandler.class );
    /** How often a PATCH re-reads and re-applies itself after a concurrent save before answering 409. */
    private static final int PATCH_ATTEMPTS = 3;

    private final RestServletBase servlet;
    /** Runs between the read of the page and its save: a test seam for an edit that lands in that window. */
    private final Runnable afterPatchRead;

    PagePatchHandler( final RestServletBase servlet ) {
        this( servlet, () -> { } );
    }

    PagePatchHandler( final RestServletBase servlet, final Runnable afterPatchRead ) {
        this.servlet = servlet;
        this.afterPatchRead = afterPatchRead;
    }

    /** The old and new text of a metadata PATCH, with the metadata it writes. */
    private record PatchChange( String currentText, String newText, Map< String, Object > newMetadata,
                                String action ) {
    }

    /** Saves the patched text and builds the success body. */
    private Map< String, Object > applyPatch( final HttpServletRequest request, final String pageName,
                                              final PatchChange change ) throws WikiException {
        final Engine engine = servlet.getEngine();
        final PageSaveHelper helper = new PageSaveHelper( engine, servlet.getSubsystems().page().pages() );
        // D7: the PageSaveHelper builds a headless context so the author would
        // otherwise default to "Guest". Resolve it from the authenticated session's login
        // the same way doPut does.
        String effectiveAuthor = null;
        final Session wikiSession = Wiki.session().find( engine, request );
        if ( wikiSession.isAuthenticated() ) {
            effectiveAuthor = AuthorKeys.authorKeyFor( wikiSession );
        }
        final SaveOptions options = SaveOptions.builder()
                .changeNote( "Metadata " + change.action() + " via REST PATCH" )
                .author( effectiveAuthor )
                // The text this patch was made from: a save that landed since is a conflict, never overwritten.
                .expectedContentHash( PageSaveHelper.computeContentHash( change.currentText() ) )
                .build();
        final PageSaveHandler.Saved outcome = PageSaveHandler.saveReportingPostSaveFailure( helper, pageName, change.newText(), options );
        final Page saved = outcome.page();

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "success", true );
        result.put( "name", pageName );
        result.put( "version", Math.max( saved.getVersion(), 1 ) );
        // Edit permission was checked, so the approval object names the approver (DPA-51).
        final SaveApproval approval = SaveApproval.of( RestApprovals.of( servlet ), pageName,
                servlet.getSubsystems().page().pages().getPureText( pageName, PageProvider.LATEST_VERSION ) );
        final List< FieldViolation > found = new ArrayList<>(
                com.wikantik.livevalues.LiveValueLoss.warnings( change.currentText(), change.newText() ) );
        found.addAll( approval.warnings() );
        final List< FieldViolation > patchWarnings = PageSaveHandler.withPostSaveWarning( found, outcome );
        if ( !patchWarnings.isEmpty() ) {
            result.put( "warnings", patchWarnings );
        }
        if ( approval.approval() != null ) {
            result.put( "approval", approval.approval() );
        }
        final PublicIdentity identity = servlet.getSubsystems().auth().publicIdentity();
        result.put( "author", IdentityDisplay.ofAuthor( identity, saved.getAuthor() ) ); // D7
        // Edit permission was enforced above, so the caller is an editor: stored frontmatter, exactly as written.
        result.put( "metadata", change.newMetadata() );
        return result;
    }

    /**
     * Applies the patch to the newest text and saves it. A PATCH states only its own fields, so when another save lands
     * between the read and this save the patch is applied again to the new text, a small fixed number of times, rather
     * than overwriting it.
     *
     * @throws VersionConflictException when every attempt met a concurrent save
     */
    private Map< String, Object > patchCurrentText( final HttpServletRequest request, final String pageName,
                                                    final Map< String, Object > callerMetadata, final String action )
            throws WikiException {
        final PageManager pm = servlet.getSubsystems().page().pages();
        for ( int attempt = 1; ; attempt++ ) {
            final String currentText = pm.getPureText( pageName, PageProvider.LATEST_VERSION );
            final ParsedPage parsed = FrontmatterParser.parse( currentText );
            final Map< String, Object > newMetadata = PageMetadataInput.patched( parsed, callerMetadata, action );
            final String newText = FrontmatterWriter.write( newMetadata, parsed.body() );
            afterPatchRead.run();
            try {
                return applyPatch( request, pageName, new PatchChange( currentText, newText, newMetadata, action ) );
            } catch ( final VersionConflictException e ) {
                // the refused attempt's warnings are about a text that was never saved
                ContentWarningSink.clear();
                FrontmatterWarningSink.clear();
                LOG.debug( "Metadata patch of {} met a concurrent save (attempt {}): {}", pageName, attempt, e.getMessage() );
                if ( attempt == PATCH_ATTEMPTS ) {
                    throw e;
                }
            }
        }
    }

    /**
     * {@code PATCH}: metadata-only update. The body carries {@code metadata} (a map of frontmatter fields) and
     * {@code action}: "merge" (default) merges with the existing metadata, "replace" overwrites it.
     */
    @SuppressWarnings( "unchecked" )
    void handlePatch( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {

        final String pageName = servlet.requirePathParam( request, response );
        if ( pageName == null ) return;
        if ( !servlet.checkPagePermission( request, response, pageName, "edit" ) ) return;

        LOG.debug( "PATCH page: {}", pageName );

        final Page page = servlet.requirePage( request, response, pageName );
        if ( page == null ) return;

        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;

        if ( !body.has( "metadata" ) ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "metadata field is required" );
            return;
        }

        final String metadataProblem = PageMetadataInput.problem( body );
        if ( metadataProblem != null ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, metadataProblem );
            return;
        }
        final Map< String, Object > callerMetadata = RestServletBase.GSON.fromJson( body.get( "metadata" ), Map.class );
        final String actionRaw = servlet.getJsonString( body, "action" );
        final String action = actionRaw != null ? actionRaw : "merge";

        try {
            servlet.sendJson( response, patchCurrentText( request, pageName, callerMetadata, action ) );
        } catch ( final VersionConflictException e ) {
            LOG.debug( "Version conflict patching page {}: {}", pageName, e.getMessage() );
            servlet.sendError( response, HttpServletResponse.SC_CONFLICT, e.getMessage() );
        } catch ( final AccessRuleShapeException e ) {
            LOG.debug( "Access-rule shape check rejected metadata patch of {}: {}", pageName, e.getMessage() );
            response.setStatus( 422 );
            servlet.sendJson( response, PageSaveErrors.accessRuleShapeErrorBody( e ) );
        } catch ( final ContentValidationException e ) {
            ContentWarningSink.clear();
            LOG.debug( "Math validation rejected metadata patch of {}: {}", pageName, e.getMessage() );
            response.setStatus( 422 );
            servlet.sendJson( response, PageSaveErrors.mathValidationErrorBody( e ) );
        } catch ( final FrontmatterValidationException e ) {
            FrontmatterWarningSink.clear();
            LOG.debug( "Frontmatter validation rejected metadata patch of {}: {}", pageName, e.getMessage() );
            response.setStatus( 422 );
            servlet.sendJson( response, PageSaveErrors.validationErrorBody( e ) );
        } catch ( final WikiException e ) {
            if ( HaRoleFilter.answerIfWriteRefused( response, e, "Patch of page " + pageName ) ) {
                return;
            }
            LOG.error( "Error patching page {}: {}", pageName, e.getMessage() );
            servlet.sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error patching page; see server log" );
        }
    }
}
