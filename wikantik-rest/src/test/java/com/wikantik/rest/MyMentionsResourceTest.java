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

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.wikantik.HttpMockFactory;
import com.wikantik.WikiSubsystems;
import com.wikantik.api.comments.MentionFeedItem;
import com.wikantik.api.identity.PublicIdentity;
import com.wikantik.auth.subsystem.AuthSubsystem;
import com.wikantik.comments.mentions.MentionFeedDao;
import com.wikantik.comments.mentions.MentionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MyMentionsResourceTest {

    private final Gson gson = new Gson();
    private MentionFeedDao feed;
    private MentionService svc;
    private PublicIdentity identity;
    private MyMentionsResource servlet;

    @BeforeEach
    void setUp() {
        feed = Mockito.mock( MentionFeedDao.class );
        svc = Mockito.mock( MentionService.class );

        servlet = Mockito.spy( new MyMentionsResource( null ) );
        Mockito.doReturn( feed ).when( servlet ).mentionFeed();
        Mockito.doReturn( svc ).when( servlet ).mentionService();
        Mockito.doReturn( true ).when( servlet ).isAuthenticated( Mockito.any() );
        Mockito.doReturn( "alice" ).when( servlet ).currentUser( Mockito.any() );
        Mockito.doReturn( Optional.of( "FooPage" ) ).when( servlet ).resolveSlug( Mockito.anyString() );

        // A stored principal is shown as itself unless a test says otherwise; every page is viewable.
        identity = Mockito.mock( PublicIdentity.class );
        Mockito.when( identity.displayName( Mockito.any() ) ).thenAnswer( inv -> inv.getArgument( 0 ) );
        Mockito.doReturn( identity ).when( servlet ).publicIdentity();
        Mockito.doReturn( true ).when( servlet ).hasPagePermission(
                Mockito.any(), Mockito.anyString(), Mockito.anyString() );
    }

    // ---- display names + snippet visibility ----

    private MentionFeedItem item( final String canonicalId, final String snippet, final String mentionedBy ) {
        return new MentionFeedItem( UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), canonicalId, null,
                snippet, mentionedBy, false, Instant.parse( "2026-05-01T12:00:00Z" ), null, false );
    }

    private JsonArray feedOf( final MentionFeedItem... items ) throws Exception {
        Mockito.when( feed.list( Mockito.eq( "alice" ), Mockito.any(), Mockito.anyInt(), Mockito.any() ) )
                .thenReturn( List.of( items ) );
        return invokeGet( null, null ).getAsJsonArray( "mentions" );
    }

    @Test
    void mentionedBy_is_the_display_name_never_the_stored_login() throws Exception {
        Mockito.when( identity.displayName( "leak-probe@example.test" ) ).thenReturn( "Leak Probe" );
        final JsonArray mentions = feedOf( item( "CID-1", "hello", "leak-probe@example.test" ) );
        assertEquals( "Leak Probe", mentions.get( 0 ).getAsJsonObject().get( "mentionedBy" ).getAsString() );
        assertFalse( mentions.toString().contains( "example.test" ), "the login must not appear: " + mentions );
    }

    @Test
    void mentionFromAgentIsLabelled() throws Exception {
        final MentionFeedItem agent = new MentionFeedItem( UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "CID-1", null, "agent says", "agent:wikantik-cli", false,
                Instant.parse( "2026-05-01T12:00:00Z" ), null, true );
        final JsonObject m = feedOf( agent ).get( 0 ).getAsJsonObject();
        assertEquals( "wikantik-cli", m.get( "mentionedBy" ).getAsString() );
        assertTrue( m.get( "viaAgent" ).getAsBoolean() );
        Mockito.verify( identity, Mockito.never() ).displayName( "agent:wikantik-cli" );
    }

    @Test
    void mentionFromMemberWithAgentPrefixIsNotLabelledAsAgent() throws Exception {
        Mockito.when( identity.displayName( "agent:sneaky" ) ).thenReturn( "Sneaky Person" );
        final JsonObject m = feedOf( item( "CID-1", "hi", "agent:sneaky" ) ).get( 0 ).getAsJsonObject();
        assertEquals( "Sneaky Person", m.get( "mentionedBy" ).getAsString() );
        assertFalse( m.get( "viaAgent" ).getAsBoolean() );
    }

    @Test
    void snippet_is_included_when_the_recipient_can_view_the_page() throws Exception {
        final JsonArray mentions = feedOf( item( "CID-1", "see this", "bob" ) );
        assertEquals( "see this", mentions.get( 0 ).getAsJsonObject().get( "snippet" ).getAsString() );
        Mockito.verify( servlet ).hasPagePermission( Mockito.any(), Mockito.eq( "FooPage" ), Mockito.eq( "view" ) );
    }

    @Test
    void snippet_is_omitted_when_the_recipient_cannot_view_the_page() throws Exception {
        Mockito.doReturn( false ).when( servlet ).hasPagePermission(
                Mockito.any(), Mockito.eq( "FooPage" ), Mockito.eq( "view" ) );
        final JsonArray mentions = feedOf( item( "CID-1", "a restricted discussion", "bob" ) );
        final JsonObject m = mentions.get( 0 ).getAsJsonObject();
        assertFalse( m.has( "snippet" ), "snippet must be omitted: " + m );
        assertFalse( mentions.toString().contains( "restricted discussion" ), mentions.toString() );
        // The row itself stays, so the recipient still sees that they were mentioned and by whom.
        assertEquals( "bob", m.get( "mentionedBy" ).getAsString() );
        assertEquals( "FooPage", m.get( "pageName" ).getAsString() );
    }

    @Test
    void view_permission_is_checked_per_row() throws Exception {
        Mockito.doReturn( Optional.of( "OpenPage" ) ).when( servlet ).resolveSlug( "CID-OPEN" );
        Mockito.doReturn( Optional.of( "SecretPage" ) ).when( servlet ).resolveSlug( "CID-SECRET" );
        Mockito.doReturn( false ).when( servlet ).hasPagePermission(
                Mockito.any(), Mockito.eq( "SecretPage" ), Mockito.anyString() );
        final JsonArray mentions = feedOf(
                item( "CID-OPEN", "open words", "bob" ), item( "CID-SECRET", "secret words", "bob" ) );
        assertEquals( "open words", mentions.get( 0 ).getAsJsonObject().get( "snippet" ).getAsString() );
        assertFalse( mentions.get( 1 ).getAsJsonObject().has( "snippet" ) );
    }

    @Test
    void snippet_is_withheld_when_the_page_no_longer_resolves() throws Exception {
        Mockito.doReturn( Optional.empty() ).when( servlet ).resolveSlug( "CID-GONE" );
        final JsonObject m = feedOf( item( "CID-GONE", "orphaned words", "bob" ) ).get( 0 ).getAsJsonObject();
        assertFalse( m.has( "snippet" ), "an unresolvable page cannot be permission-checked: " + m );
        assertEquals( "CID-GONE", m.get( "pageName" ).getAsString(), "existing fallback to the canonical id" );
    }

    @Test
    void publicIdentityDelegatesToAuthSubsystem() {
        final PublicIdentity expected = Mockito.mock( PublicIdentity.class );
        final AuthSubsystem.Services auth = Mockito.mock( AuthSubsystem.Services.class );
        Mockito.when( auth.publicIdentity() ).thenReturn( expected );
        final MyMentionsResource plain = new MyMentionsResource( null ) {
            @Override protected WikiSubsystems getSubsystems() {
                final WikiSubsystems subs = Mockito.mock( WikiSubsystems.class );
                Mockito.when( subs.auth() ).thenReturn( auth );
                return subs;
            }
        };
        assertSame( expected, plain.publicIdentity() );
    }

    // ---- 1, 2: auth gating ----

    @Test
    void unauthenticated_GET_returns_401() throws Exception {
        Mockito.doReturn( false ).when( servlet ).isAuthenticated( Mockito.any() );
        final JsonObject res = invokeGet( null, null );
        assertTrue( res.get( "error" ).getAsBoolean() );
        assertEquals( 401, res.get( "status" ).getAsInt() );
    }

    @Test
    void unauthenticated_POST_returns_401() throws Exception {
        Mockito.doReturn( false ).when( servlet ).isAuthenticated( Mockito.any() );
        final JsonObject res = invokePost( "/mark-all-read" );
        assertTrue( res.get( "error" ).getAsBoolean() );
        assertEquals( 401, res.get( "status" ).getAsInt() );
    }

    // ---- 3: list endpoint shape ----

    @Test
    void list_returns_mentions_for_currentUser() throws Exception {
        final UUID id = UUID.randomUUID();
        final UUID threadId = UUID.randomUUID();
        final UUID commentId = UUID.randomUUID();
        final Instant when = Instant.parse( "2026-05-01T12:00:00Z" );
        final MentionFeedItem item = new MentionFeedItem(
                id, threadId, commentId, "CID-123", null,
                "hello @alice", "bob", false, when, null, false );
        Mockito.when( feed.list( Mockito.eq( "alice" ), Mockito.eq( MentionFeedDao.Status.ALL ),
                Mockito.anyInt(), Mockito.any() ) ).thenReturn( List.of( item ) );

        final JsonObject res = invokeGet( null, null );
        final JsonArray mentions = res.getAsJsonArray( "mentions" );
        assertEquals( 1, mentions.size() );
        final JsonObject m = mentions.get( 0 ).getAsJsonObject();
        assertEquals( id.toString(), m.get( "id" ).getAsString() );
        assertEquals( threadId.toString(), m.get( "threadId" ).getAsString() );
        assertEquals( commentId.toString(), m.get( "commentId" ).getAsString() );
        assertEquals( "CID-123", m.get( "canonicalId" ).getAsString() );
        assertEquals( "FooPage", m.get( "pageName" ).getAsString() );
        assertEquals( "hello @alice", m.get( "snippet" ).getAsString() );
        assertEquals( "bob", m.get( "mentionedBy" ).getAsString(), "shown as-is while identity maps it to itself" );
        assertFalse( m.get( "isOwnerMention" ).getAsBoolean() );
        assertEquals( "2026-05-01T12:00:00Z", m.get( "mentionedAt" ).getAsString() );
        // Gson omits nulls by default; readAt is null in our fixture so either
        // absent or JsonNull is acceptable.
        assertTrue( !m.has( "readAt" ) || m.get( "readAt" ).isJsonNull() );
    }

    // ---- 4: status=unread maps to UNREAD ----

    @Test
    void list_with_status_unread_passes_UNREAD_to_dao() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(), Mockito.anyInt(), Mockito.any() ) )
                .thenReturn( List.of() );
        invokeGet( "unread", null );
        final ArgumentCaptor< MentionFeedDao.Status > status =
                ArgumentCaptor.forClass( MentionFeedDao.Status.class );
        Mockito.verify( feed ).list( Mockito.eq( "alice" ), status.capture(), Mockito.anyInt(), Mockito.any() );
        assertEquals( MentionFeedDao.Status.UNREAD, status.getValue() );
    }

    // ---- 5: unread-count ----

    @Test
    void unread_count_returns_count() throws Exception {
        Mockito.when( svc.unreadCount( "alice" ) ).thenReturn( 7 );
        final JsonObject res = invokeGetPath( "/unread-count" );
        assertEquals( 7, res.get( "count" ).getAsInt() );
    }

    // ---- 6: mark-one ----

    @Test
    void mark_one_read_ok_when_service_returns_true() throws Exception {
        final UUID id = UUID.randomUUID();
        Mockito.when( svc.markRead( id, "alice" ) ).thenReturn( true );
        final JsonObject res = invokePost( "/" + id + "/read" );
        assertTrue( res.get( "ok" ).getAsBoolean() );
    }

    @Test
    void mark_one_read_403_when_service_returns_false() throws Exception {
        final UUID id = UUID.randomUUID();
        Mockito.when( svc.markRead( id, "alice" ) ).thenReturn( false );
        final JsonObject res = invokePost( "/" + id + "/read" );
        assertTrue( res.get( "error" ).getAsBoolean() );
        assertEquals( 403, res.get( "status" ).getAsInt() );
    }

    // ---- 7: mark-all ----

    @Test
    void mark_all_read_returns_updated_count() throws Exception {
        Mockito.when( svc.markAllRead( "alice" ) ).thenReturn( 3 );
        final JsonObject res = invokePost( "/mark-all-read" );
        assertEquals( 3, res.get( "updated" ).getAsInt() );
    }

    // ---- 8: invalid UUID ----

    @Test
    void mark_one_read_invalid_uuid_returns_400() throws Exception {
        final JsonObject res = invokePost( "/not-a-uuid/read" );
        assertTrue( res.get( "error" ).getAsBoolean() );
        assertEquals( 400, res.get( "status" ).getAsInt() );
    }

    // ---- 9: unknown routes ----

    @Test
    void GET_unknown_subpath_is_404() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(), Mockito.anyInt(), Mockito.any() ) )
                .thenReturn( List.of() );
        final JsonObject res = invokeGet( null, null, null, "/no-such" );
        assertTrue( res.get( "error" ).getAsBoolean() );
        assertEquals( 404, res.get( "status" ).getAsInt() );
    }

    @Test
    void POST_unknown_subpath_is_404() throws Exception {
        final JsonObject res = invokePost( "/no-such" );
        assertTrue( res.get( "error" ).getAsBoolean() );
        assertEquals( 404, res.get( "status" ).getAsInt() );
    }

    /** Characterisation of path dispatch edges: what each odd path answers, pinned before the PathRouteTable move. */
    @Test
    void path_dispatch_edges_are_pinned() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(), Mockito.anyInt(), Mockito.any() ) )
                .thenReturn( List.of() );
        Mockito.when( svc.unreadCount( Mockito.anyString() ) ).thenReturn( 3 );
        assertTrue( invokeGetPath( "/" ).has( "mentions" ), "a bare slash is the list" );
        assertEquals( 3, invokeGetPath( "/unread-count/" ).get( "count" ).getAsInt(),
                "a trailing slash is ignored" );
        assertEquals( 404, invokeGetPath( "/unread-count/extra" ).get( "status" ).getAsInt() );
        assertEquals( 404, invokePost( "/a/b/c" ).get( "status" ).getAsInt() );
        assertEquals( 404, invokePost( "/read" ).get( "status" ).getAsInt(), "'read' alone names no mention" );
        assertEquals( 404, invokePost( "/" ).get( "status" ).getAsInt(), "POST has no bare-slash route" );
    }

    /**
     * Pinned in 2.7.4: the route table drops empty path segments (as Tomcat collapses {@code //}). {@code //read}
     * used to reach markOneRead with an empty id; it is now plain {@code /read}, a 404, and a doubled slash before a
     * real id marks that mention read.
     */
    @Test
    void doubled_slashes_are_dropped_before_dispatch() throws Exception {
        final UUID id = UUID.randomUUID();
        Mockito.when( svc.markRead( id, "alice" ) ).thenReturn( true );

        assertEquals( 404, invokePost( "//read" ).get( "status" ).getAsInt() );
        assertTrue( invokePost( "//" + id + "/read" ).get( "ok" ).getAsBoolean() );
        Mockito.verify( svc, Mockito.never() ).markRead( Mockito.isNull(), Mockito.anyString() );
    }

    // ---- 10: parseInstant + clampLimit branches ----

    @Test
    void list_with_valid_before_cursor_is_forwarded_to_dao() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(),
                Mockito.anyInt(), Mockito.any() ) ).thenReturn( List.of() );
        invokeGet( null, "2026-05-01T12:00:00Z", null, null );
        final ArgumentCaptor< Optional > before = ArgumentCaptor.forClass( Optional.class );
        Mockito.verify( feed ).list( Mockito.eq( "alice" ), Mockito.any(),
                Mockito.anyInt(), before.capture() );
        assertTrue( before.getValue().isPresent() );
        assertEquals( Instant.parse( "2026-05-01T12:00:00Z" ), before.getValue().get() );
    }

    @Test
    void list_with_invalid_before_cursor_drops_it() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(),
                Mockito.anyInt(), Mockito.any() ) ).thenReturn( List.of() );
        invokeGet( null, "not-a-timestamp", null, null );
        final ArgumentCaptor< Optional > before = ArgumentCaptor.forClass( Optional.class );
        Mockito.verify( feed ).list( Mockito.eq( "alice" ), Mockito.any(),
                Mockito.anyInt(), before.capture() );
        assertTrue( before.getValue().isEmpty(), "garbage timestamps must drop to Optional.empty()" );
    }

    @Test
    void list_with_invalid_limit_falls_back_to_default() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(),
                Mockito.anyInt(), Mockito.any() ) ).thenReturn( List.of() );
        invokeGet( null, null, "garbage", null );
        // DEFAULT_LIMIT = 25; verify it's the value passed through.
        Mockito.verify( feed ).list( Mockito.eq( "alice" ), Mockito.any(),
                Mockito.eq( 25 ), Mockito.any() );
    }

    @Test
    void list_with_valid_numeric_limit_is_clamped_to_max() throws Exception {
        Mockito.when( feed.list( Mockito.anyString(), Mockito.any(),
                Mockito.anyInt(), Mockito.any() ) ).thenReturn( List.of() );
        // limit=999 → clamped to MAX_LIMIT=50; exercises the success path of clampLimit.
        invokeGet( null, null, "999", null );
        Mockito.verify( feed ).list( Mockito.eq( "alice" ), Mockito.any(),
                Mockito.eq( 50 ), Mockito.any() );
    }

    @Test
    void list_returns_null_mentionedAt_when_dao_row_has_null_timestamp() throws Exception {
        // Cover the `mentionedAt() == null ? null : .toString()` branch in list().
        final UUID id = UUID.randomUUID();
        final UUID threadId = UUID.randomUUID();
        final UUID commentId = UUID.randomUUID();
        final MentionFeedItem item = new MentionFeedItem(
                id, threadId, commentId, "CID-123", null,
                "snippet", "bob", false, /* mentionedAt */ null, /* readAt */ null, false );
        Mockito.when( feed.list( Mockito.eq( "alice" ), Mockito.any(), Mockito.anyInt(), Mockito.any() ) )
                .thenReturn( List.of( item ) );
        final JsonObject res = invokeGet( null, null );
        final JsonObject m = res.getAsJsonArray( "mentions" ).get( 0 ).getAsJsonObject();
        assertTrue( !m.has( "mentionedAt" ) || m.get( "mentionedAt" ).isJsonNull(),
                "null timestamp must remain null in the JSON response" );
    }

    // ---- helpers ----

    private JsonObject invokeGet( final String status, final String before ) throws Exception {
        return invokeGet( status, before, null, null );
    }

    private JsonObject invokeGet( final String status, final String before,
                                  final String limit, final String pathInfo ) throws Exception {
        final HttpServletRequest req = HttpMockFactory.createHttpRequest( "/api/me/mentions" );
        Mockito.doReturn( pathInfo ).when( req ).getPathInfo();
        Mockito.doReturn( status ).when( req ).getParameter( "status" );
        Mockito.doReturn( before ).when( req ).getParameter( "before" );
        Mockito.doReturn( limit ).when( req ).getParameter( "limit" );
        Mockito.doReturn( "GET" ).when( req ).getMethod();
        final HttpServletResponse resp = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( resp ).getWriter();
        RestTestSupport.service( servlet, req, resp );
        final String body = sw.toString();
        assertNotNull( body );
        return gson.fromJson( body.isBlank() ? "{}" : body, JsonObject.class );
    }

    private JsonObject invokeGetPath( final String pathInfo ) throws Exception {
        return invokeGet( null, null, null, pathInfo );
    }

    private JsonObject invokePost( final String pathInfo ) throws Exception {
        final HttpServletRequest req = HttpMockFactory.createHttpRequest( "/api/me/mentions" );
        Mockito.doReturn( pathInfo ).when( req ).getPathInfo();
        Mockito.doReturn( "POST" ).when( req ).getMethod();
        final HttpServletResponse resp = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( resp ).getWriter();
        RestTestSupport.service( servlet, req, resp );
        final String body = sw.toString();
        assertNotNull( body );
        return gson.fromJson( body.isBlank() ? "{}" : body, JsonObject.class );
    }
}
