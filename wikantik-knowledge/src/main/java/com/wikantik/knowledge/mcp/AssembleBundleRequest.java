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
package com.wikantik.knowledge.mcp;

import com.wikantik.api.bundle.RetrievalMode;
import com.wikantik.knowledge.bundle.BundleServiceWiring;
import com.wikantik.mcp.tools.McpToolUtils;

import java.util.List;
import java.util.Map;

/**
 * The validated arguments of one {@code assemble_bundle} call. {@code maxSections} is null when the
 * caller gave none; {@code citeFull} is true when {@code cite: "full"} was passed.
 */
record AssembleBundleRequest( String query, RetrievalMode mode, Integer maxSections, List< String > clusters,
                              boolean includeWeak, boolean citeFull ) {

    /** The service's configured cap ({@code BundleServiceWiring.MAX_SECTIONS}: a constant, not a property). */
    static final int MAX_SECTIONS_CAP = BundleServiceWiring.MAX_SECTIONS;

    /** Parses and validates; the {@link IllegalArgumentException} message is what the caller is told. */
    static AssembleBundleRequest parse( final Map< String, Object > args ) {
        final String query = McpToolUtils.getString( args, "query" );
        if ( query == null || query.isBlank() ) {
            throw new IllegalArgumentException( "query argument is required" );
        }
        final RetrievalMode mode = RetrievalMode.fromWire( McpToolUtils.getString( args, "mode" ) );
        final Integer maxSections = parseMaxSections( args.get( "maxSections" ) );
        final List< String > clusters = ClusterLookup.names( McpToolUtils.firstListArg( args, "clusters" ) );
        return new AssembleBundleRequest( query, mode, maxSections, clusters,
                parseIncludeWeak( args.get( "includeWeak" ) ), parseCite( args.get( "cite" ) ) );
    }

    /** Sections the caller wants: the number asked, else the default. */
    int wanted() {
        return maxSections == null ? BundleGate.DEFAULT_SECTIONS : maxSections;
    }

    /** The cap the service's coverage rule is told about; unbounded unless the caller asked for a number without a scope. */
    int requestedMax() {
        return clusters.isEmpty() && maxSections != null ? maxSections : Integer.MAX_VALUE;
    }

    private static boolean parseIncludeWeak( final Object raw ) {
        if ( raw == null ) {
            return false;
        }
        if ( raw instanceof Boolean b ) {
            return b;
        }
        throw new IllegalArgumentException( "includeWeak must be true or false, got '" + raw + "'" );
    }

    private static boolean parseCite( final Object raw ) {
        if ( raw == null ) {
            return false;
        }
        if ( "full".equals( raw ) ) {
            return true;
        }
        throw new IllegalArgumentException( "cite must be \"full\" when given, got '" + raw + "'" );
    }

    /** Parses {@code maxSections}: null when absent; a whole number in 1..cap, else an IllegalArgumentException naming the range. */
    private static Integer parseMaxSections( final Object raw ) {
        if ( raw == null ) {
            return null;
        }
        final String range = "maxSections must be an integer from 1 to " + MAX_SECTIONS_CAP;
        final double value;
        if ( raw instanceof Number n ) {
            value = n.doubleValue();
        } else {
            try {
                value = Double.parseDouble( raw.toString().trim() );
            } catch ( final NumberFormatException e ) {
                throw new IllegalArgumentException( range + ", got '" + raw + "'", e );
            }
        }
        if ( value != Math.rint( value ) || value < 1 || value > MAX_SECTIONS_CAP ) {
            throw new IllegalArgumentException( range + ", got " + raw );
        }
        return (int) value;
    }
}
