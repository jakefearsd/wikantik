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

import com.wikantik.api.providers.PageProvider;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * The saved-page-listing bookkeeping of {@link StandbyCatchUp}: which listing the file holds, the previous run's
 * listing waiting for its queued work to flush, and the capture/save steps a clean shutdown uses. A saved listing must
 * never be newer than what the indexes applied; older is always safe.
 *
 * <p><b>Locking:</b> this class takes no lock and its state is not thread-safe on its own. It is guarded by the
 * monitor of the owning {@link StandbyCatchUp}: every caller holds it (the catch-up's synchronized {@code run}
 * methods and {@code captureListingForSave}/{@code saveCaptured}). Nothing here calls back into the catch-up, so there
 * is no lock-order risk.</p>
 */
final class SavedListing {

    private static final Logger LOG = LogManager.getLogger( SavedListing.class );

    /** The longest {@link #saveWhenIdle} waits for the queues, whatever budget it is given. */
    private static final Duration MAX_IDLE_WAIT = Duration.ofSeconds( 5 );
    /** The queues must read idle on two checks this far apart. */
    private static final long IDLE_CHECK_MILLIS = 100;

    private final Path file;
    private final BooleanSupplier queuesIdle;
    /** The last listing written to {@link #file} (or read from it at boot); an equal one is not written again. */
    private PageListingSnapshot lastSaved;
    /** The listing of the previous run, saved once its re-processing has flushed (nothing owed, queues idle). */
    private PageListingSnapshot pendingSave;

    /**
     * @param file       where the listing is kept; null: none is read or written
     * @param queuesIdle true when no page update is still queued in the search index or the ontology store; null reads
     *                   as idle
     */
    SavedListing( final Path file, final BooleanSupplier queuesIdle ) {
        this.file = file;
        this.queuesIdle = queuesIdle;
        this.lastSaved = file == null ? null : PageListingSnapshot.load( file ).orElse( null );
    }

    /** True when a listing file is configured. */
    boolean enabled() {
        return file != null;
    }

    /** The listing read from the file at construction (or last saved); null when there is none. */
    PageListingSnapshot lastSaved() {
        return lastSaved;
    }

    /** Start of a run: the previous run's listing is saved if all its work has been applied (nothing owed, queues idle). */
    void savePending( final boolean stopping, final boolean owed ) {
        if ( pendingSave != null && file != null && !stopping && !owed && idle() ) {
            save( pendingSave );
            pendingSave = null;
        }
    }

    /** End of a run: remember {@code now} for saving by a later run, unless one is waiting, stopping, or work is owed. */
    void offerPending( final PageListingSnapshot now, final boolean stopping, final boolean owed ) {
        if ( pendingSave == null && now != null && file != null && !stopping && !owed ) {
            pendingSave = now;
        }
    }

    /** Captures the store's listing now; null without a file or provider, or when the capture failed. */
    PageListingSnapshot capture( final PageProvider provider ) {
        if ( file == null || provider == null ) {
            return null;
        }
        return PageListingSnapshot.capture( provider );
    }

    /**
     * Waits for idle queues (two checks 100 ms apart, within {@code budget}, capped at {@code MAX_IDLE_WAIT}, 5 s) and saves {@code captured};
     * otherwise WARN and the older file stays.
     */
    void saveWhenIdle( final PageListingSnapshot captured, final Duration budget ) {
        final long limit = Math.min( Math.max( budget.toNanos(), 0L ), MAX_IDLE_WAIT.toNanos() );
        final long deadline = System.nanoTime() + limit;
        if ( !awaitIdleTwice( deadline ) ) {
            LOG.warn( "Not saving the page listing at shutdown: the search and ontology queues did not empty within "
                    + "{} ms; the older listing stays", limit / 1_000_000L );
            return;
        }
        save( captured );
    }

    /** True when the queues read idle on two checks about 100 ms apart before {@code deadline} (nanoTime). */
    private boolean awaitIdleTwice( final long deadline ) {
        int idleChecks = 0;
        while ( true ) {
            if ( idle() ) {
                if ( ++idleChecks == 2 ) {
                    return true;
                }
            } else {
                idleChecks = 0;
            }
            if ( System.nanoTime() + IDLE_CHECK_MILLIS * 1_000_000L > deadline ) {
                return false;
            }
            try {
                Thread.sleep( IDLE_CHECK_MILLIS );
            } catch ( final InterruptedException e ) {
                Thread.currentThread().interrupt();
                LOG.warn( "Interrupted while waiting for the index queues to empty before saving the page listing" );
                return false;
            }
        }
    }

    private boolean idle() {
        return queuesIdle == null || queuesIdle.getAsBoolean();
    }

    private void save( final PageListingSnapshot listing ) {
        if ( listing.equals( lastSaved ) ) {
            return;
        }
        try {
            listing.save( file );
            lastSaved = listing;
        } catch ( final IOException e ) {
            LOG.warn( "Could not save the page listing to {}; a restart will catch up from an older one: {}",
                    file, e.getMessage(), e );
        }
    }
}
