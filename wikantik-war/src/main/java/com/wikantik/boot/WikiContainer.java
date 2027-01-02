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
package com.wikantik.boot;

import com.wikantik.auth.SessionMonitor;
import com.wikantik.bootstrap.WikiBootstrapServletContextListener;
import com.wikantik.knowledge.ContextRetrievalServiceInitializer;
import com.wikantik.knowledge.mcp.KnowledgeMcpInitializer;
import com.wikantik.mcp.McpServerInitializer;
import com.wikantik.tools.ToolsServerInitializer;
import org.apache.catalina.Context;
import org.apache.catalina.authenticator.NonLoginAuthenticator;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.valves.RemoteIpValve;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;
import org.apache.tomcat.util.http.Rfc6265CookieProcessor;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.error.ErrorPage;
import org.springframework.boot.web.server.PortInUseException;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.EventListener;
import java.util.List;

/**
 * The embedded Tomcat, set up as the wiki needs it. Settings that Boot has a name for are in
 * {@code application.properties}; this class holds the rest, most of which a standalone Tomcat reads from its own
 * {@code conf/} folder.
 */
final class WikiContainer extends TomcatServletWebServerFactory {

    private static final Logger LOG = LogManager.getLogger( WikiContainer.class );

    /** The bootstrap creates the engine, so it comes before the listeners that use it. */
    private static final List< Class< ? extends EventListener > > LISTENERS = List.of(
            SessionMonitor.class,
            WikiBootstrapServletContextListener.class,
            McpServerInitializer.class,
            ContextRetrievalServiceInitializer.class,
            KnowledgeMcpInitializer.class,
            ToolsServerInitializer.class );

    /** Names the header in which the reverse proxy passes the client's address; without it no proxy header counts. */
    private static final String REMOTE_IP_HEADER = "wikantik.proxy.remoteIpHeader";

    /** The proxy whose headers count, by host name or address; blank believes every private address. */
    private static final String PROXY_ADDRESS = "wikantik.proxy.address";

    /** Answers in JSON, also for what Tomcat refuses before any servlet runs, such as an encoded slash in the path. */
    private static final String JSON_ERRORS = "/api-error";

    private final ConfigurableEnvironment settings;

    WikiContainer( final ConfigurableEnvironment settings ) {
        this.settings = settings;
        addErrorPages(
                new ErrorPage( HttpStatus.FORBIDDEN, "/error/Forbidden.html" ),
                new ErrorPage( HttpStatus.BAD_REQUEST, JSON_ERRORS ),
                new ErrorPage( HttpStatus.NOT_FOUND, JSON_ERRORS ),
                new ErrorPage( HttpStatus.METHOD_NOT_ALLOWED, JSON_ERRORS ),
                new ErrorPage( HttpStatus.UNSUPPORTED_MEDIA_TYPE, JSON_ERRORS ),
                new ErrorPage( HttpStatus.INTERNAL_SERVER_ERROR, JSON_ERRORS ) );
        final String header = System.getProperty( REMOTE_IP_HEADER, "" ).trim();
        if ( !header.isEmpty() ) {
            final String proxy = System.getProperty( PROXY_ADDRESS, "" ).trim();
            if ( proxy.isEmpty() ) {
                LOG.warn( "{} is believed from every private address, so a caller on the local network can name any address as "
                        + "its own; name the proxy in {} (PROXY_ADDRESS in the container image)", header, PROXY_ADDRESS );
            }
            final RemoteIpValve clientAddress = proxy.isEmpty() ? new RemoteIpValve() : new ProxyHeadersValve( new NamedProxy( proxy ) );
            clientAddress.setRemoteIpHeader( header );
            clientAddress.setProtocolHeader( "X-Forwarded-Proto" );
            addEngineValves( clientAddress );
        }
    }

    /**
     * Refuses a port that is taken before anything starts. Boot starts the web application first and binds the port
     * afterwards, so a second start by mistake would open a second engine on the data the first one is using.
     */
    @Override
    public WebServer getWebServer( final ServletContextInitializer... initializers ) {
        if ( getPort() > 0 ) {
            try ( ServerSocket probe = new ServerSocket() ) {
                probe.setReuseAddress( true );
                probe.bind( new InetSocketAddress( getAddress(), getPort() ) );
            } catch ( final IOException e ) {
                LOG.error( "Not starting: port {} cannot be opened ({})", getPort(), e.getMessage() );
                throw new PortInUseException( getPort(), e );
            }
        }
        return super.getWebServer( initializers );
    }

    /** Embedded Tomcat has JNDI switched off; the wiki finds its connection pool there. */
    @Override
    protected TomcatWebServer getTomcatWebServer( final Tomcat tomcat ) {
        tomcat.enableNaming();
        return super.getTomcatWebServer( tomcat );
    }

    @Override
    protected void postProcessContext( final Context context ) {
        // Declared on the context, not added through ServletContext.addListener: some of them add servlets and filters,
        // which the servlet specification allows only to declared listeners.
        LISTENERS.forEach( listener -> context.addApplicationListener( listener.getName() ) );

        context.setRequestCharacterEncoding( StandardCharsets.UTF_8.name() );
        context.setResponseCharacterEncoding( StandardCharsets.UTF_8.name() );
        context.addWelcomeFile( "index.html" );

        // Lax, not Strict: a sign-in at the identity provider comes back through a cross-site navigation, on which a
        // Strict cookie is withheld, and the sign-in's state with it. Applies to every cookie.
        final Rfc6265CookieProcessor cookies = new Rfc6265CookieProcessor();
        cookies.setSameSiteCookies( "lax" );
        context.setCookieProcessor( cookies );

        keepAnswersPrivate( context );
        WikiDatabase.bind( context, settings );
    }

    /**
     * A constraint on every path that asks for nothing refuses nobody, but it makes Tomcat mark each answer
     * {@code Cache-Control: private} unless a servlet says otherwise, so no shared cache keeps a reader's page.
     */
    private static void keepAnswersPrivate( final Context context ) {
        final SecurityCollection everything = new SecurityCollection();
        everything.addPattern( "/*" );
        final SecurityConstraint open = new SecurityConstraint();
        open.addCollection( everything );
        context.addConstraint( open );
        context.setLoginConfig( new LoginConfig( "NONE", null, null, null ) );
        context.getPipeline().addValve( new NonLoginAuthenticator() );
    }
}
