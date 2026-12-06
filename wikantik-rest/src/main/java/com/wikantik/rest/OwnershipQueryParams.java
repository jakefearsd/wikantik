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

import jakarta.servlet.http.HttpServletRequest;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Request-parameter parsing for {@link AdminPageOwnershipResource}: path segments and the clamped
 * {@code limit}/{@code offset} paging values. Stateless; bad client input degrades to defaults.
 */
final class OwnershipQueryParams {

    private static final Logger LOG = LogManager.getLogger( AdminPageOwnershipResource.class );

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT     = 500;

    private OwnershipQueryParams() {
    }

    static String[] segments( final HttpServletRequest request ) {
        final String pathInfo = request.getPathInfo();
        if ( pathInfo == null || pathInfo.isBlank() || "/".equals( pathInfo ) ) return new String[ 0 ];
        final String trimmed = pathInfo.startsWith( "/" ) ? pathInfo.substring( 1 ) : pathInfo;
        return trimmed.split( "/" );
    }

    static int clampLimit( final String raw ) {
        if ( raw == null || raw.isBlank() ) return DEFAULT_LIMIT;
        try {
            final int v = Integer.parseInt( raw );
            if ( v <= 0 ) return DEFAULT_LIMIT;
            return Math.min( v, MAX_LIMIT );
        } catch ( final NumberFormatException e ) {
            // Client-supplied parameter; falling back to the default is the documented behaviour.
            LOG.debug( "Limit '{}' is not an integer; using default {}: {}", raw, DEFAULT_LIMIT, e.getMessage() );
            return DEFAULT_LIMIT;
        }
    }

    static int clampNonNeg( final String raw ) {
        if ( raw == null || raw.isBlank() ) return 0;
        try {
            final int v = Integer.parseInt( raw );
            return Math.max( v, 0 );
        } catch ( final NumberFormatException e ) {
            // Client-supplied parameter; falling back to the default is the documented behaviour.
            LOG.debug( "Offset '{}' is not an integer; using 0: {}", raw, e.getMessage() );
            return 0;
        }
    }
}
