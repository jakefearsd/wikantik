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

package com.wikantik.cache;

import java.util.concurrent.atomic.LongAdder;

/**
 * Usage counters of one cache, as reported by {@link CachingManager#info}. The counters are updated by the cache
 * manager from any thread (and are safe to read from any thread); they are statistics, so a read of
 * several counters is not one atomic snapshot.
 */
public class CacheInfo {

    private final String name;
    private final long maxElementsAllowed;
    private final LongAdder misses = new LongAdder();
    private final LongAdder hits = new LongAdder();

    public CacheInfo( final String name, final long maxElementsAllowed ) {
        this.name = name;
        this.maxElementsAllowed = maxElementsAllowed;
    }

    /** Counts a lookup answered from the cache. */
    public void hit() {
        hits.increment();
    }

    /** Counts a lookup the cache could not answer and that was then loaded from the supplier (a load that found nothing is not counted). */
    public void miss() {
        misses.increment();
    }

    public String getName() {
        return name;
    }

    public long getMisses() {
        return misses.sum();
    }

    public long getHits() {
        return hits.sum();
    }

    /** The configured heap-entry limit of the cache; for a cache manager that does not enforce one, only the figure it reports. */
    public long getMaxElementsAllowed() {
        return maxElementsAllowed;
    }
}
