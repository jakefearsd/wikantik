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
package com.wikantik.auth.sso;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * The ids of messages that were used and may not be used again. An id is kept for a fixed time, which must be at least as
 * long as its message can be accepted. A full memory refuses new messages rather than forget an old one, since a
 * forgotten one could be used twice.
 */
final class UsedIds {

    private final Clock clock;
    private final Duration kept;
    private final int most;
    /** By digest, so that an id takes the same room however long it is. */
    private final Map< String, Instant > until = new HashMap<>();

    UsedIds( final Clock clock, final Duration kept, final int most ) {
        this.clock = clock;
        this.kept = kept;
        this.most = most;
    }

    /**
     * Marks the id as used.
     *
     * @throws IllegalArgumentException when it is used already, or when there is no id
     * @throws IllegalStateException    when no more ids can be remembered now
     */
    synchronized void use( final String id ) {
        if( id == null ) {
            throw new IllegalArgumentException( "The message has no id" );
        }
        final Instant now = clock.instant();
        until.values().removeIf( now::isAfter );
        final String digest = digest( id );
        if( until.containsKey( digest ) ) {
            throw new IllegalArgumentException( "The message was used before" );
        }
        if( until.size() >= most ) {
            throw new IllegalStateException( "Too many sign-ins at once: the ids of more than " + most + " messages cannot be remembered" );
        }
        until.put( digest, now.plus( kept ) );
    }

    private static String digest( final String id ) {
        try {
            return HexFormat.of().formatHex( MessageDigest.getInstance( "SHA-256" ).digest( id.getBytes( StandardCharsets.UTF_8 ) ) );
        } catch( final NoSuchAlgorithmException e ) {
            throw new IllegalStateException( "Every Java has SHA-256", e );
        }
    }
}
