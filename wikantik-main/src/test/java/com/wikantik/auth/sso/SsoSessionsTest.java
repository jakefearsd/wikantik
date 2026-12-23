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
package com.wikantik.auth.sso;

import com.wikantik.auth.login.LoginTokenStore;
import com.wikantik.auth.login.ProviderSession;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Which browser sessions a sign-out at the identity provider ends. */
class SsoSessionsTest {

    private static final String REALM = "https://auth.example/realms/accounts";
    private static final Instant SIGNED_IN = Instant.parse( "2026-12-23T12:00:00Z" );

    private Instant now = SIGNED_IN.plusSeconds( 10 );
    private SsoSessions sessions;
    private LoginTokenStore records;

    @BeforeEach
    void setUp() {
        sessions = new SsoSessions( new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone( final java.time.ZoneId zone ) { return this; }
            @Override public Instant instant() { return now; }
        } );
        records = mock( LoginTokenStore.class );
    }

    /** An HTTP session that tells its attributes when they come and go, as the container does. */
    static HttpSession browser() {
        final Map< String, Object > attributes = new HashMap<>();
        final HttpSession session = mock( HttpSession.class );
        when( session.getAttribute( anyString() ) ).thenAnswer( inv -> attributes.get( inv.getArgument( 0, String.class ) ) );
        doAnswer( inv -> {
            final String name = inv.getArgument( 0 );
            final Object value = inv.getArgument( 1 );
            if( value instanceof HttpSessionBindingListener l ) {
                l.valueBound( new HttpSessionBindingEvent( session, name, value ) );
            }
            unbound( session, name, attributes.put( name, value ) );
            return null;
        } ).when( session ).setAttribute( anyString(), any() );
        doAnswer( inv -> {
            unbound( session, inv.getArgument( 0 ), attributes.remove( inv.getArgument( 0, String.class ) ) );
            return null;
        } ).when( session ).removeAttribute( anyString() );
        doAnswer( inv -> {
            final Map< String, Object > gone = new HashMap<>( attributes );
            attributes.clear();
            gone.forEach( ( name, value ) -> unbound( session, name, value ) );
            return null;
        } ).when( session ).invalidate();
        return session;
    }

    private static void unbound( final HttpSession session, final String name, final Object value ) {
        if( value instanceof HttpSessionBindingListener l ) {
            l.valueUnbound( new HttpSessionBindingEvent( session, name, value ) );
        }
    }

    private static ProviderSession session( final String sid, final String subject ) {
        return new ProviderSession( REALM, sid, subject, SIGNED_IN );
    }

    private ProviderSession signOut( final String sid, final String subject ) {
        return new ProviderSession( REALM, sid, subject, now );
    }

    private HttpSession signedIn( final String sid, final String subject ) {
        final HttpSession browser = browser();
        assertTrue( sessions.bind( browser, session( sid, subject ) ) );
        return browser;
    }

    @Test
    void aSignOutEndsItsOwnBrowserOnly() throws Exception {
        final HttpSession one = signedIn( "s1", "alice" );
        final HttpSession two = signedIn( "s2", "alice" );
        final HttpSession elsewhere = browser();
        sessions.bind( elsewhere, new ProviderSession( "https://other.example", "s1", "alice", SIGNED_IN ) );

        assertEquals( 1, sessions.end( signOut( "s1", "alice" ), records ) );

        verify( one ).invalidate();
        verify( two, never() ).invalidate();
        verify( elsewhere, never() ).invalidate();
        verify( records ).deleteFor( signOut( "s1", "alice" ) );
        assertEquals( 0, sessions.end( signOut( "s1", "alice" ), records ), "and it is gone from the index" );
    }

    /** The sign-out has looked for sessions, or is about to, when this one signs in: it must be told. */
    @Test
    void aSignInDuringTheSignOutIsToldOfIt() throws Exception {
        final HttpSession late = browser();
        when( records.deleteFor( any( ProviderSession.class ) ) ).thenAnswer( inv -> {
            assertFalse( sessions.bind( late, session( "s1", "alice" ) ), "the sign-out is remembered first" );
            return 0;
        } );
        sessions.end( signOut( "s1", "alice" ), records );
        verify( records ).deleteFor( any( ProviderSession.class ) );
    }

    @Test
    void aSignOutDuringTheSignInIsSeen() {
        final HttpSession browser = browser();
        final HttpSession interrupted = mock( HttpSession.class );
        doAnswer( inv -> {
            sessions.end( signOut( "s1", "alice" ), records );
            browser.setAttribute( inv.getArgument( 0 ), inv.getArgument( 1 ) );
            return null;
        } ).when( interrupted ).setAttribute( anyString(), any() );
        assertFalse( sessions.bind( interrupted, session( "s1", "alice" ) ), "the sign-out is looked for last" );
    }

    @Test
    void aSessionThatIsOverCannotBeTied() {
        final HttpSession over = mock( HttpSession.class );
        org.mockito.Mockito.doThrow( new IllegalStateException( "invalidated" ) ).when( over ).setAttribute( anyString(), any() );
        assertFalse( sessions.bind( over, session( "s1", "alice" ) ) );
        assertFalse( sessions.bind( null, session( "s1", "alice" ) ) );
    }

    @Test
    void withoutASessionIdEverySessionOfThePersonEnds() throws Exception {
        final HttpSession one = signedIn( "s1", "alice" );
        final HttpSession two = signedIn( "s2", "alice" );
        final HttpSession bob = signedIn( "s3", "bob" );

        assertEquals( 2, sessions.end( signOut( null, "alice" ), records ) );

        verify( one ).invalidate();
        verify( two ).invalidate();
        verify( bob, never() ).invalidate();
    }

    @Test
    void anExpiredOrUnboundSessionIsForgotten() throws Exception {
        final HttpSession expired = signedIn( "s1", "alice" );
        expired.invalidate();
        final HttpSession password = signedIn( "s1", "alice" );
        final var request = mock( jakarta.servlet.http.HttpServletRequest.class );
        when( request.getSession( false ) ).thenReturn( password );
        assertEquals( "s1", SsoSessions.of( request ).orElseThrow().sid() );
        SsoSessions.forget( request );

        assertTrue( SsoSessions.of( request ).isEmpty() );
        assertEquals( 0, sessions.end( signOut( "s1", "alice" ), records ) );
        verify( password, never() ).invalidate();
    }

    @Test
    void aRenewedSessionIsFoundWhereItsAttributesWent() throws Exception {
        final HttpSession old = signedIn( "s1", "alice" );
        final Object binding = old.getAttribute( SsoSessions.ATTRIBUTE );
        old.invalidate();
        final HttpSession renewed = browser();
        renewed.setAttribute( SsoSessions.ATTRIBUTE, binding );

        assertEquals( 1, sessions.end( signOut( "s1", "alice" ), records ) );
        verify( renewed ).invalidate();
    }

    @Test
    void aSignOutThatOvertakesItsSignInIsRememberedForAMinute() throws Exception {
        sessions.end( signOut( "s1", "alice" ), records );

        assertFalse( sessions.bind( browser(), session( "s1", "alice" ) ) );
        assertTrue( sessions.bind( browser(), session( "s2", "alice" ) ), "another browser" );
        now = now.plusSeconds( 61 );
        assertTrue( sessions.bind( browser(), session( "s1", "alice" ) ) );
    }

    @Test
    void signingInAgainRightAfterSigningOutEverywhereWorks() throws Exception {
        sessions.end( signOut( null, "alice" ), records );

        assertFalse( sessions.bind( browser(), session( "s1", "alice" ) ), "signed in before the sign-out" );
        assertTrue( sessions.bind( browser(), new ProviderSession( REALM, "s2", "alice", now.plusSeconds( 1 ) ) ) );
    }

    @Test
    void theMemoryIsBounded() throws Exception {
        for( int i = 0; i <= SsoSessions.REMEMBERED; i++ ) {
            sessions.end( signOut( "s" + i, "alice" ), records );
        }
        assertFalse( sessions.hasEnded( session( "s0", "alice" ) ) );
        assertTrue( sessions.hasEnded( session( "s1", "alice" ) ) );
    }

    @Test
    void oneSessionThatIsOverAlreadyDoesNotStopTheRest() throws Exception {
        final HttpSession over = signedIn( "s1", "alice" );
        doThrow( new IllegalStateException( "already invalidated" ) ).when( over ).invalidate();
        final HttpSession two = signedIn( "s1", "alice" );
        final HttpSession three = signedIn( "s1", "alice" );

        sessions.end( signOut( "s1", "alice" ), records );

        verify( two ).invalidate();
        verify( three ).invalidate();
    }

    @Test
    void aDatabaseThatIsDownDoesNotKeepSessionsAlive() throws Exception {
        final HttpSession one = signedIn( "s1", "alice" );
        when( records.deleteFor( any( ProviderSession.class ) ) ).thenThrow( new SQLException( "down" ) );

        assertThrows( SQLException.class, () -> sessions.end( signOut( "s1", "alice" ), records ) );
        verify( one ).invalidate();
    }

    @Test
    void norDoesAPoolThatRefusesConnections() throws Exception {
        final HttpSession one = signedIn( "s1", "alice" );
        when( records.deleteFor( any( ProviderSession.class ) ) ).thenThrow( new IllegalStateException( "pool closed" ) );

        assertThrows( SQLException.class, () -> sessions.end( signOut( "s1", "alice" ), records ) );
        verify( one ).invalidate();
    }

    @Test
    void withoutARecordStoreTheSessionsStillEnd() throws Exception {
        signedIn( "s1", "alice" );
        assertEquals( 1, sessions.end( signOut( "s1", "alice" ), null ) );
    }
}
