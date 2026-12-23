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

import com.wikantik.TestEngine;
import com.wikantik.WikiSubsystems;
import com.wikantik.boot.WikantikApplication;
import jakarta.servlet.ServletContext;
import org.apache.catalina.core.StandardContext;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The application on a free port with all its URLs, answering from a {@link TestEngine}. The filters and the listeners
 * are taken out: no sign-in, no limits, no second engine, only what the endpoints themselves answer.
 */
final class ServedWiki implements AutoCloseable {

    private final ServletWebServerApplicationContext application;

    private ServedWiki( final ServletWebServerApplicationContext application ) {
        this.application = application;
    }

    /**
     * @param engine      null for a test that sends requests only to what it adds itself
     * @param more        runs on the servlet context before the container starts, to add what a test needs
     * @param controllers to serve besides the wiki's own; each needs a constructor without parameters
     */
    static ServedWiki start( final Path base, final TestEngine engine, final Consumer< ServletContext > more,
                             final Class< ? >... controllers ) {
        final SpringApplication application = new SpringApplication( WikantikApplication.class );
        application.addInitializers( context -> {
            for ( final Class< ? > controller : controllers ) {
                ( ( GenericApplicationContext ) context ).registerBean( controller );
            }
            ( ( GenericApplicationContext ) context ).registerBean( WithoutFilters.class,
                    () -> new WithoutFilters( engine, more ) );
            context.getEnvironment().getPropertySources().addFirst( new MapPropertySource( "test",
                    // No database, and no waiting for one: nothing listens on port 1.
                    Map.of( "server.port", "0", "server.tomcat.basedir", base.toString(),
                            "POSTGRES_HOST", "127.0.0.1", "POSTGRES_PORT", "1" ) ) );
        } );
        return new ServedWiki( ( ServletWebServerApplicationContext ) application.run() );
    }

    ServletWebServerApplicationContext application() {
        return application;
    }

    int port() {
        return application.getWebServer().getPort();
    }

    @Override
    public void close() {
        application.close();
    }

    /** Runs after the application's registrations and before Tomcat creates listeners, filters and servlets. */
    private static final class WithoutFilters implements WebServerFactoryCustomizer< TomcatServletWebServerFactory > {

        private final TestEngine engine;
        private final Consumer< ServletContext > more;
        private StandardContext context;

        WithoutFilters( final TestEngine engine, final Consumer< ServletContext > more ) {
            this.engine = engine;
            this.more = more;
        }

        @Override
        public void customize( final TomcatServletWebServerFactory factory ) {
            factory.addContextCustomizers( c -> context = ( StandardContext ) c );
            factory.addInitializers( this::prepare ); // the factory's own run after those of the application's beans
        }

        private void prepare( final ServletContext servletContext ) {
            for ( final String listener : context.findApplicationListeners() ) {
                context.removeApplicationListener( listener );
            }
            for ( final FilterMap mapping : context.findFilterMaps() ) {
                context.removeFilterMap( mapping );
                context.removeFilterDef( context.findFilterDef( mapping.getFilterName() ) );
            }
            if ( engine == null ) {
                context.removeChild( context.findChild( "ImportControllers" ) ); // would ask for the engine at startup
            } else {
                servletContext.setAttribute( "com.wikantik.WikiEngine", engine );
                servletContext.setAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE,
                        engine.getServletContext().getAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE ) );
            }
            more.accept( servletContext );
        }
    }
}
