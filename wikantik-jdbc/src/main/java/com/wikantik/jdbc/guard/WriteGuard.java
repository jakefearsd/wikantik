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
package com.wikantik.jdbc.guard;

/**
 * Decides whether this container may write to the shared database. The single-mode guard,
 * {@link #OPEN}, is always open; lease mode installs one that closes when the lease is not held.
 */
public interface WriteGuard {

    /** The single-mode guard: always open. */
    WriteGuard OPEN = new WriteGuard() {
        @Override public boolean isOpen() { return true; }
        @Override public String describe() { return "open"; }
        @Override public String toString() { return "WriteGuard.OPEN"; }
    };

    /** True while this container may write. */
    boolean isOpen();

    /** A short state description for the refusal message and logs. */
    String describe();

    /** Throws (and counts a refusal) when the guard is closed; {@code what} names the refused statement. */
    default void check( final String what ) throws WriteRefusedException {
        if ( !isOpen() ) {
            WriteGuards.countRefusal();
            throw new WriteRefusedException( what, describe() );
        }
    }
}
