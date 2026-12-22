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
package com.wikantik.event;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.security.Principal;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class WikiSecurityEventTest {

    private static final Principal TEST_PRINCIPAL = () -> "TestUser";
    private static final Object TEST_SOURCE = new Object();

    static Stream<Arguments> eventTypes() {
        return Stream.of(
                Arguments.of( WikiSecurityEvent.LOGIN_AUTHENTICATED, "LOGIN_AUTHENTICATED", "login authenticated" ),
                Arguments.of( WikiSecurityEvent.LOGIN_ACCOUNT_EXPIRED, "LOGIN_ACCOUNT_EXPIRED", "login failed: expired account" ),
                Arguments.of( WikiSecurityEvent.LOGIN_CREDENTIAL_EXPIRED, "LOGIN_CREDENTIAL_EXPIRED", "login failed: credential expired" ),
                Arguments.of( WikiSecurityEvent.LOGIN_FAILED, "LOGIN_FAILED", "login failed" ),
                Arguments.of( WikiSecurityEvent.LOGOUT, "LOGOUT", "user logged out" ),
                Arguments.of( WikiSecurityEvent.PRINCIPAL_ADD, "PRINCIPAL_ADD", "new principal added" ),
                Arguments.of( WikiSecurityEvent.SESSION_EXPIRED, "SESSION_EXPIRED", "session expired" ),
                Arguments.of( WikiSecurityEvent.GROUP_ADD, "GROUP_ADD", "new group added" ),
                Arguments.of( WikiSecurityEvent.GROUP_REMOVE, "GROUP_REMOVE", "group removed" ),
                Arguments.of( WikiSecurityEvent.GROUP_CLEAR_GROUPS, "GROUP_CLEAR_GROUPS", "all groups cleared" ),
                Arguments.of( WikiSecurityEvent.ACCESS_ALLOWED, "ACCESS_ALLOWED", "access allowed" ),
                Arguments.of( WikiSecurityEvent.ACCESS_DENIED, "ACCESS_DENIED", "access denied" ),
                Arguments.of( WikiSecurityEvent.PROFILE_NAME_CHANGED, "PROFILE_NAME_CHANGED", "user profile name changed" ),
                Arguments.of( WikiSecurityEvent.PROFILE_SAVE, "PROFILE_SAVE", "user profile saved" )
        );
    }

    @ParameterizedTest( name = "eventName({0}) = {1}" )
    @MethodSource( "eventTypes" )
    void testEventName( final int type, final String expectedName, final String expectedDesc ) {
        final WikiSecurityEvent event = new WikiSecurityEvent( TEST_SOURCE, type, TEST_PRINCIPAL, null );
        assertEquals( expectedName, event.eventName( type ) );
    }

    @ParameterizedTest( name = "getTypeDescription({0}) = {2}" )
    @MethodSource( "eventTypes" )
    void testGetTypeDescription( final int type, final String expectedName, final String expectedDesc ) {
        final WikiSecurityEvent event = new WikiSecurityEvent( TEST_SOURCE, type, TEST_PRINCIPAL, null );
        assertEquals( expectedDesc, event.getTypeDescription() );
    }

    @Test
    void testIsValidType() {
        assertTrue( WikiSecurityEvent.isValidType( WikiSecurityEvent.LOGIN_AUTHENTICATED ) );
        assertTrue( WikiSecurityEvent.isValidType( WikiSecurityEvent.ACCESS_DENIED ) );
        assertTrue( WikiSecurityEvent.isValidType( WikiSecurityEvent.PROFILE_SAVE ) );
        // Note: isValidType uses a range check in the parent class, so many ints are "valid"
    }

    @Test
    void testConstructorAndAccessors() {
        final Object target = "TestPage";
        final WikiSecurityEvent event = new WikiSecurityEvent( TEST_SOURCE, WikiSecurityEvent.ACCESS_ALLOWED, TEST_PRINCIPAL, target );

        assertEquals( WikiSecurityEvent.ACCESS_ALLOWED, event.getType() );
        assertEquals( TEST_PRINCIPAL, event.getPrincipal() );
        assertEquals( target, event.getTarget() );
        assertEquals( TEST_SOURCE, event.getSource() );
    }

    @Test
    void testToStringContainsPrincipalAndTarget() {
        final WikiSecurityEvent event = new WikiSecurityEvent( TEST_SOURCE, WikiSecurityEvent.ACCESS_DENIED, TEST_PRINCIPAL, "SecretPage" );
        final String str = event.toString();
        assertTrue( str.contains( "TestUser" ), "toString should include principal name" );
        assertTrue( str.contains( "SecretPage" ), "toString should include target" );
    }

    @Test
    void testToStringWithNullPrincipal() {
        final WikiSecurityEvent event = new WikiSecurityEvent( TEST_SOURCE, WikiSecurityEvent.SESSION_EXPIRED, null, null );
        // Should not throw NPE
        assertNotNull( event.toString() );
    }

    @org.junit.jupiter.api.Test
    void attributesAreCarriedAndDefaultToEmpty() {
        final java.security.Principal alice = () -> "alice";
        final WikiSecurityEvent withAttrs = new WikiSecurityEvent(
            this, WikiSecurityEvent.ACCESS_DENIED, alice, "target",
            java.util.Map.of( "reason", "acl-denied", "authStatus", "authenticated" ) );
        org.junit.jupiter.api.Assertions.assertEquals( "acl-denied", withAttrs.getAttributes().get( "reason" ) );
        org.junit.jupiter.api.Assertions.assertEquals( "authenticated", withAttrs.getAttributes().get( "authStatus" ) );

        // The pre-existing 4-arg constructor yields an empty (non-null) attribute map.
        final WikiSecurityEvent noAttrs = new WikiSecurityEvent(
            this, WikiSecurityEvent.LOGOUT, alice, null );
        org.junit.jupiter.api.Assertions.assertTrue( noAttrs.getAttributes().isEmpty() );
    }

    @AfterEach
    void resetSecurityLogLevel() {
        Configurator.setLevel( "SecurityLog", ( Level ) null );
    }

    @Test
    void constructorLogsAtWarnForAccountExpiryEvents() {
        // By default the SecurityLog logger is not enabled for WARN, so this exercises
        // the LOG.isEnabled(Level.WARN) branch when explicitly raised.
        Configurator.setLevel( "SecurityLog", Level.WARN );
        final WikiSecurityEvent event = new WikiSecurityEvent(
                TEST_SOURCE, WikiSecurityEvent.LOGIN_ACCOUNT_EXPIRED, TEST_PRINCIPAL, null );
        assertEquals( WikiSecurityEvent.LOGIN_ACCOUNT_EXPIRED, event.getType() );
    }

    @Test
    void constructorLogsAtInfoForAuthenticatedEvents() {
        Configurator.setLevel( "SecurityLog", Level.INFO );
        final WikiSecurityEvent event = new WikiSecurityEvent(
                TEST_SOURCE, WikiSecurityEvent.LOGIN_AUTHENTICATED, TEST_PRINCIPAL, null );
        assertEquals( WikiSecurityEvent.LOGIN_AUTHENTICATED, event.getType() );
    }

    @Test
    void threeArgConstructorDelegatesWithNullPrincipal() {
        final WikiSecurityEvent event = new WikiSecurityEvent( TEST_SOURCE, WikiSecurityEvent.ACCESS_DENIED, "target" );
        assertNull( event.getPrincipal() );
        assertEquals( "target", event.getTarget() );
    }

    @Test
    void anExplicitlyNullAttributeMapIsNormalisedToEmpty() {
        final WikiSecurityEvent event = new WikiSecurityEvent(
                TEST_SOURCE, WikiSecurityEvent.ACCESS_DENIED, TEST_PRINCIPAL, "t", null );
        assertTrue( event.getAttributes().isEmpty() );
    }

    @Test
    void attributesAreCopiedSoLaterChangesToTheCallersMapDoNotLeakIn() {
        final java.util.Map< String, String > mine = new java.util.HashMap<>();
        mine.put( "reason", "acl-denied" );
        final WikiSecurityEvent event = new WikiSecurityEvent(
                TEST_SOURCE, WikiSecurityEvent.ACCESS_DENIED, TEST_PRINCIPAL, "t", mine );
        mine.put( "reason", "tampered" );
        mine.put( "extra", "x" );
        assertEquals( java.util.Map.of( "reason", "acl-denied" ), event.getAttributes() );
        assertThrows( UnsupportedOperationException.class, () -> event.getAttributes().put( "k", "v" ) );
    }

    @Test
    void aNullSourceIsRefused() {
        assertThrows( IllegalArgumentException.class,
                () -> new WikiSecurityEvent( null, WikiSecurityEvent.LOGIN_FAILED, TEST_PRINCIPAL, null ) );
    }

    // ---- security log level: a stateless request's login is DEBUG, everything else unchanged ----

    /** Captures the SecurityLog lines (level + message) written while {@code action} runs. */
    private static java.util.List< String > securityLogDuring( final Runnable action ) {
        final java.util.List< String > lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        final org.apache.logging.log4j.core.appender.AbstractAppender capture =
            new org.apache.logging.log4j.core.appender.AbstractAppender( "SecurityLevelCapture", null, null, true,
                org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY ) {
                @Override
                public void append( final org.apache.logging.log4j.core.LogEvent event ) {
                    lines.add( event.getLevel() + " " + event.getMessage().getFormattedMessage() );
                }
            };
        final org.apache.logging.log4j.core.LoggerContext ctx =
            ( org.apache.logging.log4j.core.LoggerContext ) org.apache.logging.log4j.LogManager.getContext( false );
        final org.apache.logging.log4j.core.config.Configuration config = ctx.getConfiguration();
        org.apache.logging.log4j.core.config.LoggerConfig own = config.getLoggerConfig( "SecurityLog" );
        final boolean created = !"SecurityLog".equals( own.getName() );
        if ( created ) {
            own = new org.apache.logging.log4j.core.config.LoggerConfig( "SecurityLog", Level.ALL, false );
            config.addLogger( "SecurityLog", own );
        }
        final Level previous = own.getLevel();
        capture.start();
        own.addAppender( capture, Level.ALL, null );
        own.setLevel( Level.ALL );
        ctx.updateLoggers();
        try {
            action.run();
        } finally {
            own.removeAppender( capture.getName() );
            own.setLevel( previous );
            if ( created ) {
                config.removeLogger( "SecurityLog" );
            }
            ctx.updateLoggers();
            capture.stop();
        }
        return lines;
    }

    private static java.util.List< String > levels( final java.util.List< String > lines ) {
        return lines.stream().map( l -> l.substring( 0, l.indexOf( ' ' ) ) ).toList();
    }

    @Test
    void aLoginIsLoggedAtInfo() {
        final java.util.List< String > lines = securityLogDuring(
            () -> new WikiSecurityEvent( TEST_SOURCE, WikiSecurityEvent.LOGIN_AUTHENTICATED, TEST_PRINCIPAL, "s" ) );
        assertEquals( java.util.List.of( "INFO", "DEBUG" ), levels( lines ) );
    }

    @Test
    void aStatelessRequestsLoginIsLoggedAtDebugOnly() {
        final java.util.List< String > lines = securityLogDuring( () -> new WikiSecurityEvent( TEST_SOURCE,
            WikiSecurityEvent.LOGIN_AUTHENTICATED, TEST_PRINCIPAL, "s",
            java.util.Map.of( WikiSecurityEvent.ATTR_REQUEST_SCOPED, "true" ) ) );
        assertEquals( java.util.List.of( "DEBUG" ), levels( lines ) );
        assertTrue( lines.get( 0 ).contains( "LOGIN_AUTHENTICATED" ) && lines.get( 0 ).contains( "TestUser" ), lines.toString() );
    }

    @Test
    void aStatelessRequestsFailureKeepsItsLevel() {
        final java.util.List< String > lines = securityLogDuring( () -> new WikiSecurityEvent( TEST_SOURCE,
            WikiSecurityEvent.LOGIN_FAILED, TEST_PRINCIPAL, "s",
            java.util.Map.of( WikiSecurityEvent.ATTR_REQUEST_SCOPED, "true" ) ) );
        assertEquals( "ERROR", levels( lines ).get( 0 ) );
    }
}
