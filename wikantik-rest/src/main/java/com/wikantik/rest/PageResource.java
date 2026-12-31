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

import com.wikantik.api.spi.Wiki;
import com.wikantik.attestation.AttestedPageException;
import com.wikantik.auth.AuthorKeys;
import com.wikantik.api.core.Engine;
import com.wikantik.api.exceptions.AccessRuleShapeException;
import com.wikantik.api.content.ContentValidationException;
import com.wikantik.api.exceptions.FrontmatterValidationException;
import com.wikantik.api.managers.PageManager;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * REST controller for individual page operations.
 * <p>
 * Mapped to {@code /api/pages/*}. Handles:
 * <ul>
 *   <li>{@code GET /api/pages/PageName} - Read a page's content and metadata</li>
 *   <li>{@code GET /api/pages/PageName?render=true} - Include rendered HTML in the response</li>
 *   <li>{@code GET /api/pages/PageName?version=N} - Retrieve a specific page version</li>
 *   <li>{@code PUT /api/pages/PageName} - Create or update a page</li>
 *   <li>{@code PATCH /api/pages/PageName} - Update metadata only (merge or replace)</li>
 *   <li>{@code DELETE /api/pages/PageName} - Delete a page</li>
 *   <li>{@code POST /api/pages/PageName/rename} - Rename a page</li>
 *   <li>{@code GET /api/pages/PageName/similar|preview|blocks|embed} and
 *       {@code POST /api/pages/PageName/blocks[/draft]} - sub-resources, dispatched by path suffix</li>
 * </ul>
 * Every operation is delegated to a handler ({@link PageReadHandler}, {@link PageSaveHandler}, {@link PagePatchHandler},
 * {@link PagePreviewHandler}, {@link PageBlocksHandler}, {@link PageRenameHandler}) that checks the page permission
 * itself; DELETE checks it here.
 */
@RestController
@RequestMapping( "/api/pages/**" )
public class PageResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( PageResource.class );

    public PageResource( final Engine engine ) {
        super( engine );
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String pathParam = extractPathParam( request );
        if ( pathParam == null || pathParam.isEmpty() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Page name is required" );
            return;
        }
        final PageReadHandler reader = new PageReadHandler( this );

        // GET /api/pages/{name}/similar — similar pages by chunk-embedding centroid
        if ( pathParam.endsWith( "/similar" ) ) {
            reader.handleSimilarPages( request, response, pathParam.substring( 0, pathParam.length() - "/similar".length() ) );
            return;
        }

        // GET /api/pages/{name}/preview — link-preview card data; missing and unviewable are the same 404
        if ( pathParam.endsWith( "/preview" ) ) {
            new PagePreviewHandler( this ).handlePreview( request, response, pathParam.substring( 0, pathParam.length() - "/preview".length() ) );
            return;
        }

        // GET /api/pages/{name}/blocks — addressable blocks for the ^id picker; missing and unviewable are the same 404
        if ( pathParam.endsWith( "/blocks" ) ) {
            new PageBlocksHandler( this ).handleGet( request, response,
                    pathParam.substring( 0, pathParam.length() - "/blocks".length() ) );
            return;
        }

        // GET /api/pages/{name}/embed — rendered transclusion body; a missing page is data, not a 404
        if ( pathParam.endsWith( "/embed" ) ) {
            new PagePreviewHandler( this ).handleEmbed( request, response, pathParam.substring( 0, pathParam.length() - "/embed".length() ) );
            return;
        }

        reader.handleGet( request, response, pathParam );
    }

    /** Delegates to {@link PageSaveHandler#isInvalidPageName}. */
    static boolean isInvalidPageName( final String name ) {
        return PageSaveHandler.isInvalidPageName( name );
    }

    @PutMapping
    protected void doPut( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        new PageSaveHandler( this ).handlePut( request, response );
    }

    @PatchMapping
    protected void doPatch( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
        new PagePatchHandler( this ).handlePatch( request, response );
    }

    static Map< String, Object > validationErrorBody( final FrontmatterValidationException e ) {
        return PageSaveErrors.validationErrorBody( e );
    }

    static Map< String, Object > accessRuleShapeErrorBody( final AccessRuleShapeException e ) {
        return PageSaveErrors.accessRuleShapeErrorBody( e );
    }

    static Map< String, Object > mathValidationErrorBody( final ContentValidationException e ) {
        return PageSaveErrors.mathValidationErrorBody( e );
    }

    static String sanitizeSaveErrorMessage( final Throwable t ) {
        return PageSaveErrors.sanitizeSaveErrorMessage( t );
    }

    static int parseMaxPageBytes( final Engine engine ) {
        return PageSaveHandler.parseMaxPageBytes( engine );
    }

    static boolean isExpectedVersionRequired( final Engine engine ) {
        return PageSaveHandler.isExpectedVersionRequired( engine );
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String pageName = requirePathParam( request, response );
        if ( pageName == null ) return;
        if ( !checkPagePermission( request, response, pageName, "delete" ) ) return;
        if ( isSystemPage( pageName ) ) {
            sendError( response, HttpServletResponse.SC_CONFLICT, pageName + " is a system page and cannot be deleted" );
            return;
        }

        LOG.debug( "DELETE page: {}", pageName );

        try {
            final PageManager pm = getSubsystems().page().pages();
            pm.deletePage( pageName, AuthorKeys.loginOf( Wiki.session().find( getEngine(), request ) ) );

            final Map< String, Object > result = new LinkedHashMap<>();
            result.put( "success", true );
            result.put( "name", pageName );

            sendJson( response, result );

        } catch ( final AttestedPageException e ) {
            LOG.info( "Delete of page {} refused: {}", pageName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_CONFLICT, e.getMessage(), AttestedPageException.REASON );
        } catch ( final Exception e ) {
            if ( HaRoleFilter.answerIfWriteRefused( response, e, "Delete of page " + pageName ) ) {
                return;
            }
            LOG.error( "Error deleting page {}: {}", pageName, e.getMessage() );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Error deleting page; see server log" );
        }
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String pathParam = extractPathParam( request );
        if ( pathParam != null && pathParam.endsWith( "/rename" ) ) {
            final String pageName = pathParam.substring( 0, pathParam.length() - "/rename".length() );
            new PageRenameHandler( this ).handle( request, response, pageName );
            return;
        }
        // POST /api/pages/{name}/blocks/draft — the server's block model of the editor's unsaved text
        if ( pathParam != null && pathParam.endsWith( "/blocks/draft" ) ) {
            new PageBlocksHandler( this ).handleDraft( request, response,
                    pathParam.substring( 0, pathParam.length() - "/blocks/draft".length() ) );
            return;
        }
        // POST /api/pages/{name}/blocks — give a block a ^id
        if ( pathParam != null && pathParam.endsWith( "/blocks" ) ) {
            new PageBlocksHandler( this ).handlePost( request, response,
                    pathParam.substring( 0, pathParam.length() - "/blocks".length() ) );
            return;
        }
        sendError( response, HttpServletResponse.SC_NOT_FOUND, "Unknown endpoint" );
    }

}
