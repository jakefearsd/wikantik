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
package com.wikantik.featured;

import com.wikantik.audit.AuditEntry;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** The Featured list: configured source, resolved and filtered against live pages, cached until invalidated. */
public final class FeaturedSelection {

    private static final Logger LOG = LogManager.getLogger( FeaturedSelection.class );

    public static final int MAX_CAP = 25;
    public static final int DEFAULT_MAX = 10;
    private static final int SOURCE_LIMIT = 100;

    private final FeaturedCurationStore store;
    private final PageCatalog catalog;
    private final Map< String, CurationSource > sources;
    @SuppressWarnings( "unused" ) // used by update() in Task 4
    private final Consumer< AuditEntry > audit;

    private volatile List< FeaturedPage > cache;
    private final AtomicLong generation = new AtomicLong();
    /** Guards the generation check-and-store against invalidate(); never held while computing. */
    private final Object stateLock = new Object();

    public FeaturedSelection( final FeaturedCurationStore store, final PageCatalog catalog,
                              final Map< String, CurationSource > sources, final Consumer< AuditEntry > audit ) {
        this.store = store;
        this.catalog = catalog;
        this.sources = sources;
        this.audit = audit;
    }

    public List< FeaturedPage > select( final int max ) {
        final int n = Math.max( 1, Math.min( MAX_CAP, max ) );
        final List< FeaturedPage > all = cached();
        return all.subList( 0, Math.min( n, all.size() ) );
    }

    /** 8 hex chars of the SHA-256 of the cached selection; "0" when empty. */
    public String fingerprint() {
        final List< FeaturedPage > all = cached();
        if ( all.isEmpty() ) {
            return "0";
        }
        final StringBuilder sb = new StringBuilder();
        for ( final FeaturedPage p : all ) {
            sb.append( p.canonicalId() ).append( '\u0001' ).append( p.slug() ).append( '\u0001' )
              .append( p.title() ).append( '\u0001' ).append( p.summary() ).append( '\u0002' );
        }
        try {
            final byte[] digest = MessageDigest.getInstance( "SHA-256" ).digest( sb.toString().getBytes( StandardCharsets.UTF_8 ) );
            return HexFormat.of().formatHex( digest ).substring( 0, 8 );
        } catch( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "SHA-256 unavailable", e );
        }
    }

    public void invalidate() {
        synchronized( stateLock ) {
            generation.incrementAndGet();
            cache = null;
        }
    }

    public CurationConfig config() {
        return store.load();
    }

    public void refreshEngagement() {
        final EngagementSource engagement = ( EngagementSource ) sources.get( "engagement" );
        if ( engagement != null ) {
            engagement.refresh( config().engagement() );
        }
        invalidate();
    }

    public Optional< String > canonicalIdOf( final String slug ) {
        return catalog.canonicalIdOf( slug );
    }

    private List< FeaturedPage > cached() {
        final List< FeaturedPage > c = cache;
        if ( c != null ) {
            return c;
        }
        synchronized( this ) {
            final List< FeaturedPage > existing = cache;
            if ( existing != null ) {
                return existing;
            }
            final long gen = generation.get();
            final List< FeaturedPage > fresh = compute();
            synchronized( stateLock ) {
                if ( generation.get() == gen ) {
                    cache = fresh;
                }
            }
            return fresh;
        }
    }

    private List< FeaturedPage > compute() {
        final CurationConfig config = store.load();
        final CurationSource source = sources.get( config.source() );
        final List< FeaturedPage > result = new ArrayList<>();
        if ( source != null ) {
            final Set< String > seen = new HashSet<>();
            for ( final String id : source.rank( config, SOURCE_LIMIT ) ) {
                if ( result.size() >= MAX_CAP ) {
                    break;
                }
                if ( seen.add( id ) ) {
                    resolveOne( config, id ).ifPresent( result::add );
                }
            }
        } else {
            LOG.warn( "Featured: unknown source '{}'", config.source() );
        }
        if ( result.isEmpty() ) {
            LOG.info( "Featured: no eligible pages (source={})", config.source() );
        }
        return List.copyOf( result );
    }

    private Optional< FeaturedPage > resolveOne( final CurationConfig config, final String id ) {
        return catalog.resolve( id ).filter( p -> catalog.eligible( p.slug() ) ).map( p -> {
            for ( final CuratedEntry e : config.curated() ) {
                if ( e.id().equals( id ) ) {
                    final String title = e.title() == null || e.title().isBlank() ? p.title() : e.title();
                    final String summary = e.summary() == null || e.summary().isBlank() ? p.summary() : e.summary();
                    return new FeaturedPage( p.canonicalId(), p.slug(), title, summary );
                }
            }
            return p;
        } );
    }
}
