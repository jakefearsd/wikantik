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
package com.wikantik.core.registry;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Generic, map-backed store for WikiEngine's late-bound services.
 *
 * <p>Holds {@code Object} keyed by exact {@code Class<?>} (identity semantics: a subtype
 * or supertype key does not match). Deliberately references no
 * concrete service type. Snapshot-rebuild policy stays with the engine
 * ({@code EngineSubsystems.SNAPSHOT_REBUILDERS}).</p>
 *
 * <p>Not thread-safe: the backing map is a plain {@link IdentityHashMap}. Services are put on the
 * boot thread (and by {@code setManager} in tests); other threads may only read, after boot has
 * published the engine.</p>
 */
public final class EngineServiceRegistry {

    private final Map<Class<?>, Object> services = new IdentityHashMap<>( 128 );

    /** Stores {@code impl} under {@code type}, overwriting any prior value. */
    public <T> void put( final Class<T> type, final T impl ) {
        services.put( type, impl );
    }

    /** Returns the instance registered under {@code type}, or {@code null} if none. */
    @SuppressWarnings( "unchecked" )
    public <T> T get( final Class<T> type ) {
        return ( T ) services.get( type );
    }
}
