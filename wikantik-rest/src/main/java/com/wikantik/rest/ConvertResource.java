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
import com.google.gson.JsonParser;

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.spi.Wiki;
import com.wikantik.content.WikiToMarkdownConverter;
import com.wikantik.content.WikiToMarkdownConverter.ConversionResult;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * REST controller for converting legacy JSPWiki wiki syntax to Markdown and for previewing Markdown as HTML.
 * <p>
 * Mapped to {@code /api/convert/*}. Handles:
 * <ul>
 *   <li>{@code POST /api/convert/wiki-to-markdown} — Convert wiki syntax content to Markdown</li>
 *   <li>{@code POST /api/convert/markdown-to-html} — Render content as the wiki would, with plugins disabled</li>
 * </ul>
 * Body {@code {content}}. Any authenticated caller may use both: they transform text the caller supplied and
 * touch no stored page, so there is no page permission to check. Anonymous is 401, an unknown action 404 (checked
 * first), a body that is not a JSON object 400, a failed render 500.
 */
@RestController
@RequestMapping( "/api/convert/**" )
public class ConvertResource extends RestServletBase {

    private static final Logger LOG = LogManager.getLogger( ConvertResource.class );

    /** Name of the throwaway page the markdown-to-html preview renders against; never a real page. */
    private static final String CONVERT_SCRATCH_PAGE = "<convert>";

    public ConvertResource( final Engine engine ) {
        super( engine );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {

        final String action = extractPathParam( request );
        if( !"wiki-to-markdown".equals( action ) && !"markdown-to-html".equals( action ) ) {
            // D25: surface the supported conversions so callers see they exist
            sendError( response, HttpServletResponse.SC_NOT_FOUND,
                    "Unknown conversion: '" + action + "'. Supported: wiki-to-markdown, markdown-to-html" );
            return;
        }

        // Require authenticated user
        final Session session = Wiki.session().find( getEngine(), request );
        if( !session.isAuthenticated() ) {
            sendError( response, HttpServletResponse.SC_UNAUTHORIZED, "Authentication required" );
            return;
        }

        // Parse JSON body
        final JsonObject body;
        try( BufferedReader reader = request.getReader() ) {
            body = JsonParser.parseReader( reader ).getAsJsonObject();
        } catch( final Exception e ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid JSON body" );
            return;
        }

        final String contentRaw = getJsonString( body, "content" );
        final String content = contentRaw != null ? contentRaw : "";

        if( "markdown-to-html".equals( action ) ) {
            // D25: render markdown to HTML using the configured RenderingManager so the
            // output matches what the wiki will emit when this content is stored as a page.
            handleMarkdownToHtml( request, response, content );
            return;
        }

        LOG.debug( "Converting wiki syntax to markdown ({} chars)", content.length() );

        final ConversionResult result = WikiToMarkdownConverter.convert( content );

        final Map< String, Object > responseBody = new LinkedHashMap<>();
        responseBody.put( "markdown", result.markdown() );
        responseBody.put( "warnings", result.warnings() );

        sendJson( response, responseBody );
    }

    private void handleMarkdownToHtml( final HttpServletRequest request,
                                        final HttpServletResponse response,
                                        final String content ) throws IOException {
        try {
            final com.wikantik.render.RenderingManager rm =
                    getSubsystems().rendering().renderingManager();
            // Headless context on a THROWAWAY page used as both page and real page. A null page would default
            // the context to the shared (cached) front page, and rendering caller-supplied text applies any
            // [{ALLOW/DENY}] line and frontmatter to that live object.
            final com.wikantik.api.core.Page scratch =
                    com.wikantik.api.spi.Wiki.contents().page( getEngine(), CONVERT_SCRATCH_PAGE );
            final com.wikantik.api.core.Context ctx =
                    com.wikantik.api.spi.Wiki.context().create( getEngine(), request, scratch );
            ctx.setPage( scratch );
            ctx.setRealPage( scratch );
            // SECURITY: this is a preview of attacker-supplied markup for any
            // authenticated caller. A preview must not EXECUTE plugins — they have
            // real side effects (search queries, ACL-consulting inserts, expensive
            // work) and this path has no page permission and no audit trail. Disable
            // plugin execution; the markup is still rendered, just not run.
            ctx.setVariable( com.wikantik.api.core.Context.VAR_EXECUTE_PLUGINS, Boolean.FALSE );
            final String html = rm.textToHTML( ctx, content );

            final Map< String, Object > responseBody = new LinkedHashMap<>();
            responseBody.put( "html", html );
            sendJson( response, responseBody );
        } catch( final Exception e ) {
            LOG.error( "markdown-to-html conversion failed: {}", e.getMessage(), e );
            sendError( response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "Conversion failed: see server log" );
        }
    }
}
