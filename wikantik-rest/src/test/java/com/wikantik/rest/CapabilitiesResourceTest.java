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

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.config.GenAiMode;
import com.wikantik.collab.CollabConfig;
import com.wikantik.collab.CollabPermissions;
import com.wikantik.collab.CollabSessionRegistry;
import com.wikantik.collab.testing.InMemoryCollabStore;
import com.wikantik.collab.testing.MutableClock;
import com.wikantik.collab.testing.ScriptedPageWriter;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies {@code GET /api/capabilities} reports each optional-subsystem flag
 * independently of the others (no cross-flag interaction assertions here —
 * mode-ceiling logic across flags is covered separately at the phase gate),
 * defaults every field to enabled/"full" when its property is entirely
 * absent, and requires no authentication.
 */
class CapabilitiesResourceTest {

    private static TestEngine engine;
    private static CapabilitiesResource servlet;
    private final Gson gson = new Gson();

    // Per-class engine (see RestTestSupport javadoc): every test explicitly sets (or
    // removes) the exact property/properties it reads before asserting on them, so
    // none depends on ambient state left by an earlier test — no @AfterEach reset
    // of engine.getWikiProperties() is needed.
    @BeforeAll
    static void startEngine() throws Exception {
        engine = TestEngine.build();
        servlet = RestTestSupport.initServlet( CapabilitiesResource::new, engine );
    }

    @AfterAll
    static void stopEngine() {
        if ( engine != null ) {
            engine.stop();
        }
    }

    @Test
    void testDefaultsAllTrueAndGenaiModeFullWhenPropertiesAbsent() throws Exception {
        engine.getWikiProperties().remove( "wikantik.search.hybrid.enabled" );
        engine.getWikiProperties().remove( "wikantik.genai.mode" );
        engine.getWikiProperties().remove( "wikantik.ontology.enabled" );
        engine.getWikiProperties().remove( "wikantik.connectors.enabled" );
        engine.getWikiProperties().remove( "wikantik.citations.enabled" );

        final JsonObject obj = doGetAsJson();

        assertTrue( obj.get( "hybridSearch" ).getAsBoolean() );
        assertEquals( "full", obj.get( "genaiMode" ).getAsString() );
        assertTrue( obj.get( "ontology" ).getAsBoolean() );
        assertTrue( obj.get( "connectors" ).getAsBoolean() );
        assertTrue( obj.get( "citations" ).getAsBoolean() );
    }

    @Test
    void testKnowledgeGraphFieldIsGoneWhateverTheFlagSays() throws Exception {
        try {
            for ( final String value : new String[] { "true", "false" } ) {
                engine.getWikiProperties().setProperty( "wikantik.knowledge.enabled", value );
                assertFalse( doGetAsJson().has( "knowledgeGraph" ), "flag=" + value );
            }
        } finally {
            engine.getWikiProperties().remove( "wikantik.knowledge.enabled" );
        }
    }

    @Test
    void testHybridSearchFalseWhenFlagOff() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.search.hybrid.enabled", "false" );
        assertFalse( doGetAsJson().get( "hybridSearch" ).getAsBoolean() );
    }

    @Test
    void testHybridSearchTrueWhenFlagOn() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.search.hybrid.enabled", "true" );
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "full" ); // the ceiling: "none" turns it off
        assertTrue( doGetAsJson().get( "hybridSearch" ).getAsBoolean() );
    }

    // ----- genai.mode ceiling interaction (mirrors EmbeddingConfig.fromProperties,
    //       which ANDs the raw flag with GenAiMode.allowsEmbeddings()) -----
    //
    // Sourcing choice, documented per the task brief: the endpoint reads the raw
    // wikantik.search.hybrid.enabled property with an explicit default of TRUE and
    // ANDs in GenAiMode.allowsEmbeddings(), rather than delegating to
    // EmbeddingConfig.fromProperties(props).enabled(). EmbeddingConfig's CODE
    // default for the raw flag is false (master kill-switch semantics for the
    // embedding client), but the SHIPPED ini sets it true — at runtime the engine
    // properties include the ini value so both approaches agree, but this
    // endpoint must also stay truthful for a bare/empty Properties object
    // (defaults-all-true contract above), which delegation would silently flip.

    @Test
    void testHybridSearchFalseWhenGenaiModeNone() throws Exception {
        // Hybrid flag left at its default (true) — the mode ceiling alone forces false.
        engine.getWikiProperties().remove( "wikantik.search.hybrid.enabled" );
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "none" );
        assertFalse( doGetAsJson().get( "hybridSearch" ).getAsBoolean() );
    }

    @Test
    void testHybridSearchFalseWhenGenaiModeNoneEvenIfFlagExplicitlyOn() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.search.hybrid.enabled", "true" );
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "none" );
        assertFalse( doGetAsJson().get( "hybridSearch" ).getAsBoolean() );
    }

    @Test
    void testHybridSearchTrueWhenGenaiModeEmbeddingsOnly() throws Exception {
        // Legacy alias: embeddings-only parses to FULL — only NONE turns embeddings off.
        engine.getWikiProperties().setProperty( "wikantik.search.hybrid.enabled", "true" );
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "embeddings-only" );
        assertTrue( doGetAsJson().get( "hybridSearch" ).getAsBoolean() );
    }

    @Test
    void testHybridSearchFalseWhenFlagOffRegardlessOfMode() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.search.hybrid.enabled", "false" );
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "full" );
        assertFalse( doGetAsJson().get( "hybridSearch" ).getAsBoolean() );
    }

    /**
     * Parity guard: for every EXPLICIT flag×mode combination, the endpoint's
     * {@code hybridSearch} must equal what {@code EmbeddingConfig.fromProperties}
     * computes as the effective enablement — if EmbeddingConfig's formula ever
     * gains a term, this test fails instead of the endpoint silently drifting.
     *
     * <p>The absent-property case is deliberately excluded: the two defaults
     * differ by design (EmbeddingConfig's code default for the raw flag is
     * {@code false} — kill-switch semantics for the embedding client — while
     * this endpoint's contract is defaults-all-true on bare properties, matching
     * the shipped ini). See the sourcing-choice comment above.
     */
    @Test
    void testHybridSearchParityWithEmbeddingConfigForExplicitProperties() throws Exception {
        final String[] flags = { "true", "false" };
        final String[] modes = { "full", "embeddings-only", "none" };
        for ( final String flag : flags ) {
            for ( final String mode : modes ) {
                engine.getWikiProperties().setProperty( "wikantik.search.hybrid.enabled", flag );
                engine.getWikiProperties().setProperty( "wikantik.genai.mode", mode );
                final boolean expected = com.wikantik.search.embedding.EmbeddingConfig
                        .fromProperties( engine.getWikiProperties() ).enabled();
                assertEquals( expected, doGetAsJson().get( "hybridSearch" ).getAsBoolean(),
                        "hybridSearch drifted from EmbeddingConfig.enabled() for flag="
                        + flag + ", mode=" + mode );
            }
        }
    }

    @Test
    void testGenaiModeLegacyEmbeddingsOnlyReportsFull() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "embeddings-only" );
        // legacy alias parses to FULL, so the token reported is "full"
        assertEquals( "full", doGetAsJson().get( "genaiMode" ).getAsString() );
    }

    @Test
    void testGenaiModeNone() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "none" );
        assertEquals( "none", doGetAsJson().get( "genaiMode" ).getAsString() );
    }

    @Test
    void testGenaiModeFull() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.genai.mode", "full" );
        assertEquals( "full", doGetAsJson().get( "genaiMode" ).getAsString() );
    }

    @Test
    void testOntologyFalseWhenFlagOff() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.ontology.enabled", "false" );
        assertFalse( doGetAsJson().get( "ontology" ).getAsBoolean() );
    }

    @Test
    void testConnectorsFalseWhenFlagOff() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.connectors.enabled", "false" );
        assertFalse( doGetAsJson().get( "connectors" ).getAsBoolean() );
    }

    @Test
    void testCitationsFalseWhenFlagOff() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.citations.enabled", "false" );
        assertFalse( doGetAsJson().get( "citations" ).getAsBoolean() );
    }

    @Test
    void testWorkFalseByDefault() throws Exception {
        engine.getWikiProperties().remove( "wikantik.work.enabled" );
        assertFalse( doGetAsJson().get( "work" ).getAsBoolean() );
    }

    @Test
    void testWorkTrueWhenFlagOnAndServiceWired() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.work.enabled", "true" );
        engine.setWorkService( org.mockito.Mockito.mock( com.wikantik.work.WorkService.class ) );
        try {
            assertTrue( doGetAsJson().get( "work" ).getAsBoolean() );
        } finally {
            engine.setWorkService( null );
            engine.getWikiProperties().remove( "wikantik.work.enabled" );
        }
    }

    /** A wiring failure at startup leaves no service: the capability must then say work is off. */
    @Test
    void testWorkFalseWhenFlagOnButServiceNotWired() throws Exception {
        engine.getWikiProperties().setProperty( "wikantik.work.enabled", "true" );
        engine.setWorkService( null );
        try {
            assertFalse( doGetAsJson().get( "work" ).getAsBoolean() );
        } finally {
            engine.getWikiProperties().remove( "wikantik.work.enabled" );
        }
    }

    @Test
    void testToTokenMapsAllEnumValues() {
        assertEquals( "full", CapabilitiesResource.toToken( GenAiMode.FULL ) );
        assertEquals( "none", CapabilitiesResource.toToken( GenAiMode.NONE ) );
    }

    @Test
    void testEndpointRequiresNoAuthentication() throws Exception {
        // No session/principal is set up on the mock request at all — the
        // servlet must still answer 200 with a full JSON body.
        final JsonObject obj = doGetAsJson();
        assertTrue( obj.has( "hybridSearch" ) );
    }

    @Test
    void collabIsReportedOffWithoutARegistry() throws Exception {
        servlet.collabRegistry( e -> Optional.empty() );
        try {
            assertFalse( doGetAsJson().getAsJsonObject( "collab" ).get( "enabled" ).getAsBoolean() );
        } finally {
            servlet.collabRegistry( null );
        }
    }

    @Test
    void collabFollowsTheRegistrysKillSwitch() throws Exception {
        final CollabPermissions allow = new CollabPermissions() {
            @Override
            public boolean canEdit( final Object s, final String p ) {
                return true;
            }

            @Override
            public boolean canCreate( final Object s, final String p ) {
                return true;
            }
        };
        final CollabSessionRegistry registry = new CollabSessionRegistry( new InMemoryCollabStore(),
            new ScriptedPageWriter(), allow, k -> k, new MutableClock( Instant.EPOCH ), CollabConfig.defaults() );
        servlet.collabRegistry( e -> Optional.of( registry ) );
        try {
            assertFalse( doGetAsJson().getAsJsonObject( "collab" ).get( "enabled" ).getAsBoolean(), "dark by default" );
            registry.setEnabled( true );
            assertTrue( doGetAsJson().getAsJsonObject( "collab" ).get( "enabled" ).getAsBoolean() );
        } finally {
            servlet.collabRegistry( null );
        }
    }

    @Test
    void reportsHaModeAndLeaseSupport() throws Exception {
        final JsonObject ha = doGetAsJson().getAsJsonObject( "ha" );
        assertEquals( "single", ha.get( "mode" ).getAsString() );
        assertTrue( ha.get( "leaseSupported" ).getAsBoolean() );
    }

    @Test
    void collabIsAlwaysPresent() throws Exception {
        assertTrue( doGetAsJson().getAsJsonObject( "collab" ).has( "enabled" ) );
    }

    // ----- helpers -----

    private JsonObject doGetAsJson() throws Exception {
        return gson.fromJson( doGet(), JsonObject.class );
    }

    private String doGet() throws Exception {
        final HttpServletRequest req = HttpMockFactory.createHttpRequest( "/api/capabilities" );
        final HttpServletResponse resp = HttpMockFactory.createHttpResponse();
        final StringWriter sw = new StringWriter();
        Mockito.doReturn( new PrintWriter( sw ) ).when( resp ).getWriter();

        servlet.doGet( req, resp );
        return sw.toString();
    }

    @Test
    void testWorkCodeHostNeedsWorkAndItsOwnFlag() throws Exception {
        engine.getWikiProperties().remove( "wikantik.work.enabled" );
        engine.getWikiProperties().setProperty( "wikantik.work.codehost.enabled", "true" );
        try {
            assertFalse( doGetAsJson().get( "workCodeHost" ).getAsBoolean(), "work off" );
            engine.getWikiProperties().setProperty( "wikantik.work.enabled", "true" );
            engine.setWorkService( org.mockito.Mockito.mock( com.wikantik.work.WorkService.class ) );
            assertTrue( doGetAsJson().get( "workCodeHost" ).getAsBoolean(), "both on" );
            engine.getWikiProperties().remove( "wikantik.work.codehost.enabled" );
            assertFalse( doGetAsJson().get( "workCodeHost" ).getAsBoolean(), "own flag off" );
        } finally {
            engine.setWorkService( null );
            engine.getWikiProperties().remove( "wikantik.work.enabled" );
            engine.getWikiProperties().remove( "wikantik.work.codehost.enabled" );
        }
    }
}
