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
package com.wikantik.tools;

import com.github.f4b6a3.ulid.UlidCreator;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.knowledge.ContextQuery;
import com.wikantik.api.knowledge.ContextRetrievalService;
import com.wikantik.api.knowledge.RetrievalResult;
import com.wikantik.api.knowledge.RetrievedChunk;
import com.wikantik.api.knowledge.RetrievedPage;
import com.wikantik.api.managers.PageManager;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.attestation.AttestationKind;
import com.wikantik.attestation.AttestationStore;
import com.wikantik.attestation.BodyHashes;
import com.wikantik.attestation.NewAttestation;
import com.wikantik.attestation.PageAttestationRepository;
import com.wikantik.attestation.PageBodyStateRepository;
import com.wikantik.auth.apikeys.AbstractApiAccessFilter;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The approval object of {@code get_page} and {@code search_wiki}, against a real engine with the attestation feature
 * wired as at boot, real view ACLs, and requests passed through the real {@link ToolsAccessFilter}. Only the ranking
 * and the key store are stubbed.
 */
@RequiresPostgres
class ToolApprovalTest {

    private static final String APPROVED = "Intro.\n\n### OLD-01: Cents\n\nOne.";
    private static final String CHANGED = "Intro.\n\n### OLD-01: Cents\n\nTwo.";
    private static final String URL = "https://work.example.test/work/item/WIKIENG-99";

    private static TestEngine engine;
    private static ContextRetrievalService retrieval;

    @BeforeAll
    static void start() throws Exception {
        AttestationFixture.truncate();
        engine = AttestationFixture.start( true );
        retrieval = mock( ContextRetrievalService.class );
        engine.setManager( ContextRetrievalService.class, retrieval );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    private final String changedId = AttestationFixture.newCanonicalId();
    private final String sameId = AttestationFixture.newCanonicalId();
    private final String secretId = AttestationFixture.newCanonicalId();

    @BeforeEach
    void pages() throws Exception {
        // Emptied first: a page with a record is protected against the deletes below.
        AttestationFixture.truncate();
        for ( final String name : List.of( "TaChanged", "TaSame", "TaPlain", "TaCopy", "TaSecret" ) ) {
            if ( engine.getManager( PageManager.class ).pageExists( name ) ) {
                engine.getManager( PageManager.class ).deletePage( name );
            }
        }
        approvedPage( "TaChanged", changedId, APPROVED );
        engine.saveText( "TaChanged", AttestationFixture.page( changedId, CHANGED ) );
        approvedPage( "TaSame", sameId, APPROVED );
        engine.saveText( "TaPlain", "plain text" );
        approvedPage( "TaSecret", secretId, "[{ALLOW view Admin}]\n\nclassified" );
    }

    /** Saves the page and records an approval, with a link to the work item, of the text it then has. */
    private static void approvedPage( final String name, final String id, final String body ) throws Exception {
        engine.saveText( name, AttestationFixture.page( id, body ) );
        final String text = engine.getManager( PageManager.class ).getPageText( name, 1 );
        new PageAttestationRepository( PostgresTestDb.createDataSource() ).record( new NewAttestation(
                AttestationKind.APPROVED, id, name, 1, BodyHashes.bodyHash( text ), null, AttestationFixture.APPROVER,
                null, null, AttestationFixture.ACTED_AT, "wikantikwork", AttestationFixture.SOURCE_ITEM, URL, "tester",
                UlidCreator.getUlid().toString(), "0".repeat( 64 ) ) );
    }

    /** The request as the servlet receives it: from a key of {@code scope}, or from an allowed address without one. */
    private static HttpServletRequest caller( final Scope scope ) {
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/tools/page" );
        Mockito.doReturn( "10.1.2.3" ).when( request ).getRemoteAddr();
        // The mock keeps no attributes of its own; the filter hands the key record on as one.
        final Map< String, Object > attributes = new HashMap<>();
        Mockito.doAnswer( call -> attributes.put( call.getArgument( 0 ), call.getArgument( 1 ) ) )
                .when( request ).setAttribute( anyString(), any() );
        Mockito.doAnswer( call -> attributes.get( call.< String >getArgument( 0 ) ) )
                .when( request ).getAttribute( anyString() );
        final ApiKeyService keys = mock( ApiKeyService.class );
        if ( scope != null ) {
            Mockito.doReturn( "Bearer k" ).when( request ).getHeader( "Authorization" );
            when( keys.verify( "k" ) ).thenReturn( Optional.of( new ApiKeyService.Record( 1, "hash", "jake", "label",
                    scope, Instant.EPOCH, "jake", null, null, null, false, null ) ) );
        }
        final Properties props = new Properties();
        props.setProperty( "tools.access.allowedCidrs", "10.0.0.0/8" );
        final ToolsAccessFilter filter = new ToolsAccessFilter( new ToolsConfig( props ),
                mock( com.wikantik.http.ratelimit.SlidingWindowRateLimiter.class ), keys );
        return ( ( AbstractApiAccessFilter.Outcome.Allowed ) filter.authorize( request ) ).effectiveReq();
    }

    private static Map< String, Object > getPage( final String name, final Scope scope ) {
        return new GetPageTool( engine, new ToolsConfig( new Properties() ) ).execute( name, 0, caller( scope ) );
    }

    /** A hit; with {@code text}, one that brings chunk text. */
    private static RetrievedPage hit( final String name, final boolean text ) {
        return RetrievedPage.builder( name, 1.0 ).url( "" ).summary( "sum" ).contributingChunks( text
                ? List.of( new RetrievedChunk( List.of( name ), "text of " + name, 0.9, List.of() ) )
                : List.of() ).build();
    }

    private static List< Map< String, Object > > search( final Scope scope, final RetrievedPage... hits ) {
        when( retrieval.retrieve( any( ContextQuery.class ) ) )
                .thenReturn( new RetrievalResult( "q", List.of( hits ), hits.length ) );
        @SuppressWarnings( "unchecked" )
        final List< Map< String, Object > > results = ( List< Map< String, Object > > )
                new SearchWikiTool( engine, new ToolsConfig( new Properties() ) )
                        .execute( "q", 10, caller( scope ) ).get( "results" );
        return results;
    }

    @SuppressWarnings( "unchecked" )
    private static Map< String, Object > approval( final Map< String, Object > answer ) {
        final Map< String, Object > approval = ( Map< String, Object > ) answer.get( "approval" );
        assertNotNull( approval, "no approval object in " + answer );
        return approval;
    }

    private static List< String > keys( final Map< String, Object > map ) {
        return new ArrayList<>( map.keySet() );
    }

    @Test
    void getPageCarriesTheStateBeforeTheTextAndNamesWhatChanged() {
        final Map< String, Object > out = getPage( "TaChanged", Scope.ALL );

        assertEquals( Map.of( "state", "changed_since_approval", "version", 1,
                "at", AttestationFixture.ACTED_AT.toString(), "by", AttestationFixture.APPROVER,
                "item", AttestationFixture.SOURCE_ITEM, "url", URL, "changed", List.of( "OLD-01" ) ), approval( out ) );
        assertEquals( List.of( "state", "version", "at", "by", "item", "url", "changed" ), keys( approval( out ) ) );
        assertTrue( keys( out ).indexOf( "approval" ) < keys( out ).indexOf( "text" ), keys( out ).toString() );

        assertEquals( "approved", approval( getPage( "TaSame", Scope.ALL ) ).get( "state" ) );
        assertFalse( getPage( "TaPlain", Scope.ALL ).containsKey( "approval" ) );
    }

    @Test
    void searchCarriesTheStateOnEachPageWithARecordAndNamesChangesOnlyWhereTextGoes() {
        final List< Map< String, Object > > results = search( Scope.ALL,
                hit( "TaChanged", true ), hit( "TaPlain", true ), hit( "TaSame", true ) );

        assertEquals( "changed_since_approval", approval( results.get( 0 ) ).get( "state" ) );
        assertEquals( List.of( "OLD-01" ), approval( results.get( 0 ) ).get( "changed" ) );
        assertTrue( keys( results.get( 0 ) ).indexOf( "approval" )
                < keys( results.get( 0 ) ).indexOf( "contributingChunks" ), keys( results.get( 0 ) ).toString() );
        assertFalse( results.get( 1 ).containsKey( "approval" ), results.get( 1 ).toString() );
        assertEquals( "approved", approval( results.get( 2 ) ).get( "state" ) );

        final Map< String, Object > pointer = approval( search( Scope.ALL, hit( "TaChanged", false ) ).get( 0 ) );
        assertEquals( "changed_since_approval", pointer.get( "state" ) );
        assertFalse( pointer.containsKey( "changed" ), pointer.toString() );
    }

    @ParameterizedTest
    @CsvSource( nullValues = "none", value = { "ALL,true", "TOOLS,false", "none,false" } )
    void onlyAKeyThatCoversTheAgentScopeSeesThePeople( final Scope scope, final boolean people ) {
        for ( final Map< String, Object > approval : List.of( approval( getPage( "TaSame", scope ) ),
                approval( search( scope, hit( "TaSame", true ) ).get( 0 ) ) ) ) {
            assertEquals( "approved", approval.get( "state" ) );
            assertEquals( people, approval.containsKey( "by" ), approval.toString() );
            assertEquals( people, approval.containsKey( "item" ), approval.toString() );
            assertEquals( people, approval.containsKey( "url" ), approval.toString() );
        }
    }

    @Test
    void aCopyThatKeepsTheApprovedPagesIdShowsNoApproval() throws Exception {
        engine.saveText( "TaCopy", AttestationFixture.page( sameId, APPROVED ) );

        assertEquals( "approved", approval( getPage( "TaSame", Scope.ALL ) ).get( "state" ) );
        assertFalse( getPage( "TaCopy", Scope.ALL ).containsKey( "approval" ) );
        final List< Map< String, Object > > results = search( Scope.ALL, hit( "TaCopy", true ), hit( "TaSame", true ) );
        assertFalse( results.get( 0 ).containsKey( "approval" ), results.get( 0 ).toString() );
        assertEquals( "approved", approval( results.get( 1 ) ).get( "state" ) );
    }

    @Test
    void aPageTheCallerMayNotViewShowsNothing() {
        assertThrows( PageAccessDeniedException.class, () -> getPage( "TaSecret", Scope.ALL ) );

        final List< Map< String, Object > > results = search( Scope.ALL, hit( "TaSecret", true ), hit( "TaSame", true ) );
        assertEquals( 1, results.size(), results.toString() );
        assertEquals( "TaSame", results.get( 0 ).get( "name" ) );
        assertEquals( "approved", approval( results.get( 0 ) ).get( "state" ) );
    }

    @Test
    void searchReadsTheApprovalsOnceForAllItsResults() {
        final AttestationStore wired = engine.getManager( AttestationStore.class );
        final AtomicInteger statements = new AtomicInteger();
        final DataSource counted = counting( PostgresTestDb.createDataSource(), statements );
        engine.setManager( AttestationStore.class, new AttestationStore(
                new PageBodyStateRepository( counted ), new PageAttestationRepository( counted ) ) );
        try {
            final List< Map< String, Object > > results =
                    search( Scope.ALL, hit( "TaSame", false ), hit( "TaPlain", false ), hit( "TaChanged", false ) );

            assertEquals( "approved", approval( results.get( 0 ) ).get( "state" ) );
            assertEquals( "changed_since_approval", approval( results.get( 2 ) ).get( "state" ) );
            // One for the body rows of all the names, one for the records of all the pages.
            assertEquals( 2, statements.get() );
        } finally {
            engine.setManager( AttestationStore.class, wired );
        }
    }

    @Test
    void withTheFeatureOffNeitherCallChanges() throws Exception {
        final TestEngine on = engine;
        final TestEngine off = AttestationFixture.start( false );
        try {
            off.setManager( ContextRetrievalService.class, retrieval );
            off.saveText( "TaSame", AttestationFixture.page( sameId, APPROVED ) );
            engine = off;

            assertEquals( null, off.getManager( AttestationStore.class ), "no store, so no query" );
            assertFalse( getPage( "TaSame", Scope.ALL ).containsKey( "approval" ) );
            assertFalse( search( Scope.ALL, hit( "TaSame", true ) ).get( 0 ).containsKey( "approval" ) );
        } finally {
            engine = on;
            off.stop();
        }
    }

    private static DataSource counting( final DataSource real, final AtomicInteger statements ) {
        return proxy( DataSource.class, real, ( name, result ) -> result instanceof Connection connection
                ? proxy( Connection.class, connection, ( called, statement ) -> {
                    if ( called.startsWith( "prepare" ) || "createStatement".equals( called ) ) {
                        statements.incrementAndGet();
                    }
                    return statement;
                } )
                : result );
    }

    private static < T > T proxy( final Class< T > type, final T real, final BiFunction< String, Object, Object > after ) {
        return type.cast( Proxy.newProxyInstance( type.getClassLoader(), new Class< ? >[] { type },
                ( self, method, args ) -> {
                    try {
                        return after.apply( method.getName(), method.invoke( real, args ) );
                    } catch ( final InvocationTargetException e ) {
                        throw e.getCause();
                    }
                } ) );
    }
}
