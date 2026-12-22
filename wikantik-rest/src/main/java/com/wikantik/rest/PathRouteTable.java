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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * First-match-wins route table keyed on a raw path string. Each route pairs a match test (an exact string, a regex
 * or any {@link Predicate}) with an action; {@link #match(String)} only resolves which action applies and returns it,
 * and the caller invokes it and writes its own "not found" response.
 *
 * <p>Generic over the action type {@code A} on purpose: callers' actions take different arguments (some close over a
 * resolved domain service, some take the matched path plus request/response), so one shared functional interface would
 * need lossy adapters. Used by {@link AdminContentResource}, {@link AdminUserResource} and {@link AuthResource}.
 *
 * <p><b>Which table.</b> This class matches a raw path string, so a servlet whose path carries a name that
 * contains {@code /} can use it. A servlet whose every path is literal segments and ids should use
 * {@link SegmentRouteTable}, which captures {@code {}} segments and matches by method.
 *
 * <p><b>Serialization.</b> Servlets are {@link java.io.Serializable} (inherited from {@code HttpServlet}), but a table
 * built from method references/lambdas that close over live subsystem accessors is not. Java resets
 * {@code transient} fields to {@code null} on deserialization and does <em>not</em> re-run field initializers, so the
 * table must be rebuilt lazily on first use rather than assumed present:
 * <pre>{@code
 * private transient PathRouteTable<MyAction> routes;
 *
 * private PathRouteTable<MyAction> routes() {
 *     if ( routes == null ) {
 *         routes = PathRouteTable.<MyAction>builder()
 *             .exact( "foo", ( req, resp ) -> handleFoo( req, resp ) )
 *             .build();
 *     }
 *     return routes;
 * }
 * }</pre>
 */
final class PathRouteTable< A > {

    private final List< Entry< A > > entries;

    private PathRouteTable( final List< Entry< A > > entries ) {
        this.entries = entries;
    }

    static < A > Builder< A > builder() {
        return new Builder<>();
    }

    /**
     * Returns the action bound to the first route whose matcher accepts {@code key},
     * in declaration order, or {@link Optional#empty()} if none match.
     */
    Optional< A > match( final String key ) {
        for ( final Entry< A > entry : entries ) {
            if ( entry.matcher.test( key ) ) {
                return Optional.of( entry.action );
            }
        }
        return Optional.empty();
    }

    private record Entry< A >( Predicate< String > matcher, A action ) {}

    static final class Builder< A > {

        private final List< Entry< A > > entries = new ArrayList<>();

        /** Route matches when the dispatch key equals {@code literal} exactly. */
        Builder< A > exact( final String literal, final A action ) {
            entries.add( new Entry<>( literal::equals, action ) );
            return this;
        }

        /** Route matches when the dispatch key fully matches the compiled regex {@code pattern}. */
        Builder< A > regex( final String pattern, final A action ) {
            final Pattern compiled = Pattern.compile( pattern );
            entries.add( new Entry<>( s -> compiled.matcher( s ).matches(), action ) );
            return this;
        }

        /** Route matches on an arbitrary predicate (prefix/suffix combos, etc). */
        Builder< A > when( final Predicate< String > matcher, final A action ) {
            entries.add( new Entry<>( matcher, action ) );
            return this;
        }

        PathRouteTable< A > build() {
            return new PathRouteTable<>( List.copyOf( entries ) );
        }
    }
}
