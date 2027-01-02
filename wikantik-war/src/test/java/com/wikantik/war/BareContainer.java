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

import com.wikantik.util.HttpUtil;
import com.wikantik.auth.JndiDataSources;
import com.wikantik.boot.WikantikApplication;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.catalina.Container;
import org.apache.catalina.Pipeline;
import org.apache.catalina.Valve;
import org.apache.catalina.Wrapper;
import org.apache.catalina.connector.Connector;
import org.apache.catalina.core.StandardContext;
import org.apache.tomcat.dbcp.dbcp2.BasicDataSource;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import javax.naming.NamingException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The application's own container on a free port, without the wiki in it: everything the application registers is read
 * back and then taken out again before any of it runs, which leaves Tomcat, its settings, the static files and
 * {@code /probe}. {@link #withFilters} leaves the filters in as well.
 */
final class BareContainer implements AutoCloseable {

    private final ServletWebServerApplicationContext application;
    private final Emptied emptied;

    private BareContainer( final ServletWebServerApplicationContext application, final Emptied emptied ) {
        this.application = application;
        this.emptied = emptied;
    }

    /** @param settings {@code NAME=value} pairs, as environment variables or {@code -D} options would give them */
    static BareContainer start( final Path base, final String... settings ) {
        return start( base, new Emptied( null, null ), settings );
    }

    /**
     * Keeps every filter as registered and has this servlet answer wherever one of the wiki's own would.
     *
     * @param engine what the filters find in the servlet context
     */
    static BareContainer withFilters( final Path base, final Object engine, final HttpServlet servlet ) {
        return start( base, new Emptied( engine, servlet ) );
    }

    private static BareContainer start( final Path base, final Emptied emptied, final String... settings ) {
        final SpringApplication application = new SpringApplication( WikantikApplication.class );
        application.addInitializers( context ->
                ( ( GenericApplicationContext ) context ).registerBean( Emptied.class, () -> emptied ) );
        final Map< String, Object > all = new HashMap<>( Map.of( "server.port", "0", "server.tomcat.basedir", base.toString() ) );
        for ( final String setting : settings ) {
            all.put( setting.substring( 0, setting.indexOf( '=' ) ), setting.substring( setting.indexOf( '=' ) + 1 ) );
        }
        application.addInitializers( context ->
                context.getEnvironment().getPropertySources().addFirst( new MapPropertySource( "test", all ) ) );
        return new BareContainer( ( ServletWebServerApplicationContext ) application.run(), emptied );
    }

    ContainerSurface surface() {
        return emptied.surface;
    }

    StandardContext context() {
        return emptied.context;
    }

    Connector connector() {
        return ( ( TomcatWebServer ) application.getWebServer() ).getTomcat().getConnector();
    }

    ServletWebServerApplicationContext application() {
        return application;
    }

    int port() {
        return application.getWebServer().getPort();
    }

    /** Sends a request that takes this long, and returns once a servlet is working on it. */
    CompletableFuture< String > slow( final long millis ) throws InterruptedException {
        final CompletableFuture< String > answer = CompletableFuture.supplyAsync( () -> get( "/slow?" + millis ) );
        while ( context().getServletContext().getAttribute( "slow" ) == null ) {
            Thread.sleep( 10 );
        }
        return answer;
    }

    String get( final String path ) {
        try ( HttpClient client = HttpClient.newHttpClient() ) {
            return client.send( HttpRequest.newBuilder( URI.create( "http://127.0.0.1:" + port() + path ) ).build(),
                    HttpResponse.BodyHandlers.ofString() ).body();
        } catch ( final IOException | InterruptedException e ) {
            throw new IllegalStateException( path, e );
        }
    }

    @Override
    public void close() {
        application.close();
    }

    /** Runs after the application's registrations and before Tomcat creates listeners, filters and servlets. */
    private static final class Emptied implements WebServerFactoryCustomizer< TomcatServletWebServerFactory > {

        private final Object engine;
        private final HttpServlet everywhere;
        private StandardContext context;
        private ContainerSurface surface;

        Emptied( final Object engine, final HttpServlet everywhere ) {
            this.engine = engine;
            this.everywhere = everywhere;
        }

        @Override
        public void customize( final TomcatServletWebServerFactory factory ) {
            factory.addContextCustomizers( c -> context = ( StandardContext ) c );
            factory.addInitializers( this::empty ); // the factory's own run after those of the application's beans
        }

        private void empty( final ServletContext servletContext ) {
            surface = ContainerSurface.of( context, servletContext );
            for ( final String listener : context.findApplicationListeners() ) {
                context.removeApplicationListener( listener );
            }
            if ( everywhere == null ) {
                for ( final FilterMap mapping : context.findFilterMaps() ) {
                    context.removeFilterMap( mapping );
                    context.removeFilterDef( context.findFilterDef( mapping.getFilterName() ) );
                }
            }
            for ( final Container child : context.findChildren() ) {
                if ( !"default".equals( child.getName() ) ) {
                    for ( final String pattern : ( ( Wrapper ) child ).findMappings() ) {
                        context.removeServletMapping( pattern );
                    }
                    context.removeChild( child );
                }
            }
            if ( everywhere != null ) {
                removeTraceRefusal();
                servletContext.setAttribute( "com.wikantik.WikiEngine", engine );
                final ServletRegistration.Dynamic servlet = servletContext.addServlet( "everywhere", everywhere );
                servlet.setAsyncSupported( true );
                surface.servlets().forEach( s -> servlet.addMapping( s.patterns().toArray( String[]::new ) ) );
                return;
            }
            servletContext.addServlet( "probe", new Probe() ).addMapping( "/probe" );
            servletContext.addServlet( "slow", new Slow() ).addMapping( "/slow" );
            servletContext.addServlet( "database", new Database() ).addMapping( "/database" );
        }

        /** It would list the methods of the controllers, which are gone, for the servlet that answers instead. */
        private void removeTraceRefusal() {
            final Pipeline pipeline = context.getParent().getParent().getPipeline();
            final List< Valve > refusals = Arrays.stream( pipeline.getValves() )
                    .filter( v -> "TraceRefusalValve".equals( v.getClass().getSimpleName() ) ).toList();
            if ( refusals.size() != 1 ) {
                throw new IllegalStateException( "Expected one TraceRefusalValve: " + refusals );
            }
            pipeline.removeValve( refusals.get( 0 ) );
        }
    }

    /** Tells what the container made of the request, and sets a cookie and starts a session. */
    private static final class Probe extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
            request.getSession();
            response.addCookie( new Cookie( "probe", "1" ) );
            response.setContentType( "text/plain" );
            response.getWriter().print( request.getRemoteAddr() + " " + request.getScheme() + " "
                    + ( request.getAttribute( HttpUtil.UNKNOWN_FORWARDER ) == null ? "" : "unknown-forwarder " ) + request.getCharacterEncoding() );
        }
    }

    /** Answers "done" after the milliseconds in the query string. */
    private static final class Slow extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
            request.getServletContext().setAttribute( "slow", true );
            try {
                Thread.sleep( Long.parseLong( request.getQueryString() ) );
                response.getWriter().print( "done" );
            } catch ( final InterruptedException e ) {
                response.getWriter().print( "interrupted" );
            }
        }
    }

    /** Looks the pool up as the wiki does, and tells who it is signed in as and how it is set up. */
    private static final class Database extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet( final HttpServletRequest request, final HttpServletResponse response ) throws IOException {
            try {
                final BasicDataSource pool = ( BasicDataSource ) JndiDataSources.lookupOrThrowNaming( "jdbc/WikiDatabase" );
                try ( Connection c = pool.getConnection(); Statement s = c.createStatement();
                      ResultSet r = s.executeQuery( "SELECT current_user" ) ) {
                    r.next();
                    response.getWriter().print( r.getString( 1 ) + " max " + pool.getMaxTotal() + " idle " + pool.getMaxIdle()
                            + " wait " + pool.getMaxWaitDuration().toMillis() + " test " + pool.getValidationQuery()
                            + " every " + pool.getDurationBetweenEvictionRuns().toMillis() );
                }
            } catch ( final NamingException | SQLException e ) {
                response.getWriter().print( e.toString() );
            }
        }
    }
}
