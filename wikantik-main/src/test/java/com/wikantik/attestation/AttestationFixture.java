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
package com.wikantik.attestation;

import com.github.f4b6a3.ulid.UlidCreator;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.cache.CachingManager;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.filters.FilterManager;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.pagegraph.subsystem.PageGraphWiringHelper;
import com.wikantik.persistence.subsystem.PersistenceSubsystem;
import com.wikantik.persistence.subsystem.PersistenceSubsystemFactory;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * An engine with a real page store and the attestation feature wired as at boot, and the records a test needs.
 * Shared with the modules that test the delete paths they own.
 */
public final class AttestationFixture {

    /** The person every recorded approval is by. */
    public static final String APPROVER = "Jane Doe";
    /** The work item every recorded approval comes from. */
    public static final String SOURCE_ITEM = "WIKIENG-99";
    /** When every recorded approval was given. */
    public static final Instant ACTED_AT = Instant.parse( "2026-12-30T10:00:00Z" );

    private AttestationFixture() {
    }

    /** Empties the attestation tables. */
    public static void truncate() {
        PostgresTestDb.truncate( "page_attestations", "page_body_state" );
    }

    public static TestEngine start( final boolean enabled ) {
        return start( enabled, "VersioningFileProvider", PostgresTestDb.createDataSource() );
    }

    public static TestEngine start( final boolean enabled, final String provider, final DataSource attestationDs ) {
        return start( enabled, provider, attestationDs, new Properties() );
    }

    /** As {@link #start(boolean)}, with more engine properties. */
    public static TestEngine start( final boolean enabled, final Properties extra ) {
        return start( enabled, "VersioningFileProvider", PostgresTestDb.createDataSource(), extra );
    }

    private static TestEngine start( final boolean enabled, final String provider, final DataSource attestationDs,
                                     final Properties extra ) {
        final Properties props = TestEngine.getTestProperties();
        props.putAll( extra );
        props.setProperty( "wikantik.pageProvider", provider );
        props.setProperty( CachingManager.PROP_CACHE_ENABLE, "true" );
        if ( enabled ) {
            props.setProperty( AttestationWiring.PROP_ENABLED, "true" );
        }
        final TestEngine engine = TestEngine.build( props );
        final CoreSubsystem.Services core = CoreSubsystemBridge.fromLegacyEngine( engine );
        final PersistenceSubsystem.Services persistence = PersistenceSubsystemFactory.create(
                new PersistenceSubsystem.Deps( PostgresTestDb.createDataSource(), core.properties() ) );
        final PageManager pages = engine.getManager( PageManager.class );
        PageGraphWiringHelper.wireStructuralSpine( engine.getWikiProperties(), persistence, core, pages,
                engine.getManager( FilterManager.class ), engine.getManager( ReferenceManager.class ), engine,
                AttestationWiring.bodyTracker( engine, engine.getWikiProperties(), attestationDs, pages ) );
        // The wiring rebuilds the index on its own thread; a test must not overlap it.
        for ( final Thread t : Thread.getAllStackTraces().keySet() ) {
            if ( "structural-index-bootstrap".equals( t.getName() ) ) {
                assertDoesNotThrow( () -> t.join( 20_000 ) );
            }
        }
        return engine;
    }

    public static String newCanonicalId() {
        return UlidCreator.getUlid().toString();
    }

    /** A page text carrying {@code canonicalId}. */
    public static String page( final String canonicalId, final String body ) {
        return "---\ncanonical_id: " + canonicalId + "\n---\n\n" + body + "\n";
    }

    /** Records that {@link #APPROVER} approved this version of the page; returns the record's id. */
    public static long approve( final String canonicalId, final String slug, final int version ) {
        return record( AttestationKind.APPROVED, canonicalId, slug, version, null );
    }

    /** As {@link #approve}, recording the hash of the text the page had at that version, as a real approval does. */
    public static long approveText( final TestEngine engine, final String canonicalId, final String slug,
                                    final int version ) {
        final String text = assertDoesNotThrow(
                () -> engine.getManager( PageManager.class ).getPageText( slug, version ) );
        return record( AttestationKind.APPROVED, canonicalId, slug, version, BodyHashes.bodyHash( text ), null );
    }

    /** Records an approval of exactly the text with {@code bodyHash}. */
    public static long approve( final String canonicalId, final String slug, final int version, final String bodyHash ) {
        return record( AttestationKind.APPROVED, canonicalId, slug, version, bodyHash, null );
    }

    /** Records that {@link #APPROVER} confirmed this version of the page as built; returns the record's id. */
    public static long confirmBuilt( final String canonicalId, final String slug, final int version ) {
        return record( AttestationKind.BUILT, canonicalId, slug, version, null );
    }

    /** Takes the record {@code id} back. */
    public static void withdraw( final long id, final String canonicalId, final String slug ) {
        record( AttestationKind.WITHDRAWN, canonicalId, slug, null, id );
    }

    private static long record( final AttestationKind kind, final String canonicalId, final String slug,
                                final Integer version, final Long withdraws ) {
        return record( kind, canonicalId, slug, version, version == null ? null : "v1:test", withdraws );
    }

    private static long record( final AttestationKind kind, final String canonicalId, final String slug,
                                final Integer version, final String bodyHash, final Long withdraws ) {
        final String key = UlidCreator.getUlid().toString();
        final RecordOutcome outcome = new PageAttestationRepository( PostgresTestDb.createDataSource() ).record(
                new NewAttestation( kind, canonicalId, slug, version, bodyHash, withdraws,
                        APPROVER, null, null, ACTED_AT, "wikantikwork", SOURCE_ITEM, null, "tester", key,
                        "0".repeat( 64 ) ) );
        return ( ( RecordOutcome.Recorded ) outcome ).attestation().id();
    }
}
