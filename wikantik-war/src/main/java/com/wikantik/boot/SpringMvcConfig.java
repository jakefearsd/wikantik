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

import com.wikantik.http.mvc.ControllerAdapter;
import com.wikantik.http.mvc.ControllerDispatcher;
import com.wikantik.http.mvc.ControllerMapping;
import com.wikantik.http.mvc.ControllerMethods;
import com.wikantik.rest.AttachmentResource;
import com.wikantik.rest.CollabResource;
import com.wikantik.rest.DerivedIngestResource;
import com.wikantik.rest.ObsidianImportResource;
import com.wikantik.rest.RestCorsInterceptor;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Spring MVC, without Boot's auto-configuration of it (ADR-0014): the container sends exactly the controllers' URLs to
 * a dispatcher servlet, and everything else to where it went before, the static files to Tomcat's own servlet. Nothing
 * here resolves views, converts messages or answers exceptions.
 */
@Configuration( proxyBeanMethods = false )
@Import( WikiControllers.class )
class SpringMvcConfig {

    // The servlet API sets asynchronous support, upload limits and creation at startup per servlet, so controllers that
    // need one of them have a dispatcher of their own.

    /** GET /updates is a long poll, so every filter in front of it is asynchronous too (ApiFilterChainAsyncTest). */
    private static final List< Class< ? > > LONG_POLLS = List.of( CollabResource.class );
    private static final List< Class< ? > > UPLOADS = List.of( AttachmentResource.class, DerivedIngestResource.class );
    /** Created at startup, once the engine exists, because it clears stale upload folders. */
    private static final List< Class< ? > > IMPORTS = List.of( ObsidianImportResource.class );

    @Bean
    ControllerMapping controllerMapping( final ListableBeanFactory beans ) {
        return new ControllerMapping( beans, new RestCorsInterceptor() );
    }

    @Bean
    ControllerAdapter controllerAdapter() {
        return new ControllerAdapter();
    }

    @Bean
    WebServerFactoryCustomizer< TomcatServletWebServerFactory > traceRefusal( final ControllerMapping controllers ) {
        return container -> container.addEngineValves( new TraceRefusalValve( controllers ) );
    }

    @Bean
    ServletContextInitializer controllerDispatchers( final WebApplicationContext application,
                                                     final ControllerMapping controllers ) {
        return context -> {
            add( context, "LongPollControllers", application, List.of(), urls( LONG_POLLS ) ).setAsyncSupported( true );
            add( context, "UploadControllers", application, List.of(), urls( UPLOADS ) ).setMultipartConfig( upTo( 50 ) );
            final ServletRegistration.Dynamic imports =
                    add( context, "ImportControllers", application, IMPORTS, urls( IMPORTS ) );
            imports.setLoadOnStartup( 1 );
            imports.setMultipartConfig( upTo( 200 ) );
            final List< String > others = new ArrayList<>( controllers.urlPatterns() );
            others.removeAll( urls( Stream.of( LONG_POLLS, UPLOADS, IMPORTS ).flatMap( List::stream ).toList() ) );
            add( context, "Controllers", application, List.of(), others );
        };
    }

    private static List< String > urls( final List< Class< ? > > controllers ) {
        return controllers.stream().flatMap( c -> ControllerMethods.urlPatterns( c ).stream() ).toList();
    }

    /** Created at the first request, and synchronous, unless the caller says otherwise. */
    private static ServletRegistration.Dynamic add( final ServletContext context, final String name,
                                                    final WebApplicationContext application,
                                                    final List< Class< ? > > createdWithIt, final List< String > patterns ) {
        final ServletRegistration.Dynamic servlet =
                context.addServlet( name, new ControllerDispatcher( application, createdWithIt ) );
        if ( servlet == null ) {
            throw new IllegalStateException( "Servlet registered twice: " + name );
        }
        final Set< String > taken = servlet.addMapping( patterns.toArray( String[]::new ) );
        if ( !taken.isEmpty() ) {
            throw new IllegalStateException( name + " cannot answer " + taken + ": another servlet already does" );
        }
        return servlet;
    }

    /** Uploads up to {@code megabytes}, for one file and for the whole request; always spooled to disk. */
    private static MultipartConfigElement upTo( final long megabytes ) {
        final long bytes = megabytes * 1024 * 1024;
        return new MultipartConfigElement( "", bytes, bytes, 0 );
    }
}
