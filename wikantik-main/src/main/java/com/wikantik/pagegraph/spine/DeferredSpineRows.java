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
package com.wikantik.pagegraph.spine;

import com.wikantik.api.pagegraph.PageDescriptor;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * The canonical-id and verification rows a standby indexed but was not allowed to write: per page, the descriptor and
 * the frontmatter fields the verification row is computed from, in the order a rebuild met them (a page re-indexed
 * later moves to the end, as a later save would). Promotion's deferred persist writes them from here, the same way
 * {@link DefaultStructuralIndexService#rebuild()} would, when the projection has been vouched for.
 *
 * <p><b>Locking:</b> none of its own; guarded by the monitor of the owning index.</p>
 */
final class DeferredSpineRows {

    private static final Logger LOG = LogManager.getLogger( DeferredSpineRows.class );

    /** The frontmatter fields {@code applyVerification} reads. */
    private static final List< String > VERIFICATION_FIELDS =
            List.of( "verified_at", "verified_by", "confidence", "audience" );

    /** One page's unwritten rows. */
    record Row( PageDescriptor descriptor, Map< String, Object > verificationFields ) { }

    private final Map< String, Row > bySlug = new LinkedHashMap<>();

    /** Whether the owning index's last full rebuild completed. */
    private boolean projectionComplete;

    /** The owning index's revision at the last vouch, or -1; used once. */
    private long vouchedRevision = -1;

    /** A full rebuild starts: every row is met again, and the projection is not complete until it ends. */
    void rebuildStarted() {
        bySlug.clear();
        projectionComplete = false;
    }

    /**
     * The full rebuild ran to its end. It is complete only when it read every page: one it failed to read (or
     * indexed blank after a failed read) would be served as it is, so a promotion must then rebuild in full.
     */
    void rebuildCompleted( final int unreadPages ) {
        projectionComplete = unreadPages == 0;
        if ( !projectionComplete ) {
            LOG.warn( "Structural index rebuild could not read {} page(s): it is not complete, so a promotion "
                    + "rebuilds it in full instead of persisting from it", unreadPages );
        }
    }

    /**
     * Records the vouch for the projection at {@code revision}; refused (false) while the last full rebuild did not
     * complete, as the projection is then not known to cover the store.
     */
    boolean vouch( final long revision ) {
        if ( projectionComplete ) {
            vouchedRevision = revision;
        }
        return projectionComplete;
    }

    /**
     * Consumes the vouch: true when one was recorded at {@code revision} (nothing moved the projection since) and
     * rows may now be written.
     */
    boolean takeVouch( final long revision, final BooleanSupplier writable ) {
        final long vouched = vouchedRevision;
        vouchedRevision = -1;
        return vouched >= 0 && vouched == revision && writable.getAsBoolean();
    }

    /**
     * Writes every deferred row whose page the projection still holds under the same canonical id, in order, through
     * {@code write} (the index's own per-page write), then forgets them all.
     *
     * @return the pages written
     */
    int writeAll( final Collection< PageDescriptor > projection,
                  final BiConsumer< PageDescriptor, Map< String, Object > > write ) {
        final Map< String, PageDescriptor > bySlugNow = new HashMap<>();
        for ( final PageDescriptor pd : projection ) {
            bySlugNow.put( pd.slug(), pd );
        }
        int written = 0;
        for ( final Row row : rows() ) {
            final PageDescriptor pd = bySlugNow.get( row.descriptor().slug() );
            if ( pd != null && pd.canonicalId().equals( row.descriptor().canonicalId() ) ) {
                write.accept( pd, row.verificationFields() );
                written++;
            }
        }
        bySlug.clear();
        return written;
    }

    /** Records (or replaces, moving it to the end) the page's unwritten rows. */
    void defer( final PageDescriptor descriptor, final Map< String, Object > frontmatter ) {
        final Map< String, Object > fields = new HashMap<>();
        for ( final String key : VERIFICATION_FIELDS ) {
            if ( frontmatter.containsKey( key ) ) {
                fields.put( key, frontmatter.get( key ) );
            }
        }
        bySlug.remove( descriptor.slug() );
        bySlug.put( descriptor.slug(), new Row( descriptor, fields ) );
    }

    void forget( final String slug ) {
        bySlug.remove( slug );
    }

    /** A copy, in order; safe to iterate while rows are written. */
    List< Row > rows() {
        return List.copyOf( bySlug.values() );
    }
}
