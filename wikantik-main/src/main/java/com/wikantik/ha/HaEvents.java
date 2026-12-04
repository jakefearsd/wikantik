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

import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * The lease-mode events for the observability plane, as ECS log events on {@value #LOGGER_NAME}. Fields ride the
 * thread context (as {@code McpCallEvent} does) so the production JSON layout writes them as top-level keys. The
 * names and fields bind jakemon.
 */
public final class HaEvents {

    /** Logger name the plane filters on. */
    public static final String LOGGER_NAME = "com.wikantik.ha.events";

    private static final Logger EVENTS = LogManager.getLogger( LOGGER_NAME );
    private static final Logger LOG = LogManager.getLogger( HaEvents.class );

    private HaEvents() {
    }

    /** Promotion finished: this container is active at {@code epoch}. */
    public static void promoted( final String holder, final long epoch, final TakeoverKind kind,
                                 final long durationNanos ) {
        final Map< String, String > f = base( "ha.promoted", holder, epoch );
        f.put( "ha.takeover_kind", kind.column() );
        f.put( "event.duration", Long.toString( durationNanos ) );
        emit( Level.INFO, f, "ha promoted" );
    }

    /** The write guard closed: no renew succeeded within the deadline. */
    public static void deadlinePassed( final String holder, final long epoch ) {
        emit( Level.WARN, base( "ha.deadline_passed", holder, epoch ), "ha deadline passed" );
    }

    /** Another container took the lease; this one exits. */
    public static void leaseLost( final String holder, final long epoch ) {
        emit( Level.WARN, base( "ha.lease_lost", holder, epoch ), "ha lease lost" );
    }

    /** A planned handover finished; {@code reason} is {@code step_down} or {@code sigterm}. */
    public static void steppedDown( final String holder, final long epoch, final String reason ) {
        final Map< String, String > f = base( "ha.stepped_down", holder, epoch );
        f.put( "ha.reason", reason );
        emit( Level.INFO, f, "ha stepped down" );
    }

    /** A takeover did not happen; {@code reason} is {@code hold_window} or {@code hold_set}. */
    public static void failoverSuppressed( final String holder, final long epoch, final String reason ) {
        final Map< String, String > f = base( "ha.failover_suppressed", holder, epoch );
        f.put( "ha.reason", reason );
        emit( Level.WARN, f, "ha failover suppressed" );
    }

    /** A save was refused because the page's latest version was written under a newer epoch than ours. */
    public static void staleWrite( final String holder, final long epoch, final String page, final int version,
                                   final long versionEpoch ) {
        final Map< String, String > f = base( "ha.stale_write", holder, epoch );
        f.put( "ha.page", page );
        f.put( "ha.version", Integer.toString( version ) );
        f.put( "ha.version_epoch", Long.toString( versionEpoch ) );
        emit( Level.WARN, f, "ha stale write" );
    }

    private static Map< String, String > base( final String action, final String holder, final long epoch ) {
        final Map< String, String > f = new HashMap<>();
        f.put( "event.action", action );
        f.put( "ha.holder", holder );
        f.put( "ha.epoch", Long.toString( epoch ) );
        return f;
    }

    private static void emit( final Level level, final Map< String, String > fields, final String message ) {
        try ( CloseableThreadContext.Instance ignored = CloseableThreadContext.putAll( fields ) ) {
            EVENTS.log( level, message );
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not emit {}: {}", fields.get( "event.action" ), e.getClass().getSimpleName(), e );
        }
    }
}
