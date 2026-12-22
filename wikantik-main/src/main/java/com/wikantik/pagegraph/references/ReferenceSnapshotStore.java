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
package com.wikantik.pagegraph.references;

import com.wikantik.util.AtomicFileWriter;
import org.apache.commons.lang3.time.StopWatch;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * The debounced on-disk snapshot of the reference index ({@code refmgr.ser} in the work directory).
 *
 * <p>Contract: {@link #requestSave()} marks the snapshot dirty and writes it at once unless the previous write is
 * younger than the interval, in which case one deferred write is scheduled for when the interval has elapsed, so a
 * burst of updates costs a handful of writes. {@link #flush()} writes a pending save now and {@link #close()}
 * writes every save requested before it began, then refuses all writes: a request after close is a no-op. A write that fails is logged, never thrown into the caller, and the
 * next update writes again; the previous file is never truncated ({@link AtomicFileWriter}). {@link #load()} never
 * throws: a missing, stale-format, corrupt or disallowed file is an empty result and the caller rebuilds the index.
 *
 * <p>Thread safety: any thread may request a save, including one holding the index's lock; see {@link #saveNow()}.
 *
 * <p>The file format is private and its layout is unchanged since 2.7.3: a {@code long} format version, a {@code long}
 * timestamp, then the {@code refersTo} and {@code referredBy} maps as plain {@link HashMap}s. Reading goes through
 * {@link #SAFE_DESERIALIZE_FILTER}, an allow-list of JDK collection and value types.
 */
final class ReferenceSnapshotStore implements AutoCloseable {

    /**
     * Version stamp at the head of the file. Bumped 4 to 5 when Mermaid diagram {@code click} targets began feeding
     * the Page Graph's references, and 5 to 6 when {@code ![alt](file)} began resolving to the page's own attachment. A
     * mismatch makes {@link #load()} return empty, so the manager rescans every page once at the first startup after
     * deploy and existing pages pick up the new references.
     */
    static final long FORMAT_VERSION = 6L;

    private static final Logger LOG = LogManager.getLogger( ReferenceSnapshotStore.class );
    private static final String FILE_NAME = "refmgr.ser";
    /** Default for how long {@link #close()} waits for a write in progress. */
    private static final long DEFAULT_CLOSE_WAIT_NANOS = TimeUnit.SECONDS.toNanos( 30 );

    /** One daemon thread for every store's deferred write (a write is at most one interval late). */
    private static final ScheduledExecutorService FLUSHER = Executors.newSingleThreadScheduledExecutor( r -> {
        final Thread t = new Thread( r, "refmgr-deferred-serialization" );
        t.setDaemon( true );
        return t;
    } );

    /**
     * Set of classes that are safe to deserialize from the reference manager cache.
     * Only standard JDK collection and value types used by the reference data structures are allowed.
     */
    private static final Set< String > SAFE_DESERIALIZE_CLASSES = Set.of(
        "java.util.HashMap", "java.util.LinkedHashMap", "java.util.TreeMap",
        "java.util.ArrayList", "java.util.HashSet", "java.util.LinkedHashSet", "java.util.TreeSet",
        "java.lang.String", "java.lang.Integer", "java.lang.Long",
        "java.lang.Boolean", "java.lang.Float", "java.lang.Double",
        "java.lang.Number", "java.lang.Enum", "java.util.Date"
    );

    /**
     * ObjectInputFilter whitelist for reference manager deserialization. Rejects
     * any class not in the safe set, blocking arbitrary class instantiation attacks.
     */
    static final ObjectInputFilter SAFE_DESERIALIZE_FILTER = filterInfo -> {
        final Class< ? > clazz = filterInfo.serialClass();
        if ( clazz == null ) {
            return ObjectInputFilter.Status.UNDECIDED;
        }
        if ( clazz.isArray() ) {
            final Class< ? > component = clazz.getComponentType();
            if ( component.isPrimitive() || SAFE_DESERIALIZE_CLASSES.contains( component.getName() ) ) {
                return ObjectInputFilter.Status.ALLOWED;
            }
            if ( component.getName().startsWith( "java.util." ) ) {
                return ObjectInputFilter.Status.ALLOWED;
            }
            return ObjectInputFilter.Status.REJECTED;
        }
        if ( SAFE_DESERIALIZE_CLASSES.contains( clazz.getName() ) ) {
            return ObjectInputFilter.Status.ALLOWED;
        }
        return ObjectInputFilter.Status.REJECTED;
    };

    /**
     * What the file holds.
     *
     * @param refersTo   page name to the names it links to
     * @param referredBy page name to the names linking to it
     * @param savedAt    epoch milliseconds the snapshot was taken; a warm start rescans pages modified after it
     */
    record Snapshot( Map< String, Collection< String > > refersTo, Map< String, Set< String > > referredBy, long savedAt ) {
    }

    private final Path file;
    private final Supplier< Snapshot > state;
    private volatile long intervalNanos;
    private final AtomicBoolean pending = new AtomicBoolean();
    private final AtomicBoolean flushScheduled = new AtomicBoolean();
    private final AtomicInteger writes = new AtomicInteger();
    /** Held by the one thread writing; a save request only ever {@code tryLock}s it, {@link #close()} waits for it. */
    private final ReentrantLock writer = new ReentrantLock();
    /** A save was requested and no write has captured the state since. */
    private final AtomicBoolean rewriteWanted = new AtomicBoolean();
    /** {@link System#nanoTime()} of the last write; meaningless until {@link #writtenOnce}. */
    private volatile long lastWriteNanos;
    private volatile boolean writtenOnce;
    /** Set first thing in {@link #close()}: from then on every save request is a no-op. */
    private volatile boolean closed;
    /** Set by {@link #close()} when its final write is done (or abandoned): no write starts after it. */
    private volatile boolean shut;
    /** Test seam: run at the start of {@link #saveNow()}, after a request registered and before it hands the write over. */
    private volatile Runnable handOffHook;
    /** How long {@link #close()} waits for a write in progress before giving up on it. */
    private volatile long closeWaitNanos = DEFAULT_CLOSE_WAIT_NANOS;

    /**
     * @param workDir       directory holding {@code refmgr.ser}
     * @param intervalNanos minimum spacing between two debounced writes (0 writes on every request)
     * @param state         called at each write, by the one writing thread, for a consistent copy of the index: the
     *                      store serialises it while the index keeps changing, so the supplier must not hand over live
     *                      collections. It may take the index's own lock (see {@link #saveNow()} and {@link #close()})
     */
    ReferenceSnapshotStore( final Path workDir, final long intervalNanos, final Supplier< Snapshot > state ) {
        this.file = workDir.resolve( FILE_NAME );
        this.intervalNanos = intervalNanos;
        this.state = state;
    }

    /** Test seam: the minimum spacing between debounced writes. */
    void setIntervalNanos( final long intervalNanos ) {
        this.intervalNanos = intervalNanos;
    }

    /** Test seam: runs {@code hook} at the start of every {@link #saveNow()} (null for none). */
    void setHandOffHook( final Runnable hook ) {
        this.handOffHook = hook;
    }

    /** Test seam: how long {@link #close()} waits for a write in progress. */
    void setCloseWaitNanos( final long nanos ) {
        this.closeWaitNanos = nanos;
    }

    /** Count of writes so far; lets tests prove a bulk pass writes once. */
    int writeCount() {
        return writes.get();
    }

    /**
     * Reads the snapshot back.
     *
     * <p>Takes no lock: a write replaces the file atomically, so a concurrent load reads the old or the new snapshot.
     *
     * @return the snapshot, or empty when the file is missing, was written in another format version, is corrupt, or
     *         holds a class outside the allow-list (all but the first logged)
     */
    Optional< Snapshot > load() {
        final StopWatch sw = StopWatch.createStarted();
        try ( ObjectInputStream in = new ObjectInputStream( new BufferedInputStream( Files.newInputStream( file ) ) ) ) {
            in.setObjectInputFilter( SAFE_DESERIALIZE_FILTER );
            final long version = in.readLong();
            if ( version != FORMAT_VERSION ) {
                LOG.info( "Reference snapshot {} has format version {}, expected {}; the references will be recalculated",
                          file, version, FORMAT_VERSION );
                return Optional.empty();
            }
            final long savedAt = in.readLong();
            @SuppressWarnings( "unchecked" )
            final Map< String, Collection< String > > refersTo = ( Map< String, Collection< String > > ) in.readObject();
            @SuppressWarnings( "unchecked" )
            final Map< String, Set< String > > referredBy = ( Map< String, Set< String > > ) in.readObject();
            LOG.debug( "Read serialized data successfully in {}", sw );
            return Optional.of( new Snapshot( refersTo, referredBy, savedAt ) );
        } catch ( final NoSuchFileException e ) {
            LOG.debug( "No reference snapshot at {}", file );
            return Optional.empty();
        } catch ( final IOException | ClassNotFoundException | RuntimeException e ) {
            LOG.warn( "Unable to read reference snapshot {}; the references will be recalculated: {}", file, e.getMessage(), e );
            return Optional.empty();
        }
    }

    /** Marks the snapshot dirty and writes it now unless the last write is younger than the interval. */
    void requestSave() {
        pending.set( true ); // before reading closed: close() sets closed, then reads pending, so one sees the other
        if ( closed ) {
            LOG.debug( "Reference snapshot save requested after close; ignored" );
            return;
        }
        final long sinceLast = System.nanoTime() - lastWriteNanos;
        if ( !writtenOnce || sinceLast >= intervalNanos ) {
            flush();
        } else if ( flushScheduled.compareAndSet( false, true ) ) {
            // bound the delay: with no further update and no shutdown the pending write would otherwise wait forever
            FLUSHER.schedule( this::deferredFlush, intervalNanos - sinceLast, TimeUnit.NANOSECONDS );
        }
    }

    private void deferredFlush() {
        flushScheduled.set( false );
        if ( closed ) {
            return; // close() already flushed; the work dir may be gone
        }
        flush();
    }

    /** Writes the snapshot if a save is pending. */
    void flush() {
        if ( pending.get() ) { // saveNow() clears it only once the rewrite is handed over: see close()
            saveNow();
        }
    }

    /**
     * Writes the snapshot unconditionally (a bulk pass that has just rebuilt the index), clearing any pending save.
     * A failure is logged and leaves the previous file intact; nothing is thrown into the caller, which is a page
     * save, rename or deletion.
     *
     * <p>One thread writes at a time. A request arriving while another thread is writing does not wait: it marks a
     * rewrite wanted and returns, and the writing thread captures and writes again before it lets go, so the newest
     * state is always the last one written. That hand-off is also what keeps this deadlock-free: the supplier takes
     * the manager's monitor, a caller may already hold that monitor, and so a caller must never block on the writer.
     *
     * <p>Once {@link #close()} has begun this writes nothing itself: the request is either seen by close()'s final
     * write or, arriving after close() looked, dropped.
     */
    void saveNow() {
        final Runnable hook = handOffHook;
        if ( hook != null ) {
            hook.run();
        }
        // Set rewriteWanted before clearing pending, so a request is always visible to close() through one or the other
        rewriteWanted.set( true );
        pending.set( false );
        if ( closed ) { // close() writes it as its final flush, or it arrived after close() had already looked
            LOG.debug( "Reference snapshot save requested during or after close; close() writes it only if it saw it" );
            return;
        }
        // tryLock, never lock(): the check after unlock() picks up a request that arrived while this thread wrote
        while ( rewriteWanted.get() && writer.tryLock() ) {
            try {
                if ( shut ) {
                    return; // close() has finished: the work directory may be gone
                }
                if ( rewriteWanted.getAndSet( false ) ) {
                    write();
                }
            } finally {
                writer.unlock();
            }
        }
    }

    /**
     * Captures the state and writes it; the caller holds {@link #writer}. The maps are copied into plain
     * {@link HashMap}s: a {@code ConcurrentHashMap}'s serial form carries {@code Segment}/{@code ReentrantLock}
     * internals that {@link #SAFE_DESERIALIZE_FILTER} rejects, which silently turned every warm start into a full
     * rebuild.
     */
    private void write() {
        writes.incrementAndGet();
        lastWriteNanos = System.nanoTime();
        writtenOnce = true;
        try {
            final StopWatch sw = StopWatch.createStarted();
            final Snapshot snapshot = state.get();
            AtomicFileWriter.write( file, raw -> {
                try ( ObjectOutputStream out = new ObjectOutputStream( raw ) ) {
                    out.writeLong( FORMAT_VERSION );
                    out.writeLong( snapshot.savedAt() );
                    out.writeObject( new HashMap<>( snapshot.refersTo() ) );
                    out.writeObject( new HashMap<>( snapshot.referredBy() ) );
                }
            } );
            LOG.debug( "serialization done - took {}", sw );
        } catch ( final IOException ioe ) {
            // LOG.error justified: the reference index is no longer persisted, so the next restart rebuilds it from every page
            LOG.error( "Unable to serialize!", ioe );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Reference snapshot write to {} failed; the previous snapshot stays and the next update retries: {}",
                      file, e.getMessage(), e );
        }
    }

    /**
     * Writes every save requested before this call began, then refuses all further writes; a request arriving later is
     * a no-op. Waits for a write already in progress, so the work directory may be removed once this returns, but
     * only for a bounded time: a write that never finishes is abandoned with a warning (the snapshot may then lag,
     * which a warm start repairs by rescanning pages changed after it). Idempotent. The writer may be waiting for the
     * manager's monitor, so this must not be called while holding that monitor ({@code destroy()} never is).
     */
    @Override
    public void close() {
        closed = true;
        final boolean locked;
        try {
            locked = writer.tryLock( closeWaitNanos, TimeUnit.NANOSECONDS );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            shut = true;
            LOG.warn( "Interrupted while waiting to flush reference snapshot {}; closing without the final write: {}",
                      file, e.getMessage() );
            return;
        }
        if ( !locked ) {
            shut = true;
            LOG.warn( "A write of reference snapshot {} is still running after {} ms; closing without the final write",
                      file, TimeUnit.NANOSECONDS.toMillis( closeWaitNanos ) );
            return;
        }
        try {
            // pending is read first: saveNow() sets rewriteWanted before it clears pending, so a request that set
            // pending before closed was set is seen here through one flag or the other (a writer that already took
            // the rewrite has written it: it held the lock this thread now holds)
            if ( !shut && ( pending.get() || rewriteWanted.get() ) ) {
                pending.set( false );
                rewriteWanted.set( false );
                write();
            }
        } finally {
            shut = true;
            writer.unlock();
        }
    }
}
