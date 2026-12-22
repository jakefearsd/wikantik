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

import java.sql.SQLException;
import java.time.Duration;

/** The shared lease row. Every time comparison happens in the database, never against the app's clock. */
public interface LeaseStore {

    /** The row as the database sees it now. */
    LeaseRow read() throws SQLException;

    /**
     * Takes the row when it is free (never held, released, or expired) at {@code seenEpoch} and no hold is set. An
     * unplanned takeover inside {@code holdWindow} of the last one sets the hold instead, unless the row was last
     * renewed before this Postgres started (a stack restart, decided in the same statement): that takeover is never
     * suppressed and does not stamp the window.
     */
    AcquireResult acquire( String holder, long seenEpoch, String version, Duration lease, Duration holdWindow )
            throws SQLException;

    /** Extends the lease; succeeds even when it has expired, as long as holder and epoch still match. */
    boolean renew( String holder, long epoch, Duration lease ) throws SQLException;

    /** Releases the lease (the row becomes free at once); true when holder and epoch still matched. */
    boolean release( String holder, long epoch ) throws SQLException;

    /**
     * Hands back a lease taken by a container that began stopping: released as {@link #release} does, conditional on
     * holder and epoch, with {@code holder_version} set back to {@code previousVersion} (the value read before the
     * acquire; may be null), so the row names the version that was last active again.
     */
    boolean handBack( String holder, long epoch, String previousVersion ) throws SQLException;

    /** Sets or clears the failover hold that suppresses an unplanned takeover. */
    void setHold( boolean hold ) throws SQLException;
}
