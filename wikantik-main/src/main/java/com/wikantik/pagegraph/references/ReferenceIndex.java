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

import com.wikantik.InternalWikiException;
import com.wikantik.api.core.Page;
import com.wikantik.api.managers.PageManager;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * The two maps of the Page Graph's backlink store, {@code refersTo} (page to the pages it links to) and
 * {@code referredBy} (page to the pages linking to it), and every operation that keeps them in lockstep.
 * <p>
 * Split out of {@link DefaultReferenceManager} so the manager is about lifecycle (scan, snapshot, events) and this
 * class is about the invariant that the keys and entries of the two maps stay in sync. It does no locking of its own:
 * {@link DefaultReferenceManager} calls every mutator and every multi-map read under its monitor, exactly as it did
 * before the split, and a reassignment ({@link #adopt}) is visible to the monitor-free readers because the map
 * fields are volatile. Logs under the manager's logger name.
 */
final class ReferenceIndex {

    private static final Logger LOG = LogManager.getLogger( DefaultReferenceManager.class );

    private final PageManager pageManager;
    private final UnaryOperator< String > finalPageName;
    private final boolean matchEnglishPlurals;

    /**
     *  Maps page wikiname to a Collection of pages it refers to. The Collection must contain Strings. The Collection may contain
     *  names of non-existing pages. Reassigned only in the constructor and in {@link #adopt}; read without a lock by
     *  {@link #findCreated} and {@link #deepHashCode}, hence volatile.
     */
    private volatile Map< String, Collection< String > > refersTo = new ConcurrentHashMap<>();
    private volatile Map< String, Collection< String > > unmutableRefersTo = Collections.unmodifiableMap( refersTo );

    /**
     *  Maps page wikiname to a Set of referring pages. The Set must contain Strings. Non-existing pages (a reference exists, but
     *  not a file for the page contents) may have an empty Set in referredBy. Reassigned like {@link #refersTo}.
     */
    private volatile Map< String, Set< String > > referredBy = new ConcurrentHashMap<>();
    private volatile Map< String, Set< String > > unmutableReferredBy = Collections.unmodifiableMap( referredBy );

    ReferenceIndex( final PageManager pageManager, final UnaryOperator< String > finalPageName, final boolean matchEnglishPlurals ) {
        this.pageManager = pageManager;
        this.finalPageName = finalPageName;
        this.matchEnglishPlurals = matchEnglishPlurals;
    }

    Map< String, Collection< String > > refersToMap() {
        return refersTo;
    }

    Map< String, Set< String > > referredByMap() {
        return referredBy;
    }

    /**
     * A deep copy of both maps for the snapshot store (see {@link DefaultReferenceManager#currentSnapshot()}). The
     * copies keep the live types ({@code HashMap} over the same entries, a {@code TreeSet} per page), so the file's
     * bytes are what serialising the live maps produced.
     */
    ReferenceSnapshotStore.Snapshot snapshot() {
        final Map< String, Collection< String > > refersToCopy = new HashMap<>( refersTo );
        refersToCopy.replaceAll( ( page, targets ) -> new TreeSet<>( targets ) );
        final Map< String, Set< String > > referredByCopy = new HashMap<>( referredBy );
        referredByCopy.replaceAll( ( page, referrers ) -> new TreeSet<>( referrers ) );
        return new ReferenceSnapshotStore.Snapshot( refersToCopy, referredByCopy, System.currentTimeMillis() );
    }

    /** Replaces the index with a snapshot read from disk. */
    void adopt( final ReferenceSnapshotStore.Snapshot snapshot ) {
        refersTo   = new ConcurrentHashMap<>( snapshot.refersTo() );
        referredBy = new ConcurrentHashMap<>( snapshot.referredBy() );
        unmutableReferredBy = Collections.unmodifiableMap( referredBy );
        unmutableRefersTo   = Collections.unmodifiableMap( refersTo );
    }

    /** Removes the outbound references of every snapshot page that is not among {@code pages} (deleted meanwhile). */
    void dropVanishedReferrers( final Collection< Page > pages ) {
        final Set< String > existing = new HashSet<>();
        for( final Page page : pages ) {
            existing.add( page.getName() );
        }
        for( final String referrer : new ArrayList<>( refersTo.keySet() ) ) {
            if( !existing.contains( referrer ) ) {
                LOG.info( "Dropping references of '{}': it no longer exists (deleted after the reference snapshot)", referrer );
                cleanReferredBy( referrer, refersTo.remove( referrer ) );
                final Set< String > refBy = referredBy.get( referrer );
                if( refBy == null || refBy.isEmpty() ) {
                    referredBy.remove( referrer );
                }
            }
        }
    }

    /** Whether {@code pageName} has a referredBy key. */
    boolean hasReferredByKey( final String pageName ) {
        return referredBy.containsKey( pageName );
    }

    /** Adds an empty referredBy entry for {@code pageName}. */
    void putEmptyReferredBy( final String pageName ) {
        referredBy.put( pageName, new TreeSet<>() );
    }

    /**
     * When initially building from scratch, call this BEFORE {@link #update} with a full list of existing page names.
     * It builds the refersTo and referredBy key lists, thus enabling {@link #update} to function correctly.
     * <P>
     * This method should NEVER be called after initialization. It clears all mappings from the reference tables.
     *
     * @param pages a Collection containing WikiPage objects.
     */
    void buildKeyLists( final Collection< Page > pages ) {
        refersTo.clear();
        referredBy.clear();
        if( pages == null ) {
            return;
        }

        try {
            for( final Page page : pages ) {
                // We add a non-null entry to referredBy to indicate the referred page exists
                referredBy.put( page.getName(), new TreeSet<>() );
                // Just add a key to refersTo; the keys need to be in sync with referredBy.
                refersTo.put( page.getName(), new TreeSet<>() );
            }
        } catch( final ClassCastException e ) {
            LOG.fatal( "Invalid collection entry in ReferenceManager.buildKeyLists().", e );
        }
    }

    /**
     *  Updates the referred pages of a new or edited WikiPage. If a refersTo entry for this page already exists, it is
     *  removed and a new one is built from scratch. Also calls updateReferredBy() for each referenced page.
     *
     *  @param page Name of the page to update.
     *  @param references A Collection of Strings, each one pointing to a page this page references.
     */
    void update( String page, final Collection< String > references ) {
        page = finalPageName.apply( page );

        // Create a new entry in refersTo.
        final Collection< String > oldRefTo = refersTo.get( page );
        refersTo.remove( page );

        final TreeSet< String > cleanedRefs = references.stream().map( finalPageName ).collect( Collectors.toCollection( TreeSet::new ) );

        refersTo.put( page, cleanedRefs );

        //  We know the page exists, since it's making references somewhere. If an entry for it didn't exist previously
        //  in referredBy, make sure one is added now.
        if( !referredBy.containsKey( page ) ) {
            referredBy.put( page, new TreeSet<>() );
        }

        //  Get all pages that used to be referred to by 'page' and remove that reference. (We don't want to try to figure out
        //  which particular references were removed...)
        cleanReferredBy( page, oldRefTo );

        //  Notify all referred pages of their referinesshoodicity.
        for( final String referredPageName : cleanedRefs ) {
            updateReferredBy( finalPageName.apply( referredPageName ), page );
        }
    }

    /**
     * Updates the refersTo and referredBy maps when a page has been deleted.
     * <P>
     * Within the refersTo map the pagename is a key. The whole key-value-set has to be removed to keep the map clean.
     * Within the referredBy map the name is stored as a value. Since a key can have more than one value we have to
     * delete just the key-value-pair referring page:deleted page.
     */
    void remove( final String pageName ) {
        final Collection< String > refTo = refersTo.get( pageName );
        if( refTo != null ) {
            for( final String referredPageName : refTo ) {
                final Set< String > refBy = referredBy.get( referredPageName );
                if( refBy == null ) {
                    throw new InternalWikiException( "Refmgr out of sync: page " + pageName +
                                                     " refers to " + referredPageName + ", which has null referrers." );
                }

                refBy.remove( pageName );
                referredBy.remove( referredPageName );

                // We won't put it back again if it becomes empty and does not exist.  It will be added
                // later on anyway, if it becomes referenced again.
                if( !( refBy.isEmpty() && !pageManager.wikiPageExists( referredPageName ) ) ) {
                    referredBy.put( referredPageName, refBy );
                }
            }

            LOG.debug( "Removing from refersTo HashMap key:value {}:{}", pageName, refersTo.get( pageName ) );
            refersTo.remove( pageName );
        }

        final Set< String > refBy = referredBy.get( pageName );
        if( refBy == null || refBy.isEmpty() ) {
            referredBy.remove( pageName );
        }
    }

    /**
     * Cleans the 'referred by' list, removing references by 'referrer' to any other page. Called after 'referrer' is removed.
     *
     * Two ways to go about this. One is to look up all pages previously referred by referrer and remove referrer
     * from their lists, and let the update put them back in (except possibly removed ones).
     *
     * The other is to get the old referred-to list, compare to the new, and tell the ones missing in the latter to remove referrer from
     * their list.
     *
     * We'll just try the first for now. Need to come back and optimize this a bit.
     */
    private void cleanReferredBy( final String referrer,
                                  final Collection< String > oldReferred ) {
        if( oldReferred == null ) {
            return;
        }

        for( final String referredPage : oldReferred ) {
            final Set< String > oldRefBy = referredBy.get( referredPage );
            if( oldRefBy != null ) {
                oldRefBy.remove( referrer );
            }

            // If the page is referred to by no one AND it doesn't even exist, we might just as well forget about this
            // entry. It will be added again elsewhere if new references appear.
            if( ( oldRefBy == null || oldRefBy.isEmpty() ) && !pageManager.wikiPageExists( referredPage ) ) {
                referredBy.remove( referredPage );
            }
        }
    }

    /**
     * Marks the page as referred to by the referrer. If the page does not exist previously, nothing is done. (This means
     * that some page, somewhere, has a link to a page that does not exist.)
     */
    private void updateReferredBy( final String page, final String referrer ) {
        // Neither are we interested if plural forms refer to each other.
        if( matchEnglishPlurals ) {
            final String p2 = page.endsWith( "s" ) ? page.substring( 0, page.length() - 1 ) : page + "s";
            if( referrer.equals( p2 ) ) {
                return;
            }
        }

        // Even if 'page' has not been created yet, it can still be referenced. This requires we don't use referredBy
        // keys when looking up missing pages, of course.
        final Set< String > referrers = referredBy.computeIfAbsent( page, k -> new TreeSet<>() );
        referrers.add( referrer );
    }

    /**
     * Clears the references to a certain page, so it's no longer in the map.
     *
     * @param pagename  Name of the page to clear references for.
     */
    void clearPageEntries( String pagename ) {
        pagename = finalPageName.apply( pagename );

        //  Remove this item from the referredBy list of any page which this item refers to.
        final Collection< String > c = refersTo.get( pagename );
        if( c != null ) {
            for( final String key : c ) {
                final Collection< ? > dref = referredBy.get( key );
                if( dref != null ) {
                    dref.remove( pagename );
                } else {
                    // Same invariant remove() defends: every page named in a refersTo
                    // value set should have a referredBy key. Tolerate the gap here — it
                    // occurs legitimately when the referred-to page was cleared first.
                    LOG.warn( "clearPageEntries: no referredBy entry for '{}' while clearing '{}'", key, pagename );
                }
            }
        }

        //  Finally, remove direct references.
        referredBy.remove( pagename );
        refersTo.remove( pagename );
    }

    /** Pages whose referredBy entry is null or empty: a linear scan. */
    Collection< String > findUnreferenced() {
        final var unref = new ArrayList< String >();
        for( final String key : referredBy.keySet() ) {
            final Set< ? > refs = referenceList( referredBy, key );
            if( refs == null || refs.isEmpty() ) {
                unref.add( key );
            }
        }

        return unref;
    }

    /** Names referred to by some page but not existing: a linear scan through the refersTo values. */
    Collection< String > findUncreated() {
        // Go through refersTo values and check that refersTo has the corresponding keys.
        // We want to reread the code to make sure our HashMaps are in sync...
        final Collection< Collection< String > > allReferences = refersTo.values();
        return allReferences.stream().filter( Objects::nonNull ).flatMap( Collection::stream )
                .filter( aReference -> !pageManager.wikiPageExists( aReference ) )
                .collect( Collectors.toCollection( TreeSet::new ) );
    }

    /**
     *  Searches for the given page in the given Map, and returns the set of references. This method also takes care of
     *  English plural matching.
     *
     *  @param coll The Map to search in
     *  @param pagename The name to find.
     *  @return The references list.
     */
    private < T > Set< T > referenceList( final Map< String, Set< T > > coll, final String pagename ) {
        Set< T > refs = coll.get( pagename );

        if( matchEnglishPlurals ) {
            //  We'll add also matches from the "other" page.
            final Set< T > refs2;

            if( pagename.endsWith( "s" ) ) {
                refs2 = coll.get( pagename.substring( 0, pagename.length() - 1 ) );
            } else {
                refs2 = coll.get( pagename + "s" );
            }

            if( refs2 != null ) {
                if( refs != null ) {
                    refs = new TreeSet<>( refs ); // merge into a copy: never grow the live set from a read
                    refs.addAll( refs2 );
                } else {
                    refs = refs2;
                }
            }
        }
        return refs;
    }

    /** A copy of the referrers of {@code pagename} (plural-aware); empty when there are none. */
    Set< String > findReferrers( final String pagename ) {
        final Set< String > refs = referenceList( referredBy, pagename );
        if( refs == null || refs.isEmpty() ) {
            return Collections.emptySet();
        }
        return new TreeSet<>( refs );
    }

    /** A copy of the referrers of {@code finalName} (already resolved by the caller), or null when it has no entry. */
    Set< String > findReferredBy( final String finalName ) {
        final Set< String > refs = unmutableReferredBy.get( finalName );
        return refs == null ? null : new TreeSet<>( refs );
    }

    /** A copy of what {@code finalName} (already resolved by the caller) refers to; empty when it has no entry. */
    Collection< String > findRefersTo( final String finalName ) {
        final Collection< String > result = unmutableRefersTo.get( finalName );
        return result != null ? new TreeSet<>( result ) : Collections.emptyList();
    }

    /** Every page name the index knows about. */
    Set< String > findCreated() {
        return new HashSet<>( refersTo.keySet() );
    }

    /**
     * A signature over both maps that changes when either does. The maps are not locked, so the hash is retried when
     * a concurrent modification interrupts it.
     */
    int deepHashCode() {
        boolean failed = true;
        int signature = 0;

        while( failed ) {
            signature = 0;
            try {
                signature ^= referredBy.hashCode();
                signature ^= refersTo.hashCode();
                failed = false;
            } catch ( final ConcurrentModificationException e) {
                Thread.yield();
            }
        }

        return signature;
    }
}
