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
package com.wikantik.attestation;

import com.wikantik.pagegraph.spine.PageBodyTracker;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Keeps one row of {@code page_body_state} for each page equal to the hash of its current body (DPA-24), from what
 * the structural index reads. A page is named by its canonical id; a page without one gets no row.
 *
 * <p>No method throws: a row that could not be written is logged and corrected by the next rebuild of the index.</p>
 */
public final class PageBodyStateService implements PageBodyTracker {

    private static final Logger LOG = LogManager.getLogger( PageBodyStateService.class );

    private final PageBodyStateRepository rows;
    private final Predicate< String > pageExists;
    private final BooleanSupplier mayWrite;

    PageBodyStateService( final PageBodyStateRepository rows, final Predicate< String > pageExists,
                          final BooleanSupplier mayWrite ) {
        this.rows = rows;
        this.pageExists = pageExists;
        this.mayWrite = mayWrite;
    }

    @Override
    public void pageRead( final String slug, final String canonicalId, final int version, final String text ) {
        if ( !mayWrite.getAsBoolean() ) {
            return;
        }
        attempt( "page " + slug, () -> {
            if ( canonicalId != null && !canonicalId.isBlank() ) {
                if ( heldByAnotherPage( canonicalId, slug ) ) {
                    LOG.warn( "Page {} carries canonical id {}, which another page that still exists holds; "
                            + "its body state is not recorded under that id", slug, canonicalId );
                } else {
                    rows.write( canonicalId, slug, versionOrNull( version ), BodyHashes.bodyHash( text ), false );
                }
            }
            // Any other live row under this name is of an id the page no longer carries.
            markDeleted( slug, canonicalId );
        } );
    }

    @Override
    public void pageGone( final String slug ) {
        if ( mayWrite.getAsBoolean() ) {
            attempt( "removal of page " + slug, () -> markDeleted( slug, null ) );
        }
    }

    @Override
    public Check startCheck() {
        return new CorpusCheck( mayWrite.getAsBoolean() );
    }

    /**
     * Whether the row of {@code canonicalId} names another page that still exists: then {@code slug} is a copy
     * carrying that page's id (an authoring defect), and the row stays with the page that held the id first, as a
     * rebuild keeps it. After a rename the old name is gone, so the row moves.
     */
    private boolean heldByAnotherPage( final String canonicalId, final String slug ) {
        return rows.find( canonicalId )
                .filter( row -> !row.deleted() && !row.slug().equals( slug ) && pageExists.test( row.slug() ) )
                .isPresent();
    }

    /** Marks every live row under {@code slug} deleted, except that of {@code keptId}. */
    private void markDeleted( final String slug, final String keptId ) {
        for ( final PageBodyState row : rows.findLiveBySlug( slug ) ) {
            if ( !row.canonicalId().strip().equals( keptId ) ) {
                markDeleted( row );
            }
        }
    }

    private void markDeleted( final PageBodyState row ) {
        rows.write( row.canonicalId().strip(), row.slug(), row.version(), row.bodyHash(), true );
    }

    private static Integer versionOrNull( final int version ) {
        return version > 0 ? version : null;
    }

    private static void attempt( final String what, final Runnable write ) {
        try {
            write.run();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not record the body state of {}; the next rebuild of the structural index corrects it: {}",
                    what, e.getMessage(), e );
        }
    }

    /** What a page was found to be during a check. */
    private record Found( String slug, Integer version, String bodyHash ) {
    }

    private final class CorpusCheck implements Check {

        private final boolean writes;
        private final Map< String, List< Found > > found = new HashMap<>();
        private final Set< String > unread = new HashSet<>();
        /** Every page name that was read, with a canonical id or without one. */
        private final Set< String > read = new HashSet<>();

        private CorpusCheck( final boolean writes ) {
            this.writes = writes;
        }

        @Override
        public void pageRead( final String slug, final String canonicalId, final int version, final String text ) {
            if ( !writes ) {
                return;
            }
            read.add( slug );
            if ( canonicalId != null && !canonicalId.isBlank() ) {
                attempt( "page " + slug, () -> found.computeIfAbsent( canonicalId, id -> new ArrayList<>() )
                        .add( new Found( slug, versionOrNull( version ), BodyHashes.bodyHash( text ) ) ) );
            }
        }

        @Override
        public void pageUnread( final String slug ) {
            unread.add( slug );
        }

        @Override
        public void finish() {
            if ( writes ) {
                attempt( "the pages of a rebuild", this::correct );
            }
        }

        /** One read of every row, then a write for each page whose row differs and each row without a page. */
        private void correct() {
            final Map< String, PageBodyState > existing = rows.findAll().stream()
                    .collect( Collectors.toMap( r -> r.canonicalId().strip(), Function.identity() ) );
            found.forEach( ( id, pages ) -> {
                final PageBodyState row = existing.get( id );
                // Two pages with one id is an authoring defect: stay with the one the row names, so it does not flip.
                final Found page = pages.stream().filter( p -> row != null && p.slug().equals( row.slug() ) )
                        .findFirst().orElseGet( () -> pages.stream().min( Comparator.comparing( Found::slug ) ).orElseThrow() );
                if ( row == null || !matches( row, page ) ) {
                    attempt( "page " + page.slug(),
                            () -> rows.write( id, page.slug(), page.version(), page.bodyHash(), false ) );
                }
            } );
            existing.forEach( ( id, row ) -> {
                if ( !row.deleted() && !found.containsKey( id ) && isGone( row.slug() ) ) {
                    attempt( "removal of page " + row.slug(), () -> markDeleted( row ) );
                }
            } );
        }

        /**
         * Whether the page of a row the check did not meet is gone: its name was read under another id or with no id
         * at all, or there is no such page. A page that exists but was not listed or not read (a save elsewhere
         * during the check) stays.
         */
        private boolean isGone( final String slug ) {
            return !unread.contains( slug ) && ( read.contains( slug ) || !pageExists.test( slug ) );
        }

        private boolean matches( final PageBodyState row, final Found page ) {
            return !row.deleted() && row.slug().equals( page.slug() )
                    && Objects.equals( row.version(), page.version() )
                    && Objects.equals( row.bodyHash(), page.bodyHash() );
        }
    }
}
