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
package com.wikantik.war;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The session cookie must stay {@code HttpOnly} and the only way a session id travels. The inventory is what the
 * running container is compared with ({@link ContainerSurfaceTest}), so weakening it there fails here.
 * {@link WikiContainerTest} checks {@code SameSite=Lax} and {@code Secure} on a real answer; {@code Secure} follows
 * the proxy's {@code X-Forwarded-Proto} and is not forced, because a forced one breaks login on http://localhost.
 */
class JsessionidCookieHardeningTest {

    @Test
    void container_marksSessionCookieHttpOnlyAndCookieOnlyTracking() throws Exception {
        final ContainerSurface.Session session = ContainerSurface.read( ContainerSurface.INVENTORY ).session();
        assertTrue( session.httpOnly(),
                "JSESSIONID must be HttpOnly (server.servlet.session.cookie.http-only) so an XSS cannot read it" );
        assertTrue( session.trackingModes().equals( List.of( "COOKIE" ) ),
                "session tracking must be COOKIE-only — URL rewriting would leak session IDs into "
                + "logs and Referer headers" );
    }
}
