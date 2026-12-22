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
import com.wikantik.api.comments.Comment;
import com.wikantik.api.comments.CommentThread;
import com.wikantik.api.comments.TextQuoteSelector;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The mutating sub-routes of {@link CommentThreadResource} (create thread, reply, resolve/reopen, edit
 * and delete); the servlet keeps only routing, the read path and the overridable seams.
 * It reaches storage, identity and permission checks only through the owning servlet, so test
 * subclasses that override those seams still take effect. Every route checks in the same order:
 * authorize the thread (404 unknown, then the page permission), then parse the body, then call the store.
 */
final class CommentThreadActions {

    private final CommentThreadResource servlet;

    CommentThreadActions( final CommentThreadResource servlet ) {
        this.servlet = servlet;
    }

    /** Moderator-only thread delete. Requires the page {@code delete} permission;
     *  cascades to all comments in the thread via the DAO's ON DELETE CASCADE. */
    void deleteThread( final HttpServletRequest request, final HttpServletResponse response,
                               final String threadIdRaw ) throws IOException {
        final ThreadCtx ctx = authorizeThread( request, response, threadIdRaw, "delete" );
        if ( ctx == null ) return;
        final boolean removed = servlet.commentStore().deleteThread( ctx.threadId );
        if ( !removed ) { servlet.sendNotFound( response, "Comment thread not found" ); return; }
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "deleted", true );
        result.put( "id", ctx.threadId.toString() );
        servlet.sendJson( response, result );
    }

    void createThread( final HttpServletRequest request, final HttpServletResponse response )
            throws IOException {
        final String pageName = request.getParameter( "page" );
        if ( pageName == null || pageName.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "page query parameter is required" );
            return;
        }
        if ( !servlet.checkPagePermission( request, response, pageName, "comment" ) ) return;
        final Optional< String > canonicalId = servlet.resolveCanonicalId( pageName );
        if ( canonicalId.isEmpty() ) {
            servlet.sendNotFound( response, "Page not found or not indexed: " + pageName );
            return;
        }
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;
        final NewThreadInput in = readNewThreadInput( body, response );
        if ( in == null ) return;
        final TextQuoteSelector anchor = new TextQuoteSelector( in.exact(), in.prefix(), in.suffix() );
        final String canonical = canonicalId.get();
        final String user = servlet.currentUser( request );
        final String owner = servlet.pageOwnerService().getOwner( canonical );
        final Optional< String > ownerForMention =
                owner.equals( user ) ? Optional.empty() : Optional.of( owner );
        final CommentThread t = servlet.commentStore().createThread(
                canonical, anchor, user, in.text(), servlet.mentionService(), ownerForMention,
                in.agentAvailable(), authorCouldEdit( request, pageName ) );
        servlet.sendJson( response, CommentThreadJson.threadToMap( t, servlet.publicIdentity() ) );
    }

    /** The validated fields of a new-thread request body. */
    private record NewThreadInput( String exact, String text, String prefix, String suffix, Boolean agentAvailable ) {
    }

    /** Validates a new-thread body; null once a 400 or 413 has been sent. */
    private NewThreadInput readNewThreadInput( final JsonObject body, final HttpServletResponse response )
            throws IOException {
        final String exact = servlet.getJsonString( body, "exact" );
        final String text  = servlet.getJsonString( body, "text" );
        if ( exact == null || exact.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "exact (selected text) is required" );
            return null;
        }
        if ( text == null || text.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "text is required and must not be blank" );
            return null;
        }
        final String prefix = servlet.getJsonString( body, "prefix" );
        final String suffix = servlet.getJsonString( body, "suffix" );
        if ( textRefused( response, "text", text ) || textRefused( response, "exact", exact )
                || textRefused( response, "prefix", prefix ) || textRefused( response, "suffix", suffix ) ) {
            return null;
        }
        final Boolean agentAvailable = CommentInput.agentAvailable( body );
        if ( agentAvailable == null ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "agentAvailable must be true or false" );
            return null;
        }
        return new NewThreadInput( exact, text, prefix, suffix, agentAvailable );
    }

    /**
     * Refuses a comment field the store cannot or should not hold: a NUL byte (PostgreSQL rejects 0x00) is a 400, more
     * than the page body limit in UTF-8 bytes is a 413. A null field (optional anchor context) passes.
     *
     * @return true once an error has been sent
     */
    private boolean textRefused( final HttpServletResponse response, final String field, final String value )
            throws IOException {
        if ( value == null ) {
            return false;
        }
        if ( value.indexOf( '\u0000' ) >= 0 ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, field + " must not contain NUL characters" );
            return true;
        }
        final long maxBytes = PageSaveHandler.parseMaxPageBytes( servlet.getEngine() );
        if ( value.length() > maxBytes
                || value.getBytes( java.nio.charset.StandardCharsets.UTF_8 ).length > maxBytes ) {
            servlet.sendError( response, 413, field + " is limited to " + maxBytes + " bytes" );
            return true;
        }
        return false;
    }

    void addReply( final HttpServletRequest request, final HttpServletResponse response,
                           final String threadIdRaw ) throws IOException {
        final ThreadCtx ctx = authorizeThread( request, response, threadIdRaw, "comment" );
        if ( ctx == null ) return;
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;
        final String text = servlet.getJsonString( body, "text" );
        if ( text == null || text.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "text is required and must not be blank" );
            return;
        }
        if ( textRefused( response, "text", text ) ) return;
        final Comment c = servlet.commentStore().addComment(
                ctx.threadId, servlet.currentUser( request ), text, servlet.mentionService(),
                authorCouldEdit( request, ctx.slug ) );
        servlet.sendJson( response, CommentThreadJson.commentToMap( c, servlet.publicIdentity() ) );
    }

    void setStatus( final HttpServletRequest request, final HttpServletResponse response,
                            final String threadIdRaw, final boolean resolve ) throws IOException {
        final ThreadCtx ctx = authorizeThread( request, response, threadIdRaw, "comment" );
        if ( ctx == null ) return;
        final boolean ok = resolve
                ? servlet.commentStore().resolve( ctx.threadId, servlet.currentUser( request ) )
                : servlet.commentStore().reopen( ctx.threadId );
        if ( !ok ) { servlet.sendNotFound( response, "Comment thread not found" ); return; }
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "id", ctx.threadId.toString() );
        result.put( "status", resolve ? CommentThread.RESOLVED : CommentThread.OPEN );
        result.put( "updated", true );
        servlet.sendJson( response, result );
    }

    void editComment( final HttpServletRequest request, final HttpServletResponse response,
                              final String threadIdRaw, final String commentIdRaw ) throws IOException {
        final CommentCtx cc = authorizeComment( request, response, threadIdRaw, commentIdRaw );
        if ( cc == null ) return;
        if ( !cc.comment().author().equals( servlet.currentUser( request ) ) ) {
            servlet.sendError( response, HttpServletResponse.SC_FORBIDDEN,
                    "Only the comment author can edit this comment" );
            return;
        }
        final JsonObject body = servlet.parseJsonBody( request, response );
        if ( body == null ) return;
        final String text = servlet.getJsonString( body, "text" );
        if ( text == null || text.isBlank() ) {
            servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "text is required and must not be blank" );
            return;
        }
        if ( textRefused( response, "text", text ) ) return;
        final Comment updated = servlet.commentStore().editComment(
                cc.commentId(), cc.comment().body(), text, servlet.currentUser( request ), servlet.mentionService(),
                authorCouldEdit( request, cc.threadCtx().slug() ) )
                .orElse( null );
        if ( updated == null ) { servlet.sendNotFound( response, "Comment not found" ); return; }
        servlet.sendJson( response, CommentThreadJson.commentToMap( updated, servlet.publicIdentity() ) );
    }

    void deleteComment( final HttpServletRequest request, final HttpServletResponse response,
                                final String threadIdRaw, final String commentIdRaw ) throws IOException {
        final CommentCtx cc = authorizeComment( request, response, threadIdRaw, commentIdRaw );
        if ( cc == null ) return;
        final boolean isAuthor = cc.comment().author().equals( servlet.currentUser( request ) );
        final boolean canModerate = servlet.hasPagePermission( request, cc.threadCtx().slug(), "delete" );
        if ( !isAuthor && !canModerate ) {
            servlet.sendError( response, HttpServletResponse.SC_FORBIDDEN,
                    "Only the comment author or a page moderator can delete this comment" );
            return;
        }
        servlet.commentStore().deleteComment( cc.commentId() );
        final Map< String, Object > result = new LinkedHashMap<>();
        result.put( "deleted", true );
        result.put( "id", cc.commentId().toString() );
        servlet.sendJson( response, result );
    }

    private ThreadCtx authorizeThread( final HttpServletRequest request, final HttpServletResponse response,
                                       final String threadIdRaw, final String action ) throws IOException {
        final UUID threadId = CommentInput.parseUuid( threadIdRaw );
        if ( threadId == null ) { servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid id: " + threadIdRaw ); return null; }
        final Optional< CommentThread > thread = servlet.commentStore().findThread( threadId );
        if ( thread.isEmpty() ) { servlet.sendNotFound( response, "Comment thread not found" ); return null; }
        final Optional< String > slug = servlet.resolveSlug( thread.get().canonicalId() );
        if ( slug.isEmpty() ) { servlet.sendNotFound( response, "Page for thread no longer exists" ); return null; }
        if ( !servlet.checkPagePermission( request, response, slug.get(), action ) ) return null;
        return new ThreadCtx( threadId, slug.get() );
    }

    private record ThreadCtx( UUID threadId, String slug ) {}

    /**
     * Shared prologue for {@link #editComment} and {@link #deleteComment}: authorizes the
     * thread (action {@code "comment"} — both callers require it), parses the comment id, and
     * confirms the comment exists and belongs to the thread. Writes the appropriate error
     * response itself and returns {@code null} on any failure; callers must return immediately
     * in that case.
     */
    private CommentCtx authorizeComment( final HttpServletRequest request, final HttpServletResponse response,
                                         final String threadIdRaw, final String commentIdRaw ) throws IOException {
        final ThreadCtx ctx = authorizeThread( request, response, threadIdRaw, "comment" );
        if ( ctx == null ) return null;
        final UUID commentId = CommentInput.parseUuid( commentIdRaw );
        if ( commentId == null ) { servlet.sendError( response, HttpServletResponse.SC_BAD_REQUEST, "Invalid id: " + commentIdRaw ); return null; }
        final Optional< Comment > existing = servlet.commentStore().findComment( commentId );
        if ( existing.isEmpty() ) { servlet.sendNotFound( response, "Comment not found" ); return null; }
        if ( !existing.get().threadId().equals( ctx.threadId ) ) {
            servlet.sendNotFound( response, "Comment not found in this thread" );
            return null;
        }
        return new CommentCtx( ctx, commentId, existing.get() );
    }

    private record CommentCtx( ThreadCtx threadCtx, UUID commentId, Comment comment ) {}

    /** Whether the signed-in caller may edit the page: the trust snapshot stored with each comment. */
    private boolean authorCouldEdit( final HttpServletRequest request, final String pageName ) {
        return servlet.isAuthenticated( request ) && servlet.hasPagePermission( request, pageName, "edit" );
    }
}
