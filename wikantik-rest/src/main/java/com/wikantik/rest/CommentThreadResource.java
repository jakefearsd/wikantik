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

import com.wikantik.api.comments.CommentThread;
import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.api.spi.Wiki;
import com.wikantik.comments.CommentStore;
import com.wikantik.comments.PageOwnerService;
import com.wikantik.comments.mentions.MentionService;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * REST controller for anchored comment threads. Mapped to {@code /api/comment-threads/*}.
 * Replaces the legacy {@code CommentResource}.
 *
 * <p><b>Names on the wire.</b> Comments, threads and mentions are <em>stored</em> against the
 * author's login (it is the stable key, and under SSO it is an email address), but this
 * resource is readable by anyone who may view the page, so every author field in a response is
 * the member's current display name, resolved through {@link PublicIdentity}. The opaque
 * {@code users.uid} rides along as {@code createdById} / {@code resolvedById} /
 * {@code comments[].authorId} so a client can recognise its own comments
 * ({@code authorId === user.userId}) without ever seeing a login. Authorisation in this class
 * (who may edit or delete a comment) keeps comparing <em>logins</em> — display names are unique
 * but mutable, so they are never an access-control key.</p>
 */
@RestController
@RequestMapping( "/api/comment-threads/**" )
public class CommentThreadResource extends RestServletBase {

    public CommentThreadResource( final Engine engine ) {
        super( engine );
    }

    /** Built per call (not cached) so a spied or subclassed controller is the one the actions call back into. */
    private CommentThreadActions actions() {
        return new CommentThreadActions( this );
    }

    protected CommentStore commentStore() {
        return getSubsystems().persistence().comments();
    }

    protected MentionService mentionService() {
        return getSubsystems().persistence().mentions();
    }

    protected PageOwnerService pageOwnerService() {
        return getSubsystems().persistence().pageOwners();
    }

    /** Seam — turns stored logins into display names and uids; overridable for unit tests. */
    protected PublicIdentity publicIdentity() {
        return getSubsystems().auth().publicIdentity();
    }

    protected Optional< String > resolveCanonicalId( final String slug ) {
        return getSubsystems().pageGraph().structuralIndexService().resolveCanonicalIdFromSlug( slug );
    }

    protected Optional< String > resolveSlug( final String canonicalId ) {
        return getSubsystems().pageGraph().structuralIndexService().resolveSlugFromCanonicalId( canonicalId );
    }

    protected String currentUser( final HttpServletRequest request ) {
        final Engine engine = getEngine();
        return Wiki.session().find( engine, request ).getLoginPrincipal().getName();
    }

    /** Seam — whether the caller is signed in (not an anonymous or asserted session); overridable for unit tests. */
    protected boolean isAuthenticated( final HttpServletRequest request ) {
        final Session s = Wiki.session().find( getEngine(), request );
        return s != null && s.isAuthenticated();
    }

    @GetMapping
    protected void doGet( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String pageName = request.getParameter( "page" );
        if ( pageName == null || pageName.isBlank() ) {
            sendError( response, HttpServletResponse.SC_BAD_REQUEST, "page query parameter is required" );
            return;
        }
        final boolean hidden = isHiddenAsMissing( request, pageName );
        if ( !hidden && !checkPagePermission( request, response, pageName, "view" ) ) return;
        final Optional< String > canonicalId = hidden ? Optional.empty() : resolveCanonicalId( pageName );
        if ( canonicalId.isEmpty() ) {
            sendNotFound( response, "Page not found or not indexed: " + pageName );
            return;
        }
        final String status = CommentInput.normalizeStatus( request.getParameter( "status" ) );
        final List< CommentThread > threads = commentStore().listByCanonicalId( canonicalId.get(), status );
        final PublicIdentity identity = publicIdentity();

        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "page", pageName );
        result.put( "threads", threads.stream().map( t -> CommentThreadJson.threadToMap( t, identity ) ).toList() );
        result.put( "mentions", CommentThreadJson.mentionNames( threads, identity ) );
        sendJson( response, result );
    }

    @PostMapping
    protected void doPost( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "POST", request, response );
    }

    @PatchMapping
    protected void doPatch( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "PATCH", request, response );
    }

    @DeleteMapping
    protected void doDelete( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        dispatch( "DELETE", request, response );
    }

    private static final SegmentRouteTable< SegmentRouteTable.Action< CommentThreadResource > > ROUTES =
        SegmentRouteTable.< SegmentRouteTable.Action< CommentThreadResource > >builder()
            .add( "POST", "", ( s, req, resp, c ) -> s.actions().createThread( req, resp ) )
            .add( "POST", "{}/comments", ( s, req, resp, c ) -> s.actions().addReply( req, resp, c.get( 0 ) ) )
            .add( "POST", "{}/resolve", ( s, req, resp, c ) -> s.actions().setStatus( req, resp, c.get( 0 ), true ) )
            .add( "POST", "{}/reopen", ( s, req, resp, c ) -> s.actions().setStatus( req, resp, c.get( 0 ), false ) )
            .add( "PATCH", "{}/comments/{}", ( s, req, resp, c ) -> s.actions().editComment( req, resp, c.get( 0 ), c.get( 1 ) ) )
            .add( "DELETE", "{}/comments/{}",
                ( s, req, resp, c ) -> s.actions().deleteComment( req, resp, c.get( 0 ), c.get( 1 ) ) )
            .add( "DELETE", "{}", ( s, req, resp, c ) -> s.actions().deleteThread( req, resp, c.get( 0 ) ) )
            .build();

    private void dispatch( final String method, final HttpServletRequest request,
                           final HttpServletResponse response ) throws IOException {
        if ( !SegmentRouteTable.dispatch( ROUTES, this, method, request, response ) ) {
            sendNotFound( response, "Unknown comment route" );
        }
    }
}
