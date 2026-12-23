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

import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 1 of MultiEdit adds a long-poll servlet under {@code /api/collab/*} that calls
 * {@code request.startAsync()}; the container throws unless every filter in the chain for that
 * path is declared {@code async-supported}. This test resolves the chain from the surface
 * inventory and names every filter that is not.
 */
class ApiFilterChainAsyncTest {

    private static final String PATH = "/api/collab/Page/updates";

    @Test
    void everyFilterOnTheCollabPathIsAsyncSupported() throws Exception {
        final ContainerSurface surface = ContainerSurface.read( ContainerSurface.INVENTORY );

        final TreeSet< String > offenders = new TreeSet<>();
        final TreeSet< String > matched = new TreeSet<>();
        for ( final ContainerSurface.Filter f : surface.filters() ) {
            if ( f.patterns().stream().anyMatch( p -> matches( p, PATH ) ) ) {
                matched.add( f.name() );
                if ( !f.async() ) {
                    offenders.add( f.name() );
                }
            }
        }
        assertTrue( matched.size() >= 5, "chain resolution looks broken; matched only " + matched );
        assertTrue( offenders.isEmpty(), "Filters on " + PATH + " that are not async-supported: " + offenders );
    }

    /** Servlet-spec url-pattern matching: exact, /prefix/*, *.ext. A lone "/" is an exact match for the context root in a
     * filter-mapping (Tomcat's behaviour), never a catch-all. */
    static boolean matches( final String pattern, final String path ) {
        if ( pattern.startsWith( "*." ) ) {
            return path.endsWith( pattern.substring( 1 ) );
        }
        if ( pattern.endsWith( "/*" ) ) {
            final String prefix = pattern.substring( 0, pattern.length() - 2 );
            return path.equals( prefix ) || path.startsWith( prefix + "/" );
        }
        return pattern.equals( path );
    }
}
