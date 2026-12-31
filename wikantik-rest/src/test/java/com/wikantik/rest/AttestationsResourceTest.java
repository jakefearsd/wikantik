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

import com.github.f4b6a3.ulid.UlidCreator;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.managers.ReferenceManager;
import com.wikantik.api.observability.MeterRegistryHolder;
import com.wikantik.attestation.AttestationWiring;
import com.wikantik.attestation.BodyHashes;
import com.wikantik.audit.AuditEntry;
import com.wikantik.audit.AuditService;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.filters.FilterManager;
import com.wikantik.http.filter.CsrfProtectionFilter;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.pagegraph.subsystem.PageGraphWiringHelper;
import com.wikantik.persistence.subsystem.PersistenceSubsystem;
import com.wikantik.persistence.subsystem.PersistenceSubsystemFactory;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The write and list calls under {@code /api/attestations} through the real key filter and controller, on a real
 * engine whose saves keep {@code page_body_state} current as in production.
 */
@RequiresPostgres
class AttestationsResourceTest {

    /** In every body; no answer may hold it. */
    private static final String MARKER = "ZXQBODYMARKER";
    private static final String BODY = "\nIntro " + MARKER + ".\n\n### OLD-01: Whole cents\n\nRule " + MARKER + ".\n";
    private static final String PREFIX = "https://work.example.com/";

    private static TestEngine engine;
    private static AttestationsResource resource;
    private static PinsResource pins;
    private static PinsApiKeyFilter filter;
    private static String key;
    private static String reissuedKey;
    private static String otherKey;
    private static AuditService audit;
    private static final AtomicInteger NAMES = new AtomicInteger();

    private String name;
    private String cid;

    private record Answer( int status, String body ) {
        JsonObject json() {
            return JsonParser.parseString( body ).getAsJsonObject();
        }

        String reason() {
            return json().has( "reason" ) ? json().get( "reason" ).getAsString() : null;
        }

        String text( final String field ) {
            return json().get( field ).getAsString();
        }
    }

    @BeforeAll
    static void start() {
        PostgresTestDb.truncate( "page_attestations", "page_body_state" );
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.pageProvider", "VersioningFileProvider" );
        props.setProperty( "wikantik.attestation.enabled", "true" );
        props.setProperty( "wikantik.attestation.sourceUrlPrefixes", " https://other.example.com/x/ , " + PREFIX );
        engine = TestEngine.build( props );
        final CoreSubsystem.Services core = CoreSubsystemBridge.fromLegacyEngine( engine );
        final PersistenceSubsystem.Services persistence = PersistenceSubsystemFactory.create(
                new PersistenceSubsystem.Deps( PostgresTestDb.createDataSource(), core.properties() ) );
        final PageManager pages = engine.getManager( PageManager.class );
        PageGraphWiringHelper.wireStructuralSpine( engine.getWikiProperties(), persistence, core, pages,
                engine.getManager( FilterManager.class ), engine.getManager( ReferenceManager.class ), engine,
                AttestationWiring.bodyTracker( engine, engine.getWikiProperties(), PostgresTestDb.createDataSource(), pages ) );
        for ( final Thread t : Thread.getAllStackTraces().keySet() ) {
            if ( "structural-index-bootstrap".equals( t.getName() ) ) {
                assertDoesNotThrow( () -> t.join( 20_000 ) );
            }
        }
        final ApiKeyService keys = new ApiKeyService( PostgresTestDb.createDataSource() );
        key = keys.generate( "work", "k", Scope.ATTEST, "admin" ).plaintext();
        // A second key of the same owner, as after a rotation, and one of another owner.
        reissuedKey = keys.generate( "work", "k2", Scope.ATTEST, "admin" ).plaintext();
        otherKey = keys.generate( "another-product", "k", Scope.ATTEST, "admin" ).plaintext();
        filter = new PinsApiKeyFilter( () -> keys, true );
        resource = new AttestationsResource( engine );
        pins = new PinsResource( engine );
        audit = mock( AuditService.class );
        engine.setManager( AuditService.class, audit );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    @BeforeEach
    void names() {
        name = "AttestPage" + NAMES.incrementAndGet();
        cid = UlidCreator.getUlid().toString();
        org.mockito.Mockito.reset( audit );
    }

    private String text( final String frontmatter, final String body ) {
        return "---\ncanonical_id: " + cid + "\n" + frontmatter + "\n---\n" + body;
    }

    private void save( final String body ) throws Exception {
        engine.saveText( name, text( "title: Order Ledger", body ) );
    }

    private String currentHash() throws Exception {
        return BodyHashes.bodyHash( engine.getManager( PageManager.class ).getPureText( name, -1 ) );
    }

    private int currentVersion() {
        return engine.getManager( PageManager.class ).getPage( name ).getVersion();
    }

    private static Answer call( final jakarta.servlet.http.HttpServlet unused, final String as, final String method,
                                final String path, final Map< String, String > query, final String body )
            throws Exception {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getMethod() ).thenReturn( method );
        when( request.getPathInfo() ).thenReturn( path );
        when( request.getHeader( "Authorization" ) ).thenReturn( as == null ? null : "Bearer " + as );
        when( request.getParameter( anyString() ) ).thenAnswer( i -> query.get( i.< String >getArgument( 0 ) ) );
        when( request.getReader() ).thenReturn( new BufferedReader( new StringReader( body == null ? "" : body ) ) );
        when( request.getScheme() ).thenReturn( "https" );
        when( request.getServerName() ).thenReturn( "wiki.test" );
        when( request.getServerPort() ).thenReturn( 443 );
        when( request.getContextPath() ).thenReturn( "" );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        final StringWriter written = new StringWriter();
        final int[] status = { 200 };
        when( response.getWriter() ).thenReturn( new PrintWriter( written ) );
        doAnswer( i -> status[ 0 ] = i.getArgument( 0 ) ).when( response ).setStatus( anyInt() );
        final FilterChain chain = ( rq, rs ) -> {
            final HttpServletRequest req = ( HttpServletRequest ) rq;
            if ( path != null ) {
                pins.doGet( req, response );
            } else if ( "POST".equals( method ) ) {
                resource.doPost( req, response );
            } else {
                resource.doGet( req, response );
            }
        };
        filter.doFilter( request, response, chain );
        assertFalse( written.toString().contains( MARKER ), "body text in the answer: " + written );
        return new Answer( status[ 0 ], written.toString() );
    }

    private static Answer post( final String as, final JsonObject body ) throws Exception {
        return call( null, as, "POST", null, Map.of(), body.toString() );
    }

    private static Answer post( final JsonObject body ) throws Exception {
        return post( key, body );
    }

    private static Answer list( final String canonicalId, final String limit ) throws Exception {
        final Map< String, String > query = new HashMap<>();
        query.put( "canonicalId", canonicalId );
        query.put( "limit", limit );
        return call( null, key, "GET", null, query, null );
    }

    private String state() throws Exception {
        return list( cid, null ).json().getAsJsonArray( "attestations" ).get( 0 ).getAsJsonObject().get( "state" )
                .getAsString();
    }

    private JsonObject request( final String kind ) {
        final JsonObject json = new JsonObject();
        json.addProperty( "kind", kind );
        json.addProperty( "canonicalId", cid );
        final JsonObject by = new JsonObject();
        by.addProperty( "name", "Dana Okafor" );
        by.addProperty( "ref", "kc:secret-ref" );
        json.add( "by", by );
        json.addProperty( "at", "2026-12-30T10:00:00Z" );
        final JsonObject source = new JsonObject();
        source.addProperty( "product", "wikantikwork" );
        source.addProperty( "item", "PLAT-3" );
        source.addProperty( "url", PREFIX + "work/PLAT?item=PLAT-3" );
        json.add( "source", source );
        json.addProperty( "idempotencyKey", UlidCreator.getUlid().toString() );
        return json;
    }

    private JsonObject approval() throws Exception {
        final JsonObject json = request( "approved" );
        json.addProperty( "bodyHash", currentHash() );
        return json;
    }

    private JsonObject built() throws Exception {
        final JsonObject json = request( "built" );
        json.addProperty( "bodyHash", currentHash() );
        return json;
    }

    private JsonObject withdrawal( final long id ) {
        final JsonObject json = request( "withdrawn" );
        json.addProperty( "withdraws", id );
        return json;
    }

    private long records() throws Exception {
        try ( Connection c = PostgresTestDb.createDataSource().getConnection(); Statement s = c.createStatement();
              ResultSet rs = s.executeQuery( "SELECT COUNT(*) FROM page_attestations WHERE canonical_id = '" + cid + "'" ) ) {
            rs.next();
            return rs.getLong( 1 );
        }
    }

    @Test
    void anApprovalOfTheCurrentBodyIsRecordedWithTheStoresVersion() throws Exception {
        save( BODY );
        save( BODY + "\nMore.\n" );
        final JsonObject request = approval();
        request.addProperty( "version", 99 );
        final Answer answer = post( request );
        assertEquals( 201, answer.status(), answer.body() );
        assertTrue( answer.json().get( "id" ).getAsLong() > 0 );
        assertEquals( "approved", answer.text( "kind" ) );
        assertEquals( cid, answer.text( "canonicalId" ) );
        assertEquals( 2, answer.json().get( "version" ).getAsInt() );
        assertEquals( currentHash(), answer.text( "bodyHash" ) );
        assertEquals( "Dana Okafor", answer.text( "by" ) );
        assertEquals( "2026-12-30T10:00:00Z", answer.text( "at" ) );
        assertNotNull( Instant.parse( answer.text( "recordedAt" ) ) );
        assertEquals( "approved", answer.text( "state" ) );
        assertFalse( answer.body().contains( "secret-ref" ), answer.body() );
    }

    @Test
    void anotherHashIsRefusedAsChangedAndWritesNothing() throws Exception {
        save( BODY );
        final JsonObject stale = approval();
        save( BODY + "\nMore.\n" );

        final Answer first = post( stale );
        assertEquals( 409, first.status(), first.body() );
        assertEquals( "changed", first.reason() );
        assertEquals( 2, first.json().get( "currentVersion" ).getAsInt() );
        assertEquals( currentHash(), first.text( "currentHash" ) );
        assertFalse( first.json().has( "diffUrl" ), first.body() );
        assertEquals( 0, records() );

        assertEquals( 201, post( approval() ).status() );
        save( BODY + "\nMore again.\n" );
        final Answer second = post( stale );
        assertEquals( "changed", second.reason() );
        assertEquals( "https://wiki.test/diff/" + name + "?from=2&to=3", second.text( "diffUrl" ) );
        assertEquals( 1, records() );
    }

    @Test
    void aFrontmatterOnlySaveDoesNotBlock() throws Exception {
        save( BODY );
        final JsonObject request = approval();
        engine.saveText( name, text( "title: Renamed Title\ntags: [a]", BODY ) );
        final Answer answer = post( request );
        assertEquals( 201, answer.status(), answer.body() );
        assertEquals( 2, answer.json().get( "version" ).getAsInt() );
    }

    @Test
    void aPageThatIsNotThereIsMissing() throws Exception {
        final JsonObject request = request( "approved" );
        request.addProperty( "bodyHash", "v1:" + "0".repeat( 64 ) );
        final Answer write = post( request );
        assertEquals( 404, write.status(), write.body() );
        assertEquals( "page_missing", write.reason() );
        assertEquals( "page_missing", list( cid, null ).reason() );
    }

    @Test
    void builtNeedsAnApprovalThatIsNotWithdrawn() throws Exception {
        save( BODY );
        final Answer before = post( built() );
        assertEquals( 409, before.status(), before.body() );
        assertEquals( "not_approved", before.reason() );

        final long id = post( approval() ).json().get( "id" ).getAsLong();
        assertEquals( 201, post( withdrawal( id ) ).status() );
        assertEquals( "not_approved", post( built() ).reason() );
        assertEquals( 2, records() );

        assertEquals( 201, post( approval() ).status() );
        final Answer after = post( built() );
        assertEquals( 201, after.status(), after.body() );
        assertEquals( "built", after.text( "state" ) );
    }

    @Test
    void onlyTheOwnerThatWroteARecordMayWithdrawIt() throws Exception {
        save( BODY );
        final long id = post( approval() ).json().get( "id" ).getAsLong();

        final Answer other = post( otherKey, withdrawal( id ) );
        assertEquals( 403, other.status(), other.body() );
        assertEquals( "not_yours", other.reason() );
        assertEquals( 1, records() );

        final Answer own = post( reissuedKey, withdrawal( id ) );
        assertEquals( 201, own.status(), own.body() );
        assertEquals( "draft", own.text( "state" ) );
        assertTrue( own.json().get( "version" ).isJsonNull() && own.json().get( "bodyHash" ).isJsonNull(), own.body() );
        assertEquals( "invalid", post( withdrawal( id ) ).reason(), "already withdrawn" );
        assertEquals( "invalid", post( withdrawal( own.json().get( "id" ).getAsLong() ) ).reason(), "a withdrawal" );
        assertEquals( "invalid", post( withdrawal( 999_999_999L ) ).reason(), "no such record" );
        final JsonObject withHash = withdrawal( id );
        withHash.addProperty( "bodyHash", currentHash() );
        assertEquals( 400, post( withHash ).status() );
        assertEquals( 2, records() );
    }

    @Test
    void aRepeatedKeyAnswersTheFirstRecordAndAnotherContentConflicts() throws Exception {
        save( BODY );
        final JsonObject request = approval();
        final Answer first = post( request );
        assertEquals( 201, first.status(), first.body() );
        final long id = first.json().get( "id" ).getAsLong();

        final Answer again = post( request );
        assertEquals( 200, again.status(), again.body() );
        assertEquals( id, again.json().get( "id" ).getAsLong() );

        save( BODY + "\nMore.\n" );
        final Answer later = post( request );
        assertEquals( 200, later.status(), later.body() );
        assertEquals( "changed_since_approval", later.text( "state" ) );

        request.addProperty( "note", "other content" );
        final Answer conflict = post( request );
        assertEquals( 409, conflict.status(), conflict.body() );
        assertEquals( "idempotency_conflict", conflict.reason() );
        assertEquals( id, conflict.json().get( "id" ).getAsLong() );
        assertEquals( 1, records() );
        verify( audit, times( 1 ) ).record( org.mockito.ArgumentMatchers.any() );
    }

    private static JsonObject set( final JsonObject json, final String path, final String value ) {
        final int dot = path.indexOf( '.' );
        final JsonObject in = dot < 0 ? json : json.getAsJsonObject( path.substring( 0, dot ) );
        final String field = path.substring( dot + 1 );
        if ( value == null ) {
            in.remove( field );
        } else {
            in.addProperty( field, value );
        }
        return json;
    }

    @Test
    void aMissingOrOverLongOrUnusableFieldIsInvalid() throws Exception {
        save( BODY );
        final List< JsonObject > bad = new ArrayList<>();
        for ( final String field : List.of( "kind", "canonicalId", "bodyHash", "by", "by.name", "at", "source",
                "source.product", "idempotencyKey" ) ) {
            bad.add( set( approval(), field, null ) );
        }
        bad.add( set( approval(), "by.name", "n".repeat( 101 ) ) );
        bad.add( set( approval(), "by.name", " " ) );
        bad.add( set( approval(), "by.ref", "r".repeat( 201 ) ) );
        bad.add( set( approval(), "note", "n".repeat( 501 ) ) );
        bad.add( set( approval(), "note", "a\0b" ) );
        bad.add( set( approval(), "idempotencyKey", "k".repeat( 101 ) ) );
        bad.add( set( approval(), "source.product", "p".repeat( 101 ) ) );
        bad.add( set( approval(), "source.item", "i".repeat( 101 ) ) );
        bad.add( set( approval(), "source.url", PREFIX + "u".repeat( 2000 ) ) );
        bad.add( set( approval(), "source.url", "https://evil.example.com/" ) );
        bad.add( set( approval(), "source.url", PREFIX + "a b" ) );
        // A control character in a field that reaches a log line or a page would forge a line there.
        bad.add( set( approval(), "by.name", "Dana\nOkafor" ) );
        bad.add( set( approval(), "note", "one\r\ntwo" ) );
        bad.add( set( approval(), "source.item", "PLAT-3\u001b[0m" ) );
        bad.add( set( approval(), "source.product", "work\ttab" ) );
        bad.add( set( approval(), "idempotencyKey", "k\u0085" ) );
        bad.add( set( approval(), "kind", "rejected" ) );
        bad.add( set( approval(), "kind", "unknown" ) );
        bad.add( set( approval(), "bodyHash", "v1:zz" ) );
        bad.add( set( approval(), "at", "yesterday" ) );
        bad.add( set( approval(), "at", Instant.now().plusSeconds( 360 ).toString() ) );
        bad.add( set( approval(), "at", "+999999999-01-01T00:00:00Z" ) );
        bad.add( set( approval(), "withdraws", "1" ) );
        bad.add( set( withdrawal( 1 ), "withdraws", null ) );
        for ( final JsonObject request : bad ) {
            final Answer answer = post( request );
            assertEquals( 400, answer.status(), request + " gave " + answer.body() );
            assertEquals( "invalid", answer.reason(), answer.body() );
            assertFalse( answer.body().contains( "evil.example" ), answer.body() );
        }
        assertEquals( 0, records() );
        assertEquals( "invalid", call( null, key, "POST", null, Map.of(), "[" ).reason() );

        final JsonObject limits = set( set( set( set( approval(), "by.name", "n".repeat( 100 ) ), "by.ref",
                "r".repeat( 200 ) ), "note", "n".repeat( 500 ) ), "idempotencyKey", "k".repeat( 100 ) );
        set( limits, "at", Instant.now().plusSeconds( 240 ).toString() );
        set( limits, "source.url", null );
        final Answer answer = post( limits );
        assertEquals( 201, answer.status(), answer.body() );
    }

    @Test
    void aPrefixWithoutASlashAfterTheHostAdmitsNoLink() {
        // "https://work.example.com" would also admit https://work.example.com.evil.test/ and
        // https://work.example.com@evil.test/: such a prefix is not used at all.
        assertEquals( List.of( "https://work.example.com/", "http://w.test/work/" ), AttestationRequests.usablePrefixes(
                "https://work.example.com, https://work.example.com/ ,ftp://w.test/, //w.test/, http://w.test/work/,javascript:" ) );
        assertEquals( List.of(), AttestationRequests.usablePrefixes( "" ) );
    }

    @Test
    void withNoPrefixConfiguredNoLinkIsAccepted() throws Exception {
        save( BODY );
        final Properties props = engine.getWikiProperties();
        final String configured = props.getProperty( "wikantik.attestation.sourceUrlPrefixes" );
        props.setProperty( "wikantik.attestation.sourceUrlPrefixes", "" );
        try {
            assertEquals( "invalid", post( approval() ).reason() );
            assertEquals( 201, post( set( approval(), "source.url", null ) ).status() );
        } finally {
            props.setProperty( "wikantik.attestation.sourceUrlPrefixes", configured );
        }
    }

    @Test
    void theStateFollowsTheBodyWithNoWriteToTheRecords() throws Exception {
        save( BODY );
        post( approval() );
        assertEquals( "approved", state() );
        save( BODY + "\nMore.\n" );
        assertEquals( "changed_since_approval", state() );
        save( BODY );
        assertEquals( "approved", state() );
        assertEquals( 1, records() );
        post( built() );
        save( BODY + "\nMore.\n" );
        assertEquals( "changed_since_built", state() );
        save( BODY );
        assertEquals( "built", state() );
        assertEquals( 2, records() );
    }

    @Test
    void theListGivesThePagesRecordsNewestFirst() throws Exception {
        save( BODY );
        final long approved = post( approval() ).json().get( "id" ).getAsLong();
        final JsonObject withdraw = withdrawal( approved );
        withdraw.addProperty( "note", "wrong text" );
        withdraw.getAsJsonObject( "by" ).addProperty( "name", "Sam Reyes" );
        final long withdrawn = post( withdraw ).json().get( "id" ).getAsLong();

        final Answer answer = list( cid, null );
        assertEquals( 200, answer.status(), answer.body() );
        final JsonArray rows = answer.json().getAsJsonArray( "attestations" );
        assertEquals( 2, rows.size(), answer.body() );
        final JsonObject newest = rows.get( 0 ).getAsJsonObject();
        final JsonObject oldest = rows.get( 1 ).getAsJsonObject();
        assertEquals( withdrawn, newest.get( "id" ).getAsLong() );
        assertEquals( approved, newest.get( "withdraws" ).getAsLong() );
        assertEquals( "wrong text", newest.get( "note" ).getAsString() );
        assertFalse( newest.has( "withdrawnBy" ) );
        assertEquals( approved, oldest.get( "id" ).getAsLong() );
        assertEquals( "Sam Reyes", oldest.get( "withdrawnBy" ).getAsString() );
        assertEquals( "Dana Okafor", oldest.get( "by" ).getAsString() );
        assertEquals( "draft", oldest.get( "state" ).getAsString() );
        assertEquals( 1, oldest.get( "version" ).getAsInt() );
        assertTrue( oldest.get( "note" ).isJsonNull() );
        final JsonObject source = oldest.getAsJsonObject( "source" );
        assertEquals( "wikantikwork", source.get( "product" ).getAsString() );
        assertEquals( "PLAT-3", source.get( "item" ).getAsString() );
        assertEquals( PREFIX + "work/PLAT?item=PLAT-3", source.get( "url" ).getAsString() );
        assertFalse( answer.body().contains( "secret-ref" ), answer.body() );
        assertFalse( answer.body().contains( "\"ref\"" ), answer.body() );

        assertEquals( 1, list( cid, "1" ).json().getAsJsonArray( "attestations" ).size() );
        assertEquals( "invalid", list( cid, "0" ).reason() );
        assertEquals( "invalid", list( null, null ).reason() );
    }

    @Test
    void anAcceptedWriteMovesThePageToTheEndOfTheChangeList() throws Exception {
        save( BODY );
        final String since = call( null, key, "GET", "/changes", Map.of(), null ).text( "next" );
        post( approval() );
        final JsonArray changes = call( null, key, "GET", "/changes", Map.of( "since", since ), null ).json()
                .getAsJsonArray( "changes" );
        assertEquals( 1, changes.size(), changes.toString() );
        assertEquals( cid, changes.get( 0 ).getAsJsonObject().get( "canonicalId" ).getAsString() );
        assertEquals( "approved", changes.get( 0 ).getAsJsonObject().get( "state" ).getAsString() );
    }

    @Test
    void anAcceptedWriteIsAuditedCountedAndSentAsAnEvent() throws Exception {
        save( BODY );
        final SimpleMeterRegistry registry = new SimpleMeterRegistry();
        final io.micrometer.core.instrument.MeterRegistry before = MeterRegistryHolder.get();
        MeterRegistryHolder.set( registry );
        final List< Map< String, String > > events;
        try {
            events = ReaderEventCapture.capture( AttestationEvents.LOGGER_NAME, () -> {
                assertEquals( 201, post( approval() ).status() );
                assertEquals( 409, post( set( approval(), "bodyHash", "v1:" + "0".repeat( 64 ) ) ).status() );
            } );
        } finally {
            MeterRegistryHolder.set( before );
        }
        final ArgumentCaptor< AuditEntry > entry = ArgumentCaptor.forClass( AuditEntry.class );
        verify( audit, times( 1 ) ).record( entry.capture() );
        assertEquals( "attestation.approved", entry.getValue().eventType() );
        assertEquals( "work", entry.getValue().actorPrincipal() );
        assertEquals( "page", entry.getValue().targetType() );
        assertEquals( cid, entry.getValue().targetId() );
        assertEquals( name, entry.getValue().targetLabel() );

        assertEquals( 1, events.size(), events.toString() );
        assertEquals( "attestation_recorded", events.get( 0 ).get( "event.action" ) );
        assertEquals( "approved", events.get( 0 ).get( "attestation.kind" ) );
        assertEquals( "wikantikwork", events.get( 0 ).get( "attestation.source" ) );
        assertEquals( name, events.get( 0 ).get( "wiki.page" ) );

        assertEquals( 1.0, registry.get( "wikantik_attestations_recorded_total" ).tag( "kind", "approved" )
                .counter().count() );
        for ( final Meter meter : registry.getMeters() ) {
            assertEquals( List.of( "kind" ), meter.getId().getTags().stream().map( t -> t.getKey() ).toList() );
        }
    }

    @Test
    void aRefusedCallerWritesNothing() throws Exception {
        save( BODY );
        assertEquals( 401, post( null, approval() ).status() );
        final ApiKeyService keys = new ApiKeyService( PostgresTestDb.createDataSource() );
        final Answer all = post( keys.generate( "work", "all", Scope.ALL, "admin" ).plaintext(), approval() );
        assertEquals( 403, all.status() );
        assertEquals( "scope", all.reason() );
        assertEquals( 0, records() );
        verify( audit, never() ).record( org.mockito.ArgumentMatchers.any() );
    }

    /** A key's POST needs no CSRF token; a browser's POST without a key from another origin is still refused. */
    @Test
    void theCsrfFilterLetsAKeyThroughAndStillRefusesAForeignBrowserPost() throws Exception {
        assertTrue( csrfPasses( "Bearer " + key ) );
        assertFalse( csrfPasses( null ) );
    }

    private static boolean csrfPasses( final String authorization ) throws Exception {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getMethod() ).thenReturn( "POST" );
        when( request.getServletPath() ).thenReturn( "/api/attestations" );
        when( request.getHeader( "Authorization" ) ).thenReturn( authorization );
        when( request.getHeader( "Origin" ) ).thenReturn( "https://evil.example.com" );
        when( request.getHeader( "Host" ) ).thenReturn( "wiki.test" );
        when( request.getScheme() ).thenReturn( "https" );
        when( request.getServletContext() ).thenReturn( engine.getServletContext() );
        final HttpServletResponse response = mock( HttpServletResponse.class );
        when( response.getWriter() ).thenReturn( new PrintWriter( new StringWriter() ) );
        final boolean[] passed = { false };
        new CsrfProtectionFilter().doFilter( request, response, ( rq, rs ) -> passed[ 0 ] = true );
        return passed[ 0 ];
    }
}
