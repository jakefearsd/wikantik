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
import com.wikantik.attestation.AttestationKind;
import com.wikantik.attestation.AttestationWiring;
import com.wikantik.attestation.BodyHashes;
import com.wikantik.attestation.NewAttestation;
import com.wikantik.attestation.PageAttestationRepository;
import com.wikantik.attestation.PageBodyStateRepository;
import com.wikantik.auth.apikeys.ApiKeyService;
import com.wikantik.auth.apikeys.ApiKeyService.Scope;
import com.wikantik.core.subsystem.CoreSubsystem;
import com.wikantik.core.subsystem.CoreSubsystemBridge;
import com.wikantik.filters.FilterManager;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.pagegraph.subsystem.PageGraphWiringHelper;
import com.wikantik.persistence.subsystem.PersistenceSubsystem;
import com.wikantik.persistence.subsystem.PersistenceSubsystemFactory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The read calls under {@code /api/pins} through the real key filter and controller, on a real engine whose saves keep
 * {@code page_body_state} current as in production.
 */
@RequiresPostgres
class PinsResourceTest {

    /** In every body; no answer may hold it. */
    private static final String MARKER = "ZXQBODYMARKER";

    private static final String BODY = "\nIntro " + MARKER + ".\n\n### OLD-01: Whole cents\n\nRule one " + MARKER
            + ".\n\n### OLD-02: Review\n\nRule two " + MARKER + ".\n";

    private static TestEngine engine;
    private static PinsResource resource;
    private static PinsApiKeyFilter filter;
    private static String key;
    private static PageAttestationRepository attestations;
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
    }

    @BeforeAll
    static void start() {
        PostgresTestDb.truncate( "page_attestations", "page_body_state" );
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.pageProvider", "VersioningFileProvider" );
        props.setProperty( "wikantik.attestation.enabled", "true" );
        props.setProperty( "wikantik.access.privateClusters", "secret" );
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
        filter = new PinsApiKeyFilter( () -> keys, true );
        resource = new PinsResource( engine );
        attestations = new PageAttestationRepository( PostgresTestDb.createDataSource() );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    @BeforeEach
    void names() {
        name = "PinPage" + NAMES.incrementAndGet();
        cid = UlidCreator.getUlid().toString();
    }

    private String text( final String frontmatter, final String body ) {
        return "---\ncanonical_id: " + cid + "\n" + frontmatter + "\n---\n" + body;
    }

    private void save( final String body ) throws Exception {
        engine.saveText( name, text( "title: Order Ledger", body ) );
    }

    private static Answer call( final String method, final String path, final Map< String, String > query,
                                final String body ) throws Exception {
        final HttpServletRequest request = mock( HttpServletRequest.class );
        when( request.getMethod() ).thenReturn( method );
        when( request.getPathInfo() ).thenReturn( path );
        when( request.getHeader( "Authorization" ) ).thenReturn( "Bearer " + key );
        when( request.getParameter( org.mockito.ArgumentMatchers.anyString() ) )
                .thenAnswer( i -> query.get( i.< String >getArgument( 0 ) ) );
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
            if ( "POST".equals( method ) ) {
                resource.doPost( req, response );
            } else {
                resource.doGet( req, response );
            }
        };
        filter.doFilter( request, response, chain );
        assertFalse( written.toString().contains( MARKER ), "body text in the answer: " + written );
        return new Answer( status[ 0 ], written.toString() );
    }

    private static Answer get( final String path ) throws Exception {
        return call( "GET", path, Map.of(), null );
    }

    private Answer describe() throws Exception {
        return get( "/pages/" + cid );
    }

    private static Answer check( final String body ) throws Exception {
        return call( "POST", "/check", Map.of(), body );
    }

    private static Answer changes( final String since, final String limit ) throws Exception {
        final Map< String, String > query = new java.util.HashMap<>();
        query.put( "since", since );
        query.put( "limit", limit );
        return call( "GET", "/changes", query, null );
    }

    private static String now() throws Exception {
        return changes( null, null ).json().get( "next" ).getAsString();
    }

    private String approve( final AttestationKind kind, final int version ) {
        final String hash = BodyHashes.bodyHash( engine.getManager( PageManager.class ).getPureText( name, version ) );
        attestations.record( new NewAttestation( kind, cid, name, version, hash, null, "Dana Okafor", null, null,
                Instant.parse( "2026-12-31T18:00:00Z" ), "wikantikwork", null, null, "work",
                UlidCreator.getUlid().toString(), "0".repeat( 64 ) ) );
        return hash;
    }

    private static String pin( final String ref, final String id, final String requirement, final String hash ) {
        return "{\"ref\":\"" + ref + "\",\"canonicalId\":\"" + id + "\",\"hash\":\"" + hash + "\""
                + ( requirement == null ? "" : ",\"requirement\":\"" + requirement + "\"" ) + "}";
    }

    @Test
    void aPageIsDescribedForPinning() throws Exception {
        save( BODY );
        final String text = engine.getManager( PageManager.class ).getPureText( name, -1 );
        final Answer answer = describe();
        assertEquals( 200, answer.status(), answer.body() );
        final JsonObject page = answer.json();
        assertEquals( cid, page.get( "canonicalId" ).getAsString() );
        assertEquals( name, page.get( "slug" ).getAsString() );
        assertEquals( "Order Ledger", page.get( "title" ).getAsString() );
        assertEquals( "https://wiki.test/wiki/" + name, page.get( "url" ).getAsString() );
        assertEquals( 1, page.get( "version" ).getAsInt() );
        assertEquals( BodyHashes.bodyHash( text ), page.get( "bodyHash" ).getAsString() );
        assertFalse( page.get( "restricted" ).getAsBoolean() );
        assertEquals( "draft", page.get( "state" ).getAsString() );
        assertTrue( page.get( "approved" ).isJsonNull() );
        assertTrue( page.get( "built" ).isJsonNull() );
        assertFalse( page.get( "approvedTextAvailable" ).getAsBoolean() );
        assertFalse( page.has( "changedSinceApproval" ) );
        assertFalse( page.has( "diffUrl" ) );
        final JsonArray sections = page.getAsJsonArray( "sections" );
        assertEquals( 2, sections.size() );
        final JsonObject first = sections.get( 0 ).getAsJsonObject();
        assertEquals( "OLD-01", first.get( "id" ).getAsString() );
        assertEquals( "OLD-01: Whole cents", first.get( "heading" ).getAsString() );
        assertEquals( 3, first.get( "level" ).getAsInt() );
        assertEquals( BodyHashes.requirementSections( text ).sections().get( 0 ).hash(), first.get( "hash" ).getAsString() );
        assertFalse( first.has( "ambiguous" ) );

        final Answer bySlug = call( "GET", "/pages", Map.of( "slug", name ), null );
        assertEquals( answer.body(), bySlug.body() );
    }

    @Test
    void anApprovedPageThatChangesNamesWhatChanged() throws Exception {
        save( BODY );
        approve( AttestationKind.APPROVED, 1 );
        final JsonObject approved = describe().json();
        assertEquals( "approved", approved.get( "state" ).getAsString() );
        assertTrue( approved.get( "approvedTextAvailable" ).getAsBoolean() );
        final JsonObject record = approved.getAsJsonObject( "approved" );
        assertEquals( 1, record.get( "version" ).getAsInt() );
        assertEquals( "Dana Okafor", record.get( "by" ).getAsString() );
        assertEquals( "2026-12-31T18:00:00Z", record.get( "at" ).getAsString() );
        assertEquals( approved.get( "bodyHash" ).getAsString(), record.get( "bodyHash" ).getAsString() );
        assertFalse( approved.has( "diffUrl" ) );

        save( BODY.replace( "Rule two", "Rule 2" ) + "\n### OLD-03: New\n\nThree " + MARKER + ".\n" );
        final JsonObject changed = describe().json();
        assertEquals( "changed_since_approval", changed.get( "state" ).getAsString() );
        assertEquals( "{\"changed\":[\"OLD-02\"],\"added\":[\"OLD-03\"],\"removed\":[],\"outsideRequirements\":false}",
                changed.getAsJsonObject( "changedSinceApproval" ).toString() );
        assertEquals( "https://wiki.test/diff/" + name + "?from=1&to=2", changed.get( "diffUrl" ).getAsString() );

        save( BODY.replace( "Intro", "Preface" ) );
        assertTrue( describe().json().getAsJsonObject( "changedSinceApproval" ).get( "outsideRequirements" ).getAsBoolean() );

        save( BODY );
        assertEquals( "approved", describe().json().get( "state" ).getAsString() );
        approve( AttestationKind.BUILT, 4 );
        final JsonObject built = describe().json();
        assertEquals( "built", built.get( "state" ).getAsString() );
        assertEquals( 4, built.getAsJsonObject( "built" ).get( "version" ).getAsInt() );
    }

    @Test
    void anIdentifierUsedTwiceIsListedAsAmbiguous() throws Exception {
        save( BODY + "\n### OLD-01: Again\n\nText " + MARKER + ".\n" );
        final JsonArray sections = describe().json().getAsJsonArray( "sections" );
        assertTrue( sections.get( 0 ).getAsJsonObject().get( "ambiguous" ).getAsBoolean() );
        assertFalse( sections.get( 1 ).getAsJsonObject().has( "ambiguous" ) );
        assertTrue( sections.get( 2 ).getAsJsonObject().get( "ambiguous" ).getAsBoolean() );
    }

    @Test
    void aPageAnAnonymousReaderCannotViewIsMarkedRestricted() throws Exception {
        save( "[{ALLOW view Admin}]\n" + BODY );
        final Answer byRule = describe();
        assertEquals( 200, byRule.status(), byRule.body() );
        assertTrue( byRule.json().get( "restricted" ).getAsBoolean() );

        names();
        engine.saveText( name, text( "cluster: secret", BODY ) );
        final Answer byCluster = describe();
        assertEquals( 200, byCluster.status(), byCluster.body() );
        assertTrue( byCluster.json().get( "restricted" ).getAsBoolean() );
    }

    @Test
    void aPageThatIsNotThereIsPageMissing() throws Exception {
        for ( final Answer answer : List.of( describe(), get( "/pages/" + "X".repeat( 40 ) ),
                call( "GET", "/pages", Map.of( "slug", "NoSuchPinPage" ), null ) ) ) {
            assertEquals( 404, answer.status() );
            assertEquals( "page_missing", answer.reason() );
        }
        save( BODY );
        engine.getManager( PageManager.class ).deletePage( name );
        assertEquals( "page_missing", describe().reason() );
        final Answer noSlug = call( "GET", "/pages", Map.of(), null );
        assertEquals( 400, noSlug.status() );
        assertEquals( "invalid", noSlug.reason() );
        assertEquals( 404, get( "/other" ).status() );
    }

    @Test
    void pinsAreCheckedOneByOne() throws Exception {
        save( BODY + "\n### OLD-09: a\n\nx\n\n### OLD-09: b\n\ny\n" );
        final String before = engine.getManager( PageManager.class ).getPureText( name, -1 );
        final String body = BodyHashes.bodyHash( before );
        final String one = BodyHashes.requirementSections( before ).sections().get( 0 ).hash();
        final String two = BodyHashes.requirementSections( before ).sections().get( 1 ).hash();
        save( ( BODY + "\n### OLD-09: a\n\nx\n\n### OLD-09: b\n\ny\n" ).replace( "Rule two", "Rule 2" ) );
        final String after = BodyHashes.bodyHash( engine.getManager( PageManager.class ).getPureText( name, -1 ) );
        final Answer answer = check( "{\"pins\":[" + String.join( ",",
                pin( "epic:1", cid, null, body ), pin( "story:1", cid, "OLD-01", one ), pin( "story:2", cid, "OLD-02", two ),
                pin( "s3", cid, "OLD-07", one ), pin( "s4", cid, "OLD-09", one ), pin( "s5", cid, null, after ),
                pin( "s6", UlidCreator.getUlid().toString(), null, body ) ) + "]}" );
        assertEquals( 200, answer.status(), answer.body() );
        final List< String > results = new ArrayList<>();
        answer.json().getAsJsonArray( "results" ).forEach( e -> {
            final JsonObject r = e.getAsJsonObject();
            results.add( r.get( "ref" ).getAsString() + " " + r.get( "result" ).getAsString() );
        } );
        assertEquals( List.of( "epic:1 stale", "story:1 current", "story:2 stale", "s3 section_missing",
                "s4 section_ambiguous", "s5 current", "s6 page_missing" ), results );
        final JsonObject epic = answer.json().getAsJsonArray( "results" ).get( 0 ).getAsJsonObject();
        assertEquals( 2, epic.get( "currentVersion" ).getAsInt() );
        assertEquals( after, epic.get( "currentHash" ).getAsString() );
        assertEquals( "draft", epic.get( "pageState" ).getAsString() );
        assertEquals( one, answer.json().getAsJsonArray( "results" ).get( 1 ).getAsJsonObject().get( "currentHash" ).getAsString() );
    }

    @Test
    void fiveHundredPinsAreTakenAndOneMoreIsRefused() throws Exception {
        final String one = pin( "r", UlidCreator.getUlid().toString(), null, "v1:" + "0".repeat( 64 ) );
        final Answer most = check( "{\"pins\":[" + String.join( ",", java.util.Collections.nCopies( 500, one ) ) + "]}" );
        assertEquals( 200, most.status(), most.body() );
        assertEquals( 500, most.json().getAsJsonArray( "results" ).size() );
        final Answer over = check( "{\"pins\":[" + String.join( ",", java.util.Collections.nCopies( 501, one ) ) + "]}" );
        assertEquals( 413, over.status() );
        assertEquals( "too_many", over.reason() );
        final Answer huge = check( "{\"pins\":[],\"x\":\"" + "a".repeat( 1_100_000 ) + "\"}" );
        assertEquals( 413, huge.status() );
        assertEquals( "too_many", huge.reason() );
    }

    @Test
    void aMalformedCheckNamesTheFieldAndEchoesNothing() throws Exception {
        final String hash = "v1:" + "0".repeat( 64 );
        final Map< String, String > cases = new java.util.LinkedHashMap<>();
        cases.put( MARKER, "body" );
        cases.put( "[]", "body" );
        cases.put( "{}", "pins" );
        cases.put( "{\"pins\":\"" + MARKER + "\"}", "pins" );
        cases.put( "{\"pins\":[\"" + MARKER + "\"]}", "pins[0]" );
        cases.put( "{\"pins\":[{\"canonicalId\":\"a\",\"hash\":\"" + hash + "\"}]}", "pins[0].ref" );
        cases.put( "{\"pins\":[{\"ref\":\"r\",\"hash\":\"" + hash + "\"}]}", "pins[0].canonicalId" );
        cases.put( "{\"pins\":[{\"ref\":\"r\",\"canonicalId\":\"a\",\"hash\":\"" + MARKER + "\"}]}", "pins[0].hash" );
        cases.put( "{\"pins\":[" + pin( "r", "a", MARKER, hash ) + "]}", "pins[0].requirement" );
        for ( final Map.Entry< String, String > c : cases.entrySet() ) {
            final Answer answer = check( c.getKey() );
            assertEquals( 400, answer.status(), c.getKey() );
            assertEquals( "invalid", answer.reason() );
            assertTrue( answer.json().get( "message" ).getAsString().contains( c.getValue() ), answer.body() );
        }
    }

    @Test
    void theChangeListGivesEachChangedPageOnceInOrder() throws Exception {
        final String start = now();
        save( BODY );
        final String firstName = name;
        final String firstId = cid;
        names();
        save( BODY );
        final String secondId = cid;
        for ( int i = 0; i < 5; i++ ) {
            engine.saveText( firstName, "---\ncanonical_id: " + firstId + "\n---\n" + BODY + i );
        }
        final Answer all = changes( start, null );
        assertEquals( 200, all.status(), all.body() );
        final JsonArray rows = all.json().getAsJsonArray( "changes" );
        assertEquals( 2, rows.size(), all.body() );
        assertEquals( secondId, rows.get( 0 ).getAsJsonObject().get( "canonicalId" ).getAsString() );
        final JsonObject first = rows.get( 1 ).getAsJsonObject();
        assertEquals( firstId, first.get( "canonicalId" ).getAsString() );
        assertEquals( 6, first.get( "version" ).getAsInt() );
        assertEquals( "draft", first.get( "state" ).getAsString() );
        assertFalse( first.get( "deleted" ).getAsBoolean() );
        assertTrue( first.get( "bodyHash" ).getAsString().startsWith( "v1:" ) );
        Instant.parse( first.get( "at" ).getAsString() );
        assertFalse( all.json().get( "more" ).getAsBoolean() );

        final JsonObject page1 = changes( start, "1" ).json();
        assertTrue( page1.get( "more" ).getAsBoolean() );
        assertEquals( 1, page1.getAsJsonArray( "changes" ).size() );
        final JsonObject page2 = changes( page1.get( "next" ).getAsString(), "1" ).json();
        assertFalse( page2.get( "more" ).getAsBoolean() );
        assertEquals( firstId, page2.getAsJsonArray( "changes" ).get( 0 ).getAsJsonObject().get( "canonicalId" ).getAsString() );

        final String then = all.json().get( "next" ).getAsString();
        assertEquals( 0, changes( then, null ).json().getAsJsonArray( "changes" ).size() );
        approve( AttestationKind.APPROVED, 1 );
        engine.getManager( PageManager.class ).deletePage( firstName );
        final JsonArray later = changes( then, null ).json().getAsJsonArray( "changes" );
        assertEquals( "approved", later.get( 0 ).getAsJsonObject().get( "state" ).getAsString() );
        assertEquals( firstId, later.get( 1 ).getAsJsonObject().get( "canonicalId" ).getAsString() );
        assertTrue( later.get( 1 ).getAsJsonObject().get( "deleted" ).getAsBoolean() );
    }

    @Test
    void theCursorIsTheSequenceNumber() throws Exception {
        save( BODY );
        final PageBodyStateRepository rows = new PageBodyStateRepository( PostgresTestDb.createDataSource() );
        final JsonObject fromNow = changes( null, null ).json();
        assertEquals( 0, fromNow.getAsJsonArray( "changes" ).size() );
        assertEquals( Long.toString( rows.latestSeq() ), fromNow.get( "next" ).getAsString() );
        final JsonObject all = changes( "0", "500" ).json();
        assertEquals( Long.toString( rows.latestSeq() ), all.get( "next" ).getAsString() );
    }

    @Test
    void anUnknownCursorOrLimitIsRefused() throws Exception {
        save( BODY );
        final long latest = Long.parseLong( now() );
        for ( final String since : new String[] { "", "-1", "+1", " 1", "1.0", "0x1", "\u0661", MARKER,
                Long.toString( latest + 1 ), "9223372036854775808", "9".repeat( 40 ) } ) {
            final Answer answer = changes( since, null );
            assertEquals( 400, answer.status(), since );
            assertEquals( "invalid", answer.reason() );
        }
        for ( final String limit : new String[] { "0", "-1", "x" } ) {
            assertEquals( "invalid", changes( now(), limit ).reason() );
        }
    }

    @Test
    void aFrontmatterOnlySaveIsInNoList() throws Exception {
        save( BODY );
        final String then = now();
        engine.saveText( name, text( "title: Renamed Title\ntags: [a, b]", BODY ) );
        assertEquals( "Renamed Title", describe().json().get( "title" ).getAsString() );
        final Answer answer = changes( then, null );
        assertEquals( 0, answer.json().getAsJsonArray( "changes" ).size(), answer.body() );
    }
}
