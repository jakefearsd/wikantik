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
package com.wikantik.pagegraph.references;

import com.wikantik.api.managers.PageManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * An immutable, point-in-time copy of the two reference maps that readers query without any lock. It is built by
 * {@link ReferenceIndex#publish()} while the writers' monitor is held, after an update has fully completed, and handed
 * to readers through a volatile field: a reader sees the state before an update or after it, never between.
 * <p>
 * Nothing in here is ever mutated after construction, and no set escapes (every read returns a fresh copy, as the
 * live-map readers did). Cost model: building a view is O(pages + references); see {@link ReferenceIndex#publish()}.
 */
final class ReferenceView {

    private final Map< String, Set< String > > refersTo;
    private final Map< String, Set< String > > referredBy;
    private final PageManager pageManager;
    private final boolean matchEnglishPlurals;

    ReferenceView( final Map< String, ? extends Collection< String > > liveRefersTo,
                   final Map< String, ? extends Collection< String > > liveReferredBy,
                   final PageManager pageManager, final boolean matchEnglishPlurals ) {
        this.refersTo = copy( liveRefersTo );
        this.referredBy = copy( liveReferredBy );
        this.pageManager = pageManager;
        this.matchEnglishPlurals = matchEnglishPlurals;
    }

    private static Map< String, Set< String > > copy( final Map< String, ? extends Collection< String > > live ) {
        final Map< String, Set< String > > out = new HashMap<>( Math.max( 16, live.size() * 4 / 3 + 1 ) );
        for ( final Map.Entry< String, ? extends Collection< String > > e : live.entrySet() ) {
            final Collection< String > value = e.getValue();
            // A null value never occurs in the live maps; a null key never does either (ConcurrentHashMap).
            out.put( e.getKey(), value == null ? null : Collections.unmodifiableSet( new TreeSet<>( value ) ) );
        }
        return Collections.unmodifiableMap( out );
    }

    /**
     * The view as a snapshot for the store: mutable {@code HashMap}/{@code TreeSet} copies, so the file's bytes are
     * what serialising the live maps produced, and the write never walks anything another thread can reach.
     */
    ReferenceSnapshotStore.Snapshot snapshot() {
        final Map< String, Collection< String > > refersToCopy = new HashMap<>( refersTo.size() * 4 / 3 + 1 );
        refersTo.forEach( ( page, targets ) -> refersToCopy.put( page, new TreeSet<>( targets ) ) );
        final Map< String, Set< String > > referredByCopy = new HashMap<>( referredBy.size() * 4 / 3 + 1 );
        referredBy.forEach( ( page, referrers ) -> referredByCopy.put( page, new TreeSet<>( referrers ) ) );
        return new ReferenceSnapshotStore.Snapshot( refersToCopy, referredByCopy, System.currentTimeMillis() );
    }

    /** Pages whose referredBy entry is null or empty. */
    Collection< String > findUnreferenced() {
        final var unref = new ArrayList< String >();
        for ( final String key : referredBy.keySet() ) {
            final Set< String > refs = referenceList( key );
            if ( refs == null || refs.isEmpty() ) {
                unref.add( key );
            }
        }
        return unref;
    }

    /** Names referred to by some page but not existing. */
    Collection< String > findUncreated() {
        return refersTo.values().stream().filter( Objects::nonNull ).flatMap( Collection::stream )
                .filter( aReference -> !pageManager.wikiPageExists( aReference ) )
                .collect( Collectors.toCollection( TreeSet::new ) );
    }

    /** The referrers of {@code pagename}, plural-aware, as a copy the caller may modify; empty when there are none. */
    Set< String > findReferrers( final String pagename ) {
        final Set< String > refs = referenceList( pagename );
        if ( refs == null || refs.isEmpty() ) {
            return Collections.emptySet();
        }
        return new TreeSet<>( refs );
    }

    /** A copy of the referrers of {@code finalName} (already resolved by the caller), or null when it has no entry. */
    Set< String > findReferredBy( final String finalName ) {
        final Set< String > refs = referredBy.get( finalName );
        return refs == null ? null : new TreeSet<>( refs );
    }

    /** A copy of what {@code finalName} (already resolved by the caller) refers to; empty when it has no entry. */
    Collection< String > findRefersTo( final String finalName ) {
        final Set< String > result = refersTo.get( finalName );
        return result != null ? new TreeSet<>( result ) : Collections.emptyList();
    }

    /** Every page name the view knows about. */
    Set< String > findCreated() {
        return new HashSet<>( refersTo.keySet() );
    }

    /** The referredBy set of {@code pagename} including the English-plural counterpart when plural matching is on. */
    private Set< String > referenceList( final String pagename ) {
        Set< String > refs = referredBy.get( pagename );
        if ( matchEnglishPlurals ) {
            final Set< String > refs2 = pagename.endsWith( "s" )
                ? referredBy.get( pagename.substring( 0, pagename.length() - 1 ) )
                : referredBy.get( pagename + "s" );
            if ( refs2 != null ) {
                if ( refs != null ) {
                    refs = new TreeSet<>( refs );
                    refs.addAll( refs2 );
                } else {
                    refs = refs2;
                }
            }
        }
        return refs;
    }
}
