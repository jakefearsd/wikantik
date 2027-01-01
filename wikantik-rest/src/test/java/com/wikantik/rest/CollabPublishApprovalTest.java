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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wikantik.TestEngine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.pages.PageSaveHelper;
import com.wikantik.attestation.AttestationFixture;
import com.wikantik.collab.CollabAudit;
import com.wikantik.collab.CollabConfig;
import com.wikantik.collab.CollabMetrics;
import com.wikantik.collab.CollabPermissions;
import com.wikantik.collab.CollabPorts;
import com.wikantik.collab.CollabSessionRegistry;
import com.wikantik.collab.testing.InMemoryCollabStore;
import com.wikantik.collab.adapter.PageSaveHelperPageWriter;
import com.wikantik.jdbc.testing.RequiresPostgres;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the answer to the collaborative editor's publish says about the page's design approval (DPA-51, DPA-53), over
 * the real page writer, on an engine wired as at boot with the feature on, and off.
 */
@RequiresPostgres
class CollabPublishApprovalTest {

    private static final String USER = "janne";
    private static final String BODY = "Intro.\n\n### OLD-01: Cents\n\nOne.";

    private static TestEngine engine;

    @BeforeAll
    static void start() {
        AttestationFixture.truncate();
        engine = AttestationFixture.start( true );
    }

    @AfterAll
    static void stop() {
        engine.stop();
    }

    private static String create( final TestEngine on, final String slug ) throws Exception {
        final String id = AttestationFixture.newCanonicalId();
        on.saveText( slug, AttestationFixture.page( id, BODY ) );
        return id;
    }

    /** One participant's join of a page, and the calls it makes. */
    private static final class Editor {
        private final CollabResource resource;
        private final String slug;
        private final JsonObject joined;

        Editor( final TestEngine on, final String slug ) throws Exception {
            this.slug = slug;
            final PageManager pages = on.getManager( PageManager.class );
            final CollabPermissions everything = new CollabPermissions() {
                @Override
                public boolean canEdit( final Object session, final String page ) {
                    return true;
                }

                @Override
                public boolean canCreate( final Object session, final String page ) {
                    return true;
                }

                @Override
                public boolean restricts( final String page, final String text ) {
                    return false;
                }

                @Override
                public boolean mayAccessAsIf( final Object session, final String page, final String baseText ) {
                    return true;
                }
            };
            final CollabSessionRegistry registry = new CollabSessionRegistry( new CollabPorts( new InMemoryCollabStore(),
                    new PageSaveHelperPageWriter( pages, new PageSaveHelper( on, pages ) ), key -> key, everything,
                    Clock.systemUTC(), CollabAudit.NONE, CollabMetrics.NONE ),
                    new CollabConfig( true, 20, 4096, 25, 45, 30, 100, 500, 10, 0, 1000 ),
                    CollabSessionRegistry.DEFAULT_MAX_PAGE_BYTES );
            this.resource = new CollabResource( on, registry, new CollabResource.Access() {
                @Override
                public CollabResource.Caller caller( final HttpServletRequest request ) {
                    return new CollabResource.Caller( USER, USER );
                }

                @Override
                public boolean mayView( final CollabResource.Caller caller, final String page ) {
                    return true;
                }

                @Override
                public boolean mayEdit( final CollabResource.Caller caller, final String page, final boolean create ) {
                    return true;
                }
            }, ( ms, task ) -> task.run(), 0L );
            this.joined = post( "join", new JsonObject() );
        }

        private JsonObject post( final String action, final JsonObject body ) throws Exception {
            final HttpServletRequest request = mock( HttpServletRequest.class );
            final String path = "/" + slug + "/" + action;
            when( request.getMethod() ).thenReturn( "POST" );
            when( request.getPathInfo() ).thenReturn( path );
            when( request.getRequestURI() ).thenReturn( "/api/collab" + path );
            when( request.getRemoteUser() ).thenReturn( USER );
            final byte[] bytes = body.toString().getBytes( StandardCharsets.UTF_8 );
            when( request.getContentLengthLong() ).thenReturn( ( long ) bytes.length );
            when( request.getInputStream() ).thenReturn( stream( bytes ) );
            final HttpServletResponse response = mock( HttpServletResponse.class );
            final StringWriter written = new StringWriter();
            when( response.getWriter() ).thenReturn( new PrintWriter( written, true ) );
            resource.doPost( request, response );
            return JsonParser.parseString( written.toString() ).getAsJsonObject();
        }

        private JsonObject ids() {
            final JsonObject o = new JsonObject();
            o.add( "sessionId", joined.get( "sessionId" ) );
            o.add( "participantId", joined.get( "participantId" ) );
            return o;
        }

        private JsonObject push( final JsonObject body ) throws Exception {
            body.add( "version", joined.get( "version" ) );
            final JsonObject answer = post( "updates", body );
            assertFalse( answer.has( "reason" ), answer.toString() );
            return answer;
        }

        /** Replaces {@code old} in the draft's body. */
        Editor replace( final String old, final String with ) throws Exception {
            final String doc = joined.get( "doc" ).getAsString();
            final int at = doc.indexOf( old );
            final JsonArray change = new JsonArray();
            change.add( old.length() );
            change.add( with );
            final JsonArray changes = new JsonArray();
            changes.add( at );
            changes.add( change );
            changes.add( doc.length() - at - old.length() );
            final JsonObject update = new JsonObject();
            update.add( "clientID", joined.get( "clientID" ) );
            update.add( "changes", changes );
            final JsonArray updates = new JsonArray();
            updates.add( update );
            final JsonObject body = ids();
            body.add( "updates", updates );
            push( body );
            return this;
        }

        /** Sets one frontmatter field of the draft. */
        Editor set( final String field, final String value ) throws Exception {
            final JsonObject op = new JsonObject();
            op.addProperty( "field", field );
            op.addProperty( "value", value );
            final JsonArray ops = new JsonArray();
            ops.add( op );
            final JsonObject body = ids();
            body.add( "updates", new JsonArray() );
            body.add( "metaOps", ops );
            push( body );
            return this;
        }

        JsonObject publish( final int version ) throws Exception {
            final JsonObject body = ids();
            body.addProperty( "version", version );
            final JsonObject answer = post( "publish", body );
            assertTrue( answer.has( "pageVersion" ), answer.toString() );
            assertEquals( 2, answer.get( "pageVersion" ).getAsInt(), answer.toString() );
            return answer;
        }
    }

    private static ServletInputStream stream( final byte[] bytes ) {
        final ByteArrayInputStream in = new ByteArrayInputStream( bytes );
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return in.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener( final ReadListener l ) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int read() {
                return in.read();
            }

            @Override
            public int read( final byte[] b, final int off, final int len ) {
                return in.read( b, off, len );
            }
        };
    }

    private static List< String > warnedFields( final JsonObject answer ) {
        return answer.getAsJsonArray( "warnings" ).asList().stream().map( w -> w.getAsJsonObject() )
                .filter( w -> "approval.field".equals( w.get( "code" ).getAsString() ) )
                .map( w -> w.get( "field" ).getAsString() ).toList();
    }

    @Test
    void publishingChangedTextOfAnApprovedPageAnswersWhatChanged() throws Exception {
        final String id = create( engine, "PublishBody" );
        AttestationFixture.approveText( engine, id, "PublishBody", 1 );

        final JsonObject answer = new Editor( engine, "PublishBody" ).replace( "One.", "Two." ).publish( 1 );

        assertTrue( answer.has( "approval" ), answer.toString() );
        final JsonObject approval = answer.getAsJsonObject( "approval" );
        assertEquals( "changed_since_approval", approval.get( "state" ).getAsString(), answer.toString() );
        assertEquals( "OLD-01", approval.getAsJsonArray( "changed" ).get( 0 ).getAsString(), answer.toString() );
        assertEquals( AttestationFixture.APPROVER, approval.get( "by" ).getAsString() );
        assertEquals( AttestationFixture.SOURCE_ITEM, approval.get( "item" ).getAsString() );
    }

    @Test
    void publishingAFrontmatterOnlyChangeAnswersApproved() throws Exception {
        final String id = create( engine, "PublishFrontmatter" );
        AttestationFixture.approveText( engine, id, "PublishFrontmatter", 1 );

        final JsonObject answer = new Editor( engine, "PublishFrontmatter" ).set( "title", "Renamed" ).publish( 0 );

        assertTrue( answer.has( "approval" ), answer.toString() );
        assertEquals( "approved", answer.getAsJsonObject( "approval" ).get( "state" ).getAsString(), answer.toString() );
    }

    @Test
    void publishingAPageWithoutAnApprovalCarriesNone() throws Exception {
        create( engine, "PublishNone" );

        assertFalse( new Editor( engine, "PublishNone" ).replace( "One.", "Two." ).publish( 1 ).has( "approval" ) );
    }

    @Test
    void publishingAnApprovalFieldOnAnAttestedPageWarns() throws Exception {
        final String id = create( engine, "PublishField" );
        AttestationFixture.approveText( engine, id, "PublishField", 1 );

        final JsonObject answer = new Editor( engine, "PublishField" ).set( "approved_by", "Me" ).publish( 0 );

        assertEquals( List.of( "approved_by" ), warnedFields( answer ), answer.toString() );
    }

    @Test
    void publishingAnApprovalFieldOnAPageWithoutAnAttestationDoesNotWarn() throws Exception {
        create( engine, "PublishFieldNone" );

        assertEquals( List.of(), warnedFields(
                new Editor( engine, "PublishFieldNone" ).set( "approved_by", "Me" ).publish( 0 ) ) );
    }

    @Test
    void withTheFeatureOffAPublishSaysNothingAboutApproval() throws Exception {
        final TestEngine off = AttestationFixture.start( false );
        try {
            final String id = create( off, "PublishOff" );
            AttestationFixture.approve( id, "PublishOff", 1 );

            final JsonObject answer = new Editor( off, "PublishOff" ).set( "approved_by", "Me" ).publish( 0 );

            assertFalse( answer.has( "approval" ), answer.toString() );
            assertEquals( List.of(), warnedFields( answer ) );
        } finally {
            off.stop();
        }
    }
}
