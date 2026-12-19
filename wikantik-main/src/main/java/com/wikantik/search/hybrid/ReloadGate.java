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
package com.wikantik.search.hybrid;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Keeps a reload of {@link LuceneHnswChunkVectorIndex} from being published half-built. The reload holds the
 * exclusive side; a save's commit and the background merge hold the shared side with {@code tryLock}, so while a
 * reload runs they back off instead of committing its wiped or partly loaded state. Saves that arrive meanwhile are
 * parked here and replayed from the database when the reload ends.
 */
final class ReloadGate {

    private static final org.apache.logging.log4j.Logger LOG =
        org.apache.logging.log4j.LogManager.getLogger( LuceneHnswChunkVectorIndex.class );

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Set< UUID > deferred = ConcurrentHashMap.newKeySet();

    /** @return true if the shared side was taken (no reload running); the caller must {@link #exitShared()} */
    boolean tryEnterShared() {
        return lock.readLock().tryLock();
    }

    void exitShared() {
        lock.readLock().unlock();
    }

    void enterExclusive() {
        lock.writeLock().lock();
    }

    /**
     * Runs {@code action} holding the exclusive side, waiting at most {@code seconds} for a reload, delta or merge to
     * let go. Past that (or on an interrupt, whose flag is kept) it logs a WARN naming {@code what} and runs
     * {@code action} anyway: it is the index's teardown, and shutdown must finish.
     */
    void runExclusiveWithin( final long seconds, final String what, final Runnable action ) {
        boolean held;
        try {
            held = lock.writeLock().tryLock( seconds, TimeUnit.SECONDS );
        } catch ( final InterruptedException e ) {
            Thread.currentThread().interrupt();
            held = false;
        }
        if ( !held ) {
            LOG.warn( "{}: a reload or merge still held the index after {} s; going ahead anyway", what, seconds );
        }
        try {
            action.run();
        } finally {
            if ( held ) lock.writeLock().unlock();
        }
    }

    void exitExclusive() {
        lock.writeLock().unlock();
    }

    /** Parks chunk ids saved during a reload. */
    void defer( final Collection< UUID > ids ) {
        deferred.addAll( ids );
    }

    /** True when ids are parked and no reload is running any more, so nobody else will replay them. */
    boolean hasOrphans() {
        return !deferred.isEmpty() && !lock.isWriteLocked();
    }

    /** Removes and returns the parked ids. */
    Set< UUID > drain() {
        final Set< UUID > ids = new HashSet<>( deferred );
        deferred.removeAll( ids );
        return ids;
    }

    boolean hasDeferred() {
        return !deferred.isEmpty();
    }
}
