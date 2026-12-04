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
 * <ul>
 *   <li>An expired row: one lease period of stillness; two for a young machine (under {@link #YOUNG}) whose version
 *       differs from the row's {@code holder_version}.</li>
 *   <li>A row released before this machine's first lease read: at once; one lease period for a young machine on
 *       another version. A clean host reboot leaves such a row (the old active's SIGTERM drain released it).</li>
 *   <li>A row released after the first read (a planned handover: the new slot booted, read the row, then the old
 *       one released it): at once. So is a never-held row, and any row when an instant is unknown.</li>
 * </ul>
 * Both instants are the database's: a release sets {@code expires = now()}, compared with the {@code now()} of this
 * machine's first read. A missing {@code holder_version} means no preference.
 */
final class BootPreference {

    /** A machine younger than this prefers the version that was last active. */
    static final Duration YOUNG = Duration.ofMinutes( 5 );

    private final String version;
    private final long lease;
    private final long startedNanos;
    /** The database's now() at this machine's first successful lease read; null until then. */
    private Instant firstReadAt;

    BootPreference( final String version, final Duration lease, final long startedNanos ) {
        this.version = version;
        this.lease = lease.toNanos();
        this.startedNanos = startedNanos;
    }

    /** Records the database's clock of the first successful read. */
    void noteRead( final LeaseRow row ) {
        if ( firstReadAt == null ) {
            firstReadAt = row.now();
        }
    }

    /** True when the row may be taken on this poll, without a window: never held, or released by a planned handover. */
    boolean takeAtOnce( final LeaseRow row ) {
        return row.epoch() == 0 || row.released() && !releasedBeforeFirstRead( row );
    }

    /** Nanoseconds a free row must hold still (expired, or released before the first read) before it is taken. */
    long need( final LeaseRow row, final long now ) {
        final boolean preferOther = now - startedNanos < YOUNG.toNanos() && row.holderVersion() != null
                && !row.holderVersion().equals( version );
        if ( row.released() ) {
            return preferOther ? lease : 0;
        }
        return preferOther ? 2 * lease : lease;
    }

    private boolean releasedBeforeFirstRead( final LeaseRow row ) {
        return firstReadAt != null && row.expires() != null && row.expires().isBefore( firstReadAt );
    }
}
