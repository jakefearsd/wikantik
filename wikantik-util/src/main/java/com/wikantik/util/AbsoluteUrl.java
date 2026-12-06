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

package com.wikantik.util;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Builds absolute URLs honouring proxy forwarding headers; behind {@link HttpUtil#getAbsoluteUrl}. Stateless.
 */
final class AbsoluteUrl {

    private AbsoluteUrl() {
    }

    /**
     * Generates an absolute URL based on the given HttpServletRequest and a relative URL.
     * This method takes into account various headers like X-Forwarded-Host, X-Forwarded-Proto,
     * and X-Forwarded-Server to construct the absolute URL.
     *
     * @param request The HttpServletRequest object, used to obtain scheme, server name, and port.
     * @param relativeUrl The relative URL to be appended to the base URL. Can be null.
     * @return The absolute URL as a String.
     * @since 2.12.2
     */
    static String getAbsoluteUrl(final HttpServletRequest request, final String relativeUrl) {
        StringBuilder baseUrl = new StringBuilder();

        // Check for proxy headers
        final String forwardedHost = request.getHeader("X-Forwarded-Host");
        final String forwardedProto = request.getHeader("X-Forwarded-Proto");
        final String forwardedServer = request.getHeader("X-Forwarded-Server");

        if (forwardedHost != null && forwardedProto != null) {
            baseUrl.append(forwardedProto).append("://").append(forwardedHost);
        } else if (forwardedServer != null && forwardedProto != null) {
            baseUrl.append(forwardedProto).append("://").append(forwardedServer);
        } else {
            // Fallback to HttpServletRequest
            final String scheme = request.getScheme();
            final String serverName = request.getServerName();
            final int port = request.getServerPort();

            baseUrl.append(scheme).append("://").append(serverName);

            // Include port only if it's not the default port for the scheme
            if ((URIScheme.HTTP.same(scheme) && port != 80)
                    || (URIScheme.HTTPS.same(scheme) && port != 443)) {
                baseUrl.append(':');
                baseUrl.append(port);
            }
        }

        if (relativeUrl != null) {
            baseUrl.append(relativeUrl);
        }

        return baseUrl.toString();
    }

}
