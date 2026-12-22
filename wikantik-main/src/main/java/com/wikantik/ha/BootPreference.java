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

import java.time.Duration;
import java.time.Instant;

/**
 * Rule D3.2, after a host restart the version that was last active wins: how long a standby waits before taking a
 * free lease row. Tick-thread only (the {@link RoleMachine}'s standby tick).
 *
 * <p>A young machine (under {@link #YOUNG}) whose version differs from the row's {@code holder_version} <em>defers</em>
 * only when the row's freedom says the host restarted: Postgres restarted since the holder last renewed
 * ({@link LeaseRow#stackRestarted()}), or the row went free (expired, or released) before this machine's first lease
 * read. A spare that read the row while it was valid and then saw the holder die does not defer, whatever its age, so
 * a crash is taken over after the normal lease period, not won by the restarted victim.
 * <ul>
 *   <li>An expired row: one lease period of stillness; two when deferring.</li>
 *   <li>A released row: at once (a planned handover: the new slot booted, read the row, then the old one released
 *       it); after a stack restart or when released before the first read, after no wait, or one lease period when
 *       deferring.</li>
 *   <li>A never-held row: at once.</li>
 * </ul>
 * The instants are the database's: a release sets {@code expires = now()}, compared with the {@code now()} of this
 * machine's first read. A missing {@code holder_version} means no preference.
 */
final class BootPreference {

    /** A machine younger than this prefers the version that was last active. */
    static final Duration YOUNG = Duration.ofMinutes( 5 );

    private final String version;
    /** The lease period, in nanoseconds. */
    private final long leaseNanos;
    /** The {@code System.nanoTime()}-scale instant this machine started; the {@code now} arguments are on the same clock. */
    private final long startedNanos;
    /** The database's now() at this machine's first successful lease read; null until then. */
    private Instant firstReadAt;

    BootPreference( final String version, final Duration lease, final long startedNanos ) {
        this.version = version;
        this.leaseNanos = lease.toNanos();
        this.startedNanos = startedNanos;
    }

    /** Records the database's clock of the first successful read. */
    void noteRead( final LeaseRow row ) {
        if ( firstReadAt == null ) {
            firstReadAt = row.now();
        }
    }

    /**
     * True when the row may be taken on this poll, without a window: never held, or released by a planned handover
     * (after this machine's first read, with no stack restart since the last renew).
     */
    boolean takeAtOnce( final LeaseRow row ) {
        return row.epoch() == 0 || row.released() && !row.stackRestarted() && !freeBeforeFirstRead( row );
    }

    /** Nanoseconds a free row must hold still before it is taken. */
    long need( final LeaseRow row, final long now ) {
        final boolean defer = defers( row, now );
        if ( row.released() ) {
            return defer ? leaseNanos : 0;
        }
        return defer ? 2 * leaseNanos : leaseNanos;
    }

    /**
     * Whether this machine defers to the version that was last active: young, on another version than the row's
     * {@code holder_version}, and the row says the host restarted (stack restarted, or free before the first read).
     */
    boolean defers( final LeaseRow row, final long now ) {
        return young( now ) && row.holderVersion() != null && !row.holderVersion().equals( version )
                && ( row.stackRestarted() || freeBeforeFirstRead( row ) );
    }

    private boolean young( final long now ) {
        return now - startedNanos < YOUNG.toNanos();
    }

    /**
     * The row went free before this machine first read it: {@code expires} is the expiry of an unreleased row and the
     * release instant of a released one, compared with the database's {@code now()} at the first read.
     */
    private boolean freeBeforeFirstRead( final LeaseRow row ) {
        return firstReadAt != null && row.expires() != null && row.expires().isBefore( firstReadAt );
    }
}
