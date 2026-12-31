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
package com.wikantik.rest;

import com.wikantik.api.observability.MeterRegistryHolder;
import com.wikantik.attestation.PageAttestation;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.Map;

/**
 * The event {@code attestation_recorded} for the observability plane, and its counter, which carries no page label.
 * Fields ride the thread context so the production JSON layout writes them as top-level keys. Never throws.
 */
final class AttestationEvents {

    /** Logger name the plane filters on. */
    static final String LOGGER_NAME = "com.wikantik.events.attestation";

    private static final Logger EVENTS = LogManager.getLogger( LOGGER_NAME );
    private static final Logger LOG = LogManager.getLogger( AttestationEvents.class );

    private AttestationEvents() {
    }

    static void recorded( final PageAttestation record ) {
        final Map< String, String > fields = new HashMap<>();
        fields.put( "event.action", "attestation_recorded" );
        fields.put( "attestation.id", Long.toString( record.id() ) );
        fields.put( "attestation.kind", record.content().kind().wire() );
        fields.put( "attestation.source", record.content().sourceProduct() );
        fields.put( "wiki.page", record.content().slug() );
        try ( CloseableThreadContext.Instance ignored = CloseableThreadContext.putAll( fields ) ) {
            EVENTS.info( "attestation recorded" );
            final MeterRegistry registry = MeterRegistryHolder.get();
            if ( registry != null ) {
                registry.counter( "wikantik_attestations_recorded_total", "kind", record.content().kind().wire() )
                        .increment();
            }
        } catch ( final RuntimeException e ) {
            LOG.warn( "Could not emit attestation_recorded for {}: {}", record.id(), e.getClass().getSimpleName(), e );
        }
    }
}
