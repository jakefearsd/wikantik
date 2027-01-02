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

import com.wikantik.api.core.Engine;
import com.wikantik.api.core.Session;
import com.wikantik.auth.permissions.PermissionFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.Collection;
import java.util.Set;

/**
 * The page questions of {@link RestServletBase}, which documents each: one place, where a program's limit to one page type
 * ({@link ProgramPageLimit}) stands before the access rules of the page.
 */
final class ReaderAccess {

    private ReaderAccess() {
    }

    static boolean has( final RestServletBase servlet, final HttpServletRequest request, final String pageName, final String action ) {
        final Engine engine = servlet.getEngine();
        final Session session = ApiKeyRequests.readerSession( engine, request );
        return !ProgramPageLimit.excludes( servlet, request, pageName )
                && new PermissionFilter( engine ).canAccessQuietly( session, pageName, action );
    }

    static boolean isHiddenAsMissing( final RestServletBase servlet, final HttpServletRequest request, final String pageName ) {
        if ( ProgramPageLimit.excludes( servlet, request, pageName ) ) {
            return true;
        }
        final Engine engine = servlet.getEngine();
        final Session session = ApiKeyRequests.readerSession( engine, request );
        if ( !servlet.getSubsystems().auth().authorization().isHiddenByPrivateCluster( session, pageName ) ) {
            return false;
        }
        return !new PermissionFilter( engine ).canAccess( session, pageName, "view" );   // the call that audits the refusal
    }

    static boolean check( final RestServletBase servlet, final HttpServletRequest request, final HttpServletResponse response,
                          final String pageName, final String action ) throws IOException {
        if ( ProgramPageLimit.excludes( servlet, request, pageName ) ) {
            servlet.sendNotFound( response, "Page not found: " + pageName );
            return false;
        }
        final Engine engine = servlet.getEngine();
        final Session session = ApiKeyRequests.readerSession( engine, request );
        if ( new PermissionFilter( engine ).canAccess( session, pageName, action ) ) {
            return true;
        }
        servlet.sendError( response, HttpServletResponse.SC_FORBIDDEN, "Forbidden" );
        return false;
    }

    static Set< String > viewable( final RestServletBase servlet, final HttpServletRequest request, final Collection< String > pageNames ) {
        final Engine engine = servlet.getEngine();
        final Session session = ApiKeyRequests.readerSession( engine, request );
        return ProgramPageLimit.allowed( servlet, request,
                new PermissionFilter( engine ).filterViewableQuietly( session, pageNames ) );
    }
}
