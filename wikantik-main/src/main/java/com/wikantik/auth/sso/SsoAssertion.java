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

import java.io.Serializable;
import java.util.Map;
import java.util.Optional;

/**
 * What an identity provider said about a person, checked and kept in the browser session. It is all the rest of the
 * wiki knows of a sign-in, whichever protocol and library it came through. {@link SSOLoginModule} reads it whenever the
 * session has to be signed in.
 *
 * @param id            the provider's id for the person: the ID token's subject, or the SAML NameID
 * @param username      the user name the provider gave, or null
 * @param openIdConnect true for OpenID Connect, false for SAML
 * @param idToken       the ID token as it came; null for SAML
 * @param sessionId     the provider's id of its own session, or null
 * @param attributes    the claims or SAML attributes; a value may be a collection, never null
 */
public record SsoAssertion( String id, String username, boolean openIdConnect, String idToken, String sessionId,
                            Map< String, Object > attributes ) implements Serializable {

    private static final long serialVersionUID = 1L;

    /** The session attribute that holds it. */
    static final String SESSION_ATTRIBUTE = "sso.assertion";

    /** The claim or attribute, or null when the provider did not send it. */
    public Object attribute( final String name ) {
        return attributes.get( name );
    }

    /** The assertion of the last sign-in in this browser session. */
    static Optional< SsoAssertion > in( final HttpSession session ) {
        return session != null && session.getAttribute( SESSION_ATTRIBUTE ) instanceof SsoAssertion assertion
                ? Optional.of( assertion ) : Optional.empty();
    }

    /** Takes it out of the session, so no later request signs in with it. */
    static void forget( final HttpSession session ) {
        if( session != null ) {
            session.removeAttribute( SESSION_ATTRIBUTE );
        }
    }

    /** Without the token and the claims, so that a log line can never hold them. */
    @Override
    public String toString() {
        return "SsoAssertion[" + ( openIdConnect ? "OpenID Connect" : "SAML" ) + ", " + attributes.size() + " attributes]";
    }
}
