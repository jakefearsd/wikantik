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

import jakarta.servlet.http.HttpSession;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.Map;

/** Makes what a sign-in leaves in the session, attribute by attribute. */
final class AssertionBuilder {

    private final boolean openIdConnect;
    private final Map< String, Object > attributes = new HashMap<>();
    private String id;
    private String idToken;

    private AssertionBuilder( final boolean openIdConnect ) {
        this.openIdConnect = openIdConnect;
    }

    static AssertionBuilder saml() {
        return new AssertionBuilder( false );
    }

    static AssertionBuilder oidc() {
        return new AssertionBuilder( true );
    }

    AssertionBuilder setId( final String value ) {
        id = value;
        return this;
    }

    AssertionBuilder setIdTokenString( final String value ) {
        idToken = value;
        return this;
    }

    /** As with a real answer, a claim without a value is not there. */
    AssertionBuilder addAttribute( final String name, final Object value ) {
        if( value != null ) {
            attributes.put( name, value );
        }
        return this;
    }

    SsoAssertion build() {
        return new SsoAssertion( id, SSOLoginModule.firstScalar( attributes.get( openIdConnect ? "preferred_username" : "username" ) ),
                openIdConnect, idToken, null, attributes );
    }

    /** Has a mocked session hold it. */
    void storeIn( final HttpSession session ) {
        Mockito.doReturn( build() ).when( session ).getAttribute( SsoAssertion.SESSION_ATTRIBUTE );
    }
}
