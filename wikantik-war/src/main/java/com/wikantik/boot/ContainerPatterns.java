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
package com.wikantik.boot;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.util.List;

/**
 * Matches as the container matches a filter's url-patterns: on the path it has decoded and normalised to choose the
 * servlet, letter case included. Spring's own matcher parses the raw address again. Where the two disagree, a request
 * could reach a servlet without the check that belongs to its path.
 *
 * @param patterns {@code /*}, {@code /prefix/*} or an exact path
 */
record ContainerPatterns( List< String > patterns ) implements RequestMatcher {

    private static final String BELOW = "/*";

    ContainerPatterns {
        for ( final String pattern : patterns ) {
            final String path = pattern.endsWith( BELOW ) ? pattern.substring( 0, pattern.length() - 2 ) : pattern;
            if ( !pattern.startsWith( "/" ) || path.contains( "*" ) ) {
                throw new IllegalArgumentException( "Not a path or a path prefix: " + pattern );
            }
        }
        patterns = List.copyOf( patterns );
    }

    @Override
    public boolean matches( final HttpServletRequest request ) {
        final String below = request.getPathInfo();
        final String path = below == null ? request.getServletPath() : request.getServletPath() + below;
        for ( final String pattern : patterns ) {
            if ( covers( pattern, path ) ) {
                return true;
            }
        }
        return false;
    }

    private static boolean covers( final String pattern, final String path ) {
        if ( !pattern.endsWith( BELOW ) ) {
            return pattern.equals( path );
        }
        final int prefix = pattern.length() - 2;
        return path.regionMatches( 0, pattern, 0, prefix ) && ( path.length() == prefix || prefix == 0 || path.charAt( prefix ) == '/' );
    }

    @Override
    public String toString() {
        return String.join( ", ", patterns );
    }
}
