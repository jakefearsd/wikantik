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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.LifecycleAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Starts the wiki. Spring Boot provides the embedded Tomcat and nothing else: the only auto-configurations are the ones
 * that apply the {@code server.*} settings and the time limit of a stop, and {@code WikiBootstrapServletContextListener} still starts the engine.
 */
@SpringBootConfiguration( proxyBeanMethods = false )
@ImportAutoConfiguration( { TomcatServletWebServerAutoConfiguration.class, LifecycleAutoConfiguration.class } )
@Import( { EngineConfig.class, SpringMvcConfig.class, SecurityConfig.class } )
public class WikantikApplication {

    private static final Logger LOG = LogManager.getLogger( WikantikApplication.class );

    /** Inside the 30 s that compose allows a container to stop in. */
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds( 25 );

    public static void main( final String[] args ) {
        try {
            SpringApplication.run( WikantikApplication.class, args );
        } catch ( final RuntimeException e ) {
            // Leave no half-started process behind: a thread the engine left running would keep it alive without a port.
            final String reason = Stream.< Throwable >iterate( e, Objects::nonNull, Throwable::getCause )
                    .map( Throwable::toString ).collect( Collectors.joining( "; caused by " ) );
            LOG.error( "The wiki did not start: {}", reason );
            // Also here: when the engine had begun, stopping it has ended logging.
            System.err.println( "The wiki did not start: " + reason );
            System.exit( 1 );
        }
    }

    @Bean
    WikiContainer wikiContainer( final ConfigurableEnvironment environment ) {
        return new WikiContainer( environment );
    }

    @Bean
    DrainOnStop drainOnStop( final ServletWebServerApplicationContext application ) {
        return new DrainOnStop( () -> URI.create( "http://127.0.0.1:" + application.getWebServer().getPort()
                + application.getServletContext().getContextPath() + "/api/health/drain" ), DRAIN_LIMIT );
    }

    @Bean
    ServletContextInitializer wikiSurface( final SecurityConfig.Positions security ) {
        return context -> {
            WikiFilters.register( context, security );
            WikiServlets.register( context );
        };
    }
}
