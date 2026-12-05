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

import java.sql.SQLException;
import java.time.Instant;

/**
 * The standby's takeover window (design C4): how long, on the monotonic clock, every lease read succeeded and the
 * row's {@code (epoch, renewed)} stayed the same. A changed key restarts it; a failed read closes it, so the next read
 * starts it again. Tick-thread only (the {@link RoleMachine}'s standby tick and acquire).
 */
final class TakeoverWindow {

    private static final Logger LOG = LogManager.getLogger( RoleMachine.class );

    private record Key( long epoch, Instant renewed ) { }

    private boolean open;
    private long start;
    private Key lastKey;
    /** A failed read logs its stack trace at most once a minute (a 1 s poll would flood the log). */
    private final OncePerMinute stackLog = new OncePerMinute();

    /** Restarts the window when it is closed or {@code (epoch, renewed)} changed, else keeps its start. */
    void track( final LeaseRow row, final long now ) {
        final Key key = new Key( row.epoch(), row.renewed() );
        if ( !open || !key.equals( lastKey ) ) {
            open = true;
            start = now;
            lastKey = key;
        }
    }

    /** True once the window has lasted {@code need} nanoseconds; call {@link #track} first. */
    boolean lasted( final long now, final long need ) {
        return now - start >= need;
    }

    /** The next read starts the window again. */
    void close() {
        open = false;
    }

    /** A lease read failed: the window closes; WARN every time, the stack trace at most once a minute. */
    void readFailed( final SQLException e, final long now ) {
        close();
        if ( stackLog.due( now ) ) {
            stackLog.mark( now );
            LOG.warn( "Lease read failed; the takeover window starts again: {}", e.getMessage(), e );
        } else {
            LOG.warn( "Lease read failed; the takeover window starts again: {} (stack trace logged at most once a "
                    + "minute)", e.getMessage() );
        }
    }
}
