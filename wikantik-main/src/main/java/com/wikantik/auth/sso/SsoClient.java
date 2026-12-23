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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.util.Optional;

/**
 * One way to sign in through an identity provider: the address that takes the browser there, and the check of what it
 * brings back. {@link SSORedirectServlet} and {@link SSOCallbackServlet} do everything that is the same for both.
 */
interface SsoClient {

    /** The value of the {@code client_name} parameter that chooses this client. */
    String name();

    /**
     * The provider's address for a sign-in that starts now; what is needed to check the answer goes into the session.
     *
     * @return empty when the configured binding is one the wiki cannot send
     * @throws RuntimeException when the sign-in cannot start
     */
    Optional< String > start( HttpServletRequest request, HttpServletResponse response );

    /**
     * Checks what came to the callback address.
     *
     * @throws RuntimeException when it cannot be believed
     */
    SsoAnswer finish( HttpServletRequest request );

    /** A script cannot follow a redirect to another site, so it must not be sent there. */
    static void requireBrowser( final HttpServletRequest request ) {
        if( "XMLHttpRequest".equalsIgnoreCase( request.getHeader( "X-Requested-With" ) )
                || "true".equalsIgnoreCase( request.getHeader( "is_ajax_request" ) )
                || "true".equalsIgnoreCase( request.getParameter( "is_ajax_request" ) ) ) {
            throw new IllegalStateException( "A script cannot be sent to the identity provider" );
        }
    }
}
