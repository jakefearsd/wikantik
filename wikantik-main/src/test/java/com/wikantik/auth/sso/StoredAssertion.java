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

import java.util.Map;

/**
 * What a sign-in left in the browser session, for the conversation tests. The one place in them that knows how the
 * session holds an assertion, so the same tests judge any implementation of it.
 *
 * @param id         the provider's id for the person: the ID token's subject, or the SAML NameID
 * @param username   the user name the provider gave, or null
 * @param idToken    the ID token as it came; null for SAML
 * @param attributes the claims or SAML attributes
 */
record StoredAssertion( String id, String username, String idToken, Map< String, Object > attributes ) {

    /** The assertion in the session, or null when there is none. */
    static StoredAssertion in( final HttpSession session ) {
        return SsoAssertion.in( session ).map( a -> new StoredAssertion( a.id(), a.username(), a.idToken(), a.attributes() ) ).orElse( null );
    }
}
