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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Properties;

/**
 * Frontier detection of a frozen former active (design C): in lease mode every saved page version records the lease
 * epoch it was written under ({@code <version>.ha.epoch}). The active container that finds a version written under an
 * older epoch, with a file time after its own promotion, logs {@code ha.stale_write}. Advisory only: it never fails a
 * save and never throws. A version with no epoch (an operator's file push, or a version from single mode) is never
 * flagged.
 * <p>
 * Clock assumption: {@link #promotedAt} is this container's wall clock, while the version file's time comes from the
 * writer's host, so the check assumes the same host or bounded clock skew. In production both containers share docker1.
 */
public final class StaleWriteDetector {

    private static final Logger LOG = LogManager.getLogger( StaleWriteDetector.class );

    /** The suffix of the per-version property: {@code <version>.ha.epoch}. */
    public static final String EPOCH_KEY = "ha.epoch";

    /** Wall time the write guard opened; {@link Long#MAX_VALUE} until a promotion records it, so nothing is flagged. */
    private static volatile long promotedAtMillis = Long.MAX_VALUE;

    private StaleWriteDetector() {
    }

    /** Records when this container's guard opened (Promotion calls it just before {@code openForWrites}). */
    public static void promotedAt( final long epochMillis ) {
        promotedAtMillis = epochMillis;
    }

    /** Forgets the promotion time; for tests. */
    static void reset() {
        promotedAtMillis = Long.MAX_VALUE;
    }

    /**
     * Logs {@code ha.stale_write} when this container is active, the version carries a lower epoch than ours, and its
     * file time is after our promotion.
     *
     * @param versionProps the page's version properties ({@code <version>.ha.epoch} is read from it)
     * @param fileLastModified the version file's last-modified time, epoch milliseconds
     */
    public static void check( final String page, final int version, final Properties versionProps,
                              final long fileLastModified ) {
        try {
            final HaRuntime runtime = HaRuntime.current();
            if ( !runtime.leaseMode() || runtime.role() != HaRole.ACTIVE || versionProps == null ) {
                return;
            }
            final String raw = versionProps.getProperty( version + "." + EPOCH_KEY );
            if ( raw == null ) {
                return;
            }
            final long versionEpoch = Long.parseLong( raw.trim() );
            final long ours = runtime.machine().epoch();
            if ( versionEpoch < ours && fileLastModified > promotedAtMillis ) {
                HaEvents.staleWrite( runtime.machine().holder(), ours, page, version, versionEpoch );
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not check version {} of {} for a stale write: {}", version, page, e.getMessage(), e );
        }
    }
}
