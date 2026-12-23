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

import jakarta.servlet.Filter;
import org.springframework.security.web.DefaultSecurityFilterChain;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unfolds the chains of a Spring Security filter into what they amount to: each filter once, in order, with the
 * patterns it runs on. That is how the inventory lists filters, so one in a chain is guarded as well as one the
 * container knows.
 */
public final class SecurityPositions {

    private SecurityPositions() {
    }

    /** One chain: what it matches and which filters it runs. */
    record Chain< F >( List< String > patterns, List< F > filters ) { }

    /** A filter as the container would show it had it been registered there. */
    public record Listed( String name, String className, boolean async, Map< String, String > parameters, List< String > patterns ) { }

    /** Every filter of this container filter if it is one of Spring Security's, or empty if it is one of the wiki's. */
    public static List< Listed > of( final Filter registered ) {
        if ( !( registered instanceof final FilterChainProxy position ) ) {
            return List.of();
        }
        final List< Chain< ChainedFilter > > chains = new ArrayList<>();
        for ( final SecurityFilterChain chain : position.getFilterChains() ) {
            final ContainerPatterns patterns = ( ContainerPatterns ) ( ( DefaultSecurityFilterChain ) chain ).getRequestMatcher();
            chains.add( new Chain<>( patterns.patterns(), chain.getFilters().stream().map( ChainedFilter.class::cast ).toList() ) );
        }
        final List< Listed > out = new ArrayList<>();
        unfold( chains ).forEach( ( f, patterns ) ->
                out.add( new Listed( f.name(), f.filter().getClass().getName(), f.async(), f.parameters(), patterns ) ) );
        return out;
    }

    /**
     * The filters in the order they run in, with their patterns.
     *
     * @throws IllegalStateException when that cannot be said in so many words: a chain that is never reached, two chains
     *         with the same filters in another order, or a chain that takes requests away from a filter other chains
     *         give it, by standing before them without it
     */
    static < F > Map< F, List< String > > unfold( final List< Chain< F > > chains ) {
        final List< F > order = new ArrayList<>();
        final Map< F, Set< String > > patterns = new LinkedHashMap<>();
        for ( int i = 0; i < chains.size(); i++ ) {
            final Chain< F > chain = chains.get( i );
            for ( final Chain< F > earlier : chains.subList( 0, i ) ) {
                if ( chain.patterns().stream().anyMatch( p -> covers( earlier.patterns(), p ) ) ) {
                    throw new IllegalStateException( "Never or only partly reached: " + chain.patterns() + " behind " + earlier.patterns() );
                }
            }
            merge( order, chain );
            chain.filters().forEach( f -> patterns.computeIfAbsent( f, x -> new LinkedHashSet<>() ).addAll( chain.patterns() ) );
        }
        for ( final Chain< F > chain : chains ) {
            patterns.forEach( ( filter, all ) -> {
                if ( !chain.filters().contains( filter ) && chain.patterns().stream().anyMatch( p -> covers( all, p ) ) ) {
                    throw new IllegalStateException( filter + " covers " + chain.patterns() + " but is not in that chain" );
                }
            } );
        }
        final Map< F, List< String > > out = new LinkedHashMap<>();
        order.forEach( f -> out.put( f, patterns.get( f ).stream()
                .filter( p -> patterns.get( f ).stream().noneMatch( q -> !q.equals( p ) && covers( List.of( q ), p ) ) ).toList() ) );
        return out;
    }

    /** Puts the chain's new filters before the first known one that follows them. */
    private static < F > void merge( final List< F > order, final Chain< F > chain ) {
        int from = 0;
        for ( int i = 0; i < chain.filters().size(); i++ ) {
            final F filter = chain.filters().get( i );
            final int known = order.indexOf( filter );
            if ( known >= 0 && known < from ) {
                throw new IllegalStateException( "Two chains disagree on the order of " + filter );
            }
            if ( known >= 0 ) {
                from = known + 1;
                continue;
            }
            int at = order.size();
            for ( final F next : chain.filters().subList( i + 1, chain.filters().size() ) ) {
                if ( order.contains( next ) ) {
                    at = order.indexOf( next );
                    break;
                }
            }
            if ( at < from ) {
                throw new IllegalStateException( "Two chains disagree on the order of the filters around " + filter );
            }
            order.add( at, filter );
            from = at + 1;
        }
    }

    /** Does one of the patterns match every path that {@code pattern} matches? */
    private static boolean covers( final Collection< String > patterns, final String pattern ) {
        return patterns.stream().anyMatch( p -> p.equals( pattern )
                || p.endsWith( "/*" ) && ( pattern + "/" ).startsWith( p.substring( 0, p.length() - 1 ) ) );
    }
}
