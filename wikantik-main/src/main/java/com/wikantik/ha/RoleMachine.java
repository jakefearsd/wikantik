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

import com.wikantik.jdbc.guard.WriteGuard;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The lease-mode role state machine, and the write guard it drives. Ticks arrive on one scheduler thread
 * ({@link #activeTick()} every renew interval, {@link #standbyTick()} every poll interval, dispatched by
 * {@link #role()}); {@link #isOpen()} is read from any thread, so everything it reads is volatile. Promotion and
 * drain call {@link #openForWrites()}, {@link #markActive()}, {@link #beginDrain()} and {@link #release()} from their
 * own threads; role changes are made under the instance lock so a lease lost meanwhile is never undone. Times on the
 * lease row are the database's; deadlines and windows are measured only on the {@link MonotonicClock}.
 *
 * <pre>
 * activeTick (every renew, while PROMOTING | ACTIVE | DRAINING):
 *   if !probe.ok():                       checkDeadline()
 *                                         if the deadline has passed: try row = store.read()   (a hung container must not stay active)
 *                                             if row.holder != me or row.epoch != epoch: loseLease(epoch)
 *                                           catch SQLException: WARN, nothing
 *                                         return
 *   t0 = clock.nanoTime()                 (before the renew: the database's now() is its transaction start)
 *   try renewed = store.renew(holder, epoch, lease)
 *   catch SQLException:                   checkDeadline(); return
 *   if !renewed:                          role = EXITING; writable = false; HaEvents.leaseLost; listener.leaseLost(); return
 *   deadlineNanos = t0 + deadline; lastRenewNanos = t0
 *   if now &gt;= deadlineNanos: checkDeadline()     (answered too late: still closed)
 *   else: deadlineLogged = false                  (guard reopens if writable)
 * loseLease: under the lock, if role == EXITING (this container released it meanwhile): INFO, no event, return
 * checkDeadline: if clock.nanoTime() &gt;= deadlineNanos and !deadlineLogged: HaEvents.deadlinePassed; deadlineLogged = true
 *
 * standbyTick (every poll, while STANDBY and not stopping):
 *   try row = store.read()  catch SQLException: windowStart = null; return
 *   if firstReadAt == null: firstReadAt = row.now      (the database's now() at this machine's first read)
 *   if row.holder == me and !row.released:       (an acquire committed, its answer was lost)
 *                store.release(me, row.epoch) (WARN once per epoch; INFO only if it committed, else WARN); return
 *                                                → next poll takes it as PLANNED
 *   lastSeenHold = row.hold
 *   if row.hold: if row.expired and (lastSuppressLog == null or now - lastSuppressLog &gt;= 60 s):
 *                    HaEvents.failoverSuppressed(…, "hold_set"); lastSuppressLog = now
 *                return
 *   if row.epoch == 0, or row.released and not (row.expires &lt; firstReadAt): tryAcquire(row.epoch); return
 *                 (a release sets expires = now(): a planned handover releases after the new slot's first read)
 *   key = (row.epoch, row.renewed)
 *   if windowStart == null or key != lastKey: windowStart = now; lastKey = key
 *   preferOther = now - startedNanos &lt; YOUNG (5 min) and row.holderVersion != null and != my version
 *   need = row.released ? (preferOther ? lease : 0) : (preferOther ? 2 * lease : lease)
 *                 (a rebooted container prefers the version that was last active; a different one waits one more
 *                  lease, whether the old active's lease expired or its SIGTERM drain released it before this JVM ran)
 *   if (row.released or row.expired) and now - windowStart &gt;= need: tryAcquire(row.epoch)
 * tryAcquire(seen): t0 = clock.nanoTime(); r = store.acquire(holder, seen, version, lease, holdWindow)
 *   Acquired, stopping meanwhile → store.release(holder, r.epoch) (handed straight back; no promotion)
 *   Acquired → promotions[kind]++; epoch = r.epoch; deadlineNanos = t0 + deadline; role = PROMOTING; listener.acquired(epoch, kind)
 *   Suppressed → HaEvents.failoverSuppressed(…, "hold_window"); lastSuppressLog = now   Lost → windowStart = null
 *   SQLException → windowStart = null (WARN)
 * </pre>
 *
 * A container that is stopping ({@link #stopAcquiring()}: the SIGTERM drain request, or the engine's shutdown) never
 * takes the lease, so a standby dying beside a releasing active on a host reboot cannot grab the released row.
 *
 * <p>A failed probe or an unreachable database never makes the active container exit: the guard closes at the
 * deadline and reopens at the next successful renew. Only a renew that finds the lease taken does.
 */
public final class RoleMachine implements WriteGuard {

    private static final Logger LOG = LogManager.getLogger( RoleMachine.class );
    /** A machine younger than this prefers the version that was last active (rule D3.2). */
    static final Duration YOUNG = BootPreference.YOUNG;
    private static final long SUPPRESS_LOG_EVERY = Duration.ofMinutes( 1 ).toNanos();

    private final HaConfig cfg;
    private final LeaseStore store;
    private final SelfProbe probe;
    private final MonotonicClock clock;
    private final RoleListener listener;
    private final String version;
    private final String holder;
    private final long deadline;
    private final BootPreference boot;
    private final AtomicLong plannedPromotions = new AtomicLong();
    private final AtomicLong unplannedPromotions = new AtomicLong();

    private volatile HaRole role = HaRole.STANDBY;
    private volatile long epoch;
    private volatile boolean writable;
    private volatile long deadlineNanos;
    private volatile long lastRenewNanos;
    private volatile boolean everHeld;
    private volatile boolean lastSeenHold;
    private volatile boolean stopping;

    // Tick-thread only.
    private boolean deadlineLogged;
    private boolean windowOpen;
    private long windowStart;
    private WindowKey lastKey;
    private boolean suppressLogged;
    private long lastSuppressLog;
    private long strandedWarned = -1;

    private record WindowKey( long epoch, Instant renewed ) { }

    public RoleMachine( final HaConfig cfg, final LeaseStore store, final SelfProbe probe,
                        final MonotonicClock clock, final RoleListener listener, final String version ) {
        this.cfg = cfg;
        this.store = store;
        this.probe = probe;
        this.clock = clock;
        this.listener = listener;
        this.version = version;
        this.holder = cfg.holderId();
        this.deadline = cfg.deadline().toNanos();
        final long startedNanos = clock.nanoTime();
        this.boot = new BootPreference( version, cfg.lease(), startedNanos );
        this.deadlineNanos = startedNanos;
    }

    public HaRole role() {
        return role;
    }

    public long epoch() {
        return epoch;
    }

    public String holder() {
        return holder;
    }

    /** Whether the last successful standby read of the lease row had the hold flag set. */
    public boolean lastSeenHold() {
        return lastSeenHold;
    }

    /** Promotions this container made, by takeover kind. */
    public long promotions( final TakeoverKind kind ) {
        return ( kind == TakeoverKind.PLANNED ? plannedPromotions : unplannedPromotions ).get();
    }

    /** The self-probe run before each renew; for tests. */
    SelfProbe probe() {
        return probe;
    }

    @Override
    public boolean isOpen() {
        return writable && clock.nanoTime() - deadlineNanos < 0;
    }

    @Override
    public String describe() {
        return "role=" + role.name().toLowerCase( Locale.ROOT ) + " epoch=" + epoch + " writable=" + writable
                + " deadline=" + ( clock.nanoTime() - deadlineNanos >= 0 ? "passed" : "ok" );
    }

    /** Promotion has caught up: writes may go through (while the deadline holds). Ignored once the lease is gone. */
    public synchronized void openForWrites() {
        if ( role == HaRole.PROMOTING || role == HaRole.ACTIVE ) {
            writable = true;
        } else {
            LOG.warn( "Not opening the write guard: role is {} (epoch {})", role, epoch );
        }
    }

    /** Promotion finished: readiness turns 200. Ignored unless promoting. */
    public synchronized void markActive() {
        if ( role == HaRole.PROMOTING ) {
            role = HaRole.ACTIVE;
        } else {
            LOG.warn( "Not marking active: role is {} (epoch {})", role, epoch );
        }
    }

    /** A planned handover started; the guard stays open so in-flight work can finish. */
    public synchronized void beginDrain() {
        if ( role == HaRole.ACTIVE || role == HaRole.PROMOTING ) {
            role = HaRole.DRAINING;
        } else {
            LOG.warn( "Not draining: role is {} (epoch {})", role, epoch );
        }
    }

    /**
     * Closes the guard, then hands the lease back. True when the database recorded the release; a standby holds
     * nothing to release and gets false.
     */
    public boolean release() {
        final long held;
        synchronized ( this ) {
            if ( role == HaRole.STANDBY ) {
                LOG.warn( "Not releasing: this container is a standby and holds no lease" );
                return false;
            }
            writable = false;
            role = HaRole.EXITING;
            held = epoch;
        }
        try {
            final boolean released = store.release( holder, held );
            if ( !released ) {
                LOG.warn( "Lease release found no row for holder {} at epoch {}; it was already taken", holder, held );
            }
            return released;
        } catch ( final SQLException e ) {
            LOG.warn( "Could not release the lease (holder {}, epoch {}); the standby will wait it out: {}",
                    holder, held, e.getMessage(), e );
            return false;
        }
    }

    /**
     * The engine shut down: the guard closes for good and the role turns EXITING, without touching the lease row (a
     * lease still held is waited out by the standby). A data source wrapped over this machine refuses writes from here.
     */
    public synchronized void retire() {
        writable = false;
        role = HaRole.EXITING;
    }

    /** The container is stopping (SIGTERM, or the engine shutting down): from here on it never acquires. */
    public synchronized void stopAcquiring() {
        if ( !stopping ) {
            LOG.info( "The container is stopping: it no longer takes the lease (role {})", role );
        }
        stopping = true;
    }

    /** Whether {@link #stopAcquiring()} was called. */
    public boolean stopping() {
        return stopping;
    }

    /** Nanoseconds since the start of the last successful renew (or acquire); -1 when never held. */
    public long nanosSinceRenew() {
        return everHeld ? clock.nanoTime() - lastRenewNanos : -1;
    }

    /** One renew-interval tick while holding the lease. */
    public void activeTick() {
        final HaRole r = role;
        if ( r != HaRole.PROMOTING && r != HaRole.ACTIVE && r != HaRole.DRAINING ) {
            return;
        }
        if ( !probeOk() ) {
            checkDeadline();
            if ( clock.nanoTime() - deadlineNanos >= 0 ) {
                checkLeaseTaken();
            }
            return;
        }
        final long held = epoch;
        final long t0 = clock.nanoTime();
        final boolean renewed;
        try {
            renewed = store.renew( holder, held, cfg.lease() );
        } catch ( final SQLException e ) {
            LOG.warn( "Lease renew failed (holder {}, epoch {}); will retry: {}", holder, held, e.getMessage(), e );
            checkDeadline();
            return;
        }
        if ( !renewed ) {
            loseLease( held );
            return;
        }
        deadlineNanos = t0 + deadline;
        lastRenewNanos = t0;
        if ( clock.nanoTime() - deadlineNanos >= 0 ) {
            checkDeadline();                  // the answer came too late: the guard stays closed, say so
        } else {
            deadlineLogged = false;
        }
    }

    /** A hung container (probe failing past its deadline) exits once the row shows the lease taken. */
    private void checkLeaseTaken() {
        final long held = epoch;
        final LeaseRow row;
        try {
            row = store.read();
        } catch ( final SQLException e ) {
            LOG.warn( "Lease read failed while the self-probe fails (holder {}, epoch {}); staying as is: {}",
                    holder, held, e.getMessage(), e );
            return;
        }
        if ( !holder.equals( row.holder() ) || row.epoch() != held ) {
            LOG.warn( "The self-probe fails and the lease row now names {} at epoch {} (this container held {}); exiting",
                    row.holder(), row.epoch(), held );
            loseLease( held );
        }
    }

    /** One poll-interval tick while standing by. */
    public void standbyTick() {
        if ( role != HaRole.STANDBY || stopping ) {
            return;
        }
        final LeaseRow row;
        try {
            row = store.read();
        } catch ( final SQLException e ) {
            LOG.warn( "Lease read failed; the takeover window starts again: {}", e.getMessage(), e );
            windowOpen = false;
            return;
        }
        boot.noteRead( row );
        if ( holder.equals( row.holder() ) && !row.released() ) {
            releaseStranded( row.epoch() );
            return;
        }
        lastSeenHold = row.hold();
        final long now = clock.nanoTime();
        if ( row.hold() ) {
            logHoldOncePerMinute( row, now );
            return;
        }
        if ( boot.takeAtOnce( row ) ) {
            tryAcquire( row.epoch() );
            return;
        }
        if ( windowFull( row, now ) ) {
            tryAcquire( row.epoch() );
        }
    }

    private void logHoldOncePerMinute( final LeaseRow row, final long now ) {
        if ( row.expired() && ( !suppressLogged || now - lastSuppressLog >= SUPPRESS_LOG_EVERY ) ) {
            HaEvents.failoverSuppressed( holder, row.epoch(), "hold_set" );
            noteSuppressLog( now );
        }
    }

    /**
     * Restarts the window when {@code (epoch, renewed)} changed; true once a free row (expired, or released before this
     * machine's first read) has held still as long as {@link BootPreference#need} says.
     */
    private boolean windowFull( final LeaseRow row, final long now ) {
        final WindowKey key = new WindowKey( row.epoch(), row.renewed() );
        if ( !windowOpen || !key.equals( lastKey ) ) {
            windowOpen = true;
            windowStart = now;
            lastKey = key;
        }
        return ( row.released() || row.expired() ) && now - windowStart >= boot.need( row, now );
    }

    /** Only from {@link #standbyTick}, which never runs once stopping; {@link #promote} checks again after the acquire. */
    private void tryAcquire( final long seen ) {
        final long t0 = clock.nanoTime();
        final AcquireResult r;
        try {
            r = store.acquire( holder, seen, version, cfg.lease(), cfg.holdWindow() );
        } catch ( final SQLException e ) {
            LOG.warn( "Lease acquire failed (seen epoch {}); the takeover window starts again: {}",
                    seen, e.getMessage(), e );
            windowOpen = false;
            return;
        }
        switch ( r ) {
            case AcquireResult.Acquired a -> {
                if ( !promote( a, t0 ) ) {
                    handBack( a.epoch() );
                }
            }
            case AcquireResult.Suppressed s -> {
                HaEvents.failoverSuppressed( holder, s.epoch(), "hold_window" );
                noteSuppressLog( clock.nanoTime() );
            }
            case AcquireResult.Lost _ -> windowOpen = false;
        }
    }

    /** Takes the role an acquire won, unless the container began stopping meanwhile (then false: nothing changed). */
    private boolean promote( final AcquireResult.Acquired a, final long t0 ) {
        synchronized ( this ) {
            if ( stopping ) {
                return false;
            }
            epoch = a.epoch();
            deadlineNanos = t0 + deadline;
            lastRenewNanos = t0;
            everHeld = true;
            deadlineLogged = false;
            writable = false;
            role = HaRole.PROMOTING;
        }
        ( a.kind() == TakeoverKind.PLANNED ? plannedPromotions : unplannedPromotions ).incrementAndGet();
        windowOpen = false;
        LOG.info( "Acquired the lease at epoch {} ({}); promoting", a.epoch(), a.kind().column() );
        listener.acquired( a.epoch(), a.kind() );
        return true;
    }

    /**
     * An acquire committed after the container began stopping: hand the lease straight back, so the other slot takes
     * it as planned instead of waiting out a lease held by a container that is going away.
     */
    private void handBack( final long acquired ) {
        windowOpen = false;
        try {
            if ( store.release( holder, acquired ) ) {
                LOG.info( "Acquired the lease at epoch {} while stopping; released it again", acquired );
            } else {
                LOG.warn( "Acquired the lease at epoch {} while stopping; its release found the row changed", acquired );
            }
        } catch ( final SQLException e ) {
            LOG.warn( "Acquired the lease at epoch {} while stopping and could not release it; it frees itself on"
                    + " expiry: {}", acquired, e.getMessage(), e );
        }
    }

    /**
     * The row names this standby as holder: an acquire committed but its answer was lost. Hand it back so the next
     * poll takes it at once as planned, rather than waiting out the lease and recording an unplanned takeover.
     */
    private void releaseStranded( final long stranded ) {
        if ( stranded != strandedWarned ) {
            LOG.warn( "The lease row names this standby ({}) as holder at epoch {}: an acquire committed but its"
                    + " answer was lost; releasing it", holder, stranded );
            strandedWarned = stranded;
        }
        final boolean released;
        try {
            released = store.release( holder, stranded );
        } catch ( final SQLException e ) {
            LOG.warn( "Could not release the stranded lease at epoch {}; will retry: {}", stranded, e.getMessage(), e );
            return;
        }
        if ( released ) {
            LOG.info( "Released the stranded lease at epoch {}; the next poll takes it as planned", stranded );
        } else {
            LOG.warn( "The stranded lease at epoch {} was not released: the row no longer names {} at that epoch; the"
                    + " next poll reads it again", stranded, holder );
        }
    }

    private void loseLease( final long held ) {
        synchronized ( this ) {
            if ( role == HaRole.EXITING ) {
                LOG.info( "Renew found the lease released by this container (epoch {}); not a lost lease", held );
                return;
            }
            writable = false;
            role = HaRole.EXITING;
        }
        HaEvents.leaseLost( holder, held );
        listener.leaseLost();
    }

    private void checkDeadline() {
        if ( clock.nanoTime() - deadlineNanos >= 0 && !deadlineLogged ) {
            HaEvents.deadlinePassed( holder, epoch );
            deadlineLogged = true;
        }
    }

    private boolean probeOk() {
        try {
            return probe.ok();
        } catch ( final RuntimeException e ) {
            LOG.warn( "Self-probe threw; counting it as failed: {}", e.getMessage(), e );
            return false;
        }
    }

    private void noteSuppressLog( final long now ) {
        suppressLogged = true;
        lastSuppressLog = now;
    }
}
