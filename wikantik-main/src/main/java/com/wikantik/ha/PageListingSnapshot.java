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
package com.wikantik.ha;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.wikantik.api.core.Page;
import com.wikantik.api.providers.PageProvider;
import org.apache.logging.log4j.LogManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The page store's listing at one moment: each page's version and last-modified time. A standby compares two of
 * them to find the pages the active container wrote, added or deleted in between.
 *
 * @param pages page name to its version and last-modified time
 */
public record PageListingSnapshot( Map< String, Entry > pages ) {

    /**
     * @param version      the page's latest version
     * @param lastModified its last-modified time in epoch milliseconds, 0 when the store gives none
     */
    public record Entry( int version, long lastModified ) {
    }

    /** What changed between two listings; the sets are sorted by page name. */
    public record Diff( Set< String > changed, Set< String > added, Set< String > deleted ) {

        public Diff {
            changed = Collections.unmodifiableSet( new TreeSet<>( changed ) );
            added = Collections.unmodifiableSet( new TreeSet<>( added ) );
            deleted = Collections.unmodifiableSet( new TreeSet<>( deleted ) );
        }

        /** Nothing changed, nothing came, nothing went. */
        public static final Diff EMPTY = new Diff( Set.of(), Set.of(), Set.of() );

        public boolean isEmpty() {
            return changed.isEmpty() && added.isEmpty() && deleted.isEmpty();
        }
    }

    public PageListingSnapshot {
        pages = Map.copyOf( pages );
    }

    private static final Gson GSON = new GsonBuilder().create();

    /** Where a lease-mode container keeps the listing its indexes reflect: {@code <workDir>/ha/page-listing.json}. */
    public static Path savedFile( final Path workDir ) {
        return workDir.resolve( "ha" ).resolve( "page-listing.json" );
    }

    /**
     * Writes this listing to {@code file} atomically (a temp file in the same folder, then a move), so a crash leaves
     * the previous file or the new one, never half of one.
     */
    public void save( final Path file ) throws IOException {
        final Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories( dir );
        final Path temp = Files.createTempFile( dir, "page-listing", ".tmp" );
        try {
            Files.writeString( temp, GSON.toJson( this ), StandardCharsets.UTF_8 );
            try {
                Files.move( temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING );
            } catch ( final java.nio.file.AtomicMoveNotSupportedException e ) {
                Files.move( temp, file, StandardCopyOption.REPLACE_EXISTING );
            }
        } finally {
            Files.deleteIfExists( temp );
        }
    }

    /** The listing saved in {@code file}; empty when there is none, or (with a WARN) when it cannot be read. */
    public static Optional< PageListingSnapshot > load( final Path file ) {
        if ( !Files.isRegularFile( file ) ) {
            return Optional.empty();
        }
        try {
            final PageListingSnapshot loaded = GSON.fromJson( Files.readString( file, StandardCharsets.UTF_8 ),
                    PageListingSnapshot.class );
            if ( loaded == null ) {
                throw new JsonParseException( "the file is empty" );
            }
            return Optional.of( loaded );
        } catch ( final IOException | RuntimeException e ) { // Gson wraps what the record's constructor throws
            LogManager.getLogger( PageListingSnapshot.class ).warn( "The saved page listing {} cannot be read; the "
                    + "catch-up starts from the boot listing instead: {}", file, e.getMessage(), e );
            return Optional.empty();
        }
    }

    /** {@link #capture} in lease mode (the standby catch-up's first diff); null in single mode. */
    public static PageListingSnapshot atBoot( final PageProvider provider ) {
        return HaRuntime.current().leaseMode() ? capture( provider ) : null;
    }

    /**
     * The provider's listing now, for a lease-mode standby to diff its first catch-up against; null (with a WARN)
     * when the provider cannot list its pages.
     */
    public static PageListingSnapshot capture( final PageProvider provider ) {
        try {
            return of( provider.getAllPages() );
        } catch ( final Exception e ) {
            LogManager.getLogger( PageListingSnapshot.class ).warn( "Could not list the page store at boot; the "
                    + "standby catch-up starts from its first run's listing instead: {}", e.getMessage(), e );
            return null;
        }
    }

    public static PageListingSnapshot of( final Collection< Page > listing ) {
        final Map< String, Entry > pages = new HashMap<>();
        for ( final Page page : listing ) {
            final Date modified = page.getLastModified();
            pages.put( page.getName(), new Entry( page.getVersion(), modified == null ? 0L : modified.getTime() ) );
        }
        return new PageListingSnapshot( pages );
    }

    /** The pages {@code newer} has changed, added and deleted relative to this listing. */
    public Diff diff( final PageListingSnapshot newer ) {
        final Set< String > changed = new TreeSet<>();
        final Set< String > added = new TreeSet<>();
        for ( final Map.Entry< String, Entry > e : newer.pages.entrySet() ) {
            final Entry before = pages.get( e.getKey() );
            if ( before == null ) {
                added.add( e.getKey() );
            } else if ( !before.equals( e.getValue() ) ) {
                changed.add( e.getKey() );
            }
        }
        final Set< String > deleted = new TreeSet<>( pages.keySet() );
        deleted.removeAll( newer.pages.keySet() );
        return new Diff( changed, added, deleted );
    }
}
