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

import java.util.function.IntConsumer;

/** Leaves the JVM on a lease loss or step-down, from a thread that holds no pool resources. */
public final class HaExit {

    /** Another container took the lease: exit non-zero so the supervisor restarts this one as standby. */
    public static final int LEASE_LOST = 3;
    /** A planned step-down. */
    public static final int STEPPED_DOWN = 0;

    private static final IntConsumer DEFAULT = code -> {
        final Thread t = new Thread( () -> System.exit( code ), "wikantik-ha-exit" );
        t.setDaemon( false );
        t.start();
    };
    private static volatile IntConsumer exiter = DEFAULT;

    private HaExit() {
    }

    /** Starts a non-daemon {@code wikantik-ha-exit} thread that calls {@code System.exit(code)}. */
    public static void exit( final int code ) {
        exiter.accept( code );
    }

    /** Replaces the exit action; {@code null} restores the real one. */
    public static void setForTests( final IntConsumer replacement ) {
        exiter = replacement == null ? DEFAULT : replacement;
    }
}
