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
 *   try row = store.read()  catch SQLException: windowStart = null (WARN; stack at most once a minute); return
 *   if firstReadAt == null: firstReadAt = row.now      (the database's now() at this machine's first read)
 *   if row.holder == me and !row.released:       (an acquire committed, its answer was lost)
 *                store.release(me, row.epoch) (WARN once per epoch; INFO only if it committed, else WARN); return
 *                                                → next poll takes it as PLANNED
 *   lastSeenHold = row.hold
 *   if row.hold: if row.expired and (lastSuppressLog == null or now - lastSuppressLog &gt;= 60 s):
 *                    HaEvents.failoverSuppressed(…, "hold_set"); lastSuppressLog = now
 *                if boot.defers(row): windowStart = null    (D3.2: a deferring slot's wait starts at the clear)
 *                else track the window as below (key changed or no window: windowStart = now); never acquire;
 *                return          (stillness seen under the hold counts once it clears: stage E)
 *   freeEarly = row.stackRestarted (renewed &lt; pg_postmaster_start_time()) or row.expires &lt; firstReadAt
 *                 (a release sets expires = now(): a planned handover releases after the new slot's first read)
 *   if row.epoch == 0, or row.released and not freeEarly: tryAcquire(row.epoch); return
 *   key = (row.epoch, row.renewed)
 *   if windowStart == null or key != lastKey: windowStart = now; lastKey = key
 *   defer = now - startedNanos &lt; YOUNG (5 min) and row.holderVersion != null and != my version and freeEarly
 *   need = row.released ? (defer ? lease : 0) : (defer ? 2 * lease : lease)
 *                 (after a host restart the version that was last active wins; a spare that saw the holder die
 *                  does not defer)
 *   if (row.released or row.expired) and now - windowStart &gt;= need: tryAcquire(row.epoch)
 * tryAcquire(seen), under the acquire gate, and only if still not stopping:
 *   t0 = clock.nanoTime(); r = store.acquire(holder, seen, version, lease, holdWindow)
 *                 (the store never suppresses, nor stamps the window for, a takeover of a stack-restarted row)
 *   Acquired, stopping meanwhile → store.handBack(holder, r.epoch, row.holderVersion) (released, previous version
 *                 restored; no promotion)
 *   Acquired → epoch = r.epoch; deadlineNanos = t0 + deadline; role = PROMOTING; listener.acquired(epoch, kind)
 *                 (promotions[kind]++ when markActive turns the role ACTIVE)
 *   Suppressed → HaEvents.failoverSuppressed(…, "hold_window"); lastSuppressLog = now   Lost → windowStart = null
 *   SQLException → windowStart = null (WARN)
 * </pre>
 *
 * A container that is stopping ({@link #stopAcquiring()}: the SIGTERM drain request, or the engine's shutdown) never
 * takes the lease, so a standby dying beside a releasing active on a host reboot cannot grab the released row. One
 * that was PROMOTING when the stop began abandons the promotion (role EXITING, never ACTIVE) and hands the lease back
 * with the row's previous {@code holder_version}, as an acquire that commits after the stop does, but only once no
 * promotion step runs ({@link #runPromotionStep}); {@link #awaitAcquireSettled} lets the drain request wait for both,
 * bounded, and leaves the lease to expire when a step outlasts the bound.
 *
 * <p>A failed probe or an unreachable database never makes the active container exit: the guard closes at the
 * deadline and reopens at the next successful renew. Only a renew that finds the lease taken does.
 */
public final class RoleMachine implements WriteGuard {

    private static final Logger LOG = LogManager.getLogger( RoleMachine.class );
    /** A machine younger than this prefers the version that was last active (rule D3.2). */
    static final Duration YOUNG = BootPreference.YOUNG;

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
    /** Held by the tick thread for a whole acquire: the call, then the promotion or the hand-back. */
    private final RunGate acquiring = new RunGate();
    /** Promotion steps: the lease is never handed back under one (it may hold a writable connection). */
    private final PromotionStepGate steps;
    private final LeaseGiveBack giveBack;

    private volatile HaRole role = HaRole.STANDBY;
    private volatile long epoch;
    private volatile boolean writable;
    private volatile long deadlineNanos;
    /** Set by {@link #withdrawReadiness()}: readiness answers 503 for the rest of this container's life. */
    private volatile boolean leaving;
    private volatile long lastRenewNanos;
    private volatile boolean everHeld;
    private volatile boolean lastSeenHold;
    private volatile boolean stopping;
    /** The row's {@code holder_version} before the acquire that made this machine PROMOTING; guarded by the monitor. */
    private String previousVersion;
    /** The kind of the acquire that made this machine PROMOTING; counted when it turns ACTIVE. Guarded by the monitor. */
    private TakeoverKind promotingKind = TakeoverKind.PLANNED;

    // Tick-thread only.
    private boolean deadlineLogged;
    private final TakeoverWindow window = new TakeoverWindow();
    /** {@code ha.failover_suppressed} at most once a minute. */
    private final OncePerMinute suppressLog = new OncePerMinute();


    public RoleMachine( final HaConfig cfg, final LeaseStore store, final SelfProbe probe,
                        final MonotonicClock clock, final RoleListener listener, final String version ) {
        this.cfg = cfg;
        this.store = store;
        this.probe = probe;
        this.clock = clock;
        this.listener = listener;
        this.version = version;
        this.holder = cfg.holderId();
        this.giveBack = new LeaseGiveBack( store, holder );
        this.steps = new PromotionStepGate( giveBack, () -> role == HaRole.PROMOTING );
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

    /** The version this machine writes to {@code holder_version} and compares in the boot preference. */
    public String version() {
        return version;
    }

    /** Whether the last successful standby read of the lease row had the hold flag set. */
    public boolean lastSeenHold() {
        return lastSeenHold;
    }

    /** Promotions this container completed (the role turned ACTIVE), by takeover kind. */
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

    /** Promotion finished: readiness turns 200, and the promotion counts (by kind). Ignored unless promoting. */
    public synchronized void markActive() {
        if ( role == HaRole.PROMOTING ) {
            role = HaRole.ACTIVE;
            ( promotingKind == TakeoverKind.PLANNED ? plannedPromotions : unplannedPromotions ).incrementAndGet();
        } else {
            LOG.warn( "Not marking active: role is {} (epoch {})", role, epoch );
        }
    }

    /**
     * A planned handover is about to begin: readiness answers 503 from now on, so the proxy stops routing here, while
     * the role stays ACTIVE and the guard open, so writes already routed here are still served until
     * {@link #beginDrain()} (stage E, item 7). Irreversible: the container is leaving.
     */
    public void withdrawReadiness() {
        leaving = true;
        LOG.info( "Readiness withdrawn for a planned handover (epoch {}); writes are served until the drain begins",
                epoch );
    }

    /** Whether a planned handover withdrew readiness ({@link #withdrawReadiness()}). */
    public boolean leaving() {
        return leaving;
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

    /**
     * The container is stopping (SIGTERM, or the engine shutting down): from here on it never acquires. A promotion in
     * progress is abandoned: the role turns EXITING (so it never becomes ACTIVE; the promotion's remaining steps see
     * it and stop), the guard closes, and the lease is handed back with the row's previous {@code holder_version}, so
     * the next boot still prefers the version that was last active. An ACTIVE or DRAINING container is left to its
     * drain. Never throws.
     */
    public void stopAcquiring() {
        final long abandoned;
        final String restore;
        synchronized ( this ) {
            if ( !stopping ) {
                LOG.info( "The container is stopping: it no longer takes the lease (role {})", role );
            }
            stopping = true;
            if ( role != HaRole.PROMOTING ) {
                return;
            }
            writable = false;
            role = HaRole.EXITING;
            abandoned = epoch;
            restore = previousVersion;
        }
        LOG.info( "The container began stopping while promoting at epoch {}; the promotion is abandoned and the lease"
                + " handed back once no promotion step runs", abandoned );
        giveBack.owe( abandoned, restore );
        steps.handBackWhenIdle();
    }

    /**
     * Runs one promotion step, unless the promotion was abandoned (the role is no longer PROMOTING): then nothing runs
     * and the answer is false. A hand-back owed by a stop that began during the step is made as soon as the step ends.
     */
    public boolean runPromotionStep( final Runnable step ) {
        return steps.run( step );
    }

    /** Whether this container handed back a lease it took, or was promoting with, after it began stopping. */
    public boolean handedBack() {
        return giveBack.handedBack();
    }

    /**
     * Waits until no acquire is in flight on the tick thread (one that commits after {@link #stopAcquiring()} has been
     * handed back by then) and no promotion step runs (the hand-back an abandoned promotion owes is made then). Call it
     * after {@code stopAcquiring}: no acquire or step starts once stopping. When a step still runs at the bound, the
     * owed hand-back is dropped with a WARN and the lease is left to expire: never released under an open step. Never
     * throws.
     *
     * @return true when settled; false when an acquire or a step still ran after {@code max}, or on an interrupt (the
     *         flag is kept)
     */
    public boolean awaitAcquireSettled( final Duration max ) {
        final long end = System.nanoTime() + max.toNanos();
        return acquiring.awaitIdle( max ) && steps.settle( Duration.ofNanos( Math.max( 0L, end - System.nanoTime() ) ) );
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
            window.readFailed( e, clock.nanoTime() );
            return;
        }
        boot.noteRead( row );
        if ( holder.equals( row.holder() ) && !row.released() ) {
            giveBack.stranded( row.epoch() );
            return;
        }
        lastSeenHold = row.hold();
        final long now = clock.nanoTime();
        if ( row.hold() ) {
            logHoldOncePerMinute( row, now );
            trackHeldWindow( row, now );
            return;
        }
        if ( boot.takeAtOnce( row ) || windowFull( row, now ) ) {
            tryAcquire( row );
        }
    }

    /**
     * Window bookkeeping while a hold is set (never an acquire): stillness seen under the hold is real and counts once
     * it clears, except for a machine that rule D3.2 says defers. Its window stays closed, so its longer wait starts at
     * the clear and the version that was last active, whose window is already full, wins the reboot race.
     */
    private void trackHeldWindow( final LeaseRow row, final long now ) {
        if ( boot.defers( row, now ) ) {
            window.close();
        } else {
            window.track( row, now );
        }
    }

    private void logHoldOncePerMinute( final LeaseRow row, final long now ) {
        if ( row.expired() && suppressLog.due( now ) ) {
            HaEvents.failoverSuppressed( holder, row.epoch(), "hold_set" );
            suppressLog.mark( now );
        }
    }

    /**
     * Restarts the window when {@code (epoch, renewed)} changed; true once a free row (expired, or released before this
     * machine's first read) has held still as long as {@link BootPreference#need} says.
     */
    private boolean windowFull( final LeaseRow row, final long now ) {
        window.track( row, now );
        return ( row.released() || row.expired() ) && window.lasted( now, boot.need( row, now ) );
    }

    /**
     * Only from {@link #standbyTick}, which never runs once stopping; checked again under {@link #acquiring} (a stop
     * that landed after the tick's entry check) and by {@link #promote} after the acquire.
     */
    private void tryAcquire( final LeaseRow row ) {
        acquiring.run( () -> {
            if ( !stopping ) {
                acquire( row );
            }
        } );
    }

    private void acquire( final LeaseRow row ) {
        final long seen = row.epoch();
        final long t0 = clock.nanoTime();
        final AcquireResult r;
        try {
            r = store.acquire( holder, seen, version, cfg.lease(), cfg.holdWindow() );
        } catch ( final SQLException e ) {
            LOG.warn( "Lease acquire failed (seen epoch {}); the takeover window starts again: {}",
                    seen, e.getMessage(), e );
            window.close();
            return;
        }
        switch ( r ) {
            case AcquireResult.Acquired a -> {
                window.close();
                if ( !promote( a, t0, row.holderVersion() ) ) {
                    LOG.info( "Acquired the lease at epoch {} after the container began stopping; handing it back",
                            a.epoch() );
                    giveBack.whileStopping( a.epoch(), row.holderVersion() );
                }
            }
            case AcquireResult.Suppressed s -> {
                HaEvents.failoverSuppressed( holder, s.epoch(), "hold_window" );
                suppressLog.mark( clock.nanoTime() );
            }
            case AcquireResult.Lost _ -> window.close();
        }
    }

    /** Takes the role an acquire won, unless the container began stopping meanwhile (then false: nothing changed). */
    private boolean promote( final AcquireResult.Acquired a, final long t0, final String before ) {
        synchronized ( this ) {
            if ( stopping ) {
                return false;
            }
            previousVersion = before;
            promotingKind = a.kind();
            epoch = a.epoch();
            deadlineNanos = t0 + deadline;
            lastRenewNanos = t0;
            everHeld = true;
            deadlineLogged = false;
            writable = false;
            role = HaRole.PROMOTING;
        }
        LOG.info( "Acquired the lease at epoch {} ({}); promoting", a.epoch(), a.kind().column() );
        listener.acquired( a.epoch(), a.kind() );
        return true;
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

}
