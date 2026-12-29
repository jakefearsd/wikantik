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

import com.wikantik.HttpMockFactory;
import com.wikantik.TestEngine;
import com.wikantik.api.core.Engine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A page a private cluster hides is answered exactly as a page that does not exist, on every read endpoint that takes a
 * page name: a caller who guesses names must not learn which are real. The expected answer is not written down here but
 * taken from the endpoint itself, asked about a missing page. A page closed by its own {@code [{ALLOW ...}]} rule keeps
 * the 403, which tells its reader to sign in.
 */
class PrivatePageLooksMissingTest {

    private static final String HIDDEN = "PplmHidden";
    private static final String MISSING = "PplmMissing";
    private static final String RESTRICTED = "PplmRestricted";

    private static TestEngine engine;

    @BeforeAll
    static void start() throws Exception {
        final Properties props = TestEngine.getTestProperties();
        props.setProperty( "wikantik.access.privateClusters", "pplm-secret" );
        engine = new TestEngine( props );
        engine.saveText( "PplmTarget", "A public page.\n" );
        engine.saveText( HIDDEN, "---\ntitle: Quiet words\ncluster: pplm-secret\n---\n# Part\n\nSecret, see [PplmTarget](PplmTarget).\n" );
        engine.addAttachment( HIDDEN, "real.txt", "secret".getBytes( java.nio.charset.StandardCharsets.UTF_8 ) );
        engine.saveText( RESTRICTED, "[{ALLOW view Admin}]\nRestricted.\n" );
        // the same public page links to both names, as a public page may link to a private one
        engine.saveText( "PplmPublic", "See [a](" + HIDDEN + ") and [b](" + MISSING + ").\n" );
    }

    @AfterAll
    static void stop() {
        if ( engine != null ) {
            engine.deleteQuietly( HIDDEN, RESTRICTED, "PplmPublic", "PplmTarget" );
            engine.stop();
        }
    }

    /** One read: the controller, the path after the servlet's own ({@code @} is the page name) and the parameters. */
    private record Read( String label, Function< Engine, RestServletBase > controller, String path, Map< String, String > params ) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static Read read( final String label, final Function< Engine, RestServletBase > controller, final String path,
                              final String... params ) {
        final Map< String, String > map = new java.util.LinkedHashMap<>();
        for ( int i = 0; i < params.length; i += 2 ) {
            map.put( params[ i ], params[ i + 1 ] );
        }
        return new Read( label, controller, path, map );
    }

    static Stream< Read > reads() {
        return Stream.of(
                read( "page", PageResource::new, "/@" ),
                read( "page rendered", PageResource::new, "/@", "render", "true" ),
                read( "page version", PageResource::new, "/@", "version", "1" ),
                read( "page bad version", PageResource::new, "/@", "version", "x" ),
                read( "similar", PageResource::new, "/@/similar" ),
                read( "preview", PageResource::new, "/@/preview" ),
                read( "embed", PageResource::new, "/@/embed" ),
                read( "embed section", PageResource::new, "/@/embed", "section", "part" ),
                read( "blocks", PageResource::new, "/@/blocks" ),
                read( "history", HistoryResource::new, "/@" ),
                read( "diff", DiffResource::new, "/@", "from", "1", "to", "1" ),
                read( "backlinks", BacklinksResource::new, "/@" ),
                read( "outbound links", OutboundLinksResource::new, "/@" ),
                read( "attachment list", AttachmentResource::new, "/@" ),
                read( "attachment file", AttachmentResource::new, "/@/real.txt" ),
                read( "comment threads", PrivatePageLooksMissingTest::commentThreads, null, "page", "@" ) );
    }

    /** The comment endpoint with the hidden page in the structural index, which a test engine does not run. */
    private static CommentThreadResource commentThreads( final Engine e ) {
        return new CommentThreadResource( e ) {
            @Override
            protected java.util.Optional< String > resolveCanonicalId( final String slug ) {
                return HIDDEN.equals( slug ) ? java.util.Optional.of( "01PPLMHIDDEN" ) : java.util.Optional.empty();
            }
        };
    }

    private record Answer( int status, String body, Map< String, String > headers ) { }

    private static Answer ask( final Read read, final String page ) throws Exception {
        final String path = read.path() == null ? null : read.path().replace( "@", page );
        final HttpServletRequest request = HttpMockFactory.createIsolatedHttpRequest( "/api/x" + ( path == null ? "" : path ) );
        Mockito.doReturn( path ).when( request ).getPathInfo();
        read.params().forEach( ( k, v ) -> Mockito.doReturn( v.replace( "@", page ) ).when( request ).getParameter( k ) );
        final HttpServletResponse response = HttpMockFactory.createHttpResponse();
        final StringWriter body = new StringWriter();
        Mockito.doReturn( new PrintWriter( body ) ).when( response ).getWriter();

        Mockito.doReturn( "GET" ).when( request ).getMethod();
        RestTestSupport.service( read.controller().apply( engine ), request, response );

        final ArgumentCaptor< Integer > status = ArgumentCaptor.forClass( Integer.class );
        Mockito.verify( response, Mockito.atLeast( 0 ) ).setStatus( status.capture() );
        final ArgumentCaptor< String > name = ArgumentCaptor.forClass( String.class );
        final ArgumentCaptor< String > value = ArgumentCaptor.forClass( String.class );
        Mockito.verify( response, Mockito.atLeast( 0 ) ).setHeader( name.capture(), value.capture() );
        final Map< String, String > headers = new java.util.TreeMap<>();
        for ( int i = 0; i < name.getAllValues().size(); i++ ) {
            headers.put( name.getAllValues().get( i ), value.getAllValues().get( i ) );
        }
        return new Answer( status.getAllValues().isEmpty() ? 200 : status.getValue(), body.toString().replace( page, "@" ), headers );
    }

    @ParameterizedTest
    @MethodSource( "reads" )
    void aPrivatePageIsAnsweredAsAMissingOne( final Read read ) throws Exception {
        final Answer missing = ask( read, MISSING );
        assertFalse( missing.body().isBlank(), "control: the endpoint answered something" );
        assertEquals( missing, ask( read, HIDDEN ) );
    }

    /** The embed endpoint resolves loosely (here a plural), and the answer must not name the page it found. */
    @Test
    void aPrivatePageFoundByAnotherSpellingIsMissingToo() throws Exception {
        final Read embed = read( "embed", PageResource::new, "/@/embed" );
        assertEquals( HIDDEN, engine.getFinalPageName( HIDDEN + "s" ), "control: the plural finds the page" );
        assertEquals( ask( embed, MISSING + "s" ), ask( embed, HIDDEN + "s" ) );
    }

    @Test
    void aPageClosedByItsOwnRuleKeepsThe403() throws Exception {
        assertEquals( 403, ask( read( "page", PageResource::new, "/@" ), RESTRICTED ).status() );
        assertEquals( 403, ask( read( "history", HistoryResource::new, "/@" ), RESTRICTED ).status() );
        assertEquals( 403, ask( read( "backlinks", BacklinksResource::new, "/@" ), RESTRICTED ).status() );
    }
}
