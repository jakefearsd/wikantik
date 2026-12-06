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
package com.wikantik.search;

import java.util.function.Supplier;

/**
 * A value built on first use, once, under a caller-supplied lock (double-checked).
 *
 * <p>{@link LuceneSearchProvider} builds its helpers lazily so that test fixtures can inject its fields before
 * the first call; the lock is the provider's own monitor, as it was when each helper had its own copy of this
 * pattern. The supplier may itself read other lazy values (the same monitor is re-entered).</p>
 *
 * @param <T> the value type
 */
final class LazyValue<T> {

    private volatile T value;

    /**
     * @param lock    the monitor guarding construction
     * @param factory builds the value; called at most once
     * @return the value, building it on the first call
     */
    T get( final Object lock, final Supplier<T> factory ) {
        T current = value;
        if ( current == null ) {
            synchronized ( lock ) {
                current = value;
                if ( current == null ) {
                    current = factory.get();
                    value = current;
                }
            }
        }
        return current;
    }

    /** @return the value if it has been built, else {@code null}; never builds it */
    T peek() {
        return value;
    }
}
