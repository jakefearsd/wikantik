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

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which browser sessions lose their assertion when the provider reports a sign-out. */
class SsoAssertionsTest {

    private final SsoAssertions assertions = new SsoAssertions();

    private static SsoAssertion of( final String providerSession ) {
        return new SsoAssertion( "alice-sub", "alice", true, null, providerSession, Map.of() );
    }

    private MockHttpSession signedIn( final String providerSession ) {
        final MockHttpSession session = new MockHttpSession();
        assertions.keep( session, of( providerSession ) );
        return session;
    }

    @Test
    void everySessionOfThatSignInLosesItAndNoOther() {
        final MockHttpSession one = signedIn( "s1" );
        final MockHttpSession two = signedIn( "s1" );
        final MockHttpSession other = signedIn( "s2" );
        final MockHttpSession nameless = signedIn( null );
        assertions.forget( "s1" );
        assertTrue( SsoAssertion.in( one ).isEmpty() );
        assertTrue( SsoAssertion.in( two ).isEmpty() );
        assertEquals( "s2", SsoAssertion.in( other ).orElseThrow().sessionId() );
        assertTrue( SsoAssertion.in( nameless ).isPresent() );
    }

    /** A second sign-in in the same session has nothing to do with the first one's end. */
    @Test
    void aLaterSignInIsKept() {
        final MockHttpSession session = signedIn( "s1" );
        assertions.keep( session, of( "s2" ) );
        assertions.forget( "s1" );
        assertEquals( "s2", SsoAssertion.in( session ).orElseThrow().sessionId() );
    }

    /** The wiki renews the session at a sign-in by copying what is in it, before or after the old one ends. */
    @Test
    void aRenewedSessionIsFound() {
        final MockHttpSession old = signedIn( "s1" );
        final MockHttpSession renewed = new MockHttpSession();
        for( final String name : java.util.Collections.list( old.getAttributeNames() ) ) {
            renewed.setAttribute( name, old.getAttribute( name ) );
        }
        old.invalidate();
        assertions.forget( "s1" );
        assertTrue( SsoAssertion.in( renewed ).isEmpty() );
    }

    @Test
    void aSessionThatIsOverIsNoTrouble() {
        signedIn( "s1" ).invalidate();
        assertDoesNotThrow( () -> assertions.forget( "s1" ) );
    }
}
