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
import java.time.Instant;

/**
 * An in-memory {@code ha_lease} row with the same rules as {@link JdbcLeaseStore}'s SQL. Its "database clock" is the
 * shared {@link FakeClock}, so lease expiry and the machines' monotonic deadlines run on one fake time line.
 * {@link #failing} makes every call throw, as an unreachable database does.
 */
final class FakeLeaseStore implements LeaseStore {

    private static final Instant DB_EPOCH = Instant.parse( "2026-12-03T00:00:00Z" );

    private final FakeClock clock;

    volatile boolean failing;
    /** Runs inside {@link #renew} before the row is checked (another thread's work landing mid-call). */
    Runnable duringRenew = () -> { };
    /** Runs inside {@link #acquire} before the row is checked (another thread's work landing mid-call). */
    Runnable duringAcquire = () -> { };
    /** The next acquire applies its update, then the acknowledgement is lost: the caller gets an SQLException. */
    boolean loseNextAcquireAck;
    /** How long a renew takes; the database's now() is the start of the call, the caller sees the end. */
    Duration renewLatency = Duration.ZERO;
    int renewCalls;
    int acquireCalls;
    int readCalls;

    String holder;
    long epoch;
    Instant expires = DB_EPOCH;
    Instant renewed = DB_EPOCH;
    boolean released;
    String holderVersion;
    Instant lastTakeover;
    TakeoverKind takeoverKind;
    boolean hold;
    Instant lastUnplannedTakeover;
    /** The fake Postgres's {@code pg_postmaster_start_time()}; {@link #restartStack} moves it to now. */
    Instant postmasterStart = DB_EPOCH.minusSeconds( 86_400 );

    FakeLeaseStore( final FakeClock clock ) {
        this.clock = clock;
    }

    Instant now() {
        return DB_EPOCH.plusNanos( clock.nanoTime() - FakeClock.ORIGIN );
    }

    /** The row as {@link #read()} would return it, ignoring {@link #failing} (a test's look behind the curtain). */
    synchronized LeaseRow peek() {
        return new LeaseRow( holder, epoch, expires, renewed, released, holderVersion, lastTakeover, takeoverKind,
                hold, expires.isBefore( now() ), now(), renewed.isBefore( postmasterStart ) );
    }

    /** The host rebooted: this Postgres started now, after the holder's last renew. */
    synchronized void restartStack() {
        postmasterStart = now();
    }

    /** Another container holds the lease at {@code e}, renewed now. */
    synchronized void heldBy( final String h, final long e ) {
        holder = h;
        epoch = e;
        renewed = now();
        expires = now().plusSeconds( 30 );
        released = false;
    }

    @Override
    public synchronized LeaseRow read() throws SQLException {
        readCalls++;
        fail();
        return peek();
    }

    @Override
    public synchronized AcquireResult acquire( final String h, final long seenEpoch, final String version,
                                               final Duration lease, final Duration holdWindow ) throws SQLException {
        acquireCalls++;
        fail();
        duringAcquire.run();
        final Instant now = now();
        if ( epoch != seenEpoch || hold || !( released || epoch == 0 || expires.isBefore( now ) ) ) {
            return new AcquireResult.Lost();
        }
        final boolean unplanned = !released && epoch > 0;
        final boolean restarted = renewed.isBefore( postmasterStart );
        final boolean suppress = unplanned && !restarted && lastUnplannedTakeover != null
                && lastUnplannedTakeover.isAfter( now.minus( holdWindow ) );
        if ( suppress ) {
            hold = true;
            return new AcquireResult.Suppressed( epoch );
        }
        holder = h;
        epoch++;
        expires = now.plus( lease );
        renewed = now;
        released = false;
        holderVersion = version;
        lastTakeover = now;
        takeoverKind = unplanned ? TakeoverKind.UNPLANNED : TakeoverKind.PLANNED;
        if ( unplanned && !restarted ) lastUnplannedTakeover = now;
        if ( loseNextAcquireAck ) {
            loseNextAcquireAck = false;
            throw new SQLException( "fake connection reset after commit", "08006" );
        }
        return new AcquireResult.Acquired( epoch, takeoverKind );
    }

    @Override
    public synchronized boolean renew( final String h, final long e, final Duration lease ) throws SQLException {
        renewCalls++;
        fail();
        duringRenew.run();
        if ( !h.equals( holder ) || e != epoch ) return false;
        expires = now().plus( lease );
        renewed = now();
        clock.advance( renewLatency );
        return true;
    }

    @Override
    public synchronized boolean release( final String h, final long e ) throws SQLException {
        fail();
        if ( !h.equals( holder ) || e != epoch ) return false;
        holder = null;
        released = true;
        expires = now();
        return true;
    }

    @Override
    public synchronized boolean handBack( final String h, final long e, final String previousVersion )
            throws SQLException {
        final boolean released = release( h, e );
        if ( released ) holderVersion = previousVersion;
        return released;
    }

    @Override
    public synchronized void setHold( final boolean h ) throws SQLException {
        fail();
        hold = h;
    }

    private void fail() throws SQLException {
        if ( failing ) throw new SQLException( "fake database unreachable", "08006" );
    }
}
