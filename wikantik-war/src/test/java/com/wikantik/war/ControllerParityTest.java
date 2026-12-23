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
package com.wikantik.war;

import com.wikantik.http.mvc.HttpController;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterRegistration;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.UnavailableException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sends the same requests to a servlet and to a controller that run the same code, in the wiki's own container, and
 * compares the answers and what the container learned of an exception. The wiki's endpoints were servlets before they
 * became controllers (ADR-0014); {@link HttpContractTest} covers them, this test covers what a handler can do that none
 * of them does in a test.
 */
class ControllerParityTest {

    /** Of the same length, so that lengths compare. */
    private static final String SERVLET = "/twin/serv";
    private static final String CONTROLLER = "/twin/ctrl";
    private static final String NONE = "none";

    @TempDir
    static Path base;
    private static ServedWiki wiki;
    /** What the container recorded as the request's exception, one entry per finished request below /twin. */
    private static final BlockingQueue< String > EXCEPTIONS = new LinkedBlockingQueue<>();

    @BeforeAll
    static void start() {
        wiki = ServedWiki.start( base, null, ControllerParityTest::addServlets, Everything.class, WritesOnly.class, Silent.class );
    }

    private static void addServlets( final ServletContext context ) {
        final ServletRegistration.Dynamic everything = context.addServlet( "everything", new EverythingServlet() );
        everything.addMapping( SERVLET + "/all/*" );
        context.addServlet( "writesOnly", new WritesOnlyServlet() ).addMapping( SERVLET + "/writes", SERVLET + "/writes/*" );
        context.addServlet( "silent", new SilentServlet() ).addMapping( SERVLET + "/silent" );
        final ServletRegistration.Dynamic controllers = ( ServletRegistration.Dynamic ) context.getServletRegistration( "Controllers" );
        for ( final ServletRegistration.Dynamic twin : List.of( everything, controllers ) ) {
            twin.setAsyncSupported( true );
            twin.setMultipartConfig( new MultipartConfigElement( "", 100, 1000, 0 ) );
        }
        // As the wiki's own filters do for most requests.
        final FilterRegistration.Dynamic wrapping = context.addFilter( "wrapping", ( request, response, chain ) -> {
            final HttpServletRequest http = ( HttpServletRequest ) request;
            chain.doFilter( http.getHeader( "X-Wrap" ) == null ? http : new HttpServletRequestWrapper( http ), response );
        } );
        wrapping.setAsyncSupported( true );
        wrapping.addMappingForUrlPatterns( null, false, "/twin/*" );
        context.addListener( new ServletRequestListener() {
            @Override
            public void requestDestroyed( final ServletRequestEvent event ) {
                final HttpServletRequest request = ( HttpServletRequest ) event.getServletRequest();
                final Object origin = request.getAttribute( RequestDispatcher.ERROR_REQUEST_URI );
                if ( ( request.getRequestURI() + origin ).contains( "/twin/" ) ) {
                    final Throwable e = ( Throwable ) request.getAttribute( RequestDispatcher.ERROR_EXCEPTION );
                    EXCEPTIONS.add( e == null ? NONE : e + " from " + e.getCause() );
                }
            }
        } );
    }

    @AfterAll
    static void stop() {
        wiki.close();
    }

    /** The answer without what differs between any two requests, and the exception the container recorded. */
    private record Seen( int status, List< String > headers, String body, String exception ) { }

    private static Seen send( final String prefix, final String request, final List< String > headers, final byte[] body )
            throws Exception {
        EXCEPTIONS.clear();
        final RawHttp.Answer a = RawHttp.send( wiki.port(), request.replace( "{twin}", prefix ), headers, body );
        final String exception = EXCEPTIONS.poll( 10, TimeUnit.SECONDS );
        assertNotNull( exception, "the request never ended: " + request );
        return new Seen( a.status(), a.headers().stream().filter( h -> !h.startsWith( "Date: " ) )
                .map( h -> h.replace( prefix, "{twin}" ).replaceAll( "JSESSIONID=[0-9A-F]+", "JSESSIONID=x" ) ).toList(),
                a.body().replace( prefix, "{twin}" ), exception.replace( prefix, "{twin}" ) );
    }

    private static Seen same( final String request, final List< String > headers, final byte[] body ) throws Exception {
        final Seen servlet = send( SERVLET, request, headers, body );
        assertEquals( servlet, send( CONTROLLER, request, headers, body ), request );
        return servlet;
    }

    private static Seen same( final String request ) throws Exception {
        return same( request, List.of(), null );
    }

    // ---- which method answers

    @ParameterizedTest
    @ValueSource( strings = { "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE", "PROPFIND", "get" } )
    void everyHttpMethodIsAnsweredAlike( final String method ) throws Exception {
        for ( final String path : List.of( "/all/text", "/writes", "/writes/x", "/silent" ) ) {
            for ( final String protocol : List.of( "HTTP/1.1", "HTTP/1.0" ) ) {
                same( method + " {twin}" + path + " " + protocol );
            }
            same( method + " {twin}" + path + " HTTP/1.1",
                    List.of( "Origin: https://a.example", "Access-Control-Request-Method: PUT" ), null );
            same( method + " {twin}" + path + " HTTP/1.1", List.of( "X-Wrap: 1" ), null );
        }
    }

    @Test
    void theAnswersToARefusedMethodAreTheContainers() throws Exception {
        final Seen refused = same( "GET {twin}/writes HTTP/1.1" );
        assertEquals( 405, refused.status() );
        assertTrue( refused.headers().contains( "Allow: PATCH, PUT, OPTIONS" ), refused.toString() );
        assertTrue( same( "GET {twin}/writes HTTP/1.1", List.of( "X-Wrap: 1" ), null ).headers()
                .contains( "Allow: PATCH, PUT, OPTIONS, TRACE" ), "Tomcat's own quirk for a wrapped request" );
        assertEquals( 400, same( "GET {twin}/writes HTTP/1.0" ).status() );
        assertEquals( 501, same( "PROPFIND {twin}/writes HTTP/1.1" ).status() );
        assertTrue( same( "TRACE {twin}/writes HTTP/1.1" ).headers().contains( "Allow: OPTIONS, PUT" ) );
    }

    @ParameterizedTest
    @ValueSource( strings = { "", "/", "/a", "/a/", "/a//b", "//a", "/a;v=1/b;w=2", ";v=1", "/a%20b", "/%C3%A4%C3%B6", "/a+b",
            "/%2e%2e/all/x", "/./x", "/x/../y", "/a%3Bb", "/a%2Fb", "/a%25b", "/a?b=/c&d=%C3%A4", "/%", "/%zz", "/\\x", "/a%5Cb" } )
    void theHandlerSeesTheSamePath( final String rest ) throws Exception {
        if ( rest.matches( ".*(%$|%zz|%2F|%5C|\\\\).*" ) ) {
            // Tomcat refuses these before it knows which servlet they are for.
            for ( final String twin : List.of( SERVLET, CONTROLLER ) ) {
                final RawHttp.Answer answer = RawHttp.send( wiki.port(), "GET " + twin + "/all" + rest + " HTTP/1.1", List.of(), null );
                assertEquals( 400, answer.status(), twin );
            }
            return;
        }
        same( "GET {twin}/all" + rest + ( rest.contains( "?" ) ? "&" : "?" ) + "echo=1 HTTP/1.1" );
        same( "GET {twin}/writes" + rest + " HTTP/1.1" );
        same( "PUT {twin}/writes" + rest + " HTTP/1.1" );
    }

    // ---- what a handler does

    @ParameterizedTest
    @ValueSource( strings = { "nothing", "text", "stream", "typed", "noContent", "error404", "errorNoMessage", "redirect",
            "session", "large", "runtime", "runtimeAfterHeaders", "runtimeAfterCommit", "io", "ioSubclass", "servletException",
            "unavailable", "error", "runtimeAfterSendError", "async", "asyncTimeout", "asyncTimeoutHandled", "asyncDispatch",
            "asyncErrorAnswer", "asyncThenThrow", "attributes" } )
    void theSameCodeGivesTheSameAnswer( final String action ) throws Exception {
        for ( final String method : List.of( "GET", "HEAD", "POST" ) ) {
            same( method + " {twin}/all/" + action + " HTTP/1.1" );
        }
        same( "GET {twin}/all/" + action + " HTTP/1.0" );
    }

    @Test
    void anExceptionReachesTheContainerAsItWasThrown() throws Exception {
        assertEquals( "java.lang.IllegalStateException: thrown from java.io.IOException: why",
                same( "GET {twin}/all/runtime HTTP/1.1" ).exception() );
        assertEquals( "java.io.FileNotFoundException: thrown from null", same( "GET {twin}/all/ioSubclass HTTP/1.1" ).exception() );
        assertEquals( "java.lang.LinkageError: thrown from null", same( "GET {twin}/all/error HTTP/1.1" ).exception()
                .replace( "jakarta.servlet.ServletException: Servlet execution threw an exception from java.lang.LinkageError: thrown",
                        "java.lang.LinkageError: thrown from null" ) );
        assertTrue( same( "GET {twin}/all/runtimeAfterCommit HTTP/1.1" ).body().startsWith( "begun" ) );
    }

    @Test
    void formsAndUploadsArriveAlikeAndTheirLimitsHold() throws Exception {
        final List< String > form = List.of( "Content-Type: application/x-www-form-urlencoded" );
        assertTrue( same( "POST {twin}/all/parameters HTTP/1.1", form, "a=1&b=%C3%A4".getBytes( StandardCharsets.UTF_8 ) )
                .body().contains( "a=1" ) );
        final List< String > multipart = List.of( "Content-Type: multipart/form-data; boundary=X" );
        assertTrue( same( "POST {twin}/all/parts HTTP/1.1", multipart, upload( 50 ) ).body().contains( "f 50" ) );
        assertTrue( same( "POST {twin}/all/parts HTTP/1.1", multipart, upload( 200 ) ).exception().contains( "exceeds" ) );
        assertTrue( same( "POST {twin}/all/parts HTTP/1.1", multipart, upload( 5000 ) ).exception().contains( "exceeds" ) );
        same( "POST {twin}/all/parts HTTP/1.1", form, "a=1".getBytes( StandardCharsets.UTF_8 ) );
    }

    private static byte[] upload( final int size ) {
        return ( "--X\r\nContent-Disposition: form-data; name=\"f\"; filename=\"f.txt\"\r\n\r\n" + "x".repeat( size )
                + "\r\n--X--\r\n" ).getBytes( StandardCharsets.UTF_8 );
    }

    // ---- the twins

    private static void act( final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        final String path = request.getPathInfo();
        if ( request.getParameter( "echo" ) != null ) {
            response.getWriter().print( String.join( " | ", request.getRequestURI(), request.getServletPath(), String.valueOf( path ),
                    String.valueOf( request.getQueryString() ), request.getHttpServletMapping().getPattern(),
                    request.getHttpServletMapping().getMatchValue() ) );
            return;
        }
        switch ( String.valueOf( path ) ) {
            case "/text" -> response.getWriter().print( "text \u00e4" );
            case "/stream" -> response.getOutputStream().write( "stream".getBytes( StandardCharsets.UTF_8 ) );
            case "/typed" -> {
                response.setContentType( "text/csv" );
                response.setHeader( "Cache-Control", "no-store" );
                response.getWriter().print( "a,\u00e4" );
            }
            case "/noContent" -> response.setStatus( HttpServletResponse.SC_NO_CONTENT );
            case "/error404" -> response.sendError( HttpServletResponse.SC_NOT_FOUND, "no such thing" );
            case "/errorNoMessage" -> response.sendError( HttpServletResponse.SC_CONFLICT );
            case "/redirect" -> response.sendRedirect( "elsewhere" );
            case "/session" -> request.getSession().setAttribute( "a", "b" );
            case "/large" -> response.getWriter().print( "x".repeat( 20_000 ) );
            case "/attributes" -> response.getWriter().print( request.getDispatcherType() + " " + request.isAsyncSupported()
                    + " " + request.getSession( false ) + " " + response.getClass() + " " + request.getClass() );
            case "/parameters" -> request.getParameterMap().forEach( ( k, v ) -> print( response, k + "=" + v[ 0 ] ) );
            case "/parts" -> {
                for ( final Part part : request.getParts() ) {
                    print( response, part.getName() + " " + part.getSize() );
                }
            }
            default -> fail( path, request, response );
        }
    }

    private static void print( final HttpServletResponse response, final String text ) {
        try {
            response.getWriter().println( text );
        } catch ( final IOException e ) {
            throw new IllegalStateException( e );
        }
    }

    private static void fail( final String path, final HttpServletRequest request, final HttpServletResponse response )
            throws ServletException, IOException {
        switch ( String.valueOf( path ) ) {
            case "/runtime" -> throw new IllegalStateException( "thrown", new IOException( "why" ) );
            case "/runtimeAfterHeaders" -> {
                response.setStatus( HttpServletResponse.SC_ACCEPTED );
                response.setContentType( "text/csv" );
                response.setHeader( "Content-Disposition", "attachment; filename=a.csv" );
                response.setHeader( "X-Mine", "1" );
                response.getWriter().print( "lost" );
                throw new IllegalStateException( "thrown" );
            }
            case "/runtimeAfterCommit" -> {
                response.getWriter().print( "begun" );
                response.flushBuffer();
                throw new IllegalStateException( "thrown" );
            }
            case "/runtimeAfterSendError" -> {
                response.sendError( HttpServletResponse.SC_CONFLICT, "first" );
                throw new IllegalStateException( "thrown" );
            }
            case "/io" -> throw new IOException( "thrown" );
            case "/ioSubclass" -> throw new FileNotFoundException( "thrown" );
            case "/servletException" -> throw new ServletException( "thrown", new IllegalStateException( "why" ) );
            case "/unavailable" -> throw new ServletException( new UnavailableException( "thrown", 5 ) );
            case "/error" -> throw new LinkageError( "thrown" );
            default -> async( path, request, response );
        }
    }

    private static void async( final String path, final HttpServletRequest request, final HttpServletResponse response ) {
        if ( path == null || !path.startsWith( "/async" ) ) {
            return;
        }
        if ( request.getAttribute( "again" ) != null ) {
            print( response, "again " + request.getDispatcherType() );
            return;
        }
        final AsyncContext context = request.startAsync();
        context.setTimeout( 300 );
        switch ( path ) {
            case "/async" -> context.start( () -> {
                print( response, "later" );
                context.complete();
            } );
            case "/asyncErrorAnswer" -> context.start( () -> {
                response.setStatus( HttpServletResponse.SC_GONE );
                print( response, "gone" );
                context.complete();
            } );
            case "/asyncDispatch" -> {
                request.setAttribute( "again", true );
                context.dispatch();
            }
            case "/asyncTimeoutHandled" -> context.addListener( new AnswersTimeout( response ) );
            case "/asyncThenThrow" -> throw new IllegalStateException( "thrown" );
            default -> { }  // asyncTimeout: nobody answers
        }
    }

    private record AnswersTimeout( HttpServletResponse response ) implements AsyncListener {
        @Override
        public void onTimeout( final AsyncEvent event ) {
            print( response, "too late" );
            event.getAsyncContext().complete();
        }

        @Override
        public void onComplete( final AsyncEvent event ) {
            // nothing to do
        }

        @Override
        public void onError( final AsyncEvent event ) {
            // nothing to do
        }

        @Override
        public void onStartAsync( final AsyncEvent event ) {
            // nothing to do
        }
    }

    private static final class EverythingServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }

        @Override
        protected void doPost( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }

        @Override
        protected void doDelete( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }
    }

    @RestController
    @RequestMapping( CONTROLLER + "/all/**" )
    static class Everything extends HttpController {
        @GetMapping
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }

        @PostMapping
        protected void doPost( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }

        @DeleteMapping
        protected void doDelete( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }
    }

    private static final class WritesOnlyServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doPut( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }

        @Override
        protected void doPatch( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }
    }

    @RestController
    @RequestMapping( { CONTROLLER + "/writes", CONTROLLER + "/writes/**" } )
    static class WritesOnly extends HttpController {
        @PutMapping
        protected void doPut( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }

        @PatchMapping
        protected void doPatch( final HttpServletRequest request, final HttpServletResponse response ) throws ServletException, IOException {
            act( request, response );
        }
    }

    private static final class SilentServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;
    }

    @RestController
    @RequestMapping( CONTROLLER + "/silent" )
    static class Silent extends HttpController {
    }
}
