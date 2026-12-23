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

import com.wikantik.WikiEngine;
import com.wikantik.WikiSubsystems;
import com.wikantik.api.core.Engine;
import com.wikantik.api.managers.PageManager;
import com.wikantik.api.spi.Wiki;
import com.wikantik.insights.runtime.InsightsBackground;
import com.wikantik.jdbc.testing.PostgresTestDb;
import com.wikantik.jdbc.testing.RequiresPostgres;
import com.wikantik.search.embedding.AsyncEmbeddingIndexListener;
import com.wikantik.search.hybrid.QueryEmbedder;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.apache.catalina.Context;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * A real engine in a real Spring Boot application: started by a listener while the web server starts, as in production,
 * and stopped by the same listener when the server goes, which is after Spring has given up its beans.
 */
@RequiresPostgres
class EngineInApplicationTest {

    private static final List< String > STOPS = new CopyOnWriteArrayList<>();
    private static volatile WikiEngine engine;

    @TempDir
    private static Path work;

    /** Starts and stops the engine where the wiki's own listeners do. */
    public static final class EngineListener implements ServletContextListener {

        @Override
        public void contextInitialized( final ServletContextEvent event ) {
            final Properties props = Wiki.init( event.getServletContext() );
            props.setProperty( "wikantik.fileSystemProvider.pageDir", work.resolve( "pages" ).toString() );
            props.setProperty( "wikantik.basicAttachmentProvider.storageDir", work.resolve( "attachments" ).toString() );
            props.setProperty( "wikantik.workDir", work.resolve( "work" ).toString() );
            props.setProperty( "wikantik.genai.mode", "none" );
            engine = WikiEngine.getInstance( event.getServletContext(), props );
            noteClose( AsyncEmbeddingIndexListener.class );
            noteClose( QueryEmbedder.class );
            noteClose( InsightsBackground.class );
        }

        private static < T extends AutoCloseable > void noteClose( final Class< T > type ) {
            final T service = Mockito.mock( type );
            try {
                Mockito.doAnswer( call -> {
                    STOPS.add( type.getSimpleName() );
                    return null;
                } ).when( service ).close();
            } catch ( final Exception e ) {
                throw new IllegalStateException( e );
            }
            engine.setManager( type, service );
        }

        @Override
        public void contextDestroyed( final ServletContextEvent event ) {
            STOPS.add( "engine stops, page manager " + ( engine.getManager( PageManager.class ) != null ) );
            engine.stop();
        }
    }

    record Controller( Engine engine, PageManager pages, WikiSubsystems subsystems ) {
    }

    @SpringBootConfiguration( proxyBeanMethods = false )
    @ImportAutoConfiguration( TomcatServletWebServerAutoConfiguration.class )
    @Import( { EngineConfig.class, Controller.class } )
    static class Application {

        @Bean
        TomcatServletWebServerFactory container( final ConfigurableEnvironment settings ) {
            return new TomcatServletWebServerFactory() {
                @Override
                protected TomcatWebServer getTomcatWebServer( final Tomcat tomcat ) {
                    tomcat.enableNaming();
                    return super.getTomcatWebServer( tomcat );
                }

                @Override
                protected void postProcessContext( final Context context ) {
                    context.addApplicationListener( EngineListener.class.getName() );
                    WikiDatabase.bind( context, settings );
                }
            };
        }
    }

    private static ConfigurableApplicationContext start() {
        final URI db = URI.create( PostgresTestDb.getJdbcUrl().substring( "jdbc:".length() ) );
        final Map< String, Object > settings = Map.of( "server.port", "0",
            "server.tomcat.basedir", work.resolve( "tomcat" ).toString(),
            "POSTGRES_HOST", db.getHost(), "POSTGRES_PORT", String.valueOf( db.getPort() ),
            "POSTGRES_DB", db.getPath().substring( 1 ),
            "POSTGRES_USER", PostgresTestDb.getUsername(), "POSTGRES_PASSWORD", PostgresTestDb.getPassword() );
        final SpringApplication application = new SpringApplication( Application.class );
        application.addInitializers( context ->
            context.getEnvironment().getPropertySources().addFirst( new MapPropertySource( "test", settings ) ) );
        return application.run();
    }

    @Test
    void controllersGetTheServicesAndOnlyTheEngineClosesThem() {
        final Controller controller;
        try ( ConfigurableApplicationContext application = start() ) {
            controller = application.getBean( Controller.class );
            assertSame( engine, controller.engine() );
            assertSame( engine, application.getBean( "wikiEngine" ) );
            assertNotNull( controller.pages() );
            assertSame( engine.getManager( PageManager.class ), controller.pages() );
            assertSame( engine.getServletContext().getAttribute( WikiSubsystems.SERVLET_CONTEXT_ATTRIBUTE ), controller.subsystems() );
            assertEquals( Collections.emptyList(), STOPS );
        }
        assertEquals( List.of( "engine stops, page manager true", "AsyncEmbeddingIndexListener", "QueryEmbedder",
            "InsightsBackground" ), STOPS );
    }
}
